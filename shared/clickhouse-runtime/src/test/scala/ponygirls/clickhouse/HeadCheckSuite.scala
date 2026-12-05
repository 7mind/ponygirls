package ponygirls.clickhouse

import cats.effect.IO
import io.circe.Json
import java.nio.charset.StandardCharsets
import java.util.UUID
import scala.concurrent.duration.*

/** The server's own check of the head (owner decision Q317; `ControlTable.FollowsHead`), on the table an engine
  * makes: what the server answers to a block that is sent straight to it, as an engine sends one. What the engine
  * does with those answers is `UnitMachineSuite`'s (scripted) and `FaultSuite`'s (through the proxy). */
final class HeadCheckSuite extends ServerSuite {
  import Planted.{put, gone}

  // The last case waits for the server to drop a part that a delete left without a row, which it does about half a
  // minute after the delete (35 to 40 s on 26.10.4.207): real time against the server's own.
  override val munitTimeout: Duration = 4.minutes

  private val refused: Answer[Record] = Answer.Refused(ControlTable.FollowsHead)
  private val taken: Answer[Record] = Answer.Done(Vector.empty)
  private def now(db: TestDatabase): Long = Planted.now(db)
  private def registered(db: TestDatabase): String = {
    val writer = "direct-" + UUID.randomUUID()
    ServerSuite.done(db.direct.execute(Statements.register(writer)))
    writer
  }
  private def header(slot: Long, prev: Long, id: String, writer: String, stamp: Long, void: Boolean = false, until: Long = Rows.Forever): Header = Header(slot, prev, id, void, writer, stamp, until)
  /** A block under its slot's token, as an engine sends it: the server's answer. */
  private def send(db: TestDatabase, header: Header, changes: Change*): Answer[Record] = db.direct.execute(Statements.commit(header.slot, Rows.block(header, changes.toVector)))
  /** What a unit's block carries beside its header: a row, a delete, and the engine's own row. */
  private val unit = Vector(put("item", "a", "1"), gone("item", "b"), put(Rows.FloorKind, Rows.FloorKey, Floor.Layout.toString))
  private def laidOut(db: TestDatabase): Unit = run(Engines.engine(db, Engines.Units).use(_ => IO.unit))

  store.test("the server takes a header only while its prev is the head: on an empty log, after a unit and after a void header, and in the next slot after a slot that holds no header; a block whose prev the head has passed, a block sent again after it landed, and a void header for a slot that the head has passed are refused `follows_head`") { db =>
    laidOut(db)
    val writer = registered(db)
    assertEquals(send(db, header(1, 0, "one", writer, now(db)), unit*), taken, "the first block of an empty log")
    assertEquals(send(db, header(2, 1, "two", writer, now(db)), unit*), taken)
    assertEquals(send(db, header(9, 0, "stale", writer, now(db)), unit*), refused)
    assertEquals(send(db, header(2, 1, "two", writer, now(db)), unit*), refused, "a block sent again is judged before the token of its slot is asked")
    assertEquals(send(db, header(3, 2, "three/void", writer, now(db), void = true)), taken)
    // Slot 4 holds no header (as after a token used up without a block): the head is 3 for a block in slot 5.
    assertEquals(send(db, header(5, 3, "five", writer, now(db)), unit*), taken)
    assertEquals(send(db, header(4, 3, "four/void", writer, now(db), void = true)), refused)
    assertEquals(send(db, header(6, 4, "names no header", writer, now(db)), unit*), refused)
    assertEquals(Planted.headers(db), Vector((1L, 0L, 0L), (2L, 1L, 0L), (3L, 2L, 1L), (5L, 3L, 0L)))
  }

  store.test("the check of the head judges header rows alone: a block whose row names another prev than its header is taken where the header's prev is the head") { db =>
    laidOut(db)
    val writer = registered(db)
    assertEquals(send(db, header(1, 0, "one", writer, now(db)), unit*), taken)
    val lines = new String(Rows.block(header(2, 1, "two", writer, now(db)), Vector(put("item", "a", "2"))), StandardCharsets.UTF_8).linesIterator.toVector
    val row = io.circe.parser.parse(lines(1)).toOption.get.mapObject(_.add("prev", Json.fromLong(0L))).noSpaces
    assertEquals(db.direct.execute(Statements.commit(2, (lines(0) + "\n" + row + "\n").getBytes(StandardCharsets.UTF_8))), taken)
    assertEquals(db.rows("SELECT groupArray(prev) AS prevs FROM (SELECT prev FROM control WHERE seq = 2 ORDER BY kind)").head.wholes("prevs"), Vector(1L, 0L))
  }

  store.test("a block that several constraints refuse is answered by the first of them: a writer that the server does not know is told `registered`, and a block whose prev the head has passed is told `follows_head` also where its stamp is beyond the table's bound or its lease has ended; `not_stale` and `lease` are told of a block whose prev is the head") { db =>
    laidOut(db)
    val writer = registered(db)
    val (hour, at) = (3600000L, now(db))
    assertEquals(send(db, header(1, 0, "one", writer, at), unit*), taken)
    assertEquals(send(db, header(9, 0, "unknown", "a-writer-the-server-does-not-know", at - hour, until = at - hour)), Answer.Refused(ControlTable.Registered))
    assertEquals(send(db, header(9, 0, "old and passed", writer, at - hour)), refused)
    assertEquals(send(db, header(9, 0, "lapsed and passed", writer, at, until = at - hour)), refused)
    assertEquals(send(db, header(2, 1, "old", writer, at - hour)), Answer.Refused(ControlTable.NotStale))
    assertEquals(send(db, header(2, 1, "lapsed", writer, now(db), until = at - hour)), Answer.Refused(ControlTable.Lease))
    assertEquals(Planted.headers(db), Vector((1L, 0L, 0L)))
  }

  // Slice X1a-E's experiment (`token_after_emptied_part.py`) as a case. A pass removes the header and the rows of a
  // slot below its floor; where that leaves the slot's part without a row the server drops the part about half a
  // minute later, and the slot's token with it, however full the window is. A block sent then under that token,
  // stamped then, landed in the collected slot: nothing stood against it. Real time: the server's own.
  store.test("a block for a collected slot, sent with a stamp taken then after the server has dropped the slot's emptied part and the slot's token with it, is refused by the server's check of the head: nothing lands in the collected slot") { db =>
    import cats.effect.unsafe.implicits.global
    val log = new Planted(db)
    def emptied: Long = db.rows("SELECT count() AS parts FROM system.parts WHERE database = currentDatabase() AND table = 'control' AND active AND rows = 0").head.whole("parts")
    def stamped: Statement = Statements.commit(2, Rows.block(Header(2, 1, "late", void = false, log.writer, now(db), Rows.Forever), Vector(put("item", "late", "x"))))
    ClickHouseEngine.resource(Engines.config(db, Engines.Units)).use { engine =>
      for {
        _ <- engine.createTables(Nil)
        _ <- IO.blocking {
          // Each slot's block stays a part of its own, so that the pass leaves the parts of the slots below its floor
          // without a row: the case's arrangement, made after the engine has verified its table.
          db.command("ALTER TABLE control MODIFY SETTING max_bytes_to_merge_at_max_space_in_pool = 1")
          (1 to 4).foreach(number => log.unit(put("item", "a", number.toString)))
        }
        done <- engine.collect(Nil)
        seen <- IO.blocking {
          val seen = emptied
          val until = System.nanoTime() + 150.seconds.toNanos
          while (emptied > 0) { if (System.nanoTime() > until) throw new AssertionError("the server did not drop the emptied parts"); Thread.sleep(250) }
          seen
        }
        answer <- IO.blocking(db.direct.execute(stamped))
      } yield {
        assertEquals((done.floorAfter, done.headers, seen), (4L, 3L, 3L), "the pass left the parts of slots 1 to 3 without a row")
        assertEquals(answer, refused, "the block landed in the collected slot")
        assertEquals((db.rows("SELECT count() AS rows FROM control WHERE seq = 2").head.whole("rows"), Planted.headers(db).map(_._1)), (0L, Vector(4L, 5L)))
        // The arrangement: nothing but the check stood against the block. Without it the same block lands: its token had come free.
        assertEquals(Planted.unfenced(db)(db.direct.execute(stamped)), taken)
        assertEquals(db.rows("SELECT count() AS rows FROM control WHERE seq = 2").head.whole("rows"), 2L)
      }
    }.timeout(3.minutes).unsafeRunSync()
  }
}

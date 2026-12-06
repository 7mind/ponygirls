package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Random

/** Collection passes against the owned server (the Chronicle design's section 3; its experiments 03 to 03d as cases).
  * Where a case needs a floor at once, its log is one whose units opened twenty minutes ago ([[Planted]]) and its
  * engines have production's bounds; where it needs time to pass, its engines have short ones. */
final class CollectionSuite extends ServerSuite {
  import Engines.{row, await}
  import Planted.{put, gone, held, state, headers, numbered}

  private val Horizon = CollectionLimits.production.horizon.toMillis
  private val Staging = CollectionLimits.production.stagingHorizon.toMillis
  private def engine(db: TestDatabase): Resource[IO, ClickHouseEngine] = Engines.engine(db, Engines.Units)
  /** Production's bounds but for the wait for a table's deletes: a pass that did not end a failed delete would stay
    * until that wait ends, which is ten minutes there; with this one the case fails within its own bound. */
  private def patient(db: TestDatabase): EngineConfig = {
    val config = Engines.config(db, Engines.Units)
    config.copy(collection = config.collection.copy(deleteWait = 3.seconds, pollPause = 20.millis))
  }
  private def proxied(db: TestDatabase): Resource[IO, (ClickHouseEngine, FaultProxy)] = for {
    proxy <- Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri)))
    engine <- Engines.over(db, Engines.Units, db.wire(proxy.uri), Pace.system)
  } yield (engine, proxy)
  private def count(db: TestDatabase, text: String): Long = db.rows(s"SELECT count() AS rows FROM $text").head.whole("rows")
  /** One statement as the server's administrator, waited for when it is a delete. */
  private def direct(db: TestDatabase, text: String, parameters: List[(String, Parameter)] = Nil): Unit = {
    ServerSuite.done(db.direct.execute(Statement(text, parameters, List("mutations_sync" -> "2"), Payload.Alone)))
    ()
  }
  private def unfinished(db: TestDatabase, table: String = "control"): Long =
    count(db, s"system.mutations WHERE database = currentDatabase() AND table = '$table' AND NOT is_done")
  private def settled(db: TestDatabase): Unit = while (unfinished(db) > 0) Thread.sleep(20)

  /** A log of puts and deletes over a few keys of two kinds, drawn from `random`: several versions of most keys,
    * deletes that end a key and deletes that a later put follows. */
  private def drawn(log: Planted, random: Random, slots: Int): Unit = (1 to slots).foreach { _ =>
    val changes = Vector.fill(random.between(1, 9)) {
      val (kind, key) = (if (random.nextBoolean()) "item" else "job", s"k${random.nextInt(40)}")
      if (random.nextInt(4) == 0) gone(kind, key) else put(kind, key, s"b${random.nextInt(1000)}")
    }
    log.unit(changes.reverse.distinctBy(change => (change.kind, change.key))*)
  }

  test("production's bounds of collection: a floor ten minutes behind, stages recorded within an hour; a horizon below twice a unit's duration is refused") {
    assertEquals(CollectionLimits.production, CollectionLimits(10.minutes, 1.hour, 1000000L, 64, 10.minutes, 100.millis, 8))
    val config = EngineConfig.production(Endpoint(java.net.URI.create("http://127.0.0.1:1"), "db", "user", None))
    assertEquals(config.collection, CollectionLimits.production)
    config.validate()
    config.copy(collection = config.collection.copy(horizon = 120.seconds, stagingHorizon = 120.seconds)).validate()
    List[CollectionLimits => CollectionLimits](_.copy(horizon = 119.seconds), _.copy(stagingHorizon = 119.seconds), _.copy(horizon = 120500.millis), _.copy(versionsPerDelete = 0),
      _.copy(buckets = 0), _.copy(floorAttempts = 0), _.copy(deleteWait = 500.millis), _.copy(pollPause = Duration.Zero)).foreach { change =>
      intercept[IllegalArgumentException](config.copy(collection = change(config.collection)).validate())
    }
    assertEquals(Floor.Layout, 2)
  }

  // The rule (experiment 03 A): what goes, what stays, and that no state from the floor on changes.
  List("one delete for all keys" -> 1000000L, "the keys in buckets of a few versions" -> 9L).foreach { (label, most) =>
    store.test(s"a pass removes the superseded versions, the deletes left alone and the headers below the floor, and nothing else; every state from the floor on is what it was; a second pass finds nothing ($label)") { db =>
      val log = new Planted(db)
      drawn(log, new Random(3), 30)
      val floor = log.head
      val (kept, superseded, tombstones) = Planted.collected(log.versions, floor)
      val config = Engines.config(db, Engines.Units)
      val bucketed = config.copy(collection = config.collection.copy(versionsPerDelete = most, pollPause = 20.millis))
      run((ClickHouseEngine.resource(bucketed).evalTap(_.createTables(Nil)), engine(db)).tupled.use { (first, second) =>
        for {
          // A unit of today above the floor: its row and its header stay.
          _ <- first.write(_.put(row("late", "a", "1")))
          before <- IO.blocking((floor to floor + 1).map(head => state(db, head)))
          below <- IO.blocking(state(db, floor - 5))
          done <- first.collect(Nil)
          again <- first.collect(Nil)
          other <- second.collect(Nil)
          next <- first.write { unit => unit.put(row("late", "b", "2")); unit.head }
        } yield {
          assertEquals((done.head, done.floorBefore, done.floorAfter, done.horizon, done.floorConflicts), (floor + 1, 0L, floor, 10.minutes, 0))
          assertEquals((done.superseded, done.tombstones, done.headers, done.staged, done.ended, done.unfinished), (superseded, tombstones, floor - 1, Map.empty[String, Long], Nil, Nil))
          assert(superseded.values.sum > 20 && tombstones.values.sum > 3, "the log has too little to remove")
          assertEquals(held(db), (kept ++ Vector((floor + 1, "late", "a", false), (floor + 3, "late", "b", false))).sortBy(found => (found._2, found._3, found._1)))
          assertEquals((floor to floor + 1).map(head => state(db, head)), before, "a state from the floor on changed")
          assertNotEquals(state(db, floor - 5), below, "a state below the floor is not kept, which is why the floor is where it is")
          // The log begins at the floor; the floor's unit is the slot after the late one.
          assertEquals(headers(db), Vector((floor, floor - 1, 0L), (floor + 1, floor, 0L), (floor + 2, floor + 1, 0L), (floor + 3, floor + 2, 0L)))
          assertEquals(Planted.floor(db), Some((floor, Horizon, Staging.toString, "2")))
          assertEquals(next, floor + 2)
          List(again, other).foreach { pass =>
            assertEquals((pass.floorBefore, pass.floorAfter, pass.removed, pass.ended, pass.unfinished), (floor, floor, 0L, Nil, Nil))
          }
          assert(done.line.startsWith(s"head=${floor + 1} floor=0..$floor horizon-ms=600000 conflicts=0 superseded=["), done.line)
        }
      })
    }
  }

  // Why the deletes are two, in this order (the design's 3.2). A statement removes part after part, so at any moment
  // any of the rows it names may be gone and the others still there. Each delete of a pass is applied here to one
  // slot's rows at a time, the newest slot first, which is the worst order for a delete: the delete of a key goes
  // before its older versions. With the rule as one statement ("everything at or below the floor but the newest live
  // version of a key") the first step returns `a` and `d` to every reader.
  store.test("whichever of the rows a delete of a pass names are gone, no state from the floor on changes: a delete of a row is named only once it is alone") { db =>
    val log = new Planted(db)
    log.unit(put("item", "a", "a1"), put("item", "b", "b1"), put("item", "e", "e1"))
    log.unit(put("item", "b", "b2"), gone("item", "c"), put("item", "d", "d2"))
    log.unit(gone("item", "a"), put("item", "b", "b3"), gone("item", "d"))
    val floor = log.head
    val all = Collecting.Bucket(0, 1)
    val right = state(db, floor)
    assertEquals(right, Vector(("item", "b", "b3"), ("item", "e", "e1")))
    def partly(condition: String, slot: Long): Unit = direct(db, s"ALTER TABLE control DELETE WHERE ($condition) AND seq = $slot", List("floor" -> Parameter.Whole(floor)))
    // The deletes left alone, asked before the superseded versions went: only `c`, which has no other version.
    (floor to 1L by -1).foreach { slot =>
      partly(Collecting.lone(all), slot)
      assertEquals(state(db, floor), right, s"the deletes left alone, slot $slot")
    }
    assertEquals(held(db).filter(_._4), Vector((3L, "item", "a", true), (3L, "item", "d", true)))
    (floor to 1L by -1).foreach { slot =>
      partly(Collecting.superseded(all), slot)
      assertEquals(state(db, floor), right, s"the superseded versions, slot $slot")
    }
    assertEquals(held(db), Vector((3L, "item", "a", true), (3L, "item", "b", false), (3L, "item", "d", true), (1L, "item", "e", false)))
    (floor to 1L by -1).foreach { slot =>
      partly(Collecting.lone(all), slot)
      assertEquals(state(db, floor), right, s"the deletes left alone afterwards, slot $slot")
    }
    assertEquals(held(db), Vector((3L, "item", "b", false), (1L, "item", "e", false)))
  }

  // Experiment 03c: readers and a writer beside a pass. The log is the arrangement in which the one-statement rule
  // showed a reader a deleted row in every run of slice X1a's experiment: a large part with the old versions and a
  // small one with their deletes, so that the small part is rewritten long before the large one.
  store.test("readers and a writer beside a pass: every read is of its unit's one state, no deleted row comes back, and every unit that committed is in its slot") { db =>
    val (rows, deleted) = (300000, 1000)
    val log = new Planted(db)
    log.generated("row", rows, deleted = false, "b" * 100)
    log.generated("row", deleted, deleted = true, "")
    log.unit(put("row", "last", "1"))
    val floor = log.head
    val live = (rows - deleted + 1).toLong
    val Rows = SnapshotQuery("SELECT count() AS live FROM held", List(SnapshotTable("held", "row", "")), Nil)
    val stop = new AtomicBoolean(false)
    val (reads, during, passing) = (new AtomicInteger, new AtomicInteger, new AtomicBoolean(false))
    val wrong = new ConcurrentLinkedQueue[String]
    val committed = new ConcurrentLinkedQueue[(String, Long)]
    run(engine(db).use { engine =>
      def seen(): Unit = { reads.incrementAndGet(); if (passing.get) during.incrementAndGet(); () }
      /** A key whose delete is in the small part and whose old version in the large one, another at each read. */
      def points(reader: Int): IO[Unit] = {
        def loop(number: Int): IO[Unit] = IO(stop.get).ifM(IO.unit, engine.read { unit =>
          val key = numbered((reader * 331 + number * 7) % deleted)
          (key, unit.get("row", key).map(_.body.length), unit.get("row", numbered(deleted + number % 1000)).map(_.body.length))
        }.flatMap { case (key, gone, there) =>
          IO { seen(); if (gone.nonEmpty) wrong.add(s"the deleted row $key was read"); if (there != Some(100)) wrong.add(s"a row that is there was read as $there"); () }
        } *> loop(number + 1))
        loop(0)
      }
      def states: IO[Unit] = IO(stop.get).ifM(IO.unit, engine.read(unit => (unit.head, unit.select(Rows)(_.whole("live")))).flatMap { (head, counted) =>
        IO { seen(); if (counted != Vector(live)) wrong.add(s"$counted rows at head $head, not $live"); () }
      } *> states)
      def writer(number: Int): IO[Unit] = IO(stop.get).ifM(IO.unit,
        engine.write { unit => unit.put(row("late", s"w$number", "x")); unit.head + 1 }.flatMap(slot => IO { committed.add(s"w$number" -> slot); () }) *> writer(number + 1))
      for {
        fibers <- (List(points(0), points(1), states, writer(0))).traverse(_.start)
        _ <- IO.sleep(300.millis) *> IO(passing.set(true))
        done <- engine.collect(Nil)
        _ <- IO(passing.set(false)) *> IO.sleep(300.millis) *> IO(stop.set(true))
        _ <- fibers.traverse_(_.joinWithNever)
      } yield {
        assertEquals(wrong.asScala.toList.distinct, Nil, s"of ${reads.get} reads")
        assert(during.get >= 3, s"only ${during.get} reads ran beside the pass: the case showed nothing")
        assertEquals((done.floorAfter, done.superseded, done.tombstones, done.headers, done.ended, done.unfinished),
          (floor, Map("row" -> deleted.toLong), Map("row" -> deleted.toLong), floor - 1, Nil, Nil))
        val units = committed.asScala.toVector
        assert(units.nonEmpty, "no unit committed beside the pass")
        assertEquals(db.rows("SELECT key, seq FROM control WHERE kind = 'late' ORDER BY seq").map(found => found.text("key") -> found.whole("seq")), units.sortBy(_._2))
        assertEquals(count(db, "control WHERE kind = 'row'"), live)
        println(s"CollectionSuite: beside a pass of ${done.controlTime.toMillis} ms: ${reads.get} reads, ${during.get} of them while it ran, none wrong; ${units.size} units committed")
      }
    })
  }

  // Experiment 03b: the server killed while a delete of a pass runs, at each of its deletes; and a statement of a
  // pass lost before it reached the server. The next pass goes on, and ends where an uninterrupted one ends.
  private val Alter = "ALTER TABLE control DELETE WHERE "
  private val steps: List[(String, WireCall => Boolean)] = List(
    "the delete of the superseded versions" -> (call => call.text.startsWith(Alter) && call.text.contains("arrayPopBack")),
    "the delete of the deletes left alone" -> (call => call.text.startsWith(Alter) && call.text.contains("HAVING count() = 1")),
    "the delete of the headers" -> (call => call.text.startsWith(Alter) && call.text.contains("key < {below:String}")),
    "a look at the unfinished deletes" -> (call => call.text.startsWith("SELECT count() AS unfinished") && call.parameter("param_table").contains("control")))
  for ((step, matches) <- steps; (how, kill) <- List("the server is killed when it has taken the statement" -> true, "the statement is lost on its way" -> false)) {
    store.test(s"a pass that ends at $step ($how): every state from the floor on is what it was, and the next pass ends where an uninterrupted one ends") { db =>
      val log = new Planted(db)
      drawn(log, new Random(5), 20)
      val floor = log.head
      val (kept, superseded, tombstones) = Planted.collected(log.versions, floor)
      val right = state(db, floor)
      run(proxied(db).use { (engine, proxy) =>
        for {
          // The second look is the one after the first delete was sent: the delete is running, or has just ended.
          _ <- IO(if (step.startsWith("a look")) proxy.arm(matches, Fault.Pause(new CountDownLatch(1), { val open = new CountDownLatch(1); open.countDown(); open })))
          _ <- IO(proxy.arm(matches, if (kill) Fault.DropAnswer(() => db.server.kill()) else Fault.DropRequest))
          first <- Engines.code(engine.collect(Nil))
          _ <- IO.blocking { if (kill) db.server.start(); assertEquals(state(db, floor), right, "right after the pass ended") }
          second <- engine.collect(Nil)
        } yield {
          assertEquals((first, proxy.unused), (Left("store-unavailable"), 0))
          assertEquals((second.floorBefore, second.floorAfter, second.ended, second.unfinished), (floor, floor, Nil, Nil))
          assertEquals((held(db), state(db, floor)), (kept, right))
          assertEquals(headers(db).map(_._1), Vector(floor, floor + 1), "the floor's header and that of the floor's unit")
          // The second pass saw removed what the first one's delete, which the server went on with, had left.
          assert(second.superseded.forall((kind, rows) => rows <= superseded(kind)) && second.tombstones.forall((kind, rows) => rows <= tombstones(kind)), s"$second")
        }
      })
    }
  }

  // The server killed in the middle of a rewrite. The delete of the superseded versions has to rewrite a part of
  // 300 000 rows, which takes it long enough to be seen at work: the test looks at the server's list beside the pass
  // and kills the server the moment the list shows that delete unfinished. Whether the delete had ended all the same
  // when the kill arrived is told by the part afterwards: the server goes on with the delete by itself when it is
  // back, and the part it then writes is younger than the kill. (The server's clock for a part is in seconds: the
  // test lets a second pass before it starts the server again, so that the two are told apart.)
  store.test("the server is killed while its list shows a delete of a pass unfinished, in the middle of a large part's rewrite: every state from the floor on is what it was, the server goes on with the delete by itself, and the next pass ends where an uninterrupted one ends") { db =>
    val (rows, deleted) = (300000, 1000)
    val log = new Planted(db)
    log.generated("row", rows, deleted = false, "b" * 100)
    log.generated("row", deleted, deleted = true, "")
    log.unit(put("row", "last", "1"))
    val floor = log.head
    val live = (rows - deleted + 1).toLong
    /** The rows of the state at the floor, and the versions the first delete names: the old versions of the deleted keys. */
    def there(): (Long, Long) = (count(db, s"(SELECT key FROM control WHERE kind = 'row' AND seq <= $floor GROUP BY key HAVING argMax(deleted, seq) = 0)"),
      count(db, "control WHERE kind = 'row' AND seq = 1 AND key IN (SELECT key FROM control WHERE kind = 'row' AND deleted = 1)"))
    def seconds(text: String): Long = db.rows(s"SELECT toUnixTimestamp($text) AS at").head.whole("at")
    assertEquals(there(), (live, deleted.toLong))
    run(engine(db).use { engine =>
      for {
        pass <- Engines.code(engine.collect(Nil)).start
        (unfinishedWhenKilled, killedAt) <- IO.blocking {
          val until = System.nanoTime + 15.seconds.toNanos
          var seen = false
          while (!seen && System.nanoTime < until) seen = unfinished(db) > 0
          val at = seconds("now()")
          if (seen) db.server.kill()
          (seen, at)
        }
        first <- pass.joinWithNever
        (atStart, bySelf, rewrittenAt) <- IO.blocking {
          Thread.sleep(1100)
          db.server.start()
          val atStart = there()._1
          // Nobody sends anything: the delete that the list shows is the server's to finish.
          settled(db)
          (atStart, there(), seconds("(SELECT max(modification_time) FROM system.parts WHERE database = currentDatabase() AND table = 'control' AND active AND rows > 100000)"))
        }
        second <- engine.collect(Nil)
      } yield {
        assert(unfinishedWhenKilled, "the server's list never showed the delete unfinished: the case showed nothing")
        assertEquals(first, Left("store-unavailable"))
        assert(rewrittenAt > killedAt, s"the large part was written at $rewrittenAt, not after the kill at $killedAt: the delete had ended before the server was killed, and the case showed nothing")
        assertEquals((atStart, bySelf), (live, (live, 0L)), "the state at the floor right after the restart; and the server went on with the delete by itself")
        assertEquals((second.floorBefore, second.floorAfter, second.ended, second.unfinished), (floor, floor, Nil, Nil))
        // The first delete was the server's to finish; the second pass sent the two after it.
        assertEquals((second.superseded, second.tombstones, second.headers), (Map.empty[String, Long], Map("row" -> deleted.toLong), floor - 1))
        assertEquals((there(), count(db, "control WHERE kind = 'row'"), unfinished(db)), ((live, 0L), live, 0L))
      }
    })
  }

  // The same two endings at the delete of a staged table, which the cases above do not reach: the deletes of
  // `control` have ended by then, and the staged rows of the stages nothing names are the next pass's to remove.
  for ((how, kill) <- List("the server is killed when it has taken the statement" -> true, "the statement is lost on its way" -> false)) {
    store.test(s"a pass that ends at the delete of a staged table ($how): no row of a named stage is lost, and the next pass ends where an uninterrupted one ends") { db =>
      val now = Planted.now(db)
      def old(name: String): String = Stage.id(now - 3 * Staging, name)
      val log = new Planted(db)
      log.unit(Change.Put(Row("head", "a", "", Columns.empty.copy(s1 = old("named")))), Change.Put(Row("head", "b", "", Columns.empty.copy(s1 = old("superseded")))))
      log.unit(Change.Put(Row("head", "b", "", Columns.empty.copy(s1 = old("named-later")))))
      val floor = log.head
      val (kept, _, _) = Planted.collected(log.versions, floor)
      val (named, unnamed) = (List("named", "named-later").map(old), List("superseded", "nothing").map(old))
      val right = state(db, floor)
      run(proxied(db).use { (engine, proxy) =>
        for {
          _ <- engine.createTables(List(Chunks))
          _ <- IO.blocking(plant(db, Chunks, (named ++ unnamed)*))
          _ <- IO(proxy.arm(_.text.startsWith("ALTER TABLE chunks DELETE WHERE "), if (kill) Fault.DropAnswer(() => db.server.kill()) else Fault.DropRequest))
          first <- Engines.code(engine.collect(List(Chunks)))
          between <- IO.blocking { if (kill) db.server.start(); (state(db, floor), named.forall(stagedRows(db, Chunks).contains), count(db, "chunks")) }
          // A pass over staged tables writes: its unit records the stage floor. After a restart it is the first unit
          // of a writer whose registration went with the server, and is refused once, as every such unit is.
          restarted <- if (kill) Engines.code(engine.collect(List(Chunks))) else IO.pure(Left("store-unavailable"))
          second <- engine.collect(List(Chunks))
        } yield {
          assertEquals((first, restarted, proxy.unused), (Left("store-unavailable"), Left("store-unavailable"), 0))
          assertEquals((between._1, between._2), (right, true), "right after the pass ended")
          // The delete was the server's to go on with, or was never taken: the rows it names are gone by the end of the second pass.
          assert(between._3 == (named.size + unnamed.size) * 3L || between._3 == named.size * 3L, s"${between._3} staged rows")
          assertEquals((second.floorBefore, second.floorAfter, second.ended, second.unfinished), (floor, floor, Nil, Nil))
          assert(second.staged.getOrElse("chunks", 0L) <= unnamed.size * 3L, s"$second")
          if (!kill) assertEquals(second.staged, Map("chunks" -> unnamed.size * 3L), "the delete never reached the server: the second pass sent it")
          assertEquals((stagedRows(db, Chunks), count(db, "chunks"), unfinished(db, "chunks")), (named.sorted.toVector, named.size * 3L, 0L))
          assertEquals((held(db), state(db, floor)), (kept, right))
        }
      })
    }
  }

  store.test("the server is killed after the block of the floor's unit was added and before its answer: the floor is recorded once and the pass goes on when the server is back") { db =>
    val log = new Planted(db)
    drawn(log, new Random(6), 12)
    val floor = log.head
    val (kept, superseded, tombstones) = Planted.collected(log.versions, floor)
    run(proxied(db).use { (engine, proxy) =>
      val killed = new CountDownLatch(1)
      for {
        _ <- engine.write(_ => ())
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { db.server.kill(); killed.countDown() })))
        pass <- engine.collect(Nil).start
        _ <- IO.blocking { await(killed); db.server.start() }
        done <- pass.joinWithNever
      } yield {
        assertEquals((done.floorBefore, done.floorAfter, done.superseded, done.tombstones, done.headers), (0L, floor, superseded, tombstones, floor - 1))
        assertEquals((held(db), headers(db)), (kept, Vector((floor, floor - 1, 0L), (floor + 1, floor, 0L))))
        assertEquals(count(db, s"control WHERE kind = '${Rows.FloorKind}'"), 1L)
      }
    })
  }

  store.test("two passes at once, of two engines: their floors are one, each removes what the other left, and the log is as after one pass") { db =>
    val log = new Planted(db)
    drawn(log, new Random(7), 30)
    val floor = log.head
    val (kept, superseded, tombstones) = Planted.collected(log.versions, floor)
    val right = state(db, floor)
    run((engine(db), engine(db)).tupled.use { (one, other) =>
      (one.collect(Nil), other.collect(Nil)).parTupled.map { (first, second) =>
        assertEquals((first.floorAfter, second.floorAfter, first.ended ++ second.ended, first.unfinished ++ second.unfinished), (floor, floor, Nil, Nil))
        assertEquals(Set(first.floorBefore, second.floorBefore).subsetOf(Set(0L, floor)), true)
        assertEquals((held(db), state(db, floor)), (kept, right))
        // Each saw removed no more than there was, and between them all of it.
        List(first, second).foreach(pass => assert(pass.superseded.forall((kind, rows) => rows <= superseded(kind)) && pass.headers <= floor - 1, s"$pass"))
        assert(superseded.forall((kind, rows) => first.superseded.getOrElse(kind, 0L) + second.superseded.getOrElse(kind, 0L) >= rows), s"$first $second")
        assert(tombstones.forall((kind, rows) => first.tombstones.getOrElse(kind, 0L) + second.tombstones.getOrElse(kind, 0L) >= rows), s"$first $second")
        assertEquals(count(db, s"control WHERE kind = '${Rows.FloorKind}'"), 1L, "one floor row: the unit of the second pass found the floor recorded")
        assertEquals(headers(db).map(_._1), Vector(floor, floor + 1))
      }
    })
  }

  // Right after a pass, while the server still holds the part that the pass's deletes left: about half a minute
  // later the server drops a part that holds no row, and the tokens of its blocks come free (the README's "What is
  // safe"; .local/storage-ports/evidence/engine-collection/round6/token_after_emptied_part.py). The title says more
  // than the case holds.
  store.test("a block for a slot whose header and rows a pass removed is refused by the server's check of the head; and the slot's token stays used: sent while the table is without the check, the block is dropped") { db =>
    val log = new Planted(db)
    log.unit(put("item", "a", "1"))
    log.unit(put("item", "a", "2"))
    log.unit(put("item", "a", "3"))
    run(engine(db).use { engine =>
      for {
        done <- engine.collect(Nil)
        _ <- IO.blocking {
          assertEquals((done.floorAfter, count(db, "control WHERE seq = 2")), (3L, 0L))
          // Another writer's block for the emptied slot, stamped now: the check of the head refuses it, and without
          // the check nothing but the token stands against it. (It was sent to the table as it was, and dropped.)
          def late: Statement = Statements.commit(2, Rows.block(Header(2, 1, "late", void = false, log.writer, Planted.now(db), Rows.Forever), Vector(put("item", "late", "x"))))
          assertEquals(db.direct.execute(late), Answer.Refused(ControlTable.FollowsHead))
          ServerSuite.done(Planted.unchecked(db)(db.direct.execute(late)))
        }
        next <- engine.write { unit => unit.put(row("item", "b", "1")); unit.head }
      } yield assertEquals((count(db, "control WHERE seq = 2"), count(db, "control WHERE key = 'late'"), next), (0L, 0L, 4L))
    })
  }

  store.test("a writer that was last here below a floor another engine then recorded checks its chain from that floor, and commits") { db =>
    val log = new Planted(db)
    (1 to 4).foreach(number => log.unit(put("item", "a", number.toString)))
    run((engine(db), engine(db)).tupled.use { (idle, collecting) =>
      for {
        // The idle writer has checked the chain up to slot 4; then the log grows without it, and is collected.
        seen <- idle.write(_.head)
        _ <- IO.blocking((5 to 9).foreach(number => log.unit(put("item", "a", number.toString))))
        done <- collecting.collect(Nil)
        next <- idle.write { unit => unit.put(row("item", "b", "1")); (unit.head, unit.get("item", "a").map(_.body)) }
        again <- idle.write { unit => unit.put(row("item", "b", "2")); unit.head }
      } yield {
        assertEquals((seen, done.floorAfter, done.headers), (4L, 9L, 8L))
        // Slot 10 is the floor's unit.
        assertEquals((next, again), ((10L, Some("9")), 11L))
        assertEquals(headers(db).map(_._1), Vector(9L, 10L, 11L, 12L))
      }
    })
  }

  store.test("a void header that lands below the floor after a pass stops no writer, fresh or not, and the next pass of an engine that has not looked there removes it") { db =>
    val log = new Planted(db)
    (1 to 5).foreach(number => log.unit(put("item", "a", number.toString)))
    run((engine(db), engine(db)).tupled.use { (first, fresh) =>
      for {
        done <- first.collect(Nil)
        // The void header of a close whose slot's token the server no longer holds: stamped now, under a token of its
        // own, and sent while the table is without the check of the head, as one that the server had judged while
        // its slot followed the head and publishes only now (the check refuses one that it judges now).
        _ <- IO.blocking(Planted.unchecked(db)(ServerSuite.done(db.direct.execute(Statements.commit(2, Rows.block(Header(2, 1, "late/void", void = true, log.writer, Planted.now(db), Rows.Forever), Vector.empty))
          .copy(settings = List("insert_deduplication_token" -> "a-token-the-server-forgot"))))))
        _ <- IO.blocking(assertEquals(headers(db).map(_._1), Vector(2L, 5L, 6L)))
        one <- first.write { unit => unit.put(row("item", "b", "1")); unit.head }
        other <- fresh.write { unit => unit.put(row("item", "b", "2")); unit.head }
        same <- first.collect(Nil)
        removed <- fresh.collect(Nil)
      } yield {
        assertEquals((done.floorAfter, one, other), (5L, 6L, 7L))
        assertEquals((same.removed, removed.headers, removed.floorAfter), (0L, 1L, 5L), "the engine that saw the floor settled does not look again; another one does")
        assertEquals(headers(db).map(_._1), Vector(5L, 6L, 7L, 8L))
      }
    })
  }

  // Experiment 03d. The server cannot finish a delete (memory for its set, space for the rewrite): a condition that
  // throws stands for it. Every later delete of the table waits behind it.
  store.test("a delete of an earlier pass that the server cannot finish: the pass ends it and says so, and removes nothing of the table; the next pass removes everything") { db =>
    val log = new Planted(db)
    drawn(log, new Random(8), 20)
    val floor = log.head
    val (kept, superseded, tombstones) = Planted.collected(log.versions, floor)
    ServerSuite.done(db.direct.execute(Statement("ALTER TABLE control DELETE WHERE seq = 3 AND throwIf(kind != 'commit', 'this delete cannot be finished') = 0", Nil, List("mutations_sync" -> "0"), Payload.Alone)))
    while (count(db, "system.mutations WHERE database = currentDatabase() AND NOT is_done AND latest_fail_reason != ''") == 0) Thread.sleep(20)
    run(ClickHouseEngine.resource(patient(db)).evalTap(_.createTables(Nil)).use { engine =>
      for {
        first <- engine.collect(Nil)
        left <- IO.blocking((unfinished(db), held(db).size))
        second <- engine.collect(Nil)
      } yield {
        assertEquals((first.floorAfter, first.ended, first.unfinished, first.removed), (floor, List(Collected.Ended("control", Some(395))), Nil, 0L))
        assertEquals(left, (0L, log.versions.size), "the failed delete is ended and nothing was removed")
        assertEquals((second.superseded, second.tombstones, second.headers, second.ended), (superseded, tombstones, floor - 1, Nil))
        assertEquals(held(db), kept)
      }
    })
  }

  private val Chunks = StagedTable("chunks", List(StagedColumn.Text("body")), List(StageNames.s1("head"), StageNames.a1("pub"), StageNames.bodyField("acc", "stage")))
  private val Loose = StagedTable("loose", List(StagedColumn.Text("body")))
  private def stagedRows(db: TestDatabase, table: StagedTable): Vector[String] = db.rows(s"SELECT DISTINCT stage FROM ${table.name} ORDER BY stage").map(_.text("stage"))
  private def plant(db: TestDatabase, table: StagedTable, stages: String*): Unit =
    direct(db, s"INSERT INTO ${table.name} SELECT 'ns', 'source', stage, number, 'b' FROM (SELECT arrayJoin([${stages.map("'" + _ + "'").mkString(", ")}]) AS stage) AS stages, numbers(3) AS rows")

  store.test("staged rows: a pass removes the rows of old stages that no version left in `control` names by a declaration, and of no other stage; a table without a declaration is left alone") { db =>
    val now = Planted.now(db)
    def old(name: String): String = Stage.id(now - 3 * Staging, name)
    val young = Stage.id(now - Staging, "young")
    val before = "0d9c2f3e-6a51-4e0b-9d0a-3f2b8c1d7e55"
    val log = new Planted(db)
    log.unit(Change.Put(Row("head", "a", "", Columns.empty.copy(s1 = old("by-s1")))), Change.Put(Row("pub", "a", "", Columns.empty.copy(a1 = Vector(old("by-a1"), old("by-a1-too"))))),
      Change.Put(Row("acc", "a", s"""{"stage":"${old("by-body")}","ordinals":[1]}""", Columns.empty)), Change.Put(Row("head", "b", "", Columns.empty.copy(s1 = old("superseded")))),
      Change.Put(Row("head", "c", "", Columns.empty.copy(s1 = old("deleted")))), Change.Put(Row("other", "a", "", Columns.empty.copy(s1 = old("by-no-declaration")))))
    log.unit(Change.Put(Row("head", "b", "", Columns.empty.copy(s1 = old("by-s1-later")))), gone("head", "c"))
    val floor = log.head
    run(ClickHouseEngine.resource(Engines.config(db, Engines.Units)).evalTap(_.createTables(List(Chunks, Loose))).use { engine =>
      val tables = List(Chunks, Loose)
      for {
        // A row of today, above the floor, names a stage too.
        _ <- engine.write(_.put(Row("head", "d", "", Columns.empty.copy(s1 = old("above-the-floor")))))
        named = List("by-s1", "by-a1", "by-a1-too", "by-body", "by-s1-later", "above-the-floor").map(old)
        unnamed = List("superseded", "deleted", "by-no-declaration", "nothing").map(old)
        _ <- IO.blocking { plant(db, Chunks, (named ++ unnamed ++ List(young, before))*); plant(db, Loose, old("nothing"), before) }
        done <- engine.collect(tables)
        again <- engine.collect(tables)
      } yield {
        assertEquals((done.floorAfter, done.staged, done.ended, done.unfinished), (floor, Map("chunks" -> 12L), Nil, Nil))
        // The stage of today's clock is not old, and the one without a clock is of an engine before collection.
        assertEquals(stagedRows(db, Chunks), (named ++ List(young, before)).sorted.toVector)
        assertEquals(count(db, "chunks"), (named.size + 2) * 3L)
        assertEquals(stagedRows(db, Loose), List(old("nothing"), before).sorted.toVector)
        assertEquals((again.removed, again.staged), (0L, Map.empty[String, Long]))
      }
    })
  }

  // Real time against the server's clock, with short horizons: a stage is recorded within two seconds of its opening
  // and its rows are a pass's to remove four seconds after it.
  store.test("a stage is recorded while it is young, also while a pass runs, and not once it is older than the staging horizon; a pass removes only the stages nothing named in time") { db =>
    val config = Engines.collecting(db, 1.second, 2.seconds, 2.seconds)
    val table = StagedTable("chunks", List(StagedColumn.Text("body")), List(StageNames.s1("head")))
    val rows = List(StagedRow(0, List(StagedValue.Text("b"))))
    run(ClickHouseEngine.resource(config).evalTap(_.createTables(List(table))).use { engine =>
      def open: IO[Stage] = engine.staging { staging => val stage = staging.open(table, "ns", "source"); stage.insert(rows); stage }
      def record(key: String, stage: Stage): IO[String] = engine.write { unit => val id = unit.record(stage); unit.put(Row("head", key, "", Columns.empty.copy(s1 = id))); id }
      for {
        recorded <- open.flatMap(record("a", _))
        forgotten <- open
        late <- open
        _ <- IO.sleep(2300.millis)
        refused <- engine.write { unit => (intercept[StageTooOld](unit.record(late)), intercept[IllegalArgumentException](late.insert(rows)).getMessage) }
        _ <- IO.sleep(2000.millis)
        // Old enough now. A stage of this moment is recorded while the pass runs.
        beside <- open
        both <- (engine.collect(List(table)), record("b", beside)).parTupled
        read <- engine.read(unit => List(recorded, both._2).map(id => unit.staged(table, "ns", "source", id, 0, 10).size))
      } yield {
        assert(refused._1.age > 2.seconds && refused._1.most == 2.seconds, s"${refused._1.age}")
        assertEquals(refused._2, "requirement failed: the stage takes no more rows", "a stage that was refused is spent")
        assertEquals((both._1.staged, both._1.ended), (Map("chunks" -> 2L), Nil), "the rows of the two stages that nothing named")
        assertEquals(stagedRows(db, table), Vector(recorded, both._2).sorted)
        assertEquals(read, List(1, 1))
        assert(List(recorded, forgotten.id, late.id, both._2).forall(_.matches("[0-9]{13}-[0-9a-f-]{36}")), "a stage id begins with the server's clock")
      }
    })
  }

  private val Staged = StagedTable("chunks", List(StagedColumn.Text("body")), List(StageNames.s1("head")))
  private def filled(engine: ClickHouseEngine): IO[Stage] =
    engine.staging { staging => val stage = staging.open(Staged, "ns", "source"); stage.insert(List(StagedRow(0, List(StagedValue.Text("b"))))); stage }
  private def stageFloor(db: TestDatabase): Option[(Long, String)] =
    db.rows(s"SELECT n1, s2 FROM control WHERE kind = '${Rows.FloorKind}' ORDER BY seq DESC LIMIT 1").headOption.map(found => (found.whole("n1"), found.text("s2")))

  // The stage floor a pass chooses. `record` admits a stage up to the staging horizon after its opening, and the
  // block of the unit that recorded it lands for the table's stale bound after that unit's opening read, whatever
  // the engine's units last: so the pass puts its stage floor the staging horizon and the longer of the staging
  // horizon and that bound behind its stamp. (At twice the staging horizon alone, eight seconds here beside
  // production's table, a pass took a stage that a block still on its way named: the second review of the combined
  // slice, `failing-first-1-staged-before-commit.log` of round 8. That the choice no longer decides what is safe is
  // the two cases below.)
  store.test("the stage floor a pass chooses beside a table whose stale bound is longer than its staging horizon is the two together behind its stamp: a stage that nothing names is taken when it is older than that, and left when it is older than twice the staging horizon only") { db =>
    // Production's table, whose bound is 60 s, under an engine of two-second units and a staging horizon of four.
    new Planted(db)
    val now = Planted.now(db)
    val (old, younger) = (Stage.id(now - 70000, "older-than-both"), Stage.id(now - 50000, "within-the-bound"))
    run(ClickHouseEngine.resource(Engines.collecting(db, 2.seconds, 120.seconds, 4.seconds)).use { engine =>
      for {
        _ <- engine.createTables(List(Staged))
        _ <- IO.blocking(plant(db, Staged, old, younger))
        done <- engine.collect(List(Staged))
        after <- IO.blocking(Planted.now(db))
      } yield {
        assertEquals((done.floorAfter, done.staged, done.ended, done.unfinished), (0L, Map("chunks" -> 3L), Nil, Nil))
        assertEquals(stagedRows(db, Staged), Vector(younger))
        assert(stageFloor(db).exists((slot, stages) => slot == 0L && stages.toLongOption.exists(floor => floor >= now - 64000 && floor <= after - 64000)), s"${stageFloor(db)} against $now")
      }
    })
  }

  // The first review's A2 on the stage floor's branch: nothing a pass reported showed the stage floor it recorded.
  store.test("a pass tells the stage floor it removed staged rows below, in its report and in its line for a log: the one its unit recorded, and for a pass over no staged table the one that is recorded") { db =>
    new Planted(db)
    val old = Stage.id(Planted.now(db) - 3 * Staging, "long-unnamed")
    run(engine(db).use { engine =>
      for {
        _ <- engine.createTables(List(Staged))
        none <- engine.collect(Nil)
        _ <- IO.blocking(plant(db, Staged, old))
        done <- engine.collect(List(Staged))
        recorded <- IO.blocking(stageFloor(db).flatMap(_._2.toLongOption).getOrElse(fail("no stage floor was recorded")))
        again <- engine.collect(Nil)
      } yield {
        assertEquals(done.staged, Map("chunks" -> 3L))
        assertEquals((none.stageFloor, done.stageFloor, again.stageFloor), (0L, recorded, recorded))
        assert(none.line.contains(" stage-floor=0 "), none.line)
        assert(done.line.contains(s" stage-floor=$recorded ") && again.line.contains(s" stage-floor=$recorded "), s"${done.line}; ${again.line}")
      }
    })
  }

  // The two schedules of the second review of X1a-E-3, which no choice of a cutoff by the clock closes. What closes
  // them is the chain: a pass records a stage floor in a unit of its own before it decides what nothing names, and a
  // unit that records a stage whose age passes reads the stage floor of its own head.
  // Staging horizons that disagree: a collector that takes a stage after four seconds beside a writer that records
  // one for thirty. Both are configurations the engine admits, the log is empty, no floor row is there, and the
  // writer was open before the first pass ran.
  store.test("a stage whose rows a pass has taken is not recorded afterwards, whatever the staging horizons of the two engines: the pass records a stage floor in a unit of its own before it looks at a staged row, on a store without a floor row as well, and a writer that was open before reads it where it records") { db =>
    val wire = new RecordingWire(db.wire())
    val engines = for {
      writer <- ClickHouseEngine.resource(Engines.collecting(db, 1.second, 2.seconds, 30.seconds)).evalTap(_.createTables(List(Staged)))
      collector <- ClickHouseEngine.over(wire, Engines.collecting(db, 1.second, 2.seconds, 2.seconds), Pace.system).evalTap(_.createTables(List(Staged)))
    } yield (writer, collector)
    run(engines.use { (writer, collector) =>
      def naming(key: String, stage: Stage): IO[Either[Throwable, String]] =
        writer.write { unit => scala.util.Try(unit.record(stage)).toEither.map { id => unit.put(Row("head", key, "", Columns.empty.copy(s1 = id))); id } }
      def rowsNamed(key: String): IO[Option[Int]] = writer.read(unit => unit.get("head", key).map(named => unit.staged(Staged, "ns", "source", named.columns.s1, 0, 10).size))
      for {
        stage <- filled(writer)
        _ <- IO.blocking(while (Planted.now(db) - stage.opened < 4300) Thread.sleep(50))
        from <- IO(wire.requests.size)
        done <- collector.collect(List(Staged))
        recorded <- naming("a", stage)
        named <- rowsNamed("a")
        // A stage of this moment is recorded as ever, by the writer that has now read a stage floor.
        young <- filled(writer).flatMap(naming("b", _))
        youngRows <- rowsNamed("b")
      } yield {
        assertEquals((done.staged, done.floorAfter), (Map("chunks" -> 1L), 0L))
        assertEquals((recorded.left.map(_.getClass.getSimpleName), named), (Left("StageTooOld"), None), "the writer refuses the stage that the pass took, and no row names it")
        assertEquals((young.isRight, youngRows), (true, Some(1)))
        // The floor row of a store whose log has no header to begin at: slot 0, and the stage floor.
        assert(stageFloor(db).exists((slot, stages) => slot == 0L && stages.toLongOption.exists(floor => floor > stage.opened && floor < Planted.now(db))), s"${stageFloor(db)}")
        // The pass's unit, which records the stage floor, is committed before the pass asks for a staged row.
        val sent = wire.requests.drop(from).map(request => request.query.collectFirst { case ("query", text) => text }.getOrElse(new String(request.body, java.nio.charset.StandardCharsets.UTF_8)))
        val (block, first) = (sent.indexWhere(_.startsWith("INSERT INTO control")), sent.indexWhere(text => text.contains("FROM chunks") || text.startsWith("ALTER TABLE chunks")))
        assert(block >= 0 && first > block + 1, s"the block at $block, the first statement over the staged table at $first: $sent")
      }
    })
  }

  // A block that the server judged in time and published late: the stage's unit opened while the stage was young,
  // and its block becomes visible only after a pass has found the stage unnamed and old. The block waits inside the
  // server without its last bytes, and is completed while the table is without its check of the head and its bounds
  // on a block's age, as one that had passed them when it was judged.
  store.test("a block that names a stage and becomes visible only after a pass took the stage's rows does not land: the pass's unit holds the slot after the head that the stage's unit read, and the block is dropped under that slot's token") { db =>
    val config = Engines.collecting(db, 1.second, 2.seconds, 2.seconds)
    val (held, parked, gate) = (new Held, new CountDownLatch(1), new CountDownLatch(1))
    run(Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri))).use { proxy =>
      for {
        opened <- ClickHouseEngine.over(db.wire(proxy.uri), config, Pace.system).allocated
        (recording, close) = opened
        _ <- recording.createTables(List(Staged))
        stage <- filled(recording)
        // The unit's block is taken by the server without its end; the repeat waits, and the engine closes: no other is sent.
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.Hold(held)); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        unit <- Engines.code(recording.write(unit => unit.put(Row("head", "a", "", Columns.empty.copy(s1 = unit.record(stage)))))).start
        _ <- IO.blocking { await(held.arrived); await(parked) }
        _ <- close
        told <- unit.joinWithNever
        _ <- IO.blocking(while (Planted.now(db) - stage.opened < 4300) Thread.sleep(50))
        done <- ClickHouseEngine.resource(config).use(engine => engine.createTables(List(Staged)) *> engine.collect(List(Staged)))
        answer <- IO.blocking(Planted.unfenced(db, 1)(held.release()))
        _ <- IO(gate.countDown())
        named <- ClickHouseEngine.resource(config).use(_.read(unit => unit.get("head", "a").map(row => unit.staged(Staged, "ns", "source", row.columns.s1, 0, 10).size)))
      } yield {
        assertEquals((told, answer.takeWhile(_ != '\r')), (Left("outcome-unknown"), "HTTP/1.1 200 OK"), "the server took the block when it was whole")
        assertEquals(done.staged, Map("chunks" -> 1L))
        assertEquals((named, count(db, "control WHERE kind = 'head'"), headers(db).map(_._1)), (None, 0L, Vector(1L)), "the block did not land behind the pass's unit, which holds slot 1")
      }
    })
  }

  // The same block where the server judges it only after the pass (the governor's item B of slice X7). The stage
  // floor's argument rests on a block landing only directly after the head its unit read. Until the server checked
  // the head, a block that it judged after the head had moved was kept out by the token of its slot while the server
  // retained it and by `not_stale` afterwards, which is the clock. Here neither stands: the token of the block's
  // slot has left a window of three entries, and the block is judged while the table is without its two bounds
  // against the clock, as under a clock that was set back far enough for them to admit it. (It landed, and its row
  // named a stage without rows.) The server's check of the head refuses it at its judgement.
  store.test("a block that names a stage and is judged only after a pass took the stage's rows is refused by the server's check of the head, also where the server has forgotten the token of its slot and its clock was set back so that the table's bounds admit the block: no row names the removed stage") { db =>
    val config = Engines.collecting(db, 1.second, 2.seconds, 2.seconds)
    val window = 3
    val (held, parked, gate) = (new Held, new CountDownLatch(1), new CountDownLatch(1))
    run(Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri))).use { proxy =>
      for {
        opened <- ClickHouseEngine.over(db.wire(proxy.uri), config, Pace.system, window).allocated
        (recording, close) = opened
        _ <- recording.createTables(List(Staged))
        stage <- filled(recording)
        // The unit's block is taken by the server without its end; the repeat waits, and the engine closes: no other is sent.
        _ <- IO { proxy.arm(FaultProxy.commit, Fault.Hold(held)); proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        unit <- Engines.code(recording.write(unit => unit.put(Row("head", "a", "", Columns.empty.copy(s1 = unit.record(stage)))))).start
        _ <- IO.blocking { await(held.arrived); await(parked) }
        _ <- close
        told <- unit.joinWithNever
        _ <- IO.blocking(while (Planted.now(db) - stage.opened < 4300) Thread.sleep(50))
        // The pass's unit takes slot 1, the pass removes the stage's rows, and its engine commits until the token of slot 1 has left the window.
        done <- ClickHouseEngine.over(db.wire(), config, Pace.system, window).use { engine =>
          engine.createTables(List(Staged)) *> engine.collect(List(Staged)).flatTap(_ => (1 to window + 3).toList.traverse_(n => engine.write(_.put(row("item", "b", n.toString)))))
        }
        answer <- IO.blocking {
          db.command(s"ALTER TABLE control DROP CONSTRAINT ${ControlTable.NotStale}, DROP CONSTRAINT ${ControlTable.Lease}")
          try held.release() finally db.command(s"ALTER TABLE control ADD CONSTRAINT ${ControlTable.NotStale} CHECK issued_at >= now64(3) - INTERVAL 1 SECOND, " +
            s"ADD CONSTRAINT ${ControlTable.Lease} CHECK valid_until >= now64(3)")
        }
        _ <- IO(gate.countDown())
      } yield {
        assertEquals((told, done.staged), (Left("outcome-unknown"), Map("chunks" -> 1L)))
        assert(answer.startsWith("HTTP/1.1 500") && answer.contains(s"Constraint `${ControlTable.FollowsHead}`"), s"the block landed: ${answer.take(160)}")
        assertEquals((count(db, "control WHERE kind = 'head'"), headers(db).map(_._1)), (0L, (1L to window + 4L).toVector))
        // The arrangement: nothing but the check stood against the block. Without it the same block lands in slot 1,
        // beside the header of the pass's unit, and its row names the stage whose rows the pass removed.
        val block = proxy.calls.filter(FaultProxy.commit).head.body
        assertEquals(Planted.unfenced(db, 1)(db.direct.execute(Statements.commit(1, block, config.units))), Answer.Done(Vector.empty))
        assertEquals((count(db, "control WHERE kind = 'head'"), count(db, "control WHERE kind = 'commit' AND seq = 1"), count(db, "chunks")), (1L, 2L, 0L))
      }
    })
  }

  // The second review's advisory on the stage floor's branch (`preserve-eligible-delayed-commit-coverage`). The case
  // that the stage floor's cases replaced held a naming block on its way across another engine's pass and saw it
  // land, with its rows read. With the stage floor a pass over staged tables commits a unit, so a block that was on
  // its way across that unit meets it in its slot (the case above). What stays to be seen end to end, under the
  // table's own constraints: a stage recorded in time, by a unit that opened after the pass's unit, is named by a
  // block that lands after the pass has decided what nothing names, and its rows are there. (Recorded at once: the
  // three seconds the earlier case waited before `record` left it a second of its staging horizon.)
  store.test("a stage recorded in time is named by a block that lands after a pass over its table, and its rows are read, under the table's own constraints: the block waits on its way while the pass, whose unit is committed, decides what nothing names; beside it the pass takes a stage older than its stage floor and leaves one within the table's bound") { db =>
    // Production's table, whose bound is 60 s, under engines of two-second units and a staging horizon of four.
    new Planted(db)
    val config = Engines.collecting(db, 2.seconds, 120.seconds, 4.seconds)
    val (parked, gate, reached, go) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
    def proxy: Resource[IO, FaultProxy] = Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri)))
    run((proxy, proxy).tupled.use { (writing, passing) =>
      for {
        opened <- ClickHouseEngine.over(db.wire(writing.uri), config, Pace.system).allocated
        (recording, close) = opened
        _ <- recording.createTables(List(Staged))
        now <- IO.blocking(Planted.now(db))
        (old, younger) = (Stage.id(now - 70000, "older-than-both"), Stage.id(now - 50000, "within-the-bound"))
        _ <- IO.blocking(plant(db, Staged, old, younger))
        stage <- filled(recording)
        // The pass is held at its first statement over the staged table: its unit, which records the stage floor, is committed.
        _ <- IO(passing.arm(_.text.contains("FROM chunks"), Fault.Pause(reached, go)))
        pass <- ClickHouseEngine.over(db.wire(passing.uri), config, Pace.system).use(engine => engine.createTables(List(Staged)) *> engine.collect(List(Staged))).start
        _ <- IO.blocking(await(reached))
        // The unit opens at the pass's unit, reads the stage floor of that head where it records, and its block waits
        // on its way to the server. Its writer sends no other: the engine closes meanwhile.
        _ <- IO(writing.arm(FaultProxy.commit, Fault.Pause(parked, gate)))
        unit <- Engines.code(recording.write(unit => unit.put(Row("head", "a", "", Columns.empty.copy(s1 = unit.record(stage)))))).start
        _ <- IO.blocking(await(parked))
        _ <- close
        told <- unit.joinWithNever
        _ <- IO(go.countDown())
        done <- pass.joinWithNever
        // The block arrives after the pass has ended, well within the minute for which the table takes it.
        _ <- IO.blocking { gate.countDown(); (1 to 200).find { _ => Thread.sleep(50); headers(db).size == 2 } }
        read <- ClickHouseEngine.resource(config).use(_.read(unit => unit.get("head", "a").map(named => unit.staged(Staged, "ns", "source", named.columns.s1, 0, 10).size)))
      } yield {
        assertEquals((told, headers(db).map(_._1)), (Left("outcome-unknown"), Vector(1L, 2L)), "the pass's unit, and after the pass the block that names the stage")
        assertEquals(read, Some(1), "the committed row names a stage whose rows are there")
        assertEquals(stagedRows(db, Staged), Vector(stage.id, younger).sorted)
        assertEquals((done.floorAfter, done.staged, done.ended, done.unfinished), (0L, Map("chunks" -> 3L), Nil, Nil), "the pass took the one stage below its stage floor")
        assert(done.stageFloor > now - 70000 && done.stageFloor <= stage.opened, s"the stage floor ${done.stageFloor} against the stage's clock ${stage.opened}")
      }
    })
  }

  // The meeting point of the reads' floor check and the stage floor (the first review of the floor check's last
  // candidate). The check takes the newest floor as `max(n1)` over the versions of the engine's row, and a pass over
  // staged tables writes that row at every pass, for its stage floor. So no version may carry a lower floor than an
  // earlier one: also where a pass finds a lower candidate than the recorded floor, under a horizon longer than the
  // one the floor was chosen by.
  store.test("no version of the engine's row carries a lower floor than an earlier one: a pass over staged tables writes slot 0 on a log without a header, a pass that moves the floor writes it, and a pass under a longer horizon, whose own candidate is an older header, writes the row again with the recorded floor and a stage floor that did not go back") { db =>
    val log = new Planted(db)
    def versions: Vector[(Long, Long, Long, Long)] = db.rows(s"SELECT seq, n1, n2, s2 FROM control WHERE kind = '${Rows.FloorKind}' ORDER BY seq")
      .map(found => (found.whole("seq"), found.whole("n1"), found.whole("n2"), found.text("s2").toLongOption.getOrElse(0L)))
    def passing(horizon: FiniteDuration): IO[(Collected, Vector[(Long, Long, Long, Long)])] =
      ClickHouseEngine.resource(Engines.collecting(db, Engines.Units.duration, horizon, 1.hour)).use(engine => engine.createTables(List(Staged)) *> engine.collect(List(Staged)).map(_ -> versions))
    run(for {
      empty <- passing(10.minutes)
      // Two units behind the first pass's: one that opened 25 minutes ago and one that opened 12 minutes ago.
      now <- IO.blocking(Planted.now(db))
      _ <- IO.blocking { log.late(2, 1, now - 25 * 60000, put("doc", "a", "first")); log.late(3, 2, now - 12 * 60000, put("doc", "a", "second")) }
      moved <- passing(10.minutes)
      longer <- passing(20.minutes)
      read <- engine(db).use(_.read(unit => (unit.head, unit.get("doc", "a").map(_.body))))
    } yield {
      assertEquals((empty._1.floorAfter, moved._1.floorBefore, moved._1.floorAfter, longer._1.floorBefore, longer._1.floorAfter), (0L, 0L, 3L, 3L, 3L))
      // Every version that was ever seen, by its slot: the three passes' units in slots 1, 4 and 5.
      val seen = (empty._2 ++ moved._2 ++ longer._2).distinct.sortBy(_._1)
      assertEquals(seen.map(version => (version._1, version._2, version._3)), Vector((1L, 0L, 600000L), (4L, 3L, 600000L), (5L, 3L, 1200000L)), "slot, floor and horizon of each version")
      assert(seen.map(_._4).sliding(2).forall(pair => pair.head <= pair.last) && seen.forall(_._4 > 0), s"the stage floors: ${seen.map(_._4)}")
      // The check of a read holds the greatest of them against the unit's head.
      assertEquals(read, (5L, Some("second")))
    })
  }

  // The second review of the combined tree (`staged-pass-can-delete-without-committing-its-floor-unit`). A pass over
  // staged tables wrote the engine's row only where its floor or its stage floor rose. A pass whose own candidates
  // are both older than what is recorded, as a pass of longer horizons has them after one of shorter ones, wrote
  // nothing and removed staged rows all the same, below a stage floor that no unit of its own had committed, though
  // it never lost a slot; and its longer staging horizon was never recorded, so that the passes of the shorter one
  // went on choosing the stage floor by their own.
  store.test("a pass over staged tables commits its unit before it removes a staged row also where neither its floor nor its stage floor is above the recorded one: after a pass of shorter horizons that was stopped between its unit and its staged deletes, a pass of longer horizons writes the engine's row again, with the recorded floors and the longer horizons, and then removes; the next pass of the shorter horizons chooses its stage floor by the recorded staging horizon") { db =>
    val old = Stage.id(Planted.now(db) - 10000, "long-unnamed")
    val wire = new RecordingWire(db.wire())
    val engines = for {
      proxy <- Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri)))
      short <- ClickHouseEngine.over(db.wire(proxy.uri), Engines.collecting(db, 1.second, 2.seconds, 2.seconds), Pace.system).evalTap(_.createTables(List(Staged)))
      long <- ClickHouseEngine.over(wire, Engines.collecting(db, 1.second, 4.seconds, 30.seconds), Pace.system).evalTap(_.createTables(List(Staged)))
    } yield (proxy, short, long)
    /** The newest version of the engine's row: its slot, the floor, the two horizons and the stage floor. */
    def row: Option[(Long, Long, Long, String, String)] = db.rows(s"SELECT seq, n1, n2, s1, s2 FROM control WHERE kind = '${Rows.FloorKind}' ORDER BY seq DESC LIMIT 1").headOption
      .map(found => (found.whole("seq"), found.whole("n1"), found.whole("n2"), found.text("s1"), found.text("s2")))
    run(engines.use { (proxy, short, long) =>
      for {
        _ <- IO.blocking(plant(db, Staged, old))
        // The pass of the shorter horizons is stopped at its first statement over the staged table: its unit is committed.
        _ <- IO(proxy.arm(_.text.contains("FROM chunks"), Fault.DropRequest))
        stopped <- Engines.code(short.collect(List(Staged)))
        recorded <- IO.blocking((row, stagedRows(db, Staged)))
        from <- IO(wire.requests.size)
        done <- long.collect(List(Staged))
        after <- IO.blocking((row, stagedRows(db, Staged)))
        again <- short.collect(List(Staged))
        last <- IO.blocking(row)
      } yield {
        val stageFloor = recorded._1.map(_._5).getOrElse(fail("the stopped pass recorded no floor row"))
        assertEquals((stopped, recorded, proxy.unused), (Left("store-unavailable"), (Some((1L, 0L, 2000L, "2000", stageFloor)), Vector(old)), 0))
        assert(stageFloor.toLongOption.exists(floor => Stage.before(floor) > old), s"the stage floor $stageFloor against $old")
        // The pass of the longer horizons: its own stage floor is a minute behind its stamp and no header is four seconds
        // old, so neither is above what is recorded. Its unit is committed all the same, in slot 2, before it asks for a
        // staged row: the recorded floors, and the longer of the horizons.
        assertEquals(after, (Some((2L, 0L, 4000L, "30000", stageFloor)), Vector.empty))
        assertEquals((done.floorBefore, done.floorAfter, done.staged, done.stageFloor.toString, done.floorConflicts), (0L, 0L, Map("chunks" -> 3L), stageFloor, 0))
        val sent = wire.requests.drop(from).map(request => request.query.collectFirst { case ("query", text) => text }.getOrElse(new String(request.body, java.nio.charset.StandardCharsets.UTF_8)))
        val (block, first) = (sent.indexWhere(_.startsWith("INSERT INTO control")), sent.indexWhere(text => text.contains("FROM chunks") || text.startsWith("ALTER TABLE chunks")))
        assert(block >= 0 && first > block + 1, s"the block at $block, the first statement over the staged table at $first: $sent")
        // The shorter horizons again: the stage floor is chosen by the recorded staging horizon, a minute behind, and
        // is not raised to four seconds behind; the row is written a third time, as it stands.
        assertEquals((last, again.stageFloor.toString), (Some((3L, 0L, 4000L, "30000", stageFloor)), stageFloor))
      }
    })
  }

  // The schedule of the review of the reads' floor check (`observed-step-can-still-strand-a-stage`). An empty log; a
  // unit open at head 0 that records a young stage; the server's clock steps forward; another engine's pass finds the
  // stage old and unnamed, and its slot floor does not move, there being no header to move it to. A pass that took
  // the stage's rows without a unit of its own would leave slot 1 to the open unit's block, which names them. The
  // step is planted: the pass's opening read is answered a stamp three hours ahead, under the server's own head.
  store.test("no stage is removed by a pass that has not committed a unit recording a stage floor above that stage's clock, also where the slot floor does not move: on an empty log, beside a clock that stepped forward, the pass's unit takes slot 1, and the block of the unit that was open at head 0 and names the stage is refused by the server's check of the head") { db =>
    val (held, parked, gate) = (new Held, new CountDownLatch(1), new CountDownLatch(1))
    def through: Resource[IO, (ClickHouseEngine, FaultProxy)] = proxied(db).evalTap((engine, _) => engine.createTables(List(Staged)))
    run((through, through).tupled.use { case ((writer, writing), (collector, passing)) =>
      for {
        stage <- filled(writer)
        // The unit's block is taken by the server without its end, and its repeat waits: the unit stays open at head 0.
        _ <- IO { writing.arm(FaultProxy.commit, Fault.Hold(held)); writing.arm(FaultProxy.commit, Fault.Pause(parked, gate)) }
        unit <- Engines.code(writer.write(unit => unit.put(Row("head", "a", "", Columns.empty.copy(s1 = unit.record(stage)))))).start
        _ <- IO.blocking { await(held.arrived); await(parked) }
        ahead <- IO.blocking(Planted.now(db) + 3 * Staging)
        _ <- IO(passing.arm(FaultProxy.headRead, Fault.Garble(s"""{"head":0,"stamp":$ahead}""" + "\n")))
        done <- collector.collect(List(Staged))
        // The open unit's block is completed, and its repeat let through: both are for slot 1, which the pass's unit
        // holds, and both name head 0, which that unit has moved. (The first was answered 200 and dropped under the
        // slot's token, until the server checked the head.)
        answer <- IO.blocking(held.release())
        _ <- IO(gate.countDown())
        told <- unit.joinWithNever
        // The pass's engine was answered a stamp three hours ahead and reads the server's clock as it is from here
        // on: to that engine the clock went back, and its next unit is its fault ([[ServerClock]]). What the store
        // holds is read through an engine opened anew.
        stepped <- Engines.code(collector.read(_.head))
        named <- engine(db).use(_.read(_.get("head", "a").map(_.columns.s1)))
      } yield {
        assertEquals(stepped, Left("store-fault"), "the engine whose pass read the stepped clock, at its next reading")
        assertEquals((done.floorBefore, done.floorAfter, done.staged, passing.unused), (0L, 0L, Map("chunks" -> 1L), 0))
        assert(stageFloor(db).exists((slot, stages) => slot == 0L && stages.toLongOption.exists(_ > stage.opened)), s"${stageFloor(db)} against ${stage.opened}")
        assertEquals((answer.takeWhile(_ != '\r'), answer.contains(s"Constraint `${ControlTable.FollowsHead}`"), told, named, headers(db).map(_._1)),
          ("HTTP/1.1 500 Internal Server Error", true, Left("conflict-with-writer"), None, Vector(1L)), "of the two blocks for slot 1 the pass's landed, and no row names the stage")
      }
    })
  }

  store.test("a delete of this pass that the server cannot finish is ended and told with the server's code; the tables after it are collected") { db =>
    val now = Planted.now(db)
    // A declaration whose expression throws on one row stands for a set the server cannot build.
    val failing = StagedTable("failing", List(StagedColumn.Text("body")), List(StageNames("head", "if(throwIf(s2 = 'poison', 'cannot be finished') = 0, [s1], [s1])")))
    val after = StagedTable("later", List(StagedColumn.Text("body")), List(StageNames.s1("head")))
    val log = new Planted(db)
    log.unit(Change.Put(Row("head", "a", "", Columns.empty.copy(s1 = Stage.id(now - 3 * Staging, "named")))))
    val behind = for {
      proxy <- Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri)))
      engine <- ClickHouseEngine.over(db.wire(proxy.uri), patient(db), Pace.system).evalTap(_.createTables(List(failing, after)))
    } yield (engine, proxy)
    run(behind.use { (engine, proxy) =>
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      for {
        _ <- IO.blocking(List(failing, after).foreach(plant(db, _, Stage.id(now - 3 * Staging, "named"), Stage.id(now - 3 * Staging, "nothing"))))
        // The pass has counted and sends its delete: the row that fails it arrives before the server takes it.
        _ <- IO(proxy.arm(call => call.text.startsWith("ALTER TABLE failing DELETE"), Fault.Pause(parked, gate)))
        pass <- engine.collect(List(failing, after)).start
        _ <- IO.blocking(await(parked)) *> engine.write(_.put(Row("head", "p", "", Columns.empty.copy(s2 = "poison")))) *> IO(gate.countDown())
        done <- pass.joinWithNever
      } yield {
        assertEquals((done.ended, done.unfinished, done.staged), (List(Collected.Ended("failing", Some(395))), Nil, Map("later" -> 3L)))
        assertEquals((count(db, "failing"), count(db, "later"), unfinished(db, "failing")), (6L, 3L, 0L))
      }
    })
  }

  // The layout version. A floor row is what a collected store is told by; its body is the layout its writer keeps.
  /** A user of the owned server that the administrator makes for one case and drops afterwards. It signs in with a
    * password of its own from a file, as a service's user does, and holds what the case grants it. */
  private final class Restricted(db: TestDatabase) extends AutoCloseable {
    val name: String = "ponygirls_test_user_" + java.util.UUID.randomUUID().toString.replace("-", "")
    private val file = java.nio.file.Files.createTempFile("ponygirls-test-password", "")
    java.nio.file.Files.writeString(file, java.util.UUID.randomUUID().toString + java.util.UUID.randomUUID().toString)
    db.command(s"CREATE USER $name IDENTIFIED WITH sha256_password BY '${java.nio.file.Files.readString(file)}'")
    def grant(privileges: String): Unit = db.command(s"GRANT $privileges TO $name")
    def revoke(privileges: String): Unit = db.command(s"REVOKE $privileges FROM $name")
    val endpoint: Endpoint = db.endpoint.copy(user = name, passwordFile = Some(file))
    def close(): Unit = try db.command(s"DROP USER IF EXISTS $name") finally { java.nio.file.Files.deleteIfExists(file); () }
  }

  // Who can run a pass: a user with ALTER DELETE on `control` and on the staged tables the pass collects, and with
  // SELECT ON system.mutations. A service's own user at the managed provider holds neither (nix/clickhouse/README.md,
  // "The restricted user"). Before this was asked first, such a pass moved the floor in
  // its unit and then failed store-unavailable (497) at its first look at the server's list, or at its first delete.
  store.test("a pass as a user without what its deletes need is refused before it writes anything: the refusal names each missing privilege, no floor is recorded, no slot is taken and no delete is sent; with them the pass runs") { db =>
    val log = new Planted(db)
    drawn(log, new Random(8), 12)
    val floor = log.head
    val (kept, superseded, tombstones) = Planted.collected(log.versions, floor)
    val staged = StagedTable("held_rows", List(StagedColumn.Text("body")), List(StageNames.s1("item")))
    val (onControl, onStaged, listed) = (s"ALTER DELETE ON ${db.name}.control", s"ALTER DELETE ON ${db.name}.held_rows", "SELECT ON system.mutations")
    /** What a refused pass must leave as it was: the recorded floor, the headers, the row versions, the deletes the server ever took. */
    def store(): (Option[(Long, Long, String, String)], Vector[(Long, Long, Long)], Int, Long) =
      (Planted.floor(db), headers(db), held(db).size, count(db, "system.mutations WHERE database = currentDatabase()"))
    val user = new Restricted(db)
    try {
      // The five privileges of a service's user at the managed provider.
      user.grant(s"SELECT, INSERT, CREATE TABLE ON ${db.name}.*, TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree")
      val config = Engines.config(db, Engines.Units).copy(endpoint = user.endpoint)
      run(ClickHouseEngine.resource(config).use { engine =>
        def refused(pass: IO[Collected]): IO[List[String]] = pass.attempt.map {
          case Left(refusal: CollectionNotPermitted) => refusal.missing
          case other => fail(s"the pass was not refused for its privileges: $other; the floor the store then holds: ${Planted.floor(db)}")
        }
        for {
          // The user is a service's: it makes the tables and commits a unit.
          _ <- engine.createTables(List(staged))
          late <- engine.write { unit => unit.put(row("late", "a", "1")); unit.head + 1 }
          before <- IO.blocking(store())
          five <- refused(engine.collect(List(staged)))
          afterFive <- IO.blocking(store())
          // The list alone: before, such a pass recorded its floor and failed at its first delete.
          _ <- IO.blocking(user.grant(listed))
          withList <- refused(engine.collect(List(staged)))
          // The deletes of `control` alone: the staged table the pass would collect is asked for as well.
          _ <- IO.blocking { user.revoke(listed); user.grant(onControl) }
          withControl <- refused(engine.collect(List(staged)))
          unstaged <- refused(engine.collect(Nil))
          afterAll <- IO.blocking(store())
          next <- engine.write { unit => unit.put(row("late", "b", "2")); unit.head + 1 }
          _ <- IO.blocking(user.grant(s"$onStaged, $listed"))
          done <- engine.collect(List(staged))
        } yield {
          assertEquals(late, floor + 1)
          assertEquals((five, withList, withControl, unstaged), (List(onControl, onStaged, listed), List(onControl, onStaged), List(onStaged, listed), List(listed)))
          assertEquals(before._1, None)
          assertEquals((afterFive, afterAll), (before, before), "a refused pass wrote something")
          assertEquals(next, floor + 2, "a refused pass took a slot")
          assertEquals((done.floorBefore, done.floorAfter, done.superseded, done.tombstones, done.headers, done.ended, done.unfinished), (0L, floor, superseded, tombstones, floor - 1, Nil, Nil))
          assertEquals(held(db), (kept ++ Vector((floor + 1, "late", "a", false), (floor + 2, "late", "b", false))).sortBy(found => (found._2, found._3, found._1)))
        }
      })
    } finally user.close()
  }

  store.test("a store whose floor row names a layout this engine does not know is refused: by createTables, by a pass, and by a writer that finds the log's beginning moved") { db =>
    val log = new Planted(db)
    (1 to 5).foreach(number => log.unit(put("item", "a", number.toString)))
    val later = Floor(4, Horizon, Staging, (Floor.Layout + 1).toString)
    log.unit(Change.Put(later.row))
    // A header below that floor is gone, as a delete of a pass leaves the log.
    direct(db, "ALTER TABLE control DELETE WHERE kind = 'commit' AND seq = 2")
    val config = Engines.config(db, Engines.Units)
    run(ClickHouseEngine.resource(config).use { engine =>
      for {
        tables <- Engines.code(engine.createTables(Nil))
        pass <- Engines.code(engine.collect(Nil))
        unit <- Engines.code(engine.write(_.put(row("item", "b", "1"))))
        again <- Engines.code(engine.write(_.put(row("item", "b", "1"))))
        read <- engine.read(_.get("item", "a").map(_.body))
        faulted <- engine.faulted.timeout(200.millis).attempt
      } yield {
        assertEquals((tables, pass, unit, again), (Left("store-layout"), Left("store-layout"), Left("store-layout"), Left("store-layout")))
        assertEquals((read, faulted.isLeft, headers(db).map(_._1)), (Some("5"), true, Vector(1L, 3L, 4L, 5L, 6L)), "nothing was written, and the engine is not at fault")
      }
    })
  }

  store.test("an engine whose units may last longer than half the horizon a store's passes recorded is refused; one whose units fit is taken") { db =>
    val log = new Planted(db)
    (1 to 3).foreach(number => log.unit(put("item", "a", number.toString)))
    log.unit(Change.Put(Floor(2, 3000, 3000, Floor.Layout.toString).row))
    def of(seconds: Int): EngineConfig = Engines.collecting(db, seconds.seconds, (2 * seconds).seconds, (2 * seconds).seconds)
    val long = run(Engines.code(ClickHouseEngine.resource(of(2)).use(_.createTables(Nil))))
    // The engine whose units fit is taken under the same row, the horizon that refuses the other.
    val taken = run(Engines.code(ClickHouseEngine.resource(of(1)).use(_.createTables(Nil))))
    // A pass runs only with a horizon of twice the table's stale bound, 60 s here, which the three seconds above are
    // not: the store's horizon that the fitting engine's pass keeps is one a later pass recorded, ten minutes.
    log.unit(Change.Put(Floor(2, 600000, 600000, Floor.Layout.toString).row))
    val fits = run(Engines.code(ClickHouseEngine.resource(of(1)).use(engine => engine.createTables(Nil) *> engine.collect(Nil))))
    assertEquals((long, taken, fits), (Left("store-layout"), Right(()), Right(())))
    // The pass of the engine that fits kept the store's horizon, the longer one.
    assertEquals(Planted.floor(db).map(found => (found._2, found._3, found._4)), Some((600000L, "600000", "2")))
  }

  // The table's stale bound against the horizon. A block lands for as long after its unit's opening read as the
  // table's `not_stale` allows, whichever engine sent it, and a slot's token no longer keeps it out once the server
  // has dropped the part that a pass left empty (the README's "The life of a slot's token"). So a pass collects only beside a
  // table whose bound its horizon covers twice (the README's "The rule, and its grounds").
  store.test("a pass whose horizon is shorter than twice the stale bound of its table is refused before it records a floor; beside a horizon that covers the bound, a block for a collected slot that carries its unit's clock is refused by the check of the head, and `not_stale` where the table is without that check") { db =>
    val log = new Planted(db)
    (1 to 3).foreach(number => log.unit(put("item", "a", number.toString)))
    val floor = log.head
    // Units of two seconds beside production's table, whose bound is 60 s: such an engine starts on it.
    def pass(horizon: FiniteDuration): Either[String, Collected] =
      run(ClickHouseEngine.resource(Engines.collecting(db, 2.seconds, horizon, horizon)).use(engine => engine.createTables(Nil) *> engine.collect(Nil).attempt)).left.map(error => Engines.storeCode(error).getOrElse(throw error))
    assertEquals((pass(4.seconds), pass(119.seconds), Planted.floor(db), headers(db).size), (Left("store-layout"), Left("store-layout"), None, 3))
    val done = pass(120.seconds).fold(code => fail(s"the pass failed $code"), identity)
    assertEquals((done.floorAfter, done.horizon, count(db, "control WHERE seq = 2")), (floor, 120.seconds, 0L))
    // Slot 2 is collected. A block for it that carries the clock of its unit's opening read, twenty minutes ago, and
    // one that is a second beyond the bound: the table refuses both, whatever became of the slot's token. By its
    // check of the head, which is asked first; and by `not_stale`, which is what the horizon's rule is held against,
    // where the table is without that check. (`not_stale` answered both, until the server checked the head.)
    def late(stamp: Long): Answer[Record] = db.direct.execute(Statements.commit(2, Rows.block(Header(2, 1, "late", void = false, log.writer, stamp, Rows.Forever), Vector(put("item", "late", "x")))))
    assertEquals((late(log.base + 2), late(Planted.now(db) - 61000)), (Answer.Refused(ControlTable.FollowsHead), Answer.Refused(ControlTable.FollowsHead)))
    assertEquals(Planted.unchecked(db)((late(log.base + 2), late(Planted.now(db) - 61000))), (Answer.Refused(ControlTable.NotStale), Answer.Refused(ControlTable.NotStale)))
    assertEquals(count(db, "control WHERE key = 'late'"), 0L)
  }

  // The statement that decides a slot which was read empty, on the server: the slot again with the recorded floor, in
  // one read of `control`. Here the first read-back is answered as empty for a slot that holds the unit's block (the
  // proxy puts another body under the server's own head), and beside a collected store.
  store.test("a slot that was read empty is read again with the recorded floor by one statement: a read-back answered as empty for the slot that holds the unit's block ends in the unit committed in that slot and no other, also above a recorded floor") { db =>
    val log = new Planted(db)
    (1 to 3).foreach(number => log.unit(put("item", "a", number.toString)))
    run(proxied(db).use { (engine, proxy) =>
      for {
        done <- engine.collect(Nil)
        _ <- IO(proxy.arm(FaultProxy.slotRead, Fault.Garble("{\"holders\":[]}\n")))
        head <- engine.write { unit => unit.put(row("item", "b", "1")); unit.head }
        again <- engine.write { unit => unit.put(row("item", "b", "2")); unit.head }
      } yield {
        assertEquals((done.floorAfter, head, again, proxy.unused), (3L, 4L, 5L, 0))
        assertEquals(headers(db).map(header => (header._1, header._2)), Vector((3L, 2L), (4L, 3L), (5L, 4L), (6L, 5L)))
        // What the statement answers of a slot that holds a header, of one below the floor and of one beyond the head.
        def held(slot: Long): (Int, Option[(Long, String)]) = Floor.held(db.direct, slot, 5.seconds) match {
          case Answer.Done(Vector((holders, floor))) => (holders.size, floor)
          case other => fail(s"the statement was answered $other")
        }
        assertEquals(List(5L, 2L, 9L).map(held), List((1, Some((3L, "2"))), (0, Some((3L, "2"))), (0, Some((3L, "2")))))
      }
    })
  }

  store.test("a break of the chain above the recorded floor is the engine's fault, as it was before collection") { db =>
    val log = new Planted(db)
    (1 to 6).foreach(number => log.unit(put("item", "a", number.toString)))
    run(engine(db).use(_.collect(Nil)))
    assertEquals(headers(db).map(_._1), Vector(6L, 7L))
    run(engine(db).use { engine =>
      for {
        _ <- engine.write(_.put(row("item", "b", "1")))
        _ <- IO.blocking(Engines.breakChain(db))
        broken <- Engines.code(engine.write(_.put(row("item", "b", "2"))))
        _ <- engine.faulted
      } yield assertEquals(broken, Left("store-fault"))
    })
  }

  // A snapshot below the recorded floor (owner decision Q317: every read checks the floor). A reader is kept from a
  // head below a floor by time: its snapshot ends a unit's duration after its opening read, and a floor is at least
  // twice that behind the server's clock. The three cases below are the schedules in which time does not keep it:
  // the reviewer's, in which the server publishes a block late, and the two in which the server's clock steps. In
  // each a unit that opened at a head, and whose deadline the server's clock has not passed, reads after a pass
  // recorded a floor above that head and removed what the floor lets go. Before every read checked the floor it was
  // answered with the rows the pass had left: a row that lives was absent.

  /** What a read of a unit ended as: its answer, or the code of the failure of the store it met. */
  private def outcome[A](read: => A): Either[String, A] =
    try Right(read) catch { case scala.util.control.NonFatal(error) => Left(Engines.storeCode(error).getOrElse(throw error)) }
  private val Docs = SnapshotQuery("SELECT key, body FROM docs ORDER BY key", List(SnapshotTable("docs", "doc", "")), Nil)
  private val Served = SnapshotQuery("SELECT count() AS chunks FROM chunks WHERE (source, stage) IN (SELECT 'source', s1 FROM heads)", List(SnapshotTable("heads", "head", "")), Nil)
  /** Every read a view offers, over the rows of the two cases of a stepped clock: each as text, or the code it failed with. */
  private def shapes(unit: ReadView, stage: String): List[(String, Either[String, String])] = List(
    "get" -> outcome(unit.get("doc", "c").map(_.body).toString),
    "range" -> outcome(unit.range(KeyRange("doc", "", None, 10, reverse = false)).map(found => found.key + "=" + found.body).mkString(" ")),
    "getAll" -> outcome { val found = unit.getAll(Seq("doc" -> "b", "doc" -> "c"), Seq(KeyRange("doc", "", None, 10, reverse = false))); found.rows.map(_.map(_.body)).mkString(" ") + " | " + found.ranges.head.map(_.key).mkString(" ") },
    "select" -> outcome(unit.select(Docs)(record => record.text("key") + "=" + record.text("body")).mkString(" ")),
    "select over staged rows" -> outcome(unit.select(Served)(_.whole("chunks")).mkString),
    "staged" -> outcome(unit.staged(Chunks, "ns", "source", stage, 0L, 10).size.toString))

  store.test("the reviewer's schedule, no clock stepped: a block published late puts a floor above the head of a reader whose deadline has not passed, and the reader's point read is refused (it was answered that the row is absent)") { db =>
    // Units of 2 s and a horizon of 4 s, on a table whose bound is 2 s: the reviewer's schedule in units of twice
    // its own (it has units of 1 s and a horizon of 2 s, and so had this case; the pass and the read then had to
    // fit a second of real time and took 737 ms of it at a load in the 60s. The first review's advisory: the same
    // store state with twice the room). A writer's block for slot 2, which replaces the row of slot 1, is published
    // 3.95 s after its unit opened: judged within the bound, and then held by the server over its part. What stands
    // in for the slow publication: the block is sent now, with the stamp of 3.95 s ago, while the table is without
    // `not_stale` ([[Planted.published]]; the constraints are taken off before the reader opens and put back after
    // its read, so that the reader's two seconds are not spent on them). The store is then what the schedule
    // leaves: the header of slot 2 with a clock 3.95 s older than its first appearance. A reader opens just before
    // it appears, at slot 1; a pass runs when the header is older than the horizon, 0.05 s later; the reader reads,
    // within its two seconds.
    val log = new Planted(db, stale = 2)
    val config = Engines.collecting(db, 2.seconds, 4.seconds, 4.seconds)
    val (opened, passed) = (new CountDownLatch(1), new CountDownLatch(1))
    val seen = new java.util.concurrent.atomic.AtomicReference(Option.empty[(Long, Long, Either[String, Option[String]], Long)])
    run(ClickHouseEngine.resource(config).evalTap(_.createTables(Nil)).use { engine =>
      for {
        _ <- engine.write(_.put(row("doc", "a", "first")))
        _ <- IO.blocking(log.lift())
        reader <- engine.read { unit =>
          opened.countDown()
          await(passed)
          val read = outcome(unit.get("doc", "a").map(_.body))
          seen.set(Some((unit.head, unit.stamp, read, Planted.now(db))))
        }.attempt.start
        _ <- IO.blocking(await(opened))
        writerOpened <- IO.blocking { val at = Planted.now(db) - 3950; log.published(2, 1, at, put("doc", "a", "second")); at }
        _ <- IO.blocking(while (Planted.now(db) <= writerOpened + 4000) Thread.sleep(5))
        done <- engine.collect(Nil)
        _ <- IO(passed.countDown())
        unit <- reader.joinWithNever
        _ <- IO.blocking(log.restore())
      } yield {
        val (head, stamp, read, after) = seen.get.getOrElse(fail("the reader did not read"))
        // The schedule was kept: the reader is at slot 1, the pass put the floor at slot 2 and removed the version of
        // slot 1, and the read was sent before the reader's deadline, by the server's clock read after it.
        assertEquals((head, done.floorAfter, done.superseded), (1L, 2L, Map("doc" -> 1L)))
        assert(after < stamp + 2000, s"the read came ${after - stamp} ms after the reader's opening, beyond its deadline: the schedule was not kept, the case shows nothing")
        println(s"CollectionSuite: the late publication's schedule: the reader's read was answered ${after - stamp} ms after its opening read, of the 2000 ms of its unit; load ${scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').head)}")
        assertEquals(state(db, 2), Vector(("doc", "a", "second")), "the row lives")
        assertEquals(read, Left("unit-too-long"), s"the read of a reader at head $head below the floor ${done.floorAfter}, ${after - stamp} ms after its opening")
        assertEquals(unit.left.toOption.flatMap(Engines.storeCode), Some("unit-too-long"))
      }
    })
  }

  for ((schedule, pointOnly) <- List(
    "the clock is set back while a unit is open, by more than the horizon less a unit's duration: its deadline is in the future again, a pass puts a floor above its head, and its later reads lack rows" -> false,
    "the clock steps forward beyond the horizon, a pass takes a floor above a unit's head, and the clock is set back before the unit's deadline: its next read at its head finds the old version gone" -> true)) {
    store.test(s"a reader below a floor, as a stepped clock leaves it ($schedule): every read is refused, in a unit that reads and in one that writes") { db =>
      // What stands in for the step. The clock of the owned server cannot be stepped. Both schedules end in one
      // state of the store and of the unit: a header above the unit's head whose clock is older than the horizon by
      // the clock the pass read, so that the pass takes it for its floor; and a unit whose deadline is later than the
      // clock its reads are judged by. Here the unit opens by the true clock, with production's minute to live, and
      // the unit above its head is planted with a header that says it opened twenty minutes ago ([[Planted]]): as
      // after a clock set back by twenty minutes once the unit had opened (the first schedule: the units that
      // commit afterwards carry the earlier clock, and the pass comes when ten of those minutes have passed again),
      // and as after a clock that showed twenty minutes more while the pass ran and was then set back (the second:
      // the pass saw the header as old as that). The floor's row, the rows the deletes removed and the deadline
      // against the clock are the same in the three.
      val now = Planted.now(db)
      val (first, later) = (Stage.id(now - 3 * Staging, "first"), Stage.id(now - 3 * Staging, "later"))
      val log = new Planted(db)
      log.unit(put("doc", "a", "1"), put("doc", "b", "1"), put("doc", "c", "1"), Change.Put(Row("head", "h", "", Columns.empty.copy(s1 = first))))
      val whole = List("get" -> "Some(1)", "range" -> "a=1 b=1 c=1", "getAll" -> "Some(1) Some(1) | a b c", "select" -> "a=1 b=1 c=1", "select over staged rows" -> "3", "staged" -> "3")
      val (opened, passed) = (new CountDownLatch(2), new CountDownLatch(1))
      type Seen = (Long, Long, List[(String, Either[String, String])], List[(String, Either[String, String])], Long)
      val (reading, writing) = (new java.util.concurrent.atomic.AtomicReference(Option.empty[Seen]), new java.util.concurrent.atomic.AtomicReference(Option.empty[Seen]))
      def work(seen: java.util.concurrent.atomic.AtomicReference[Option[Seen]])(unit: ReadView): Unit = {
        val before = if (pointOnly) Nil else shapes(unit, first)
        opened.countDown()
        await(passed)
        val after = if (pointOnly) List("get" -> outcome(unit.get("doc", "c").map(_.body).toString)) else shapes(unit, first)
        seen.set(Some((unit.head, unit.stamp, before, after, Planted.now(db))))
      }
      val made = ClickHouseEngine.resource(Engines.config(db, Engines.Units)).evalTap(_.createTables(List(Chunks)))
      run((made, made).tupled.use { (engine, other) =>
        for {
          _ <- IO.blocking(plant(db, Chunks, first, later))
          reader <- engine.read(work(reading)).attempt.start
          // The unit that writes has a row of its own beside its reads; it holds its engine's queue, so the pass is another engine's.
          writer <- engine.write { unit => unit.put(row("doc", "w", "mine")); work(writing)(unit) }.attempt.start
          _ <- IO.blocking(await(opened))
          _ <- IO.blocking(log.unit(gone("doc", "b"), put("doc", "c", "2"), Change.Put(Row("head", "h", "", Columns.empty.copy(s1 = later)))))
          done <- other.collect(List(Chunks))
          _ <- IO(passed.countDown())
          ended <- (reader.joinWithNever, writer.joinWithNever).tupled
        } yield {
          assertEquals((done.floorAfter, done.superseded, done.tombstones, done.staged), (2L, Map("doc" -> 2L, "head" -> 1L), Map("doc" -> 1L), Map("chunks" -> 3L)))
          assertEquals(state(db, 2).filter(_._1 == "doc"), Vector(("doc", "a", "1"), ("doc", "c", "2")), "the rows live")
          for ((name, seen, own) <- List(("the unit that reads", reading, ""), ("the unit that writes", writing, " w=mine"))) {
            val (head, stamp, before, after, clock) = seen.get.getOrElse(fail(s"$name did not read"))
            assert(clock < stamp + Engines.Units.duration.toMillis, s"$name read ${clock - stamp} ms after its opening, beyond its deadline: the case shows nothing")
            if (!pointOnly) assertEquals(before, whole.map { case (shape, rows) => shape -> Right(if (shape == "range" || shape == "select") rows + own else if (shape == "getAll") rows + own.take(2) else rows) }, s"$name at head $head, before the pass")
            assertEquals(after.filterNot(_._2 == Left("unit-too-long")), Nil, s"$name at head $head, below the floor ${done.floorAfter}: every read is refused (it was answered: a row that lives was absent)")
          }
          assertEquals(List(ended._1, ended._2).map(_.left.toOption.flatMap(Engines.storeCode)), List(Some("unit-too-long"), Some("unit-too-long")))
        }
      })
    }
  }

  // Experiment 03c, extended: the same large part and small one, with a pass that is held in a proxy before each of
  // its deletes of `control`. Held before the first it stands between its floor's unit and its deletes: the floor is
  // recorded and nothing is removed. Let go, the delete rewrites the large part beside the readers. What the reads
  // beside the pass show is a delete unfinished around them, whichever of the three it is: they are not attributed.
  store.test("a pass held between its floor's unit and its deletes and before each delete, and reads while a delete is unfinished: a unit below the floor is refused at every read from the moment the floor is recorded, and a unit at or above it reads its state whole") { db =>
    val (rows, deleted) = (300000, 1000)
    val log = new Planted(db)
    log.generated("row", rows, deleted = false, "b" * 100)
    log.unit(put("row", "last", "1"))
    // The rows a unit reads here: one key and a few around it, of the thousand whose versions the pass removes; and ten that stay.
    val Gone = SnapshotQuery("SELECT count() AS live FROM held", List(SnapshotTable("held", "row", "k000000")), Nil)
    val Stay = SnapshotQuery("SELECT count() AS live FROM held", List(SnapshotTable("held", "row", "k0000100")), Nil)
    /** The first `most` of the reads a view offers over those rows, each as text or as the code it failed with. */
    def reads(unit: ReadView, number: Int, most: Int = 4): List[(String, Either[String, String])] = {
      val key = numbered(number % deleted)
      List[(String, () => String)]("get" -> (() => unit.get("row", key).map(_.body.length).toString),
        "range" -> (() => unit.range(KeyRange("row", "k0000000", None, 5, reverse = false)).size.toString),
        "getAll" -> (() => unit.getAll(Seq("row" -> key, "row" -> numbered(deleted + number)), Nil).rows.map(_.map(_.body.length)).mkString(" ")),
        "select" -> (() => unit.select(Gone)(_.whole("live")).mkString + " " + unit.select(Stay)(_.whole("live")).mkString)).take(most).map((name, read) => name -> outcome(read()))
    }
    val (below, from) = (List("get" -> Right("Some(100)"), "range" -> Right("5"), "getAll" -> Right("Some(100) Some(100)"), "select" -> Right("100 10")),
      List("get" -> Right("None"), "range" -> Right("0"), "getAll" -> Right("None Some(100)"), "select" -> Right("0 10")))
    val refused = List("get", "range", "getAll", "select").map(_ -> Left("unit-too-long"))
    /** A unit that stays open and reads when it is asked: what it is asked by, and where its reads go. */
    final class Asked {
      val (ask, told) = (new java.util.concurrent.LinkedBlockingQueue[String], new java.util.concurrent.LinkedBlockingQueue[List[(String, Either[String, String])]])
      val opened = new CountDownLatch(1)
      def work(unit: ReadView): Unit = {
        told.put(reads(unit, 5))
        opened.countDown()
        while (ask.take() != "end") told.put(reads(unit, 5))
      }
      val asking: IO[List[(String, Either[String, String])]] = IO.blocking { ask.put("read"); told.take() }
    }
    val (lower, level) = (new Asked, new Asked)
    val (opened, sampling, stop) = (new CountDownLatch(1), new CountDownLatch(1), new AtomicBoolean(false))
    val (wrong, sampled, beside) = (new ConcurrentLinkedQueue[String], new AtomicInteger, new AtomicInteger)
    /** One read, and whether the server's list showed a delete of `control` unfinished before it and after it. */
    def during[A](read: => A): A = {
      val before = unfinished(db) > 0
      val found = read
      sampled.incrementAndGet()
      if (before && unfinished(db) > 0) beside.incrementAndGet()
      found
    }
    val pauses = steps.take(3).map((name, matches) => (name, matches, new CountDownLatch(1), new CountDownLatch(1)))
    run((engine(db), proxied(db)).tupled.use { case (engine, (collector, proxy)) =>
      /** A unit below the floor that reads when it is asked, and one that reads all the time once the floor is recorded. */
      val asked = engine.read(lower.work).attempt
      val steady = engine.read { unit =>
        opened.countDown()
        await(sampling)
        var number = 0
        while (!stop.get) {
          number += 1
          val found = during(reads(unit, number, if (number % 8 == 0) 4 else 1))
          if (found.exists(_._2 != Left("unit-too-long"))) wrong.add(s"a unit at head ${unit.head}, below the floor, was answered $found")
        }
      }.attempt
      /** Units at the floor or above it, one after another: each reads its one state. */
      def fresh(number: Int): IO[Unit] = IO(stop.get).ifM(IO.unit, engine.read(unit => (unit.head, during(reads(unit, number, if (number % 8 == 0) 4 else 1)))).flatMap { (head, found) =>
        IO { if (found != from.take(found.size)) wrong.add(s"a unit at head $head, not below the floor, was answered $found"); () }
      } *> fresh(number + 1))
      val asking = (lower.asking, level.asking).tupled
      for {
        low <- (asked.start, steady.start).tupled
        _ <- IO.blocking { await(opened); await(lower.opened) }
        before <- IO.blocking(lower.told.take())
        _ <- IO.blocking(log.generated("row", deleted, deleted = true, ""))
        floor = log.head
        // A unit that opens at the head the floor will be at: it is not below the floor, and reads to the end.
        at <- engine.read { unit => require(unit.head == floor); level.work(unit) }.attempt.start
        first <- IO.blocking { await(level.opened); level.told.take() }
        _ <- IO(pauses.foreach((_, matches, parked, gate) => proxy.arm(matches, Fault.Pause(parked, gate))))
        pass <- collector.collect(Nil).start
        // Held before its first delete: the floor is recorded, nothing is removed.
        _ <- IO.blocking(await(pauses.head._3))
        recorded <- IO.blocking((Planted.floor(db).map(_._1), count(db, "control WHERE kind = 'row'")))
        between <- (asking, engine.read(unit => (unit.head, reads(unit, 5)))).tupled
        _ <- IO(sampling.countDown())
        readers <- fresh(0).start
        held <- pauses.traverse { (name, _, parked, gate) =>
          IO.blocking(await(parked)) *> (asking, engine.read(reads(_, 5))).tupled.map(name -> _) <* IO(gate.countDown())
        }
        done <- pass.joinWithNever
        after <- (asking, engine.read(reads(_, 5))).tupled
        _ <- IO { stop.set(true); lower.ask.put("end"); level.ask.put("end") }
        ended <- (low._1.joinWithNever, low._2.joinWithNever, readers.joinWithNever, at.joinWithNever).tupled
      } yield {
        assertEquals(before, below, "a unit at head 2 before the floor moved")
        assertEquals(recorded, (Some(floor), rows + 1L + deleted), "held before its first delete, the pass has recorded its floor and removed nothing")
        assertEquals(first, from, "a unit at the head that becomes the floor, before the pass")
        assertEquals(between, ((refused, from), (floor + 1, from)), "between the floor's unit and the deletes: the unit below the floor and the one at it, and one that opens now")
        assertEquals(held.map((name, found) => name -> found), pauses.map(pause => pause._1 -> ((refused, from), from)), "held before each delete: the unit below the floor and the one at it, and one that opens then")
        assertEquals(after, ((refused, from), from), "after the pass")
        assertEquals(wrong.asScala.toList.distinct, Nil, s"of ${sampled.get} reads beside the pass")
        assert(beside.get >= 3, s"only ${beside.get} of ${sampled.get} reads ran while the server's list showed a delete unfinished: the case showed nothing of a delete at work")
        assertEquals((done.floorAfter, done.superseded, done.tombstones, done.headers, done.ended, done.unfinished), (floor, Map("row" -> deleted.toLong), Map("row" -> deleted.toLong), floor - 1, Nil, Nil))
        assertEquals(List(ended._1, ended._2).map(_.left.toOption.flatMap(Engines.storeCode)), List(Some("unit-too-long"), Some("unit-too-long")))
        assertEquals(ended._4, Right(()), "the unit at the floor ended as a unit that read its state")
        println(s"CollectionSuite: a pass of ${done.controlTime.toMillis} ms held before each delete: ${sampled.get} reads beside it, ${beside.get} of them while a delete was unfinished; every read below the floor refused, every other whole")
      }
    })
  }

  // The refusal is the server's error, and an error has a text: longer than what an engine with a small bound for an
  // answer takes of a body (the second review of slice X8). The wire told such an answer as lost, and a unit below
  // the floor failed `store-unavailable`, the failure of a store that may answer the same read later.
  store.test("a unit below the floor is refused unit-too-long through an engine whose answers are bounded at 40 bytes, a read without a row among them: the server's refusal is told whatever the length of its text") { db =>
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"))
    val (opened, passed) = (new CountDownLatch(1), new CountDownLatch(1))
    val seen = new java.util.concurrent.atomic.AtomicReference(Option.empty[(Option[String], List[Either[String, Option[String]]], Long, Long)])
    // The small engine makes no table: its first unit verifies the two that are there, by a read with a bound of its own.
    val small = ClickHouseEngine.resource(Engines.config(db, Engines.Units).copy(maxAnswerBytes = 40))
    run((engine(db), small).tupled.use { (engine, bounded) =>
      for {
        reader <- bounded.read { unit =>
          // The bound admits the opening read and a read that finds no row.
          val before = unit.get("doc", "none").map(_.body)
          opened.countDown()
          await(passed)
          val after = List("a", "none").map(key => outcome(unit.get("doc", key).map(_.body)))
          seen.set(Some((before, after, unit.stamp, Planted.now(db))))
        }.attempt.start
        _ <- IO.blocking(await(opened))
        _ <- IO.blocking(log.unit(put("doc", "a", "second")))
        done <- engine.collect(Nil)
        _ <- IO(passed.countDown())
        unit <- reader.joinWithNever
      } yield {
        val (before, after, stamp, clock) = seen.get.getOrElse(fail("the reader did not read"))
        assertEquals((done.floorAfter, done.superseded, before), (2L, Map("doc" -> 1L), None))
        assert(clock < stamp + Engines.Units.duration.toMillis, "the reads came after the unit's deadline: the case shows nothing")
        assertEquals(after, List(Left("unit-too-long"), Left("unit-too-long")), "the row a pass removed, and a key that has no row")
        assertEquals(unit.left.toOption.flatMap(Engines.storeCode), Some("unit-too-long"))
      }
    })
  }

  // A read that the unit's own writes answer sends no statement, so it carries no check of the floor and none
  // follows it (the governor's ruling on the second review of slice X8): it answers nothing of the store's history,
  // which is all a floor can make wrong, and the unit that asked cannot commit, since a floor above its head means
  // that the slot after its head is taken.
  store.test("a unit that reads only what it wrote itself is answered its own writes below a floor, by get and by getAll, and commits nothing: its slot is taken, conflict-with-writer") { db =>
    val log = new Planted(db)
    log.unit(put("doc", "a", "1"))
    val (opened, passed) = (new CountDownLatch(1), new CountDownLatch(1))
    val answered = new java.util.concurrent.atomic.AtomicReference(Option.empty[(Long, Option[String], Option[String], Vector[Option[String]])])
    run((engine(db), engine(db)).tupled.use { (engine, other) =>
      for {
        writer <- engine.write { unit =>
          unit.put(row("doc", "w", "mine"))
          unit.delete("doc", "a")
          opened.countDown()
          await(passed)
          val found = unit.getAll(Seq("doc" -> "w", "doc" -> "a"), Nil)
          answered.set(Some((unit.head, unit.get("doc", "w").map(_.body), unit.get("doc", "a").map(_.body), found.rows.map(_.map(_.body)))))
        }.attempt.start
        _ <- IO.blocking(await(opened))
        // A second engine's pass puts the floor above the open unit's head: the planted unit's header is twenty minutes old.
        _ <- IO.blocking(log.unit(put("doc", "b", "2")))
        done <- other.collect(Nil)
        _ <- IO(passed.countDown())
        ended <- writer.joinWithNever
      } yield {
        assertEquals(done.floorAfter, 2L)
        assertEquals(answered.get, Some((1L, Some("mine"), None, Vector(Some("mine"), None))), "at head 1, below the floor: the unit's own put and its own delete, by get and by getAll")
        // The unit's work was answered (it returned), and the unit failed at its commit: the slot after its head holds another unit's header.
        assertEquals(ended.left.toOption.flatMap(Engines.storeCode), Some("conflict-with-writer"))
        assertEquals(state(db, 3), Vector(("doc", "a", "1"), ("doc", "b", "2")), "nothing of the unit landed: its put is not there and the row it deleted is")
        assertEquals(headers(db).map(_._1), Vector(2L, 3L), "the floor's header and that of the floor's unit")
      }
    })
  }

  // The second review's second round. A read that is two statements, an adapter's or a staged one, asks the floor
  // after its rows; where the rows' answer was longer than the engine takes of an answer, the floor was never asked,
  // and a unit below it failed `store-unavailable`.
  store.test("an adapter's statement and a staged read below a floor whose answers are longer than the engine takes: the floor is asked all the same and the unit is refused unit-too-long; at or above the floor such an answer is the store's failure, as it was") { db =>
    val stage = Stage.id(Planted.now(db), "held")
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"), Change.Put(Row("head", "h", "", Columns.empty.copy(s1 = stage))))
    // One row of a few bytes while the row is there, and of 200 where it is not: what a statement answers that tells its caller why.
    val Told = SnapshotQuery("SELECT if(count() = 0, repeat('x', 200), 'ok') AS answer FROM docs", List(SnapshotTable("docs", "doc", "")), Nil)
    val Wide = SnapshotQuery("SELECT repeat('y', 200) AS answer FROM docs", List(SnapshotTable("docs", "doc", "")), Nil)
    val (opened, passed) = (new CountDownLatch(1), new CountDownLatch(1))
    val seen = new java.util.concurrent.atomic.AtomicReference(Option.empty[(Vector[String], Either[String, Vector[String]], Either[String, Int], Long, Long)])
    val made = ClickHouseEngine.resource(Engines.config(db, Engines.Units)).evalTap(_.createTables(List(Chunks)))
    val small = ClickHouseEngine.resource(Engines.config(db, Engines.Units).copy(maxAnswerBytes = 40))
    run((made, small).tupled.use { (engine, bounded) =>
      for {
        // Three staged rows are 75 bytes of an answer.
        _ <- IO.blocking(plant(db, Chunks, stage))
        reader <- bounded.read { unit =>
          val before = unit.select(Told)(_.text("answer"))
          opened.countDown()
          await(passed)
          val after = outcome(unit.select(Told)(_.text("answer")))
          seen.set(Some((before, after, outcome(unit.staged(Chunks, "ns", "source", stage, 0L, 10).size), unit.stamp, Planted.now(db))))
        }.attempt.start
        _ <- IO.blocking(await(opened))
        _ <- IO.blocking(log.unit(put("doc", "a", "second")))
        done <- engine.collect(Nil)
        _ <- IO(passed.countDown())
        unit <- reader.joinWithNever
        above <- bounded.read(unit => (unit.head, unit.select(Told)(_.text("answer"))))
        wide <- Engines.code(bounded.read(_.select(Wide)(_.text("answer"))))
      } yield {
        val (before, after, staged, stamp, clock) = seen.get.getOrElse(fail("the reader did not read"))
        assertEquals((done.floorAfter, done.superseded, before), (2L, Map("doc" -> 1L), Vector("ok")))
        assert(clock < stamp + Engines.Units.duration.toMillis, "the reads came after the unit's deadline: the case shows nothing")
        assertEquals((after, staged), (Left("unit-too-long"), Left("unit-too-long")), "a unit at head 1, below the floor: a statement whose answer is 200 bytes, and a staged read of 75")
        assertEquals(unit.left.toOption.flatMap(Engines.storeCode), Some("unit-too-long"))
        assertEquals((above, wide), ((3L, Vector("ok")), Left("store-unavailable")), "units at the floor's unit's head: the same statement, and one whose answer is too long for the engine")
      }
    })
  }

  // The second review's third round (`query-error-from-collected-view-skips-floor-check`). The floor was asked after
  // a statement that was answered, and after one whose answer was too long; not after one that the server failed.
  // A statement can fail because of what a pass removed: it divides by the number of rows it reads, and reads none
  // below the floor. The unit was told `store-unavailable`, of a store that answers and whose floor says why.
  store.test("an adapter's statement that the server fails below a floor, because a pass removed the row it reads, is refused unit-too-long: the floor is asked after a statement the server answered with an error; at or above the floor such an error is the store's failure with the server's code, as it was") { db =>
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"))
    // One row while the unit's state holds a document; where it holds none, a division by zero: the server's code 153.
    val Divided = SnapshotQuery("SELECT intDiv(1, count()) AS n FROM docs", List(SnapshotTable("docs", "doc", "")), Nil)
    // The same error at every head: a statement that is wrong by itself.
    val Wrong = SnapshotQuery("SELECT intDiv(1, count() - count()) AS n FROM docs", List(SnapshotTable("docs", "doc", "")), Nil)
    val (opened, passed) = (new CountDownLatch(1), new CountDownLatch(1))
    val seen = new java.util.concurrent.atomic.AtomicReference(Option.empty[(Vector[Long], Either[Throwable, Vector[Long]], Long, Long)])
    run(engine(db).use { engine =>
      for {
        reader <- engine.read { unit =>
          val before = unit.select(Divided)(_.whole("n"))
          opened.countDown()
          await(passed)
          val after = try Right(unit.select(Divided)(_.whole("n"))) catch { case scala.util.control.NonFatal(error) => Left(error) }
          seen.set(Some((before, after, unit.stamp, Planted.now(db))))
        }.attempt.start
        _ <- IO.blocking(await(opened))
        _ <- IO.blocking(log.unit(put("doc", "a", "second")))
        done <- engine.collect(Nil)
        _ <- IO(passed.countDown())
        unit <- reader.joinWithNever
        above <- engine.read(unit => (unit.head, unit.select(Divided)(_.whole("n"))))
        wrong <- engine.read(_.select(Wrong)(_.whole("n"))).attempt
      } yield {
        val (before, after, stamp, clock) = seen.get.getOrElse(fail("the reader did not read"))
        assertEquals((done.floorAfter, done.superseded, before), (2L, Map("doc" -> 1L), Vector(1L)))
        assert(clock < stamp + Engines.Units.duration.toMillis, "the read came after the unit's deadline: the case shows nothing")
        assertEquals(after.left.map(error => Engines.storeCode(error).getOrElse(throw error)), Left("unit-too-long"),
          "a unit at head 1, below the floor: the statement reads no row there and the server fails it")
        assertEquals(unit.left.toOption.flatMap(Engines.storeCode), Some("unit-too-long"))
        // At the head of the pass's own unit the row is there, and a statement that fails there fails as the store's.
        assertEquals(above, (3L, Vector(1L)))
        assertEquals(wrong, Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(153))), "the server's code of the statement's own error is kept")
      }
    })
  }

  // The second review of the combined tree (`adapter-throwif-is-not-a-snapshot-refusal`). `throwIf` raises one code,
  // 395, whoever wrote it: an adapter's statement that throws of its own was told as the snapshot's refusal,
  // `unit-too-long`, at a head that nothing was wrong with, and the floor was not asked.
  store.test("an adapter's own throwIf is its statement's error and not the snapshot's refusal: at a live head the read fails store-unavailable with the server's code, below a floor the floor's statement after it says unit-too-long, and the engine's own refusal of that statement past the unit's deadline is unit-too-long; each also through an engine whose answers are bounded at 40 bytes") { db =>
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"))
    def missing(kind: String): SnapshotQuery = SnapshotQuery("SELECT throwIf(count() = 0, 'missing document') AS n FROM docs", List(SnapshotTable("docs", kind, "")), Nil)
    def config(units: UnitLimits, answers: Long): EngineConfig = Engines.config(db, units).copy(maxAnswerBytes = answers)
    val (opened, passed) = (new CountDownLatch(2), new CountDownLatch(1))
    def below(engine: ClickHouseEngine): IO[Either[Throwable, (Vector[Long], Either[Throwable, Vector[Long]])]] = engine.read { unit =>
      val before = unit.select(missing("doc"))(_.whole("n"))
      opened.countDown()
      await(passed)
      before -> (try Right(unit.select(missing("doc"))(_.whole("n"))) catch { case scala.util.control.NonFatal(error) => Left(error) })
    }.attempt
    /** A unit of an engine whose units last a second, read 1.3 s after it opened: the statement is refused by the deadline in its declared table. */
    def late(answers: Long): IO[Either[Throwable, Vector[Long]]] = ClickHouseEngine.resource(config(Engines.Units.copy(duration = 1.second), answers))
      .use(_.read { unit => Thread.sleep(1300); unit.select(missing("doc"))(_.whole("n")) }.attempt)
    val engines = (engine(db), ClickHouseEngine.resource(config(Engines.Units, 40))).tupled
    run(engines.use { (plain, small) =>
      for {
        live <- List(plain, small).traverse(_.read(_.select(missing("none"))(_.whole("n"))).attempt)
        readers <- List(plain, small).traverse(below(_).start)
        _ <- IO.blocking(await(opened))
        _ <- IO.blocking(log.unit(put("doc", "a", "second")))
        done <- plain.collect(Nil)
        _ <- IO(passed.countDown())
        collected <- readers.traverse(_.joinWithNever)
        expired <- List(64L * 1024 * 1024, 40L).traverse(late)
      } yield {
        assertEquals((done.floorAfter, done.superseded), (2L, Map("doc" -> 1L)))
        val thrown = Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(395)))
        assertEquals(live, List(thrown, thrown), "a kind without a row, at a live head: the statement's own error, with the server's code")
        // The unit failed as a whole (its read failed): what the read itself was told is the unit's failure.
        assertEquals(collected.map(_.left.toOption.flatMap(Engines.storeCode)), List(Some("unit-too-long"), Some("unit-too-long")), "units at head 1, below the floor: the statement reads no row, throws, and the floor says why")
        assertEquals(expired.map(_.left.toOption.flatMap(Engines.storeCode)), List(Some("unit-too-long"), Some("unit-too-long")), "the engine's own check of the deadline, in the same statement")
      }
    })
  }

  // And the reads of the protocol itself were held to the bound of an answer's rows: the read-back of a slot is 53
  // bytes with one header in it, and a page of the chain grows with the log.
  store.test("an engine whose answers are bounded at 40 bytes commits and resolves its units, and a fresh writer checks a chain whose page is longer than that: the protocol's own reads have bounds of their own") { db =>
    val config = Engines.config(db, Engines.Units.copy(duration = 2.seconds)).copy(maxAnswerBytes = 40)
    val written = run(ClickHouseEngine.resource(config).evalTap(_.createTables(Nil)).use { engine =>
      (1 to 12).toList.traverse(number => Engines.code(engine.write(_.put(row("doc", "a", number.toString))))).product(engine.read(_.get("doc", "none")))
    })
    assertEquals(written, (List.fill(12)(Right(())), None))
    // Twelve headers are a page of 75 bytes. A writer that has checked nothing yet reads it before its first unit.
    val fresh = run(ClickHouseEngine.resource(config).use(engine => Engines.code(engine.write(_.put(row("doc", "b", "fresh")))).product(engine.faulted.timeout(200.millis).attempt.map(_.isLeft))))
    assertEquals(fresh, (Right(()), true), "the fresh writer's unit, and no fault raised")
    assertEquals(headers(db).map(_._1), (1L to 13L).toVector)
  }

  // The second review's third round (`collector-floor-row-still-uses-data-cap`). A pass reads the engine's own row at
  // its unit's snapshot, and so does a unit that records a stage whose age passes: a row of some 130 bytes as an
  // answer. Read as data
  // is read, under the engine's bound for an answer, an engine bounded at 40 bytes recorded its first floor (there is
  // no row to read then) and failed every pass after it `store-unavailable`, where it read that floor back; and every
  // unit of it that recorded a stage whose age passed failed the same way.
  store.test("an engine whose answers are bounded at 40 bytes records a floor, runs a second pass that reads it back, and records a stage in a unit: the read of the engine's row at a unit's snapshot has a bound of its own, by the row's form") { db =>
    // One old header and no garbage: the first pass takes that header for its floor and has nothing to remove.
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"))
    val small = ClickHouseEngine.resource(Engines.config(db, Engines.Units).copy(maxAnswerBytes = 40)).evalTap(_.createTables(List(Staged)))
    run(small.use { bounded =>
      for {
        first <- bounded.collect(List(Staged))
        recorded <- IO.blocking(db.rows(s"SELECT length(concat(toString(seq), key, body, s1, s2, toString(n1), toString(n2))) AS held FROM control WHERE kind = '${Rows.FloorKind}'").map(_.whole("held")))
        second <- Engines.code(bounded.collect(List(Staged)))
        again <- bounded.collect(List(Staged))
        stage <- filled(bounded)
        named <- Engines.code(bounded.write(unit => unit.put(Row("head", "a", "", Columns.empty.copy(s1 = unit.record(stage))))))
      } yield {
        assertEquals((first.floorBefore, first.floorAfter, first.removed), (0L, 1L, 0L))
        // The row's values alone are most of the engine's bound, before a name or a quote of its JSON: its answer is beyond 40 bytes.
        assert(recorded.size == 1 && recorded.head > 30, s"the floor's row holds $recorded characters of values")
        assertEquals(second, Right(()), "the second pass, which reads the recorded floor at its unit's snapshot")
        assertEquals((again.floorBefore, again.floorAfter, again.head), (1L, 1L, 3L), "each pass over staged tables took a slot for its stage floor")
        assertEquals(named, Right(()), "a unit that records a stage reads the stage floor of its head, the same row")
        // The planted unit, the three passes' units and the unit that named the stage.
        assertEquals((headers(db).map(_._1), stagedRows(db, Staged)), ((1L to 5L).toVector, Vector(stage.id)))
      }
    })
  }

  // The second review of the combined tree (`collection-protocol-still-uses-data-cap`). The engine's row left the
  // bound for data; a pass's other reads did not: whether its user may delete, its counts, its counts by kind, its
  // looks at the server's list of unfinished deletes. Through the engine bounded at 40 bytes a pass with something
  // to remove recorded its floor and failed `store-unavailable` at its first count by kind, before its first delete,
  // at every pass: the names of two kinds are an answer beyond the bound.
  store.test("an engine whose answers are bounded at 40 bytes runs a pass that removes garbage by each of its deletes, and a pass after it: a pass's own reads have bounds of their own, its privileges, its counts and its looks at the server's list by their form, and its counts by kind by a bound for the names of a store's kinds") { db =>
    // A kind whose name alone is beyond the engine's bound for an answer, beside an ordinary one.
    val wide = "k" * 100
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"), put(wide, "x", "1"), put("doc", "b", "gone with the next unit"))
    log.unit(put("doc", "a", "second"), gone(wide, "x"), gone("doc", "b"))
    log.unit(put("doc", "c", "third"))
    val small = ClickHouseEngine.resource(Engines.config(db, Engines.Units).copy(maxAnswerBytes = 40)).evalTap(_.createTables(List(Staged)))
    run(small.use { bounded =>
      for {
        first <- bounded.collect(List(Staged))
        second <- bounded.collect(List(Staged))
      } yield {
        assertEquals((first.floorBefore, first.floorAfter, first.ended, first.unfinished), (0L, 3L, Nil, Nil))
        assertEquals((first.superseded, first.tombstones, first.headers), (Map("doc" -> 2L, wide -> 1L), Map("doc" -> 1L, wide -> 1L), 2L))
        assertEquals((second.floorBefore, second.floorAfter, second.removed, second.ended, second.unfinished), (3L, 3L, 0L, Nil, Nil))
        assertEquals(held(db), Vector((2L, "doc", "a", false), (3L, "doc", "c", false)))
        assertEquals(headers(db).map(_._1), Vector(3L, 4L, 5L), "the floor's header and the two passes' units")
      }
    })
  }

  // The reviews of the combined tree's second candidate (`adapter-error-can-still-masquerade-as-snapshot-refusal`).
  // The engine's refusal of a snapshot was told by the words of its check, found anywhere in the text of an error of
  // the statement's own: a statement of an adapter's that throws with those words for its message, at its head or
  // among it, ended its unit `unit-too-long` at a head that nothing was wrong with, and the floor was not asked.
  store.test("an adapter's own error is never the engine's refusal, whatever its message says: a statement that throws with the words of the engine's check for its message, at its head or within it, fails store-unavailable with the server's code at a live head, and the floor is asked after it; below a floor the floor's statement after it says unit-too-long; through an engine of production's bound for an answer and through one bounded at 40 bytes") { db =>
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"))
    val messages = List("snapshot-collected", "snapshot-expired", "snapshot-collected: missing document", "no document: DB::Exception: snapshot-collected")
    def missing(kind: String, message: String): SnapshotQuery = SnapshotQuery(s"SELECT throwIf(count() = 0, '$message') AS n FROM docs", List(SnapshotTable("docs", kind, "")), Nil)
    /** What a unit sent, statement by statement: its opening read, an adapter's statement, the floor's statement. */
    def sent(requests: List[WireRequest]): List[String] = requests.map(Sent.of).map { case Sent.Open => "opening read"; case Sent.Kept(_) => "floor"; case Sent.Other(_) => "statement"; case other => other.toString }
    val wires = List(new RecordingWire(db.wire()), new RecordingWire(db.wire()))
    val configs = List(Engines.config(db, Engines.Units), Engines.config(db, Engines.Units).copy(maxAnswerBytes = 40))
    val engines = wires.zip(configs).traverse((wire, config) => ClickHouseEngine.over(wire, config, Pace.system).evalTap(_.createTables(Nil)))
    val (opened, passed) = (new CountDownLatch(wires.size * messages.size), new CountDownLatch(1))
    /** A unit that is open before the pass and reads after it, alone on its engine's wire while it does: what it was told and what it sent then. */
    def below(engine: ClickHouseEngine, wire: RecordingWire, message: String): IO[(Option[String], List[String])] = IO(new java.util.concurrent.atomic.AtomicReference(List.empty[String])).flatMap { after =>
      engine.read { unit =>
        opened.countDown()
        await(passed)
        wire.synchronized {
          val from = wire.requests.size
          try unit.select(missing("doc", message))(_.whole("n")) finally after.set(sent(wire.requests.drop(from)))
        }
      }.attempt.map(told => told.left.toOption.flatMap(Engines.storeCode) -> after.get)
    }
    run(engines.use { both =>
      val pairs = both.zip(wires)
      for {
        live <- pairs.flatTraverse((engine, wire) => messages.traverse { message =>
          IO(wire.requests.size).flatMap(from => engine.read(_.select(missing("none", message))(_.whole("n"))).attempt.map(_ -> sent(wire.requests.drop(from))))
        })
        readers <- pairs.flatTraverse((engine, wire) => messages.traverse(below(engine, wire, _).start))
        _ <- IO.blocking(await(opened))
        _ <- IO.blocking(log.unit(put("doc", "a", "second")))
        done <- both.head.collect(Nil)
        _ <- IO(passed.countDown())
        collected <- readers.traverse(_.joinWithNever)
      } yield {
        assertEquals((done.floorAfter, done.superseded), (2L, Map("doc" -> 1L)))
        val thrown = Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(395)))
        // A kind without a row, at a live head: the statement's own error with the server's code, after the floor was
        // asked. And units at head 1, below the floor: the statement reads no row and throws, and the floor's
        // statement after it says why.
        assertEquals((live, collected), (List.fill(wires.size * messages.size)((thrown, List("opening read", "statement", "floor"))),
          List.fill(wires.size * messages.size)((Some("unit-too-long"), List("statement", "floor")))))
      }
    })
  }

  // The mark of a sending is a parameter of the request, under a name of the engine's. A statement of an adapter's
  // that named that parameter in its own `throwIf` threw the engine's own message: at a live head its unit ended
  // `unit-too-long`, and the floor was not asked. What is refused is the taking of the parameter, a substitution in
  // whatever spelling the server reads one (probes p03 and p04 of X9-2's repair round have the server's answer to
  // each of these spellings: the parameter's value), and not the name where it is a text of the statement's own.
  store.test("an adapter's statement that takes the message of a check of the engine's for a parameter is refused before it is sent, in every spelling in which the server reads a substitution, and the unit goes on: no statement of an adapter's has the engine's parameter for a message of its own") { db =>
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"))
    val wire = new RecordingWire(db.wire())
    val texts = List("SELECT throwIf(count() = 0, {snapshot_expired:String}) AS n FROM docs", "SELECT throwIf(count() = 0, { snapshot_expired : String }) AS n FROM docs",
      "SELECT throwIf(count() = 0, {/* its */ snapshot_expired:String}) AS n FROM docs", "SELECT throwIf(count() = 0, {snapshot_collected:String}) AS n FROM docs",
      // Whitespace that is not ASCII, and comments of every kind, between the brace, the name and the colon.
      "SELECT throwIf(count() = 0, {\u00a0snapshot_expired\u00a0:\u00a0String}) AS n FROM docs", "SELECT throwIf(count() = 0, {\u200b\ufeffsnapshot_expired:String}) AS n FROM docs",
      "SELECT throwIf(count() = 0, {-- its\nsnapshot_expired // message\n:String}) AS n FROM docs", "SELECT throwIf(count() = 0, {# its\nsnapshot_expired #! message\n:String}) AS n FROM docs",
      "SELECT throwIf(count() = 0, {/* /* } */ */snapshot_collected/* : */:String}) AS n FROM docs", "SELECT count() AS {snapshot_expired:Identifier} FROM docs",
      // Beside a literal that spells it, and behind what holds a quote of its own without being a literal's end.
      "SELECT '{snapshot_expired:String}' AS w, throwIf(count() = 0, {snapshot_expired:String}) AS n FROM docs", "SELECT 'it''s \\' \\\\' AS w, throwIf(count() = 0, {snapshot_expired:String}) AS n FROM docs",
      "SELECT 1 AS w /* ' */, throwIf(count() = 0, {snapshot_expired:String}) AS n /* ' */ FROM docs", "SELECT 1 AS w -- '\n, throwIf(count() = 0, {snapshot_expired:String}) AS n -- '\n FROM docs",
      "SELECT $x$ ' $x$ AS w, throwIf(count() = 0, {snapshot_expired:String}) AS n, $x$ ' $x$ AS y FROM docs", "SELECT 1 AS \"a' b\", throwIf(count() = 0, {snapshot_expired:String}) AS n, 'c' AS y FROM docs",
      "SELECT \u2018 ' \u2019 AS w, throwIf(count() = 0, {snapshot_expired:String}) AS n, \u2018 ' \u2019 AS y FROM docs", "SELECT 1 AS a$x$, throwIf(count() = 0, {snapshot_expired:String}) AS n, 2 AS b$x$ FROM docs",
      // A text that spells it and has a literal without an end: the server refuses such a statement, and the engine does not send it.
      "SELECT throwIf(count() = 0, {snapshot_expired:String}) AS n, 'x FROM docs")
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).evalTap(_.createTables(Nil)).use { engine =>
      IO(wire.requests.size).flatMap { from =>
        engine.read { unit =>
          val refused = texts.map(text => try Right(unit.select(SnapshotQuery(text, List(SnapshotTable("docs", "none", "")), Nil))(_.whole("n"))) catch { case error: IllegalArgumentException => Left(error.getMessage) })
          // The unit goes on: a statement of its own that names nothing of the engine's is answered.
          (refused, unit.select(SnapshotQuery("SELECT count() AS n FROM docs", List(SnapshotTable("docs", "doc", "")), Nil))(_.whole("n")))
        }.map(_ -> wire.requests.drop(from).map(Sent.of).map { case Sent.Open => "opening read"; case Sent.Kept(_) => "floor"; case Sent.Other(_) => "statement"; case other => other.toString })
      }
    }.map { (told, sent) =>
      assertEquals(told, (List.fill(texts.size)(Left("requirement failed: a snapshot statement takes no message of the engine's own checks for a parameter")), Vector(1L)))
      assertEquals(sent, List("opening read", "statement", "floor"), "the refused statements were not sent")
    })
  }

  // The reviews of the combined tree's second candidate (`untold-count-reports-rows-that-stayed-as-removed`,
  // `collector-count-fallback-overreports-partial-deletes`). A pass counts what a delete names before it sends the
  // delete and again when the server's list shows it gone, by kind; a count whose kinds' names are beyond the
  // allowance is one number under `Collected.Untold`. The two counts were subtracted name by name: a first count
  // without its kinds and a second count by kind have no name in common, and the pass reported every row the
  // delete had named as removed, those that stayed with them.
  store.test("a delete whose first count is beyond the allowance for the names of the kinds, which is ended before it has finished, and whose second count fits: the pass reports the difference of the two totals without the kinds, the row that stayed is not among them, and the floor is not settled: the engine's next pass looks at it again and removes that row") { db =>
    // Seventy kinds whose names are 70 KiB together, each with a version that the next unit supersedes, and `doc` with one.
    val wide = (1 to 70).map(number => f"kind-$number%03d-" + "k" * 1000).toList
    val log = new Planted(db)
    log.unit((put("doc", "a", "first") :: wide.map(put(_, "x", "1")))*)
    log.unit((put("doc", "a", "second") :: wide.map(put(_, "x", "2")))*)
    log.unit(put("doc", "c", "third"))
    // The collector's wire sends, in the place of the pass's first delete of superseded versions, that delete
    // without the rows of `doc`: what is left by a delete that another pass ended (`KILL MUTATION`) when it had
    // written anew the parts that hold the other kinds. The server's list then shows no unfinished delete, as
    // after one that ran, and the counts before and after are the server's own.
    val (inner, spared) = (db.wire(), new AtomicBoolean(false))
    val wire: Wire = request => {
      val text = new String(request.body, java.nio.charset.StandardCharsets.UTF_8)
      if (text.startsWith(Alter) && text.contains("arrayPopBack") && spared.compareAndSet(false, true))
        inner.send(request.copy(body = (text + " AND kind != 'doc'").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
      else inner.send(request)
    }
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).evalTap(_.createTables(Nil)).use { engine =>
      for {
        first <- engine.collect(Nil)
        second <- engine.collect(Nil)
        third <- engine.collect(Nil)
      } yield {
        assert(spared.get, "the delete of the superseded versions was sent")
        // 71 rows named and one left: 70 went, of kinds the pass could not read the names of.
        assertEquals((first.floorBefore, first.floorAfter, first.superseded, first.tombstones, first.headers, first.ended, first.unfinished),
          (0L, 3L, Map(Collected.Untold -> 70L), Map.empty[String, Long], 2L, Nil, Nil))
        assertEquals((second.floorBefore, second.floorAfter, second.superseded, second.headers), (3L, 3L, Map("doc" -> 1L), 0L), "the floor was not settled: the next pass counts at it again")
        assertEquals((third.floorAfter, third.removed), (3L, 0L))
        assertEquals(held(db).filter(_._2 == "doc"), Vector((2L, "doc", "a", false), (3L, "doc", "c", false)))
      }
    })
  }

  // The reviews of X9-2's first candidate (`refusal-parameter-guard-rejects-valid-adapter-sql`). An adapter's text
  // was refused wherever it held the name of the parameter of a check's message: a literal with that name, and an
  // alias of that name, are no access to the parameter, and such a statement was not sent at all, so that its
  // caller got neither the statement's own error nor the floor's answer.
  store.test("an adapter's statement that holds the name of a check's parameter in a literal, as an alias, or spelled as a substitution inside a literal, a quoted identifier, a comment or a heredoc takes no parameter of the engine's and is sent: the literal thrown as a message is the statement's own error, store-unavailable with the server's code, after the floor was asked, and the others are answered what they say") { db =>
    val log = new Planted(db)
    log.unit(put("doc", "a", "first"))
    val wire = new RecordingWire(db.wire())
    def sent(requests: List[WireRequest]): List[String] = requests.map(Sent.of).map { case Sent.Open => "opening read"; case Sent.Kept(_) => "floor"; case Sent.Other(_) => "statement"; case other => other.toString }
    // Over a kind without a row: each throws its own literal.
    val thrown = List("SELECT throwIf(count() = 0, 'snapshot_expired') AS n FROM docs", "SELECT throwIf(count() = 0, 'snapshot_collected') AS n FROM docs",
      "SELECT throwIf(count() = 0, '{snapshot_expired:String}') AS n FROM docs", "SELECT throwIf(count() = 0, '{ snapshot_collected : String }') AS n FROM docs -- beside a comment")
    // Each is answered one row with a column `v`: the name as an alias of another column, and the spelling of a
    // substitution where the server reads a text of the statement's own and no parameter.
    val answered = List(
      "SELECT count() AS snapshot_expired, 'alias' AS v FROM docs" -> "alias",
      "SELECT count() AS n, '{snapshot_expired:String}' AS v FROM docs" -> "{snapshot_expired:String}",
      "SELECT count() AS n, 'it''s \\' {snapshot_expired:String}' AS v FROM docs" -> "it's ' {snapshot_expired:String}",
      "SELECT count() AS `{snapshot_expired:String}`, 'a backtick identifier' AS v FROM docs" -> "a backtick identifier",
      "SELECT count() AS \"{snapshot_collected:String}\", 'a quoted identifier' AS v FROM docs" -> "a quoted identifier",
      "SELECT count() AS n, 'a block comment' AS v /* {snapshot_expired:String} /* nested */ {snapshot_collected:String} */ FROM docs" -> "a block comment",
      "SELECT count() AS n, 'a line comment' AS v -- {snapshot_expired:String}\n FROM docs // {snapshot_collected:String}\n WHERE 1 = 1" -> "a line comment",
      "SELECT count() AS n, $doc${snapshot_expired:String}$doc$ AS v FROM docs" -> "{snapshot_expired:String}")
    run(ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).evalTap(_.createTables(Nil)).use { engine =>
      def one[A](text: String)(decode: Record => A): IO[(Either[Throwable, Vector[A]], List[String])] =
        IO(wire.requests.size).flatMap(from => engine.read(_.select(SnapshotQuery(text, List(SnapshotTable("docs", "none", "")), Nil))(decode)).attempt.map(_ -> sent(wire.requests.drop(from))))
      (thrown.traverse(one(_)(_.whole("n"))), answered.traverse((text, _) => one(text)(_.text("v")))).tupled
    }.map { (errors, values) =>
      val unit = List("opening read", "statement", "floor")
      // A literal thrown as a message is the statement's own error, after the floor was asked; the others are sent
      // and answered what their text says.
      assertEquals((errors, values), (List.fill(thrown.size)((Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(395))), unit)), answered.map((_, value) => (Right(Vector(value)), unit))))
    })
  }
}

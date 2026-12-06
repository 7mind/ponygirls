package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*

/** Staged tables (design 5.1, 5.7) against the owned server: rows are staged under a stage of their own, in `INSERT`s
  * under tokens of their own, and are visible only through a committed unit that recorded the stage. */
final class StagedSuite extends ServerSuite {
  import Engines.row

  private val Chunks = StagedTable("head_chunks", List(StagedColumn.Text("chunk_id"), StagedColumn.SearchableText("body"), StagedColumn.Text("provenance")))
  private val Vectors = StagedTable("vectors_4", List(StagedColumn.Text("digest"), StagedColumn.Vector("embedding", 4)))
  private def chunk(ordinal: Int): StagedRow = StagedRow(ordinal, List(StagedValue.Text(s"c$ordinal"), StagedValue.Text(s"passage $ordinal é\u0000"), StagedValue.Text("")))
  private def staged(call: WireRequest, table: StagedTable): Boolean = call.query.contains("query" -> s"INSERT INTO ${table.name} FORMAT JSONEachRow")
  private def count(db: TestDatabase, table: StagedTable): Map[String, Long] =
    db.rows(s"SELECT stage, count() AS rows FROM ${table.name} GROUP BY stage").map(found => found.text("stage") -> found.whole("rows")).toMap

  private def engine(db: TestDatabase, wire: Wire): Resource[IO, ClickHouseEngine] =
    ClickHouseEngine.over(wire, Engines.config(db, Engines.Units), Pace.system).evalTap(_.createTables(List(Chunks, Vectors)))
  /** What a reader finds for the source: the rows of the stage its head names, if a head names one. */
  private def visible(engine: ClickHouseEngine, source: String): IO[Vector[StagedRow]] =
    engine.read(unit => unit.get("head", source).fold(Vector.empty[StagedRow])(head => unit.staged(Chunks, "ns", source, head.body, 0, 1000)))

  store.test("rows staged outside a unit are visible only once a committed unit names their stage, each INSERT under a token of its own") { db =>
    val wire = new RecordingWire(db.wire())
    run(engine(db, wire).use { engine =>
      for {
        stage <- engine.staging { staging =>
          val stage = staging.open(Chunks, "ns", "source")
          stage.insert((0 until 10).map(chunk))
          stage.insert((10 until 20).map(chunk))
          stage
        }
        before <- visible(engine, "source")
        landed <- IO.blocking(count(db, Chunks))
        _ <- engine.write { unit => unit.put(row("head", "source", unit.record(stage))) }
        after <- visible(engine, "source")
        page <- engine.read(_.staged(Chunks, "ns", "source", stage.id, 15, 3))
        elsewhere <- engine.read(unit => (unit.staged(Chunks, "other", "source", stage.id, 0, 10), unit.staged(Chunks, "ns", "source", "another-stage", 0, 10)))
      } yield {
        assertEquals((before, landed, stage.rows), (Vector.empty, Map(stage.id -> 20L), 20L))
        assertEquals(after, (0 until 20).map(chunk).toVector)
        assertEquals((page, elsewhere), ((15 until 18).map(chunk).toVector, (Vector.empty, Vector.empty)))
        val inserts = wire.requests.filter(staged(_, Chunks))
        assertEquals(inserts.map(_.query.toMap.apply("insert_deduplication_token")), List(stage.id + "/1", stage.id + "/2"))
        assertEquals(inserts.map(_.query.toMap).map(query => (query.get("insert_deduplicate"), query.get("max_threads"), query.get("max_insert_threads"), query.get("async_insert"))).distinct,
          List((Some("1"), Some("1"), Some("1"), Some("0"))))
        // The server keeps the staged tables' settings: every part of theirs is synced, as every part of control.
        val settings = db.rows("SELECT name, engine_full FROM system.tables WHERE database = currentDatabase() AND name IN ('control', 'head_chunks', 'vectors_4') ORDER BY name")
        assertEquals(settings.map(found => (found.text("name"), List("fsync_after_insert = 1", "fsync_part_directory = 1").forall(found.text("engine_full").contains))),
          Vector(("control", true), ("head_chunks", true), ("vectors_4", true)))
        assertEquals(new String(inserts.head.body, StandardCharsets.UTF_8).linesIterator.next(),
          s"""{"namespace":"ns","source":"source","stage":"${stage.id}","ordinal":0,"chunk_id":"c0","body":"passage 0 é\\u0000","provenance":""}""")
      }
    })
  }

  // Slice X9, item 5. A stage opened outside a unit takes its id's clock from the server, and read it by a statement
  // for each stage: a staging call that opens the five stages of a revision sent five of them (Chronicle's ingest).
  // One reading serves a call: the stages of a call count as older than they are by what the call has lasted, which
  // is what a stage opened inside a unit does by its unit's opening read.
  store.test("a staging call outside a unit reads the server's clock once, where it opens its first stage: every stage of the call carries that reading in its id, a call that opens no stage reads nothing, the next call reads the clock anew, and the stages are recorded as ever") { db =>
    val wire = new RecordingWire(db.wire())
    def clocks: Int = wire.requests.count(request => new String(request.body, StandardCharsets.UTF_8).startsWith("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp"))
    run(engine(db, wire).use { engine =>
      for {
        before <- IO(clocks)
        opened <- engine.staging { staging =>
          val first = staging.open(Chunks, "ns", "one")
          first.insert(List(chunk(0)))
          Thread.sleep(30)
          val others = List(staging.open(Chunks, "ns", "two"), staging.open(Vectors, "ns", "three"))
          others.head.insert(List(chunk(1)))
          first :: others
        }
        after <- IO(clocks)
        _ <- engine.staging(_ => ())
        idle <- IO(clocks)
        _ <- IO.sleep(30.millis)
        later <- engine.staging(_.open(Chunks, "ns", "four"))
        last <- IO(clocks)
        named <- engine.write { unit => opened.take(2).map(stage => unit.record(stage)).zip(List("one", "two")).map((id, source) => { unit.put(row("head", source, id)); id }) }
        seen <- List("one", "two").traverse(visible(engine, _))
      } yield {
        assertEquals((after - before, idle - after, last - idle), (1, 0, 1), "the clock's statements: of a call with three stages, of one with none, of the next call")
        assertEquals(opened.map(_.id.take(13)).distinct.size, 1, s"one reading for the call's stages: ${opened.map(_.id)}")
        assertEquals(opened.map(_.id).distinct.size, 3, "each stage has an id of its own")
        assert(later.id.take(13) > opened.head.id.take(13), s"the next call's reading is a later one: ${later.id} after ${opened.head.id}")
        assertEquals((named, seen.map(_.map(_.ordinal))), (opened.take(2).map(_.id), List(Vector(0L), Vector(1L))))
      }
    })
  }

  store.test("a stage is used once: two stages of one source hold their rows apart, and a reader sees those of the stage its head names") { db =>
    run(engine(db, db.wire()).use { engine =>
      for {
        first <- engine.staging { staging => val stage = staging.open(Chunks, "ns", "source"); stage.insert((0 until 3).map(chunk)); stage }
        second <- engine.staging { staging => val stage = staging.open(Chunks, "ns", "source"); stage.insert((0 until 5).map(chunk)); stage }
        _ <- engine.write(unit => unit.put(row("head", "source", unit.record(first))))
        one <- visible(engine, "source")
        // Inside a unit: staging holds the queue while it lasts (design 5.2 step 2).
        third <- engine.write { unit =>
          val stage = unit.staging.open(Chunks, "ns", "source")
          stage.insert((0 until 2).map(chunk))
          unit.put(row("head", "source", unit.record(stage)))
          stage.id
        }
        three <- visible(engine, "source")
      } yield {
        assertEquals(Set(first.id, second.id, third).size, 3)
        assertEquals((one.size, three.size), (3, 2))
        assertEquals(count(db, Chunks), Map(first.id -> 3L, second.id -> 5L, third -> 2L), "rows under stages nothing names stay in the table and are not read")
      }
    })
  }

  store.test("a stage whose INSERT was not acknowledged is abandoned: nothing more goes under it and no unit can record it, whatever landed") { db =>
    val proxy = new FaultProxy(db.server.uri)
    run(engine(db, db.wire(proxy.uri)).use { engine =>
      for {
        // The first INSERT under the stage lands and its answer is lost.
        _ <- IO(proxy.arm(_.parameter("query").contains("INSERT INTO head_chunks FORMAT JSONEachRow"), Fault.DropAnswer(() => ())))
        abandoned <- engine.staging { staging =>
          val stage = staging.open(Chunks, "ns", "source")
          val failed = try { stage.insert((0 until 10).map(chunk)); "acknowledged" } catch { case failure: ClickHouseFailure => failure.code }
          assertEquals(failed, "store-unavailable")
          intercept[IllegalArgumentException](stage.insert((10 until 20).map(chunk)))
          stage
        }
        refused <- engine.write { unit => intercept[IllegalArgumentException](unit.record(abandoned)); unit.put(row("note", "a", "the unit goes on without the stage")) }.attempt
        again <- engine.staging { staging => val stage = staging.open(Chunks, "ns", "source"); stage.insert((0 until 10).map(chunk)); stage }
        _ <- engine.write(unit => unit.put(row("head", "source", unit.record(again))))
        seen <- visible(engine, "source")
      } yield {
        assertEquals((refused.isRight, abandoned.rows, again.rows), (true, 0L, 10L))
        assertEquals(count(db, Chunks), Map(abandoned.id -> 10L, again.id -> 10L), "the abandoned stage's rows landed and nothing names them")
        assertEquals(seen, (0 until 10).map(chunk).toVector)
      }
    }.guarantee(IO(proxy.close())))
  }

  store.test("a staged INSERT answered by a 200 that is not the server's is not acknowledged: its stage is abandoned") { db =>
    val proxy = new FaultProxy(db.server.uri)
    run(engine(db, db.wire(proxy.uri)).use { engine =>
      for {
        _ <- IO(proxy.arm(_.parameter("query").contains("INSERT INTO head_chunks FORMAT JSONEachRow"), Fault.Replace(FaultProxy.Foreign)))
        abandoned <- engine.staging { staging =>
          val stage = staging.open(Chunks, "ns", "source")
          val answered = try { stage.insert((0 until 3).map(chunk)); "acknowledged" } catch { case failure: ClickHouseFailure => failure.code }
          assertEquals(answered, "store-unavailable")
          stage
        }
        refused <- engine.write { unit => intercept[IllegalArgumentException](unit.record(abandoned)).getMessage }
      } yield assertEquals((refused, abandoned.rows, count(db, Chunks)), ("requirement failed: the stage is abandoned or already recorded", 0L, Map(abandoned.id -> 3L)))
    }.guarantee(IO(proxy.close())))
  }

  store.test("a stage is recorded by one unit, whatever becomes of that unit, and takes no rows afterwards") { db =>
    run(engine(db, db.wire()).use { engine =>
      for {
        stage <- engine.staging { staging => val stage = staging.open(Chunks, "ns", "source"); stage.insert((0 until 4).map(chunk)); stage }
        failed <- engine.write[Unit] { unit => unit.put(row("head", "source", unit.record(stage))); throw new IllegalStateException("the unit fails after recording") }.attempt
        second <- engine.write { unit => intercept[IllegalArgumentException](unit.record(stage)); unit.head }
        late <- engine.staging(_ => intercept[IllegalArgumentException](stage.insert(List(chunk(4)))).getMessage)
        seen <- visible(engine, "source")
      } yield {
        assertEquals(failed.left.map(_.getMessage), Left("the unit fails after recording"))
        assertEquals((second, late, seen), (0L, "requirement failed: the stage takes no more rows", Vector.empty))
      }
    })
  }

  store.test("an acknowledged staged INSERT that is delivered a second time under its token is dropped") { db =>
    val wire = new RecordingWire(db.wire())
    run(engine(db, wire).use { engine =>
      for {
        stage <- engine.staging { staging => val stage = staging.open(Chunks, "ns", "source"); stage.insert((0 until 10).map(chunk)); stage }
        // What a transport that repeats a request would do: the same request again.
        again <- IO.blocking(wire.send(wire.requests.filter(staged(_, Chunks)).head).status)
      } yield assertEquals((again, count(db, Chunks)), (200, Map(stage.id -> 10L)))
    })
  }

  store.test("vectors are kept exactly and have the column's dimension; a row of another shape is refused before it is sent") { db =>
    val vectors = Vector(Vector(0.1f, -2.5f, 1.0e-7f, Float.MaxValue), Vector(0f, -0f, Float.MinPositiveValue, 3.4028233e38f))
    run(engine(db, db.wire()).use { engine =>
      for {
        stage <- engine.staging { staging =>
          val stage = staging.open(Vectors, "ns", "source")
          stage.insert(vectors.zipWithIndex.map((vector, ordinal) => StagedRow(ordinal, List(StagedValue.Text(s"digest-$ordinal"), StagedValue.Vector(vector)))))
          List(StagedRow(2, List(StagedValue.Text("d"), StagedValue.Vector(Vector(1f, 2f, 3f)))),
            StagedRow(2, List(StagedValue.Text("d"), StagedValue.Vector(Vector(1f, 2f, 3f, Float.NaN)))),
            StagedRow(2, List(StagedValue.Vector(Vector(1f, 2f, 3f, 4f)), StagedValue.Text("d"))),
            StagedRow(2, List(StagedValue.Text("d"))),
            StagedRow(-1, List(StagedValue.Text("d"), StagedValue.Vector(Vector(1f, 2f, 3f, 4f)))),
            StagedRow(4294967296L, List(StagedValue.Text("d"), StagedValue.Vector(Vector(1f, 2f, 3f, 4f)))),
            StagedRow(2, List(StagedValue.Text("lone \ud83d"), StagedValue.Vector(Vector(1f, 2f, 3f, 4f))))).foreach(bad => intercept[IllegalArgumentException](stage.insert(List(bad))))
          stage
        }
        _ <- engine.write(unit => unit.put(row("accepted", "job", unit.record(stage))))
        read <- engine.read(unit => unit.staged(Vectors, "ns", "source", unit.get("accepted", "job").get.body, 0, 10))
      } yield {
        assertEquals(read.map(_.values), vectors.zipWithIndex.map((vector, ordinal) => List(StagedValue.Text(s"digest-$ordinal"), StagedValue.Vector(vector))))
        assertEquals((stage.rows, count(db, Vectors)), (2L, Map(stage.id -> 2L)), "a refused row does not abandon the stage: nothing was sent")
      }
    })
  }

  store.test("a scope that staged rows and recorded their stage is dropped: the unit reads and commits the rest, the stage is abandoned, and its rows stay in the table under a stage nothing names") { db =>
    final class Refusal(val seen: Vector[StagedRow]) extends RuntimeException("refused by the operation")
    def named(unit: ReadView): Vector[StagedRow] = unit.get("head", "source").fold(Vector.empty[StagedRow])(head => unit.staged(Chunks, "ns", "source", head.body, 0, 1000))
    run(engine(db, db.wire()).use { engine =>
      for {
        first <- engine.staging { staging => val stage = staging.open(Chunks, "ns", "source"); stage.insert((0 until 3).map(chunk)); stage }
        _ <- engine.write(unit => unit.put(row("head", "source", unit.record(first))))
        own <- engine.write { unit =>
          val before = named(unit)
          val dropped = unit.staging.open(Chunks, "ns", "source")
          // Inside the scope the unit's own head names the stage, and the unit reads the stage's rows through it.
          val refusal = intercept[Refusal](unit.attempt {
            dropped.insert((0 until 5).map(chunk))
            unit.put(row("head", "source", unit.record(dropped)))
            throw new Refusal(named(unit))
          })
          val after = named(unit)
          intercept[IllegalArgumentException](unit.record(dropped))
          intercept[IllegalArgumentException](dropped.insert((5 until 6).map(chunk)))
          // A stage that the dropped scope only opened and filled is open as before, and one recorded in a kept scope is recorded.
          val opened = intercept[Refusal](unit.attempt { val stage = unit.staging.open(Chunks, "ns", "other"); stage.insert((0 until 4).map(chunk)); unit.put(row("note", "a", stage.id)); throw new Refusal(Vector.empty) })
          val kept = unit.staging.open(Chunks, "ns", "source")
          unit.attempt { kept.insert((0 until 2).map(chunk)); unit.put(row("head", "source", unit.record(kept))) }
          unit.put(row("note", "b", "the rest"))
          (before.size, refusal.seen.size, after.size, named(unit).size, opened.seen.size, dropped.id, kept.id)
        }
        seen <- visible(engine, "source")
        notes <- engine.read(_.range(KeyRange("note", "", None, 10, reverse = false)).map(found => found.key -> found.body))
        later <- engine.write { unit => intercept[IllegalArgumentException](unit.record(first)); unit.head }
      } yield {
        val (before, inside, after, afterKept, _, dropped, kept) = own
        assertEquals((before, inside, after, afterKept), (3, 5, 3, 2))
        assertEquals((seen, notes, later), ((0 until 2).map(chunk).toVector, Vector("b" -> "the rest"), 2L))
        val landed = count(db, Chunks)
        assertEquals((landed(first.id), landed(dropped), landed(kept), landed.values.sum), (3L, 5L, 2L, 14L), "the rows of the dropped scope's stages stay in the table")
        assertEquals(db.rows(s"SELECT count() AS rows FROM control WHERE body = '$dropped'").map(_.whole("rows")), Vector(0L), "no row names the abandoned stage")
      }
    })
  }

  // The independent review's finding 5: a `Stage` keeps the client of the engine that opened it, and a unit of another
  // engine recorded it all the same, and committed a row that names rows its own database does not hold.
  store.test("a unit records only a stage that its own engine opened: one opened through an engine over another database is refused before anything is sent, and stays that engine's to record") { db =>
    val other = new TestDatabase(db.server)
    try {
      val (here, there) = (new RecordingWire(db.wire()), new RecordingWire(other.wire()))
      run((engine(db, here), engine(other, there)).tupled.use { (mine, foreign) =>
        for {
          // Rows staged and acknowledged in the other engine's database, under the same table's name.
          stage <- foreign.staging { staging => val stage = staging.open(Chunks, "ns", "source"); stage.insert((0 until 3).map(chunk)); stage }
          sent <- IO((here.requests.size, there.requests.size))
          recorded <- mine.write { unit =>
            val refused = scala.util.Try(unit.record(stage)).toEither.left.map(error => error.getClass.getSimpleName -> error.getMessage)
            // What a unit does with the id of a stage it recorded; the unit goes on after a refusal.
            refused.foreach(id => unit.put(row("head", "source", id)))
            unit.put(row("item", "a", "the unit goes on"))
            refused
          }
          during <- IO((here.requests.drop(sent._1).map(Sent.of).collect { case commit: Sent.Commit => commit.rows.size }, there.requests.size - sent._2))
          named <- mine.read(unit => unit.get("head", "source").map(head => unit.staged(Chunks, "ns", "source", head.body, 0, 1000).size))
          // The stage is as it was: the engine that opened it records it, once.
          theirs <- foreign.write { unit => unit.put(row("head", "source", unit.record(stage))) }.attempt.map(_.left.map(_.getMessage))
          found <- visible(foreign, "source")
        } yield {
          // The unit sent one block, of its header and the one row it wrote after the refusal; no row of its state names the stage.
          assertEquals((recorded, during, named, theirs), (Left("IllegalArgumentException" -> "requirement failed: a stage is recorded by a unit of the engine that opened it"), (List(2), 0), None, Right(())),
            "a unit of another engine recorded the stage and committed a row that names it: a reader of that row finds that many of its three rows, and the stage's own engine can record it no more")
          assertEquals((found, count(other, Chunks), count(db, Chunks)), ((0 until 3).map(chunk).toVector, Map(stage.id -> 3L), Map.empty[String, Long]))
        }
      })
    } finally other.close()
  }
}

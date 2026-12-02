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
}

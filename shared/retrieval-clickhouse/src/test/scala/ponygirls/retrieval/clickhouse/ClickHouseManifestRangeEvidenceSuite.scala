package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import io.circe.syntax.*
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures

/** Range rows as a stage's physical partition stores them. The first cases show what the readers that exist before
  * the evidence reader cannot see: the stored rows are read back by a statement of the test's own, not by a reader
  * of the library. */
final class ClickHouseManifestRangeEvidenceSuite extends ServerSuite {
  import ManifestRows.*
  import ManifestWire.given
  import ReverseFixture.*

  private val Source = "session"
  private def chunk(n: Int): InputChunk = InputChunk(s"id-$n", s"alpha $n", ControlledFixtures.provenance)

  /** A stage that appends one range per part, sealed and installed through the writer. */
  private def stage(local: Store, life: Incarnation, version: String, parts: Vector[Vector[InputChunk]]): (StageToken, ManifestPin) = {
    val pieces = parts.flatten
    val (token, _, _) = local.begin(Source, life, version, pieces)
    var progress = StageProgress.Empty
    parts.foreach { part =>
      progress = local.write(_.stagePart(token, StagePart.Chunks(progress.next, part, Vector.fill(part.size)(None)))(Authority))
    }
    var sealing = SealProgress(0, false)
    while (!sealing.sealedVersion) {
      val next = local.write(_.sealStage(token, progress, sealing.checked)(Authority))
      assert(next.sealedVersion || next.checked > sealing.checked)
      sealing = next
    }
    token -> local.write(_.installStage(token)(Authority))
  }

  /** What `control` holds for the stage's ranges: the newest version of every key, no row the server deleted. */
  private def stored(db: TestDatabase, local: Store, token: StageToken): Vector[(String, Long, Long)] = {
    val prefix = local.read(view => new Keys(index(token.namespace), view).range(token, 0).dropRight(ManifestWire.digit(0).length))
    assert(prefix.forall(c => c.isLetterOrDigit || "/-_".contains(c)))
    db.rows(s"""SELECT key, argMax(n1, seq) AS n1, argMax(n2, seq) AS n2 FROM control
      |WHERE kind = '$Range' AND startsWith(key, '$prefix') GROUP BY key HAVING argMax(deleted, seq) = 0 ORDER BY key""".stripMargin)
      .map(r => (r.text("key").stripPrefix(prefix), r.whole("n1"), r.whole("n2")))
  }

  store.test("a clean end probe and a leading sample do not enumerate a second start inside the count") { db =>
    val main = index("range-overlap")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val pieces = Vector(chunk(0), chunk(1))
      val (token, pin) = stage(local, life, "overlap", Vector(pieces))
      val original = local.read { view => view.get(Range, new Keys(main, view).range(token, 0)).get }
      val address = local.read(view => new Keys(main, view).range(token, 1))
      val inside = original.copy(key = address, columns = original.columns.copy(n1 = 1L, n2 = 1L),
        body = Bodies.parse(original).deepMerge(Json.obj("partFirst" -> 1.asJson)).noSpaces)
      local.raw(_.put(inside))
      assertEquals(stored(db, local, token), Vector((ManifestWire.digit(0), 0L, 2L), (ManifestWire.digit(1), 1L, 1L)))
      local.read { view =>
        assertEquals(main.reads(view).manifestPieces(Source, pin, 0, 1).map(_.chunkId), Vector(pieces.head.id))
        assertEquals(ClickHouseManifestReverse.probeRangeEnd(view, main, Source, life, pin), None)
      }
    }}.unsafeRunSync()
  }

  store.test("an interior range that is gone is not seen by a leading sample or by the end probe") { db =>
    val main = index("range-gap")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val parts = Vector.tabulate(3)(n => Vector(chunk(n)))
      val (token, pin) = stage(local, life, "gap", parts)
      assertEquals(stored(db, local, token).map(_._2), Vector(0L, 1L, 2L))
      local.raw(view => view.delete(Range, new Keys(main, view).range(token, 1)))
      assertEquals(stored(db, local, token).map(_._2), Vector(0L, 2L))
      local.read { view =>
        assertEquals(main.reads(view).manifestPieces(Source, pin, 0, 1).map(_.chunkId), Vector("id-0"))
        assertEquals(ClickHouseManifestReverse.probeRangeEnd(view, main, Source, life, pin), None)
      }
    }}.unsafeRunSync()
  }

  store.test("two ranges at or beyond the count show the end probe only the first") { db =>
    val main = index("range-surplus")
    engine(db, main).use { eng => IO.blocking {
      val local = new Store(eng, main)
      val life = local.create(Source)
      val (token, pin) = stage(local, life, "surplus", Vector(Vector(chunk(0))))
      val original = local.read { view => view.get(Range, new Keys(main, view).range(token, 0)).get }
      val extra = local.read { view =>
        val keys = new Keys(main, view)
        Vector(1, 2).map(n => original.copy(key = keys.range(token, n), columns = original.columns.copy(n1 = n.toLong)))
      }
      extra.foreach(row => local.raw(_.put(row)))
      assertEquals(stored(db, local, token).map(_._2), Vector(0L, 1L, 2L))
      assertEquals(local.read(ClickHouseManifestReverse.probeRangeEnd(_, main, Source, life, pin)), Some(ClickHouseManifestReverse.RangeTail(1, 1)))
    }}.unsafeRunSync()
  }
}

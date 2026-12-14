package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.*
import java.time.Instant
import java.util.UUID
import ponygirls.retrieval.{EmbeddingManifest, ManifestSource}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestHistory, ClickHouseManifestLedger}
import scala.util.Try

final class ClickHouseHeldVerifyMovementTest extends munit.FunSuite {
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHouseHeldVerifyFixture.*
  import ClickHousePiecesFillFixtures.Owner
  import ClickHouseSearchFillFixture.load
  import HeldSearchVerify.*
  import Result.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    try ClickHouseFixture(run) finally println(s"held verify: $name (load $before to $load)")
  }

  check("lost authority at the negative second look and between content pages is movement") { f =>
    val w = world(f)
    val input = w.request(1, None, 0, "first revision")
    val claim = w.claim(input)
    assert(w.storage.publishProblems(claim, new SyntheticRows(claim, 1, 2, w.config.embedding.dimensions)))
    val id = claim.sessionId
    val e = new Earlier(f, w)
    val catalog = IndexProfileCatalog.current(e.config)
    val receipt = new HeldRestoreSwitch(e.lane()).install(e.seal(id))
    val reading = lane(e.storage, catalog)
    val restoreTags = removePublishedTags(w, id)
    val repairedLegacy = run(new Lane {
      private var restored = false
      def read[A](step: Step)(work: Reading => A): A =
        try reading.read(step)(work) finally if (step == Step.Header && !restored) {
          restoreTags()
          restored = true
        }
    })
    assert(!repairedLegacy._1)
    assert(repairedLegacy._2.exists {
      case Finding(Address.Publication(source, _, _), Moved) => source == id.toString
      case _ => false
    }, repairedLegacy._2.toString)
    assert(!repairedLegacy._2.exists(_.result == Legacy(HeldPiecesProof.Reason.Attributes)))

    val orphan = UUID.randomUUID()
    e.units.writeJoined((_, _, ix, _) => HeadDualWrite.install(ix, Owner, orphan, 1, input, None))
    assert(e.units.readSnapshot((_, _, ix, _) => ix.manifestHead(orphan.toString)).nonEmpty)
    val reset = replaceAnchor(w, receipt)
    val before = state(f, w)
    val bad = run(reading)
    assert(!bad._1)
    assert(bad._2.exists(_.result == Orphan))
    assert(bad._2.exists(f => f.address == Address.Publication(id.toString, None, Some(2)) && f.result == InconsistentReceipt))
    assertEquals(state(f, w), before)
    var restored = false
    val repaired = run(reading, IO {
      if (!restored) { reset(); restored = true }
    })
    assert(restored && !repaired._1 && repaired._2.contains(named(id, 2, Moved)))

    def turn(stepToChange: Step)(change: => Unit) = new Lane {
      private var changed = false
      def read[A](step: Step)(work: Reading => A): A = {
        val answer = reading.read(step)(work)
        if (step == stepToChange && !changed) { change; changed = true }
        answer
      }
    }
    val fromSeek = run(turn(Step.SourceSeek) {
      val next = w.storage.ingest(Owner, w.request(1, Some(input.source), claim.revision, "next ingest head"))
      assert(next.revision > claim.revision)
    })
    assert(fromSeek._2.contains(Finding(Address.Publication(id.toString, None, None), Moved)))
    val fromContent = run(turn(Step.Content) {
      e.units.writeJoined((_, _, ix, _) => ix.purgeManifest(id.toString, receipt.life))
      assertEquals(e.point(id).head, None)
    })
    assert(!fromContent._1 && fromContent._2.exists(f => f.result == Moved && (f.address match {
      case Address.Publication(source, _, Some(2)) => source == id.toString
      case _ => false
    })))
    assert(!fromContent._2.exists(_.result == HeldResolvedPrefix))
  }

  check("absent-source borrows expire and a later occurrence of the same ledger value refuses reopening") { f =>
    val w = world(f)
    val namespace = EmbeddingLedger.namespace
    val ledger = new ClickHouseManifestLedger(namespace)
    val manifest = EmbeddingManifest(w.catalog.preferred.embedding, None)
    val adopted = w.storage.writing(v => ledger.on(v).adopt(manifest, ManifestSource.Declared, Instant.parse("2026-01-01T00:00:00Z")))
    val reading = lane(w.storage, w.catalog)
    val before = state(f, w)
    val id = UUID.randomUUID()
    val (escaped, index, proof, journal) = reading.read(Step.Header) { page =>
      val (proof, journal) = page.borrow(id) { (proof, journal) =>
        assertEquals(proof.subject(), HeldPiecesWork.Subject.Absent)
        assertEquals(journal.current, None)
        val (_, foreign) = UploadHooks.started("foreign-held-reading")(Try(page.source(id)).failed.get)
        assert(UploadHooks.outcome(foreign).isInstanceOf[IllegalStateException])
        proof -> journal
      }
      intercept[IllegalStateException](proof.subject())
      intercept[IllegalStateException](journal.current)
      (page, page.index, proof, journal)
    }
    intercept[IllegalStateException](escaped.source(id))
    intercept[IllegalStateException](index.incarnation(id.toString))
    intercept[IllegalStateException](proof.checkpoint())
    intercept[IllegalStateException](journal.current)
    assertEquals(run(reading), (true, Vector.empty))
    assertEquals(state(f, w), before)

    val first = ClickHouseManifestHistory.nativeKey(namespace, 1L)
    val second = ClickHouseManifestHistory.nativeKey(namespace, 2L)
    w.storage.writing { v => v.put(v.get(ClickHouseManifestLedger.Kind, first).get.copy(key = second)) }
    val observed = w.storage.reading(v => ClickHouseManifestHistory.get(v, namespace, 2L, v.maxAnswerBytes))
    assert(observed.exists(entry => entry.place == 2L && entry.adoption == adopted))
    assertEquals(intercept[DomainError](reading.read(Step.Header)(_.source(id))).code, ClickHouseHeldReading.OccurrenceChanged)
    val after = state(f, w)
    val (clean, findings) = run(reading)
    assert(!clean && findings.exists(_.result == Unproved(Step.SourceSeek, Failure.Domain(ClickHouseHeldReading.OccurrenceChanged))))
    assertEquals(state(f, w), after)
  }
}

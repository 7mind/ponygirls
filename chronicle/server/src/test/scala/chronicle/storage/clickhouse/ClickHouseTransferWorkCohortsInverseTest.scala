package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.{Operation, OwnerReindexResult, Result}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind, Value}
import java.time.Instant
import java.util.UUID

final class ClickHouseTransferWorkCohortsInverseTest extends munit.FunSuite {
  private val config = ClickHouseFixture.config
  private val catalog = IndexProfileCatalog.current(config)
  private val declaration = ArchiveDeclaration.of(config, catalog)
  private val handler = new ClickHouseOwnerReindex(catalog, config.indexingPolicy, (_, _, _) => ())

  test("the immutable selection uses the receipt profile even if the request projection changes") { ClickHouseFixture { f =>
    val product = f.storage()
    product.start(declaration, _ => ())
    val request = UUID.randomUUID()
    val preview = product.reading(handler.plan(_, "a"))
    def apply(profile: String) = product.writing(handler.apply(_, "a", request, profile, preview.selectionHash, true))
    val first = apply(preview.targetProfile)
    product.writing { view =>
      val prior = CohortRows.request(view, "a", request).get
      val original = ClickHouseTransferWorkCohortsProducts.project(prior)
      val result = Result.OwnerReindexed(Wire.decode(OwnerReindexResult.codecJson, original.result.asInstanceOf[Value.SemanticJson].json))
      val operation = Operation.ApplyOwnerReindex(first.targetProfile, preview.selectionHash, true)
      val binding = Wire.hash(Wire.canonical(Wire.encode(Operation.codecJson, operation)))
      val restored = ClickHouseTransferWorkCohortsProducts.request(original.copy(targetProfile = "canonical-projection"),
        Some(ClickHouseTransferWorkCohortsProducts.Receipt(binding, () => result)))
      view.put(CohortRequestRow.row(restored))
    }
    assertEquals(apply(preview.targetProfile), first)
    assertEquals(intercept[DomainError](apply("canonical-projection")).code, "conflict")
  }}

  test("ordinary native purge still folds progress and the inverse refuses invented identities") { ClickHouseFixture { f =>
    val product = f.storage()
    product.start(declaration, _ => ())
    val source = product.ingest("a", Fixtures.snapshot())
    val request = UUID.randomUUID()
    val preview = product.reading(handler.plan(_, "a"))
    val first = product.writing(handler.apply(_, "a", request, preview.targetProfile, preview.selectionHash, true))
    val identity = MemberRef("a", request, source.sessionId)
    assert(product.reading(CohortRows.member(_, identity)).nonEmpty)
    assert(product.mutations.mutate("a")(_.purge(source.sessionId)))
    val before = product.reading(handler.status(_, "a", request))
    assert(product.writing(RetirementCleanup.purgeStep(_, "a", source.sessionId)))
    assertEquals(product.writing(handler.apply(_, "a", request, preview.targetProfile, preview.selectionHash, true)), first)
    assertEquals(product.reading(handler.status(_, "a", request)), before)
    assertEquals(product.reading(CohortRows.member(_, identity)), None)
    val refused = intercept[TransferFailure](product.reading { view =>
      ClickHouseTransferWorkCohortsProducts.project(CohortRows.request(view, "a", request).get)
    })
    assertEquals((refused.code, refused.kind), (Refusal.InvalidRecord, Some(Kind.CohortRequest)))
  }}

  test("two request creation instants a microsecond apart do not tie by UUID") {
    val older = Instant.parse("2026-03-01T04:05:06.128101Z")
    val newer = older.plusNanos(1000L)
    val high = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
    val low = UUID.fromString("00000000-0000-0000-0000-000000000001")
    def inverse(at: Instant, request: UUID): LatestRequest = {
      val row = LatestRequestRow.row("a" -> LatestRequest(at.toEpochMilli, request, CohortStamp.remainder(at)))
      LatestRequestRow.value(row)._2
    }
    val previous = inverse(older, high)
    val candidate = inverse(newer, low)
    assert(candidate.after(previous))
  }
}

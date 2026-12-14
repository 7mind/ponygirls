package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import ManifestArchiveInterfaces.*
import ManifestArchiveMongoMeasurement.{door, east, published, query}

final class ManifestArchiveMongoStoreTest extends ManifestArchiveStoreContract {
  // A limit of this leg (owner decision Q604): the contract case "distinct per-window restrictions are replayable
  // complete ids, including present-empty and more than a thousand" completed in 29.061 s at a host load of 40.56,
  // 26.153 s at 33.64 and 22.107 s at 34.70, within a tenth of the 30 seconds it had. About three times the largest:
  // 90 seconds. Set by the coordinator, not by the unit.
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(90, java.util.concurrent.TimeUnit.SECONDS)
  protected def withFixture(config: Config)(work: ManifestArchiveStoreContract.Fixture => Unit): Unit =
    ManifestArchiveMongoFixture(config)(work)

  test("real MongoDB table and cards preserve envelope escapes, the Archive fold, nanos, and the named witness") {
    ManifestArchiveMongoFixture(Fixtures.config()) { f =>
      val escaped = s"quoted \"\\${11.toChar} İΣ"
      val (id, chunk) = published(f, escaped, "İΣ")
      val base = Fixtures.snapshot()
      val first = "2026-12-13T04:05:06.123456781Z"
      val second = "2026-12-13T04:05:06.123456782Z"
      val a = f.store.archive.ingest("a", base.copy(metadata = base.metadata.copy(title = "a", project = Some("other"), startedAt = Some(first)))).sessionId
      f.store.archive.ingest("a", Fixtures.snapshot().copy(metadata = base.metadata.copy(title = "b", startedAt = Some(second))))
      val index = door(f)
      val table = index.planBrowse("a", query(s"after:$first before:$second")).execute("a", Nil)
      assertEquals((table.total, table.rows.map(_.head.id)), (1L, List(a)))
      val folded = index.planBrowse("a", query("project:\"i̇ς\"")).execute("a", Nil)
      assertEquals(folded.rows.map(r => (r.head.id, r.head.metadata.title)), List(id -> escaped))
      assertEquals(f.observations, Vector.empty)
      val cards = index.planSearch("a", query("mode:semantic copper", relevance = true), ReadBudget.unrestricted)
        .execute("a", List(ArchiveVector("copper", east)))
      assertEquals(cards.page.rows.map(_.head.id), List(id))
      assertEquals(cards.page.rows.head.matchedView, Some(f.store.archive.session("a", id).view))
      assertEquals(f.fetchedPieces, Vector(chunk.id))
      f.replaceInstallWithoutReceipt(id)
      val lexical = index.planSearch("a", query("mode:lexical copper"), ReadBudget.unrestricted)
      assertEquals(intercept[DomainError](lexical.execute("a", Nil)).code, "projection")
      assertEquals(f.fetchedPieces, Vector(chunk.id))
    }
  }

  test("revocation during caller admission delivers snapshot cards but hides them on the next read") {
    ManifestArchiveMongoFixture(Fixtures.config()) { f =>
      val (id, chunk) = published(f, "shared", "project")
      val group = java.util.UUID.randomUUID()
      val invite = java.util.UUID.randomUUID()
      f.store.mutations.mutate("a") { u => u.created(group, "Readers"); u.invited(invite, group, "b") }
      f.store.mutations.mutate("b")(_.accepted(invite, group))
      val index = door(f)
      val q = query("mode:lexical copper")
      val visible = index.planSearch("b", q, ReadBudget.unrestricted).execute("b", Nil)
      assertEquals(visible.page.rows.map(_.head.id), List(id))
      assertEquals(f.fetchedPieces, Vector(chunk.id))
      var revoked = false
      val caller = ReadBudget.admitted(new ReadAdmission {
        def consume(bytes: Long): Unit = if (!revoked) {
          f.store.mutations.mutate("a")(_.removed(group, "b"))
          revoked = true
        }
      })
      val delivered = index.planSearch("b", q, caller).execute("b", Nil)
      assert(revoked)
      assertEquals(delivered, visible)
      val fetched = f.fetchedPieces
      val next = index.planSearch("b", q, ReadBudget.unrestricted).execute("b", Nil)
      assertEquals(next.page.total, 0L)
      assertEquals(next.page.rows, Nil)
      assertEquals(next.evidence, Nil)
      assertEquals(f.fetchedPieces, fetched)
    }
  }

  test("one readable head beyond the envelope refuses the entire count and id restriction") {
    ManifestArchiveMongoFixture(Fixtures.config()) { f =>
      f.backgroundHeads(ManifestArchiveMongoStatements.HeadLimit)
      f.store.archive.ingest("a", Fixtures.snapshot())
      val q = query("project:envelope")
      val page = ManifestArchiveRules.page(Surface.Table, "a", q)
      val refused = intercept[DomainError](f.joined.joined("a", page, ReadBudget.unrestricted)(_.fields.browse()))
      assertEquals(refused.code, "read-budget")
      val formula = ArchiveExpression.parse(q.expression).expression
      val idsRefused = intercept[DomainError](f.joined.joined("a", page, ReadBudget.unrestricted)(_.fields.qualifyingIds(formula)))
      assertEquals(idsRefused.code, "read-budget")
      assertEquals(f.observations, Vector.empty)
      assertEquals(f.fetchedPieces, Vector.empty)
    }
  }
}

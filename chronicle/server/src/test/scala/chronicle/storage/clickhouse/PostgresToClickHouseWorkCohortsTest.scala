package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.api.{ClientEnvelope, Operation, Result}
import chronicle.storage.transfer.{Fixtures as TransferFixtures, *}
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport.*
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.Engines
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseWorkCohortsTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val kinds = Authority ++ Vector(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget,
    Logical.Source, Logical.IngestReceipt, Logical.CohortRequest, Logical.CohortMember, Logical.ValueBlock)
  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-cohort-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def drain(read: PostgresTransferPreparation, kind: Logical, bounds: Bounds): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      if (left <= 0) throw TransferFailure(Refusal.Limit, Some(kind))
      read.page(kind, at, bounds).flatMap { page =>
        page.check(kind, at, ExportWitness.Source(read.frozen).snapshot, bounds)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 32)
  }
  private def digest(op: Operation): String = Wire.hash(Wire.canonical(Wire.encode(Operation.codecJson, op)))

  test("product-written rebuild, renewed retry, exact effects and owner-scoped replay survive freeze and reopen") {
    postgres { base =>
      val config = AccountFixtures.switchedOn(base)
      started(config) { db =>
        val pg = new PostgresArchive(db, config)
        val owners = new PostgresOwnerReindex(db)
        val auth = new Auth(db, config)
        val (_, a) = AccountFixtures.session(auth, "a")
        val (_, b) = AccountFixtures.session(auth, "b")
        val first = pg.ingest("a", Fixtures.snapshot())
        val second = pg.ingest("a", Fixtures.snapshot())
        def claim(): Claim = pg.claim(pg.knownProfiles, ClaimScope.Owner("a"), 300).get
        def publish(c: Claim): Unit = assert(ProblemPublicationFixtures.publish(pg, c, db.profiles))
        publish(claim()); publish(claim())
        val older = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
        val newer = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val plan = auth.previewOwnerReindex(a)
        val rebuildOp = Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, true)
        val expected = auth.mutate(a, ClientEnvelope(older, rebuildOp))
        val otherPlan = auth.previewOwnerReindex(b)
        auth.mutate(b, ClientEnvelope(older, Operation.ApplyOwnerReindex(otherPlan.targetProfile, otherPlan.selectionHash, true)))
        publish(claim())
        val failed = claim()
        pg.fail(failed, UnmatchedDecision.code)
        val retry = auth.previewMassRetry(a)
        val retryOp = Operation.ApplyMassRetry(retry.targetProfile, retry.selectionHash, true)
        val renewed = auth.mutate(a, ClientEnvelope(newer, retryOp))
        assert(renewed.isInstanceOf[Result.MassRetried])
        publish(claim())
        Vector(first, second).foreach(r => assert(auth.mutate(a, ClientEnvelope(UUID.randomUUID(), Operation.Purge(r.sessionId))).isInstanceOf[Result.Mutation]))
        val instant = Instant.parse("2026-03-01T04:05:06.128101Z")
        val alternative = IndexProfileCatalog.current(config.copy(annotation = config.annotation.copy(model = "other annotation")))
        db.transaction { c =>
          for ((id, stamp) <- Vector(older -> instant, newer -> instant.plusNanos(1000L)))
            assertEquals(Sql.exec(c, "UPDATE ch_reindex_requests SET created_at=?::timestamptz WHERE owner=? AND request_id=?", stamp.toString, "a", id), 1)
          alternative.register(c)
          val switch = OwnerProfileSwitch.preview(c, "a", alternative)
          OwnerProfileSwitch.apply(c, "a", OwnerProfileSwitch.Apply(UUID.randomUUID(), switch.targetProfile, switch.selectionHash), alternative)
        }
        val status = Vector(owners.status("a", older), owners.status("a", newer), owners.status("b", older))
        assertEquals((status(0).complete, status(0).superseded, status(1).complete, status(2).total), (1L, 1L, 1L, 0L))
        assert(owners.completed("a"))
        assertEquals(auth.mutate(a, ClientEnvelope(older, rebuildOp)), expected)
        val input = inputs(config, db)
        val binding = input.binding
        val fence = new PostgresTransferFence(db, binding)
        ClickHouseFixture { f =>
          def head: Long = f.db.rows("SELECT max(seq) AS h FROM control").head.whole("h")
          val opened = ClickHouseTransferSliceOpen.resource(Engines.config(f.db, Engines.Units), input.declaration,
            binding.placement, binding.accountKeyIdentity, binding.adoption, binding.policy, Wide)
          def footprint: IO[Long] = IO.blocking {
            f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")
          }
          def elapsed(from: Long, until: Long): Double = (until - from) / 1e9
          val prepared = for {
            path <- directory
            empty <- Resource.eval(opened.use(pristine))
            frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
            read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, config.indexingPolicy.defaultEnabled, None)
          } yield read
          val imported = prepared.use { read => for {
            _ <- read.prepareForSeal(Wide, Single)
            small <- kinds.traverse(k => drain(read, k, Single).map(k -> _)).map(_.toMap)
            _ <- IO {
              assertEquals(small(Logical.Source).collect { case s: Record.Source if s.tombstone => s.session }.toSet, Set(first.sessionId, second.sessionId))
              val members = small(Logical.CohortMember).collect { case m: Record.CohortMember => m }
              val oldFailed = members.find(m => m.request == older && m.session == failed.sessionId).get
              assert(oldFailed.completed.isEmpty && oldFailed.retirement.nonEmpty && oldFailed.previous.nonEmpty)
            }
            // The real Archive needs only tombstones and permanent ingest receipts for these purged sessions.
            source = TransferFixtures.frozenSlice(read.frozen, small,
              (k, after, bounds) => read.page(k, after, bounds), read.requireUnchanged)
            manifest <- source.exporting(Wide)(ExportView.scan(_, Wide))
            slice = Slice(source, manifest, Reservation(read.frozen, manifest.root), small)
            from <- IO.monotonic
            staged <- opened.use(copy(_, slice, Wide))
            copiedAt <- IO.monotonic
            copyBytes <- footprint
            done <- opened.use { t => for {
              start <- IO.monotonic
              _ <- fill(t, slice.reservation, Wide, staged)
              ready <- IO.monotonic
              readyBytes <- footprint
              verified <- verify(t, slice, Single)
              checked <- IO.monotonic
              retired = Retirement(slice.reservation, verified, UUID.randomUUID())
              result <- t.complete(verified, retired, None)
              _ <- IO {
                val archive = ClickHouseTransferArchiveImport.kinds.toVector.sortBy(_.id).flatMap { k =>
                  small.get(k).filter(_.nonEmpty).map(rows => s"$k=${rows.size}/${rows.iterator.map(encode(_).size.toLong).sum}B")
                }.mkString(", ")
                val rows = small.valuesIterator.map(_.size).sum
                val copySeconds = elapsed(from.toNanos, copiedAt.toNanos)
                val fillSeconds = elapsed(start.toNanos, ready.toNanos)
                val readSeconds = elapsed(ready.toNanos, checked.toNanos)
                println(f"cohorts pair: $archive; $rows rows total; copy ${rows / copySeconds}%.2f rows/s; " +
                  f"validate+promote ${rows / fillSeconds}%.2f rows/s; readback ${rows / readSeconds}%.2f rows/s; " +
                  s"sampled active-part peak ${copyBytes.max(readyBytes)} bytes")
              }
            } yield (verified, retired, result) }
            beforeComplete <- IO.blocking(head)
            _ <- opened.use(t => t.complete(done._1, done._2, None).map(r => assertEquals(r, done._3)))
            _ <- IO.blocking(assertEquals(head, beforeComplete))
          } yield small(Logical.CohortMember).collect { case m: Record.CohortMember => m } }.unsafeRunSync()
          val product = f.storage(f.engine(), config)
          val handler = new ClickHouseOwnerReindex(db.profiles, config.indexingPolicy, (_, _, _) => ())
          assertEquals(product.reading(v => Vector(handler.status(v, "a", older), handler.status(v, "a", newer), handler.status(v, "b", older))), status)
          assert(product.reading(handler.completed(_, "a")))
          val before = head
          val direct = product.writing(handler.apply(_, "a", older, plan.targetProfile, plan.selectionHash, true))
          val answer = expected.asInstanceOf[Result.OwnerReindexed].result
          assertEquals(direct, OwnerReindexOutcome(answer.requestId, answer.targetProfile, answer.heads, answer.queued, answer.alreadyCurrent, answer.invalidatedClaims))
          assertEquals(intercept[DomainError](product.writing(handler.apply(_, "a", older, plan.targetProfile, Wire.hash("other selection"), true))).code, "conflict")
          assertEquals(head, before)
          def cohortProducts = product.reading { view =>
            Vector(CohortRequestRow.kind, LatestRequestRow.kind, CohortMemberRow.kind, RunMemberLinkRow.kind, SourceMemberLinkRow.kind)
              .flatMap(kind => OwnerOperationRows.rows(view, kind, ""))
          }
          def immutableReceipt = product.reading(MutationRow.get(_, "a", newer))
          val rowsBefore = cohortProducts
          val receiptBefore = immutableReceipt
          val replay = product.mutations.mutate("a")(_.receipted(newer, digest(retryOp), None)(fail("retry selection reran")))
          assert(replay.replayed)
          assertEquals(replay.result, renewed)
          assertEquals(immutableReceipt, receiptBefore)
          assertEquals(cohortProducts, rowsBefore)
          // The ordinary mutation path's mutex buffers its fence row on a receipt hit: that is the only movement.
          val changes = f.db.rows(s"SELECT kind, key FROM control WHERE seq > $before AND kind != 'commit'")
            .map(r => r.text("kind") -> r.text("key")).toVector
          assertEquals(changes, Vector(AccountFenceRow.row.kind -> AccountFenceRow.row.key))
          assertEquals(product.reading(CohortRows.latest(_, "a")).map(_.request), Some(newer))
          assertEquals(product.reading(CohortRows.byRequest(_, "b", older).toVector), Vector.empty)
          imported.foreach { m =>
            assertEquals(product.reading(CohortRows.byRun(_, m.owner, m.run.job, m.run.run)), None)
            assertEquals(product.reading(CohortRows.bySource(_, m.owner, m.session).toVector), Vector.empty)
            assert(!product.writing(RetirementCleanup.purgeStep(_, m.owner, m.session)))
          }
          assertEquals(product.reading(v => handler.status(v, "a", older)), status.head)
        }
      }
    }
  }
}

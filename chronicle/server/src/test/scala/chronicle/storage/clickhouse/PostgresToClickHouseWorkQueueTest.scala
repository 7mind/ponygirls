package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressAck, CollectorProgressUpdate, JobState as NativeState, RawFile}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseWorkQueueTest extends munit.FunSuite {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by a unit). Largest completed case, of 1 completed case runs kept: 231.4 s on 13 December 02:35 UTC, host load not recorded.
  // Three times that, rounded up to 15 s: 705 s (before: the leg bound of 5 minutes).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(705, java.util.concurrent.TimeUnit.SECONDS)
  private val focus = Set(Logical.Job, Logical.Collector)
  private val kinds = Pair.Authority.toSet ++ ClickHouseTransferArchiveImport.kinds ++ ClickHouseTransferRegistry.kinds ++ focus + Logical.ValueBlock
  private val olderWait = Instant.parse("2026-03-04T05:06:07.123456Z")
  private val laterWait = olderWait.plusNanos(1000L)
  private val receiptAt = olderWait.plusSeconds(5L)
  private val targetEpoch = 73L
  private val lease = 300

  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-queue-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def load: String = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_ != ' '))
  private def bytes(f: ClickHouseFixture): Long =
    f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")

  private def slice(read: PostgresTransferPreparation): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = work(new ExportView {
      val witness = ExportWitness.Source(read.frozen)
      def requireUnchanged = read.requireUnchanged
      def validateClosure = requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
      def page(kind: Logical, after: Option[Cursor]) =
        if (kinds(kind)) read.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
    })
  }

  private def readKind(view: ExportView, kind: Logical): IO[Vector[Record]] = {
    def loop(after: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] = view.page(kind, after).flatMap { page =>
      page.check(kind, after, view.witness.snapshot, Pair.Wide)
      val next = acc ++ page.records
      assert(next.size <= Pair.Wide.records)
      page.next.fold(IO.pure(next))(last => IO.defer(loop(Some(last), next)))
    }
    loop(None, Vector.empty)
  }

  private def substitute(input: ExportView, kind: Logical, rows: Vector[Record]): ExportView = new ExportView {
    val witness = input.witness
    def requireUnchanged = input.requireUnchanged
    def validateClosure = requireUnchanged
    def fileWindow(file: FileId, offset: Long, length: Int) = input.fileWindow(file, offset, length)
    def page(k: Logical, after: Option[Cursor]) = if (k != kind) input.page(k, after) else IO {
      val last = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
      val rest = rows.filter(r => last.forall(keyOrder.lt(_, key(r))))
      Page(rest.take(Pair.Wide.records), Option.when(rest.size > Pair.Wide.records)(Cursor(k, witness.snapshot,
        CursorPosition.Keyset(key(rest(Pair.Wide.records - 1))))))
    }
  }

  private def rejected(open: Resource[IO, StoreImport], view: ExportView, code: Refusal, bad: Key): IO[Unit] =
    open.use { target => for {
      before <- Pair.pristine(target)
      sealedData <- ExportView.scan(view, Pair.Wide)
      frozen = view.witness match {
        case ExportWitness.Source(f) => f
        case _ => fail("expected frozen PostgreSQL witness")
      }
      r = Reservation(frozen, sealedData.root)
      result <- target.preflight(r, sealedData, view).attempt
      _ <- IO(result match {
        case Left(e: TransferFailure) => assertEquals((e.code, e.kind, e.range), (code, Some(bad.kind), Some(rangeOf(bad))))
        case other => fail(s"expected $code at ${bad.kind}, got $other")
      })
      after <- Pair.pristine(target)
      _ <- IO(assertEquals(after, before))
    } yield () }

  test("the default entrance reopens exact queue and report history, then ordinary claims the eligible oldest wait") {
    println(s"work queue pair start load=$load")
    Pair.postgres { initial =>
      val cfg = initial.copy(indexing = initial.indexing.copy(providerBackoff = true))
      Pair.started(cfg) { db =>
        val pg = new PostgresArchive(db, cfg)
        // One nonempty raw fixture suffices for the claim proof. Keep the two other sources
        // within the existing default Archive RecordKey envelope, without dropping any job.
        def emptySnapshot() = {
          val raw = RawFile("empty.jsonl", ProductWire.hash(""), "")
          PgFixtures.snapshot().copy(files = List(raw), messages = Nil, digest = raw.sha256)
        }
        val held = pg.ingest("a", emptySnapshot())
        db.transaction(c => Sql.exec(c, "UPDATE ch_owner_targets SET epoch=? WHERE owner=?", targetEpoch, "a"))
        val charged = pg.claim(pg.knownProfiles, ClaimScope.Owner("a"), lease).get
        assertEquals(charged.jobId, held.jobId)
        assert(pg.progress(charged, 2, 7))
        val failure = ProviderFailure("model-timeout", IndexingStage.Embedding, ProviderFailureClass.Charged, None)
        val failures = pg.holdProvider(charged, failure, 30.seconds.fromNow) match {
          case ProviderOutcome.Held(n, _) => n
          case other => fail(s"expected the PostgreSQL provider hold, got $other")
        }
        val initial = emptySnapshot()
        val ended = pg.ingest("a", initial)
        val head = pg.ingest("a", initial.copy(requestId = UUID.randomUUID(), expectedRevision = ended.revision))
        val other = pg.ingest("a", PgFixtures.snapshot())
        val Vector(younger, winner) = Vector(head, other).sortBy(_.sessionId)(using ClaimRule.sourceOrder): @unchecked
        // Plant once from the owned database clock. Keep it well past the end of the case,
        // with a fractional millisecond that can be compared literally on the target.
        val hold = db.transaction { c =>
          val end = Sql.one(c, "SELECT date_trunc('second',clock_timestamp()) + interval '1 day'")(_.getTimestamp(1).toInstant).get.plusNanos(123457000L)
          for ((id, wait) <- Vector(held.jobId -> olderWait.minusSeconds(1L), winner.jobId -> olderWait, younger.jobId -> laterWait))
            Sql.exec(c, "UPDATE ch_jobs SET waiting_since=?::timestamptz,bulk=false WHERE id=?", wait.toString, id)
          Sql.exec(c, "UPDATE ch_jobs SET lease_until=?::timestamptz WHERE id=?", end.toString, held.jobId)
          // Distinguish the old revision's optional queue fields, even though no native JobQ row is due.
          Sql.exec(c, "UPDATE ch_jobs SET waiting_since=NULL,bulk=NULL WHERE id=?", ended.jobId)
          end
        }
        def collected(n: Long) = CollectorProgressUpdate("shared", n, UUID.randomUUID(), CollectorPhase.Uploading,
          receiptAt.toString, CollectorCounters(1,1,0,0,0,0,2,0,0,0,0,0,9007199254740993L), 100L, 90L, Some(10L), None)
        val a = collected(9007199254740993L)
        val b = collected(a.sequence + 1L)
        val pgReports = new PostgresCollectorProgressStore(db)
        assertEquals(pgReports.update("a", a, receiptAt), CollectorProgressAck(a.sequence, true))
        assertEquals(pgReports.update("b", b, receiptAt.plusNanos(1000L)), CollectorProgressAck(b.sequence, true))
        val disabled = cfg.copy(users = cfg.users.map(u => if (u.id == "b") u.copy(enabled = false) else u))
        db.transaction { c =>
          Sql.exec(c, "UPDATE ch_users SET enabled=false WHERE id=?", "b")
          // The frozen preparation reads search admission even for this Work slice. Keep both
          // native namespaces consistent, just as PostgreSQL startup does on directory changes.
          db.searchUnits.reconcileAdmission(c)
        }
        val input = Pair.inputs(disabled, db)
        val binding = input.binding
        ClickHouseFixture { f =>
          val config = Engines.config(f.db, Engines.Units)
          val native = new Physical(f.db.direct, f.db.name, Engines.Units)
          val id = TargetId(native.identity(), f.db.name, Backend.ClickHouse)
          val fence = new PostgresTransferFence(db, binding)
          val open = ClickHouseTransferSliceOpen.resource(config, input.declaration, binding.placement, binding.accountKeyIdentity,
            binding.adoption, binding.policy, Pair.Wide)
          val prep = for {
            path <- folder
            frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), id, Placement.Store)))
            read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, cfg.indexingPolicy.defaultEnabled, None)
          } yield read
          prep.use { read =>
            read.prepareForSeal(Pair.Wide, Pair.Wide) *> slice(read).exporting(Pair.Wide) { view => for {
              manifest <- ExportView.scan(view, Pair.Wide)
              rows <- focus.toVector.traverse(k => readKind(view, k).map(k -> _)).map(_.toMap)
              jobs = rows(Logical.Job).map(_.asInstanceOf[Record.Job])
              reports = rows(Logical.Collector).map(_.asInstanceOf[Record.Collector])
              r = Reservation(read.frozen, manifest.root)
              data = Pair.Slice(slice(read), manifest, r, rows)
              heldRow = jobs.find(_.job == held.jobId).get
              wonRow = jobs.find(_.job == winner.jobId).get
              _ <- IO {
                assertEquals(jobs.size, 4)
                assertEquals(wonRow.waitingSince, Some(olderWait))
                assertEquals(jobs.find(_.job == younger.jobId).get.waitingSince, Some(laterWait))
                assertEquals((heldRow.holdUntil, heldRow.run, heldRow.fence, heldRow.attempts, heldRow.transientFailures),
                  (Some(hold), charged.runId, charged.fence, 1, failures))
                val endedRow = jobs.find(_.job == ended.jobId).get
                assertEquals((endedRow.state, endedRow.error), (JobState.Failed, Some(Jobs.supersededRevision)))
                assertEquals(reports.map(x => (x.owner, x.sequence, x.receivedAt)),
                  Vector(("a", a.sequence, receiptAt), ("b", b.sequence, receiptAt.plusNanos(1000L))))
              }
              _ <- rejected(open, substitute(view, Logical.Job, jobs.map(j => if (j == wonRow) j.copy(transientRange = Some(0)) else j)),
                Refusal.UnrepresentableStaging, key(wonRow))
              _ <- rejected(open, substitute(view, Logical.Job, jobs.map(j => if (j == wonRow) j.copy(revision = j.revision.copy(revision = 42)) else j)),
                Refusal.MissingLink, key(wonRow))
              _ <- rejected(open, substitute(view, Logical.Collector, reports.updated(0, reports.head.copy(sequence = a.sequence - 1L))),
                Refusal.InvalidRecord, key(reports.head))
              start <- IO(System.nanoTime())
              copied <- open.use(Pair.copy(_, data, Pair.Wide))
              staged <- IO(System.nanoTime())
              stagedBytes <- IO(bytes(f))
              _ <- open.use { target =>
                target.journal(r).flatMap(p => IO(assertEquals(p, copied))) *> Pair.fill(target, r, Pair.Wide, copied)
              }
              installed <- IO(System.nanoTime())
              filledBytes <- IO(bytes(f))
              verified <- open.use(Pair.verify(_, data, Pair.Single))
              _ <- IO {
                val end = System.nanoTime()
                val n = jobs.size + reports.size
                println(f"work queue pair: $n rows; copy ${n / ((staged - start) / 1e9)}%.3f rows/s; fill ${n / ((installed - staged) / 1e9)}%.3f rows/s; readback ${n / ((end - installed) / 1e9)}%.3f rows/s; sampled active bytes ${bytes(f).max(filledBytes).max(stagedBytes)}; load=$load")
              }
              retired <- fence.retire(r, verified)
              done <- open.use(_.complete(verified, retired, None))
              _ <- open.use(_.standing(Some(r.id))).map(s => assertEquals(s, TargetStanding.Complete(done)))
              _ <- IO {
                val serving = f.storage(f.engine(), disabled)
                val statuses = serving.statuses("a", 0, 10, ReadBudget.Unrestricted)
                assertEquals(statuses.total, jobs.size)
                assertEquals(statuses.jobs.map(j => (j.id, j.state.toString, j.attempts, j.error, j.completedWindows, j.totalWindows)).toSet,
                  jobs.map(j => (j.job, j.state.toString, j.attempts, j.error, j.completedWindows, j.totalWindows)).toSet)
                assert(!serving.progress(charged, 3, 7), "the frozen provider claim has no authority")
                val reportPort = new ClickHouseCollectorProgress(serving)
                assertEquals(reportPort.status("b"), List(b -> receiptAt.plusNanos(1000L)))
                assertEquals(intercept[DomainError](reportPort.update("b", b.copy(sequence = b.sequence + 1), receiptAt.plusSeconds(10))).code, "unauthorized")
                assertEquals(reportPort.update("a", a, receiptAt.plusSeconds(10)), CollectorProgressAck(a.sequence, false))
                assertEquals(reportPort.update("a", a.copy(sequence = a.sequence - 1L), receiptAt.plusSeconds(11)), CollectorProgressAck(a.sequence, false))
                assertEquals(reportPort.status("a"), List(a -> receiptAt))

                val lane = ClaimLane.of(0, 1, 0)
                val take = serving.claimInLane(serving.knownProfiles, ClaimScope.Owner("a"), lease, lane) match {
                  case ClaimOutcome.Claimed(c) => c
                  case other => fail(s"expected an ordinary claim, got $other")
                }
                assertEquals((take.jobId, take.runId, take.fence, take.targetEpoch, take.indexingEpoch),
                  (wonRow.job, wonRow.run, wonRow.fence + 1L, targetEpoch, serving.indexing()))
                assert(!serving.progress(take.copy(fence = wonRow.fence), 1, 3), "an old fence must not authorize progress")
                assert(serving.progress(take, 1, 3), "the fresh claim must authorize a millisecond-fenced write")
                serving.reading { v =>
                  def kept(id: UUID): StoredJob = JobRows.value(JobRows.kind, v.get(JobRows.kind.name, JobRows.kind.key(id)).get.body)
                  val current = kept(take.jobId)
                  assertEquals((current.state, current.waitingSince.map(_.instant), current.attempts), (NativeState.Running, Some(olderWait), wonRow.attempts + 1))
                  assert(current.until.exists(end => ClickHouseJobTimes.leaseMillis(end) > v.stamp))
                  assertEquals(ClickHouseTransferWorkQueue.record(kept(held.jobId)), heldRow)
                  assert(v.get(ChronicleKinds.JobQ.name, ChronicleKinds.JobQ.key(ended.jobId)).isEmpty)
                }
              }
            } yield () }
          }.unsafeRunSync()
        }
      }
    }
  }
}

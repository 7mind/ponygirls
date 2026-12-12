package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{Fixtures as Product, *}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.Engines
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseWorkAcceptedTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import ClickHouseTransferWorkAcceptedParents as Parents
  private val kinds = (Pair.Authority.toSet ++ Set(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget,
    Logical.Job, Logical.ValueBlock) ++ Parents.ArchiveKinds ++ ClickHouseTransferWorkAcceptedRows.kinds).toVector.sortBy(_.id)
  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-accepted-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def slice(read: PostgresTransferPreparation, captured: Map[Logical, Vector[Record]]): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(new ExportView {
      val witness: ExportWitness.Source = ExportWitness.Source(read.frozen)
      def requireUnchanged: IO[Unit] = read.requireUnchanged
      def validateClosure: IO[Unit] = read.requireUnchanged *> IO {
        import ImportClosure.*
        def demand(ok: Boolean, code: Refusal, kind: Option[Logical] = None): Unit =
          if (!ok) throw TransferFailure(code, kind)
        val all = captured.valuesIterator.flatten.toVector
        val keys = all.map(key).toSet
        demand(keys.size == all.size, Refusal.Duplicate)
        all.foreach(r => links(r).foreach {
          case Link.Exact(k) => demand(keys(k), Refusal.MissingLink, Some(r.kind))
          case _ => throw TransferFailure(Refusal.MissingLink, Some(r.kind))
        })
        val blocks = captured(Logical.ValueBlock).collect { case b: Record.ValueBlock => b }.groupBy(b => b.parent -> b.field)
        val expected = all.flatMap(obligations(witness.snapshot, _))
        demand(blocks.keySet == expected.map(o => o.parent -> o.field).toSet, Refusal.InvalidBytes, Some(Logical.ValueBlock))
        expected.foreach { o =>
          val tail = blocks(o.parent -> o.field).foldLeft[BlockResult](BlockResult.Continue(begin(o))) {
            case (BlockResult.Continue(p), b) => append(o, p, witness.snapshot, b)
            case _ => throw TransferFailure(Refusal.InvalidBytes, Some(Logical.ValueBlock))
          }
          demand(tail == BlockResult.Complete(o), Refusal.InvalidBytes, Some(Logical.ValueBlock))
        }
      }
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = read.fileWindow(file, offset, length)
      def page(k: Logical, after: Option[Cursor]): IO[Page] =
        if (kinds.contains(k)) read.page(k, after, bounds) else IO.pure(Page(Vector.empty, None))
    })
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

  test("real frozen PostgreSQL accepted evidence and windows survive native promotion, Verified and serving") {
    Pair.postgres { config => Pair.started(config) { db =>
      val owner = config.users.head.id
      val pg = new PostgresArchive(db, config, RevisionLayoutPolicy.Epochs)
      val receipt = pg.ingest(owner, Parents.empty(Product.snapshot()))
      val claim = pg.claim(pg.knownProfiles, ClaimScope.Owner(owner), 300).get
      assertEquals(claim.jobId, receipt.jobId)
      val input = Json.obj("transcript" -> Json.fromString("unchanged window input"))
      val accepted = chronicle.Wire.parse("{\"zero\":-0,\"exponent\":1e+1}")
      val part = AnnotationPartial(ProblemPassages.Decision(Vector.empty), 4, 1, 1, Vector(1), UUID.randomUUID())
      val embedding = Json.fromString("x" * (BlockBytes + 117))
      val embedded = IndexCheckpoints.key(claim, IndexingStage.Embedding, 0, 0, "embedding payload", input)
      val key0 = IndexCheckpoints.annotation(claim, 0, input)
      val key1 = IndexCheckpoints.annotation(claim, 1, input)
      def reserved(r: AnnotationReservation): Int = r match {
        case AnnotationReservation.Reserved(n) => n
        case _ => fail("the live worker failed to reserve the fixture calls")
      }
      pg.continueAnnotation(claim, key0, reserved(pg.reserveAnnotation(claim, key0, prefix = false)), part.copy(chain = UUID.randomUUID()))
      pg.acceptAnnotation(claim, key0, reserved(pg.reserveAnnotation(claim, key0, prefix = true)), 1, accepted)
      pg.checkpoint(claim, embedded, embedding)
      pg.continueAnnotation(claim, key1, reserved(pg.reserveAnnotation(claim, key1, prefix = false)), part)
      reserved(pg.reserveAnnotation(claim, key1, prefix = false)) // clear activation without erasing the partial
      val unkept = IndexCheckpoints.annotation(claim, 2, input)
      // A boundary stop can be rejected without a kept answer when the continuation budget is exhausted.
      pg.rejectAnnotation(claim, unkept, reserved(pg.reserveAnnotation(claim, unkept)), AnnotationAttempts.continuedReason)
      assert(pg.defer(claim, 3))
      // Queue precision belongs to the Job unit. This narrow parent uses the base codec's millisecond form.
      db.transaction(c => Sql.exec(c, "UPDATE ch_jobs SET waiting_since=date_trunc('milliseconds',waiting_since) WHERE id=?", claim.jobId))
      val inputs = Pair.inputs(config, db)
      val binding = inputs.binding
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def opened = {
          val work = new Parents.Work(cfg, Pair.Wide)
          new ClickHouseTransfer(f.engine(), new ponygirls.clickhouse.RuntimeInventory(f.db.direct, f.db.name, Engines.Units), cfg,
            inputs.declaration, Placement.Store, binding.accountKeyIdentity, binding.adoption, binding.policy, Pair.Wide,
            Vector(new ClickHouseTransferRegistryImport(inputs.declaration, cfg, Pair.Wide), new Parents.Archive, work))
        }
        val fence = new PostgresTransferFence(db, binding)
        val resource = for {
          path <- directory
          empty <- Resource.eval(Pair.pristine(opened))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield read
        resource.use { read => for {
          _ <- read.prepareForSeal(Pair.Wide, Pair.Single)
          small <- kinds.traverse(k => drain(read, k, Pair.Single).map(k -> _)).map(_.toMap)
          source = slice(read, small)
          _ <- IO {
            assert(small(Logical.Checkpoint).nonEmpty && small(Logical.Partial).nonEmpty && small(Logical.ValueBlock).nonEmpty)
            assert(small(Logical.Attempt).exists { case a: Record.Attempt => a.acceptedContinuations.contains(1); case _ => false })
            assert(small(Logical.Attempt).exists { case a: Record.Attempt => a.window.window == 2 &&
              a.rejection.contains(AnnotationAttempts.continuedReason) && a.chain.isEmpty; case _ => false })
            assert(small(Logical.ActiveChain).exists { case r: Record.ActiveChain => r.window.window == 1 && r.chain.isEmpty; case _ => false })
          }
          manifest <- source.exporting(Pair.Wide)(ExportView.scan(_, Pair.Wide))
          transfer = Pair.Slice(source, manifest, Reservation(read.frozen, manifest.root), small)
          staged <- Pair.copy(opened, transfer, Pair.Wide)
          middle <- IO.blocking {
            val t = opened
            var at = staged
            var sawInstall = false
            while (!sawInstall && at.phase != Phase.Ready) {
              val entry = t.fill(transfer.reservation, at, Pair.Wide).unsafeRunSync()
              sawInstall = entry.evidence match {
                case CommitEvidence.ClickHouse(_, _, stages) => stages.exists(s => new String(s.collectorReference.toArray, java.nio.charset.StandardCharsets.UTF_8)
                  .startsWith(CkptRow.kind.name + ":"))
                case _ => false
              }
              at = entry.next
            }
            assert(sawInstall)
            at
          }
          target = opened
          _ <- Pair.fill(target, transfer.reservation, Pair.Wide, middle)
          verified <- Pair.verify(opened, transfer, Pair.Single)
          _ <- opened.complete(verified, Retirement(verified.reservation, verified, UUID.randomUUID()), None)
          _ <- IO.blocking {
            val serving = f.storage(f.engine(), config)
            val worker = serving.claim(serving.knownProfiles, ClaimScope.Owner(owner), 300).get
            assertEquals((worker.jobId, worker.runId), (claim.jobId, claim.runId))
            assertEquals(serving.windowWork(worker, IndexCheckpoints.annotation(worker, 0, input)), Some(WindowWork.Accepted(accepted)))
            val embedded = IndexCheckpoints.key(worker, IndexingStage.Embedding, 0, 0, "embedding payload", input)
            assertEquals(serving.checkpoint(worker, embedded), Some(embedding))
            serving.loadPartial(worker, IndexCheckpoints.annotation(worker, 1, input)) match {
              case PartialLoad.Found(p, _, None) => assertEquals(p.keptHash, Some(part.keptHash))
              case _ => fail("the worker lost the kept parts or found a reactivated chain")
            }
          }
        } yield () }.unsafeRunSync()
      }
    }}
  }
}

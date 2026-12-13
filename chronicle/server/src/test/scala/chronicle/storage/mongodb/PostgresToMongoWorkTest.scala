package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{Fixtures as Product, *}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A bounded slice through the real prepared PostgreSQL reader, including the closed Archive parents. */
final class PostgresToMongoWorkTest extends ServerSuite {
  import MongoTransferWorkImportFixtures.{Accepted, Input, Single, Wide, families, report}

  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-work-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def collect(view: PostgresTransferPreparation, kind: Kind, bounds: Bounds): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      if (left <= 0) throw TransferFailure(Refusal.Limit, Some(kind))
      view.page(kind, at, bounds).flatMap { page =>
        page.check(kind, at, ExportWitness.Source(view.frozen).snapshot, bounds)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 32)
  }

  database.test("the real PostgreSQL work slice imports queued work, accepted evidence and collector history into MongoDB") { mongo =>
    MongoTransferRegistryImportFixtures.timed("PostgreSQL paired work") {
      Pair.postgres { config =>
        val (job, update) = Pair.started(config) { db =>
          val archive = new PostgresArchive(db, config, RevisionLayoutPolicy.Epochs)
          val owner = config.users.head.id
          val digest = Digest.hash(Vector.empty).hex
          val receipt = archive.ingest(owner, Product.snapshot().copy(messages = Nil, digest = digest,
            files = List(chronicle.api.RawFile("empty.jsonl", digest, ""))))
          val claim = archive.claim(archive.knownProfiles, ClaimScope.Owner(owner), 300).get
          assertEquals(claim.jobId, receipt.jobId)
          val key = IndexCheckpoints.annotation(claim, 0, Input)
          val n = archive.reserveAnnotation(claim, key) match {
            case AnnotationReservation.Reserved(attempt) => attempt
            case _ => fail("the product did not reserve the accepted annotation")
          }
          archive.acceptAnnotation(claim, key, n, 0, Accepted)
          assert(archive.defer(claim, 1))
          val update = report
          assert(new PostgresCollectorProgressStore(db).update(owner, update, F.now).accepted)
          receipt.jobId -> update
        }
        val disabled = config.copy(users = config.users.map(_.copy(enabled = false)))
        Pair.started(disabled) { db =>
          val input = Pair.inputs(disabled, db)
          val b = input.binding
          val deployment = MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
            b.adoption, b.policy, input.declaration.users, input.keyId, disabled.indexingPolicy.defaultEnabled, input.declaration.profiles)
          val fence = new PostgresTransferFence(db, b)
          val kinds = Kind.values.toVector.filter(k => Pair.Authority.contains(k) || k.family == Family.Registry ||
            MongoTransferWorkImport.Supported(k) || MongoTransferArchiveImport.kinds(k))
          val slices = for {
            path <- directory
            t <- MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, deployment, Wide, families(Wide))
            target <- Resource.eval(Pair.pristine(t))
            frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), target.head.target, Placement.Store)))
            read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, disabled.indexingPolicy.defaultEnabled, None)
          } yield (t, read)
          slices.use { (target, read) => for {
            _ <- read.prepareForSeal(Wide, Single)
            small <- kinds.traverse(k => collect(read, k, Single).map(k -> _)).map(_.toMap)
            wide <- kinds.traverse(k => collect(read, k, Wide).map(k -> _)).map(_.toMap)
            _ <- IO {
              assertEquals(small.view.mapValues(MongoTransferRegistryImportFixtures.frames).toMap, wide.view.mapValues(MongoTransferRegistryImportFixtures.frames).toMap)
              assert(wide(Kind.Job).exists { case j: Record.Job => j.job == job && j.state == JobState.Queued; case _ => false })
              assert(wide(Kind.Collector).exists { case r: Record.Collector => r.sequence == update.sequence; case _ => false })
              assert(wide(Kind.RevisionFile).nonEmpty && wide(Kind.File).nonEmpty && wide(Kind.IngestReceipt).nonEmpty)
              assert(wide(Kind.Checkpoint).nonEmpty && wide(Kind.Attempt).nonEmpty)
            }
            source = F.frozenSlice(read.frozen, small, read.page, read.requireUnchanged)
            manifest <- source.exporting(Wide)(ExportView.scan(_, Wide))
            slice = Pair.Slice(source, manifest, Reservation(read.frozen, manifest.root), small)
            staged <- Pair.copy(target, slice, Wide)
            _ <- Pair.fill(target, slice.reservation, Wide, staged)
            _ <- target.exporting(Single)(_.validateClosure)
            _ <- Pair.verify(target, slice, Single)
          } yield () }.unsafeRunSync()
        }
      }
    }
  }
}

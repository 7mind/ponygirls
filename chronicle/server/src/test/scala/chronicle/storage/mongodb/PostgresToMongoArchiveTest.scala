package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, IndexProfileCatalog, PostgresArchive, PostgresFrozenTransferArchive, PostgresFrozenTransferArchiveFiles, PostgresFrozenTransferRegistry, PostgresLifecycle, PostgresTransferDatumRenderer, PostgresTransferFence, UploadFixtures}
import chronicle.api.ContentView
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport.*
import chronicle.storage.transfer.{Fixtures as F}
import java.util.UUID
import ponygirls.mongodb.ServerSuite

final class PostgresToMongoArchiveTest extends ServerSuite {
  private val archiveKinds = MongoTransferArchiveImport.kinds.toVector.sortBy(_.id)
  private val kinds = Authority ++ Kind.values.filter(_.family == Family.Registry) ++ archiveKinds

  private def captureArchive(fence: PostgresTransferFence, frozen: Frozen): IO[Slice] = {
    val orderKinds = PostgresFrozenTransferArchive.orderKinds.intersect(archiveKinds.toSet)
    val index = new PostgresTransferOrderMemory().open(frozen, orderKinds)
    val archive = new PostgresFrozenTransferArchive(frozen, PostgresTransferDatumRenderer, index, new PostgresFrozenTransferArchiveFiles.Reads(None))
    val registry = new PostgresFrozenTransferRegistry(fence, frozen)
    def finish(use: PostgresTransferFence.ReadSession => Boolean): IO[Unit] =
      fence.readFrozen(frozen)(use).flatMap(done => if (done) IO.unit else IO.defer(finish(use)))
    def read(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[Page] =
      if (archiveKinds.contains(kind)) fence.readFrozen(frozen)(archive.parents(_, frozen, kind, after, bounds).read.page)
      else registry.page(kind, after, bounds).map(_.page)
    def gather(kind: Kind, b: Bounds, after: Option[Cursor] = None): IO[Vector[Record]] = read(kind, after, b).flatMap { page =>
      IO(page.check(kind, after, ExportWitness.Source(frozen).snapshot, b)) *>
        page.next.fold(IO.pure(page.records))(next => IO.defer(gather(kind, b, Some(next))).map(page.records ++ _))
    }
    for {
      _ <- orderKinds.toVector.sortBy(_.id).traverse_ { k => finish(archive.prepareStep(_, frozen, k)) *> finish(archive.compareStep(_, frozen, k)) }
      narrow <- kinds.traverse(k => gather(k, Single).map(k -> _)).map(_.toMap)
      wide <- kinds.traverse(k => gather(k, Wide).map(k -> _)).map(_.toMap)
      _ <- IO {
        kinds.foreach(k => assertEquals(MongoTransferRegistryImportFixtures.frames(wide(k)), MongoTransferRegistryImportFixtures.frames(narrow(k))))
        archiveKinds.foreach(k => assert(wide(k).nonEmpty, s"source fixture did not write $k"))
      }
      source = F.frozenSlice(frozen, narrow, read, fence.readFrozen(frozen)(_ => ()))
      manifest <- source.exporting(Wide)(ExportView.scan(_, Wide))
      captured <- IO {
        seal(frozen.header, Kind.values.toVector.map { k =>
          val a = new KindAccumulator(k)
          narrow.getOrElse(k, Vector.empty).foreach(a.add)
          a.finish()
        })
      }
      _ <- IO(manifest.requireSame(captured))
    } yield Slice(source, manifest, Reservation(frozen, manifest.root), narrow)
  }

  database.test("the product-written frozen archive slice re-emits from MongoDB and an ordinary writer extends its epoch") { mongo =>
    MongoTransferRegistryImportFixtures.timed("real PostgreSQL archive slice") {
      postgres { config =>
        val identity = UploadFixtures.source()
        val first = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "base α", 1)
        val second = first ++ UploadFixtures.pi("second", "first", "assistant", "extension β", 2)
        val third = second ++ UploadFixtures.pi("third", "second", "user", "later γ", 3)
        val (session, info, history) = started(config) { db =>
          val pg = new PostgresArchive(db, config)
          val a = pg.ingest("a", UploadFixtures.request(identity, 0, first))
          val b = pg.ingest("a", UploadFixtures.request(identity, 1, second))
          assertEquals(a.sessionId, b.sessionId)
          val cuts = Vector(a, b).map { r =>
            val revision = r.revision
            (revision, pg.messages("a", r.sessionId, 0, 100, Some(ContentView(revision, None))), pg.raw("a", r.sessionId, Some(revision)))
          }
          (b.sessionId, pg.session("a", b.sessionId), cuts)
        }
        val disabled = config.copy(users = config.users.map(_.copy(enabled = false)))
        started(disabled) { db =>
          val input = inputs(disabled, db)
          val b = input.binding
          val config = MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
            b.adoption, b.policy, input.declaration.users, input.keyId)
          val families = Vector(new MongoTransferRegistryImport(Wide), new MongoTransferArchiveImport(Wide))
          MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, config, Wide, families).use { target =>
            val fence = new PostgresTransferFence(db, b)
            for {
              empty <- pristine(target)
              witness <- fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store))
              slice <- captureArchive(fence, witness)
              staged <- copy(target, slice, Wide)
              _ <- fill(target, slice.reservation, Wide, staged)
              verified <- target.exporting(Single) { view => for {
                read <- ReadbackWitness.scan(slice.manifest, view, Single)
                _ <- slice.rows.toVector.traverse_ { (kind, expected) =>
                  MongoTransferRegistryImportFixtures.pages(view, kind).map { actual =>
                    import MongoTransferRegistryImportFixtures.frames
                    assertEquals(frames(actual), frames(expected))
                  }
                }
              } yield read }.flatMap(target.verifyAt(slice.reservation, _))
              standing <- target.standing(Some(slice.reservation.id))
              _ <- IO(assertEquals(standing, TargetStanding.Verified(verified)))
              // This is the owned test's declared slice; the other families are intentionally outside its seal.
              retired <- fence.retire(slice.reservation, verified)
              _ <- target.complete(verified, retired, None)
            } yield ()
          }.unsafeRunSync()
        }
        val catalog = IndexProfileCatalog.current(config)
        val ordinary = new MongoStorage(mongo.store(), config, catalog, Limits.production, UnitSeam.none)
        ordinary.start(ArchiveDeclaration.of(config, catalog), _ => ())
        assertEquals(ordinary.session("a", session), info)
        history.foreach { (revision, messages, raw) =>
          assertEquals(ordinary.messages("a", session, 0, 100, Some(ContentView(revision, None))), messages)
          assertEquals(ordinary.raws(4096).raw("a", session, Some(revision)), raw)
        }
        val before = mongo.store().read(Content.extent(_, session, 2).get.epoch)
        val appended = ordinary.ingest("a", UploadFixtures.request(identity, 2, third))
        assertEquals((appended.sessionId, appended.revision), (session, 3))
        assertEquals(mongo.store().read(Content.extent(_, session, 3).get.epoch), before)
        assertEquals(ordinary.raws(4096).raw("a", session, None).files.map(_.content), List(third.raw))
      }
    }
  }
}

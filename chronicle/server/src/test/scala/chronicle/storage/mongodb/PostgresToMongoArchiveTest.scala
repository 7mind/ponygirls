package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.std.Hotswap
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, Database, DomainError, IndexProfileCatalog, PostgresAccountUnits, PostgresArchive, PostgresFrozenTransferArchive, PostgresFrozenTransferArchiveFiles, PostgresFrozenTransferRegistry, PostgresLifecycle, PostgresMaintenance, PostgresOwnerMutations, PostgresTransferDatumRenderer, PostgresTransferFence, PostgresUploads, UploadFixtures, UploadPolicy, Uploads, Wire}
import chronicle.api.{ContentView, IngestReceipt, IngestRequest, UploadOpen, UploadState}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport.*
import chronicle.storage.transfer.{Fixtures as F}
import com.mongodb.client.model.Filters
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.mongodb.{MongoStore, Query, ServerSuite}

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

  private def reseal(fence: PostgresTransferFence, clean: Slice, change: PartialFunction[Record, Record]): IO[Slice] = {
    val frozen = clean.reservation.frozen
    val at = ExportWitness.Source(frozen)
    val changed = clean.rows.collect { case (kind, rows) if rows.exists(change.isDefinedAt) =>
      kind -> rows.map(change.applyOrElse(_, identity[Record])).sortBy(key)(using keyOrder)
    }
    val all = clean.rows ++ changed
    def read(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[Page] = changed.get(kind) match {
      case None => clean.source.exporting(bounds)(_.page(kind, after))
      case Some(rows) => fence.readFrozen(frozen) { _ =>
        val remaining = after.fold(rows) { cursor =>
          cursor.check(kind, at.snapshot)
          val last = cursor.position.asInstanceOf[CursorPosition.Keyset].last
          rows.dropWhile(row => keyOrder.lteq(key(row), last))
        }
        val page = remaining.take(bounds.records)
        val next = Option.when(page.size < remaining.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(page.last))))
        Page(page, next)
      }
    }
    val source = F.frozenSlice(frozen, all, read, fence.readFrozen(frozen)(_ => ()))
    for {
      single <- source.exporting(Single)(ExportView.scan(_, Single))
      wide <- source.exporting(Wide)(ExportView.scan(_, Wide))
      _ <- IO(single.requireSame(wide))
    } yield Slice(source, wide, Reservation(frozen, wide.root), all)
  }

  private def refuseRebound(fence: PostgresTransferFence, target: MongoTransfer, clean: Slice, request: UUID)(
    change: PartialFunction[Record, Record]): IO[Unit] = for {
    bad <- reseal(fence, clean, change)
    focus = bad.rows(Kind.IngestReceipt).collectFirst { case row: Record.IngestReceipt if row.request == request => key(row) }.get
    before <- pristine(target)
    error <- MongoTransferRegistryImportFixtures.refused(
      bad.source.exporting(Wide)(target.preflight(bad.reservation, bad.manifest, _)), Refusal.MissingLink)
    after <- pristine(target)
    _ <- IO {
      assertNotEquals(bad.manifest.root, clean.manifest.root)
      assertEquals(error, TransferFailure(Refusal.MissingLink, Some(focus.kind), Some(rangeOf(focus))))
      assertEquals(after, before)
    }
  } yield ()

  private final case class LiveRequests(a: IngestReceipt, b: IngestReceipt, requestB: IngestRequest,
    upload: UploadOpen, uploaded: IngestReceipt)

  private final case class Retained(direct: IngestRequest, result: IngestReceipt, abandoned: UploadOpen, aborted: UploadState,
    accepted: UploadOpen, committed: UploadState)

  private def writeReceipts(db: Database, pg: PostgresArchive, uploads: PostgresUploads, base: UploadFixtures.Content,
    delta: UploadFixtures.Content): Retained = {
    val source = UploadFixtures.source()
    val prior = pg.ingest("a", UploadFixtures.request(source, 0, base))
    val accepted = UploadFixtures.declaration(source, prior.revision, base ++ delta, Some(base))
    val committed = uploads.open("a", accepted).uploadId
    UploadFixtures.send(uploads, "a", committed, UploadFixtures.part(0, delta))
    val uploaded = uploads.commit("a", committed)

    val other = UploadFixtures.source()
    val abandoned = UploadFixtures.declaration(other, 0, base, None)
    val aborted = uploads.open("a", abandoned).uploadId
    uploads.abort("a", aborted)
    val direct = UploadFixtures.request(other, 0, base).copy(requestId = abandoned.requestId)
    val result = pg.ingest("a", direct)
    val mutations = new PostgresOwnerMutations(new PostgresAccountUnits(db))
    Vector(uploaded.sessionId, result.sessionId).foreach(id => assert(mutations.mutate("a")(_.purge(id))))
    val cleanup = new PostgresMaintenance(db.maintenance, logstage.IzLogger())
    (cleanup.sweepUploads *> cleanup.deletePurged).unsafeRunSync()
    val held = uploads.status("a", committed)
    assertEquals(held.lastPartSha256, Some(UploadFixtures.part(0, delta).sha256))
    assertEquals(uploads.commit("a", committed), uploaded)
    assertEquals(pg.ingest("a", direct), result)
    Retained(direct, result, abandoned, uploads.status("a", aborted), accepted, held)
  }

  private class Cut extends MongoTransfer.Seam {
    import MongoTransfer.Step
    private val armed = new AtomicReference[Option[Step]](None)
    def arm(step: Step): IO[Unit] = IO(armed.set(Some(step)))
    override def after(step: Step): Unit = {
      val next = armed.get()
      if (next.contains(step) && armed.compareAndSet(next, None)) throw TransferFailure(Refusal.Interrupted)
    }
  }

  private def beforeReceipt(native: MongoStore, target: MongoTransfer, r: Reservation, focus: String, progress: Progress): IO[Progress] = IO.defer {
    val at = progress.phase match {
      case Phase.Link(raw) => MongoTransferControl.position(raw)
      case _ => throw new AssertionError("no receipt promotion")
    }
    val staged = MongoTransferStage.collection
    val nextIsFocus = at.promoting && at.more.isEmpty && native.read { unit =>
      staged.in(unit).first(Query(Filters.gt("_id", at.last)).sorted(StoredKeys.ascending).projected(ContentRows.keyAlone))
        .exists(_.getString("_id").getValue == focus)
    }
    if (nextIsFocus) IO.pure(progress)
    else target.fill(r, progress, Wide).flatMap(entry => beforeReceipt(native, target, r, focus, entry.next))
  }

  database.test("the product-written frozen archive slice re-emits from MongoDB and an ordinary writer extends its epoch") { mongo =>
    MongoTransferRegistryImportFixtures.timed("real PostgreSQL archive slice") {
      postgres { config =>
        val identity = UploadFixtures.source()
        val first = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "base α", 1)
        val second = first ++ UploadFixtures.pi("second", "first", "assistant", "extension β", 2)
        val third = second ++ UploadFixtures.pi("third", "second", "user", "later γ", 3)
        val (session, info, history, retained, live) = started(config) { db =>
          val pg = new PostgresArchive(db, config)
          val a = pg.ingest("a", UploadFixtures.request(identity, 0, first))
          val requestB = UploadFixtures.request(identity, 1, second)
          val b = pg.ingest("a", requestB)
          assertEquals(a.sessionId, b.sessionId)
          val cuts = Vector(a, b).map { r =>
            val revision = r.revision
            (revision, pg.messages("a", r.sessionId, 0, 100, Some(ContentView(revision, None))), pg.raw("a", r.sessionId, Some(revision)))
          }
          val uploads = new PostgresUploads(db, config, UploadPolicy.production)
          val delta = UploadFixtures.pi("third", "second", "user", "later γ", 3)
          val trial = UploadFixtures.declaration(identity, b.revision, third, Some(second))
          val abandoned = uploads.open("a", trial).uploadId
          UploadFixtures.send(uploads, "a", abandoned, UploadFixtures.part(0, delta))
          uploads.abort("a", abandoned)
          val replay = writeReceipts(db, pg, uploads, second, delta)
          val declaration = UploadFixtures.declaration(UploadFixtures.source(), 0, first, None)
          val upload = uploads.open("a", declaration).uploadId
          UploadFixtures.send(uploads, "a", upload, UploadFixtures.part(0, first))
          val live = LiveRequests(a, b, requestB, declaration, uploads.commit("a", upload))
          (b.sessionId, pg.session("a", b.sessionId), cuts, replay, live)
        }
        val disabled = config.copy(users = config.users.map(_.copy(enabled = false)))
        started(disabled) { db =>
          val input = inputs(disabled, db)
          val b = input.binding
          val config = MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
            b.adoption, b.policy, input.declaration.users, input.keyId, disabled.indexingPolicy.defaultEnabled, input.declaration.profiles)
          val cut = new Cut
          def reopen = MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, config, Wide, cut,
            Vector(new MongoTransferRegistryImport(Wide), new MongoTransferArchiveImport(Wide)))
          Hotswap.create[IO, MongoTransfer].use { handles =>
            import MongoTransferRegistryImportFixtures.refused
            val fence = new PostgresTransferFence(db, b)
            val stagedRows = MongoTransferStage.collection.name
            val receipts = Receipts.collection.name
            val native = mongo.store()
            for {
              initial <- handles.swap(reopen)
              empty <- pristine(initial)
              witness <- fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store))
              slice <- captureArchive(fence, witness)
              _ <- refuseRebound(fence, initial, slice, live.b.requestId) {
                case row: Record.IngestReceipt if row.request == live.b.requestId =>
                  row.copy(result = Value.SemanticJson(Wire.encode(IngestReceipt.codecJson, live.a.copy(requestId = row.request))))
              }
              substituted = Uploads.stored(live.upload.copy(requestId = UUID.randomUUID()))
              digest = Uploads.declarationDigest(substituted)
              result = Value.SemanticJson(Wire.encode(IngestReceipt.codecJson, live.uploaded.copy(requestId = substituted.requestId)))
              _ <- refuseRebound(fence, initial, slice, substituted.requestId) {
                case row: Record.IngestReceipt if row.request == live.uploaded.requestId =>
                  row.copy(request = substituted.requestId, digest = digest, result = result)
                case row: Record.TerminalUpload if row.request == live.uploaded.requestId =>
                  row.copy(request = substituted.requestId, declarationDigest = digest,
                    declaration = Value.SemanticJson(Wire.encode(UploadOpen.codecJson, substituted)), receipt = Some(result))
              }
              r = slice.reservation
              staged <- copy(initial, slice, Wide)
              uploaded = retained.committed.receipt.get
              focus = MongoTransferStage.id(key(slice.rows(Kind.IngestReceipt).collectFirst {
                case row: Record.IngestReceipt if row.request == uploaded.requestId => row
              }.get))
              before <- beforeReceipt(native, initial, r, focus, staged)
              previousProducts <- IO(mongo.rows(receipts))
              _ <- cut.arm(MongoTransfer.Step.Products)
              _ <- refused(initial.fill(r, before, Wide), Refusal.Interrupted)
              resumed <- handles.swap(reopen)
              rolledBack <- resumed.journal(r)
              _ <- IO {
                assertEquals(rolledBack, before)
                assertEquals(mongo.rows(receipts), previousProducts)
                assert(mongo.rows(stagedRows).exists(_.getString("_id").getValue == focus))
              }
              absent <- resumed.committed(r, before.sequence)
              _ <- IO(assertEquals(absent, None))
              _ <- cut.arm(MongoTransfer.Step.Link)
              _ <- refused(resumed.fill(r, before, Wide), Refusal.Interrupted)
              target <- handles.swap(reopen)
              head <- IO(native.read(_.head))
              after <- target.journal(r)
              journal <- target.committed(r, before.sequence)
              replay <- target.fill(r, before, Wide)
              _ <- IO {
                assertEquals(journal, Some(replay))
                assertEquals(replay.next, after)
                assertEquals(native.read(_.head), head)
                assertEquals(mongo.rows(receipts).size, previousProducts.size + 1)
                assertEquals(native.read(Receipts.get(_, uploaded.sessionId, uploaded.requestId)).map(_.receipt), Some(uploaded))
                assert(!mongo.rows(stagedRows).exists(_.getString("_id").getValue == focus))
                val catalog = IndexProfileCatalog.current(disabled)
                val ordinary = new MongoStorage(native, disabled, catalog, Limits.production, UnitSeam.none)
                assertEquals(intercept[DomainError](ordinary.start(ArchiveDeclaration.of(disabled, catalog), _ => ())).code, "transfer-reserved")
                replay.evidence match {
                  case CommitEvidence.Mongo(_, cost) => println(s"archive receipt promotion: ${cost.documents} documents, ${cost.indexEntries} index entries, ${cost.bsonBytes} BSON bytes")
                  case _ => fail("expected a measured MongoDB receipt")
                }
              }
              _ <- fill(target, r, Wide, after)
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
        val uploads = ordinary.uploads(config, UploadPolicy.production)
        val protectedCollections = Vector(Revisions.collection, Heads.collection, RawStrides.collection, JobDocs.collection,
          UploadRows.attempts, UploadRows.parts, UploadRows.bytes.collection, UploadRows.messageIds)
        def stored() = protectedCollections.map(c => mongo.rows(c.name))
        val untouched = stored()
        assertEquals(ordinary.ingest("a", live.requestB), live.b)
        assertEquals(ordinary.ingest("a", retained.direct), retained.result)
        assertEquals(intercept[DomainError](ordinary.ingest("a", retained.direct.copy(expectedRevision = 1))).code, "conflict")
        assertEquals(intercept[DomainError](uploads.open("a", retained.abandoned)).code, "conflict")
        assertEquals(uploads.status("a", retained.aborted.uploadId), retained.aborted)
        assertEquals(uploads.open("a", retained.accepted), retained.committed)
        assertEquals(uploads.commit("a", retained.committed.uploadId), retained.committed.receipt.get)
        assertEquals(intercept[DomainError](uploads.open("a", retained.accepted.copy(redacted = !retained.accepted.redacted))).code, "conflict")
        assertEquals(stored(), untouched)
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

package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.api.IngestRequest
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.BsonDocument
import ponygirls.mongodb.{ServerSuite, TestDatabase}
import ponygirls.retrieval.{EpochSeconds, RetrievalMode, RetrievalQuery, SourceAdmission, SourceIds}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToMongoSearchHeadsTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{frames, pages, refused, until}
  import Pair.{Single, Wide}

  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-heads-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def gather(view: PostgresTransferPreparation, kind: Kind, b: Bounds): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      if (left <= 0) throw TransferFailure(Refusal.Limit, Some(kind))
      view.page(kind, at, b).flatMap { page =>
        page.check(kind, at, ExportWitness.Source(view.frozen).snapshot, b)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 128)
  }
  private val kinds = (Pair.Authority.toSet ++ MongoTransfer.installedKinds).toVector.sortBy(_.id)
  private val namespaces = Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace)

  /** A revision written by the archive writer as it was before joined naming; there is no index life or payload yet. */
  private def beforeHeadFill(db: Database, owner: String, archive: PostgresArchive, snapshot: IngestRequest): UUID = db.transaction { c =>
    val id = UUID.randomUUID()
    Sql.exec(c, "INSERT INTO ch_sources(id,owner,source_key) VALUES(?,?,?)", id, owner, archive.sourceKey(snapshot))
    val written = EpochWriter.write(c, RevisionLayoutPolicy.Epochs, id, 0, 1, SnapshotProjection(snapshot), () => (), None)
    Sql.exec(c, "UPDATE ch_sources SET revision=? WHERE id=?", 1, id)
    EpochWriter.switched(c, written)
    written.finishFiles()
    id
  }

  private def changePosting(mongo: TestDatabase)(work: IO[Unit]): IO[Unit] = {
    def reinstall(doc: BsonDocument): IO[Unit] = IO.blocking {
      Using.resource(MongoClients.create(mongo.server.uri)) { c =>
        val rows = c.getDatabase(mongo.name).getCollection(MongoRetrieval.Staged, classOf[BsonDocument])
        assertEquals(rows.replaceOne(Filters.eq("_id", doc.getString("_id").getValue), doc).getMatchedCount, 1L)
      }
    }
    IO.blocking {
      val chunks = mongo.rows(MongoRetrieval.Staged).filter(_.containsKey("analysis"))
      val raw = chunks.find(_.getString("chunk").getValue == "0").get
      val other = chunks.find(_.getString("chunk").getValue == "1").get
      assertNotEquals(raw.getBinary("analysis"), other.getBinary("analysis"))
      val corrupt = raw.clone().append("analysis", other.getBinary("analysis"))
      (raw, corrupt)
    }.flatMap { (raw, corrupt) => Resource.make(reinstall(corrupt))(_ => reinstall(raw)).use(_ => work) }
  }

  database.test("prepared PostgreSQL heads round trip as native installations, not as expectations or an input echo") { mongo =>
    Pair.postgres { config => Pair.started(config) { db =>
      val owner = config.users.head.id
      val archive = new PostgresArchive(db, config, RevisionLayoutPolicy.Epochs)
      val identity = UploadFixtures.source()
      val bytes = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "base α", 1)
      val edit = bytes ++ UploadFixtures.pi("second", "first", "assistant", "later β", 2)
      val plain = UploadFixtures.request(identity, 0, bytes)
      val draft = plain.copy(metadata = plain.metadata.copy(title = "needle", tags = List.tabulate(28)(i => s"imported-tag-$i")))
      val installed = archive.ingest(owner, draft)
      val waiting = beforeHeadFill(db, owner, archive, UploadFixtures.request(UploadFixtures.source(), 0, bytes))
      val group = UUID.randomUUID()
      new PostgresOwnerMutations(new PostgresAccountUnits(db)).mutate(owner)(_.created(group, "transfer readers"))
      val source = Pair.inputs(config, db)
      val b = source.binding
      val deployment = MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
        b.adoption, b.policy, source.declaration.users, source.keyId, config.indexingPolicy.defaultEnabled, source.declaration.profiles)
      val fence = new PostgresTransferFence(db, b)
      val abort = new AtomicBoolean(false)
      val lost = new AtomicBoolean(false)
      val fault = new MongoTransfer.Seam {
        override def after(step: MongoTransfer.Step): Unit = {
          if (step == MongoTransfer.Step.Products && abort.compareAndSet(true, false) ||
            step == MongoTransfer.Step.Link && lost.compareAndSet(true, false)) throw TransferFailure(Refusal.Interrupted)
        }
      }
      val open = MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, deployment, Wide, fault)
      def readback(target: MongoTransfer, slice: Pair.Slice, bounds: Bounds): IO[ReadbackWitness] = target.exporting(bounds) { view =>
        ReadbackWitness.scan(slice.manifest, view, bounds).flatTap { _ =>
          slice.rows.toVector.traverse_ { (kind, expected) => pages(view, kind).map(actual => assertEquals(frames(actual), frames(expected))) }
        }
      }
      val transfer = (for {
        path <- directory
        target <- open
        empty <- Resource.eval(Pair.pristine(target))
        frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
        prepared <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, config.indexingPolicy.defaultEnabled, None)
      } yield (target, empty, prepared)).use { (target, empty, prepared) => for {
        _ <- prepared.prepareForSeal(Wide, Single)
        narrow <- kinds.traverse(k => gather(prepared, k, Single).map(k -> _)).map(_.toMap)
        wide <- kinds.traverse(k => gather(prepared, k, Wide).map(k -> _)).map(_.toMap)
        _ <- IO {
          kinds.foreach(k => assertEquals(frames(wide(k)), frames(narrow(k))))
          val expected = wide(Kind.IndexExpectation).collect { case e: Record.IndexExpectation => e.session -> e }.toMap
          assertEquals(expected.keySet, Set(installed.sessionId, waiting))
          assertEquals(expected(waiting).policy, Manifest.IndexPolicy.Install)
          assertEquals(expected(waiting).installation, None)
          assertEquals(expected(installed.sessionId).installation.toVector.map(_.session), Vector(installed.sessionId))
          assertEquals(wide(Kind.IndexInstallation).collect { case i: Record.IndexInstallation => i.id.session }, Vector(installed.sessionId))
          assertEquals(wide(Kind.IndexPiece).collect { case p: Record.IndexPiece => p.installation.session }.distinct, Vector(installed.sessionId))
          val edges = wide(Kind.AdmissionMember).collect { case e: Record.AdmissionMember => (e.namespace, e.account, e.group) }.toSet
          assertEquals(edges, namespaces.map((_, owner, group.toString)).toSet)
          val accounts = wide(Kind.AdmissionAccount).collect { case a: Record.AdmissionAccount => a.namespace -> a.account }.toSet
          assertEquals(accounts, namespaces.flatMap(ns => config.users.filter(_.enabled).map(u => ns -> u.id)).toSet)
        }
        frozen = F.frozenSlice(prepared.frozen, narrow, prepared.page, prepared.requireUnchanged)
        manifest <- frozen.exporting(Wide)(ExportView.scan(_, Wide))
        smallSeal <- frozen.exporting(Single)(ExportView.scan(_, Single))
        _ <- IO(manifest.requireSame(smallSeal))
        slice = Pair.Slice(frozen, manifest, Reservation(prepared.frozen, manifest.root), narrow)
        // Lower native budget on the same pristine target: a head is indivisible, independent of wire cuts.
        tight = ServerSuite.Limits.copy(unitDocuments = 70)
        _ <- MongoTransfer.open(mongo.endpoint, tight, deployment, Wide).use { limited =>
          frozen.exporting(Wide)(limited.preflight(slice.reservation, manifest, _)).attempt.flatMap {
            case Left(e: TransferFailure) => IO {
              assertEquals(e.code, Refusal.Limit)
              assertEquals(e.kind, Some(Kind.IndexInstallation))
              assertEquals(e.range, Some(rangeOf(key(narrow(Kind.IndexInstallation).head))))
            }
            case Left(e) => IO.raiseError(e)
            case Right(_) => IO(fail("oversized installation was admitted"))
          } *> Pair.pristine(limited).map(now => assertEquals(now, empty))
        }
        staged <- Pair.copy(target, slice, Wide)
        focus <- until(target, frozen, slice.reservation, Wide, staged)(_.phase match {
          case Phase.Link(raw) =>
            val p = MongoTransferControl.position(raw)
            p.promoting && p.last == MongoTransferStage.id(key(narrow(Kind.IndexExpectation).last))
          case _ => false
        })
        _ <- IO(abort.set(true))
        _ <- refused(target.fill(slice.reservation, focus, Wide), Refusal.Interrupted)
        _ <- IO.blocking(assertEquals(mongo.store().read(u => MongoTransferSearchHeads.retrieval.reads(u).manifestRecords(None, 1)), Nil))
        _ <- IO(lost.set(true))
        start <- IO.monotonic
        _ <- refused(target.fill(slice.reservation, focus, Wide), Refusal.Interrupted)
        elapsed <- IO.monotonic.map(_ - start)
        result <- open.use { fresh => for {
          receipt <- fresh.committed(slice.reservation, focus.sequence).map(_.get)
          once <- IO.blocking(mongo.store().read(u => MongoTransferSearchHeads.retrieval.reads(u).manifestHead(installed.sessionId.toString)))
          replay <- fresh.fill(slice.reservation, focus, Wide)
          _ <- IO.blocking {
            assert(once.nonEmpty)
            assertEquals(replay, receipt)
            assertEquals(mongo.store().read(u => MongoTransferSearchHeads.retrieval.reads(u).manifestHead(installed.sessionId.toString)), once)
            val load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
            receipt.evidence match {
              case CommitEvidence.Mongo(_, cost) => println(s"metadata head import ${wide(Kind.IndexPiece).size} slots, $cost, ${elapsed.toMillis} ms, load $load")
              case _ => fail("not Mongo")
            }
          }
          _ <- Pair.fill(fresh, slice.reservation, Wide, receipt.next)
          _ <- IO.blocking {
            val id = installed.sessionId.toString
            val query = RetrievalQuery(SourceAdmission.Reader(owner), draft.metadata.title, RetrievalMode.Lexical, Vector.empty,
              false, 0, 10, EpochSeconds.fromInstant(F.now), None, Some(SourceIds.of(Set(id))))
            val hits = mongo.store().read(u => MongoTransferSearchHeads.retrieval.reads(u).search(query, None).hits)
            assertEquals(hits.map(h => (h.id, h.generation, h.chunk.segments)),
              List((id, once.get.pin.id, Vector(draft.metadata.title))))
          }
          _ <- readback(fresh, slice, Wide)
          _ <- changePosting(mongo) {
            refused(fresh.exporting(Single)(ReadbackWitness.scan(manifest, _, Single)), Refusal.InvalidPosting)
              .map(e => assertEquals(e.kind, Some(Kind.IndexPiece)))
          }
          proof <- readback(fresh, slice, Single)
          verified <- fresh.verifyAt(slice.reservation, proof)
          retired <- fence.retire(slice.reservation, verified)
          _ <- fresh.complete(verified, retired, None)
        } yield () }
      } yield result }
      transfer.unsafeRunSync()
      val catalog = IndexProfileCatalog.current(config)
      val storage = MongoStorage.withSearchUnits(mongo.store(), config, catalog, Limits.production, UnitSeam.none,
        MongoSearchUnits.Hooks.none, MongoFilePlacement.Native)
      storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
      val search = storage.searchUnits.get
      assertEquals(search.read((_, _, h) => h.manifestHead(waiting.toString)), None)
      val newer = storage.ingest(owner, UploadFixtures.request(identity, installed.revision, edit))
      assertEquals((newer.sessionId, newer.revision), (installed.sessionId, installed.revision + 1))
      assertEquals(search.read((_, _, h) => h.manifestHead(installed.sessionId.toString).map(_.pin.version)), Some(newer.revision.toString))
    }}
  }
}

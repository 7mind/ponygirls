package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import java.nio.ByteBuffer
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.BsonDocument
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.mongodb.{ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToMongoSearchPiecesTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{frames, pages, refused, until}
  import Pair.{Single, Wide}
  private val ns = SessionProjection.piecesNamespace
  private val kinds = (Pair.Authority.toSet ++ MongoTransfer.installedKinds).toVector.sortBy(_.id)

  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-pieces-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def deployment(in: Pair.Inputs, indexingDefault: Boolean): MongoTransfer.Deployment = {
    val b = in.binding
    MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
      b.adoption, b.policy, in.declaration.users, in.keyId, indexingDefault, in.declaration.profiles)
  }
  private def capture(db: Database, fence: PostgresTransferFence, frozen: Frozen, defaultEnabled: Boolean): Resource[IO, Pair.Slice] = for {
    dir <- directory
    reader <- PostgresTransferPreparation.open(fence, frozen, dir, db.profiles, defaultEnabled, None)
    slice <- Resource.eval(for {
      _ <- reader.prepareForSeal(Wide, Single)
      rows <- kinds.traverse { k =>
        def loop(after: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
          if (left <= 0) throw TransferFailure(Refusal.Limit, Some(k))
          reader.page(k, after, Wide).flatMap { page =>
            page.check(k, after, ExportWitness.Source(frozen).snapshot, Wide)
            val next = acc ++ page.records
            page.next.fold(IO.pure(next))(c => loop(Some(c), next, left - 1))
          }
        }
        loop(None, Vector.empty, 128).map(k -> _)
      }.map(_.toMap)
      source = new StoreExport {
        def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = reader.requireUnchanged *> work(new ExportView {
          def witness: ExportWitness = ExportWitness.Source(reader.frozen)
          def requireUnchanged: IO[Unit] = reader.requireUnchanged
          // The fixture uses the real compared parent/block directories; the importer proves typed links.
          def validateClosure: IO[Unit] = reader.requireUnchanged
          def page(kind: Kind, after: Option[Cursor]): IO[Page] =
            if (rows.contains(kind)) reader.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
          def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidBytes))
        }).flatTap(_ => reader.requireUnchanged)
      }
      seal <- source.exporting(Wide)(ExportView.scan(_, Wide))
    } yield Pair.Slice(source, seal, Reservation(reader.frozen, seal.root), rows))
  } yield slice
  private def replace(mongo: TestDatabase, row: BsonDocument): IO[Unit] = IO.blocking {
    Using.resource(MongoClients.create(mongo.server.uri)) { c =>
      val rows = c.getDatabase(mongo.name).getCollection(MongoRetrieval.Staged, classOf[BsonDocument])
      assertEquals(rows.replaceOne(Filters.eq("_id", row.getString("_id").getValue), row).getMatchedCount, 1L)
    }
  }
  private def substitute(mongo: TestDatabase, offered: Vector[Record.IndexPiece])(work: IO[Unit]): IO[Unit] = IO.blocking {
    val ids = offered.map(_.id).toSet
    val stored = mongo.rows(MongoRetrieval.Staged).filter(row => row.containsKey("analysis") && ids(row.getString("chunk").getValue))
    val Vector(first, second) = stored: @unchecked
    val evidence = offered.map(_.postings)
    assertNotEquals(evidence.head.digest, evidence.last.digest)
    assertEquals((evidence.head.terms, evidence.head.occurrences), (evidence.last.terms, evidence.last.occurrences))
    assertNotEquals(first.getBinary("analysis"), second.getBinary("analysis"))
    first -> first.clone().append("analysis", second.getBinary("analysis"))
  }.flatMap { (before, changed) => Resource.make(replace(mongo, changed))(_ => replace(mongo, before)).use(_ => work) }

  database.test("real held pieces and a detached omission round trip on the matching deployment only") { mongo =>
    Pair.postgres { config => Pair.started(config) { db =>
      val enabled = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = true))
      val disabled = enabled.copy(indexingPolicy = enabled.indexingPolicy.copy(defaultEnabled = false))
      val owner = PiecesPreparationContract.Owner
      val other = config.users.find(u => u.id != owner && u.enabled).get.id
      db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, enabled.indexingPolicy).setChoice(other, IndexingChoice.Enable))
      val archive = new PostgresArchive(db, enabled)
      val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
      val vector = List(-0.0, -0.5, 0.875)
      def claimed(a: PostgresArchive, owner: String): Unit = {
        val claim = a.claim(Set(enabled.profile), ClaimScope.Owner(owner), Worker.Leases.production.lease.toSeconds.toInt).get
        assert(a.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, vector)))
      }
      val heldId = archive.ingest(owner, PiecesPreparationContract.request(3, None, 0)).sessionId
      claimed(archive, owner)
      val base = PiecesPreparationContract.request(1, None, 0)
      val omittedId = archive.ingest(other, base).sessionId
      claimed(archive, other)
      small.ingest(other, PiecesPreparationContract.request(2, Some(base.source), 1))
      claimed(small, other)
      val active = Pair.inputs(enabled, db)
      val held = Pair.inputs(disabled, db)
      assertEquals(active.binding, held.binding)
      val fence = new PostgresTransferFence(db, active.binding)
      val abort = new AtomicBoolean(false)
      val lost = new AtomicBoolean(false)
      val fault = new MongoTransfer.Seam {
        override def after(step: MongoTransfer.Step): Unit =
          if (step == MongoTransfer.Step.Products && abort.compareAndSet(true, false) || step == MongoTransfer.Step.Link && lost.compareAndSet(true, false))
            throw TransferFailure(Refusal.Interrupted)
      }
      val activeDeploy = deployment(active, enabled.indexingPolicy.defaultEnabled)
      val heldDeploy = deployment(held, disabled.indexingPolicy.defaultEnabled)
      val open = MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, heldDeploy, Wide, fault)
      def expected(s: Pair.Slice) = s.rows(Kind.IndexExpectation).collectFirst {
        case r: Record.IndexExpectation if r.namespace == ns && r.session == heldId => r
      }.get
      def compare(target: MongoTransfer, slice: Pair.Slice, bounds: Bounds): IO[Unit] = target.exporting(bounds) { out =>
        ReadbackWitness.scan(slice.manifest, out, bounds) *> kinds.traverse_(k => pages(out, k).map(rs => assertEquals(frames(rs), frames(slice.rows(k)))))
      }
      val work = for {
        target <- open
        empty <- Resource.eval(Pair.pristine(target))
        frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
        on <- capture(db, fence, frozen, enabled.indexingPolicy.defaultEnabled)
        off <- capture(db, fence, frozen, disabled.indexingPolicy.defaultEnabled)
      } yield (target, empty, on, off)
      work.use { (target, empty, on, slice) =>
        val r = slice.reservation
        val install = slice.rows(Kind.IndexInstallation).collectFirst { case n: Record.IndexInstallation if n.id.namespace == ns => n }.get
        val slots = slice.rows(Kind.IndexPiece).collect { case p: Record.IndexPiece if p.installation == install.id => p }
        val omission = slice.rows(Kind.IndexOmission).collectFirst { case o: Record.IndexOmission if o.session == omittedId => o }.get
        val focusId = MongoTransferStage.id(key(install))
        def current(p: Progress): Option[(String, Int, Int)] = p.phase match {
          case Phase.Link(raw) =>
            val c = MongoTransferControl.position(raw)
            Option.when(c.promoting && c.last == focusId)(c.more).flatten.map { bytes =>
              val buf = ByteBuffer.wrap(bytes.toArray)
              val (appended, checked) = (buf.getInt, buf.getInt)
              (new String(bytes.drop(2 * Integer.BYTES).toArray, java.nio.charset.StandardCharsets.UTF_8), appended, checked)
            }
          case _ => None
        }
        val native = new MongoTransferSearchPieces(heldDeploy, Wide).retrieval
        def status(id: String): StageStatus = mongo.store().read(u => native.reads(u).stageStatus(
          StageToken(ns, heldId.toString, Incarnation(install.incarnation, true), install.id.version, id)))
        for {
          _ <- IO {
            assertEquals(expected(on).policy, Manifest.IndexPolicy.Install)
            assertEquals(expected(slice), expected(on).copy(policy = Manifest.IndexPolicy.Held(Hold.IndexingDisabled)))
            assertEquals(install.state, InstallationState.Held)
            assert(omission.receipt.detached.exists(_.pin.nonEmpty))
          }
          _ <- MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, activeDeploy, Wide).use { mismatch =>
            refused(slice.source.exporting(Wide)(mismatch.preflight(r, slice.manifest, _)), Refusal.ManifestMismatch).flatMap(e => IO {
              assertEquals(e.kind, Some(Kind.IndexExpectation)); assertEquals(e.range, Some(rangeOf(key(expected(slice)))))
            }) *> Pair.pristine(mismatch).map(now => assertEquals(now, empty))
          }
          staged <- Pair.copy(target, slice, Wide)
          focus <- until(target, slice.source, r, Wide, staged)(p => current(p).exists((_, n, c) => n == slots.size && c == 0))
          token <- IO(current(focus).get._1)
          before <- IO.blocking(status(token))
          _ <- IO(abort.set(true))
          _ <- refused(target.fill(r, focus, Wide), Refusal.Interrupted)
          _ <- open.use(fresh => fresh.journal(r).flatMap(p => IO.blocking {
            assertEquals(p, focus); assertEquals(status(token), before)
          }))
          _ <- IO(lost.set(true))
          start <- IO.monotonic
          _ <- refused(target.fill(r, focus, Wide), Refusal.Interrupted)
          elapsed <- IO.monotonic.map(_ - start)
          _ <- open.use { fresh => for {
            saved <- fresh.committed(r, focus.sequence).map(_.get)
            replay <- fresh.fill(r, focus, Wide)
            _ <- IO.blocking {
              assertEquals(replay, saved)
              assertNotEquals(status(token).verification, before.verification)
              val cost = saved.evidence match {
                case CommitEvidence.Mongo(_, cost) => cost
                case _ => fail("not Mongo")
              }
              val load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
              println(s"pieces seal page: $cost, ${elapsed.toMillis} ms, load $load")
            }
            _ <- Pair.fill(fresh, r, Wide, saved.next)
            _ <- IO.blocking(mongo.store().read { u =>
              val reads = native.reads(u)
              val pin = reads.manifestHead(heldId.toString).get.pin
              val v = reads.publishedVectors(heldId.toString, pin, 0, slots.size, ReadDeadline.StoreDefault) {
                case HeldAccess.Export(h) => h.pin == pin && h.source == heldId.toString && h.owners == Set(owner)
                case _ => false
              }
              val actual = v.pieces.map(p => VectorBits.Present(p.components.size, p.components.toVector.map(x => java.lang.Float.floatToRawIntBits(x.toFloat))))
              assertEquals(actual, slots.map(_.vector))
              val query = RetrievalQuery(SourceAdmission.Reader(owner), "finding", RetrievalMode.Lexical, Vector.empty,
                false, 0, 10, EpochSeconds.fromInstant(F.now), None, Some(SourceIds.of(Set(heldId.toString))))
              assertEquals(reads.search(query, None).hits, Nil)
              val enabledReads = new MongoTransferSearchPieces(activeDeploy, Wide).retrieval.reads(u)
              assert(enabledReads.search(query, None).hits.exists(h => h.id == heldId.toString && h.generation == pin.id))
              assertEquals(reads.manifestHead(omittedId.toString), None)
              assertEquals(reads.incarnation(omittedId.toString), MongoTransferSearchOmissions.life(omission.receipt.remaining))
            })
            _ <- compare(fresh, slice, Wide)
            _ <- substitute(mongo, slots.drop(1)) {
              refused(fresh.exporting(Single)(ReadbackWitness.scan(slice.manifest, _, Single)), Refusal.InvalidPosting)
                .map(e => assertEquals(e.kind, Some(Kind.IndexPiece)))
            }
            _ <- compare(fresh, slice, Single)
          } yield () }
        } yield ()
      }.unsafeRunSync()
    }}
  }

  database.test("a real publication beyond the ordered-pair envelope leaves the target pristine") { mongo =>
    Pair.postgres { config => Pair.started(config) { db =>
      import ProblemPassages.{Decision, Part as Finding, Point, maximumTags}
      val owner = PiecesPreparationContract.Owner
      val archive = new PostgresArchive(db, config)
      val ingested = archive.ingest(owner, PiecesPreparationContract.request(65, None, 0))
      val claim = archive.claim(Set(config.profile), ClaimScope.Owner(owner), Worker.Leases.production.lease.toSeconds.toInt).get
      val publication = ProblemPublicationFixtures.build(claim, (window, _) => Decision(window.fragments.zipWithIndex.map { (fragment, i) =>
        val tags = List.tabulate(maximumTags)(j => s"pair-${fragment.messagePosition}-$j")
        Finding(Point(i, 0), Point(i + 1, 0), false, "bounded pair fixture", tags)
      }))
      val base = ProblemsPublication.rows(publication)
      val vectors = new ProblemRows {
        def parent: Option[PublicationParent] = base.parent
        def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = base.passages(from)(write)
        def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
          base.pieces(from, stored)((step, rows) => write(step, rows.map(_.copy(embedded = ProblemRows.Embedded.Accepted(List(0.125, -0.5, 0.875))))))
      }
      assert(archive.publishProblems(claim, vectors))
      val inputs = Pair.inputs(config, db)
      val fence = new PostgresTransferFence(db, inputs.binding)
      val work = for {
        target <- MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, deployment(inputs, config.indexingPolicy.defaultEnabled), Wide)
        empty <- Resource.eval(Pair.pristine(target))
        frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
        slice <- capture(db, fence, frozen, config.indexingPolicy.defaultEnabled)
      } yield (target, empty, slice)
      work.use { (target, empty, slice) =>
        val focus = slice.rows(Kind.IndexExpectation).collectFirst {
          case e: Record.IndexExpectation if e.namespace == ns && e.session == ingested.sessionId => e
        }.get
        val start = IO.monotonic
        for {
          at <- start
          rejected <- refused(slice.source.exporting(Wide)(target.preflight(slice.reservation, slice.manifest, _)), Refusal.Limit)
          end <- IO.monotonic
          pristine <- Pair.pristine(target)
          _ <- IO {
            assertEquals(rejected, TransferFailure(Refusal.Limit, Some(Kind.IndexExpectation), Some(rangeOf(key(focus)))))
            assertEquals(pristine, empty)
            println(s"pieces pair limit: ${focus.description.get.pairCount} pairs, ${(end - at).toMillis} ms, pristine")
          }
        } yield ()
      }.unsafeRunSync()
    }}
  }

}

package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{Fixtures as Product, Wire as ProductWire, *}
import chronicle.api.PassageFormat
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The source shape of a queued flat publication stage (transfer kind 40) that a real PostgreSQL archive holds, through
  * the default MongoDB entrance: a build before lineages staged it, its job is Queued and its resume carries no
  * metadata horizon. No supported input carries one today: the entrance refuses it by type before it reserves anything,
  * because a MongoDB claim that matches the stage's run would not continue it (`PublicationRules.continues`) but
  * abandon it and allocate another generation, which would lose the accepted work. */
final class PostgresToMongoQueuedFlatStageTest extends ServerSuite {
  import Pair.{Single, Wide}

  private val publication = new MongoTransferPublicationImport(Wide).kinds + Kind.StagedGeneration + Kind.TagDelta
  private val kinds = Kind.values.toVector.filter(k =>
    Pair.Authority.contains(k) || k.family == Family.Registry || MongoTransferArchiveImport.kinds(k) ||
      MongoTransferWorkImport.Supported(k) || k == Kind.AdmissionAccount || k == Kind.AdmissionMember ||
      MongoTransferSearchHeadsRows.kinds(k) || publication(k))

  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-flat-stage-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def collect(read: PostgresTransferPreparation, kind: Kind, bounds: Bounds): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      if (left <= 0) throw TransferFailure(Refusal.Limit, Some(kind))
      read.page(kind, at, bounds).flatMap { page =>
        page.check(kind, at, ExportWitness.Source(read.frozen).snapshot, bounds)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 128)
  }
  private val summary = "stems running run repeated"
  private val annotator: ScriptedAnnotator = new ScriptedAnnotator {
    def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
      import ProblemPassages.*
      Decision(window.fragments.zipWithIndex.map { (f, i) => Part(Point(i, 0), Point(i + 1, 0), false, summary, List("running")) })
    }
  }
  private val embedder: Embedder = new Embedder {
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO(text.map(_ => List(1.0, 0.0, 0.0)))
    def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
  }

  database.test("a real queued flat stage of a predecessor is refused by type before any reservation, and what stays behind is the product's resume") { mongo =>
    MongoTransferRegistryImportFixtures.timed("PostgreSQL paired queued flat stage") {
      Pair.postgres { config => Pair.started(config) { pg =>
        val stageId = UUID.randomUUID()
        // Replay the predecessor's statements (PassageStorage.stage of 964db53e4: a generation row without lineage or version
        // and a staged row without parent, lineage flag or horizon); the worker's own replay batches write the passages.
        val archive = new PostgresArchive(pg, config, RevisionLayoutPolicy.Epochs) {
          override def publishProblems(claim: Claim, logical: ProblemRows): Boolean = {
            pg.transaction { c =>
              Sql.exec(c, "INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,?,0,?)",
                stageId, claim.sessionId, claim.revision, claim.profile, PassageFormat.ContextAwareProblems.toString, claim.runId)
              Sql.exec(c, "INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Passages',?::jsonb)",
                stageId, claim.jobId, claim.runId, Json.obj("step" -> Json.fromInt(0)).noSpaces)
            }
            val replayed = logical.passages(0)((_, row) => pg.transaction(c => PassageStorage.writePassages(c, stageId, Vector(row))))
            Check(pg.transaction(c => PassageStorage.resume(c, claim, chronicle.StagedGeneration(stageId, StagedPhase.Pieces, 0, Some(replayed.counts)))),
              "fixture", "the flat stage did not record its passage frontier")
            throw DomainError("fixture-stop", "the rest of the publication is not committed")
          }
        }
        val owner = config.users.head.id
        val receipt = archive.ingest(owner, Product.snapshot())
        assert(ModelFixtures.worker(archive, annotator, embedder, config, logstage.IzLogger()).once.unsafeRunSync())
        val (state, run, stored) = pg.transaction(c => Sql.one(c, """SELECT j.state,j.run_id,st.resume FROM ch_staged_generations st
          JOIN ch_jobs j ON j.id=st.job_id AND j.run_id=st.run_id WHERE st.generation=?""", stageId)(r => (r.getString(1), r.getObject(2, classOf[UUID]), ProductWire.parse(r.getString(3))))).get
        assertEquals(state, "Queued")

        // Why no stage is imported: the stage the product wrote carries no horizon, and the rule that MongoDB's claim
        // applies at its start (Publication.start) continues no stage without the horizon in force.
        val horizon = config.indexing.metadataHorizonWindows
        val staged = pg.transaction(c => PassageStorage.staged(c, receipt.jobId, run)).get
        assertEquals((staged.generation, staged.parent, staged.lineageTags, staged.horizon), (stageId, None, false, None))
        assert(!PublicationRules.continues(staged, None, horizon) && !PublicationRules.continues(staged, None, horizon + 1))

        val inputs = Pair.inputs(config, pg)
        val b = inputs.binding
        val deployment = MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
          b.adoption, b.policy, inputs.declaration.users, inputs.keyId, config.indexingPolicy.defaultEnabled, inputs.declaration.profiles)
        val fence = new PostgresTransferFence(pg, b)
        val prepared = for {
          path <- directory
          t <- MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, deployment, Wide)
          target <- Resource.eval(Pair.pristine(t))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), target.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, path, pg.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield (t, read)
        prepared.use { (target, read) =>
          // The reader's own compared directories prove the source closure; a replayed slice would call a stage's alternate identity unlinked.
          def slice(rows: Map[Kind, Vector[Record]]): IO[Pair.Slice] = {
            val source = new StoreExport {
              def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(new ExportView {
                def witness: ExportWitness = ExportWitness.Source(read.frozen)
                def requireUnchanged: IO[Unit] = read.requireUnchanged
                def validateClosure: IO[Unit] = read.requireUnchanged
                def page(kind: Kind, after: Option[Cursor]): IO[Page] =
                  if (rows.contains(kind)) read.page(kind, after, bounds) else IO.pure(Page(Vector.empty, None))
                def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidBytes))
              }).flatTap(_ => read.requireUnchanged)
            }
            source.exporting(Wide)(ExportView.scan(_, Wide)).map(manifest => Pair.Slice(source, manifest, Reservation(read.frozen, manifest.root), rows))
          }
          def preflight(s: Pair.Slice): IO[chronicle.storage.transfer.Admission] = s.source.exporting(Wide)(target.preflight(s.reservation, s.manifest, _))
          def refused(s: Pair.Slice, kind: Kind): IO[Unit] = for {
            failure <- MongoTransferRegistryImportFixtures.refused(preflight(s), Refusal.UnrepresentableStaging)
            _ <- IO(assertEquals((failure.kind, failure.range), (Some(kind), s.manifest.kinds.find(_.kind == kind).flatMap(_.ranges.headOption).map(_.range))))
            _ <- Pair.pristine(target)
            standing <- target.standing(Some(s.reservation.id))
            _ <- IO(assert(standing.isInstanceOf[TargetStanding.Empty], s"the refusal left $standing"))
          } yield ()
          for {
            _ <- read.prepareForSeal(Wide, Single)
            small <- kinds.traverse(k => collect(read, k, Single).map(k -> _)).map(_.toMap)
            wide <- kinds.traverse(k => collect(read, k, Wide).map(k -> _)).map(_.toMap)
            _ <- IO {
              import MongoTransferRegistryImportFixtures.frames
              assertEquals(small.view.mapValues(frames).toMap, wide.view.mapValues(frames).toMap)
              // The shape: a queued run's stage whose resume is the product's own row, and its generation without lineage.
              assertEquals(small(Kind.StagedGeneration).collect { case s: Record.StagedGeneration => (s.generation, s.run, s.phase, s.resume) },
                Vector((stageId, Run(receipt.jobId, run), PublicationPhase.Pieces, Value.SemanticJson(stored))))
              assert(small(Kind.Generation).exists { case g: Record.Generation => g.id.id == stageId && g.lineage.isEmpty && !g.retired; case _ => false })
              assert(stored.hcursor.downField("horizon").failed)
            }
            whole <- slice(small)
            _ <- refused(whole, Kind.StagedGeneration)
            // Without the stage's row the live unversioned generation is refused as before (the flat pin is not weakened).
            remaining <- slice(small - Kind.StagedGeneration)
            _ <- refused(remaining, Kind.Generation)
          } yield ()
        }.unsafeRunSync()
      } }
    }
  }
}

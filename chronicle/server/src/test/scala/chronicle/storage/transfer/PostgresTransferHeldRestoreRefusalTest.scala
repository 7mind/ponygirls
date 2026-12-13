package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Admission as _, Fixtures as _, *}
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using
import HeldRestorePreparation.Outcome
import Manifest.*
import PiecesPreparationContract.{Owner, request as input, rows}
import PostgresTransferFenceFixture.{current, owned, uuid}

final class PostgresTransferHeldRestoreRefusalTest extends munit.FunSuite {
  private val bounds = Bounds.Production
  private val direction = List(3d,4d,0d)
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def withBase[A](use: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-held-transfer")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }

  private def earlierSpace(work: (PostgresArchive,Config,UUID,api.IngestRequest) => Unit): Unit = owned { f =>
    f.db.initialize()
    val legacy = new PostgresArchive(f.db,f.config) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane =
        PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    val source = input(1,None,0)
    val id = legacy.ingest(Owner,source).sessionId
    val claim = legacy.claim(Set(f.config.profile),ClaimScope.Owner(Owner),300).get
    assert(legacy.publishProblems(claim,rows(claim,1,direction)))
    val next = f.config.copy(embedding=f.config.embedding.copy(revision="transfer-held-other-space"))
    Using.resource(new Database(next,IndexProfileCatalog.current(next))) { db =>
      db.initialize()
      work(new PostgresArchive(db,next),next,id,source)
    }
  }

  private def seal(writer: HeldRestoreWriter,id: UUID): Outcome.Prepared = {
    var result = writer.open(id)
    var steps = 0
    while (result.isInstanceOf[Outcome.More] && steps < 100) {
      result = writer.advance(result.asInstanceOf[Outcome.More].cursor,8)
      steps += 1
    }
    result match {
      case prepared: Outcome.Prepared => prepared
      case _ => fail(s"the bounded writer did not produce a sealed restore: $result")
    }
  }

  private def install(lane: PostgresHeldRestoreSwitch,id: UUID): HeldRestoreJournal.Receipt = {
    val receipt = new HeldRestoreSwitch(lane).install(seal(new HeldRestoreWriter(lane.preparation),id))
    lane.read(id,None) { view =>
      assertEquals(view.index.manifestHead(id.toString),Some(receipt.head))
      assertEquals(view.journal.current.flatMap(_.receipt),Some(receipt))
      assertEquals(view.ordinary(PiecesPreparationJournal.Key(id,receipt.binding.source.generation)),Vector.empty)
    }
    receipt
  }

  // The runner owns freeze and sequencing. The fixture supplies only the real preparation entrance, not a seal.
  private def sourceFor(fence: PostgresTransferFence,archive: PostgresArchive,config: Config,base: Path): StoreRetirement =
    new StoreRetirement {
      export fence.{standing,freeze,beginCancel,thaw,retire}
      def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = fence.standing.flatMap {
        case SourceStanding.Frozen(frozen) => work(new ExportView {
          val witness: ExportWitness = ExportWitness.Source(frozen)
          def requireUnchanged: IO[Unit] = fence.readFrozen(frozen)(_ => ())
          def validateClosure: IO[Unit] =
            PostgresTransferPreparation.open(fence,frozen,base,archive.db.profiles,config.indexingPolicy.defaultEnabled,None)
              .use(_.prepareForSeal(b,b))
          def page(kind: Kind,after: Option[Cursor]): IO[Page] = IO(fail("scanned records after preparation"))
          def fileWindow(file: FileId,offset: Long,length: Int): IO[Bytes] = IO(fail("read file after preparation"))
        })
        case _ => IO(fail("runner exported a non-frozen source"))
      }
    }

  private final class ObservedTarget(real: StoreImport) extends StoreImport {
    export real.{standing,exporting,journal,committed,commit,fill,disable,verifyAt,complete}
    var preflights = 0
    var reservations = 0
    def preflight(r: Reservation,m: SealedManifest,view: ExportView): IO[Admission] =
      IO { preflights += 1 } *> real.preflight(r,m,view)
    def reserve(admission: Admission): IO[TargetStanding] = IO { reservations += 1 } *> real.reserve(admission)
  }

  test("a completed held restore refuses source preparation before sealing or target admission") {
    earlierSpace { (archive,config,id,_) =>
      val receipt = install(new PostgresHeldRestoreSwitch(archive.db),id)
      val generation = receipt.binding.source.generation
      val key = Key(Kind.IndexInstallation,Vector(Part.Text(SessionProjection.piecesNamespace),Part.Id(id),
        Part.Subject(IndexSubject.Publication(generation)),Part.Text(receipt.head.pin.version)))
      val fence = current(archive.db)
      val active = run(fence.standing).asInstanceOf[SourceStanding.Active]
      withBase { base =>
        run(Fixtures.memory(Fixtures.seed(),Fixtures.Options()).use { pair =>
          val request = FreezeRequest(FreezeId(uuid()),pair.targetId,Placement.Store)
          val observed = new ObservedTarget(pair.target)
          val notices = Vector.newBuilder[StoreMigration.Notice]
          val migrate = new StoreMigration(sourceFor(fence,archive,config,base),observed,None,active.archive,request,bounds,
            IO.pure(false),n => IO { notices += n; () })
          for {
            before <- pair.target.standing(Some(request.id))
            failure <- migrate.run.attempt
            reopened <- pair.reopenTarget
            after <- reopened.standing(Some(request.id))
            linked <- pair.linkedRecords
            standing <- fence.standing
            _ <- IO {
              assert(before.isInstanceOf[TargetStanding.Empty])
              assertEquals(after,before)
              assertEquals(linked,0)
              assertEquals((observed.preflights,observed.reservations),(0,0))
              assert(!notices.result().exists(_.isInstanceOf[StoreMigration.Notice.Sealed]))
              assertEquals(standing.asInstanceOf[SourceStanding.Frozen].witness.request,request)
              failure match {
                case Left(e: TransferFailure) => assertEquals(e,TransferFailure(Refusal.UnrepresentableStaging,Some(Kind.IndexInstallation),Some(rangeOf(key))))
                case Left(other) => throw other
                case Right(_) => fail("the runner did not refuse the installed restore")
              }
            }
          } yield ()
        })
      }
    }
  }
}

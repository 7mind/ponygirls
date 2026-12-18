package manure.storage

import cats.effect.IO
import distage.{ModuleDef,TagKK}
import java.security.MessageDigest
import manure.{Artifact,DomainError,SecretCodec}
import ponygirls.runtime.{CatsIOInjector,CheckedIO}
import ponygirls.storage.{Files,StorageFailure}

private[storage] object MigrationIO:
  private def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Migration[F]].tagged(Files.Filesystem).from[FileMigration[F]]
    make[Migration[F]].tagged(Files.InStore).from[StoredMigration[F]]
    make[PayloadTraversal[F]].tagged(Files.InStore).from[TraversePayloads[F]]
  }

  private def run(choice: Files.AxisChoiceDef,inputs: ModuleDef): IO[Unit] =
    val graph = new ModuleDef {
      include(inputs)
      include(logic[CheckedIO])
      make[FileSession[CheckedIO]].tagged(Files.Filesystem).from[Filesystem]
      make[StoredSession[CheckedIO]].tagged(Files.InStore).from[Stored]
    }
    CatsIOInjector().produceGet[Migration[CheckedIO]](graph,Files.activation(choice)).use(migration => raise(migration.run))

  def filesystem(args: StoreMigration): IO[Unit] = run(Files.Filesystem,new ModuleDef { make[StoreMigration].fromValue(args) })
  def stored(args: StorePayloadMigration): IO[Unit] = run(Files.InStore,new ModuleDef { make[StorePayloadMigration].fromValue(args) })

  // In particular, a failed prepare must abort the source transaction, not commit retirement with a Left.
  private def raise[A](work: CheckedIO[MigrationError,A]): IO[A] = work.flatMap(IO.fromEither)
  private def lift[A](work: IO[A]): CheckedIO[MigrationError,A] =
    work.map[Either[MigrationError,A]](Right(_)).recover {
      case refused: (TransferFailure | DomainError | StorageFailure) => Left(refused)
    }

  private class Pages(view: ExportView) extends MigrationPages[CheckedIO]:
    def page(kind: TransferKind,after: Option[String]) = lift(view.page(kind,after))

  private class Trees(view: PayloadExportView) extends Pages(view) with TransferTrees[CheckedIO]:
    def tree(artifact: Artifact) = lift(view.tree(artifact).map { underlying => new TransferTree[CheckedIO] {
      def entries(after: Option[PayloadNode]) = lift(underlying.entries(after))
      def entry(path: String) = lift(underlying.entry(path))
      def read(node: PayloadNode,offset: Long,length: Int) = lift(underlying.read(node,offset,length))
    }})

  private abstract class Session(to: StoreImport,at: TransferStep => IO[Unit]) extends MigrationSession[CheckedIO]:
    def token: CheckedIO[Nothing,String] = IO(Right(TransferRoot.token()))
    def checkpoint(step: TransferStep) = lift(at(step))
    def state = lift(to.state)
    def begin(source: ImportSource) = lift(to.begin(source))
    def confirmReservation(source: ImportSource) = lift(to.confirmReservation(source))
    def take(mark: ImportMarker,page: TransferPage) = lift(to.take(mark,page))
    def verifying(mark: ImportMarker)(work: Readback[CheckedIO] => CheckedIO[MigrationError,Unit]) =
      lift(to.verifying(mark) { view => raise(work(new Readback[CheckedIO] {
        def fence = view.fence
        def metadata = lift(TransferDigest.read(view,_ => ()))
        def payloads = view match
          case read: PayloadExportView => Some(new Trees(read))
          case _ => None
      })) })
    def complete(mark: ImportMarker,fence: TransferFence) = lift(to.complete(mark,fence))

  private final class Filesystem(args: StoreMigration) extends Session(args.to,args.checkpoint) with FileSession[CheckedIO]:
    import args.{files,from,to}
    def target = args.target
    def owner = lift(IO.blocking(TransferRoot.read(files.payload)))
    def checkRoot(row: TransferRow.Root) = lift(args.checkRoot(row))
    def validateLease = lift(IO.blocking(files.lease.validate()))
    def handover(owner: String) = lift(IO.blocking(files.lease.run(TransferRoot.handover(files.payload,owner))))
    def freeze(prepare: (String,Option[ImportSource],FileAdmission[CheckedIO]) => CheckedIO[MigrationError,ImportSource]) =
      lift(from.freeze { (origin,retired,view,count) =>
        val admission = new Pages(view) with FileAdmission[CheckedIO]:
          def digest(validate: (Artifact,UploadBudget) => Either[TransferFailure,Unit]) = lift(TransferDigest.read(view, {
            case TransferRow.ArtifactRow(artifact) =>
              val budget = count(artifact)
              to.validateArtifact(artifact,budget.required)
              validate(artifact,budget).fold(throw _,identity)
            case _ => ()
          }))
          def validateProjections = lift(to.validateProjections(view,count))
        raise(prepare(origin,retired,admission))
      })
    def exporting(copy: MigrationPages[CheckedIO] => CheckedIO[MigrationError,ImportMarker]) =
      lift(from.exporting(view => raise(copy(new Pages(view)))))

  private final class Stored(args: StorePayloadMigration) extends Session(args.to,args.checkpoint) with StoredSession[CheckedIO]:
    import args.{from,to}
    def target = args.target
    private def reader(view: ExportView): Option[PayloadReader[CheckedIO]] = view match
      case read: PayloadSourceView => Some(new Trees(read) with PayloadReader[CheckedIO] {
        def artifact(id: String) = lift(read.artifact(id))
        def admission(a: Artifact) = lift(read.admission(a,to.payloadLimits,to.payloadReceiptCapacity))
        def extraLimits(a: Artifact,valueCount: Long) = lift(to.artifactPayloadLimits(a,read,valueCount))
        def storeAdmission = lift(read.storeAdmission(to.payloadLimits))
        def admissionDigest = lift(to.admissionDigest(read))
        def validateReceipts = lift(read.validateReceipts)
      })
      case _ => None
    def freeze(prepare: (String,Option[ImportSource],Option[PayloadReader[CheckedIO]]) => CheckedIO[MigrationError,ImportSource]) =
      lift(from.freeze((origin,retired,view,_) => raise(prepare(origin,retired,reader(view)))))
    def exporting(copy: Option[PayloadReader[CheckedIO]] => CheckedIO[MigrationError,ImportMarker]) =
      lift(from.exporting(view => raise(copy(reader(view)))))
    def preparePayloads(mark: ImportMarker) = lift(to.preparePayloads(mark))
    def payloadProgress(mark: ImportMarker) = lift(to.payloadProgress(mark))
    def takePayload(mark: ImportMarker,held: PayloadProgress,next: PayloadProgress,change: PayloadChange) =
      lift(to.takePayload(mark,held,next,change))
    def sha256: CheckedIO[Nothing,StreamingHash[CheckedIO]] = IO {
      val hash = MessageDigest.getInstance("SHA-256")
      Right(new StreamingHash[CheckedIO] {
        def append(bytes: Array[Byte]): CheckedIO[Nothing,Unit] = IO(Right(hash.update(bytes)))
        def finish: CheckedIO[Nothing,String] = IO(Right(SecretCodec.hex(hash.digest())))
      })
    }

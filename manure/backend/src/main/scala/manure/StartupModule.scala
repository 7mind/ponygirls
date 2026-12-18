package manure

import cats.effect.IO
import distage.{ModuleDef,TagKK}
import java.nio.file.NoSuchFileException
import manure.storage.{ConfinedDirectory,RelativeName,RootLease,TransferFailure,TransferRoot}
import ponygirls.auth.AccountFailure
import ponygirls.retrieval.RetrievalError
import ponygirls.runtime.{CatsIOInjector,CheckedIO,StartFailure}
import ponygirls.storage.StorageFailure

/** Start over the graph's selected storage, lease and services. The command keeps their ownership throughout;
  * these bindings acquire no second pool, authority, embedding service or worker. */
private[manure] object StartupModule extends ModuleDef:
  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[Startup[F]].from[Startup.Impl[F]]
  }
  include(logic[CheckedIO])
  make[StartupUnits[CheckedIO]].from[Units]
  make[StartupFiles[CheckedIO]].from[Files]
  make[StartupDiagnostics[CheckedIO]].from[Diagnostics]

  def run(recover: Boolean,files: Option[RootDirectories],inputs: => ModuleDef): IO[Option[IndexOpening]] = IO.defer {
    CatsIOInjector().produceGet[Startup[CheckedIO]](StartupModule ++ inputs).use { startup =>
      startup.run(recover,files).flatMap {
        case Right(opening) => IO.pure(opening)
        case Left(failure) => IO.raiseError(exception(failure))
      }
    }
  }

  private def exception(failure: StartupFailure): Throwable = failure match
    case StartupStage.Refused(step,cause) =>
      val error: Throwable = cause match
        case failed: ArtifactFailure.Store => failed.original
        case ArtifactFailure.File(original) => original
        case ArtifactFailure.Admission(original) => original
        case other: (SearchFailure | TransferFailure) => other
      StartFailure.staged(step.label).applyOrElse(error,identity[Throwable])
    case raw: (SearchFailure | TransferFailure) => raw

  private final class Diagnostics(lines: String => IO[Unit]) extends StartupDiagnostics[CheckedIO]:
    def at[A](stage: StartupStage)(work: => CheckedIO[StartupStage.Cause,A]): CheckedIO[StartupStage.Refused,A] =
      StartFailure.stage(stage.label,work).map(_.left.map(StartupStage.Refused(stage,_)))
    def write(line: String): CheckedIO[Nothing,Unit] = IO.defer(lines(line)).map(Right(_))

  private def domain[A](action: => IO[A]): CheckedIO[DomainError,A] =
    IO.defer(action).map[Either[DomainError,A]](Right(_)).recover { case refused: DomainError => Left(refused) }

  /** A unit is lifted only after it has ended. In particular the binding callback throws through the unit,
    * rolling back an adoption and the index preparation together. */
  private final class Units(store: RootBindingStore,search: SearchStore) extends StartupUnits[CheckedIO]:
    private def binding[A](action: => IO[A]): CheckedIO[BindingFailure,A] = domain(action).recover {
      case refused: TransferFailure => Left(refused)
      case refused: StorageFailure => Left(refused)
    }
    private def index[A](action: => IO[A]): CheckedIO[SearchIndexFailure | TransferFailure,A] =
      binding(action).recover { case refused: RetrievalError => Left(refused) }
    def observe(): CheckedIO[BindingFailure,RootOwnershipState] = binding(store.observe())
    def migrate(): CheckedIO[BindingFailure,Unit] = binding(store.migrate())
    def prepareIndex(): CheckedIO[SearchIndexFailure | TransferFailure,Unit] = index(search.prepareIndex())
    def initialize(check: RootBindingUnit => Unit): CheckedIO[SearchFailure | TransferFailure,Unit] =
      index(store.initialize(check)).recover { case refused: AccountFailure => Left(refused) }
    def reproject(): CheckedIO[SearchIndexFailure | TransferFailure,Unit] = index(search.reproject())

  private final class Files(config: Config,lease: RootLease) extends StartupFiles[CheckedIO]:
    private val MaxTreeDepth = 68
    def validateLease(): CheckedIO[Nothing,Unit] = IO.blocking(Right(lease.validate()))
    def requireOwner(root: ConfinedDirectory,expected: Option[String]): CheckedIO[DomainError | TransferFailure,Unit] =
      domain(IO.blocking(TransferRoot.requireOwner(root,expected))).recover { case refused: TransferFailure => Left(refused) }
    def revalidate(root: ConfinedDirectory,ownership: AcceptedRootOwnership): CheckedIO[DomainError,Unit] =
      domain(IO.blocking(ownership.revalidate(root)))
    def validateImport(root: ConfinedDirectory,control: ConfinedDirectory,record: ImportedDestination,
      firstAdoption: Boolean,requireWritable: Boolean,accepted: Option[ImportedRootWitness]): CheckedIO[DomainError,Unit] =
      domain(IO.blocking(ImportReceipt.validate(config,root,control,record,firstAdoption,requireWritable,accepted)))
    def hasPayload(root: ConfinedDirectory): CheckedIO[Nothing,Boolean] = IO.blocking {
      Right(Vector("staging","live").exists { name =>
        try root.tree(RelativeName.parse(name),config.limits.cleanupEntries,MaxTreeDepth).nonEmpty
        catch case _: NoSuchFileException => false
      })
    }

package manure

import izumi.functional.bio.{Error2,F}
import manure.storage.{ConfinedDirectory,TransferFailure}
import ponygirls.storage.{StorageFailure,StorageFailureClass}

private[manure] type BindingFailure = DomainError | StorageFailure | TransferFailure
private[manure] type StartupFailure = SearchFailure | TransferFailure | StartupStage.Refused

private[manure] enum StartupStage(val label: String):
  case Database extends StartupStage("database")
  case Schema extends StartupStage("schema")
  case Embedding extends StartupStage("embedding")
  case Auth extends StartupStage("auth")
  case Reconcile extends StartupStage("reconcile")
  case Projection extends StartupStage("projection")

private[manure] object StartupStage:
  type Cause = SearchFailure | TransferFailure | ArtifactFailure
  final case class Refused(stage: StartupStage,cause: Cause)

/** A stage names both a checked refusal and an unexpected failure, without turning a defect into a refusal. */
private[manure] trait StartupDiagnostics[F[+_,+_]]:
  def at[A](stage: StartupStage)(work: => F[StartupStage.Cause,A]): F[StartupStage.Refused,A]
  def write(line: String): F[Nothing,Unit]

/** Units of the selected store. `check` is synchronous and must abort the unit on refusal. */
private[manure] trait StartupUnits[F[+_,+_]]:
  def observe(): F[BindingFailure,RootOwnershipState]
  def migrate(): F[BindingFailure,Unit]
  def prepareIndex(): F[SearchIndexFailure | TransferFailure,Unit]
  def initialize(check: RootBindingUnit => Unit): F[SearchFailure | TransferFailure,Unit]
  def reproject(): F[SearchIndexFailure | TransferFailure,Unit]

private[manure] trait StartupFiles[F[+_,+_]]:
  def validateLease(): F[Nothing,Unit]
  def requireOwner(root: ConfinedDirectory,expected: Option[String]): F[DomainError | TransferFailure,Unit]
  def revalidate(root: ConfinedDirectory,ownership: AcceptedRootOwnership): F[DomainError,Unit]
  def validateImport(root: ConfinedDirectory,control: ConfinedDirectory,record: ImportedDestination,
    firstAdoption: Boolean,requireWritable: Boolean,accepted: Option[ImportedRootWitness]): F[DomainError,Unit]
  def hasPayload(root: ConfinedDirectory): F[Nothing,Boolean]

private[manure] trait Startup[F[+_,+_]]:
  def run(recover: Boolean,files: Option[RootDirectories]): F[StartupFailure,Option[IndexOpening]]

private[manure] object Startup:
  final class Impl[F[+_,+_]: Error2](units: StartupUnits[F],roots: StartupFiles[F],ownership: RootOwnership[F],
    authority: Option[RootVolumes[F]],adoption: SearchAdoption[F],accounts: AccountService[F],artifacts: ArtifactService[F],
    diagnostics: StartupDiagnostics[F]) extends Startup[F]:
    def run(recover: Boolean,files: Option[RootDirectories]): F[StartupFailure,Option[IndexOpening]] = for
      observation <- firstUse
      check <- files match
        case Some(value) => checkFilesystem(recover,value,observation)
        case None => checkStore(observation)
      _ <- diagnostics.at(StartupStage.Schema)(roots.validateLease() *> units.migrate() *> units.prepareIndex())
      opening <- diagnostics.at(StartupStage.Embedding)(adoption.decide())
      _ <- units.initialize(check)
      _ <- F.traverse_(opening.toList.flatMap(decided => SearchEmbedding.lines(decided.decision)))(line => diagnostics.write("manure " + line))
      _ <- if recover then restore() else F.unit
    yield opening

    /** First-use JDBC, credential and admission failures belong to the database stage. Domain refusals stay raw
      * for Main.resources callers, as do refusals in the later binding unit. */
    private def firstUse: F[DomainError | StartupStage.Refused,RootOwnershipState] =
      diagnostics.at(StartupStage.Database)(units.observe()).leftMap {
        case StartupStage.Refused(_,refusal: DomainError) => refusal
        case other => other
      }

    private def checkStore(state: RootOwnershipState): F[DomainError,RootBindingUnit => Unit] = for
      _ <- F.ifThenFail(authority.nonEmpty)(DomainError("root-binding-policy"))
      // A filesystem binding or import cannot become store-backed merely by changing the setting.
      _ <- F.ifThenFail(state.binding.nonEmpty || state.destination.nonEmpty || state.migration.nonEmpty || state.transferOwner.nonEmpty)(DomainError("migration-required"))
    yield (unit: RootBindingUnit) => Require(unit.stored.isEmpty,"migration-required")

    /** Read-only before schema and recovery. The returned check runs inside the initialization unit, immediately
      * before adopting or comparing a binding. */
    private def checkFilesystem(recover: Boolean,files: RootDirectories,state: RootOwnershipState): F[DomainError | TransferFailure,RootBindingUnit => Unit] = for
      _ <- roots.requireOwner(files.payload,state.transferOwner)
      accepted <- ownership.verify(files,state)
      _ <- roots.revalidate(files.payload,accepted)
      _ <- state.destination match
        case Some(record) if recover || record.source.nonEmpty =>
          F.fromOption(DomainError("migration-required"))(files.control).flatMap { control =>
            roots.validateImport(files.payload,control,record,state.binding.isEmpty,recover,accepted.imported)
          }
        // A matching existing binding allows orphan cleanup after a committed last-row delete. Without persistent
        // ownership enforcement even an existing row cannot authorize that cleanup.
        case None if recover && state.emptyArtifacts && (state.binding.isEmpty || accepted.binding.isEmpty) =>
          roots.hasPayload(files.payload).flatMap(unexpected => F.ifThenFail(unexpected)(DomainError("migration-required")))
        case _ => F.unit
    yield (unit: RootBindingUnit) => if recover then
      // Both physical claims remain held; validate again before the first insert.
      accepted.revalidate(files.payload)
      files.control.foreach(_.physicalIdentity)
      accepted.binding.foreach { binding =>
        val bytes = binding.bytes
        if state.binding.isEmpty then unit.adopt(binding)
        Require(unit.stored.exists(java.util.Arrays.equals(_,bytes)),"migration-required")
      }

    private def restore(): F[StartupStage.Refused,Unit] = for
      _ <- diagnostics.at(StartupStage.Auth)(accounts.initialize())
      passedBy <- diagnostics.at(StartupStage.Reconcile)(artifacts.initialize())
      _ <- if passedBy > 0 then diagnostics.write(passedByLine(passedBy)) else F.unit
      _ <- diagnostics.at(StartupStage.Projection)(units.reproject())
    yield ()

    /** The line of a start whose recovery passed artifacts by because the store ended their unit of work as too long:
      * how many were left as they are, and the code ([[ArtifactService.reconcile]]). */
    private def passedByLine(left: Int): String =
      s"manure warning stage=reconcile left=$left code=${StorageFailureClass.UnitTooLong.code}"

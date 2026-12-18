package manure

import izumi.functional.bio.{Error2,F}
import manure.storage.{ConfinedDirectory,ExistingFileAccess,RelativeName}
import ponygirls.storage.StorageFailure
import scala.util.Using

enum RootMigrationPoint:
  case PendingCommitted,TemporaryCreated,TemporarySynced,MarkerPublished,BeforeBindingCommit,AppliedCommitted

trait RootMigrationCheckpoints:
  def reached(point: RootMigrationPoint): Unit

object RootMigrationCheckpoints:
  def quiet: RootMigrationCheckpoints = new RootMigrationCheckpoints:
    def reached(point: RootMigrationPoint): Unit = ()

final case class RootMigrationResult(planSha256: String,replayed: Boolean,contextRefreshed: Boolean)

type RootMigrationFailure = DomainError | StorageFailure

/** The callbacks have the same synchronous abort semantics as [[RootMigrationStore]]. */
private[manure] trait RootMigrationUnits[F[+_,+_]]:
  def snapshot[A](work: RootMigrationView => A): F[RootMigrationFailure,A]
  def read[A](work: RootMigrationView => A): F[RootMigrationFailure,A]
  def exclusive[A](work: RootMigrationUnit => A): F[RootMigrationFailure,A]

/** Each command acquires the store after the physical claims on the roots and releases it before them. */
private[manure] trait RootMigrationClaims[F[+_,+_]]:
  def use[A](work: (RootDirectories,RootMigrationUnits[F]) => F[RootMigrationFailure,A]): F[RootMigrationFailure,A]

private[manure] trait RootMigrationFiles[F[+_,+_]]:
  def capture(payload: ConfinedDirectory,control: ConfinedDirectory,record: ImportedDestination,volume: RootVolume): F[DomainError,ImportedRootWitness]
  def validate(payload: ConfinedDirectory,control: ConfinedDirectory,record: ImportedDestination,accepted: ImportedRootWitness): F[DomainError,Unit]
  def nonce: F[Nothing,Vector[Byte]]
  def publish(payload: ConfinedDirectory,plan: RootMigrationPlan,steps: RootMigrationCheckpoints): F[DomainError,Unit]
  def applied(steps: RootMigrationCheckpoints): F[DomainError,Unit]

trait RootIdentityMigration[F[+_,+_]]:
  def prepare(continuityEvidence: String): F[RootMigrationFailure,RootMigrationPlan]
  def applyPlan(plan: RootMigrationPlan,expectedSha256: String,steps: RootMigrationCheckpoints): F[RootMigrationFailure,RootMigrationResult]

object RootIdentityMigration:
  export RootIdentityModule.{prepare,applyPlan}

  private[manure] final class Impl[F[+_,+_]: Error2](config: Config,claims: RootMigrationClaims[F],authority: RootVolumes[F],
    roots: RootInspection[F],markers: RootMigrationFiles[F]) extends RootIdentityMigration[F]:
    def prepare(continuityEvidence: String): F[RootMigrationFailure,RootMigrationPlan] = claims.use { (files,migration) => for
      before <- migration.snapshot { result =>
        Require(result.migration.isEmpty,"migration-pending")
        result
      }
      legacy <- before.binding match
        case found: PhysicalRootBinding => F.pure(found)
        case _ => F.fail(DomainError("migration-not-legacy"))
      clear <- roots.unmarked(files.payload)
      _ <- F.ifThenFail(!clear)(DomainError("migration-pending"))
      initial <- roots.physical(files.payload)
      _ <- F.ifThenFail(legacy.inode != initial.inode)(DomainError("authority-mismatch"))
      witness <- authority.observe(config.dataDir,files.payload)(identity)
      imported <- before.destination match
        case Some(record) => RootOwnership.control[F](config,files).flatMap { (control,path) => for
          current <- authority.observe(path,control)(identity)
          captured <- markers.capture(files.payload,control,record,current.volume)
          _ <- F.ifThenFail(captured.payload != legacy)(DomainError("migration-required"))
        yield Some(captured) }
        case None => F.pure(None)
      nonce <- markers.nonce
      observed <- roots.physical(files.payload)
      plan <- F.fromEither {
        try Right(RootMigrationPlan(before.database,config.dataDir,config.migrationReceiptDir,legacy,observed,witness,
          imported,before.destination,nonce,continuityEvidence))
        catch case refused: DomainError => Left(refused)
      }
      _ <- migration.read(current => Require(current == before,"migration-plan-stale"))
    yield plan }

    private def validateImport(plan: RootMigrationPlan,files: RootDirectories): F[DomainError,Unit] = plan.imported match
      case Some(accepted) => RootOwnership.control[F](config,files).flatMap { (control,path) => for
        witness <- authority.observe(path,control)(identity)
        _ <- F.ifThenFail(witness.volume != accepted.controlVolume)(DomainError("authority-mismatch"))
        observed <- roots.physical(control)
        _ <- F.ifThenFail(observed.inode != accepted.control.inode)(DomainError("authority-mismatch"))
        record <- F.fromOption(DomainError("migration-required"))(plan.destination)
        _ <- markers.validate(files.payload,control,record,accepted)
      yield () }
      case None => F.unit

    def applyPlan(plan: RootMigrationPlan,expectedSha256: String,steps: RootMigrationCheckpoints): F[RootMigrationFailure,RootMigrationResult] = for
      _ <- F.ifThenFail(!expectedSha256.matches("[0-9a-f]{64}") || expectedSha256 != plan.sha256)(DomainError("migration-plan-invalid"))
      result <- claims.use { (files,migration) => for
        witness <- authority.observe(config.dataDir,files.payload)(identity)
        _ <- F.ifThenFail(witness.volume != plan.volume.volume)(DomainError("migration-plan-stale"))
        _ <- validateImport(plan,files)
        before <- migration.exclusive { unit =>
          val current=unit.view;validate(config,plan,files,current,witness)
          current.migration match
            case Some(receipt) if receipt.status == StoredRootMigration.Applied =>
              Require(current.binding == plan.portable,"migration-receipt-invalid")
            case Some(receipt) =>
              Require(receipt.status == StoredRootMigration.Pending && current.binding == plan.legacy,"migration-receipt-invalid")
            case None =>
              Require(RootOwnership.unmarked(files.payload,config.migrationManifestMaxEntries),"migration-pending")
              unit.begin(plan)
          current
        }
        refreshed <- if witness != plan.volume then F.pure(true) else roots.physical(files.payload).map(_ != plan.observed)
        replayed = before.migration.exists(_.status == StoredRootMigration.Applied)
        _ <- if replayed then for
          binding <- roots.binding(files.payload,witness)
          _ <- F.ifThenFail(binding != plan.portable)(DomainError("migration-receipt-invalid"))
          preparing <- roots.preparing(files.payload)
          _ <- F.ifThenFail(preparing)(DomainError("migration-receipt-invalid"))
        yield ()
        else for
          _ <- markers.publish(files.payload,plan,steps)
          _ <- migration.exclusive { unit =>
            val current=unit.view;validate(config,plan,files,current,witness)
            Require(current.binding == plan.legacy && current.migration.exists(receipt => receipt.status == StoredRootMigration.Pending && receipt.plan == plan),"migration-plan-stale")
            Require(RootMarker.binding(files.payload,witness) == plan.portable,"migration-pending")
            steps.reached(RootMigrationPoint.BeforeBindingCommit)
            unit.finish(plan)
          }
          _ <- markers.applied(steps)
        yield ()
      yield RootMigrationResult(plan.sha256,replayed,refreshed) }
    yield result

  private def validate(config: Config,plan: RootMigrationPlan,files: RootDirectories,current: RootMigrationView,witness: RootVolumeWitness): Unit =
    files.lease.validate();files.controlLease.foreach(_.validate())
    Require(config.dataDir == plan.payloadPath && config.migrationReceiptDir == plan.controlPath &&
      current.database == plan.database && current.destination == plan.destination &&
      witness.volume == plan.volume.volume,"migration-plan-stale")
    val observed=RootBinding.physical(files.payload)
    current.migration match
      case Some(receipt) =>
        Require(receipt.plan == plan,"migration-plan-conflict")
        Require(observed.inode == plan.observed.inode,"migration-plan-stale")
      case None =>
        Require(current.binding == plan.legacy && observed == plan.observed && witness == plan.volume,"migration-plan-stale")

  private def temporary(plan: RootMigrationPlan): RelativeName = RelativeName.parse(RootOwnership.TemporaryPrefix.toString+plan.sha256)
  /** One blocking publication, with no cancellation boundary between creating the temporary file and syncing the rename. */
  private[manure] def installMarker(root: ConfinedDirectory,plan: RootMigrationPlan,steps: RootMigrationCheckpoints,maxRootEntries: Int): Unit =
    steps.reached(RootMigrationPoint.PendingCommitted)
    RootMarker.read(root) match
      case Some(existing) =>
        Require(existing.toVector == plan.marker && !root.hasRootEntryPrefix(RootOwnership.TemporaryPrefix,maxRootEntries),"migration-pending")
      case None =>
        val name=temporary(plan)
        val file=try root.openExistingFile(name,ExistingFileAccess.ReadWrite)
          catch case _: java.nio.file.NoSuchFileException =>
            val created=root.createFile(name)
            try steps.reached(RootMigrationPoint.TemporaryCreated)
            catch case scala.util.control.NonFatal(error) =>
              created.close()
              throw error
            created
        Using.resource(file) { open =>
          val size=open.size();Require(size >= 0 && size <= RootMarker.Bytes,"migration-pending")
          val prefix=open.read(0,RootMarker.Bytes+1)
          Require(prefix.toVector == plan.marker.take(size.toInt) && open.size() == size,"migration-pending")
          open.write(size,plan.marker.drop(size.toInt).toArray);open.forceFile()
        }
        steps.reached(RootMigrationPoint.TemporarySynced)
        root.moveNew(name,RootMarker.Name);root.forceRootDirectory()
        Require(RootMarker.read(root).exists(_.toVector == plan.marker),"migration-pending")
    steps.reached(RootMigrationPoint.MarkerPublished)

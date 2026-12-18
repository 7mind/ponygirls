package haystack.storage

import haystack.domain.{Fault, ItemKey, RevisionMeta, StoredItem}
import ponygirls.auth.AccountRecord
import ponygirls.runtime.StartFailure.StageFailure
import ponygirls.storage.StorageFailure

private[storage] type MigrationError = StoreMigrationRefused | TransferRefused | Fault | StorageFailure | StageFailure

private[storage] trait Migration[F[+_, +_]] {
  def run: F[MigrationError, StoreMigration.Summary]
}
private[storage] trait Reversion[F[+_, +_]] {
  def run: F[MigrationError, Unit]
}

private[storage] trait MigrationView[F[+_, +_]] {
  def origin: String
  def activityProject: String
  def retirement: Option[Retirement]
  def completionFence: ImportFence
  def requireUnchanged: F[MigrationError, Unit]
  def revisions(after: Option[String]): F[MigrationError, ExportPiece[RevisionSnapshot]]
  def writes(after: Option[String]): F[MigrationError, ExportPiece[RecordedWrite]]
  def accounts(after: Option[String]): F[MigrationError, ExportPiece[AccountRecord]]
}

private[storage] trait MigrationReads[F[+_, +_]] {
  def allCurrent(): F[MigrationError, Vector[StoredItem]]
  def history(key: ItemKey): F[MigrationError, Vector[RevisionMeta]]
  def revision(key: ItemKey, revision: Long): F[MigrationError, Option[StoredItem]]
  def observedValues(field: String): F[MigrationError, Vector[String]]
}

private[storage] trait MigrationStages[F[+_, +_]] {
  def stage[A](name: String, work: => F[MigrationError, A]): F[MigrationError, A]
  def report(line: String): F[Nothing, Unit]
  def successor: String
  def standing: F[MigrationError, StoreStanding]
}

private[storage] trait MigrationPorts[F[+_, +_]] extends MigrationStages[F] {
  def activityProjectId: String
  def after(step: StoreMigration.Step): F[Nothing, Unit]
  def stopped: F[Nothing, Boolean]
  def sourceExport[A](work: MigrationView[F] => F[MigrationError, A]): F[MigrationError, A]
  def targetExport[A](work: MigrationView[F] => F[MigrationError, A]): F[MigrationError, A]
  def importState: F[MigrationError, ImportState]
  def beginImport(from: ImportSource, resume: String): F[MigrationError, Unit]
  def importRevisions(sequence: Long, records: Vector[RevisionSnapshot], resume: String): F[MigrationError, Unit]
  def importWrites(sequence: Long, records: Vector[RecordedWrite], resume: String): F[MigrationError, Unit]
  def importAccounts(sequence: Long, records: Vector[AccountRecord], resume: String): F[MigrationError, Unit]
  def retire(retirement: Retirement): F[MigrationError, Unit]
  def completeVerifiedImport(sequence: Long, fence: ImportFence): F[MigrationError, Unit]
  def both[A](ask: MigrationReads[F] => F[MigrationError, A]): F[MigrationError, (A, A)]
  def parallel[A, B](values: Vector[A], limit: Int)(read: A => F[MigrationError, B]): F[MigrationError, Vector[B]]
  /** Run the check even on a failed read (including a defect), not on cancellation. Its failure wins. */
  def checkedAfter[A](read: F[MigrationError, A], check: F[MigrationError, Unit]): F[MigrationError, A]
}

private[storage] trait ReturnTarget[F[+_, +_]] {
  def importState: F[MigrationError, ImportState]
  def retireImport(from: ImportSource): F[MigrationError, Unit]
}
private[storage] trait ReturnPorts[F[+_, +_]] extends MigrationStages[F] {
  def withoutTarget: Boolean
  def wrongTarget(successor: String): StoreMigrationRefusal
  def target[A](work: Either[String, Option[ReturnTarget[F]]] => F[MigrationError, A]): F[MigrationError, A]
  def after(step: StoreReturn.Step): F[Nothing, Unit]
  def restore(retirement: Retirement): F[MigrationError, Unit]
}

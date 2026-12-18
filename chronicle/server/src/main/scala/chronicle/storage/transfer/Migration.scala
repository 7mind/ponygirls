package chronicle.storage.transfer

import chronicle.storage.files.RootBinding
import distage.{ModuleDef, TagKK, With}
import java.util.UUID
import Manifest.*
import StoreMigration.{Notice, Result}

/** A single offline invocation. The source and target capabilities expire with the command's resource scope. */
private[chronicle] trait Migration[F[+_, +_]] {
  def attempt(endpoints: Migration.Endpoints[F], stop: F[Nothing, Boolean],
    report: Notice => F[Nothing, Unit]): Migration.Attempt[F] @With[MigrationAttempt[F]]
}

private[chronicle] object Migration {
  final class Endpoints[F[+_, +_]](val source: Source[F], val target: Target[F], val roots: Option[Roots[F]],
    val archive: UUID, val request: FreezeRequest, val bounds: Bounds)

  trait Roots[F[+_, +_]] {
    def exclusively[A](request: FreezeRequest)(work: Root[F] => F[TransferFailure, A]): F[TransferFailure, A]
  }
  trait Root[F[+_, +_]] {
    def root: RootBinding
    def requireUnchanged: F[TransferFailure, Unit]
    def reclaim(cancelling: Cancelling, disabled: Disabled): F[TransferFailure, RootReclaim]
    def handoff(retirement: Retirement): F[TransferFailure, RootHandoff]
  }
  trait View[F[+_, +_]] {
    def witness: ExportWitness
    def requireUnchanged: F[TransferFailure, Unit]
    def validateClosure: F[TransferFailure, Unit]
    def page(kind: Kind, after: Option[Cursor]): F[TransferFailure, Page]
    def fileWindow(file: FileId, offset: Long, length: Int): F[TransferFailure, Bytes]
  }
  trait Export[F[+_, +_]] {
    def exporting[A](bounds: Bounds)(work: View[F] => F[TransferFailure, A]): F[TransferFailure, A]
  }
  trait Source[F[+_, +_]] extends Export[F] {
    def standing: F[TransferFailure, SourceStanding]
    def terminalEvidence(id: FreezeId): F[TransferFailure, SourceTerminalEvidence]
    def finishPreparation(decision: TransferTerminal): F[TransferFailure, Unit]
    def freeze(request: FreezeRequest): F[TransferFailure, Frozen]
    def scan(view: View[F], bounds: Bounds): F[TransferFailure, SealedManifest]
    def beginCancel(id: FreezeId): F[TransferFailure, Cancelling]
    def thaw(cancelling: Cancelling, disabled: Disabled, root: Option[RootReclaim]): F[TransferFailure, SourceStanding]
    def retire(reservation: Reservation, verified: Verified): F[TransferFailure, Retirement]
  }
  trait Target[F[+_, +_]] extends Export[F] {
    def standing(id: FreezeId): F[TransferFailure, TargetStanding]
    def negativeDecision(id: FreezeId): F[TransferFailure, Option[NegativeDecision]]
    def preflight(reservation: Reservation, manifest: SealedManifest, view: View[F]): F[TransferFailure, Admission]
    def reserve(admission: Admission): F[TransferFailure, TargetStanding]
    def journal(reservation: Reservation): F[TransferFailure, Progress]
    def committed(reservation: Reservation, sequence: Sequence): F[TransferFailure, Option[JournalEntry]]
    def commit(unit: ImportUnit): F[TransferFailure, JournalEntry]
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): F[TransferFailure, JournalEntry]
    def readback(manifest: SealedManifest, view: View[F], bounds: Bounds): F[TransferFailure, ReadbackWitness]
    def verifyAt(reservation: Reservation, read: ReadbackWitness): F[TransferFailure, Verified]
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): F[TransferFailure, Complete]
    def disable(cancelling: Cancelling): F[TransferFailure, Disabled]
  }

  trait Attempt[F[+_, +_]] {
    def execute(cancelling: Boolean): F[TransferFailure, Result]
  }

  def module[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    makeFactory[Migration[F]]
  }
}

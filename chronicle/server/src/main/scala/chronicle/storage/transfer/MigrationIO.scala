package chronicle.storage.transfer

import cats.effect.IO
import cats.syntax.all.*
import chronicle.ChronicleInjector
import java.util.UUID
import ponygirls.runtime.CheckedIO
import scala.util.control.NonFatal
import Manifest.*
import StoreMigration.{Notice, Result}

/** Interpret the same scoped ports for native stores and in-memory endpoints. A refusal inside a callback must
  * still abort it: an IO that successfully returns Left would give the store the wrong exit case. */
private[chronicle] object MigrationIO {
  private def checked[A](op: => IO[A]): CheckedIO[TransferFailure, A] = IO.defer(op).attemptNarrow[TransferFailure]
  private def callback[A](op: CheckedIO[TransferFailure, A]): IO[A] = op.flatMap(IO.fromEither)

  // Do not hand native error text (or causes containing it) to a command, even on a lost response.
  def sanitized[A](op: => IO[A]): CheckedIO[TransferFailure, A] = checked(IO.defer(op).adaptError {
    case e: TransferFailure => TransferFailure(e.code, e.kind, e.range.filter(r => r >= 0 && r <= 255))
    case NonFatal(_) => TransferFailure(Refusal.Interrupted)
  })

  def result(op: => CheckedIO[TransferFailure, Result]): CheckedIO[TransferFailure, Result] = sanitized(callback(op))

  def standalone(endpoints: Migration.Endpoints[CheckedIO], cancelling: Boolean, stop: IO[Boolean],
    report: Notice => IO[Unit]): IO[Result] = IO.defer {
    ChronicleInjector().produceGet[Migration[CheckedIO]](Migration.module[CheckedIO]).use { migration =>
      callback(result(migration.attempt(endpoints, stop.map(Right(_)), notice => report(notice).map(Right(_))).execute(cancelling)))
    }
  }

  private def view(v: ExportView): Migration.View[CheckedIO] = new Migration.View[CheckedIO] {
    def witness = v.witness
    def requireUnchanged = checked(v.requireUnchanged)
    def validateClosure = checked(v.validateClosure)
    def page(kind: Kind, after: Option[Cursor]) = checked(v.page(kind, after))
    def fileWindow(file: FileId, offset: Long, length: Int) = checked(v.fileWindow(file, offset, length))
  }

  private def native(v: Migration.View[CheckedIO]): ExportView = new ExportView {
    def witness = v.witness
    def requireUnchanged = callback(v.requireUnchanged)
    def validateClosure = callback(v.validateClosure)
    def page(kind: Kind, after: Option[Cursor]) = callback(v.page(kind, after))
    def fileWindow(file: FileId, offset: Long, length: Int) = callback(v.fileWindow(file, offset, length))
  }

  private abstract class Export(port: StoreExport) extends Migration.Export[CheckedIO] {
    def exporting[A](bounds: Bounds)(work: Migration.View[CheckedIO] => CheckedIO[TransferFailure, A]) =
      checked(port.exporting(bounds)(v => callback(work(view(v)))))
  }
  private def source(port: StoreRetirement): Migration.Source[CheckedIO] = new Export(port) with Migration.Source[CheckedIO] {
    def standing = checked(port.standing)
    def terminalEvidence(id: FreezeId) = checked(port.terminalEvidence(id))
    def finishPreparation(decision: TransferTerminal) = sanitized(port.finishPreparation(decision))
    def freeze(request: FreezeRequest) = checked(port.freeze(request))
    def scan(v: Migration.View[CheckedIO], bounds: Bounds) = checked(ExportView.scan(native(v), bounds))
    def beginCancel(id: FreezeId) = checked(port.beginCancel(id))
    def thaw(c: Cancelling, d: Disabled, root: Option[RootReclaim]) = checked(port.thaw(c, d, root))
    def retire(r: Reservation, v: Verified) = checked(port.retire(r, v))
  }
  private def target(port: StoreImport): Migration.Target[CheckedIO] = new Export(port) with Migration.Target[CheckedIO] {
    def standing(id: FreezeId) = checked(port.standing(Some(id)))
    def negativeDecision(id: FreezeId) = checked(port.negativeDecision(id))
    def preflight(r: Reservation, m: SealedManifest, v: Migration.View[CheckedIO]) = checked(port.preflight(r, m, native(v)))
    def reserve(a: Admission) = checked(port.reserve(a))
    def journal(r: Reservation) = checked(port.journal(r))
    def committed(r: Reservation, sequence: Sequence) = checked(port.committed(r, sequence))
    def commit(unit: ImportUnit) = checked(port.commit(unit))
    def fill(r: Reservation, p: Progress, b: Bounds) = checked(port.fill(r, p, b))
    def readback(m: SealedManifest, v: Migration.View[CheckedIO], b: Bounds) = checked(ReadbackWitness.scan(m, native(v), b))
    def verifyAt(r: Reservation, read: ReadbackWitness) = checked(port.verifyAt(r, read))
    def complete(v: Verified, r: Retirement, root: Option[RootHandoff]) = checked(port.complete(v, r, root))
    def disable(c: Cancelling) = checked(port.disable(c))
  }
  private def roots(port: StoreRootTransfer): Migration.Roots[CheckedIO] = new Migration.Roots[CheckedIO] {
    def exclusively[A](request: FreezeRequest)(work: Migration.Root[CheckedIO] => CheckedIO[TransferFailure, A]) =
      checked(port.exclusively(request)(v => callback(work(new Migration.Root[CheckedIO] {
        def root = v.root
        def requireUnchanged = checked(v.requireUnchanged)
        def reclaim(c: Cancelling, d: Disabled) = checked(v.reclaim(c, d))
        def handoff(r: Retirement) = checked(v.handoff(r))
      }))))
  }

  def endpoints(from: StoreRetirement, to: StoreImport, files: Option[StoreRootTransfer], archive: UUID,
    request: FreezeRequest, bounds: Bounds): Migration.Endpoints[CheckedIO] =
    new Migration.Endpoints(source(from), target(to), files.map(roots), archive, request, bounds)
}

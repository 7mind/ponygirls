package chronicle.storage.transfer

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.files.RootBinding
import java.util.UUID
import Manifest.*

private[chronicle] enum Refusal {
  case InvalidRecord, InvalidCursor, InvalidInterval, InvalidDensity, InvalidPosting, InvalidBytes, Duplicate, MissingLink
  case Limit, QueuePrecision, SourceLayout, LiveWork, UnrepresentableStaging, Placement, Deployment, AccountKey
  case SourceBusy, SourceChanged, TargetChanged, TargetOccupied, WrongReservation, Disabled, NotImporting, NotReady
  case PrivateFileTail, RetiredFileRange, NamedErasePending, UnnamedErasePending
  case JournalGap, JournalDivergence, ManifestMismatch, WrongRetirement, RootAuthority, Interrupted
  case MissingTerminalEvidence
}
private[chronicle] final case class TransferFailure(code: Refusal, kind: Option[Kind] = None, range: Option[Int] = None)
    extends RuntimeException(s"$code${kind.fold("")(k => s":$k")}${range.fold("")(r => s":range-$r")}")
private[transfer] def demand(ok: Boolean, code: Refusal, kind: Option[Kind] = None, range: Option[Int] = None): Unit =
  if (!ok) throw TransferFailure(code, kind, range)

private[chronicle] enum Backend { case MongoDB, ClickHouse }
private[chronicle] final case class TargetId(instance: UUID, database: String, backend: Backend) {
  override def toString: String = s"TargetId($backend,<redacted>)"
}
private[chronicle] final case class FreezeId(value: UUID)
private[chronicle] final case class FreezeRequest(id: FreezeId, successor: TargetId, placement: Placement)
private[chronicle] final case class Frozen(request: FreezeRequest, header: Header) {
  demand(request.id.value == header.freeze && request.placement == header.placement, Refusal.SourceChanged)
}
private[chronicle] final case class Reservation(frozen: Frozen, root: Digest) {
  def id: FreezeId = frozen.request.id
  def target: TargetId = frozen.request.successor
  def placement: Placement = frozen.header.placement
  def matches(manifest: SealedManifest): Unit = {
    manifest.check()
    demand(frozen.header == manifest.header && root == manifest.root, Refusal.WrongReservation)
  }
  def binding: Digest = Manifest.frameDigest("chronicle-transfer-reservation-v1", encodeHeader(frozen.header), root.bytes,
    Manifest.targetBytes(target.instance, target.database, target.backend.ordinal))
}
private[chronicle] final case class Cancelling(frozen: Frozen, transition: UUID)
private[chronicle] final case class Disabled(id: FreezeId, target: TargetId, transition: UUID)
private[chronicle] final case class RootReclaim(root: RootBinding, cancelling: Cancelling, disabled: Disabled, transition: UUID)
private[chronicle] final case class RootHandoff(root: RootBinding, retirement: Retirement, transition: UUID)
private[chronicle] final case class Retirement(reservation: Reservation, verified: Verified, transition: UUID)
private[chronicle] final case class Complete(verified: Verified, retirement: Retirement, head: NativeHead, handoff: Option[RootHandoff])

/** The filesystem lane supplies this alongside the database ports. Exclusive service admission and the persistent
  * root marker cover every file read and both decisions; none of these methods copies paths or changes placement. */
private[chronicle] trait StoreRootTransfer {
  def exclusively[A](request: FreezeRequest)(work: RootTransferView => IO[A]): IO[A]
}
private[chronicle] trait RootTransferView {
  def root: RootBinding
  def requireUnchanged: IO[Unit]
  def reclaim(cancelling: Cancelling, disabled: Disabled): IO[RootReclaim]
  def handoff(retirement: Retirement): IO[RootHandoff]
}

private[chronicle] enum SourceStanding {
  case Active(archive: UUID)
  case Frozen(witness: chronicle.storage.transfer.Frozen)
  case Cancelling(witness: chronicle.storage.transfer.Cancelling)
  case Retired(witness: Retirement)
}

/** An exact native commit witness, not a reconstruction from a journal entry. Native adapters use a restart-stable
  * token (including any commit hash/majority witness that makes their head unique); witnesses are private state. */
private[chronicle] final case class NativeHead(target: TargetId, generation: Long, token: Bytes) {
  override def toString: String = s"NativeHead(${target.backend},<redacted>)"
  def identity: Digest = Manifest.frameDigest("chronicle-transfer-head-v1",
    Manifest.targetBytes(target.instance, target.database, target.backend.ordinal), Manifest.longBytes(generation), token)
}
private[chronicle] enum ExportWitness {
  case Source(frozen: Frozen)
  case Target(reservation: Reservation, head: NativeHead)
  def header: Header = this match {
    case Source(frozen) => frozen.header
    case Target(r, _) => r.frozen.header
  }
  def snapshot: Digest = this match {
    case Source(frozen) => Manifest.frameDigest("chronicle-transfer-source-view-v1", encodeHeader(frozen.header),
      Manifest.targetBytes(frozen.request.successor.instance, frozen.request.successor.database, frozen.request.successor.backend.ordinal))
    case Target(r, head) => Manifest.frameDigest("chronicle-transfer-target-view-v1", r.binding.bytes, head.identity.bytes)
  }
}

private[chronicle] trait ExportView {
  def witness: ExportWitness
  /** Preflight the frozen/fixed view *before keyset paging*. Inventory source relations, dynamic widths and both
    * account and retrieval projections. Reject unexpected data, live claims/uploads, nonrepresentable staging,
    * duplicate keys, overlapping intervals (including staged; visible version lifetimes intersect independently of
    * stagedBy), tied piece ordinals, non-dense logical versions, broken links/hashes, and missing/extra data.
    *
    * Check typed closure plus same-session/owner/version bindings, vector width/reference resolution, actual
    * admission, stable receipt facts, whole-value length and hashes and every referenced byte. Revision-file origins
    * must belong to that revision and session, even when the foreign file has identical bytes. Check flat publications
    * against their own resolved pieces and links. Hash blocked semantic fields over canonical JSON bytes. Legacy stages get
    * only their linked logical payload. Retired identity-only rows are not grounds for resurrecting dead payload.
    * File checks cover origin and each prefix; filesystem checks independently read each extent under same root
    * and hash its slice, not paths or an object/extent digest echoed by metadata. Do the checks with bounded
    * reads/sweeps, not by opening a transaction or allocating state for the whole archive. */
  def validateClosure: IO[Unit]
  /** Recheck this witness in each short page transaction. Only `None` ends a kind. Refuse another kind/snapshot
    * (and, for accounts, another issuer). Keys of ordered kinds are strict and in canonical component order; use
    * bounded server-side windows even inside old snapshots. Account pages may be empty yet have a continuation.
    * Both byte and row bounds hold; accounts must also be bounded by native row/write costs, not fingerprint bytes. */
  def page(kind: Kind, after: Option[Cursor]): IO[Page]
  /** Offline exact windows, not a forged browser session. Bound length by BlockBytes and check the same witness.
    * Refuse missing/short bytes; read independently of export metadata on either placement. */
  def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes]
  def requireUnchanged: IO[Unit]
}
private[chronicle] trait StoreExport {
  /** A frozen source or fixed native head; must not hold an hours-long snapshot. Native target reads actual
    * product data through the relevant ports (including held and disabled history). No journal or input echo. */
  def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A]
}

private[chronicle] object ExportView {
  /** Complete independent scan. Partial range states are never serialized. A runner that persists completed ranges
    * can use KindAccumulator.completed and restart an ordered kind with the corresponding keyset cursor; skipped
    * checkpoints must bind this exact witness. An account kind ends only after its opaque stream is exhausted. */
  def scan(view: ExportView, bounds: Bounds): IO[SealedManifest] = IO.defer(scanAt(view, bounds, view.witness))

  private[transfer] def scanAt(view: ExportView, bounds: Bounds, at: ExportWitness): IO[SealedManifest] = for {
    _ <- IO(demand(view.witness == at, Refusal.TargetChanged))
    _ <- view.requireUnchanged
    _ <- view.validateClosure
    kinds <- Kind.values.toVector.traverse { kind =>
      IO.defer {
        val acc = new KindAccumulator(kind)
        def loop(after: Option[Cursor]): IO[KindSummary] = for {
          page <- view.page(kind, after)
          _ <- IO { demand(view.witness == at, Refusal.TargetChanged); page.check(kind, after, at.snapshot, bounds); page.records.foreach(acc.add) }
          result <- page.next.fold(IO(acc.finish()))(c => loop(Some(c)))
        } yield result
        loop(None)
      }
    }
    _ <- view.requireUnchanged
    sealedManifest <- IO { demand(view.witness == at, Refusal.TargetChanged); seal(at.header, kinds) }
  } yield sealedManifest
}

private[chronicle] final case class NegativeDecision(cancelling: Cancelling, disabled: Disabled)
private[chronicle] final case class ClosedCancellation(negative: NegativeDecision, reclaim: Option[RootReclaim])
private[chronicle] final case class SourceTerminalEvidence(standing: SourceStanding,
  cancellation: Option[ClosedCancellation], handoff: Option[RootHandoff])

private[chronicle] enum TransferTerminal {
  case Completed(receipt: Complete)
  case Cancelled(receipt: ClosedCancellation)
  def frozen: Frozen = this match {
    case Completed(c) => c.retirement.reservation.frozen
    case Cancelled(c) => c.negative.cancelling.frozen
  }
  final override def toString: String = this match {
    case Completed(_) => "Completed"
    case Cancelled(_) => "Cancelled"
  }
}

private[chronicle] trait StoreRetirement extends StoreExport {
  /** Observe the control row and any keyed archived cancellation under the same decision exclusion. */
  def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence]
  /** Remove only private preparation scratch for an independently recovered terminal decision. */
  def finishPreparation(decision: TransferTerminal): IO[Unit]
  def standing: IO[SourceStanding]
  /** Exactly the same request is retryable. Fence under the supported PG layout; never leave a writable freeze. */
  def freeze(request: FreezeRequest): IO[Frozen]
  /** Serialized with retire; only before retirement, and retryable. */
  def beginCancel(id: FreezeId): IO[Cancelling]
  /** Matching durable negative reservation (including on Empty) and, for files, exclusive root reclaim. */
  def thaw(cancelling: Cancelling, disabled: Disabled, root: Option[RootReclaim]): IO[SourceStanding]
  /** CAS matching Frozen to Retired; mismatch is not a request to retire another source or successor. Exact retry
    * returns the stored retirement. No reverse importer and no cancellation after this decision. */
  def retire(reservation: Reservation, verified: Verified): IO[Retirement]
}

/** Emptiness is about the entire runtime database, not Chronicle's known scopes/layouts. Inspection includes shared
  * collections/namespaces and stale/unknown CH stage tables. An exact native schema-only allowlist is configured by the
  * adapter; enumerate *all* objects, including the required pristine runtime head and unrecognized, even empty objects.
  * The correctly bound FS root is outside this inventory and may be nonempty. */
private[chronicle] enum RuntimeObject {
  case RequiredHead(name: String, rows: Long)
  case AllowedSchema(name: String, rows: Long)
  case Foreign(name: String, rows: Long)
  final override def toString: String = "RuntimeObject(<redacted>)"
}
private[chronicle] final case class RuntimeInventory(head: NativeHead, pristineHead: NativeHead, objects: Vector[RuntimeObject]) {
  def requireEmpty(): Unit = {
    val names = objects.map {
      case RuntimeObject.RequiredHead(n, _) => n
      case RuntimeObject.AllowedSchema(n, _) => n
      case RuntimeObject.Foreign(n, _) => n
    }
    // Mongo has one durable genesis document; ClickHouse head zero has no committed control row.
    val headRows = if (head.target.backend == Backend.MongoDB) 1L else 0L
    demand(head == pristineHead && names.distinct.size == names.size && objects.count {
      case RuntimeObject.RequiredHead(_, rows) if rows == headRows => true
      case _ => false
    } == 1 && objects.forall {
      case RuntimeObject.RequiredHead(_, rows) if rows == headRows => true
      case RuntimeObject.AllowedSchema(_, 0) => true
      case _ => false
    }, Refusal.TargetOccupied)
  }
}
private[chronicle] final case class Admission(reservation: Reservation, inventory: RuntimeInventory)
private[chronicle] enum TargetStanding {
  case Empty(inventory: RuntimeInventory)
  case Occupied
  case Reserved(reservation: Reservation, progress: Progress)
  case Disabled(witness: chronicle.storage.transfer.Disabled)
  case Verified(witness: chronicle.storage.transfer.Verified)
  case Complete(witness: chronicle.storage.transfer.Complete)
}

/** Absolute wait/hold times are never rounded in these records. A target with a coarser clock must refuse any loss
  * at preflight, in particular order/eligibility collisions. Native implementations may run this check in their
  * bounded preflight pass (PostgreSQL timestamptz is microsecond precise). */
private[chronicle] enum QueuePrecision(val tickNanos: Int) {
  case Milliseconds extends QueuePrecision(1000000)
  case Microseconds extends QueuePrecision(1000)
  def check(job: Record.Job): Unit = demand(
    (job.waitingSince ++ job.holdUntil).forall(_.getNano % tickNanos == 0), Refusal.QueuePrecision, Some(Kind.Job))
}

private[chronicle] final case class Sequence(value: Long) {
  demand(value >= 0, Refusal.JournalGap)
  def next: Sequence = Sequence(Math.incrementExact(value))
}
private[chronicle] enum Phase {
  case Copy(kind: Kind, after: Option[Cursor])
  /** Begins with bounded validation of the staged closure. Retain its own durable continuation in the importer-
    * owned position; only then advance to link work. Positions are logical, never native stage names. */
  case Link(after: Option[Bytes])
  case Fill(after: Option[Bytes])
  case Ready
  final override def toString: String = this match {
    case Copy(k, _) => s"Copy($k,<redacted>)"
    case Link(_) => "Link(<redacted>)"
    case Fill(_) => "Fill(<redacted>)"
    case Ready => "Ready"
  }
}
private[chronicle] final case class Progress(sequence: Sequence, phase: Phase)
private[chronicle] object Progress {
  val Initial: Progress = Progress(Sequence(0), Phase.Copy(Kind.values.head, None))
  def copied(progress: Progress, next: Option[Cursor]): Progress = progress.phase match {
    case Phase.Copy(kind, _) =>
      val phase = next match {
        case Some(cursor) => Phase.Copy(kind, Some(cursor))
        case None => Kind.values.lift(kind.ordinal + 1).fold[Phase](Phase.Link(None))(k => Phase.Copy(k, None))
      }
      Progress(progress.sequence.next, phase)
    case _ => throw TransferFailure(Refusal.NotImporting)
  }
  def maintained(progress: Progress, next: Option[Bytes]): Progress = {
    val phase = progress.phase match {
      case Phase.Link(after) if next.isEmpty || next != after => next.fold[Phase](Phase.Fill(None))(c => Phase.Link(Some(c)))
      case Phase.Fill(after) if next.isEmpty || next != after => next.fold[Phase](Phase.Ready)(c => Phase.Fill(Some(c)))
      case _ => throw TransferFailure(Refusal.NotImporting)
    }
    Progress(progress.sequence.next, phase)
  }
}

/** The importer recomputes the digest from the supplied records, not from a stage or the claimed digest. This is a
  * unit identity, NOT the manifest checksum; changing copy page boundaries changes units, not content identity. The
  * committed sequence names that exact unit even after process restart or staging retries. */
private[chronicle] final case class ImportUnit(reservation: Reservation, expected: Progress, page: Page, digest: Digest) {
  def next: Progress = Progress.copied(expected, page.next)
  def check(bounds: Bounds): Unit = {
    TheJournal.checkCopy(reservation, expected, page, bounds)
    demand(TheJournal.copyDigest(reservation, expected, page) == digest, Refusal.JournalDivergence)
  }
}
private[chronicle] object ImportUnit {
  def prepare(reservation: Reservation, expected: Progress, page: Page, bounds: Bounds): ImportUnit = {
    TheJournal.checkCopy(reservation, expected, page, bounds)
    ImportUnit(reservation, expected, page, TheJournal.copyDigest(reservation, expected, page))
  }
}
private[chronicle] object TheJournal {
  private def cursor(v: Option[Cursor]): Bytes = v.fold(Vector.empty)(c => utf8(encodeCursor(c)))
  private def position(v: Option[Bytes]): Digest = v.fold(frameDigest("chronicle-transfer-start-v1"))(p => frameDigest("chronicle-transfer-position-v1", p))
  private[transfer] def checkCopy(reservation: Reservation, expected: Progress, page: Page, bounds: Bounds): Unit = expected.phase match {
    case Phase.Copy(kind, after) => page.check(kind, after, ExportWitness.Source(reservation.frozen).snapshot, bounds)
    case _ => throw TransferFailure(Refusal.NotImporting)
  }
  def copyDigest(reservation: Reservation, expected: Progress, page: Page): Digest = expected.phase match {
    case Phase.Copy(kind, after) => recordFieldsDigest("chronicle-transfer-copy-unit-v1",
      Vector(reservation.binding.bytes, longBytes(expected.sequence.value), longBytes(kind.id), cursor(after), cursor(page.next)), page.records)
    case _ => throw TransferFailure(Refusal.NotImporting)
  }
  /** `work` hashes the actual logical link/fill plan and its content, not attempt-specific native stage IDs. */
  def maintenanceDigest(reservation: Reservation, expected: Progress, next: Option[Bytes], work: Digest): Digest = {
    val (tag, start) = expected.phase match {
      case Phase.Link(after) => 0L -> after
      case Phase.Fill(after) => 1L -> after
      case _ => throw TransferFailure(Refusal.NotImporting)
    }
    frameDigest("chronicle-transfer-maintenance-unit-v1", reservation.binding.bytes, longBytes(expected.sequence.value),
      longBytes(tag), position(start).bytes, position(next).bytes, work.bytes)
  }
}

/** Actual native costs, including derived work and the commit marker. Logical/canonical bytes alone are not costs. */
private[chronicle] enum NativeCost {
  case Mongo(documents: Long, indexEntries: Long, bsonBytes: Long)
  case ClickHouse(rowVersions: Long, chargedBytes: Long, stagedRows: Long, statementCharacters: Long)
}
private[chronicle] final case class StageContent(length: Long, digest: Digest)
/** CH evidence is created only after acknowledged staging. An unknown staging reply cannot create this receipt: use
  * a fresh ID rather than reopen the stage. An accepted receipt must be named by a collector-recognized native control
  * reference, committed with the cursor, never only in the journal. Native addresses do not enter a logical digest. */
private[chronicle] final case class NamedStage(content: StageContent, stage: Bytes, collectorReference: Bytes) {
  override def toString: String = "NamedStage(<redacted>)"
}
private[chronicle] enum CommitEvidence {
  /** Data, derived indexes, progress and marker in the same majority-journaled transaction. Charge `_id`, empty-word
    * multikey entries, tag deltas and marker, not an estimate from the record count. */
  case Mongo(head: NativeHead, cost: NativeCost.Mongo)
  /** Names with collector authority and progress committed in one control unit; native staged inserts are separate. */
  case ClickHouse(head: NativeHead, cost: NativeCost.ClickHouse, stages: Vector[NamedStage])
}
private[chronicle] final case class JournalEntry(reservation: Reservation, expected: Progress, next: Progress,
  digest: Digest, evidence: CommitEvidence)

/** Proof from an independent ALL-kind scan at H, using the same Header. Actual postings are read from native word
  * arrays/counts or words fields (and the shared retrieval projection), never regenerated from target chunks. A
  * sample search may smoke-test serving, but neither a sampled answer nor exact-score/tie parity is this proof. */
private[chronicle] final class ReadbackWitness private (val reservation: Reservation, val readHead: NativeHead)
private[chronicle] object ReadbackWitness {
  /** The same view supplies the observation and the head. No constructor accepts a detached manifest and head. */
  def scan(expected: SealedManifest, view: ExportView, bounds: Bounds): IO[ReadbackWitness] = IO.defer {
    view.witness match {
      case at: ExportWitness.Target =>
        at.reservation.matches(expected)
        demand(at.head.target == at.reservation.target, Refusal.TargetChanged)
        ExportView.scanAt(view, bounds, at).map { observed =>
          expected.requireSame(observed)
          new ReadbackWitness(at.reservation, at.head)
        }
      case _ => IO.raiseError(TransferFailure(Refusal.WrongReservation))
    }
  }
}
private[chronicle] final case class Verified(reservation: Reservation, readHead: NativeHead, verifiedHead: NativeHead)

private[chronicle] trait StoreImport extends StoreExport {
  /** Request a freeze-specific standing to see its durable negative reservation even when no data was reserved. */
  def standing(freeze: Option[FreezeId] = None): IO[TargetStanding]
  /** Compare exact deployment/key/layout/placement; verify size and queue precision using the source view and
    * native capabilities. No mutation. Runtime inventory here is provisional until reserve's exclusion. */
  def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission]
  /** Recheck exhaustive inventory and head and install the marker under one exclusion against bootstrap and all
    * writers, consulting negative reservations even if the inventory is pristine. Exact reserve is retryable. */
  def reserve(admission: Admission): IO[TargetStanding]
  def journal(reservation: Reservation): IO[Progress]
  def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]]
  /** Check matching standing and reservation, recompute digest, CAS expected sequence/phase/kind/cursor. Unit data
    * and progress join atomically. Exact replay returns original entry, including after a lost reply. A gap or a
    * divergent replay must leave no changes. Native bounds can split earlier, or refuse a singleton by kind/limit. */
  def commit(unit: ImportUnit): IO[JournalEntry]
  /** One bounded validation, link or fill unit at the supplied position. Bound reads and selection as well as
    * writes; journal validation progress and charge its work. No product rows are linked before the staged closure
    * passes. Under the matching root's exclusive authority, hash extents without persisting any filesystem payload:
    * checkpoint a non-final SHA-256 digest only at its 64-byte compression-block boundaries. If the bound cannot fit
    * the next boundary or the final tail, refuse `Limit` without advancing. Regenerate projections without embedding,
    * forged consent or new omissions. Replay yields the stored entry. */
  def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry]
  /** Permanently record a negative reservation even on Empty or matching Verified. The caller must first win
    * beginCancel; only retirement closes cancellation. Verify/complete cannot serve a disabled reservation. */
  def disable(cancelling: Cancelling): IO[Disabled]
  /** Read the committed negative and the cancellation that actually won. Never create or replay a disable. */
  def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]]
  /** CAS Ready at H to Verified; store both H and the head *this transition produces*. No import/fill after Verified.
    * A lost reply is recovered from the matching standing; an exact retry is read-only. */
  def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified]
  /** CAS at the post-Verified head, with matching retirement and any exclusive FS handoff. No work before PG retires.
    * A matching Complete retry ignores later serving writes; it does not rescan or overwrite anything. */
  def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete]
}

package chronicle.storage.clickhouse

import chronicle.{Check, Claim, DomainError, HeldRestoreJournal, PiecesSwitch, ProblemRows, PublicationPieces, StorageFailure, StorageFailureClass, Wire}
import chronicle.api.JobState
import chronicle.PiecesPreparationJournal.{Attempt, Key}
import java.util.UUID
import ponygirls.clickhouse.ClickHouseFailure

/** The dark completion entry of a prepared pieces index: a terminal preparation consumed inside the publication
  * switch's own unit, on ClickHouse. Nothing selects it; the ordinary `publishProblems` does not reach it.
  *
  * The entry is the ordinary publication ([[PublicationPorts.publishWith]]) whose accepted Complete, before it writes
  * anything of the legacy switch, hands the unit's own view to `PiecesSwitch.install` through a scoped borrow of the
  * journal and the pieces index ([[ClickHouseSearchUnits.writeJoinedOn]]). The index change (install, or the withdrawal
  * of a genuine omission), its receipt, the generation's pointer, the job Complete and the staged generation's removal
  * are one block: all of them or none. A Refused, Superseded or Abandoned switch, and a refused cohort preparation,
  * never reach the borrow.
  *
  * What the install is given it derives from the tuple the switch just read, never from the attempt: the source's
  * published generation as the pointer, the staged generation's piece count, and as the staged basis the hash of
  * the staged generation's row, taken after the job and the run are bound by the row's key. A rewrite of that row (a
  * part recorded again, discarded embedding parts) therefore makes an attempt prepared before it stale
  * (`ConflictWithWriter`).
  *
  * An outcome that is not known (`OutcomeUnknown`, `Unavailable`) is resolved by one fresh read of the journal, the
  * job, the source's pointer and the index in a single snapshot ([[observe]]), never by a second write
  * (`PiecesSwitch.run`). The exact committed tuple is success. An unchanged Running tuple is a retryable conflict
  * only when the runtime proved the control unit absent. After `OutcomeUnknown`, the caller's deadline does not
  * fence a pending block; an unchanged snapshot leaves the original failure standing. */
private[clickhouse] final class ClickHousePiecesSwitch private (storage: ClickHouseStorage, units: ClickHouseSearchUnits, around: (() => Unit) => Unit) {
  import ChronicleKinds.*

  /** The completion makes its install call as it is: the production entrance. */
  def this(storage: ClickHouseStorage, units: ClickHouseSearchUnits) = this(storage, units, ClickHousePiecesSwitch.plain)

  def complete(claim: Claim, rows: ProblemRows, prepared: Attempt): Boolean =
    completeOn(claim, Some(prepared))(storage.publishWith(claim, rows, _))

  /** Prepare only after legacy staging and use the same completion on the switch-only continuation. */
  def publish(claim: Claim, rows: ProblemRows)(prepare: StoredStaging => Option[Attempt]): Boolean =
    storage.publishContinuing(claim, rows) { (staged, finish) => completeOn(claim, staged.flatMap(prepare))(finish) }

  private def completeOn(claim: Claim, prepared: Option[Attempt])(finish: Publication.Completion => Boolean): Boolean = {
    // What the completion itself threw. The engine calls the unit's work once, before any block of the unit exists, and
    // commits nothing of a unit whose work threw (ClickHouseFailure.scala:9; Units.scala, run). Only this same instance
    // proves that: an error raised after the callback returned (the handle's `left`, a lost answer) does not.
    val escaped = new java.util.concurrent.atomic.AtomicReference[Throwable]
    PiecesSwitch.run { switching =>
      finish(Publication.Completion((view, landing) => try units.writeJoinedOn(view) { (archive, pieces) =>
        val staging = landing.staging
        Check(staging.job == claim.jobId && staging.run == claim.runId && landing.described.id == staging.generation && landing.described.source == claim.sessionId,
          "internal", "the staged generation is not the claim's")
        val counts = staging.counts.getOrElse(throw DomainError("internal", "staged generation without its counts"))
        Check(landing.described.pieces == counts.pieces && landing.parent.forall(parent => landing.pointer.contains(parent.generation)),
          "internal", "the switch's generation does not agree with its staged counts and parent")
        around(() => switching.install(claim, Key(claim.sessionId, staging.generation), ClickHousePiecesSwitch.basis(landing.pointer, staging), counts.pieces, prepared,
          ClickHousePiecesJournal.write(archive), pieces, ClickHouseHeldOmissionReconcile.reader(archive, storage, claim.sessionId))(landing.live()))
      } catch { case error: Throwable => escaped.set(error); throw error }, prepared = prepared.nonEmpty))
    }((key, number, restored, failure) => observe(claim)(key, number, restored, failure, failure eq escaped.get()))
  }

  /** The fresh readback: the attempt `number` of `key`, the job when it is bound to the claim's coordinates, the
    * source's pointer, the index's life and head, in one snapshot. */
  private def observe(claim: Claim)(key: Key, number: Int, restored: Option[HeldRestoreJournal.Row], failure: Throwable, workThrew: Boolean): PiecesSwitch.Observed = units.readSnapshot { (view, _, pieces, _) =>
    val found = Reads.all(view, Vector(Job.name -> Job.key(claim.jobId), Src.name -> Src.key(claim.sessionId)))
    val source = found.rows(1).map(SrcRow.value).filterNot(_.tombstone).getOrElse(throw DomainError("internal", "publication switch source disappeared"))
    val pointer = source.published.map(_.generation)
    val journal = ClickHousePiecesJournal.read(view)
    val attempt = if (restored.nonEmpty) journal.latest(key).filter(_.number == number) else journal.history(key).find(_.number == number)
    val stagedKey = SGen.name -> SGenRow.key(claim.jobId, claim.runId)
    lazy val stillValid = attempt.exists { a =>
      val plan = new ClickHousePublicationPieces(view, storage.indexingPolicy, storage.knownProfiles).plan(PublicationPieces.candidate(claim))
      plan.publication.generation == key.candidate && plan.count == a.binding.count && plan.basis == a.binding.basis
    }
    val job = found.rows(0).map(row => JobRows.value(Job, row.body)).filter(ClickHousePiecesSwitch.bound(claim, _)).map(_.state)
      .filter(state => restored.isEmpty || (state match {
        case JobState.Running => stillValid
        case JobState.Complete => view.get(stagedKey._1, stagedKey._2).isEmpty
        case _ => false
      }))
    val tuple = PiecesSwitch.Observation(attempt, job, pointer, PiecesSwitch.point(pieces, key.session.toString))
    restored.foreach(row => ClickHouseHeldOmissionReconcile.reader(view, storage, key.session).confirm(row, tuple, pieces)(stillValid))
    // The native failure proves absence, and so does the error that left the unit's own work; the Chronicle class alone,
    // also used by other layers, does not.
    val evidence = failure match {
      case StorageFailure(StorageFailureClass.Unavailable, _, ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, _)) =>
        PiecesSwitch.RollbackEvidence.ExcludesPendingWriter
      case _ if workThrew => PiecesSwitch.RollbackEvidence.ExcludesPendingWriter
      case _ => PiecesSwitch.RollbackEvidence.SnapshotOnly
    }
    PiecesSwitch.Observed(tuple, evidence)
  }
}

private[clickhouse] object ClickHousePiecesSwitch {
  private val plain: (() => Unit) => Unit = install => install()

  /** The entrance of a case that stands around the completion's install call, inside the scope of the index views: `seam` is
    * given the call and answers by making it, or by swallowing what it throws. Production never makes it. */
  def around(storage: ClickHouseStorage, units: ClickHouseSearchUnits)(seam: (() => Unit) => Unit): ClickHousePiecesSwitch =
    new ClickHousePiecesSwitch(storage, units, seam)

  /** The candidate tuple an attempt is bound to: the source's prior generation and the hash of the staged generation's row. */
  def basis(pointer: Option[UUID], staging: StoredStaging): PublicationPieces.Basis = PublicationPieces.Basis(pointer, Some(Wire.hash(SGenRow.row(staging).body)))

  /** The job under the claim's own coordinates, whatever its state. */
  def bound(claim: Claim, job: StoredJob): Boolean = job.id == claim.jobId && job.source == claim.sessionId && job.revision == claim.revision &&
    job.profile == claim.profile && job.fence == claim.fence && job.run == claim.runId && job.indexingEpoch == claim.indexingEpoch
}

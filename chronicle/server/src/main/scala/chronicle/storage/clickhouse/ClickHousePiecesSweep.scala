package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{PiecesSweep, ProblemRows, StagedPhase, Wire}
import chronicle.PiecesPreparationJournal.{Attempt, Origin}
import chronicle.api.JobState
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.ReadView

/** One retained walk in the process owning the dark store. The frontier is a hint, not a durable cursor:
  * restart from the beginning and reach later live/ended keys only if the process survives enough passes. */
private[clickhouse] final class ClickHousePiecesSweep(storage: ClickHouseStorage, units: ClickHouseSearchUnits) {
  import ClickHousePiecesSweep.*
  import ClickHousePiecesSweepJournal.Pointer

  private val running = new AtomicBoolean
  private var frontier = Option.empty[Pointer]

  def run: IO[Unit] = IO.blocking(pass())

  def pass(): Unit = if (running.compareAndSet(false, true)) {
    val initial = frontier
    var remaining = PiecesSweep.attemptsPerPass
    def scan(after: Option[Pointer], through: Option[Pointer]): Unit = if (remaining > 0) {
      val page = storage.reading(ClickHousePiecesSweepJournal.seek(_, after, through, remaining))
      page.foreach { p =>
        // A refusal is visible to the caller. Advance even on refusal; on the next lap the still-open row
        // is discovered again. A failed seek has no position and leaves the frontier unchanged.
        frontier = Some(p)
        remaining -= 1
        examine(p)
      }
    }
    try {
      scan(initial, None)
      if (initial.nonEmpty) scan(None, initial)
    } finally running.set(false)
  }

  // An unknown outcome escapes as unknown. Do not retry on the strength of an unchanged snapshot:
  // the old block may still land. Later passes discover work anew under the writer's guards.
  private def examine(selected: Pointer): Unit = try {
    storage.unit(SettleUnit) { raw =>
      units.writeJoinedOn(raw) { (view, pieces) => view.required {
        val journal = new ClickHousePiecesSweepJournal.Writing(view)
        journal.open(selected).foreach { a =>
          PiecesSweep.examine(a, journal.latest(a.key), pieces, continues(view, a), a.stage.exists(journal.isReplacement(a, _))) {
            (last, anchor) => journal.settle(a, last, anchor)
          }
        }
      } }
    }
  } catch {
    case refused: PiecesSweep.PortRefused => throw Failures.ofStore(refused.error)
  }
}

private[clickhouse] object ClickHousePiecesSweep {
  import ChronicleKinds.{Gen, Job, LVer, SGen, Src}
  import ClickHousePublicationPiecesRows.{Revision, Work, revision}

  val SettleUnit = "sweepPiecesAttempt"

  /** Source, job, staging, generation, parent and lineage version are all exact native keys; revision reads
    * use the full revision key prefix and project only the immutable binding and parent-cut coordinates.
    * Compare terminal legacy evidence just as candidateState does, without a lease or Manifest-head test. */
  private def continues(view: ReadView, a: Attempt): Boolean = {
    val b = a.binding
    val k = a.key
    view.get(Src.name, Src.key(k.session)).map(SrcRow.value).exists { source =>
      source.id == k.session && source.owner == b.owner && !source.tombstone && (b.origin match {
        case Origin.PublishedFill => source.published.exists(_.generation == k.candidate)
        case origin: Origin.Claimed =>
          source.head >= b.revision && source.published.map(_.generation) == b.pointer && !source.published.exists(_.revision > b.revision) &&
            heldClaim(view, a, source, origin)
      })
    }
  }

  private def heldClaim(view: ReadView, a: Attempt, source: StoredSource, origin: Origin.Claimed): Boolean = {
    val b = a.binding
    val k = a.key
    val Origin.Claimed(job, run, fence, hash) = origin
    val work = new Work
    val bound = for {
      j <- view.get(Job.name, Job.key(job)).map(r => JobRows.value(Job, r.body))
      if j.id == job && j.source == k.session && j.owner == b.owner && j.revision == b.revision && j.profile == b.profile &&
        j.indexingEpoch == b.indexingEpoch && j.targetEpoch == b.targetEpoch && j.state == JobState.Running && j.run == run && j.fence == fence
      s <- view.get(SGen.name, SGenRow.key(job, run)).map(SGenRow.value)
      if s.job == job && s.run == run && s.source == k.session && s.generation == k.candidate && s.described && s.phase == StagedPhase.Pieces &&
        !s.invalid && !s.abandoned && s.counts.exists(_.steps <= s.step) && Wire.hash(SGenRow.row(s).body) == hash
      g <- generation(view, k.session, k.candidate)
      if g.current && !g.published && g.version.isEmpty && !g.retired && g.retiredBy.isEmpty && g.publishedBy.isEmpty &&
        g.publishingRun.contains(run) && g.publishingJob.contains(job) && g.revision == b.revision && g.profile == b.profile &&
        g.lineage == s.lineage && g.parent == s.parent && g.pieces == b.count && g.pieces >= 0 &&
        s.counts.exists(c => c.pieces == g.pieces && c.passages == g.passages)
      r <- revision(view, work, k.session, b.revision)
      if r.binding == b.revisionBinding
    } yield parent(view, work, source, s, b.profile, r)
    bound.contains(true)
  }

  private def generation(view: ReadView, source: UUID, id: UUID): Option[StoredGeneration] =
    view.get(Gen.name, GenRow.key(source, id)).map(GenRow.value).filter(g => g.source == source && g.id == id)

  private def parent(view: ReadView, work: Work, source: StoredSource, staged: StoredStaging, profile: String, next: Revision): Boolean =
    staged.parent match {
      case None => staged.lineage == staged.generation
      case Some(id) => generation(view, source.id, id).exists { p =>
        p.published && p.current && p.revision <= source.head && p.lineage == staged.lineage && p.profile == profile && p.pieces >= 0 &&
          p.version.exists { v =>
            v >= 0 && source.published.contains(p.pointer) && !CohortRetirement.retired(view, p) &&
              p.cut.exists(ProblemRows.Cut.decode(_, source.id, staged.run).horizon == staged.horizon) &&
              revision(view, work, source.id, p.revision).exists(r => r.epoch == next.epoch && r.messages <= next.messages) &&
              view.get(LVer.name, LVer.key(p.lineage, v)).map(LVerRow.value)
                .contains(StoredVersion(p.lineage, v, p.id, p.publishingRun, p.publishingJob))
          }
      }
    }
}

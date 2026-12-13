package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import ponygirls.clickhouse.ReadView

trait ClickHouseCheckpointHooks { self: ClickHouseStore =>
  private def rowsOf(view: ReadView, kind: Kind, job: UUID): Vector[ponygirls.clickhouse.Row] = Users.rest(view, kind, view.range(kind.page(job)(None, Users.PageRows)))
  private def ledgerOf(view: ReadView, job: UUID): Vector[StoredAttempt] = rowsOf(view, AttRow.kind, job).map(AttRow.value)
  private def windowsOf(view: ReadView, job: UUID): Vector[StoredWindow] = rowsOf(view, PartialRow.kind, job).map(PartialRow.value)
  private def checkpointsOf(view: ReadView, job: UUID): Vector[StoredCheckpoint] = rowsOf(view, CkptRow.kind, job).map(CkptRow.value)
  def ledger(job: UUID, window: Int): List[LedgerRecord] = storage.reading { view =>
    ledgerOf(view, job).filter(_.window == window).sortBy(row => (row.epoch, row.attempt)).map(row => LedgerRecord(row.reason, row.kept.nonEmpty, row.accepted)).toList
  }
  def partials(job: UUID): List[PartialRecord] = storage.reading { view =>
    windowsOf(view, job).sortBy(row => (row.run.toString, row.epoch, row.window)).flatMap(row => row.partial.map { kept =>
      PartialRecord(row.window, kept.covered, kept.continuations, kept.stops.toList, kept.chain, kept.attempt)
    }).toList
  }
  def chainMarkers(job: UUID): List[Option[UUID]] = storage.reading(view => windowsOf(view, job).sortBy(_.window).map(_.active).toList)
  /** The job as it is queued, then its ledger, its windows' rows and its accepted parts, each a line of the row's key
    * and body: the same as long as none of it changed. */
  def written(job: UUID): List[String] = storage.reading { view =>
    val row = stored(view, job)
    s"${row.state}|${row.attempts}|${row.fence}|${row.run}|${row.error}|${row.failureStage}|${row.consecutive}|${row.until}|${row.completed}|${row.total}" ::
      List(AttRow.kind, PartialRow.kind, CkptRow.kind, CkRefRow.kind).flatMap(kind => rowsOf(view, kind, job).map(found => s"${kind.name}|${found.key}|${found.body}|${found.columns.s2}").sorted)
  }
  private def liveJob(view: ReadView, id: UUID): Boolean = {
    import ChronicleKinds.{Job, Src}
    view.get(Job.name, Job.key(id)).map(row => JobRows.value(Job, row.body)).exists { job =>
      job.id == id && view.get(Src.name, Src.key(job.source)).map(SrcRow.value).exists(source => source.id == job.source && !source.tombstone && source.owner == job.owner)
    }
  }
  def acceptedParts(job: UUID, stage: IndexingStage): Int = storage.reading { view =>
    if (liveJob(view, job)) checkpointsOf(view, job).count(_.stage == stage) else 0
  }
  def references(job: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = storage.reading { view =>
    val run = stored(view, job).run
    rowsOf(view, CkRefRow.kind, job).map(CkRefRow.value).filter(_.run == run).map(row => (row.stage, row.window, row.part) -> (row.sourceJob, row.sourceWindow, row.sourcePart)).toMap
  }
  def evidence(job: UUID): WorkerEvidence = storage.reading { view =>
    val rows = ledgerOf(view, job)
    WorkerEvidence(stored(view, job).attempts, rows.size, rows.count(_.reason.nonEmpty))
  }
  def run(job: UUID): UUID = storage.reading(view => stored(view, job).run)
}

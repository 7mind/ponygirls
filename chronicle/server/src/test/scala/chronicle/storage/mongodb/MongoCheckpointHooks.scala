package chronicle.storage.mongodb

import chronicle.{IndexingStage, LedgerRecord, PartialRecord, Wire, WorkerEvidence}
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, Stored}

/** What the cases of the annotation ledger and of accepted work read of this store beside its ports
  * (`ContractStore`): a job's annotation ledger, its partial answers, its chain markers, its accepted work and the
  * references of its run, the lines of everything the store keeps of it, and what a worker's suite reads of its
  * claims and its ledger. Each is one unit that only reads, through the storage's own documents and their readers:
  * what the store keeps of a job is a range of keys in each of the four collections of the concern. The hooks of the
  * queue are [[MongoJobHooks]]', which extends this trait. */
trait MongoCheckpointHooks {
  protected def storage: MongoStorage
  private def kept(unit: ReadUnit, id: UUID): StoredJob = JobDocs.get(unit, id).getOrElse(throw new NoSuchElementException(s"no job $id"))
  private def attempts(unit: ReadUnit, job: UUID): Vector[StoredAttempt] = Attempts.collection.in(unit).all(Attempts.ofJob(job)).map(Attempts.attempt)
  private def windows(unit: ReadUnit, job: UUID): Vector[StoredWindow] = Windows.collection.in(unit).all(Windows.ofJob(job)).map(Windows.window)
  private def work(unit: ReadUnit, job: UUID): Vector[StoredWork] = Work.collection.in(unit).all(Work.ofJob(job)).map(Work.work)
  /** The authorizations of the window in the order they were given: by budget epoch and number, of every run. */
  def ledger(job: UUID, window: Int): List[LedgerRecord] = storage.reading { unit =>
    attempts(unit, job).filter(_.window == window).sortBy(stored => (stored.epoch, stored.attempt)).map(stored => LedgerRecord(stored.reason, stored.kept.nonEmpty, stored.accepted)).toList
  }
  def partials(job: UUID): List[PartialRecord] = storage.reading { unit =>
    windows(unit, job).sortBy(stored => (stored.run.toString, stored.epoch, stored.window)).flatMap(stored => stored.partial.map { partial =>
      PartialRecord(stored.window, partial.covered, partial.continuations, partial.stops.toList, partial.chain, partial.attempt)
    }).toList
  }
  def chainMarkers(job: UUID): List[Option[UUID]] = storage.reading(unit => windows(unit, job).sortBy(_.window).map(_.active).toList)
  /** The job as it is queued, then a line for each document that the store keeps of it in the ledger, the windows
    * and the accepted work, the document as it is stored, and for each chunk of a value its key and the hash of its
    * text: the same as long as none of it changed. */
  def written(job: UUID): List[String] = storage.reading { unit =>
    val stored = kept(unit, job)
    val documents = List(Attempts.collection -> Attempts.ofJob(job), Windows.collection -> Windows.ofJob(job), Work.collection -> Work.ofJob(job))
      .flatMap((collection, query) => collection.in(unit).all(query).map(document => s"${collection.name}|${document.toJson}"))
    val chunks = Values.collection.in(unit).all(ponygirls.mongodb.Query(Values.ofJob(job)).sorted(StoredKeys.ascending)).map { document =>
      val chunk = Stored(Values.collection.name, document)
      s"${Values.collection.name}|${chunk.id}|${Wire.hash(chunk.text("text"))}"
    }
    s"${stored.state}|${stored.attempts}|${stored.fence}|${stored.run}|${stored.error}|${stored.failureStage}|${stored.consecutive}|${stored.until}|${stored.completed}|${stored.total}" ::
      documents ::: chunks.toList
  }
  /** The job's own checkpoints of the stage, of every run. */
  def acceptedParts(job: UUID, stage: IndexingStage): Int = storage.reading { unit =>
    if (JobDocs.get(unit, job).isEmpty) 0 else work(unit, job).count {
      case own: StoredCheckpoint => own.at.stage == stage
      case _: StoredReference => false
    }
  }
  /** The references of the job's current run: at its own coordinates the job, the window and the part of the
    * checkpoint that each names. */
  def run(job: UUID): UUID = storage.reading(unit => kept(unit, job).run)
  def references(job: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = storage.reading(unit => references(unit, job, kept(unit, job).run))
  def references(job: UUID, run: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = storage.reading(references(_, job, run))
  private def references(unit: ReadUnit, job: UUID, run: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = {
    work(unit, job).collect { case reference: StoredReference if reference.at.run == run =>
      (reference.at.stage, reference.at.window, reference.at.part) -> (reference.named.job, reference.named.window, reference.named.part)
    }.toMap
  }
  def evidence(job: UUID): WorkerEvidence = storage.reading { unit =>
    val ledger = attempts(unit, job)
    WorkerEvidence(kept(unit, job).attempts, ledger.size, ledger.count(_.reason.nonEmpty))
  }
}

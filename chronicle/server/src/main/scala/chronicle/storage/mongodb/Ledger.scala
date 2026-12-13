package chronicle.storage.mongodb

import chronicle.{AnnotationAttempts, AnnotationLedgerRow, AnnotationPartial, AnnotationPartials, AnnotationReservation, Check, CheckpointKey, Claim, DomainError, PartialLoad, StoredPartial}
import com.mongodb.client.model.Filters
import java.util.UUID
import org.bson.{BsonDocument, BsonInt32}
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}

/** One authorization of a window's annotation call: the input it was reserved for, the fence of the claim that
  * reserved it, and what its answer left: a rejection's reason or the reason of a kept answer, the hash of the
  * window's kept parts after a kept answer with its chain, or the kept answers before its acceptance.
  *
  * @param epoch the budget epoch of the job's annotation ledger in which the authorization was reserved */
private[mongodb] final case class StoredAttempt(job: UUID, run: UUID, epoch: Long, window: Int, attempt: Int, input: String, fence: Long, reason: Option[String], kept: Option[String],
  chain: Option[UUID], accepted: Option[Int]) {
  def ledger: AnnotationLedgerRow = AnnotationLedgerRow(attempt, reason, kept, chain)
}

/** The annotation ledger (`ch_ledger`): a document an authorization, under
  * `<job>/<run>/<budget epoch>/<window>/<attempt>`:
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `attempt` | int | the authorization's number in its window's ledger, which the key holds too |
  * | `input` | text | the hash of the input it was reserved for |
  * | `fence` | long | the fence of the claim that reserved it |
  * | `reason` | text or null | the reason recorded with its answer: a rejection's, or that of a kept answer |
  * | `kept`, `chain` | text or null | after a kept answer the hash of the window's kept parts, and its chain |
  * | `accepted` | int or null | the kept answers before the acceptance that it recorded |
  *
  * The ledger of a window in a budget epoch of a run is the documents of one range of keys, in the order of the
  * authorizations, and a job's ledger is one range too. No index beside the key's. A document is below 1 KiB, and a
  * window has at most `AnnotationAttempts.reservationLimit` of them in a budget epoch. */
private[mongodb] object Attempts {
  val collection: Collection = Collection("ch_ledger", Vector.empty)
  private val Id = "_id"
  private val Attempt = "attempt"
  def key(job: UUID, run: UUID, epoch: Long, window: Int, attempt: Int): String = Keys.of(Keys.id(job), Keys.id(run), Keys.number(epoch), Keys.number(window), Keys.number(attempt))
  def document(stored: StoredAttempt): BsonDocument = Doc(Id -> Doc.text(key(stored.job, stored.run, stored.epoch, stored.window, stored.attempt)), Attempt -> Doc.int(stored.attempt),
    "input" -> Doc.text(stored.input), "fence" -> Doc.long(stored.fence), "reason" -> Doc.optional(stored.reason)(Doc.text), "kept" -> Doc.optional(stored.kept)(Doc.text),
    "chain" -> Doc.optional(stored.chain)(chain => Doc.text(chain.toString)), "accepted" -> Doc.optional(stored.accepted)(Doc.int))
  /** The authorization that a whole document of the collection holds. */
  def attempt(document: BsonDocument): StoredAttempt = {
    val stored = Stored(collection.name, document)
    val parts = StoredKeys.parts(collection, Id, stored.id, 5)
    val number = StoredKeys.int(collection, Id, parts(4))
    if (stored.int(Attempt) != number) StoredKeys.broken(collection, Attempt)
    StoredAttempt(StoredKeys.id(collection, Id, parts(0)), StoredKeys.id(collection, Id, parts(1)), StoredKeys.long(collection, Id, parts(2)), StoredKeys.int(collection, Id, parts(3)), number,
      stored.text("input"), stored.long("fence"), stored.textOption("reason"), stored.textOption("kept"), stored.textOption("chain").map(StoredKeys.id(collection, "chain", _)),
      stored.intOption("accepted"))
  }
  /** The ledger of one window in one budget epoch of a run, in the order of its authorizations: what the window may
    * hold, and one document more, so that a ledger beyond its limit is told and not cut. */
  def window(unit: ReadUnit, job: UUID, run: UUID, epoch: Long, window: Int): Vector[StoredAttempt] =
    collection.in(unit).all(Query(Keys.under(Keys.id(job), Keys.id(run), Keys.number(epoch), Keys.number(window))).sorted(StoredKeys.ascending).limited(AnnotationAttempts.reservationLimit + 1))
      .map(attempt)
  /** Every authorization of a job, of every run, budget epoch and window, in the order of the keys. */
  def ofJob(job: UUID): Query = Query(Keys.under(Keys.id(job))).sorted(StoredKeys.ascending)
  /** What writing `stored` holds, as a new document or in the place of the document of its key. */
  def putting(stored: StoredAttempt): JobWrites = JobWrites(1L, collection.entries.toLong, unit => collection.in(unit).put(document(stored)))
  def inserting(stored: StoredAttempt): JobWrites = JobWrites(1L, collection.entries.toLong, unit => collection.in(unit).insert(document(stored)))
}

/** The kept parts of a window's unfinished chain, as `continueAnnotation` stored them: what `loadPartial` returns of
  * them, and the number of the chunks of the kept parts themselves ([[Values]]). */
private[mongodb] final case class KeptPartial(profile: String, content: String, input: String, attempt: Int, windowFragments: Int, covered: Int, continuations: Int, stops: Vector[Int],
  chain: UUID, format: String, keptHash: String, chunks: Int)

private[mongodb] enum ChainMarker {
  case Absent, Cleared
  case Live(chain: UUID)

  def active: Option[UUID] = this match {
    case Live(chain) => Some(chain)
    case _ => None
  }
}

/** What the store keeps of a window: a partial, a marker, or both. An absent marker and a cleared marker both
  * forbid resumption, but discard must not leave a marker in a window that never had one. */
private[mongodb] final case class StoredWindow(job: UUID, run: UUID, epoch: Long, window: Int, partial: Option[KeptPartial], marker: ChainMarker) {
  def active: Option[UUID] = marker.active
  def key: String = Windows.key(job, run, epoch, window)
  /** Where the kept parts of the window's partial answer are. */
  def place: Values.Place = Values.ofWindow(job, run, epoch, window)
  /** The chunks of the kept parts of the window's partial answer; none without one. */
  def chunks: Int = partial.fold(0)(_.chunks)
}
private[mongodb] object StoredWindow {
  def apply(job: UUID, run: UUID, epoch: Long, window: Int, partial: Option[KeptPartial], active: Option[UUID]): StoredWindow =
    StoredWindow(job, run, epoch, window, partial, active.fold(ChainMarker.Cleared)(ChainMarker.Live.apply))
}

/** The windows with an unfinished chain (`ch_windows`): a document a window, under
  * `<job>/<run>/<budget epoch>/<window>`, with the window's partial answer and its chain marker:
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `window` | int | the window, which the key holds too: what an acceptance selects the documents of a job by |
  * | `active` | absent, text or null | the marker, when present: the chain whose partial answer may be resumed, or null once it was cleared |
  * | `partial` | document or null | the partial answer: `profile`, `content`, `input`, `chain`, `format`, `keptHash` text; `attempt`, `fragments`, `covered`, `continuations` int; `stops` array of int; `chunks` int, the chunks of its kept parts |
  *
  * The document is there from the window's first kept answer until the window is accepted or its job ends
  * superseded; a discard and a request for the whole window leave it without a partial answer or without a chain.
  * The kept parts are a value of their own under the document's key ([[Values.ofWindow]]), written and deleted with
  * the partial answer that names them. A job's windows are one range of keys: a few, one for each window whose
  * chain is unfinished in a run and a budget epoch. No index beside the key's; a document is below 2 KiB. */
private[mongodb] object Windows {
  val collection: Collection = Collection("ch_windows", Vector.empty)
  private val Id = "_id"
  private val Window = "window"
  private val Active = "active"
  private val Partial = "partial"
  def key(job: UUID, run: UUID, epoch: Long, window: Int): String = Keys.of(Keys.id(job), Keys.id(run), Keys.number(epoch), Keys.number(window))
  def document(stored: StoredWindow): BsonDocument = {
    val out = Doc(Id -> Doc.text(stored.key), Window -> Doc.int(stored.window))
    if (stored.marker != ChainMarker.Absent) out.append(Active, Doc.optional(stored.active)(chain => Doc.text(chain.toString)))
    else if (stored.partial.isEmpty) StoredKeys.broken(collection, Active)
    out.append(Partial, Doc.optional(stored.partial)(kept => Doc("profile" -> Doc.text(kept.profile), "content" -> Doc.text(kept.content), "input" -> Doc.text(kept.input),
      "chain" -> Doc.text(kept.chain.toString), "format" -> Doc.text(kept.format), "keptHash" -> Doc.text(kept.keptHash), "attempt" -> Doc.int(kept.attempt),
      "fragments" -> Doc.int(kept.windowFragments), "covered" -> Doc.int(kept.covered), "continuations" -> Doc.int(kept.continuations), "stops" -> Doc.array(kept.stops.map(Doc.int)),
      "chunks" -> Doc.int(kept.chunks))))
  }
  /** The window that a whole document of the collection holds. */
  def window(document: BsonDocument): StoredWindow = {
    val stored = Stored(collection.name, document)
    val parts = StoredKeys.parts(collection, Id, stored.id, 4)
    val number = StoredKeys.int(collection, Id, parts(3))
    if (stored.int(Window) != number) StoredKeys.broken(collection, Window)
    val partial = document.get(Partial) match {
      case null => StoredKeys.broken(collection, Partial)
      case value if value.isNull => None
      case _ =>
        val kept = stored.nested(Partial)
        val stops = kept.array("stops").map { case stop: BsonInt32 => stop.getValue; case _ => StoredKeys.broken(collection, "stops") }
        Some(KeptPartial(kept.text("profile"), kept.text("content"), kept.text("input"), kept.int("attempt"), kept.int("fragments"), kept.int("covered"), kept.int("continuations"), stops,
          StoredKeys.id(collection, "chain", kept.text("chain")), kept.text("format"), kept.text("keptHash"), kept.int("chunks")))
    }
    val marker = if (document.containsKey(Active))
      stored.textOption(Active).fold(ChainMarker.Cleared)(text => ChainMarker.Live(StoredKeys.id(collection, Active, text)))
    else if (partial.nonEmpty) ChainMarker.Absent
    else StoredKeys.broken(collection, Active)
    StoredWindow(StoredKeys.id(collection, Id, parts(0)), StoredKeys.id(collection, Id, parts(1)), StoredKeys.long(collection, Id, parts(2)), number, partial, marker)
  }
  def get(unit: ReadUnit, job: UUID, run: UUID, epoch: Long, window: Int): Option[StoredWindow] = collection.in(unit).get(key(job, run, epoch, window)).map(this.window)
  /** Every window that the store keeps of a job, of every run and budget epoch, in the order of the keys. */
  def ofJob(job: UUID): Query = Query(Keys.under(Keys.id(job))).sorted(StoredKeys.ascending)
  /** What the store keeps of the window `window` of a job, of every run and budget epoch of the job. */
  def ofWindow(unit: ReadUnit, job: UUID, window: Int): Vector[StoredWindow] =
    collection.in(unit).all(Query(Filters.and(Keys.under(Keys.id(job)), Filters.eq(Window, Doc.int(window)))).sorted(StoredKeys.ascending)).map(this.window)
  /** What writing `stored` holds, as a new document or in the place of the document of its key. The kept parts of
    * its partial answer are written beside it ([[Values.writing]]). */
  def putting(stored: StoredWindow): JobWrites = JobWrites(1L, collection.entries.toLong, unit => collection.in(unit).put(document(stored)))
  def inserting(stored: StoredWindow): JobWrites = JobWrites(1L, collection.entries.toLong, unit => collection.in(unit).insert(document(stored)))
  /** What removing `windows` holds, windows that the unit read: each document, and the chunks of the kept parts of
    * its partial answer. */
  def removing(windows: Seq[StoredWindow]): JobWrites = windows.foldLeft(JobWrites.none) { (writes, stored) =>
    writes.and(JobWrites(1L, collection.entries.toLong, unit => { collection.in(unit).delete(stored.key); () })).and(Values.removing(stored.place, stored.chunks))
  }

  /** The jobs whose windows one statement of [[superseding]] and of [[clearing]] asks for: each job is a range of
    * keys of the statement, which the server reads one after the other by the key's index. */
  val JobsAsked = 100
  /** The windows that the store keeps of `jobs`, in the order of their keys, the first `limit` of them: one
    * statement, which reads by the key's index and sorts nothing. */
  private def kept(unit: ReadUnit, jobs: Seq[UUID], limit: Int): Vector[StoredWindow] =
    collection.in(unit).all(Query(Filters.or(jobs.map(job => Keys.under(Keys.id(job)))*)).sorted(StoredKeys.ascending).limited(limit)).map(window)
  /** The documents that removing `windows` deletes: each window's and the chunks of its kept parts. */
  private def measure(windows: Seq[StoredWindow]): Long = windows.map(stored => 1L + stored.chunks).sum
  /** What a unit that ends `jobs` superseded does with what the store keeps for their windows, which no claim reads
    * again: every read of a window or of its kept parts is under a current claim of its job, and a superseded job
    * has none again, so the job's end is the end of their names.
    *
    * It is decided of the unit's state before the unit writes, and bounded by `bound` documents, windows with the
    * chunks of their kept parts ([[CheckpointLimits.superseded]]). The jobs are taken in the order of their keys,
    * and their windows read in that order, one statement for every [[JobsAsked]] jobs, `bound` + 1 documents at the
    * most in all. A job loses its windows in the unit, the range of its windows and the range of their kept parts
    * deleted and counted exactly, while what the jobs before it and it keep is within the bound: a job that kept no
    * part adds nothing, and jobs that a worker drove (a window each, 17 documents at the most) all end so. From the
    * first job that is beyond the bound on, the unit removes nothing of the jobs and inserts one document that lists
    * them ([[WindowLeftovers]]), from which later units remove what they kept ([[clearing]]). So the unit writes at
    * most `bound` + 1 documents and as many index entries here, however many jobs it ends and whatever they kept. */
  def superseding(unit: ReadUnit, jobs: Seq[UUID], bound: Int): JobWrites = {
    val ordered = jobs.distinct.sortBy(_.toString)(using Keys.textOrder).toVector
    var within = bound.toLong
    var writes = JobWrites.none
    var left = Vector.empty[UUID]
    var from = 0
    while (left.isEmpty && from < ordered.size) {
      val group = ordered.slice(from, from + JobsAsked)
      // One window more than the bound still holds: a statement that answers that many has read, of its last job
      // or of one before it, more than is left for that job, so no job that it did not read to its end is taken
      // for one that fits.
      val windows = kept(unit, group, Math.toIntExact(within + 1)).groupBy(_.job)
      var index = 0
      while (left.isEmpty && index < group.size) {
        val job = group(index)
        val held = windows.getOrElse(job, Vector.empty)
        val cost = measure(held)
        if (cost > within) left = ordered.drop(from + index)
        else {
          within -= cost
          if (held.nonEmpty) writes = writes.and(JobWrites(cost, cost, writing => {
            collection.in(writing).deleteAll(Keys.under(Keys.id(job)))
            if (cost > held.size) Values.collection.in(writing).deleteAll(Values.keptOf(job))
            ()
          }))
          index += 1
        }
      }
      from += group.size
    }
    if (left.isEmpty) writes else writes.and(WindowLeftovers.inserting(StoredLeftover(left.head, left)))
  }
  /** One step of the removal of what ended jobs kept and their ending units left ([[superseding]]), decided of the
    * unit's state before the unit writes: what it writes, and whether a list is left once it has. It reads the
    * first two lists and, of the first, the windows of its first [[JobsAsked]] jobs in the order of their keys, at
    * most `bound` + 1. The windows that are within `bound` documents, each with the chunks of its kept parts, are
    * deleted; the jobs before the first one that still has a window have none left and leave the list; a list that
    * names no job is deleted. So a step writes at most `bound` documents of windows and the list's, as many index
    * entries, and each step that finds a list removes a window or a job of it. Without a list it writes nothing.
    *
    * `bound` is what the step's unit holds beside the list's write ([[CheckpointPorts.clearEnded]]), and a window
    * with its kept parts is within it: the unit that wrote the window wrote its document, the chunks and the
    * ledger's document under the same bounds. A window that alone is more, which no unit of these bounds wrote, is
    * taken whole all the same, so that no step removes nothing; its unit is then judged as any unit is. */
  def clearing(unit: ReadUnit, bound: Int): (JobWrites, Boolean) = WindowLeftovers.first(unit, 2) match {
    case Vector() => JobWrites.none -> false
    case lists =>
      val list = lists.head
      val asked = list.jobs.take(JobsAsked)
      val found = kept(unit, asked, math.max(bound, 0) + 1)
      val fitting = found.zip(found.scanLeft(0L)((sum, stored) => sum + 1L + stored.chunks).tail).takeWhile((_, sum) => sum <= bound).size
      val (taken, rest) = found.splitAt(math.max(fitting, math.min(found.size, 1)))
      val clear = rest.headOption.fold(asked.size)(next => asked.indexOf(next.job))
      val jobs = list.jobs.drop(clear)
      val listed = if (clear == 0) JobWrites.none else if (jobs.isEmpty) WindowLeftovers.removing(list) else WindowLeftovers.putting(list.copy(jobs = jobs))
      removing(taken).and(listed) -> (jobs.nonEmpty || lists.size > 1)
  }
}

/** The jobs that one unit ended superseded and whose windows it left to remove: in the order of their keys, under
  * the id of the job that was first when the unit listed them, or an opaque UUID if a purge erased that id. */
private[mongodb] final case class StoredLeftover(first: UUID, jobs: Vector[UUID])

/** What ended jobs kept for their windows and the unit that ended them did not remove (`ch_window_leftovers`): a
  * document for each such unit, under the id of the first job that it listed ([[Windows.superseding]]):
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `jobs` | array of text | the ids of the jobs whose windows are left to remove, in the order of their keys |
  *
  * A job ends superseded once, so it is in one list at the most, and a list's key is no other list's. No port
  * reads what a listed job kept. The steps of the removal take a list's jobs from its beginning and write it
  * shorter ([[Windows.clearing]]); the document of a list that names no job is deleted. The collection is empty on a
  * store whose ending units all removed what their jobs kept, which is every unit of jobs that a worker drove. No
  * index beside the key's, and none over the array. A list names at most the jobs that one unit ended, each of which
  * that unit wrote as a document of its own: 25 000 under production's bounds of a unit, a document of 1.2 MiB. */
private[mongodb] object WindowLeftovers {
  val collection: Collection = Collection("ch_window_leftovers", Vector.empty)
  private val Id = "_id"
  private val Jobs = "jobs"
  def document(stored: StoredLeftover): BsonDocument = Doc(Id -> Doc.text(stored.first.toString), Jobs -> Doc.texts(stored.jobs.map(_.toString)))
  /** The list that a whole document of the collection holds: at least one job, the jobs in the order of their keys
    * and none twice. */
  def leftover(document: BsonDocument): StoredLeftover = {
    val stored = Stored(collection.name, document)
    val texts = stored.texts(Jobs)
    if (texts.isEmpty || texts.zip(texts.tail).exists((one, next) => Keys.textOrder.gteq(one, next))) StoredKeys.broken(collection, Jobs)
    StoredLeftover(StoredKeys.id(collection, Id, stored.id), texts.map(StoredKeys.id(collection, Jobs, _)))
  }
  /** The first `limit` lists, in the order of their keys. */
  def first(unit: ReadUnit, limit: Int): Vector[StoredLeftover] = collection.in(unit).all(Query.all.sorted(StoredKeys.ascending).limited(limit)).map(leftover)
  /** A retarget can reuse an ID. Unlink it from legacy job-wide tickets in the same commit, after planning its
    * old windows by exact scope. A ticket whose key is the reused ID must also vacate that key. */
  def detaching(unit: ReadUnit, reused: Set[UUID])(stage: JobWrites => Unit): Unit = if (reused.nonEmpty) {
    val ids = reused.iterator.map(_.toString).toVector
    val query = Query(Filters.or(Filters.in(Id, ids*), Filters.in(Jobs, ids*))).sorted(StoredKeys.ascending)
    collection.in(unit).foreach(query) { doc =>
      val entry = leftover(doc)
      val rest = entry.jobs.filterNot(reused)
      if (rest.isEmpty) stage(removing(entry))
      else if (reused(entry.first)) stage(removing(entry).and(inserting(StoredLeftover(UUID.randomUUID(), rest))))
      else stage(putting(entry.copy(jobs = rest)))
    }
  }
  /** What writing `stored` as a new list holds. */
  def inserting(stored: StoredLeftover): JobWrites = JobWrites(1L, collection.entries.toLong, unit => collection.in(unit).insert(document(stored)))
  /** What writing `stored` in the place of the list of its key holds. */
  def putting(stored: StoredLeftover): JobWrites = JobWrites(1L, collection.entries.toLong, unit => collection.in(unit).put(document(stored)))
  def removing(stored: StoredLeftover): JobWrites = JobWrites(1L, collection.entries.toLong, unit => { collection.in(unit).delete(stored.first.toString); () })
}

/** The rules of the annotation ledger and of the windows' partial answers: `AnnotationAttempts`' and
  * `AnnotationPartials`' on PostgreSQL, in their order and with their refusals, the same `DomainError`s. Each is
  * asked by a unit after it has judged the claim's authority, reads what it compares in that unit (`found`, the
  * window's ledger, and `window`, what the store keeps of the window, each read where the rule comes to ask for it),
  * refuses before anything is written, and answers what the unit is to write ([[JobWrites]]). So the claim's
  * standing, the ledger's density and the write are one unit, and a unit that is refused has written nothing. */
private[mongodb] object Ledger {
  private def internal(detail: String): Nothing = throw DomainError("internal", detail)
  /** A window's ledger as the unit read it, checked as `AnnotationAttempts.ledger` checks it: dense from 1, within
    * the reservation limit and, without continuations, all for the key's input. With continuations a ledger
    * reserved for another input is the job's terminal `annotation-input-changed`. */
  private def checked(previous: Vector[StoredAttempt], key: CheckpointKey, continuations: Boolean): Vector[StoredAttempt] = {
    val inputs = previous.forall(_.input == key.inputHash)
    Check(previous.size <= AnnotationAttempts.reservationLimit && previous.map(_.attempt) == (1 to previous.size).toVector && (continuations || inputs), "internal",
      "annotation attempt input identity mismatch")
    if (!inputs) throw DomainError(AnnotationAttempts.inputChangedCode, "annotation window input changed")
    val rejected = previous.flatMap(_.reason)
    rejected.foreach(AnnotationAttempts.validateReason)
    Check(rejected.size <= AnnotationAttempts.rejectionLimit, "internal", "invalid annotation rejection count")
    previous
  }
  private def exhaustion(previous: Vector[StoredAttempt]): Option[(String, Int)] = {
    val rejected = previous.flatMap(_.reason)
    if (rejected.size == AnnotationAttempts.rejectionLimit) Some((rejected.last, previous.size))
    else if (previous.size >= AnnotationAttempts.reservationLimit) Some((AnnotationAttempts.callLimitReason, previous.size))
    else None
  }
  /** `reserveAnnotation`: the window's next authorization with what reserving it writes, or its exhaustion, which
    * writes nothing. With continuations a request for the whole window (`prefix` false) ends the window's earlier
    * chain: its marker, if the window has one, names no chain from then on. One document, and the window's where its
    * marker is cleared. `epoch`: the budget epoch of the claim's job. */
  def reserve(claim: Claim, epoch: Long, key: CheckpointKey, found: => Vector[StoredAttempt], window: => Option[StoredWindow], continuations: Boolean, prefix: Boolean): (AnnotationReservation, JobWrites) = {
    AnnotationAttempts.validate(key)
    val previous = checked(found, key, continuations)
    exhaustion(previous) match {
      case Some((reason, attempts)) => AnnotationReservation.Exhausted(reason, attempts) -> JobWrites.none
      case None =>
        val attempt = previous.size + 1
        val reserved = Attempts.putting(StoredAttempt(claim.jobId, claim.runId, epoch, key.window, attempt, key.inputHash, claim.fence, None, None, None, None))
        val cleared = if (continuations && !prefix) window.filter(_.active.nonEmpty).fold(JobWrites.none)(stored => Windows.putting(stored.copy(marker = ChainMarker.Cleared))) else JobWrites.none
        AnnotationReservation.Reserved(attempt) -> reserved.and(cleared)
    }
  }
  /** The reservation `attempt` as the unit read it, for the record of its answer: reserved for the key's input under
    * the claim's fence, or `mismatch`. */
  private def reserved(claim: Claim, key: CheckpointKey, found: Vector[StoredAttempt], attempt: Int, mismatch: String): StoredAttempt =
    found.find(_.attempt == attempt).filter(stored => stored.input == key.inputHash && stored.fence == claim.fence).getOrElse(internal(mismatch))
  /** The window's authorizations with a reason, once `changed` stands in the place of its document. */
  private def rejected(found: Vector[StoredAttempt], changed: StoredAttempt): Int = {
    val count = found.count(stored => (if (stored.attempt == changed.attempt) changed else stored).reason.nonEmpty)
    Check(count <= AnnotationAttempts.rejectionLimit, "internal", "invalid annotation rejection count")
    count
  }
  /** `rejectAnnotation`: the reservation's answer recorded as rejected for `reason`, once, repeatable with the same
    * reason; the window's rejections, and the one document that a new record writes. */
  def reject(claim: Claim, key: CheckpointKey, found: => Vector[StoredAttempt], attempt: Int, reason: String): (Int, JobWrites) = {
    AnnotationAttempts.validate(key); AnnotationAttempts.validateReason(reason)
    Check(attempt >= 1 && attempt <= AnnotationAttempts.reservationLimit, "internal", "invalid annotation reservation")
    val mismatch = "annotation rejection reservation mismatch"
    val ledger = found
    val stored = reserved(claim, key, ledger, attempt, mismatch)
    if (!stored.reason.forall(_ == reason)) internal(mismatch)
    val changed = stored.copy(reason = Some(reason))
    rejected(ledger, changed) -> (if (changed != stored) Attempts.putting(changed) else JobWrites.none)
  }
  /** `continueAnnotation`: the reservation's answer recorded as kept, and the window's kept parts stored as the next
    * state of its chain, `kept` their chunks; the window's authorizations with a reason, and what the unit writes:
    * the reservation's document where the record is new, the window's document, the chunks of the kept parts, and
    * the removal of the chunks that the window's earlier partial answer named. */
  def continue(claim: Claim, epoch: Long, key: CheckpointKey, found: => Vector[StoredAttempt], window: => Option[StoredWindow], attempt: Int, partial: AnnotationPartial,
    kept: Vector[String]): (Int, JobWrites) = {
    AnnotationAttempts.validate(key)
    Check(attempt >= 1 && attempt <= AnnotationAttempts.reservationLimit, "internal", "invalid annotation reservation")
    val mismatch = "annotation continuation reservation mismatch"
    val ledger = found
    val stored = reserved(claim, key, ledger, attempt, mismatch)
    val changed = stored.copy(reason = Some(AnnotationAttempts.continuedReason), kept = Some(partial.keptHash), chain = Some(partial.chain))
    if (!(stored.reason.isEmpty || stored == changed)) internal(mismatch)
    val content = key.contentHash.getOrElse(internal("annotation partial requires a content hash"))
    val before = window
    Check(before.flatMap(_.partial).forall(held => held.covered < partial.covered && held.continuations == partial.continuations - 1), "internal", "annotation partial does not extend its chain")
    val count = rejected(ledger, changed)
    val next = StoredWindow(claim.jobId, claim.runId, epoch, key.window, Some(KeptPartial(claim.profile, content, key.inputHash, attempt, partial.windowFragments, partial.covered,
      partial.continuations, partial.stops, partial.chain, AnnotationPartials.format, partial.keptHash, kept.size)), Some(partial.chain))
    count -> (if (changed != stored) Attempts.putting(changed) else JobWrites.none).and(Values.removing(next.place, before.fold(0)(_.chunks))).and(Values.writing(next.place, kept))
      .and(Windows.putting(next))
  }
  /** `acceptAnnotation`'s record in the ledger: the reservation accepted after `continuations` kept answers, once,
    * repeatable with the same number; the one document that a new record writes. */
  def accept(claim: Claim, key: CheckpointKey, found: => Vector[StoredAttempt], attempt: Int, continuations: Int): JobWrites = {
    AnnotationAttempts.validate(key)
    Check(attempt >= 1 && attempt <= AnnotationAttempts.reservationLimit && continuations >= 0 && continuations <= AnnotationAttempts.continuationLimit, "internal",
      "invalid annotation acceptance")
    val mismatch = "annotation acceptance reservation mismatch"
    val stored = reserved(claim, key, found, attempt, mismatch)
    if (!(stored.reason.isEmpty && stored.accepted.forall(_ == continuations))) internal(mismatch)
    if (stored.accepted.contains(continuations)) JobWrites.none else Attempts.putting(stored.copy(accepted = Some(continuations)))
  }
  /** `discardPartial`: the window's partial answer removed, with its kept parts, and its chain marker cleared; the
    * window's document stays while it has one. */
  def discard(key: CheckpointKey, window: => Option[StoredWindow]): JobWrites = {
    AnnotationAttempts.validate(key)
    window.filter(stored => stored.partial.nonEmpty || stored.active.nonEmpty).fold(JobWrites.none) { stored =>
      if (stored.marker == ChainMarker.Absent) Windows.removing(Seq(stored))
      else Windows.putting(stored.copy(partial = None, marker = ChainMarker.Cleared)).and(Values.removing(stored.place, stored.chunks))
    }
  }
  /** `loadPartial`, once the claim is current: the ledger's exhaustion, else the window's partial answer with what
    * validates it, else none. `prefix`: refuses a claim that may not read the window's kept parts (its revision is
    * no longer the head), asked only where a partial answer is found. `kept`: reads the kept parts of one. */
  def load(key: CheckpointKey, found: => Vector[StoredAttempt], window: => Option[StoredWindow], prefix: () => Unit, kept: StoredWindow => String): PartialLoad = {
    AnnotationAttempts.validate(key)
    val previous = checked(found, key, continuations = true)
    exhaustion(previous) match {
      case Some((reason, attempts)) => PartialLoad.Exhausted(reason, attempts)
      case None => window.flatMap(stored => stored.partial.map(stored -> _)) match {
        case None => PartialLoad.Missing(previous.count(_.reason.nonEmpty))
        case Some((stored, partial)) =>
          prefix()
          PartialLoad.Found(StoredPartial(Some(partial.format), Some(partial.profile), Some(partial.content), Some(partial.input), Some(partial.attempt.toString),
            Some(partial.windowFragments.toString), Some(partial.covered.toString), Some(partial.continuations.toString), Some(partial.stops.mkString("{", ",", "}")),
            Some(partial.chain.toString), Some(kept(stored)), Some(partial.keptHash)), previous.map(_.ledger), stored.active)
      }
    }
  }
}

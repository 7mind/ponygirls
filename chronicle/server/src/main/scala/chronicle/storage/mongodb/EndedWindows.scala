package chronicle.storage.mongodb

import java.util.UUID
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}

/** A deferred removal is scoped to the run and budget that ended, not the job ID that its successor can reuse. */
private[mongodb] object EndedWindows {
  val collection = Collection("ch_ended_windows", Vector.empty)

  private final case class Scope(job: UUID, run: UUID, epoch: Long) {
    def key: String = Keys.of(Keys.id(job), Keys.id(run), Keys.number(epoch))
    def windows(limit: Int): Query = Query(Keys.under(Keys.id(job), Keys.id(run), Keys.number(epoch))).sorted(StoredKeys.ascending).limited(limit)
    def document = Doc("_id" -> Doc.text(key), "job" -> Doc.text(job.toString), "run" -> Doc.text(run.toString), "epoch" -> Doc.long(epoch))
  }
  private def scope(doc: org.bson.BsonDocument): Scope = {
    val stored = Stored(collection.name, doc)
    Scope(ContentRows.uuid(collection, "job", stored.text("job")), ContentRows.uuid(collection, "run", stored.text("run")), stored.long("epoch"))
  }
  /** Readback may exclude only the exact deferred run/epoch named by the ticket, not another window of the job. */
  def key(job: UUID, run: UUID, epoch: Long): String = Scope(job, run, epoch).key
  def names(document: org.bson.BsonDocument, job: UUID, run: UUID, epoch: Long): Boolean = {
    val stored = Stored(collection.name, document)
    val expected = Scope(job, run, epoch)
    val decoded = Scope(StoredKeys.id(collection, "job", stored.text("job")), StoredKeys.id(collection, "run", stored.text("run")), stored.long("epoch"))
    if (decoded != expected || stored.id != expected.key) StoredKeys.broken(collection, "_id")
    true
  }
  def present(view: ReadUnit): Boolean = collection.in(view).first(Query.all.sorted(StoredKeys.ascending)).nonEmpty

  def ending(view: ReadUnit, jobs: Seq[StoredJob], bound: Int): JobWrites = {
    var room = bound
    val plan = jobs.map { job =>
      val ended = Scope(job.id, job.run, job.retryEpoch)
      val windows = Windows.collection.in(view).all(ended.windows(room + 1)).map(Windows.window)
      val fitting = prefix(windows, room)
      room -= fitting.map(window => 1 + window.chunks).sum
      val erased = removing(fitting)
      val deferred = if (fitting.size == windows.size) JobWrites.none else JobWrites(1L, collection.entries.toLong,
        write => collection.in(write).put(ended.document))
      erased.and(deferred)
    }
    JobWrites(plan.map(_.documents).sum, plan.map(_.indexEntries).sum, write => plan.foreach(_.write(write)))
  }

  def step(view: WriteUnit, bound: Int, limits: UnitBounds): Boolean = collection.in(view).first(Query.all.sorted(StoredKeys.ascending)).exists { doc =>
    val ended = scope(doc)
    val windows = Windows.collection.in(view).all(ended.windows(math.max(1, bound) + 1)).map(Windows.window)
    val fitting = prefix(windows, bound)
    // As with ordinary supersession, make progress if the first window fits the unit but exceeds the nominal step.
    val selected = if (fitting.isEmpty) windows.take(1) else fitting
    val removingRows = removing(selected)
    val writes = if (selected.size < windows.size) removingRows else removingRows.and(JobWrites(1L, collection.entries.toLong, write => {
      collection.in(write).delete(ended.key)
      ()
    }))
    limits.admit(writes.documents, writes.indexEntries)
    writes.write(view)
    true
  }
  private def prefix(windows: Vector[StoredWindow], room: Int): Vector[StoredWindow] =
    windows.zip(windows.scanLeft(0L)((total, window) => total + window.chunks + 1L).tail).takeWhile(_._2 <= room).map(_._1)

  private def removing(windows: Vector[StoredWindow]): JobWrites = {
    val cost = windows.map(window => 1L + window.chunks).sum
    JobWrites(cost, cost, write => windows.foreach { window =>
      Windows.collection.in(write).delete(window.key)
      (0 until window.chunks).foreach(n => Values.collection.in(write).delete(window.place.key(n)))
    })
  }
}

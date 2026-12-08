package ponygirls.retrieval.mongodb

import io.circe.Json
import java.time.Instant
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, MongoStore, Stored, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** What a call does to one source: the document it found under `key` (none: the index held none), the document it
  * leaves (none: the source is deleted), and the pages of chunks it adds, each with an upper estimate of its bytes.
  * The pages that `old` names and `next` does not are deleted with it. */
private[mongodb] final case class Change(key: String, old: Option[SourceDoc], next: Option[SourceDoc], pages: Vector[(BsonDocument, Long)]) {
  /** The call leaves the document as it found it and adds no page: nothing is written. */
  def nothing: Boolean = old == next && pages.isEmpty
  private def named(pages: SourceDoc => Set[String]): Set[String] = old.fold(Set.empty[String])(pages) -- next.fold(Set.empty[String])(pages)
  /** The keys of the pages of chunks, and of vectors, that no document names once the change is made. */
  def chunksGone: Set[String] = named(_.chunkPages)
  def vectorsGone: Set[String] = named(_.vectorPages)
  /** The index entries of the source's own document that the change writes and deletes: every entry of the document
    * it leaves, and of the document it found those that the one it leaves has not ([[SourceDoc.entriesGone]]); every
    * entry of a document it deletes. An entry that is deleted counts as one that is written. */
  def entries: Long = next match {
    case Some(left) => left.entries.toLong + old.fold(0)(_.entriesGone(left))
    case None => old.fold(0)(_.entries).toLong
  }
}

/** The bytes that the library's calls have written in the units that are open, by an upper estimate. The count of
  * bytes is a unit's, as its count of documents and index entries is (`WriteUnit.admit`): whichever view, and
  * whichever index of the library, a call is made through, it adds to the count of its unit. The runtime counts no
  * bytes, so this count is the library's own, and what the caller writes besides in the unit is not in it. A unit
  * is held weakly: its count ends with it. */
private[mongodb] object UnitBytes {
  private val counted = new java.util.WeakHashMap[WriteUnit, java.lang.Long]
  /** Adds `bytes` to the count of `unit`, or fails `unit-too-large` where the count would pass `bound`. */
  def admit(unit: WriteUnit, bytes: Long, bound: Long): Unit = synchronized {
    val next = Math.addExact(Option(counted.get(unit)).fold(0L)(_.longValue), bytes)
    if (next > bound) throw StorageFailure(StorageFailureClass.UnitTooLarge, None)
    counted.put(unit, next)
    ()
  }
  /** The count of `unit` so far. */
  def of(unit: WriteUnit): Long = synchronized(Option(counted.get(unit)).fold(0L)(_.longValue))
}

/** The whole index over a unit of the store that may write.
  *
  * Every call that writes plans first: it reads, makes its checks and builds what it will write ([[Change]]); then it
  * declares the plan to the unit, which holds it against the bound of a unit ([[admit]]); then it writes. So a
  * refusal, of the port or of the bound, is raised before the call's first write, and a call whose plan changes
  * nothing sends no write and declares nothing.
  *
  * A change of a source writes its document once and deletes, in the same unit, the pages that the document it found
  * named and the document it leaves does not: no page outlives its last name. A page that a document names need not
  * exist (a job names the pages of the vectors it may yet be given): it counts against the bound as a deleted
  * document all the same, since the count is taken before anything is read of it. */
private[mongodb] final class RetrievalWrites(index: MongoRetrieval, unit: WriteUnit) extends RetrievalViews(index, unit) with RetrievalUnit {
  import MongoRetrieval.{Chunks, Sources, Vectors}
  private val limits = index.limits
  private def newId(): String = UUID.randomUUID().toString

  /** Declares what a call is about to write, before its first write, so that a refused call has written nothing.
    * Documents (written, changed and deleted) and their index entries are declared to the unit (`WriteUnit.admit`),
    * which adds them to what every view of every index, and the caller for its own writes, declared in it before,
    * and fails `unit-too-large` beyond the store's bound of a unit. The bytes are added to the library's count of
    * the unit ([[UnitBytes]]), which fails the same beyond `limits.unitBytes`. */
  private def admit(documents: Long, entries: Long, bytes: Long): Unit = {
    UnitBytes.admit(unit, bytes, limits.unitBytes)
    unit.admit(documents, entries)
  }
  /** Documents in runs that one insert carries: at most [[RetrievalWrites.BytesPerInsert]] by `bytes`, a document
    * larger than that alone. */
  private def inserted(collection: String, documents: Vector[(BsonDocument, Long)]): Unit = {
    var run = Vector.newBuilder[BsonDocument]
    var (count, carried) = (0, 0L)
    def send(): Unit = if (count > 0) { unit.in(collection).insertAll(run.result()); run = Vector.newBuilder[BsonDocument]; count = 0; carried = 0L }
    documents.foreach { (document, bytes) =>
      if (count > 0 && carried + bytes > RetrievalWrites.BytesPerInsert) send()
      run += document; count += 1; carried += bytes
    }
    send()
  }
  private def deleted(collection: String, keys: Iterable[String]): Unit = runs(keys).foreach(run => unit.in(collection).deleteAll(queries.keyed(run)))

  /** Makes the changes of one call, all of them or, where they are beyond the bound of a unit, none: the pages they
    * add, the documents they leave (new ones by one insert, changed ones each by itself), then the deletion of the
    * pages that lost their last name and of the documents of deleted sources. A change that changes nothing is
    * passed over. What is declared: a document for each source's document that is written or deleted and for each
    * page that is added or deleted, by its name; the index entries of the sources' documents ([[Change.entries]]) and
    * one for each page; the bytes of the documents and pages that are written. `unit-too-large` also for a source's
    * document beyond what a document holds. */
  private def make(changes: Vector[Change]): Unit = {
    val effective = changes.filterNot(_.nothing)
    if (effective.nonEmpty) {
      val left = effective.flatMap(change => change.next.map { next =>
        val document = next.document(change.key, index.ns)
        val bytes = Encoded.bytes(document)
        if (bytes > MongoStore.DocumentBytes) throw StorageFailure(StorageFailureClass.UnitTooLarge, None)
        (change, next, document, bytes.toLong)
      })
      val gone = effective.filter(_.next.isEmpty)
      val pages = effective.flatMap(_.pages)
      val (chunksGone, vectorsGone) = (effective.flatMap(_.chunksGone), effective.flatMap(_.vectorsGone))
      val unnamed = chunksGone.size.toLong + vectorsGone.size
      admit(left.size + gone.size + pages.size + unnamed, effective.iterator.map(_.entries).sum + pages.size + unnamed, left.iterator.map(_._4).sum + pages.iterator.map(_._2).sum)
      inserted(Chunks, pages)
      val (fresh, changed) = left.partition(_._1.old.isEmpty)
      inserted(Sources, fresh.map((_, _, document, bytes) => document -> bytes))
      changed.foreach((_, _, document, _) => unit.in(Sources).put(document))
      deleted(Chunks, chunksGone)
      deleted(Vectors, vectorsGone)
      deleted(Sources, gone.map(_.key))
    }
  }
  /** The change of a source's document alone. */
  private def left(key: String, old: SourceDoc, next: SourceDoc): Change = Change(key, Some(old), Some(next), Vector.empty)

  /** What `put` does for a projection that passed its checks. `allowed`: whether the owners under these keys each
    * allow indexing. */
  private def change(asked: Projecting, allowed: Vector[String] => Boolean): Change = {
    val (source, projected) = (asked.source, asked.projected)
    if (asked.changed) {
      // A head whose owners do not all allow indexing is parked: what was indexed before stays beside it.
      val parked = !allowed(asked.owners)
      val packed = ChunkPages.pack(newId(), source.chunks, limits)
      val epoch = projected.epoch + 1
      val job = index.profile match {
        // The job of the new head takes the place of the source's earlier job: no claim of that one stays current.
        case Some(configured) => Some(JobDoc.queued(newId(), newId(), epoch, configured.id, packed.head.count))
        case None => projected.job.map(earlier => if (earlier.state == JobState.Complete) earlier else earlier.copy(state = JobState.Superseded, fence = earlier.fence + 1))
      }
      val head = projected.copy(version = source.version, digest = asked.digest, target = asked.target, epoch = epoch, head = Some(packed.head), parked = parked,
        indexed = if (parked) projected.indexed else Some(packed.head), job = job)
      Change(asked.key, asked.old, Some(head), packed.pages)
    } else {
      // A parked head as it is once every owner allows: its own chunks are the indexed ones. No chunk is written again.
      val settled = if (projected.parked && allowed(asked.owners)) projected.copy(parked = false, indexed = projected.head) else projected
      Change(asked.key, asked.old, Some(settled), Vector.empty)
    }
  }

  def put(source: SourceProjection): Unit = make(Vector(change(projecting(source, this.source), allowed)))

  /** `put` of each, with what the projections read of the store read together: the sources' documents, then the
    * owners' preferences for the new heads and the parked ones. Every check is made in the order of `sources` before
    * anything is written, and the whole call is admitted against the bound of a unit before its first write. A
    * source given twice is projected the second time over what the first left: such a call is made source by
    * source. */
  def putAll(sources: Seq[SourceProjection]): Unit =
    if (sources.size < 2 || sources.map(_.id).distinct.size != sources.size) sources.foreach(put)
    else {
      // The documents of the sources whose ids can name one: `put`'s checks refuse the others below, in the order of `sources`.
      val documents = held(sources.collect { case source if names(source.id) => keyOf(source.id) })
      val asked = sources.toVector.map(projecting(_, documents.get))
      val allows = allowing(asked.filter(one => one.changed || one.projected.parked).map(_.owners))
      make(asked.map(change(_, allows)))
    }

  /** The publication without owners is read, then the caller is asked for the owners of its version, then the
    * source is read again and the write is made from that: the callback may use this view, or the unit, and what it
    * left is what is written over. A source that the callback purged stays purged and a head that it projected stays
    * the head; where the publication it was asked about is no longer the source's, or has owners now, nothing is
    * written. */
  def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = if (controls) {
    sourceId(id)
    val key = keyOf(id)
    for {
      found <- source(key)
      asked <- found.pub if asked.owners.isEmpty
    } {
      val owners = ownersForVersion(asked.version)
      owners.foreach(encodable)
      val keys = ownerKeys(owners)
      for {
        held <- source(key)
        published <- held.pub if published.id == asked.id && published.owners.isEmpty
      } {
        if (keys.nonEmpty) make(Vector(left(key, held, held.copy(pub = Some(published.copy(owners = keys))))))
        else index.profile.foreach { configured =>
          // No replacement is outstanding when the job of the head is complete: the head is what was published. The
          // replaced job's vectors stay while the publication names them.
          if (held.target == configured.id && held.owners.nonEmpty && held.job.exists(done => done.epoch == held.epoch && done.state == JobState.Complete)) {
            val epoch = held.epoch + 1
            make(Vector(left(key, held, held.copy(epoch = epoch, job = Some(JobDoc.queued(newId(), newId(), epoch, configured.id, held.head.fold(0)(_.count)))))))
          }
        }
      }
    }
  }

  def remove(id: String): Unit = {
    sourceId(id)
    val key = keyOf(id)
    source(key).foreach { held =>
      make(Vector(left(key, held, held.copy(eligible = false, epoch = held.epoch + 1, head = None, parked = false, indexed = None, audience = Vector.empty, pub = None,
        job = held.job.map(withdrawn => withdrawn.copy(state = JobState.Superseded, fence = withdrawn.fence + 1))))))
    }
  }

  def purge(id: String): Unit = {
    sourceId(id)
    val key = keyOf(id)
    source(key).foreach(held => make(Vector(Change(key, Some(held), None, Vector.empty))))
  }

  /** `purge` of each, with the sources' documents read together. Every id is measured before anything is read, and
    * the whole call is admitted against the bound of a unit before its first delete. An id given twice is one
    * source. */
  def purgeAll(ids: Seq[String]): Unit = {
    ids.foreach(sourceId)
    val keys = ids.map(keyOf).distinct.toVector
    val documents = held(keys)
    make(keys.flatMap(key => documents.get(key).map(held => Change(key, Some(held), None, Vector.empty))))
  }

  /** The claim's read finds the first source by id whose job is due ([[due]]); then the head's chunks are read, and
    * the claim is the job with a greater fence and a lease from the unit's instant, written with its source's
    * document. A claim that finds nothing due writes nothing. */
  def claim(leaseSeconds: Int, now: Instant): Option[WorkClaim] = due(leaseSeconds, now).map { found =>
    val chunks = chunksOf(found.source.head.getOrElse(throw MongoFailure.stored(Sources, "head")))
    val running = found.job.copy(state = JobState.Running, attempts = found.job.attempts + 1, fence = found.job.fence + 1, preference = Some(found.policy), retry = None,
      lease = Some(at + leaseSeconds * RetrievalViews.MicrosPerSecond))
    make(Vector(left(found.key, found.source, found.source.copy(job = Some(running)))))
    WorkClaim(running.id, idOf(found.key), found.source.version, running.epoch, running.fence, running.run, running.profile, chunks, running.attempts, found.policy)
  }

  def renew(claim: WorkClaim, leaseSeconds: Int): Unit = {
    val (key, held, taken) = claimed(claim)
    lease(leaseSeconds)
    make(Vector(left(key, held, held.copy(job = Some(taken.copy(lease = Some(at + leaseSeconds * RetrievalViews.MicrosPerSecond)))))))
  }

  /** The vectors are checked and held against what the job's pages hold, in their order; those that are new go into
    * the pages of their ordinals, a page that exists by one update that keeps it in the order of the ordinals, a new
    * page by an insert. Vectors that are all held already send no write. */
  def accept(claim: WorkClaim, firstOrdinal: Int, vectors: List[List[Double]]): Unit = {
    val (_, _, taken) = claimed(claim)
    val configured = executable(claim)
    RetrievalChecks(firstOrdinal >= 0 && vectors.nonEmpty && firstOrdinal.toLong + vectors.size <= claim.chunks.size, "invalid", "invalid accepted batch range")
    val (held, existing) = heldAt(taken.id, firstOrdinal until firstOrdinal + vectors.size, vectors = false)
    val offered = vectors.toVector.zipWithIndex.flatMap { (vector, position) =>
      val stored = Singles.of(vector, configured.space.dimensions)
      val digest = RetrievalChecks.hash(Json.arr(vector.map(Json.fromDoubleOrNull)*).noSpaces)
      held.get(firstOrdinal + position) match {
        // An accepted vector is immutable: the same vector again changes nothing.
        case Some(kept) => RetrievalChecks(kept.text("digest") == digest, "conflict", "accepted embedding batch changed"); None
        case None => Some(HeldVector(firstOrdinal + position, digest, stored))
      }
    }
    if (offered.nonEmpty) {
      val pages = offered.groupBy(vector => Keys.vectorPage(taken.id, Keys.firstOf(vector.n))).toVector.sortBy(_._2.head.n)
      def bytes(added: Vector[HeldVector]): Long = RetrievalWrites.PageFraming + added.iterator.map(vector => vector.vector.length.toLong * RetrievalWrites.ComponentBytes + RetrievalWrites.VectorFraming).sum
      admit(pages.size, pages.size, pages.iterator.map((_, added) => bytes(added)).sum)
      val (grown, fresh) = pages.partition((key, _) => existing(key))
      inserted(Vectors, fresh.map((key, added) => Doc("_id" -> Doc.text(key), "held" -> Doc.array(added.map(_.document))) -> bytes(added)))
      grown.foreach { (key, added) =>
        unit.in(Vectors).update(Doc("_id" -> Doc.text(key)), Doc("$push" -> Doc("held" -> Doc("$each" -> Doc.array(added.map(_.document)), "$sort" -> Doc("n" -> Doc.int(1))))))
      }
    }
  }

  /** How many vectors the job's pages hold. */
  private def acceptedFor(job: JobDoc): Long = runs(job.pages).iterator.map { run =>
    unit.in(Vectors).aggregate(queries.heldIn(run), None).headOption.fold(0L)(found => Fields.number(Stored(Vectors, found), "n").longValue)
  }.sum

  def publish(claim: WorkClaim): String = {
    sourceId(claim.sourceId); encodable(claim.version)
    val key = keyOf(claim.sourceId)
    val read = source(key)
    // The same claim again, while nothing has changed since its publication: the same id.
    val completed = for {
      held <- read
      done <- held.job
      published <- held.pub
      if held.epoch == claim.epoch && held.version == claim.version && held.target == claim.profile && held.eligible
      if done.id == claim.jobId && done.fence == claim.fence && done.run == claim.run && done.state == JobState.Complete && (!controls || done.preference.contains(claim.preferenceEpoch))
      if held.digest == ChunkPages.digest(claim.chunks)
      if preference(held.owners).contains(claim.preferenceEpoch)
    } yield published.id
    completed.getOrElse {
      val (held, taken) = read.flatMap(found => current(claim, found).map(found -> _)).getOrElse(throw stale)
      val configured = executable(claim)
      val head = held.head.getOrElse(throw MongoFailure.stored(Sources, "head"))
      RetrievalChecks(acceptedFor(taken) == claim.chunks.size.toLong, "incomplete-generation", "cannot publish partial retrieval generation")
      val generation = newId()
      // One write of the source's document, which comes to name the head's pages and the job's pages as its publication:
      // nothing is copied, and every query moves from the earlier publication to this one at the unit's commit.
      make(Vector(left(key, held, held.copy(parked = false, indexed = Some(head), job = Some(taken.copy(state = JobState.Complete, lease = None)),
        pub = Some(PubDoc(generation, held.version, configured.id, configured.space.id, held.owners, taken.id, head))))))
      generation
    }
  }

  def fail(claim: WorkClaim, now: Instant): Option[Instant] = current(claim).map { (key, held, taken) =>
    // `now` cut to the microsecond and the back-off, which is whole microseconds: `invalid` where 64 bits do not hold it.
    val retry = micros(now, RetrievalUnit.retryDelay(claim.attempt).toMicros)
    make(Vector(left(key, held, held.copy(job = Some(taken.copy(state = JobState.Queued, lease = None, retry = Some(retry)))))))
    Doc.ofMicros(retry)
  }
}
private[mongodb] object RetrievalWrites {
  /** The bytes one insert carries at the most, unless one document alone has more. */
  val BytesPerInsert: Long = 16L * 1024 * 1024
  /** What an accepted vector takes in its page: four bytes a component, and its ordinal, its digest and the framing
    * of its fields; and a page's own fields. Upper estimates. */
  val ComponentBytes = 4
  val VectorFraming = 128
  val PageFraming = 128
}

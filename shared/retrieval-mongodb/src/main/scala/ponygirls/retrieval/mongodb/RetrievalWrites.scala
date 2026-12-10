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
  /** The documents and the index entries that the change writes and deletes: a document for the source's document,
    * which is written or deleted, and for each page that is added or loses its last name, by its name; the index
    * entries of the source's document ([[entries]]) and one for each such page. */
  def counted: (Long, Long) = {
    val moved = pages.size.toLong + chunksGone.size + vectorsGone.size
    (1 + moved, entries + moved)
  }
}

/** What the library's calls have counted in the units that are open: whichever view, and whichever index of the
  * library, a call is made through, it adds to the counts of its unit. A unit is held weakly: its counts end with it.
  *
  * '''Documents and index entries''' are declared to the unit (`WriteUnit.admit`), which holds them against the
  * store's bound of a unit with what the caller declares for its own writes. The library declares the greater of two
  * numbers: what its calls write in the unit, added up, and the room that the largest source projected in the unit
  * needs ([[SourceDoc.need]]). So a projection is refused `unit-too-large`, by the unit, exactly where one unit could
  * not hold what a later call about the source may have to write and delete; a view cannot read the unit's bound, and
  * asks the unit in this way. A batch that writes more than its largest source needs declares what it writes, and no
  * more. Where the caller has declared writes of its own in the unit, the room is asked for beside them.
  *
  * '''Bytes''' are counted here, since the runtime counts none: of the sources' documents and the pages that the
  * calls of the indexes write, by an upper estimate, each call holding the count against its own index's bound. The
  * document of an adoption in the ledger, the layout's number and what the caller writes besides are not in it. */
private[mongodb] object UnitCounts {
  private final class Counted { var bytes = 0L; var documents = 0L; var entries = 0L; var needDocuments = 0L; var needEntries = 0L }
  private val units = new java.util.WeakHashMap[WriteUnit, Counted]
  private def of(unit: WriteUnit): Counted = Option(units.get(unit)).getOrElse { val held = new Counted; units.put(unit, held); held }
  /** Counts a call before its first write. `bytes` are added to the bytes counted in `unit` and held against `bound`
    * (none, and no bound, for a call whose bytes are not counted); `documents` and `entries` are added to what the
    * library writes in `unit`, and the unit is held to have the room `need` (documents, index entries; zeros for a
    * call that projects no source): the unit is told what the greater of the two has grown by. The call fails
    * `unit-too-large` beyond the bound of bytes or beyond the store's bound of a unit, and then nothing of it is
    * counted, its bytes no more than its documents and index entries: a unit that goes on after the refusal has what
    * it had counted before. */
  def declare(unit: WriteUnit, documents: Long, entries: Long, need: (Long, Long), bytes: Long = 0L, bound: Long = Long.MaxValue): Unit = synchronized {
    val held = of(unit)
    val weighed = Math.addExact(held.bytes, bytes)
    if (weighed > bound) throw StorageFailure(StorageFailureClass.UnitTooLarge, None)
    val (written, writtenEntries) = (Math.addExact(held.documents, documents), Math.addExact(held.entries, entries))
    val (needed, neededEntries) = (math.max(held.needDocuments, need._1), math.max(held.needEntries, need._2))
    unit.admit(math.max(written, needed) - math.max(held.documents, held.needDocuments), math.max(writtenEntries, neededEntries) - math.max(held.entries, held.needEntries))
    held.bytes = weighed; held.documents = written; held.entries = writtenEntries; held.needDocuments = needed; held.needEntries = neededEntries
  }
  /** The bytes counted in `unit` so far. */
  def bytes(unit: WriteUnit): Long = synchronized(Option(units.get(unit)).fold(0L)(_.bytes))
  /** The documents and the index entries that the library's calls have written and deleted in `unit` so far, added
    * up: no more than was declared for them, and less where a projection asked for the room of its source. */
  def written(unit: WriteUnit): (Long, Long) = synchronized(Option(units.get(unit)).fold((0L, 0L))(held => (held.documents, held.entries)))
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
private[mongodb] final class RetrievalWrites(index: MongoRetrieval, unit: WriteUnit) extends RetrievalViews(index, unit) with UnbuiltManifest {
  def describe(id: String, expectedVersion: String, attributes: Vector[ProjectionAttribute], audience: Set[String], eligible: Boolean, archived: Boolean, expiresAt: Option[EpochSeconds]): Unit = {
    sourceId(id)
    RetrievalChecks(id.nonEmpty && expectedVersion.nonEmpty, "invalid", "invalid source description")
    encodable(expectedVersion)
    val pairs = ProjectionAttribute.canonical(attributes)
    audience.foreach(encodable)
    val expires = expiresAt.map(Moment.code)
    checkRule()
    val key = keyOf(id)
    source(key).filter(_.head.nonEmpty).foreach { old =>
      RetrievalChecks(old.version == expectedVersion, "conflict", "source head version changed")
      val next = old.copy(attributes = pairs, audience = audience.toVector.sorted, eligible = eligible, archived = archived, expires = expires)
      make(Vector(left(key, old, next)), projection = true)
    }
  }

  def setAdmissionEnabled(account: String, enabled: Boolean): Unit = {
    SourceAdmission.checkKey(account)
    val key = keyOf(account)
    admission(MongoRetrieval.AdmissionAccounts, Doc("_id" -> Doc.text(key)), key, enabled, 1L)
  }

  def setAdmissionMembership(account: String, group: String, member: Boolean): Unit = {
    SourceAdmission.checkKey(account)
    SourceAdmission.checkKey(group)
    val owner = keyOf(account)
    val encodedGroup = Keys.base64(group)
    val key = s"$owner/$encodedGroup"
    val edge = Doc("_id" -> Doc.text(key), "account" -> Doc.text(owner), "group" -> Doc.text(encodedGroup))
    admission(MongoRetrieval.AdmissionEdges, edge, key, member, 2L)
  }

  private def admission(collection: String, document: BsonDocument, key: String, present: Boolean, entries: Long): Unit = {
    checkRule()
    val facts = unit.in(collection)
    val held = facts.get(key)
    if (held.nonEmpty != present) {
      admit(1L, entries, if (present) Encoded.bytes(document).toLong else 0L, (0L, 0L))
      if (present) facts.insert(document)
      else if (!facts.delete(key)) throw MongoFailure.stored(collection, "_id")
    }
  }
  import MongoRetrieval.{Chunks, Layouts, Sources, Vectors}
  private val limits = index.limits
  private def newId(): String = UUID.randomUUID().toString

  /** Declares what a call is about to write, before its first write, so that a refused call has written nothing
    * and has counted nothing ([[UnitCounts.declare]]). The bytes are added to the count of the unit, which fails
    * `unit-too-large` beyond `limits.unitBytes`. Documents (written, changed and deleted) and their index entries
    * are declared to the unit with the room `need` that the sources projected by the call need: the unit adds them
    * to what every view of every index, and the caller for its own writes, declared in it before, and fails
    * `unit-too-large` beyond the store's bound of a unit. */
  private def admit(documents: Long, entries: Long, bytes: Long, need: (Long, Long)): Unit =
    UnitCounts.declare(unit, documents, entries, need, bytes, limits.unitBytes)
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
    * passed over. What is declared ([[Change.counted]]): a document for each source's document that is written or
    * deleted and for each page that is added or deleted, by its name; the index entries of the sources' documents and
    * one for each page; and the bytes of the documents and pages that are written. `unit-too-large` also for a
    * source's document beyond what a document holds.
    *
    * `projection`: the changes are projections of their sources. Each must leave its source removable and
    * purgeable, each in one unit, and replaceable by a projection as large as far as documents and index entries go:
    * the unit is held to have the room that the largest of the documents they leave needs ([[SourceDoc.need]]), and
    * refuses the call where it has not. No other call makes that room greater, so none asks for it. The room is not
    * of bytes. */
  private def make(changes: Vector[Change], projection: Boolean = false, bindRule: Boolean = false): Unit = {
    val effective = changes.filterNot(_.nothing)
    if (effective.nonEmpty) {
      val left = effective.flatMap(change => change.next.map { next =>
        // Hydration pointers must not silently refer to another pair if a charge callback re-enters this unit.
        val persisted = if (change.old.exists(_.attributes == next.attributes)) next else next.copy(attributeRevision = newId())
        val document = persisted.document(change.key, index.ns)
        val bytes = Encoded.bytes(document)
        if (bytes > MongoStore.DocumentBytes) throw StorageFailure(StorageFailureClass.UnitTooLarge, None)
        (change, next, document, bytes.toLong)
      })
      val gone = effective.filter(_.next.isEmpty)
      val pages = effective.flatMap(_.pages)
      val (chunksGone, vectorsGone) = (effective.flatMap(_.chunksGone), effective.flatMap(_.vectorsGone))
      val counted = effective.map(_.counted)
      val need = if (projection) left.iterator.map(_._2.need).foldLeft((0L, 0L))((most, one) => (math.max(most._1, one._1), math.max(most._2, one._2))) else (0L, 0L)
      val identity = Option.when(bindRule)(MongoRetrieval.ruleDocument(index.ns))
      val identityBytes = identity.fold(0L)(doc => Encoded.bytes(doc).toLong)
      admit(counted.iterator.map(_._1).sum + identity.size, counted.iterator.map(_._2).sum + identity.size,
        left.iterator.map(_._4).sum + pages.iterator.map(_._2).sum + identityBytes, need)
      identity.foreach(unit.in(Layouts).insert)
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
      // The target is the profile's id where the index has one, and the head is queued for it.
      val head = projected.headed(source.version, asked.digest, asked.target, packed.head, parked, index.profile.map(_ => (newId(), newId())))
      Change(asked.key, asked.old, Some(head), packed.pages)
    } else {
      // A parked head as it is once every owner allows: its own chunks are the indexed ones. No chunk is written again.
      val settled = if (projected.parked && allowed(asked.owners)) projected.settled else projected
      Change(asked.key, asked.old, Some(settled), Vector.empty)
    }
  }

  def put(source: SourceProjection): Unit = {
    val bound = checkRule()
    make(Vector(change(projecting(source, this.source), allowed)), projection = true, bindRule = !bound)
  }

  /** `put` of each, with what the projections read of the store read together: the sources' documents, then the
    * owners' preferences for the new heads and the parked ones. Every check is made in the order of `sources` before
    * anything is written, and the whole call is admitted against the bound of a unit before its first write. A
    * source given twice is projected the second time over what the first left: such a call is made source by
    * source. */
  def putAll(sources: Seq[SourceProjection]): Unit = {
    val bound = checkRule()
    if (sources.size < 2 || sources.map(_.id).distinct.size != sources.size) sources.foreach(put)
    else {
      // The documents of the sources whose ids can name one: `put`'s checks refuse the others below, in the order of `sources`.
      val documents = held(sources.collect { case source if names(source.id) => keyOf(source.id) })
      val asked = sources.toVector.map(projecting(_, documents.get))
      val allows = allowing(asked.filter(one => one.changed || one.projected.parked).map(_.owners))
      make(asked.map(change(_, allows)), projection = true, bindRule = !bound)
    }
  }

  /** The publication without owners is read, then the caller is asked for the owners of its version, then the
    * source is read again and the write is made from that: the callback may use this view, or the unit, and what it
    * left is what is written over. A source that the callback purged stays purged and a head that it projected stays
    * the head; where the publication it was asked about is no longer the source's, or has owners now, nothing is
    * written. */
  def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = {
    checkRule()
    if (controls) backfill(id)(ownersForVersion)
  }
  private def backfill(id: String)(ownersForVersion: String => Set[String]): Unit = {
    sourceId(id)
    val key = keyOf(id)
    for {
      found <- source(key)
      asked <- found.pub if asked.owners.isEmpty
    } {
      val owners = ownersForVersion(asked.version)
      checkRule()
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
            make(Vector(left(key, held, held.queuedAgain(newId(), newId(), configured.id))))
          }
        }
      }
    }
  }

  def remove(id: String): Unit = {
    checkRule()
    sourceId(id)
    val key = keyOf(id)
    source(key).foreach(held => make(Vector(left(key, held, held.removed))))
  }

  def purge(id: String): Unit = {
    checkRule()
    sourceId(id)
    val key = keyOf(id)
    source(key).foreach(held => make(Vector(Change(key, Some(held), None, Vector.empty))))
  }

  /** `purge` of each, with the sources' documents read together. Every id is measured before anything is read, and
    * the whole call is admitted against the bound of a unit before its first delete. An id given twice is one
    * source. */
  def purgeAll(ids: Seq[String]): Unit = {
    checkRule()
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
    checkRule()
    val (key, held, taken) = claimed(claim)
    lease(leaseSeconds)
    make(Vector(left(key, held, held.copy(job = Some(taken.copy(lease = Some(at + leaseSeconds * RetrievalViews.MicrosPerSecond)))))))
  }

  /** The vectors are checked and held against what the job's pages hold, in their order; those that are new go into
    * the pages of their ordinals, a page that exists by one update that keeps it in the order of the ordinals, a new
    * page by an insert. Vectors that are all held already send no write. */
  def accept(claim: WorkClaim, firstOrdinal: Int, vectors: List[List[Double]]): Unit = {
    checkRule()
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
      admit(pages.size, pages.size, pages.iterator.map((_, added) => bytes(added)).sum, (0L, 0L))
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
    checkRule()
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
      make(Vector(left(key, held, held.published(generation, configured.id, configured.space.id, taken, head))))
      generation
    }
  }

  def fail(claim: WorkClaim, now: Instant): Option[Instant] = {
    checkRule()
    returnClaim(claim, now)
  }
  private def returnClaim(claim: WorkClaim, now: Instant): Option[Instant] = current(claim).map { (key, held, taken) =>
    // `now` cut to the microsecond and the back-off, which is whole microseconds: `invalid` where 64 bits do not hold the
    // instant's microsecond or do not hold the retry, and answered everywhere else.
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

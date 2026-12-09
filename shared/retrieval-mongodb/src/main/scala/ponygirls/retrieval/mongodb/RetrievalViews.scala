package ponygirls.retrieval.mongodb

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Reads, Stored}
import ponygirls.retrieval.*
import scala.concurrent.duration.FiniteDuration

/** An account's indexing preference as its document holds it ([[PreferenceDocuments]]). */
private[mongodb] final case class Preference(choice: Option[Boolean], overrule: Option[Boolean], epoch: Long) {
  /** Whether the account allows indexing: an administrator's override, else its own choice, else the default. */
  def allows(default: Boolean): Boolean = overrule.orElse(choice).getOrElse(default)
}
private[mongodb] object Preference {
  /** An account without a document. */
  val inherited: Preference = Preference(None, None, 0L)
  /** The preference a document holds, `stored-row` for a document that is not what [[PreferenceDocuments]] states: a
    * choice or an override that is neither a boolean nor null, an epoch that is no 64-bit integer or is below 0, a
    * field that is missing. Every read of a preference document is this one. */
  def of(stored: Stored): Preference = {
    val epoch = stored.long("epoch")
    if (epoch < 0) throw MongoFailure.stored(stored.collection, "epoch")
    Preference(Fields.flag(stored, "choice"), Fields.flag(stored, "override"), epoch)
  }
}

/** A projection as `put` finds it once it passed `put`'s checks and before anything is written: the key of the
  * source's document, the keys of its owners, the profile it targets and the name of its chunks; the document the
  * index holds (`old`); whether the projection starts a new head (`changed`); and that document with the
  * projection's scope and owners in place of its own (`projected`), a document without a head where the index holds
  * none. */
private[mongodb] final case class Projecting(source: SourceProjection, key: String, owners: Vector[String], target: String, digest: String, old: Option[SourceDoc],
  changed: Boolean, projected: SourceDoc) {
  /** The projection keeps the head and every value of its document. A head that is kept and parked is still written
    * when its owners have come to allow indexing. */
  def kept: Boolean = !changed && old.contains(projected)
}

/** The job a claim found due: its source's document under its key, and the fence of the owners' preferences now. */
private[mongodb] final case class Due(key: String, source: SourceDoc, job: JobDoc, policy: Long)

/** The calls of the index that write nothing, over a unit of the store that reads: one state for all of them, the
  * unit's own, at the unit's one instant. */
private[mongodb] class RetrievalViews(index: MongoRetrieval, unit: ReadUnit) extends RetrievalReads {
  import MongoRetrieval.{Chunks, Sources, Vectors}
  protected val queries: RetrievalQueries = index.queries
  protected val controls: Boolean = index.controlsIndexing
  private def sources: Reads = unit.in(Sources)

  protected def encodable(value: String): Unit = RetrievalChecks(UTF_8.newEncoder().canEncode(value), "invalid", "invalid Unicode retrieval value")
  /** A source id that a caller names: within its bound ([[RetrievalChecks.sourceId]]) and encodable, else `invalid`,
    * before anything is read or written under its key. */
  protected def sourceId(value: String): Unit = { RetrievalChecks.sourceId(value); encodable(value) }
  /** Whether `id` can name a source: what [[sourceId]] passes. No statement carries the key of any other text: a call
    * that reads the documents of many sources together leaves such an id out of what it asks the store. */
  protected def names(id: String): Boolean = RetrievalChecks.idWithinBound(id) && UTF_8.newEncoder().canEncode(id)
  protected def keyOf(id: String): String = Keys.source(index.ns, id)
  protected def idOf(key: String): String = Keys.id(index.ns, key)
  protected def source(key: String): Option[SourceDoc] = sources.get(key).map(found => SourceDoc.of(Stored(Sources, found)))
  /** `keys` in runs that one statement names: at most [[RetrievalViews.KeysPerStatement]] of them and
    * [[RetrievalViews.KeyBytesPerStatement]] of their letters, a key longer than that alone. */
  protected def runs(keys: Iterable[String]): Vector[Vector[String]] = {
    val out = Vector.newBuilder[Vector[String]]
    var run = Vector.newBuilder[String]
    var (count, letters) = (0, 0L)
    keys.foreach { key =>
      if (count > 0 && (count == RetrievalViews.KeysPerStatement || letters + key.length > RetrievalViews.KeyBytesPerStatement)) { out += run.result(); run = Vector.newBuilder[String]; count = 0; letters = 0L }
      run += key; count += 1; letters += key.length
    }
    if (count > 0) out += run.result()
    out.result()
  }
  /** The documents of the sources under `keys`, in the unit's state, read together. */
  protected def held(keys: Iterable[String]): Map[String, SourceDoc] =
    runs(keys.toVector.distinct).flatMap(run => sources.all(Query(queries.keyed(run)))).map { found => val stored = Stored(Sources, found); stored.id -> SourceDoc.of(stored) }.toMap

  /** The preference documents of the accounts under `owners` (their keys): none for an account without one. */
  private def preferences(documents: PreferenceDocuments, owners: Iterable[String]): Map[String, Preference] =
    runs(owners.toVector.distinct).flatMap(run => unit.in(documents.collection).all(Query(queries.keyed(run))))
      .map { found => val stored = Stored(documents.collection, found); stored.id -> Preference.of(stored) }.toMap
  /** The fence of the owners' preferences: the sum of their epochs. None unless each of them allows indexing and there
    * is one; in an index without account control every source is allowed, under fence 0. */
  protected def preference(owners: Vector[String]): Option[Long] = index.preferences match {
    case None => Some(0L)
    case Some(_) if owners.isEmpty => None
    case Some(documents) =>
      val found = preferences(documents, owners)
      val each = owners.map(found.getOrElse(_, Preference.inherited))
      Option.when(each.forall(_.allows(documents.defaultEnabled)))(each.iterator.map(_.epoch).sum)
  }
  protected def allowed(owners: Vector[String]): Boolean = preference(owners).nonEmpty
  /** [[allowed]] of each of `sets` (the owners' keys of a source each), for many sources at once: their accounts'
    * documents read together, and nothing read where no set has an owner. */
  protected def allowing(sets: Iterable[Vector[String]]): Vector[String] => Boolean = index.preferences match {
    case None => _ => true
    case Some(documents) =>
      val found = preferences(documents, sets.iterator.flatten.toVector)
      set => set.nonEmpty && set.forall(owner => found.getOrElse(owner, Preference.inherited).allows(documents.defaultEnabled))
  }
  /** Which accounts decide against the service's default, for a statement over many sources: one read of every
    * preference document, by the range of their keys, each read as a call about one source reads it
    * ([[Preference.of]]). So a document that is not what [[PreferenceDocuments]] states fails the statement
    * `stored-row`, whoever's it is: none is passed over, and none decides by a value it does not hold. */
  protected def allowance(): Allowance = index.preferences match {
    case None => Allowance.Everyone
    case Some(documents) =>
      val range = Doc("_id" -> Doc("$gte" -> Doc.text(documents.prefix), "$lt" -> Doc.text(documents.prefix + RetrievalViews.AfterKeys)))
      val marked = unit.in(documents.collection).all(Query(range).projected(RetrievalViews.PreferenceFields)).map(Stored(documents.collection, _))
        .collect { case found if Preference.of(found).allows(documents.defaultEnabled) != documents.defaultEnabled => found.id }
      if (documents.defaultEnabled) Allowance.Unless(marked) else Allowance.Only(marked)
  }
  /** The keys of the owners' preference documents, as a source's document keeps them: sorted, each once. */
  protected def ownerKeys(owners: Set[String]): Vector[String] = index.preferences.fold(Vector.empty[String]) { documents =>
    owners.toVector.map { owner =>
      val key = documents.key(owner)
      require(key.matches(Keys.Plain), "an owner's key in the preference documents is made of A-Z a-z 0-9 _ -")
      documents.prefix + key
    }.distinct.sorted
  }

  /** The store's clock at the unit's instant, in microseconds: what a lease is judged by, once a unit. */
  protected def at: Long = Doc.micros(unit.now)
  /** The source and the job of a claim that is current: nothing of what the claim was taken under has changed (epoch,
    * version, chunks, profile, eligibility, the owners' preferences), the job is the claim's (id, fence, run) and its
    * lease has not ended at the unit's instant, nor has the source expired there. A lease has ended at every instant
    * that is not before it: at its own instant the claim is no longer current and its job is due ([[due]]). */
  protected def current(claim: WorkClaim): Option[(String, SourceDoc, JobDoc)] = {
    sourceId(claim.sourceId); encodable(claim.version)
    val key = keyOf(claim.sourceId)
    source(key).flatMap(held => current(claim, held).map(taken => (key, held, taken)))
  }
  /** [[current]] over the document of the claim's source as it was read. */
  protected def current(claim: WorkClaim, held: SourceDoc): Option[JobDoc] = for {
    taken <- held.job
    if held.epoch == claim.epoch && held.target == claim.profile && held.eligible && held.version == claim.version
    if taken.id == claim.jobId && taken.epoch == claim.epoch && taken.profile == claim.profile && taken.fence == claim.fence && taken.run == claim.run
    if (!controls || taken.preference.contains(claim.preferenceEpoch)) && taken.state == JobState.Running && taken.lease.exists(_ > at)
    if held.expires.forall(_ > Moment.of(unit.now))
    if held.digest == ChunkPages.digest(claim.chunks)
    if preference(held.owners).contains(claim.preferenceEpoch)
  } yield taken
  protected def stale: RetrievalError = RetrievalError("stale-claim", "retrieval claim no longer current")
  protected def claimed(claim: WorkClaim): (String, SourceDoc, JobDoc) = current(claim).getOrElse(throw stale)
  /** The index's profile, when it is the claim's. */
  protected def executable(claim: WorkClaim): RetrievalProfile = index.profile.filter(_.id == claim.profile).getOrElse(throw RetrievalError("unavailable", "retrieval profile not executable"))

  def requireCurrent(claim: WorkClaim): Unit = { claimed(claim); () }

  protected def lease(seconds: Int): Unit = RetrievalChecks(seconds > 0 && seconds <= RetrievalUnit.MaxLeaseSeconds, "invalid", "invalid retrieval lease")
  /** An instant of the caller's clock in whole microseconds, cut and not rounded, and `more` of them beside:
    * `invalid` where 64 bits do not hold the instant's microseconds, or do not hold the sum, and nowhere else. The
    * least and the greatest microsecond that 64 bits hold are instants like any other: the seconds are multiplied in
    * more bits, since 64 do not hold that product in the least second whose microseconds they hold (`Doc.micros`
    * refuses that second whole). Nothing is added to the instant itself, which need not hold it. */
  protected def micros(instant: Instant, more: Long): Long = {
    val cut = BigInt(instant.getEpochSecond) * RetrievalViews.MicrosPerSecond + instant.getNano / RetrievalViews.NanosPerMicro
    val sum = cut + more
    if (cut.isValidLong && sum.isValidLong) sum.toLong else throw RetrievalError("invalid", "retrieval instant outside its bounds")
  }

  /** What a claim asks first, in a unit that writes and in one that only looks: `claim`'s refusals in `claim`'s order
    * (the lease; with a profile, the instant), then the read of the profile's queue, in the order of the sources'
    * ids, at this unit's state and clocks. None in an index without a profile, and where no job is due. Nothing is
    * written.
    *
    * An index without account control reads one document, the first whose job is due. An account-controlled index
    * reads the queued jobs that are due and every claimed job of the sources whose owners allow,
    * [[RetrievalViews.CandidatesPerRead]] at a time, and takes the first that is queued, or whose lease has ended, or
    * whose claim was taken under another fence of its owners' preferences than they have now: claimed jobs with a
    * running lease are as many as workers hold. */
  private[mongodb] def due(leaseSeconds: Int, now: Instant): Option[Due] = {
    lease(leaseSeconds)
    index.profile.flatMap { configured =>
      // Back-off is kept to the microsecond and `now` read to the nearest one; the source's expiry is compared exactly.
      val retry = micros(now, if (now.getNano % RetrievalViews.NanosPerMicro >= RetrievalViews.NanosPerMicro / 2) 1L else 0L)
      val expiry = Moment.of(now)
      val instant = at
      def read(found: BsonDocument): (String, SourceDoc, JobDoc) = {
        val stored = Stored(Sources, found)
        val held = SourceDoc.of(stored)
        (stored.id, held, held.job.getOrElse(throw MongoFailure.stored(Sources, "job")))
      }
      if (!controls) {
        val first = Query(queries.all(queries.due(configured.id, expiry, retry, instant, Allowance.Everyone, everyClaimed = false))).sorted(queries.byKey).hinted(queries.queueIndex)
        sources.first(first).map(read).map((key, held, job) => Due(key, held, job, 0L))
      } else {
        val clauses = queries.due(configured.id, expiry, retry, instant, allowance(), everyClaimed = true)
        var (found, beyond, more) = (Option.empty[Due], Option.empty[String], true)
        while (found.isEmpty && more) {
          val page = sources.all(Query(queries.all(clauses ++ beyond.map(key => Doc("_id" -> Doc("$gt" -> Doc.text(key)))))).sorted(queries.byKey).limited(RetrievalViews.CandidatesPerRead)
            .hinted(queries.queueIndex)).map(read)
          found = page.iterator.flatMap { (key, held, job) =>
            preference(held.owners).filter(policy => job.state == JobState.Queued || job.lease.exists(_ <= instant) || !job.preference.contains(policy)).map(Due(key, held, job, _))
          }.nextOption()
          beyond = page.lastOption.map(_._1)
          more = page.size == RetrievalViews.CandidatesPerRead
        }
        found
      }
    }
  }

  private def one(answer: Vector[BsonDocument]): Stored = answer match {
    case Vector(document) => Stored(Sources, document)
    case _ => throw new IllegalStateException("retrieval invariant: a statement of one answer answered otherwise")
  }
  /** What a facet of an answer counted: nothing where it counted no document. */
  private def counted(answer: Stored, facet: String): Long = Fields.documents(answer, facet).headOption.fold(0L)(Fields.number(_, "n").longValue)

  /** The state of the index at `now` ([[MongoRetrieval.indexState]]): one statement at this unit's state
    * ([[RetrievalQueries.state]]), with `within` as its own bound where one is given. `config` for an index without a
    * profile. Nothing is written. */
  private[mongodb] def indexState(now: Instant, within: Option[FiniteDuration]): IndexState = {
    val configured = index.profile.getOrElse(throw RetrievalError("config", IndexState.NoProfile))
    val answer = one(sources.aggregate(queries.state(configured.id, Moment.of(now), allowance()), within))
    val (found, embedded, failed) = (counted(answer, "sources"), counted(answer, "embedded"), counted(answer, "failed"))
    IndexState(found, embedded, found - embedded - failed, failed)
  }

  /** The checks of `put`, in `put`'s order, against the document `held` gives for the key of the source: `put`'s
    * refusals (`invalid`, `conflict`) are raised here, and nothing is written. */
  protected def projecting(source: SourceProjection, held: String => Option[SourceDoc]): Projecting = {
    RetrievalChecks.sourceId(source.id)
    RetrievalChecks(source.id.nonEmpty && source.version.nonEmpty && source.chunks.size <= RetrievalUnit.MaxSourceChunks && source.chunks.map(_.id).distinct.size == source.chunks.size, "invalid", "invalid source projection")
    RetrievalChecks(source.attributes.map(_.key).distinct.size == source.attributes.size, "invalid", "duplicate projection attribute")
    val expires = source.expiresAt.map(Moment.code)
    val owners = if (controls) source.owners else Set.empty[String]
    (List(source.id, source.version) ++ owners).foreach(encodable)
    val keys = ownerKeys(owners)
    val target = index.profile.fold("")(_.id)
    val key = keyOf(source.id)
    val digest = ChunkPages.digest(source.chunks)
    val old = held(key)
    old.foreach { document =>
      RetrievalChecks(document.version != source.version || document.digest == digest, "conflict", "source version reused with different retrieval content")
      RetrievalChecks(!controls || document.version != source.version || document.owners.isEmpty || document.owners == keys, "conflict", "source version reused with different indexing owners")
    }
    val changed = old.forall(document => document.version != source.version || document.target != target || document.head.isEmpty)
    (source.attributes.map(_.value.value) ++ source.audience).foreach(encodable)
    if (changed) source.chunks.foreach(chunk => (List(chunk.id, chunk.text, chunk.provenance.field) ++ chunk.provenance.pointer ++ chunk.segments).foreach(encodable))
    val projected = old.getOrElse(SourceDoc(source.version, digest, target, 0L, None, parked = false, None, eligible = true, archived = false, None, Vector.empty, Vector.empty, Vector.empty, None, None))
      .copy(eligible = source.eligible, archived = source.archived, expires = expires, owners = keys, audience = source.audience.toVector.sorted,
        attributes = source.attributes.map(attribute => SourceDoc.attribute(attribute.key.value, attribute.value.value)).sorted)
    Projecting(source, key, keys, target, digest, old, changed, projected)
  }

  /** The sources' documents read together ([[held]]) and `put`'s own checks over them ([[projecting]]). The owners'
    * preferences are read only where a head that is kept is parked, together for all of them. A publication is in
    * its source's document: what is to be attributed costs no further read. */
  def outstanding(sources: Seq[SourceProjection]): Outstanding = {
    RetrievalChecks(sources.map(_.id).distinct.size == sources.size, "invalid", "a source is asked for once")
    // A text that can name no source (beyond the bound of an id, or not encodable) has no key: `put` would refuse it,
    // so it is outstanding, and nothing is read for it.
    val keys = sources.map(source => Option.when(names(source.id))(keyOf(source.id)))
    val documents = held(keys.flatten)
    val asked = sources.map(source => try Some(projecting(source, documents.get)) catch { case _: RetrievalError => None })
    // The next projection of a parked head's version indexes it once every owner allows.
    val allows = allowing(asked.flatten.filter(one => one.kept && one.projected.parked).map(_.owners))
    val projection = sources.zip(asked).collect { case (source, found) if !found.exists(one => one.kept && !(one.projected.parked && allows(one.owners))) => source.id }
    val attribution = if (!controls) Nil else sources.zip(keys).collect { case (source, Some(key)) if documents.get(key).flatMap(_.pub).exists(_.owners.isEmpty) => source.id }
    Outstanding(projection.toSet, attribution.toSet)
  }

  /** The accepted vectors of the job `job` at the ordinals `wanted` (a run of them), by ordinal, and the keys of the
    * pages that exist among those the ordinals lie in. With `vectors`, each with its vector; without, with its
    * digest alone. */
  protected def heldAt(job: String, wanted: Range, vectors: Boolean): (Map[Int, Stored], Set[String]) = {
    val pages = (Keys.firstOf(wanted.start) to Keys.firstOf(wanted.last) by MongoRetrieval.PageVectors).map(Keys.vectorPage(job, _))
    val query = (run: Vector[String]) => if (vectors) Query(queries.keyed(run)) else Query(queries.keyed(run)).projected(Doc("held.n" -> Doc.int(1), "held.digest" -> Doc.int(1)))
    val found = runs(pages).flatMap(run => unit.in(Vectors).all(query(run))).map(Stored(Vectors, _))
    (found.flatMap(Fields.documents(_, "held")).map(held => held.int("n") -> held).filter((n, _) => wanted.contains(n)).toMap, found.map(_.id).toSet)
  }

  def accepted(claim: WorkClaim, firstOrdinal: Int, count: Int): Option[List[List[Double]]] = {
    val (_, _, taken) = claimed(claim)
    RetrievalChecks(firstOrdinal >= 0 && count > 0 && firstOrdinal.toLong + count <= claim.chunks.size, "invalid", "invalid accepted batch range")
    val wanted = firstOrdinal until firstOrdinal + count
    val (held, _) = heldAt(taken.id, wanted, vectors = true)
    Option.when(wanted.forall(held.contains))(wanted.toList.map(n => held(n).vector("v").toList.map(Singles.shown)))
  }

  /** The chunks of the pages under `keys`, each page's pieces cut to those of `ordinals` where some are given: by
    * the page's key, in the page's order. */
  private def pieces(keys: Iterable[String], ordinals: Option[Vector[Int]]): Map[String, Vector[Stored]] =
    runs(keys.toVector.distinct).flatMap { run =>
      ordinals.fold(unit.in(Chunks).all(Query(queries.keyed(run))))(wanted => unit.in(Chunks).aggregate(queries.piecesOf(run, wanted), None))
    }.map { found => val stored = Stored(Chunks, found); stored.id -> Fields.documents(stored, "pieces") }.toMap
  private def page(found: Map[String, Vector[Stored]], key: String): Vector[Stored] = found.getOrElse(key, throw MongoFailure.stored(Chunks, "_id"))
  /** Every chunk of a head, in the order of the source. */
  protected def chunksOf(head: Head): List[InputChunk] = {
    val found = pieces(head.pages, None)
    val chunks = ChunkPages.chunks(head.pages.flatMap(page(found, _)))
    if (chunks.map(_._1) != (0 until head.count).toVector) throw MongoFailure.stored(Chunks, "pieces")
    chunks.map(_._2).toList
  }
  /** The chunks at the places asked for, each a head and an ordinal of it, by the head's id and the ordinal: one
    * statement for the pages that hold them, each cut to the ordinals asked for. */
  protected def chunksAt(asked: Seq[(Head, Int)]): Map[(String, Int), InputChunk] = {
    val wanted = asked.distinct.map((head, n) => (head, n, head.pagesOf(n)))
    val found = if (wanted.isEmpty) Map.empty[String, Vector[Stored]] else pieces(wanted.flatMap(_._3), Some(wanted.map(_._2).distinct.sorted.toVector))
    wanted.map { (head, n, keys) =>
      ChunkPages.chunks(keys.flatMap(page(found, _)).filter(_.int("n") == n)) match {
        case Vector((_, chunk)) => (head.id, n) -> chunk
        case _ => throw MongoFailure.stored(Chunks, "pieces")
      }
    }.toMap
  }

  /** The checks of a query's principals, time and filters that precede every read, and its scope as the statements
    * take it. */
  private def scopeOf(query: RetrievalQuery): Scope = {
    Principals.check(query.principals)
    val now = Moment.code(query.now)
    query.principals.values.foreach(encodable)
    query.filters.foreach { case AttributeFilter.Equal(_, value) => encodable(value.value) }
    Scope(query.principals.values.toVector.sorted, query.filters.map { case AttributeFilter.Equal(key, value) => SourceDoc.attribute(key.value, value.value) }.distinct.sorted, query.includeArchived, now)
  }

  def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
    Principals.check(query.principals)
    RetrievalChecks(query.text.length <= RetrievalUnit.MaxQueryLength && query.offset >= 0 && query.limit >= 1 && query.filters.size <= RetrievalUnit.MaxFilters, "invalid", "invalid retrieval query")
    val semantic = query.mode != RetrievalMode.Lexical
    RetrievalChecks(!semantic || query.offset < index.rankingLimit(query.mode), "invalid", "offset exceeds candidate ranking window")
    val scope = scopeOf(query)
    // As the in-memory index: NUL is no part of a text a query holds, and is met after the checks of the mode.
    def words: Vector[String] = {
      RetrievalChecks(!query.text.contains('\u0000'), "invalid", "invalid retrieval query")
      Words.of(query.text).distinct
    }
    if (!semantic) {
      val needles = words
      // A text without a word matches no chunk; an empty text matches every chunk, with score 0.
      if (query.text.nonEmpty && needles.isEmpty) RetrievalPage(Nil, 0L, CountScope.ExactMatches, None, 0L) else lexical(scope, needles, query.offset, query.limit)
    } else {
      val configured = index.profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      val wanted = Singles.of(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)), configured.space.dimensions)
      val needles = words
      ranked(scope, configured, wanted, if (query.mode == RetrievalMode.Hybrid) needles else Vector.empty, query)
    }
  }

  /** A query by words: the heads in scope, in an account-controlled index those whose owners each allow, with a chunk
    * that holds every word of `words` (every head with a chunk for no word), each by its best chunk. An index without
    * account control reads the chunks that were indexed, which for a parked head are those of the head before it; an
    * account-controlled index reads the head's own, parked or not. */
  private def lexical(scope: Scope, words: Vector[String], offset: Int, limit: Int): RetrievalPage = {
    val head = if (controls) "head" else "indexed"
    val filter = queries.all(queries.scope(scope) ++ queries.allowed("owners", allowance()) :+ Doc(s"$head.count" -> Doc("$gt" -> Doc.int(0))))
    val (total, found) =
      if (words.isEmpty) (sources.count(filter, None),
        sources.all(Query(filter).sorted(queries.byKey).projected(queries.lexicalHit(head)).skipping(offset).limited(limit)).map(hit => (Stored(Sources, hit), 0, 0.0)))
      else {
        val answer = one(sources.aggregate(queries.lexical(filter, head, words, offset, limit), None))
        (counted(answer, "total"), Fields.documents(answer, "page").map { hit => val best = hit.nested("best"); (hit, best.int("n"), Fields.number(best, "score").doubleValue) })
      }
    val hits = found.map((hit, n, score) => (hit, Head.of(hit.nested(head)), n, score))
    val chunks = chunksAt(hits.map((_, read, n, _) => (read, n)))
    RetrievalPage(hits.toList.map((hit, read, n, score) => RetrievalHit(idOf(hit.id), hit.text("version"), hit.nested("head").text("id"), None, None, chunks((read.id, n)), score)),
      total, CountScope.ExactMatches, None, 0L)
  }

  /** A candidate of a semantic or hybrid query: a chunk of a publication, with its score by words and its distance.
    * `id` orders candidates by their sources, then by their chunks' places: the source's key, a space, which is
    * before every letter of a key, and the ordinal in as many digits as the greatest has. */
  private final case class Candidate(entity: String, n: Int, generation: String, version: String, space: String, chunks: Head, lexical: Double, distance: Double) {
    val id: String = entity + " " + "0" * (RetrievalViews.OrdinalDigits - n.toString.length) + n
  }
  /** A semantic or a hybrid query, over the publications under the index's profile of the sources in scope, in an
    * account-controlled index those whose own owners each allow. `words`: the words of a hybrid query's text.
    *
    * The semantic leg keeps the nearest `candidatesPerLeg` sources, each by its nearest chunk; a hybrid query whose
    * text has words adds the `candidatesPerLeg` chunks that match the text best. Both are ranked by `Fusion.rank`,
    * the port's own arithmetic. `pending` counts the sources in scope whose head (in an account-controlled index:
    * whose owners each allow) has no such publication of its own version. */
  private def ranked(scope: Scope, configured: RetrievalProfile, wanted: Array[Float], words: Vector[String], query: RetrievalQuery): RetrievalPage = {
    val allowance = this.allowance()
    val pending = sources.count(queries.pending(scope, configured.id, allowance), None)
    val served = queries.all(queries.scope(scope) ++ queries.served(configured.id, allowance))
    def candidate(found: BsonDocument, chunk: String, lexical: Stored => Double, distance: Stored => Double): Candidate = {
      val stored = Stored(Sources, found)
      val (published, best) = (stored.nested("pub"), stored.nested(chunk))
      Candidate(stored.id.substring(index.ns.length + 1), best.int("n"), published.text("id"), published.text("version"), published.text("space"), Head.of(published.nested("chunks")),
        lexical(stored), distance(stored))
    }
    def only(stored: Stored, joined: String, field: String): Double = Fields.documents(stored, joined) match {
      case Vector(found) => Fields.number(found, field).doubleValue
      case _ => throw MongoFailure.stored(Sources, joined)
    }
    val nearest = sources.aggregate(queries.nearest(served, wanted, index.candidatesPerLeg, words), None)
      .map(candidate(_, "best", stored => if (words.isEmpty) 0.0 else only(stored, "lexical", "score"), stored => Fields.number(stored.nested("best"), "d").doubleValue))
    val matching = if (words.isEmpty) Vector.empty[Candidate] else sources.aggregate(queries.matching(served, wanted, index.candidatesPerLeg, words), None)
      .map(candidate(_, "found", stored => Fields.number(stored.nested("found"), "score").doubleValue, stored => only(stored, "vector", "d")))
    val candidates = (nearest ++ matching).distinctBy(_.id)
    val byKey = candidates.map(found => (found.entity, found.n) -> found).toMap
    val ranked = Fusion.rank(candidates.toList.map(found => Fusion.Candidate(found.entity, found.n, found.lexical.toLong, found.distance)), query.mode)
    val page = ranked.drop(query.offset).take(query.limit).map(found => byKey(found.candidate.key) -> found.score)
    val chunks = chunksAt(page.map((found, _) => (found.chunks, found.n)))
    RetrievalPage(page.map((found, score) => RetrievalHit(Keys.text(found.entity), found.version, found.generation, Some(configured.id), Some(found.space), chunks((found.chunks.id, found.n)), score)),
      ranked.size.toLong, CountScope.CandidateWindow, Some(index.rankingLimit(query.mode)), pending)
  }

  def visible(query: RetrievalQuery, id: String): Boolean = visibleSource(query, id, None)
  def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = visibleSource(query, hit.id, Some(hit))
  private def visibleSource(query: RetrievalQuery, id: String, hit: Option[RetrievalHit]): Boolean = {
    val scope = scopeOf(query)
    def scoped(found: SourceDoc => Boolean): Boolean = {
      sourceId(id)
      source(keyOf(id)).filter(scope.holds).exists(found)
    }
    def pinned(): Unit = hit.foreach(named => encodable(named.version))
    if (!controls) scoped(_ => true)
    else if (query.mode == RetrievalMode.Lexical) {
      pinned()
      scoped(held => allowed(held.owners) && hit.forall(named => held.version == named.version && held.head.exists(_.id == named.generation)))
    } else index.profile.exists { configured =>
      pinned()
      scoped(_.pub.exists(published => published.profile == configured.id && allowed(published.owners) && hit.forall(named => published.id == named.generation && published.version == named.version)))
    }
  }
}
private[mongodb] object RetrievalViews {
  /** The keys one statement names at the most, and the letters of those keys: a source's key has up to 11 436 (a
    * namespace of 384 bytes and an id of 8 192, in base64url form, and the `/` between them). */
  val KeysPerStatement = 1000
  val KeyBytesPerStatement: Long = 4L * 1024 * 1024
  /** The candidates an account-controlled index reads of the queue at a time. */
  val CandidatesPerRead = 16
  /** The character after every character of an account's key in the preference documents (`z` is the greatest). */
  val AfterKeys = "{"
  /** What a preference document is read for. */
  val PreferenceFields: BsonDocument = Doc("choice" -> Doc.int(1), "override" -> Doc.int(1), "epoch" -> Doc.int(1))
  /** The digits of the greatest ordinal of a chunk: a source has at most `RetrievalUnit.MaxSourceChunks`. */
  val OrdinalDigits: Int = (RetrievalUnit.MaxSourceChunks - 1).toString.length
  val NanosPerMicro = 1000
  val MicrosPerSecond = 1000000L
}

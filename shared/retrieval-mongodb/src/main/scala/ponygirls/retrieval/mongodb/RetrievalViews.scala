package ponygirls.retrieval.mongodb

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import org.bson.{BsonBinary, BsonDocument}
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Reads, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexPlan, LexicalRule, Predicate, Term}
import scala.collection.mutable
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
  override def admissionAccounts(after: Option[String], limit: Int): AdmissionPage[String] = AdmissionRead.accounts(unit, index.ns, after, limit)
  override def admissionMemberships(after: Option[AdmissionEdge], limit: Int): AdmissionPage[AdmissionEdge] =
    AdmissionRead.memberships(unit, index.ns, after, limit)

  private def requiresManifest(): Nothing = throw RetrievalError("config", "operation requires Manifest retrieval layout")
  override def incarnation(id: String): Incarnation = requiresManifest()
  override def manifestHead(id: String): Option[ManifestHead] = requiresManifest()
  override def stageStatus(token: StageToken): StageStatus = requiresManifest()
  override def collectionCheckpoint: Long = requiresManifest()
  override def collectionBacklog: CollectionBacklog = requiresManifest()
  override def manifestRecords(after: Option[String], limit: Int): List[ManifestRecord] = requiresManifest()
  override def manifestPieces(id: String, pin: ManifestPin, first: Int, count: Int): Vector[ManifestPiece] = requiresManifest()

  override def publishedVectors(id: String, pin: ManifestPin, first: Int, count: Int, deadline: ReadDeadline)(proof: HeldProof): PublishedVectors = requiresManifest()

  // The runner observes the same snapshot commands and replies as a serving read.
  private[mongodb] def rankAggregate(from: Reads, rows: Seq[BsonDocument], within: Option[FiniteDuration]): Vector[BsonDocument] =
    from.aggregate(rows, within)
  private[mongodb] def measureSeekRestriction: Boolean = false

  private[mongodb] def rankingInput(scope: RetrievalScope, time: ReadDeadline.Running): RankingInput = new RankingScan(index, unit, this, scope, time)
  def rank(request: RankRequest, vector: Option[List[Double]]): Ranked = new RetrievalRanking(index, this).rank(request, vector)
  def members[A](request: MembersRequest, initial: A)(append: (A, MemberRef) => A): A =
    new RetrievalRanking(index, this).members(request, initial)(append)

  import MongoRetrieval.{Chunks, Sources, Vectors}
  protected val queries: RetrievalQueries = index.queries
  protected val controls: Boolean = index.controlsIndexing
  private def sources: Reads = unit.in(Sources)
  private[mongodb] def checkRule(): Boolean = MongoRetrieval.checkRule(unit, index.namespace, index.ns)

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
  private[mongodb] def runs(keys: Iterable[String]): Vector[Vector[String]] = {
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
  protected def allowance(): Allowance = allowance(None)
  private[mongodb] def allowance(budget: Option[SearchBudget]): Allowance = index.preferences match {
    case None => Allowance.Everyone
    case Some(documents) =>
      val marked = Vector.newBuilder[String]
      foreachPreference(documents, budget, () => None) { (id, policy) =>
        if (policy.allows(documents.defaultEnabled) != documents.defaultEnabled) marked += id
      }
      if (documents.defaultEnabled) Allowance.Unless(marked.result()) else Allowance.Only(marked.result())
  }
  private[mongodb] def foreachPreference(documents: PreferenceDocuments, budget: Option[SearchBudget], within: () => Option[FiniteDuration])(each: (String, Preference) => Unit): Unit = {
    val range = Doc("_id" -> Doc("$gte" -> Doc.text(documents.prefix), "$lt" -> Doc.text(documents.prefix + RetrievalViews.AfterKeys)))
    val rows = unit.in(documents.collection)
    val fields = RetrievalViews.PreferenceFields
    budget.foreach(_.admit(rows, Seq(Doc("$match" -> range), Doc("$project" -> fields)), None))
    rows.foreach(Query(range).projected(fields).copy(within = within())) { raw =>
      val found = Stored(documents.collection, raw)
      each(found.id, Preference.of(found))
    }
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

  def requireCurrent(claim: WorkClaim): Unit = { checkRule(); claimed(claim); () }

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
    checkRule()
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
    checkRule()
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
    val pairs = ProjectionAttribute.canonical(source.attributes)
    source.admissionOwner.foreach(SourceAdmission.checkKey)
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
    source.audience.foreach(encodable)
    if (changed) source.chunks.foreach(chunk => (List(chunk.id, chunk.text, chunk.provenance.field) ++ chunk.provenance.pointer ++ chunk.segments).foreach(encodable))
    val projected = old.getOrElse(SourceDoc(source.version, digest, target, 0L, None, parked = false, None, eligible = true, archived = false, None, Vector.empty, Vector.empty, Vector.empty, None, None, None, ""))
      .copy(eligible = source.eligible, archived = source.archived, expires = expires, owners = keys, audience = source.audience.toVector.sorted,
        attributes = pairs, admissionOwner = source.admissionOwner.map(keyOf))
    Projecting(source, key, keys, target, digest, old, changed, projected)
  }

  def values(query: ValuesQuery): List[ValueCount] = new RetrievalValues(index, unit, this).values(query)
  def facets(query: FacetsQuery): List[FacetValueCount] = new RetrievalValues(index, unit, this).facets(query)

  /** The sources' documents read together ([[held]]) and `put`'s own checks over them ([[projecting]]). The owners'
    * preferences are read only where a head that is kept is parked, together for all of them. A publication is in
    * its source's document: what is to be attributed costs no further read. */
  def outstanding(sources: Seq[SourceProjection]): Outstanding = {
    checkRule()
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
    checkRule()
    val (_, _, taken) = claimed(claim)
    RetrievalChecks(firstOrdinal >= 0 && count > 0 && firstOrdinal.toLong + count <= claim.chunks.size, "invalid", "invalid accepted batch range")
    val wanted = firstOrdinal until firstOrdinal + count
    val (held, _) = heldAt(taken.id, wanted, vectors = true)
    Option.when(wanted.forall(held.contains))(wanted.toList.map(n => held(n).vector("v").toList.map(Singles.shown)))
  }

  private def page(found: Map[String, Vector[Stored]], key: String): Vector[Stored] = found.getOrElse(key, throw MongoFailure.stored(Chunks, "_id"))
  /** Every chunk of a head, in the order of the source. */
  protected def chunksOf(head: Head): List[InputChunk] = {
    val found = runs(head.pages).flatMap(run => unit.in(Chunks).all(Query(queries.keyed(run)))).map { raw =>
      val stored = Stored(Chunks, raw)
      stored.id -> Fields.documents(stored, "pieces")
    }.toMap
    val chunks = ChunkPages.chunks(head.pages.flatMap(page(found, _)))
    if (chunks.map(_._1) != (0 until head.count).toVector) throw MongoFailure.stored(Chunks, "pieces")
    chunks.map(_._2).toList
  }

  private final case class Ref(source: String, n: Int) {
    // The common namespace prefix preserves the encoded source order and avoids copying long ids per chunk.
    def key: (String, Int) = (source, n)
  }

  /** A batch's references are resolved in the same snapshot as its candidate selection. Do not fetch a body's
    * text or raw segments to evaluate its plan, nor its analysis again to render the selected hit. */
  private def withPieces[A](asked: Vector[(Ref, Head)], analysis: Boolean, budget: SearchBudget)(read: (Ref, Vector[Stored]) => A): Vector[A] = {
    val wanted = asked.map { (ref, head) =>
      if (ref.n < 0 || ref.n >= head.count) throw MongoFailure.stored(Chunks, "n")
      (ref, head.pagesOf(ref.n))
    }
    val pages = wanted.flatMap((ref, keys) => keys.map(_ -> ref.n)).groupMap(_._1)(_._2).toVector
    val found = pages.grouped(RetrievalViews.SearchPagesPerRead).flatMap { run =>
      budget.fetch(unit.in(Chunks), queries.piecesOf(run, analysis), None).map { raw =>
        val stored = Stored(Chunks, raw)
        stored.id -> Fields.documents(stored, "pieces").groupBy(_.int("n"))
      }
    }.toMap
    wanted.map { (ref, keys) =>
      val pieces = keys.flatMap(key => found.getOrElse(key, throw MongoFailure.stored(Chunks, "_id")).getOrElse(ref.n, Vector.empty))
      read(ref, pieces)
    }
  }

  private def scopeOf(scope: RetrievalScope, commandBytes: Option[Int]): RetrievalScopePlan =
    new RetrievalScopePlan(queries, index.ns, scope, commandBytes, unit, () => None)

  /** Seek pages of identities, not payload. The continuation is independent of whether the local predicates match. */
  private def keysIn(scope: RetrievalScopePlan, clauses: Seq[BsonDocument], budget: SearchBudget): Iterator[Vector[String]] = {
    import RetrievalScopePlan.keep
    Iterator.unfold(Option.empty[String]) { after =>
      val seek = after.map(key => Doc("_id" -> Doc("$gt" -> Doc.text(key))))
      val rows = scope.pipeline(clauses ++ seek) ++ Vector(keep("_id"), Doc("$sort" -> queries.byKey),
        Doc("$limit" -> Doc.int(RetrievalViews.ScopeKeysPerRead)))
      val page = budget.fetch(sources, rows, None).map(Stored(Sources, _).id)
      page.lastOption.map(key => (page, Some(key)))
    }
  }

  private case class LocalSelection(fields: Vector[String], accepts: Stored => Boolean)
  private final class Selection(scope: RetrievalScopePlan, clauses: Seq[BsonDocument], local: Option[LocalSelection], budget: SearchBudget) {
    import RetrievalScopePlan.matching
    val scans: Boolean = scope.local || local.nonEmpty
    def batches: Iterator[Seq[BsonDocument]] = {
      if (!scans) Iterator.single(scope.pipeline(clauses))
      else keysIn(scope, clauses, budget).flatMap { keys =>
        val admitted = Vector.newBuilder[String]
        val fields = (scope.localFields ++ local.toVector.flatMap(_.fields)).distinct
        val selected = queries.keyed(keys)
        val projection = Doc(fields.map(_ -> Doc.int(1))*)
        budget.admit(sources, Vector(matching(selected), Doc("$project" -> projection)), None)
        sources.foreach(Query(selected).projected(projection)) { raw =>
          val stored = Stored(Sources, raw)
          if (scope.accepts(stored) && local.forall(_.accepts(stored))) admitted += stored.id
        }
        val batch = admitted.result()
        Option.when(batch.nonEmpty)(Vector(matching(queries.keyed(batch))))
      }
    }
  }

  private def allowedSelection(scope: RetrievalScopePlan, clauses: Vector[BsonDocument], field: String, allowance: Allowance, budget: SearchBudget): Selection = {
    if (allowance.embedded) new Selection(scope, clauses ++ queries.allowed(field, allowance), None, budget)
    else if (field == "owners") new Selection(scope, clauses, Some(LocalSelection(Vector("owners"), row => allowance.allows(row.texts("owners")))), budget)
    else new Selection(scope, clauses, Some(LocalSelection(Vector("pub.owners"), row => allowance.allows(row.nested("pub").texts("owners")))), budget)
  }

  def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
    checkRule()
    RetrievalChecks(query.text.length <= RetrievalUnit.MaxQueryLength && query.offset >= 0 && query.limit >= 1, "invalid", "invalid retrieval query")
    val semantic = query.mode != RetrievalMode.Lexical
    RetrievalChecks(!semantic || query.offset < index.rankingLimit(query.mode), "invalid", "offset exceeds candidate ranking window")
    val scope = scopeOf(query.scope, None)
    def checkText(): Unit = RetrievalChecks(!query.text.contains('\u0000'), "invalid", "invalid retrieval query")
    val budget = new SearchBudget(index.searchLimits)
    if (!semantic) {
      checkText()
      lexical(scope, LexicalRule.compileWeb(query.text), query, budget)
    } else {
      val configured = index.profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      val wanted = Singles.of(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)), configured.space.dimensions)
      checkText()
      val plan = Option.when(query.mode == RetrievalMode.Hybrid)(LexicalRule.compileWeb(query.text))
      ranked(scope, configured, wanted, plan, query, budget)
    }
  }

  /** Only keys necessary for a positive item, common to all its spellings, can narrow that item's candidates.
    * An empty clause prefilter permits all chunks. In the hybrid word leg, clauses without positives cannot earn
    * credit and do not need an independent probe. */
  private def requiredKeys(plan: LexPlan, positiveOnly: Boolean): Vector[Vector[BsonBinary]] = plan.predicate match {
    case Predicate.AnyOf(clauses) =>
      val digests = mutable.Map.empty[Term, BsonBinary]
      clauses.filter(c => !positiveOnly || c.positive.nonEmpty).map { clause =>
        clause.positive.flatMap { item =>
          val terms = item.spellings.map(_.terms.toSet).reduce(_ intersect _)
          terms.toVector.sorted.map(term => digests.getOrElseUpdate(term, new BsonBinary(term.prefilterKey)))
        }.distinct
      }
    case _ => Vector.empty
  }
  private def references(selection: Selection, path: String, words: Vector[Vector[BsonBinary]], budget: SearchBudget): Vector[Ref] = {
    var count = 0L
    selection.batches.flatMap { selected =>
      val rows = queries.wordCandidates(selected, path, words, budget.probe)
      budget.fetch(sources, rows, Some(Doc("$size" -> Doc.text("$ordinals"))))
    }.flatMap { raw =>
      val stored = Stored(Sources, raw)
      val id = stored.id
      val ordinals = Fields.ints(stored, "ordinals")
      count += ordinals.size
      budget.check(count)
      ordinals.map(Ref(id, _))
    }.toVector.sortBy(_.key)
  }
  private def metadata(refs: Vector[Ref], path: String, budget: SearchBudget): Map[String, Stored] = {
    val projection = if (path == "pub.chunks") Doc("pub.chunks" -> Doc.int(1), "pub.id" -> Doc.int(1), "pub.job" -> Doc.int(1),
      "pub.version" -> Doc.int(1), "pub.space" -> Doc.int(1))
      else if (path == "head") Doc("head" -> Doc.int(1), "version" -> Doc.int(1))
      else Doc("indexed" -> Doc.int(1), "head.id" -> Doc.int(1), "version" -> Doc.int(1))
    runs(refs.map(_.source).distinct).flatMap { keys =>
      val rows = Seq(Doc("$match" -> queries.keyed(keys)), Doc("$project" -> projection))
      budget.fetch(sources, rows, None).map { raw =>
        val stored = Stored(Sources, raw)
        stored.id -> stored
      }
    }.toMap
  }
  private def chunkHead(stored: Stored, path: String): Head =
    Head.of(if (path == "pub.chunks") stored.nested("pub").nested("chunks") else stored.nested(path))
  private def inspect[A](refs: Vector[Ref], path: String, analysis: Boolean, budget: SearchBudget)(read: (Ref, Stored, Vector[Stored]) => A): Vector[A] =
    refs.grouped(RetrievalViews.SearchChunksPerRead).flatMap { batch =>
      val found = metadata(batch, path, budget)
      def document(ref: Ref): Stored = found.getOrElse(ref.source, throw MongoFailure.stored(Sources, "_id"))
      val heads = found.map((key, stored) => key -> chunkHead(stored, path))
      withPieces(batch.map(ref => ref -> heads(ref.source)), analysis, budget)((ref, pieces) => read(ref, document(ref), pieces))
    }.toVector
  private def evaluate(refs: Vector[Ref], path: String, plan: LexPlan, budget: SearchBudget): Vector[(Ref, Option[Long])] =
    inspect(refs, path, analysis = true, budget) { (ref, _, pieces) =>
      val doc = LexicalPages.analysis(LexicalPages.slices(pieces.iterator, LexicalPages.Analysis))
      ref -> LexicalRule.evaluate(plan, doc)
    }
  private def delivered(ranks: Vector[(Ref, Double)], path: String, profile: Option[String], budget: SearchBudget): List[RetrievalHit] = {
    val scores = ranks.toMap
    inspect(ranks.map(_._1), path, analysis = false, budget) { (ref, stored, pieces) =>
      val chunk = ChunkPages.chunks(pieces) match {
        case Vector((n, found)) if n == ref.n => found
        case _ => throw MongoFailure.stored(Chunks, "pieces")
      }
      val (version, generation, space) = if (path == "pub.chunks") {
        val pub = stored.nested("pub")
        (pub.text("version"), pub.text("id"), Some(pub.text("space")))
      } else (stored.text("version"), stored.nested("head").text("id"), None)
      RetrievalHit(idOf(ref.source), version, generation, profile, space, chunk, scores(ref))
    }.toList
  }

  private def lexical(scope: RetrievalScopePlan, plan: LexPlan, query: RetrievalQuery, budget: SearchBudget): RetrievalPage = {
    val head = if (controls) "head" else "indexed"
    val selection = allowedSelection(scope, Vector(Doc(s"$head.count" -> Doc("$gt" -> Doc.int(0)))), "owners", allowance(Some(budget)), budget)
    val found = plan.predicate match {
      case Predicate.NoChunks => Vector.empty
      case _ =>
        val refs = references(selection, head, requiredKeys(plan, positiveOnly = false), budget)
        evaluate(refs, head, plan, budget).flatMap((ref, score) => score.map(ref -> _)).groupBy(_._1.source).valuesIterator
          .map(_.minBy((ref, score) => (-score, ref.n))).toVector.sortBy((ref, score) => (-score, ref.key))
    }
    val selected = found.slice(query.offset, (query.offset.toLong + query.limit).min(Int.MaxValue).toInt).map((ref, credit) => ref -> credit.toDouble)
    RetrievalPage(delivered(selected, head, None, budget), found.size.toLong, CountScope.ExactMatches, None, 0L)
  }

  /** Distances for the word-only finalists, through the same expression as the semantic leg. */
  private def distances(refs: Vector[Ref], wanted: Array[Float], budget: SearchBudget): Map[Ref, Double] =
    refs.grouped(RetrievalViews.SearchChunksPerRead).flatMap { batch =>
      val found = metadata(batch, "pub.chunks", budget)
      val pages = batch.map(ref => ref -> Keys.vectorPage(found(ref.source).nested("pub").text("job"), Keys.firstOf(ref.n)))
      val ordinals = batch.map(_.n).distinct
      val distances = budget.fetch(unit.in(Vectors), queries.distances(pages.map(_._2).distinct, ordinals, wanted), None).map { raw =>
        val stored = Stored(Vectors, raw)
        (stored.id, stored.int("n")) -> Fields.number(stored, "d").doubleValue
      }.toMap
      pages.map((ref, page) => ref -> distances.getOrElse((page, ref.n), throw MongoFailure.stored(Vectors, "held")))
    }.toMap

  private def ranked(scope: RetrievalScopePlan, configured: RetrievalProfile, wanted: Array[Float], plan: Option[LexPlan], query: RetrievalQuery, budget: SearchBudget): RetrievalPage = {
    val allowance = this.allowance(Some(budget))
    val counted = Doc("$count" -> Doc.text("n"))
    val pendingSelection = if (allowance.embedded) new Selection(scope, Vector(queries.pending(configured.id, allowance)), None, budget)
      else new Selection(scope, Vector.empty, Some(LocalSelection(Vector("owners", "version", "pub"), row =>
        allowance.allows(row.texts("owners")) && !Fields.nested(row, "pub").exists(pub =>
          pub.text("version") == row.text("version") && pub.text("profile") == configured.id && allowance.allows(pub.texts("owners"))))), budget)
    val pending = pendingSelection.batches.flatMap { selected =>
      sources.aggregate(selected :+ counted, None).map(raw => Fields.number(Stored(Sources, raw), "n").longValue)
    }.sum
    val served = allowedSelection(scope, queries.served(configured.id, Allowance.Everyone), "pub.owners", allowance, budget)
    val windowSize = index.candidatesPerLeg.min(budget.probe)
    def candidate(raw: BsonDocument): (Ref, Double) = {
      val stored = Stored(Sources, raw)
      val best = stored.nested("best")
      Ref(stored.id, best.int("n")) -> Fields.number(best, "d").doubleValue
    }
    val nearest = if (!served.scans) {
      val rows = queries.nearestWindow(queries.nearest(served.batches.next(), wanted), windowSize)
      budget.fetch(sources, rows, Some(Doc.int(1))).map(candidate).toMap
    } else {
      val order = Ordering.by[(Ref, Double), (Double, (String, Int))]((ref, distance) => (distance, ref.key))
      val top = mutable.PriorityQueue.empty[(Ref, Double)](using order)
      served.batches.foreach { selected =>
        budget.fetch(sources, queries.nearest(selected, wanted), None).iterator.map(candidate).foreach { one =>
          top.enqueue(one)
          if (top.size > windowSize) top.dequeue()
        }
      }
      budget.check(top.size)
      top.iterator.toMap
    }
    val (matching, credits) = plan.fold((Vector.empty[Ref], Map.empty[Ref, Long])) { compiled =>
      val clauses = requiredKeys(compiled, positiveOnly = true)
      val words = if (clauses.isEmpty) Vector.empty else references(served, "pub.chunks", clauses, budget)
      val checked = (words ++ nearest.keys).distinct.sortBy(_.key)
      budget.check(checked.size)
      val scores = evaluate(checked, "pub.chunks", compiled, budget).collect { case (ref, Some(score)) if score > 0L => ref -> score }.toMap
      val window = words.filter(scores.contains).sortBy(ref => (-scores(ref), ref.key)).take(index.candidatesPerLeg)
      (window, scores)
    }
    val extras = distances(matching.filterNot(nearest.contains), wanted, budget)
    val union = nearest ++ extras
    val refs = union.keysIterator.map(ref => ref.key -> ref).toMap
    val ranked = Fusion.rank(union.iterator.map { (ref, distance) =>
      val (source, n) = ref.key
      Fusion.Candidate(source, n, credits.getOrElse(ref, 0L), distance)
    }.toList, query.mode)
    val page = ranked.drop(query.offset).take(query.limit).map(found => refs(found.candidate.key) -> found.score).toVector
    RetrievalPage(delivered(page, "pub.chunks", Some(configured.id), budget), ranked.size.toLong, CountScope.CandidateWindow, Some(index.rankingLimit(query.mode)), pending)
  }

  def visible(query: RetrievalQuery, id: String): Boolean = visibleSource(query, id, None)
  def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = visibleSource(query, hit.id, Some(hit))
  private def visibleSource(query: RetrievalQuery, id: String, hit: Option[RetrievalHit]): Boolean = {
    val scope = scopeOf(query.scope, Some(index.searchLimits.scopeCommandBytes))
    checkRule()
    def scoped(found: SourceDoc => Boolean): Boolean = {
      sourceId(id)
      val key = keyOf(id)
      val selected = sources.aggregate(scope.pipeline(Vector(queries.keyed(Vector(key)))) :+ RetrievalScopePlan.keep(("_id" +: scope.localFields)*), None)
      selected.exists(raw => scope.accepts(Stored(Sources, raw))) && source(key).exists(found)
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
  val ScopeKeysPerRead = 128
  val SearchChunksPerRead = 256
  val SearchPagesPerRead = 8
  val NanosPerMicro = 1000
  val MicrosPerSecond = 1000000L
}

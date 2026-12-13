package ponygirls.retrieval.clickhouse

import io.circe.Json
import java.math.{MathContext, RoundingMode}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Record, RequestLimits, Row, SnapshotQuery, SnapshotTable, StagedRow, StagedTable, StagedValue, WriteView}
import ponygirls.retrieval.*
import ManifestWire.given
import ponygirls.retrieval.lexical.{LexicalRule, Predicate, TermPlan}
import scala.concurrent.duration.FiniteDuration

/** Single-precision vectors, as the index keeps them. */
private[clickhouse] object Singles {
  /** Decimal digits that tell any two single-precision numbers apart. */
  private val Digits = 9
  /** The vector as it is stored: each component the single-precision number nearest to its decimal form. `invalid`
    * unless it has `dimensions` finite components, not all zero. */
  def of(vector: List[Double], dimensions: Int): Vector[Float] = {
    Vectors.validate(vector, dimensions)
    vector.iterator.map(component => java.lang.Float.parseFloat(component.toString)).toVector
  }
  /** A stored component as the port returns it: the shortest decimal that names the single-precision number. */
  def shown(single: Float): Double =
    if (single == 0.0f) single.toDouble
    else {
      val exact = new java.math.BigDecimal(single.toDouble)
      (1 to Digits).iterator.map(digits => exact.round(new MathContext(digits, RoundingMode.HALF_EVEN))).find(_.floatValue == single).get.doubleValue
    }
}

/** A projection as `put` finds it once it passed `put`'s checks and before anything is written: the key of the
  * source's rows, the keys of its owners, the profile it targets and the name of its chunks; the row the index holds
  * (`old`); whether the projection starts a new head (`changed`); and that row with the projection's scope and owners
  * in place of its own (`projected`), a row without a head where the index holds none. */
private[clickhouse] final case class Projecting(source: SourceProjection, key: String, owners: Vector[String], target: String, digest: String, old: Option[SourceRow],
  changed: Boolean, projected: SourceRow) {
  /** The projection keeps the head and every value of its row. A head that is kept and parked is still written when
    * its owners have come to allow indexing. */
  def kept: Boolean = !changed && old.contains(projected)
  /** The projection keeps the head and changes what the row of the queue of the head's job is made of: whether the
    * source is eligible, its expiry, its owners ([[DueRow]]). Only in an index with a profile (`profiled`): no other
    * has a job of its own. */
  def requeues(profiled: Boolean): Boolean =
    profiled && !changed && old.exists(row => row.eligible != projected.eligible || row.expires != projected.expires || row.owners != projected.owners)
}

/** The calls of the index that write nothing, over a view of the engine that reads: one state for all of them, the
  * state at the head the view's unit opened at. */
private[clickhouse] class RetrievalViews(index: ClickHouseRetrieval, view: ReadView) extends RetrievalReads {
  override def layout: RetrievalLayout = index.layout
  override def admissionAccounts(after: Option[String], limit: Int): AdmissionPage[String] =
    AdmissionRead.accounts(view, statements.prefix, after, limit)
  override def admissionMemberships(after: Option[AdmissionEdge], limit: Int): AdmissionPage[AdmissionEdge] =
    AdmissionRead.memberships(view, statements.prefix, after, limit)
  protected lazy val manifestState = new ManifestState(index, view)
  protected def manifestLayout(): Unit = {
    RetrievalChecks(index.manifest, "config", "operation requires the Manifest layout")
    checkRule()
  }
  protected def directLayout(): Unit = RetrievalChecks(!index.manifest, "config", "operation requires the Direct layout")
  override def incarnation(id: String): Incarnation = { manifestLayout(); manifestState.fence(id) }
  override def manifestHead(id: String): Option[ManifestHead] = { manifestLayout(); manifestState.current(id) }
  override def stageStatus(token: StageToken): StageStatus = { manifestLayout(); manifestState.status(token) }
  override def collectionCheckpoint: Long = { manifestLayout(); manifestState.checkpoint }
  override def collectionBacklog: CollectionBacklog = { manifestLayout(); manifestState.backlog }
  override def manifestRecords(after: Option[String], limit: Int): List[ManifestRecord] = { manifestLayout(); manifestState.records(after, limit) }
  override def publishedVectors(id: String, pin: ManifestPin, first: Int, count: Int, deadline: ReadDeadline)(proof: HeldProof): PublishedVectors = {
    RetrievalChecks(index.manifest, "config", "operation requires the Manifest layout")
    val read = new RankRead(view, deadline, index.rankReadLimits)
    read.bounded {
      val budget = (view.maxAnswerBytes.min(ManifestWire.PublishedVectorBytes) - ManifestWire.HeldReplyFraming).min(read.frameBytes)
      ManifestWire.requireRoom(budget >= 0L)
      checkSelectionRule(read.select[Boolean], statements.ruleBinding)
      manifestState.published(id, pin, first, count, read, proof, budget)
    }
  }
  override def manifestPieces(id: String, pin: ManifestPin, first: Int, count: Int): Vector[ManifestPiece] = {
    manifestLayout(); manifestState.sample(id, pin, first, count)
  }

  def rank(request: RankRequest, vector: Option[List[Double]]): Ranked = {
    val read = new RankRead(view, request.deadline, index.rankReadLimits)
    read.bounded {
      val limit = RankRequest.rankingLimit(request.mode, index.candidatesPerLeg)
      request.checkWithRestriction(limit)
      val lexical = request.mode == RetrievalMode.Lexical
      val checked = Scope.checked(request.scope)
      val wanted = Option.unless(lexical) {
        val profile = index.profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
        Singles.of(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)), profile.space.dimensions)
      }
      val plan = request.plan.filter(_ => request.mode != RetrievalMode.Semantic)
      val exclusions = request.excluded.filter(_.plan.effective).distinctBy(_.plan.predicate)
      checkSelectionRule(read.select[Boolean], statements.scopedRuleBinding(ScopeSql(checked, statements.prefix)))
      val scope = request.restriction match {
        case None => selectionIds(checked, request.scope.among, read)
        case Some(ids) => restrictedSelectionIds(checked, request.scope.among, ids, read)
      }
      val sql = new RankSql(index, scope, lexical, request.sourceOrder)
      val refs = List.newBuilder[RankedRef]
      var resume = 0L
      var more = true
      var total = 0L
      var leg = 0L
      var program = RankWords.compile(plan, Vector.empty, score = true)
      var vetoes = Option.empty[Array[Byte]]
      def readFrame(): RankRead.Frame = read.frameWithin(wanted.fold(sql.lexical(request, program, resume, read.frameBytes))(
        sql.vectorRank(request, program, _, resume, read.frameBytes, vetoes)))
      def first(): RankRead.Frame = try {
        if (exclusions.nonEmpty) program = RankWords.compile(plan, exclusions, score = true)
        readFrame()
      } catch {
        case error if exclusions.nonEmpty && RankRead.requestBound(error) =>
          var candidateCount = Option.empty[Long]
          def collect(batch: Vector[TermPlan]): Unit = {
            var after = 0L
            var remaining = true
            try {
              val compiled = RankWords.compile(plan, batch, score = true)
              while (remaining) {
                val frame = read.frameWithin(sql.vectorVetoes(request, compiled, wanted.get, after, read.frameBytes))
                if (candidateCount.exists(_ != frame.total)) throw Bodies.unreadable(Names.Publication)
                candidateCount = Some(frame.total)
                if (frame.payload.nonEmpty && vetoes.isEmpty) vetoes = Some(RankRead.capacity(sql.vetoMask(frame.total)))
                frame.payload.foreach { payload =>
                  read.check()
                  val position = RankRead.position(payload) - 1L
                  if (position < 0L || position >= frame.total) throw Bodies.unreadable(Names.Publication)
                  val mask = vetoes.get
                  val byte = (position / java.lang.Byte.SIZE).toInt
                  mask(byte) = (mask(byte) | (1 << (position % java.lang.Byte.SIZE).toInt)).toByte
                }
                after = frame.next
                remaining = frame.more
              }
            } catch {
              // Only preflight refusals split; never run a failed store read again.
              case refused if after == 0L && batch.size > 1 && RankRead.requestBound(refused) =>
                val (first, rest) = batch.splitAt(batch.size / 2)
                collect(first)
                collect(rest)
            }
          }
          collect(exclusions)
          program = RankWords.compile(plan, Vector.empty, score = true)
          readFrame()
      }
      while (more) {
        val frame = if (resume == 0) first() else readFrame()
        if (request.scan == RankRequest.SemanticScan.Completed && !lexical) {
          if (frame.expected != frame.stored) throw RetrievalError.unavailable(UnavailableReason.Incomplete)
          request.scan.requireComplete(frame.expected, frame.leg, index.candidatesPerLeg)
        }
        if (resume != 0L && (total != frame.total || leg != frame.leg)) throw Bodies.unreadable(Names.Publication)
        total = frame.total
        leg = frame.leg
        frame.payload.foreach(ref => refs += RankRead.rankRef(ref))
        resume = frame.next
        more = frame.more
      }
      Ranked(refs.result(), total, if (lexical) CountScope.ExactMatches else CountScope.CandidateWindow,
        Option.unless(lexical)(limit), Option.unless(lexical)(leg))
    }
  }

  def members[A](request: MembersRequest, initial: A)(append: (A, MemberRef) => A): A = {
    val read = new RankRead(view, request.deadline, index.rankReadLimits)
    read.run {
      request.check()
      val heads = request.corpus == ValueCorpus.Heads
      val checked = Scope.checked(request.scope)
      val feeds = read.bounded {
        val base = ScopeSql(checked, statements.prefix)
        val clauses = request.clauses.zipWithIndex.collect { case (clause, ordinal) if clause.plan.plan.effective =>
          val scope = checked.copy(filters = AttributeFilter.compile(request.scope.filters ++ clause.filters))
          (scope, ScopeSql(scope, statements.prefix), clause, ordinal)
        }
        // Admission and table prefixes are common to all clauses. Only the bound fields change the layout
        // request's size, so the largest clause admits all their scopes with one request preflight.
        val largest = (base +: clauses.map(_._2)).maxBy(_.parameterBytes)
        checkSelectionRule(read.select[Boolean], statements.scopedRuleBinding(largest))
        clauses.map { (scope, _, clause, ordinal) =>
          val sql = new RankSql(index, selectionIds(scope, request.scope.among, read), heads, request.sourceOrder)
          MemberFeed(sql, clause, ordinal, heads, request.sourceOrder, read)
        }
      }
      def least() = read.bounded(feeds.iterator.filter(_.hasNext).map(_.head).minByOption(_._1))
      var result = initial
      var next = least()
      while (next.nonEmpty) {
        read.check()
        val (key, chosen) = next.get
        val coinciding = read.bounded(feeds.collect { case feed if feed.hasNext && feed.head._1 == key => feed.next()._2 })
        if (!coinciding.forall(r => r.source == chosen.source && r.version == chosen.version && r.publication == chosen.publication))
          throw Bodies.unreadable(if (heads) Names.Source else Names.Publication)
        result = read.run(append(result, chosen.copy(matches = coinciding.flatMap(_.matches))))
        next = least()
      }
      result
    }
  }

  private def selectionIds(checked: Scope, among: Option[SourceIds], read: RankRead): Scope =
    withIds(checked, among, statement => read.selectWithin(statement)(_.text("generation")), admitted = true)

  private def restrictedSelectionIds(scope: Scope, among: Option[SourceIds], restriction: RankRestriction, read: RankRead): Scope = {
    val ids = among.fold(restriction.values)(explicit => explicit.values.intersect(restriction.values))
    val batchLimit = (view.maxAnswerBytes / RetrievalStatements.HeadNameAnswerRowBytes).min(Int.MaxValue.toLong).toInt
    if (ids.nonEmpty && batchLimit == 0) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
    val encoded = ids.iterator.map { id => read.check(); Names.base64(id) }
    var packedBytes = -1L // no separator after the last generation
    val admitted = resolveHeads(scope, encoded, statement => {
      val found = read.selectWithin(statement)(_.text("generation"))
      packedBytes += found.iterator.map(_.length.toLong + 1L).sum
      ScopeParameters.checkBytes(packedBytes, RequestLimits.server.lineBytes.toLong)
      found
    }, targeted = false, batchLimit = batchLimit)
    // These are current heads admitted by the full scope in this view. The global cuts still check the
    // selected corpus's consent and compatibility, but no longer need current attribute pages for scope.
    scope.copy(filters = AttributeFilter.compile(Vector.empty), among = Some(IdScope.PackedAdmittedGenerations(admitted)))
  }

  protected val statements: RetrievalStatements = index.statements
  protected val controls: Boolean = index.controlsIndexing

  // Check once per operation, not per view: even another view's marker at this snapshot can be an
  // uncommitted write which the caller of WriteView.attempt is about to drop.
  protected def checkRule(): Boolean = checkRule(view.get(Names.Rule, index.namespaceKey))
  private def checkCompatibility(compatible: Boolean): Unit = RetrievalChecks(compatible, "config",
    s"incompatible lexical rule or chunk layout in ${index.namespace}: rebuild the retrieval namespace")
  private def checkUnmarked(hasLayout: Boolean, hasData: => Boolean): Unit = {
    RetrievalChecks(!hasLayout, "config", ClickHouseRetrieval.OtherLayout)
    RetrievalChecks(!hasData, "config", s"missing lexical rule in ${index.namespace}: rebuild the retrieval namespace")
  }
  protected def checkRule(binding: Option[Row]): Boolean = binding match {
    case Some(row) =>
      checkCompatibility(row.body == statements.ruleDigest && row.columns.n1 == ClickHouseRetrieval.Layout)
      true
    case None =>
      checkUnmarked(view.get(Names.Layout, index.namespaceKey).nonEmpty,
        statements.dataKinds.exists(kind => view.range(KeyRange(kind, statements.prefix, None, 1, reverse = false)).nonEmpty && statements.bindsLayout(kind)))
      false
  }
  private def checkPageRule(read: ValueRead): Unit = if (!read.timed) checkRule() else checkSelectionRule(read.select[Boolean], statements.ruleBinding)
  private def checkSelectionRule(select: SnapshotQuery => (Record => Boolean) => Vector[Boolean], binding: SnapshotQuery): Unit = {
    def found(query: SnapshotQuery): Boolean = statements.answer(select(query)(_.whole("found") == 1L))
    select(binding)(_.whole("compatible") == 1L) match {
      case Vector(compatible) => checkCompatibility(compatible)
      case Vector() => checkUnmarked(found(statements.hasLayout), found(statements.hasUnmarkedData))
      case _ => throw new IllegalStateException("retrieval invariant: more than one lexical binding")
    }
  }
  protected def bindRule(write: WriteView): Unit = if (!checkRule()) writeRule(write)
  protected def writeRule(write: WriteView): Unit = write.put(Row(Names.Rule, index.namespaceKey, statements.ruleDigest,
    Columns.empty.copy(n1 = ClickHouseRetrieval.Layout)))

  protected def encodable(value: String): Unit = RetrievalChecks(UTF_8.newEncoder().canEncode(value), "invalid", "invalid Unicode retrieval value")
  /** A source id that a caller names: within its bound ([[RetrievalChecks.sourceId]]) and encodable, else `invalid`,
    * before anything is read or written under its key. */
  protected def sourceId(value: String): Unit = { RetrievalChecks.sourceId(value); encodable(value) }
  /** Whether `id` can name a source: what [[sourceId]] passes. No statement carries the key of any other text: a call
    * that reads the rows of many sources together leaves such an id out of what it asks the store. */
  protected def names(id: String): Boolean = RetrievalChecks.idWithinBound(id) && UTF_8.newEncoder().canEncode(id)
  /** The key of the rows of the source `id`, and the form of the id in it. */
  protected def keyOf(id: String): String = statements.key(Names.base64(id))
  protected def source(key: String): Option[SourceRow] = view.get(Names.Source, key).map(SourceRow.of)
  protected def job(key: String): Option[JobRow] = view.get(Names.Job, key).map(JobRow.of)
  protected def publication(key: String): Option[PublicationRow] = view.get(Names.Publication, key).map(PublicationRow.of)

  /** Every row of `kind` whose key begins with `prefix`, in pages. */
  protected def rows(kind: String, prefix: String): Vector[ponygirls.clickhouse.Row] = {
    val found = Vector.newBuilder[ponygirls.clickhouse.Row]
    var beyond = Option.empty[String]
    var more = true
    while (more) {
      val page = view.range(KeyRange(kind, prefix, beyond, RetrievalViews.RowsPerRead, reverse = false))
      found ++= page
      beyond = page.lastOption.map(_.key)
      more = page.size == RetrievalViews.RowsPerRead
    }
    found.result()
  }
  /** The rows of `kind` under `keys`, keys of sources of this namespace, in the unit's state: read by ranges of keys
    * with a limit, never one by one. A read asks for the rows from the first key that is not answered yet on, in key
    * order, as many as keys are not answered and [[RetrievalViews.RowsPerRead]] at the most. It answers every key up
    * to the last row it returned, and every key when it returned fewer rows than it asked for. So keys that no other
    * row of the namespace lies between are answered by one read for each [[RetrievalViews.RowsPerRead]] of them, and
    * a key that other rows separate from the key before it costs one read more at the most. */
  protected def held(kind: String, keys: Iterable[String]): Map[String, ponygirls.clickhouse.Row] = {
    val wanted = keys.toVector.distinct.sorted
    val read = Map.newBuilder[String, ponygirls.clickhouse.Row]
    var next = 0
    while (next < wanted.size) {
      val asked = math.min(wanted.size - next, RetrievalViews.RowsPerRead)
      val rows = view.range(KeyRange(kind, statements.prefix, Some(statements.before(wanted(next))), asked, reverse = false))
      rows.foreach(row => read += row.key -> row)
      // No row lies between the read's beginning and the first key asked for, so the last row is at or beyond it.
      next = if (rows.size < asked) wanted.size else wanted.indexWhere(_ > rows.last.key, next) match { case -1 => wanted.size; case beyond => beyond }
    }
    val found = read.result()
    wanted.iterator.flatMap(key => found.get(key).map(key -> _)).toMap
  }
  protected def acceptedPrefix(key: String): String = key + "/"
  /** The keys of the rows of `retrieval.accepted` of the sources under `keys`, by source, in the unit's state: read as
    * [[held]] reads rows, by ranges of keys with a limit and never source by source. A read asks for
    * [[RetrievalViews.RowsPerRead]] rows from the first source that is not answered yet on, or from the last row read
    * of a source that has more. The rows of a source are neighbours, since no source's key with `/` after it begins
    * another's; so a read answers every source whose rows lie before its last row, and every source when it returned
    * fewer rows than it asked for. A read also returns the rows of other sources that lie among those asked for:
    * they are left out here. */
  protected def acceptedOf(keys: Iterable[String]): Map[String, Vector[String]] = {
    val wanted = keys.toVector.distinct.map(acceptedPrefix).sorted
    val read = Vector.newBuilder[String]
    var next = 0
    var beyond = Option.empty[String]
    while (next < wanted.size) {
      val rows = view.range(KeyRange(Names.Accepted, statements.prefix, Some(beyond.getOrElse(statements.before(wanted(next)))), RetrievalViews.RowsPerRead, reverse = false))
      read ++= rows.iterator.map(_.key)
      if (rows.size < RetrievalViews.RowsPerRead) next = wanted.size
      else {
        val last = rows.last.key
        // The sources whose rows lie before the last row are answered; the source of the last row may have more.
        next = wanted.indexWhere(prefix => prefix > last || last.startsWith(prefix), next) match { case -1 => wanted.size; case unanswered => unanswered }
        beyond = Option.when(next < wanted.size && last.startsWith(wanted(next)))(last)
      }
    }
    val asked = wanted.toSet
    // A row's key is its source's key, `/`, the job and the stage: neither of the first two holds a `/` after the namespace's.
    read.result().groupBy(key => key.substring(0, key.indexOf('/', statements.prefix.length) + 1)).collect { case (prefix, found) if asked(prefix) => prefix.dropRight(1) -> found }
  }
  protected def acceptedKey(key: String, job: String, stage: String): String = s"$key/$job/$stage"
  /** What the job's `accept` calls added, by this claim or an earlier one. */
  protected def accepted(key: String, job: JobRow): Vector[AcceptedRow] = rows(Names.Accepted, acceptedPrefix(key) + job.id + "/").map(AcceptedRow.of)

  /** The fence of the owners' preferences: the sum of their epochs. None unless each of them allows indexing and there
    * is one; in an index without account control every source is allowed, under fence 0. */
  protected def preference(owners: Vector[String]): Option[Long] = index.preferences match {
    case None => Some(0L)
    case Some(_) if owners.isEmpty => None
    case Some(rows) =>
      val (query, decode) = statements.preferenceState(rows, owners)
      val state = statements.answer(view.select(query)(decode))
      Option.when(if (rows.defaultEnabled) state.refusing == 0L else state.allowing == owners.size.toLong)(state.epoch)
  }
  protected def allowed(owners: Vector[String]): Boolean = preference(owners).nonEmpty
  /** [[allowed]] of each of `sets` (the owners' keys of a source each), for many sources at once: one statement for
    * [[RetrievalViews.OwnersPerStatement]] owners, and none where no set has an owner. */
  protected def allowing(sets: Iterable[Vector[String]]): Vector[String] => Boolean = index.preferences match {
    case None => _ => true
    case Some(rows) =>
      val owners = sets.iterator.flatten.toVector.distinct.sorted
      val (refusing, alone) = owners.grouped(RetrievalViews.OwnersPerStatement).foldLeft((Set.empty[String], Set.empty[String])) { case ((refuse, allow), group) =>
        val (query, decode) = statements.preferenceChoices(rows, group)
        val (refused, allowed) = statements.answer(view.select(query)(decode))
        (refuse ++ refused, allow ++ allowed)
      }
      set => set.nonEmpty && (if (rows.defaultEnabled) !set.exists(refusing) else set.forall(alone))
  }
  protected def ownerKeys(owners: Set[String]): Vector[String] = index.preferences.fold(Vector.empty[String]) { rows =>
    val keys = owners.toVector.map(rows.key).distinct.sorted
    keys.foreach(key => require(key.matches(Names.Plain), "an owner's key in the preference rows is made of A-Z a-z 0-9 _ -"))
    keys
  }

  /** The source and the job of a claim that is current: nothing of what the claim was taken under has changed (epoch,
    * version, chunks, profile, eligibility, the owners' preferences), the job is the claim's (id, fence, run) and its
    * lease has not ended on the server's clock, nor has the source expired there. */
  protected def current(claim: WorkClaim): Option[(String, SourceRow, JobRow)] = {
    sourceId(claim.sourceId); encodable(claim.version)
    checkRule()
    val key = keyOf(claim.sourceId)
    if (index.manifest) return None
    current(claim, source(key), job(key)).map((held, taken) => (key, held, taken))
  }
  /** [[current]] over the rows of the claim's source as they were read. */
  protected def current(claim: WorkClaim, source: Option[SourceRow], job: Option[JobRow]): Option[(SourceRow, JobRow)] = for {
    held <- source
    if held.epoch == claim.epoch && held.target == claim.profile && held.eligible && held.version == claim.version && held.digest == ChunkRows.digest(claim.chunks)
    if held.expires.isEmpty || held.expires > Moment.ofMillis(view.stamp)
    taken <- job
    if taken.id == claim.jobId && taken.epoch == claim.epoch && taken.profile == claim.profile && taken.fence == claim.fence && taken.run == claim.run
    if (!controls || taken.preference.contains(claim.preferenceEpoch)) && taken.state == JobState.Running && taken.lease.exists(_ > view.stamp)
    if preference(held.owners).contains(claim.preferenceEpoch)
  } yield (held, taken)
  protected def stale: RetrievalError = RetrievalError("stale-claim", "retrieval claim no longer current")
  protected def claimed(claim: WorkClaim): (String, SourceRow, JobRow) = current(claim).getOrElse(throw stale)
  /** The index's profile, when it is the claim's. */
  protected def executable(claim: WorkClaim): RetrievalProfile = index.profile.filter(_.id == claim.profile).getOrElse(throw RetrievalError("unavailable", "retrieval profile not executable"))
  protected def vectorTable: StagedTable = index.vectors.getOrElse(throw new IllegalStateException("retrieval invariant: vectors without a profile"))

  def requireCurrent(claim: WorkClaim): Unit = { claimed(claim); () }

  protected def lease(seconds: Int): Unit = RetrievalChecks(seconds > 0 && seconds <= RetrievalUnit.MaxLeaseSeconds, "invalid", "invalid retrieval lease")
  /** An instant of the caller's clock in whole microseconds, `invalid` beyond what 64 bits hold. */
  protected def micros(instant: Instant): Long =
    try Math.addExact(Math.multiplyExact(instant.getEpochSecond, RetrievalWrites.MicrosPerSecond), (instant.getNano / RetrievalWrites.NanosPerMicro).toLong)
    catch { case _: ArithmeticException => throw RetrievalError("invalid", "retrieval instant outside its bounds") }

  private var learnt = Option.empty[Bound]
  private var checked = false
  /** Whether this unit has taken a row out of the queue: a unit that writes, by a publication, a removal, a purge or
    * a head that supersedes a job. What it finds of the queue's oldest row afterwards is true of its own state and
    * not of the committed state at its head, which still holds that row: it leaves no bound. */
  protected var unqueued = false
  /** Whether this unit has written or deleted a job's row: what it finds of the namespace's layout afterwards (no
    * unfinished job of layout 1) is true of its own state and not of the committed state at its head, so it is not
    * kept for the index. */
  protected var settled = false
  private var verifiedHere = false
  /** What this unit found of the queue where it asked for a due job ([[queueHead]]), for the index to keep once the
    * unit has ended well ([[ClickHouseRetrieval.keep]]): a head below which the queue holds no row, with the head of
    * the state it is true of from then on, which is this unit's own; and the head at which the namespace was found
    * laid out, where this unit read that itself ([[ClickHouseRetrieval.verifiedAt]]).
    * Both are of the unit's state: the store's at once in a unit that only reads, and only once the unit has
    * committed in one that writes. */
  private[clickhouse] def learned: Learned = Learned(learnt, Option.when(verifiedHere)(view.head))

  /** The namespace is laid out as this binary writes it, else `config`: its layout's row says so, or it has none and
    * holds no unfinished job of layout 1 (a namespace this binary began, which [[ClickHouseRetrieval.migrate]] has
    * not been asked about). A job of layout 1 has no row in the queue: without this check it would never be claimed,
    * and no call would say so. Read once for an index whose units are the index's own ([[ClickHouseRetrieval.units]]),
    * which remembers what a unit that ended well found; at every claim otherwise. */
  private def laidOut(): Unit = if (!checked && !index.verifiedAt(view.head)) {
    view.get(Names.Layout, index.namespaceKey).map(_.body) match {
      case Some(number) => if (number != ClickHouseRetrieval.Layout.toString) throw RetrievalError("config", ClickHouseRetrieval.OtherLayout)
      case None =>
        val (statement, decode) = statements.unqueued
        if (statements.answer(view.select(statement)(decode))) throw RetrievalError("config", ClickHouseRetrieval.EarlierLayout)
    }
    checked = true
    // Found at this unit's state: the committed state at its head unless the unit wrote a job's row before.
    if (!settled) verifiedHere = true
  }
  /** What a claim asks first, in a unit that writes and in one that only looks: `claim`'s refusals in `claim`'s order
    * (the lease; with a profile, the instant and the namespace's layout), then the one statement over the queue
    * ([[RetrievalStatements.due]]) at this unit's state and clocks. None in an index without a profile. The answer
    * names the row of the first source by id whose job is due, where one is; what it says of the queue's oldest row
    * is kept for the index ([[learned]]). */
  protected def queueHead(leaseSeconds: Int, now: Instant): Option[QueueHead] = {
    lease(leaseSeconds)
    checkRule()
    if (index.manifest) return None
    index.profile.map { _ =>
      // Back-off is kept to the microsecond and `now` read to the nearest one; the source's expiry is compared exactly.
      val retry = micros(if (now.getNano % RetrievalWrites.NanosPerMicro >= RetrievalWrites.NanosPerMicro / 2) now.plusNanos(RetrievalWrites.NanosPerMicro.toLong) else now)
      laidOut()
      // The queue is declared from a bound that was learned at a state not later than this unit's own, in a look and
      // in a unit that writes alike: `floorAt` says why this unit's head decides. A bound that another unit of the
      // process learned at a later state (a commit of another engine, or of this one, lies between) is not used: this
      // unit asks the whole queue at its own state. In a unit that writes, what it decides there it commits only if
      // nothing was committed since its head, so a commit between its opening read and this statement costs it its
      // slot (`conflict-with-writer`), never a claim on a state that is no longer the store's.
      val (statement, decode) = statements.due(Moment.code(EpochSeconds.fromInstant(now)), retry, view.stamp, index.floorAt(view.head))
      val head = statements.answer(view.select(statement)(decode))
      // No row of the queue lies before the least one read; in an empty queue, none before the rows this head's units put.
      learnt = Option.when(!unqueued)(Bound(if (head.oldest.isEmpty) view.head else statements.queuedAt(head.oldest)._1, view.head))
      head
    }
  }
  /** The state of the index at `now` ([[ClickHouseRetrieval.indexState]]): one statement at this unit's state
    * ([[RetrievalStatements.state]]), with `within` as its own bound where one is given. `config` for an index
    * without a profile. Nothing is written. */
  private[clickhouse] def indexState(now: Instant, within: Option[FiniteDuration]): IndexState = {
    directLayout()
    RetrievalChecks(index.profile.nonEmpty, "config", IndexState.NoProfile)
    checkRule()
    val (statement, decode) = statements.state(Moment.code(EpochSeconds.fromInstant(now)), within)
    val (sources, embedded, failed) = statements.answer(view.select(statement)(decode))
    IndexState(sources, embedded, sources - embedded - failed, failed)
  }

  /** Whether `claim` with these arguments would find a job due at this unit's state: the look of the store's own
    * claim ([[ClickHouseRetrieval.units]]). It is `claim`'s own question, refusals and statement ([[queueHead]]), so
    * the two find a job by one predicate; they can still differ in what they find, since each asks at the state and
    * the clock of its own unit. Nothing is written. */
  private[clickhouse] def due(leaseSeconds: Int, now: Instant): Boolean = queueHead(leaseSeconds, now).exists(_.first.nonEmpty)

  /** The checks of `put`, in `put`'s order, against the row `held` gives for the key of the source: `put`'s refusals
    * (`invalid`, `conflict`) are raised here, and nothing is written. */
  protected def projecting(source: SourceProjection, held: String => Option[SourceRow]): Projecting = {
    RetrievalChecks.sourceId(source.id)
    RetrievalChecks(source.id.nonEmpty && source.version.nonEmpty && source.chunks.size <= RetrievalUnit.MaxSourceChunks && source.chunks.map(_.id).distinct.size == source.chunks.size, "invalid", "invalid source projection")
    val pairs = ProjectionAttribute.canonical(source.attributes)
    source.admissionOwner.foreach(SourceAdmission.checkKey)
    val expires = source.expiresAt.fold("")(Moment.code)
    val owners = if (controls) source.owners else Set.empty[String]
    (List(source.id, source.version) ++ owners).foreach(encodable)
    val keys = ownerKeys(owners)
    val target = index.profile.fold("")(_.id)
    val key = keyOf(source.id)
    val digest = ChunkRows.digest(source.chunks)
    val old = held(key)
    old.foreach { row =>
      RetrievalChecks(row.version != source.version || row.digest == digest, "conflict", "source version reused with different retrieval content")
      RetrievalChecks(!controls || row.version != source.version || row.owners.isEmpty || row.owners == keys, "conflict", "source version reused with different indexing owners")
    }
    val changed = old.forall(row => row.version != source.version || row.target != target || row.generation.isEmpty)
    source.audience.foreach(encodable)
    if (changed) source.chunks.foreach(chunk => (List(chunk.id, chunk.text, chunk.provenance.field) ++ chunk.provenance.pointer ++ chunk.segments).foreach(encodable))
    val terms = SourceRow.scopeTerms(source.audience, pairs) ++ source.admissionOwner.map(account => SourceRow.admissionTerm(Names.base64(account)))
    val projected = old.getOrElse(SourceRow(source.version, digest, target, 0L, "", eligible = true, archived = false, "", Vector.empty, parked = false, Vector.empty, None, None))
      .copy(eligible = source.eligible, archived = source.archived, expires = expires, owners = keys, terms = terms)
    Projecting(source, key, keys, target, digest, old, changed, projected)
  }

  private def readCapacity[A](work: => A): A = if (index.manifest) ManifestWire.bounded(work) else work

  def values(query: ValuesQuery): List[ValueCount] = readCapacity {
    val read = new ValueRead(view, query.budget)
    valuePage(Scope.checked(query.scope), query.scope.among, query.corpus, ValueSelection.values(query), read).map(row => ValueCount(row.value, row.count)).toList
  }
  def facets(query: FacetsQuery): List[FacetValueCount] = readCapacity {
    val read = new ValueRead(view, query.budget)
    valuePage(Scope.checked(query.scope), query.scope.among, query.corpus, ValueSelection.facets(query), read).toList
  }
  private def valuePage(checked: Scope, among: Option[SourceIds], corpus: ValueCorpus, selection: ValueSelection, read: ValueRead): Vector[FacetValueCount] = {
    checkPageRule(read)
    val scope = withIds(checked, among, statement => read.selectWithin(statement)(_.text("generation")), admitted = false)
    val statement = statements.valuePage(scope, corpus, selection)
    ValueSelection.answer(statement, selection.facets, read)
  }

  /** The sources' rows by ranges of keys ([[held]]) and `put`'s own checks over them ([[projecting]]); then, for the
    * sources that have a row, their publications by ranges of keys. The owners' preferences are read only where a
    * head that is kept is parked, in one statement for all of them. */
  def outstanding(sources: Seq[SourceProjection]): Outstanding = {
    RetrievalChecks(sources.map(_.id).distinct.size == sources.size, "invalid", "a source is asked for once")
    // A text that can name no source (beyond the bound of an id, or not encodable) has no key: `put` would refuse it,
    // so it is outstanding, and nothing is read for it.
    checkRule()
    if (index.manifest) return Outstanding(sources.iterator.filter { p =>
      try manifestState.differs(p) catch { case e: RetrievalError if e.code == "invalid" || e.code == "conflict" => true }
    }.map(_.id).toSet, Set.empty)
    val keys = sources.map(source => Option.when(names(source.id))(keyOf(source.id)))
    val rows = held(Names.Source, keys.flatten)
    val asked = sources.map(source => try Some(projecting(source, key => rows.get(key).map(SourceRow.of))) catch { case _: RetrievalError => None })
    // The next projection of a parked head's version indexes it once every owner allows.
    val allows = allowing(asked.flatten.filter(one => one.kept && one.projected.parked).map(_.owners))
    val projection = sources.zip(asked).collect { case (source, found) if !found.exists(one => one.kept && !(one.projected.parked && allows(one.owners))) => source.id }
    val attribution = if (!controls) Nil else {
      val published = held(Names.Publication, keys.flatten.filter(rows.contains))
      sources.zip(keys).collect { case (source, Some(key)) if published.get(key).exists(PublicationRow.of(_).owners.isEmpty) => source.id }
    }
    Outstanding(projection.toSet, attribution.toSet)
  }

  def accepted(claim: WorkClaim, firstOrdinal: Int, count: Int): Option[List[List[Double]]] = {
    val (key, _, taken) = claimed(claim)
    RetrievalChecks(firstOrdinal >= 0 && count > 0 && firstOrdinal.toLong + count <= claim.chunks.size, "invalid", "invalid accepted batch range")
    val stages = accepted(key, taken).flatMap(row => row.entries.map(entry => entry._1 -> row.stage)).toMap
    val wanted = firstOrdinal until firstOrdinal + count
    Option.when(wanted.forall(stages.contains)) {
      // The vectors table is that of the index's profile: a claim of another profile's job has no vectors here.
      executable(claim)
      val encoded = statements.source(key)
      val vectors = wanted.map(stages).distinct.flatMap { stage =>
        // A stage holds the ordinals one `accept` added: those of them in the range are among its first `count` from `firstOrdinal`.
        view.staged(vectorTable, index.namespaceKey, encoded, stage, firstOrdinal.toLong, count).collect {
          case StagedRow(ordinal, List(StagedValue.Vector(vector))) if ordinal < firstOrdinal.toLong + count && stages.get(ordinal.toInt).contains(stage) => ordinal.toInt -> vector
        }
      }.toMap
      wanted.toList.map(ordinal => vectors.getOrElse(ordinal, throw new IllegalStateException("retrieval invariant: an accepted vector has no row")).toList.map(Singles.shown))
    }
  }

  /** Direct ids fit one parameter in the common case. Otherwise resolve exact ids in transport batches and
    * apply all resulting head identities together, before the one ranking or grouping. No batch selects candidates. */
  private def withIds(scope: Scope, among: Option[SourceIds], readNames: SnapshotQuery => Vector[String], admitted: Boolean): Scope = {
    val restricted = among.map { ids =>
      val encoded = ids.values.toVector.map(Names.base64).sorted
      if (!admitted && encoded.iterator.map(idArrayWeight).sum <= idArrayBytes) IdScope.Keys(encoded)
      else {
        val selected = resolveHeads(scope, encoded.iterator, readNames, targeted = !admitted, batchLimit = SnapshotTable.MaxPrefixes)
        if (admitted) IdScope.AdmittedGenerations(selected) else IdScope.Generations(selected)
      }
    }
    scope.copy(among = restricted)
  }

  private def idArrayWeight(id: String): Long = id.length + RetrievalViews.IdArrayItemBytes
  private def idArrayBytes: Long = RequestLimits.server.valueBytes - RetrievalViews.IdArrayBoundaryBytes

  private def resolveHeads(scope: Scope, encoded: Iterator[String], readNames: SnapshotQuery => Vector[String], targeted: Boolean,
    batchLimit: Int): Vector[String] = {
    val found = Vector.newBuilder[String]
    def resolve(batch: Vector[String]): Unit = ScopeParameters.bounded {
      try { found ++= readNames(statements.headNames(scope, batch, targeted)); () }
      catch {
        case error: IllegalArgumentException if batch.size > 1 && ScopeParameters.exceedsRequestBound(error) =>
          val (first, rest) = batch.splitAt(batch.size / 2)
          resolve(first)
          resolve(rest)
      }
    }
    var batch = Vector.empty[String]
    var bytes = 0L
    encoded.foreach { id =>
      val cost = idArrayWeight(id)
      if (batch.size == batchLimit || bytes + cost > idArrayBytes) {
        resolve(batch)
        batch = Vector.empty
        bytes = 0L
      }
      batch :+= id
      bytes += cost
    }
    if (batch.nonEmpty) resolve(batch)
    found.result().sorted
  }

  private def headNames(statement: SnapshotQuery): Vector[String] = view.select(statement)(_.text("generation"))

  private def candidatePage(under: Vector[String])(prepare: Vector[String] => (SnapshotQuery, Record => FoundPage)): FoundPage = ScopeParameters.bounded {
    def run(beginnings: Vector[String]): FoundPage = {
      val (statement, decode) = prepare(beginnings)
      statements.answer(view.select(statement)(decode))
    }
    try run(under)
    catch {
      case error: IllegalArgumentException if under.nonEmpty && ScopeParameters.exceedsRequestBound(error) => run(Vector.empty)
    }
  }

  def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = readCapacity {
    RetrievalChecks(query.text.length <= RetrievalUnit.MaxQueryLength && query.offset >= 0 && query.limit >= 1, "invalid", "invalid retrieval query")
    val semantic = query.mode != RetrievalMode.Lexical
    RetrievalChecks(!semantic || query.offset < index.rankingLimit(query.mode), "invalid", "offset exceeds candidate ranking window")
    val checked = Scope.checked(query.scope)
    // As the in-memory index: NUL is no part of a text a query holds, and is met after the checks of the mode.
    def checkText(): Unit = RetrievalChecks(!query.text.contains('\u0000'), "invalid", "invalid retrieval query")
    if (!semantic) {
      checkText()
      checkRule()
      val plan = LexicalRule.compileWeb(query.text)
      // A text without a word matches no chunk; an empty text matches every chunk, with score 0.
      if (plan.predicate == Predicate.NoChunks) RetrievalPage(Nil, 0L, CountScope.ExactMatches, None, 0L)
      else {
        // The sources' rows are read under the query's id prefixes where it gives some that fit the statement.
        val scope = withIds(checked, query.among, headNames, admitted = false)
        val under = statements.beginnings(query.under.filter(_ => query.among.isEmpty), kinds = if (index.manifest) 2 else 1)
        val page = candidatePage(under)(statements.lexical(scope, plan, query.offset, query.limit, _))
        RetrievalPage(page.hits.map { (found, score) =>
          val head = Bodies.parse(Names.Source, found.named)
          RetrievalHit(Names.text(found.source), Bodies.string(head, "version"), Bodies.string(head, "generation"), None, None, found.chunk, score)
        }, page.total, CountScope.ExactMatches, None, 0L)
      }
    } else {
      val configured = index.profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      val wanted = Singles.of(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)), configured.space.dimensions)
      checkText()
      checkRule()
      val hybrid = query.mode == RetrievalMode.Hybrid
      // The sources' rows and the publications, two kinds, are read under the query's id prefixes.
      val scope = withIds(checked, query.among, headNames, admitted = false)
      val under = statements.beginnings(query.under.filter(_ => query.among.isEmpty), kinds = 2)
      val plan = Option.when(hybrid)(LexicalRule.compileWeb(query.text))
      val page = candidatePage(under)(statements.ranked(scope, wanted.toList, plan, query.offset, query.limit, _))
      RetrievalPage(page.hits.map { (found, score) =>
        val named = PublicationRow.named(found.named)
        RetrievalHit(Names.text(found.source), named.version, named.id, Some(configured.id), Some(named.space), found.chunk, score)
      }, page.total, CountScope.CandidateWindow, Some(index.rankingLimit(query.mode)), page.pending)
    }
  }

  def visible(query: RetrievalQuery, id: String): Boolean = visibleSource(query, id, None)
  def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = visibleSource(query, hit.id, Some(hit))
  private def visibleSource(query: RetrievalQuery, id: String, hit: Option[RetrievalHit]): Boolean = {
    val scope = Scope.checked(query.scope)
    if (index.manifest) {
      SourceAdmission.checkKey(id)
      hit.foreach(h => ManifestWire.pin(ManifestPin(h.version, h.generation)))
      checkRule()
      val configured = index.profile
      return !query.among.exists(ids => !ids.values(id)) && (query.mode == RetrievalMode.Lexical || configured.nonEmpty) &&
        manifestState.installed(id).exists { row =>
          val mode = ManifestWire.get[ManifestMode](row, "mode")
          val binding = mode match {
            case ManifestMode.Vectors(p, _) => configured.contains(p) && hit.forall(h => h.profile.contains(p.id) && h.embeddingSpace.contains(p.space.id))
            case _ => false
          }
          (if (query.mode == RetrievalMode.Lexical) hit.forall(h => h.profile.isEmpty && h.embeddingSpace.isEmpty) else binding) &&
            allowed(row.columns.a2) && hit.forall(manifestState.matches(row, _)) &&
            ManifestWire.bounded(statements.answer(view.select(statements.visible(scope, keyOf(id)))(_.whole("visible") == 1L)))
        }
    }
    def scoped(found: (String, () => SourceRow) => Boolean): Boolean = {
      sourceId(id)
      checkRule()
      val key = keyOf(id)
      if (query.among.exists(ids => !ids.values(id))) false
      else if (scope.simple) source(key).filter(scope.local).exists(held => found(key, () => held))
      else {
        val admitted = ScopeParameters.bounded(statements.answer(view.select(statements.visible(scope, key))(_.whole("visible") == 1L)))
        admitted && found(key, () => source(key).getOrElse(throw new IllegalStateException("retrieval invariant: scoped source not found")))
      }
    }
    def pinned(): Unit = hit.foreach(named => encodable(named.version))
    if (!controls) scoped((_, _) => true)
    else if (query.mode == RetrievalMode.Lexical) {
      pinned()
      scoped { (_, load) =>
        val held = load()
        allowed(held.owners) && hit.forall(named => held.version == named.version && held.generation == named.generation)
      }
    } else index.profile.exists { configured =>
      pinned()
      scoped((key, _) => publication(key).exists { published =>
        published.profile == configured.id && allowed(published.owners) && hit.forall(named => published.id == named.generation && published.version == named.version)
      })
    }
  }
}
private[clickhouse] object RetrievalViews {
  /** Rows of one read of a range of `control`. */
  val RowsPerRead = 1000
  /** Two percent-encoded quotes and a percent-encoded separator in an array parameter. */
  val IdArrayItemBytes = 9L
  val IdArrayBoundaryBytes = 6L
  /** Owners whose preferences one statement is asked for: their keys travel in the request line, 64 characters each. */
  val OwnersPerStatement = 1000
  /** Rows of one read of a stage, and of one `INSERT` under one: chunks of any size up to the engine's answer bound. */
  val ChunksPerStatement = 500
  /** The text one staged `INSERT` of chunks carries at the most, in UTF-8 bytes plus the packed integers and array boundaries, unless one chunk alone has more. */
  val ChunkBytesPerStatement = 2 * 1024 * 1024
  /** Components of the vectors one staged `INSERT` carries at the most, unless one vector alone has more. */
  val ComponentsPerStatement = 256 * 1024
}

/** The whole index over a view of the engine that may write. */
private[clickhouse] final class RetrievalWrites(index: ClickHouseRetrieval, view: WriteView,
  reserve: ManifestSwitch => Unit = _ => throw RetrievalError("config", "manifest switch requires a joint scope")) extends RetrievalViews(index, view) with RetrievalUnit {
  private lazy val staged = new ManifestWrites(index, view, reserve)
  def createIncarnation(id: String, expected: Incarnation)(authorized: => Boolean): Incarnation = {
    manifestLayout(); staged.create(id, expected, authorized, () => bindRule(view))
  }
  def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = {
    manifestLayout(); staged.begin(spec, authority)
  }
  def stagePart(token: StageToken, part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = {
    manifestLayout(); staged.append(token, part, authority)
  }
  def sealStage(token: StageToken, expected: StageProgress, checked: Int)(authority: => Option[ManifestAuthority]): SealProgress = {
    manifestLayout(); staged.seal(token, expected, checked, authority, None)
  }
  def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = {
    manifestLayout(); staged.install(token, authority, None)
  }
  override def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority], proof: HeldProof): RestoreToken = {
    manifestLayout(); ManifestWire.bounded(staged.beginRestore(spec, authority, proof))
  }
  override def restorePart(token: RestoreToken, part: RestorePart)(authority: => Option[ManifestAuthority], proof: HeldProof): StageProgress = {
    manifestLayout(); ManifestWire.bounded(staged.appendRestore(token, part, authority, proof))
  }
  override def sealRestore(token: RestoreToken, expected: StageProgress, checked: Int)(authority: => Option[ManifestAuthority], proof: HeldProof): SealProgress = {
    manifestLayout(); ManifestWire.bounded(staged.seal(token.stage, expected, checked, authority, Some(proof)))
  }
  override def restore(token: RestoreToken)(authority: => Option[ManifestAuthority], proof: HeldProof): ManifestPin = {
    manifestLayout(); ManifestWire.bounded(staged.install(token.stage, authority, Some(proof)))
  }
  def describeManifest(id: String, expected: ManifestHead, description: ManifestDescription): Unit = {
    manifestLayout(); staged.describe(id, expected.pin.version, Some(expected), description)
  }
  def beginDescription(spec: DescriptionSpec): DescriptionToken = { manifestLayout(); staged.beginDescription(spec) }
  def appendDescription(token: DescriptionToken, first: Int, pairs: Vector[ProjectionAttribute]): Int = {
    manifestLayout(); staged.appendDescription(token, first, pairs)
  }
  def applyDescription(token: DescriptionToken): ManifestHead = { manifestLayout(); staged.applyDescription(token) }
  def abandonDescription(token: DescriptionToken): Unit = { manifestLayout(); staged.abandonDescription(token) }
  def abandonStage(token: StageToken): Unit = { manifestLayout(); staged.abandonStage(token) }
  def collectManifest(cursor: Long): ManifestCollection = { manifestLayout(); staged.collect(cursor) }
  def purgeManifest(id: String, expected: Incarnation): Unit = { manifestLayout(); staged.purge(id, expected) }

  def describe(id: String, expectedVersion: String, attributes: Vector[ProjectionAttribute], audience: Set[String], eligible: Boolean, archived: Boolean, expiresAt: Option[EpochSeconds]): Unit = {
    if (index.manifest) {
      manifestLayout()
      return staged.describe(id, expectedVersion, None, ManifestDescription(attributes, audience, eligible, archived, expiresAt))
    }
    sourceId(id)
    RetrievalChecks(id.nonEmpty && expectedVersion.nonEmpty, "invalid", "invalid source description")
    encodable(expectedVersion)
    val pairs = ProjectionAttribute.canonical(attributes)
    audience.foreach(encodable)
    val expires = expiresAt.fold("")(Moment.code)
    checkRule()
    val key = keyOf(id)
    source(key).filter(_.generation.nonEmpty).foreach { held =>
      RetrievalChecks(held.version == expectedVersion, "conflict", "source head version changed")
      val terms = SourceRow.scopeTerms(audience, pairs) ++ held.terms.filter(_.startsWith(SourceRow.AdmissionTerm))
      val described = held.copy(eligible = eligible, archived = archived, expires = expires, terms = terms)
      if (described != held) view.put(described.row(key))
      if (eligible != held.eligible || expires != held.expires)
        job(key).filter(_.unfinished).foreach(settle(key, _, Some(described)))
    }
  }
  def setAdmissionEnabled(account: String, enabled: Boolean): Unit = {
    SourceAdmission.checkKey(account)
    val encoded = Names.base64(account)
    setAdmissionFact(Names.AdmissionEnabled, statements.key(encoded), Columns.empty.copy(s1 = encoded), enabled)
  }
  def setAdmissionMembership(account: String, group: String, member: Boolean): Unit = {
    SourceAdmission.checkKey(account)
    SourceAdmission.checkKey(group)
    val (encoded, in) = (Names.base64(account), Names.base64(group))
    setAdmissionFact(Names.AdmissionMembership, statements.key(encoded + "/" + in), Columns.empty.copy(s1 = encoded, s2 = in), member)
  }
  private def setAdmissionFact(kind: String, key: String, columns: Columns, present: Boolean): Unit = {
    val held = view.get(kind, key).nonEmpty
    if (present && !held) view.put(Row(kind, key, "", columns))
    else if (!present && held) view.delete(kind, key)
  }
  private def newId(): String = UUID.randomUUID().toString

  /** Stages `rows` under a stage of their own and records it for the row that will name it. */
  private def stage(table: StagedTable, source: String, rows: Vector[StagedRow], statements: Vector[StagedRow] => Vector[Vector[StagedRow]]): Option[Staged] =
    Option.when(rows.nonEmpty) {
      val opened = view.staging.open(table, index.namespaceKey, source)
      statements(rows).foreach(opened.insert)
      Staged(view.record(opened), rows.size)
    }
  /** Rows in runs of at most `most` and of at most `weight` by `weigh`, a row heavier than that alone. */
  private def runs(rows: Vector[StagedRow], most: Int, weight: Long, weigh: StagedRow => Long): Vector[Vector[StagedRow]] = {
    val out = Vector.newBuilder[Vector[StagedRow]]
    var run = Vector.newBuilder[StagedRow]
    var (count, carried) = (0, 0L)
    rows.foreach { row =>
      val heavy = weigh(row)
      if (count > 0 && (count == most || carried + heavy > weight)) { out += run.result(); run = Vector.newBuilder[StagedRow]; count = 0; carried = 0L }
      run += row; count += 1; carried += heavy
    }
    if (count > 0) out += run.result()
    out.result()
  }
  private def chunkRuns(rows: Vector[StagedRow]): Vector[Vector[StagedRow]] = runs(rows, RetrievalViews.ChunksPerStatement, RetrievalViews.ChunkBytesPerStatement.toLong,
    _.values.iterator.map {
      case StagedValue.Text(value) => value.getBytes(UTF_8).length.toLong
      case StagedValue.Texts(values) => values.iterator.map(v => v.getBytes(UTF_8).length.toLong + 1).sum
      case StagedValue.Wholes(values) => values.size.toLong * java.lang.Long.BYTES
      case _ => throw Bodies.unreadable(Names.Chunks.name)
    }.sum)
  private def vectorRuns(rows: Vector[StagedRow]): Vector[Vector[StagedRow]] = runs(rows, RetrievalViews.ComponentsPerStatement, RetrievalViews.ComponentsPerStatement.toLong,
    _.values.map { case StagedValue.Vector(value) => value.size.toLong; case _ => throw Bodies.unreadable(vectorTable.name) }.sum)

  /** The rows of a head's chunks under their stage, in the order of the source. */
  private def stagedChunks(table: StagedTable, source: String, staged: Option[Staged]): Vector[StagedRow] = staged.fold(Vector.empty[StagedRow]) { held =>
    val found = Vector.newBuilder[StagedRow]
    var ordinal = 0L
    var offset = 0
    var partial = Array.emptyByteArray
    val frame = RetrievalStatements.ChunkFrameBytes
    while (ordinal < held.count) {
      val query = statements.chunkPage(table, source, held.stage, ordinal, offset)
      val page = view.select(query)(r => (r.whole("ordinal"), Math.toIntExact(r.whole("width")), ChunkWire.bytes(r.text("fragment"))))
      if (page.isEmpty) throw Bodies.unreadable(table.name)
      page.foreach { (n, width, fragment) =>
        if (n != ordinal || n >= held.count || width <= offset || fragment.length != frame.min(width - offset)) throw Bodies.unreadable(table.name)
        if (offset > 0 || fragment.length < width) {
          if (offset == 0) partial = new Array[Byte](width)
          if (partial.length != width) throw Bodies.unreadable(table.name)
          System.arraycopy(fragment, 0, partial, offset, fragment.length)
        }
        offset += fragment.length
        if (offset == width) {
          found += new ChunkWire.Reader(if (partial.isEmpty) fragment else partial).staged(ordinal)
          ordinal += 1; offset = 0; partial = Array.emptyByteArray
        }
      }
    }
    found.result()
  }
  private def chunksOf(rows: Vector[StagedRow]): List[InputChunk] = rows.toList.map {
    case StagedRow(_, List(StagedValue.Text(id), StagedValue.Text(text), StagedValue.Text(provenance), StagedValue.Texts(segments), _, _, _, _, _)) => ChunkRows.chunk(id, text, provenance, segments)
    case _ => throw Bodies.unreadable(Names.Chunks.name)
  }
  private def inputTable(held: SourceRow): StagedTable = if (held.parked) Names.Parked else Names.Chunks
  /** A parked head as it is once every owner allows: its chunks under a stage of the table that is indexed by words. */
  private def materialized(key: String, held: SourceRow): SourceRow = {
    val encoded = statements.source(key)
    val indexed = stage(Names.Chunks, encoded, stagedChunks(Names.Parked, encoded, held.input), chunkRuns)
    held.copy(parked = false, input = indexed, indexed = indexed)
  }
  private def deleteAccepted(key: String): Unit = rows(Names.Accepted, acceptedPrefix(key)).foreach(row => view.delete(Names.Accepted, row.key))

  private def queueKey(job: JobRow, at: Long, key: String): String = statements.queued(job.profile, at, statements.source(key))
  /** Writes the job's row and, in the same unit, what follows from it for the queue ([[DueRow]]): the job's row of
    * the queue as it is beside `source`, the row of its source that the unit leaves. A job that has a row keeps its
    * key, and the row is put again in place; a job that comes to have one gets it under the head of this unit
    * ([[Queue]]), never under a key it had before; a job that may no longer be claimed loses it. Every writer of a
    * job's row writes it here, and every writer of what a row of the queue holds of its source (eligibility, expiry,
    * owners) does too. */
  private[clickhouse] def settle(key: String, job: JobRow, source: Option[SourceRow]): Unit = {
    settled = true
    val wanted = source.flatMap(DueRow.of(job, _))
    val at = (job.queue, wanted) match {
      case (Some(held), Some(row)) => view.put(row.row(queueKey(job, held, key))); Some(held)
      case (Some(held), None) => unqueued = true; view.delete(Names.Due, queueKey(job, held, key)); None
      case (None, Some(row)) => view.put(row.row(queueKey(job, view.head, key))); Some(view.head)
      case (None, None) => None
    }
    view.put(job.copy(queue = at).row(key))
  }
  /** The job's row is deleted or gives way to another job's: its row of the queue goes with it. */
  private def unqueue(key: String, job: JobRow): Unit = { settled = true; job.queue.foreach { at => unqueued = true; view.delete(Names.Due, queueKey(job, at, key)) } }

  def put(source: SourceProjection): Unit = {
    directLayout()
    write(projecting(source, key => { bindRule(view); this.source(key) }), allowed, job)
  }

  /** `put` of each, with what the projections read of the store read together: the sources' rows by ranges of keys
    * ([[held]]), then, for the new heads, the owners' preferences in one statement and the jobs they replace by ranges
    * of keys. Each new head still stages its chunks in a statement of its own, and reads the rows of its earlier
    * job's accepted vectors where the index has a profile. A source given twice is projected the second time over
    * what the first left: such a call is made source by source. */
  def putAll(sources: Seq[SourceProjection]): Unit = {
    directLayout()
    if (sources.size < 2 || sources.map(_.id).distinct.size != sources.size) sources.foreach(put)
    else {
      // The rows of the sources whose ids can name one: `put`'s checks refuse the others below, in the order of `sources`.
      val rows = held(Names.Source, sources.collect { case source if names(source.id) => keyOf(source.id) })
      bindRule(view)
      val asked = sources.map(projecting(_, key => rows.get(key).map(SourceRow.of)))
      val allows = allowing(asked.filter(one => one.changed || one.projected.parked).map(_.owners))
      // Without a profile a new head supersedes the unfinished job of any earlier head; with one it replaces the job of the head before it.
      val jobs = held(Names.Job, asked.filter(one => (one.changed && (index.profile.isEmpty || one.old.nonEmpty)) || one.requeues(index.profile.nonEmpty)).map(_.key))
      asked.foreach(write(_, allows, key => jobs.get(key).map(JobRow.of)))
    }

  }

  /** What `put` writes for a projection that passed its checks. `allowed`: whether the owners under these keys each
    * allow indexing; `job`: the job under a source's key. */
  private def write(asked: Projecting, allowed: Vector[String] => Boolean, job: String => Option[JobRow]): Unit = {
    val (source, key, projected, old) = (asked.source, asked.key, asked.projected, asked.old)
    if (asked.changed) {
      // A head whose owners do not all allow indexing is parked: its chunks go where no index holds them, and what was
      // indexed before stays beside it.
      val parked = !allowed(asked.owners)
      val rows = source.chunks.toVector.zipWithIndex.map((chunk, ordinal) => StagedRow(ordinal.toLong, ChunkRows.values(chunk)))
      val staged = stage(if (parked) Names.Parked else Names.Chunks, statements.source(key), rows, chunkRuns)
      val head = projected.copy(version = source.version, digest = asked.digest, target = asked.target, epoch = projected.epoch + 1, generation = newId(), parked = parked, input = staged,
        indexed = if (parked) projected.indexed else staged)
      view.put(head.row(key))
      index.profile match {
        // The job of the new head takes the place of the source's earlier job: no claim of that one stays current.
        case Some(configured) =>
          old.flatMap(_ => job(key)).foreach { earlier => deleteAccepted(key); unqueue(key, earlier) }
          settle(key, JobRow.queued(newId(), newId(), head.epoch, configured.id), Some(head))
        case None => job(key).filter(_.state != JobState.Complete).foreach(unfinished => settle(key, unfinished.copy(state = JobState.Superseded, fence = unfinished.fence + 1), Some(head)))
      }
    } else {
      val settled = if (projected.parked && allowed(asked.owners)) materialized(key, projected) else projected
      if (!old.contains(settled)) view.put(settled.row(key))
      // The job of a head that is kept has its row of the queue from this row of its source.
      if (asked.requeues(index.profile.nonEmpty)) job(key).filter(_.unfinished).foreach(settle(key, _, Some(settled)))
    }
  }

  def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = {
    directLayout()
    if (controls) {
    sourceId(id)
    checkRule()
    val key = keyOf(id)
    for {
      held <- source(key)
      published <- publication(key) if published.owners.isEmpty
    } {
      val owners = ownersForVersion(published.version)
      owners.foreach(encodable)
      val keys = ownerKeys(owners)
      if (keys.nonEmpty) view.put(published.copy(owners = keys).row(key))
      else index.profile.foreach { configured =>
        // No replacement is outstanding when the job of the head is complete: the head is what was published.
        if (held.target == configured.id && held.owners.nonEmpty) job(key).filter(done => done.epoch == held.epoch && done.state == JobState.Complete).foreach { done =>
          val rebuilt = held.copy(epoch = held.epoch + 1)
          view.put(rebuilt.row(key))
          deleteAccepted(key)
          unqueue(key, done)
          settle(key, JobRow.queued(newId(), newId(), rebuilt.epoch, configured.id), Some(rebuilt))
        }
      }
    }
  }

  }

  def remove(id: String): Unit = {
    directLayout()
    sourceId(id)
    checkRule()
    val key = keyOf(id)
    source(key).foreach { held =>
      val removed = held.copy(eligible = false, epoch = held.epoch + 1, generation = "", parked = false, terms = held.terms.filter(SourceRow.isAttribute), input = None, indexed = None)
      view.put(removed.row(key))
      job(key).foreach(withdrawn => settle(key, withdrawn.copy(state = JobState.Superseded, fence = withdrawn.fence + 1), Some(removed)))
      if (publication(key).nonEmpty) view.delete(Names.Publication, key)
    }
  }

  /** Deletes a row of a purged source, and with a job's row its row of the queue. */
  private def purged(kind: String, key: String, row: ponygirls.clickhouse.Row): Unit = {
    if (kind == Names.Job) unqueue(key, JobRow.of(row))
    view.delete(kind, key)
  }

  def purge(id: String): Unit = {
    directLayout()
    sourceId(id)
    checkRule()
    val key = keyOf(id)
    List(Names.Source, Names.Job, Names.Publication).foreach(kind => view.get(kind, key).foreach(row => purged(kind, key, row)))
    deleteAccepted(key)
  }

  /** `purge` of each, with what the purges read of the store read together: the sources' rows, their jobs and their
    * publications by ranges of keys ([[held]]), and the rows of their jobs' accepted vectors the same way
    * ([[acceptedOf]]). Sources that no other row lies between cost four ranges for each
    * [[RetrievalViews.RowsPerRead]] of them, where `purge` of one costs three point reads and a range; a source that
    * other rows separate from the one before it costs one range more of a kind at the most. What a range returns of a
    * source that is not named is not deleted. An id given twice is one source. */
  def purgeAll(ids: Seq[String]): Unit = {
    directLayout()
    ids.foreach(sourceId)
    val keys = ids.map(keyOf).distinct
    if (keys.nonEmpty) {
      checkRule()
      val rows = List(Names.Source, Names.Job, Names.Publication).map(kind => kind -> held(kind, keys))
      val accepted = acceptedOf(keys)
      keys.foreach { key =>
        rows.foreach((kind, found) => found.get(key).foreach(row => purged(kind, key, row)))
        accepted.getOrElse(key, Vector.empty).foreach(view.delete(Names.Accepted, _))
      }
    }
  }

  /** The job and the source under a key, in one statement; in two where their rows are more than one answer holds. */
  private def jobAndSource(key: String): (Option[JobRow], Option[SourceRow]) =
    try {
      val found = view.getAll(List(Names.Job -> key, Names.Source -> key), Nil).rows
      (found(0).map(JobRow.of), found(1).map(SourceRow.of))
    } catch { case _: ponygirls.clickhouse.AnswerTooLarge => (job(key), source(key)) }

  /** The statement over the queue names the row of the first source by id whose job is due ([[queueHead]]); then the
    * job's row and its source's are read by their key, and the claim is the job's row with its row of the queue,
    * written together ([[settle]]). A claim that finds nothing due is that one statement and writes nothing. */
  def claim(leaseSeconds: Int, now: Instant): Option[WorkClaim] = queueHead(leaseSeconds, now).filter(_.first.nonEmpty).map { head =>
    val (at, encoded) = statements.queuedAt(head.first)
    val key = statements.key(encoded)
    val (taken, held) = jobAndSource(key) match {
      case (Some(job), Some(source)) if job.queue.contains(at) && DueRow.of(job, source).nonEmpty => (job, source)
      case _ => throw new IllegalStateException("retrieval invariant: a row of the queue is not its job's")
    }
    val running = taken.copy(state = JobState.Running, attempts = taken.attempts + 1, fence = taken.fence + 1, preference = Some(head.policy), retry = None,
      lease = Some(view.stamp + leaseSeconds * RetrievalWrites.MillisPerSecond))
    settle(key, running, Some(held))
    WorkClaim(running.id, Names.text(encoded), held.version, running.epoch, running.fence, running.run, running.profile,
      chunksOf(stagedChunks(inputTable(held), encoded, held.input)), running.attempts, head.policy)
  }

  /** One unit of [[ClickHouseRetrieval.migrate]]: nothing where the namespace's layout row has this binary's number;
    * `config` where it has another; else the jobs of the namespace from the key `beyond` on, a page of them
    * ([[RetrievalViews.RowsPerRead]]), of which each unfinished job of layout 1 gets its row of the queue and the
    * field that names it ([[settle]]), read beside its source's row. The unit of the last page writes the layout's
    * row. Returns the key the next unit goes on beyond; None once the namespace is laid out. A job that a unit of
    * this binary wrote has the field and is passed over, so the step may be made again from the beginning after
    * any interruption, beside units that write the namespace. */
  private[clickhouse] def layOut(beyond: Option[String]): Option[String] = {
    bindRule(view)
    if (index.manifest) None else queueLayout(beyond)
  }
  private def queueLayout(beyond: Option[String]): Option[String] = view.get(Names.Layout, index.namespaceKey).map(_.body) match {
    case Some(number) => if (number == ClickHouseRetrieval.Layout.toString) None else throw RetrievalError("config", ClickHouseRetrieval.OtherLayout)
    case None =>
      val page = view.range(KeyRange(Names.Job, statements.prefix, beyond, RetrievalViews.RowsPerRead, reverse = false))
      val earlier = page.filterNot(JobRow.settled).map(row => row.key -> JobRow.of(row)).filter(_._2.unfinished)
      val sources = held(Names.Source, earlier.map(_._1))
      earlier.foreach((key, job) => settle(key, job, sources.get(key).map(SourceRow.of)))
      if (page.size < RetrievalViews.RowsPerRead) {
        view.put(ponygirls.clickhouse.Row(Names.Layout, index.namespaceKey, ClickHouseRetrieval.Layout.toString, ponygirls.clickhouse.Columns.empty))
        None
      } else Some(page.last.key)
  }

  def renew(claim: WorkClaim, leaseSeconds: Int): Unit = {
    val (key, held, taken) = claimed(claim)
    lease(leaseSeconds)
    settle(key, taken.copy(lease = Some(view.stamp + leaseSeconds * RetrievalWrites.MillisPerSecond)), Some(held))
    relyOn(taken)
  }
  /** The unit commits only while the claim's lease has not ended: the server refuses its block afterwards. */
  private def relyOn(taken: JobRow): Unit = view.relyOnLease(taken.lease.getOrElse(throw new IllegalStateException("retrieval invariant: a current claim without a lease")))

  def accept(claim: WorkClaim, firstOrdinal: Int, vectors: List[List[Double]]): Unit = {
    val (key, _, taken) = claimed(claim)
    val configured = executable(claim)
    RetrievalChecks(firstOrdinal >= 0 && vectors.nonEmpty && firstOrdinal.toLong + vectors.size <= claim.chunks.size, "invalid", "invalid accepted batch range")
    val held = accepted(key, taken).flatMap(_.entries).toMap
    val offered = vectors.toVector.zipWithIndex.flatMap { (vector, position) =>
      val stored = Singles.of(vector, configured.space.dimensions)
      val digest = RetrievalChecks.hash(Json.arr(vector.map(Json.fromDoubleOrNull)*).noSpaces)
      held.get(firstOrdinal + position) match {
        // An accepted vector is immutable: the same vector again changes nothing.
        case Some(kept) => RetrievalChecks(kept == digest, "conflict", "accepted embedding batch changed"); None
        case None => Some((firstOrdinal + position, digest, stored))
      }
    }
    // The vectors go under a stage of this call alone, which only the row committed with it names: of a unit that is
    // refused, nothing is ever read (design 5.6).
    stage(vectorTable, statements.source(key), offered.map((ordinal, _, stored) => StagedRow(ordinal.toLong, List(StagedValue.Vector(stored)))), vectorRuns).foreach { staged =>
      view.put(AcceptedRow(staged.stage, offered.map((ordinal, digest, _) => ordinal -> digest)).row(acceptedKey(key, taken.id, staged.stage)))
      relyOn(taken)
    }
  }

  def publish(claim: WorkClaim): String = {
    if (index.manifest) { claimed(claim); throw stale }
    sourceId(claim.sourceId); encodable(claim.version)
    checkRule()
    val key = keyOf(claim.sourceId)
    val (read, queued) = (source(key), job(key))
    // The same claim again, while nothing has changed since its publication: the same id.
    val completed = for {
      held <- read
      if held.epoch == claim.epoch && held.version == claim.version && held.digest == ChunkRows.digest(claim.chunks) && held.target == claim.profile && held.eligible
      done <- queued
      if done.id == claim.jobId && done.fence == claim.fence && done.run == claim.run && done.state == JobState.Complete && (!controls || done.preference.contains(claim.preferenceEpoch))
      if preference(held.owners).contains(claim.preferenceEpoch)
      published <- publication(key)
    } yield published.id
    completed.getOrElse {
      val (held, taken) = current(claim, read, queued).getOrElse(throw stale)
      val configured = executable(claim)
      val rows = accepted(key, taken)
      RetrievalChecks(rows.flatMap(_.entries.map(_._1)).distinct.size == claim.chunks.size, "incomplete-generation", "cannot publish partial retrieval generation")
      val head = if (held.parked) materialized(key, held) else held
      val generation = newId()
      // One row that names the stages of the accepted vectors and of the head's chunks: nothing is copied, and every
      // query moves from the earlier publication to this one at the unit's commit.
      view.put(PublicationRow(generation, head.version, configured.id, configured.space.id, head.owners, head.indexed, rows.map(_.stage).distinct).row(key))
      if (head != held) view.put(head.row(key))
      settle(key, taken.copy(state = JobState.Complete, lease = None), Some(head))
      relyOn(taken)
      generation
    }
  }

  def fail(claim: WorkClaim, now: Instant): Option[Instant] = current(claim).map { (key, held, taken) =>
    val retryAt = now.plusNanos(RetrievalUnit.retryDelay(claim.attempt).toNanos).truncatedTo(ChronoUnit.MICROS)
    settle(key, taken.copy(state = JobState.Queued, lease = None, retry = Some(micros(retryAt))), Some(held))
    relyOn(taken)
    retryAt
  }
}
/** A bound of the queue: no row of the queue has a key under a head below `floor`, in the state at the head `at` and
  * in every state after it ([[ClickHouseRetrieval.floorAt]]). */
private[clickhouse] final case class Bound(floor: Long, at: Long)
/** What a unit's claims found of the queue ([[RetrievalViews.learned]]). */
private[clickhouse] final case class Learned(floor: Option[Bound], laidOut: Option[Long])
private[clickhouse] object RetrievalWrites {
  val MicrosPerSecond = 1000000L
  val NanosPerMicro = 1000
  val MillisPerSecond = 1000L
}

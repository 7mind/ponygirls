package ponygirls.retrieval.mongodb

import java.time.Instant
import org.bson.{BSONException, BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.AttributeFilter.Step
import ponygirls.retrieval.lexical.{LexDoc, LexicalRule, WordCandidates}
import scala.concurrent.duration.*

private[mongodb] object StagedView {
  val PageRows = 1024
  val PageBytes = 8 * 1024 * 1024
  val PartBytes = 16 * 1024 * 1024
  val HeaderBytes = 256 * 1024
  val ChunkFields = Vector("chunk", "body", "defaultSegments", "segments", "provenance")
  def invalid(ok: Boolean, reason: String): Unit = RetrievalChecks(ok, "invalid", reason)
  def conflict(ok: Boolean, reason: String): Unit = RetrievalChecks(ok, "conflict", reason)
  def stillLive(ok: Boolean, reason: String): Unit = RetrievalChecks(ok, "stale-claim", reason)
  def complete(ok: Boolean, reason: String): Unit = RetrievalChecks(ok, "incomplete-generation", reason)
  def capacity(): Nothing = throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
  def incomplete(): Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)
  def opaque(value: String): Unit = { invalid(value.nonEmpty, "empty manifest identity"); RetrievalChecks.encodable(value) }
  def valid(pin: ManifestPin): Unit = { opaque(pin.id); opaque(pin.version) }
  def valid(value: ManifestHead): Unit = { valid(value.pin); opaque(value.metadataRevision) }
  def valid(value: ManifestDescription): Vector[ProjectionAttribute] = {
    value.audience.foreach(RetrievalChecks.encodable)
    value.expiresAt.foreach(EpochSeconds.check)
    ProjectionAttribute.canonical(value.attributes)
  }
  def valid(value: InputChunk): Unit = {
    invalid(value.id.nonEmpty, "empty manifest chunk id")
    (Iterator(value.id, value.text, value.provenance.field) ++ value.provenance.pointer ++ value.segments).foreach(RetrievalChecks.encodable)
  }
  def layoutRule(ns: String): BsonDocument = MongoRetrieval.ruleDocument(ns).append("retrievalLayout", Doc.text("manifest-2"))
}

private[mongodb] class StagedView(index: MongoRetrieval, protected val snapshot: ReadUnit) extends RetrievalViews(index, snapshot) {
  import StagedView.*
  import StagedDocuments.{head as decodeHead, life as decodeLife, *}
  import MongoRetrieval.{AdmissionAccounts, AdmissionEdges, LayoutField, LayoutId, Layouts, Sources, Staged}

  override def layout: RetrievalLayout = RetrievalLayout.Manifest
  protected val keys = new StagedKeys(index.ns)
  protected def rows = snapshot.in(Staged)
  protected def get(key: String): Option[Stored] = rows.get(key).map(Stored(Staged, _))
  protected def first(query: Query): Option[Stored] = rows.first(query).map(Stored(Staged, _))
  protected def all(query: Query): Vector[Stored] = rows.all(query).map(Stored(Staged, _))
  protected def installed(id: String): Option[Stored] = get(keys.head(id))
  protected def rootHead(row: Stored): ManifestHead = decodeHead(row.nested("head"))
  protected def rootId(row: Stored): String = row.text("root")
  protected def fence(id: String): Incarnation = get(keys.life(id)).fold(Incarnation.Initial)(decodeLife)
  protected def live(id: String, incarnation: Incarnation): Unit = stillLive(incarnation.live && fence(id) == incarnation, "manifest incarnation is not live")
  protected def token(value: StageToken): Unit = {
    invalid(value.namespace == index.namespace && value.incarnation.live && value.incarnation.epoch >= 0L, "invalid manifest stage token")
    SourceAdmission.checkKey(value.source); opaque(value.version); opaque(value.id)
    identityKey(keys.stage(value))
  }
  protected def token(value: DescriptionToken): Unit = {
    invalid(value.namespace == index.namespace && value.incarnation.live && value.incarnation.epoch >= 0L, "invalid manifest description token")
    SourceAdmission.checkKey(value.source); opaque(value.request)
    identityKey(keys.description(value))
  }
  protected def identityKey(key: String): Unit = if (key.length > HeaderBytes) capacity()

  override private[mongodb] def checkRule(): Boolean = checkBinding((collection, query) => snapshot.in(collection).first(query))
  private def checkBinding(read: (String, Query) => Option[BsonDocument]): Boolean = {
    RetrievalChecks(read(Layouts, Query.id(LayoutId)).exists(_.get(LayoutField) == Doc.int(MongoRetrieval.Layout)), "config", MongoRetrieval.OtherLayout)
    val expected = layoutRule(index.ns)
    val mismatch = "incompatible MongoDB retrieval namespace layout or lexical rule; rebuild required"
    read(Layouts, Query.id(expected.getString("_id").getValue)) match {
      case Some(held) => RetrievalChecks(held == expected, "config", mismatch); true
      case None =>
        val direct = read(Sources, Query(Doc("ns" -> Doc.text(index.ns))).projected(Doc("_id" -> Doc.int(1))))
        RetrievalChecks(direct.isEmpty && read(Staged, keys.occupancy).isEmpty, "config", mismatch)
        false
    }
  }

  protected def stage(value: StageToken): Stored = {
    token(value); live(value.source, value.incarnation)
    get(keys.stage(value)).filter(s => !s.flag("retired") && stageToken(s.nested("token")) == value)
      .getOrElse(throw RetrievalError("stale-claim", "manifest stage is retired or missing"))
  }
  protected def description(value: DescriptionToken): Stored = {
    token(value); live(value.source, value.incarnation)
    get(keys.description(value)).filterNot(_.flag("retired")).getOrElse(throw RetrievalError("stale-claim", "manifest description is retired or missing"))
  }
  protected def policy(owners: Set[String]): (BigInt, Boolean) = policies(owners,
    (collection, filter) => snapshot.in(collection).all(Query(filter)))
  private def policies(owners: Set[String], fetch: (String, BsonDocument) => Vector[BsonDocument]): (BigInt, Boolean) = index.preferences match {
    case None => (BigInt(0), true)
    case Some(documents) =>
      val ids = ownerKeys(owners)
      var epoch = BigInt(0)
      var allowed = ids.nonEmpty
      runs(ids).foreach { batch =>
        val found = fetch(documents.collection, queries.keyed(batch)).iterator.map { raw =>
          val stored = Stored(documents.collection, raw)
          stored.id -> Preference.of(stored)
        }.toMap
        batch.foreach { key =>
          val p = found.getOrElse(key, Preference.inherited)
          epoch += p.epoch
          allowed = p.allows(documents.defaultEnabled) && allowed
        }
      }
      (epoch, allowed)
  }

  override def incarnation(id: String): Incarnation = { SourceAdmission.checkKey(id); checkRule(); fence(id) }
  override def manifestHead(id: String): Option[ManifestHead] = { SourceAdmission.checkKey(id); checkRule(); installed(id).map(rootHead) }
  override def collectionCheckpoint: Long = { checkRule(); get(keys.checkpoint).fold(0L)(_.long("next")) }
  override def collectionBacklog: CollectionBacklog = {
    checkRule()
    val time = Doc.text(s"$$${WorkOrigin.Time}")
    val purge = Doc.text(s"$$${WorkOrigin.Purge}")
    def eq(left: BsonValue, right: BsonValue): BsonDocument = Doc("$eq" -> Doc.array(Vector(left, right)))
    def sum(value: BsonValue): BsonDocument = Doc("$sum" -> value)
    def min(value: BsonValue): BsonDocument = Doc("$min" -> value)
    def cond(test: BsonDocument, yes: BsonValue, no: BsonValue): BsonDocument = Doc("$cond" -> Doc.array(Vector(test, yes, no)))
    val valid = Doc("$and" -> Doc.array(Vector(eq(Doc("$type" -> time), Doc.text("long")), eq(Doc("$type" -> purge), Doc.text("bool")))))
    val pipeline = Vector(Doc("$match" -> StagedKeys.prefixCondition(keys.workPrefix)), Doc("$group" -> Doc(
      "_id" -> BsonNull.VALUE,
      "items" -> sum(Doc.long(1L)),
      "invalid" -> sum(cond(valid, Doc.long(0L), Doc.long(1L))),
      "oldest" -> min(time),
      "oldestPurge" -> min(cond(eq(purge, Doc.flag(true)), time, BsonNull.VALUE)))))
    rows.aggregate(pipeline, None) match {
      case Vector() => CollectionBacklog(0L, None, None)
      case Vector(raw) =>
        val result = Stored(Staged, raw)
        val items = result.long("items")
        if (items <= 0L || result.long("invalid") != 0L) throw MongoFailure.stored(Staged, WorkOrigin.Time)
        CollectionBacklog(items, Some(Instant.ofEpochMilli(result.long("oldest"))),
          result.longOption("oldestPurge").map(Instant.ofEpochMilli))
      case _ => throw MongoFailure.stored(Staged, "collection backlog")
    }
  }
  override def stageStatus(value: StageToken): StageStatus = {
    checkRule()
    val held = stage(value)
    val verification = Fields.nested(held, "verified").map(v => SealProgress(v.int("cursor"), v.flag("sealed")))
    val receipt = installed(value.source).filter(rootId(_) == value.id).map(rootHead(_).pin)
    StageStatus(progress(held.nested("progress")), verification, receipt)
  }

  override def requireCurrent(claim: WorkClaim): Unit = {
    SourceAdmission.checkKey(claim.sourceId); opaque(claim.version); checkRule()
    throw RetrievalError("stale-claim", "manifest layouts have no retrieval claims")
  }
  override def accepted(claim: WorkClaim, firstOrdinal: Int, count: Int): Option[List[List[Double]]] = {
    requireCurrent(claim); throw MongoFailure.stored(Staged, "claim")
  }
  override private[mongodb] def due(leaseSeconds: Int, now: java.time.Instant): Option[Due] = {
    invalid(leaseSeconds >= 1 && leaseSeconds <= RetrievalUnit.MaxLeaseSeconds, "invalid lease duration")
    checkRule()
    None
  }

  private final class Read(val time: ReadDeadline.Running, limits: SearchLimits) {
    private val budget = new SearchBudget(limits)
    private def within(): Option[FiniteDuration] = time.remainingNanos.map { ns =>
      val left = ns.nanos
      if (left < 1.milli) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      left.min(snapshot.statementLimit)
    }
    private def bson(value: org.bson.conversions.Bson): BsonDocument =
      value.toBsonDocument(classOf[BsonDocument], com.mongodb.MongoClientSettings.getDefaultCodecRegistry)
    def fetch(collection: String, query: Query): Vector[BsonDocument] = {
      val stages = Vector(Doc("$match" -> bson(query.filter))) ++ query.sort.map(x => Doc("$sort" -> bson(x))) ++
        Option.when(query.skip > 0)(Doc("$skip" -> Doc.int(query.skip))) ++ query.limit.map(x => Doc("$limit" -> Doc.int(x))) ++
        query.projection.map(x => Doc("$project" -> bson(x)))
      aggregate(collection, stages)
    }
    def aggregate(collection: String, stages: Seq[BsonDocument], restricted: Boolean = false): Vector[BsonDocument] = {
      val from = snapshot.in(collection)
      time.run(budget.fetchRank(from, stages)(pipeline => time.run {
        if (restricted) RankingScan.checkRankCommand(from.name, pipeline, limits.scopeCommandBytes)
        rankAggregate(from, pipeline, within())
      }))
    }
    def first(collection: String, query: Query): Option[BsonDocument] = fetch(collection, query.limited(1)).headOption
    def binding(): Unit = { time.run(checkBinding(first)); () }
    def row(key: String): Option[Stored] = first(Staged, Query.id(key)).map(Stored(Staged, _))
    def scanned(query: Query): Vector[Stored] = fetch(Staged, query).map(Stored(Staged, _))
    def consent(owners: Set[String]): Boolean = policies(owners, (collection, filter) => fetch(collection, Query(filter)))._2
    def candidateBounds(count: Long): Unit = if (count > index.searchLimits.candidates) capacity()
  }
  private def withRead[A](deadline: ReadDeadline = ReadDeadline.StoreDefault)(operation: Read => A): A = {
    val time = deadline.start()
    time.run(operation(new Read(time, index.searchLimits)))
  }
  private def metadataRoot(current: Stored, read: Read): Stored = {
    val root = read.row(current.text("meta")).filterNot(_.flag("retired")).getOrElse(incomplete())
    if (root.text("root") != rootHead(current).metadataRevision || root.int("next") != root.int("count")) incomplete()
    root
  }
  private def pairs(current: Stored, read: Read, fields: Option[Set[AttributeKey]]): Iterator[ProjectionAttribute] = {
    val root = metadataRoot(current, read)
    val project = fields.map { wanted =>
      Doc("first" -> Doc.int(1), "count" -> Doc("$size" -> Doc.text("$pairs")), "pairs" -> Doc("$filter" -> Doc("input" -> Doc.text("$pairs"),
        "as" -> Doc.text("pair"), "cond" -> Doc("$in" -> Doc.array(Vector(Doc.text("$$pair.k"), Doc.texts(wanted.map(_.value))))))))
    }
    Iterator.unfold(0) { next =>
      read.time.check()
      Option.when(next < root.int("count")) {
        val key = keys.page(root.text("root"), next)
        val page = project.fold(read.row(key)) { projection =>
          read.first(Staged, Query.id(key).projected(projection)).map(Stored(Staged, _))
        }.getOrElse(incomplete())
        val found = attrs(page, "pairs")
        val count = if (project.nonEmpty) page.int("count") else found.size
        if (page.int("first") != next || count <= 0 || count > PageRows || next.toLong + count > root.int("count")) incomplete()
        found -> (next + count)
      }
    }.flatten
  }
  protected def metadataMatches(current: Stored, expected: Vector[ProjectionAttribute]): Boolean = withRead() { read =>
    metadataRoot(current, read).int("count") == expected.size && pairs(current, read, None).sameElements(expected.iterator)
  }
  private val EmptyAnalysis = LexDoc(LexicalRule.id, Vector.empty)
  private def analysis(row: Stored): LexDoc = LexicalPages.analysis(Iterator.single(row.bytes("analysis")))
  private def required[A](read: => A): A = try read catch {
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => incomplete()
    case _: BSONException | _: IllegalArgumentException | _: NullPointerException => incomplete()
  }
  private def storedVector(piece: Stored): Option[Array[Float]] =
    if (Option(piece.document.get("vector")).exists(_.isNull)) None else Some(piece.vector("vector"))
  private def checkedVector(piece: Stored, binding: ManifestMode): Option[Array[Float]] = required {
    val v = storedVector(piece)
    binding match {
      case ManifestMode.WordsOnly => if (v.nonEmpty) incomplete()
      case ManifestMode.Vectors(profile, form) =>
        if (!v.exists(x => x.length == profile.space.dimensions && x.exists(_ != 0f) && x.forall(_.isFinite) &&
          (form == ManifestVectorForm.Float32 || x.forall(f => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(f)) == f)))) incomplete()
    }
    v
  }
  private def logical(read: Read, root: String, first: Int, count: Int, fields: Vector[String])(visit: (Int, Stored) => Unit): Unit = {
    if (count > 0) {
      val prefix = keys.ranges(root)
      val from = keys.range(root, first)
      val end = first + count
      val predecessor = if (first == 0) from else read.scanned(StagedKeys.predecessor(prefix, from)).headOption.fold(from)(_.id)
      var rangeAt = predecessor
      var inclusive = true
      var next = first
      val past = keys.range(root, end)
      while (next < end) {
        val ranges = read.scanned(Query(Doc("_id" -> Doc((if (inclusive) "$gte" else "$gt") -> Doc.text(rangeAt), "$lt" -> Doc.text(past))))
          .sorted(StagedKeys.ascending).limited(RetrievalViews.ScopeKeysPerRead))
        if (ranges.isEmpty) incomplete()
        ranges.foreach { range =>
          val logical = range.int("first")
          val n = range.int("count")
          val offset = range.int("offset")
          val lo = math.max(logical, first)
          val hi = math.min(logical.toLong + n, end.toLong).toInt
          val origin = range.text("origin")
          val part = read.row(keys.part(origin)).getOrElse(incomplete())
          if (lo != next || hi <= lo || n <= 0 || n > PageRows || offset < 0 || offset.toLong + n > part.int("count")) incomplete()
          var at = offset + (lo - logical)
          val until = offset + (hi - logical)
          while (at < until) {
            val last = math.min(until, at + RetrievalViews.ScopeKeysPerRead)
            val address = Doc("_id" -> Doc("$gte" -> Doc.text(keys.piece(origin, at)), "$lt" -> Doc.text(keys.piece(origin, last))))
            val seek = Query(address).sorted(StagedKeys.ascending)
            val selected = if (fields.isEmpty) seek else seek.projected(Doc(("slot" +: fields).map(_ -> Doc.int(1))*))
            val pieces = read.scanned(selected)
            if (pieces.size != last - at) incomplete()
            pieces.foreach { piece =>
              read.time.check()
              if (piece.int("slot") != at || piece.id != keys.piece(origin, at)) incomplete()
              visit(next, piece)
              at += 1
              next += 1
            }
          }
        }
        rangeAt = ranges.last.id
        inclusive = false
      }
      if (next != end) incomplete()
    }
  }
  private def fromId(current: Stored, id: String, read: Read): Option[Stored] = {
    val marker = keys.seen(rootId(current), id)
    if (marker.length > PageBytes) None
    else read.row(marker).flatMap { address =>
      val origin = address.text("origin")
      if (read.row(keys.part(origin)).isEmpty) incomplete()
      Some(read.row(keys.piece(origin, address.int("slot"))).getOrElse(incomplete()))
    }
  }
  private def headers(scope: RetrievalScope, order: SourceOrder, read: Read): Iterator[Stored] = {
    scope.among match {
      case Some(ids) =>
        val ordered = ids.values.toVector.sortBy(order.key).map(keys.head)
        runs(ordered).iterator.flatMap { batch =>
          val byId = read.scanned(Query(queries.keyed(batch))).iterator.map(h => h.id -> h).toMap
          batch.iterator.flatMap(byId.get)
        }
      case None =>
        val prefix = StagedKeys.prefixCondition(keys.headPrefix)
        val field = if (order == SourceOrder.Encoded) "encoded" else "_id"
        Iterator.unfold(Option.empty[String]) { after =>
          val filter = queries.all(Vector(prefix) ++ after.map(key => Doc(field -> Doc("$gt" -> Doc.text(key)))))
          val page = read.scanned(Query(filter).sorted(Doc(field -> Doc.int(1))).limited(RetrievalViews.ScopeKeysPerRead))
          page.lastOption.map(last => page -> Some(last.text(field)))
        }.flatten
    }
  }

  private final class Scope(scope: RetrievalScope, read: Read, envelope: Boolean) {
    // Same validation and command envelope as Direct; metadata pairs themselves live outside the head.
    new RetrievalScopePlan(queries, index.ns, scope.copy(among = None), Option.when(envelope)(index.searchLimits.scopeCommandBytes), () => None, _ => false)
    private val program = AttributeFilter.compile(scope.filters)
    private val wanted = program.steps.collect { case Step.Atom(leaf) => RetrievalScopePlan.attributeKey(leaf) }.toSet
    private def exists(collection: String, key: String): Boolean = read.first(collection, Query.id(key).projected(Doc("_id" -> Doc.int(1)))).nonEmpty
    private lazy val readerEnabled = scope.admission match {
      case SourceAdmission.Reader(reader) => exists(AdmissionAccounts, keyOf(reader))
      case _ => true
    }
    /** Whether `owner`'s source is shared with `reader`: the owner's edges are walked, and each one examined must
      * be able to name a group (otherwise the read ends `stored-row`); each whose group names an existing edge of the
      * reader is evidence of the grant. Both ends of that pair are bound to the account, group and key they state
      * before the read grants, in this snapshot. A well-formed edge that names no edge of the reader is not read further. */
    private def shares(reader: String, owner: String): Boolean = {
      val from = keyOf(owner)
      val to = keyOf(reader)
      from == to || (exists(AdmissionAccounts, from) && Iterator.unfold(Option.empty[String]) { after =>
        val p = from + "/"
        val query = after.fold(StagedKeys.scan(p))(StagedKeys.seek(p, _))
        val page = read.fetch(AdmissionEdges, query.projected(MongoAdmissionEdgeCheck.bound(from)).limited(RetrievalViews.ScopeKeysPerRead))
        page.lastOption.map(last => page -> Some(Stored(AdmissionEdges, last).id))
      }.flatten.exists { owned =>
        val group = MongoAdmissionEdgeCheck.group(owned)
        read.first(AdmissionEdges, Query.id(s"$to/$group").projected(MongoAdmissionEdgeCheck.bound(to))).exists { matched =>
          MongoAdmissionEdgeCheck.contributing(owned, from, group)
          MongoAdmissionEdgeCheck.matched(matched, group)
          true
        }
      })
    }
    def eligible(current: Stored): Boolean = {
      val h = header(current.nested("header"))
      val id = current.text("source")
      h.eligible && (scope.includeArchived || !h.archived) && h.expiresAt.forall(_.value > scope.now.value) &&
        scope.among.forall(_.values(id)) && readerEnabled && (scope.admission match {
          case p: Principals => h.audience.exists(p.values)
          case SourceAdmission.Reader(reader) => current.nested("identity").textOption("admissionOwner").exists(shares(reader, _))
        })
    }
    def matchesPairs(root: String): Boolean = program.holds { leaf =>
      import AttributeFilter.{Equal, Range}
      val pair = leaf match {
        case Equal(key, value) => Doc("k" -> Doc.text(key.value), "v" -> Doc.text(value.value))
        case Range(key, from, to) =>
          val bounds = from.map(v => "$gte" -> Doc.text(v.value)).toVector ++ to.map(v => "$lte" -> Doc.text(v.value))
          val matchKey = Doc("k" -> Doc.text(key.value))
          if (bounds.nonEmpty) matchKey.append("v", Doc(bounds*)) else matchKey
      }
      val predicate = queries.all(Vector(StagedKeys.prefixCondition(keys.pages(root)), Doc("pairs" -> Doc("$elemMatch" -> pair))))
      read.first(Staged, Query(predicate).projected(Doc("_id" -> Doc.int(1)))).nonEmpty
    }
    def select(current: Stored, extra: Set[AttributeKey]): (() => Vector[ProjectionAttribute], Boolean) = {
      val needed = wanted ++ extra
      lazy val data = if (needed.isEmpty) Vector.empty else pairs(current, read, Some(needed)).toVector
      lazy val byKey = data.groupMap(_.key)(_.value)
      (() => data) -> (eligible(current) && program.holds(RetrievalScopePlan.leafHolds(_, byKey)))
    }
  }

  private def binding(row: Stored): ManifestMode = mode(row.nested("identity"), "mode")
  private def compatible(row: Stored, active: RetrievalProfile): Boolean = binding(row) match {
    case ManifestMode.Vectors(profile, _) => profile == active
    case ManifestMode.WordsOnly => false
  }
  private def owners(row: Stored): Set[String] = row.nested("identity").texts("owners").toSet

  private final class Scan(read: Read, scope: RetrievalScope, ordinary: Boolean) extends RankingInput {
    import RankingScan.{Publication, Selected}
    private val scopeFilter = new Scope(scope, read, envelope = !ordinary)
    private var candidates = 0L
    def checkScope(selection: RetrievalScope): Unit = { new Scope(selection, read, envelope = true); () }
    def checkRule(): Unit = read.binding()
    private def rankHeaders(scanOrder: SourceOrder, restriction: Option[RankRestriction]): Iterator[Stored] = restriction match {
      case None => headers(scope, scanOrder, read)
      case Some(ids) =>
        RankingScan.restrictedIds(scope, ids, read.time).grouped(RetrievalViews.ScopeKeysPerRead).flatMap { batch =>
          val byKey = batch.iterator.map(id => keys.head(id) -> id).toMap
          val stages = Vector(RetrievalScopePlan.matching(queries.keyed(byKey.keys)))
          read.aggregate(Staged, stages, restricted = true).iterator.map { raw =>
            val current = Stored(Staged, raw)
            if (!byKey.get(current.id).contains(current.text("source"))) incomplete()
            current
          }
        }
    }
    def selected(publications: Boolean, only: Option[RetrievalProfile], attributes: Set[AttributeKey], order: SourceOrder,
      scanOrder: SourceOrder, restriction: Option[RankRestriction]): Iterator[(Stored, Selected)] = rankHeaders(scanOrder, restriction).flatMap { current =>
      read.time.check()
      val (load, scoped) = scopeFilter.select(current, attributes)
      Option.when(scoped && only.forall(compatible(current, _)) && read.consent(owners(current))) {
        val h = rootHead(current)
        val id = current.text("source")
        val root = rootId(current)
        val pub = Option.when(publications)(binding(current) match {
          case ManifestMode.WordsOnly => Publication(h.pin.id, root, "", "")
          case ManifestMode.Vectors(p, _) => Publication(h.pin.id, root, p.id, p.space.id)
        })
        val metadata = if (attributes.isEmpty) current else Stored(Staged, changed(current, "attributes" -> attrs(load())))
        metadata -> Selected(id, order.key(id), h.pin.version, pub, Head(root, current.nested("identity").int("count"), Vector.empty))
      }
    }
    def pieces(head: Head, analyzed: Boolean)(visit: (Int, Long, String, () => LexDoc) => Unit): Unit = {
      val fields = Vector("chunk", "legacyOrdinal") ++ Option.when(analyzed)("analysis")
      logical(read, head.id, 0, head.count, fields) { (slot, piece) =>
        if (ordinary) { candidates += 1L; read.candidateBounds(candidates) }
        lazy val doc = if (analyzed) required(analysis(piece)) else EmptyAnalysis
        val tie = required(ordinal(piece)).at(slot).fold(Long.MaxValue)(_.toLong)
        visit(slot, tie, piece.text("chunk"), () => doc)
      }
    }
    def distances(selected: Selected, wanted: Array[Double]): Array[Double] = {
      val distances = Array.fill(selected.head.count)(Double.NaN)
      logical(read, selected.head.id, 0, selected.head.count, Vector("vector")) { (slot, piece) =>
        val stored = try storedVector(piece) catch {
          case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => None
          case _: BSONException | _: IllegalArgumentException => None
        }
        val scored = stored.filter(_.forall(_.isFinite)).flatMap(RankingScan.score(_, wanted))
        if (ordinary && scored.isEmpty) incomplete()
        scored.foreach(d => distances(slot) = d)
      }
      distances
    }
  }
  override private[mongodb] def rankingInput(scope: RetrievalScope, time: ReadDeadline.Running): RankingInput = new Scan(new Read(time, index.searchLimits), scope, ordinary = false)

  override def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = withRead() { read =>
    import RetrievalMode.*
    invalid(query.text.length <= RetrievalUnit.MaxQueryLength && query.offset >= 0 && query.limit >= 1, "invalid retrieval query")
    val semantic = query.mode != Lexical
    val limit = RankRequest.rankingLimit(query.mode, index.candidatesPerLeg)
    invalid(!semantic || query.offset.toLong < limit, "offset exceeds candidate ranking window")
    val profile = Option.when(semantic) {
      val p = index.profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      Singles.of(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)), p.space.dimensions)
      p
    }
    invalid(!query.text.contains('\u0000'), "invalid retrieval query")
    if (semantic && limit > Int.MaxValue.toLong) capacity()
    val plan = Option.when(query.mode != Semantic)(LexicalRule.compileWeb(query.text))
    val request = RankRequest(query.scope, query.mode, plan, Vector.empty, HybridReach.Embedded, WordCandidates.AllMatches,
      SemanticWindow.Sources, RankRequest.SemanticScan.BestEffort, SourceOrder.Encoded, 1,
      if (semantic) RankPage.WholeWindow else RankPage.Page(query.offset, query.limit), ReadDeadline.StoreDefault)
    val rank = new RetrievalRanking(index, this).ranked(request, vector, read.time, (scope, _) => new Scan(read, scope, ordinary = true), validate = false)
    val selected = if (semantic) rank.refs.iterator.drop(query.offset).take(query.limit) else rank.refs.iterator
    val hits = selected.map { ref =>
      val current = read.row(keys.head(ref.source)).getOrElse(incomplete())
      val c = fromId(current, ref.chunkId, read).map(chunk).getOrElse(incomplete())
      RetrievalHit(ref.source, ref.version, rootHead(current).pin.id, profile.map(_.id), profile.map(_.space.id), c, ref.score)
    }.toList
    RetrievalPage(hits, rank.total, rank.countScope, Option.when(semantic)(limit.toInt), 0L)
  }

  override def visible(query: RetrievalQuery, id: String): Boolean = visible(query, id, None)
  override def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = visible(query, hit.id, Some(hit))
  private def visible(query: RetrievalQuery, id: String, hit: Option[RetrievalHit]): Boolean = withRead() { read =>
    val scope = new Scope(query.scope, read, envelope = true)
    read.binding()
    SourceAdmission.checkKey(id)
    hit.foreach(h => { opaque(h.version); opaque(h.generation); valid(h.chunk) })
    read.row(keys.head(id)).exists { current =>
      val profile = index.profile.filter(compatible(current, _))
      val lexical = query.mode == RetrievalMode.Lexical
      scope.select(current, Set.empty)._2 && (lexical || profile.nonEmpty) && read.consent(owners(current)) && hit.forall { named =>
        val pin = rootHead(current).pin
        val executable = if (lexical) None else profile
        pin == ManifestPin(named.version, named.generation) && executable.map(_.id) == named.profile && executable.map(_.space.id) == named.embeddingSpace &&
          fromId(current, named.chunk.id, read).exists { piece =>
            chunk(piece) == named.chunk && (lexical || checkedVector(piece, binding(current)).nonEmpty)
          }
      }
    }
  }

  override def outstanding(sources: Seq[SourceProjection]): Outstanding = withRead() { read =>
    invalid(sources.map(_.id).distinct.size == sources.size, "outstanding asks for duplicate source ids")
    read.binding()
    val changed = sources.iterator.filter { offered =>
      val desc = ManifestDescription(offered.attributes, offered.audience, offered.eligible, offered.archived, offered.expiresAt)
      val prepared = try {
        SourceAdmission.checkKey(offered.id); opaque(offered.version)
        offered.owners.foreach(SourceAdmission.checkKey); offered.admissionOwner.foreach(SourceAdmission.checkKey)
        val count = offered.chunks.size
        invalid(count <= RetrievalUnit.MaxManifestPieces, "invalid manifest projection")
        val ids = scala.collection.mutable.HashSet.empty[String]
        offered.chunks.foreach { c =>
          invalid(ids.add(c.id), "invalid manifest projection")
          valid(c)
        }
        Some(valid(desc) -> count)
      } catch { case e: RetrievalError if e.code == "invalid" => None }
      !prepared.exists { (supplied, count) =>
        read.row(keys.head(offered.id)).exists { current =>
          val identity = current.nested("identity")
          rootHead(current).pin.version == offered.version && owners(current) == offered.owners &&
            identity.textOption("admissionOwner") == offered.admissionOwner && identity.int("count") == count &&
            (binding(current) == ManifestMode.WordsOnly || index.profile.exists(compatible(current, _))) &&
            header(current.nested("header")) == desc.copy(attributes = Vector.empty) && pairs(current, read, None).sameElements(supplied.iterator) && {
              var same = true
              val next = offered.chunks.iterator
              logical(read, rootId(current), 0, identity.int("count"), ChunkFields)((_, p) => if (chunk(p) != next.next()) same = false)
              same
            }
        }
      }
    }.map(_.id).toSet
    Outstanding(changed, Set.empty)
  }

  override def manifestRecords(after: Option[String], limit: Int): List[ManifestRecord] = withRead() { read =>
    after.foreach(SourceAdmission.checkKey)
    invalid(limit > 0, "invalid manifest record limit")
    if (limit > PageRows) capacity()
    read.binding()
    val prefix = keys.headPrefix
    val page = after.fold(StagedKeys.scan(prefix))(id => StagedKeys.seek(prefix, keys.head(id)))
    read.scanned(page.limited(limit)).map { current =>
      val identity = current.nested("identity")
      ManifestRecord(current.text("source"), decodeLife(current.nested("incarnation")), rootHead(current), binding(current),
        header(current.nested("header")).copy(attributes = pairs(current, read, None).toVector), owners(current),
        identity.textOption("admissionOwner"), identity.int("count"), identity.text("digest"))
    }.toList
  }
  override def manifestPieces(id: String, pin: ManifestPin, first: Int, count: Int): Vector[ManifestPiece] = withRead() { read =>
    SourceAdmission.checkKey(id); valid(pin)
    invalid(first >= 0 && count > 0, "invalid manifest sample range")
    if (count > PageRows) capacity()
    read.binding()
    val current = read.row(keys.head(id)).filter(rootHead(_).pin == pin).getOrElse(throw RetrievalError("conflict", "manifest pin is not current"))
    invalid(first.toLong + count <= current.nested("identity").int("count"), "manifest sample is outside the version")
    val result = Vector.newBuilder[ManifestPiece]
    required(logical(read, rootId(current), first, count, Vector.empty) { (ordinal, p) =>
      val c = chunk(p)
      if (analysis(p) != LexicalRule.analyze(c.segments)) incomplete()
      val v = checkedVector(p, vectors(current.nested("identity")).getOrElse(ManifestMode.WordsOnly)).map(_.iterator.map(_.toDouble).toList)
      result += ManifestPiece(ordinal, c.id, HeldProgress.pieceDigest(RestorePiece(c, StagedDocuments.ordinal(p), v)), v.nonEmpty)
    })
    result.result()
  }

  override def publishedVectors(id: String, pin: ManifestPin, first: Int, count: Int, deadline: ReadDeadline)(proof: HeldProof): PublishedVectors = {
    val time = deadline.start()
    time.run {
      SourceAdmission.checkKey(id); valid(pin)
      invalid(first >= 0 && (count > 0 || (first == 0 && count == 0)), "invalid held vector range")
      if (count > PageRows) capacity()
      val read = new Read(time, index.searchLimits.copy(bytes = index.searchLimits.bytes.min(PartBytes.toLong)))
      read.binding()
      required {
        val current = read.row(keys.head(id)).filter(rootHead(_).pin == pin)
          .getOrElse(throw RetrievalError("conflict", "held publication pin is not current"))
        val incarnation = decodeLife(current.nested("incarnation"))
        conflict(current.text("source") == id && incarnation.live && read.row(keys.life(id)).exists(decodeLife(_) == incarnation),
          "held publication incarnation is not current")
        val identity = current.nested("identity")
        val attributed = owners(current)
        conflict(attributed.nonEmpty, "named publication has no held attribution")
        val binding = vectors(identity).getOrElse(throw RetrievalError("conflict", "named publication does not hold vectors"))
        val size = identity.int("count")
        val digest = identity.text("digest")
        invalid(first.toLong + count <= size && (count > 0 || size == 0), "held vector range outside publication")
        val attempt = StageToken(index.namespace, id, incarnation, pin.version, pin.id)
        val stored = read.row(keys.stage(attempt)).getOrElse(incomplete())
        if (rootId(current) != pin.id || stored.flag("retired") || stageToken(stored.nested("token")) != attempt ||
          stored.nested("identity").document != identity.document || !Fields.nested(stored, "verified").exists(v =>
            v.flag("sealed") && progress(v.nested("progress")) == StageProgress(size, digest))) incomplete()
        val held = HeldPublication(index.namespace, id, incarnation, pin, attributed, identity.textOption("admissionOwner"),
          rule(identity.nested("rule")), binding, size, digest)
        time.run(HeldAccess.Export(held).requireProof(proof))
        val pieces = Vector.newBuilder[PublishedVector]
        logical(read, rootId(current), first, count, Vector("chunk", "vector", "legacyOrdinal")) { (slot, piece) =>
          val components = checkedVector(piece, binding).getOrElse(incomplete())
          pieces += PublishedVector(slot, piece.text("chunk"), ordinal(piece), components.iterator.map(_.toDouble).toList)
        }
        PublishedVectors(held, pieces.result())
      }
    }
  }

  override private[mongodb] def indexState(now: java.time.Instant, within: Option[FiniteDuration]): IndexState =
    throw RetrievalError("config", "manifest layouts have no retrieval jobs")

  private def valueDeadline(budget: ValuesBudget): ReadDeadline = budget match {
    case ValuesBudget.Unrestricted => ReadDeadline.StoreDefault
    case ValuesBudget.Admitted(within, _) => ReadDeadline.Within(within)
  }
  private def valueReader(read: Read): StagedValues = new StagedValues(keys, read.time,
    stages => read.aggregate(Staged, stages).map(Stored(Staged, _)), (scope, corpus) => {
      val filter = new Scope(scope, read, envelope = true)
      read.binding()
      val heads = headers(scope, SourceOrder.Utf8, read).filter(current =>
        filter.eligible(current) && ((corpus == ValueCorpus.Heads && !current.nested("identity").document.containsKey("held")) ||
          read.consent(owners(current))))
      val roots = heads.map { current =>
        val root = metadataRoot(current, read)
        root.text("root") -> StagedValues.Root(current.id, root.int("count"))
      }.toMap
      StagedValues.Candidates(roots, filter.matchesPairs)
    }, (key, revision) => read.first(Staged, Query.id(key).projected(Doc("head.revision" -> Doc.int(1))))
      .exists(r => Stored(Staged, r).nested("head").text("revision") == revision))

  override def values(query: ValuesQuery): List[ValueCount] = withRead(valueDeadline(query.budget))(valueReader(_).values(query))
  override def facets(query: FacetsQuery): List[FacetValueCount] = withRead(valueDeadline(query.budget))(valueReader(_).facets(query))
}

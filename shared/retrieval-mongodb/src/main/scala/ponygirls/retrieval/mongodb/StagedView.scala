package ponygirls.retrieval.mongodb

import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.*

private[mongodb] object StagedView {
  val PageRows = 1024
  val PageBytes = 8 * 1024 * 1024
  val PartBytes = 16 * 1024 * 1024
  val HeaderBytes = 256 * 1024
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
  def layoutRule(ns: String): BsonDocument = MongoRetrieval.ruleDocument(ns).append("retrievalLayout", Doc.text("manifest"))
}

private[mongodb] class StagedView(index: MongoRetrieval, protected val snapshot: ReadUnit) extends RetrievalViews(index, snapshot) {
  import StagedView.*
  import StagedDocuments.{head as decodeHead, life as decodeLife, *}
  import MongoRetrieval.{AdmissionAccounts, AdmissionEdges, Layouts, Sources, Staged}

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
    RetrievalChecks(read(Layouts, Query.id("layout")).exists(_.get("n") == Doc.int(MongoRetrieval.Layout)), "config", MongoRetrieval.OtherLayout)
    val expected = layoutRule(index.ns)
    val mismatch = "incompatible MongoDB retrieval namespace layout or lexical rule; rebuild required"
    read(Layouts, Query.id(expected.getString("_id").getValue)) match {
      case Some(held) => RetrievalChecks(held == expected, "config", mismatch); true
      case None =>
        val direct = read(Sources, Query(Doc("ns" -> Doc.text(index.ns))).projected(Doc("_id" -> Doc.int(1))))
        val facts = Vector(AdmissionAccounts, AdmissionEdges).exists(c => read(c, StagedKeys.prefix(index.ns + "/")).nonEmpty)
        RetrievalChecks(direct.isEmpty && !facts && read(Staged, StagedKeys.prefix(s"l/${index.ns}/")).isEmpty, "config", mismatch)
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
  override def stageStatus(value: StageToken): StageStatus = {
    checkRule()
    val held = stage(value)
    val verification = Fields.nested(held, "verified").map(v => SealProgress(v.nested("progress").int("next"), v.flag("sealed")))
    val receipt = installed(value.source).filter(rootId(_) == value.id).map(rootHead(_).pin)
    StageStatus(progress(held.nested("progress")), verification, receipt)
  }

  override def requireCurrent(claim: WorkClaim): Unit = {
    sourceId(claim.sourceId); encodable(claim.version); checkRule()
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

  protected def metadataMatches(current: Stored, expected: Vector[ProjectionAttribute]): Boolean = {
    val root = get(current.text("meta")).filterNot(_.flag("retired")).getOrElse(incomplete())
    root.int("count") == expected.size && all(StagedKeys.scan(keys.pages(root.text("root"))))
      .iterator.flatMap(p => attrs(p, "pairs")).sameElements(expected.iterator)
  }
}

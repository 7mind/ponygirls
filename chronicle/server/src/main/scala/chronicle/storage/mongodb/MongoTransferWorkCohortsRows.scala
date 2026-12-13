package chronicle.storage.mongodb

import chronicle.OwnerReindexOutcome
import java.time.Instant
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Stored, WriteUnit}
import scala.util.Try

/** Product request and member formats. A member can outlive its captured run and all three pins. */
private[mongodb] object MongoTransferWorkCohortsRows {
  import Rebuilds.{memberKey, members, requestKey, requests}

  final case class Binding(owner: String, request: UUID, profile: String) {
    def id: String = requestKey(owner, request)
  }
  final case class Request(owner: String, request: UUID, profile: String, hash: String, created: Instant,
    outcome: OwnerReindexOutcome, purgedComplete: Long, purgedSuperseded: Long) {
    def id: String = requestKey(owner, request)
    def binding: Binding = Binding(owner, request, profile)
  }

  enum PublicationId {
    case Recorded(id: Option[UUID])
    // Old flags still govern ordinary status and retirement, but do not prove an original UUID or its absence.
    case Legacy(wasFulfilled: Boolean)

    def fulfilled: Boolean = this match {
      case Recorded(id) => id.nonEmpty
      case Legacy(flag) => flag
    }
  }

  final case class Member(owner: String, request: UUID, source: UUID, revision: Int, job: UUID, run: UUID, epoch: Long, profile: String,
    previous: PublicationId, completion: PublicationId, retirement: PublicationId) {
    def parent: String = requestKey(owner, request)
    def id: String = memberKey(parent, source)
  }

  private val Previous = "previousGeneration"
  private val Completed = "completedGeneration"
  private val Retired = "retirementGeneration"
  private val ReceiptProfile = "receiptProfile"
  private val Queued = "queued"
  private val Already = "alreadyCurrent"

  def broken(collection: Collection, field: String): Nothing = throw MongoFailure.stored(collection.name, field)
  def uuid(collection: Collection, field: String, text: String): UUID =
    Try(UUID.fromString(text)).toOption.filter(_.toString == text).getOrElse(broken(collection, field))
  private def uuidText(id: UUID): org.bson.BsonValue = Doc.text(id.toString)

  private def split(collection: Collection, id: String): (String, String) = {
    val slash = id.indexOf(Keys.Separator)
    if (slash < 0 || id.indexOf(Keys.Separator, slash + 1) >= 0) broken(collection, "_id")
    id.substring(0, slash).replace("%2F", "/").replace("%25", "%") -> id.substring(slash + 1)
  }
  def namedRequest(id: String): (String, UUID) = {
    val (owner, suffix) = split(requests, id)
    val request = uuid(requests, "_id", suffix)
    if (requestKey(owner, request) != id) broken(requests, "_id")
    owner -> request
  }
  def namedMember(id: String): (String, UUID, UUID) = {
    val (parent, suffix) = split(members, id)
    val (owner, request) = namedRequest(parent)
    val source = uuid(members, "_id", suffix)
    if (memberKey(parent, source) != id) broken(members, "_id")
    (owner, request, source)
  }

  def requestDocument(row: Request): BsonDocument = {
    val result = row.outcome
    if (result.requestId != row.request) broken(requests, "request")
    val base = Doc("_id" -> Doc.text(row.id), "owner" -> Doc.text(row.owner), "request" -> uuidText(row.request), "profile" -> Doc.text(row.profile),
      "hash" -> Doc.text(row.hash), "created" -> Doc.instant(row.created), "heads" -> Doc.long(result.heads), "invalidated" -> Doc.long(result.invalidatedClaims),
      "purgedComplete" -> Doc.long(row.purgedComplete), "purgedSuperseded" -> Doc.long(row.purgedSuperseded))
    if (result.targetProfile != row.profile) base.put(ReceiptProfile, Doc.text(result.targetProfile))
    if (result.queued != result.heads) base.put(Queued, Doc.long(result.queued))
    if (result.alreadyCurrent != 0L) base.put(Already, Doc.long(result.alreadyCurrent))
    base
  }

  def readBinding(document: BsonDocument): Binding = {
    val row = Stored(requests.name, document)
    val (owner, request) = namedRequest(row.id)
    if (row.text("owner") != owner || row.text("request") != request.toString) broken(requests, "request")
    Binding(owner, request, row.text("profile"))
  }

  def readRequest(document: BsonDocument): Request = {
    val row = Stored(requests.name, document)
    val Binding(owner, request, profile) = readBinding(document)
    val hash = row.text("hash")
    if (!hash.matches("[0-9a-f]{64}")) broken(requests, "hash")
    val heads = row.long("heads")
    def residual[A](field: String, from: => A, derived: A): A =
      if (document.containsKey(field)) from else derived
    val result = OwnerReindexOutcome(request, residual(ReceiptProfile, row.text(ReceiptProfile), profile), heads, residual(Queued, row.long(Queued), heads),
      residual(Already, row.long(Already), 0L), row.long("invalidated"))
    val purgedComplete = row.long("purgedComplete")
    val purgedSuperseded = row.long("purgedSuperseded")
    if (purgedComplete < 0L || purgedSuperseded < 0L || purgedComplete > heads || purgedSuperseded > heads - purgedComplete)
      broken(requests, "purgedSuperseded")
    Request(owner, request, profile, hash, row.instant("created"), result, purgedComplete, purgedSuperseded)
  }

  def memberDocument(row: Member): BsonDocument = {
    val base = Doc("_id" -> Doc.text(row.id), "source" -> uuidText(row.source), "requestKey" -> Doc.text(row.parent), "job" -> uuidText(row.job),
      "revision" -> Doc.int(row.revision), "run" -> uuidText(row.run), "epoch" -> Doc.long(row.epoch), "profile" -> Doc.text(row.profile),
      "completed" -> Doc.flag(row.completion.fulfilled), "retired" -> Doc.flag(row.retirement.fulfilled))
    def evidence(field: String, value: PublicationId): Unit = value match {
      case PublicationId.Recorded(id) => base.put(field, Doc.optional(id)(uuidText)); ()
      case _: PublicationId.Legacy => ()
    }
    evidence(Previous, row.previous)
    evidence(Completed, row.completion)
    evidence(Retired, row.retirement)
    base
  }

  def readMember(document: BsonDocument): Member = {
    val row = Stored(members.name, document)
    val (owner, request, source) = namedMember(row.id)
    if (row.text("source") != source.toString || row.text("requestKey") != requestKey(owner, request)) broken(members, "requestKey")
    def evidence(field: String, flag: Option[Boolean]): PublicationId = {
      if (document.containsKey(field)) {
        val id = row.textOption(field).map(uuid(members, field, _))
        if (flag.exists(_ != id.nonEmpty)) broken(members, field)
        PublicationId.Recorded(id)
      } else PublicationId.Legacy(flag.contains(true))
    }
    val revision = row.int("revision")
    val epoch = row.long("epoch")
    if (revision <= 0 || epoch < 0L) broken(members, "revision")
    Member(owner, request, source, revision, uuid(members, "job", row.text("job")), uuid(members, "run", row.text("run")), epoch, row.text("profile"),
      evidence(Previous, None), evidence(Completed, Some(row.flag("completed"))), evidence(Retired, Some(row.flag("retired"))))
  }

  def bind(row: Member, parent: Binding): Member = {
    if (row.owner != parent.owner || row.request != parent.request || row.profile != parent.profile) broken(members, "requestKey")
    row
  }

  final class Insertion private[MongoTransferWorkCohortsRows] (val collection: Collection, private val document: BsonDocument) {
    val bsonBytes: Long = ContentRows.size(document)
    def documents: Long = 1L
    def indexEntries: Long = collection.entries
    def largestDocument: Long = bsonBytes
    def write(view: WriteUnit): Unit = collection.in(view).insert(document)
  }
  def insertingRequest(row: Request): Insertion = new Insertion(requests, requestDocument(row))
  def insertingMember(row: Member): Insertion = new Insertion(members, memberDocument(row))
}

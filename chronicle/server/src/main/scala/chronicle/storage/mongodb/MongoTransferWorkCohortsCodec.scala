package chronicle.storage.mongodb

import chronicle.{DomainError, OwnerReindexOutcome, Wire}
import chronicle.api.OwnerReindexResult
import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import ponygirls.mongodb.{Doc, MongoFailure}

private[mongodb] object MongoTransferWorkCohortsCodec {
  import MongoTransferWorkCohortsRows.*

  val ReceiptBytes = 16 * 1024
  val RequestBytes = 24 * 1024
  val MemberBytes = 16 * 1024
  val LocatorBytes = 8 * 1024
  // BSON of {_id: <string>}: fixed document and string/element framing.
  val LocatorOverhead = 15
  val LocatorRows = 10240
  val OrderBytes = 24L * 1024 * 1024

  def refuse(code: Refusal, k: Key): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  def check(ok: Boolean, code: Refusal, k: Key): Unit = if (!ok) refuse(code, k)
  def checked[A](k: Key)(run: => A): A = try run catch {
    case f: MongoFailure if f.kind == MongoFailure.Kind.StoredRow => refuse(Refusal.InvalidRecord, k)
    case f: TransferFailure if f.kind.isEmpty => refuse(f.code, k)
  }

  def requestKey(owner: String, request: java.util.UUID): Key = Key(Kind.CohortRequest, Vector(Part.Text(owner), Part.Id(request)))
  def memberKey(owner: String, request: java.util.UUID, source: java.util.UUID): Key =
    Key(Kind.CohortMember, Vector(Part.Text(owner), Part.Id(request), Part.Id(source)))
  def requestKey(row: Request): Key = requestKey(row.owner, row.request)
  def memberKey(row: Member): Key = memberKey(row.owner, row.request, row.source)

  private def result(row: Request): Json = {
    val out = row.outcome
    Wire.encode(OwnerReindexResult.codecJson, OwnerReindexResult(out.requestId, out.targetProfile, out.heads, out.queued, out.alreadyCurrent, out.invalidatedClaims))
  }
  private def receiptBytes(json: Json, k: Key): Bytes = {
    val bytes = canonicalJson(json)
    check(bytes.size <= ReceiptBytes, Refusal.Limit, k)
    bytes
  }
  def requestRecord(row: Request): Record.CohortRequest = {
    val k = requestKey(row)
    check(row.outcome.targetProfile.length <= ReceiptBytes, Refusal.Limit, k)
    val json = result(row)
    receiptBytes(json, k)
    Record.CohortRequest(row.owner, row.request, row.profile, row.hash, Value.SemanticJson(json), row.created)
  }
  def memberRecord(row: Member): Record.CohortMember = {
    val k = memberKey(row)
    def recorded(value: PublicationId): Option[java.util.UUID] = value match {
      case PublicationId.Recorded(id) => id
      case _: PublicationId.Legacy => refuse(Refusal.UnrepresentableStaging, k)
    }
    Record.CohortMember(row.owner, row.request, row.source, row.revision, Run(row.job, row.run), row.epoch,
      recorded(row.previous), recorded(row.completion), recorded(row.retirement))
  }

  private def locatorSize(id: String, k: Key): Int = {
    check(id.length <= LocatorBytes, Refusal.Limit, k)
    val bytes = utf8(id).size + LocatorOverhead
    check(bytes <= LocatorBytes, Refusal.Limit, k)
    bytes
  }

  /** A future caller resolves the semantic value (no opaque receipt). Blocked receipts cannot be materialized
    * on this product path: the smallest block obligation is already above the whole-result admission. */
  def prepareRequest(row: Record.CohortRequest, resolvedResult: Json): Request = checked(key(row)) {
    val k = key(row)
    row.result match {
      case Value.SemanticJson(json) => check(json == resolvedResult, Refusal.InvalidBytes, k)
      case Value.Blocked(ValueForm.SemanticJson, _) => refuse(Refusal.Limit, k)
      case _ => refuse(Refusal.InvalidRecord, k)
    }
    val decoded = try Wire.decode(OwnerReindexResult.codecJson, resolvedResult)
    catch { case _: DomainError => refuse(Refusal.UnrepresentableStaging, k) }
    check(decoded.requestId == row.request, Refusal.InvalidRecord, k)
    check(decoded.heads >= 0L && row.selectionHash.matches("[0-9a-f]{64}"), Refusal.InvalidRecord, k)
    check(decoded.targetProfile.length <= ReceiptBytes && row.targetProfile.length <= RequestBytes, Refusal.Limit, k)
    val profileBytes = utf8(row.targetProfile).size
    check(profileBytes <= RequestBytes, Refusal.Limit, k)
    val micros = try Doc.micros(row.createdAt) catch { case _: ArithmeticException => refuse(Refusal.InvalidRecord, k) }
    check(Doc.ofMicros(micros) == row.createdAt, Refusal.InvalidRecord, k)
    val request = Request(row.owner, row.request, row.targetProfile, row.selectionHash, row.createdAt,
      OwnerReindexOutcome(decoded.requestId, decoded.targetProfile, decoded.heads, decoded.queued, decoded.alreadyCurrent, decoded.invalidatedClaims), 0L, 0L)
    check(row.owner.length <= LocatorBytes, Refusal.Limit, k)
    locatorSize(request.id, k)
    val canonical = result(request)
    // Reject extra fields and nonintegral/overflow disguises before rendering the input's JSON numbers.
    check(canonical == resolvedResult, Refusal.UnrepresentableStaging, k)
    check(receiptBytes(canonical, k) == receiptBytes(resolvedResult, k), Refusal.UnrepresentableStaging, k)
    val document = requestDocument(request)
    check(ContentRows.size(document) <= RequestBytes, Refusal.Limit, k)
    check(encode(requestRecord(readRequest(document))) == encode(row), Refusal.InvalidRecord, k)
    request
  }

  /** The only required source link is the checked owner-qualified request. Historical coordinates
    * are identities, not a reason to create a source, job, or publication. */
  def prepareMember(row: Record.CohortMember, request: Request): Member = checked(key(row)) {
    val k = key(row)
    check(row.owner == request.owner && row.request == request.request, Refusal.MissingLink, k)
    check(row.revision > 0 && row.targetEpoch >= 0L, Refusal.InvalidRecord, k)
    val member = Member(row.owner, row.request, row.session, row.revision, row.run.job, row.run.run, row.targetEpoch, request.profile,
      PublicationId.Recorded(row.previous), PublicationId.Recorded(row.completed), PublicationId.Recorded(row.retirement))
    locatorSize(member.id, k)
    val document = memberDocument(member)
    check(ContentRows.size(document) <= MemberBytes, Refusal.Limit, k)
    check(encode(memberRecord(readMember(document))) == encode(row), Refusal.InvalidRecord, k)
    member
  }

  final case class OrderCost(records: Int, bytes: Long) {
    def sized(locator: Int): OrderCost = OrderCost(records + 1, bytes + 256L + 8L * locator)
    def fits: Boolean = records <= LocatorRows && bytes <= OrderBytes
  }

  /** In preflight the stage's uniqueness index is not available yet. Count both groupings and check
    * the native run alias across the archive, not just within a request or one wire page. */
  final class Admission {
    private var requests = OrderCost(0, 0L)
    private var members = OrderCost(0, 0L)
    private val bindings = scala.collection.mutable.Map.empty[Key, (Digest, Long)]
    private val byRequest = scala.collection.mutable.Map.empty[Key, Long]
    private val bySourceEpoch = scala.collection.mutable.Map.empty[(java.util.UUID, Long), Int]
    private val keys = scala.collection.mutable.Set.empty[Key]
    private val runs = scala.collection.mutable.Set.empty[Run]

    private def profileBinding(row: Request): (Digest, Long) = Digest.hash(utf8(row.profile)) -> row.outcome.heads

    def add(row: Request): Unit = {
      val k = requestKey(row)
      val next = requests.sized(locatorSize(row.id, k))
      check(next.fits, Refusal.Limit, k)
      check(!bindings.contains(k), Refusal.Duplicate, k)
      bindings.update(k, profileBinding(row))
      requests = next
    }
    def add(row: Member, parent: Request): Unit = {
      val k = memberKey(row)
      val parentKey = requestKey(parent)
      check(row.owner == parent.owner && row.request == parent.request && row.profile == parent.profile &&
        bindings.get(parentKey).contains(profileBinding(parent)), Refusal.MissingLink, k)
      val next = members.sized(locatorSize(row.id, k))
      val group = byRequest.getOrElse(parentKey, 0L) + 1L
      val sourceEpoch = (row.source, row.epoch)
      val atEpoch = bySourceEpoch.getOrElse(sourceEpoch, 0) + 1
      check(next.fits && group <= LocatorRows && atEpoch <= LocatorRows, Refusal.Limit, k)
      check(group <= parent.outcome.heads, Refusal.InvalidRecord, k)
      val alias = Run(row.job, row.run)
      check(!keys(k) && !runs(alias), Refusal.Duplicate, k)
      keys.add(k)
      runs.add(alias)
      byRequest.update(parentKey, group)
      bySourceEpoch.update(sourceEpoch, atEpoch)
      members = next
    }
  }
}

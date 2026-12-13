package chronicle.storage.clickhouse

import chronicle.{Claim, StorageFailure, StorageFailureClass}
import io.circe.{Json, JsonObject}
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row, UnitLimits}

private[clickhouse] final case class TicketWitness(root: UUID, ticket: UUID)
private[clickhouse] object TicketWitness {
  import OwnerOperationRows.uuid
  import Stored.*
  private val SizingId = new UUID(0L, 0L)
  // UUID text has the same encoded width for the prospective and actual root and ticket.
  val sizing: TicketWitness = TicketWitness(SizingId, SizingId)
  def json(value: TicketWitness): Json = Json.obj("root" -> uuid(value.root), "ticket" -> uuid(value.ticket))
  def value(kind: Kind, json: Json): TicketWitness = value(kind, json.asObject.getOrElse(broken(kind)))
  def value(kind: Kind, body: JsonObject): TicketWitness = TicketWitness(body.id(kind, "root"), body.id(kind, "ticket"))
}

private[clickhouse] final case class PrepareBinding(witness: TicketWitness, claimDigest: String, stagedDigest: String, obligationDigest: String) {
  require(List(claimDigest, stagedDigest, obligationDigest).forall(OwnerOperationRows.isDigest), "invalid retirement binding digest")
}
private[clickhouse] object PrepareBinding {
  import OwnerOperationRows.*
  import Stored.*
  private val SizingDigest = digest("")
  val sizing: PrepareBinding = PrepareBinding(TicketWitness.sizing, SizingDigest, SizingDigest, SizingDigest)

  /** The claim's authority, the exact recorded staging row and the sorted obligation set. The member portion
    * hashes the final conditional row so it is reproducible after installing the very same markers. The caller
    * still checks that those markers are present, match this ticket, and do not replace activated work. */
  def bound(witness: TicketWitness, claim: Claim, staged: StoredStaging, pins: Set[UUID], members: Vector[MemberObligation]): PrepareBinding = {
    require(witness.root == staged.generation && claim.sessionId == staged.source && claim.jobId == staged.job && claim.runId == staged.run,
      "prepare root or staging differs from claim")
    require(members.forall(m => m.member.ref.owner == claim.owner && m.member.ref.source == staged.source), "foreign retirement obligation")
    val authority = Json.arr(Json.fromString(claim.owner), uuid(claim.sessionId), Json.fromInt(claim.revision), Json.fromString(claim.profile),
      uuid(claim.jobId), uuid(claim.runId), Json.fromLong(claim.fence), Json.fromLong(claim.targetEpoch), Json.fromLong(claim.indexingEpoch),
      uuid(claim.revisionBinding.id))
    val staging = SGenRow.row(staged)
    val set = Json.arr(Json.fromValues(pins.toVector.sortBy(_.toString).map(uuid)),
      Json.fromValues(MemberObligation.distinct(members).sortBy(m => CohortMemberRow.key(m.member.ref)).map { member =>
        val row = member.prepared(witness)
        Json.arr(Json.fromString(row.key), Json.fromString(row.body), Json.fromBoolean(member.complete), Json.fromBoolean(member.retire))
      }))
    PrepareBinding(witness, digest(authority.noSpaces), digest(Json.arr(Json.fromString(staging.key), Json.fromString(staging.body)).noSpaces), digest(set.noSpaces))
  }
  def json(value: PrepareBinding): Json = Json.obj("witness" -> TicketWitness.json(value.witness), "claim" -> Json.fromString(value.claimDigest),
    "staged" -> Json.fromString(value.stagedDigest), "obligations" -> Json.fromString(value.obligationDigest))
  def value(kind: Kind, body: JsonObject): PrepareBinding = PrepareBinding(TicketWitness.value(kind, body.json(kind, "witness")),
    readDigest(kind, body.text(kind, "claim")), readDigest(kind, body.text(kind, "staged")), readDigest(kind, body.text(kind, "obligations")))
}

private[clickhouse] final case class PinRetirementMarker(source: UUID, prior: UUID, witness: TicketWitness)
private[clickhouse] final case class RetirementGuard(source: UUID, binding: PrepareBinding)
private[clickhouse] final case class RetirementTicket(source: UUID, binding: PrepareBinding)

private[clickhouse] object PinRetirementRow extends RowCodec[PinRetirementMarker] {
  import Stored.*
  val kind: Kind = ChronicleKinds.PinRetirement
  def row(value: PinRetirementMarker): Row = Row(kind.name, kind.key(value.source, value.prior), TicketWitness.json(value.witness).noSpaces, Columns.empty)
  def value(row: Row): PinRetirementMarker = {
    val key = parts(kind, row.key)
    PinRetirementMarker(id(kind, key(0)), id(kind, key(1)), TicketWitness.value(kind, fields(kind, row.body)))
  }
}
private[clickhouse] object RetirementGuardRow extends RowCodec[RetirementGuard] {
  import Stored.*
  val kind: Kind = ChronicleKinds.RetirementGuard
  def row(value: RetirementGuard): Row = Row(kind.name, kind.key(value.source), PrepareBinding.json(value.binding).noSpaces, Columns.empty)
  def value(row: Row): RetirementGuard = RetirementGuard(id(kind, row.key), PrepareBinding.value(kind, fields(kind, row.body)))
}
private[clickhouse] object RetirementTicketRow extends RowCodec[RetirementTicket] {
  import Stored.*
  val kind: Kind = ChronicleKinds.RetirementTicket
  def row(value: RetirementTicket): Row = Row(kind.name, kind.key(value.source, value.binding.witness.ticket), PrepareBinding.json(value.binding).noSpaces, Columns.empty)
  def value(row: Row): RetirementTicket = {
    val key = parts(kind, row.key)
    val binding = PrepareBinding.value(kind, fields(kind, row.body))
    if (binding.witness.ticket != id(kind, key(1))) broken(kind)
    RetirementTicket(id(kind, key(0)), binding)
  }
}

/** A member may need either or both effects; it still has only one final version in the draft. */
private[clickhouse] final case class MemberObligation(member: CohortMember, complete: Boolean, retire: Boolean) {
  require(complete || retire, "empty retirement obligation")
  def prepared(witness: TicketWitness): Row = CohortMemberRow.row(member.copy(
    completion = if (complete) member.completion.copy(conditional = Some(witness)) else member.completion,
    retirement = if (retire) member.retirement.copy(conditional = Some(witness)) else member.retirement))
}
private[clickhouse] object MemberObligation {
  def distinct(members: Vector[MemberObligation]): Vector[MemberObligation] = {
    val merged = scala.collection.mutable.LinkedHashMap.empty[MemberRef, MemberObligation]
    members.foreach { obligation =>
      val ref = obligation.member.ref
      merged.updateWith(ref) {
        case None => Some(obligation)
        case Some(prior) =>
          require(prior.member == obligation.member, "two versions of one obligated member")
          Some(prior.copy(complete = prior.complete || obligation.complete, retire = prior.retire || obligation.retire))
      }
    }
    merged.valuesIterator.toVector
  }
}

/** The actual versions of one prepare (or a draft of identical width using `PrepareBinding.sizing`). */
private[clickhouse] final case class PrepareDraft(source: UUID, binding: PrepareBinding, pins: Set[UUID], members: Vector[MemberObligation]) {
  require(members.forall(_.member.ref.source == source), "retirement obligations of another source")
  def rows: Iterator[Row] = Iterator(RetirementGuardRow.row(RetirementGuard(source, binding)), RetirementTicketRow.row(RetirementTicket(source, binding))) ++
    pins.iterator.map(prior => PinRetirementRow.row(PinRetirementMarker(source, prior, binding.witness))) ++
    MemberObligation.distinct(members).iterator.map(_.prepared(binding.witness))
}
private[clickhouse] object PrepareBudget {
  def needsPrepare(pins: Set[UUID], members: Vector[MemberObligation], publishingMember: Option[MemberRef]): Boolean =
    pins.nonEmpty || members.exists(obligation => !publishingMember.contains(obligation.member.ref))
  def measure(draft: PrepareDraft): OwnerOperationMeasure = OwnerOperationBudget.measure(draft.rows.map(OwnerOperationChange.Put.apply))
  def requireFits(limits: UnitLimits, draft: PrepareDraft): Unit = OwnerOperationBudget.requireFits(limits, draft.rows.map(OwnerOperationChange.Put.apply))
}

private[clickhouse] enum OwnerOperationChange {
  case Put(row: Row)
  case Delete(kind: String, key: String)
}
private[clickhouse] final case class OwnerOperationMeasure(rows: Long, bytes: Long, rowJsonBytes: Long)
private[clickhouse] object OwnerOperationBudget {
  import OwnerOperationChange.*

  // Rows.block caps each commit id and writer at 128 UTF-16 units. A unit costs at most six JSON bytes.
  // Rows.instant uses the JVM's FORMAT locale. Allow that same worst encoded width for each timestamp digit,
  // but just one ASCII byte for the literal dot. The stand-ins encode entirely as ASCII escapes.
  private val MaxHeaderIdChars = 128
  private val MaxWidthUnit = "\u0000"
  private val EscapedId = MaxWidthUnit * MaxHeaderIdChars
  private val SecondsDigits = 10
  private def timestamp(fractionDigits: Int): Json =
    Json.fromString((MaxWidthUnit * SecondsDigits) + "." + (MaxWidthUnit * fractionDigits))
  private val Empty = Json.fromString("")
  private val EmptyArray = Json.arr()
  private val JsonBase = Json.obj("seq" -> Json.fromInt(0), "kind" -> Empty, "key" -> Empty, "deleted" -> Json.fromInt(0), "body" -> Empty,
    "s1" -> Empty, "s2" -> Empty, "n1" -> Json.fromLong(Long.MinValue), "n2" -> Json.fromLong(Long.MinValue),
    "t1" -> timestamp(6), "a1" -> EmptyArray, "a2" -> EmptyArray,
    "commit_id" -> Json.fromString(EscapedId), "prev" -> Json.fromLong(Long.MaxValue), "void" -> Json.fromInt(0),
    "writer" -> Json.fromString(EscapedId), "issued_at" -> timestamp(3),
    "valid_until" -> timestamp(3)).noSpaces.length.toLong - 1L // engine excludes the slot's digits

  private def line(kind: String, key: String, body: String, columns: Columns): Long = {
    def elements(values: Vector[String]): Long = if (values.isEmpty) 0L else
      values.iterator.map(Measure.json).foldLeft(values.size.toLong - 1L)(Math.addExact)
    val strings = List(kind, key, body, columns.s1, columns.s2).iterator.map(text => Measure.json(text) - 2L)
    (strings ++ Iterator(elements(columns.a1), elements(columns.a2))).foldLeft(JsonBase)(Math.addExact)
  }
  private def add(cost: OwnerOperationMeasure, change: OwnerOperationChange): OwnerOperationMeasure = {
    val (bytes, json) = change match {
      case Put(row) => Measure.of(row) -> line(row.kind, row.key, row.body, row.columns)
      case Delete(kind, key) => Measure.deletion(kind, key) -> line(kind, key, "", Columns.empty)
    }
    val previous = if (cost.rows == 0L) OwnerOperationMeasure(1L, Measure.HeaderBytes, 0L) else cost
    OwnerOperationMeasure(Math.incrementExact(previous.rows), Math.addExact(previous.bytes, bytes), previous.rowJsonBytes.max(json))
  }
  private val EmptyMeasure = OwnerOperationMeasure(0L, 0L, 0L)

  /** Supply the actual final changes, including caller-owned fence and receipt if written. Counting extra versions
    * is conservative, but not necessary: the engine commits just the final version of each changed key. */
  def measure(changes: Iterator[OwnerOperationChange]): OwnerOperationMeasure = changes.foldLeft(EmptyMeasure)(add)
  def requireFits(limits: UnitLimits, changes: Iterator[OwnerOperationChange]): Unit = {
    changes.foldLeft(EmptyMeasure) { (cost, change) =>
      val next = add(cost, change)
      if (next.rows > limits.rows || next.bytes > limits.bytes || next.rowJsonBytes > limits.rowJson)
        throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("owner-operation-budget"), new IllegalStateException("owner operation draft exceeds the engine's unit limits"))
      next
    }
    ()
  }
}

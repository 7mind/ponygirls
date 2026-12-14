package chronicle.storage.clickhouse

import chronicle.{Claim, OwnerReindexOutcome, Wire}
import io.circe.{Json, JsonObject}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, Columns, KeyRange, ReadLimits, ReadView, Row, WriteView}

private[clickhouse] enum RequestFamily {
  case Rebuild, MassRetry
}
private[clickhouse] final case class CohortRequest(owner: String, request: UUID, family: RequestFamily, profile: String, selectionHash: String,
  acceptedTotal: Long, invalidations: Long, created: Long, purgedComplete: Long, purgedSuperseded: Long,
  receiptProfile: Option[String] = None, createdRemainder: Int = 0) {
  def answer: OwnerReindexOutcome = OwnerReindexOutcome(request, receiptProfile.getOrElse(profile), acceptedTotal, acceptedTotal, 0L, invalidations)
  def latest: LatestRequest = LatestRequest(created, request, createdRemainder)
}
private[clickhouse] final case class LatestRequest(created: Long, request: UUID, createdRemainder: Int = 0) {
  def instant: Instant = Instant.ofEpochMilli(created).plusNanos(createdRemainder.toLong)
  def after(other: LatestRequest): Boolean = created > other.created || (created == other.created &&
    (createdRemainder > other.createdRemainder || (createdRemainder == other.createdRemainder && request.toString.compareTo(other.request.toString) > 0)))
}
private[clickhouse] object CohortStamp {
  private val NanosPerMilli = java.time.Duration.ofMillis(1L).toNanos.toInt
  private val Field = "createdRemainder"
  def remainder(instant: Instant): Int = instant.getNano % NanosPerMilli
  def valid(nanos: Int): Boolean = nanos >= 0 && nanos < NanosPerMilli
  def field(nanos: Int): Option[(String, Json)] = Option.when(nanos != 0)(Field -> Json.fromInt(nanos))
  // Older product rows store milliseconds only; absence is that exact instant, never a new time.
  def read(kind: Kind, body: JsonObject): Int = body(Field).fold(0) { _ =>
    val nanos = Stored.number(body)(kind, Field)
    if (!valid(nanos) || nanos == 0) Stored.broken(kind)
    nanos
  }
}
private[clickhouse] final case class MemberRef(owner: String, request: UUID, source: UUID)
private[clickhouse] final case class MemberWitness(materialized: Option[UUID], conditional: Option[TicketWitness])
private[clickhouse] object MemberWitness {
  val empty: MemberWitness = MemberWitness(None, None)
}
private[clickhouse] final case class CohortMember(ref: MemberRef, revision: Int, profile: String, targetEpoch: Long, job: UUID, run: UUID,
  previousGeneration: Option[UUID], completion: MemberWitness, retirement: MemberWitness, identityOnly: Boolean = false) {
  /** More restrictive than the run identity used to isolate reuse. No judgment of current claim authority here. */
  def matchesCompletion(claim: Claim): Boolean = ref.owner == claim.owner && job == claim.jobId && run == claim.runId &&
    ref.source == claim.sessionId && revision == claim.revision && profile == claim.profile && targetEpoch == claim.targetEpoch
}
private[clickhouse] final case class RunMemberLink(job: UUID, run: UUID, ref: MemberRef)
private[clickhouse] final case class SourceMemberLink(ref: MemberRef, profileDigest: String, targetEpoch: Long)

private[clickhouse] object OwnerOperationRows {
  def digest(text: String): String = Wire.hash(text)
  def isDigest(text: String): Boolean = text.matches("[0-9a-f]{64}")
  def readDigest(kind: Kind, text: String): String = if (isDigest(text)) text else Stored.broken(kind)
  def uuid(id: UUID): Json = Json.fromString(id.toString)

  /** A bounded prefix cursor on one snapshot. If the combined answer cannot fit, narrow just that page. */
  def rows(view: ReadView, kind: Kind, prefix: String): Iterator[Row] = {
    def page(after: Option[String], limit: Int): (Vector[Row], Int) = {
      val query = KeyRange(kind.name, prefix, after, limit, reverse = false)
      if (limit == 1) view.range(query) -> limit
      else try view.getAll(Nil, List(query)).ranges.head -> limit
      catch { case _: AnswerTooLarge => page(after, limit / 2) }
    }
    Iterator.iterate(page(None, ReadLimits.MaxKeys)) { (last, limit) =>
      if (last.size == limit) page(Some(last.last.key), limit) else Vector.empty[Row] -> limit
    }.takeWhile(_._1.nonEmpty).flatMap(_._1)
  }
}

private[clickhouse] object CohortRequestRow extends RowCodec[CohortRequest] {
  import OwnerOperationRows.*
  import Stored.*
  val kind: Kind = ChronicleKinds.Reindex
  private def sane(value: CohortRequest): Boolean = isDigest(value.selectionHash) && value.created >= 0L && CohortStamp.valid(value.createdRemainder) &&
    value.receiptProfile.forall(_ != value.profile) && value.invalidations >= 0L && value.purgedComplete >= 0L && value.purgedComplete <= value.acceptedTotal && value.purgedSuperseded >= 0L &&
    value.purgedSuperseded <= value.acceptedTotal - value.purgedComplete
  def row(value: CohortRequest): Row = {
    require(sane(value), "invalid cohort request")
    val fields = Vector(
      "family" -> Json.fromString(value.family match { case RequestFamily.Rebuild => "rebuild"; case RequestFamily.MassRetry => "mass-retry" }),
      "profile" -> Json.fromString(value.profile), "selectionHash" -> Json.fromString(value.selectionHash),
      "acceptedTotal" -> Json.fromLong(value.acceptedTotal), "invalidations" -> Json.fromLong(value.invalidations), "created" -> Json.fromLong(value.created),
      "purgedComplete" -> Json.fromLong(value.purgedComplete), "purgedSuperseded" -> Json.fromLong(value.purgedSuperseded))
    Row(kind.name, kind.key(value.owner, value.request), Json.fromFields(fields ++ CohortStamp.field(value.createdRemainder) ++
      value.receiptProfile.map(p => "receiptProfile" -> Json.fromString(p))).noSpaces, Columns.empty)
  }
  def value(row: Row): CohortRequest = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    val family = body.text(kind, "family") match {
      case "rebuild" => RequestFamily.Rebuild
      case "mass-retry" => RequestFamily.MassRetry
      case _ => broken(kind)
    }
    val value = CohortRequest(text(kind, key(0)), id(kind, key(1)), family, body.text(kind, "profile"), body.text(kind, "selectionHash"),
      body.whole(kind, "acceptedTotal"), body.whole(kind, "invalidations"), body.whole(kind, "created"), body.whole(kind, "purgedComplete"),
      body.whole(kind, "purgedSuperseded"), body("receiptProfile").map(_ => body.text(kind, "receiptProfile")), CohortStamp.read(kind, body))
    if (!sane(value)) broken(kind)
    value
  }
}

private[clickhouse] object LatestRequestRow extends RowCodec[(String, LatestRequest)] {
  import Stored.*
  val kind: Kind = ChronicleKinds.ReindexLatest
  def row(value: (String, LatestRequest)): Row = {
    val (owner, latest) = value
    require(latest.created >= 0L && CohortStamp.valid(latest.createdRemainder), "invalid cohort stamp")
    val fields = Vector("created" -> Json.fromLong(latest.created), "request" -> OwnerOperationRows.uuid(latest.request))
    Row(kind.name, kind.key(owner), Json.fromFields(fields ++ CohortStamp.field(latest.createdRemainder)).noSpaces, Columns.empty)
  }
  def value(row: Row): (String, LatestRequest) = {
    val body = fields(kind, row.body)
    val stamp = body.whole(kind, "created")
    if (stamp < 0L) broken(kind)
    text(kind, row.key) -> LatestRequest(stamp, body.id(kind, "request"), CohortStamp.read(kind, body))
  }
}

private[clickhouse] object CohortMemberRow extends RowCodec[CohortMember] {
  import OwnerOperationRows.uuid
  import Stored.*
  val kind: Kind = ChronicleKinds.CohortMember
  def key(ref: MemberRef): String = kind.key(ref.owner, ref.request, ref.source)
  private def witness(value: MemberWitness): Json = Json.obj("materialized" -> maybe(value.materialized.map(_.toString)),
    "conditional" -> value.conditional.fold(Json.Null)(TicketWitness.json))
  private def witness(body: JsonObject, name: String): MemberWitness = {
    val value = body.json(kind, name).asObject.getOrElse(broken(kind))
    def optional[A](field: String)(read: Json => A): Option[A] = Some(value.json(kind, field)).filterNot(_.isNull).map(read)
    MemberWitness(optional("materialized")(json => id(kind, json.asString.getOrElse(broken(kind)))), optional("conditional")(TicketWitness.value(kind, _)))
  }
  def row(value: CohortMember): Row = {
    require(value.revision >= 0 && value.targetEpoch >= 0L, "invalid cohort revision or epoch")
    require(!value.identityOnly || (value.completion.conditional.isEmpty && value.retirement.conditional.isEmpty), "conditional identity-only member")
    val fields = Vector("revision" -> Json.fromInt(value.revision), "profile" -> Json.fromString(value.profile),
      "targetEpoch" -> Json.fromLong(value.targetEpoch), "job" -> uuid(value.job), "run" -> uuid(value.run),
      "previousGeneration" -> maybe(value.previousGeneration.map(_.toString)), "completion" -> witness(value.completion), "retirement" -> witness(value.retirement))
    Row(kind.name, key(value.ref), Json.fromFields(fields ++ Option.when(value.identityOnly)("identityOnly" -> Json.True)).noSpaces, Columns.empty)
  }
  def value(row: Row): CohortMember = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    val revision = body.number(kind, "revision")
    val epoch = body.whole(kind, "targetEpoch")
    if (revision < 0 || epoch < 0L) broken(kind)
    val identityOnly = body("identityOnly").exists(v => if (v == Json.True) true else broken(kind))
    val done = witness(body, "completion")
    val retired = witness(body, "retirement")
    if (identityOnly && (done.conditional.nonEmpty || retired.conditional.nonEmpty)) broken(kind)
    CohortMember(MemberRef(text(kind, key(0)), id(kind, key(1)), id(kind, key(2))), revision, body.text(kind, "profile"), epoch,
      body.id(kind, "job"), body.id(kind, "run"), body.maybeText(kind, "previousGeneration").map(id(kind, _)), done, retired, identityOnly)
  }
}

private[clickhouse] object RunMemberLinkRow extends RowCodec[RunMemberLink] {
  import OwnerOperationRows.uuid
  import Stored.*
  val kind: Kind = ChronicleKinds.CohortRun
  def row(value: RunMemberLink): Row = Row(kind.name, kind.key(value.ref.owner, value.job, value.run),
    Json.obj("request" -> uuid(value.ref.request), "source" -> uuid(value.ref.source)).noSpaces, Columns.empty)
  def value(row: Row): RunMemberLink = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    RunMemberLink(id(kind, key(1)), id(kind, key(2)), MemberRef(text(kind, key(0)), body.id(kind, "request"), body.id(kind, "source")))
  }
}

private[clickhouse] object SourceMemberLinkRow extends RowCodec[SourceMemberLink] {
  import OwnerOperationRows.*
  import Stored.*
  val kind: Kind = ChronicleKinds.CohortSource
  private val EpochDigits = 19
  private def epochText(epoch: Long): String = {
    require(epoch >= 0L, "negative cohort epoch")
    val decimal = epoch.toString
    "0" * (EpochDigits - decimal.length) + decimal
  }
  def targetPrefix(owner: String, source: UUID, profile: String, targetEpoch: Long): String =
    kind.prefix(owner, source, digest(profile), epochText(targetEpoch))
  def row(value: SourceMemberLink): Row = {
    require(isDigest(value.profileDigest), "invalid cohort profile digest")
    Row(kind.name, kind.key(value.ref.owner, value.ref.source, value.profileDigest, epochText(value.targetEpoch), value.ref.request), "", Columns.empty)
  }
  def value(row: Row): SourceMemberLink = {
    val key = parts(kind, row.key)
    if (row.body.nonEmpty) broken(kind)
    val epoch = key(3).toLongOption.filter(n => n >= 0L && epochText(n) == key(3)).getOrElse(broken(kind))
    SourceMemberLink(MemberRef(text(kind, key(0)), id(kind, key(4)), id(kind, key(1))), readDigest(kind, key(2)), epoch)
  }
}

private[clickhouse] object CohortRows {
  import OwnerOperationRows.*
  import Stored.broken
  def request(view: ReadView, owner: String, request: UUID): Option[CohortRequest] = {
    val kind = CohortRequestRow.kind
    if (!Keys.fits(owner)) None else view.get(kind.name, kind.key(owner, request)).map(CohortRequestRow.value)
  }
  def latest(view: ReadView, owner: String): Option[LatestRequest] = {
    val kind = LatestRequestRow.kind
    if (!Keys.fits(owner)) None else view.get(kind.name, kind.key(owner)).map { row =>
      val latest = LatestRequestRow.value(row)._2
      if (!request(view, owner, latest.request).exists(_.latest == latest)) broken(kind)
      latest
    }
  }
  /** The caller stores the candidate's request in this same unit. */
  def putLatest(view: WriteView, owner: String, candidate: LatestRequest): Unit =
    if (latest(view, owner).forall(candidate.after)) view.put(LatestRequestRow.row(owner -> candidate))

  def memberRows(member: CohortMember): Vector[Row] = Vector(CohortMemberRow.row(member)) ++ (if (member.identityOnly) Vector.empty else Vector(
    RunMemberLinkRow.row(RunMemberLink(member.job, member.run, member.ref)),
    SourceMemberLinkRow.row(SourceMemberLink(member.ref, digest(member.profile), member.targetEpoch))))

  def member(view: ReadView, ref: MemberRef): Option[CohortMember] = {
    val kind = CohortMemberRow.kind
    if (!Keys.fits(ref.owner)) None else view.get(kind.name, CohortMemberRow.key(ref)).map(CohortMemberRow.value)
  }
  def byRequest(view: ReadView, owner: String, request: UUID): Iterator[CohortMember] = {
    val kind = CohortMemberRow.kind
    if (!Keys.fits(owner)) Iterator.empty else rows(view, kind, kind.prefix(owner, request)).map(CohortMemberRow.value)
  }
  def byRun(view: ReadView, owner: String, job: UUID, run: UUID): Option[CohortMember] = {
    val kind = RunMemberLinkRow.kind
    if (!Keys.fits(owner)) None else view.get(kind.name, kind.key(owner, job, run)).map { row =>
      val link = RunMemberLinkRow.value(row)
      member(view, link.ref).filter(value => !value.identityOnly && value.job == job && value.run == run).getOrElse(broken(kind))
    }
  }
  def bySource(view: ReadView, owner: String, source: UUID): Iterator[CohortMember] =
    if (!Keys.fits(owner)) Iterator.empty else sourceMembers(view, SourceMemberLinkRow.kind.prefix(owner, source))

  /** Includes materialized members and members with no live head. The caller judges fulfillment/activation. */
  def atTarget(view: ReadView, owner: String, source: UUID, profile: String, targetEpoch: Long, throughRevision: Int): Iterator[CohortMember] =
    if (!Keys.fits(owner)) Iterator.empty
    else sourceMembers(view, SourceMemberLinkRow.targetPrefix(owner, source, profile, targetEpoch))
      .filter(value => value.profile == profile && value.revision <= throughRevision)

  private def sourceMembers(view: ReadView, prefix: String): Iterator[CohortMember] = {
    val kind = SourceMemberLinkRow.kind
    rows(view, kind, prefix).map { row =>
      val link = SourceMemberLinkRow.value(row)
      member(view, link.ref).filter(value => !value.identityOnly && value.targetEpoch == link.targetEpoch && digest(value.profile) == link.profileDigest)
        .getOrElse(broken(kind))
    }
  }
}

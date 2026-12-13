package chronicle.storage.clickhouse

import chronicle.{StorageFailure, Wire}
import chronicle.api.{Operation, OwnerReindexResult, Result}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{ReadView, Row}

private[clickhouse] object ClickHouseTransferWorkCohortsProducts {
  import ClickHouseTransferWorkCohortsFrames.*

  final case class Receipt(digest: String, result: () => Result)
  final case class Source(owner: String, removed: Boolean)
  final case class RetainedRun(run: UUID, source: UUID, owner: Option[String])

  def checkRun(member: Record.CohortMember, retained: Option[RetainedRun]): Unit =
    // A surviving job can have a newer run. It says nothing about the identity of the old run.
    requireAt(key(member), retained.filter(_.run == member.run.run).forall { r =>
      r.source == member.session && r.owner.forall(_ == member.owner)
    }, Refusal.MissingLink)

  def checkNativeRun(view: ReadView, member: Record.CohortMember): Unit = {
    val k = key(member)
    val kind = JobRows.kind
    val retained = at(k) {
      view.get(kind.name, kind.key(member.run.job)).map { row =>
        val job = JobRows.value(kind, row.body)
        requireAt(k, job.id == member.run.job, Refusal.InvalidRecord)
        RetainedRun(job.run, job.source, Some(job.owner))
      }
    }
    checkRun(member, retained)
  }

  private def opDigest(op: Operation): String = Wire.hash(Wire.canonical(Wire.encode(Operation.codecJson, op)))
  private def at[A](k: Key)(body: => A): A = try body catch {
    case _: StorageFailure | _: chronicle.DomainError | _: IllegalArgumentException => refuse(k, Refusal.InvalidRecord)
  }
  def readReceipt(view: ReadView, r: Record.CohortRequest): Option[Receipt] = at(key(r)) {
    MutationRow.get(view, r.owner, r.request).map(m => Receipt(m.digest, () => m.result))
  }
  def frozenReceipt(r: Record.Mutation): Receipt = Receipt(r.digest, () => at(key(r)) {
    Wire.decode(Result.codecJson, inlineResult(key(r), r.result))
  })
  def readSource(view: ReadView, session: UUID, k: Key): Option[Source] = at(k) {
    import ChronicleKinds.{Src, Tombstone}
    val held = view.getAll(Vector(Tombstone.name -> Tombstone.key(session), Src.name -> Src.key(session)), Nil).rows
    val dead = held(0)
    val live = held(1)
    requireAt(k, dead.isEmpty || live.isEmpty, Refusal.InvalidRecord)
    dead.map(row => Source(row.body, removed = true)).orElse(live.map { row =>
      val source = SrcRow.value(row)
      requireAt(k, source.id == session, Refusal.InvalidRecord)
      Source(source.owner, source.tombstone)
    })
  }

  def heads(r: Record.CohortRequest): Long = decoded(r).heads
  def digests(r: Record.CohortRequest): (String, String) = operationDigests(r, decoded(r).targetProfile)
  private def operationDigests(r: Record.CohortRequest, profile: String): (String, String) =
    opDigest(Operation.ApplyOwnerReindex(profile, r.selectionHash, true)) -> opDigest(Operation.ApplyMassRetry(profile, r.selectionHash, true))

  private def decoded(r: Record.CohortRequest): OwnerReindexResult = at(key(r)) {
    val k = key(r)
    val json = inlineResult(k, r.result)
    // Guard the shape and rendering before the generated decoder (which does not reject unknown members).
    ClickHouseTransferRegistryBlocks.canonical(json, k)
    val result = Wire.decode(OwnerReindexResult.codecJson, json)
    requireText(k, result.targetProfile)
    requireAt(k, result.requestId == r.request && result.heads >= 0L && result.invalidatedClaims >= 0L &&
      result.queued == result.heads && result.alreadyCurrent == 0L &&
      canonicalJson(Wire.encode(OwnerReindexResult.codecJson, result)) == canonicalJson(json), Refusal.InvalidRecord)
    result
  }

  def request(r: Record.CohortRequest, receipt: Option[Receipt]): CohortRequest = {
    val k = key(r)
    requireText(k, r.owner)
    requireText(k, r.targetProfile)
    requireAt(k, OwnerOperationRows.isDigest(r.selectionHash), Refusal.InvalidRecord)
    val answer = decoded(r)
    val (rebuild, mass) = operationDigests(r, answer.targetProfile)
    val family = receipt.filter(p => p.digest == rebuild || p.digest == mass) match {
      case Some(p) => p.result() match {
        case Result.OwnerReindexed(kept) if p.digest == rebuild && kept == answer => RequestFamily.Rebuild
        case Result.MassRetried(kept) if p.digest == mass && kept.requestId == r.request && kept.targetProfile == answer.targetProfile &&
          kept.counts.renewed == answer.heads && answer.heads > 0L && answer.invalidatedClaims == 0L => RequestFamily.MassRetry
        case _ => refuse(k, Refusal.InvalidRecord)
      }
      // PostgreSQL creates no cohort for a retry without renewals; retries never invalidate a claim.
      case None if answer.heads == 0L || answer.invalidatedClaims > 0L => RequestFamily.Rebuild
      case None => refuse(k, Refusal.InvalidRecord)
    }
    val stamp = try r.createdAt.toEpochMilli catch { case _: ArithmeticException => refuse(k, Refusal.InvalidRecord) }
    requireAt(k, stamp >= 0L, Refusal.InvalidRecord)
    val stored = CohortRequest(r.owner, r.request, family, r.targetProfile, r.selectionHash, answer.heads, answer.invalidatedClaims,
      stamp, 0L, 0L, Option.when(answer.targetProfile != r.targetProfile)(answer.targetProfile), CohortStamp.remainder(r.createdAt))
    requireAt(k, encode(project(stored)) == encode(r), Refusal.InvalidRecord)
    stored
  }

  def project(r: CohortRequest): Record.CohortRequest = {
    val k = requestKey(r.owner, r.request)
    requireAt(k, r.purgedComplete == 0L && r.purgedSuperseded == 0L, Refusal.InvalidRecord)
    val replay = r.answer
    val json = Wire.encode(OwnerReindexResult.codecJson,
      OwnerReindexResult(replay.requestId, replay.targetProfile, replay.heads, replay.queued, replay.alreadyCurrent, replay.invalidatedClaims))
    Record.CohortRequest(r.owner, r.request, r.profile, r.selectionHash, Value.SemanticJson(json), r.latest.instant)
  }

  def member(r: Record.CohortMember, parent: Key, profile: String, source: Option[Source]): CohortMember = {
    val k = key(r)
    requireText(k, r.owner)
    requireText(k, profile)
    requireAt(k, r.revision > 0 && r.targetEpoch >= 0L, Refusal.InvalidRecord)
    requireAt(k, requestKey(r.owner, r.request) == parent && source.forall(_.owner == r.owner), Refusal.MissingLink)
    CohortMember(MemberRef(r.owner, r.request, r.session), r.revision, profile, r.targetEpoch, r.run.job, r.run.run,
      r.previous, MemberWitness(r.completed, None), MemberWitness(r.retirement, None), identityOnly = source.forall(_.removed))
  }

  def project(view: ReadView, m: CohortMember): Record.CohortMember = at(memberKey(m.ref)) {
    def effect(w: MemberWitness) = CohortRetirement.effective(view, m.ref.source, w)
    Record.CohortMember(m.ref.owner, m.ref.request, m.ref.source, m.revision, Run(m.job, m.run), m.targetEpoch,
      m.previousGeneration, effect(m.completion), effect(m.retirement))
  }

  def requestRows(r: CohortRequest, latest: Option[LatestRequest]): Vector[Row] =
    Vector(CohortRequestRow.row(r)) ++ Option.when(latest.forall(r.latest.after))(LatestRequestRow.row(r.owner -> r.latest))
}

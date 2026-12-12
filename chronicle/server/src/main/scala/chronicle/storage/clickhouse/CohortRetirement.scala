package chronicle.storage.clickhouse

import chronicle.{Check, Claim}
import java.util.UUID
import ponygirls.clickhouse.{KeyRange, ReadLimits, ReadView, Row, UnitLimits, WriteView}
import scala.collection.mutable

private[clickhouse] object CohortRetirement extends RetirementReservation {
  import ChronicleKinds.{CohortRun, CohortSource, Gen, PinRetirement, RetirementGuard as GuardKind, RetirementTicket as TicketKind}

  private[clickhouse] def generation(view: ReadView, source: UUID, id: UUID): Option[StoredGeneration] =
    view.get(Gen.name, GenRow.key(source, id)).map(GenRow.value)

  def active(view: ReadView, source: UUID, witness: TicketWitness): Boolean =
    generation(view, source, witness.root).exists(_.activates(witness))

  private def markerKey(source: UUID, id: UUID): (String, String) = PinRetirement.name -> PinRetirement.key(source, id)

  /** Called after the read has admitted the source and matched the pin's published generation and revision. */
  def retired(view: ReadView, pinned: StoredGeneration): Boolean =
    pinned.retired || view.get(PinRetirement.name, PinRetirement.key(pinned.source, pinned.id)).map(PinRetirementRow.value)
      .exists(marker => active(view, pinned.source, marker.witness))

  def effective(view: ReadView, source: UUID, field: MemberWitness): Option[UUID] =
    field.materialized.orElse(field.conditional.filter(active(view, source, _)).map(_.root))

  def runKeys(claim: Claim): Vector[(String, String)] =
    if (!Keys.fits(claim.owner)) Vector.empty else Vector(CohortRun.name -> CohortRun.key(claim.owner, claim.jobId, claim.runId))

  // The cheap probe can travel with the source or authority read. Only a source at a target with member rows needs a second read.
  def targetProbe(claim: Claim): Vector[KeyRange] =
    if (!Keys.fits(claim.owner) || claim.targetEpoch < 0L) Vector.empty
    else Vector(KeyRange(CohortSource.name, SourceMemberLinkRow.targetPrefix(claim.owner, claim.sessionId, claim.profile, claim.targetEpoch), None, 1, reverse = false))

  private def exact(view: ReadView, claim: Claim, link: Option[Row]): Option[CohortMember] = link.map { row =>
    val pointer = RunMemberLinkRow.value(row)
    CohortRows.member(view, pointer.ref).filter(member => member.ref.owner == claim.owner && member.job == claim.jobId && member.run == claim.runId)
      .getOrElse(Stored.broken(CohortRun))
  }
  def isolated(view: ReadView, claim: Claim, link: Option[Row]): Boolean = exact(view, claim, link).nonEmpty

  private case class TargetScope(owner: String, source: UUID, profile: String, epoch: Long, revision: Int) {
    def members(view: ReadView): Iterator[CohortMember] = CohortRows.atTarget(view, owner, source, profile, epoch, revision)
  }
  private def scope(claim: Claim): TargetScope = TargetScope(claim.owner, claim.sessionId, claim.profile, claim.targetEpoch, claim.revision)

  def requiresRoot(view: ReadView, claim: Claim, link: Option[Row], hasTarget: Boolean): Boolean =
    isolated(view, claim, link) || (hasTarget && scope(claim).members(view).exists(member => effective(view, claim.sessionId, member.retirement).isEmpty))

  private class Verdicts(view: ReadView, source: UUID) {
    private val known = mutable.HashMap.empty[TicketWitness, Boolean]
    def applies(witness: TicketWitness): Boolean = known.getOrElseUpdate(witness, active(view, source, witness))
    def fulfilled(field: MemberWitness): Boolean = field.materialized.nonEmpty || field.conditional.exists(applies)
  }

  private def pins(view: ReadView, source: UUID, verdicts: Verdicts): Set[UUID] =
    OwnerOperationRows.rows(view, Gen, Gen.prefix(source)).filter(_.columns.s1 == GenRow.Published).map(GenRow.value).filterNot(_.retired)
      .grouped(ReadLimits.MaxKeys).flatMap { batch =>
        val prior = batch.map(_.id).toVector
        val marks = Reads.all(view, prior.map(markerKey(source, _))).rows
        prior.zip(marks).collect { case (id, marker) if !marker.map(PinRetirementRow.value).exists(mark => verdicts.applies(mark.witness)) => id }
      }.toSet

  final case class Plan(source: UUID, rootRequired: Boolean, priorPins: Set[UUID], members: Vector[MemberObligation], publishingMember: Option[MemberRef]) {
    def draft(binding: PrepareBinding): PrepareDraft = PrepareDraft(source, binding, priorPins, members)
    def needsPrepare: Boolean = PrepareBudget.needsPrepare(priorPins, members, publishingMember)
    def requireFits(limits: UnitLimits): Unit = if (needsPrepare) PrepareBudget.requireFits(limits, draft(PrepareBinding.sizing))
    def requireRoot(nonRoot: Boolean): Unit = Check(!nonRoot || !rootRequired, "stale-claim", "an explicit rebuild requires a root publication")
    def inline(view: WriteView, root: UUID): Unit = members.foreach { obligation =>
      val member = obligation.member
      view.put(CohortMemberRow.row(member.copy(
        completion = if (obligation.complete) MemberWitness(Some(root), None) else member.completion,
        retirement = if (obligation.retire) MemberWitness(Some(root), None) else member.retirement)))
    }
  }

  private def plan(view: ReadView, source: UUID, exactRun: Boolean, publishing: Option[CohortMember], waiting: Iterator[CohortMember]): Plan = {
    val verdicts = new Verdicts(view, source)
    val obligations = waiting.flatMap { member =>
      val complete = publishing.exists(_.ref == member.ref) && !verdicts.fulfilled(member.completion)
      val retire = !verdicts.fulfilled(member.retirement)
      Option.when(complete || retire)(MemberObligation(member, complete, retire))
    }.toVector
    val retiring = obligations.exists(_.retire)
    Plan(source, exactRun || retiring, if (retiring) pins(view, source, verdicts) else Set.empty, obligations, publishing.map(_.ref))
  }

  def plan(view: ReadView, claim: Claim, link: Option[Row], hasTarget: Boolean): Plan = {
    val run = exact(view, claim, link)
    val publishing = run.filter(_.matchesCompletion(claim))
    val waiting = if (hasTarget) scope(claim).members(view) else Iterator.empty
    // Completion uses the run's canonical record even when it does not wait for retirement anymore.
    plan(view, claim.sessionId, run.nonEmpty, publishing,
      publishing.iterator ++ waiting.filterNot(member => publishing.exists(_.ref == member.ref)))
  }

  override def reserve(view: ReadView, limits: UnitLimits, prospective: Iterator[CohortMember]): Unit = {
    prospective.toVector.groupBy(_.ref.source).foreach { (source, candidates) =>
      candidates.foreach { publishing =>
        val target = TargetScope(publishing.ref.owner, source, publishing.profile, publishing.targetEpoch, publishing.revision)
        val newMembers = candidates.filter(m => m.ref.owner == target.owner && m.profile == target.profile && m.targetEpoch == target.epoch && m.revision <= target.revision)
        val refs = newMembers.map(_.ref).toSet
        val waiting = target.members(view).filterNot(m => refs(m.ref)) ++ newMembers.iterator
        plan(view, source, exactRun = true, Some(publishing), waiting).requireFits(limits)
      }
    }
  }

  final case class Prepared(binding: PrepareBinding, prior: Option[PublishedGeneration], described: StoredGeneration)

  // Bind the member's identity and the effects this ticket owns, not another ticket's independent witness.
  // The actual rows are still sized and written whole, and the switch checks the installed owned fields below.
  private def bind(witness: TicketWitness, claim: Claim, staging: StoredStaging, plan: Plan): PrepareBinding = {
    val owned = plan.members.map { obligation =>
      val member = obligation.member
      obligation.copy(member = member.copy(
        completion = if (obligation.complete) member.completion else MemberWitness.empty,
        retirement = if (obligation.retire) member.retirement else MemberWitness.empty))
    }
    PrepareBinding.bound(witness, claim, staging, plan.priorPins, owned)
  }

  def prepare(view: WriteView, claim: Claim, staging: StoredStaging, described: StoredGeneration, prior: Option[PublishedGeneration], plan: Plan): Prepared = {
    plan.requireFits(view.unitLimits)
    val binding = bind(TicketWitness(staging.generation, UUID.randomUUID()), claim, staging, plan)
    val draft = plan.draft(binding)
    PrepareBudget.requireFits(view.unitLimits, draft)
    draft.rows.foreach(view.put)
    Prepared(binding, prior, described)
  }

  def installed(view: ReadView, claim: Claim, staging: StoredStaging, described: StoredGeneration, prior: Option[PublishedGeneration], plan: Plan, held: Prepared): Boolean = {
    val source = staging.source
    val binding = held.binding
    val witness = binding.witness
    held.prior == prior && held.described == described && plan.needsPrepare &&
      bind(witness, claim, staging, plan) == binding && {
        val keys = Vector(GuardKind.name -> GuardKind.key(source), TicketKind.name -> TicketKind.key(source, witness.ticket))
        val got = Reads.all(view, keys).rows
        got(0).map(RetirementGuardRow.value).contains(RetirementGuard(source, binding)) &&
          got(1).map(RetirementTicketRow.value).contains(RetirementTicket(source, binding)) &&
          plan.members.forall(obligation => CohortMemberRow.row(obligation.member) == obligation.prepared(witness)) &&
          plan.priorPins.iterator.grouped(ReadLimits.MaxKeys).forall { batch =>
            val rows = Reads.all(view, batch.map(markerKey(source, _)).toVector).rows
            batch.zip(rows).forall((id, row) => row.map(PinRetirementRow.value).contains(PinRetirementMarker(source, id, witness)))
          }
      }
  }
}

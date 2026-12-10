package chronicle.storage.mongodb

import chronicle.{Check, AccountReading, AccountUnit, OwnerMutations, OwnerProfileSwitch, OwnerReindexOutcome, OwnerReindexPreview, OwnerUnit, Receipted}
import chronicle.api.*
import java.util.UUID
import ponygirls.mongodb.WriteUnit

private[mongodb] final class MongoOwnerMutations(storage: StorageUnits, units: MongoAccountUnits, retry: OwnerRetry, purged: PurgedSources, rebuild: MongoOwnerReindex) extends OwnerMutations {
  def mutate[A](owner: String)(work: OwnerUnit => A): A = storage.writing { view =>
    units.joinChanges(view) { (accounts, changes) =>
      accounts.mutex(owner)
      work(new Owning(view, accounts, changes, owner))
    }
  }
  def groups(user: String): GroupsResult = storage.reading(Sharing.groupsOf(_, user))
  def receipt(owner: String, request: UUID): Result = storage.reading { view =>
    MutationReceipts.get(view, owner, request).map(_.result).getOrElse(throw OwnerMutations.noReceipt)
  }
  def retryFailedPlan(owner: String): RetryFailedPlan = storage.reading(view => retry.plan(view, owner))
  // The owner's mass retry is not built on this storage: its plan here, and its apply in the owner's unit below.
  // It makes the jobs that it renews members of a cohort at the owner's unchanged target epoch, and this storage's
  // worker sees a cohort's member only above target epoch 0 and reads one member of a source at an epoch
  // (Rebuilds.member, Rebuilds.exact): a renewed job of an owner still at target epoch 0 would be an ordinary job
  // here, and of two members that a session has at one epoch one would be read. The port's contract says so
  // (OwnerMutations, "The stores"), and the contract cases that reach one of the two members are no cases of this
  // store (StorePart.UnchangedEpochCohort).
  def massRetryPlan(owner: String)(judged: AccountReading => Unit): MassRetryPlan = throw new NotBuilt("OwnerMutations.massRetryPlan", None)
  def reindexPlan(owner: String)(judged: AccountReading => Unit): OwnerReindexPreview = storage.reading(view => units.joinReading(view) { joined => judged(joined); rebuild.preview(view, owner) })
  def profileSwitchPlan(owner: String)(judged: AccountReading => Unit): OwnerProfileSwitch.Preview = storage.reading(view => units.joinReading(view) { joined => judged(joined); rebuild.switchPlan(view, owner) })
  def reindexStatus(owner: String, request: UUID)(judged: AccountReading => Unit): ReindexStatusResult = storage.reading(view => units.joinReading(view) { joined => judged(joined); rebuild.status(view, owner, request) })

  private final class Owning(view: WriteUnit, account: AccountUnit, changes: AccountWrites, owner: String) extends OwnerUnit {
    export account.*
    def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A = view.attempt(step)(refusal)
    def receipted(request: UUID, digest: String, token: Option[UUID])(execute: => Result): Receipted =
      MutationReceipts.get(view, owner, request) match {
        case Some(stored) =>
          OwnerMutations.bound(stored.digest, digest)
          Receipted(stored.result, true, stored.token)
        case None =>
          val result = execute
          changes.admit(1, MutationReceipts.collection.entries)
          MutationReceipts.insert(view, owner, request, StoredMutationReceipt(digest, OwnerMutations.kept(result), token))
          Receipted(result, false, token)
      }
    def memberships(user: String): Int = Sharing.memberships(view, user)
    def created(group: UUID, name: String): Unit = {
      changes.admit(2, Sharing.groups.entries + Sharing.members.entries)
      Sharing.create(view, group, owner, name)
      addMember(group)
    }
    def held(group: UUID): Boolean = owns(group)
    def owns(group: UUID): Boolean = Sharing.group(view, group).exists(_.text("owner") == owner)
    def members(group: UUID): Int = Sharing.memberCount(view, group)
    def invitations(group: UUID): Int = Sharing.invitationCount(view, group)
    def invited(invitation: UUID, group: UUID, target: String): Unit = {
      changes.admit(1, Sharing.invites.entries)
      Sharing.invite(view, invitation, group, target)
    }
    def invitation(invitation: UUID): Option[UUID] = Sharing.openInvitation(view, invitation, owner)
    def accepted(invitation: UUID, group: UUID): Unit = {
      Check(Sharing.openInvitation(view, invitation, owner).contains(group), "not-found", "invitation not found")
      changes.admit(1, Sharing.invites.entries)
      if (!Sharing.isMember(view, group, owner)) {
        changes.admit(1, Sharing.members.entries)
        addMember(group)
      }
      Sharing.accept(view, invitation)
    }
    def removed(group: UUID, user: String): Unit = if (Sharing.isMember(view, group, user)) {
      changes.admit(1, Sharing.members.entries)
      Sharing.remove(view, group, user)
      secure(1)
    }
    def deleted(group: UUID): Unit = if (Sharing.group(view, group).nonEmpty) {
      val members = Sharing.memberIds(view, group, storage.limits.unit.documents)
      changes.admit(2L + members.size, Sharing.groups.entries + Sharing.deletedGroups.entries + members.size.toLong * Sharing.members.entries)
      Sharing.delete(view, group, members)
      secure(members.size)
    }
    private def addMember(group: UUID): Unit = {
      Sharing.add(view, group, owner)
      secure(1)
    }
    private def secure(members: Int): Unit = if (members > 0) changes.required {
      changes.admit(1, Epochs.collection.entries)
      Epochs.secure(view, members)
    }
    def retryJob(job: UUID): Unit = retry.one(view, changes, owner, job)
    def retryFailed(request: UUID, targetProfile: String, selectionHash: String, confirm: Boolean): RetryFailedResult =
      retry.failed(view, changes, owner, request, targetProfile, selectionHash, confirm)
    def massRetry(request: UUID, targetProfile: String, selectionHash: String, confirm: Boolean): MassRetryResult = throw new NotBuilt("OwnerUnit.massRetry", None)
    def purge(source: UUID): Boolean = purged.mark(view, changes, owner, source)
    def reindex(request: UUID, targetProfile: String, selectionHash: String, confirm: Boolean): OwnerReindexOutcome = rebuild.rebuild(view, changes, owner, request, targetProfile, selectionHash, confirm)
    def profileSwitch(request: OwnerProfileSwitch.Apply): Unit = rebuild.switch(view, changes, owner, request)
  }
}

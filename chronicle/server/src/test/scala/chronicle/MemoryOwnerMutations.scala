package chronicle

import chronicle.api.*
import java.time.{Clock,Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What the in-memory archive keeps of its owners' mutations ([[OwnerMutations]]): the receipts of their requests,
  * the groups with their members, and the invitations (`ch_mutations`, `ch_groups`, `ch_members`, `ch_invites`). The
  * units are the archive's (MemoryAccountUnits, which is the archive's side of both ports): every member here is
  * called inside one, under the archive's lock, and what a unit changed of these rows is put back with the unit
  * ([[kept]]). `clock` is the archive's clock, by which an invitation's end is judged. `secured` is told each
  * membership that is added or removed, as PostgreSQL's trigger on `ch_members` advances the security epoch for each
  * row; a group and an invitation advance none.
  *
  * Strict: it keeps what PostgreSQL's tables keep and refuses what their keys refuse, as a failure of the store's own
  * (a group or an invitation under an id that is held, a member or an invitation of a group that is not there, a
  * second receipt under a request id). A row's reference to its user is not judged here: the logic names the users
  * it read in the unit. A receipt keeps its result as the text PostgreSQL keeps, and a repeat is answered what that
  * text decodes to. An invitation's end is kept to the microsecond. */
final class MemoryOwnerRows(clock: Clock,secured: () => Unit) {
  import MemoryOwnerRows.*
  private var receipts=Map.empty[(String,UUID),Receipt]
  private var groups=Map.empty[UUID,Group]
  private var members=Set.empty[(UUID,String)]
  private var invites=Map.empty[UUID,Invite]
  /** What a unit may change of these rows, kept: the answer puts it back. */
  def kept(): () => Unit = {
    val held=(receipts,groups,members,invites)
    () => { receipts=held._1; groups=held._2; members=held._3; invites=held._4 }
  }
  private def refused(what: String): Nothing = throw StorageFailure(StorageFailureClass.Fault,None,new IllegalStateException(s"the in-memory archive $what"))
  private def open(invite: Invite): Boolean = !invite.accepted && invite.expires.isAfter(clock.instant())
  private def join(group: UUID,user: String): Unit = if(!members((group,user))) { members+=((group,user)); secured() }

  // ---- receipts ----
  def receipt(owner: String,request: UUID): Option[Receipt] = receipts.get((owner,request))
  /** The result stored under the owner's request id as a receipt keeps it (OwnerMutations.kept). */
  def record(owner: String,request: UUID,digest: String,result: Result,token: Option[UUID]): Unit = {
    if(receipts.contains((owner,request))) refused("holds one receipt under a request id of an owner")
    receipts=receipts.updated((owner,request),Receipt(digest,Wire.encode(Result.codecJson,OwnerMutations.kept(result)).noSpaces,token))
  }
  /** How many receipts the archive keeps of the owner (ContractStore.receipts). */
  def receiptsOf(owner: String): Int = receipts.keysIterator.count(_._1==owner)

  // ---- groups, members, invitations ----
  def memberships(user: String): Int = members.count(_._2==user)
  def create(group: UUID,owner: String,name: String): Unit = {
    if(groups.contains(group)) refused("holds one group under an id")
    groups=groups.updated(group,Group(owner,name)); join(group,owner)
  }
  def owner(group: UUID): Option[String] = groups.get(group).map(_.owner)
  def membersOf(group: UUID): Int = members.count(_._1==group)
  def invitationsTo(group: UUID): Int = invites.valuesIterator.count(invite => invite.group==group && open(invite))
  def invite(invitation: UUID,group: UUID,target: String): Unit = {
    if(invites.contains(invitation)) refused("holds one invitation under an id")
    if(!groups.contains(group)) refused("holds no invitation to a group it does not keep")
    invites=invites.updated(invitation,Invite(group,target,clock.instant().truncatedTo(ChronoUnit.MICROS).plus(OwnerMutations.invitationHours.toLong,ChronoUnit.HOURS),false))
  }
  /** The end of the invitation `invitation`, open or not (ContractStore.endInvitation). */
  def end(invitation: UUID): Instant = invites.getOrElse(invitation,refused("holds no such invitation")).expires
  /** The group of the open invitation `invitation` to `target`. */
  def invitation(invitation: UUID,target: String): Option[UUID] = invites.get(invitation).filter(invite => invite.target==target && open(invite)).map(_.group)
  def accept(invitation: UUID,group: UUID,user: String): Unit = {
    if(!groups.contains(group)) refused("holds no member of a group it does not keep")
    join(group,user)
    invites=invites.updatedWith(invitation)(_.map(_.copy(accepted=true)))
  }
  def remove(group: UUID,user: String): Unit = if(members((group,user))) { members-=((group,user)); secured() }
  /** The group with its members and its invitations, as the tables' cascades remove them. */
  def delete(group: UUID): Unit = {
    val gone=members.filter(_._1==group)
    groups-=group; members--=gone; gone.foreach(_ => secured()); invites=invites.filter((_,invite) => invite.group!=group)
  }
  /** Every membership of every group removed, as a table of members that is emptied whole loses them
    * (DummyArchive.revokeAllSharing): `secured` is told each one. The groups and the invitations stay. */
  def dissolve(): Unit = { val gone=members.size; members=Set.empty; (1 to gone).foreach(_ => secured()) }
  /** Whether the two are members of one group: each then reads the other's sessions. */
  def together(one: String,other: String): Boolean = members.exists((group,user) => user==one && members((group,other)))
  /** OwnerMutations.groups: the first hundred groups of the user by id, of each the first hundred members by id, and
    * the first hundred open invitations to the user by id. An id's order is that of its canonical text, a user's
    * that of its code points. */
  def listed(user: String): GroupsResult = {
    val joined=members.iterator.collect { case (group,`user`) => group }.toList.sortBy(_.toString).take(100)
    val invited=invites.iterator.filter((_,invite) => invite.target==user && open(invite)).toList.sortBy(_._1.toString).take(100)
    GroupsResult(joined.map(group => GroupInfo(group,groups(group).name,groups(group).owner,members.iterator.collect { case (`group`,member) => member }.toList.sorted(TextOrder.codePoints).take(100))),
      invited.map((id,invite) => InviteInfo(id,invite.group,invite.target,invite.expires.toString)))
  }
}
object MemoryOwnerRows {
  /** A receipt: the digest its request id is bound to, the result as PostgreSQL keeps it (the text of its JSON,
    * without a secret) and the token that executed it first. */
  final case class Receipt(digest: String,result: String,token: Option[UUID]) {
    /** What a repeat is answered: the stored text, decoded. */
    def answered: Result = Wire.decode(Result.codecJson,Wire.parse(result))
  }
  private final case class Group(owner: String,name: String)
  private final case class Invite(group: UUID,target: String,expires: Instant,accepted: Boolean)
}

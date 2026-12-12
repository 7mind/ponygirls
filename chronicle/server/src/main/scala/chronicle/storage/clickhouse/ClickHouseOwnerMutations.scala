package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Columns, ReadView, Row, WriteView}

private[clickhouse] final class ClickHouseOwnerMutations(storage: ClickHouseStorage, catalog: IndexProfileCatalog) extends OwnerMutations {
  def mutate[A](owner: String)(work: OwnerUnit => A): A = storage.writing { raw =>
    storage.accountUnits.joining(raw) { (view, joined) =>
      joined.mutex(owner)
      work(new Owning(view, joined, owner))
    }
  }
  def groups(user: String): GroupsResult = storage.reading(Sharing.list(_, user))
  def receipt(owner: String, request: UUID): Result = storage.reading(view =>
    MutationRow.get(view, owner, request).map(_.result).getOrElse(throw OwnerMutations.noReceipt))
  def retryFailedPlan(owner: String): RetryFailedPlan = storage.reading(OwnerRetries.plan(_, owner, catalog, storage.indexingPolicy))
  def massRetryPlan(owner: String)(judged: AccountReading => Unit): MassRetryPlan = throw new NotBuilt("OwnerMutations.massRetryPlan", "A5")
  def reindexPlan(owner: String)(judged: AccountReading => Unit): OwnerReindexPreview = throw new NotBuilt("OwnerMutations.reindexPlan", "A5")
  def profileSwitchPlan(owner: String)(judged: AccountReading => Unit): OwnerProfileSwitch.Preview = throw new NotBuilt("OwnerMutations.profileSwitchPlan", "A5")
  def reindexStatus(owner: String, request: UUID)(judged: AccountReading => Unit): ReindexStatusResult = throw new NotBuilt("OwnerMutations.reindexStatus", "A5")

  private final class Owning(view: AccountWrites, unit: AccountUnit, owner: String) extends OwnerUnit {
    export unit.*
    def receipted(request: UUID, digest: String, token: Option[UUID])(execute: => Result): Receipted = MutationRow.get(view, owner, request) match {
      case Some(prior) =>
        OwnerMutations.bound(prior.digest, digest)
        Receipted(prior.result, true, prior.token)
      case None =>
        val response = execute
        view.required(view.put(MutationRow.row(owner, request, StoredMutation(digest, OwnerMutations.kept(response), token))))
        Receipted(response, false, token)
    }
    def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A = try view.attempt(step) catch {
      case failure if refusal.isDefinedAt(failure) => refusal(failure)
    }
    def memberships(user: String): Int = Sharing.groups(view, user).size
    def created(group: UUID, name: String): Unit = {
      Check(Sharing.group(view, group).isEmpty, "conflict", "group already exists")
      view.put(Sharing.groupRow(group, owner, name))
      Sharing.add(view, group, owner)
    }
    def held(group: UUID): Boolean = owns(group)
    def owns(group: UUID): Boolean = Sharing.group(view, group).exists(_._1 == owner)
    def members(group: UUID): Int = Sharing.members(view, group).size
    def invitations(group: UUID): Int = Sharing.open(view, Sharing.invites(view, ChronicleKinds.InviteByGroup, group)).size
    def invited(invitation: UUID, group: UUID, target: String): Unit = Sharing.invite(view, invitation, group, target)
    def invitation(invitation: UUID): Option[UUID] = Sharing.invitation(view, invitation).filter(row => row.target == owner && row.open(view.stamp)).map(_.group)
    def accepted(invitation: UUID, group: UUID): Unit = {
      val current = Sharing.invitation(view, invitation).filter(row => row.group == group && row.target == owner && row.open(view.stamp)).getOrElse(throw DomainError("not-found", "invitation not found"))
      Sharing.add(view, group, owner)
      Sharing.accepted(view, current)
    }
    def removed(group: UUID, user: String): Unit = Sharing.remove(view, group, user)
    def deleted(group: UUID): Unit = Sharing.delete(view, group)
    def retryJob(job: UUID): Unit = OwnerRetries.one(view, owner, job, catalog, storage.indexingPolicy)
    def retryFailed(request: UUID, profile: String, selectionHash: String, confirm: Boolean): RetryFailedResult =
      OwnerRetries.bulk(view, owner, request, profile, selectionHash, confirm, catalog, storage.indexingPolicy)
    def massRetry(request: UUID, targetProfile: String, selectionHash: String, confirm: Boolean): MassRetryResult = throw new NotBuilt("OwnerUnit.massRetry", "A5")
    def reindex(request: UUID, targetProfile: String, selectionHash: String, confirm: Boolean): OwnerReindexOutcome = throw new NotBuilt("OwnerUnit.reindex", "A5")
    def profileSwitch(request: OwnerProfileSwitch.Apply): Unit = throw new NotBuilt("OwnerUnit.profileSwitch", "A5")
    def purge(source: UUID): Boolean = PurgedSources.mark(view, owner, source)
  }
}

private[clickhouse] final case class StoredMutation(digest: String, result: Result, token: Option[UUID])
private[clickhouse] object MutationRow {
  import ChronicleKinds.Mutation
  import Stored.*
  def row(owner: String, request: UUID, value: StoredMutation): Row = Row(Mutation.name, Mutation.key(owner, request),
    Json.obj("digest" -> Json.fromString(value.digest), "result" -> Wire.encode(Result.codecJson, value.result), "token" -> maybe(value.token.map(_.toString))).noSpaces,
    Columns.empty)
  def get(view: ReadView, owner: String, request: UUID): Option[StoredMutation] =
    Option.when(Keys.fits(owner))(view.get(Mutation.name, Mutation.key(owner, request))).flatten.map { row =>
      val body = fields(Mutation, row.body)
      StoredMutation(body.text(Mutation, "digest"), Wire.decode(Result.codecJson, body.json(Mutation, "result")), body.maybeText(Mutation, "token").map(id(Mutation, _)))
    }
}

private[clickhouse] object Sharing {
  import ChronicleKinds.{Group, Invite, InviteByGroup, InviteByUser, Member, MemberOf}
  import Stored.*
  private val ListLimit = 100
  private val InviteLifetime = java.time.Duration.ofHours(OwnerMutations.invitationHours.toLong)
  private val MicrosPerMilli = 1000L
  private val MicrosPerSecond = 1000000L
  private val NanosPerMicro = 1000L
  private def clockMicros(now: Long): Long = Math.multiplyExact(now, MicrosPerMilli)
  final case class Invitation(id: UUID, group: UUID, target: String, until: Long, accepted: Boolean) {
    def open(now: Long): Boolean = !accepted && until > clockMicros(now)
    def expires: Instant = Instant.ofEpochSecond(until / MicrosPerSecond, (until % MicrosPerSecond) * NanosPerMicro)
  }
  private def rows(view: ReadView, kind: Kind, prefix: KeyValue): Iterator[Row] = {
    def page(after: Option[String]): Vector[Row] = view.range(kind.page(prefix)(after, Users.PageRows))
    Iterator.iterate(page(None))(last => if (last.size == Users.PageRows) page(Some(last.last.key)) else Vector.empty).takeWhile(_.nonEmpty).flatten
  }
  def groups(view: ReadView, user: String): Iterator[UUID] = if (!Keys.fits(user)) Iterator.empty else OwnerAccess.groups(view, user, view.range(OwnerAccess.firstGroups(user)))
  def members(view: ReadView, group: UUID): Iterator[String] = rows(view, Member, group).map(row => text(Member, parts(Member, row.key)(1)))
  def groupRow(group: UUID, owner: String, name: String): Row = Row(Group.name, Group.key(group), Json.obj("owner" -> Json.fromString(owner), "name" -> Json.fromString(name)).noSpaces, Columns.empty.copy(s1 = owner))
  def group(view: ReadView, id: UUID): Option[(String, String)] = view.get(Group.name, Group.key(id)).map { row =>
    val body = fields(Group, row.body)
    body.text(Group, "owner") -> body.text(Group, "name")
  }
  private def invitationRow(value: Invitation): Row = Row(Invite.name, Invite.key(value.id), Json.obj("group" -> Json.fromString(value.group.toString),
    "target" -> Json.fromString(value.target), "until" -> Json.fromLong(value.until), "accepted" -> Json.fromBoolean(value.accepted)).noSpaces,
    Columns.empty.copy(t1 = value.until))
  def invitation(view: ReadView, key: UUID): Option[Invitation] = view.get(Invite.name, Invite.key(key)).map { row =>
    val body = fields(Invite, row.body)
    val until = body.whole(Invite, "until")
    if (row.columns.t1 != until) broken(Invite)
    Invitation(key, id(Invite, body.text(Invite, "group")), body.text(Invite, "target"), until, body.flag(Invite, "accepted"))
  }
  def invites(view: ReadView, kind: Kind, prefix: KeyValue): Iterator[Invitation] = rows(view, kind, prefix).map(row =>
    invitation(view, id(kind, parts(kind, row.key)(1))).getOrElse(broken(kind)))
  def open(view: ReadView, invites: Iterator[Invitation]): Iterator[Invitation] = invites.filter(_.open(view.stamp))
  def invite(view: WriteView, key: UUID, group: UUID, target: String): Unit = {
    Check(Sharing.group(view, group).nonEmpty, "not-found", "group not found")
    Check(invitation(view, key).isEmpty, "conflict", "invitation already exists")
    invitationRows(Invitation(key, group, target, clockMicros(Math.addExact(view.stamp, InviteLifetime.toMillis)), false)).foreach(view.put)
  }
  private def invitationRows(value: Invitation): Vector[Row] = Vector(invitationRow(value),
    Row(InviteByGroup.name, InviteByGroup.key(value.group, value.id), "", Columns.empty),
    Row(InviteByUser.name, InviteByUser.key(value.target, value.id), "", Columns.empty))
  def transferredInvitation(key: UUID, group: UUID, target: String, expires: Instant, accepted: Boolean): Vector[Row] = {
    require(expires.getNano % NanosPerMicro == 0L, "invitation expiry is not a microsecond instant")
    val until = Math.addExact(Math.multiplyExact(expires.getEpochSecond, MicrosPerSecond), expires.getNano / NanosPerMicro)
    invitationRows(Invitation(key, group, target, until, accepted))
  }
  def accepted(view: WriteView, value: Invitation): Unit = view.put(invitationRow(value.copy(accepted = true)))
  def expire(view: WriteView, value: Invitation): Unit = view.put(invitationRow(value.copy(until = clockMicros(view.stamp))))
  private def changed(view: AccountWrites, count: Int)(work: => Unit): Unit = view.required {
    work
    Epochs.secure(view, Epochs.security(view), count)
  }
  def transferredMember(group: UUID, user: String): Vector[Row] = Vector(Row(Member.name, Member.key(group, user), "", Columns.empty),
    Row(MemberOf.name, MemberOf.key(user, group), "", Columns.empty))
  def add(view: AccountWrites, group: UUID, user: String): Unit = if (view.get(Member.name, Member.key(group, user)).isEmpty) changed(view, 1) {
    transferredMember(group, user).foreach(view.put)
  }
  def remove(view: AccountWrites, group: UUID, user: String): Unit = if (Keys.fits(user) && view.get(Member.name, Member.key(group, user)).nonEmpty) changed(view, 1) {
    view.delete(Member.name, Member.key(group, user))
    view.delete(MemberOf.name, MemberOf.key(user, group))
  }
  def delete(view: AccountWrites, group: UUID): Unit = {
    val users = members(view, group).toVector
    changed(view, users.size) {
      users.foreach { user =>
        view.delete(Member.name, Member.key(group, user)); view.delete(MemberOf.name, MemberOf.key(user, group))
      }
      invites(view, InviteByGroup, group).foreach { invite =>
        view.delete(Invite.name, Invite.key(invite.id))
        view.delete(InviteByUser.name, InviteByUser.key(invite.target, invite.id))
        view.delete(InviteByGroup.name, InviteByGroup.key(group, invite.id))
      }
      view.delete(Group.name, Group.key(group))
    }
  }
  def list(view: ReadView, user: String): GroupsResult = if (!Keys.fits(user)) GroupsResult(Nil, Nil) else {
    val listed = groups(view, user).take(ListLimit).map { key =>
      val (owner, name) = group(view, key).getOrElse(broken(Group))
      GroupInfo(key, name, owner, members(view, key).toList.sorted(using Claims.textOrder).take(ListLimit))
    }.toList
    val invitations = open(view, invites(view, InviteByUser, user)).take(ListLimit).map(value =>
      InviteInfo(value.id, value.group, value.target, value.expires.toString)).toList
    GroupsResult(listed, invitations)
  }
}

package chronicle.storage.mongodb

import chronicle.{Check, OwnerMutations}
import chronicle.api.{GroupInfo, GroupsResult, InviteInfo}
import java.time.temporal.ChronoUnit
import java.util.UUID
import com.mongodb.client.model.{Aggregates, Filters}
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.AdmissionEdge
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

private[mongodb] object Sharing {
  val members: Collection = Collection("ch_members", Vector(
    Index("user", Doc("user" -> Doc.int(1)), unique = false),
    Index("group", Doc("group" -> Doc.int(1)), unique = false)))

  val groups = Collection("ch_groups", Vector.empty)
  val invites = Collection("ch_invites", Vector(
    Index("target_open", Doc("target" -> Doc.int(1), "accepted" -> Doc.int(1), "expires" -> Doc.int(1)), unique = false),
    Index("group", Doc("group" -> Doc.int(1)), unique = false)))
  val deletedGroups = Collection("ch_deleted_groups", Vector.empty)
  val collections = Vector(groups, members, invites, deletedGroups)

  private val ListLimit = 100
  private val ids = ContentRows.ascending
  def memberKey(group: UUID, user: String): String = Keys.of(Keys.id(group), Keys.text(user))
  private def ofGroup(group: UUID) = Filters.eq("group", group.toString)
  private def ofUser(user: String) = Filters.eq("user", user)
  private def open(unit: ReadUnit) = Filters.and(Filters.eq("accepted", false), Filters.gt("expires", Doc.instant(unit.now)))

  def groupsOf(unit: ReadUnit, user: String): GroupsResult = {
    val listed = members.in(unit).all(Query(ofUser(user)).sorted(ids).limited(ListLimit)).map { doc =>
      val id = StoredKeys.id(members, "group", Stored(members.name, doc).text("group"))
      val row = group(unit, id).getOrElse(StoredKeys.broken(groups, "_id"))
      val users = members.in(unit).all(Query(ofGroup(id)).sorted(Doc("user" -> Doc.int(1))).limited(ListLimit))
        .map(doc => Stored(members.name, doc).text("user")).toList
      GroupInfo(id, row.text("name"), row.text("owner"), users)
    }.toList
    val joined = "liveGroup"
    val invitations = invites.in(unit).aggregate(Seq(Aggregates.`match`(Filters.and(Filters.eq("target", user), open(unit))), Aggregates.sort(ids),
      Aggregates.lookup(groups.name, "group", "_id", joined), Aggregates.`match`(Filters.exists(s"$joined.0")),
      Aggregates.limit(ListLimit), Aggregates.unset(joined)), None).map { doc =>
      val row = Stored(invites.name, doc)
      InviteInfo(StoredKeys.id(invites, "_id", row.id), StoredKeys.id(invites, "group", row.text("group")), user, row.instant("expires").toString)
    }.toList
    GroupsResult(listed, invitations)
  }
  def group(unit: ReadUnit, id: UUID): Option[Stored] = groups.in(unit).get(id.toString).map(Stored(groups.name, _))
  def memberships(unit: ReadUnit, user: String): Int = Math.toIntExact(members.in(unit).count(ofUser(user), None))
  def memberCount(unit: ReadUnit, group: UUID): Int = Math.toIntExact(members.in(unit).count(ofGroup(group), None))
  def invitationCount(unit: ReadUnit, id: UUID): Int =
    if (group(unit, id).isEmpty) 0 else Math.toIntExact(invites.in(unit).count(Filters.and(ofGroup(id), open(unit)), None))
  def isMember(unit: ReadUnit, group: UUID, user: String): Boolean = members.in(unit).get(memberKey(group, user)).nonEmpty
  def memberIds(unit: ReadUnit, group: UUID, limit: Int): Vector[String] = members.in(unit).all(Query(ofGroup(group)).projected(ContentRows.only("_id")).limited(limit)).map(Stored(members.name, _).id)
  def membershipIdentities(unit: ReadUnit, group: Option[UUID], limit: Option[Int]): Vector[(String, AdmissionEdge)] = {
    val selected = group.fold(Query.all)(id => Query(ofGroup(id))).projected(ContentRows.only("_id", "user", "group"))
    val query = limit.fold(selected)(selected.limited)
    members.in(unit).all(query).map { doc =>
      val row = Stored(members.name, doc)
      val group = StoredKeys.id(members, "group", row.text("group"))
      row.id -> AdmissionEdge(row.text("user"), group.toString)
    }
  }
  private def inviteIds(unit: ReadUnit, group: UUID, limit: Int): Vector[String] = invites.in(unit).all(Query(ofGroup(group)).projected(ContentRows.only("_id")).limited(limit)).map(Stored(invites.name, _).id)

  def create(unit: WriteUnit, group: UUID, owner: String, name: String): Unit = {
    Check(deletedGroups.in(unit).get(group.toString).isEmpty, "conflict", "group deletion is still in progress")
    groups.in(unit).insert(groupDocument(group, owner, name))
  }
  def groupDocument(group: UUID, owner: String, name: String): org.bson.BsonDocument =
    Doc("_id" -> Doc.text(group.toString), "owner" -> Doc.text(owner), "name" -> Doc.text(name))
  def add(unit: WriteUnit, group: UUID, user: String): Unit = members.in(unit).insert(memberDocument(group, user))
  def memberDocument(group: UUID, user: String): org.bson.BsonDocument =
    Doc("_id" -> Doc.text(memberKey(group, user)), "group" -> Doc.text(group.toString), "user" -> Doc.text(user))
  def remove(unit: WriteUnit, group: UUID, user: String): Unit = { members.in(unit).delete(memberKey(group, user)); () }
  def invite(unit: WriteUnit, invitation: UUID, id: UUID, target: String): Unit = {
    Check(group(unit, id).nonEmpty, "not-found", "group not found")
    invites.in(unit).insert(inviteDocument(invitation, id, target, unit.now.plus(OwnerMutations.invitationHours.toLong, ChronoUnit.HOURS), false))
  }
  def inviteDocument(invitation: UUID, group: UUID, target: String, expires: java.time.Instant, accepted: Boolean): org.bson.BsonDocument =
    Doc("_id" -> Doc.text(invitation.toString), "group" -> Doc.text(group.toString), "target" -> Doc.text(target),
      "expires" -> Doc.instant(expires), "accepted" -> Doc.flag(accepted))
  def openInvitation(unit: ReadUnit, invitation: UUID, target: String): Option[UUID] =
    invites.in(unit).first(Query(Filters.and(Filters.eq("_id", invitation.toString), Filters.eq("target", target), open(unit))))
      .map(doc => StoredKeys.id(invites, "group", Stored(invites.name, doc).text("group"))).filter(group(unit, _).nonEmpty)
  def accept(unit: WriteUnit, invitation: UUID): Unit = {
    invites.in(unit).update(Filters.eq("_id", invitation.toString), Doc("$set" -> Doc("accepted" -> Doc.flag(true))))
    ()
  }
  def delete(unit: WriteUnit, group: UUID, memberIds: Vector[String]): Unit = {
    memberIds.foreach(members.in(unit).delete)
    groups.in(unit).delete(group.toString)
    deletedGroups.in(unit).insert(Doc("_id" -> Doc.text(group.toString)))
  }

  /** A deleted group is already invisible. Its retained invitations are removed a bounded batch at a time. */
  def clearDeleted(unit: WriteUnit, keys: Int, bounds: UnitBounds): Boolean =
    deletedGroups.in(unit).first(Query.all.sorted(ids)).exists { marker =>
      val group = StoredKeys.id(deletedGroups, "_id", Stored(deletedGroups.name, marker).id)
      val room = math.min(keys, math.min(bounds.documents, bounds.indexEntries / invites.entries))
      bounds.admit(1, invites.entries)
      val removed = inviteIds(unit, group, room)
      if (removed.nonEmpty) invites.in(unit).deleteAll(Filters.in("_id", removed*))
      else deletedGroups.in(unit).delete(group.toString)
      true
    }

  def peers(unit: ReadUnit, reader: String, within: Option[FiniteDuration]): Vector[String] = {
    val rows = members.in(unit)
    val groups = rows.all(ContentRows.bounded(Query(Filters.eq("user", reader)), within)).map(doc => Stored(members.name, doc).text("group"))
    if (groups.isEmpty) Vector.empty
    else rows.all(ContentRows.bounded(Query(Filters.in("group", groups.asJava)), within)).map(doc => Stored(members.name, doc).text("user")).distinct
  }
}

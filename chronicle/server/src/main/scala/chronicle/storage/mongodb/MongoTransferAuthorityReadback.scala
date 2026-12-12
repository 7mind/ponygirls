package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.{Aggregates, Filters}
import java.util.UUID
import org.bson.{BsonDocument, BsonNull}
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}

private[mongodb] object MongoTransferAuthorityReadback {
  private val kind = Kind.Member
  private val members = Sharing.members
  private val UuidBytes = new UUID(0L, 0L).toString.length
  // Keep the native BSON, the decoded ordering keys and the canonical frames within one census budget.
  // The staged envelope includes the product BSON and is larger than either of the other two charges.
  private val NativeBytes = Bounds.Production.bytes / 3
  val groupLimit = MongoTransferKindSeam.GroupLimit(1, Bounds.Production.records, NativeBytes)

  private def refuse(code: Refusal, group: Option[UUID] = None): Nothing =
    throw TransferFailure(code, Some(kind), group.map(id => rangeOf(Key(kind, Vector(Part.Id(id))))))

  private def groupId(raw: String): UUID = {
    val id = try UUID.fromString(raw) catch { case _: IllegalArgumentException => refuse(Refusal.InvalidRecord) }
    if (id.toString != raw) refuse(Refusal.InvalidRecord)
    id
  }
  def decode(doc: BsonDocument): Record.Member = try {
    val row = Stored(members.name, doc)
    val group = groupId(row.text("group"))
    val user = row.text("user")
    if (row.id != Sharing.memberKey(group, user)) refuse(Refusal.InvalidRecord, Some(group))
    Record.Member(group, user)
  } catch { case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => refuse(Refusal.InvalidRecord) }

  def links(unit: ReadUnit, row: Record.Member): Unit = {
    def exists(collection: Collection, id: String): Boolean =
      collection.in(unit).first(Query.id(id).projected(ContentRows.only("_id"))).nonEmpty
    if (!exists(Sharing.groups, row.group.toString) || !exists(Users.collection, row.user))
      refuse(Refusal.MissingLink, Some(row.group))
  }

  private val documentSize = Doc("$bsonSize" -> Doc.text("$$ROOT"))
  private def groupRows(unit: ReadUnit, id: UUID): Vector[Record.Member] = {
    val in = members.in(unit)
    val filter = Doc("group" -> Doc.text(id.toString))
    val measured = in.aggregate(Vector(Aggregates.`match`(filter), Aggregates.limit(groupLimit.rows + 1),
      Doc("$group" -> Doc("_id" -> BsonNull.VALUE, "count" -> Doc("$sum" -> Doc.int(1)),
        "bytes" -> Doc("$sum" -> documentSize)))), None)
    measured.headOption.fold(Vector.empty[Record.Member]) { size =>
      val count = size.getNumber("count").longValue()
      val bytes = size.getNumber("bytes").longValue()
      if (count > groupLimit.rows || bytes > NativeBytes) refuse(Refusal.Limit, Some(id))
      val rows = in.all(Query(filter).limited(groupLimit.rows)).map(decode)
      if (!rows.forall(_.group == id)) refuse(Refusal.InvalidRecord, Some(id))
      val planned = rows.iterator.map(r => utf8(r.user).size.toLong + encode(r).size).sum
      if (bytes + planned > Bounds.Production.bytes) refuse(Refusal.Limit, Some(id))
      rows.sortBy(_.user)(using textOrder)
    }
  }

  /** Seek an occupied group on its native index. Canonical UUIDs sort in wire order, but escaped member _ids do not. */
  private def nextGroup(unit: ReadUnit, after: Option[UUID]): Option[UUID] = {
    val field = Doc.text("$group")
    val text = Doc("$eq" -> Doc.array(Vector(Doc("$type" -> field), Doc.text("string"))))
    val uuidLength = Doc("$eq" -> Doc.array(Vector(Doc("$strLenBytes" -> field), Doc.int(UuidBytes))))
    val candidate = Doc("$cond" -> Doc.array(Vector(text,
      Doc("$cond" -> Doc.array(Vector(uuidLength, field, BsonNull.VALUE))), BsonNull.VALUE)))
    val filter = after.fold(Filters.empty())(id => Filters.gt("group", id.toString))
    members.in(unit).aggregate(Vector(Aggregates.`match`(filter), Aggregates.sort(Doc("group" -> Doc.int(1))),
      Aggregates.limit(1), Aggregates.project(Doc("_id" -> Doc.int(0), "group" -> candidate))), None).headOption.map { row =>
      val value = row.get("group")
      if (!value.isString) refuse(Refusal.InvalidRecord)
      groupId(value.asString().getValue)
    }
  }

  def next(unit: ReadUnit, parts: Option[Vector[Part]], bounds: Bounds): Option[Record.Member] = {
    val after = parts.map {
      case Vector(Part.Id(group), Part.Text(user)) => group -> user
      case _ => refuse(Refusal.InvalidCursor)
    }
    val result = after.flatMap { (group, user) => groupRows(unit, group).find(r => textOrder.gt(r.user, user)) }
      .orElse(nextGroup(unit, after.map(_._1)).flatMap(groupRows(unit, _).headOption))
    result.foreach(row => MongoTransferStage.limited(encode(row).size <= bounds.bytes, key(row)))
    result
  }

  /** Walk the physical id index as well: group seeks alone cannot see a row with an absent or mistyped group.
    * Expression comparison is BSON-wide, unlike a query range bracketed to strings. */
  def checkNext(unit: ReadUnit, after: Option[String]): Option[String] = {
    val filter = after.fold(Filters.empty()) { id =>
      Doc("$expr" -> Doc("$gt" -> Doc.array(Vector(Doc.text("$_id"), Doc("$literal" -> Doc.text(id))))))
    }
    val fits = Doc("$lte" -> Doc.array(Vector(documentSize, Doc.long(NativeBytes))))
    val bounded = Doc("$cond" -> Doc.array(Vector(fits, Doc.text("$$ROOT"), BsonNull.VALUE)))
    members.in(unit).aggregate(Vector(Aggregates.`match`(filter), Aggregates.sort(StoredKeys.ascending),
      Aggregates.limit(1), Aggregates.project(Doc("_id" -> Doc.int(0), "member" -> bounded))), None).headOption.map { projected =>
      val native = projected.get("member")
      if (native.isNull) refuse(Refusal.Limit)
      val doc = native.asDocument()
      links(unit, decode(doc))
      Stored(members.name, doc).id
    }
  }
}

package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.{Aggregates, Filters}
import java.nio.charset.StandardCharsets.UTF_8
import org.bson.{BsonDocument, BsonNull, BsonString}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit}

/** Independent view of product requests/members. The caller authenticates the catalogue and full target witness,
  * then gives each call a new short majority snapshot. A directory contains only keys and locators, not payloads. */
private[mongodb] final class MongoTransferWorkCohorts(order: MongoTransferWorkCohorts.Order) {
  import MongoTransferWorkCohorts.*
  import MongoTransferWorkCohortsCodec.{checked, check, memberRecord, refuse, requestKey, requestRecord}
  import MongoTransferWorkCohortsRows.{Binding, bind, readBinding, readMember, readRequest}

  private def checkAt(unit: ReadUnit, at: ExportWitness.Target, kind: Kind): Unit = {
    head(unit, at, kind)
    if (order.snapshot != at.snapshot) throw TransferFailure(Refusal.TargetChanged, Some(kind))
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page =
    measuredPage(unit, at, kind, after, bounds).page

  def measuredPage(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Measured = {
    checkAt(unit, at, kind)
    val last = after.map { cursor =>
      cursor.check(kind, at.snapshot)
      cursor.position match {
        case CursorPosition.Keyset(key) => key
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
      }
    }
    val rows = kind match {
      case Kind.CohortRequest => order.requests
      case Kind.CohortMember => order.members
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    val start = last.fold(0) { key =>
      var lo = 0
      var hi = rows.size
      while (lo < hi) {
        val middle = (lo + hi) >>> 1
        if (keyOrder.lteq(rows(middle).key, key)) lo = middle + 1 else hi = middle
      }
      lo
    }

    var offset = start
    var candidates = 0
    var examined = 0L
    var fetched = 0L
    var allocation = 0L
    var framed = 0L
    var output = Vector.empty[Record]
    // Parent binding is local to this snapshot and is never retained in the directory or across calls.
    val parents = scala.collection.mutable.Map.empty[Key, Binding]
    def size(loc: Locator): Long = {
      candidates += 1
      val bytes = collection(loc.key.kind).in(unit).aggregate(sizing(loc.id), None).headOption
        .getOrElse(refuse(Refusal.TargetChanged, loc.key)).getInt32(Size).getValue.toLong
      checked(loc.key) { check(bytes <= documentLimit(loc.key.kind), Refusal.Limit, loc.key) }
      examined += bytes
      bytes
    }
    def point(loc: Locator, bytes: Long): BsonDocument = {
      fetched += bytes
      allocation += decodeCharge(loc.key.kind, bytes)
      val doc = collection(loc.key.kind).in(unit).first(pointRead(loc.id)).getOrElse(refuse(Refusal.TargetChanged, loc.key))
      check(ContentRows.size(doc) == bytes, Refusal.TargetChanged, loc.key)
      doc
    }
    def result(more: Boolean): Measured = {
      if (more && output.isEmpty) refuse(Refusal.Limit, rows(offset).key)
      val page = Page(output, Option.when(more)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(output.last)))))
      page.check(kind, after, at.snapshot, bounds)
      Measured(page, candidates, examined, fetched, allocation, framed)
    }

    while (offset < rows.size && output.size < bounds.records) {
      val loc = rows(offset)
      val rowBytes = size(loc)
      val parentLoc = Option.when(kind == Kind.CohortMember) {
        val k = Key(Kind.CohortRequest, loc.key.parts.take(2))
        order.byRequest.getOrElse(k, refuse(Refusal.MissingLink, loc.key))
      }
      val missing = parentLoc.filterNot(p => parents.contains(p.key)).map(p => p -> size(p))
      val native = rowBytes + missing.fold(0L)(_._2)
      val decode = decodeCharge(kind, rowBytes) + missing.fold(0L)((_, bytes) => decodeCharge(Kind.CohortRequest, bytes))
      if (fetched + native > NativeBytes || allocation + decode > DecodeBytes) return result(more = true)
      missing.foreach { (loc, bytes) =>
        val parent = checked(loc.key)(readBinding(point(loc, bytes)))
        check(requestKey(parent.owner, parent.request) == loc.key, Refusal.InvalidRecord, loc.key)
        parents.update(loc.key, parent)
      }
      val row = checked(loc.key) { kind match {
        case Kind.CohortRequest =>
          val request = readRequest(point(loc, rowBytes))
          val found = Users.collection.in(unit).first(pointRead(request.owner).projected(ContentRows.keyAlone)).nonEmpty
          check(found, Refusal.MissingLink, loc.key)
          requestRecord(request)
        case Kind.CohortMember =>
          val member = readMember(point(loc, rowBytes))
          val parent = parents(parentLoc.get.key)
          if (member.parent != parent.id || member.profile != parent.profile) refuse(Refusal.MissingLink, loc.key)
          memberRecord(bind(member, parent))
        case _ => refuse(Refusal.InvalidRecord, loc.key)
      } }
      check(key(row) == loc.key, Refusal.InvalidRecord, loc.key)
      val rowFrame = checked(loc.key)(encode(row).size.toLong)
      if (framed + rowFrame > bounds.bytes) return result(more = true)
      framed += rowFrame
      output :+= row
      offset += 1
    }
    result(offset < rows.size)
  }

  /** A bounded reverse sweep over the independent native census, including empty kinds and tails. The
    * control compares canonical frames/root against the frozen manifest; counts alone prove nothing. */
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    checkAt(unit, at, Kind.CohortRequest)
    val memberStart = at.snapshot.bytes
    val cursor = after.filterNot(_ == memberStart).map(raw => decodeCursor(new String(raw.toArray, UTF_8)))
    val kind = cursor.map(_.kind).getOrElse(if (after.isEmpty) Kind.CohortRequest else Kind.CohortMember)
    val observed = page(unit, at, kind, cursor, bounds)
    observed.next.map(c => utf8(encodeCursor(c))).orElse(Option.when(kind == Kind.CohortRequest)(memberStart))
  }
}

private[mongodb] object MongoTransferWorkCohorts {
  import MongoTransferWorkCohortsCodec.*
  import MongoTransferWorkCohortsRows.{namedMember, namedRequest}
  export MongoTransferWorkCohortsCodec.{Admission, prepareMember, prepareRequest}

  private val Id = "_id"
  private val Size = "nativeBytes"
  private val LocatorField = "locator"
  private val LocatorSize = "keyBytes"
  private val OwnerPrefix = "ownerPrefix"
  // Five code points are enough for a twice-escaped initial slash or percent in a member key.
  private val PrefixChars = "%252F".length
  private val Ascending = Doc(Id -> Doc.int(1))
  private val NativeBytes = Bounds.Production.bytes
  private val DecodeBytes = 24L * 1024 * 1024

  private final case class Locator(key: Key, id: String)
  final class Order private[MongoTransferWorkCohorts] (val snapshot: Digest, private[MongoTransferWorkCohorts] val requests: Vector[Locator],
    private[MongoTransferWorkCohorts] val members: Vector[Locator], val charge: Long) {
    private[MongoTransferWorkCohorts] val byRequest: Map[Key, Locator] = requests.iterator.map(row => row.key -> row).toMap
  }
  final case class Measured(page: Page, candidates: Int, examinedBson: Long, fetchedBson: Long, allocationCharge: Long, framed: Long)

  private def head(unit: ReadUnit, at: ExportWitness.Target, kind: Kind): Unit =
    if (at.head.target.backend != Backend.MongoDB || at.reservation.target != at.head.target || unit.head != at.head.generation)
      throw TransferFailure(Refusal.TargetChanged, Some(kind))

  private def collection(kind: Kind): Collection = kind match {
    case Kind.CohortRequest => Rebuilds.requests
    case Kind.CohortMember => Rebuilds.members
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }
  private def documentLimit(kind: Kind): Long = if (kind == Kind.CohortRequest) RequestBytes else MemberBytes
  private def decodeCharge(kind: Kind, bytes: Long): Long = 4096L + bytes * (if (kind == Kind.CohortRequest) 128L else 32L)

  private val idExpr = Doc.text("$_id")
  private val keyBytes = Doc("$bsonSize" -> Doc(Id -> idExpr))
  private val sizeProjection = Aggregates.project(Doc(Id -> Doc.int(0), LocatorSize -> keyBytes))
  private val locatorProjection = Aggregates.project(Doc(Id -> Doc.int(0), LocatorField -> Doc("$cond" -> Doc.array(Vector(
    Doc("$lte" -> Doc.array(Vector(keyBytes, Doc.int(LocatorBytes)))), idExpr, BsonNull.VALUE)))))
  private val prefixProjection = Aggregates.project(Doc(Id -> Doc.int(0), OwnerPrefix -> Doc("$cond" -> Doc.array(Vector(
    Doc("$eq" -> Doc.array(Vector(Doc("$type" -> idExpr), Doc.text("string")))),
    Doc("$substrCP" -> Doc.array(Vector(idExpr, Doc.int(0), Doc.int(PrefixChars)))), BsonNull.VALUE)))))
  /** Both statements seek the entire native index, not just string keys or keys from a selected owner. */
  def census(sizesOnly: Boolean): Vector[Bson] = Vector(Aggregates.sort(Ascending), Aggregates.limit(LocatorRows + 1),
    if (sizesOnly) sizeProjection else locatorProjection)
  def sizing(id: String): Vector[Bson] = Vector(Aggregates.`match`(Filters.eq(Id, id)), Aggregates.limit(1),
    Aggregates.project(Doc(Id -> Doc.int(0), Size -> Doc("$bsonSize" -> Doc.text("$$ROOT")))))
  def pointRead(id: String): Query = Query.id(id).hinted(Ascending)

  private def locator(doc: BsonDocument, kind: Kind): Locator = try {
    val id = doc.get(LocatorField) match {
      case text: BsonString => text.getValue
      case _: BsonNull => throw TransferFailure(Refusal.Limit, Some(kind))
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    val k = kind match {
      case Kind.CohortRequest => val (owner, request) = namedRequest(id); requestKey(owner, request)
      case Kind.CohortMember => val (owner, request, source) = namedMember(id); memberKey(owner, request, source)
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    Locator(k, id)
  } catch { case f: MongoFailure if f.kind == MongoFailure.Kind.StoredRow => throw TransferFailure(Refusal.InvalidRecord, Some(kind)) }

  private def prefixRange(doc: BsonDocument, kind: Kind): Option[Int] = Option(doc.get(OwnerPrefix)).collect { case text: BsonString => text.getValue }.flatMap { prefix =>
    val request = if (kind == Kind.CohortMember) prefix.replace("%2F", "/").replace("%25", "%") else prefix
    val first = if (request.startsWith("/")) Some("")
    else if (request.startsWith("%2F")) Some("/")
    else if (request.startsWith("%25")) Some("%")
    else if (request.isEmpty || request.startsWith("%")) None
    else Some(request.substring(0, Character.charCount(request.codePointAt(0))))
    first.map(value => utf8(value).headOption.fold(0)(_ & 255))
  }

  private def ordered(unit: ReadUnit, kind: Kind): (Vector[Locator], Long) = {
    val in = collection(kind).in(unit)
    val measured = in.aggregate(census(sizesOnly = true), None)
    def diagnostic(n: Int, projection: Bson): BsonDocument =
      in.aggregate(Vector(Aggregates.sort(Ascending), Aggregates.skip(n), Aggregates.limit(1), projection), None)
        .headOption.getOrElse(throw TransferFailure(Refusal.TargetChanged, Some(kind)))
    var cost = OrderCost(0, 0L)
    measured.iterator.zipWithIndex.foreach { (row, n) =>
      val bytes = row.getInt32(LocatorSize).getValue
      if (bytes > LocatorBytes) throw TransferFailure(Refusal.Limit, Some(kind), prefixRange(diagnostic(n, prefixProjection), kind))
      val next = cost.sized(bytes)
      if (!next.fits) refuse(Refusal.Limit, locator(diagnostic(n, locatorProjection), kind).key)
      cost = next
    }
    val keys = in.aggregate(census(sizesOnly = false), None).map(locator(_, kind)).sortBy(_.key)(using keyOrder)
    if (keys.size != measured.size) throw TransferFailure(Refusal.TargetChanged, Some(kind))
    keys.iterator.sliding(2).withPartial(false).foreach { pair =>
      if (pair(0).key == pair(1).key) refuse(Refusal.Duplicate, pair(1).key)
    }
    keys -> cost.bytes
  }

  /** Both product collections are checked even if a kind is empty. The order can be reused only at this head. */
  def prepareOrder(unit: ReadUnit, at: ExportWitness.Target): Order = {
    head(unit, at, Kind.CohortRequest)
    val (requests, requestBytes) = ordered(unit, Kind.CohortRequest)
    val (members, memberBytes) = ordered(unit, Kind.CohortMember)
    val order = new Order(at.snapshot, requests, members, requestBytes + memberBytes)
    members.foreach { row =>
      check(order.byRequest.contains(Key(Kind.CohortRequest, row.key.parts.take(2))), Refusal.MissingLink, row.key)
    }
    order
  }
}

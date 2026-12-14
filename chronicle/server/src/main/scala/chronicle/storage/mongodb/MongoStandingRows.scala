package chronicle.storage.mongodb

import chronicle.{IndexPolicy, StorageFailure, StorageFailureClass}
import chronicle.api.JobState
import com.mongodb.client.model.Filters
import java.util.UUID
import org.bson.{BsonDocument, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Query, Stored}
import ponygirls.retrieval.mongodb.PreferenceDocuments
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Indexed authority reads for one standing fold. Range predicates contain only index bounds: dead sources,
  * disabled users and duplicate peer edges still consume work. Exact probes charge even missing keys. */
private[mongodb] final class MongoStandingRows(unit: SearchNative.Reading, preferences: PreferenceDocuments, meter: MongoStandingRows.Meter) {
  import MongoStandingRows.*

  private def fetch(collection: String, query: Query)(each: BsonDocument => Unit): Unit = {
    unit.in(collection).foreach(query.within(meter.remaining.min(unit.statementLimit))) { row =>
      meter.bytes(ContentRows.size(row))
      each(row)
    }
    meter.remaining
    ()
  }
  private def exact(collection: String, query: Query, probes: Int): Vector[BsonDocument] = {
    meter.work(probes)
    val out = Vector.newBuilder[BsonDocument]
    fetch(collection, query.limited(probes))(out += _)
    out.result()
  }
  private def keys(collection: String, ids: Vector[String], fields: Bson): Vector[BsonDocument] = {
    val distinct = ids.distinct
    if (distinct.isEmpty) Vector.empty
    else exact(collection, Query(Filters.in("_id", distinct.asJava)).hinted(ById).projected(fields), distinct.size)
  }
  private def range(collection: String, query: Query, most: Int): Vector[BsonDocument] = {
    meter.work(1) // the seek, including an empty range or the key just beyond its upper bound
    val out = Vector.newBuilder[BsonDocument]
    fetch(collection, query.limited(most.min(meter.room + 1))) { row =>
      meter.work(1)
      out += row
    }
    out.result()
  }
  private def pages(collection: String, order: Bson, key: String, fields: Bson)(filter: Option[String] => Bson)
      (visit: Vector[BsonDocument] => Boolean): Boolean = {
    var after = Option.empty[String]
    var more = true
    while (more) {
      val query = Query(filter(after)).sorted(order).hinted(order).projected(fields)
      val rows = range(collection, query, meter.bounds.page)
      if (rows.nonEmpty && visit(rows)) return true
      more = rows.size == meter.bounds.page
      if (more) after = Some(Stored(collection, rows.last).text(key))
    }
    false
  }

  private val users = Users.collection.name
  def enabled(ids: Vector[String]): Vector[String] = keys(users, ids, ContentRows.only("enabled")).flatMap { doc =>
    val row = Stored(users, doc)
    Option.when(row.flag("enabled"))(row.id)
  }
  def visitEnabled(visit: Vector[String] => Boolean): Boolean =
    pages(users, ById, "_id", ContentRows.only("enabled"))(_.fold[Bson](new BsonDocument())(Filters.gt("_id", _))) { rows =>
      visit(rows.iterator.map(Stored(users, _)).filter(_.flag("enabled")).map(_.id).toVector)
    }

  private val members = Sharing.members.name
  // The user index has no second key. One capped equality range, not a blocking sort or a paged skip.
  def groups(reader: String): Vector[UUID] = {
    val userIndex = Sharing.members.indexes.find(_.name == "user").get.keys
    val query = Query(Filters.eq("user", reader)).hinted(userIndex).projected(ContentRows.only("user", "group"))
    range(members, query, Int.MaxValue).map { doc =>
      val (group, user) = member(doc)
      if (user != reader) ContentRows.broken(Sharing.members, "user")
      group
    }
  }
  def visitMembers(group: UUID)(visit: Vector[String] => Boolean): Boolean = {
    val prefix = Keys.under(Keys.id(group))
    pages(members, ById, "_id", ContentRows.only("user", "group"))(after => after.fold(prefix)(key => Filters.and(prefix, Filters.gt("_id", key)))) { rows =>
      visit(rows.map { row =>
        val (found, user) = member(row)
        if (group != found) ContentRows.broken(Sharing.members, "group")
        user
      })
    }
  }
  def inAnyGroup(owner: String, groups: Vector[UUID]): Boolean = groups.grouped(meter.bounds.page).exists { batch =>
    keys(members, batch.map(Sharing.memberKey(_, owner)), ContentRows.only("user", "group")).exists { doc =>
      val (group, found) = member(doc)
      if (found != owner || !batch.contains(group)) ContentRows.broken(Sharing.members, "_id")
      true
    }
  }
  private def member(doc: BsonDocument): (UUID, String) = {
    val row = Stored(members, doc)
    val group = ContentRows.uuid(Sharing.members, "group", row.text("group"))
    val user = row.text("user")
    if (row.id != Sharing.memberKey(group, user)) ContentRows.broken(Sharing.members, "_id")
    group -> user
  }

  def indexing(ids: Vector[String]): Map[String, Indexing] = {
    val address = ids.iterator.map(id => id -> (preferences.prefix + preferences.key(id))).toMap
    val fields = ContentRows.only("choice", "override", "epoch")
    val selected = keys(preferences.collection, address.valuesIterator.toVector, fields).iterator.map { doc =>
      val row = Stored(preferences.collection, doc)
      def choice(field: String): Option[Boolean] = Option(doc.get(field)) match {
        case Some(value) if value.isNull => None
        case Some(value) if value.isBoolean => Some(value.asBoolean().getValue)
        case _ => throw ponygirls.mongodb.MongoFailure.stored(preferences.collection, field)
      }
      val epoch = row.long("epoch")
      if (epoch < 0L) throw ponygirls.mongodb.MongoFailure.stored(preferences.collection, "epoch")
      val selected = choice("choice")
      row.id -> Indexing(choice("override").orElse(selected).getOrElse(preferences.defaultEnabled), epoch)
    }.toMap
    address.map { (id, key) => id -> selected.getOrElse(key, Indexing(preferences.defaultEnabled, 0L)) }
  }
  def targets(ids: Vector[String]): Map[String, String] = keys(Targets.collection.name, ids, ContentRows.only("profile")).iterator.map { doc =>
    val row = Stored(Targets.collection.name, doc)
    row.id -> row.text("profile")
  }.toMap
  def spaces(ids: Vector[String]): Map[String, String] = keys(Registry.profiles.name, ids, ContentRows.only("space", "policy")).iterator.flatMap { doc =>
    val row = Stored(Registry.profiles.name, doc)
    Option.when(policies(row.text("policy")))(row.id -> row.text("space"))
  }.toMap

  // Sources.source is the product decoder for both pin forms. producer/subagent are required by that codec.
  private val sources = Sources.collection.name
  private val pinFields = ContentRows.only("owner", "head", "key", "tombstone", "published", "producer", "subagent")
  def visitSources(owner: String)(visit: Vector[StoredSource] => Boolean): Boolean = {
    val atOwner = Filters.eq("owner", owner)
    pages(sources, Sources.Keyed.keys, "key", pinFields)(after => after.fold(atOwner)(key => Filters.and(atOwner, Filters.gt("key", key)))) { rows =>
      visit(rows.map(Sources.source).filterNot(_.tombstone))
    }
  }
  def statusSource(id: UUID): Option[(String, Int)] = keys(sources, Vector(id.toString), ContentRows.only("owner", "head", "tombstone")).headOption.flatMap { doc =>
    val row = Stored(sources, doc)
    Option.when(!row.flag("tombstone"))(row.text("owner") -> row.int("head"))
  }

  def publications(sources: Vector[StoredSource], weigh: Boolean): Vector[(StoredSource, Publication)] = {
    val named = sources.flatMap(source => source.published.map(source -> _))
    val c = GenerationDocs.collection
    // The projected flag proves self-root membership on flat rows; no membership array or cut is returned.
    val projection = Doc(Vector("source", "revision", "profile", "version", "lineage", "parent").map(_ -> Doc.int(1))*)
    val hasFlat = named.exists {
      case (_, _: PublishedGeneration.Flat) => true
      case _ => false
    }
    projection.append(HasMembership, if (hasFlat) FlatAwareMembership else MembershipObject)
    if (weigh) projection.append("pieces", Doc.int(1))
    val rows = keys(c.name, named.map(_._2.generation.toString), projection).iterator.map(doc => Stored(c.name, doc)).map(row => row.id -> row).toMap
    named.map { (source, pin) =>
      val row = rows.getOrElse(pin.generation.toString, ContentRows.broken(c, "_id"))
      val version = row.intOption("version")
      val lineage = row.textOption("lineage")
      val coords = pin match {
        case PublishedGeneration.Lineage(_, _, id, v) => v >= 0 && version.contains(v) && lineage.contains(id.toString)
        case _: PublishedGeneration.Flat => version.isEmpty && lineage.isEmpty && row.textOption("parent").isEmpty
      }
      // Standing classifies the still-named publication. Its retired payload is refused on hydration.
      if (!coords || !row.flag(HasMembership) || row.text("source") != source.id.toString || row.int("revision") != pin.revision)
        ContentRows.broken(c, "published")
      val pieces = if (weigh) row.int("pieces") else 0
      if (pieces < 0) ContentRows.broken(c, "pieces")
      source -> Publication(pin.revision, row.text("profile"), pieces.toLong)
    }
  }

  /** A batch contains only exact unique keys: one equality on revision/profile and one point interval per
    * requested source in the leading key. No source × revision cross product or scan of historical jobs. */
  def jobs(ids: Vector[UUID], revision: Int, profile: String, standing: Boolean): Map[UUID, Job] = {
    if (ids.isEmpty) return Map.empty
    val c = JobDocs.collection
    val filter = Filters.and(Filters.in("source", ids.map(_.toString).asJava), Filters.eq("revision", Doc.int(revision)), Filters.eq("profile", profile))
    val fields = ContentRows.only("source", "state", if (standing) "retryEpoch" else "indexingEpoch")
    exact(c.name, Query(filter).hinted(JobDocs.Key.keys).projected(fields), ids.size).iterator.map { doc =>
      val row = Stored(c.name, doc)
      val state = JobState.parse(row.text("state")).getOrElse(ContentRows.broken(c, "state"))
      val epoch = row.long(if (standing) "retryEpoch" else "indexingEpoch")
      if (epoch < 0L) ContentRows.broken(c, if (standing) "retryEpoch" else "indexingEpoch")
      ContentRows.uuid(c, "source", row.text("source")) -> Job(state, epoch)
    }.toMap
  }
}

private[mongodb] object MongoStandingRows {
  final case class Bounds(probesAndRows: Int, bsonBytes: Long, page: Int) {
    require(probesAndRows > 0 && probesAndRows < Int.MaxValue && bsonBytes > 0L && page > 0)
  }
  val production = Bounds(16384, 8L * 1024 * 1024, 128)
  private val ById = ContentRows.ascending
  private val HasMembership = "standingHasMembership"
  private val held = "$" + GenerationDocs.HeldField
  private def expression(operator: String, args: BsonValue*): BsonDocument = Doc(operator -> Doc.array(args))
  private def typeIs(value: BsonValue, kind: String): BsonDocument = expression("$eq", Doc("$type" -> value), Doc.text(kind))
  private val MembershipObject = typeIs(Doc.text(held), "object")

  /** The scalar equivalent of `holds == Runs.root(id)`: all three product lanes have one full, self-owned run.
    * Inspect only the first two array slots per lane; the second must be absent, not null. The guards keep bad
    * types from becoming aggregation errors instead of the standing read's stored-row fault. */
  private val FlatAwareMembership = {
    def number(field: String, kind: String, expected: BsonValue): BsonDocument = {
      val actual = Doc.text("$$run." + field)
      expression("$and", typeIs(actual, kind), expression("$eq", actual, expected))
    }
    val self = expression("$and", typeIs(Doc.text("$$run"), "object"), expression("$eq", Doc.text("$$run.g"), Doc.text("$_id")),
      number("loMajor", "int", Doc.int(Points.First._1)), number("lo", "long", Doc.long(Points.First._2)),
      number("hiMajor", "int", Doc.int(Points.Open._1)), number("hi", "long", Doc.long(Points.Open._2)))
    val lanes = Points.kinds.map { kind =>
      val lane = Doc.text(s"$held.${kind.sql}")
      def at(index: Int): BsonDocument = expression("$arrayElemAt", lane, Doc.int(index))
      val one = Doc("$let" -> Doc("vars" -> Doc("run" -> at(0)), "in" -> expression("$and", typeIs(at(1), "missing"), self)))
      expression("$cond", Doc("$isArray" -> lane), one, Doc.flag(false))
    }
    expression("$cond", MembershipObject,
      expression("$cond", typeIs(Doc.text("$version"), "null"), expression("$and", lanes*), Doc.flag(true)), Doc.flag(false))
  }
  private val policies = IndexPolicy.values.iterator.map(_.toString).toSet

  final case class Publication(revision: Int, profile: String, pieces: Long)
  final case class Job(state: JobState, epoch: Long)
  final case class Cost(work: Long, bson: Long)

  final class Meter(val bounds: Bounds, deadline: Deadline) {
    private var counted = Cost(0L, 0L)
    def cost: Cost = counted
    def room: Int = (bounds.probesAndRows - counted.work).toInt
    private def refuse(reason: String): Nothing = throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(reason),
      new IllegalStateException("MongoDB embedding standing exceeds its read envelope"))
    def work(n: Int): Unit = {
      counted = counted.copy(work = counted.work + n)
      if (counted.work > bounds.probesAndRows) refuse("standing-keys")
    }
    def bytes(n: Long): Unit = {
      counted = counted.copy(bson = counted.bson + n)
      if (counted.bson > bounds.bsonBytes) refuse("standing-bson")
      remaining
      ()
    }
    def remaining: FiniteDuration = {
      val left = deadline.timeLeft
      if (left.toMillis < 1L) throw StorageFailure(StorageFailureClass.DeadlineExceeded, Some("unit-too-long"),
        new java.util.concurrent.TimeoutException("MongoDB embedding standing read expired"))
      left
    }
  }
}

package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import com.mongodb.client.model.Filters
import org.bson.{BsonDocument, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import java.util.UUID

private[mongodb] object ManifestArchiveMongoStatements {
  // Includes the large internal restriction case. Not a limit on the number of owners a reader may share with.
  val HeadLimit = 1024
  val Batch = 32
  // A full description carries the escaped JSON envelope as a BSON string. The maximum-width
  // ingest case measures 482,039 bytes; round up to leave room for timestamps and revision digits.
  val ProjectionBytes = 471 * 1024
  final case class Head(id: UUID, owner: String, revision: Int)
  private final case class Named(head: Head, published: Option[PublishedGeneration])
  final case class Shape(metadata: Set[String], source: Set[String], time: Boolean, count: Boolean, tags: Boolean, job: Boolean)
  private val empty = Shape(Set.empty, Set.empty, false, false, false, false)
  def shape(predicates: Iterable[ArchivePredicate], sort: Option[ArchiveSort]): Shape = {
    val fields = predicates.foldLeft(empty) { (s, p) => p match {
      case ArchivePredicate.User(_) => s
      case ArchivePredicate.Tag(_) => s.copy(tags = true)
      case ArchivePredicate.Project(_) => s.copy(metadata = s.metadata + "project")
      case ArchivePredicate.Branch(_) => s.copy(metadata = s.metadata + "gitBranch")
      case ArchivePredicate.Producer(_) => s.copy(metadata = s.metadata + "producer")
      case ArchivePredicate.Model(_) => s.copy(metadata = s.metadata + "model")
      case ArchivePredicate.YoloProfile(_) => s.copy(source = s.source + "discoveryRootId")
      case ArchivePredicate.Format(_) => s.copy(source = s.source + "format")
      case ArchivePredicate.Agent(_) => s.copy(source = s.source + "subagentId")
      case ArchivePredicate.Status(_) => s.copy(job = true)
      case ArchivePredicate.After(_) | ArchivePredicate.Before(_) => s.copy(time = true)
    }}
    sort.fold(fields) {
      case ArchiveSort.Title => fields.copy(metadata = fields.metadata + "title")
      case ArchiveSort.Project => fields.copy(metadata = fields.metadata + "project")
      case ArchiveSort.Branch => fields.copy(metadata = fields.metadata + "gitBranch")
      case ArchiveSort.Producer => fields.copy(metadata = fields.metadata + "producer")
      case ArchiveSort.Model => fields.copy(metadata = fields.metadata + "model")
      case ArchiveSort.Format => fields.copy(source = fields.source + "format")
      case ArchiveSort.Tags => fields.copy(tags = true)
      case ArchiveSort.Status => fields.copy(job = true)
      case ArchiveSort.LastTimestamp => fields.copy(time = true)
      case ArchiveSort.MessageCount => fields.copy(count = true)
      case ArchiveSort.Owner => fields
    }
  }
  def mismatch(): Nothing = throw DomainError("projection", "inconsistent MongoDB Archive selection")
  private def tooLarge(): Nothing = throw DomainError("read-budget", "MongoDB Archive field statement exceeds its bounded envelope")
  private def stage(key: String, value: BsonValue): BsonDocument = Doc(key -> value)
  private def path(field: String): BsonValue = Doc.text("$" + field)
  private def call(name: String, values: BsonValue*): BsonDocument = stage(name, Doc.array(values))
  private def one = Doc.int(1)
  private def guardBytes = stage("$replaceWith", call("$cond",
    call("$lte", stage("$bsonSize", Doc.text("$$ROOT")), Doc.int(ProjectionBytes)), Doc.text("$$ROOT"), Doc("overflow" -> Doc.flag(true))))
  private def among(field: String, ids: Iterable[String]): Bson = Filters.in(field, ids.toSeq.asJava)
}

/** All keys read after the source gate are derived from readable live sources in this same snapshot.
  * The envelope becomes an object on MongoDB; only the comparison columns travel to the adapter.
  * The wire description itself is read by exact revision keys only on delivery. */
private[mongodb] final class ManifestArchiveMongoStatements(storage: MongoStorage, unit: ReadUnit, reader: String,
    left: () => FiniteDuration, observed: (Int, Long) => Unit) {
  import ManifestArchiveMongoStatements.*
  def within: Option[FiniteDuration] = Some(left())
  def check(): Unit = { left(); () }
  lazy val owners: Vector[String] = Users.readable(unit, reader, within)
  private lazy val allowed = owners.toSet
  private val policies = mutable.Map.empty[String, Indexing]
  private val targets = mutable.Map.empty[String, Option[OwnerTarget]]
  def indexing(owner: String): Indexing = policies.getOrElseUpdate(owner, storage.ownerIndexing(unit, owner, within))
  private def target(owner: String): Option[OwnerTarget] = targets.getOrElseUpdate(owner, Targets.get(unit, owner, within))
  def readable(id: UUID): Option[StoredSource] = {
    val filter = Filters.and(Filters.eq("_id", id.toString), Filters.eq("tombstone", false))
    // Authorization is part of the server-side source read, not a filter on its returned document.
    owners.iterator.grouped(Batch).flatMap(batch => Sources.collection.in(unit).first(
      Query(Filters.and(filter, among("owner", batch))).within(left())).map(Sources.source)).take(1).toList.headOption
  }
  private def heads(ids: Option[Set[String]]): Vector[Head] = {
    val out = Vector.newBuilder[Head]
    var room = HeadLimit
    for (batch <- owners.grouped(Batch); requested <- ids.fold(Iterator.single(Option.empty[Seq[String]]))(set =>
      set.iterator.grouped(Batch).map(values => Some(values)))) {
      val live = Filters.and(among("owner", batch), Filters.eq("tombstone", false))
      val filter = requested.fold(live)(values => Filters.and(live, among("_id", values)))
      val rows = Sources.collection.in(unit)
      var bytes = 0L
      rows.foreach(Query(filter).projected(ContentRows.only("owner", "head")).limited(room + 1).within(left())) { doc =>
        check()
        if (room == 0) tooLarge()
        room -= 1
        bytes += ContentRows.size(doc)
        val row = Stored(Sources.collection.name, doc)
        out += Head(ContentRows.uuid(Sources.collection, "_id", row.id), row.text("owner"), row.int("head"))
      }
      observed(1, bytes)
    }
    out.result()
  }
  private lazy val allHeads = heads(None)
  private def aggregate(collection: Collection, pipeline: List[Bson]): Vector[BsonDocument] = {
    val answer = collection.in(unit).aggregate(pipeline :+ guardBytes, within)
    check()
    if (answer.size > Batch || answer.exists(_.containsKey("overflow"))) tooLarge()
    observed(1, answer.iterator.map(ContentRows.size).sum)
    answer
  }
  private def documents(collection: Collection, ids: Seq[String], projection: BsonDocument): Vector[Stored] =
    if (ids.isEmpty) Vector.empty else aggregate(collection, List(Doc("$match" -> Doc("_id" -> Doc("$in" -> Doc.texts(ids)))),
      stage("$project", projection))).map(Stored(collection.name, _))
  private def revisions(keys: Seq[(UUID, Int)], shape: Shape): Map[(UUID, Int), Stored] = {
    val md = shape.metadata ++ (if (shape.time) Set("startedAt", "endedAt") else Set.empty) ++ (if (shape.tags) Set("tags") else Set.empty)
    val raw = (Option.when(shape.time)("last" -> one) ++ Option.when(shape.count)("messages" -> one)).toList
    if (md.isEmpty && shape.source.isEmpty && raw.isEmpty) Map.empty
    else {
      val decode = stage("$convert", Doc("input" -> path("envelope"), "to" -> Doc.text("object")))
      val needsEnvelope = md.nonEmpty || shape.source.nonEmpty
      val project = Doc((List("_id" -> one) ++ raw ++ Option.when(needsEnvelope)("decoded" -> decode))* )
      val columns = Doc((List("_id" -> one) ++ raw ++ md.toList.map(f => f -> path(s"decoded.metadata.$f")) ++
        shape.source.toList.map(f => f -> path(s"decoded.source.$f")))* )
      aggregate(Revisions.collection, List(Doc("$match" -> Doc("_id" -> Doc("$in" -> Doc.texts(keys.map((id, revision) => Revisions.key(id, revision)))))),
        stage("$project", project), stage("$project", columns))).map(row => Stored(Revisions.collection.name, row))
        .map(row => Revisions.named(row.id) -> row).toMap
    }
  }
  private def jobs(batch: Vector[Head]): Map[UUID, JobInfo] = {
    val filters = batch.flatMap(h => target(h.owner).map(t => Filters.and(Filters.eq("source", h.id.toString),
      Filters.eq("revision", h.revision), Filters.eq("profile", t.profile))))
    if (filters.isEmpty) Map.empty else {
      val rows = JobDocs.read(unit, Query(Filters.or(filters.asJava)).limited(batch.size + 1).within(left()))
      if (rows.size > batch.size) mismatch()
      rows.map { job =>
        val head = batch.find(_.id == job.source).getOrElse(mismatch())
        if (head.owner != job.owner || head.revision != job.revision) mismatch()
        job.source -> job.shown(indexing(head.owner))
      }.toMap
    }
  }
  private def named(batch: Seq[Head]): Map[UUID, Named] = if (batch.isEmpty) Map.empty else {
    if (batch.exists(h => !allowed(h.owner))) mismatch()
    val keys = batch.map(h => Doc("_id" -> Doc.text(h.id.toString), "owner" -> Doc.text(h.owner), "head" -> Doc.int(h.revision)))
    val matchLive = stage("$match", Doc("tombstone" -> Doc.flag(false), "$or" -> Doc.array(keys)))
    val project = stage("$project", Doc("owner" -> one, "head" -> one, "published" -> one))
    val found = aggregate(Sources.collection, List(matchLive, project)).map { doc =>
      val row = Stored(Sources.collection.name, doc)
      val head = Head(ContentRows.uuid(Sources.collection, "_id", row.id), row.text("owner"), row.int("head"))
      val pointer = Option(doc.get("published")) match {
        case Some(value) if value.isNull => None
        case Some(value) if value.isDocument =>
          val at = row.nested("published")
          val generation = ContentRows.uuid(Sources.collection, "generation", at.text("generation"))
          val revision = at.int("revision")
          if (at.document.containsKey("flat")) {
            if (!at.flag("flat") || at.document.containsKey("lineage") || at.document.containsKey("version")) mismatch()
            Some(PublishedGeneration.Flat(generation, revision))
          } else Some(PublishedGeneration.Lineage(generation, revision,
            ContentRows.uuid(Sources.collection, "lineage", at.text("lineage")), at.int("version")))
        case _ => mismatch()
      }
      head.id -> Named(head, pointer)
    }.toMap
    if (found.size != batch.size) mismatch()
    found
  }
  private def publication(source: Named, row: Stored): (ContentView, PassageFormat, List[String]) = {
    val pointer = source.published.getOrElse(mismatch())
    if (row.text("owner") != source.head.owner || row.text("generation") != pointer.generation.toString || row.int("revision") != pointer.revision) mismatch()
    pointer match {
      case PublishedGeneration.Lineage(_, _, lineage, version) if row.text("lineage") != lineage.toString || row.int("version") != version => mismatch()
      case _ => ()
    }
    val format = if (row.flag("current")) PassageFormat.ContextAwareProblems else PassageFormat.LegacyAnnotations
    (ContentView(pointer.revision, Some(pointer.generation)), format, row.texts("generated").toList)
  }
  private def publications(sources: Seq[Named]): Map[UUID, (ContentView, PassageFormat, List[String])] = {
    val consenting = sources.filter(s => s.published.nonEmpty && indexing(s.head.owner).allowed)
    val scope = documents(Published.collection, consenting.map(_.head.id.toString), Doc("owner" -> one, "generation" -> one,
      "revision" -> one, "lineage" -> one, "version" -> one, "current" -> one, "generated" -> one)).map(r => r.id -> r).toMap
    consenting.map(s => s.head.id -> publication(s, scope.getOrElse(s.head.id.toString, mismatch()))).toMap
  }
  /** These lightweight rows carry only comparator operands; they must never become the returned rows. */
  def comparisons(shape: Shape, ids: Option[Set[String]]): Iterator[ArchiveRow] = {
    val selected = ids.fold(allHeads)(_ => heads(ids))
    selected.grouped(Batch).flatMap { batch =>
      val keys = batch.map(h => h.id -> h.revision)
      val projected = revisions(keys, shape)
      val job = if (shape.job) jobs(batch) else Map.empty[UUID, JobInfo]
      val scope = if (shape.tags) publications(named(batch.filter(h => indexing(h.owner).allowed)).valuesIterator.toVector) else Map.empty[UUID, (ContentView, PassageFormat, List[String])]
      val wanted = shape.metadata ++ shape.source ++ Option.when(shape.count)("messages") ++
        Option.when(shape.tags)("tags") ++ (if (shape.time) Set("last", "startedAt", "endedAt") else Set.empty)
      batch.iterator.map { h =>
        check()
        val values = projected.get(h.id -> h.revision)
        if (wanted.nonEmpty && !values.exists(doc => wanted.forall(doc.document.containsKey))) mismatch()
        def text(field: String): Option[String] = values.filter(_.document.containsKey(field)).flatMap(_.textOption(field))
        def required(field: String): String = if (wanted(field)) text(field).getOrElse(mismatch()) else ""
        val metadata = Metadata(required("title"), text("project"), None, None, text("gitBranch"), None,
          required("producer"), text("model"), text("startedAt"), text("endedAt"), Nil)
        val format = if (shape.source("format")) text("format").flatMap(SourceFormat.parse).getOrElse(mismatch()) else SourceFormat.Pi
        val identity = SourceIdentity("", required("discoveryRootId"), format, "", text("subagentId"))
        val info = SessionInfo(ContentView(h.revision, None), h.id, h.owner, h.revision, None, metadata, identity, Completion.Quiescent, false)
        val tags = if (!shape.tags) Nil else ArchiveRows.tags(values.get.texts("tags").toList ++ scope.get(h.id).toList.flatMap(_._3))
        ArchiveRow(info, None, None, latest(text("last"), metadata), if (shape.count) values.get.int("messages") else 0, tags, job.get(h.id), None)
      }
    }
  }
  private def latest(last: Option[String], metadata: Metadata): Option[String] =
    last.map { value =>
      val parsed = ArchiveProjection.parsedTime(Some(value)).getOrElse(mismatch())
      if (parsed.toString != value) mismatch()
      value
    }.orElse(ArchiveProjection.parsedTime(metadata.endedAt).orElse(ArchiveProjection.parsedTime(metadata.startedAt)).map(_.toString))
  def deliver(rows: List[ArchiveRow]): List[ArchiveRow] = rows.grouped(Batch).flatMap { group =>
    val batch = group.map(row => Head(row.head.id, row.head.ownerId, row.head.revision))
    val scope = publications(named(batch).valuesIterator.toVector)
    val status = jobs(batch.toVector)
    val descriptions = documents(Revisions.collection, batch.map(h => Revisions.key(h.id, h.revision)),
      Doc("envelope" -> one, "last" -> one, "messages" -> one)).map(row => row.id -> row).toMap
    batch.map { h =>
      val found = descriptions.getOrElse(Revisions.key(h.id, h.revision), mismatch())
      val described = Revisions.described(found.document)
      val published = scope.get(h.id)
      if (published.exists(_._2 != PassageFormat.ContextAwareProblems)) mismatch()
      val r = described.request
      val info = SessionInfo(ContentView(h.revision, None), h.id, h.owner, h.revision, published.map(_._1.revision), r.metadata, r.source, r.completion, r.redacted)
      ArchiveRow(info, published.map(_._1), None, latest(described.last, r.metadata), found.int("messages"),
        ArchiveRows.shown(ArchiveRows.tags(r.metadata.tags ++ published.toList.flatMap(_._3))), status.get(h.id), published.map(_._2))
    }
  }.toList
  def headSlots(id: UUID, revision: Int): Int = {
    val optional = List("project", "workdir", "gitRemote", "gitBranch", "gitCommit", "model")
    val counted = optional.map(field => call("$cond", call("$ne", path(s"decoded.metadata.$field"), org.bson.BsonNull.VALUE), one, Doc.int(0)))
    val decode = stage("$convert", Doc("input" -> path("envelope"), "to" -> Doc.text("object")))
    val key = Revisions.key(id, revision)
    val slots = call("$add", (List(Doc.int(4), stage("$size", path("decoded.metadata.tags"))) ++ counted)*)
    val projection = aggregate(Revisions.collection, List(stage("$match", Doc("_id" -> Doc.text(key))),
      stage("$project", Doc("decoded" -> decode)), stage("$project", Doc("slots" -> slots))))
    projection.headOption.map(doc => Stored(Revisions.collection.name, doc).int("slots")).getOrElse(mismatch())
  }
  def anchor(id: UUID, revision: Int, sort: ArchiveSort): Option[Option[String]] = readable(id).flatMap { s =>
    if (sort == ArchiveSort.Owner) documents(Revisions.collection, Seq(Revisions.key(id, revision)), Doc("_id" -> one))
      .headOption.map(_ => Some(TextFold.fold(s.owner)))
    else revisions(Seq(id -> revision), ManifestArchiveMongoStatements.shape(Nil, Some(sort))).get(id -> revision).map { row =>
      val text = sort match {
        case ArchiveSort.Title => Some(row.text("title"))
        case ArchiveSort.Project => row.textOption("project")
        case ArchiveSort.Branch => row.textOption("gitBranch")
        case ArchiveSort.Model => row.textOption("model")
        case ArchiveSort.Producer => Some(row.text("producer"))
        case _ => mismatch()
      }
      text.map(TextFold.fold)
    }
  }
}

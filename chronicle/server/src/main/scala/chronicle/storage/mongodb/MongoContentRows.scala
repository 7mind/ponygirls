package chronicle.storage.mongodb

import chronicle.{DomainError, EpochWriter, ReadBudget}
import chronicle.api.{IngestReceipt, IngestRequest, Metadata, SourceIdentity}
import com.mongodb.client.model.Filters
import io.circe.Json
import java.util.UUID
import org.bson.{BsonArray, BsonBinary, BsonBoolean, BsonDocument, BsonDouble, BsonInt32, BsonInt64, BsonNull, BsonString, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, MongoFailure, Query, ReadUnit, Stored, WriteUnit}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** What the documents of content share: how a key's components are read back, how a statement is given a time bound,
  * and what a document measures. A key is written by [[Keys]]; a stored key or value that is not what this storage
  * writes is the store's `stored-row`, never a default. */
private[mongodb] object ContentRows {
  def broken(collection: Collection, field: String): Nothing = throw MongoFailure.stored(collection.name, field)
  /** A UUID in its canonical form, as every id of content is written. */
  def uuid(collection: Collection, field: String, text: String): UUID =
    try { val id = UUID.fromString(text); if (id.toString == text) id else broken(collection, field) } catch { case _: IllegalArgumentException => broken(collection, field) }
  /** The components of the key `id`, which has `count` of them. */
  def parts(collection: Collection, id: String, count: Int): Array[String] = {
    val found = id.split(Keys.Separator, -1)
    if (found.length == count) found else broken(collection, "_id")
  }
  private def digits(collection: Collection, part: String, width: Int): String = if (part.length == width && part.forall(digit => digit >= '0' && digit <= '9')) part else broken(collection, "_id")
  /** A component that `Keys.number` wrote of an `Int`. */
  def int(collection: Collection, part: String): Int = digits(collection, part, IntDigits).toLongOption.filter(_ <= Int.MaxValue).fold(broken(collection, "_id"))(_.toInt)
  /** A component that `Keys.number` wrote of a `Long`. */
  def long(collection: Collection, part: String): Long = digits(collection, part, LongDigits).toLongOption.getOrElse(broken(collection, "_id"))
  private val IntDigits = Keys.number(0).toString.length
  private val LongDigits = Keys.number(0L).toString.length
  /** `query` with the time bound of a statement of a read that has one. */
  def bounded(query: Query, within: Option[FiniteDuration]): Query = within.fold(query)(query.within)
  /** The documents whose keys are from `from` to below `until`, as the server orders keys. */
  def between(from: String, until: String): Bson = Filters.and(Filters.gte("_id", from), Filters.lt("_id", until))
  /** The order of the keys. */
  val ascending: Bson = Doc("_id" -> Doc.int(1))
  /** A document's key and nothing else of it. */
  val keyAlone: Bson = Doc("_id" -> Doc.int(1))
  /** The fields `names` of a document, with its key. */
  def only(names: String*): Bson = Doc(names.map(_ -> Doc.int(1))*)

  private def utf8(text: String): Long = {
    var (bytes, index) = (0L, 0)
    while (index < text.length) {
      val unit = text.charAt(index)
      if (unit < 0x80) bytes += 1 else if (unit < 0x800) bytes += 2 else if (Character.isHighSurrogate(unit) && index + 1 < text.length && Character.isLowSurrogate(text.charAt(index + 1))) { bytes += 4; index += 1 } else bytes += 3
      index += 1
    }
    bytes
  }
  private def elements(named: Iterator[(String, BsonValue)]): Long = 4L + named.map((name, value) => 1L + utf8(name) + 1L + bytes(value)).sum + 1L
  private def bytes(value: BsonValue): Long = value match {
    case text: BsonString => 4L + utf8(text.getValue) + 1L
    case _: BsonInt32 => 4L
    case _: BsonInt64 | _: BsonDouble => 8L
    case _: BsonBoolean => 1L
    case _: BsonNull => 0L
    case binary: BsonBinary => 4L + 1L + binary.getData.length
    case document: BsonDocument => size(document)
    case array: BsonArray => elements(array.getValues.asScala.iterator.zipWithIndex.map((item, index) => index.toString -> item))
    case other => throw new IllegalArgumentException(s"a document of content holds no ${other.getBsonType}")
  }
  /** The bytes of `document` as the server stores it and as its bound of a document counts them
    * (`MongoStore.DocumentBytes`): its BSON form, for the types that [[Doc]] writes. */
  def size(document: BsonDocument): Long = elements(document.entrySet.asScala.iterator.map(entry => entry.getKey -> entry.getValue))
}

/** The generation and its own revision that a source points to. A lineage pointer additionally locates the
  * generation in its lineage; an older flat publication has no such coordinates. */
private[mongodb] enum PublishedGeneration {
  case Lineage(id: UUID, contentRevision: Int, lineageId: UUID, lineageVersion: Int)
  case Flat(id: UUID, contentRevision: Int)

  def generation: UUID = this match {
    case Lineage(id, _, _, _) => id
    case Flat(id, _) => id
  }
  def revision: Int = this match {
    case Lineage(_, revision, _, _) => revision
    case Flat(_, revision) => revision
  }
  /** Compatibility accessors for callers that require a position within a lineage. */
  private def lineaged: Lineage = this match {
    case point: Lineage => point
    case _: Flat => throw DomainError("internal", "flat publication has no lineage coordinates")
  }
  def lineage: UUID = lineaged.lineageId
  def version: Int = lineaged.lineageVersion
}
private[mongodb] object PublishedGeneration {
  def apply(generation: UUID, revision: Int, lineage: UUID, version: Int): PublishedGeneration = Lineage(generation, revision, lineage, version)
}

/** A source as the store keeps it: its owner, the digest of its source key, its head revision, whether it was removed,
  * the producer's session id and the subagent id of its identity, and its published generation (none before a
  * publication's switch). Written with its first revision; afterwards a head switch sets `head` and a publication's
  * switch sets `published`. A purge keeps the source's tombstone and hashed key to refuse a later ingest of it, but
  * clears its publication and producer details; the purge's maintenance removes its dependent documents. */
private[mongodb] final case class StoredSource(id: UUID, owner: String, key: String, head: Int, tombstone: Boolean, producer: String, subagent: Option[String],
  published: Option[PublishedGeneration])

/** The sources of the store, a document each under the source's id (`ch_sources`):
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `owner` | text | the owner's id |
  * | `key` | text | the SHA-256 of the canonical source identity |
  * | `head` | int | the head revision |
  * | `tombstone` | flag | whether the source was removed |
  * | `producer`, `subagent` | text; text or null | the identity's producer session id and subagent id |
  * | `published` | document or null | `generation` text and `revision` int, with either `lineage` text and `version` int, or `flat: true` ([[PublishedGeneration]]) |
  *
  * The index `keyed` (owner, key; unique) answers the source of a request, and its prefix an owner's sources; the
  * index `produced` (owner, producer) the sources that carry a producer's session id. A unit never meets the unique
  * index: it reads the source of a key before it writes one. A document is about 1 KiB. */
private[mongodb] object Sources {
  val Keyed: Index = Index("keyed", Doc("owner" -> Doc.int(1), "key" -> Doc.int(1)), unique = true)
  val Produced: Index = Index("produced", Doc("owner" -> Doc.int(1), "producer" -> Doc.int(1)), unique = false)
  val collection: Collection = Collection("ch_sources", Vector(Keyed, Produced))
  private val Published = "published"
  private val Flat = "flat"
  private def published(value: PublishedGeneration): BsonValue = value match {
    case PublishedGeneration.Lineage(id, revision, lineage, version) =>
      Doc("generation" -> Doc.text(id.toString), "lineage" -> Doc.text(lineage.toString), "revision" -> Doc.int(revision), "version" -> Doc.int(version))
    case PublishedGeneration.Flat(id, revision) =>
      Doc("generation" -> Doc.text(id.toString), "revision" -> Doc.int(revision), Flat -> Doc.flag(true))
  }
  def document(source: StoredSource): BsonDocument = Doc("_id" -> Doc.text(source.id.toString), "owner" -> Doc.text(source.owner), "key" -> Doc.text(source.key),
    "head" -> Doc.int(source.head), "tombstone" -> Doc.flag(source.tombstone), "producer" -> Doc.text(source.producer), "subagent" -> Doc.optional(source.subagent)(Doc.text),
    Published -> Doc.optional(source.published)(published))
  /** The source that a whole document of the collection holds. */
  def source(document: BsonDocument): StoredSource = {
    val stored = Stored(collection.name, document)
    def id(of: Stored, field: String): UUID = ContentRows.uuid(collection, field, of.text(field))
    val named = document.get(Published) match {
      case null => ContentRows.broken(collection, Published)
      case value if value.isNull => None
      case value if value.isDocument =>
        val row = value.asDocument()
        val of = stored.nested(Published)
        val generation = id(of, "generation")
        val revision = of.int("revision")
        if (row.containsKey(Flat)) {
          if (!of.flag(Flat) || row.containsKey("lineage") || row.containsKey("version")) ContentRows.broken(collection, Published)
          Some(PublishedGeneration.Flat(generation, revision))
        } else Some(PublishedGeneration(generation, revision, id(of, "lineage"), of.int("version")))
      case _ => ContentRows.broken(collection, Published)
    }
    StoredSource(id(stored, "_id"), stored.text("owner"), stored.text("key"), stored.int("head"), stored.flag("tombstone"), stored.text("producer"), stored.textOption("subagent"), named)
  }
  /** The source `id` in the unit's state; `within` is the statement's own time bound. */
  def get(unit: ReadUnit, id: UUID, within: Option[FiniteDuration]): Option[StoredSource] = collection.in(unit).first(ContentRows.bounded(Query.id(id.toString), within)).map(source)
  def get(unit: ReadUnit, id: UUID): Option[StoredSource] = get(unit, id, None)
  /** Each of the sources `ids` that the store has, in the unit's state: one statement, by their keys. `within` is the
    * statement's own time bound. */
  def all(unit: ReadUnit, ids: Iterable[UUID], within: Option[FiniteDuration]): Map[UUID, StoredSource] = if (ids.isEmpty) Map.empty else
    collection.in(unit).all(ContentRows.bounded(Query(Filters.in("_id", ids.map(_.toString).toSeq.distinct.asJava)), within)).map(source).map(found => found.id -> found).toMap
  def all(unit: ReadUnit, ids: Iterable[UUID]): Map[UUID, StoredSource] = all(unit, ids, None)
  /** The source that `owner`'s source key `key` names, by the index `keyed`. */
  def keyed(unit: ReadUnit, owner: String, key: String): Option[StoredSource] =
    collection.in(unit).first(Query(Filters.and(Filters.eq("owner", owner), Filters.eq("key", key))).hinted(Keyed.keys)).map(source)
  /** The sources of `owner` that were not removed, in the unit's state and in no order: one statement, by the owner's
    * keys of the index `keyed`, which answers each source's whole document, about a KiB. `within` is the statement's
    * own time bound. */
  def owned(unit: ReadUnit, owner: String, within: Option[FiniteDuration]): Vector[StoredSource] =
    collection.in(unit).all(ContentRows.bounded(Query(Filters.and(Filters.eq("owner", owner), Filters.eq("tombstone", Doc.flag(false)))).hinted(Keyed.keys), within)).map(source)
  /** A non-tombstoned source visible to the reader under [[Users.canRead]], in the same snapshot. */
  def readable(unit: ReadUnit, reader: String, id: UUID, within: Option[FiniteDuration]): Option[StoredSource] =
    get(unit, id, within).filter(source => !source.tombstone && Users.canRead(unit, reader, source.owner, within))
  def readable(unit: ReadUnit, reader: String, id: UUID): Option[StoredSource] = readable(unit, reader, id, None)
  /** A source with its first revision. The unit has read that the owner's source key names none. */
  def insert(unit: WriteUnit, source: StoredSource): Unit = collection.in(unit).insert(document(source))
  private def set(unit: WriteUnit, id: UUID, field: String, value: BsonValue): Unit =
    if (!collection.in(unit).update(Filters.eq("_id", id.toString), Doc("$set" -> Doc(field -> value)))) throw DomainError("internal", "a source that a unit writes to is not in the unit's state")
  /** The head switch of a source that the unit has read: `head` is its head revision from the unit on. */
  def advance(unit: WriteUnit, id: UUID, head: Int): Unit = set(unit, id, "head", Doc.int(head))
  /** The published generation of a source that the unit has read, as the switch of a publication names it. */
  def publish(unit: WriteUnit, id: UUID, published: Option[PublishedGeneration]): Unit = set(unit, id, Published, Doc.optional(published)(this.published))
}

/** The content of revisions of one source that each extend the one before: named by its source and the revision that
  * began it, and by no id of its own. A revision holds the messages of its epoch at the positions below its count, and
  * of each raw file the bytes below that file's size. */
private[mongodb] final case class ContentEpoch(source: UUID, base: Int) {
  /** The key of a document of the epoch's content, which begins with the epoch's two components. */
  def key(more: Keys.Part*): String = Keys.of(Keys.id(source), Keys.number(base), more*)
  /** Every document of a collection that is of the epoch's content. */
  def all: Bson = Keys.under(Keys.id(source), Keys.number(base))
}

/** What a read of a revision's content needs of the revision, and no more: the revision that began its epoch and its
  * count of messages. A read that pages or locates a revision's messages asks for it without the revision's envelope. */
private[mongodb] final case class RevisionExtent(source: UUID, revision: Int, base: Int, messages: Int) {
  def epoch: ContentEpoch = ContentEpoch(source, base)
  /** Whether this revision continues `earlier` by appends alone: both are of one epoch, and this one holds at least
    * the other's messages, which are then its first. */
  def continues(earlier: RevisionExtent): Boolean = source == earlier.source && base == earlier.base && messages >= earlier.messages
}

/** A raw file of a revision: its path, the digest the request gave for it and its UTF-8 bytes. */
private[mongodb] final case class StoredFile(path: String, sha256: String, bytes: Long)

/** A revision as the store keeps it. Its document is written once, by the unit that makes it the head, and no unit
  * changes or removes it: a revision is immutable.
  *
  * @param binding the id of the revision's binding to a claim (`RevisionBinding`)
  * @param base the revision that began its epoch: its own number, or its predecessor's `base` when it extends that one
  * @param messages its count of messages
  * @param files its raw files in the request's order
  * @param chain its message chain (`MessageChain`)
  * @param extendable whether a later revision may extend it: one raw file that is empty or ends with a line break
  * @param last the latest time of its messages as `Instant.toString` writes it, None where no message has a time
  * @param described what the members `metadata`, `source`, `completion` and `redacted` of its description cost a
  *                  read ([[Revisions.described]])
  * @param envelope the request as it is stored, without messages and files, as JSON text (`EpochWriter.envelope`)
  * @param epochIdentity the portable identity of an origin from another store, on its base revision only */
private[mongodb] final case class StoredRevision(source: UUID, revision: Int, binding: UUID, base: Int, messages: Int, files: List[StoredFile], chain: Vector[Byte],
  extendable: Boolean, last: Option[String], described: Long, envelope: String, epochIdentity: Option[UUID] = None) {
  def extent: RevisionExtent = RevisionExtent(source, revision, base, messages)
  /** The envelope as a request without messages and files. */
  def request: IngestRequest = Revisions.request(envelope)
}

/** What a projection of a revision's document to its envelope and its latest time holds: the revision's description
  * as a request without messages and files, and the latest time of its messages. */
private[mongodb] final case class DescribedRevision(source: UUID, revision: Int, request: IngestRequest, last: Option[String])

/** The revisions of the store, a document each under `<source>/<revision>` (`ch_revisions`):
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `binding` | text | the binding's id |
  * | `base`, `messages` | int | the revision that began its epoch; its count of messages |
  * | `epochIdentity` | optional text | the original identity of an imported epoch, on the extending base only |
  * | `files` | array of {`path` text, `sha256` text, `bytes` long} | its raw files |
  * | `chain` | bytes (32) | its message chain |
  * | `extendable` | flag | whether a later revision may extend it |
  * | `last` | text or null | the latest time of its messages |
  * | `described` | long | what the four members of its description cost a read |
  * | `envelope` | text | the request without messages and files, as JSON |
  *
  * No index beside the key's. One document holds a revision, so a request whose revision would measure more than
  * `MongoStore.DocumentBytes` is refused before anything of it is written. */
private[mongodb] object Revisions {
  val collection: Collection = Collection("ch_revisions", Vector.empty)
  private val Envelope = "envelope"
  private val Last = "last"
  private val EpochIdentity = "epochIdentity"
  def key(source: UUID, revision: Int): String = Keys.of(Keys.id(source), Keys.number(revision))
  /** The source and the revision that the key of a document names. */
  def named(id: String): (UUID, Int) = {
    val parts = ContentRows.parts(collection, id, 2)
    ContentRows.uuid(collection, "_id", parts(0)) -> ContentRows.int(collection, parts(1))
  }
  /** The envelope of the request `snapshot`, as it is stored. */
  def envelope(snapshot: IngestRequest): String = EpochWriter.envelope(snapshot)
  /** A stored envelope as a request without messages and files. */
  def request(envelope: String): IngestRequest = (for {
    json <- io.circe.parser.parse(envelope).toOption
    request <- IngestRequest.codecJson.decode(chronicle.Wire.ctx, json.deepMerge(Json.obj("messages" -> Json.arr(), "files" -> Json.arr()))).toOption
  } yield request).getOrElse(ContentRows.broken(collection, Envelope))
  private def checkEpochIdentity(number: Int, base: Int, extendable: Boolean): Unit =
    if (number <= 0 || base != number || !extendable) ContentRows.broken(collection, EpochIdentity)
  private def epochIdentity(document: BsonDocument, stored: Stored, number: Int, base: Int, extendable: Boolean): Option[UUID] =
    Option.when(document.containsKey(EpochIdentity)) {
      checkEpochIdentity(number, base, extendable)
      ContentRows.uuid(collection, EpochIdentity, stored.text(EpochIdentity))
    }
  def document(revision: StoredRevision): BsonDocument = {
    val row = Doc("_id" -> Doc.text(key(revision.source, revision.revision)), "binding" -> Doc.text(revision.binding.toString),
      "base" -> Doc.int(revision.base), "messages" -> Doc.int(revision.messages),
      "files" -> Doc.array(revision.files.map(file => Doc("path" -> Doc.text(file.path), "sha256" -> Doc.text(file.sha256), "bytes" -> Doc.long(file.bytes)))),
      "chain" -> Doc.bytes(revision.chain.toArray), "extendable" -> Doc.flag(revision.extendable), Last -> Doc.optional(revision.last)(Doc.text),
      "described" -> Doc.long(revision.described), Envelope -> Doc.text(revision.envelope))
    revision.epochIdentity.foreach { id =>
      checkEpochIdentity(revision.revision, revision.base, revision.extendable)
      row.put(EpochIdentity, Doc.text(id.toString))
    }
    row
  }
  /** The latest time of a revision's messages as its document holds it: the text that `Instant.toString` writes of
    * an instant, which is kept as it is, with every digit; None where no message has a time. Any other text is no
    * document of this storage. */
  private def last(stored: Stored): Option[String] = stored.textOption(Last).map { text =>
    if (!scala.util.Try(java.time.Instant.parse(text)).toOption.exists(_.toString == text)) ContentRows.broken(collection, Last)
    text
  }
  def files(stored: Stored): List[StoredFile] = stored.array("files").toList.map {
    case file: BsonDocument => val of = Stored(collection.name, file); StoredFile(of.text("path"), of.text("sha256"), of.long("bytes"))
    case _ => ContentRows.broken(collection, "files")
  }
  /** The revision that a whole document of the collection holds. */
  def revision(document: BsonDocument): StoredRevision = {
    val stored = Stored(collection.name, document)
    val (source, number) = named(stored.id)
    val base = stored.int("base")
    val extendable = stored.flag("extendable")
    StoredRevision(source, number, ContentRows.uuid(collection, "binding", stored.text("binding")), base, stored.int("messages"), files(stored), stored.bytes("chain").toVector,
      extendable, last(stored), stored.long("described"), stored.text(Envelope), epochIdentity(document, stored, number, base, extendable))
  }
  /** The fields of an extent, and the extent that a document of at least those fields holds. */
  val extentFields: Bson = ContentRows.only("base", "messages")
  def extent(document: BsonDocument): RevisionExtent = {
    val stored = Stored(collection.name, document)
    val (source, number) = named(stored.id)
    RevisionExtent(source, number, stored.int("base"), stored.int("messages"))
  }
  /** Every field of a revision's document but its envelope, its binding and what its description costs, and what a
    * document of at least those fields holds: what an ingest reads of a head that its request may extend. */
  val layoutFields: Bson = ContentRows.only("base", "messages", "files", "chain", "extendable", Last, EpochIdentity)
  def layout(document: BsonDocument): HeadLayout = {
    val stored = Stored(collection.name, document)
    val extent = this.extent(document)
    val extendable = stored.flag("extendable")
    epochIdentity(document, stored, extent.revision, extent.base, extendable)
    HeadLayout(extent, files(stored), stored.bytes("chain").toVector, extendable, last(stored))
  }
  /** The fields of a description, and the description that a document of at least those fields holds: the members
    * `metadata`, `source`, `completion` and `redacted` of its request are the revision's, as the wire wrote them. */
  val describedFields: Bson = ContentRows.only(Envelope, Last)
  def described(document: BsonDocument): DescribedRevision = {
    val stored = Stored(collection.name, document)
    val (source, number) = named(stored.id)
    DescribedRevision(source, number, request(stored.text(Envelope)), last(stored))
  }
  /** What the four members of a description that are the revision's own cost together, as an object of the four
    * (`ReadBudget.bytes`): stored with the revision, so that a read charges a description before it fetches the
    * envelope. */
  def described(request: IngestRequest): Long = ReadBudget.bytes(Json.obj("metadata" -> chronicle.Wire.encode(Metadata.codecJson, request.metadata),
    "source" -> chronicle.Wire.encode(SourceIdentity.codecJson, request.source), "completion" -> Json.fromString(request.completion.toString),
    "redacted" -> Json.fromBoolean(request.redacted)))
  /** What the description row of the port costs (`SessionReads.readSession`): the four stored members and the three
    * of the source, `owner`, `revision` (the head) and `indexed`. An object's cost is two braces, its members and a
    * separator of two bytes between each two of them; the two objects' second pair of braces is the one separator
    * that joining their members adds, so the cost of the row is the sum of the two. */
  def description(described: Long, owner: String, head: Int, indexed: Option[Int]): Long =
    described + ReadBudget.bytes(Json.obj("owner" -> Json.fromString(owner), "revision" -> Json.fromInt(head), "indexed" -> indexed.fold(Json.Null)(Json.fromInt)))
  /** A revision, with the unit that makes it its source's head. */
  def insert(unit: WriteUnit, revision: StoredRevision): Unit = collection.in(unit).insert(document(revision))
}

/** A receipt as the store keeps it: the digest of the canonical request it was given for, and the receipt. */
private[mongodb] final case class StoredReceipt(digest: String, receipt: IngestReceipt)

/** The receipts of the requests that became revisions, a document each under `<source>/<request id>`
  * (`ch_receipts`): `digest` text, `revision` int, `job` text. A source key names one source, so a request id is
  * bound once for an owner's source key. About 250 bytes; no index beside the key's. */
private[mongodb] object Receipts {
  val collection: Collection = Collection("ch_receipts", Vector.empty)
  def key(source: UUID, request: UUID): String = Keys.of(Keys.id(source), Keys.id(request))
  def document(stored: StoredReceipt): BsonDocument = Doc("_id" -> Doc.text(key(stored.receipt.sessionId, stored.receipt.requestId)), "digest" -> Doc.text(stored.digest),
    "revision" -> Doc.int(stored.receipt.revision), "job" -> Doc.text(stored.receipt.jobId.toString))
  def address(id: String): (UUID, UUID) = {
    val parts = ContentRows.parts(collection, id, 2)
    ContentRows.uuid(collection, "_id", parts(0)) -> ContentRows.uuid(collection, "_id", parts(1))
  }
  def receipt(document: BsonDocument): StoredReceipt = {
    val stored = Stored(collection.name, document)
    val (source, request) = address(stored.id)
    val revision = stored.int("revision")
    if (revision <= 0) ContentRows.broken(collection, "revision")
    StoredReceipt(stored.text("digest"), IngestReceipt(request, source, revision, ContentRows.uuid(collection, "job", stored.text("job"))))
  }
  /** The receipt that `source` holds under the request id `request`, in the unit's state. */
  def get(unit: ReadUnit, source: UUID, request: UUID): Option[StoredReceipt] = collection.in(unit).get(key(source, request)).map { document =>
    val found = receipt(document)
    if (found.receipt.sessionId != source || found.receipt.requestId != request) ContentRows.broken(collection, "_id")
    found
  }
  /** A receipt, with the unit that stores its revision. The unit has read that the request id is not bound. */
  def insert(unit: WriteUnit, stored: StoredReceipt): Unit = collection.in(unit).insert(document(stored))
}

/** A message's head: the message without its text, with the numbers that a read charges and cuts by.
  *
  * The id and the role are fields of their own beside `rest`, which holds them too, so that a read that answers the
  * two and nothing else of a message (the context of a message) fetches the two and nothing else. Both are bounded
  * by the rules of a request, which an ingest judges its request by before anything of it is cut
  * (`ContentPorts.ingest`: `SnapshotValidation.validate`, `UploadValidation.message`): an id is 1 to 256 UTF-16 code
  * units and a role 1 to 64, so 768 and 192 bytes of UTF-8 at the most. The rules bound no other field of a message:
  * a `rest` may measure megabytes (a timestamp or a parent id of any length), up to what one document holds.
  *
  * @param position where the message stands in its epoch, and so in every revision that holds it
  * @param id the message's id
  * @param role the message's role
  * @param rest the stored message as JSON with an empty text
  * @param cost what the row `{"value"}` of the stored message costs a read (`ReadBudget.bytes`)
  * @param size the UTF-8 bytes of its text
  * @param step the bytes of text that each of its pieces holds, but the last: how this message is cut
  * @param idCost what its id costs a read as a JSON string; `roleCost` what its role does */
private[mongodb] final case class StoredHead(position: Int, id: String, role: String, rest: String, cost: Long, size: Long, step: Int, idCost: Int, roleCost: Int)

/** The heads of the messages, a document each under `<source>/<base>/<position>` (`ch_messages`): `epoch` text (the
  * key's first two components, for the index), `id`, `role` and `rest` text, `cost` and `size` long, `step`, `idCost`
  * and `roleCost` int. The messages of a range of positions are the documents of a range of keys, in the positions'
  * order. The index `named` (epoch, id) answers a message by its id. One document holds a head: a message whose fields
  * beside its text would measure more than `MongoStore.DocumentBytes` is refused. */
private[mongodb] object Heads {
  val Named: Index = Index("named", Doc("epoch" -> Doc.int(1), "id" -> Doc.int(1)), unique = false)
  /** The index `sizes` (`_id`, `bytes`) answers the key and the size of a head by itself, so that a clean-up counts the
    * bytes of the heads it deletes without reading them. */
  val Sizes: Index = Index("sizes", Doc("_id" -> Doc.int(1), "bytes" -> Doc.int(1)), unique = false)
  val collection: Collection = Collection("ch_messages", Vector(Named, Sizes))
  def key(epoch: ContentEpoch, position: Int): String = epoch.key(Keys.number(position))
  /** The heads of the epoch at the positions from `from` to below `until`. */
  def between(epoch: ContentEpoch, from: Int, until: Int): Bson = ContentRows.between(key(epoch, from), key(epoch, until))
  /** The heads of the epoch at the positions from `from` on. */
  def from(epoch: ContentEpoch, from: Int): Bson = Filters.and(epoch.all, Filters.gte("_id", key(epoch, from)))
  /** The value of the field `epoch`: what the index `named` holds of the head's epoch. */
  def epochField(epoch: ContentEpoch): String = epoch.key()
  def document(epoch: ContentEpoch, head: StoredHead): BsonDocument = measured(Doc("_id" -> Doc.text(key(epoch, head.position)), "epoch" -> Doc.text(epochField(epoch)), "id" -> Doc.text(head.id),
    "role" -> Doc.text(head.role), "rest" -> Doc.text(head.rest), "cost" -> Doc.long(head.cost), "size" -> Doc.long(head.size), "step" -> Doc.int(head.step), "idCost" -> Doc.int(head.idCost),
    "roleCost" -> Doc.int(head.roleCost), Bytes -> Doc.long(0)))
  /** The field `bytes`: the document's own size in BSON, written with the head. A document that a writer adds a field to
    * is measured again. */
  val Bytes = "bytes"
  def measured(row: BsonDocument): BsonDocument = { row.put(Bytes, Doc.long(ContentRows.size(row))); row }
  /** The position that the key of a head names. */
  def position(id: String): Int = ContentRows.int(collection, ContentRows.parts(collection, id, 3)(2))
  /** The head that a whole document of the collection holds. */
  def head(document: BsonDocument): StoredHead = {
    val stored = Stored(collection.name, document)
    StoredHead(position(stored.id), stored.text("id"), stored.text("role"), stored.text("rest"), stored.long("cost"), stored.long("size"), stored.int("step"), stored.int("idCost"), stored.int("roleCost"))
  }
}

/** A piece of a message's text.
  *
  * @param position the message's position; `number` the piece's, from 0
  * @param octets the bytes of the text's UTF-8 form that the piece holds, each byte as the code point of its number
  *               (U+0000 to U+00FF): the piece `number` of a message cut by `step` holds the bytes from
  *               `number * step` to below `(number + 1) * step`
  * @param fold a slice of the fold of the text (`TextFold.fold`), cut between code points, followed by the fold's
  *             next bytes, as many as the longest fold of a literal has
  * @param idCost what the message's id costs a read as a JSON string */
private[mongodb] final case class StoredPiece(position: Int, number: Int, octets: String, fold: String, idCost: Int)

/** The pieces of the messages' texts, a document each under `<source>/<base>/<position>/<n>`
  * (`ch_message_pieces`): `octets` text, `fold` text, `idCost` int. A message with an empty text has none. The pieces
  * of a range of positions are the documents of a range of keys, in the order of the positions and of the pieces. No
  * index beside the key's. */
private[mongodb] object Pieces {
  val collection: Collection = Collection("ch_message_pieces", Vector.empty)
  def key(epoch: ContentEpoch, position: Int, number: Int): String = epoch.key(Keys.number(position), Keys.number(number))
  /** The first key of the pieces of the message at `position`, and of no piece before them. */
  private def first(epoch: ContentEpoch, position: Int): String = Heads.key(epoch, position) + Keys.Separator
  /** The pieces of the messages of the epoch at the positions from `from` to below `until`. */
  def between(epoch: ContentEpoch, from: Int, until: Int): Bson = ContentRows.between(first(epoch, from), first(epoch, until))
  /** The pieces of the messages of the epoch at the positions from `from` on. */
  def from(epoch: ContentEpoch, from: Int): Bson = Filters.and(epoch.all, Filters.gte("_id", first(epoch, from)))
  def document(epoch: ContentEpoch, piece: StoredPiece): BsonDocument = Doc("_id" -> Doc.text(key(epoch, piece.position, piece.number)), "octets" -> Doc.text(piece.octets),
    "fold" -> Doc.text(piece.fold), "idCost" -> Doc.int(piece.idCost))
  /** The position and the number that the key of a piece names. */
  def named(id: String): (Int, Int) = {
    val parts = ContentRows.parts(collection, id, 4)
    ContentRows.int(collection, parts(2)) -> ContentRows.int(collection, parts(3))
  }
  /** The piece that a whole document of the collection holds. */
  def piece(document: BsonDocument): StoredPiece = {
    val stored = Stored(collection.name, document)
    val (position, number) = named(stored.id)
    StoredPiece(position, number, stored.text("octets"), stored.text("fold"), stored.int("idCost"))
  }
}

/** A stride of a raw file: the bytes of the file `file` of its revision's request from the byte `at` on. */
private[mongodb] final case class StoredStride(file: Int, at: Long, bytes: Array[Byte])

/** The raw files, in strides, a document each under `<source>/<base>/<file>/<at>` (`ch_raw`): `bytes` bytes, at most
  * a stride's of the file from the byte `at`. The strides of a file below a size are the documents of a range of
  * keys, in the order of their offsets; they follow one another from 0. No index beside the key's. */
private[mongodb] object RawStrides {
  val collection: Collection = Collection("ch_raw", Vector.empty)
  def key(epoch: ContentEpoch, file: Int, at: Long): String = epoch.key(Keys.number(file), Keys.number(at))
  /** The strides of the file `file` of the epoch that begin from the byte `from` to below `until`. */
  def between(epoch: ContentEpoch, file: Int, from: Long, until: Long): Bson = ContentRows.between(key(epoch, file, from), key(epoch, file, until))
  /** The strides of the file `file` of the epoch that begin from the byte `from` on. */
  def from(epoch: ContentEpoch, file: Int, from: Long): Bson = Filters.and(Keys.under(Keys.id(epoch.source), Keys.number(epoch.base), Keys.number(file)), Filters.gte("_id", key(epoch, file, from)))
  def document(epoch: ContentEpoch, stride: StoredStride): BsonDocument = Doc("_id" -> Doc.text(key(epoch, stride.file, stride.at)), "bytes" -> Doc.bytes(stride.bytes))
  /** The stride that a whole document of the collection holds. */
  def stride(document: BsonDocument): StoredStride = {
    val stored = Stored(collection.name, document)
    val parts = ContentRows.parts(collection, stored.id, 4)
    StoredStride(ContentRows.int(collection, parts(2)), ContentRows.long(collection, parts(3)), stored.bytes("bytes"))
  }
}

/** Who owns the content of a source that no committed revision holds: the attempt of an ingest, by an id of its own,
  * and the id of the source, which for a source that does not exist yet is the id that the first such attempt chose
  * and that every later one writes under. */
private[mongodb] final case class IngestOwner(attempt: UUID, source: UUID)

/** A copied upload tail remains its upload's maintenance work until the transaction that finishes clearing it,
  * even if another attempt has taken ownership and now holds the right to clear. */
private[mongodb] final case class IngestLease(owner: IngestOwner, uploadTail: Option[UUID])

/** The ownership documents, one for an owner's source key under `<owner>/<source key>` (`ch_ingests`): `attempt` text,
  * `source` text. A source holds content that no committed revision holds only while its ownership document exists
  * ([[Ingest]]). The key is of the source key and not of the source, so that the document exists before a source's
  * first revision does. About 200 bytes; no index beside the key's. */
private[mongodb] object Ingests {
  val collection: Collection = Collection("ch_ingests", Vector.empty)
  def key(owner: String, sourceKey: String): String = Keys.of(Keys.text(owner), Keys.text(sourceKey))
  private val UploadTail = "uploadTail"
  def lease(unit: ReadUnit, owner: String, sourceKey: String): Option[IngestLease] = collection.in(unit).get(key(owner, sourceKey)).map { document =>
    val stored = Stored(collection.name, document)
    val owner = IngestOwner(ContentRows.uuid(collection, "attempt", stored.text("attempt")), ContentRows.uuid(collection, "source", stored.text("source")))
    val tail = Option.when(document.containsKey(UploadTail))(stored.textOption(UploadTail)).flatten.map(ContentRows.uuid(collection, UploadTail, _))
    IngestLease(owner, tail)
  }
  def get(unit: ReadUnit, owner: String, sourceKey: String): Option[IngestOwner] = lease(unit, owner, sourceKey).map(_.owner)
  /** A takeover carries the old debt; only the last clearing unit may drop it or replace it with its own. */
  def put(unit: WriteUnit, owner: String, sourceKey: String, value: IngestLease): Unit = {
    val document = Doc("_id" -> Doc.text(key(owner, sourceKey)), "attempt" -> Doc.text(value.owner.attempt.toString), "source" -> Doc.text(value.owner.source.toString))
    value.uploadTail.foreach(upload => document.append(UploadTail, Doc.text(upload.toString)))
    collection.in(unit).put(document)
  }
  def put(unit: WriteUnit, owner: String, sourceKey: String, value: IngestOwner): Unit = put(unit, owner, sourceKey, IngestLease(value, None))
  def delete(unit: WriteUnit, owner: String, sourceKey: String): Unit = { collection.in(unit).delete(key(owner, sourceKey)); () }
}

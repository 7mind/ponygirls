package chronicle.storage.clickhouse

import chronicle.{IndexLane, IndexProfile, Jobs, OwnerTarget, ReadBudget, StorageFailure, StorageFailureClass, Wire}
import chronicle.api.{IndexingFailureStage, IngestReceipt, IngestRequest, JobInfo, JobState}
import io.circe.{Json, JsonObject}
import io.circe.parser.parse
import java.util.UUID
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row, WriteView}

/** A stored row that this code cannot read is a broken invariant of the store, never a default: a storage failure of
  * the class `Fault`, whose state names the kind. */
private[clickhouse] object Stored {
  def broken(kind: Kind): Nothing = throw StorageFailure(StorageFailureClass.Fault, Some("stored-row"), new IllegalStateException(s"invalid stored ${kind.name} row"))
  def fields(kind: Kind, body: String): JsonObject = parse(body).toOption.flatMap(_.asObject).getOrElse(broken(kind))
  extension (fields: JsonObject) {
    def text(kind: Kind, name: String): String = fields(name).flatMap(_.asString).getOrElse(broken(kind))
    def flag(kind: Kind, name: String): Boolean = fields(name).flatMap(_.asBoolean).getOrElse(broken(kind))
    def whole(kind: Kind, name: String): Long = fields(name).flatMap(_.asNumber).flatMap(_.toLong).getOrElse(broken(kind))
    def json(kind: Kind, name: String): Json = fields(name).getOrElse(broken(kind))
  }
  extension (fields: JsonObject) {
    def id(kind: Kind, name: String): UUID = Stored.id(kind, fields.text(kind, name))
    /** A member that is a text or `null`. */
    def maybeText(kind: Kind, name: String): Option[String] = fields(name).filterNot(_.isNull).map(_.asString.getOrElse(broken(kind)))
    def maybeWhole(kind: Kind, name: String): Option[Long] = fields(name).filterNot(_.isNull).map(_.asNumber.flatMap(_.toLong).getOrElse(broken(kind)))
    def number(kind: Kind, name: String): Int = { val value = fields.whole(kind, name); if (value.isValidInt) value.toInt else broken(kind) }
  }
  /** The one component of a key of a kind whose key is one text. */
  def text(kind: Kind, key: String): String = try Keys.textOf(key) catch { case _: IllegalArgumentException => broken(kind) }
  def id(kind: Kind, text: String): UUID = try { val id = UUID.fromString(text); if (id.toString == text) id else broken(kind) } catch { case _: IllegalArgumentException => broken(kind) }
  /** The components of a key of `kind`, as the key holds them: as many as the kind's parts. */
  def parts(kind: Kind, key: String): Vector[String] = { val parts = key.split(Keys.Separator, -1).toVector; if (parts.size == kind.parts.size) parts else broken(kind) }
  /** The number of a key's component of `digits` digits, which holds an `Int`: only as [[Keys.number]] writes it. */
  def number(kind: Kind, text: String, digits: Int): Int = text.toLongOption.filter(value => value >= 0 && value.isValidInt && Keys.number(value, digits) == text).fold(broken(kind))(_.toInt)
  def maybe(value: Option[String]): Json = value.fold(Json.Null)(Json.fromString)
}

/** How the rows of one kind are written and read: `row` is the row of a value and `value` the value of a stored row,
  * so that `value(row(a)) == a`. A body is one line of JSON with its fields in a fixed order, so equal values have
  * equal rows and a unit can tell an unchanged row by comparing; the typed columns repeat what a statement of the
  * adapter filters or orders by, and are never read back in place of the body where the body holds the value, but by
  * a statement that must not fetch the body: a revision's, which holds megabytes ([[RevRow.extent]],
  * `Reads.described`). */
private[clickhouse] trait RowCodec[A] {
  def kind: Kind
  def row(value: A): Row
  def value(row: Row): A
}

/** The layout's number ([[ChronicleKinds.Layout]]). A body that is no number of this form is a layout this code does
  * not know: it reads as None, and a start refuses the store. */
private[clickhouse] object LayoutRow {
  def row(version: Int): Row = Row(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey, version.toString, Columns.empty.copy(n1 = version.toLong))
  def version(row: Row): Option[Int] = row.body.toIntOption.filter(number => number >= 0 && number.toString == row.body)
}

/** A counter of AccessEpochs ([[ChronicleKinds.Epoch]]): `n1`, from 0; no body. */
private[clickhouse] object EpochRow {
  def row(key: String, value: Long): Row = Row(ChronicleKinds.Epoch.name, key, "", Columns.empty.copy(n1 = value))
  def value(row: Row): Long = if (row.columns.n1 >= 0 && row.body.isEmpty) row.columns.n1 else Stored.broken(ChronicleKinds.Epoch)
}

/** A user as the store keeps it ([[ChronicleKinds.User]]): a declared user as its start wrote it. `login`, `enabled`
  * and `credential` are what AccessEpochs counts a change of. */
private[clickhouse] final case class StoredUser(id: String, login: String, enabled: Boolean, admin: Boolean, credential: String) {
  /** Whether going from `known` to this is a change of the user that the security epoch counts. */
  def changes(known: StoredUser): Boolean = login != known.login || enabled != known.enabled || credential != known.credential
  override def toString: String = s"StoredUser($id,$login,$enabled,$admin,redacted)"
}
private[clickhouse] object UserRow extends RowCodec[StoredUser] {
  import Stored.*
  val kind: Kind = ChronicleKinds.User
  def row(user: StoredUser): Row = Row(kind.name, kind.key(user.id), Json.obj("login" -> Json.fromString(user.login), "enabled" -> Json.fromBoolean(user.enabled),
    "admin" -> Json.fromBoolean(user.admin), "credential" -> Json.fromString(user.credential)).noSpaces, Columns.empty.copy(s1 = user.login))
  def value(row: Row): StoredUser = {
    val body = fields(kind, row.body)
    StoredUser(text(kind, row.key), body.text(kind, "login"), body.flag(kind, "enabled"), body.flag(kind, "admin"), body.text(kind, "credential"))
  }
}

/** Who holds a login ([[ChronicleKinds.Login]]): the body is the key of the user's row. One row for each login a user
  * of the store has, written and deleted with the user's row. */
private[clickhouse] object LoginRow extends RowCodec[(String, String)] {
  val kind: Kind = ChronicleKinds.Login
  /** `value`: the login and the id of the user that holds it. */
  def row(value: (String, String)): Row = Row(kind.name, kind.key(value._1), ChronicleKinds.User.key(value._2), Columns.empty)
  def value(row: Row): (String, String) = Stored.text(kind, row.key) -> Stored.text(kind, row.body)
}

/** An owner's target ([[ChronicleKinds.Target]]). */
private[clickhouse] object TargetRow extends RowCodec[(String, OwnerTarget)] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Target
  def row(value: (String, OwnerTarget)): Row = Row(kind.name, kind.key(value._1),
    Json.obj("profile" -> Json.fromString(value._2.profile), "epoch" -> Json.fromLong(value._2.epoch)).noSpaces, Columns.empty.copy(s1 = value._2.profile, n1 = value._2.epoch))
  def value(row: Row): (String, OwnerTarget) = {
    val body = fields(kind, row.body)
    text(kind, row.key) -> OwnerTarget(body.text(kind, "profile"), body.whole(kind, "epoch"))
  }
  def checked(held: Row): (String, OwnerTarget) = {
    val target = value(held)
    if (target._2.epoch < 0 || !Keys.fits(target._1) || !Keys.fits(target._2.profile) || row(target) != held) broken(kind)
    target
  }
}

/** A registered embedding space ([[ChronicleKinds.Space]]): its descriptor as it was registered. A registered space
  * is immutable: `same` is the comparison a registration makes, of the descriptors as JSON values. */
private[clickhouse] object SpaceRow {
  val kind: Kind = ChronicleKinds.Space
  def row(profile: IndexProfile): Row = Row(kind.name, kind.key(profile.embedding.id), profile.embedding.json.noSpaces, Columns.empty)
  def row(space: chronicle.EmbeddingSpaceDescriptor): Row = Row(kind.name, kind.key(space.id), space.json.noSpaces, Columns.empty)
  def checked(held: Row): chronicle.EmbeddingSpaceDescriptor = {
    val id = Stored.text(kind, held.key)
    val descriptor = parse(held.body).getOrElse(Stored.broken(kind))
    val space = try ponygirls.retrieval.EmbeddingSpace.verified(id, descriptor)
      catch { case _: ponygirls.retrieval.RetrievalError => Stored.broken(kind) }
    if (row(space) != held) Stored.broken(kind)
    space
  }
  def same(row: Row, profile: IndexProfile): Boolean = parse(row.body).getOrElse(Stored.broken(kind)) == profile.embedding.json
  /** The vector table is shared by spaces of the same dimension, even across deployments. */
  def dimensions(row: Row): Int = parse(row.body).toOption.flatMap(_.asArray) match {
    case Some(Vector(format, _, _, size, _, _, _, _)) if format.asString.contains("embedding-space-v2") =>
      size.asNumber.flatMap(_.toInt).filter(n => n >= 1 && n <= ponygirls.retrieval.Vectors.maxDimensions).getOrElse(Stored.broken(kind))
    case _ => Stored.broken(kind)
  }
}

/** A registered profile as the store keeps it: its name, the id of its embedding space, its policy and its
  * descriptor. A profile's ''annotation identity'' is its policy and its descriptor: registered profiles of one
  * annotation identity differ in the embedding space alone (`IndexCheckpoints.windowDecision`). */
private[clickhouse] final case class StoredProfile(profile: String, space: String, policy: String, descriptor: Json) {
  /** Whether `other` is of this profile's annotation identity: the descriptors compared as JSON values, as a
    * registration compares them ([[ProfileRow.same]]). */
  def identifies(other: StoredProfile): Boolean = policy == other.policy && descriptor == other.descriptor
}
/** A registered profile ([[ChronicleKinds.Profile]]): its embedding space, its policy and its descriptor. Immutable as
  * a space is. */
private[clickhouse] object ProfileRow {
  import Stored.*
  val kind: Kind = ChronicleKinds.Profile
  def row(profile: IndexProfile): Row = Row(kind.name, kind.key(profile.profile), Json.obj("space" -> Json.fromString(profile.embedding.id),
    "policy" -> Json.fromString(profile.policy.toString), "descriptor" -> profile.descriptor).noSpaces, Columns.empty)
  def row(profile: StoredProfile): Row = Row(kind.name, kind.key(profile.profile), Json.obj("space" -> Json.fromString(profile.space),
    "policy" -> Json.fromString(profile.policy), "descriptor" -> profile.descriptor).noSpaces, Columns.empty)
  def checked(held: Row): StoredProfile = {
    val profile = value(held)
    if (!Keys.fits(profile.profile) || !Keys.fits(profile.space) || row(profile) != held) broken(kind)
    profile
  }
  def same(row: Row, profile: IndexProfile): Boolean = {
    val body = fields(kind, row.body)
    body.text(kind, "space") == profile.embedding.id && body.text(kind, "policy") == profile.policy.toString && body.json(kind, "descriptor") == profile.descriptor
  }
  def value(row: Row): StoredProfile = {
    val body = fields(kind, row.body)
    StoredProfile(text(kind, row.key), body.text(kind, "space"), body.text(kind, "policy"), body.json(kind, "descriptor"))
  }
}

/** The registry of profiles as a unit reads it: every profile that a start registered on this store
  * ([[ChronicleKinds.Profile]]), of this deployment or of another. A start writes a row for a profile that the store
  * does not know and nothing ever removes one, so the registry grows with what deployments declare (one profile a
  * configuration) and never with the archive. */
private[clickhouse] final case class Registry(profiles: Vector[StoredProfile]) {
  private def of(profile: String): Option[StoredProfile] = profiles.find(_.profile == profile)
  /** Whether a profile of `profile`'s annotation identity is registered on another embedding space than `profile`'s
    * (PostgreSQL's `PublishedDecisions.secondSpace`). A second profile of the identity on the same space is none, and
    * a profile that is not registered has none. */
  def secondSpace(profile: String): Boolean = of(profile).exists(own => profiles.exists(other => other.identifies(own) && other.space != own.space))
}
private[clickhouse] object Registry {
  /** The first page of the registry, [[Users.PageRows]] (1,000) rows at the most: a range that a unit asks in its one
    * statement of several reads, beside the rows it reads anyway. */
  val page: KeyRange = ChronicleKinds.Profile.page()(None, Users.PageRows)
  /** The registry in the unit's state, given its first page. A first page that is not full is the whole registry,
    * and no statement is sent. A full page is followed by a statement for the next one, until a page is not full:
    * a statement more for each further page, and for a full last page the probe of the empty next one. */
  def read(view: ReadView, first: Vector[Row]): Registry = Registry(Users.rest(view, ChronicleKinds.Profile, first).map(ProfileRow.value))
}

/** The engine's measure of a row, in an answer of several reads and in a block: 512 bytes and the row's text in UTF-8,
  * 16 bytes more for each item of an array (`shared/clickhouse-runtime`: `ReadLimits`, `UnitLimits.bytes`). The engine
  * answers a row that measures at most a sixth of its answer bound whatever the row's characters; its own function is
  * private to it, so the rule is stated again here, and `ClickHouseIngestTest` holds the two equal on a refused read. */
private[clickhouse] object Measure {
  val HeaderBytes = 512L
  private def utf8(text: String): Long = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong
  def deletion(kind: String, key: String): Long = HeaderBytes + utf8(kind) + utf8(key)
  def of(row: Row): Long = deletion(row.kind, row.key) + utf8(row.body) + utf8(row.columns.s1) + utf8(row.columns.s2) + (row.columns.a1 ++ row.columns.a2).map(item => utf8(item) + 16L).sum
  /** The bytes of `text` as a string of a JSON line that the engine writes (circe's compact form): a quote and a
    * backslash two, a control character with a short escape two and any other, U+007F to U+009F among them, six;
    * every other character its UTF-8 bytes; and the two quotes around it. */
  def json(text: String): Long = {
    var (bytes, index) = (2L, 0)
    while (index < text.length) {
      val char = text.charAt(index)
      bytes += (char match {
        case '"' | '\\' | '\b' | '\f' | '\n' | '\r' | '\t' => 2L
        case control if Character.isISOControl(control) => 6L
        case ascii if ascii < 0x80 => 1L
        case two if two < 0x800 => 2L
        case surrogate if Character.isHighSurrogate(surrogate) => index += 1; 4L
        case _ => 3L
      })
      index += 1
    }
    bytes
  }
}

/** A pointer names a generation and its published (not head) revision. Only a lineage publication has
  * version coordinates. The four-argument constructor is the ordinary publisher's lineage pointer. */
private[clickhouse] sealed trait PublishedGeneration {
  def generation: UUID
  def revision: Int
  def lineage: UUID
  def version: Int
}
private[clickhouse] object PublishedGeneration {
  final case class Lineage(generation: UUID, revision: Int, lineage: UUID, version: Int) extends PublishedGeneration
  final case class Flat(generation: UUID, revision: Int) extends PublishedGeneration {
    def lineage: UUID = Stored.broken(ChronicleKinds.Src)
    def version: Int = Stored.broken(ChronicleKinds.Src)
  }
  def apply(generation: UUID, revision: Int, lineage: UUID, version: Int): Lineage = Lineage(generation, revision, lineage, version)
}
/** A source as the store keeps it ([[ChronicleKinds.Src]]): its owner, the digest of its source key, its head revision
  * and the epoch that revision is in, its published generation (none before a publication's switch) and whether it
  * was purged. Written with its first revision, at every head switch and at every switch of a publication. */
private[clickhouse] final case class StoredSource(id: UUID, owner: String, key: String, head: Int, epoch: UUID, published: Option[PublishedGeneration], tombstone: Boolean)
private[clickhouse] object SrcRow extends RowCodec[StoredSource] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Src
  private def published(value: PublishedGeneration): Json = value match {
    case PublishedGeneration.Lineage(id, revision, lineage, version) => Json.obj("generation" -> Json.fromString(id.toString), "revision" -> Json.fromInt(revision),
      "lineage" -> Json.fromString(lineage.toString), "version" -> Json.fromInt(version))
    case PublishedGeneration.Flat(id, revision) if id != null && revision > 0 => Json.obj("generation" -> Json.fromString(id.toString), "revision" -> Json.fromInt(revision), "flat" -> Json.True)
    case _ => broken(kind)
  }
  def row(source: StoredSource): Row = Row(kind.name, kind.key(source.id), Json.obj("owner" -> Json.fromString(source.owner), "key" -> Json.fromString(source.key),
    "head" -> Json.fromInt(source.head), "epoch" -> Json.fromString(source.epoch.toString), "published" -> source.published.fold(Json.Null)(published),
    "tombstone" -> Json.fromBoolean(source.tombstone)).noSpaces, Columns.empty.copy(s1 = source.owner, n1 = source.head.toLong))
  def value(row: Row): StoredSource = {
    val body = fields(kind, row.body)
    val published = body("published").filterNot(_.isNull).map(_.asObject.getOrElse(broken(kind))).map {
      case of if of.contains("flat") =>
        if (!of.flag(kind, "flat") || of.contains("lineage") || of.contains("version") || of.number(kind, "revision") <= 0) broken(kind)
        PublishedGeneration.Flat(of.id(kind, "generation"), of.number(kind, "revision"))
      case of => PublishedGeneration.Lineage(of.id(kind, "generation"), of.number(kind, "revision"), of.id(kind, "lineage"), of.number(kind, "version"))
    }
    StoredSource(id(kind, row.key), body.text(kind, "owner"), body.text(kind, "key"), body.number(kind, "head"), body.id(kind, "epoch"), published, body.flag(kind, "tombstone"))
  }
}

/** Which source an owner's source key names ([[ChronicleKinds.Source]]): the body is the key of the source's row. One
  * for each source, put with its first revision and never again. */
private[clickhouse] object SourceRow {
  val kind: Kind = ChronicleKinds.Source
  def key(owner: String, digest: String): String = kind.key(owner, digest)
  def row(owner: String, digest: String, source: UUID): Row = Row(kind.name, key(owner, digest), SrcRow.kind.key(source), Columns.empty)
  def source(row: Row): UUID = Stored.id(kind, row.body)
}

/** What a read of a revision's content needs of the revision, and no more: the epoch its content is in, how many of
  * the epoch's segments it holds, the first that many, and its count of messages. The typed columns of the revision's
  * row hold it ([[RevRow.extent]]), so that a read which pages or locates a revision's messages asks for it without
  * the row's body, which holds the envelope. */
private[clickhouse] final case class RevisionExtent(source: UUID, epoch: UUID, segments: Int, messages: Int)
/** A raw file of a revision: its path, the digest the request gave for it and its UTF-8 bytes. */
private[clickhouse] final case class StoredFile(path: String, sha256: String, bytes: Long)
/** A revision as the store keeps it ([[ChronicleKinds.Rev]]). Put once, by the unit that makes it the head, and never
  * again: a revision is immutable.
  *
  * @param binding the id of the revision's binding to a claim (`RevisionBinding`)
  * @param epoch the epoch the revision's content is in, and `segments` how many of the epoch's segments it holds: the
  *              first that many, by their numbers. A revision that appended nothing holds what its predecessor holds
  * @param messages its count of messages; `records` of raw records; `messageBytes` the UTF-8 bytes of its stored message
  *                 values; `fragments` the bound of its texts' fragments (`EpochWriter.fragmentTextBytes`)
  * @param files its raw files in the request's order
  * @param chain its message chain (`MessageChain`), in hexadecimal
  * @param rawState the SHA-256 state after its one raw file (`ResumableSha256.state`), in hexadecimal, of a revision
  *                 that a later one may extend: one file that is empty or ends with a line break. None for any other
  * @param messageTime the latest time of its messages
  * @param described what the members `metadata`, `source`, `completion` and `redacted` of its description cost a read
  *                  ([[RevRow.described]])
  * @param envelope the request as it is stored, without messages and files */
private[clickhouse] final case class StoredRevision(source: UUID, revision: Int, binding: UUID, epoch: UUID, segments: Int, messages: Int, records: Int, messageBytes: Long,
  fragments: Long, files: List[StoredFile], chain: String, rawState: Option[String], messageTime: Option[String], described: Long, envelope: Json) {
  /** Where the revision's content is and how much of it there is: what its row's typed columns hold. */
  def extent: RevisionExtent = RevisionExtent(source, epoch, segments, messages)
  /** The envelope as a request without messages and files. */
  def request: IngestRequest = Wire.decode(IngestRequest.codecJson, envelope.deepMerge(Json.obj("messages" -> Json.arr(), "files" -> Json.arr())))
}
private[clickhouse] object RevRow extends RowCodec[StoredRevision] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Rev
  private val nothing = new UUID(0L, 0L)
  /** A revision of the request `snapshot` (as it is stored) whose row is as long as the row of any revision of that
    * request can be: every fact that the request does not fix (counts, sizes, the digest state, the latest time) at
    * the longest text its type has. So a request is decided by its row's size before anything is staged for it. */
  def largest(snapshot: IngestRequest): StoredRevision = StoredRevision(nothing, Int.MaxValue, nothing, nothing, Int.MaxValue, Int.MaxValue, Int.MaxValue, Long.MaxValue, Long.MaxValue,
    snapshot.files.map(file => StoredFile(file.path, file.sha256, Long.MaxValue)), "f" * 64, Some("f" * 256), Some(java.time.Instant.MAX.toString), Long.MaxValue,
    Wire.parse(chronicle.EpochWriter.envelope(snapshot)))
  /** What the four members of a description that are the revision's own cost together, as an object of the four
    * (`ReadBudget.bytes`): stored, so that a read charges a description before it fetches the envelope. */
  def described(request: IngestRequest): Long = ReadBudget.bytes(Json.obj("metadata" -> Wire.encode(chronicle.api.Metadata.codecJson, request.metadata),
    "source" -> Wire.encode(chronicle.api.SourceIdentity.codecJson, request.source), "completion" -> Json.fromString(request.completion.toString),
    "redacted" -> Json.fromBoolean(request.redacted)))
  /** What the description row of the port costs (`SessionReads.readSession`): the four stored members and the three of
    * the source, `owner`, `revision` (the head) and `indexed`. An object's cost is two braces, its members and a
    * separator of two bytes between each two of them; the two objects' second pair of braces is the one separator
    * that joining their members adds, so the cost of the row is the sum of the two. */
  def description(described: Long, owner: String, head: Int, indexed: Option[Int]): Long =
    described + ReadBudget.bytes(Json.obj("owner" -> Json.fromString(owner), "revision" -> Json.fromInt(head), "indexed" -> indexed.fold(Json.Null)(Json.fromInt)))
  def key(source: UUID, revision: Int): String = kind.key(source, revision)
  private val FileTag = "fs:"
  def packedRaw(binding: chronicle.storage.files.RootBinding, state: Option[String]): Option[String] =
    Some(FileTag + ClickHouseFileRows.rootText(binding) + ":" + state.getOrElse(""))
  def rawEncoding(value: Option[String]): (Option[chronicle.storage.files.RootBinding], Option[String]) = value match {
    case Some(tagged) if tagged.startsWith(FileTag) =>
      val pieces = tagged.substring(FileTag.length).split(":", -1)
      if (pieces.length != 2) ClickHouseFileRows.bindingFailure()
      Some(ClickHouseFileRows.rootValue(pieces(0))) -> Option.when(pieces(1).nonEmpty)(pieces(1))
    case native => None -> native
  }
  def row(value: StoredRevision): Row = {
    val (root, state) = rawEncoding(value.rawState)
    val body = Json.obj(
    "binding" -> Json.fromString(value.binding.toString), "epoch" -> Json.fromString(value.epoch.toString), "segments" -> Json.fromInt(value.segments),
    "messages" -> Json.fromInt(value.messages), "records" -> Json.fromInt(value.records), "messageBytes" -> Json.fromLong(value.messageBytes),
    "fragments" -> Json.fromLong(value.fragments),
    "files" -> Json.fromValues(value.files.map(file => Json.obj("path" -> Json.fromString(file.path), "sha256" -> Json.fromString(file.sha256), "bytes" -> Json.fromLong(file.bytes)))),
      "chain" -> Json.fromString(value.chain), "rawState" -> maybe(state), "messageTime" -> maybe(value.messageTime), "described" -> Json.fromLong(value.described),
      "envelope" -> value.envelope)
    val placed = root.fold(body)(r => body.mapObject(_.add("rawRoot", Json.fromString(ClickHouseFileRows.rootText(r)))))
    Row(kind.name, key(value.source, value.revision), placed.noSpaces,
      Columns.empty.copy(s1 = value.epoch.toString, s2 = value.segments.toString, n1 = value.messages.toLong, n2 = value.described))
  }
  /** The extent of the revision whose row is under `key`, from the row's typed columns as a statement answered them:
    * `s1` the epoch, `s2` the count of segments in digits, `n1` the count of messages, as [[row]] wrote them. A row
    * that holds anything else there is a broken row: one of the layout before this one has no count of segments. */
  def extent(key: String, epoch: String, segments: String, messages: Long): RevisionExtent = {
    val held = segments.toIntOption.filter(count => count >= 0 && count.toString == segments).getOrElse(broken(kind))
    if (messages < 0 || !messages.isValidInt) broken(kind)
    RevisionExtent(id(kind, parts(kind, key)(0)), id(kind, epoch), held, messages.toInt)
  }
  def value(row: Row): StoredRevision = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    val files = body.json(kind, "files").asArray.getOrElse(broken(kind)).toList.map { file =>
      val of = file.asObject.getOrElse(broken(kind))
      StoredFile(of.text(kind, "path"), of.text(kind, "sha256"), of.whole(kind, "bytes"))
    }
    val state = body.maybeText(kind, "rawState")
    val placed = body("rawRoot").fold(state)(raw => packedRaw(ClickHouseFileRows.rootValue(raw.asString.getOrElse(ClickHouseFileRows.bindingFailure())), state))
    StoredRevision(id(kind, key(0)), number(kind, key(1), 10), body.id(kind, "binding"), body.id(kind, "epoch"), body.number(kind, "segments"), body.number(kind, "messages"),
      body.number(kind, "records"), body.whole(kind, "messageBytes"), body.whole(kind, "fragments"), files, body.text(kind, "chain"), placed,
      body.maybeText(kind, "messageTime"), body.whole(kind, "described"), body.json(kind, "envelope"))
  }
}

/** The bytes of one raw file that a segment holds: from `offset` of the file, `bytes` of them. */
private[clickhouse] final case class RawRange(file: Int, offset: Long, bytes: Long)
/** One step of an epoch's growth ([[ChronicleKinds.Seg]]): the messages from position `first` on, the bytes of the raw
  * files in `raw`, the records from `firstRecord` on, and `fragments` fragments of its messages' folds. `stages`: the
  * stages of its rows in the tables of [[ChronicleTables.SegmentTables]], in their order, the empty text for a table it
  * staged no row of. Put once, in the block of the revision that brought it. */
private[clickhouse] final case class StoredSegment(source: UUID, epoch: UUID, number: Int, first: Int, messages: Int, raw: List[RawRange], firstRecord: Int, records: Int,
  fragments: Int, stages: Vector[String])
private[clickhouse] object SegRow extends RowCodec[StoredSegment] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Seg
  def row(value: StoredSegment): Row = {
    require(value.stages.size == ChronicleTables.SegmentTables.size, "a segment names a stage for each of its tables")
    Row(kind.name, kind.key(value.source, value.epoch, value.number), Json.obj(
      "raw" -> Json.fromValues(value.raw.map(range => Json.arr(Json.fromInt(range.file), Json.fromLong(range.offset), Json.fromLong(range.bytes)))),
      "firstRecord" -> Json.fromInt(value.firstRecord), "records" -> Json.fromInt(value.records), "fragments" -> Json.fromInt(value.fragments)).noSpaces,
      Columns.empty.copy(n1 = value.first.toLong, n2 = value.messages.toLong, a1 = value.stages))
  }
  def value(row: Row): StoredSegment = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    val raw = body.json(kind, "raw").as[List[(Int, Long, Long)]].getOrElse(broken(kind)).map(RawRange.apply.tupled)
    if (!row.columns.n1.isValidInt || !row.columns.n2.isValidInt || row.columns.a1.size != ChronicleTables.SegmentTables.size) broken(kind)
    StoredSegment(id(kind, key(0)), id(kind, key(1)), number(kind, key(2), 10), row.columns.n1.toInt, row.columns.n2.toInt, raw, body.number(kind, "firstRecord"), body.number(kind, "records"),
      body.number(kind, "fragments"), row.columns.a1)
  }
}

/** What the archive index is to list of a source ([[ChronicleKinds.SrcBy]]), as far as slice A1 keeps it: the head
  * revision, its count of messages, its latest time, and the stage of the fragments of the head's metadata values (the
  * empty text where they have none). Written at every head switch. */
private[clickhouse] final case class HeadDescription(owner: String, source: UUID, revision: Int, messages: Int, last: Option[String], metadataStage: String)
private[clickhouse] object SrcByRow extends RowCodec[HeadDescription] {
  import Stored.*
  val kind: Kind = ChronicleKinds.SrcBy
  def row(value: HeadDescription): Row = Row(kind.name, kind.key(value.owner, value.source), Json.obj("revision" -> Json.fromInt(value.revision),
    "messages" -> Json.fromInt(value.messages), "last" -> maybe(value.last)).noSpaces, Columns.empty.copy(s1 = value.metadataStage, n1 = value.revision.toLong))
  def value(row: Row): HeadDescription = {
    val key = parts(kind, row.key)
    val body = fields(kind, row.body)
    HeadDescription(text(kind, key(0)), id(kind, key(1)), body.number(kind, "revision"), body.number(kind, "messages"), body.maybeText(kind, "last"), row.columns.s1)
  }
}

/** The receipt of an ingest under its request id ([[ChronicleKinds.Receipt]]), with the digest of the request it was
  * given for. Put once, in the block of the revision. */
private[clickhouse] object ReceiptRow {
  import Stored.*
  val kind: Kind = ChronicleKinds.Receipt
  def key(source: UUID, request: UUID): String = kind.key(source, request)
  def row(digest: String, receipt: IngestReceipt): Row = Row(kind.name, key(receipt.sessionId, receipt.requestId),
    Json.obj("digest" -> Json.fromString(digest), "receipt" -> Wire.encode(IngestReceipt.codecJson, receipt)).noSpaces, Columns.empty)
  /** The digest and the receipt. */
  def value(row: Row): (String, IngestReceipt) = {
    val body = fields(kind, row.body)
    body.text(kind, "digest") -> IngestReceipt.codecJson.decode(Wire.ctx, body.json(kind, "receipt")).getOrElse(broken(kind))
  }
}

/** The annotation run's contiguous offer. `until` is a store millisecond deadline: the grant's if one is
  * outstanding, otherwise the cooldown's. A grant covers only the end it was issued for, even as the offer grows. */
private[clickhouse] final case class StoredPrefix(first: Int, ready: Int, completed: Int, until: Option[Long], grant: Option[StoredPrefix.Grant]) {
  def available(stamp: Long, security: Long): Boolean = completed < ready && (until.forall(_ <= stamp) || grant.exists(_.security != security))
  def rely(view: WriteView): Unit = view.relyOnLease(until.getOrElse(Stored.broken(ChronicleKinds.Job)))
  def json: Json = Json.obj("first" -> Json.fromInt(first), "ready" -> Json.fromInt(ready), "completed" -> Json.fromInt(completed),
    "until" -> until.fold(Json.Null)(Json.fromLong), "grant" -> grant.fold(Json.Null)(g => Json.obj("token" -> Json.fromString(g.token.toString),
      "ready" -> Json.fromInt(g.ready), "security" -> Json.fromLong(g.security))))
}
private[clickhouse] object StoredPrefix {
  import Stored.*
  final case class Grant(token: UUID, ready: Int, security: Long)
  def value(of: Kind, json: Json): StoredPrefix = {
    val body = json.asObject.getOrElse(broken(of))
    val grant = body("grant").filterNot(_.isNull).map { raw =>
      val held = raw.asObject.getOrElse(broken(of))
      Grant(held.id(of, "token"), held.number(of, "ready"), held.whole(of, "security"))
    }
    val p = StoredPrefix(body.number(of, "first"), body.number(of, "ready"), body.number(of, "completed"), body.maybeWhole(of, "until"), grant)
    if (p.first < 0 || p.ready <= p.first || p.completed < p.first || p.completed > p.ready || p.until.exists(_ < 0) ||
        grant.exists(g => p.until.isEmpty || g.security < 0 || g.ready <= p.completed || g.ready > p.ready) || p.json != json) broken(of)
    p
  }
}

/** A job as the store keeps it ([[ChronicleKinds.Job]]): queued by the head switch that made its revision the head,
  * taken by a claim, changed by the operations of its claims, ended by a failure's record, a newer revision or a
  * publication.
  *
  * @param until the end of its lease while Running and of its hold while Queued, on the store's clock in microseconds
  * @param error the code of its last recorded failure, [[JobRows.ErrorChars]] characters at the most
  * @param failureStage the stage recorded with its last failure
  * @param waitingSince since when it waits, on the store's clock in microseconds, and `bulk` its class (`JobClaims`);
  *                     None only for a job that a case planted without them, as an older release would have queued it
  * @param consecutive its failures in a row without progress
  * @param retryEpoch the budget epoch of its annotation ledger, which an owner's retry advances (slice A5): the ledger
  *                   and the kept parts of a window are keyed by it
  * @param kept whether a unit has written a row of the job under [[ChronicleKinds.Partial]] that no unit has removed
  *             with the job's rows since: a unit that ends the job reads those rows only then
  * @param route the stage to which this run was handed off, a scheduling hint only; absent on older jobs
  * @param prefix independent embedding work of this run and these indexing and target epochs, never transferred */
private[clickhouse] final case class StoredJob(id: UUID, source: UUID, owner: String, revision: Int, profile: String, state: JobState, fence: Long, run: UUID, attempts: Int,
  until: Option[Long], error: Option[String], failureStage: Option[String], completed: Int, total: Option[Int], indexingEpoch: Long, targetEpoch: Long, waitingSince: Option[JobWait],
  bulk: Option[Boolean], consecutive: Int, retryEpoch: Long = 0L, kept: Boolean = false, route: Option[IndexLane] = None, prefix: Option[StoredPrefix] = None) {
  def unfinished: Boolean = state == JobState.Queued || state == JobState.Running
  def transientHold: Boolean = state == JobState.Queued && error.contains(Jobs.transientCode) && until.nonEmpty
  def prefixAllowed(stamp: Long): Boolean = unfinished && route.contains(IndexLane.Annotation) &&
    !(transientHold && until.exists(_ > ClickHouseJobTimes.fromMillis(stamp)))
  /** The job as a status page shows a job that is kept as it is shown. */
  def info: JobInfo = JobInfo(id, source, revision, state, attempts, error, completed, total, failureStage.map(stage => IndexingFailureStage.parse(stage).getOrElse(Stored.broken(JobRows.kind))))
  /** The job as a status page shows a Running job that its owner's indexing no longer admits (`SessionReads.statuses`):
    * as the record of its attempt will park it, Queued with the attempt given back and its window counts cleared. */
  def parked: StoredJob = copy(state = JobState.Queued, attempts = math.max(attempts - 1, 0), completed = 0, total = None)
  /** The job ended superseded (`Jobs.supersede`): Failed under a new fence, without a lease or a hold. Its partial
    * answers and chain markers are removed by the unit that ends it ([[Partials.superseded]]). */
  def superseded: StoredJob = copy(state = JobState.Failed, error = Some(chronicle.Jobs.supersededRevision), failureStage = None, fence = fence + 1, until = None)
  /** The job as the claim's rule reads it (`ClaimRule.Job`). */
  def ruled: chronicle.ClaimRule.Job = chronicle.ClaimRule.Job(id, source, revision, profile, state, attempts, until.map(ClickHouseJobTimes.instant), indexingEpoch, total,
    waitingSince.map(_.instant), bulk)
}
/** The rows of a job: [[ChronicleKinds.Job]] by its id, the same body under its owner ([[ChronicleKinds.JobBy]]) and
  * under its source ([[ChronicleKinds.JobSrc]]), the row that says which job a source's revision has for a profile
  * ([[ChronicleKinds.JobKey]]) and, while it is unfinished, the row a claim selects by ([[ChronicleKinds.JobQ]]). Every
  * unit that changes a job writes them here, so that they never differ: a job's row of the queue is there exactly
  * while the job is Queued or Running, and says what the job's own row says.
  *
  * '''What a unit reads to keep them correct''' (the design's M7): the job's own row, `ch.job` by its id, at the
  * unit's head. The unit writes the job whole from that row, so the three bodies and the queue's row follow from one
  * read; `ch.jobkey` is put once, with the job, by the head switch that read the source's jobs (`ch.jobsrc`). */
private[clickhouse] object JobRows {
  import Stored.*
  val kind: Kind = ChronicleKinds.Job
  /** The most characters of a job's error code: what both other stores keep of a failure's code (`code.take(64)`). The
    * codes this storage writes itself are shorter. So a job's row is bounded by its owner's id and its profile's name,
    * each within `Keys.MaxText`. */
  val ErrorChars = 64
  /** The states as `n1` holds them. */
  def state(of: JobState): Long = of match { case JobState.Queued => 0L; case JobState.Running => 1L; case JobState.Failed => 2L; case JobState.Complete => 3L }
  private def whole(value: Option[Int]): Json = value.fold(Json.Null)(Json.fromInt)
  /** What a job's row costs a status page (`SessionReads.statuses`), of the job as it is given. */
  def cost(job: StoredJob): Long = ReadBudget.bytes(Json.obj("id" -> Json.fromString(job.id.toString), "session_id" -> Json.fromString(job.source.toString),
    "revision" -> Json.fromInt(job.revision), "state" -> Json.fromString(job.state.toString), "attempts" -> Json.fromInt(job.attempts), "error" -> maybe(job.error),
    "failure_stage" -> maybe(job.failureStage), "completed_windows" -> Json.fromInt(job.completed), "total_windows" -> whole(job.total)))
  def body(job: StoredJob): String = {
    if (job.error.exists(_.length > ErrorChars)) throw new IllegalArgumentException(s"a job's error code has at most $ErrorChars characters")
    val json = Json.obj("id" -> Json.fromString(job.id.toString), "source" -> Json.fromString(job.source.toString), "owner" -> Json.fromString(job.owner),
      "revision" -> Json.fromInt(job.revision), "profile" -> Json.fromString(job.profile), "state" -> Json.fromString(job.state.toString), "fence" -> Json.fromLong(job.fence),
      "run" -> Json.fromString(job.run.toString), "attempts" -> Json.fromInt(job.attempts), ClickHouseJobTimes.field("until", job.until), "error" -> maybe(job.error),
      "failureStage" -> maybe(job.failureStage), "completed" -> Json.fromInt(job.completed), "total" -> whole(job.total), "indexingEpoch" -> Json.fromLong(job.indexingEpoch),
      "targetEpoch" -> Json.fromLong(job.targetEpoch), JobWait.field(job.waitingSince), "bulk" -> job.bulk.fold(Json.Null)(Json.fromBoolean),
      "consecutive" -> Json.fromInt(job.consecutive), "retryEpoch" -> Json.fromLong(job.retryEpoch), "kept" -> Json.fromBoolean(job.kept))
    val routed = job.route.fold(json)(stage => json.mapObject(_.add("route", Json.fromString(stage.toString))))
    // Terminal jobs have no prefix authority, including on disk. A later owner retry always starts without one.
    job.prefix.filter(_ => job.unfinished).fold(routed)(p => routed.mapObject(_.add("prefix", p.json))).noSpaces
  }
  /** The job of a body that [[body]] wrote, whichever of the three kinds holds it. */
  def value(of: Kind, text: String): StoredJob = {
    val body = fields(of, text)
    val job = StoredJob(body.id(of, "id"), body.id(of, "source"), body.text(of, "owner"), body.number(of, "revision"), body.text(of, "profile"),
      JobState.parse(body.text(of, "state")).getOrElse(broken(of)), body.whole(of, "fence"), body.id(of, "run"), body.number(of, "attempts"), ClickHouseJobTimes.read(of, body, "until"),
      body.maybeText(of, "error"), body.maybeText(of, "failureStage"), body.number(of, "completed"), body.maybeWhole(of, "total").map(total => if (total.isValidInt) total.toInt else broken(of)),
      body.whole(of, "indexingEpoch"), body.whole(of, "targetEpoch"), JobWait.read(of, body),
      body("bulk").filterNot(_.isNull).map(_.asBoolean.getOrElse(broken(of))), body.number(of, "consecutive"), body.whole(of, "retryEpoch"), body.flag(of, "kept"),
      body("route").map(value => IndexLane.values.find(stage => value.asString.contains(stage.toString)).getOrElse(broken(of))),
      body("prefix").map(StoredPrefix.value(of, _)))
    if (job.prefix.nonEmpty && (!job.unfinished || !job.route.contains(IndexLane.Annotation))) broken(of)
    job
  }
  def rows(job: StoredJob): List[Row] = {
    val text = body(job)
    List(Row(kind.name, kind.key(job.id), text, Columns.empty.copy(s1 = job.owner, s2 = job.source.toString, t1 = job.until.getOrElse(0L))),
      Row(ChronicleKinds.JobBy.name, ChronicleKinds.JobBy.key(job.owner, job.id), text, Columns.empty.copy(s2 = job.source.toString, n1 = state(job.state), n2 = cost(job),
        a1 = Vector(cost(job.parked).toString, job.indexingEpoch.toString))),
      Row(ChronicleKinds.JobSrc.name, ChronicleKinds.JobSrc.key(job.source, job.id), text, Columns.empty.copy(n1 = state(job.state))))
  }
  /** The class of a job as the queue's row holds it. */
  def queueClass(bulk: Option[Boolean]): String = bulk.fold("")(if (_) "bulk" else "fresh")
  /** How the queue's row names the owner and the profile that a claim asks for, in one text of a fixed length: a
    * claim's statement takes the names of the owners it asks in one parameter. */
  def pair(owner: String, profile: String): String = Wire.hash(owner + "\u0000" + profile)
  /** The row a claim selects by, of an unfinished job ([[ChronicleKinds.JobQ]]): what the claim's statement filters and
    * orders by. Append the route only when set: old and unrouted jobs read as the empty text at `a1[8]`. */
  def queue(job: StoredJob): Row = Row(ChronicleKinds.JobQ.name, ChronicleKinds.JobQ.key(job.id), "", Columns.empty.copy(s1 = job.owner, s2 = job.profile, n1 = state(job.state),
    n2 = job.revision.toLong, t1 = job.until.getOrElse(0L), a1 = Vector(job.source.toString, queueClass(job.bulk), job.waitingSince.fold("")(_.queueText),
      job.total.fold("")(_.toString), job.attempts.toString, job.indexingEpoch.toString, pair(job.owner, job.profile)) ++ job.route.map(_.toString),
    a2 = job.prefix.filter(p => p.completed < p.ready).fold(Vector.empty[String])(p => Vector(job.targetEpoch.toString,
      p.until.getOrElse(0L).toString, p.grant.fold("")(_.security.toString), if (job.transientHold) "1" else "0"))))
  /** A job as a unit leaves it: its three rows, and its row of the queue, put while the job is unfinished and deleted
    * once it has ended. */
  def put(view: WriteView, job: StoredJob): Unit = {
    rows(job).foreach(view.put)
    if (job.unfinished) view.put(queue(job)) else view.delete(ChronicleKinds.JobQ.name, ChronicleKinds.JobQ.key(job.id))
  }
  /** A job that a head switch queues: every row of it. */
  def queued(view: WriteView, job: StoredJob): Unit = {
    require(job.unfinished, "a queued job is unfinished")
    view.put(Row(ChronicleKinds.JobKey.name, ChronicleKinds.JobKey.key(job.source, job.revision, job.profile), kind.key(job.id), Columns.empty))
    put(view, job)
  }
  /** A job that was unfinished and has ended as `job` says: its three rows written, the queue's row deleted. */
  def ended(view: WriteView, job: StoredJob): Unit = {
    require(!job.unfinished, "an ended job is Failed or Complete")
    put(view, job)
  }
}

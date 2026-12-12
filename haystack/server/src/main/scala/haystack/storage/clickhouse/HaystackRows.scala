package haystack.storage.clickhouse

import haystack.domain.*
import haystack.storage.CommitSuccess
import io.circe.{Json, JsonObject}
import io.circe.parser.parse
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row}

/** The name space of Haystack's own rows in its `control` table: every kind that starts with `haystack.`, and no other.
  * The account adapter owns `account.` and the retrieval adapter `retrieval.`; a row of theirs is read here only through
  * what they publish (`ClickHouseAccounts`, `IndexingPreferenceLayout`, `ClickHouseRetrieval`).
  *
  * Keys. An item's key is its qualified id, `QualifiedId.encodeKey`: the two components percent-encoded and joined by
  * `:`. It holds no `/`, so `<qualified id>/` is the prefix of exactly one item's revisions, and keys order as the
  * qualified ids do, by their bytes. A revision is its number in ten digits (the greatest is 2147483647), so the
  * revisions of an item order as numbers. An identity inside a key is a SHA-256 in hexadecimal: a key has one reading
  * whatever the identity holds. */
object HaystackKinds {
  /** The prefix of every kind of Haystack's own. */
  val Prefix = "haystack."
  /** The store's own two rows. Key `layout`: the number of the layout of these kinds. Key `activity-project`: the
    * activity project the store is bound to (`store_metadata` in PostgreSQL). */
  val Store = "haystack.store"
  /** The current revision of an item (`items`). Key: the qualified id. Body: [[ItemRow]]. */
  val Item = "haystack.item"
  /** What a read of the current items goes by: for each item one small row, written with the item's own. Key: the
    * qualified id. Body: empty; `n1`: what the item's row weighs in an answer ([[WeightRow]]). */
  val Weight = "haystack.weight"
  /** One row for each revision of an item (`item_revisions` without the text). Key: `<qualified id>/<revision>`.
    * Body: [[RevisionRow]]. */
  val Revision = "haystack.revision"
  /** The text of a revision. Key: as its revision's. Body: the canonical text, byte for byte. */
  val Document = "haystack.document"
  /** The recorded outcome of a write (`write_requests`). Key: [[Keys.write]]. Body: [[WriteRow]]. */
  val Write = "haystack.write"
  /** An identity the items name: the creator of an item, the author of a revision, the principal of a recorded write.
    * Key: [[Keys.identity]] of the name with its ASCII letters in lower case. Body: empty. Never removed. */
  val Identity = "haystack.identity"

  val LayoutKey = "layout"
  val ActivityKey = "activity-project"
  /** Key `import` of [[Store]]: the import that fills the store or filled it ([[ImportMarker]]). A store that commits
    * alone wrote has no such row. */
  val ImportKey = "import"
  /** Every kind of Haystack's own. */
  val All: Vector[String] = Vector(Store, Item, Weight, Revision, Document, Write, Identity)
  /** The layout of the store that this code reads and writes: of these kinds, and of the kinds of the index the
    * storage composes. In layout 3 the index's rows are of its layout 2 (`ClickHouseRetrieval.Layout`): every job
    * that can be claimed has a row of the index's queue, and a claim reads the queue alone. Layout 2
    * ([[PreviousLayout]]) had the index's jobs without that queue; `migrate` takes a store of it to layout 3, and a
    * binary of layout 2 refuses a store of layout 3, whose jobs it would write without their rows of the queue. In
    * layout 2 and 3 every item's row has its weight row beside it ([[Weight]]), and every read of many items goes by
    * the weights. Layout 1 was these kinds without the weight rows: the storage wrote it before any server could
    * select it, so no store of it has to be carried on, and this code refuses one as it refuses any layout it does
    * not know (`migrate`), instead of failing each of its reads afterwards. */
  // Layout 4 marks stores that can be collected. An older serving binary must not open one.
  val LayoutVersion = 4
  val BeforeCollection = 3
  /** The layout before this one, which `migrate` brings to this one: its number is raised in the unit that lays out
    * the first of the index's jobs, and the index's own layout row says when all of them are. */
  val PreviousLayout = 2
  /** What the layout's row holds from the first unit of an import to its last, in place of the number: no binary
    * reads the store as laid out, neither this one (`migrate` and `initializeProjection` say that a migration is
    * unfinished) nor one that does not know imports (to which it is a layout it does not know). The last unit of the
    * import writes the number. */
  val ImportingLayout: String = LayoutVersion.toString + "/importing"
  /** What the layout's row holds once a store that an import filled was left for the store it was filled from
    * (`StoreImport.retireImport`), for good: no binary reads the store as laid out, neither this one (`migrate` and
    * `initializeProjection` say that it was left, and for which store: the origin its import's row names) nor an
    * earlier one (to which it is a layout it does not know). Nothing writes the number again: the store is emptied. */
  val RetiredLayout: String = LayoutVersion.toString + "/retired"
  /** Whether a layout's row is of a store that was left, by this build or by one of another layout number: such a
    * store stays left for every build, which neither starts on it nor goes on with its import. */
  def retiredLayout(body: String): Boolean = body.matches("[0-9]{1,9}/retired")
  private val Numbered = "([0-9]{1,9})(/importing|/retired)?".r
  /** The number of the layout a layout's row is of, whatever state it tells besides; none of a row that no build of
    * this storage wrote. */
  def layoutNumber(body: String): Option[Int] = body match {
    case Numbered(number, _) => Some(number.toInt)
    case _ => None
  }
}

private[clickhouse] object Keys {
  private def digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)).map(b => f"${b & 255}%02x").mkString
  def revision(item: String, revision: Long): String = item + "/" + "%010d".formatLocal(java.util.Locale.ROOT, revision)
  def revisions(item: String): String = item + "/"
  /** The identity of a write: the user and the token of its principal and its request id, as one unambiguous text (a
    * JSON array), digested. [[WriteRow]] keeps the three as they are and is compared with them when it is read. */
  def write(principal: Principal, requestId: String): String =
    digest(Json.arr(Json.fromString(principal.userId), Json.fromString(principal.tokenId), Json.fromString(requestId)).noSpaces)
  /** `name` as the accounts compare a retained name: ASCII letters without case. */
  def folded(name: String): String = name.map(c => if (c >= 'A' && c <= 'Z') (c + ('a' - 'A')).toChar else c)
  def identity(name: String): String = digest(name)
}

/** A stored row that this code cannot read is a broken store invariant: `unavailable`, as PostgreSQL's adapter answers
  * a stored text outside the write envelope. Never a default. */
private[clickhouse] object Stored {
  def broken(what: String): Nothing = throw Fault("unavailable", "invalid stored " + what)
  def fields(text: String, what: String): JsonObject = parse(text).toOption.flatMap(_.asObject).getOrElse(broken(what))
  extension (fields: JsonObject) {
    def text(name: String, what: String): String = fields(name).flatMap(_.asString).getOrElse(broken(what))
    def whole(name: String, what: String): Long = fields(name).flatMap(_.asNumber).flatMap(_.toLong).getOrElse(broken(what))
    def instant(name: String, what: String): Instant = try Instant.parse(text(name, what)) catch { case _: java.time.format.DateTimeParseException => broken(what) }
  }
  def metadata(m: ItemMetadata): List[(String, Json)] = List("createdAt" -> Json.fromString(m.createdAt.toString), "createdBy" -> Json.fromString(m.createdBy),
    "modifiedAt" -> Json.fromString(m.modifiedAt.toString), "modifiedBy" -> Json.fromString(m.modifiedBy))
  def metadata(fields: JsonObject, what: String): ItemMetadata =
    ItemMetadata(fields.instant("createdAt", what), fields.text("createdBy", what), fields.instant("modifiedAt", what), fields.text("modifiedBy", what))
}

/** The current revision of an item. The body is one line of JSON (the revision's number and the item's metadata), a
  * line feed, and then the document's canonical text as it was accepted, which is never rewritten: a read parses the
  * text once, and nothing escapes it a second time. */
private[clickhouse] object ItemRow {
  import Stored.*
  private val What = "item"
  def row(item: StoredItem): Row = Row(HaystackKinds.Item, item.key.qualified,
    Json.fromFields(("revision" -> Json.fromLong(item.revision)) :: metadata(item.metadata)).noSpaces + "\n" + item.documentCanonical, Columns.empty)
  def stored(key: String, body: String): StoredItem = {
    val cut = body.indexOf('\n')
    if (cut < 0) broken(What)
    val head = fields(body.substring(0, cut), What)
    val text = body.substring(cut + 1)
    StoredItem(QualifiedId.decodeKey(key), head.whole("revision", What), DocumentCodec.decodeStored(text), text, metadata(head, What))
  }
  def stored(row: Row): StoredItem = stored(row.key, row.body)

  /** Some current items in key order, and whether more follow the last of them. */
  final case class Page(items: Vector[StoredItem], more: Boolean)
  /** The current items after the key `after` (`""`: from the first) in key order: at most `rows` of them, and as many
    * as weigh `bytes` at the most (always one). Two bounded reads of the unit's state, each a range of keys with a
    * limit: the items' weights ([[WeightRow]], `rows + 1` small rows), and then exactly the items that fit. For such
    * a read the server reads on from `after` in each part of the table and stops when it has the rows, whatever
    * follows (in whole granules: how much that is, the engine's table decides); no statement here names a table of
    * all items, which the server would read to its end. A document is up to 1 MiB, so a page is cut by what it
    * weighs and not by a number of rows: an answer stays below the engine's bound whatever the items hold, and a
    * store of small items is read in few statements. */
  def page(view: ReadView, after: String, rows: Int, bytes: Long): Page = {
    val beyond = Option.when(after.nonEmpty)(after)
    val listed = view.range(KeyRange(HaystackKinds.Weight, "", beyond, rows + 1, reverse = false))
    var weight = 0L
    val fitting = listed.take(rows).takeWhile { row => weight += row.columns.n1; weight <= bytes || weight == row.columns.n1 }
    val more = fitting.size < listed.size
    // One row more than the weights name where none follows them: an item after the last weight would be read here.
    val read = view.range(KeyRange(HaystackKinds.Item, "", beyond, fitting.size + (if (more) 0 else 1), reverse = false))
    // One commit writes an item's row and its weight. Rows that do not name the same items are a broken store, and
    // an item that a read by the weights would leave out is never passed over in silence.
    if (read.map(_.key) != fitting.map(_.key)) broken(What)
    Page(read.map(stored), more)
  }
  /** Every current item, page by page; the pages are of the unit's one state. */
  def all(view: ReadView, bytes: Long): Vector[StoredItem] = {
    val found = Vector.newBuilder[StoredItem]
    var after = ""
    var more = true
    while (more) {
      val read = page(view, after, WeightRow.PerRead, bytes)
      found ++= read.items
      read.items.lastOption.foreach(last => after = last.key.qualified)
      more = read.more
    }
    found.result()
  }
}

/** What an item's row weighs: for each item one small row under the item's key, written with the item's row, by which
  * a read of many items is cut into answers of a bounded size without the server reading a document to weigh it. */
private[clickhouse] object WeightRow {
  /** What a row costs in an answer beside its key and its body. */
  private val LineBytes = 128
  /** The weights one statement asks for at the most. A key is at most 6 145 characters of ASCII (two components of
    * 1 024 bytes, percent-encoded), so an answer of them stays under 50 MiB, and is 1.5 MiB for keys of 100 characters. */
  val PerRead = 8192
  private def utf8(text: String): Long = text.getBytes(UTF_8).length.toLong
  /** The key and the body of the item's row in UTF-8 and the rest of its line: at least half of what the row is in
    * an answer (the server escapes a body). */
  def of(item: Row): Long = utf8(item.key) + utf8(item.body) + LineBytes
  def row(item: Row): Row = Row(HaystackKinds.Weight, item.key, "", Columns("", "", of(item), 0L, 0L, Vector.empty, Vector.empty))
}

/** One revision of an item, without its text: what `history` lists, and what `revision` adds to the text. */
private[clickhouse] final case class RevisionRow(metadata: ItemMetadata, token: String) {
  def row(key: String): Row = Row(HaystackKinds.Revision, key, Json.fromFields(Stored.metadata(metadata) :+ ("token" -> Json.fromString(token))).noSpaces, Columns.empty)
}
private[clickhouse] object RevisionRow {
  import Stored.*
  private val What = "revision"
  def of(row: Row): RevisionRow = {
    val held = fields(row.body, What)
    RevisionRow(metadata(held, What), held.text("token", What))
  }
  /** The number of the revision a key names. */
  def number(key: String): Long = key.substring(key.lastIndexOf('/') + 1).toLongOption.getOrElse(broken(What))
  /** The revisions of an item, newest first, page by page at the unit's one state. */
  def newestFirst(view: ReadView, item: String): Vector[Row] = {
    val found = Vector.newBuilder[Row]
    var beyond = Option.empty[String]
    var more = true
    while (more) {
      val page = view.range(KeyRange(HaystackKinds.Revision, Keys.revisions(item), beyond, Page, reverse = true))
      found ++= page
      beyond = page.lastOption.map(_.key)
      more = page.size == Page
    }
    found.result()
  }
  private val Page = 1000
}

/** The recorded outcome of a write: its identity as it was given, the digest of its operation, and what the first
  * commit under the identity decided (the new revision with the item's metadata, or the final refusal). */
private[clickhouse] final case class WriteRow(user: String, token: String, request: String, format: String, digest: String, outcome: Either[Fault, CommitSuccess], at: Instant) {
  def row(key: String): Row = Row(HaystackKinds.Write, key, Json.obj("user" -> Json.fromString(user), "token" -> Json.fromString(token), "request" -> Json.fromString(request),
    "format" -> Json.fromString(format), "digest" -> Json.fromString(digest), "outcome" -> WriteRow.encode(outcome), "at" -> Json.fromString(at.toString)).noSpaces, Columns.empty)
}
private[clickhouse] object WriteRow {
  import Stored.*
  private val What = "replay"
  private val Committed = "committed"
  private def encode(outcome: Either[Fault, CommitSuccess]): Json = outcome.fold(
    refused => Json.obj("kind" -> Json.fromString(refused.code), "message" -> Json.fromString(refused.message), "currentRevision" -> refused.currentRevision.fold(Json.Null)(Json.fromLong)),
    done => Json.fromFields(("kind" -> Json.fromString(Committed)) :: ("revision" -> Json.fromLong(done.revision)) :: metadata(done.metadata)))
  private def decode(outcome: JsonObject): Either[Fault, CommitSuccess] = outcome.text("kind", What) match {
    case Committed => Right(CommitSuccess(outcome.whole("revision", What), metadata(outcome, What), replayed = false))
    case code => Left(Fault(code, outcome.text("message", What), outcome("currentRevision").filterNot(_.isNull).map(_.asNumber.flatMap(_.toLong).getOrElse(broken(What)))))
  }
  def of(row: Row): WriteRow = {
    val held = fields(row.body, What)
    WriteRow(held.text("user", What), held.text("token", What), held.text("request", What), held.text("format", What), held.text("digest", What),
      decode(held("outcome").flatMap(_.asObject).getOrElse(broken(What))), held.instant("at", What))
  }
}

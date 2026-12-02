package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, JsonUtf8Size}
import chronicle.api.{ContentView, SessionInfo}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, Found, KeyRange, Parameter, ReadView, Record, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** A job on a status page as the store's statement finds it: what its row costs the page and, where the statement
  * fetched it, the job. */
private[clickhouse] final case class ListedJob(id: String, cost: Long, job: Option[StoredJob])

/** What the reads of a session are made of (`SessionReads`): who may read a source, which view a read answers of, and
  * the statements of a description and of a status page. Each takes the view of the read's one unit, so that whether
  * the reader may read, the view and every value are of one state. */
private[clickhouse] object Reads {
  import ChronicleKinds.*
  /** Several keys and ranges in one statement (`ReadView.getAll`), answered also where the rows found measure more
    * than the engine answers in one such statement (a revision's row can be most of that by itself, [[StorageLimits]]):
    * then each key and each range is read by a statement of its own, as the engine asks of its caller. */
  def all(view: ReadView, keys: Vector[(String, String)], ranges: Vector[KeyRange] = Vector.empty): Found =
    try view.getAll(keys, ranges) catch { case _: AnswerTooLarge => Found(keys.map((kind, key) => view.get(kind, key)), ranges.map(view.range)) }
  private def noSession: Nothing = throw DomainError("not-found", "session not found")
  private def noView: Nothing = throw DomainError("not-found", "content view not found")

  /** The source `id` if `reader` may read it, with the indexing epoch of the unit's state: the source's row, the
    * reader's and the counter, three small rows in one statement, and nothing of any revision. `not-found`, "session
    * not found", for any other id and reader, which no read tells apart. Every read of a session begins here: what a
    * read asks of a revision (its extent, the cost of its description, its row) it asks afterwards.
    *
    * A reader may read a source while the reader is an enabled user, the source is not purged, and the reader is its
    * owner. A reader that shares a group with an enabled owner comes with groups (slice A5): until then nothing shares
    * a source, and its owner's row is the reader's. */
  def source(view: ReadView, reader: String, id: UUID): (StoredSource, Long) = {
    if (!Keys.fits(reader)) noSession
    val found = view.getAll(Vector(Src.name -> Src.key(id), User.name -> User.key(reader), Epoch.name -> IndexingKey), Nil).rows
    val readable = found(0).map(SrcRow.value).filter(source => !source.tombstone && source.owner == reader && found(1).map(UserRow.value).exists(_.enabled))
    (readable.getOrElse(noSession), found(2).map(EpochRow.value).getOrElse(Epochs.indexing(view)))
  }
  /** What a read of a session charges first, the session's view: the head revision, and the published generation with
    * its revision, which this store does not have before a publication (slice A3). */
  def viewCharge(source: StoredSource): Long = JsonUtf8Size(Json.obj("revision" -> Json.fromInt(source.head), "published" -> Json.Null, "indexed" -> Json.Null))
  /** The view a read answers of: the given one, or the default one, the head revision without a generation while
    * nothing is published. Refused as the port orders it: a revision below 1; then a generation, which is no published
    * generation of the session on a store that has published none. That the revision exists is [[extent]]'s and
    * [[revision]]'s. */
  def selected(source: StoredSource, selector: Option[ContentView]): ContentView = {
    val view = selector.getOrElse(ContentView(source.head, None))
    Check(view.revision > 0, "invalid", "content revision must be positive")
    if (view.generationId.nonEmpty) noView
    view
  }
  /** The revision of a view, its whole row, which holds the envelope: megabytes, at the most [[StorageLimits.rowBytes]].
    * It is fetched for a description alone, by its key, once the reader may read the source ([[source]]) and, in an
    * admitted read, once the description is charged ([[described]]). `not-found`, "content view not found", a revision
    * the source does not have. */
  def revision(view: ReadView, id: UUID, revision: Int): StoredRevision = view.get(Rev.name, RevRow.key(id, revision)).map(RevRow.value).getOrElse(noView)
  /** One row of a revision's typed columns, by a statement that answers nothing of the row's body. */
  private def columns[A](view: ReadView, id: UUID, revision: Int, selected: String, bound: Option[FiniteDuration])(decode: (String, Record) => A): A = {
    val key = RevRow.key(id, revision)
    view.select(SnapshotQuery(s"SELECT $selected FROM revs WHERE key = {of:String}", List(SnapshotTable("revs", Rev.name, key)), List("of" -> Parameter.Text(key)), bound))(decode(key, _))
      .headOption.getOrElse(noView)
  }
  /** What a page of a revision's content needs of the revision ([[RevisionExtent]]: its epoch, its segments and its
    * count of messages), from the typed columns of its row and without the row's body: what `messages`, `pageChunks`
    * and `locateMessage` read of a view's revision. `not-found`, "content view not found", a revision the source does
    * not have. `bound`: the statement's own time bound. */
  def extent(view: ReadView, id: UUID, revision: Int, bound: Option[FiniteDuration]): RevisionExtent =
    columns(view, id, revision, "s1 AS epoch, s2 AS segments, n1 AS messages", bound)((key, record) => RevRow.extent(key, record.text("epoch"), record.text("segments"), record.whole("messages")))
  /** What the stored members of a revision's description cost ([[RevRow.described]]), read without the revision's
    * body: an admitted read charges the description before it fetches it. `bound`: the statement's own time bound. */
  def described(view: ReadView, id: UUID, revision: Int, bound: Option[FiniteDuration]): Long = columns(view, id, revision, "n2 AS described", bound)((_, record) => record.whole("described"))
  def info(source: StoredSource, view: ContentView, revision: StoredRevision): SessionInfo = {
    val stored = revision.request
    SessionInfo(view, source.id, source.owner, source.head, None, stored.metadata, stored.source, stored.completion, stored.redacted)
  }

  /** A status page of the jobs of `owners`' sources: their count and the jobs from the `offset`-th on, at most
    * `limit`, in the order of their ids' texts, each with what its row costs; with the jobs themselves where `fetched`.
    * One statement, so the count and the page are of one reading of the owners' jobs. `bound`: its own time bound. */
  def jobs(view: ReadView, owners: List[String], offset: Int, limit: Int, fetched: Boolean, bound: Option[FiniteDuration]): (Int, Vector[ListedJob]) = {
    val table = SnapshotTable.under("jobs", JobBy.name, owners.map(owner => JobBy.prefix(owner)))
    // A job's id is the last component of its key, 36 characters.
    val page = s"SELECT key, ${if (fetched) "body" else "''"} AS body, n2 FROM jobs ORDER BY substring(key, -36) ASC LIMIT {limit:UInt64} OFFSET {offset:UInt64}"
    val rows = view.select(SnapshotQuery("SELECT toUInt8(0) AS part, '' AS id, '' AS body, toInt64(count()) AS number FROM jobs UNION ALL " +
      s"SELECT toUInt8(1) AS part, substring(key, -36) AS id, body, n2 AS number FROM ($page)", List(table),
      List("limit" -> Parameter.Whole(limit.toLong), "offset" -> Parameter.Whole(offset.toLong)), bound)) { record =>
      (record.whole("part"), record.text("id"), record.whole("number"), Option.when(fetched && record.whole("part") == 1L)(JobRows.value(JobBy, record.text("body"))))
    }
    val total = rows.collect { case (0L, _, number, _) => number } match {
      case Vector(count) if count.isValidInt => count.toInt
      case _ => throw DomainError("projection", "job projection missing")
    }
    total -> rows.collect { case (1L, id, cost, job) => ListedJob(id, cost, job) }.sortBy(_.id)
  }
}

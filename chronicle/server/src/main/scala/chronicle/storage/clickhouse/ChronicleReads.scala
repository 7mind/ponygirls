package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, JsonUtf8Size}
import chronicle.api.{ContentView, SessionInfo}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, Found, KeyRange, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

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

  /** The source `id` if `reader` may read it, with the indexing epoch of the unit's state and the rows of `more`, all
    * read in one statement; `not-found`, "session not found", for any other id and reader, which no read tells apart.
    *
    * A reader may read a source while the reader is an enabled user, the source is not purged, and the reader is its
    * owner. A reader that shares a group with an enabled owner comes with groups (slice A5): until then nothing shares
    * a source, and its owner's row is the reader's. */
  def source(view: ReadView, reader: String, id: UUID, more: Vector[(String, String)] = Vector.empty): (StoredSource, Long, Vector[Option[Row]]) = {
    if (!Keys.fits(reader)) noSession
    val own = Vector(Src.name -> Src.key(id), User.name -> User.key(reader), Epoch.name -> IndexingKey)
    // Where the rows of `more` are too large to come with the source's, they are read once the reader may read it.
    val (found, rest) = try { val rows = view.getAll(own ++ more, Nil).rows; (rows.take(own.size), () => rows.drop(own.size)) }
      catch { case _: AnswerTooLarge => (view.getAll(own, Nil).rows, () => more.map((kind, key) => view.get(kind, key))) }
    val readable = found(0).map(SrcRow.value).filter(source => !source.tombstone && source.owner == reader && found(1).map(UserRow.value).exists(_.enabled))
    (readable.getOrElse(noSession), found(2).map(EpochRow.value).getOrElse(Epochs.indexing(view)), rest())
  }
  /** What a read of a session charges first, the session's view: the head revision, and the published generation with
    * its revision, which this store does not have before a publication (slice A3). */
  def viewCharge(source: StoredSource): Long = JsonUtf8Size(Json.obj("revision" -> Json.fromInt(source.head), "published" -> Json.Null, "indexed" -> Json.Null))
  /** The view a read answers of: the given one, or the default one, the head revision without a generation while
    * nothing is published. Refused as the port orders it: a revision below 1; then a generation, which is no published
    * generation of the session on a store that has published none. That the revision exists is [[revision]]'s. */
  def selected(source: StoredSource, selector: Option[ContentView]): ContentView = {
    val view = selector.getOrElse(ContentView(source.head, None))
    Check(view.revision > 0, "invalid", "content revision must be positive")
    if (view.generationId.nonEmpty) noView
    view
  }
  /** The key of the revision a selector pins, for a read that asks it with the source; none for the default view,
    * whose revision the source tells, and for a selector the read refuses. */
  def pinned(id: UUID, selector: Option[ContentView]): Vector[(String, String)] = selector.filter(view => view.revision > 0 && view.generationId.isEmpty).map(view => Rev.name -> RevRow.key(id, view.revision)).toVector
  /** The revision of a view from its row; `not-found`, "content view not found", a revision the source does not have. */
  def revision(row: Option[Row]): StoredRevision = row.map(RevRow.value).getOrElse(noView)
  def revision(view: ReadView, id: UUID, revision: Int): StoredRevision = this.revision(view.get(Rev.name, RevRow.key(id, revision)))
  /** What the stored members of a revision's description cost ([[RevRow.described]]), read without the revision's
    * body: an admitted read charges the description before it fetches it. `bound`: the statement's own time bound. */
  def described(view: ReadView, id: UUID, revision: Int, bound: Option[FiniteDuration]): Long = {
    val key = RevRow.key(id, revision)
    view.select(SnapshotQuery("SELECT n2 AS described FROM revs WHERE key = {of:String}", List(SnapshotTable("revs", Rev.name, key)), List("of" -> Parameter.Text(key)), bound))(_.whole("described"))
      .headOption.getOrElse(noView)
  }
  def info(source: StoredSource, view: ContentView, revision: StoredRevision): SessionInfo = {
    val stored = revision.request
    SessionInfo(view, source.id, source.owner, source.head, None, stored.metadata, stored.source, stored.completion, stored.redacted)
  }
}

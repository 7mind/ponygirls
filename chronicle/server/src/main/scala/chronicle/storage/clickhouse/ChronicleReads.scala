package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, JsonUtf8Size}
import chronicle.api.{ContentView, SessionInfo}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, Found, KeyRange, Parameter, ReadView, Record, SnapshotQuery, SnapshotTable}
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

  /** The source `id` if `reader` may read it, with the indexing epoch of the unit's state: the source's row, the
    * reader's, the counter, the reader's preference and its first page of memberships in one statement, and nothing
    * of any revision. `not-found`, "session
    * not found", for any other id and reader, which no read tells apart. Every read of a session begins here: what a
    * read asks of a revision (its extent, the cost of its description, its row) it asks afterwards.
    *
    * A reader may read a source while the reader is an enabled user, the source is not purged, and the reader is its
    * owner or a member of a group shared with its enabled owner. An indexed view is governed by that owner's
    * preference, not the reader's. */
  def source(view: ReadView, reader: String, id: UUID, policy: ponygirls.auth.IndexingPolicy): (StoredSource, Long, Boolean) = {
    if (!Keys.fits(reader)) noSession
    val found = view.getAll(Vector(Src.name -> Src.key(id), User.name -> User.key(reader), Epoch.name -> IndexingKey, OwnerAccess.preference(reader)),
      Vector(OwnerAccess.firstGroups(reader)))
    val source = found.rows(0).map(SrcRow.value).filter(source => !source.tombstone && found.rows(1).map(UserRow.value).exists(_.enabled) &&
      OwnerAccess.canRead(view, reader, source.owner, found.ranges(0))).getOrElse(noSession)
    val indexing = if (source.owner == reader) OwnerAccess.indexing(found.rows(3), policy) else OwnerAccess.indexing(view, source.owner, policy)
    (source, found.rows(2).map(EpochRow.value).getOrElse(Epochs.indexing(view)), indexing.allowed)
  }
  /** Raw access is the same visibility rule without reading preferences, publication or indexing epochs. */
  def rawSource(view: ReadView, reader: String, id: UUID): StoredSource = {
    if (!Keys.fits(reader)) noSession
    val found = all(view, Vector(Src.name -> Src.key(id), User.name -> User.key(reader)), Vector(OwnerAccess.firstGroups(reader)))
    found.rows(0).map(SrcRow.value).filter(source => !source.tombstone && found.rows(1).map(UserRow.value).exists(_.enabled) &&
      OwnerAccess.canRead(view, reader, source.owner, found.ranges(0))).getOrElse(noSession)
  }
  /** What a session shows of its published generation: nothing while nothing is published or while its owner's
    * indexing is off (`allowed`). */
  def published(source: StoredSource, allowed: Boolean): Option[PublishedGeneration] = source.published.filter(_ => allowed)
  /** What a read of a session charges first, the session's view: the head revision, and the published generation with
    * its revision, both `null` while the session shows none ([[published]]). */
  def viewCharge(source: StoredSource, allowed: Boolean): Long = {
    val shown = published(source, allowed)
    JsonUtf8Size(Json.obj("revision" -> Json.fromInt(source.head), "published" -> shown.fold(Json.Null)(of => Json.fromString(of.generation.toString)),
      "indexed" -> shown.fold(Json.Null)(of => Json.fromInt(of.revision))))
  }
  /** The view a read answers of, with the row of its generation: the given view, or the default one, the published
    * generation with its revision or, while the session shows none, the head revision without a generation. Refused
    * as the port orders it: a revision below 1; a generation that is no published generation of this session and
    * this revision (one still staged is none: its row is not published); one that an explicit rebuild retired; one
    * that is not in a current format; any generation while the owner's indexing is off. The generation's row is one
    * read by its key. That the revision exists is [[extent]]'s and [[revision]]'s. */
  def selected(view: ReadView, source: StoredSource, selector: Option[ContentView], allowed: Boolean): (ContentView, Option[StoredGeneration]) = {
    val shown = published(source, allowed)
    val chosen = selector.getOrElse(ContentView(shown.fold(source.head)(_.revision), shown.map(_.generation)))
    Check(chosen.revision > 0, "invalid", "content revision must be positive")
    chosen -> chosen.generationId.map { id =>
      val generation = view.get(Gen.name, GenRow.key(source.id, id)).map(GenRow.value).filter(stored => stored.published && stored.revision == chosen.revision).getOrElse(noView)
      Check(!CohortRetirement.retired(view, generation), "indexed-view-retired", "indexed content view was retired by an explicit rebuild")
      Check(generation.current, "unavailable", "indexed content view is not in the current passage format")
      Check(allowed, "indexed-view-disabled", "indexing is off for this session")
      generation
    }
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
  /** The extents of several revisions of a source, by one statement over the typed columns of their rows: each
    * revision the source has. */
  def extents(view: ReadView, id: UUID, revisions: List[Int]): Map[Int, RevisionExtent] = if (revisions.isEmpty) Map.empty else {
    val keys = revisions.map(RevRow.key(id, _))
    view.select(SnapshotQuery("SELECT key, s1 AS epoch, s2 AS segments, n1 AS messages FROM revs WHERE position({of:String}, key) > 0", List(SnapshotTable("revs", Rev.name, keys.head, keys.tail)),
      List("of" -> Parameter.Text(keys.mkString(" "))))){ record =>
      val key = record.text("key")
      Stored.number(Rev, Stored.parts(Rev, key)(1), 10) -> RevRow.extent(key, record.text("epoch"), record.text("segments"), record.whole("messages"))
    }.toMap
  }
  def info(source: StoredSource, view: ContentView, revision: StoredRevision, allowed: Boolean): SessionInfo = {
    val stored = revision.request
    SessionInfo(view, source.id, source.owner, source.head, published(source, allowed).map(_.revision), stored.metadata, stored.source, stored.completion, stored.redacted)
  }
}

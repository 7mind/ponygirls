package chronicle.storage.mongodb

import chronicle.{Check, DomainError, JsonUtf8Size, ReadBudget}
import chronicle.api.{Chunk, ContentView, IngestRequest, SessionInfo}
import io.circe.Json
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import scala.concurrent.duration.FiniteDuration

/** What the reads of a session are made of (`SessionReads`): the unit of a read with the port's last step, who may
  * read a source, what a read charges first, and the view that a read answers of. Each takes the read's one unit, so
  * that whether the reader may read, the view and every value are of one state, which waits for no unit that writes.
  *
  * '''Numbers before values.''' Every charge of a read is made of stored numbers, or of numbers that a statement
  * computed, before the statement that fetches what was charged: a read whose charge is refused has fetched nothing
  * of the refused selection. A read without a budget skips the statements that only a charge needs.
  *
  * '''The deadline class.''' A read under an admitted budget gives every statement of its own the bound
  * [[ContentLimits.admittedStatement]], the reads of the reader's user and of the indexing epoch among them, the
  * epoch's second read too; the server ends a statement there, the unit fails `unit-too-long`, and the caller gets a
  * storage failure of the class `DeadlineExceeded`. A read without a budget runs under the store's bound of a
  * statement. */
private[mongodb] object Reads {
  def noSession: Nothing = throw DomainError("not-found", "session not found")
  def noView: Nothing = throw DomainError("not-found", "content view not found")

  /** A read's unit and, for a read that can return indexed content (`indexed`), the port's last step: the indexing
    * epoch read again in a second unit of that one statement, and the read refused `unavailable` when it is another
    * than the one of the state that the read answered of (an owner's indexing was switched meanwhile). Nothing of
    * this storage moves that epoch: an owner's choice is the account plane's. `within` is the time bound of each of
    * the two statements that read the epoch: the bound of the read's statements ([[bound]]). */
  def answered[A](storage: StorageUnits, indexed: Boolean, within: Option[FiniteDuration])(work: ReadUnit => A): A = {
    val (answer, epoch) = storage.reading(unit => (work(unit), Option.when(indexed)(Epochs.indexing(unit, within))))
    epoch.foreach(read => Check(storage.reading(Epochs.indexing(_, within)) == read, "unavailable", "indexing policy changed during read; retry the request"))
    answer
  }
  /** [[answered]] for a read without a budget: its two statements that read the epoch run under the store's bound of
    * a statement. */
  def answered[A](storage: StorageUnits, indexed: Boolean)(work: ReadUnit => A): A = answered(storage, indexed, None)(work)
  /** The time bound of a statement of a read under `budget`: an admitted read's is ended after
    * [[ContentLimits.admittedStatement]]; a read without a budget has none of its own. */
  def bound(storage: StorageUnits, budget: ReadBudget): Option[FiniteDuration] = budget match {
    case ReadBudget.Unrestricted => None
    case _ => Some(storage.limits.content.admittedStatement)
  }
  /** What a derived count costs a read: the JSON `{name: value}`. */
  def count(name: String, value: Int): Long = JsonUtf8Size(Json.obj(name -> Json.fromInt(value)))
  /** A page of the chunks of the view's generation, at the ordinals from `offset`, at most `limit`, with what it
    * charges and the count of the generation's chunks ([[PublicationPorts.chunkPage]]): the fetch runs once the read
    * has charged. A view without a generation has no chunks and charges nothing. */
  def chunkPage(unit: ReadUnit, generation: Option[ViewedGeneration], offset: Int, limit: Int, within: Option[FiniteDuration]): (Long, Int, () => List[Chunk]) =
    generation.fold((0L, 0, () => List.empty[Chunk]))(viewed => PublicationPorts.chunkPage(unit, viewed, offset, limit, within))

  /** What a session shows of its published generation: nothing while nothing is published or while its owner's
    * indexing is off. */
  def published(source: StoredSource, indexing: Indexing): Option[PublishedGeneration] = source.published.filter(_ => indexing.allowed)
  /** What a read of a session charges first, the session's view, a derived value: the head revision, and the
    * published generation with its revision, both `null` while the session shows none ([[published]]). */
  def viewCharge(source: StoredSource, indexing: Indexing): Long = {
    val shown = published(source, indexing)
    JsonUtf8Size(Json.obj("revision" -> Json.fromInt(source.head), "published" -> shown.fold(Json.Null)(of => Json.fromString(of.generation.toString)),
      "indexed" -> shown.fold(Json.Null)(of => Json.fromInt(of.revision))))
  }
  /** A session as the view `view` shows it: the view, the source's owner and head, the revision of its published
    * generation as the session shows it, and the description of the view's revision, whose stored request is
    * `described`. */
  def info(source: StoredSource, view: ContentView, described: IngestRequest, indexing: Indexing): SessionInfo =
    SessionInfo(view, source.id, source.owner, source.head, published(source, indexing).map(_.revision), described.metadata, described.source, described.completion, described.redacted)

  /** The source and the view of a read of a session that takes a selector, with the view's generation, in the port's
    * order: whether the reader may read the source ([[Sources.readable]]), `not-found`, "session not found",
    * otherwise and before anything is charged; the session's view charged; the view refused ([[Views.selected]]).
    * What the read then needs of the view's revision it asks afterwards: its extent ([[paged]]) or its document. */
  def viewed(unit: ReadUnit, ownerIndexing: String => Indexing, reader: String, id: UUID, selector: Option[ContentView], budget: ReadBudget, within: Option[FiniteDuration]): (StoredSource, ContentView, Option[ViewedGeneration], Indexing) = {
    val source = Sources.readable(unit, reader, id, within).getOrElse(noSession)
    val indexing = ownerIndexing(source.owner)
    budget.admit(viewCharge(source, indexing))
    val (selected, generation) = Views.selected(unit, source, selector, indexing, within)
    (source, selected, generation, indexing)
  }
  /** [[viewed]], with the extent of the view's revision: what a page of its content needs of it, by a statement that
    * answers nothing of the revision's envelope. `not-found`, "content view not found", a revision that the source
    * does not have. */
  def paged(unit: ReadUnit, ownerIndexing: String => Indexing, reader: String, id: UUID, selector: Option[ContentView], budget: ReadBudget, within: Option[FiniteDuration]): (StoredSource, ContentView, Option[ViewedGeneration], RevisionExtent) = {
    val (source, selected, generation, _) = viewed(unit, ownerIndexing, reader, id, selector, budget, within)
    (source, selected, generation, Content.extent(unit, id, selected.revision, within).getOrElse(noView))
  }
}

/** The view that a read of a session answers of (`SessionReads`, ''Views''). */
private[mongodb] object Views {
  /** The given view, or the session's default one: the published generation with its revision or, while the session
    * shows none ([[Reads.published]]), the head revision without a generation; with the generation that the view
    * names. Refused as the port orders it: `invalid` a revision below 1; then what the publications refuse of a
    * generation ([[PublicationPorts.forView]]: one that is no published generation of this source and this revision,
    * a retired one, one that is not in a current format); then `indexed-view-disabled` any generation while the
    * owner's indexing is off. That the view's revision exists is asked afterwards, of the revision. The read of the
    * generation travels under `within`, as the other statements of its read. */
  def selected(unit: ReadUnit, source: StoredSource, selector: Option[ContentView], indexing: Indexing, within: Option[FiniteDuration]): (ContentView, Option[ViewedGeneration]) = {
    val shown = Reads.published(source, indexing)
    val chosen = selector.getOrElse(ContentView(shown.fold(source.head)(_.revision), shown.map(_.generation)))
    Check(chosen.revision > 0, "invalid", "content revision must be positive")
    chosen -> chosen.generationId.map { generation =>
      val viewed = PublicationPorts.forView(unit, source.id, generation, chosen.revision, within)
      Check(indexing.allowed, "indexed-view-disabled", "indexing is off for this session")
      viewed
    }
  }
}

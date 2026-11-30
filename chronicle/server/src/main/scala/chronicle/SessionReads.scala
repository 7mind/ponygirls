package chronicle

import chronicle.api.*
import java.util.UUID

/** What the archive answers a reader: one session (its description, messages, chunks, passages, Find, the context of a
  * message and where a message stands) and the indexing jobs of the sessions the reader may read. The port that
  * `Application` takes. It gathers the three narrower read traits, which keep their own statements, adapters and
  * contracts, because one object answers them all from the same state and by the same rule of views. Every read
  * guarantees, whatever its backend:
  *
  *  - '''One state.''' Whether the reader may read the session, which view is read and every value returned come from
  *    one state of the store: no write is half in the answer. `statuses` counts and lists in one state.
  *  - '''Visibility.''' A reader may read a session while the reader and the session's owner are enabled users, the
  *    reader is the owner or shares a group with the owner, and the source is not purged. Any other id is answered
  *    `not-found`, "session not found", with nothing charged: an id that names no session and an id the reader may not
  *    read are the same answer, and no read tells them apart. What a read refuses of its own arguments before it asks
  *    the store (a page's bounds, the length of a message id) is `invalid` whatever the id.
  *  - '''Views.''' A session is read through a [[chronicle.api.ContentView]]: a revision of the source and, for indexed
  *    content, the generation published of that revision. Without a selector a read takes the session's ''default
  *    view'': the published generation with its revision or, while nothing is published or the owner's indexing is off,
  *    the head revision without a generation. A read given a view (a pin) answers of exactly that view, which it
  *    returns as it was given, or refuses: it never answers of another view, whatever the head and the publication have
  *    become since. It refuses, in this order: `invalid` a revision below 1; `not-found`, "content view not found", a
  *    generation that is not a published generation of this session and this revision (one still staged is none);
  *    `indexed-view-retired` a generation that an explicit rebuild retired; `unavailable` a generation that is not in
  *    the current passage format; `indexed-view-disabled` any generation while the owner's indexing is off; `not-found`,
  *    "content view not found", a revision the source does not have. A view without a generation stays readable as long
  *    as its revision exists.
  *  - '''Indexing choices.''' A read that can return indexed content (`session`, `readSession` and `statuses` always; any
  *    other unless it is given a view without a generation) fails `unavailable`, "indexing policy changed during read;
  *    retry the request", and returns nothing, when an owner's indexing was switched off or on between the state it
  *    read and its return: any owner's, not only the owner of what it read. A choice that leaves an owner's indexing
  *    as it was fails no read. The check is the read's last step, not a fence on the delivery of its answer.
  *  - '''Budget.''' A read that takes a [[ReadBudget]] keeps that type's guarantees: what it selects is charged before
  *    any of it leaves the store, and a read whose charge is refused fails `read-budget` and returns nothing. Each read
  *    states its charges in their order. A selected row costs [[ReadBudget.bytes]] of the JSON object named for it; a
  *    derived value costs [[JsonUtf8Size]] of the JSON named for it. A read of a session that takes a budget charges
  *    first ''the session's view'', a derived value: `{"revision","published","indexed"}`, the head revision, the
  *    published generation and its revision (both `null` while nothing is published or the owner's indexing is off).
  *
  * A failure of the store itself is a [[StorageFailure]]; an inconsistency of what it holds is `projection` or `internal`. */
trait SessionReads extends PassageReader with MessageSearchReader with ContextReader {
  /** The session as its default view shows it: the view, the owner, the head revision, the revision of the published
    * generation (None while nothing is published or the owner's indexing is off), and the metadata, source identity,
    * completion and redaction mark of the view's revision. Charges nothing. */
  def session(reader: String,id: UUID): SessionInfo
  /** [[session]] for the view `selector` gives, the default view without one, with the first page of that view's
    * chunks (`pageChunks` from 0, at most 100). Charges: the session's view; then, in one charge, the row
    * `{"owner","revision","indexed","metadata","source","completion","redacted"}` of the description, the rows of the
    * chunks and, for a view with a generation, the count of its chunks, as `pageChunks` charges them. */
  def readSession(reader: String,id: UUID,selector: Option[ContentView],budget: ReadBudget): SessionResult
  final def readSession(reader: String,id: UUID,selector: Option[ContentView]): SessionResult = readSession(reader,id,selector,ReadBudget.unrestricted)
  /** A page of the messages of the view's revision: the messages at the positions from `offset` on, in the order of
    * their positions (dense from 0), at most `limit` of them and no further than the longest run whose rows together
    * cost at most [[SessionReads.messagePageBytes]], but never fewer than one while there is one. So a page from a
    * position past the last is empty, and a message above the bound is a page of its own. `total` is the count of the
    * revision's messages and `offset` the caller's, who reads on from `offset` plus the count of the page. The bounds
    * are those of a content page (Check.contentPage: `offset` from 0, `limit` 1 to 100), anything else `invalid`.
    * Charges: the session's view; then, in one charge, the derived `{"message_count"}` and the rows `{"value"}` of the
    * page's messages, each the stored message. A row costs the same in the page's bound and in the budget. */
  def messages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget): MessagesResult
  final def messages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView]): MessagesResult = messages(reader,id,offset,limit,selector,ReadBudget.unrestricted)
  /** A page of the chunks of the view's generation: the chunks at the ordinals `offset` to `offset+limit-1`, in the
    * order of their ordinals (dense from 0, the order their publication gave them); `total` is the count of the
    * generation's chunks. A view without a generation has no chunks: an empty page and a `total` of 0. The bounds are
    * those of a content page, as for `messages`. Charges: the session's view; then, in one charge, the rows `{"value"}`
    * of the page's chunks, each the stored chunk, and, for a view with a generation, the derived `{"count"}`. */
  def pageChunks(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView],budget: ReadBudget): ChunksResult
  final def pageChunks(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView]): ChunksResult = pageChunks(reader,id,offset,limit,selector,ReadBudget.unrestricted)
  /** Where the message `messageId` stands in the revision of the view `selector`: its position and the count of the
    * revision's messages. `not-found`, "message not found", when the revision has no message of that id; `invalid` an
    * id that is empty or longer than 256 characters. Charges nothing. */
  def locateMessage(reader: String,id: UUID,selector: ContentView,messageId: String): MessageLocation
  /** A page of the indexing jobs of the sessions `reader` may read, of every revision and profile: `limit` jobs from
    * the `offset`-th in the order of their ids (as unsigned bytes, which is the order of the ids' texts); `total` is
    * the count of all of them. The bounds are those of a page (Check.page: `offset` 0 to 100000, `limit` 1 to 100),
    * anything else `invalid`. A job is shown as the store keeps it, but a Running job whose attempt its owner's
    * indexing no longer admits (the indexing is off, or was switched off and on again since the claim, so that it is
    * on in another indexing epoch than the claim's) as the parking of that attempt would leave it: Queued, the
    * attempt not counted, without progress counts. A choice that switches nothing leaves the job shown as it is kept.
    * Charges, in one charge: the derived `{"count"}` and the rows of the page's jobs,
    * `{"id","session_id","revision","state","attempts","error","failure_stage","completed_windows","total_windows"}`. */
  def statuses(reader: String,offset: Int,limit: Int,budget: ReadBudget): StatusResult
  final def statuses(reader: String,offset: Int,limit: Int): StatusResult = statuses(reader,offset,limit,ReadBudget.unrestricted)
}
object SessionReads {
  /** The most a message page's rows cost together when it holds more than one message: a page of 100 messages each
    * bounded only by its request would otherwise hold gigabytes. */
  val messagePageBytes: Long = 64L*1024*1024
}

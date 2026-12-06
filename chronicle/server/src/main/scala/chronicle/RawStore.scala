package chronicle

import chronicle.api.*
import java.util.UUID

/** A revision's raw files: what a collector sent of one revision of a source, kept as it was ingested. A revision has
  * its files in the order of the ingest, numbered from 0, each with a path, the SHA-256 of its content and its
  * content: a text, whose bytes are those of its UTF-8 form. The port answers them whole (`raw`, the read of `GetRaw`)
  * and, to a browser session, in byte windows (`manifest`, `pin`, `window`: the reads of a raw download). HTTP, the
  * ranges of a request, how many downloads run at once and the pace of their windows are the caller's
  * ([[RawStream]]); this port is what a store answers and guarantees, whatever its backend:
  *
  *  - '''Only reads.''' No call changes the store, and the store keeps nothing of a call: nothing of a pin, and
  *    nothing between two windows. A call that failed may be made again.
  *  - '''One state.''' Whether the reader may read the source, which revision is its head, whether the revision read
  *    is there and what its files are (their paths, digests and sizes) come from one state of the store, the call's:
  *    no write is half in an answer, and an answer names the revision whose files it holds. For the three calls that
  *    judge a session, what the judgement reads of the store is of that state too (''The session'').
  *  - '''A revision's files never change.''' While a source id and a revision name files they name the same ones, with
  *    the same bytes: a later revision (an append, a replacement) leaves the earlier ones as they are, and a purged
  *    source has no revision and takes none again. So the bytes a call answers are those of the revision of its
  *    state whenever the store reads them: a store may read them in several steps after that state, and then answers
  *    them exactly or fails.
  *  - '''Visibility.''' [[SessionReads]]' rule, of the call's state: a reader reads the raw files of a source while
  *    the reader and the source's owner are enabled users, the reader is the owner or shares a group with the owner,
  *    and the source is not purged. Any other id is `not-found`, "session not found": an id that names no source and
  *    one the reader may not read are the same answer. A revision that the source does not have is then `not-found`,
  *    "content view not found", and a file that the revision does not have `not-found`, "raw file not found".
  *  - '''Raw, not indexed.''' A revision's raw files are read whatever is published of it and whether its owner's
  *    indexing is on or off: no call reads indexed content, and none fails for an indexing choice ([[SessionReads]],
  *    ''Indexing choices''). No call takes a [[ReadBudget]]: nothing is charged, and what bounds an answer is stated
  *    here (''The raw read bound'', ''The size of a window''). No call asks the run authority
  *    ([[RunAuthorization]]): these are no reads of an MCP run.
  *  - '''The session.''' `manifest`, `pin` and `window` are the reads of a browser session. Each is given the
  *    judgement of that session (`judged`) and runs it first, in the call's own unit of work, on that unit's view of
  *    the accounts: what the judgement reads through the view and what the call reads of the source are read in one
  *    unit, of one state of the store. What the judgement throws is the call's answer, and the call has then read
  *    nothing of the source: a reader whose session is not live is answered the judgement's refusal whatever the id,
  *    for an id it may not read too. A judgement that returns has accepted the session for this call alone: the next
  *    call judges again. `raw` judges no session: its caller resolved the reader's credential, and the store judges
  *    the visibility alone.
  *  - '''The raw read bound.''' `raw` answers a revision whose files together are at most the raw read bound
  *    (Config.maxRawReadBytes, in bytes). A larger one is refused `too-large`, with both sizes in its text, before a
  *    byte of it is read.
  *  - '''The size of a window.''' A pin states the size of a window in which its store serves the pinned file
  *    ([[RawStore.Pin.windowBytes]], at least 1). A caller asks windows of at most that many bytes, and a store may
  *    refuse a larger one. The size is the store's own: what one answer of it may hold and what one window costs it;
  *    no caller chooses it.
  *
  * '''Failures of the store.''' A failure of the store itself is a [[StorageFailure]] of its class; every call only
  * reads, so nothing has changed after any of them. A store may bound how long the unit of a call lasts
  * ([[StorageFailureClass.DeadlineExceeded]]). How much one answer holds is bounded by the size of a window and by
  * the raw read bound, which are refusals of this port and no failures of the store. A window that meets an
  * inconsistency of what the store holds of its file (segments that do not join, a file that ends before its size)
  * fails `internal`; of `raw` the port says nothing for such a revision: a store answers what it holds. */
trait RawStore {
  /** The raw files of revision `revision` of the source, whole and in their order, with that revision; without a
    * revision, those of the head of the call's state. Refused, in this order: by the visibility; `invalid`, "content
    * revision must be positive", a revision below 1; `not-found` a revision the source does not have; `too-large` by
    * the raw read bound. */
  def raw(reader: String,id: UUID,revision: Option[Int]): RawResult
  /** What the files of revision `revision` are (without a revision: of the head of the call's state), in their order:
    * each file's number, path, SHA-256 (lower-case hexadecimal) and size in bytes, with the revision they are of. It
    * answers no content. `reader`: the user of the session that `judged` judges. Refused, in this order: by the
    * judgement; by the visibility; `not-found` a revision the source does not have, one below 1 among them. */
  def manifest(reader: String,judged: AccountReading => Unit,id: UUID,revision: Option[Int]): RawManifest
  /** The pin of file `file` of revision `revision`: what the file is, as `manifest` gives it, and the size of a
    * window of it. Refused, in this order: by the judgement; by the visibility; `not-found` a revision the source
    * does not have; `not-found`, "raw file not found", a file the revision does not have. */
  def pin(reader: String,judged: AccountReading => Unit,id: UUID,revision: Int,file: Int): RawStore.Pin
  /** The bytes `[from,until)` of the pinned file, `0<=from<until<=pin.file.bytes`: exactly `until-from` bytes, those
    * at these positions of the file's content in UTF-8, or the call fails. It never answers fewer, more or other
    * bytes. A window may begin and end inside a character. The windows of a pin read one file of one revision,
    * whatever the head has become since, in any order and of any sizes up to the pin's: those that cover the file in
    * order concatenate to its content as `raw` answers it.
    *
    * Each window is a call of its own. It judges the session and the visibility again, of its own state, and the
    * pinned revision, which must be there as it was pinned: so a sign-out, a disabling of the reader or of the owner,
    * a revoked sharing and a purge refuse the first window whose state they are in, and the caller's download ends
    * short of its length. Refused, in this order: a pin that another store answered, which is a fault of the caller
    * (an IllegalArgumentException, before the unit); by the judgement; by the visibility; `not-found`, "content view
    * not found", a pinned revision that is no longer there as it was pinned; `internal` a window that is not within
    * the file, or one larger than the pin's size on a store that refuses it. */
  def window(reader: String,judged: AccountReading => Unit,pin: RawStore.Pin,from: Long,until: Long): Array[Byte]
}

object RawStore {
  /** One file of one revision as a `pin` found it: what the windows of a download read. It is the pin of the store
    * that answered it and good for that store's `window` alone. It holds nothing in the store: it is never released,
    * and its windows may stop after any one. */
  trait Pin {
    /** The source. */
    def id: UUID
    def revision: Int
    /** What the file is, as the manifest of the pin's revision gives it. */
    def file: RawFileInfo
    /** The size of a window in which the pin's store serves this file ([[RawStore]], ''The size of a window''). */
    def windowBytes: Int
  }
}

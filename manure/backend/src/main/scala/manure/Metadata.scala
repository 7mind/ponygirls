package manure

import cats.effect.IO

/** Caller-owned unit of work, including projection/outbox work. No IO effects may escape the callback: `body` is
  * synchronous and runs once, under the validated root lease, which a store's wiring holds as an exclusion of the
  * process or shares among units ([[Gate]], `RootDirectories`).
  *
  * '''Units that may write take effect one after another.''' Each reads, from its first call on, what the ones
  * before it left, so a quota sum and a session count are of the state the unit writes to, and a one-time grant is
  * redeemed once; or one of them fails `conflict-with-writer` and nothing of it exists. How a store brings that about
  * is its own: an order of locks is said of a store that excludes by locks ([[PostgresMetadata]]).
  *
  * The search index of the artifacts is part of the same store: `put` and `delete` keep it in step inside the
  * unit, and [[SearchStore]] is how queries, the indexing worker and start-up reach it.
  *
  * '''Failures of the store.''' A unit of work fails with what `body` threw, and then nothing of it exists. A store
  * may bound how long one unit lasts, the file work inside it included, and how much one unit changes, and it may
  * fail a unit because another writer committed first: `unit-too-long`, `unit-too-large` and `conflict-with-writer`
  * (`ponygirls.storage.StorageFailure`), after each of which nothing of the unit exists. Any other failure of the
  * store leaves the outcome unknown, the whole unit or nothing; `outcome-unknown` is the code of a store that knows
  * it could not tell. No caller makes a failed unit again in place: a request is answered `503` with `Retry-After`,
  * at every route, the account plane's included, and whichever of its units failed (a file route opens its file in
  * its last unit and answers when that has ended, so that unit's failure is its answer too); a finish that finds
  * its artifact `publishing` and whose recovery the store fails is answered so as well, and not with a conflict; an
  * operation of several units is left in the state its crash window defines, a pass of the sweeper ends, a start
  * ends with one line that carries the failure's code.
  */
trait Metadata:
  /** Upload receipts that can be cleared in the unit that publishes an artifact. None means no bound. */
  def uploadReceiptCapacity: Option[Long] = None
  /** A unit of work that may write: `body` runs once, over a view that reads and writes. */
  def transaction[A](body: MetadataTxn => A): IO[A]
  /** A unit of work that only reads: `body` runs once, over a view that has no call that writes. It sees what units
    * of work that ended wrote and nothing of any other; each call answers from one state; a store may answer every
    * call of the unit from one state and need not; where the store can, the unit waits for no unit that writes. It
    * leaves nothing behind, so after any failure it may be run again.
    *
    * Every store says what its unit that only reads is. One that ran `body` as a unit that may write would keep
    * every sentence above and put each reader behind the writers, which is the cost this entry exists to remove: so
    * the port gives no body of its own, and a store or a double that has none does not compile.
    */
  def read[A](body: MetadataReads => A): IO[A]
  /** Background work (restart-robustness spec §5: the sweeper) through the background admission; without one, here.
    * Where the store has one capacity for its units that write, a request waits behind no more of the background
    * work than its units in progress: one step of the sweeper. */
  def background: Metadata = this
/** What a unit of work of [[Metadata]] reads: the view of a unit that only reads, and the reading half of
  * [[MetadataTxn]]. No call here writes. */
trait MetadataReads:
  def accounts: AuthReads
  def artifact(id: String): Option[Artifact]
  /** The stored artifacts after `after`, whole, in the order of the ids, at most `limit`; fewer than `limit` only
    * when none follows. */
  def artifacts(after: Option[String], limit: Int): Vector[Artifact]
  /** The ids of the stored artifacts after `after`, in the order of the ids, at most `limit`; fewer than `limit`
    * only when none follows. For a caller that needs the ids and nothing else of the artifacts (the cleaner): a
    * store reads no manifest for it. */
  def ids(after: Option[String], limit: Int): Vector[String]
  /** The ids that may be due: ids in the order of the ids, after `after`, at most `limit`, among them every artifact
    * whose expiry is at or before `now` and every artifact in `uploading`, as the store holds them when the call
    * reads. A store may answer more, up to every id. Fewer than `limit` are answered only when no id that has to be
    * answered follows the last one. The caller judges each artifact again, in a unit of its own and by its own
    * clock: an id answered needlessly costs that unit and nothing else. A pass deletes what was due when its page
    * was read and still is when its unit judges it. The unit judges an upload's idleness by its own clock, also for
    * an upload that received a chunk after its page was read: such an upload is kept while it has not been idle for
    * the idle time since that chunk, and deleted in that pass when it has. What becomes due during a pass (an expiry
    * that passes after the page) is deleted by that pass or by the next, by the store's choice: a store that answers
    * every id has it judged in that pass, one that answers only what may be due answers it at the next. It is
    * refused to every reader from its expiry on either way, whatever the sweeper has done. */
  def due(after: Option[String], limit: Int, now: Double): Vector[String]
  def catalogue(selection: CataloguePolicy.Selection): Vector[Artifact]
  def externalPassword(id: String): Option[ExternalPasswordSecret]
  def reservation: Long
  def sessions(user: Option[String]): Long
  def receipts(id: String, path: String): Vector[Receipt]
  def uploadReceipts(a: Artifact): Vector[Receipt] = a.manifest.filterNot(_.directory).flatMap(e => receipts(a.id,e.path))
  def receiptCount(a: Artifact): Long = uploadReceipts(a).size.toLong
  def oneTime(hash: String): Option[OneTimeGrant]
  def content(hash: String): Option[ContentGrant]
  /** What the store keeps of the artifact's values beside them ([[Editing]]); none for an artifact that was never
    * opened for editing, and for an unknown id. */
  def editing(id: String): Option[Editing]
  /** Every key of the artifact with its value, in the order of the keys (unsigned UTF-8 bytes); none for an unknown
    * id. At most `Limits.maxValueKeys` keys and `Limits.maxValuesBytes` bytes, which the writer keeps. */
  def values(id: String): Vector[ValueEntry]
  /** The edits of the artifact whose revision is below `before` (every edit without it), the newest first, at most
    * `limit`, which is positive; fewer than `limit` only when none is older. */
  def edits(id: String, before: Option[Long], limit: Int): Vector[Edit]
/** The view of a unit of work of [[Metadata]] that may write: what [[MetadataReads]] reads, and every call that
  * writes. */
trait MetadataTxn extends MetadataReads:
  def accounts: AuthTxn
  /** Stores the artifact in the place of the one with its id and, in this unit of work, projects it into the search
    * index ([[SearchProjection.put]]): the artifact and its projection take effect together or not at all, and no
    * unit of work of [[SearchStore]] sees one without the other. A ready artifact becomes the head of its source
    * under the version of this content; an artifact in any other state is hidden from every query. */
  def put(artifact: Artifact): Unit
  /** Deletes the artifact with its receipts, grants, recoverable password, values, edits and search snapshots and, in
    * this unit of work, hides it from every query ([[SearchProjection.remove]]); nothing, and `false`, for an unknown
    * id. The values and the edits of one artifact are bounded by the limits (`Limits.maxValueKeys`,
    * `Limits.maxEdits`), so they leave in the unit that removes the artifact.
    *
    * '''In parts.''' A store may bound how much one unit of work changes (`unit-too-large`), and the grants and the
    * snapshots of one artifact grow under no limit of the configuration. So a store may remove a part and answer
    * `true`: more is left, something was removed, and the caller asks again in a later unit. A part removes grants
    * of the artifact; or, once it has hidden the artifact from every query, snapshots, which no hit can name any
    * more. The artifact, with all that is left of it, is removed in the unit in which the answer is `false`: until
    * then it is stored and served by its id. PostgreSQL removes everything in one unit and answers `false`. */
  def delete(id: String): Boolean
  def putExternalPassword(id: String, password: Option[ExternalPasswordSecret]): Unit
  /** Stores what the store keeps of a stored artifact's values beside them, in the place of what it had. */
  def putEditing(editing: Editing): Unit
  /** Applies one edit of a stored artifact: keeps it as the edit of its revision, removes the keys it removes and
    * sets the keys it sets. The caller has judged the limits on the values as the unit read them and stores the
    * artifact's [[Editing]] with this revision in the same unit; a revision that the artifact already has is refused. */
  def putEdit(edit: Edit): Unit
  def putReceipt(receipt: Receipt): Unit
  def deleteReceipt(id: String, path: String, offset: Long): Unit
  /** Removes the receipts of the artifact, in the unit that marks it ready. The caller has checked
    * [[Metadata.uploadReceiptCapacity]] where the store declares one. */
  def clearReceipts(id: String): Unit
  def putOneTime(grant: OneTimeGrant): Unit
  def putContent(grant: ContentGrant): Unit
  def deleteContent(hash: String): Unit
  def trimContent(id: String, max: Int, newestHash: String): Unit
  /** Removes the grants of the artifact, of both kinds. In parts, as [[delete]] says: `true` when a part was removed
    * and more is left, for the caller to ask again in a later unit. */
  def revokeArtifact(id: String): Boolean
  /** Removes the grants the credential made, of both kinds. In parts, as [[delete]] says. A unit of work that ends a
    * credential ends it whatever this answers: from the end of that unit no grant the credential made is honoured,
    * removed or not, since every use of such a grant asks for the credential again. */
  def revokeCredential(user: String, token: String): Boolean
  /** Removes the grants whose expiry is at or before `now`. In parts, as [[delete]] says; the caller asks again
    * with the `now` of its first call, so that what it removes is what was due then. */
  def sweepGrants(now: Double): Boolean

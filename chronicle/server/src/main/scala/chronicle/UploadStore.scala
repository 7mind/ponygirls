package chronicle

import chronicle.api.*
import java.util.UUID

/** Part uploads (append-only ingest spec §4): how a collector brings a source's next revision in parts, where
  * [[SessionArchive.ingest]] takes it whole. A collector declares the whole revision (`open`), sends its raw lines and
  * messages part by part (`appendPart`) and makes it the source's head (`commit`). The rules of the protocol that need
  * nothing a store keeps are [[Uploads]]', the same for every store; this port is what a store keeps and guarantees.
  *
  * An ''intent'' is one request id of an owner for one source (`requestId` and `source` of a declaration). An
  * ''attempt'' is one try of an intent: Open from its `open`, then Committed, Aborted, Expired or Failed, and what it
  * became it stays. An attempt is ''live'' while it is Open and its lease has not ended.
  *
  * '''Units.''' Each operation is one atomic unit of work: what it changes takes effect together or not at all, and
  * is durable when the operation returns. An operation that is refused leaves the store as it was, with the two
  * exceptions of ''Recorded refusals''. The operations on the attempts of one source and an `ingest` of that source
  * take effect one after the other, each deciding on what the ones before it left; so do a part, a commit, an abort
  * or a status of an attempt and a purge of its source (''Purge''). A store that cannot make the later of two such
  * units wait fails it with the store's `conflict-with-writer`, and nothing of it exists. Every operation is
  * recognised when it is made again (`open` by its intent, a part by its ordinal and digest, `commit` by its receipt;
  * `status` and `abort` are the same made twice), so a caller repeats an operation whose answer it did not get.
  *
  * '''Owners.''' Every operation is its owner's: one for an owner that is not enabled is refused `unauthorized`; an
  * attempt of another owner, one the store does not keep and one it has forgotten are the same answer, `not-found`.
  * An `open` that starts an attempt, and a `commit`, are admitted by their owner's target profile, as an `ingest` of
  * the owner is ([[SessionArchive.ingest]]): the target must be a registered profile (`unavailable` otherwise), and,
  * while the owner's indexing is on, one that this deployment executes (`unavailable` otherwise). An owner whose
  * indexing is off is admitted under a registered target that the deployment does not execute: the revision is
  * stored and its job queued under that retained target.
  *
  * '''One live attempt of a source, a bounded number of an owner.''' A source has at most one live attempt, and an
  * owner at most `UploadPolicy.liveAttemptsPerOwner` of them, at every moment: an `open` that would start a second
  * one of its source (an attempt of another intent is live there), or one more of its owner than the bound, is refused
  * `upload-busy`. An attempt stops counting when it ends or when its lease ends, whichever comes first.
  *
  * '''A declaration.''' What a declaration may hold is what its check passes (Uploads.declared), and a store keeps
  * every declaration that passes: none is refused, or fails the store, for what it holds. Its display strings
  * (title, producer, project, the git fields, model, tags) are any scalar Unicode, a U+0000 too, as those of a direct
  * ingest are. A store keeps a declaration in the form a direct ingest stores those strings (Uploads.stored, the one
  * projection of both: a U+0000 as six characters, a backslash and `u0000`), so the committed revision reads as the
  * ingest of the same session reads ([[SessionArchive.ingest]]). Declarations are compared in that form: two that
  * differ only where one has a U+0000 and the other the six characters stored for it are the same declaration. (A
  * direct ingest binds its request id to the request as it was sent, and tells those two apart.)
  *
  * '''An intent is bound to its declaration.''' The first `open` of an intent binds it to the declaration, whole and
  * as it is stored (''A declaration''): an `open` that names the intent with any other declaration is refused
  * `conflict`, for as long as the store keeps an attempt of the intent or the receipt of its commit (''What is
  * kept''). An `open` with the intent's own declaration answers the Committed attempt, with its receipt, once the
  * intent is committed; else the intent's live attempt, with what it has received, while it has one; else it starts
  * a new attempt of the intent. The request ids of a source are one name space for uploads and `ingest`: an `open`
  * under a request id that an `ingest` of the source committed, and an `ingest` under one that an upload committed,
  * are refused `conflict`.
  *
  * '''A new attempt.''' Started only when the source is not purged (`gone`), `expectedRevision` is the source's head
  * revision (0 for a source without one: `conflict` otherwise) and the head is not the largest revision a source can
  * have (`too-large`). With a `base` the attempt appends to the head, which must then be the base: a revision that
  * the store keeps as the lines of one raw file, with the declared path, whose raw has the base's digest and size and
  * whose messages have its count and chain (`base-mismatch` otherwise, and no attempt is started). Without a base the
  * attempt replaces the head's content. Its lease begins at the open.
  *
  * '''Parts.''' `appendPart` takes the attempt's next part: the one whose `ordinal` is the number of parts received.
  *  - ''Checked on its own first'' (Uploads.received), before the attempt is read: its digest, whole lines that are
  *    each a JSON value, scalar Unicode, every message's own fields, no message id twice, a record within the record
  *    limit, more than one record only in a body within the ordinary part size (`invalid`, `record-too-large`,
  *    `too-large`).
  *  - ''Idempotent by ordinal and digest.'' A part whose ordinal was received before changes nothing, the lease
  *    neither: it answers the attempt's state when its `sha256` is that of the part received under the ordinal, and
  *    is refused `conflict` when it is another. An ordinal beyond the next is refused `conflict`.
  *  - ''Within the revision's limits'' (Uploads.admitted): the parts of an attempt, and with the base the raw bytes,
  *    the messages and the records of the revision (`too-large`).
  *  - ''Message ids are unique in the revision.'' A part that brings a message id which the base or an earlier part
  *    of the attempt holds is refused `invalid`. A `parentId` that neither the revision so far nor the part brings,
  *    as a message id or as the `id` or `uuid` of a raw record, waits for a later part to bring it.
  *  - ''Whole or not at all.'' An accepted part adds its raw lines and its messages after what the attempt holds,
  *    records its digest under its ordinal and renews the lease, together. A refused part leaves nothing of itself.
  *
  * '''The lease.''' An attempt's lease ends `UploadPolicy.ttl` after the store's clock at its `open`, and again that
  * long after the store's clock at each part it accepts. The store's clock alone decides: `expiresInSeconds` is the
  * store's reading of what is left, in whole seconds rounded up, and a caller's clock decides nothing. An attempt
  * whose lease has ended is not live for any operation, whether or not anything has recorded it Expired yet: it holds
  * neither its source nor a place among its owner's attempts, it takes no part and it does not commit. It is recorded
  * Expired by the next operation of its own, by an `open` that starts an attempt of its source, by an `ingest` that
  * stores a revision of its source, or by the store's maintenance, whichever comes first. ''A part renews the lease
  * or is refused whole'': it is accepted only if the lease has not ended when the part takes effect, however long the
  * part took; one that finds the lease ended by then is refused `upload-expired` and leaves nothing of itself, the
  * attempt as it was. So a part never makes an attempt count again for its owner after an `open` could have found
  * its lease ended. A `commit` judges the lease when it reads the attempt.
  *
  * '''The commit is the only visibility point.''' Before it nothing of an attempt can be read: no read of a session
  * or of raw files, no search, no claim and no `ingest` finds a message, a raw byte or a job of it, and a source that
  * the attempt would create does not exist. What an attempt received and never commits is never read. The commit
  * compares what the parts brought with the declaration (Uploads.mismatches: the raw's digest and size, the messages'
  * count and chain, every `parentId` resolved, every `recordIndex` below the record count) and then makes the
  * revision the source's head ''by the head switch of [[SessionArchive.ingest]], in the same atomic unit'': the head
  * moves from `expectedRevision` to the next revision (`conflict` when it is no longer there, `gone` for a purged
  * source); the revision reads as the `ingest` of the same content reads, its raw the base's followed by the parts'
  * and its messages likewise, under the declaration's metadata; the unfinished jobs of older revisions end superseded
  * and the head's job is queued by the rule of an ingest's switch (Jobs.successorOrder); the receipt is stored under
  * the intent; the attempt is Committed. All of it or none, for every reader at once. A `commit` of a Committed
  * attempt answers its receipt and changes nothing. Whether the revision continues the head for an incremental
  * publication ([[SessionArchive.publicationParent]]) is the declaration's: with a base it does, as the `ingest` of
  * content that extends the head does; without one it does not, whatever its content.
  *
  * '''Recorded refusals.''' Two refusals change the attempt, and the change is durable when the refusal is answered.
  * An operation of an attempt (`status`, `appendPart`, `commit`, `abort`) that reads it Open with its lease ended
  * records it Expired: `appendPart` and `commit` then answer `upload-expired`, `status` and `abort` the Expired
  * state. A `commit` whose parts differ from the declaration records the attempt Failed with the failure
  * `content-mismatch` and answers that code (and `too-large`, recorded alike, for an attempt declared at the largest
  * revision, which only an earlier release can have opened). Every other refusal leaves the attempt as it was: an
  * Open one stays Open and takes the corrected operation.
  *
  * '''Ended attempts.''' A part or a commit of an attempt that is not Open is refused: `upload-expired` for an
  * Expired one, `gone` for one that a purge ended, `conflict` for any other. `abort` ends an Open attempt Aborted;
  * of an attempt that has ended it changes nothing and answers the state it has (a Committed one with its receipt).
  *
  * '''`ingest` of the same source.''' While a source has a live attempt, `ingest` on it is refused `upload-busy`
  * ([[SessionArchive.ingest]]). An attempt whose lease has ended does not hold its source: the `ingest` that then
  * stores a revision records it Expired.
  *
  * '''Purge.''' From the moment a purge of a source has taken effect, no attempt of that source is started and no
  * part or commit of one takes effect. An `open` that would start an attempt is refused `gone`, as an `ingest` of
  * the source is, except while a live attempt holds the source (the end of this paragraph). The attempt that is
  * Open when the purge takes effect ends in the purge's unit, Aborted with the failure Uploads.purged, and answers
  * that state; a part or a commit of it that is in flight takes effect before the purge, or is refused. What a part
  * and a commit are refused with follows the attempt's phase first, as before the purge (''Ended attempts''): `gone`
  * for the attempt that the purge ended, `conflict` for one that its client had aborted or whose commit had failed,
  * `upload-expired` for an Expired one. What an upload committed before the purge is purged with the source, and its
  * attempt answers as before: its receipt to a `commit`, its Committed state to `status` and to an `open` of its
  * intent. An attempt that an `open` started beside the purge, neither unit finding the other's work, may be left
  * Open (PostgreSQL, where an `open` and a purge exclude nothing of each other; a store that orders every two units
  * has no such attempt, and the in-memory archive, whose units all run under its one lock, has none). A part of it
  * is refused `gone`. Its commit compares what it holds with the declaration first, as every commit does: it is
  * refused `content-mismatch` and recorded Failed, unless the attempt holds the whole declared content, when it is
  * refused `gone` and the attempt stays Open, to end with its lease. While that attempt is live, an `open` and an
  * `ingest` of the source find it before they find the purge, and are answered as they are beside a live attempt
  * before a purge: an `open` of its intent with the attempt's state, another intent's `open` and an `ingest` with
  * `upload-busy` (''One live attempt of a source'', ''`ingest` of the same source''). Once it is not live, because
  * it ended or its lease did, they are refused `gone`, an `open` of its intent too.
  *
  * '''The epochs.''' No operation of this port advances the security or the indexing epoch ([[AccessEpochs]]): a
  * commit is new content, as an ingest is, and neither the end of an attempt nor the removal of what it received is
  * a change that the epochs count.
  *
  * '''What is kept.''' What an ended attempt received and no revision holds is removed by the store's maintenance at
  * the latest ([[StorageMaintenance.sweepUploads]]). A store may remove it earlier (PostgreSQL does when a later
  * writer of the source needs its place: an `ingest`, a new attempt that appends to the same head); nothing reads it
  * meanwhile, and nothing that this port answers tells when it went. A Committed attempt is kept, as its receipt is.
  * An attempt that ended otherwise is forgotten, with the binding of its intent when it was the intent's last, once
  * it is older than Uploads.retention and what it received is removed: `not-found` from then on, also for an
  * operation that was under way when it was forgotten.
  *
  * A failure of the store itself is a [[StorageFailure]]: the unit took effect whole or not at all. */
trait UploadStore {
  /** The limits the store's operations enforce, which every state it answers carries (UploadPolicy.limits of the
    * configuration the store was opened with). No unit of work. */
  def limits: UploadLimits
  /** Opens `open`'s intent for `owner` (''An intent is bound to its declaration'', ''A new attempt''): the state of
    * the intent's Committed, live or new attempt. The declaration is checked on its own first (Uploads.declared:
    * `invalid`, `too-large`), and is kept and compared in its stored form from then on (''A declaration''). */
  def open(owner: String,open: UploadOpen): UploadState
  /** The attempt's state, read by the store's clock: an Open one whose lease has ended is recorded and answered
    * Expired (''Recorded refusals''). */
  def status(owner: String,id: UUID): UploadState
  /** Takes the attempt's next part, or recognises one it has (''Parts'', ''The lease''). `bodyBytes`: the size of the
    * part's encoded body as the caller received it, by which a part of more than one record is bounded. Answers the
    * attempt's state after it. */
  def appendPart(owner: String,id: UUID,part: UploadPart,bodyBytes: Long): UploadState
  /** Makes the attempt's revision its source's head (''The commit is the only visibility point''), or answers the
    * receipt of an attempt that is Committed. */
  def commit(owner: String,id: UUID): IngestReceipt
  /** Ends an Open attempt Aborted; answers the state of the attempt (''Ended attempts''). */
  def abort(owner: String,id: UUID): UploadState
}

package ponygirls.retrieval

import java.time.Instant
import scala.concurrent.duration.*

/** One claim of an indexing job: what to embed (`sourceId`, `version`, `chunks` in order, for `profile`) and the fences
  * that keep it current: the source's `epoch`, the job's `fence` and `run`, and the `preferenceEpoch` of the owners'
  * indexing preferences. `attempt` counts the claims of the job, this one included. */
final case class WorkClaim(jobId: String,sourceId: String,version: String,epoch: Long,fence: Long,run: String,profile: String,chunks: List[InputChunk],attempt: Int,preferenceEpoch: Long = 0L)

/** What is left to do of sources that a caller projects again as it holds them ([[RetrievalReads.outstanding]]).
  * `projection`: the ids of the sources that `put` would change or refuse. `attribution`: the ids of the sources whose
  * publication `backfillPublishedOwners` would ask the owners of. */
final case class Outstanding(projection: Set[String],attribution: Set[String])

/** The calls of [[RetrievalUnit]] that write nothing: what a unit of work that only reads may make of the index of one
  * namespace. [[RetrievalUnit]]'s Scaladoc is the contract of every call here too: scope, account-controlled indexing,
  * what keeps a claim current, order and refusals. Each call answers from one state of the index: every other unit of
  * work took effect in it as a whole or not at all, and every one that had ended when the call began did; in a unit
  * that also writes, what that unit wrote before the call is part of the state. (`outstanding` gives less on a store
  * whose unit of work reads each statement at a state of its own: its Scaladoc says what.) */
trait RetrievalReads {
  /** Stored layout of this view (T4.md). */
  def layout: RetrievalLayout = RetrievalLayout.Direct
  /** Enabled accounts of this namespace; exclusive seek at the previous page's last row (T2 E4). */
  def admissionAccounts(after: Option[String],limit: Int): AdmissionPage[String] =
    throw RetrievalError.unavailable(UnavailableReason.AdmissionReadbackNotImplemented)
  /** All stored group edges, including edges of disabled accounts (T2 E4). */
  def admissionMemberships(after: Option[AdmissionEdge],limit: Int): AdmissionPage[AdmissionEdge] =
    throw RetrievalError.unavailable(UnavailableReason.AdmissionReadbackNotImplemented)
  /** Current creation/purge fence; this and the following probes are maintenance calls, not admission. */
  def incarnation(id: String): Incarnation = throw RetrievalError.unavailable(UnavailableReason.ManifestNotImplemented)
  /** Current installation and metadata fence, even if not admitted. */
  def manifestHead(id: String): Option[ManifestHead] = throw RetrievalError.unavailable(UnavailableReason.ManifestNotImplemented)
  /** Recover the persisted append/seal checkpoint and the current receipt, if any. */
  def stageStatus(token: StageToken): StageStatus = throw RetrievalError.unavailable(UnavailableReason.ManifestNotImplemented)
  /** Persisted namespace-wide collection cursor, including during purge. */
  def collectionCheckpoint: Long = throw RetrievalError.unavailable(UnavailableReason.ManifestNotImplemented)
  /** Read the Manifest namespace's collection backlog in the store's own units of work,
    * without taking a guard or changing the queue or cursor. */
  def collectionBacklog: CollectionBacklog = throw RetrievalError.unavailable(UnavailableReason.CollectionBacklogNotImplemented)
  /** Seek the actual installed heads in unsigned UTF-8 order, including hidden and empty heads. */
  def manifestRecords(after: Option[String],limit: Int): List[ManifestRecord] =
    throw RetrievalError.unavailable(UnavailableReason.ManifestNotImplemented)
  /** Independently digest actual stored pieces of the still-current pin, in a bounded logical range. */
  def manifestPieces(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] =
    throw RetrievalError.unavailable(UnavailableReason.ManifestNotImplemented)

  /** Export one complete logical page of the exact current held pin, not a serving or admission query.
    * The verifier sees the actual held header inside the read view. Positive count is bounded by the adapter;
    * `(0,0)` is only for a verified zero-piece vector publication. Missing current payload is incomplete,
    * not a short page; a replaced pin or a head with no held vectors conflicts. */
  def publishedVectors(id: String,pin: ManifestPin,first: Int,count: Int,deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
    throw RetrievalError.unavailable(UnavailableReason.RestoreNotImplemented)

  /** The vectors accepted for chunks `firstOrdinal` until `firstOrdinal + count` of the current claim's job, by this
    * claim or an earlier one; None unless every one of them was accepted. */
  def accepted(claim: WorkClaim,firstOrdinal: Int,count: Int): Option[List[List[Double]]]
  /** Passes while the claim is current, else fails `stale-claim`: the worker's last check before it sends chunks to
    * the embedding endpoint. */
  def requireCurrent(claim: WorkClaim): Unit
  /** One page of the query's results, the count and `pending`, all of one state of the index. A source is found once,
    * by its best chunk; hits are ordered by score, then source id. `limit` at least 1, `offset` at least 0, at most
    * [[RetrievalUnit.MaxQueryLength]] UTF-16 code units of query text and [[RetrievalUnit.MaxFilters]] filter leaves, `now` within
    * [[EpochSeconds]]' bounds, else `invalid`.
    *
    * Lexical searches the heads in scope. [[lexical.LexicalRule.compileWeb]] compiles the original query text;
    * [[lexical.LexicalRule.evaluate]] on a chunk's ordered lexical segments decides both its match and its checked,
    * nonnegative Long credit (exactly representable as a Double). Compare complete analyzed terms by exact UTF-8
    * bytes, never by clipped terms or a digest alone. Stored NUL separates words. A phrase fits one stream of
    * one segment. Only zero-length text lists every chunk at zero; a nonempty query without an effective clause
    * matches nothing. A purely negative effective clause matches exactly the chunks where none of its forbidden atoms
    * matches, including termless chunks; that clause earns zero credit. No chunk means no match. Return the
    * highest-credit chunk per source, ties by lowest projection ordinal, sorted by descending score then source key. `total` counts all matching sources before
    * paging ([[CountScope.ExactMatches]]), `pending` is zero, `rankingLimit` is absent, hits carry the head version.
    *
    * Semantic and hybrid require the active profile and `vector`, the embedding of the original query text in
    * that profile's space. Search the eligible publications under that profile. The vector leg ranks by ascending
    * cosine distance and admits up to a window of nearest sources, one nearest chunk per source; an approximate
    * index may miss candidates. Semantic ignores the lexical plan. Hybrid adds up to a window of highest-credit matching
    * chunks of the publications using the same plan, strictly positive credit only. A typed minus is never a veto
    * on the vector leg. Union by chunk, compute exact lexical credit (zero for a nonmatch) and distance on the union,
    * and number each rank from one: credit descending, distance ascending. Break ties at every leg cut and rank by
    * (source key, projection ordinal), compared separately. Hybrid scores are binary64: the lexical reciprocal
    * `1d/(60+lr)` for positive credit or zero otherwise, plus the vector reciprocal `1d/(60+vr)`. Semantic alone
    * scores `1d-distance`. Keep the best chunk per source (lowest ordinal on ties) and sort by descending score
    * then source key. `total` counts sources in the candidate union before paging ([[CountScope.CandidateWindow]],
    * `rankingLimit` its bound); `offset` is below `rankingLimit`. `pending` counts scoped heads still awaiting a
    * publication of their version under the profile. Hits carry their publication's own chunk, version, id, profile
    * and embedding space, never a relabeled head. NUL in any search text is `invalid`; malformed surrogate code units
    * separate lexical words. A semantic mode's profile and vector checks precede the NUL refusal.
    *
    * '''A query that gives id prefixes without `among`''' ([[RetrievalQuery.under]]). The prefixes are a hint and never a filter of
    * their own. When they hold every source in the query's scope, the query answers exactly what the same query
    * without them answers, on every store: the same hits, count and `pending`. When they do not, it answers what the
    * query without them would answer if some of the sources in its scope that lie under none of the prefixes were not
    * in the index: which of them, all, some or none, is the store's and is not specified; a source in its scope under
    * one of the prefixes is never left out, and no source outside its scope is ever found. A store may read only
    * what lies under the prefixes (ClickHouse, where they fit its statement) or ignore them (the in-memory index,
    * PostgreSQL). At most [[IdPrefixes.Max]] prefixes, each of at most as many bytes as a source id has
    * ([[RetrievalChecks.MaxSourceIdBytes]]): more, or a longer one, is no [[IdPrefixes]]. */
  def search(query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage
  /** T3: retain the selected page and evidence from one ranking execution, without reading bodies.
    * Neither these refs nor membership refs authorize delivery: see T3.md for pinned consumption. */
  def rank(request: RankRequest,vector: Option[List[Double]]): Ranked
  /** T3: fold the complete scoped membership in this unit; append only accumulates read results. */
  def members[A](request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A
  /** Delivery eligibility, not textual membership: the source must be in scope now, but need not have a chunk or
    * match the query's words. In an account-controlled index, lexical also requires that each owner of the head
    * allows indexing; semantic or hybrid requires a publication under the profile whose owners each allow it.
    * `invalid` for a `now` outside [[EpochSeconds]]'
    * bounds and for an id beyond the bound of a source id ([[RetrievalUnit]], "The bound of a source id"), here and
    * for a hit. The query's id prefixes ([[RetrievalQuery.under]]) take no part, here and for a hit: the answer is
    * that of the same query without them, whether the source lies under them or not. */
  def visible(query: RetrievalQuery,id: String): Boolean
  /** As `visible` for the hit's source and, in an account-controlled index, for the hit itself: the head (lexical) or
    * the publication (semantic, hybrid) still is the version and the publication the hit names. For the delivery of a
    * hit read in an earlier unit of work. */
  def visible(query: RetrievalQuery,hit: RetrievalHit): Boolean
  /** For a caller that projects again everything it holds, as a service does at its start: which of `sources` the
    * index does not hold as `put` would leave them, and which have a publication to attribute. The caller then calls
    * `put` (or `putAll`) and `backfillPublishedOwners` for these alone, in the unit of work that asked; for every
    * other one of `sources` neither call would change anything, so a caller that leaves them out leaves the index as
    * the calls for all of them would.
    *
    * `projection`: the ids of the sources that `put` would change or refuse in the state this call answers from. For
    * a source that is not among them, `put(source)` in that state leaves everything the index holds as it is: the
    * head with its version, its chunks, attributes, audience, eligibility, archive flag, expiry and owners, every
    * job, and the currency of every claim. A source that `put` would refuse (`invalid`, `conflict`) is among them,
    * and so is one the index does not hold: a refusal is `put`'s to raise, not this call's. The bound of a source
    * id ([[RetrievalChecks.MaxSourceIdBytes]]) is one of `put`'s refusals meant here: a source whose id is beyond
    * it is named in `projection` and never in `attribution`, nothing is raised for it, and the store is asked
    * nothing about it.
    * `attribution`: in an account-controlled index, the ids of the sources that have a publication without owners:
    * those for which `backfillPublishedOwners` calls `ownersForVersion`. Empty in an index without account control.
    *
    * Each of `sources` is asked for by itself, as if it were the only one projected, and its id is given once, else
    * `invalid`. The call takes no query, and so no id prefixes: it reads the sources it is given.
    *
    * '''One state, and where it is not.''' On a store whose units of work are snapshots or run one at a time (the
    * in-memory index, ClickHouse) the answer is from one state, as every call here. On a store whose unit of work
    * reads each statement at a state of its own (PostgreSQL) the answer for a source is from one state only while
    * no other unit of work writes that source: for a source that one writes while the call runs, the parts of the
    * answer may be from before and from after that write. A caller there asks only while nothing else writes the
    * sources it asks about. What the answer costs is each store's own: reads of many sources at a time (the
    * in-memory index, ClickHouse) or statements for each source (PostgreSQL). */
  def outstanding(sources: Seq[SourceProjection]): Outstanding
  /** A bounded page of raw attribute values and distinct-source counts; selection, admission charge and
    * delivery share the unit's snapshot. See `shared/retrieval-core/T2.md` for the order, budgets and scope. */
  def values(query: ValuesQuery): List[ValueCount]
  /** One bounded selection across all facet fields; admit the combined row charge before delivering any field. */
  def facets(query: FacetsQuery): List[FacetValueCount]
}
/** The retrieval index of one namespace inside one unit of work of its caller, whatever stores it. An index has at most
  * one profile (embedding space and corpus policy); without one it serves lexical queries only.
  *
  * '''Unit of work.''' Every call takes part in the unit of work the view was obtained in and is atomic with the rest of
  * it: what the unit writes (the caller's own authoritative data in the same store, projections, their indexing jobs,
  * accepted vectors, a publication) becomes visible and durable together when the unit ends, or not at all, and no
  * other unit sees a part of it. The view is synchronous and is not used after its unit. A refusal is a
  * [[RetrievalError]] with one of the codes below. After a call failed, by a refusal or otherwise, the unit is to be
  * abandoned: what a caller that continues it keeps of the failed call is unspecified, except for `publish`, which
  * leaves nothing.
  *
  * '''The store's own failures.''' Apart from its refusals a unit can fail by the store itself. A store may bound how
  * long one unit lasts and how much one unit changes: a unit beyond a bound fails `unit-too-long` or `unit-too-large`
  * and nothing of it exists. A store may fail a unit because another writer committed first, `conflict-with-writer`:
  * nothing of it exists and it may be run again. Any other failure of the store leaves the outcome unknown, the whole
  * unit or nothing; a store that knows it could not learn the outcome says `outcome-unknown`. These four codes are the
  * stores' common vocabulary (`ponygirls.storage.StorageFailureClass`); they are no [[RetrievalError]].
  *
  * '''Units that only read.''' [[RetrievalReads]] holds the calls that write nothing: `accepted`, `requireCurrent`,
  * `search`, `rank`, `members`, both `visible`, `outstanding`, `values` and `facets`. A unit of work that makes no other call only reads; an index offers such units an
  * entry of their own (`RetrievalStore.read`, [[MemoryRetrieval.read]]), whose view is [[RetrievalReads]] alone.
  *
  * '''Lexical identity.''' The first data of a namespace binds [[lexical.LexicalRule.id]] independently of its
  * embedding profile. Compare the stored identity on reads and writes, including on an already-open handle. A
  * different identity, or existing data without its identity, is `config`: do not serve or mix lexical generations.
  *
  * '''Sources.''' A namespace holds one source per id. A source has a head (the version last projected: its chunks,
  * attributes, audience, eligibility, archive flag, expiry and owners) and at most one publication (the vectors of one
  * version under one profile). A version names one content: projecting a version again with other chunks is a
  * `conflict`. Content includes the ordered raw lexical segments that differ from the default (one segment equal to the
  * body), boundaries included, independent of the body and provenance. Their combined UTF-16 length per chunk is at most Int.MaxValue.
  * Ids, versions, chunk ids, chunk text and segments, attribute values and audience labels are opaque: any Unicode
  * text that can be encoded as UTF-8, NUL included, is kept as written; other text is `invalid`.
  *
  * '''The bound of a source id.''' The UTF-8 form of a source's id has at most [[RetrievalChecks.MaxSourceIdBytes]]
  * bytes (8 192: bytes, not characters). A longer text is no id of the port, on every store: a call that looks a
  * source up or writes one by an id refuses a longer one as `invalid`, before it reads or writes anything by it:
  * `put` and `putAll` (the projection's id), `describe`, `remove`, `purge`, `purgeAll`, both `visible` (the hit's id), and
  * every call with a claim, `fail` among them (the claim's source). That holds also where the call does nothing for
  * an id the index does not hold. Where a call does not look at the id, it does not measure it either, as it does not
  * ask whether it can be encoded: `backfillPublishedOwners` in an index without account control does nothing
  * whatever the id, and `visible` for a semantic or hybrid query in an account-controlled index without a profile is
  * false whatever the id. `outstanding` raises nothing for such an id and names its source as one that `put` would
  * refuse. A store need not be able to hold every id within the bound: a unit that gives it one it cannot hold
  * fails by the store itself and never as `invalid` (PostgreSQL: an id beyond about 2 000 bytes whose base64url form
  * does not compress; `shared/retrieval-postgres/README.md`).
  *
  * '''Scope.''' A source is in a query's scope when it is eligible, not archived unless the query includes archived
  * sources, not expired at the query's own `now` (compared exactly, no rounding: [[EpochSeconds]] bounds the digits
  * of an expiry and of `now`), passes the query's admission and every filter, and belongs to `among` when present.
  * Principal admission uses the audience; reader admission uses live enablement and group membership, independently
  * of the audience and indexing preference. See `shared/retrieval-core/T2.md`. Scope is applied before every
  * candidate limit, count and `pending`; a vector leg under `among` is exact.
  *
  * '''Account-controlled indexing.''' An index may be bound to the indexing preferences of the accounts that own
  * sources. Then a head is found by words, counted as `pending` and claimed only while it has owners and each of them
  * allows indexing, and a publication is found only while the version it was built from has owners and each of them
  * allows it: the owners of the head do not decide for an earlier version's publication, nor the reverse. A
  * preference changes nothing that is stored: what was indexed is kept and found again when the preference returns. A
  * head projected while one of its owners refuses is kept but not indexed ("parked"): once every owner allows, it is
  * found by words as it was written and its job is claimed; the chunks of the head before it are not found under its
  * version meanwhile. An account-controlled index reads what an index without account control wrote as heads and
  * publications without owners, hidden until they are attributed (`put`, `backfillPublishedOwners`). The reverse is
  * not supported: an index without account control removes the owners of what it projects and does not know parked
  * heads.
  *
  * '''Jobs and claims.''' With a profile, each head has one indexing job. `claim` gives a job to one worker for a lease,
  * measured on the store's clock. At most one claim of a job is current at any time. A claim stops being current when
  * its lease ends, when the job is claimed again, published or returned by `fail`, when its source is projected in
  * another version or for another profile, removed, purged, no longer eligible or expired, and, in an
  * account-controlled index, when an owner's preference changes, even if it changes back. Every call with a claim
  * that is not current fails `stale-claim` (`fail` returns None) and writes nothing: a stale worker can neither add
  * vectors nor publish. Vectors accepted for a job survive its later claims. There is no exactly-once promise for the
  * embedding calls a worker makes between units of work.
  *
  * '''Order.''' Equal scores are ordered by source id, and the due job of the first source by id is claimed first; ids
  * are compared by unsigned byte order of the unpadded base64url form of their UTF-8 bytes in ordinary reads and
  * claims. T3 rank and membership use the request's explicit namespace order.
  *
  * '''Refusals.''' `config`: a namespace's lexical identity differs, or is missing for existing data.
  * `invalid`: an argument outside its bounds, or a search text containing NUL. `conflict`: a version or an accepted vector reused with
  * other content. `stale-claim`: a claim that is not current. `incomplete-generation`: a publication with chunks that
  * have no vector. `unavailable`: no profile for the mode or the claim ([[UnavailableReason.NotConfigured]] for a
  * query), or no query vector ([[UnavailableReason.EmbeddingFailed]]); never a fallback to another mode.
  * See T3.md for ranking and membership's incomplete-window, deadline and capacity refusals. */
trait RetrievalUnit extends RetrievalReads {
  /** Explicitly open a fresh incarnation against an absent fence and live caller authority (T4.md). */
  def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation
  /** Begin or recover a stage. Does not create an incarnation or a readable head. */
  def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken
  /** Append one bounded leaf, or replay an identical append. */
  def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress
  /** Freeze and verify at most one bounded page; only a final seal can be installed. */
  def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress
  /** Switch the head and publication within the caller's unit, returning its exact install pin. */
  def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin
  /** Begin a separate held import after authorizing the exact source-to-target mapping under the guard. */
  def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority],proof: HeldProof): RestoreToken =
    throw RetrievalError.unavailable(UnavailableReason.RestoreNotImplemented)
  /** Append one bounded leaf under the original held binding and live proof. */
  def restorePart(token: RestoreToken,part: RestorePart)(authority: => Option[ManifestAuthority],proof: HeldProof): StageProgress =
    throw RetrievalError.unavailable(UnavailableReason.RestoreNotImplemented)
  /** Check one flattened range and advance the same bounded T4 seal under the restore guard. */
  def sealRestore(token: RestoreToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority],proof: HeldProof): SealProgress =
    throw RetrievalError.unavailable(UnavailableReason.RestoreNotImplemented)
  /** Switch an exactly sealed restore attempt, not new embeddings. Recheck the proof, incarnation, authority,
    * target CAS, epochs, eligibility, prepared metadata and seal; positive consent and executable current vector
    * profile are not write prerequisites. A still-current receipt replays without a switch or metadata rollback. */
  def restore(token: RestoreToken)(authority: => Option[ManifestAuthority],proof: HeldProof): ManifestPin =
    throw RetrievalError.unavailable(UnavailableReason.RestoreNotImplemented)
  /** CAS prepared metadata against both the installation and metadata fences, without copying its payload. */
  def describeManifest(id: String,expected: ManifestHead,description: ManifestDescription): Unit
  /** Prepare a metadata header for an installation or refresh, before the joint switch. */
  def beginDescription(spec: DescriptionSpec): DescriptionToken
  /** Append one bounded page of ordered raw pairs; return the next expected offset. */
  def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int
  /** CAS a prepared refresh root without reading its pairs; install roots are consumed only by installStage. */
  def applyDescription(token: DescriptionToken): ManifestHead
  /** Retire the draft of a metadata refresh without changing the installed head. */
  def abandonDescription(token: DescriptionToken): Unit
  /** Retire an uninstalled stage; reclamation is separate. */
  def abandonStage(token: StageToken): Unit
  /** Reclaim at most one bounded page or discover one retirement. */
  def collectManifest(cursor: Long): ManifestCollection
  /** Detach exactly the named incarnation with its receipt; collect its rows separately. */
  def purgeManifest(id: String,expected: Incarnation): Unit

  /** Projects the source: stores its head and replaces its attributes, audience, eligibility, archive flag, expiry and
    * owners (the exact account ids of this version's contributors; none in an index without account control, whatever
    * the projection names). Called in the unit of work of the authoritative write it projects, the projection and that
    * write take effect together: no query sees one without the other, and a write that is rolled back leaves neither a
    * projection nor a job.
    * A new version, a first projection, a projection after `remove` and a projection for another profile start a new
    * head: its chunks replace the earlier ones for lexical queries, unfinished jobs of the source are superseded and,
    * with a profile, a job for the head is queued; the publication of the earlier version keeps serving semantic and
    * hybrid queries until the new one is published. The same version again changes no head and queues nothing.
    * An id of at most [[RetrievalChecks.MaxSourceIdBytes]] bytes, at most [[RetrievalUnit.MaxSourceChunks]] chunks
    * with distinct ids, attributes with distinct raw pairs and an expiry within [[EpochSeconds]]' bounds, else `invalid`;
    * the same version with other chunks, or in an account-controlled index with other owners than the version
    * already has, is a `conflict`. */
  def put(source: SourceProjection): Unit
  /** `put` of each of `sources`, in their order, as one call: the heads, jobs and refusals of the calls made one after
    * another, and nothing else. A store may read what the projections need together instead of source by source. The
    * first refusal in the order of `sources` is the call's, and the unit is to be abandoned as after any failed call.
    * A store may refuse when the refused source's turn comes, with the sources before it projected in the unit (the
    * in-memory index and PostgreSQL, which measure an id at its turn), or before it projects any (ClickHouse, for
    * sources each given once): the refusal is the same, and nothing of an abandoned unit exists either way. */
  def putAll(sources: Seq[SourceProjection]): Unit
  /** Replaces only the named head metadata, without changing its indexing progress. Nothing for a missing or removed
    * head; `conflict` for a different version. The arguments are validated before looking up the head. */
  def describe(id: String,expectedVersion: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit
  /** Sets one namespace-local account fact (unknown accounts are disabled), without rewriting sources. */
  def setAdmissionEnabled(account: String,enabled: Boolean): Unit
  /** Sets one namespace-local group edge, without rewriting sources. */
  def setAdmissionMembership(account: String,group: String,member: Boolean): Unit
  /** Account-controlled indexes only (nothing otherwise, whatever the id): attributes the source's publication when
    * it has no owners, as one written before the index was bound to preferences. `ownersForVersion` gets the version
    * the publication was built from and returns the accounts of exactly that version. A non-empty answer is stored
    * once and never replaced. An empty answer leaves the publication hidden and, when no replacement is outstanding
    * and the head has owners, queues one rebuild of the head. In an account-controlled index `invalid` for an id
    * beyond the bound of a source id. */
  def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit
  /** Hides the source from every query and withdraws its publication and its jobs: no claim of it stays current. Its
    * attributes and the vectors accepted for it are kept. A later projection, of the same version too, starts a new
    * head and is embedded again. Nothing for an unknown id; `invalid` for an id beyond the bound of a source id. */
  def remove(id: String): Unit
  /** Deletes everything the index holds of the source, in this namespace only, and nothing of another source. No claim
    * of it stays current and nothing binds a later projection of the id to the earlier content: the same version with
    * other chunks is a new source. Nothing for an unknown id; repeating it changes nothing. `invalid` for an id
    * beyond the bound of a source id. */
  def purge(id: String): Unit
  /** `purge` of each of `ids`, in their order, as one call: what the calls made one after another delete, and nothing
    * else. A store may read what the purges need together instead of source by source. An id given twice is purged
    * once and an unknown id is nothing, as for `purge`. The first refusal in the order of `ids` is the call's, and the
    * unit is to be abandoned as after any failed call. A store may refuse when the refused id's turn comes, with the
    * ids before it purged in the unit (the in-memory index and PostgreSQL, which measure an id at its turn), or
    * before it purges any (ClickHouse, which measures every id first): the refusal is the same, and nothing of an
    * abandoned unit exists either way. */
  def purgeAll(ids: Seq[String]): Unit
  /** Claims the due job of the first source by id, for `leaseSeconds` (1 to [[RetrievalUnit.MaxLeaseSeconds]], else
    * `invalid`) from now on the store's clock; None when no job is due or the index has no profile. A job is due
    * when it is queued and its earliest retry is not after `now` (read to the nearest microsecond), or when it was
    * claimed and that claim's lease has ended or, in an account-controlled index, an owner's preference has changed
    * since. Only jobs of the head of an eligible source that targets the index's profile, is not expired at `now` and,
    * in an account-controlled index, is allowed by each owner. `now` is the caller's retry clock: it decides back-off
    * and expiry, never a lease. The claim has a greater `fence` and `attempt` than every earlier claim of the job and
    * the same `run`. */
  def claim(leaseSeconds: Int,now: Instant): Option[WorkClaim]
  /** Extends the current claim's lease to `leaseSeconds` from now on the store's clock. */
  def renew(claim: WorkClaim,leaseSeconds: Int): Unit
  /** Accepts the vectors of the chunks from `firstOrdinal` on for the current claim's job. An accepted vector is
    * immutable: the same vector again changes nothing, another one for the same chunk is a `conflict`. Each vector
    * has the profile's dimensions and finite, single-precision components, not all zero, else `invalid`; components
    * are kept in single precision. */
  def accept(claim: WorkClaim,firstOrdinal: Int,vectors: List[List[Double]]): Unit
  /** Publishes the head of the current claim with the vectors accepted for its job and returns the publication's
    * id: from the end of the unit of work semantic and hybrid queries are served from it instead of the earlier
    * publication, as a whole. `incomplete-generation` unless every chunk has an accepted vector. All or nothing: a
    * publication that fails leaves the earlier one served, also when the caller ends the unit successfully.
    * Repeating it with the same claim returns the same id while nothing has changed since. */
  def publish(claim: WorkClaim): String
  /** Returns the current claim's job to the queue, not to be claimed before the returned time: `now` plus
    * [[RetrievalUnit.retryDelay]] of the claim's attempt, to the microsecond. None, and no change, when the claim is
    * not current. No number of attempts is final. */
  def fail(claim: WorkClaim,now: Instant): Option[Instant]
}
/** Temporary implementation for adapters that have not built the T4 layout. */
trait UnbuiltManifest extends RetrievalUnit {
  private def unbuilt: Nothing = throw RetrievalError.unavailable(UnavailableReason.ManifestNotImplemented)
  def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation = unbuilt
  def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = unbuilt
  def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = unbuilt
  def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress = unbuilt
  def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = unbuilt
  def describeManifest(id: String,expected: ManifestHead,description: ManifestDescription): Unit = unbuilt
  def beginDescription(spec: DescriptionSpec): DescriptionToken = unbuilt
  def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int = unbuilt
  def applyDescription(token: DescriptionToken): ManifestHead = unbuilt
  def abandonDescription(token: DescriptionToken): Unit = unbuilt
  def abandonStage(token: StageToken): Unit = unbuilt
  def collectManifest(cursor: Long): ManifestCollection = unbuilt
  def purgeManifest(id: String,expected: Incarnation): Unit = unbuilt
}

object RetrievalUnit {
  val MaxFilters = 64
  val MaxQueryLength = 2048
  val MaxSourceChunks = 100000
  /** Declared piece count of a Manifest version, including restore. Provisional pending capacity measurements on the stores. */
  val MaxManifestPieces = 1000000
  val MaxLeaseSeconds = 86400
  /** A failed attempt n is retried no earlier than min(RetryBase*2^(n-1), RetryCap) later; no attempt count is terminal. */
  val RetryBase: FiniteDuration = 2.seconds
  val RetryCap: FiniteDuration = 5.minutes
  private val retryDoublings = Iterator.iterate(RetryBase)(_*2).indexWhere(_>=RetryCap)
  def retryDelay(attempt: Int): FiniteDuration = {
    RetrievalChecks(attempt>=1,"invalid","retry attempt must be positive")
    if(attempt-1>=retryDoublings) RetryCap else RetryBase*(1L<<(attempt-1))
  }
}

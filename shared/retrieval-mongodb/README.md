# Retrieval index on MongoDB

`ponygirls.retrieval.mongodb`: the retrieval index port of `shared/retrieval-core` (`RetrievalUnit`, `RetrievalReads`;
`RetrievalStore` of `shared/model-http`) on the MongoDB runtime of `shared/mongodb-runtime` (called "the runtime"
below), and beside it the ledger of the manifests an index was built with (`ManifestLedger`). It is the third store of
the shared index, after PostgreSQL (`shared/retrieval-postgres`) and ClickHouse (`shared/retrieval-clickhouse`).

```scala
import ponygirls.retrieval.mongodb.*
MongoRetrieval.prepare(store)                           // collections, indexes, the layout's number: repeatable, at every start
val index = new MongoRetrieval(namespace, profile: Option[RetrievalProfile], candidatesPerLeg, preferences: Option[PreferenceDocuments], limits: RetrievalLimits)
index.on(unit: WriteUnit): RetrievalUnit                // inside the caller's unit of work
index.reads(unit: ReadUnit): RetrievalReads             // inside a unit of the caller that only reads
index.units(store): RetrievalStore                      // unit, read, claim, failureCode: for code with units of its own (the worker)
index.indexState(unit: ReadUnit, now): IndexState       // the state of the index for the models' readings
index.probe(store, clock, deadline): IndexProbe
val ledger = new MongoManifestLedger(namespace)         // current(unit), history(unit, limit), on(unit: WriteUnit), units(store)
PreferenceDocuments(collection, prefix, key: String => String, defaultEnabled)
RetrievalLimits.production                              // the library's own bounds a service gives; MongoRetrieval.CandidatesPerLeg is the production window (1000)
```

`on` and `reads` are the counterparts of `PostgresRetrieval.on(connection)` and `ClickHouseRetrieval.on(view)`: they
open no unit of their own, so a service that commits its own documents with a projection puts both, and its account
adapter's writes, into one unit of the store.

## What this store cannot serve

**32,769 scoped pieces stop an ordinary word search; 21,846 compatible 768-dimensional pieces are already too
many for an exact vector search or rank.** The limits below are for Manifest, Chronicle's staged layout. The
reference is Chronicle on 11 December 2026: 6.9 million pieces at 768 dimensions, 22,624 sessions, one owner;
104 pieces at the median session, 2,643 at the 99th percentile and 80,096 at the largest. Counts below are
for what remains after scope, admission and the mode's consent/profile checks. `among` names sessions; it
does not relax a limit. The count of names is a separate input check (`SourceIds.Max`, 1,000 in
[`Retrieval.scala:328–331`](../retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala#L328)).

**How to read the evidence.** Code citations without a directory are in
[`src/main/scala/ponygirls/retrieval/mongodb/`](src/main/scala/ponygirls/retrieval/mongodb). The common
`SearchLimits.MaxBytes` meter is 64 × 1,024² BSON bytes (`SearchBudget.scala:13–19,27–44`): it includes the
measure replies and data read, not just the answer or the last batch. `capacity` below means
`unavailable/capacity-exceeded`, with no shortened result. Store-default time can also refuse `unit-too-long`:
`MongoLimits.production` has a 20 s statement allowance and a 45 s unit
([`MongoEndpoint.scala:121`](../mongodb-runtime/src/main/scala/ponygirls/mongodb/MongoEndpoint.scala#L121));
a caller deadline on timed reads can refuse `unavailable/deadline-exceeded` sooner. There is no conversion
from seconds to a fixed corpus count.

**Measured, 11 December 2026.** [The owned-server runner](scripts/measure-read-limits.sh) installed valid
Manifest versions through the public port, with 768 Float32 components, a six-byte body and one `cobalt`
segment per piece, one owner and a reader admitted through a shared group. The piece sweeps used one session
and one six-byte metadata value; the metadata sweeps used one piece and one distinct 240,000-byte ASCII value
per session. Vector rank used a completed chunk window; rank and search asked for one source. In the table,
`broad / among` gives wall seconds `@` starting one-minute load, in that order. Logs, in size order
20,000 / 21,846 / 32,769 / 500,000 pieces and 200 / 300 wide-metadata sessions, are `run.log` in
`target/validation-runs/read-limits.{xBMJQ4,Psj75n,IXAvUO,1Ykphg,4pZ1bu,jKzVnX}`. Each run removed its owned data.

| Kind of read | Refuses when | How the refusal reads | Derived or measured | The reference corpus |
|---|---|---|---|---|
| Ordinary word `search`, broad / `among` | At **32,769 scanned pieces** at the latest, even for a rare word; sooner if the BSON meter fills. | `capacity` | **Derived:** `SearchLimits.MaxCandidates + 1` (`SearchBudget.scala:14`; `StagedView.scala:158,363–369,401–405`). Manifest counts every visited piece, before word evaluation. **Measured:** 21,846 answered (0.856 @ 62.68 / 0.443 @ 60.94); 32,769 refused (0.710 @ 88.70 / 0.376 @ 84.64). | Broad: no when it scans the corpus. Named: the largest session alone exceeds the cap; the median and 99th percentile do not exceed the row cap alone. |
| Ordinary Semantic `search`, broad / `among` | No later than **21,846 compatible pieces** at 768 dimensions; returning only the nearest piece per session does not reduce the scan. | `capacity` | **Derived:** `floor(64 MiB / (768 × 4 bytes)) + 1`, excluding BSON and chunk reads; Float32 (`StagedWrites.scala:277–278`, [`Doc.scala:24`](../mongodb-runtime/src/main/scala/ponygirls/mongodb/Doc.scala#L24), `StagedView.scala:372–382`). **Measured:** 20,000 answered (1.318 @ 55.23 / 0.784 @ 56.17); 21,846 refused (1.147 @ 62.68 / 0.919 @ 73.20). | Broad: no if the full corpus is compatible. Named: no for the largest; the median and 99th percentile are below the tested piece counts. |
| Ordinary Hybrid `search`, broad / `among` | Same vector ceiling as Semantic and the ordinary candidate cap; reading postings can make it refuse sooner. | `capacity` | **Derived:** same vector and candidate charges as above (`StagedView.scala:363–382,392–405`; `RetrievalRanking.scala:77–100`). **Measured:** 20,000 answered (0.809 @ 55.23 / 0.631 @ 56.17); 21,846 refused (1.192 @ 60.94 / 0.885 @ 73.20). | Same as ordinary Semantic, with additional word data charged. |
| Word `rank`, broad / `among` | No ordinary candidate cap; refuses when projected identities and postings exhaust the call's BSON meter. There is no fixed first-refusal count. | `capacity` | **Measured:** 32,769 answered (0.442 @ 84.64 / 0.283 @ 84.64); 500,000 refused (6.838 @ 81.08 / 5.912 @ 73.39). **Derived upper bound:** even just the 19-digit ordinal in each projected `_id` takes `floor(64 MiB / 19) + 1` slots to exceed the budget; actual refusal is earlier (`StagedDocuments.scala:13–17,46–47`; `StagedView.scala:237–242,363–369`; `RetrievalRanking.scala:48–70`). | Broad: no when it scans the corpus, even ignoring the other fields. Named: largest session falls between the measured endpoints. |
| Semantic `rank`, broad / `among` | No later than **21,846 compatible pieces** at 768 dimensions, independent of the requested window/page. | `capacity` | **Derived:** same `floor(64 MiB / (768 × 4)) + 1` ceiling; vector and chunk reads precede the cut (`RetrievalRanking.scala:85–118`). **Measured:** 20,000 answered (0.961 @ 55.23 / 0.636 @ 56.17); 21,846 refused (1.847 @ 60.94 / 0.829 @ 73.20). | Broad: no if the full corpus is compatible; named: no for the largest. |
| Hybrid `rank`, broad / `among` | Same ceiling for compatible pieces, sooner with word data; `Every` can also read incompatible installations. The bounded word policy is a ranking choice, not a way around the read meter. | `capacity` | **Derived:** same vector arithmetic (`RetrievalRanking.scala:75–117`). **Measured:** 20,000 answered (0.816 @ 55.23 / 0.617 @ 56.17); 21,846 refused (0.778 @ 60.94 / 0.848 @ 73.20). | Broad: no if the full corpus is compatible; named: no for the largest. |
| `members`, broad / `among` | No fixed piece or witness count; postings and identities can exhaust the meter even for one witness. | `capacity` | **Measured:** 32,769 answered (0.401 @ 84.64 / 0.321 @ 79.78); 500,000 refused (6.561 @ 75.80 / 5.366 @ 69.67). **Derived:** same 19-byte-per-piece lower bound on read size as word rank (`RetrievalRanking.scala:156–181`). | Broad: no for a clause scanning the full corpus. Named: largest session falls between the measured endpoints. |
| `values` / `facets` | Counts metadata, not pieces. More than **300 requested buckets** is invalid; even a legal page can exhaust the BSON meter through metadata reads and delivered values. | `invalid` for the limit; `capacity` for BSON | **Derived:** `ValuesQuery.MaxLimit` ([`Retrieval.scala:390`](../retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala#L390)); `StagedView.scala:548–564` and `StagedValues.scala:32–48,116–133,163–188`. **Measured:** 200 distinct wide values answered (0.669 / 0.587 @ 48.13); 300 refused (1.102 / 1.464 @ 63.17). | Not determined by the number of pieces or sessions; depends on metadata, page width and scan time. |
| `manifestRecords` | No corpus count cap; request at most **1,024 records**. Their headings and full metadata can exhaust **64 MiB** even for one record. | `capacity` | **Derived:** `StagedView.PageRows` and the call meter (`StagedView.scala:11,134–187,471–483`). Prepared descriptions cap each metadata page, not the whole head (`StagedWrites.scala:555–562,596–619`): one head with 300 separately appended distinct 240,000-byte values needs `300 × 240,000 = 72,000,000` raw bytes, above 64 MiB before framing. **Measured:** a request for the full page answered with 200 wide records (0.220 @ 47.32) but refused with 300 (0.365 @ 63.17). | Smaller pages help only if each record fits. Session count alone cannot show whether the reference inventory is traversable. |
| `manifestPieces` / `publishedVectors` | No corpus count cap; at most **1,024 pieces per page** and up to **64 MiB** for readback / **16 MiB** for vector export, including control reads. | `capacity` | **Derived:** `PageRows`, `PartBytes`, `SearchLimits.MaxBytes` (`StagedView.scala:11–13,485–512,532–539`). **Measured:** at 500,000 pieces, 1,024 answered (0.114 / 0.064 @ 63.66); 1,025 refused (0.001 / <0.001 @ 63.66). | Page each installed session; search caps do not limit traversal. |
| `admissionAccounts` / `admissionMemberships` | No corpus count cap; at most **1,024 facts requested**, with a continuation at **1 MiB** of raw keys. | `invalid` for a limit outside the permitted range; shorter pages use `next`, not a refusal. | **Derived:** `AdmissionPage.MaxLimit`, `MaxKeyBytesPerPage` ([`AdmissionPage.scala:8–13`](../retrieval-core/src/main/scala/ponygirls/retrieval/AdmissionPage.scala#L8)); `AdmissionRead.scala:42–63` seeks with one lookahead. | Yes by page; no cap on how many sessions their owner can share. |
| `outstanding` (unchanged projection check) | No continuation; comparing unchanged inputs can exhaust **64 MiB** on actual chunks, regardless of vector count. | `capacity` | **Measured:** 32,769 answered (0.321 @ 79.78); 500,000 refused (4.862 @ 65.45). **Derived:** matching headers lead to a payload scan under one meter (`StagedView.scala:237–242,436–469`); the projected `_id` includes a 19-digit slot suffix (`StagedDocuments.scala:13–17,46–47`). | No for one complete unchanged-reference comparison: `6,900,000 × 19 = 131,100,000` bytes for slot suffixes alone exceeds 64 MiB. Subset comparisons and header mismatches can avoid that scan. |

Point reads (`visible`, `manifestHead`, `incarnation`, `stageStatus`, `collectionCheckpoint`) do not scan the
pieces of the corpus; admission work or a wide row can still cost time or bytes. On a bound Manifest with
valid arguments, `requireCurrent` and `accepted` both refuse `stale-claim` at any corpus size; there are no
retrieval claims (`StagedView.scala:121–126`). **Direct differs:** ordinary search prefilters lexical candidates and scores
vectors on the server before transfer; the Manifest vector-count ceiling does not apply to that search.
Direct T3 still meters its reads, admission pages are layout-neutral, and the Manifest maintenance pages
are not Direct operations (`RetrievalViews.scala:41–62,406–462,523–593`).

A writer and a `collectManifest` step on one `MongoStore` queue on its writer lane; on separate handles,
an overlapping mutating unit can lose with `conflict-with-writer` rather than waiting on a
source lock, and the collector deletes an origin in its transaction only on its last reference
(`StagedWrites.scala:719–733,773–790`, [`MongoStore.scala:58–63,110–114`](../mongodb-runtime/src/main/scala/ponygirls/mongodb/MongoStore.scala#L58)).
Collection beside a writer has not been demonstrated by the owned-server capacity runs.

`collectionBacklog` is a Manifest-only read (`config` on Direct). One aggregation over the namespace's work
`_id` interval computes the exact number of live work documents and the oldest origins overall and from
purges. It uses the same snapshot as the binding check, includes the writing unit's own effects, visits
O(live queue documents), and returns at most one scalar row without reading payload. Origins come from the
store clock when first queued and follow derived work; malformed work origins refuse rather than disappear
from the minima. The collector takes work in the existing adapter order. The read says nothing about
physical erasure latency.

## What it guarantees

The port's Scaladoc (`RetrievalUnit`) is the contract; this is how each sentence is kept here.

- **One unit, one state.** Every statement of a call is a statement of the caller's unit, which reads one state with
  its own writes (the runtime). So every call, and every call of one unit, answers from one state, `outstanding`
  among them.
- **A refusal leaves nothing.** A call makes its checks and reads first and writes last. A `RetrievalError`, and the
  refusal of a unit beyond its bound, is raised before the call's first write; so a publication that fails leaves the
  earlier one served, without a savepoint.
- **At most one current claim of a job.** A claim is the job with a greater fence and a lease on the store's clock.
  Every call with a claim reads the source's document and compares epoch, version, the digest of the chunks, profile,
  eligibility, expiry, the fence of the owners' preferences, the job's id, fence and run, and the lease. Writing units
  are serial, in a process and between processes (the runtime), so no other unit changed the document between this
  unit's read and its commit.
- **A stale claim writes nothing.** The check precedes every write of the call.
- **A publication is all or nothing.** It is one write of the source's document, which comes to name the head's pages
  of chunks and the job's pages of vectors as its publication. Nothing is copied, and every query moves to it at the
  unit's commit.
- **Scope before every limit, count and `pending`.** Eligibility, archive, exact expiry, admission, explicit ids, attribute
  filters and any indexing consent are resolved before ranking or counting.
- **A call that changes nothing writes nothing:** the same projection again, an id the index does not hold, a claim
  that finds no job, a publication made again, a `fail` of a claim that is not current. A unit of such calls moves no
  head and cannot be refused for another writer.
- **Durable when the unit ends** (the runtime: acknowledged by a majority of the replica set, from the journal).

## What it stores

Eight collections, whose names begin with `retrieval_` (`MongoRetrieval.Collections`); one set serves every namespace
of a database. `MongoRetrieval.prepare(store)` makes them and their indexes where they are missing and writes the
layout marker (version 2) in an empty retrieval layout. A database with another version, or retrieval data without a
layout marker, is refused `config` and requires a rebuild in a fresh layout. No deployment holds data on this adapter;
there is no in-place conversion. The first projection of a namespace binds `LexicalRule.id` in the same unit, even
without a profile. Reads and writes check it in their own snapshot; a different identity, or an absent one with
existing sources, is `config` and requires a rebuild. Identity is independent of the embedding profile.

| Collection | A document | Its `_id` | Indexes beside `_id` |
|---|---|---|---|
| `retrieval_sources` | a source: its head, scope, job and publication | `<namespace>/<source>`, both in base64url form | `audience` (`ns`, `audience`): a query's scope; `queue` (`ns`, `queue`, `_id`): the claim |
| `retrieval_chunks` | a page of one head's chunks | `<head>/<k>`, k from 0 | none |
| `retrieval_vectors` | a page of one job's accepted vectors | `<job>/<first>`, a multiple of 64 | none |
| `retrieval_manifests` | an adoption of a manifest | `<namespace>/<place>`, the place in 19 digits | none |
| `retrieval_admission_accounts` | an enabled account | `<namespace>/<account>` | none |
| `retrieval_admission_edges` | an account's membership in a group | `<namespace>/<account>/<group>` | `account` (encoded namespace/account) |
| `retrieval_layout` | the layout version and each bound namespace's lexical identity; Manifest has a layout discriminator | `layout`, `rule/<namespace>` | none |
| `retrieval_staged` | only Manifest: lifetimes, heads, version identities, stage headers, ranges, origins, pieces, checked identities, description roots/pages, work and checkpoint | typed `_id` prefixes, below | none |

**Keys.** The base64url form (without padding) of a namespace or a source id holds no `/` and is ASCII, which the
server orders by its bytes: two namespaces never share a key, and the `_id`s of one namespace are in the order the
port gives ids. A source id of the port's 8 192 bytes is a key of 10 923 letters; no bound of an `_id` or of an index
key was met up to 8 MB. A head and a job have a UUID of their own, drawn where they are made, so a page's key is of
one head or one job for ever.

**A source's document** holds what every call about the source reads and writes once: `version`, `digest` (the name of
the version's chunks, kept after `remove`), `target` (the profile the head was projected for), `epoch`, `head` and
`indexed` (each the id of a head, the number of its chunks and the first ordinal of each of its pages; `indexed` is
what an index without account control reads by words, an earlier head's while `parked`), `eligible`, `archived`,
`expires` (the expiry as a text of 77 characters that orders as the number does, so that it is compared exactly),
`audience` (the labels as written), `attributes` (canonical raw pairs), `admissionOwner` (optional encoded namespace/account), `owners` (the `_id`s of the owners' preference
documents), `job` (the indexing job of the head: id, run, epoch, profile, the head's count of chunks, state, fence,
attempts, lease and retry in microseconds, the fence of the owners' preferences) and `pub` (the publication: id,
version, profile, embedding space, owners, the job whose vectors are its own and the head whose chunks are). `queue`
is the job's profile exactly while the job can be claimed at some time (it is unfinished, the job of the head, and
the source eligible for its profile), and null otherwise: it is written wherever the document is, so the index
`queue` holds the jobs that can be claimed and no other, and no queue is kept beside the sources.

**Pages.** A page of chunks holds up to 256 chunks of one head and 8 MiB (`RetrievalLimits.pageChunks`, `pageBytes`):
each chunk with its ordinal, id, text, provenance, ordered raw lexical segments (the default `[text]` shares the
body), and the lossless result of `LexicalRule.analyze`. The analysis is a binary UTF-8 term dictionary with
variable-length frequencies and delta-encoded segment and ordinal positions in both streams. Identical position
streams share an encoding. Each chunk also holds arrays of the terms' binary SHA-256 candidate keys; no term is a
BSON field name. A cut chunk starts a page of its own. Its body, raw segments, analysis and keys can continue across
pages carrying the same ordinal. Text is cut between characters and binary data is reassembled in page order. A
publication retains the same immutable pages (and their rule-bearing reference), even after the head changes.
A page of vectors holds up to 64 accepted vectors of one job (`MongoRetrieval.PageVectors`), each
with its ordinal, the digest of the vector as it was offered and the vector in single precision (BSON's binary
vector); the vector of ordinal `n` is in the page `n - n % 64`, whatever batches accepted it.

**No page outlives its last name.** A page is read only through a source's document that names it: `head`, `indexed`
and `pub` name pages of chunks, `job` and `pub` pages of vectors. The unit that writes a source's document deletes the
pages that the document it found named and the one it leaves does not: an earlier head's chunks when a new head is
projected (unless the publication was built from them), a replaced job's vectors (unless the publication is of that
job), an earlier publication's chunks and vectors at the next publication, a removed source's chunks, a purged
source's all. After `remove` the job, superseded, still names its vectors until the next head or a purge: the port's
"the vectors accepted for it are kept", which nothing reads.

## The bound of a unit

The runtime's units are transactions, and a transaction fails from about 200 000 documents and index entries together
(`shared/mongodb-runtime/README.md`, "What a unit can hold"). So a store on the runtime bounds what a unit writes: at
most `MongoLimits.unitDocuments` documents and `unitIndexEntries` index entries, in production 25 000 and 100 000
(`MongoStore.UnitDocuments`, `UnitIndexEntries`).

**The count is the unit's, not a view's.** Before its first write every call of this library declares to its unit
what it is about to write (`WriteUnit.admit`), and a projection the room its source needs where that is more ("The
room of one source", below). The unit adds up what is declared in it: by every view of every index (`index.on(unit)`
any number of times, two indexes, the ledger's adoptions) and by the caller. A declaration that takes the unit
beyond the store's bound fails `unit-too-large` (`ponygirls.storage.StorageFailureClass`) **before the write**; the
unit is to be abandoned, as after any failed call. **Nothing of a call that is refused is counted**, neither its
documents and index entries nor its bytes: a caller that catches the refusal and goes on with the unit has what the
unit had counted before. **A caller's own writes in the same unit count if the caller declares them**
(`unit.admit(documents, indexEntries)` before it writes them); a write that nobody declares is counted by nobody.

What a call counts of its writes:

- **documents:** one for each source's document that it writes or deletes, and one for each page that it adds or
  deletes. A page that a document names need not exist (a job names the pages of the vectors it may yet be given); it
  counts as a deleted document all the same, since the count is taken before anything is written.
- **index entries:** of a source's document its `_id`, its place in `queue` and one for each label of its audience
  (one for an audience without a label); of a page, one. **An entry that a call deletes counts as one that it
  writes.** A replacement of a source's document counts every entry of the document it leaves and, of the document it
  found, the entries that the one it leaves has not: each label that is gone, and its place in the queue where that
  changes. A deleted document counts all its entries.

**Bytes are the index's own bound**, since the runtime counts none: `RetrievalLimits.unitBytes`, in production
32 MiB, a quarter of the 128 MiB that were measured to commit. It bounds the sources' documents, new admission facts, a new namespace rule document and the pages (including analysis and keys) that
the calls of an index write in one unit, by an upper estimate, and is counted for the unit over all the views and
indexes of the library. It is of the index's own writes: the document of an adoption in the ledger is not in it,
and neither is what the caller writes besides.

With C the chunks of a source, P its pages of chunks (391 for 100 000 small chunks), Q = ⌈C/64⌉ its pages of vectors
(1 563 at the most), A the labels of its audience and E = 2 + A (3 without a label), a call writes and deletes:

| Call | Documents | Index entries |
|---|---|---|
| `put`, head kept | 0 or 1, and deleted: up to P where a parked head becomes the indexed one | E, each label it takes away, 1 where the job enters or leaves the queue, and the deleted pages |
| `put`, new head | 1 + P, and deleted: up to 2 P + Q of what it replaces | the same, and P |
| `putAll` | the sum of its sources (a small new source: 2) | the sum (a small new source: 4) |
| `describe` | 0 or 1 | E, each label it takes away, and 1 where the job enters or leaves the queue |
| `setAdmissionEnabled`, changed | 1 | 1 |
| `setAdmissionMembership`, changed | 1 | 2 |
| `claim`, `renew`, `fail` | 1 | E |
| `backfillPublishedOwners` | 1 | E, and 1 where it queues a job |
| `accept` of m vectors | at most ⌈m/64⌉ + 1 | as many |
| `publish` | 1, and deleted: up to 2 P + Q, of the earlier publication and of what was indexed before a parked head | E + 1 and the deleted pages |
| `remove` | 1, and deleted: up to 3 P + Q | 3 + A, 1 where the job was in the queue, and the deleted pages |
| `purge` | 1 + up to 3 P + 2 Q: 4 300 at the most | E and the named pages |
| `purgeAll` | the sum of its sources (a small one: 3) | the sum (a small one: 5) |
| `adopt` (the ledger) | 1 | 1 |

### The room of one source

**What a projection admits can always be removed and purged, each in one unit, and replaced by a projection as
large as far as documents and index entries go.** A stored source that no unit can take away is not acceptable: a
purge is how data is taken out on request. So a projection (`put`, and each source of `putAll`) is refused
`unit-too-large`, before its first write, unless a unit of the store has the room its source needs: what the
largest call about the source can come to declare while the source is projected with audiences of no more labels
and heads of no more pages, of chunks and of their jobs' vectors. For a source of A labels whose head is P pages of
chunks and whose job's vectors are Q pages, the room is:

- **documents: 1 + 3 P + 2 Q**
- **index entries: the greater of 4 + A + 3 P + 2 Q and 3 + 2 A + 3 P + Q**

Two calls are the largest. One is **the purge of the source's document when it names the most**: the chunks of three
such heads at once (a parked head, the head that was indexed before it, and the published one) and the vectors of
two such jobs (the head's and the publication's). That is 1 + 3 P + 2 Q documents, and index entries for as many
pages and for the document with its labels; a removal and a publication delete no more. The other is **a replacement
as large over a parked head**: it writes a document of A labels and a head of P pages, takes the A labels and the
place in the queue away, and deletes the pages of the parked head, of its job and of the head that was indexed
before it, 2 P + Q.

Where the source's document still names a larger earlier head, job or publication (a source that is projected with
fewer chunks than it had), those pages count as they are, and `SourceDoc.need` has the exact form. So the room is
closed: a projection that is no larger, over whatever the document has become, needs no greater room, and a
publication, an attribution and a removal change nothing that the room is taken from. `describe` also reserves that room because it may increase the audience. The suite holds this over histories taken by chance,
on what the calls leave of a document (`SourceDoc.headed`, `settled`, `published`, `queuedAgain`, `removed`) and on
what they count (`Change.counted`).

The plain form of such a rule, half a unit for one projection, is not used. It gives the labels the same bound,
since a replacement writes as many as it takes away. For the pages of chunks it is not enough: a document names the
chunks of three heads, so its purge is more than two halves. The rule here is the count of the two largest calls
themselves, and nothing beside: under a store whose unit is 18 documents and 39 index entries the suite makes both,
and the purge of the largest document is 18 documents, the replacement over a parked head 39 index entries.

The room is of documents and index entries, and the rule is not extended to bytes. A removal and a purge need
none: a removal writes a smaller document than the projection wrote, and a purge writes none. **A replacement can
be refused for its bytes**, `unit-too-large`. The document it writes also holds the source's publication (its
version, its owners and a number for each page of its chunks) and, beside a parked head, the head that was indexed
before: it is larger than the document of the first projection. With the new chunks it can be beyond the index's
bound of a unit's bytes, and by itself beyond what a document holds (16 MiB), as the document that a publication
writes can be. A replacement that is refused so is made as a removal and a projection, in two units: after the
removal the document holds no publication and no earlier head.

The largest audience of one source under the production bounds (25 000 documents and 100 000 index entries a unit):

| A source of | has at most |
|---|---|
| no chunk | 49 998 labels |
| a page of chunks and a page of vectors (up to 64 small chunks) | 49 996 labels |
| the most chunks (100 000 small ones: 391 pages of chunks, 1 563 of vectors) | 48 630 labels |

Its documents do not bind there: the room of the source of the most chunks is 4 300 documents.

**How the unit is asked.** A view cannot read the bound of its unit, so the library asks the unit by what it
declares: the greater of two numbers, in documents and in index entries. One is what its calls write and delete in
the unit, added up (the table above); the other is the room of the largest source they project in it. So `putAll`
and `purgeAll` over many sources are bounded by the unit as the caller's batch is: a batch that writes more than
its largest source needs declares what it writes, and no more. A single small projection declares its room: 6
documents and 10 index entries for a source of one label and one chunk, of which it writes 2 and 4. Where the
caller has declared writes of its own in the unit, the room is asked for beside them, and a later removal, purge or
replacement counts beside what the caller of its own unit declares: a source near its largest audience is
projected, and removed, purged or replaced, in a unit of its own.

What exceeds under the production bounds, and what its caller does:

- **`putAll` beyond 12 500 small new sources (12 499 when binding the rule), `purgeAll` beyond 8 333 small ones:**
  the caller gives fewer a unit (the port gives a purge no steps). The first projection charges the extra rule
  document and its `_id` entry.
- **A source beyond its room** cannot be projected on this store: its caller gives it fewer labels, or fewer chunks.
  Every source that is projected can be removed and purged, and replaced as far as documents and index entries go.
- **A source by its bytes:** a new head whose chunks, analysis and other stored fields exceed 32 MiB cannot be projected on this store; an
  acceptance of more than 32 MiB of vectors (about 2 080 of 4 000 dimensions) is refused, and a worker's batch is at
  most 1 024. A replacement that is refused for its bytes is made as a removal and a projection, in two units.

Beside the bound of a unit, one document holds 16 MiB (`MongoStore.DocumentBytes`): a source whose audience,
attributes and owners (with a number for each page of its chunks) do not fit its document is refused
`unit-too-large`, as is a chunk whose fixed metadata cannot fit a page. The body, dictionary, positions and keys may each span pages.

## Claims, and the worker's poll

A claim reads the index `queue` in the order of `_id`, which is the port's order of ids, for the first document whose
job is due: queued with no later retry than the caller's `now` (to the nearest microsecond), or claimed with a lease
that has ended at the store's clock; of a source that has not expired at `now`. It then reads the head's pages (the
claim's chunks, the parts of a cut chunk joined) and writes the document with the job claimed: a greater fence and
attempt, the same run, a lease from the unit's instant. A claim that finds nothing due is one read and writes
nothing. An account-controlled index adds the owners' preferences to the read and takes every claimed job as a
candidate, 16 at a time: the first that is queued, or whose lease has ended, or whose claim was taken under another
fence of its owners' preferences than they have now, is the due one.

A lease has ended at every instant that is not before it: at its own instant the claim is no longer current and its
job is due. A `now` whose microsecond 64 bits do not hold is `invalid`, for a claim and for the return of one
(`fail`). So is a claim whose `now`, read to the nearest microsecond, they do not hold, and a return whose retry
they do not hold: the instant's microsecond and the back-off. Every other instant is read and answered: the least
and the greatest microsecond that 64 bits hold are instants like any other.

**The store's clock** is `unit.now`, the server's, read once a unit. **A lease is judged once a unit**, at that
instant: a unit that began inside the lease commits also when the lease ends before its commit, at most the store's
bound of a unit (45 s) later. It is sound, since no other claim of the job can have committed in between (serial
writers); PostgreSQL rechecks a lease at the end of a publication, and ClickHouse makes its server refuse the block.

**The store's own claim** (`RetrievalStore.claim`, the indexing worker's poll) looks before it claims, as on
ClickHouse. A unit that only reads makes the claim's refusals and the claim's read. Where it found no job due, the
call answers None: it wrote nothing, opened no unit that writes and did not enter the process's queue of writers.
Where it found one, a unit that writes makes `claim`, which decides again at its own state. Of two processes' units
that are open at once the one that ends later fails `conflict-with-writer`; the worker asks again after its poll
interval and makes a claimed job's units again (`IndexingWorker`). Nothing in this module repeats by itself.

## Search rules of this store

MongoDB does not tokenize documents or parse search text. The adapter compiles the original web text once with
`LexicalRule.compileWeb`. In the Direct layout, after scope and owner admission, MongoDB uses the chunk pages' keys: all necessary keys
of a positive clause must be present in the same chunk (across key slices if needed), or another clause can supply
its own necessary keys. A clause with no positives cannot narrow the lexical scan. Listing and negation-only
queries read scoped chunks, and a nonempty ineffective query has no lexical matches. No `$text`, regex, term
comparison or word index is used in MongoDB.

The process reads candidate analyses and calls `LexicalRule.evaluate` for exact term equality, phrases, negation
and occurrence credit. Digest collisions can add work but cannot add a hit. Lexical counts all matching sources,
ranks each by its best chunk (lowest projection ordinal on a tie), and reads bodies and raw segments only for the
page. A selective key probe reduces data sent to the process, but still scans the pages of the admitted sources
in the database. Common words, listings and negative clauses can bring most of the scope into the process.

The Direct layout scans eligible publications' vectors with MongoDB's `$similarityCosine` and picks the nearest
`candidatesPerLeg` sources, one chunk per source. Hybrid also admits up to `candidatesPerLeg` publication chunks by
positive lexical credit, evaluates credit on vector candidates too, and measures distance for word-only finalists
using the same cosine expression. It fuses the union by chunk with `Fusion.rank`. A typed minus never vetoes the
vector leg. Ties at leg cuts, in the union ranks and on delivery use the port's source-key and ordinal order.
`RetrievalQuery.under` is ignored, including under `among`; the vector leg is exact.

Direct search measures projected responses before fetching them; it charges candidate references, source metadata,
analyses, distances, selected bodies and projected preference rows. Manifest reads and scores projected Float32
vectors in the process, and its ordinary word path walks scoped pieces rather than probing the Direct key pages.
See [What this store cannot serve](#what-this-store-cannot-serve) for both layouts' read limits.


## Scope and admission

- **Raw pairs and `describe`.** Each source stores the current pairs as `{k, v, b}`: a typed key, the raw BSON UTF-8
  string (empty and NUL allowed), and the encoded byte cost of a one-digit `ValueCount` row. No attribute index or
  per-pair cap; the enclosing source document and unit have the normal byte limits. `put` and `outstanding` compare
  canonical sets. `describe` reads one source, validates the expected version and replaces its metadata and derived
  queue key, never its owner binding, chunks, publication or job progress. An absent/removed head is unchanged.
- **Admission writers.** Enabled accounts and membership edges are separate presence facts. Their keys include the
  namespace; disabling does not remove edges. A setter reads one `_id` and changes at most one document (including
  within an attempt); it never updates a source. The edge has two counted entries (`_id` and `account`); an account
  has one. Inserts count their BSON bytes; a deletion writes no new payload.
- **`admissionAccounts` and `admissionMemberships`.** Both layouts read enabled accounts and all stored edges,
  respectively, without checking or binding the layout or lexical rule. Pages sort by the full stored `_id` in
  simple BSON collation (URL-safe, unpadded Base64 components), not by decoded key order. Each page makes one
  deadline-bound `find` on the existing `_id` index, between the namespace prefix and its upper bound. An `after`
  key replaces the lower bound with a strict seek, even if the key no longer exists. Only `_id` is projected; the
  cursor stops after at most `limit + 1` candidates, or on the first row that would take the answer over 1 MiB of
  raw UTF-8 keys. This takes ten finds each for 10,000 short accounts and edges at limit 1,024, or 79 and 157
  finds respectively at the 8,192-byte key bound (cursor batches may require `getMore`). One reading unit pins a
  majority-committed snapshot across its pages and both collections. A writing unit also sees its own writes.
  Across units, exclude admission writers for a consistent enumeration.
- **`search` and both `visible` calls.** Principal admission tests the existing audience. Reader admission checks
  the reader's enabled fact once, then checks each candidate's owner and, unless it is the reader, walks the
  owner's indexed edges. Each edge probes the reader's exact group edge by `_id`; the join keeps at most one
  witness for a source. No owner or group list is expanded in the request or assembled in a result document.
  Scope tests exact expiry and the optional set of source ids. Range tests use one raw value and simple collation;
  the Boolean program evaluates shared steps once per source. Point visibility, values, facets and T3 preflight
  one indivisible scope against the same BSON command envelope (see below). Ordinary `search` keeps its existing
  local path for wide scopes. Wide predicates or preference lists use
  bounded internal reads of source ids and one cursor over projected metadata per batch. Search holds one such
  identity page at a time (up to 128 keys) and measures both that page and its projected metadata against the
  same 64 MiB limit before fetching either response, after reader admission. Only scoped ids enter
  ranking or counting; the scan has one global vector window and one global word window, not per-batch windows.
  Point visibility first matches the scoped id, then checks indexing consent and any required generation pin.
- **`values` and `facets`.** The same scope, with a choice of all heads or installed publications whose indexing
  owners currently consent. Normal grouping, counts, seek and order run in MongoDB; values are grouped by raw
  spelling. Exact Unicode lowercase substring filtering or an oversized cursor can inspect one raw bucket key at
  a time. When the scope itself is too wide for a command, MongoDB orders the raw keys and returns only numeric
  ranks and compact pointers. The adapter finishes the predicate in identity batches, counts one bucket at a time
  and keeps a global heap of at most the requested limit. No raw keys are retained in that heap. The compact scan
  pages are under 1.5 MiB of BSON (`RetrievalViews.ScopeKeysPerRead`, 128 rows); the final heap is under 3.5 MiB
  of pointers (`ValuesQuery.MaxLimit`, 300), exclusive of runtime object overhead. Filter answers occupy a bit per
  source in the batch per leaf. Exceptionally wide individual atoms can stream projected keys from source documents
  instead, one cursor batch and one current document at a time (the server's 16 MiB BSON batch/document bounds).
  Optional raw comparisons hold one key at a time (at most `MongoStore.DocumentBytes`, 16 MiB). These working sets
  do not grow with the number of sources or distinct values. Wide scopes can scan all otherwise admitted metadata.
- **Value page delivery.** Facets select the largest prefix once per distinct field key. For either admitted call,
  one aggregation measures the exact selected pointers and the callback is charged once, even for an empty
  selection. Rejection fetches no page. Hydration uses the selected revision and ordinal in the same unit: an
  accepting callback may write unrelated data, but if an adapter write replaces a selected revision, the page
  refuses `invalid`. A missing revision without such a write is corruption. Unrestricted reads skip measurement.
  Every read, of one batch or of several, asks the server for the smaller of the caller's remaining time and
  `ReadUnit.statementLimit` as its execution allowance; the runtime also clips this allowance to the remaining unit
  time. MongoDB counts that allowance cumulatively across a cursor's continuations, without the time the batches
  spend on the wire, and enforces it at its interrupt points only: a read can therefore finish after the caller's
  deadline, and this adapter states no ceiling for how long after. A stalled socket ends at the store's socket
  bound, not at the caller's time.
  The caller's time is checked after every read: a read that arrives late, successful or not, refuses
  `unavailable/deadline-exceeded` and returns no page.

## Ranking and membership

The seek path and its command counts below describe calls without an internal rank restriction; see
[Internal source restrictions on `rank`](#internal-source-restrictions-on-rank) for keyed restricted rank.

`rank` and `members` use the caller's transaction, including its earlier writes. They check the layout and the
namespace rule (two point checks, or a third to confirm an unbound namespace is empty), and use the T2 scope
planner plus, for reader scope, one enabled-account point check and the indexed admission joins. Each point check
costs a measure and a fetch if present. The seek returns at most 128
source keys per result batch, then projects metadata for those keys in a separate batch. Scope tests use the current
head, even when the answer names an older publication. Consent uses the selected head's or publication's owners:
a lookup returns at most one preference summary per source from the same snapshot. No owner list travels in a command.
Local scope rules and clause predicates are resolved before the source's chunks can enter any cut or count.

- **Lexical rank** scans the scoped heads' chunk identities and lexical postings in manifest order. It retains the
  best evidence per source and the global prefix needed by the requested page. For `BoundedPieces` it also retains
  the order restricted to each source's first eight matches, used only above 200,000 exact matches. The exact
  source total is independent of either cut.
- **Semantic rank** reads the scoped, compatible publications' vector and chunk pages. It computes cosine from the
  stored binary32 components, widened exactly to binary64, scaling by the largest component before normalization,
  so that vectors whose widened components are exactly proportional (for example integer multiples) score alike; vectors
  proportional only in decimal, such as (1, 5) and (0.1, 0.5), are a near-tie and not a tie here (`T3.md`:
  scores are the store's; the in-memory index reads a stored component as its shortest decimal). It then makes
  one global chunk or source window. A completed scan checks
  the expected ordinals from the installed manifest, independently of the vectors returned. A missing or unreadable
  required vector refuses `unavailable/incomplete`; there is no retry or refill. `legRows` is measured before exclusions.
- **Hybrid rank** uses the same vector scan and an independent global word chunk window over the requested reach.
  The scan reads incompatible publication postings only for an effective plan with `Every`; it never reads a draft
  as a publication. The bounded word probe stops at its 10,001st exact match, discards the word window then, and
  still evaluates the plan on vector finalists. Both cuts precede exclusions, and one fusion of the surviving union
  ranks compatible word-only candidates by their actual distances too. Evidence comes from that union, never a
  second per-source search.
- **Membership** reads chunk identities and postings of the chosen corpus, not vectors. One shared filter program
  evaluates scope and all clause filters on current attributes. The page scan finds the lowest ordinal for each
  eligible clause and tests head-wide or per-chunk vetoes as appropriate. It seeks in the requested source order
  and folds as it scans, retaining only the current batch and the caller's accumulator. A later refusal returns
  no accumulator; the fold callback must only accumulate results.

A source-key batch costs two aggregates (measure, fetch) and its metadata batch two more; the terminal empty seek
costs just a measure. Chunk and vector pages are read in batches of eight pages per collection per source, each with
one measure and one fetch when nonempty. Split posting slices are assembled across batches. All cuts, ranks and
returned pages compare by the requested source order (`Encoded` or `Utf8`), ordinal and chunk id after the primary
score or distance. Ranking scans and `Encoded` membership seek in physical `_id` order. `Utf8` membership decodes
source keys in MongoDB and sorts compact identities with simple collation; each seek can scan the scoped metadata.
Explicit membership keys are split in the requested order before binding. No bodies or provenance are read. Refs name the selected version and, for installations, its pin. They are not delivery authority; callers
must check the exact identity and admission for consumption as specified in T3. There is no hydration API.

| Resource | Bound and split strategy |
|---|---|
| Indivisible scope command | `SearchLimits.scopeCommandBytes` (16 MiB in production): BSON size of the normalized standalone scope aggregate, including its scope and admission stages, UTF-8 literal bytes and a 1 KiB reserve for command metadata. The shared T2/T3 preflight excludes divisible `among` keys. Membership checks the shared scope and each clause's own filters separately; it still applies their conjunction. The checked scope or clause refuses `unavailable/capacity-exceeded` before any read if it exceeds the envelope. Ordinary `search` still evaluates wide scopes locally. |
| Batched commands | Group up to 1,000 encoded `among` keys and at most 4 MiB of key characters per T3 command. Within the hard scope envelope, the T2 planner uses a smaller inline threshold (2 MiB each for principal and predicate literals, and 256 filter steps/roots); wider representable scopes use its bounded scan path. Exclusions and lexical plans are evaluated locally, and clauses share the source scan. |
| BSON documents and cursor replies | MongoDB documents are at most 16 MiB. Identity seeks and keyed metadata reads return individual documents, not a joined array of sources. Chunk pages are at most 8 MiB in production (configurable up to 16 MiB); vector pages hold at most 64 vectors (about 1 MiB at 4,000 dimensions). MongoDB and the driver split reply packets into cursor batches. |
| Total read bytes | `SearchLimits.bytes` (64 MiB in production) charges BSON documents returned by every T3 read, including identities, layout and admission replies, consent summaries, projections, postings, vectors and the fixed-size measure replies. The fixed-size (25 BSON bytes or empty) measure must fit before its command is sent and is charged at its actual size. Every payload, including point-check replies, is then admitted at its measured size before fetching. This is a whole-call budget, not a cap on rows, owners or membership. |

An indivisible row beyond read capacity, or a scan beyond its total read byte budget, refuses
`unavailable/capacity-exceeded`, with no partial result. Neither the ordinary search candidate cap nor the runtime's
25,000-document and 100,000-entry writing-unit budgets bound a T3 read. Actual transaction failures keep their store
classification. Direct `search` uses its original path and bounds.

For `Within`, each read asks for the smaller of `ReadUnit.statementLimit` and the remaining caller time (whole
milliseconds), and the runtime also clips this to its remaining unit time. No read is sent with less than one
millisecond left. MongoDB only enforces `maxTimeMS` at server interrupt points; it excludes wire time and cannot
shorten the driver's socket wait or preempt local evaluation, sorting or a caller's fold callback. Time is checked
after each read and during the local scan and fold: a late success or failure is `unavailable/deadline-exceeded`.
`StoreDefault` uses the ordinary runtime bounds.

## Staged retrieval versions (T4)

Construct a handle with the additional final argument `RetrievalLayout.Manifest`. A namespace's existing rule point
marker decides layout as well as rule: Direct keeps exactly the original document; Manifest binds `manifest-2`
in the unit of the first layout-bound data. An earlier Manifest marker is refused even with no queued work;
an unmarked namespace with Direct sources or any staged data (including queue or checkpoint alone) is also
refused. Rebuild such Manifest namespaces; there is no conversion or backfill. An incompatible open handle
refuses `config` on a layout-bound call. Admission facts are shared:
either handle uses the same fact statements and unit admission to set or revoke them, before or after either layout
binds, with no rule or layout check and no binding.
Ordinary Direct reads keep their original statements (including the same rule point check), vector conversion and
ranking. Direct retains its existing documents and jobs. Creating the catalog additionally ensures the empty staged
collection. The ledger is unrelated to staged versions.

`retrieval_staged` uses only the `_id` index. A lifetime (`l`) is keyed by namespace/source; a head (`h`) by namespace
and the source's unsigned UTF-8 bytes encoded as hex. Source/incarnation prefixes locate version bindings (`i`),
stage attempts (`s`) and description requests (`d`). The head is a fixed root: install pin, metadata revision and
header, immutable binding, and range-root id, with no lists of addresses. Each range (`r`) names its bounded logical
start/count, independent origin id and `partFirst` (zero for a fresh whole part); the origin header (`p`) records count
and incoming range references. A whole part writes one origin row per piece (`b`), with raw body/segments/provenance,
lossless positions and optional binary32 vector. Exact append replay keeps original binary64 offer bits only when they
cannot be reconstructed from the stored vector. Those bits are not used in scoring. Seal writes one exact checked
identity/address (`u`) per piece, keyed by the complete chunk id, for uniqueness across parts and point delivery.
Description headers bind the expected head, owners' policy epoch sum, and count. Pages of canonical pairs (`a`) are
keyed by metadata root and dense offset. The seal checks one logical range or one description page per step. Refresh
and install both swap a prepared root without touching its pairs. Retired description requests keep only a compact
anti-replay marker until their incarnation is detached. Queue (`w`) and checkpoint (`c`) survive restart; one step
reclaims one range and its unreferenced origin, one metadata page, one checked-id batch, or advances discovery.
Carry adds optional fields to existing stage, range and detach-work documents, not a collection, index or layout
version. Whole-only data is readable and can be used as a parent in place. Fence out whole-only writers before
allowing carried stages: they do not recognize temporary parent pins.

Run a joint switch as the **entire** body of the caller's writing unit, for example:

```scala
store.write { unit =>
  MongoRetrieval.joint(unit, Vector(pieces, heads)) { views =>
    // Check service authority in `unit`; declare the caller's effects before sending them.
    val pin = views(0).installStage(stage)(liveAuthority(unit))
    views(1).applyDescription(refresh)
    // Finish caller effects and the final authority/lease check here. Propagate their failures.
    pin
  }
}
```

A refusal caught inside the joint body is raised again on scope exit. Nothing may run or catch between that exit
and the unit's exit. A switch on a plain `on(unit)` view is a single-index operation in a unit of the adapter's own,
not a joint-call recovery boundary. `units(store).unit` scopes its own writes. The default joint reservation covers
one mutating switch per named namespace; the overload takes the caller's planned switch counts. Before the first
switch mutation it admits the whole adapter reservation against the runtime counts and common bytes, including guards.
A standalone mutating switch reserves one full slot too; replays consume no reservation. The adapter does not count the caller's own rows or BSON. The caller must declare
its document/index entries to the same runtime and let any own failure escape; a combined `unit-too-large` aborts
all participants. A local conditional guard changes the incarnation revision in the transaction; the runtime's common
commit fence also conflicts with revocation, lease and preference writes from any same-store writing unit. Authority
probes must read trusted state there, not use a copy taken earlier or mutate it. Policy epochs must be monotone,
including off→on. Namespaces must not be writable by binaries that do not honor their binding or by credentials
that bypass the runtime fence. Reconcile `outcome-unknown` by the same spec, token, receipt, or collection checkpoint.

All reads through `reads(unit)` use the runtime's majority-committed snapshot outside a transaction; all reads
through `on(unit)` or a joint view use the writing transaction's snapshot with its own writes. One read unit sees
one state including policy and admission, and MongoDB's snapshot history protects already-open readers during GC
(the production 45 s unit is below the default 300 s history window; snapshot loss refuses instead of rereading).
Scope uses the current metadata. Ranking and membership use the same cuts and fusion as Direct, over flat ranges
instead of Direct addresses, with one global cut. Ordinary Manifest search uses that same selection with the source
vector window and delivers pinned bodies, with `pending=0`. Cosine is computed in the process from the **stored**
binary32 values widened to binary64, scaling before normalization as in T3 rank; Float16 accepts exactly widened
half values. Near ties can differ from Direct. The hit visibility check looks up the checked id and its exact origin
slot, independent of account control. Metadata-only reads do not visit any range or piece payload. Values and facets
check pair coverage in MongoDB for every otherwise eligible current root before testing pair predicates, so a missing
page cannot look like a negative match. The coverage check costs one more measured reply than the predicate alone (a
root's id and page count with its 25-byte measurement envelope): a read-byte limit that leaves less refuses
`unavailable/capacity-exceeded`, also where the answer would be empty (a stated limit, the coordinator's decision of
10 December 2026; `StagedValues.scala`). They then group, order and count raw buckets in MongoDB. The selected pointers contain
no raw values. An oversized value cursor or an exact Unicode-folded substring can inspect one raw bucket key at a time;
no backing page is delivered. For an admitted request, MongoDB measures the selected pointers using the stored T2
raw-value byte costs plus actual count and facet widths. The callback is charged once; only on acceptance does
hydration fetch precisely the selected values, refusing a replaced metadata revision. Maintenance seeks heads in
unsigned UTF-8 order and independently digests actual pinned pieces and validates their positions. Unrestricted
Encoded traversal sorts the namespace's head range for each bounded seek; the BSON budget measures replies, not the
server work of those sorts.

Staged resource bounds (in addition to `RetrievalUnit.MaxManifestPieces`, provisionally 1,000,000 pieces per
version for ordinary staging and restore; Direct still checks `MaxSourceChunks`, 100,000):

| Operation | Documents and `_id` entries | Counted new BSON and inputs |
|---|---:|---|
| Append fresh part | N + 4 | N ≤ 1,024; 16 MiB total piece BSON, at most 8 MiB per piece; four headers at most 256 KiB each |
| Append carried slice | ≤ 66 | ≤ 32 intersected ranges and 32,768 pieces; up to 66 headers of at most 256 KiB each; no payload writes |
| Seal a page | N + 2, up to N + 4 on the last carried page | At most one range or one metadata page; checked identities ≤ 8 MiB total (preflighted by the fresh origin's append); up to four 256 KiB headers, including parent release and work record |
| Append metadata | 3 | At most 1,024 pairs and 8 MiB BSON per page, including raw-value byte costs, plus two 256 KiB headers; headers never inline pairs |
| Collect | ≤ 1,027 | One range/part and up to 1,024 explicit piece deletes, or up to 1,024 checked ids (8 MiB key BSON), one metadata page, or one header/work step; discovery and parent-pin release write at most five 256 KiB headers including checkpoint |
| Switch | Reserve 7 per namespace/source slot | ≤ 1.75 MiB reserved BSON per slot (7 × 256 KiB), independent of payload and pair count; caller's effects additionally declared to runtime |

Documents and index entries limit the complete writing unit to 25,000 and 100,000 respectively; MongoDB allows
16 MiB per document. New adapter BSON across the unit is limited by `RetrievalLimits.unitBytes` (32 MiB), including
any switch reservation. Per-page, indivisible, header and adapter-byte failures refuse `unavailable/capacity-exceeded`
without writing. Combined runtime count failures are `unit-too-large`. Metadata pages and range/key reads take bounded
batches, and the 64 MiB total measured BSON budget applies to Manifest scoped and maintenance scans; searches also
bound their walked candidate pieces to 32,768. Maintenance samples or head pages are at most 1,024 items. T3 and T2
admitted deadlines clip the runtime's 20 s statement allowance to the caller's remaining time, with the same
interrupt-point, wire-time and failure-precedence rules as Direct. Runtime units are bounded at 45 s. Ordinary Manifest
search refuses a ranking window above `Int.MaxValue` before scanning; T3 `rank` retains the widened bound. There is no
physical erasure latency promise.

A carried stage must name the same-incarnation current parent, with the same attributed and admission owners,
lexical rule, profile and vector form. Begin pins the parent's manifest. Append finds the intersected ranges
with an `_id` seek, rejects a span over 32,768 pieces or 32 ranges, then reads each exact origin interval with
body/segments/provenance and stored vector projected (at most one 16 MiB origin payload at a time, at most
512 MiB over the call, plus headers). It hashes the actual pieces in child order, writes flat range summaries,
and increments each origin's references in the same unit. A slice beyond either bound must be offered as
several dense append units, also subject to the 45 s runtime deadline. Replaying a carried offer needs only its
first range's saved receipt, not the parent. Final seal independently verifies the actual content one flattened
range at a time and releases the parent pin; an abandoned attempt releases it at the end of its bounded drain.

Supersession retires the parent immediately, but the collector does not queue its manifest while temporarily
pinned. Purge detaches the incarnation in one switch. Discovery seeks past pinned manifests to retire the
children that pin them; the last release queues the parent. Once unlinked, each origin survives until the last
flat reference is drained. Neither reads nor switches follow ancestry. At versions 2 and 5 of the chain test,
a one-hit lexical search of the two-range head sent the same 25 aggregates and no `find` or `getMore`: four for
layout binding, three for the head scan (including its empty tail), ten for ranges, origin headers and projected
pieces, eight for delivery through the child's head and checked id. Each nonempty read measures BSON before
fetching.

### Whole-version count audit

Paths in this table are under `src/main/scala/ponygirls/retrieval/mongodb/`. Bounds on source and chunk IDs,
owners, dimensions, and per-unit document/byte counts are independent of the piece declaration. Seal shares
one cursor across payload ranges and metadata pages.

| Path | Dependency on the count |
|---|---|
| `StagedDocuments.scala:13–20,40–49,106–150` | BSON int32 counts, slots, progress and optional legacy ties; seek keys use 19-digit nonnegative numbers. The stage, version binding, head, restore proof identity and receipt store scalar counts/digests, not slot or range arrays. A restore checkpoint is a header field, not a list. |
| `StagedWrites.scala:155–238,289–359` | Begin and restore validate the same declaration before authority/proof, then write bounded headers only. A fresh append widens `first + count` before checking it against the declaration, writes at most one leaf's payload, and keeps only that leaf in memory. Replay reads only the original leaf. |
| `StagedWrites.scala:382–459` | Carry widens the parent end, leaf end, and origin offset check; the child end has already passed the widened append check. It seeks at most 33 ranges to admit 32, hashes 32,768 slots at most (1,024 for restore) and keeps only bounded summaries and current cursor batches. Per-origin refcounts count references across versions, not pieces; an increment that would overflow int32 is refused. |
| `StagedWrites.scala:465–549` | Seal advances an int32 *step* cursor, not a slot cursor. Each range and each metadata page consumes one step against the same `Int.MaxValue` ceiling. One range has at most 1,024 payloads and checked IDs, and the digest chain retains one count and digest. At a million fresh pieces in 977 packed leaves, a live version has `2 × 1,000,000 + 2 × 977` payload/checked-ID/origin/range documents, plus bounded headers. One-piece leaves instead give up to a million range steps. |
| `StagedWrites.scala:624–685,708–797` | Install/restore switch and purge reserve seven writes independent of count; purge detaches without enumerating versions. The long checkpoint advances on each collector step: one range (bulk-delete at most 1,024 origin slots when its last reference goes), a batch of at most 1,024 checked IDs subject to its byte bound, or metadata/discovery. A fully packed fresh million needs at least 1,954 range/ID steps before metadata/discovery; overlapping versions share carried payload, not their checked IDs. |
| `StagedView.scala:210–255,471–539` | Readback and export widen the caller's end before entering the walker; the walker only narrows admitted slot ends and walks 128 ranges or 128 origin slots per batch. A call returns at most 1,024 rows, with 64 MiB total measured BSON for inventory, 16 MiB for export (or a smaller configured bound). Export reconstructs and proves one identity per call; readback recomputes from actual payload. Full-page traversal of a packed million needs 977 calls in separate units. |
| `StagedView.scala:436–469`; `RetrievalViews.scala:262` | Manifest `outstanding` validates to 1,000,000, keeping the caller's full input and a temporary exact-ID set; invalid projections, including over-count, are still mismatches, not exceptions. If the installed header agrees it scans actual chunk fields, with the cumulative meter; it can refuse a comparison below the declaration ceiling. Direct validation is unchanged. |
| `StagedView.scala:134–162,257–264,341–434,548–564`; `RetrievalRanking.scala:76–178` | Word, exact/hybrid rank and membership can scan every piece of one source, even with one returned hit or witness. Only semantic/hybrid keep a source-sized distance array (8 MB for a million slots); other pieces are handled in batches and ranking retains bounded cuts. Point visibility seeks checked ID then one origin slot; values/facets and metadata inventory visit roots/pair pages only. The 64 MiB meter and runtime deadlines are not raised. |

The combined seal limit is **2,147,483,647 steps**; an empty version with no metadata still takes one step.
For example, `StagedWrites.scala:562,602–614` admits 2,147,383,647 distinct, ordered pairs in singleton pages.
With 100,000 one-piece ranges the combined count just fits; with 100,001 it does not. The next advancing seal
step at `Int.MaxValue` refuses `unavailable/capacity-exceeded` without writing (`StagedWrites.scala:524–545`),
even if that individual step fits the unit's document and byte limits.

### Million-piece measurement

The adapter kept **1,000,000 pieces per version** with no layout change on the lane's owned one-member MongoDB
8.3.17 (1 GiB cache). This is a staged storage bound for versions whose range and metadata pages fit the combined
seal-step ceiling, **not** a promise that a broad query can read that version.
The workload uses one source, unique fixed-width IDs and three binary32 coordinates per piece, with nonzero
vector norms. The whole version has 977 leaves; its child carries 999,424 slots in 31 slices and appends 576 fresh ones. The restore writes all pieces again and uses explicit held ordinals. Each readback
checks every actual slot, ID and piece digest, and recombines the version digest. Held export also checks every
ordinal and component bit. No collector runs during the three installs.

Reproduce from the repository root:

```bash
nix develop .#chronicle --command bash shared/retrieval-mongodb/scripts/measure-manifest-bound.sh
# Membership did not saturate the 100,000-piece 768d sample; run its boundary sweep separately.
nix develop .#chronicle --command bash shared/retrieval-mongodb/scripts/measure-manifest-bound.sh members-768
```

Wall time includes local preparation/checking within the phase, not fixture setup or the caller's separate
calculation of the offered digest. Longest is a single store unit; load is the host's one-minute load at the
start/end of each phase. Requests are owned-server command deltas (including
cursor continuations, runtime transaction commands and BSON accounting probes). Write bytes are uncompressed
adapter BSON for inserted/replaced documents, including guards, excluding deletes, wire framing and storage
write amplification. Peak is sampled allocated `dbpath` bytes, including indexes, journal and oplog; it is not
just the active version's size. Timings are indicative, not a latency or disk-reclamation guarantee.

| 3d phase | Units / requests | Wall / longest (s) | New BSON (bytes) | Sampled peak (bytes) | Load (1m) |
|---|---:|---:|---:|---:|---:|
| whole begin | 3 / 35 | 0.096 / 0.032 | 3,271 | 210,423,808 | 143.19/143.19 |
| whole append | 977 / 13,678 | 55.585 / 0.278 | 305,550,499 | 348,127,232 | 143.19/95.93 |
| whole seal | 978 / 17,597 | 49.035 / 0.186 | 137,256,730 | 424,943,616 | 95.93/100.99 |
| whole switch | 1 / 17 | 0.060 / 0.010 | 1,650 | 424,943,616 | 100.99/100.99 |
| whole manifestPieces all | 977 / 35,160 | 37.685 / 0.108 | 0 | 424,943,616 | 100.99/90.36 |
| carry begin | 3 / 38 | 0.030 / 0.011 | 5,071 | 427,175,936 | 83.97/83.97 |
| carry append | 32 / 5,327 | 25.271 / 1.921 | 673,920 | 436,879,360 | 83.97/99.90 |
| carry seal | 978 / 17,599 | 52.309 / 0.145 | 137,473,067 | 618,594,304 | 99.90/90.19 |
| carry switch | 1 / 28 | 0.012 / 0.009 | 3,281 | 618,594,304 | 90.19/90.19 |
| carry manifestPieces all | 977 / 35,161 | 38.459 / 0.043 | 0 | 620,765,184 | 90.19/80.15 |
| restore begin | 3 / 35 | 0.038 / 0.012 | 4,987 | 516,165,632 | 76.76/76.76 |
| restore append | 977 / 13,678 | 58.423 / 0.241 | 325,268,594 | 617,078,784 | 76.76/86.27 |
| restore seal | 978 / 17,597 | 55.123 / 0.147 | 137,975,560 | 664,793,088 | 86.27/97.40 |
| restore switch | 1 / 28 | 0.015 / 0.013 | 4,630 | 664,793,088 | 97.40/97.40 |
| restore manifestPieces all | 977 / 35,160 | 50.946 / 0.070 | 0 | 665,636,864 | 97.40/104.92 |
| restore publishedVectors all | 977 / 39,068 | 16.242 / 0.047 | 0 | 667,521,024 | 104.92/102.78 |
| purge | 1 / 12 | 0.010 / 0.009 | 248 | 667,529,216 | 96.13/96.13 |
| collect | 5,880 / 75,417 | 129.627 / 0.164 | 376,321 | 866,942,976 | 96.13/84.32 |

Collection reclaimed 1,955 origins in 5,879 advancing steps and one terminal probe; the staged collection retained
only the detached lifetime fence and the collection checkpoint. The owned database and its data directory were
removed by the fixture.

#### 768-dimensional BSON sample

The 100,000-piece sample uses deterministic non-repetitive 1,300-byte bodies and independently generated binary32
components. Each piece supplies the same short explicit lexical segment (`cobalt`), so the lexical scan's input
shape is controlled separately from body and vector bytes.

| 768d phase | Units / requests | Wall / longest (s) | New BSON (bytes) | Sampled peak (bytes) | Load (1m) |
|---|---:|---:|---:|---:|---:|
| begin | 3 / 35 | 0.035 / 0.023 | 3,271 | 867,041,280 | 85.18/85.18 |
| append | 98 / 1,372 | 21.328 / 0.440 | 467,355,526 | 2,093,019,136 | 85.18/88.53 |
| seal | 99 / 1,775 | 12.404 / 0.162 | 13,727,215 | 2,115,256,320 | 88.53/85.29 |
| switch | 1 / 17 | 0.023 / 0.010 | 1,650 | 2,115,256,320 | 85.29/85.29 |

At the same packed density, `begin + switch + (append + seal) × (1,000,000 / 100,000)` projects
481,087,662 measured bytes to about 4,810,832,331 bytes (4.48 GiB) of new BSON. Binary32 components alone are
`1,000,000 × 768 × 4` bytes (2.86 GiB). This is an extrapolation for the whole write path, not a measured
768d million or a disk estimate; byte limits can change packing and retained versions affect disk use.

#### Reads and first refusals

`capacity` means `unavailable/capacity-exceeded`; no partial answer. Each cell gives wall seconds and start/end
one-minute load in parentheses. The ranks are exact semantic and hybrid T3 `Completed` with a chunk window, a
one-row page, and the production leg size. The membership clause is over heads. The accepted word/rank pages and
membership witness name `old-0000000`.

| Read | Actual installed million, 3d | Actual installed 100,000, 768d |
|---|---|---|
| word search | capacity, 0.621 (102.78/102.78) | capacity, 0.443 (85.29/83.26) |
| exact rank | capacity, 8.607 (102.78/132.98) | capacity, 1.270 (83.26/83.26) |
| hybrid rank | capacity, 8.487 (132.98/142.11) | capacity, 0.741 (83.26/83.26) |
| members | capacity, 6.009 (142.11/153.91) | one witness at slot 0, 1.068 (83.26/83.26) |
| values | one `cobalt` value, count 1, 0.031 (153.91/153.91) | one `cobalt` value, count 1, 0.009 (83.26/83.26) |
| facets | one `cobalt` bucket, count 1, 0.017 (153.91/153.91) | one `cobalt` bucket, count 1, 0.008 (83.26/83.26) |
| manifestPieces / 1024 | 1,024 pieces, 0.047 (153.91/153.91) | 1,024 pieces, 0.118 (83.26/83.26) |
| publishedVectors / 1024 | 1,024 vectors, 0.023 (153.91/153.91) | 1,024 vectors, 0.038 (83.26/83.26) |
| manifestPieces / 1025 | capacity, 0.001 (153.91/153.91) | capacity, 0.001 (83.26/83.26) |
| publishedVectors / 1025 | capacity, 0.000 (153.91/153.91) | capacity, 0.000 (83.26/83.26) |

To find scan boundaries, the benchmark changes only the test head's scalar count between reads and clips the
walk to prefixes of the same installed range/piece data; it restores that header afterward. The full installs,
digest checks and export above do not use synthetic headers. The piece count immediately below each reported
first refusal answered successfully. Limits are exact for these fixtures, not universal piece-count gates. A
different ID length, posting shape, projection, tie encoding, or scope changes the bytes.

| Scan | 3d first refusal (seconds; load) | 768d first refusal (seconds; load) |
|---|---:|---:|
| word search | 32,769 (0.499; 153.91/153.91) | 32,769 (0.434; 83.26/83.26) |
| exact rank | 265,951 (6.698; 183.86/186.12) | 20,377 (2.100; 85.15/85.15) |
| hybrid rank | 239,387 (4.509; 101.82/98.64) | 20,205 (1.013; 83.50/82.18) |
| members | 415,100 (3.324; 96.13/96.13) | 470,387 (8.516; 98.46/96.70) |

The 768d membership sweep used a separate installed 600,000-piece version of the same shape. That full scan
refused in 8.611 s at load 99.27/97.65; peak allocated data during its setup was 6,808,338,432 bytes. Membership
projects no vectors. The 3d fixture's explicit legacy ordinal is present in its per-piece projection, unlike
in the dense 768d fixture; the membership boundary difference is not a vector-dimension cost.

Word search hits the ordinary candidate limit; the other broad scans hit the total-read
budget first in these runs, not a whole-version BSON document limit (see [the read limits](#what-this-store-cannot-serve)). At 768d the components alone predict a
refusal no later than `floor(64 MiB / (768 × 4)) + 1 = 21,846`; BSON overhead and the separate chunk-identity scan
reduce the measured exact rank boundary to 20,377. Hybrid also reads lexical analysis, and refuses earlier.
Values/facets have no piece-count-dependent cut. Both maintenance reads refused at 1,025 **per page**, not per
version; larger piece/ID payloads can additionally hit the byte bound at a smaller page. Smaller pages do not
make a full semantic scan fit: it uses the one cumulative meter, not a budget per leaf.

### Carried versus whole at 80,096 pieces

One run on an owned one-member MongoDB 8.3.17 with a 1 GiB cache, using synthetic 1,300-byte bodies and 768
exactly widened binary32 components per piece. Each variant started with its own installed 79,760-piece parent
and prepared the same child, adding 336 fresh pieces. Carry used three slices (32,768 + 32,768 + 14,224 pieces)
and one fresh append. Stage includes begin-description and begin-stage; both use empty metadata. Seconds are
sums of committed unit wall times, excluding parent setup, caller digest preparation, and cleanup. Bytes are
uncompressed adapter BSON for inserts and replacement documents (including the incarnation guard), not wire,
oplog, index or disk bytes; install counts its actual documents, not the fixed reservation.

| Phase | Carried: units / bytes / s | Whole: units / bytes / s |
|---|---:|---:|
| Stage | 6 / 1,729,962 / 8.387 | 81 / 401,485,915 / 31.839 |
| Seal | 79 / 10,998,224 / 31.792 | 79 / 10,990,203 / 27.124 |
| Install | 1 / 3,184 / 0.025 | 1 / 3,174 / 0.011 |

Seal still reads and verifies the whole version and writes its checked-id index. The write saving is at stage,
not at seal; these timings are one run, not a latency bound. Reproduce from the repository root:

```bash
nix develop .#chronicle --command bash -c 'python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh \
  "retrievalMongodb/Test/runMain ponygirls.retrieval.mongodb.MongoCarriedShapeMeasurement"'
```

### Held publication maintenance (E13)

Restore uses the same descriptions, stages, flat origins, and collection. Restore attempts add a held binding
in their immutable header and an export checkpoint in the attempt; pieces add a tie ordinal only when explicit
(BSON null means unknown, absent means dense). Existing staged and carried rows are readable in place; there
are no new collections, indexes or layout versions. Keep older binaries out of a namespace with restore data.

A proof sees the exact source identity and target mapping reconstructed in the caller's unit. Begin, append,
seal and a fresh switch verify it before any writes, with the live target authority and owner epochs. A
still-current receipt does not ask either probe. The adapter verifies attribution, descriptor/form, exact
components, lexical analysis, dense coverage, exact distinct ids and the ordered digest including legacy
ordinals. The service is responsible for authenticating the source identity and lineage. Neither opt-in nor the
current handle's vector profile is required for the switch. It reads no piece or metadata-pair payload.

The install's declared mode, not the held binding, selects vectors. All serving scans apply current scope and
live consent before counts and cuts; held roots also require consent for `Heads` values and facets. Returning
to the same profile with consent serves the stored components without a job or a rewrite. `WordsOnly` does not
select vectors even when a proof allowed it to retain them. Legacy ties use the explicit ordinal (unknown last,
then id); references and dense defaults still use the logical slot. Trusted T4 inventory remains metadata and
piece digests, not a component export. `publishedVectors` verifies the live incarnation, current pin and sealed
header in its snapshot, then requires a proof before delivering any stored component, regardless of serving
consent or profile. A missing range, piece or vector refuses the whole page.

| E13 unit | Documents and `_id` entries | Bounds |
|---|---:|---|
| Begin restore | 4 new root/guard writes, up to 9 with old attempt/metadata retirement and a parent pin | 256 KiB BSON per header |
| Append fresh part | N + 4 | N ≤ 1,024; 8 MiB per piece, 16 MiB total piece BSON, 8 MiB prospective checked ids |
| Append carried part | ≤ 66 | N ≤ 1,024 and ≤ 32 ranges; 16 MiB projected piece BSON, 8 MiB prospective checked ids; no payload writes |
| Seal a page | N + 2, up to N + 4 with parent release | Same independent range/pair bounds as T4 |
| Restore switch | 7 reserved per namespace/source slot | Same 1.75 MiB reservation as T4; replay reserves nothing |
| Export a page | none | ≤ 1,024 pieces (zero only for a zero-piece vector publication); at most 16 MiB measured projected BSON including readback headers and measurement replies, or the configured read bound if smaller |

Byte meters and whole-unit write declarations use the existing T4 accounting. Exceeding the adapter bounds
refuses `unavailable/capacity-exceeded`; exceeding the runtime's combined write count refuses `unit-too-large`.
Export obeys the T3 whole-call deadline at each bounded read, while checking the proof, and during delivery.

#### Restore and export at 80,096 pieces

One run on the lane's owned one-member MongoDB 8.3.17 (1 GiB cache, host one-minute load 108.88 at start
and 107.46 at end). It restored 80,096 pieces with 1,300-byte synthetic bodies, explicit ordinals, and 768
binary32 components (including signed zero) each, with consent off and no serving profile. All exported
slots, ids, ordinals and component bits were checked.

| Phase | Units | Bytes | Seconds |
|---|---:|---:|---:|
| Prepare headers | 2 | 3,763 | 0.117 |
| Append | 79 | 403,044,938 | 45.144 |
| Seal | 79 | 11,030,256 | 33.172 |
| Switch | 1 | 2,802 | 0.029 |
| **Total restore** | **161** | **414,081,759** | **78.462** |
| Export | 79 | 246,054,912 component bytes | 4.360 |

Write bytes are actual uncompressed adapter BSON, including the incarnation guard but not disk, oplog,
wire or index bytes. Export bytes are the binary32 component payload, not the full BSON reply or widened
client representation. Times sum unit wall times, excluding fixture setup, caller digest preparation,
readback assertions and teardown. Reproduce with the same owned-server wrapper as the lane:

```bash
nix develop .#chronicle --command bash -c 'python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh \
  "retrievalMongodb/Test/runMain ponygirls.retrieval.mongodb.MongoRestoreShapeMeasurement"'
```

## Account-controlled indexing: the preference documents

An account-controlled index reads, and never writes, documents that `shared/service-auth-mongodb` writes **in units
of the same store**. Pass `MongoAccounts.preferenceDocuments(service, policy)` to the index. The resulting
`PreferenceDocuments(collection, prefix, key, defaultEnabled)` is the contract, the equal of the ClickHouse index's
`PreferenceRows`.

- The account `owner` has at most one document, of the `_id` `prefix + key(owner)`. `key` is injective on account
  ids, the same for the same id for ever, and made of `A-Z a-z 0-9 _ -` (a digest of the id, as
  `IndexingPreferenceSql.ownerKey` is one). The index keeps these `_id`s with a source and with a publication, never
  the account ids.
- Its fields: `choice`, the account's own choice, a boolean or null; `override`, an administrator's, a boolean or
  null, which is before the account's own; `epoch`, a 64-bit integer, 0 or more, that grows at each change of what
  the account effectively allows and never falls. That is the account library's
  `IndexingPreference(choice, overrideChoice, epoch)`, field for field. A missing document, and one whose `choice`
  and `override` are both null, leaves the choice to the service's default; a missing document's epoch is 0.
- **A document that is not as stated** (a choice or an override that is neither a boolean nor null, an epoch that is
  no 64-bit integer or is below 0, a field that is missing) fails the call that reads it `stored-row`: a call about
  one source where the document is an owner's, or an ordinary search, claim look or index-state query whoever's
  it is. Ranking and membership check the preference documents they join. A malformed preference is never read
  as a default.
- The fence of a claim is the sum of its source's owners' epochs: a change of a preference, even back, ends the
  claims taken before it.
- The preferences are read in the unit that asks, at each call, and nothing of them is kept: one committed before the
  unit's state decides, one committed later does not, and what the unit itself wrote before the call is read with it.
  A call about one source reads its owners' documents by their `_id`s. An ordinary search, claim look or index-state
  query is preceded by one read of every preference document, by the range of `_id`s that begin with `prefix`;
  it then carries the accounts that decide against the default as a list. Its cost grows with the accounts that
  have a document (not measured with many). Ranking and membership use the scoped owner lookup described above.

A preference changes nothing that is stored. A head projected while an owner refuses is parked: its chunks are
written as any head's, `indexed` stays the head before it, and once every owner allows it is found by its words as it
was written; the next projection of its version, or its publication, makes it the indexed head by two fields of the
source's document, without writing a chunk again. A parked head is made the indexed one by whoever publishes it,
account-controlled or not, as on ClickHouse.

## The ledger of adopted manifests

`MongoManifestLedger(namespace)` is the port `ManifestLedger` (`shared/retrieval-core`) on the runtime: a document of
`retrieval_manifests` for each adoption, with the manifest's compact document, its id, its source (`reported`,
`declared`) and its time in microseconds, never changed or deleted. `on(unit)` adopts in the caller's unit;
`current(unit)` and `history(unit, limit)` read in any unit, one that only reads among them; `units(store)` is the
ledger as a `ManifestLedgerStore`. `adopt` reads the last adoption and inserts the next place: serial writers make
that sound, and of two processes' units that are open at once the one that ends later fails `conflict-with-writer`
and adopts nothing. A unit that adopts nothing writes nothing. What decides an identity is checked at every read: a
document that `adopt` did not write (another text than its manifest's compact document, another id, an unknown
source, an `_id` that names no place) fails the call that reads it `stored-row` (`ponygirls.mongodb.MongoFailure`),
where PostgreSQL and ClickHouse fail with an `IllegalStateException`.

## What a start calls, and in which order

1. `MongoStore.open(...)` and `store.direct.prepare()`: the runtime's own. The store's `MongoLimits` hold the bound
   of a unit that every call of the index is counted against (`MongoLimits.production`: 25 000 documents, 100 000
   index entries).
2. `MongoRetrieval.initialize(store)` (also `prepare(store)`): the collections, indexes and layout marker. It is blocking and
   repeatable; of two processes that lay one database out for the first time at once, one can fail
   `conflict-with-writer` and finds the number when it calls again. To commit the marker with service writes,
   call `MongoRetrieval.prepareCollections(store)` outside the unit and `MongoRetrieval.initialize(unit)` within it.
   The first projection binds its namespace's rule in the same unit as that projection. `hasData(unit)` excludes
   both kinds of marker.
3. The ledger: `current` in a unit that only reads, `adopt` in a unit that writes, before the index is made with the
   profile of the adopted manifest.
4. `new MongoRetrieval(namespace, profile, candidatesPerLeg, preferences, RetrievalLimits.production)`; the service's
   projection of what it holds (`outstanding`, then `putAll` and `backfillPublishedOwners` for what it names, in
   units within the bound: at most 12 500 small new sources a unit); the worker over `index.units(store)`.

An earlier layout-1 store is refused as `config` with a rebuild diagnostic; start empty or transfer from PostgreSQL.

## Failures

A refusal of the port is a `RetrievalError`. The store's own failures reach a caller as the runtime raises them: the
four classes every storage port names (`ponygirls.storage.StorageFailure`: `unit-too-large`, also from the unit's
count and from the indexes' count of bytes; `unit-too-long`; `conflict-with-writer`; `outcome-unknown`), the
runtime's own (`MongoFailure`: `store-unavailable`, `store-fault`, `store-layout`, `stored-row`) and those of its
admission (`RuntimeFailure`). `RetrievalStore.failureCode` names each by its code. After each of them but
`outcome-unknown` nothing of the unit exists.

## Limits, and where this store differs from the ClickHouse index

- No term index; query id prefixes are ignored ("Search rules").
- A unit is bounded by what its calls declare to it ("The bound of a unit"): `putAll` beyond 12 500 small new sources
  and `purgeAll` beyond 8 333 fail `unit-too-large`. A source is projected only where a unit has the room, in
  documents and index entries, to remove, purge and replace it ("The room of one source"): one of more than 49 998
  audience labels (fewer by its pages), or of more than 32 MiB of chunks, cannot be projected. ClickHouse bounds a
  unit by its engine's block and a source's audience by nothing.
- Audience, attributes and owners are kept as written, in the source's document, which holds 16 MiB; ClickHouse keeps
  digests of them, which always fit and are exact up to SHA-256. A chunk's text of any size the unit admits is kept
  (cut over pages, as is its lexical analysis).
- Direct pages that lose their last name are deleted in the same unit. Manifest origins are deleted in a later
  collection step, only after the last reference is removed; see [collection beside writers](#what-this-store-cannot-serve).
- A lease is judged once a unit ("Claims").
- The accounts' preferences are documents of fixed fields in the same store, where ClickHouse takes two expressions
  over rows of the service's `control` table.
- A ledger document that `adopt` did not write is `stored-row`, not an `IllegalStateException`.
- The chunks of a version are identified by a digest of their ids, body and provenance, and the library's digest of
  the ordered lexical segments. Unencodable text is refused when a head is written.
- Not covered by a case: a replica set of more than one member, and a login (the owned server has neither).

## Measured

While the module was designed, on a private `mongod` 8.3.17 with a cache of 1 GiB and one member, through the Python
driver, host load 20 to 60, so times are upper figures (the scripts are not tracked). 20 000 sources of 1 to 3 chunks
and as many vectors of 1 024 dimensions, in layout 1. These measurements do not characterize positional search
or write costs in layout 2:

| What | 200 sources in scope | 1 800 | 19 600 |
|---|---|---|---|
| a query by words, a rare word or a common one | 16 to 18 ms | 125 ms | 1.25 to 1.6 s |
| the semantic leg | 26 to 36 ms | 215 ms | 2.2 s |
| a hybrid query's two statements | 41 to 46 ms and 21 to 22 ms | 275 to 285 ms and 160 to 220 ms | 2.2 to 2.5 s and 1.5 to 2.2 s |

- The chunks of 20 hits: 2 to 4 ms.
- The claim's read uses the index `queue` without a sort: 0.3 to 0.7 ms when the first job is due, 31 ms past 10 000
  jobs that are not due, 2 to 3 ms for an empty queue. The scope reads through the index `audience`; both joins of a
  query read their pages by `_id` alone.
- `putAll` of 1 000 new sources 0.17 s, of 5 000: 0.93 s; one source of 100 000 chunks (392 documents, 12 MiB) 3.6 s,
  read back for a claim in 0.7 s; `accept` of 64 vectors 0.05 s, of 1 024 of 4 000 dimensions (16 pages, 15 MiB)
  2.0 s; the count for a publication 14 ms; `purgeAll` of 5 000 published sources 0.27 s.

In this module's suites, on the owned server: `putAll` of 12 500 small new sources (25 000 documents, 50 000 index
entries), and a source of 49 998 labels replaced by one of 49 998 other labels (99 998 index entries), commit, each
in one unit at the production bounds after the namespace rule is established.

Not measured: the read of the preference documents and the owners' filter with many accounts; a cache other than
1 GiB; whether the planner keeps the statements' plans at other sizes; `$similarityCosine` against the in-memory
index's distances at near ties (the suites compare pages and scores to 1e-6).

## Tests

`nix develop .#chronicle --command shared/retrieval-mongodb/scripts/test-mongodb.sh` runs the module's suites against
a MongoDB server it owns (`nix/tests/with-owned-mongodb.py`), and `scripts/junit-gate.py` fails the run on any
failure, error or skip and on an empty run. The Nix check is `retrieval-mongodb-jvm`, a member of `verify-chronicle`.
A suite accepts only the fixture's server; a contract suite has a database of its own, every other case one of its
own.

- **The contract** (`ponygirls.retrieval.contract`, the test sources of `shared/model-http`), every case that the
  in-memory index, PostgreSQL and ClickHouse run, each within the contract's own bound of a case (no suite here
  gives a longer one):
  `MongoRetrievalContractTest`, `MongoPublicationFenceTest`, `MongoIndexingWorkerTest`, `MongoPurgeTest`,
  `MongoProjectedAgainTest`, `MongoIndexingPreferenceGateTest`, `MongoAuthorizedCandidateTest`,
  `MongoSemanticWindowTest`, `MongoIndexProbeContract` and `MongoManifestLedgerContractTest` (on two stores, as two
  processes). After every case of the index's suites the database is held to be consistent: every page is named by
  a source's document, every named page of chunks exists, and each document's `queue` is what its job and scope
  imply.
- **What only this store has:**
  - `MongoHeldPublicationSuite`: proof order and replay, combined scope, fresh and carried page bounds, read-byte
    admission, interleaved writes, consent and mode gates, and bit-exact round trips through shifted slots.
  - `MongoCarriedRangesSuite`: fixed-cost search after collecting predecessors, sibling parent pins and independent origin
    retention through purge and recreation, binding refusals without mutation, exact frozen replay, piece and leaf bounds,
    and seal refusal on changed carried content.
  - `MongoSearchSuite`: shared lexical rules and fusion against the in-memory index, the port's longest text,
    long-term equality and negation, search refusal at its read bounds, and ordering of equal candidates.
  - `MongoRankingSuite`: T3 reference-byte accounting without bodies, explicit-id batches with one global page and
    fold, the shared T2/T3 scope envelope, and exact matching of postings split across batches.
  - `MongoPagesSuite`: a head of several pages, a chunk cut over pages, a chunk of 9 MiB under the production bounds,
    split keys and analysis with admission charged, vectors in pages of their ordinals in any order of batches, a page deleted
    with its last name, calls that change nothing, send no write and declare nothing.
  - `MongoBoundsSuite`: what each call declares to its unit, to the document and the index entry; the refusals at the
    store's production bounds for `putAll`, `purgeAll`, a source's chunks and its document; the room of one source
    (the largest audience under the production bounds; under small bounds the largest source a projection admits,
    replaced in each of its states, removed and purged, each in one unit, and one entry more refused; for three
    shapes of source under a store whose unit is exactly their room, through four kinds of index, every call about
    the document that names the most, and three hundred calls taken by chance, none refused; a source whose document
    names a larger earlier job; a replacement that is refused for its bytes and made as a removal and a
    projection; and, without a server, that the room is closed, on what the calls leave of a document and on what
    they count, over 20 000 histories taken by chance); the entries that a call deletes; one
    count for the views, the indexes, the ledger and the caller's own writes of a unit; the indexes' bytes of a
    unit; a call that is refused, of which nothing is counted.
  - `MongoPollSuite`: a poll beside a held unit that writes, a job taken between the look and the unit, two stores
    that poll one index, the look against the claim, a lease at its own instant, instants that microseconds do not
    hold, and a return at both ends of those whose retry they hold.
  - `MongoAccountSuite`: choice, override, default and epoch over the preference documents; preferences read in the
    asking unit; a document that is not as stated, in a call about one source and in a statement over many; an
    attribution whose callback uses its view.
  - `MongoAccountLayoutSuite`: visibility, due work and claim invalidation using the account adapter's own documents.
  - `MongoIndexProbeSuite`: the probe as a unit that only reads, its deadline on the server, its refusals.
  - `MongoManifestLedgerSuite`: the ledger's documents, units of two stores, a document `adopt` did not write.

## What is not built

No service publishes through the staged layout yet. No store of the models' readings
(`ModelReadings`) on MongoDB. No index of words, no approximate vector index and no use of a query's id prefixes.
No tool that moves an index between stores, and no step for a later layout.

### Internal source restrictions on `rank`

A present `RankRestriction` is intersected with `among` before encoding source keys. Direct adds those
keys to its scoped identity match, then checks current metadata and owner consent before loading pieces.
Manifest matches installed-header keys, then checks current scope, attributes, word reach and consent.
Both reuse the same snapshot, deadline and cumulative 64 MiB projected-BSON meter from binding through
postings and vectors. The batches feed one rank: they do not have separate counts, cuts, word probes or
fusion. An empty restriction still validates the request. An absent restriction, `among` on its own,
ordinary search and membership keep their earlier paths and command counts.

**Placement measurement (owned MongoDB, 24,506 heads per layout and ID width).** The compact fixture used
36-byte ASCII IDs; 1,024 heads had 24 pieces each, with one `cobalt` posting and a 768-dimensional Float32
vector per piece. The other heads had no pieces. The wide fixture used legal 8,192-byte ASCII IDs and no
pieces. All heads were eligible and audience-admitted; these are synthetic read-facing rows, not a
production corpus. Selection-only calls used compatible publication metadata without scanning pieces.

| Layout, supplied IDs | Keyed: admitted, batches, charged BSON, seconds | Local intersection after the existing seek |
|---|---|---|
| Direct, 18 compact (17 distinct) | 17, 1, 10,436 B, 0.091 s | 17, 193 probes, 1,949,842 B, 15.137 s |
| Manifest, 18 compact (17 distinct) | 17, 1, 15,832 B, 0.034 s | 17, 193 probes, 22,403,553 B, 12.122 s |
| Direct, all 24,506 compact | 24,506, 192, 14,647,087 B, 1.789 s | same IDs and bytes, 193 probes, 14.762 s |
| Manifest, all 24,506 compact | 24,506, 192, 22,403,553 B, 1.736 s | same IDs and bytes, 193 probes, 11.756 s |
| Direct, 18 wide (17 distinct) | 17, 1, 380,186 B, 0.024 s | refused at 48 probes, 65,900,701 B, 21.050 s |
| Manifest, 18 wide (17 distinct) | 17, 1, 616,663 B, 0.049 s | refused at 15 probes, 64,973,188 B, 11.193 s |

The local alternative supplied the 17 distinct IDs in each sparse call, but charged outsider identities
(Direct) or whole outsider headers (Manifest). The keyed route uses at most 128 names in a batch and checks
both encoded aggregate forms, including the scope pipeline, the measuring group in its command, and a
1,024-byte reserve for driver metadata. Peak framed commands for compact/wide were 11,150/1,403,150 B
(Direct) and 13,924/2,101,860 B (Manifest), below the 16 MiB command envelope. The profiler's largest complete
compact command documents were 10,382 B and 13,156 B respectively.

**Stated limits (Q599).** ID selection alone admits the full compact set: Direct charged 1,940,774 B for
identities, 12,706,076 B for metadata and 237 B for binding; Manifest charged 22,403,284 B for headers and
269 B for binding. That does not buy room for every piece. A selective Hybrid rank over 17 populated heads
read 408 postings and vectors: Direct 1,302,623 B in 0.150 s, Manifest 1,387,902 B in 0.122 s. The observed
boundaries under the same 67,108,864-byte meter were:

| Layout and shape | Last full answer: supplied/admitted IDs, batches, charged BSON, seconds | First whole refusal: supplied/admitted before refusal, batches attempted, charged BSON, seconds |
|---|---|---|
| Direct, wide IDs, zero pieces | 3,002/3,002, 24, 67,087,131 B, 2.288 s | 3,003/2,944, 24, 66,437,291 B, 1.984 s |
| Manifest, wide IDs, zero pieces | 1,850/1,850, 15, 67,076,094 B, 1.239 s | 1,851/1,792, 15, 64,973,188 B, 1.033 s |
| Direct, compact populated heads, Hybrid | 875/875 (21,000 pieces), 7, 67,032,587 B, 2.327 s | 876/876 (21,024 planned pieces), 7, 67,107,651 B, 1.516 s |
| Manifest, compact populated heads, Hybrid | 822/822 (19,728 pieces), 7, 67,095,372 B, 3.828 s | 823/823 (19,752 planned pieces), 7, 67,096,633 B, 2.957 s |

Hybrid at the last pass charged 65,130,625 B for vectors and 1,372,875 B for postings on Direct, and
62,873,958 B for vectors, 2,940,294 B for postings and 529,368 B for range/part reads on Manifest. The broad
Hybrid request for all 24,506 compact IDs (24,576 pieces) refused at 67,106,623 B / 2.702 s on Direct and
67,060,708 B / 3.698 s on Manifest. All 24,506 wide IDs also refused (65,790,980 B / 2.152 s and
64,973,188 B / 1.455 s). All these refusals were `unavailable/capacity-exceeded`: the meter charged the
measurement, but rejected the payload that would cross the bound, before fetching it. No prefix is returned.
These are shape-specific measurements, not fixed cardinality caps or projections of latency at production's
piece count. No index, layout or protocol was added to raise the limits.

To reproduce, use the owned fixture in the pinned shell. Commit `02be107cd` runs the keyed and local
placements side by side before public opt-in; the final runner exercises the retained keyed path and public
rank. It reports per-phase measurement/command counts, charged and proposed BSON, and the maximum framed
command. Times exclude fixture setup and constructing the caller's restriction.

```bash
nix develop .#chronicle --command python3 nix/tests/with-owned-mongodb.py \
  --child-timeout-seconds=14400 bash scripts/backend-sbt.sh \
  'retrievalMongodb/Test/runMain ponygirls.retrieval.mongodb.MongoRankRestrictionMeasurement'
```

### Physical Manifest evidence for a verifier

`MongoManifestReverse.reader` takes an explicitly bound Manifest `MongoRetrieval` and the caller's
`MongoStore.read` unit. It neither prepares nor writes. In the prepared simple-collation layout,
`heads` seeks the physical `_id` directory, checks canonical UTF-8 key, encoded source, and installed
root/pin agreement, and returns the source/incarnation/token and head without hydrating attributes.
`ranges` rechecks the exact head, live incarnation and installed sealed stage, then seeks that
root's whole directory, not the declared interval of slots. It checks each key against the stored
first slot and validates count/arithmetic; gaps, overlap and surplus remain visible to the caller.
The upper key is the successor of the directory prefix, not a suffix sentinel that can miss corrupt
rows. A continuation is exclusive; **only a successful empty page** proves that seek's exhaustion.

One call admits up to 1,024 rows and 2 MiB of projected BSON including binding/anchor facts and the
server-side size summaries. Both passes are bounded `_id` seeks in the same snapshot. The byte bound
is on materialized BSON, not bytes of unprojected fields read by the server. No separate lookahead
is needed: the next call is the proof, and an index stop key is charged on each seek. A range page,
including binding and anchors, reserves at most 2,058 documents and 2,070 keys, within the runtime's
25,000/100,000 limits. That budget is for one reverse page, not for other reads made by the borrower.
A call is bounded by the shortest of the caller's deadline, the configured statement limit (20 s
in production), and the runtime unit deadline (45 s in production, including any earlier work).
Excess and corrupt evidence refuse the whole page with `CapacityExceeded` and `Incomplete`;
deadlines stay typed. This reader does not certify anything about rows of a different snapshot.

In the owned-server boundary case (one-minute load 34.48), a late 1,024-head page at exactly
2,097,152 bytes took 22 ms (2,052 documents / 2,052 keys); one byte less budget caused a whole
refusal in 8 ms (sizing only for the page: 1,028 documents / 1,028 keys including binding).
A 1,024-range page took 14 ms (2,058 documents / 2,058 keys). Requests for 1,025 rows or
2,097,153 bytes refused before examining any evidence. The server used `_id` seeks; neither
accepted maximum approached half the production statement deadline. These counts describe the
fixture, not all possible command or network delays.

The caller must rebind the occurrence, source/incarnation, head and exact installed token on every
reopen; do not move a position to a different store. In one borrow compare each reverse head with
`manifestRecords(after, 1)`, including EOF. Walk ranges through an empty page, even for zero slots,
and check contiguity and the final end against the declaration. Missing evidence (`None`) is not
EOF. Until the join is wired and tested, the consumer has an unproved result, not a clean verdict.

#### Reviewed anchor and unit accounting bounds

The scan ceilings and per-page unit accounting above describe the initial reader; the following
supersedes them. Both witnesses now compare the exact token to independent live-fence, sealed
stage, and installed-version records. Head pages batch those exact `_id` reads and refuse the
whole page if even one anchor disagrees. BSON admission covers the projected anchors and their
sizing replies. A failing statement preserves the underlying error unless the caller deadline
has already expired, in which case the page reports `DeadlineExceeded`.

Document and key reservations are cumulative across reverse calls on the same borrowed unit,
including unsuccessful reads already sent. They do not account for reads made by other adapters.
The first reverse binding probe reserves an extra document and two keys because snapshot
selection may discard that probe's first reply and replay it at the committed floor. Including
this replay and index stop keys, a full range page reserves at most 2,061 documents / 2,076 keys;
a full head page reserves at most 8,197 documents / 14,354 keys. These are conservative ceilings,
not ordinary profiler counts. In one borrow, twelve full range pages fit but a thirteenth does
not; after twelve, 133 more ranges fit while 134 cross the 25,000-document bound once the replay
reservation is included.

In the owned-server fixture at load 43.03, a 1,024-head page at the inclusive 2 MiB limit took
63 ms with 8,196 documents and 8,196 keys examined, including anchors. A 1,024-range page took
13 ms with 2,060 documents and 2,060 keys examined. The fixture did not replay the binding probe.
Requests for 1,025 rows or 2 MiB plus one byte refused before any evidence scan. All accepted
maxima remained below half the production statement deadline.

The preceding caller-only deadline wording is superseded: at statement success or failure,
expiry of either the caller timer or the page's store timer gives `DeadlineExceeded`. A statement
that fails before either timer expires keeps its original failure.

The first probe now admits the possible discarded size summary before sending the statement,
alongside the replay's reserved document and keys. The unchanged reserved scan ceilings are
2,061 documents / 2,076 keys for a range page and 8,197 documents / 14,354 keys for a head page.
On the ordinary fixture, the exact-fit head page reserves 2,097,152 BSON bytes; the projected
BSON and sizing replies observed there account for 2,097,117 bytes, with the remaining 35 bytes
reserved for a replay. One byte less than the reservation refuses the whole page. A first probe
with room for fewer than both possible summaries is refused before it sends a statement.

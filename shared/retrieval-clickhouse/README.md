# Retrieval index on ClickHouse

`ponygirls.retrieval.clickhouse`: the retrieval index port of `shared/retrieval-core` (`RetrievalUnit`,
`RetrievalReads`; `RetrievalStore` of `shared/model-http`) on the ClickHouse storage engine of
`shared/clickhouse-runtime` (called "the engine" below; "the design" is
`docs/drafts/20261130-1730-clickhouse-storage-design.md`, section numbers in brackets). It is the first adapter on the
engine (owner decision Q261). Haystack's ClickHouse storage (`haystack.storage.clickhouse`) puts an item's projection
through it in the unit that writes the item; Haystack's server selects that storage by configuration. Beside the index
the module has the ledger of the manifests an index was built with (`ManifestLedger`, "The ledger of adopted
manifests" below), which no service uses yet.

```scala
import ponygirls.retrieval.clickhouse.*
val index = new ClickHouseRetrieval(namespace, profile: Option[RetrievalProfile], candidatesPerLeg, preferences: Option[PreferenceRows])
index.tables: List[StagedTable]                      // for engine.createTables(...): repeatable
index.migrate(engine): IO[Unit]                      // the namespace's rows at this binary's layout: repeatable, at every start
index.migrate(view: WriteView, beyond): Option[String] // one unit of the same, inside a unit of the caller
index.on(view: WriteView): RetrievalUnit             // inside the caller's unit of work
index.reads(view: ReadView): RetrievalReads          // inside a unit of the caller that only reads
index.units(engine): RetrievalStore                  // unit, read, claim, failureCode for the worker
PreferenceRows(kind, prefix, key: String => String, enabled: String, epoch: String, defaultEnabled)
```

`on` and `reads` are the counterparts of `PostgresRetrieval.on(connection)` and `reads(connection)`: they open no unit
of their own, so a service that commits its own rows with a projection puts both, and the account adapter's reads,
into one unit of the engine. `ClickHouseRetrieval.CandidatesPerLeg` is the production window (1000).

## What this store cannot serve

**8,193 matching candidates stop an ordinary word or Hybrid search; vector rank has no fixed piece-count
refusal and still scans the vectors.** The limits below are for Manifest, Chronicle's staged layout. The
reference is Chronicle on 11 December 2026: 6.9 million pieces at 768 dimensions, 22,624 sessions, one owner;
104 pieces at the median session, 2,643 at the 99th percentile and 80,096 at the largest. Counts below are
for what remains after scope, admission and the mode's consent/profile checks. `among` names sessions; it
does not relax a limit. The count of names is a separate input check (`SourceIds.Max`, 1,000 in
[`Retrieval.scala:328–331`](../retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala#L328)).

**How to read the evidence.** Code citations without a directory are in
[`src/main/scala/ponygirls/retrieval/clickhouse/`](src/main/scala/ponygirls/retrieval/clickhouse). `capacity`
means `unavailable/capacity-exceeded`, with no shortened result. Ordinary search has one adapter frame of
`SearchRows` = 8,192 candidates or `SearchBytes` = 8 × 1,024² charged bytes, whichever fills first
(`RetrievalStatements.scala:225–260,450–451`). T3 frames references after the cut, not bodies before it.
Store time or memory can bind before these limits: the default server statement timeout is 20 s, the HTTP
wait 25 s, and the snapshot allowance 60 s
([`ClickHouseEngine.scala:58`](../clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala#L58),
[`Units.scala:129–143,458,976–988`](../clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Units.scala#L129),
[`Tables.scala:7`](../clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Tables.scala#L7)). A default
statement timeout is `store-unavailable`; a snapshot expiry or explicit statement timeout is `unit-too-long`;
an expired whole-call deadline on a timed read is `unavailable/deadline-exceeded`. None sets a piece count.

**Measured, 11 December 2026.** [The owned-server runner](scripts/measure-read-limits.sh) installed valid
Manifest versions through the public port, with 768 Float32 components, a six-byte body and one `cobalt`
segment per piece, one owner and a reader admitted through a shared group. The piece sweeps used one session
and one six-byte metadata value; metadata sweeps used one piece and one distinct 30,000-byte ASCII value
per session. Vector rank used a completed chunk window; rank and search asked for one source. In the table,
`broad / among` gives wall seconds `@` starting one-minute load, in that order. Logs, in size order
8,192 / 8,193 / 120,000 / 160,000 pieces and 200 / 220 wide-metadata sessions, are `run.log` in
`target/validation-runs/read-limits.{nrZJeN,EaIA8v,V5turp,RdaI8s,mdLg28,PnapCn}`; the smaller record-page run
is `target/validation-runs/read-limits.i1h9ML/run.log`. At 160,000 the outer tool
stopped the run during `outstanding`; the other rows had completed. The same runner's `--broad-vector-rank`
follow-up ran only broad Semantic and Hybrid `Completed` rank on the same one-session shape. Builds at
240,000, 320,000 and 720,000 pieces took 671.353 s @ 49.80, 820.994 s @ 64.85 and 2,006.886 s @ 50.45,
respectively. The corresponding logs are `run.log` in `target/validation-runs/read-limits.{tACu8S,R5UX0y,VN0XEh}`.
Both ranks answered at all three sizes. No larger size was tried; the times do not establish a refusal threshold.
The owned servers and data were removed.

| Kind of read | Refuses when | How the refusal reads | Derived or measured | The reference corpus |
|---|---|---|---|---|
| Ordinary word `search`, broad / `among` | At **8,193 candidates** at the latest, sooner for wide rows. These are candidates after key prefiltering but before exact word scoring; a listing can read all scoped pieces. | `capacity` | **Derived:** `SearchRows + 1`; `RetrievalStatements.scala:225–260,323–346,450–451`. **Measured:** 8,192 answered (0.619 @ 55.65 / 0.421 @ 55.08); 8,193 refused (0.380 @ 52.87 / 0.282 @ 55.86). | Broad: no for a listing or a word with that many candidates. Named: the largest session can exceed the limit alone; the median and 99th percentile are below the row cap alone. |
| Ordinary Semantic `search`, broad / `among` | No fixed scanned-piece limit. It puts only one nearest piece per selected source in the frame, but scores the full compatible scan. A wide enough returned frame can also refuse. | `capacity` for the frame; a longer scan can hit store time/memory bounds. | **Derived:** `RetrievalStatements.scala:347–362` cuts at the configured window (`CandidatePolicy.candidatesPerLeg`, [`Retrieval.scala:99`](../retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala#L99): 1,000 by default), below `SearchRows`; this does not bound bytes. **Measured:** no refusal through 160,000 (2.873 @ 74.87 / 2.724 @ 85.61). | Broad: not established at 6.9 million. Named: the largest session is below the tested count, not a latency guarantee. |
| Ordinary Hybrid `search`, broad / `among` | At **8,193 candidates** at the latest, sooner for wide rows. The frame includes prefiltered word candidates and nearest pieces before the word window is cut. | `capacity` | **Derived:** `SearchRows + 1`; `RetrievalStatements.scala:225–260,342–362,450–451`. **Measured:** 8,192 answered (1.161 @ 54.57 / 0.954 @ 53.80); 8,193 refused (1.805 @ 53.85 / 1.028 @ 56.19). | Broad: no for a common word with enough compatible candidates. Named: the largest session can exceed the limit alone. |
| Word `rank`, broad / `among` | No fixed piece-count cap. The exact count and ranking run in SQL. An individual returned reference that cannot fit a frame refuses. | `capacity` for an unfit reference; otherwise store or caller time can bind. | **Derived:** `SearchBytes − 256` for rank frame content (`RankRead.scala:8–16,51–58`, `RankSql.scala:77–118`). **Measured:** no refusal through 160,000 (2.246 @ 74.87 / 2.136 @ 85.61). | Broad: not established at 6.9 million. Named: the largest session is below the tested count. |
| Semantic `rank`, broad / `among` | No fixed piece-count cap. Distances and coverage checks run over compatible pieces before the SQL cut; only selected refs travel. | As for word rank. | **Derived:** `RankSql.scala:121–175`, same rank framing. **Measured:** broad rank answered at 240,000 (12.581 @ 86.59), 320,000 (6.688 @ 55.15) and 720,000 (8.509 @ 51.93); no refusal observed. `among` answered at 160,000 (12.030 @ 84.84). | Broad: answered at 720,000 in this shape; the 6.9-million-piece reference corpus was not tested. Named: the largest session is below the tested count. |
| Hybrid `rank`, broad / `among` | No fixed piece-count cap; exact vector scan plus word selection, then framed refs. The bounded word policy is a ranking choice, not a capacity refusal. | As for word rank. | **Derived:** `RankSql.scala:121–175`, same rank framing. **Measured:** broad rank answered at 240,000 (16.300 @ 77.34), 320,000 (11.685 @ 56.90) and 720,000 (14.126 @ 58.60); no refusal observed. `among` answered at 160,000 (14.794 @ 79.71). | Broad: answered at 720,000 in this shape; the 6.9-million-piece reference corpus was not tested. Named: the largest session is below the tested count. |
| `members`, broad / `among` | No fixed piece or witness count; each clause scans and groups in SQL, then frames witnesses. | `capacity` for an unfit witness; store or caller time can bind. | **Derived:** `RankSql.scala:187–214`, `RankRead.scala:51–58,119–142`, same framing. **Measured:** no refusal through 160,000 (0.418 @ 88.53 / 0.287 @ 78.30), or through 220 distinct matching sessions (0.322 s @ 39.62 broad). | Broad: not established at either reference count. Named: the largest session is below the tested piece count. |
| `values` / `facets` | Metadata, not pieces. More than **300 requested buckets** is invalid; a legal page refuses above **8 MiB** of charged widths. | `invalid` for the limit; `unavailable` (no reason tag), `scoped retrieval values exceed the single-page read bound` for bytes. | **Derived:** `ValuesQuery.MaxLimit` ([`Retrieval.scala:390`](../retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala#L390)); each selected value of `b` bytes charges `floor((4b + 2)/3) + 96` (`ValuePages.scala:79–86,110–112`). For distinct 30,000-byte values the first width refusal is `floor(8 MiB / 40,096) + 1 = 210` buckets. **Measured:** 200 answered (0.396 / 0.341 @ 64.09); 220 refused (0.269 / 0.271 @ 39.62). | Not determined by the number of pieces or sessions; depends on metadata, page width and scan time. |
| `manifestRecords` | No corpus count cap; request at most **1,024 records**, with **8 MiB** for the selected headers and metadata together. One record alone can exceed it. | `capacity` | **Derived:** `ManifestWire.ReadPage`, `RecordBytes`; `ManifestRows.scala:46–49,72–77`, `StagedManifest.scala:183–221`. Prepared descriptions cap each metadata page, not the whole head (`StagedManifest.scala:735–770`): one head with 300 separately appended distinct 30,000-byte values needs `300 × 30,000 = 9,000,000` raw bytes, above 8 MiB before framing. **Measured:** over the same 200 wide records, requesting 64 answered (1.437 @ 39.33); requesting 1,024 refused (2.040 @ 39.33). | Smaller pages help only if each record fits. Session count alone cannot show whether the reference inventory is traversable. |
| `manifestPieces` | No corpus count cap; at most **1,024 pieces** requested per page. Each staged reply within the page must fit the engine's configured answer cap (**64 MiB per reply** in production). | `capacity` for count; `store-unavailable` for an oversized reply on a live snapshot. | **Derived:** `ManifestWire.ReadPage + 1` (`ManifestRows.scala:49`; `StagedManifest.scala:145–159,231–260`); [`EngineConfig.ProductionAnswerBytes`](../clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala#L58) is `64 × 1,024²`, enforced per staged reply by [`Units.scala:891–896,956–988,1094–1107`](../clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Units.scala#L956). **Measured:** at 160,000, 1,024 answered (0.505 @ 76.36); 1,025 refused (0.023 @ 76.36). | Page each installed session; search caps do not limit traversal. |
| `publishedVectors` | No corpus count cap; at 768 dimensions **1,022 pieces per page already refuse**, even ignoring ID bytes. Actual IDs can make the maximum smaller. | `capacity` | **Derived:** `min(1,024, floor((8 MiB − 256) / 8,214)) = 1,021`; `8,214 = floor((4 × (14 + 768 × 8) + 2)/3) + 3` with an empty ID, conservative framing and UInt64 component slots (`ManifestRows.scala:26–32`; `RetrievalViews.scala:69–76`; `StagedManifest.scala:302–345`). **Measured:** at 160,000, 512 answered (0.485 @ 78.30); 1,024 refused (0.097 @ 76.36). | Export in smaller pages; the whole session count is not a refusal. |
| `admissionAccounts` / `admissionMemberships` | No corpus count cap; at most **1,024 facts requested**, with a continuation at **1 MiB** of raw keys or earlier to fit the engine. | `invalid` for a limit outside the permitted range; shorter pages use `next`, not a refusal. | **Derived:** `AdmissionPage.MaxLimit`, `MaxKeyBytesPerPage` ([`AdmissionPage.scala:8–28`](../retrieval-core/src/main/scala/ponygirls/retrieval/AdmissionPage.scala#L8)); `AdmissionRead.scala:34–65` budgets rows plus lookahead from the engine answer limit. | Yes by page; no cap on how many sessions their owner can share. |
| `outstanding` (unchanged projection check) | No continuation; one snapshot must cover the entire actual comparison. Separate maintenance pages do not extend it. | `unit-too-long` for snapshot expiry. | **Measured:** no refusal through 120,000 (40.852 @ 52.37); no result recorded at 160,000 because the outer tool timed out, not an observed adapter refusal. Path: `RetrievalViews.scala:508–517`; `StagedManifest.scala:231–248,370–388`. | Not a broad search; a complete comparison is not guaranteed, even when separate maintenance pages work. |

Point reads (`visible`, `manifestHead`, `incarnation`, `stageStatus`, `collectionCheckpoint`) do not scan the
pieces of the corpus; admission work or a wide row can still cost time or bytes. On a bound Manifest with
valid arguments, `requireCurrent` and `accepted` both refuse `stale-claim` at any corpus size; there are no
retrieval claims (`RetrievalViews.scala:350–373,529–531`). **Direct differs:** ordinary search has the same candidate frame, but reads Direct
head and publication rows; T3 still frames refs, admission pages are layout-neutral, and the Manifest
maintenance pages are not Direct operations (`RetrievalStatements.scala:225–321`; `RetrievalViews.scala:48–81`).

A writer and a logical `collectManifest` step on one engine queue on its writer lane; on separate engines,
a concurrent mutating block can lose with `conflict-with-writer` rather than waiting on a source
lock, and physical collection by the normal inventory is not wired for Manifest (`ClickHouseRetrieval.scala:259`,
`StagedManifest.scala:913–973`, `CollectionTables.scala:9–22`, `RetrievalViews.scala:1043–1056`,
[`ClickHouseEngine.scala:66–79,125–140`](../clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala#L66)).
Collection beside a writer has not been demonstrated by the owned-server capacity runs.

`ManifestCollectionTables.in` is an opt-in inventory over the caller's snapshot. It validates each supplied Manifest
binding and discovers fixed, current, historical and pre-created targets once in the service's own database. An owned
server returned 0–3 vector widths in 87–183 bytes (11–19 ms); a response crossing the engine's 64 MiB answer bound
was refused before either floor or any delete. A full catalogue and overlapping writers have not been tested.
Chronicle does not call this helper yet; the Direct inventory and its callers are unchanged.

## What it guarantees

The port's Scaladoc (`RetrievalUnit`) is the contract; this is how each sentence is kept here.

- **One unit, one state.** Every call reads the state at the head its unit opened at, with the unit's own writes;
  what the unit writes lands in one block or not at all (the engine: I1, I4, I6).
- **At most one current claim of a job.** A claim is the job's row with a greater fence and a lease on the server's
  clock (`view.stamp`). Every call with a claim reads the source and the job at the unit's head and compares epoch,
  version, the digest of the chunks, profile, eligibility, expiry at the server's clock, the fence of the owners'
  preferences, the job's id, fence and run, and the lease. A call that writes commits relying on that lease
  (`relyOnLease`): the server refuses its block once the lease has ended, and the engine refuses it when anything was
  committed since the unit's head. Nothing can change between the check and the write [5.6].
- **A stale claim writes nothing.** The vectors of an `accept` are staged under a stage of that call alone, and are
  visible only through the `accepted` row the same unit commits. A unit that is refused (the claim was taken again,
  the lease ended, another writer committed first) leaves rows under a stage nothing names: `accepted` and every
  query reach vectors only through stages that rows name [5.6, the correction "B2"].
- **A publication is all or nothing.** It is one row that names the stage of the head's chunks and the stages of the
  job's `accepted` rows. Nothing is copied, so a lease cannot end inside a publication.
- **Scope before every limit, count and `pending`.** Scope (eligibility, archive, exact expiry, principal or reader admission, filters and explicit ids,
  and in an account-controlled index the owners' preferences) is evaluated in the statement that selects candidates, over the
  sources' rows at the unit's head: those of the namespace, or those under the id prefixes a query gives ("A
  query's id prefixes").
- **Durable when the unit ends**, against a crash of the server process (the engine; power loss was not tested).

### Admission readback

`admissionAccounts` lists enabled accounts; `admissionMemberships` lists stored edges, even for
accounts that are disabled. Direct and Manifest reads use the same rows, without binding or
checking a layout. All pages in one reading unit see its opening snapshot (or the engine refuses
an expired or collected snapshot); in a writing unit they also see that unit's changes.

The order is ascending ASCII of the stored key after the namespace prefix: unpadded base64url
of the account, or `base64url(account)/base64url(group)` for edges. This is not raw UTF-8 order
or a tuple comparison of the two encoded components: `-` sorts before the edge separator.
The cursor encodes to a strict `key > after` bound, whether or not its row still exists.

A page takes one ascending engine range on `control`, with an exact kind, namespace prefix and
exclusive bound on the `(kind, key, seq)` sort key. ClickHouse can prune earlier granules, but the
runtime still resolves versions of keys in the remaining range before limiting the answer; the
limit does not cap rows scanned. The range asks for one extra fact to detect continuation. Pages
hold at most 1,024 facts and 1 MiB of decoded keys; a smaller engine answer budget can shorten
them further. When two maximum-width range rows cannot fit, a compact snapshot query reads the
namespace's versions and projects one fact and whether a successor exists, followed by the engine's
floor check. It can return a short fact even when the successor would not fit. At the maximum limit
and production budget, enumerating 10,000 accounts and 10,000 edges takes 10 range statements each
with short keys, or 79 and 157 respectively with maximum-width keys, plus one opening statement if
both enumerations run in the same unit.

## What it owns

Rows of the service's `control` table. Every kind begins with `retrieval.`; source keys begin with the base64url form
(no padding) of the namespace and `/`, then the base64url form of the source's id. That form holds no `/`: two
namespaces never share a key, a namespace whose name begins with another's included, and keys of one namespace order
as the port orders ids. An adapter that shares the table takes another beginning for its kinds. The kinds below
are the index's (`ClickHouseRetrieval.Kinds`); the ledger of adopted manifests has another under the same beginning,
`retrieval.manifest`, with keys of its own form ("The ledger of adopted manifests").

| Kind | Key after the namespace | Body (JSON) | Typed columns |
|---|---|---|---|
| `retrieval.source` | `<id>` | `version`, `digest` (of the chunks), `target` (profile), `generation` (of the head), `count`, `indexed`, `indexedCount` | `s1` the stage of the head's chunks; `s2` the expiry as text that orders as the number; `n1` bits: 1 eligible, 2 archived, 4 parked; `n2` epoch; `a1` scope terms: `p` + digest of an audience label, `f` + exact `key=value` and `l` + its Unicode-folded value, and `o` + base64url admission owner; `a2` the owners' keys |
| `retrieval.admission-enabled` | `<account>` | empty | `s1` the account, base64url; absence means disabled |
| `retrieval.admission-membership` | `<account>/<group>` | empty | `s1` the account, `s2` the group, both base64url |
| `retrieval.job` | `<id>` | `id`, `run`, `fence`, `attempts`, `lease` (ms, server clock), `retry` (µs, caller's clock), `preference`, `queue` (where the job's row of the queue is, or `null`) | `s1` profile; `s2` `queued`, `running`, `complete`, `superseded`; `n1` the instant from which it is due, in µs (a queued job's retry, a running job's lease); `n2` epoch |
| `retrieval.due` | `<profile>/<48 binary digits>/<id>` | empty | `s1` `queued` or `running`; `s2` the source's expiry; `n1` the job's `n1`; `n2` the fence of the owners' preferences a running job was claimed under; `a2` the source's owners' keys |
| `retrieval.lex-rule` | namespace alone | `LexicalRule.id.specSha256` | `n1` chunk layout version (3) |
| `retrieval.layout` | nothing: the namespace alone, without the `/` | the layout's number | none |
| `retrieval.accepted` | `<id>/<job>/<stage>` | `stage`, `ordinals`, `digests`: what one `accept` added | none |
| `retrieval.publication` | `<id>` | `id`, `version`, `space` | `s1` the stage of its chunks; `s2` profile; `n1` chunks; `a1` the stages of its vectors; `a2` the keys of the owners of its version |

One job row per source: the job of a new head takes the place of the earlier one, with a new id and run, and the
earlier job's `accepted` rows are deleted with it. Audience labels are still compared by their SHA-256 digests,
in base64url form, as are indexing preference keys in the provided wiring. Raw attributes and admission facts
are exact, not digests.

Staged tables (`index.tables`), shared by every namespace of the database; a row carries the namespace and the source
in the forms above:

| Table | Columns beside `namespace, source, stage, ordinal` | Read through |
|---|---|---|
| `retrieval_chunks_v3` | `chunk_id`, `body`, `provenance`, ordered `segments`, `rule`, exact dictionary `terms`, `posting_data`, `term_keys` (bloom filter), `read_sizes` | a source's `s1` (not parked) or `indexed`; a publication's `s1` |
| `retrieval_parked_v3` | the same, no index | a parked source's `s1` |
| `retrieval_vectors_<dimensions>` | `embedding Array(Float32)`, no vector index | an `accepted` row's stage; a publication's `a1` |

A head projected while an owner refuses is parked: its chunks go to `retrieval_parked_v3`, which has no index, and the
indexed table gets no row of it. Once every owner allows, queries by words find it there by a scan; its
publication, or the next projection of the same version, copies its chunks to `retrieval_chunks_v3` under a new stage.

## Staged versions (Manifest)

Construct the index with `new ClickHouseRetrieval(namespace, profile, window, preferences, RetrievalLayout.Manifest)`.
The four-argument constructor still selects `Direct`. The global layout stays 3; Manifest's namespace rule digest
has a `:manifest-2` suffix. Its predecessor is refused with `config` even with no queued work, as is an
occupied namespace without a rule (including one holding only queue rows or a checkpoint). Rebuild such
Manifest namespaces rather than migrating them or inventing origins. Admission facts do not bind or check this
marker. Direct retains its statements, tables, queue and reads; no
Direct path declares or reads Manifest ranges, membership IDs, or metadata. The existing unbound Direct probe
can still inspect a fact but does not treat it as populated data.

| Manifest control kind (`retrieval.stage-…`) | State |
|---|---|
| `life` | Live or detached incarnation fence by source |
| `version` | Immutable version binding, latest attempt and installed bit; retained through attempt collection |
| `attempt` | Stage spec (including an optional exact parent), owner epochs, checkpoints, retirement flag and temporary inbound parent-pin count |
| `range` | One flat `(logicalFirst,count,originPart,partFirst)` slice (identity for fresh pieces); names its immutable chunk and optional vector blocks, with offered replay identity and stored digest summary |
| `piece-id` | Exact chunk ID key within the attempt, proved unique by seal; content digest for pinned visibility |
| `head` | Install receipt/pin, version binding, count and current metadata root; logical publication, no jobs |
| `description`, `pair-page` | Bounded header, owner epochs, preparation/attachment checkpoint and raw canonical pair pages with folded scope terms; retired request markers survive page collection |
| `queue`, `checkpoint` | Bounded detach discovery and unlink work, including replay of the last advancing collection request |

Manifest adds `retrieval_manifest_chunks_v3`, `retrieval_manifest_held_vectors` (E13 below) and (with a profile)
`retrieval_manifest_vectors_<dimensions>`.
A fresh piece writes one chunk row with the original T1 columns and, when present, one vector row. The vector
column carries unsigned binary32 bit patterns in the engine's `Array(UInt64)` column; the bits of a supplied
exactly widened half also round-trip. No second vector is kept. Readers reinterpret the bits and widen to
Float64 before the existing ClickHouse cosine arithmetic. Physical stage ordinals are part-relative; the range
projection translates them before any word/vector cut or membership grouping. It follows no parent links.
`visible` checks the current head, admission, live preference and (for hits) the sealed exact-ID entry; no
piece scan. Values/facets and point scope inspect only current metadata. Direct paths that make no store
request keep their answers even after another handle binds the namespace: account-controlled semantic
visibility without a profile is false, and uncontrolled owner backfill does nothing. A subsequent call that
does inspect the source or publication still refuses the incompatible binding. Completed rank compares the stored
join to the count on installed heads, independently of ranges and vectors; maintenance readback recomputes
digests from the actual pieces, consuming one bounded range before opening the next. `outstanding` also
compares one bounded range at a time. Range snapshots are declared over the namespace, so backlog and
historical row versions can dominate the cost even when only a few roots are admitted. Root filters exclude
old ranges and pair pages from the answer, not necessarily from ClickHouse's snapshot reconstruction.
The logical publication exists even for an incompatible or WordsOnly install,
but only compatible vector installs participate in ordinary semantic/Hybrid search; its pending is always zero.

Wrap a caller-owned writing unit as `engine.write(view => ClickHouseRetrieval.joint(view) { joint => … })`.
Use `joint.view(index)` for every participating namespace and the **same** `view` for service, authority and
preference rows. Authority probes must read that view and not mutate it; use monotonic per-owner preference
epochs; register the service claim's commit-time lease with `view.relyOnLease` where applicable. All guards
and pointers are decided in one engine slot: a newer preference, authority or caller commit invalidates the
slot. Do not mix earlier writers that bypass these guards. Make the joint exit the writing unit's exit: no user
code or catch between them. The scope restores its starting overlay and raises any caught port refusal;
the caller's final authority update likewise must fail the unit on refusal. `units(engine).unit`
supplies a scope automatically for a Manifest handle. Both paths use the writing view's configured engine
budget; admission of the combined unit at engine commit still includes caller effects. Bare `on(view)` can prepare or read, but a new install, prepared
refresh or purge outside a scope refuses `config`; a read-only replay of a still-current receipt is not a switch.
On `outcome-unknown`, ask for the same incarnation, token/checkpoint or receipt, never issue a fresh switch to
replace an unknown result. Do not retry using a different authority/policy fence without re-preparing.

Purging detaches exactly one incarnation immediately; its heads and tokens are unreachable when the slot
lands. The caller must fence any deferred service cleanup by that **old incarnation**, never source id alone.
The collection checkpoint survives restart. Collection unlinks one range (and its registrations), one pair
page, one exact-ID batch or one queued discovery step. Reachability is serialized at the same slot as new
writes. This is logical unlink only: the engine's pass over the configured stage tables reclaims unregistered
payload after both recorded floors permit it (production snapshot/staging horizons: 10 min/1 h). The pass is
not a bounded delete operation or a latency guarantee. For retained profiles, include their stage tables in the
collector's inventory.

`collectionBacklog` is a Manifest-only read (`config` on Direct). One aggregation over a namespace's queue at the
unit snapshot returns the exact live count and oldest origins overall and from purges. It includes the writing
unit's own puts and deletes, excludes superseded versions and tombstones, and reads no staged payload. It costs
O(selected queue versions plus the writing unit's queue overlay) and returns one scalar row under the engine's
normal limits. Origins use the store clock at first enqueue and pass to derived work without changing FIFO order.
This reports logical work, not pending physical deletion or a reclamation deadline. Backlog reporting does not
add admission between collectors and writers; keep Manifest collection quiesced while writers run.

### Carried ranges

No tables, kinds or existing staged rows change. `beginStage` pins the same-incarnation current parent by
incrementing the count on its attempt row (zero in existing whole-only rows), after checking owners, admission
owner, rule, profile and form. A carried append resolves at most one bounded set of the parent's own flat ranges.
It registers the same immutable stage names under the child, translating both the logical first slot and the
starting offset within each original part. It digests the actual components in logical order and keeps an exact
append replay receipt on the first child range. Seal verifies those ranges exactly like fresh ones, then releases
the temporary parent pin; an abandoned attempt releases it at the end of its bounded drain instead. Supersession
and purge can retire a pinned parent immediately, but its range map stays until the last temporary pin leaves.

Every live range is an engine stage registration. The collector can unlink an old range without dropping the
origin: it asks whether another flat range in that source incarnation still names the same physical stage. The
step reads at most one match, drops one range and reports a reclaimed part only for the last registration. The
lookup is scoped to the incarnation and may have to reconstruct its historical rows. The engine's slot CAS fences
this check against new edges; its two collection floors still protect older readers. Purge detaches the whole
incarnation, not just the parent. There is no chain traversal or origin metadata in a serving read. At versions 2
and 5 of the chain test a lexical search sends exactly four requests: opening snapshot, lexical binding point,
one selection over `retrieval.stage-head` and `retrieval.stage-range`, and the engine snapshot-floor check.

| Operation | Adapter limit/accounting (production engine may impose smaller configured bounds) |
|---|---|
| Header, pair page, inline describe | 128 KiB per control row, charged as JSON-escaped key/body/typed strings and arrays plus 512 bytes framing. Up to 256 canonical pairs per append or inline description. A prepared description has no inline pairs in its header. Append reads the previous pair page to check ordering; neither install nor refresh reads a pair page. Header and page charges are independent. Header preparation admits fixed fields first and meters owner epochs in bounded batches. |
| Whole append | Up to 1,024 pieces of at most 1,000,000 logical pieces/version. Up to 16 MiB combined staged JSON, with 512 bytes plus encoded namespace/source per staged row for framing; at most 1,024 chunk + 1,024 vector rows, two bounded control rows. The staged JSON is the INSERT **body**, not the 1 MiB request target; no oversized SQL literal or parameter is used. |
| Carried append | Up to 4,096 logical pieces and 16 intersected parent ranges per append. It consumes one origin at a time (each bounded by the whole-part payload cap), writes at most 16 flat range registrations and one stage checkpoint, and stages no chunk/vector bytes. Before writing, it checks that set against the configured row, byte and row-JSON ceilings, including the engine header. Split larger or more fragmented slices into more appends; if calls share a unit, the engine also checks their combined writes at commit. |
| Seal | One range/page each step (or the empty version), at most 1,024 payload points per column family; exact ID queries of at most 16 keys apiece, at most 1,025 control rows plus up to three to release a parent pin, at most 128.5 MiB by the independent row ceilings. Last checked summary and complete metadata coverage decide seal; no total payload read. |
| Exact keys and readback | Keys for stored version/request/piece identity admit 16 KiB raw UTF-8 before base64url, a transport cap, not an `invalid` source-id rule. Source/account limits are the port's 8,192 raw UTF-8 bytes. Maintenance: 1,024 logical pieces/sample or 1,024 head records, 8 MiB combined charged head and metadata rows for a records page. |
| Collection | One discovery, one range, one pair page or at most 256 exact-ID keys per step; at most 258 control rows plus the engine header. `reclaimedParts` counts unlinked origins, never claimed physical deletions. A lookup can scan historical rows beneath its prefix. |
| Switch | At most 16 new CAS operations across the scope and 8 rows per CAS. At entry admit the smaller of 128 adapter rows and configured rows minus one; admit the smaller of that row budget times 128 KiB and configured block bytes minus the 512-byte engine header. At production limits that is 129 rows including the header and 16 MiB plus header. Before each mutation meter the complete switch plan against the remaining row/block budget and the configured per-row JSON cap (at most 128 KiB). Costs are fixed head, stage, receipt, metadata and retirement roots, plus actual owner checks in groups of at most 16. The engine is authoritative for combined adapter and caller changes. |

The adapter's caps refuse `unavailable/capacity-exceeded` rather than truncate, including a single indivisible
piece, control row or request operand too large to represent. Part/page boundaries can be shortened before
submission. The engine allows 1,048,448 dated control row versions and 268,402,943 bytes per commit, at most
60 s per writing unit, 20 s server execution and 25 s HTTP wait per statement, and 64 MiB per production reply.
Request targets allow 1,048,576 bytes across 1,000 fields, 131,072 bytes per field; SQL text takes at most
262,144 bytes, or 131,072 bytes in the request target with own writes. The existing tighter read-side bounds
and caller deadlines below still apply when they govern the operation; engine failures keep their classes.

For T4D's 80,096-piece shape (roughly 1.3 kB of primary text, 768 single-precision components), full 1,024-piece
parts take 79 append and 79 seal units. Add creation plus description and stage headers (three if done separately),
one install and one unit per metadata pair page: 162 plus those pages, or 160 plus the pages with coalesced
headers. The largest payload-writing unit is one append, at most 16 MiB staged + 256 KiB control against the
engine's roughly 256 MiB block ceiling, not the entire session. This is layout arithmetic, not a latency or
compression measurement; more escaping/analysis or wider provenance can require smaller parts.


**Measured on an owned server, 10 December 2026.** `nix develop .#chronicle --command bash
shared/retrieval-clickhouse/scripts/measure-carried.sh` stages the fixed T4D shape: 80,096 pieces, three lexical
segments (1,300/220/80 bytes, empty delivered body), 768 Float32 components. It seeds a whole parent, installs a
child with 79,760 carried pieces in 20 slices and 336 fresh pieces in one part, then replaces it with a whole
version of the exact same content and digest. The stage times include preparing the description and stage
headers together (empty pair set); parent setup and precomputing the declared digest are outside the comparison.
Bytes are acknowledged HTTP INSERT bodies (payload + control), not disk or read traffic. One run, starting
one-minute load 76.60; no model, service-row, physical collection or production-latency claim.

| Phase | Carried: units / bytes / seconds | Whole: units / bytes / seconds |
|---|---:|---:|
| Stage | 22 / 4,701,483 / 54.528 | 80 / 1,089,863,103 / 78.869 |
| Seal | 79 / 45,034,626 / 177.597 | 79 / 45,026,992 / 182.680 |
| Install | 1 / 6,906 / 0.238 | 1 / 7,107 / 0.230 |
| Total | 102 / 49,743,015 / 232.363 | 160 / 1,134,897,202 / 261.779 |

Both seals verify each logical piece and write exact ID witnesses; carrying saves payload writes, not verification.

### Million-piece versions: count and read audit

The provisional `MaxManifestPieces` cap applies to ordinary begin and held restore through the same gate.
Direct projection keeps `MaxSourceChunks` (100,000; `RetrievalViews.scala:464`). There is no stored layout change. Declaration is not a
promise that every legal piece fits a leaf, that broad searches fit the answer envelope, or that a full
version can be kept in one writing unit. Audit paths below are under `src/main/scala/ponygirls/retrieval/clickhouse/`
unless qualified otherwise.

| Path | Capacity and cost as the piece count grows |
|---|---|
| `StagedManifest.scala:447–509`, `RetrievalViews.scala:724–735`, `ManifestRows.scala:155–167` | Ordinary begin and restore write scalar declarations (JSON `Int` count, cursor and digest); restore first requires equality with the offered held count and digest, not a second weaker limit. Live proof, policies, replacement retirement and optional parent pin add bounded rows, not per-piece work. Append/seal/install of a restore use the authenticated attempt, not a new caller count. |
| `StagedManifest.scala:18–23,591–690`, `ManifestRows.scala:34–40,86–87`, `ManifestSql.scala:25–40`, `shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Tables.scala:86,203` | Range starts fit ten-digit keys; control `n1/n2` are Int64 and payload ordinals are part-relative UInt32. Logical ends and parent ends are checked in Long before offsets and digest cursors are used as Int; SQL translates in Int64 before emitting UInt32. Appends write one leaf at a time (977 fresh leaves at full packing) or read and register up to 16 slices of up to 4,096 carried slots. Restore writes one ordinary chunk and one held-vector row per fresh vector piece. Its explicit legacy tie keys are Int64 JSON arrays per range only; missing keys sort after `Int.MaxValue`, and equal keys use JVM UTF-16BE ID order. Carry copies the clipped keys, not a version-wide array. |
| `StagedManifest.scala:105–179,692–729,774–811`, `ManifestJoint.scala:13–30` | Each seal reads one range, verifies its digest and adds one witness row per ID through point batches; checks are linear in pieces plus lookup/commit overhead. Packed restore seal admits one frame per column family; ordinary seal reads JSONEachRow. A million-piece fully packed vector build therefore persists one million chunk rows, vector rows and witnesses (three million total), not one row or commit of a million. Install/restore switch only roots, bindings and retirement state after a scalar completeness check. |
| `StagedManifest.scala:220–261,277–362,365–389`, `ManifestSql.scala:79–98`, `RetrievalViews.scala:69–81,508–517` | `manifestPieces` checks the widened end then reconstructs a bounded page slice by slice. `publishedVectors` verifies the current named hold and proof, limits to 1,024 pieces / 8 MiB packed, premeasures when the maximal ID width cannot fit, and preserves exact Float32 bits and legacy ties. No cumulative version-sized answer; the caller must page. `outstanding` may take an entire caller-materialized projection, but loops through stored ranges one at a time, short-circuiting on a mismatch. Full equality is linear plus seeks within one snapshot, with no continuation. A hit's visibility is a point witness check. |
| `StagedManifest.scala:863–979`, `CollectionTables.scala:9–22`, `RetrievalRows.scala:51–57` | Purge detaches one root and enqueues discovery. Collection discovers one header, unlinks one range (checks for another reference to its origin), removes one pair page or removes up to 256 ID witnesses per step. At least 4,884 range/ID steps for one fully packed million-piece attempt; the durable collection cursor is Long. History under the seek prefixes may make a bounded step expensive: ID batches reopen the same prefix without a key cursor, so later batches can traverse tombstoned keys (`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Units.scala:750–760`). `CollectionTables.in` requires the queue-layout row, not the lexical marker. Manifest `layOut` never writes that row (`RetrievalViews.scala:1043–1056`), so the inventory refuses a Manifest namespace. For a Direct namespace it inventories Direct chunks, parked chunks and discovered Direct vector dimensions only; **none** of the Manifest chunks, dimensioned vectors or held vectors is selected. An explicit pass supplied Manifest tables knows their range registrations and can remove unregistered origins once both floors allow. No inventory change here. |
| `RetrievalStatements.scala:225–260,323–360,450–451`, `RankSql.scala:29–55,75–99,111–159,187–214`, `ValuePages.scala:24–83` | Ordinary word/Hybrid search can gather every matching piece into an 8,192-row / 8 MiB payload frame; ordinary semantic search selects one slot per source but still scans and scores the admitted vectors. T3 exact rank, Hybrid and membership scan/join pieces and ranges in SQL; rank returns framed refs after cuts, membership grouped witnesses (not whole payload). Statement time, joins, snapshot reconstruction and sorting still grow with corpus/range/history size. Values/facets consume attached metadata, not pieces. |

`outstanding` must finish its complete comparison inside the engine's **single 60 s snapshot**. For a
matching vector projection it makes a range seek, a staged chunk read and a staged vector read per leaf;
each staged read also checks the snapshot floor (`RetrievalViews.scala:508–517`, `StagedManifest.scala:146–159,220–248,370–388`,
`shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/Units.scala:750–760,1069–1083`). For example,
200,000 matching pieces in 32-piece leaves need 6,250 × (1 + 2 × 2) = 31,250 sequential exchanges.
At an assumed 2 ms per exchange the reads alone take at least 62.5 s, before opening, metadata or comparison
work; the expired snapshot refuses `unit-too-long`. This is a calculation, not a measured refusal. The paged
`manifestPieces` measurements use separate snapshots and say nothing about whether full `outstanding` fits.

#### Owned-server measurement

`nix develop .#chronicle --command bash shared/retrieval-clickhouse/scripts/measure-piece-bound.sh`
runs three disposable datasets (`threshold`, `sample`, `million` can be selected individually). Three-component
versions have unique fixed-width IDs and one short matching word per piece; the 768-component sample uses
seeded non-repetitive Float32 components and three seeded lexical segments. Both use a one-source scope and
one metadata pair. Ordinary, carried and restored versions go through the public port; no stages or witnesses
are injected. The million-piece child carries 999,424 slots and replaces the final 576. Restore supplies
explicit, repeated and missing legacy tie keys and signed zero. Readback compares the rolling digest over
all slots; held export also checks each raw component bit and tie key. The collector reports logical unlink
separately from physical collection. It tries the configured inventory before an explicit test inventory;
the fixture uses 2 min horizons, not production floors. The temporary server is removed. Bytes below are acknowledged HTTP INSERT bodies;
peak disk is allocated space sampled between units about every five seconds and at phase boundaries, not cumulative wire bytes.
Requests count the instrumented adapter/engine wire, not the measurement's separate disk and table-count probes.

**Short-piece read edge (3 dimensions, 11 December 2026 UTC).** Each cell is wall
seconds @ starting one-minute load. All successful searches/ranks selected one source; semantic and Hybrid
rank had 1,000 vector-leg rows even though they returned one ref. Membership returned one witness, values
and facets the one `archive` pair. Ordinary lexical and Hybrid are first refused at exactly 8,193 matching
pieces in this shape (`unavailable/capacity-exceeded`); larger payloads can hit 8 MiB first.

| Read | 8,192 pieces | 8,193 pieces |
|---|---:|---:|
| Ordinary lexical | 0.595 @ 86.31 | refused in 0.508 @ 110.57 |
| Ordinary semantic | 0.922 @ 86.31 | 1.776 @ 110.57 |
| Ordinary Hybrid | 0.828 @ 84.68 | refused in 1.224 @ 115.01 |
| T3 lexical rank | 1.048 @ 84.68 | 1.484 @ 115.01 |
| T3 exact vector rank | 2.390 @ 84.68 | 3.004 @ 115.01 |
| T3 Hybrid rank | 3.574 @ 83.43 | 4.804 @ 114.05 |
| Values / facets | 0.153 / 0.145 @ 83.43 | 0.265 / 0.331 @ 115.49 |
| Membership | 0.325 @ 83.43 | 0.376 @ 115.49 |
| Last `manifestPieces` page | 1,024 in 0.152 @ 83.43 | 1 in 0.255 @ 115.49 |

A single 1,025-piece `manifestPieces` page refused `unavailable/capacity-exceeded` in both versions
(0.045 s @ 83.43, 0.095 s @ 115.49). That is a page limit, not a version-count refusal.

**100,000 pieces at 768 dimensions.** The stage used 768-piece leaves; timings are wall seconds @ starting
one-minute load, with longest unit and its load in parentheses.

| Phase | Units / requests | Payload + control bytes | Time (longest unit) | Peak disk bytes |
|---|---:|---:|---:|---:|
| Stage | 132 / 1,458 | 1,179,752,094 + 382,746 | 90.711 @ 103.99 (1.315 @ 103.99) | 1,838,047,232 |
| Seal | 131 / 7,693 | 0 + 50,970,221 | 224.356 @ 101.88 (2.225 @ 86.59) | 2,131,197,952 |
| Install | 1 / 12 | 0 + 3,027 | 0.342 @ 82.35 (0.294 @ 82.35) | 2,131,247,104 |

Linear wire estimate at one million: `B_sample × 1,000,000 / 100,000`, or **11,797,520,940 payload bytes**
(10.99 GiB) plus about **513,559,940 control bytes** for stage/seal/install. This assumes similar text,
IDs, component distributions and packing; fixed metadata/control costs do not exactly scale. It does not
predict disk or latency. The bare Float32 input alone would occupy 3,072,000,000 bytes; the staged UInt64
column before compression uses eight bytes per component and JSON INSERT encodes it in decimal.

Ordinary word/Hybrid refused `unavailable/capacity-exceeded` in 0.559 s @ 82.35 and 1.511 s @ 80.88;
ordinary semantic returned the nearest piece in 1.749 s @ 82.35. T3 lexical, exact vector and Hybrid rank
answered in 5.761 s @ 80.88, 5.494 s @ 77.93 and 15.788 s @ 76.33. Values/facets and membership answered
in 0.193/0.250/0.575 s @ 78.84; the last 672-piece manifest page in 0.496 s @ 76.69.

**One million pieces, 3 dimensions.** The whole version was installed and all 1,000,000 slots read back
with the declared digest. Ordinary lexical and Hybrid still refused `unavailable/capacity-exceeded`;
ordinary semantic and all T3 probes answered. Values/facets and membership still returned one value or
witness; successful search/rank selected `a0000000` (T3 vector leg: 1,000). There is no observed piece-count
refusal in those paths through one million for this shape. These are bounded results over one source, not a
latency guarantee for large vectors, wider scopes, or large/fragmented payloads. Stage history and host load
were different from the 8,192-piece runs; timings are not a throughput scaling curve.

| Read (wall seconds @ starting one-minute load) | Whole | Restored |
|---|---:|---:|
| Ordinary lexical / Hybrid | refused in 0.311 @ 64.81 / 0.809 @ 62.42 | refused in 0.745 @ 118.19 / 2.348 @ 119.14 |
| Ordinary semantic | 1.043 @ 64.81 | 2.853 @ 119.14 |
| T3 lexical / exact vector / Hybrid rank | 3.659 @ 62.42 / 2.835 @ 62.42 / 5.833 @ 59.82 | 4.834 @ 121.21 / 8.768 @ 118.31 / 11.285 @ 115.72 |
| Values / facets / membership | 0.215 / 0.174 / 0.388 @ 58.56 | 0.178 / 0.203 / 0.562 @ 118.65 |
| Last `manifestPieces` page (576 slots) | 0.167 @ 58.56 | 0.228 @ 118.65 |

On restore, the lexical and Hybrid rank ref changed to `a0999998` (the first ID with the lowest explicit
legacy tie key); ordinary semantic and exact vector rank still selected `a0000000` by distance.

| Phase | Units / requests | Payload + control bytes | Time (longest unit), seconds @ load | Peak disk bytes |
|---|---:|---:|---:|---:|
| Whole stage | 978 / 10,764 | 611,831,908 + 2,836,785 | 287.139 @ 113.79 (0.702 @ 113.79) | 679,985,152 |
| Whole seal | 977 / 73,249 | 0 + 512,980,107 | 1,700.644 @ 80.88 (4.079 @ 67.00) | 746,307,584 |
| Whole install | 1 / 12 | 0 + 3,033 | 0.318 @ 64.81 (0.282 @ 64.81) | 287,002,624 |
| Whole digest readback | 977 / 7,816 | 0 + 0 | 130.144 @ 58.56 (0.274 @ 54.17) | 287,006,720 |
| Carried stage | 246 / 7,107 | 352,292 + 1,394,092 | 134.220 @ 52.58 (0.933 @ 46.22) | 263,045,120 |
| Carried seal | 977 / 73,250 | 0 + 513,225,174 | 1,640.645 @ 46.22 (3.097 @ 77.73) | 369,893,376 |
| Carried install | 1 / 15 | 0 + 6,397 | 0.338 @ 74.61 (0.306 @ 74.61) | 317,472,768 |
| Carried digest readback | 977 / 7,816 | 0 + 0 | 109.871 @ 74.61 (0.397 @ 52.88) | 317,472,768 |
| Restore stage | 978 / 10,764 | 611,831,908 + 14,722,334 | 243.487 @ 42.36 (0.754 @ 43.69) | 953,815,040 |
| Restore seal | 977 / 73,249 | 0 + 513,864,347 | 2,068.620 @ 37.21 (3.686 @ 73.70) | 1,017,708,544 |
| Restore switch | 1 / 15 | 0 + 7,303 | 0.355 @ 118.19 (0.313 @ 118.19) | 494,927,872 |
| Restore digest readback | 977 / 8,793 | 0 + 0 | 210.804 @ 118.65 (0.778 @ 112.75) | 494,931,968 |
| Restore exact vector readback | 977 / 14,655 | 0 + 0 | 351.376 @ 89.48 (0.962 @ 101.28) | 463,351,808 |
| Purge current incarnation | 1 / 6 | 0 + 1,770 | 0.186 @ 68.58 (0.146 @ 68.58) | 176,738,304 |
| Logical collection and idle check | 14,675 / 149,632 | 0 + 1,308,257,821 | 8,539.543 @ 68.58 (2.429 @ 42.53) | 1,507,090,432 |
| Floor wait | 0 / 0 | 0 + 0 | 121.059 @ 43.45 (no unit) | 455,921,664 |
| Physical inventory lookup | 1 / 2 | 0 + 0 | refused in 0.061 @ 49.32 (0.034 @ 49.32) | 266,825,728 |

Logical collection advanced the checkpoint 14,671 times, unlinked 1,955 unique origins across the three
attempts, and reached idle. Only the detached life fence and collector checkpoint remained live among
Manifest control kinds. The first run ended after the configured inventory refused with
`IllegalStateException: collection requires a laid-out retrieval index`, before any physical delete.
Its store high-water sample was 1,507,090,432 bytes, during unlink.

**Physical collection follow-up.** A second full million-piece chain repeated logical drain to the same
checkpoint and origin count. The measurement recorded the same configured inventory refusal, then passed
`index.tables` explicitly to the engine on this disposable database only. The table-count probes each queried
all three tables directly, before and after the pass. There were no ended or unfinished mutations and no
further refusal. The fixture removed its temporary data after the run.

| Follow-up phase | Steps / engine requests | Control bytes | Time (longest step), seconds @ load | Peak disk bytes |
|---|---:|---:|---:|---:|
| Logical collection and idle check | 14,675 / 149,632 | 1,308,257,821 | 8,018.866 @ 66.30 (2.950 @ 92.38) | 1,475,952,640 |
| Floor wait | 0 / 0 | 0 | 121.040 @ 92.38 (no unit) | 260,603,904 |
| Configured inventory lookup | 1 / 2 | 0 | refused in 0.101 @ 102.78 (0.051 @ 102.78) | 239,259,648 |
| Pre-pass count | 1 / 0 | 0 | 0.053 @ 102.78 (0.015 @ 102.78) | 239,259,648 |
| Explicit physical pass and count | 2 / 1,288 | 686 | 52.169 @ 102.78 (52.066 @ 102.78) | 950,243,328 |

| Staged table | Before | After |
|---|---:|---:|
| `retrieval_manifest_chunks_v3` | 2,000,576 | 0 |
| `retrieval_manifest_vectors_3` | 1,000,576 | 0 |
| `retrieval_manifest_held_vectors` | 1,000,000 | 0 |

**Capacity verdict.** The current layout can stage, seal, install, carry, restore and read back 1,000,000
small pieces without a stored-format change. Exact bit and tie-key export also completed at that count.
The ordinary broad word/Hybrid response envelope limits serving first, independently of the declaration
cap; SQL exact reads can instead run into statement time and memory as the scan grows or dimensions widen.
Seal dominates publication time in this shape: it must reread every leaf and write every witness, including
on a mostly carried child. The collector inventory prevents automatic physical reclamation of Manifest
payload, so this is not evidence that repeated version churn is disk-bounded or that a million 768d pieces
are safe to serve in production.

### Held publication maintenance (E13)

Restore can import an exact held publication even when the target has no executable profile, its current
profile has different dimensions, or the owners have opted out. It writes the ordinary chunk origins and
flat range rows. Restored vector origins use `retrieval_manifest_held_vectors`, a dimension-independent
`Array(UInt64)` staged table registered by the same range column as ordinary vectors. Manifest startup
creates this table. It declares its registrations for physical collection, but the current inventory does not select it (see the count audit above). A range flag chooses the table; a missing flag means
an ordinary dimension-specific origin. No new control kind, layout number, or rewrite of T4 or carried
rows; Direct's inventory is unchanged. Upgrade Manifest readers and writers before enabling restore. An optional range array keeps explicit tie keys, including absent
keys (last); a missing array means dense logical slots. Carry preserves these fields on each clipped slice.
Equal ordinal keys compare chunk IDs in JVM String order: SQL uses UTF-16BE bytes so even supplementary
characters tie-break identically in a cut, evidence ordering and in-memory fusion.

The restore version binds the exact held identity; the attempt also binds the export checkpoint and the
full target stage spec. The five maintenance entrances use the same snapshot and joint refusal rules as
T4. A trusted `HeldProof` must authorize the actual `HeldAccess.Import` in that guard for every begin,
append, seal and new switch, including preparation replay. The adapter verifies its own incarnation,
authority, policy epochs, lexical/layout binding, vector descriptor and form, then verifies stored dense
coverage, exact unique IDs, analysis, vectors and the held digest at seal. It admits binary32 as exact
widenings (also for half-origin data), without renormalizing; signed zero and explicit ordinals are in the
content identity. The switch rechecks the exact head/metadata CAS, live authority and epochs, lease,
eligibility and expiry, complete metadata header and verified seal. It reads no payload or pairs. A still-current
receipt, including after a description refresh, does not recheck authority or proof or write anything.

Restore does not make old bytes servable. Search and rank select vectors only from live-consented,
compatible current vector heads in scope, before cuts and counts. `WordsOnly` does not select vectors even
when it holds them. Lexical search and Hybrid `Every` can use words of an incompatible head if admitted;
metadata and membership use their requested T2/T3 corpus. Both `Heads` and `Publications` metadata exclude
opted-out restored heads; the existing `Heads` behavior for ordinary installations is unchanged.
The existing trusted manifest metadata/digest reads never export components. `publishedVectors` verifies
the named current incarnation, header and seal, then calls `HeldProof` with the actual `HeldAccess.Export`
before reading components; it does not check consent or the executable profile. Its verification includes
complete slot coverage, exact original component form and the persisted ordinal binding. Missing required
payload is `unavailable/incomplete`, not a short page.

| E13 step | Bound and complete write set |
|---|---|
| `beginRestore` | Three rows (attempt, version registration, metadata attachment), plus at most one parent pin and five replacement retirement/queue rows. Header/row charge as above. |
| `restorePart` | Fresh: up to 1,024 pieces and 16 MiB combined staged JSON, one chunk row and at most one vector row per piece. Two control rows (range, checkpoint). Carried: 4,096 pieces in at most 16 ranges, one registration/slice plus the checkpoint, no staged payload. |
| `sealRestore` | One range/page, at most 1,024 exact ID rows plus the verified checkpoint and up to three parent-release rows. |
| `restore` | The ordinary fixed eight-row switch envelope across the same joint-scope budget; no additional payload/metadata rows. |
| `publishedVectors` | 1,024 logical pieces (or a verified empty vector head at `(0,0)`), at most 8 MiB or the reading engine's smaller `ReadView.maxAnswerBytes`, including framing. Admits the complete projected page before exchanging components; its control lookups use bounded reply frames too. No writes. |

Export reserves 256 bytes for reply framing. A piece with `d` components and a `k`-byte UTF-8 ID is
charged `floor((4 × (14 + k + 8d) + 2) / 3) + 3` bytes for packed binary, base64url and JSON array
syntax. Even at 1,024 pieces, 4,000 components and 16 KiB IDs that is 66,083,072 bytes with framing,
below `EngineConfig.ProductionAnswerBytes` (67,108,864); the adapter's independent 8 MiB cap is tighter.
If the component count alone cannot fit the lesser ceiling, the call refuses before opening a payload
range. If the upper bound from maximal IDs cannot prove the page fits, bounded scalar queries measure
the actual packed slices first. Each payload query checks the remaining budget again before serialization;
exactly one frame must cover every requested slice. Connection and other engine failures are unchanged.
Timed export gives each layout, header, range, size and payload statement the remaining time, capped by
what the engine supports. It checks immediately after each read (including the engine's own floor check),
around the caller's proof, and during decoding.

Ordinary seal, ordinary carried append and `manifestPieces` use the engine's existing JSONEachRow
staged reads. Restore seal and carried restore instead read the actual chunk and vector columns in
separate packed frames per origin slice. Each frame measures the serialized RowBinary tuple widths
(including the slots), charges base64url and JSON array syntax, and reserves 256 bytes for framing within
the view's `maxAnswerBytes`. On overflow only the measured charge travels; the operation refuses
`unavailable/capacity-exceeded`, not a transport failure. A piece whose packed form alone exceeds that
answer bound cannot be restored on that engine. Split larger parts or carried slices on a smaller engine.
On the production engine (64 MiB per answer, 16 MiB per staged part), no admitted part reaches the answer
bound. The joint scope also remembers a
stage-recording `StageTooOld` refusal: if caught inside the scope, the same failure escapes at scope exit
and the companion switch is rolled back.

All restore preparation control writes are admitted together against configured row count, block bytes and
individual row JSON, plus the engine header, before the first put or staged INSERT. The staged JSON is an
INSERT body; point, batch and slice operands use the engine's existing request envelope. A page outside
any adapter ceiling refuses `unavailable/capacity-exceeded`; callers may split it. Metadata preparation is
the independent T4 operation above. As elsewhere the engine admits the complete committing block including
caller effects.

**Measured on the ClickHouse lane's owned-server fixture, 10 December 2026.** Run
`nix develop .#chronicle --command bash shared/retrieval-clickhouse/scripts/measure-held-publication.sh`.
The target had no serving profile. The fixed 80,096-piece shape has the same 1,300/220/80-byte segments as
above, 768 Float32 components (including signed zero) and explicit legacy ordinals. The measurement uses
768-piece pages; readback compares every slot, ID, ordinal and component bit. One run, one-minute load
40.01 at start and 58.01 at finish. Bytes are acknowledged HTTP INSERT bodies, not disk or read traffic;
input construction, digest preparation and server startup are excluded.

| Phase | Units | Payload bytes | Control bytes | Seconds |
|---|---:|---:|---:|---:|
| Incarnation and metadata | 2 | 0 | 2,283 | 0.734 |
| Begin and append | 106 | 1,088,630,622 | 886,145 | 84.733 |
| Seal | 105 | 0 | 44,833,083 | 189.486 |
| Switch | 1 | 0 | 4,006 | 0.212 |
| **Total restore** | **214** | **1,088,630,622** | **45,725,517** | **275.165** |
| Readback | 105 | 0 | 0 | 33.905 |

## Scope and admission

Direct layout 3 stores canonical raw attribute pairs on the head (`f` terms), with aligned whole-value Unicode 16
lowercase `l` terms for substring matching. The admission owner is separate from the audience and the indexing
owners. Rebuild an incompatible namespace by replaying the authoritative projections and admission facts; a digest
cannot reconstruct a raw pair. Head metadata and admission facts count toward the engine's unit rows, bytes and
per-row JSON size. Membership updates do not touch sources or indexing state.

- `put`/`putAll` and `outstanding` retain/reconcile exact pairs as a set, validate them and read the named heads,
  under the same unit bounds as other projections. `describe` validates even without a head, reads one named head
  and, if its queue eligibility or expiry changed, the unfinished job. It writes the replacement metadata and
  any queue change without staging chunks or replacing publications.
- `setAdmissionEnabled` and `setAdmissionMembership` read one layout-neutral fact, and write or delete
  it only when it changes. A disabled account retains its group edges.
- Search scopes the snapshot's heads before either candidate window, total or `pending`; a hit pinned to an older
  publication still uses the current head's scope. Ranges compare the raw byte strings and need one witness for
  both bounds. Boolean formulas are evaluated in dependency order with one slot per shared subformula. Reader
  queries semijoin enabled accounts and group edges inside ClickHouse; only the reader key comes from the caller,
  not a list of readable owners. An explicit id set ignores the prefix hint. Wide id sets resolve exact keys in
  transport batches; each lookup returns only scoped head identities at the same snapshot before one global cut.
  Existing candidate and request bounds refuse oversized answers rather than shortening them.
- Both `visible` forms narrow the head lookup to a single key. Reader scope can still scan the namespace's enabled
  account and membership history, beside the reader-prefix lookups. The same snapshot supplies any indexing
  consent and publication or head pin required by the mode. Reader scope does not fall back to the audience.
- `values` and `facets` read scoped current head terms, including chunkless heads. `Publications` additionally
  semijoins installed publications with live indexing consent, without a profile or vector-space restriction.
  ClickHouse groups raw values, applies seek and order, and bounds the delivered page (300 rows combined for facets,
  and the adapter's 8 MiB wire envelope). Unrestricted reads need one selection. Admitted reads select and measure
  escaped UTF-8 bytes in the engine, retaining fixed-size identities of the selected buckets. After charging
  once, ClickHouse fetches only those buckets at the same unit snapshot. If a charge changes the ranking by
  moving an unselected bucket ahead, the admitted page stays exact. If a selected bucket disappears or its
  value or count changes, the page is refused as `invalid` before serialization.
  Those identities take room of their own (a stated limit, from the review of this path): the measurement answers
  one 64-character identity a selected bucket (at most 300, about 20 KiB), and the fetch after the charge sends
  them beside the scope's operands. An admitted page is therefore refused `unavailable` where the engine's answer
  bound is smaller than that measurement, or where the scope's operands leave less than that room in the engine's
  request envelope (1 MiB), although the page itself would fit; an unrestricted read needs neither.
  The deadline covers layout reads, scoped id lookups, page reads and the callback. Each read asks the server to
  limit execution to the remaining time, rounded up to a millisecond, without loosening stricter engine bounds.
  The primary query's HTTP wait is still the engine's (25 s in production). The separate floor check has its own
  engine bounds (20 s server execution, 25 s client wait in production). Either wait can outlast the remaining
  page time. The adapter checks the caller's time after each read and after the callback. A failure arriving after
  the caller's time is over is `unavailable/deadline-exceeded`, even if the engine refused first; an earlier
  failure keeps its class. The engine's request envelope also bounds transported operands, not the number of
  sources an account may read.

## Ranking and membership

`rank` and `members` read the caller's `ReadView`, including its own writes. The current head supplies T2
scope; the head or installed version selected by the read supplies indexing consent, stage and version. Neither
API reads bodies or provenance. The references describe the selection snapshot, not delivery authority; use
T3's revalidation rules if that snapshot or relevant state in the unit changes. These reads use layout 3's
existing rows and postings; they add no row kinds and do not change ordinary `search`.

- **Lexical rank** uses current admitted heads, including a parked head when now consented. ClickHouse evaluates
  the prepared predicate and integer credit on the exact stored frequencies and positions. For `BoundedPieces`
  it probes through 200,001 matches and takes eight by ordinal per source only above 200,000. It selects and
  pages groups using the best retained score; the cut preserves the exact source total.
- **Semantic rank** joins compatible publications by stage to their stored vectors, without ANN. It cuts nearest
  chunks or nearest distinct sources. Both the stored and query Float32 components are widened to Float64 before
  ClickHouse's `cosineDistance`, which accumulates the dot product and squared norms in Float64; every cut uses
  that same computed distance (clamped to [0, 2]), so near-ties need not agree with another store. `Completed`
  independently compares the manifest's admitted piece count and the readable vector join in the same statement;
  the final leg is counted before exclusions. An unreadable required piece or short leg is `unavailable/incomplete`.
- **Hybrid rank** also cuts an independent exact word window from the requested publication reach. The bounded
  policy probes through 10,001 exact matches (including zero-credit matches) and suppresses that leg above
  10,000. ClickHouse removes vetoed chunks after the union, numbers the remaining ranks, fuses scores and retains
  the requested evidence before selecting a page. All ties use the chosen source key, ordinal and chunk id.
- **Membership** uses the stored postings to group the exact witnesses of each effective clause by source. A
  veto at any chunk of a head suppresses its clause; installed-publication vetoes suppress only their own chunk.
  The adapter merges the source-ordered clause feeds so that `append` runs once per matching source, in source
  order, with matches in clause order. It retains a frame per active feed, not the membership of the namespace.

Every call checks the lexical binding (one statement with a binding, up to three in an unbound namespace).
Preflight measures the lexical-binding request that carries the largest indivisible scope's parameters and
scope table declarations, not the subsequent ID lookup. In a read unit, at the same statement timeout,
its target can be up to **619 bytes longer** than a single-ID lookup: the extra rule kind, prefix and digest
fields take up to 661 bytes (a namespace of 128 UTF-16 code units encodes to at most 512 base64url bytes),
while the lookup at that maximum prefix adds at least 42 bytes for its `skip` and singleton `among` fields.
A decreasing explicit timeout can add at most three bytes to the difference (622 in total). Thus a scope
at the edge can be refused before the binding request is sent even though the lookup alone would fit.

An explicit id set takes additional scoped lookups in batches: an id travels once, as an exact operand,
not again as a scan prefix. Beside the rest of the lookup the 1,048,576-byte target must leave room for one
`among` element: up to **10,948 bytes** with the singleton field's name, separators, brackets and quotes
(10,923 unpadded base64url bytes for a maximal 8,192-byte id, plus 25 framing bytes). A scope that
leaves less room than its particular id needs may pass binding preflight but refuse at lookup. In a unit
holding its own rows, external-data reads also carry the SQL and table metadata in the target rather than
sending the SQL as the request body. A later rank or membership request can therefore refuse after the
binding read succeeded; e.g., a 1,045,244-byte binding target followed by a rank target that would take
1,051,615 bytes. These capacity refusals return no partial answer and write nothing. If the refusal
escapes a writing unit, its earlier writes are not committed.

Only compact admitted head identities contribute to the global selection. One statement per answer
frame selects from the full admitted universe, with no per-batch candidate cut. Additional rank frames seek by the prior evidence position in the same deterministic
selection. Membership uses one statement per frame per effective clause. Every feed continues at a fixed-width
numeric position in its ordered results, so a maximal source id cannot grow a subsequent request. If exclusions
cannot travel with the main request, statements split the exclusions by the request preflight. For rank, those
statements report dense veto positions in the identical pre-veto union, then one mask removes them in fusion.
For membership, ordered veto feeds merge against head matches or against installed matching pieces before
retaining the first surviving ordinal. The engine follows successful snapshot statements with its floor check;
some failures, such as a timeout or snapshot refusal, need no second statement.

| Resource | Bound | How it splits or refuses |
|---|---|---|
| Request target, URL-encoded bytes | 1,048,576 total; 131,072 per field; 1,000 fields | Scope operands use unpadded base64url and split across fields. Scope itself is indivisible; e.g., sixteen 90,000-byte operands already take 1,920,000 encoded bytes before key prefixes and request framing. Use fewer or shorter operands. Explicit ids use measured batches, splitting on the engine's unsent-request preflight if scope leaves less room. Exclusions and independent membership clauses use the same preflight; a single scope or operand that cannot travel is `unavailable/capacity-exceeded`. |
| SQL and external data | 262,144 statement UTF-8 bytes (also the field limit when SQL travels in the target with own writes); 1 GiB external data | The generated SQL uses bound data, not a clause per id or exclusion. The engine includes its snapshot definitions and overlay data; actual unit failures (e.g. its own-row budget) retain their engine classification. |
| Rank veto mask | One bit per position of the globally selected union, in `ceil(N/8)` bytes, encoded in `ceil(4 × ceil(N/8)/3)` unpadded base64url bytes | Only sent for batched exclusions if at least one position is vetoed. The mask is indivisible; the same preflight checks it together with scope and the rest of the statement. In an empty scope the 1 MiB target would allow at most 6,291,456 positions even before field names and engine framing: about 6.29 million for Semantic, about 3.14 million per leg for a disjoint Hybrid union (actual threshold slightly lower). At legs of 1,000 and 20,000, disjoint Hybrid masks use at most 334 and 6,667 value bytes respectively. Even a normal leg can fail if a near-limit scope leaves less than the mask plus its field overhead. A smaller configured leg or a shorter scope can help; fewer exclusions do not shrink a mask if any veto remains in the same union. |
| Answer frame | Adapter budget 8 MiB (engine's production limit is 64 MiB), including 256 bytes for framing | ClickHouse measures the actual base64url RowBinary bytes plus three JSON array bytes per item. It emits the longest consecutive prefix that fits, then seeks for the next frame. One ref or witness that cannot fit a frame is `unavailable/capacity-exceeded`. There is no logical row limit on complete membership or `WholeWindow`. |

A caller's deadline is monotonic across all layout checks, scopes, cuts, frames and membership callbacks.
Statements ask the server for the remaining time rounded up to milliseconds. When unsent preflight reports a
smaller admissible explicit timeout, the adapter uses that tighter timeout, including the HTTP answer margin.
Only an engine with no usable explicit timeout keeps its default in that case. The server stops only at its execution
interrupt points. HTTP request/answer waits and the separate floor check retain the engine's own bounds (20 s server execution and 25 s client wait in production); the adapter
cannot interrupt them or a running callback. It checks the caller's clock after every read and callback,
and `unavailable/deadline-exceeded` takes precedence over any failure arriving after expiry.

### Internal rank restriction

A present `RankRestriction` is intersected with explicit `among` before any ID lookup. Bounded namespace
lookups apply current head eligibility, archive/expiry, attributes and live admission in the caller's snapshot,
including own writes. The subsequent statements bind just the admitted head generations: one exact set of
names, split across URL fields rather than into candidate windows. Direct reads admitted current heads for
Lexical and joins their keys to publications for Semantic/Hybrid. Manifest resolves the admitted installed
heads' logical ranges. The selected corpus still supplies consent and compatibility. Completion counts, both
cuts, the common-word probe, vetoes, fusion and continuation frames all use this same population.

There is no new source-count limit. In every phase the engine preflights the complete request including framing
and any own-write transport. No lookup or selection is retried after sending a failed statement. A selection that
cannot fit refuses whole with `unavailable/capacity-exceeded`; passing the lookups alone does not promise that
later requests fit. Present-empty selects no candidates after the same validation; absence uses the old path.

Restricted lookups are also batched against the engine's configured answer size before sending. Each admitted ID
can return one 54-byte JSONEachRow record (36 UUID bytes plus field name, punctuation and newline). A 16 KiB
answer bound thus permits at most 303 IDs per lookup even if more fit the request. This does not shrink the one
global selection or change the default measurements below, where the request field fills first.

**Measured, 12 December 2026.** On an owned server, `MeasureRankRestriction` planted 24,506 UUID heads per
layout, with one attribute and one piece with a 256-component Float32 vector per head, one owner, and a reader
admitted through its group. The optional overlay made one head ineligible. With 24,506 IDs offered, 24,506
intersected and 24,506 admitted (24,505 with the overlay), both layouts finished exact selection. Binding, 11
lookups, one final selection, the opening read and the intervening floor checks took 27 requests per call.

| Layout, view | Lookup targets total / largest (bytes) | Final targets Lexical / Semantic (bytes) | Semantic lookup / final wire time (s) | Wall time Lexical / Semantic (s) |
|---|---:|---:|---:|---:|
| Direct, read | 1,417,049 / 132,880 | 908,416 / 909,907 | 1.06 / 2.96 | 2.90 / 4.43 |
| Direct, own writes | 1,473,028 / 137,969 | 917,199 / 920,476 | 1.53 / 3.34 | 3.96 / 5.48 |
| Manifest, read | 1,418,171 / 132,982 | 908,514 / 909,911 | 2.22 / 6.55 | 4.94 / 9.29 |
| Manifest, own writes | 1,486,723 / 139,214 | 919,689 / 925,615 | 2.62 / 7.27 | 5.49 / 10.49 |

Targets include URL framing and the SQL when carried beside an overlay. Multipart bodies including their framing
were 725 bytes per lookup/frame in Direct and 767 in Manifest; without the overlay the bodies held SQL, at most
7,876 and 12,001 bytes respectively. With 512 of the 24,506 heads selected, one lookup sufficed and Semantic wall
time was 1.30 s in Direct and 4.74 s in Manifest. With all IDs offered and explicit `among` of 512, one lookup again
sufficed. This is a measurement of the head restriction and these piece scans, not a capacity claim for millions of pieces.

A direct bound head predicate with the existing array encoding fit 2,299 of these IDs (131,046 bytes in its
field), but 2,300 required 131,103 bytes against the 131,072-byte field ceiling. The full array would need
1,396,845 bytes in one field; even packed with a one-byte separator, the encoded source keys alone would need
1,200,793 bytes against the 1,048,576-byte target ceiling. Admitted UUID generations instead need 906,721 bytes
for all 24,506, before field and request framing. On 512 spaced IDs, namespace lookups took 0.21 s Direct and
0.31 s Manifest; key-prefix lookups needed four batches and took 0.63 and 1.19 s, reading 212,554 and 480,860
rows versus 81,292 and 156,255. On this spread, prefixes added requests without avoiding the granules.

**Measured whole-refusal boundary (Q599).** Keeping the overlay and a single 90,000-byte exclusion term on
Semantic rank, vary only the number of offered UUIDs. The successful near-limit path used the veto probe and
then the final selection; one more ID still passed every lookup but could not send either the combined selection
or its veto probe. The binding limit was the *target*, not the largest field or the multipart body:

| Layout | Last pass / first refusal (offered IDs) | Last pass / first refusal (admitted IDs) | Largest sent / required unsent veto target (bytes) | Wall time pass / refusal (s) |
|---|---:|---:|---:|---:|
| Direct | 23,666 / 23,667 | 23,665 / 23,666 | 1,048,551 / 1,048,588 | 4.70 / 1.45 |
| Manifest | 23,527 / 23,528 | 23,526 / 23,527 | 1,048,543 / 1,048,580 | 13.27 / 2.92 |

These are boundaries of the stated request shapes, not a fixed cardinality cap. The engine's exact envelope
applies to each continuation as well. Reproduce in the pinned shell on its owned server:

```sh
nix develop .#chronicle --command python3 nix/tests/with-owned-clickhouse.py bash scripts/backend-sbt.sh \
  'retrievalClickhouse/Test/runMain ponygirls.retrieval.clickhouse.MeasureRankRestriction'
```

## The queue of the jobs that can be claimed

A claim reads the queue, `retrieval.due`, and neither the jobs nor the sources of the namespace (slice R2, owner
decision Q295). `ClickHouseQueueSuite` holds what follows.

- **What has a row.** A job, while it is unfinished (queued or claimed), is the job of its source's head, and its
  source is eligible and targets the job's profile: what no passing of time and no account's preference changes.
  The row holds what the claim's statement decides by: the job's state, the instant from which it is due (a
  returned job's retry on the caller's clock, a claimed job's lease on the server's), the fence a claimed job was
  taken under, and its source's expiry and owners. Whether the job is due is then the statement's to say, at each
  claim: by the two clocks, the expiry, and the owners' preferences, which it reads beside the queue.
- **Written with the job, never after it.** Every writer of a job's row writes it through one function
  (`RetrievalWrites.settle`), which puts, changes or deletes the job's row of the queue in the same unit, and so
  does every writer of what the row holds of the source:

  | Call | The job's row | Its row of the queue |
  |---|---|---|
  | `put`, `putAll`: a new head, with a profile | the earlier job's row replaced by a queued job's | the earlier job's deleted; the new job's put, if the source is eligible |
  | the same, in an index without a profile | an unfinished job superseded | deleted |
  | `put`, `putAll`: a head that is kept, with another eligibility, expiry or owners | written again, unchanged but for where its row is | deleted (no longer eligible), put (eligible again), or changed in place |
  | `describe` of a live head with another eligibility or expiry | the unfinished job is unchanged except for its queue pointer | refreshed as for a kept head |
  | `backfillPublishedOwners` that queues a rebuild | the complete job's row replaced by a queued job's | put |
  | `claim` | running: fence, attempt, lease, the preferences' fence | changed in place |
  | `renew` | the lease | changed in place |
  | `accept` | not written (the unit relies on the lease) | not written |
  | `publish` | complete | deleted |
  | `fail` | queued, with its retry time | changed in place |
  | `remove` | superseded | deleted |
  | `purge`, `purgeAll` | deleted | deleted |

  An owner's preference is the account adapter's row and changes nothing here: a job whose owner refuses keeps its
  row, and the statement passes it over while the preference stands.
- **The order is the port's.** The statement takes, of the rows whose jobs are due, the one of the first source by
  id (`argMinIf` by the id's base64url form, which ends the key): whatever made a job due, and whenever. A queue
  ordered by the time from which a job is due would not keep that sentence: the contract claims sources projected
  in units of their own in the order of their ids, and a returned job whose back-off is over before a job that was
  queued earlier (`RetrievalContractTest`, two cases, on three stores).
- **What the key's digits are for.** They are the head of the unit that put the row (`view.head`), not a time. A
  row is put under the head of its unit, changed in place while it is there, and deleted; a deleted key is never
  written again. Units commit in the order of their heads, so a row put later has a greater key, and the least key
  a reader once found stays below every row put afterwards. The index's object keeps that bound in memory
  (`floor`), from what a unit of `index.units(engine)` found once it has ended well, and a claim declares the
  queue's table from it on: under at most 49 beginnings of keys, which cover the heads from the bound on and no
  other. The bound is kept with the head of the state it was learned at, and it is a bound for that state and the
  later ones only: a unit declares the queue from it when its own state is at that head or after it, and asks the
  whole queue otherwise (a unit that opened before the bound was learned and asks after it, as one poll of a process
  beside another: the rows deleted between the two states lie below the bound and are in the earlier one). A unit
  that took a row out of the queue before it asked leaves no bound. So a claim does not read the rows of jobs that
  were finished before the oldest row that is left; what was
  put after that row is read with every version of it that `control` holds, until the engine collects. A new
  object (a start of the process) reads the whole queue once. A unit that failed moves nothing: it may have read its own deletes.
- **What a claim sends**: the unit's opening read, the statement over the queue (and over the owners' preferences
  in an account-controlled index), the job's row and its source's in one read (`getAll`), the chunks of the head,
  the block, its read-back. Since every read of the engine checks the floor of collection, the statement over
  the queue and each read of staged chunks are followed on the wire by the engine's statement that reads the
  recorded floor (`shared/clickhouse-runtime/README.md`, "Every read checks the floor"): one statement more after
  each statement over declared tables and after each read of staged rows, here and wherever this README counts
  the index's own statements; a read of keys or of a range of keys carries the check in itself. And a unit that
  records a stage whose age passes, as `putAll` and `put` do for a head's chunks, reads the engine's own row,
  the stage floor
  of its head ("The stage floor" there; `ClickHouseProjectedAgainSuite` has that read after the unit's first
  staged `INSERT`). **A poll that finds nothing due** sends the opening read and the statement (with the engine's
  read of the floor after it, three statements on the wire), and no block: it takes no slot of the log. The same
  at 10 and at 10 000 jobs in the queue, and whatever the namespace
  holds beside them. The first claim of an object also reads the namespace's layout row, and where there is none,
  every job of the namespace once (below). This is `claim` in a unit of the caller. The indexing worker's poll is
  the store's own claim, which sends the same two statements for a poll that finds nothing due, from a unit that
  only reads ("The worker's poll").
- **What it still costs.** The statement reads every row of the queue from the bound on, with every version of it
  that `control` still holds. The bound is the oldest row that is left, so two things grow a poll. *The jobs that
  are unfinished*: each has a row, read at every poll. *The history since the oldest of them*: a job that was
  finished after the oldest unfinished job was queued left at least three versions of its row (put, changed by its
  claim, deleted; each renewal of its lease, each return by `fail` and each projection of a kept head that changes
  what the row holds adds one), and all of them are read at each poll until the engine collects: 3.2 rows read for
  a job that left exactly these three were measured ("A queue that holds jobs which cannot be claimed"). While every job is claimed soon after it is
  queued, the oldest row is recent and neither is much. A job that stays unfinished holds the bound at its row for
  as long as it stays. Which jobs stay, and what ends each (`RetrievalStatements.due`, `DueRow.of` and the
  writers):
  - *A job whose owner refuses*, in an account-controlled index: its head is parked, or was projected before the
    owner refused; the job is queued and the statement passes it over. It ends when every owner allows (the job is
    claimed), with a new head, a `remove`, a `purge`, or a projection that makes the source ineligible. With
    `defaultEnabled = false` every source of an account that has not allowed indexing is such a job: the queue
    holds a row for every parked head.
  - *A job whose source expired* and was not purged: the statement compares the expiry at each claim. It ends with
    a `purge` or a `remove` (a service's retention), or with a projection of a later expiry.
  - *A job that fails on every attempt*: `fail` returns it with a back-off of five minutes at the most, no number
    of attempts is final, and the job keeps its row and the row's key through every claim and return. It can be
    claimed, and is, each five minutes; it holds the bound all the same. It ends with a publication, a new head, a
    `remove` or a `purge`.
  - *A head without owners*, in an account-controlled index: no account's choice can allow it, the head is parked,
    its job is queued and the statement never lets it be claimed. It ends with a projection that names owners who
    allow (the same version is accepted while the row's owners are empty), a new head with owners, a `remove` or
    a `purge`.
  - Not such jobs: one whose source is not eligible or was removed (it has no row), one of another profile
    (another queue), a claimed job whose worker is gone (it is claimed again once its lease has ended).

  A poll reads all of this at each `pollIntervalMs`, and since slice R4 outside the queue of writing units ("The
  worker's poll"; the figures are in "Measured").

### The worker's poll: a look, then a unit

The indexing worker polls by the store's own claim, `index.units(engine).claim(leaseSeconds, now)`
(`RetrievalStore.claim`, slice R4), and no longer by `claim` inside a unit that it opens: such a unit may write, so
it waited in the process's queue of writing units and held it for as long as its statement ran, whether or not a job
was due. `ClickHousePollSuite` holds what follows.

- **The look.** A unit that only reads asks what a claim asks first: the claim's refusals in the claim's order (a
  lease outside its bounds; with a profile, an instant outside its bounds and the namespace's layout), then the
  claim's own statement over the queue, at the look's snapshot and with the server's clock of its opening read. It
  is one function for both (`RetrievalViews.queueHead`, which `RetrievalViews.due` and `RetrievalWrites.claim` go
  through), so the look finds a job due by the predicate the claim takes one by. What it finds of the queue's
  oldest row and of the layout it leaves the index's object, as a unit with a claim does: a poll moves the bound
  that the next one reads from.
- **Nothing due: nothing in the writers' queue.** The call answers None after the look: the opening read and the
  statement, and for the first poll of an object the layout's row and the namespace's jobs, as before. No unit that
  may write is opened, whatever the queue holds. So the poll neither waits in the queue of writing units nor holds
  it: it returns while a unit that writes is held open in the same engine and another waits behind it, and an
  engine that has only polled has not registered its writer.
- **A job due: the claim is decided again.** Only then is a unit that writes opened, and it makes `claim` as any
  unit does: its own statement, at its own state, takes the first due job by id that it finds itself. That is the
  job the look found, or another one when that job was claimed, published, removed or purged meanwhile, or none.
  Nothing is written on what the look saw, so no job is claimed twice, and a call that finds nothing left counts no
  attempt and no fence. Two processes whose looks found the same job each open a unit: one claims the job, and the
  other is refused `conflict-with-writer` where it read the same head, or decides again at the later head and
  takes the next job.
- **What becomes due between the two** (a lease that ends after the look's opening read, a job queued meanwhile)
  is found by the unit where one is opened at all, and by the next poll otherwise.
- **Refusals and failures.** A call that `claim` refuses (`invalid`, `config`) is refused by the look, where
  nothing is due and where a job is, and opens no unit that writes. The look fails as a unit that only reads fails
  (`unit-too-long`, `store-unavailable`, `store-fault`, the readers' admission) and leaves nothing; the unit fails
  as every unit does. `failureCode` names all of them.
- **What it costs.** A poll that finds nothing due reads what it read, outside the queue: every row of the queue
  from the bound on, with its history ("What it still costs", above). It takes one of the engine's reading slots
  for that long (8 at once in production, beside the service's queries). A poll that finds a job costs the look
  more than a claim in a unit of the caller does: one opening read and one statement over the queue, before the
  unit and outside the queue ("The poll as the store's own claim" in "Measured").

### The layout, and a store that an earlier binary wrote

Layout 3 requires a `retrieval.lex-rule` control row for each nonempty namespace, even without an embedding
profile. `put` binds it in the unit that first projects data; `migrate` may bind an empty namespace at startup.
Each operation checks the layout and digest against its current view, including writes that survived a caller’s `attempt`. An overlay marker observed during an earlier call is not a binding. If the marker is missing,
it checks for existing retrieval rows. Existing data without the marker, an incompatible digest, or another chunk
layout is `config`: stop the old processes and rebuild the retrieval namespace from authoritative projections.
An earlier layout-2 store is refused as `config` with a rebuild diagnostic; start empty or transfer from PostgreSQL.
There is no conversion of earlier lexical stages: no deployment has data on this store that must survive this change.
An abandoned stage that no control row names is not a namespace's data.

`retrieval.layout` records the queue's completed layout separately. Within a compatible lexical namespace,
`migrate(view, beyond)` retains the queue repair in pages of 1,000 jobs, with `migrate(engine)` running the units.
This does not make old lexical data compatible. Do not mix binaries writing different layouts.

## The ledger of adopted manifests

`ClickHouseManifestLedger(namespace)` is the port `ponygirls.retrieval.ManifestLedger` (`shared/retrieval-core`) on the
engine: the manifests the index of the namespace was built with, in the order of their adoption, as
`PostgresManifestLedger` is on PostgreSQL. The namespace is the index's. The port's Scaladoc is the contract; the
class's says how each sentence is kept here.

```scala
val ledger = new ClickHouseManifestLedger(namespace)
ledger.current(view: ReadView): Option[AdoptedManifest]       // in any unit of the caller, one that only reads among them
ledger.history(view: ReadView, limit): List[AdoptedManifest]
ledger.on(view: WriteView): ManifestLedger                    // inside the caller's unit of work
ledger.units(engine): ManifestLedgerStore                     // for code with units of its own
```

- **Its rows.** One kind in `control`, `retrieval.manifest` (`ClickHouseManifestLedger.Kind`), a row for each
  adoption. Key: the base64url form of the namespace, `/`, and the adoption's place in their order, from 1, in 19
  decimal digits: the keys of a namespace order as its adoptions and the last one is the current adoption. Body: the
  manifest's document (`manifest.json.noSpaces`). `s1` the manifest's id, `s2` `reported` or `declared`, `t1` the time
  in microseconds (the port bounds it to 1970 through 2200, which the column holds). A row is put once and never
  changed or deleted, and no staged table is the ledger's. The kind is none of `ClickHouseRetrieval.Kinds`: `purge`
  and `purgeAll` leave the rows, and a service that asks by those kinds whether a store holds anything asks for this
  kind beside them.
- **In the caller's unit.** `on(view)` opens no unit: an adoption is a row of the unit's one block, beside the
  caller's own rows and the index's, or it does not exist. `units(engine)` makes each unit of work a unit of the
  engine that may write, in the process's queue of such units also when it only reads; a caller that only reads asks
  `current` or `history` in a unit of `engine.read`, which waits for no unit that writes and sees nothing of one that
  is open.
- **What a call sends.** One read of `control`: a range from the namespace's last key backwards, of one row
  (`current`, `adopt`) or of the history's limit. An adoption adds the unit's block and its read-back; a manifest of
  the current adoption's id is answered from the read and sends no block, so its unit takes no slot of the log. The
  longest history a call may ask (`ManifestLedger.MaxHistory`, 1 000 adoptions) is one answer, within the engine's
  answer bound (64 MiB in production): a document has at most 16 384 bytes, and travels in at most twice as many.
- **Against another adopter**, by the engine alone: a unit commits only in the slot after the head it read. Of two
  units that read the same head, in one process or in two, one commits and the other fails `conflict-with-writer`,
  and nothing of it exists. Made again, it reads what the first left: a manifest of that adoption's id is answered
  and nothing is written, another one becomes the later adoption. Nothing waits between processes and nothing is
  locked.
- **Rows that the ledger did not write** are the fault they are on PostgreSQL, in the same words: a body that is no
  valid manifest (no JSON, another format, a value outside the manifest's bounds, a text beyond
  `EmbeddingManifest.MaxBytes`), or that is not, letter for letter, the compact document of the manifest it holds (a
  member stated twice, a space, another order or escape: what a reader of JSON takes for the same manifest), an `s1`
  that is not the document's id, an `s2` that is no source; and here a key under the namespace that names no place. A
  row's time is read as stored: nothing is decided by it. The call that reads the row fails with an `IllegalStateException`
  ("retrieval invariant: a row of the manifest ledger ..."), never with a text of the row, and the row is neither
  left out nor rewritten. `current` and `adopt` read the last row, `history` the rows it answers with.

### The ledger and the index's layout

The manifest ledger does not bind or migrate the lexical rule. Its rows alone do not constitute a retrieval
namespace. At startup validate the retrieval layout before adopting a manifest; an incompatible namespace is
refused even if it would otherwise use the same embedding space.

### What a start calls, and in which order

A service learns the profile of its index from the manifest it adopts, so it reads the ledger and adopts before it
constructs the index it serves with. `ClickHouseManifestLedgerSuite` makes a start in this order with a queue to lay out in a compatible lexical namespace.

1. `engine.createTables(...)`: the engine's own tables are all the ledger needs (`createTables(Nil)`); with the
   tables of an index of the namespace without a profile (`new ClickHouseRetrieval(namespace, None, ...).tables`:
   the chunks and the parked chunks) where the next step is made by that object.
2. The layout, before anything else is written, as before this release: the service's unit that records its own
   layout with `index.migrate(view, None)` and the units that follow it, or `index.migrate(engine)`. An index
   without a profile is enough for it: `migrate` reads the namespace's jobs and writes their rows of the queue by the
   profile each job names. An incompatible lexical namespace is refused here.
3. `engine.read(ledger.current)`: the adoption made last, or none.
4. The embedding service is asked what it serves, with no unit open: a unit is bounded (60 s) and one that may write
   holds the process's queue of such units.
5. `ledger.units(engine).unit(_.adopt(manifest, source, at))`, or `ledger.on(view).adopt(...)` in a unit of the
   service's own. The adoption is decided again at that unit's state: where another process adopted meanwhile, the
   unit answers that adoption for a manifest of its id, and fails `conflict-with-writer` where both read the same
   head; it is made again then.
6. `new ClickHouseRetrieval(namespace, Some(the profile of the adopted manifest), ...)`, `engine.createTables(index.tables)`
   for the table of its vectors, and the start goes on as before (the service's projection of what it holds).

## Sources projected again

`outstanding(sources)` and `putAll(sources)` are for a caller that holds many sources and projects them again, as
Haystack does at every start. On this store a read of a row costs a statement whatever it returns, so both read the
rows of many sources together, by ranges of keys with a limit, and never one by one.

- **How the rows of a set of sources are read** (`RetrievalViews.held`). The keys of the sources are put in key
  order, which is the order of the ids' base64url form. A read asks for the rows from the first key that is not
  answered yet on, as many as keys are not answered and 1 000 at the most (`RowsPerRead`); it answers every key up to
  the last row it returned, and every key when it returned fewer rows than it asked for. Sources that no other
  source of the namespace lies between are read by one statement for each 1 000 of them; a source that others
  separate from the one before it costs one statement more at the most. A caller whose own order is another one
  (Haystack's items order by their qualified ids, not by the base64url form) asks for runs that the index holds in
  a few pieces: 11 ranges of the sources for the 8 pages of 3 000 items whose ids end in digits, and 45 for the 25 pages of 20 000 were measured there.
- **`outstanding`** reads the sources' rows so, makes `put`'s own checks over them (`projecting`, the code `put`
  runs), and reads the publications of the sources that have a row the same way, in an account-controlled index.
  The owners' preferences are read only where a head that is kept is parked, in one statement for all such heads.
  For sources the index holds as they are projected: two ranges of keys in an account-controlled index, one
  otherwise, whatever their number up to 1 000.
- **`putAll`** reads the sources' rows so, then for the new heads the owners' preferences in one statement (1 000
  owners a statement, `OwnersPerStatement`) and the jobs they replace by ranges of keys. What is left for each new
  head is the statement that stages its chunks, synced as every staged `INSERT` is (16 to 18 ms at the median here), and,
  where the index has a profile and the source had a head, one range of the rows of its earlier job's accepted
  vectors. A call that names a source twice is made source by source, as `put` of each.
- **`put`** of one source is as it was: a point read of the source, a statement over the owners' preferences for a
  new head, the staged `INSERT`, a point read of the job. It runs the same checks and the same writes as the two
  calls above (`projecting`, `write`).

Measured through Haystack's start (`haystack/server/README.md`, "The projection at a start"): of 3 000 sources of 7
chunks each, a unit that projects 32 items again sends ten statements beside its 32 staged `INSERT`s, five of them
the index's (two ranges for `outstanding`; a range of the sources, the owners' preferences and a range of the jobs
for `putAll`).

## Sources purged together

`purgeAll(ids)` is for a caller that deletes many sources in one unit, as a retention pass deletes a part of a room's
old messages. A `purge` reads three keys (the source's row, its job, its publication) and one range (the rows of its
job's accepted vectors): four statements a source, in a unit that holds the writers' queue. `purgeAll` reads the same
rows as the rows of many sources are read above (`RetrievalViews.held`): the sources' rows, their jobs and their
publications by ranges of keys with a limit, and the accepted rows by ranges of 1 000 rows from the first source on
(`acceptedOf`: a source's accepted rows are neighbours, in the order of the sources).

- Sources that no other row of the namespace lies between cost four ranges, whatever their number up to 1 000 (and
  up to 1 000 accepted rows from the first of them on). A room's messages are such neighbours where a service gives
  them ids that begin with the room and go on with the message's number, as Blabber's `SearchSource` does.
- A source that other rows separate from the one before it costs one range more of a kind at the most, and of a kind
  only where a row of that kind lies between: never more statements than the purges one after another.
- Only rows of the sources named are deleted. A range also returns the rows of sources that lie between them, and
  those are passed over. An id given twice is one source; no id is no statement.

## A query's id prefixes

A table of a unit's state costs a read of every version of its kind under its prefix, whatever the statement then
filters (the engine), and without a hint the tables of a query are the namespace's: every source row for a query by
words, every source row and every publication for a semantic or hybrid one. A query may say where its scope lies
(`RetrievalQuery.under`, `IdPrefixes`: beginnings of source ids that hold every source it may see, as the rooms of a
chat's member do where a source's id begins with its room). The port's sentences are in `RetrievalReads.search`; this
is what the store does with them.

- **What is read.** Each prefix gives a beginning of keys (`RetrievalStatements.under`): the namespace's beginning and
  the characters of the prefix's base64url form that every longer id keeps. Where the prefix's UTF-8 bytes are a
  multiple of three that is the whole form, and exactly the keys of the sources under the prefix begin so. Otherwise
  the last character is left off, and the keys of the ids that differ from the prefix in the last two or four bits of
  its last byte begin so too: more is read, never less. Beginnings that another one holds are left out, so no key
  begins with two. The statement's tables are declared under the beginnings, 128 a table (the engine's bound for
  one), several tables read as their union (`sources_0`, `sources_1`, ...): the sources' rows for a query by words,
  the publications as well for a semantic or hybrid query. Scope is evaluated over those rows as before; the chunks
  and the vectors are read through the stages that the rows in scope name, as before.
- **It is a hint.** When the prefixes hold the query's scope, the page, the count and `pending` are those of the
  query without them. When they do not, the sources whose keys begin with none of the beginnings are left out, and
  the count and `pending` are of what was read. No source outside the scope is found under any prefixes.
- **What fits a statement, and what happens otherwise.** A statement takes at most 512 terms on beginnings
  (`RetrievalStatements.MaxPrefixTerms`) that travel in at most 131 072 bytes (`MaxPrefixBytes`, what the server
  takes of one field of a request). So a query by words reads under as many prefixes as the port lets a query give
  (512), and a semantic or hybrid query, which declares two kinds, under 256. If the prefixes alone exceed their
  bounds, or the complete hinted request fails the engine's preflight, the query sends the unhinted statement.
  It reads the namespace, which is always right and costs what the namespace holds. A hint never fails a query
  that would be answered without it.
- **Statements and fields.** A page is one candidate statement beside the namespace identity check, the unit's
  opening read and the engine's read of the recorded floor. For each kind it declares under P prefixes in T tables,
  the request takes P + T - 2 more fields than a query without prefixes. Long lexical disjunctions travel as one
  nested array parameter so a valid word plan fits beside the scope hints.
- **`visible` and `outstanding`.** `visible` reads the one source it is given by its key and takes no part in the
  prefixes; `outstanding` takes no query.

## Search rules of this store

`ponygirls.retrieval.lexical.LexicalRule` is the analyzer, query compiler and exact evaluator. ClickHouse has no
word tokenizer, parser, stemmer or word scorer. Each indexed or parked chunk keeps its ordered raw segments
separately from the embedding body and provenance. The source content digest includes `segmentsDigest` (raw order,
case and boundaries). A publication names the immutable indexed stage, never the current head in its place.

- **Representation.** `terms Array(String)` stores complete library terms, `term_keys Array(String)` their complete
  SHA-256 prefilter keys in unpadded base64url. For each term, `posting_data Array(UInt64)` keeps its distinct-origin
  frequency, plain position count and positions, then parts count and positions. A position is `(segment << 32) |
  ordinal`. Index size grows with term bytes and occurrences; nothing clips a term or the position lists. Chunk
  inserts are grouped by row count and weight, including UTF-8 bytes of all strings and 8 bytes per packed integer.
- **Lexical.** Scope selects immutable stages. For each positive clause `hasAll(term_keys, necessaryKeys)` narrows
  the chunks to read, OR across clauses. More than 16 branches are passed as one array disjunction. An empty positive
  requirement means no safe narrowing. On indexed chunks the pinned server supports the bloom skip index for direct
  `hasAll` (in `EXPLAIN indexes=1` on 100,000 distinct single-key rows, one of 12 granules survived). Parked chunks
  use a scoped scan. A key match, even an exact key-array match, never decides membership or credit. The process
  runs `LexicalRule.evaluate` against the stored postings: a nonmatch and a zero-credit match are distinct. A listing
  or negative-only search can read every scoped chunk. `total` counts matching sources before paging.
- **Semantic and hybrid.** Exact cosine distances over the scoped publication vectors, double arithmetic over the
  stored single-precision components. The semantic window is the nearest source representatives, the lexical window
  the highest positive-credit chunks. A typed minus cannot veto a nearest candidate. `Fusion.rank` orders the union
  by credit and distance, breaks ties by encoded source id then ordinal, and keeps one best chunk per source. Scope,
  publication and pending refer to the same snapshot. `visible` tests delivery eligibility, not textual membership.
- **Read refusal.** `read_sizes Array(UInt64)` keeps the exact RowBinary lengths of the chunk fields for semantic
  search, search with postings, and full staged replay. The candidate statement charges the lengths of the dynamic
  source and head/publication names, fixed tuple fields and base64url framing before serializing any bodies. If the
  whole set fits, the payload pass in the same snapshot returns it for exact evaluation. See
  [What this store cannot serve](#what-this-store-cannot-serve) for the read limits.

## Account-controlled indexing

`PreferenceRows` tells the index where the account adapter's preference rows are in `control` and how to read one:
the kind, the keys' beginning, the key of an account, and two ClickHouse expressions over a row's columns (`enabled`:
1, 0 or `NULL` for "the service's default"; `epoch`). Its Scaladoc is the contract. The index reads those rows in its
own statements, through the engine's entry point, at the snapshot of the unit that asks; it keeps the accounts' keys
with a source and with a publication. A missing row is an account that made no choice.

The account adapter of `shared/service-auth-clickhouse` publishes these values for its own rows
(`ponygirls.auth.clickhouse.IndexingPreferenceLayout`: choice and override in `s1` and `s2`, the epoch in `n1`, the key
the SHA-256 of the account's id), and a service that wires both passes them as they are:

```scala
PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Haystack), IndexingPreferenceLayout.key,
  IndexingPreferenceLayout.Enabled, IndexingPreferenceLayout.Epoch, policy.defaultEnabled)
```

This module's main code depends on neither that adapter nor the account library. `ClickHouseAccountLayoutSuite` runs
the index over rows written through that adapter with that layout; `ClickHouseSearchSuite` runs account control over
two stand-ins, rows that keep choice and epoch in typed columns and rows that keep choice, override and epoch in a
JSON body.

## Failures

| What a unit of `index.units(engine)` fails with | Is |
|---|---|
| a `RetrievalError` | a refusal of the port; `stale-claim` also when the server refused the unit's block because the claim's lease had ended (the engine's `lease-ended`) |
| `StorageFailure`: `conflict-with-writer`, `outcome-unknown`, `unit-too-long`, `unit-too-large` | the engine's; expiry at a page's shorter statement bound is `unavailable/deadline-exceeded` |
| `ClickHouseFailure`: `store-unavailable`, `store-fault` | the engine's, passed on; nothing of the unit exists. The port has no class for a store that may take the unit later, so its callers take them for an unknown outcome |
| `RuntimeFailure`: `admission-full`, `admission-timeout`, `runtime-closed` | the engine's queue or admission: the unit did not start |

`failureCode` names all of them. A caller that uses `on` in units of its own maps `lease-ended` the same way.

## Limits, and port sentences this store keeps differently

- **A unit is bounded** (60 s, 1 048 448 row versions, 256 MiB: the engine). `put`, `remove`, `purge`, a claim and a
  publication write a handful of rows. A `purge` and a new head delete one `accepted` row for each `accept` of the
  source's job; a `purgeAll` deletes the rows of each of its sources in the one block of its unit (256 published
  sources: about a thousand row versions).
- **What travels as a parameter travels in the request line** (`http_max_uri_size`, 1 MiB by default): a source id (at
  most 8 192 bytes by the port's bound, `RetrievalChecks.MaxSourceIdBytes`: its key is the namespace's key, `/` and
  at most 10 923 letters, about 11 KiB of the 131 072 bytes the engine takes of a key in a read, so the engine refuses
  no key of an id the port admits; a longer id is `invalid` before anything is sent, where before the bound its key
  travelled, and from about 98 000 bytes of id on the engine refused it with a bare argument error), the positive digest keys of a
  query, its vector, its principal terms (44 characters each, whatever the labels' length), and raw filter operands
  (base64url, split across fields when needed). So do the keys of the owners one statement of `putAll` or
  `outstanding` asks the preferences of (1 000 at the most, 64 characters each with the account adapter's keys).
- **One answer is bounded** by the engine's answer bound (64 MiB in production): a page of hits with its chunks, a page
  of a claim’s chunks, and a range of `purgeAll`'s accepted rows. That range is 1 000 rows from the first named
  source on, whatever they weigh and whichever sources they belong to (`acceptedOf`), where `purge` of each id reads
  only its own source's rows. An accepted row holds a digest of 64 characters for each vector of its accept, about
  75 bytes a vector: with accepts near the 1 024 vectors the worker admits, a row is about 75 KB and one range about
  75 MB, beyond the bound; the unit then fails `store-unavailable` at every repeat while `purge` of each id is
  answered. With the worker's batch of 4 and one source a message a range is about 0.3 MB. Not bounded by weight yet.
- **`accepted` of a claim of another profile's job** is `unavailable` ("no profile for the claim"), as `accept` is in
  every store: the vectors are in the table of the profile's dimension, which an index of another profile does not
  read. The in-memory index and PostgreSQL return them.
- **Immutable contents.** A version pins the original id, body and provenance of each chunk plus the digest of its
  ordered raw lexical segments. A lexical rebuild is not a new source version.
- **P8, P9** of the design (ranking, the semantic leg): stated above. **P14**: the lease is on the one server's clock.
- **Direct `purge` removes live rows, not their bytes.** Queries, claims and later projections cannot reach the
  purged data, but the engine must collect obsolete rows and payload to remove their bytes. `remove` and a replaced
  head also leave obsolete payload. Read cost can grow with the history until the engine collects. For Manifest,
  see [the collector's inventory limitation](#what-this-store-cannot-serve) and the physical collection follow-up above.
- **Claim and parked promotion** inspect the next 500 stored replay widths and read a prefix of at most 1 MiB
  of RowBinary data. A single larger row travels in 1 MiB slices and is reassembled before decoding. Each answer
  carries base64url plus at most 500 row headers (under 1.5 MiB); the UTF-8 bytes of a body or segment are not
  JSON-escaped again. The engine must admit these frames and, for search, the 8 MiB candidate payload plus its
  envelope. Claim still holds the whole returned input in process, and the engine's unit deadline still applies.
- **A worker's poll reads the queue's history at each `pollIntervalMs`, outside the queue of writing units.** It is
  the store's own claim ("The worker's poll"): a unit that only reads, its opening read and one statement over the
  queue of the jobs that can be claimed. It holds the writers' queue for nothing; it costs the server its read, and
  one of the engine's reading slots for as long. While no unfinished job precedes the history that the statement
  reads, that is 34 ms at 100 000 sources (it was 319 ms, in the writers' queue, while a poll read every job and
  every source of the namespace). With one job that cannot be claimed queued before 100 000 others were finished
  it is 191 ms: until the engine collects, a poll grows with the queue's history since the oldest unfinished job,
  and after it with the unfinished jobs alone (173 ms at 100 000 of them, measured in a unit of the caller: "A
  queue that holds jobs which cannot be claimed"). A poll that finds a job due is that look and then the claim's
  unit, which holds the queue as a claim did ("The poll as the store's own claim").

## Measured

Historical measurements below predate lexical layout 3. They do not measure key narrowing, posting transfer or
in-process exact evaluation, and statement counts predate the rule check.

On the runner's owned server (nixpkgs ClickHouse 26.10.4.207, a process on this host, 128 cores, data on the root
disk, ext4 on a virtual disk), through `index.units(engine)` with the engine's production bounds, by
`scripts/measure.sh` (`MeasureLatency` in the test sources), 2026-12-01, the host's 1-minute load between 23 and 48.
It is one host at one time, not a benchmark. Haystack's checked-in configuration has no embedding endpoint
(`"embedding": null`), its JVM fixtures use 3 dimensions and its native test 2; the repository's deployment fixtures
use 384 and 768. So: 768 and 3.

One small source (3 chunks of 150 words), each step a unit of work of its own, 50 sources, median / 90th percentile:

| Unit | 768 dimensions | 3 dimensions | What it is |
|---|---|---|---|
| `put` | 49 / 66 ms | 52 / 85 ms | opening read, one point read, one synced staged `INSERT` (chunks), the synced block, its read-back |
| `claim` | 57 / 70 ms | 59 / 83 ms | opening read, the due job's statement, the chunks' read, the block, its read-back (measured before every read checked the floor: the engine's read of the floor follows the statement and the chunks' read since) |
| `accept` | 64 / 83 ms | 63 / 106 ms | opening read, three reads, one synced staged `INSERT` (vectors), the block, its read-back |
| `publish` | 48 / 56 ms | 49 / 64 ms | opening read, three reads, the block, its read-back |
| the four together | 220 / 273 ms | 221 / 340 ms | |

Queries over 1 050 published sources (3 150 chunks; at 768 dimensions 9.6 MB of vectors), one principal that sees
all of them, 10 hits, 50 queries a mode after one of its shape, median / 90th percentile:

| Query | 768 dimensions | 3 dimensions |
|---|---|---|
| lexical, one word (in about 7 % of the chunks) | 70 / 74 ms | 68 / 86 ms |
| semantic | 102 / 113 ms | 82 / 89 ms |
| hybrid, one word | 208 / 351 ms | 181 / 241 ms |

Where a query's time goes, from the statements run by hand against such a database (the server's own elapsed time,
load 20 to 47): the statement is nearly all of it (lexical 54 ms, semantic 88 ms, hybrid 206 ms; the opening read of
the unit 5 ms). A read of `control` costs 4 to 5 ms whatever it returns, and a table of the unit's state of 1 030
keys 9 ms each time it is declared: the sources in scope cost 15 ms, with their publications 27 ms. The exact scan of
the 9.6 MB of vectors is about 25 ms, the chunks of a page of 10 another 15 ms. A hybrid query reads the vectors
twice and fuses about a thousand candidates. The claim's statement was 26 ms at this size while it read every job
and every source of the namespace; it reads the queue now ("The worker's units, and what a poll reads") and grows
with the queue's rows and, until the engine collects, with their history since the oldest unfinished job. All of
the others grow with the namespace's rows and, until the engine collects, with their history.

How much of a unit is `fsync`: the two heaviest contract cases with the owned server's data on a tmpfs
(`TMPDIR=/dev/shm/...` for the unchanged runner; engine and table settings unchanged) took 31.5 s and 22.3 s against
46.8 s and 29.8 s on disk, the same quiet host. So about a third of a unit that writes is the two syncs; the rest is
its statements.

### An index with a source for each message of a chat

By `scripts/measure-scope.sh 100000 20 30` (`MeasureScope` in the test sources), 2026-12-02, the same server and
host, through `index.units(engine)` with the engine's production bounds. The program waits while the host's
1-minute load is 64 or more; the load was 22 to 64 when each block below ended (94 for the member of 256 rooms),
and a second run agrees with the first. One host at one time, not a benchmark.

The corpus: 100 000 sources of one chunk of 20 words (a word of the 2 000 is in 1 % of them) in 1 024 rooms: four
rooms of 10 000 sources, twenty of 1 000, a hundred of 200 and nine hundred of 22 or 23. A source's id is its room
(eight bytes) and its number, its audience its room; an index without a profile and without account control, as a
service without an embedding endpoint. Loading it took 36 and 43 minutes (21 to 26 ms a source: each new head is a
synced staged `INSERT`). A member has three labels for each of its rooms, as Blabber gives them.

A query by one word, 10 hits, in a unit that only reads; 30 queries with the prefixes of the asker's rooms and the
same 30 without, in turn; median / 90th percentile, and the rows the server said it read for the unit's two
statements:

| The asker is a member of | Sources in its scope | Without id prefixes | With the prefixes of its rooms | Rows read: without / with |
|---|---|---|---|---|
| 3 rooms (of 1 000, 200 and 23 sources) | 1 223 | 161 / 171 ms | 76 / 90 ms | 161 105 / 85 481 |
| 3 rooms, one of the largest | 11 200 | 261 / 386 ms | 196 / 215 ms | 186 134 / 130 848 |
| 16 rooms | 711 | 173 / 227 ms | 92 / 168 ms | 197 446 / 134 672 |
| 64 rooms | 3 644 | 211 / 259 ms | 144 / 188 ms | 200 610 / 154 721 |
| 128 rooms | 7 911 | 262 / 292 ms | 215 / 245 ms | 204 205 / 167 483 |
| 256 rooms | 25 000 | 781 / 860 ms | 779 / 851 ms | 220 589 / 204 205 |
| 512 rooms (every second room of the namespace) | 50 000 | 2 008 / 2 141 ms | 2 115 / 2 269 ms | 256 958 / 281 534 |
| the same, with 512 prefixes that hold every source of the namespace | 50 000 | | 2 172 / 2 410 ms | 281 534 |
| the same, with one prefix that holds every source of the namespace | 50 000 | | 2 001 / 2 164 ms | 256 958 |

- **What the prefixes buy.** They save the read of the source rows among which no room of the asker lies, in
  granules of 8 192 rows: the namespace's 100 000 source rows are about twelve of them. A member of a few rooms is
  answered in half the time; from about 256 rooms spread over the namespace on, nothing is saved, and every prefix
  still costs a term on each row read. The worst case, 512 prefixes that hold everything, costs 5 to 10 % more than
  no prefixes; one prefix that holds everything costs nothing. The rest of what a hinted query reads are the chunks
  that hold its word, which the text index finds over the whole table. The gain grows with the namespace: what a
  hinted query reads of the sources' rows does not.
- **What they do not buy.** A query's cost grows with its scope, with or without prefixes: 0.26 s at 7 900 sources
  in scope, 0.78 s at 25 000, 2.0 s at 50 000. That is the statement's own work over the rows in scope (the asker's
  1 536 labels against each row's audience, arrays of every head in scope, the stages of 50 000 sources as a set),
  not the read of the namespace. A search for members of hundreds of large rooms needs another statement, not a hint.
- **The namespace's table costs less than was inferred.** The design of Blabber on the engine took a second for
  each query at 100 000 sources from the 9 ms that a table of 1 030 keys cost here; the whole query of a member of
  three rooms without prefixes is 0.16 s.

### The worker's units, and what a poll reads

By `scripts/measure-queue.sh 1000 30` and `scripts/measure-queue.sh 100000 30 10000` (`MeasureQueue` in the test
sources), 2026-12-02, the same server and host, through `index.units(engine)` with the engine's production bounds;
an index with a profile of 768 dimensions and without account control. The program waits while the host's 1-minute
load is 64 or more (twenty minutes at the most); the load was 59 to 64 when each line of the larger run was taken
and 61 to 80 for the smaller. One host at one time, not a benchmark. The statements counted in this section and in
the two after it are the index's own, and the times were taken before every read of the engine checked the floor
of collection: on the wire the engine's read of the recorded floor follows each statement over declared tables
and each read of staged rows since, so that a poll that finds nothing due is three statements where the tables
say 2 (`shared/clickhouse-runtime/README.md`, "What the check costs", has what such a statement takes).

The polls and the claims of this section and of the next were made in a unit of the caller
(`store.unit(_.claim(...))`), as the worker polled when they were taken: the time of such a unit is how long it
holds the writers' queue. Since slice R4 the worker's poll is the store's own claim, which reads the same and holds
no queue of writers ("The poll as the store's own claim").

The corpus: sources that were all embedded before, each with the rows and the history that a projection, a claim,
an acceptance and a publication leave in `control` (its row, three versions of its job's row, three of its row of
the queue, of which the last is the delete, an accepted row and a publication), written by the index's own row
types in units of 2 000 sources a step: at 100 000 sources, 300 000 versions of job rows and as many of the queue,
none of them a row of the queue that is left. Each measurement then puts 30 sources of three chunks of 150 words
through the index. "Before" is the statement a claim sent until the queue, over every job and every source of the
namespace, on the same store: in a unit of its own as a poll was, and with the write of the job's row and the read
of the chunks as a claim was. Median / 90th percentile of 30 units, each from before it is asked for until it has
ended, which with no other writer is how long it holds the writers' queue:

| Unit | 1 000 sources | 100 000 sources | Statements | Rows the server read at 100 000 |
|---|---|---|---|---|
| a poll that finds nothing due, before | 39 / 54 ms | 319 / 419 ms | 2 | 525 014 |
| a poll that finds nothing due | 28 / 35 ms | 36 / 48 ms | 2 | 32 760 to 55 682 |
| a claim, before | 82 / 115 ms | 368 / 454 ms | 5 | 514 782 to 514 948 |
| a claim | 98 / 115 ms | 123 / 144 ms | 6 | 112 559 to 112 774 |
| an acceptance of three vectors | 88 / 133 ms | 107 / 136 ms | 7 | about 120 000 |
| a publication | 69 / 90 ms | 84 / 101 ms | 6 | 119 526 to 128 213 |
| claim, acceptance and publication together | 254 / 337 ms | 314 / 365 ms | 19 | |
| a claim beside 10 000 queued jobs (sources without chunks) | | 124 / 257 ms | 5 | 87 246 to 190 587 |
| the first poll of an index's object | 116 ms | 449 ms | 4 | 699 710 |

- **A poll no longer grows with the namespace, while no unfinished job precedes the history it reads.** In this
  corpus every job was finished, and the bound an index reads from is at the queue's end. Under that condition, at
  100 000 sources a poll holds the writers' queue for 36 ms where it held it for 319 ms: with the worker's poll
  each 500 ms, 7 % of the queue where it was 64 %. With a job that stays unfinished among the history the figures
  are those of the next section: until the engine collects, a poll grows with the queue's history since the oldest
  unfinished job. Under that condition what is left is the unit's opening read and a statement that reads the
  granules of `control` in which the rows from the bound on lie, a few (8 192 rows each) while few rows are left
  after the bound: the table is declared under beginnings of keys, and the server reads the granules they touch.
- **A claim** is one read more than it was (the job's row and its source's by key, after the statement names
  them), which costs about 15 ms at 1 000 sources, and a third of what it was at 100 000. The acceptance and the
  publication are as before but for one row version more in a publication's block; their reads by key cost more in
  the larger table (107 against 88 ms, 84 against 69), as every read of `control` does.
- **Beside 10 000 queued jobs** a claim's statement reads their rows and takes the first by id: the same median,
  and a 90th percentile of a quarter of a second. That is the cost that grows with the queue.
- **The first poll of an object** (a start of the process) reads the namespace's layout row and, in a namespace
  without one as here, every job once, and the whole queue with its history: half a second at 100 000 sources,
  once. In a namespace that `migrate` has recorded, the read of the jobs is not made.
- The design of Blabber on the engine expected "seconds" for a poll at this size, from the 26 ms at 1 030 sources;
  it was a third of a second.

### A queue that holds jobs which cannot be claimed

By `scripts/measure-queue.sh pinned 100000 30` (`MeasureQueue`'s second section), 2026-12-02, the same server and
host; the program waits while the 1-minute load is 64 or more, and the load was 51 to 66 when each line was taken.
Six namespaces of one database, written as the corpus above, each read by an index's object of its own after that
object's first poll. A poll finds nothing due in any of them. Median / 90th percentile of 30 units, the rows the
server read for a unit at the median, the share of the writers' queue that a poll each 500 ms holds, and a claim
of a source of three chunks in the same queue:

| The queue | A poll | Rows read | Share at 500 ms | A claim |
|---|---|---|---|---|
| (a) one job whose source expired and was not purged, queued before 50 000 sources were finished | 170 / 186 ms | 205 235 | 34 % | |
| (a) the same, before 100 000 were finished | 213 / 232 ms | 364 697 | 43 % | 263 / 291 ms |
| (a) one job of a head whose owner refuses, in an account-controlled index, before 100 000 were finished | 224 / 264 ms | 396 434 | 45 % | 288 / 336 ms |
| (b) 1 000 jobs of expired sources, queued evenly through the history of 100 000 finished sources | 209 / 273 ms | 382 834 | 42 % | |
| (b) 10 000 such jobs through the same history | 243 / 306 ms | 367 186 | 49 % | |
| (c) no history: 10 000 jobs of expired sources and nothing else, one version of each row | 51 / 65 ms | 57 306 | 10 % | |
| (c) no history: 100 000 such jobs | 173 / 211 ms | 153 096 | 35 % | 225 / 268 ms |
| no unfinished job, 100 000 finished (the section above) | 36 / 48 ms | 32 760 to 55 682 | 7 % | 123 / 144 ms |
| before the queue, 100 000 finished (the section above) | 319 / 419 ms | 525 014 | 64 % | 368 / 454 ms |

- **What one unfinished job costs.** 3.19 rows read for each source that was finished after it was queued (from the
  two first lines: 159 462 rows more for 50 000 sources more): the three versions of each finished job's row of
  the queue, and the granules' ends. In time, 0.85 ms for each thousand. With 100 000 finished after it a poll is
  six times what it is without it, and two thirds of what it was before the queue; a claim is twice what it is
  without it.
- **It is the oldest unfinished job that counts, not their number** (b): a thousand or ten thousand of them through
  the same history read the same rows within a twentieth, and a poll takes the same time within the spread.
- **What remains once the engine has collected** is (c). By the engine's rule (its design's 5.8 and the Chronicle
  design's 3.2; not built here, and no collection was run for these figures) a pass removes, below its floor, every
  version that is not the newest of its key, and every delete that is the only version left of its key: of a
  finished job's row of the queue every version, in one pass or two; of an unfinished job's row all but its
  newest version. So
  (c) was written as it would be left: one version of each row. After a collection a poll costs what the
  unfinished jobs are, 51 ms at 10 000 and 173 ms at 100 000 of them (a third of the writers' queue at a poll
  each 500 ms), and grows again with what is finished until the next pass. An index with `defaultEnabled = false`
  has such a job for every parked head, and one whose service keeps expired sources for each of those.
- The poll is outside the writers' queue since slice R4, which takes all of these out of it: the shares above are
  what a poll in a unit of the caller held ("The poll as the store's own claim"). What a poll reads is as it was:
  the history is the engine's to collect, which production use needs already.

### The poll as the store's own claim

By `scripts/measure-queue.sh call 100000 30` (`MeasureQueue`'s third section), 2026-12-03, the same server and host,
through `index.units(engine)` with the engine's production bounds; the program waits while the 1-minute load is 64
or more, and the 1-minute load was 32 to 42 when each line was taken (52 when the program began). Two namespaces of one database, written as the corpus of
the section above, each read by an index's object of its own after that object's first poll: 100 000 sources that
were all finished; and one job that cannot be claimed (its source expired and was not purged) queued before
100 000 finished sources. Median / 90th percentile of 30 of each. "In a unit of the caller" is the poll as the
worker made it until slice R4 and as the two sections above measured it: its time is how long it holds the
writers' queue. One host at one time, not a benchmark.

| | No unfinished job | One job that cannot be claimed, before the history |
|---|---|---|
| a poll that finds nothing due, in a unit of the caller | 33 / 44 ms: 6.7 % of the writers' queue at a poll each 500 ms | 183 / 203 ms: 36.5 % |
| the same poll by the store's own claim | 34 / 39 ms, and no unit that writes: 0 % of the writers' queue | 191 / 207 ms, 0 % |
| 30 such polls while a unit that writes was held open in the engine | 32 / 42 ms; none waited (the unit was held for 1.0 s) | 189 / 220 ms; none waited (5.8 s) |
| statements of a poll, and rows the server read for it, either way | 2; 42 378 | 2; 376 085 |
| a claim in a unit of the caller | 108 / 131 ms, 6 statements | 355 / 476 ms |
| a claim by the store's own claim, the look and the unit together | 139 / 152 ms, 8 statements | 518 / 587 ms |
| of it the look, outside the writers' queue | 41 / 48 ms | 189 / 225 ms |
| of it the unit that writes | 97 / 107 ms | 329 / 381 ms |
| the first poll of an index's object, by the store's own claim | 385 ms | 283 ms |

- **A poll that finds nothing due holds the writers' queue for nothing.** It held it for 33 ms each half second
  here (7 %; 36 ms in "The worker's units, and what a poll reads") and for 183 ms once a job that cannot be claimed
  precedes the history (37 %; 213 to 243 ms, 43 to 49 %, in the section above). Those two sections were taken at
  a 1-minute load of 51 to 66 and this one at 32 to 42: where a poll in a unit of the caller is quicker here than
  there, the host was quieter, and nothing in the poll changed. Thirty polls were answered while another caller's
  unit held the queue for one to six seconds.
- **The look costs what the poll cost.** It is the same two statements and reads the same rows, in the same time
  within the spread: the read moved out of the queue and did not shrink. Each poll still costs the server that
  read, and one of the engine's reading slots for as long: a fifth of a second each half second behind the pinned
  history, until the engine collects.
- **A claim costs the look more.** Together 139 ms where a claim in a unit of the caller is 108 ms, and 518 ms
  against 355 ms behind the pinned history: the look is paid before the unit, outside the queue, and the unit that
  writes holds the queue for what a claim held it (97 against 108 ms; 329 against 355 ms). A worker that finds a
  job at every poll, as while a namespace is embedded for the first time, pays the look each time: 31 ms a job
  here, a tenth of its three units together (314 ms above), beside the embedding call.
- Not measured: the look beside the posts of a chat and beside a service's queries, which share the readers'
  admission with it (8 at once in production); and more than one poll at a time.

`purgeAll` of 256 sources that are neighbours (the first 256 of a room of 1 000) against `purge` of each of 256
such sources, each in one unit that writes, in turn on rooms of one size (eight turns; load 21 to 59 when a turn began):

| | Statements of the unit | Time of the unit | Rows the server read |
|---|---|---|---|
| `purgeAll(ids)` | 7: the opening read, four ranges, the block, its read-back | 78 to 243 ms, median 92 ms | 0.11 to 0.22 million |
| `purge` of each | 1 027: three keys and a range for each source | 8.6 to 13.3 s, median 9.6 s | 19 to 29 million |

The unit of the purges one after another holds the writers' queue for ten seconds; a retention part of 256 messages
through `purgeAll` holds it for a tenth of a second.

The purged sources of this measurement hold a source row only: the index has no profile, so there is no job, no
publication and no accepted row. The seven statements are the same with them (counted in
`ClickHousePurgedTogetherSuite`); the time with a profile was not measured (the block then holds three to four times
the row versions and the accepted range returns up to 1 000 rows).

### The index's probe

`ClickHouseRetrieval.indexState(view,now)` is the state of the index at an instant for the models' readings
(`IndexState`: sources, embedded, pending, failed; `MemoryRetrieval.indexState` states the numbers), in the caller's
unit, and `ClickHouseRetrieval.probe(engine,clock,deadline)` the `IndexProbe` over it (`shared/model-http`): one unit
that only reads, which is an opening read and one statement over the namespace's sources, publications and jobs, and
over the accounts' preferences in an account-controlled index, and the engine's read of the recorded floor after it.
The sources counted are the eligible, unexpired,
owner-allowed heads whatever profile they were last projected for; a job decides only where it is of the index's
profile. Neither call is of the port.

`deadline` is the statement's own bound (`SnapshotQuery.within`), sent in whole milliseconds: it is
`config` unless it is at least a millisecond and whole milliseconds to the microsecond, and what it has below a
microsecond is dropped. The server ends a statement that has run that long and the probe fails `unit-too-long`. The
bound is of that statement: the unit's opening read comes first, under the engine's bound of every statement, so a
probe that its caller gave up can keep the server working for that read and then for up to `deadline`.

A namespace of 100,000 sources of a thousand owners, written as the index writes its rows (the versions a
projection, a claim, an acceptance and a publication leave; nine of ten embedded), seven probes each, each timed whole with its opening read: **387 ms** without account control (337 to 478) and 382 ms with it (347 to 615) at a load average of about 47, and 449 ms and 578 ms at a load of about 97. The probe before its sources were counted whatever their profile took 358 ms and 376 ms at a load of about 60, on a namespace where it read the same rows.
Two statements (counted, like the rows and the times, on an engine that sent nothing after an adapter's statement;
on this engine a probe sends one statement more); 599,821 rows of `control` read (599,922 with the preferences),
173 MB as the server counts them: every
version of those rows, as a semantic query without id prefixes reads the sources' and the publications'. Made with
a deadline of 50 ms and of 10 ms, the probe of that namespace failed `unit-too-long` (after 115 ms and 27 ms in the
first measurement, 116 ms and 28 ms in the last). These are times of whole probes
(`MeasureProbe`, `scripts/measure-probe.sh 100000 1000 7`). How long the probe's own statement runs was not timed
by itself and no suite asserts it: the suite's case of the bound holds the mapping of the server's timeout on a
stand-in statement.

## Tests

```
shared/retrieval-clickhouse/scripts/test-clickhouse.sh            # in nix develop .#backend or .#chronicle
shared/retrieval-clickhouse/scripts/test-clickhouse.sh --docker   # the same against a container (development)
shared/scripts/test.sh retrieval-clickhouse                       # the same runner as a part of the shared inner loop
nix build .#checks.x86_64-linux.retrieval-clickhouse-jvm          # the check, a member of verify-haystack and verify-all
shared/retrieval-clickhouse/scripts/measure.sh 768 1000 3 150 50  # the first measurement above
shared/retrieval-clickhouse/scripts/measure-scope.sh 100000 20 30 # the second: three quarters of an hour of loading
shared/retrieval-clickhouse/scripts/measure-queue.sh 100000 30 10000 # the worker's units, and what a poll reads
shared/retrieval-clickhouse/scripts/measure-queue.sh pinned 100000 30 # a queue that holds jobs which cannot be claimed
shared/retrieval-clickhouse/scripts/measure-queue.sh call 100000 30 # the poll as the store's own claim
shared/retrieval-clickhouse/scripts/measure-probe.sh 100000 1000 7 # the index's probe, and what it reads
```

The suites never start a server: the runner owns one (`nix/tests/with-owned-clickhouse.py`, the engine's fixture) and
they fail without its environment.

- **The contract suites on three stores.** The abstract suites of the index (`RetrievalContractTest`,
  `PublicationFenceTest`, `PurgeTest`, `IndexingPreferenceGateTest`, `IndexingWorkerTest`, `AuthorizedCandidateTest`,
  `SemanticWindowTest`, `ProjectedAgainTest`) and what they ask of a store (`Backend`, `IndexFixture`, `FailingStore`) are test sources of
  `shared/model-http` (`ponygirls.retrieval.contract`). `shared/retrieval-postgres` runs them on the in-memory index
  and on PostgreSQL (`Memory…`, `Postgres…` classes, with the PostgreSQL-only cases), this module on ClickHouse
  (`ClickHouse…` classes): the same cases, none left out or changed. A case that claims a job in a unit of work of
  its own runs twice on each store: with the claim in a unit of the caller (`store.unit(_.claim(...))`) and, under
  the case's name and "[claimed by the store's own call]", with the store's own claim (`claimCase`, `Claiming`: 37
  cases of the contract, 34 that were there and three of the call itself: a lease outside its bounds whatever the
  index holds, a job that becomes due after a claim found none, and a claim after another unit took, finished or
  withdrew the job that was due). `ClickHouseBackend` gives each suite one engine
  over a database of its own and each fixture a namespace; the accounts' preferences are a stand-in of the account
  adapter (`TestPreferences`); "the end of leases" is a commit that moves the running jobs' leases into the past of
  the server's clock.
- **The bound of a case.** Two ClickHouse classes, `ClickHouseRetrievalContractTest` and
  `ClickHouseAuthorizedCandidateTest`, declare `munitTimeout` of 5 minutes instead of munit's default of 30 s
  (`ManyUnits`, decision Q265): a unit that writes is one synced block, and each of the two suites holds a case that
  makes hundreds of units or of statements (the table below). It is a guard against a hang, not a budget; the other
  legs, whose longest case takes under 5 s, keep the default.
- **The ledger of adopted manifests.** `ClickHouseManifestLedgerContractTest` runs the ledger's contract suite
  (`ManifestLedgerContractTest` of `shared/model-http`, 18 cases) on a database with the engine's tables and none of
  an index, through two engines in turn: the units of its two cases that adopt at the same time are of two writers,
  and those that lose a slot fail `conflict-with-writer`, as the cases allow. `ClickHouseManifestLedgerSuite` (eight
  cases) has what only this store has: the rows as `control` holds them and what each call sends, read on the
  engine's wire, with what shows that a manifest of the current adoption's id writes nothing (no block, the log's
  head where it was, one version of the row in `control`); more adoptions than a history may ask, each with its row
  and none written twice; a start in the order of "What a start calls" on a namespace that a binary of layout 1 wrote, where
  the ledger changes no row of the index and what the namespace held is found and claimed; two writers, where the
  unit that adopts after the other's commit is refused, and made again answers the other's adoption without a
  block or is the later one; an adoption beside a projection and a row of the caller's in one block, and none of the
  three when the unit throws or loses its slot; `current` and `history` in a unit that only reads while a unit
  that writes is open; a history of 1 000 adoptions whose documents are 10 KB of backslashes, in one answer; rows
  that the ledger did not write.
- **What only this store has** (`ClickHouseRetrievalSuite`): two engines on one database (the unit that commits second
  is refused `conflict-with-writer`, nothing of it visible, its chunks in their table); vectors staged before an
  `accept` lost its slot, or before its lease ended at the server, never read; the vectors accepted for a newer head
  unread until its publication; a claim across a kill of the server; the worker's acceptance refused by a second
  engine's commit and made again; another adapter's row under the same key, and a namespace whose name begins with
  another's.
- **The queue** (`ClickHouseQueueSuite`, eight cases): a walk over every writer of a job's row, with and without
  account control, that after each step reads the namespace's jobs, sources and queue at one state and holds the
  queue to be exactly what the jobs imply, with the rows the step names and none below the bound the index reads
  from; the statements of a claim and of a poll at 10 and at 10 000 jobs, read on the engine's wire; the bound, the
  beginnings of keys a claim declares from it, and a failed unit that moves nothing; two engines that claim the
  same job at once (one commits, the other is refused `conflict-with-writer` and, made again, takes the next
  job); a claim whose unit ends `outcome-unknown` after its block landed (the server killed), made again by a
  second engine; a namespace as layout 1 left it, refused, migrated over two units and after an interruption, and
  claimed in the port's order. The same check of the queue runs after every case of the contract suites on this
  store (`OnClickHouse.afterEach`), over every namespace the case opened.
- **The worker's poll** (`ClickHousePollSuite`, ten cases, beside the contract's cases of a claim): the store's own
  claim, read on the engine's wire and against a queue of writers that is held. A poll that finds nothing due, the
  store's and the worker's, in a queue that holds an expired source's job, a claimed job and a returned one: the
  opening read and the statement over the queue, with the engine's read of the recorded floor after it, in an
  engine whose writer has not registered and sends no block;
  three polls of each return while a unit that writes is held open in that engine and a second one waits behind it,
  which has not run when they have returned; the look leaves the index the bound it found, and the next look
  declares the queue from it. A job that the look found due and another caller's unit took before the unit that
  writes began (an effect of the case between the two units, `units(engine, found)`): the claim takes the next job,
  or none where the other unit took both, published the job or purged its source, and the jobs' attempts and fences
  count each claim once. Two polls of one process ordered around a commit (an effect of the case inside the look,
  after its opening read and before it asks the queue): the first opens, a unit replaces the due job by another, the
  second poll's look moves the bound past the first job, and the first poll, asked to go on, still finds a job due
  at its own state, and its unit claims the job that replaced it. The same order around `migrate`: a poll that
  opened in a state of layout 1 is refused `config` although a later poll has found layout 2, since the layout too is
  kept with the head it was found at. A unit that purged the due job before it claimed leaves no bound, and a poll
  that opened at its head finds the job its state holds. A unit that purged the job of a namespace of layout 1 and
  then claimed leaves no layout, and a poll that opened at its head is refused `config` at its own state, which
  holds that job. Two engines that poll one index, whose first looks find the same job: every due job is
  held by one claim. The look finds a job due exactly when a claim does, each asked at one state: a returned job
  before and at its retry time, a claimed job while its lease runs and once it has ended, an expired source, a job
  that fails at each of three attempts; in an account-controlled index a claimed job whose owner's preference
  changed, a head without owners, a parked head. The refusals are the look's: a lease outside its bounds where
  nothing is due and where a job is, without a unit that writes; a namespace of layout 1 is refused `config` by the
  store's own claim as by a claim in a unit.
- **Sources projected again** (`ClickHouseProjectedAgainSuite`, two cases, beside the contract's
  `ProjectedAgainTest`): the statements of a unit, read on the engine's wire. `outstanding` of 120 held sources is
  the unit's opening read, one range of the sources' rows and one of the publications'; sources at both ends of the
  namespace cost one range more; no source costs a statement of its own. `putAll` of 40 new heads is one range of
  the sources' rows, one statement over the owners' preferences and 40 staged `INSERT`s; of 40 heads that are kept,
  the one range and no block; of 40 new versions, the jobs' range and for each head its staged `INSERT` and the
  range of its earlier job's accepted rows.
- **Sources purged together** (`ClickHousePurgedTogetherSuite`, one case, beside the contract's `PurgeTest`): the
  statements of a unit, read on the engine's wire. `purgeAll` of 20 neighbours (three of them given again) is the
  unit's opening read, one range each of the sources' rows, the jobs, the publications and the accepted rows, the
  block and its read-back; of five sources with four others between each two, five ranges of the sources' rows and
  five of the jobs (5, 4, 3, 2 and 1 rows), two of the publications and one of the accepted rows; `purge` of three
  sources is three keys and a range each; `purgeAll` of no id is the opening read alone.
- **A query's id prefixes** (`ClickHouseScopeHintSuite`, three cases, beside the three of the contract's
  `RetrievalContractTest`): the statement and the fields of queries under 2, 128, 129, 256, 257 and 512 prefixes in
  each mode, read on the engine's wire, with the statement of the query without prefixes where they do not fit, and
  the largest of them in a unit that wrote rows of the kinds it reads; prefixes of 999 bytes at the bound of what
  travels (97 fit a query by words, 48 a query by vectors); which sources a query leaves out whose prefixes do not
  hold its scope, for prefixes of four, five and six bytes. `RetrievalStatementsTest` holds, without a server, that
  the key of every source under a prefix begins with the prefix's beginning of keys, whatever its bytes.
- **The bound of a source id** (`ClickHouseSourceIdBoundSuite`, one case, beside the three of the contract's
  `RetrievalContractTest`): the statements of a unit, read on the engine's wire. A call that is refused for an id
  beyond the bound (`put`, `putAll`, `remove`, `purge`, `purgeAll`, `backfillPublishedOwners`, `visible` for an id
  and for a hit, the six calls with a claim), in a unit that writes and in one that only reads, sends the unit's
  opening read and nothing else, for an id of 8 193 bytes and for one of 200 000, beyond what a read of the engine
  takes of a key; `putAll` of such a source among two others reads the rows of the two by one range before `put`'s
  refusal; `outstanding` of a held source and such a source sends what it sends for the held source alone.
- **The search rules** (`ClickHouseSearchSuite`): corpus comparisons with the in-memory index, including scoped
  hybrid rankings, long queries and terms, and the row/byte refusals. `RetrievalStatementsTest` checks the clause
  key predicates; the ordinary port contract runs on the owned server.
- **The account adapter's rows** (`ClickHouseAccountLayoutSuite`, one case, the only one that knows that adapter): an
  account that opted out is not found and is found again once it opts in, at the snapshot of the unit that asks and
  inside one unit; its job is due and its claim fenced by the same rows.

Wall time of the contract suites on ClickHouse (the forked test JVM's own figures; the owned server on disk):

| Suite | Cases | Host's load 47 to 73 | Host's load 16 to 24 |
|---|---|---|---|
| `RetrievalContractTest` | 44 | 71.7 s | 70.2 s |
| of it "caller-owned page limits above 100 …": 805 units that write (201 projections; a claim, an acceptance and a publication for each; one claim that finds nothing) and 12 that read | 1 | | 46.8 s |
| `AuthorizedCandidateTest` | 3 | 49.5 s | 50.6 s |
| of it "ACL and typed filters precede each candidate-window leg": 6 units, about 2 200 statements, 480 of them synced staged `INSERT`s (240 sources projected in one unit, claimed, accepted and published in another) | 1 | | 29.8 s |
| `IndexingWorkerTest` | 20 | 16.9 s | |
| `IndexingPreferenceGateTest` | 14 | 13.7 s | |
| `PublicationFenceTest` | 28 | 6.7 s | |
| `PurgeTest` | 7 | 6.0 s | |
| `SemanticWindowTest` | 1 | 1.1 s | |
| `ProjectedAgainTest` | 10 | | 7.1 s |

The cases are counted as the suites are today; the times are of the runs named, when `RetrievalContractTest` had 22
cases and `PurgeTest` 3. The three cases of the bound of a source id, added since, took 6.8 s, 4.4 s and 2.2 s in a run
of the suite of 104.8 s (the host's load 31 to 38). Since slice R4 a suite holds its cases of a claim twice, and
`IndexingWorkerTest` one case more: in a run of 2026-12-03 at a load of 41 to 65 the eight suites took 177.4, 61.8,
30.8, 32.8, 21.6, 22.9, 1.4 and 13.4 s in the table's order, "caller-owned page limits above 100 …" 72.7 s of it (the
case is as it was and claims in units of the caller). The same suites take 0.1 to 9 s on the in-memory index and 1 to 14 s on PostgreSQL (the worker's cases wait for real
leases on every store).

## What is not built

- Collection of rows nothing names [5.8], and with it any bound on the history a statement reads.
- A vector index, for wide scopes with post-filtering [2.6, Q7]; an order of the vectors by what scopes are made of
  (P16).
- A profile registry (PostgreSQL's `pony_retrieval_profiles`): a publication records the ids of its profile and
  space, and an index reads only publications of its own profile.
- A query whose cost does not grow with the sources in its scope: 2 s at 50 000 of them ("An index with a source
  for each message of a chat"). A query's id prefixes narrow what is read of the sources' rows and of the
  publications, not what the statement does with the rows in scope.
- One vector scan for a hybrid query (it reads the candidates' vectors a second time).
- A poll that does not read the queue's history since the oldest unfinished job: a bound that a job which cannot be
  claimed does not hold back (the queue's last item). The poll itself is outside the writers' queue since slice R4
  ("The worker's poll"): what is left is what its look reads, on the server and in a reading slot of the engine.
- One staged `INSERT` for the new heads of a unit. The engine stages under a stage of one source, so each new head
  of `putAll` costs a synced statement of its own, 16 to 18 ms here and four fifths of what a unit of 32 new heads takes.
  It needs a stage that holds rows of several sources (the engine's `Staging`; the heads would name one stage, each
  with its own source, and a collector would have to tell a stage's rows apart by source), or staging outside the
  unit by several statements at once (the design's 5.7, which the engine offers, and a port call that stages before
  the unit that records).
- A service wired to it: Haystack's storage composes it with its items (`haystack/server/README.md`), but the
  configuration that selects the store and the native image are not built (slice S2-H2). No native image was built
  with this module; it uses no reflection.

# Chronicle on ClickHouse: operator page

This page is the one statement of what this revision does with `storage: "clickhouse"` and with a ClickHouse target of
`migrate-store`; the [README](../README.md#selecting-a-store) states PostgreSQL and memory. Production stays on PostgreSQL:
no production transfer is planned, and none fits the limits below (first of all: ordinary transcripts exceed the
importer's receiving envelope, so no production archive can be moved to ClickHouse under it).

## Standing

| | Ordinary, in the store (`files: "store"`) | Ordinary, on a disk (`files: "filesystem"`, `data_dir`) | Completed Store import | Completed Files import (inherited directory) |
|---|---|---|---|---|
| Can serve | yes | yes: the shipped executable, observed on a host and accepted in the VM check (see Hosting) | yes | yes: the shipped executable, observed on a host, not under a service manager (see Hosting) |
| Can import (`migrate-store` target) | registered, Store placement; one run by the shipped executable observed on a host (see Offline transfer) | — | — | registered, Files placement; one run by the shipped executable observed on a host |
| Can run a stopped command | yes | yes: `search-verify [pieces]`, `search-verify-held`, `search-fill` and `collect-store` by the shipped executable, observed on a host | yes, after its first serving (the same verbs by the shipped executable after its first native serving, observed on a host, as the JVM) | no (`store-serving-only`, `collection-unavailable`; the shipped executable answers so, observed on a host, as the JVM) |
| Can reclaim | no: the inventory is reported, nothing is deleted | same | same | same |

**One serving process a ClickHouse database.** A second process on the same database is neither supported nor detected:
nothing proves that another process, host or standby is stopped, and a process-local exclusion is no authority over the
database. Stop the service (and every other writer) before a stopped command or a transfer.

## Select and start

The server reads its file once (`ConfigFile.read`); a native file has no JDBC member and runs no PostgreSQL migration.
Changing `storage` moves no data.

```json
{ "storage": "clickhouse",
  "clickhouse": { "url": "http://127.0.0.1:18123", "database": "chronicle", "user": "chronicle",
                  "passwordFile": "/run/credentials/chronicle.service/clickhouse-password", "startWaitMs": 120000 },
  "search": { "index": "shared", "indexDeadlineMs": 5000, "indexScan": "exact" },
  "embedding": { "...": "a DECLARED identity: model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix" } }
```

- One self-hosted, non-replicated server's HTTP interface; an existing Atomic database; a user that may create tables and
  read and write in it; the password from a runtime file (never in the URL). `startWaitMs` 1,000 to 3,600,000.
- `search` is required: the shared index, exact scan, an explicit deadline. There is no legacy or approximate reader.
- **Declare the embedding identity.** A reported one (`manifestUrl`) is refused `config` at the stage `identity`, before
  the database is contacted, also on an existing archive (owner's rule, Q660). The Models view is absent on this store.
- On a disk: `"files": "filesystem", "data_dir": "/ABSOLUTE"`: a private (`0700`) directory of the service's own user,
  every ancestor from `/` owned by root or the service user (a group- or other-writable ancestor must be sticky), on a
  local Linux file system (no symlink, network, FUSE or 9p mount, no directory shared by hosts). A host whose `/` is not
  owned by root or the service user refuses every directory. Nothing is `chmod`ed or `chown`ed by the server.
- **A completed Files import** is selected by its own member, beside `files` and `data_dir` that are both absent:
  `"inherited": {"directory": "/ABSOLUTE", "pin": {"version", "archive", "nonce", "device", "inode"}}`, the complete pin
  the operator chose for the directory, independently of the database and the directory (the transfer's own pin). It is
  started under the transfer command's bounds. A wrong pin, a copied marker, another inode or a missing hand-off stamp is
  refused before anything is written or unlinked (`store-import-declaration`, `store-import-root`).
- **A completed Store import** needs nothing beyond the ordinary file (no `files`, no `inherited`): the start reads the
  completion and checks it against the file's authority. **Serve an imported store once before a stopped command:** its
  first serving binds the search namespaces the import left unbound; before it `search-fill` and `search-verify` answer
  `config`, `search-verify-held` reports `clean=false`, and `collect-store` answers `collection-manifest-binding`.
- **Layout.** This release reads and writes ONE layout, raised at the release. An archive of an earlier (dark) build is
  refused unchanged (`migration-required` for an ordinary archive, `store-registry` for an import); no upgrade is built.
  A transfer that a dark build began is not resumed (`Deployment`): finish or cancel it with the build that began it.

## Commands and their answers

Every refusal is one line `chronicle failure stage=… code=… error=… message="…"` and exit 1 (fixed words; no URL,
credential, path or stored text).

| Verb on a ClickHouse file | Answer | Code |
|---|---|---|
| `serve` | serves; the collection schedule runs (below) | — |
| `serve-standby` | refused after the file is read, before any contact (owner's rule, Q660) | `config` |
| `migrate`, `reseed-claim-order`, `count-embedding-change` | refused after the file is read: PostgreSQL's own tools (owner's rule, Q660) | `config` |
| `search-fill [PACE_MS]`, `search-verify [pieces]`, `search-verify-held` | ordinary walks then held walk / verdicts; nonzero when incomplete. A fill is not a verdict | per finding |
| same, on an inherited directory | refused before the directory or the database is touched (owner's rule, Q660) | `store-serving-only` |
| `collect-store` (takes no argument) | prints ONE inventory line, then refuses: a successful report still exits 1 | `collection-deletion-disabled` |
| `collect-store` on an inherited directory | refused before anything is touched (owner's rule, Q660) | `collection-unavailable` |
| `password-hash` | as on every store | — |

## Collection: report only (owner decision Q639)

Nothing physical is collected and no deletion grant is needed. The serving process runs ONE schedule on its own store:
each turn first waits 10 minutes (`ClickHouseCollectionReport.Interval`), then logs the inventory and the line
`code=collection-deletion-disabled`; a read that fails logs its own code and no inventory; a failed log line does not
stop the next turn. A report reads at most 100,000 gross rows of `control`: beyond it `collection-over-budget`, without a
report. The inventory is logical queued work (items, age of the oldest) and gross compressed active-part rows and bytes:
not reclaimable bytes, not the age of garbage. Logical maintenance (queues, a purged source's named upload object) runs
as on the other stores; an inherited directory is never scanned for unnamed files.

## Hosting (NixOS `smind.services.chronicle`, Home Manager `smind.hm.services.chronicle`)

`storage = "clickhouse"` with the `clickhouse` section (`readinessUnit` required: a `NAME.service` of the same service
manager that is active once the database exists and its user is granted), and `search.indexDeadlineMs`. The password is
loaded at runtime (NixOS `LoadCredential`, Home Manager a runtime file); nothing secret enters the Nix store. Accepted by
`nix build .#onDemand.chronicle-clickhouse-vm` (both service managers, each with the uploads in the store and, in a VM
of its own, in a directory (`files.placement = "filesystem"`): start after readiness, the service's own user, a restart
that reads what the first process wrote; in the directory, uploads written and read back as above). **The modules do not schedule backups or
provision standbys** (owner's rule, Q660): backing the store up is the operator's task (a PostgreSQL dump is none), and
they run one active server. They render no `inherited` member.

**Grants.** The store's user needs `SELECT, INSERT, CREATE TABLE ON <db>.*`, `SHOW TABLES ON <db>.*`, `SELECT ON
system.mutations`, `SELECT ON system.detached_tables`, `SELECT ON system.parts`, `SELECT ON system.row_policies` and
`SHOW ROW POLICIES ON *.*`; no deletion grant. A start without them answers `store-grants`. **The repository's managed
ClickHouse provider (`ponygirls.serviceClickhouse`) gives its users no read of the system tables: a store on such a user
refuses its start `store-grants`.**

**The shipped executable and a directory: what was observed (15 December 2026).** On a host, without a service manager,
with the executable this revision ships: with `files: "filesystem"` on a fresh store it served an upload written through
the API, read back byte for byte, and after its stop by TERM a second process read it again and wrote a second one;
each upload is one regular file in the directory holding exactly its bytes, files `0600` and directories `0700` of the
service's user, as the JVM writes them; a session purged through the API had its file removed by the serving process's
own maintenance at its first pass (about 60 s after the start), the other session's file stayed. Its stopped verbs on the
stopped file gave the JVM's exits and codes and wrote nothing (`collect-store`: the report line, then
`collection-deletion-disabled`). Through `inherited`, the successor of a native Files transfer
served a carried upload byte for byte and wrote new ones, released and served again (an import made by the suites,
served the same way, took sign-ins). A `data_dir` with a group-writable
ancestor, and a `data_dir` replaced after its binding by another directory of the same name and mode, are refused at
start, `stage=migrate code=store-binding`, as the JVM refuses the same files. The VM check accepted the directory
placement under both service managers (upload, restart, read back, second upload; the directory and every entry below
it the service's own, no access for group or others). **Not shown:** the erase of a purged upload's file under a service
manager; an inherited directory or a transfer under a service manager (the modules render no `inherited` member); any
size beyond the fixtures'. On 16 December the shipped executable started on an inherited directory (listening, its lock
held, one sign-in; no object read or written) and ran the stopped verbs of a completed Store and an inherited one, as the
Standing table says; `migrate` on an inherited file answers `config`.

**Two builds on one directory (16 December 2026).** With the package of 85c4893e5 (A) and that of 23e1add51 (B2, where
the byte root and its object store use the JNI bridge), each a child process, the lock read from `/proc/locks`: a
serving of a directory holds its `.service.lock` exclusively; while A served, B2's start was refused `store-busy` twice
and A's lock stayed; once A ended B2 served and A was refused; the reverse order the same. Shared and exclusive JDK
contenders were refused against either; a JDK holder, shared or exclusive, made both builds' start fail `store-busy`,
and a killed one freed the directory. B2 (as B1 before it) completed a Files transfer and started on the inherited
directory (its lock exclusive too, one sign-in; no object read or written through it), and refused that directory's
stopped verbs and `migrate` as the JVM does.

## Offline transfer (`migrate-store`)

**Run by the shipped executable once for each placement, on a host** (15 December 2026, small fixture archives, a
scratch directory under `/tmp`): the Store placement to `completed source=retired target=complete` (exit 0), its source
read Retired and its target Complete on fresh connections, its successor then served twice by its ordinary file
(carried sessions read byte for byte, new ones written); the Files placement to Complete with the hand-off stamp as the
directory's only addition, its successor served twice through `inherited`. **In verify, on the JVM:** the transfer
test lane runs `migrate-store` through the process entrance with the production scratch and directory checks for both
placements and serves each successor twice through that entrance (the lane runs in a private root directory, because
the build sandbox's own root belongs to another user). **In verify, the packaged executable** (`chronicle-posix-native`,
in the same private root directory) serves `files: "filesystem"` on a fresh store by two processes in turn: an upload
read back with its file in the directory, read again by the second process, which writes a second; a session purged as
its browser purges it has its file removed by the serving's schedule, the other stays. Its two transfers by the packaged
executable (both placements, each successor served twice) are a check built on demand,
`onDemand.chronicle-clickhouse-native-transfer`, not part of verify. **Two builds, on a host (16 December 2026):** the
packages of
85c4893e5 (A, before the guarded directory code moved to the JNI bridge) and of a232e2697 (B1: the scratch check and
the exporter's block directory on the bridge), each action a child process of the build named, read afterwards on fresh
connections, by a no-follow listing and from `/proc/locks`. A missing scratch leaf and a symlinked one: both builds exit
2 `invalid member=transfer.scratchDirectory`, nothing frozen, no table made, the directory unchanged; with a real 0700
leaf each completes. A Store transfer stopped by TERM after its first committed unit (`stopping after the unit in
progress`, `interrupted status=unknown`, exit 1; Frozen, Reserved) was completed by the other build's `resume`, both
orders, on the same reservation and journal prefix, the same scratch lock alone left. After such a stop B1's `cancel`
answered Active and Disabled by one negative decision, its replay changed nothing; on the Files placement B1's
`resume` reached the hand-off and its `cancel` the reclaim receipt of the pin. With the owned server ended at its
endpoint B1's ordinary `cancel` offered `confirm-target-lost=H`, a wrong H was refused (`WrongReservation`), the right
one declared the loss (source Active); started again, the target stood Reserved at the same progress, the replay
answered the same, an ordinary `cancel` was refused `TargetDeclaredLost`. On the Files placement: the ordinary `cancel`
offered H, a wrong H was refused `WrongReservation`, the right one declared the loss (source Active), started again the
target stood Reserved at the same progress, and an ordinary `cancel` was refused `TargetDeclaredLost`. **Not shown with
the shipped executable:** the declaration's replay on the Files placement; a `run` or `resume` repeated on a completed
transfer; a transfer under a service manager. Registered for both placements: Store (`transfer` without placements) and Files (`sourcePlacement` and
`targetPlacement`, each `{"files":{"directory":ABS,"pin":{…}}}`). The command is the README's (`run|resume|cancel UUID`,
`cancel UUID --target-is-lost H`); Files moves extent identity and the target inherits the directory by its hand-off.
Stop every writer first; keep the originating binary and independent recovery material; a foreign write into a
reserved target ends in `TargetOccupied` even after the rows are restored. After an unknown outcome only the exact
committed receipt counts: `interrupted status=unknown` is no rollback; repeat the exact `resume` or `cancel`.
Across upgrades: a completed import is served by later builds, whatever PostgreSQL migrations they add. A transfer
still in flight (neither Complete nor cancelled) is finished or cancelled only by a build of the PostgreSQL layout
that began it; a build with a later migration refuses it `SourceLayout`. Shown by the rule's own cases and a Store
start with the build's layout moved by one (JVM); the Files start and the transfer handle rest on the rule alone; no
later migration exists yet, so no real upgrade was run.

## Limits a user can meet (first applicable wins; a refusal is whole, never a truncation)

- **Importer envelope, per ingest of a source file:** 256 messages, 8 raw records, 1 MiB + 1 KiB of message text,
  2 MiB + 1 KiB of raw bytes; one value at most 1 MiB + 1 KiB; per kind 40,960 rows and 96 MiB of frames; 8 keyed
  records manifest-wide; 319 Revision/Origin/RevisionFile/File/IngestReceipt rows each, 162 FileBlock rows.
- **Authority and registry:** at most 4 account facts of the search admission a namespace (a fifth: `Limit
  kind=AdmissionAccount`); at most 251 retained widths are imported (252: `Limit`); a dropped retained width's table:
  `store-import-widths`. Change history 64 changes.
- **Transfer work:** a superseded job is repaired within 5 rows and 1,673 bytes; 8 terminal upload headers an archive;
  cohorts 128 rows a kind, 32 requests an owner, 32 members a request; publication core 32 records; 10,000 intervals a
  group; tags 11 rows (12 refused); 16 pieces advances (17: `Limit`); heads census 32 sources.
- **Files transfer:** 7 objects for the whole archive (8: `Limit kind=FileExtent`) and 8 upload headers (9: `Limit
  kind=TerminalUpload`), at Preflight, before reservation.
- **Serving:** a declaration change of at most 1,000 owners (`unit-too-large` beyond); startup at most 3,000 retained
  accounts and 3,000 direct edges; 10,000 exact live-source keys (`read-budget` beyond); a metadata head row at most
  131,072 bytes.
- **Read path and search:** 2,048 readable heads, 2,048 facts, 512 KiB of fact text, 64 payload statements; the two
  batching limits of the read path: standing projections batched within one snapshot (a pair fits one statement of
  131,072 rows, 32 MiB read, 64 MiB memory) and publication proofs batched across the returned sessions (256 keys,
  11,184,725 bytes a batch); piece page 256; held proof 263 pieces (264: `read-budget`); purge 16 versions; checkpoint
  255 versions. A search of an imported `text`-form space scores exactly over the stored values: not PostgreSQL's
  scores, not promised identical near ties. The first publication after such an import rewrites the session's pieces.
- **Report:** 100,000 gross `control` rows.
- **Engine:** one unit within 60 s; a unit that cannot finish in it is refused, never shortened.

## Codes and the operator's action

| Codes | Action |
|---|---|
| `config`, `invalid`, `credential-file` | correct the file, its identity (declared), the verb |
| `store-grants`, `store-catalogue`, `store-unlaid`, `store-incomplete`, `store-occupied`, `store-unsafe` | inspect the database and the user's grants by hand; nothing is repaired or initialized over them |
| `migration-required` | an archive not started yet (serve it once), or of another layout (the build that wrote it) |
| `store-counters`, `store-rules`, `store-registry`, `store-ledger`, `store-unadopted`, `store-placement` | restore a consistent store or select the placement it has; do not change the declaration to evade a proof |
| `store-transfer`, `store-imported`, `conflict` | a transfer owns the archive; or it changed after it was observed: start again |
| `store-import-standing`, `-placement`, `-declaration`, `-evidence`, `-adoption`, `-limit`, `-widths`, `-root` | the completed import is not this file's (authority, bounds, pin, directory) or its evidence is damaged: investigate, never retry another route |
| `store-binding`, `store-busy` | the root is not the archive's, or another process holds it |
| `store-serving-only`, `collection-unavailable` | the entrance does not offer that verb for this selection |
| `collection-deletion-disabled` | the report was printed; nothing was deleted (always) |
| `collection-over-budget`, `-backlog`, `-occupancy`, `-inventory`, `-unprepared`, `-placement`, `-transfer-reserved`, `-transfer-standing`, `-manifest-binding` | no inventory was proved; nothing was reported as zero |
| `NotReady`, `Deployment`, `Placement`, `TargetChanged`, `TargetOccupied`, `Limit`, `RootAuthority` (transfer) | see the README's `migrate-store` section |

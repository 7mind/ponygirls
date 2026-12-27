# Chronicle on MongoDB: operator page

This page is the one statement of what this revision does with `storage: "mongodb"` and with a MongoDB target of
`migrate-store`; the [README](../README.md#selecting-a-store) states PostgreSQL and memory. MongoDB is **released**:
the server serves a declared MongoDB configuration, and `migrate-store` carries a PostgreSQL archive to
MongoDB on either placement; what of that was observed with the shipped executable, and what was not, is said under
"Standing in this revision". Production stays on PostgreSQL; no production transfer is planned. Where a command or a
hosting feature needs a mechanism or an acceptance that does not exist, the server answers with a typed refusal and
this page names it (the owner's rule); each such answer is marked **(rule)** below.

## Standing in this revision

S = upload bytes in the store (`files` absent or `"store"`), F = an ordinary directory (`files: "filesystem"`,
`data_dir`), IF = the directory a completed file-placed transfer handed off (`inheritedFiles`, below).

The shipped executable (the statically linked image the package and the modules run) was observed on a host on
15 December 2026, built from that day's revision, against an owned replica set without access control and without a
service manager (marked "host" below); "VM" marks what the on-demand check accepted under the modules; "JVM" marks
what only the tests on the JVM build show, not shown with the shipped executable.

- F, host: on a fresh database `serve` listened; an upload written through the API was read back byte for byte and
  its bytes lay in one object file of the directory (`objects/SHARD/ID`, the server's user, mode 0600; directories
  0700), none in the database; ended by TERM and served again on the same file, the first upload was read back and a
  second written and read through the second process. The JVM writes the same owner and mode.
- F reclaim, host: after a session was purged through the browser (`Purge`), the scheduled pass of the running
  `serve` removed its object file from the directory within 60 s, with no command (the pass runs every 60 s), and
  kept the other upload's.
- S transfer, host: `migrate-store CONFIG run UUID` from a PostgreSQL archive with a published session exited 0
  with `completed source=retired target=complete`; read afterwards, the source was Retired and the target Complete.
  The successor, served by the transfer's own configuration, read the carried session byte for byte, took a new
  upload, was ended and served again, and read both and took another.
- Files transfer, host: the same for a directory archive (Complete, the hand-off stamp in the directory, the objects
  kept in place); the successor, served with `inheritedFiles` (directory and pin), read the carried revisions byte
  for byte from the inherited directory and wrote a new object file in each of two servings.
- Both transfers through `Main.run`, in verify: the transfer test lane runs `migrate-store` through the
  process entrance with the production scratch and directory checks, for the Store and the Files placement, and
  serves each successor twice through that entrance (JVM; the lane runs in a private root directory, because the
  build sandbox's own root belongs to another user).
- The packaged executable in verify (`chronicle-posix-native`, in the same private root directory), every `serve` and
  `migrate-store` a process of that executable: F on a fresh database served by two processes in turn (an upload read
  back with its object file in the directory, read again by the second process, which took a second; a session purged
  as its browser purges it had its file removed by the serving's schedule, the other kept), and both transfers above,
  the Store and the Files placement, each successor served twice.
- Refusals, host: a `data_dir` below a directory its group can write, and a directory replaced after the binding,
  are refused `store-binding` (stage `migrate`, exit 1), as the JVM refuses the same file.
- Two builds, host (16 December 2026): the package of 85c4893e5 (A, before the guarded directory code moved to the
  JNI bridge) and the package of a232e2697 (B1: the transfer's scratch check and the exporter's block directory on the
  bridge); each action below was made by a child process of the build named (its executable read from the live
  process), the databases and directories read afterwards on fresh handles and by a no-follow listing, locks from
  `/proc/locks`.
  - Scratch admission, A and B1 on the same file: a missing scratch leaf, and a leaf that is a symlink to a private
    directory, answer exit 2 `invalid member=transfer.scratchDirectory` and the usage line; the source stays Active,
    the target empty, the directory unchanged. With a real 0700 leaf each runs to Complete, B1 also with
    `CHRONICLE_POSIX_LIBRARY` naming a text file in its environment.
  - Interrupted S transfer: TERM after the first committed unit; the command printed `stopping after the unit in
    progress` and `interrupted status=unknown phase=Copy(…)`, exit 1: source Frozen, target Reserved, the scratch under
    its permanent lock (A and B1 left the same names, modes and sizes). `resume` by the other build, both orders, and B1
    after B1, completed on the same reservation and journal prefix; the target's reads equal the source's; the same
    lock inode alone stayed in the scratch.
  - `cancel` by B1 after such an interruption: `cancelled source=active target=disabled`, the source Active with the
    closed cancellation of that freeze, the target Disabled by the same decision; the replay changed nothing. The same
    for F→IF: B1's `resume` reached the hand-off (one stamp, objects in place), B1's `cancel` the reclaim receipt of the pin.
  - Access-enforcing replica set, a principal without `remove`: B1's `run` stopped at `phase=Link`; after the grant
    B1's `resume` completed. With the principal's role emptied (the target unobservable at its endpoint) B1's ordinary
    `cancel` exited 1 and offered `confirm-target-lost=H`; a wrong H was refused (`WrongReservation`), nothing moved;
    the right one answered the declared-lost line (source Active, the loss durable, the target untouched); restored,
    the target stood Reserved with the same journal; the replay answered the same, an ordinary `cancel` was refused
    `TargetDeclaredLost`, `resume` was refused.
  - Stopped commands by B1 on S and F after one native serving, on a completed S import after its first serving and
    on IF after two: `search-verify [pieces]`, `search-verify-held`, `search-fill` exit 0, as the JVM on the same file.
  - Reclaim by B1's running `serve` (no command): on S a purged session's raw strides left the store 60 s after the
    purge, on IF a purged upload's object file left the inherited directory 60 s after it; the other upload, and every
    object the import names, kept.
  - The byte root, with the package of 23e1add51 (B2: the byte root and its object store on the bridge) as the later
    build: an F directory adopted and written by one build was served by the other on the same database, directory and
    file (the first's upload read byte for byte, a new one written), then by the first again (both read), both orders;
    every earlier file kept its inode and bytes, the marker and `.service.lock` their inodes, and every name and mode
    stayed the format's (0700 directories, 0600 files, empty locks). A Files transfer completed by one build was served
    twice through `inheritedFiles` by the other, both orders (the stamp a hard link of the marker, the original objects in
    place, the carried revisions read, new uploads written); B2's serving erased a purged upload's object from IF at its
    scheduled pass; a run stopped under A was resumed by B2 as above.
  - `.service.lock` of an F directory (`/proc/locks`): servings of A and B2 on distinct listeners both held READ locks
    (two servings of one database are not supported, see Roles; observed for the lock alone); against those two
    holders together an exclusive JDK contender was refused twice and freed nothing, a shared one was granted; an exclusive JDK
    holder made each build's start fail `store-busy` until it was released or killed, a shared one admitted it.
- Not shown with the shipped executable: the sweep of an abandoned part upload; a declared loss on the Files placement
  (no way to isolate the plain owned server at its endpoint); a transfer by a principal that held its privileges from
  the start (only the denied-then-granted run above); a `run` or `resume` repeated on a completed transfer; any
  transfer or IF serving under a service manager.

| | S | F | completed import, S | IF |
|---|---|---|---|---|
| Can serve (`serve`) | yes (VM) | yes (host, VM) | yes, checked first serving (host) | yes, checked first serving (host) |
| Can import (`migrate-store` target) | yes (host) | — | — | yes, Files placement (host) |
| Can run a stopped command | `search-fill`, `search-verify [pieces]`, `search-verify-held` (host, JVM) | the same (host, JVM) | the same, after one serving (host) | the same, after one serving (host) |
| Can reclaim | the scheduled upkeep of `serve` (host: a purged session's strides removed) | the same (host: a purged upload's object erased) | the same (JVM) | the same handle's upkeep, see limits (host: a purged upload's object erased) |

| What the operator runs | Answer | Code (stage) |
|---|---|---|
| `serve CONFIG` | serves; restart rechecks and never re-imports | failures below |
| `serve-standby CONFIG` | **(rule)** refused before any contact: use one active MongoDB service; a writable standby is not offered | `config` (`serve-standby`) |
| `migrate`, `reseed-claim-order`, `count-embedding-change CONFIG` | **(rule)** refused after the configuration is read, before any store, model or JDBC handle: these are PostgreSQL's tools (candidates are judged first, `invalid`) | `config` (the verb) |
| `collect-store CONFIG` | **(rule)** there is no stopped-store authority: refused before any contact, whether the service runs or not; reclaim is the scheduled pass of `serve` | `collection-unavailable` (`collect-store`); an extra argument `invalid` |
| a configuration whose embedding a provider reports (`embedding.manifestUrl`) | **(rule)** refused on the file read, before any store or provider is contacted, for a new and for an existing archive: declare the embedding | `config` (`config`) |
| `search-fill CONFIG [PACE_MS]` | ordinary walk, then the held walk; reports each and their conjunction; incomplete exits 1 | a bad pace `config` (`config`) |
| `search-verify CONFIG [pieces]`, `search-verify-held CONFIG` | independent verdicts, one final report, incomplete exits 1 | other arguments `invalid` |
| a strict command on a laid-out archive no serving installed (any selection) | serve it once first | `migration-required` |
| `search-verify-held`, `collect-store` with a file that cannot be read | the usage line, exit 1 (these verbs are MongoDB's own; without a readable MongoDB file the entry point does not know them) | none |
| `password-hash` | as on every store | — |

## Select and start

The server's file is read by `ConfigFile.read`; it holds no JDBC member. `search` is required: the shared index,
exact scans and an explicit positive deadline (no legacy or approximate reader).

```json
{ "storage": "mongodb",
  "mongodb": { "url": "mongodb://db1:27017,db2:27017/?replicaSet=rs0", "database": "chronicle",
               "user": "chronicle", "passwordFile": "/run/secrets/chronicle-mongodb", "authSource": "admin",
               "startWaitMs": 120000 },
  "search": { "index": "shared", "indexDeadlineMs": 5000 },
  "embedding": { "model": "…", "revision": "…", "dimensions": 768, "queryPrefix": "…", "documentPrefix": "…", "…": "…" },
  "…": "users, listen address, models as on PostgreSQL" }
```

- `url` names the replica set (units of work are transactions); credentials never go into it: `user`,
  `passwordFile` and `authSource` are given together or not at all. `startWaitMs`: 1,000 to 3,600,000 (default 120 s).
- F: add `"files": "filesystem", "data_dir": "/abs/dir"`. The directory is checked from `/`: every ancestor owned by
  root or the service's user and not writable by others unless sticky; the directory itself the service's, mode
  0700, a local Linux file system (no network, FUSE, 9p or virtiofs); it is never repaired.
- IF: instead of `files`/`data_dir`, the dedicated member with the directory and its COMPLETE pin, copied from the
  transfer's own `targetPlacement` (never read from the database, the marker or the directory):
  `"inheritedFiles": {"directory": "/abs/dir", "pin": {"version": 1, "archive": "UUID", "nonce": "UUID", "device": N, "inode": N}}`.
  It is served under the production bounds that the shipped `migrate-store` ran under. A malformed member, or one
  beside `files`/`data_dir`, is refused `config` on the read. An inherited selection is never retried as an ordinary
  one, nor the other way round: a wrong pin answers `store-placement`, another directory `store-binding`, a held
  directory `store-busy`, a database without a completed import `conflict`.
- A new archive starts only under the declared identity. The first serving of a completed import checks its evidence
  and installs what the search needs; serve once, release, then run a stopped command. No automatic layout upgrade:
  finish, or cancel and thaw, on the originating binary first.
- There are no Models readings on MongoDB (the dashboard's Models view is absent).

## After an upgrade to the release with provider sign-in

That release adds one collection to the archive's layout, `ponygirls_account_identities` (the identities of provider
sign-in), without a new layout number.

- **`serve` first.** The first `serve` of the release on an archive that an earlier release laid out makes the
  collection, empty, before its catalogue check. Until then the strict commands on a disk-placed archive
  (`search-verify`, `search-verify-held`, `search-fill`) refuse `bare-layout-required`; on in-store bytes they check
  no catalogue and run as before.
- **A transfer that the release before began is finished by that release.** A target that it reserved and prepared
  lacks the collection, and this release's `resume` refuses it as `TargetChanged`.
- **Back to the release before.** It serves an archive that has the collection: its checks ask for every collection
  it declares and look at no other. It reads and writes nothing of the collection; what provider sign-in wrote stays
  there, and accounts that a provider sign-in made are listed as sign-up accounts that cannot sign in.

The last two points were established by reading the code of both releases, not by a run.

## Roles, commands, hosting

- One serving process a database. A second `serve` on the same database is neither supported nor detected (read,
  not tested): committed writes are fenced on the store head, but scheduled passes can overlap or be reported twice,
  and on F the serving lock of the directory is a shard lock.
- The scheduled pass of the active `serve` sweeps uploads, removes what purges left and collects the index queues,
  at most 256 steps a namespace a turn; it reports backlog and the age of the oldest work, not reclaimable bytes,
  and promises no erasure deadline. On IF the pass is that of the served handle (the same graph binding); named
  cleanup on an inherited directory is proved, and one scheduled turn on it is observed in a case: it erased what a
  purge and an abandoned upload owed and left every object the import still names, byte for byte.
- NixOS (`smind.services.chronicle`) and Home Manager (`smind.hm.services.chronicle`) host MongoDB with
  `storage = "mongodb"`, the `mongodb` options (`hosts`, `replicaSet`, `tls`, `database`, `login`, `startWaitMs`,
  `readinessUnit`: a `NAME.service` of the same service manager that is active once the replica set accepts the
  login) and `search.indexDeadlineMs`, with the upload bytes in the store (`files.placement = "store"`, the default)
  or in the directory `files.directory` below the state directory (`files.placement = "filesystem"`), which the
  modules create private before the server starts and never repair.
  NixOS loads the password with `LoadCredential`; Home Manager names the runtime file. No password enters the store,
  the rendered file or the journal. The modules render no migration unit, no PostgreSQL credential and no backup unit
  or timer; existing backups are left alone. Accepted under real service managers (the on-demand check
  `nix build .#onDemand.chronicle-mongodb-vm`), for each placement on a host of its own: an authenticated replica
  set, the system and the user service held until their readiness unit is active, the service's own user, a restart
  of each, and reads and writes through the second start. For `filesystem` also: the directory the service's with
  mode 0700, every object file in it the service's with no group or other access, and each upload's bytes in an
  object file there. Not accepted under the modules: the reclaim of F (seen on a host only).
- **(rule)** The modules create neither backups nor a standby: arrange a consistent backup of the database yourself.
  An inherited directory (`inheritedFiles`) is not a module option.

## MongoDB principal and denial recovery

The tested principal holds `readWrite` and `dbAdmin` on the store's database. Observed sufficient for a new start,
ingest, publication and search: `find`, `insert`, `update`, `remove`, `listCollections`, `listIndexes`,
`createCollection`, `createIndex` on that database; the scheduled pass needs `find`, `insert`, `update`, `remove`
also on `retrieval_staged` (these are observations, not a proved minimum for every command).

- A start that the server refuses for authorization (its number 13) under a configured login answers
  **`store-grants`** (stage `migrate`, or `identity` where the first read is refused). Grant the missing privileges and
  start again: the refused start leaves three empty collections (`ch_epochs`, `ch_layout`, `ch_users`) beside the
  store head at 0, a standing the next start completes; do not erase it.
- A wrong password, an unknown user or a wrong `authSource` answer `store-fault` (the driver's authentication failure
  carries no server number); a configuration without a login against a server that enforces access answers
  `store-fault` too. An empty or unreadable password file answers `credential-file`.
- A denied scheduled pass is reported with the unit and the actions it needs; the next turn runs again.

A transfer into a replica set that enforces access was run with that principal (a published session moved, the
successor served twice under the same login). The server's own log showed the import issuing only `find`, `insert`,
`update`, `remove` (a `findAndModify` that removes a staged row), `createCollection`, `createIndex`,
`listCollections` and `listIndexes`; a principal that held exactly these on the database, and no built-in role,
completed the same transfer and served. Beyond serving the import needs `remove`.

- A missing privilege and a wrong password are answered `interrupted status=unknown` (exit 1), not by a code: read the
  source's standing. Before the freeze (a principal that can only read) the source is Active and the target untouched;
  `resume` and `cancel` are refused (`SourceChanged`, `WrongReservation`): grant, then `run` again (observed with the
  same UUID; see step 3 of the runbook). A wrong password leaves the same standing. The line names no cause: it is in
  the server's log.
- In the middle of the import (no `remove`: `phase=Link`) the source is Frozen and the target Reserved. After the grant
  the exact `resume UUID` completes, or `cancel UUID` returns the source to Active and disables the target.

## Offline transfer runbook

1. PostgreSQL to one empty MongoDB database, Store or Files placement; no reverse, online or cross-placement
   transfer. Keep the old binary, the same account key, users, declaration, deployment, indexing default and policy.
   Stop every writer, standby and automatic restart on both sides first.
2. The command file (separate from the server's): the PostgreSQL source, the `mongodb` target section,
   `transfer.sourceArchive`, `transfer.scratchDirectory` (an existing private 0700 directory whose ancestry from `/`
   is trusted), and for Files both `transfer.sourcePlacement` and `targetPlacement` as
   `{"files": {"directory": ABS, "pin": {"version", "archive", "nonce", "device", "inode"}}}`.
   A target section with a login (`user`, `passwordFile`, `authSource`) was run into a replica set that enforces
   access; what it needs and what a refusal looks like are in the principal section.
3. `migrate-store CONFIG run UUID` (a fresh UUID for every transfer); on an interruption that names a phase the exact
   `resume UUID`; an interruption that names NO phase froze nothing (the target could not be opened, or refused the
   login or a privilege): correct the cause and `run` again, with the same UUID (observed) or a fresh one, since
   `resume` and `cancel` then have nothing to act on (`SourceChanged`, `WrongReservation`); before
   retirement `cancel UUID`; a lost target only `cancel UUID --target-is-lost H` with the printed confirmation.
   Files transfers keep the objects in place and hand the directory off; nothing is served before Complete.
4. Exit 0 with `completed source=retired target=complete`, `cancelled source=active target=disabled` or the
   declared-lost line; 2 for an invalid invocation or member (e.g. `invalid member=transfer.scratchDirectory`);
   1 for a refusal (`refused code=…`), an interruption (`status=unknown`, not a rollback) or pending cleanup.
5. Then serve the successor: Store with the ordinary configuration, Files with `inheritedFiles` and the pin of step 2.
6. Across upgrades: a completed import is served by later builds, whatever PostgreSQL migrations they add. A transfer
   still in flight (neither Complete nor cancelled) is finished or cancelled only by a build of the PostgreSQL layout
   that began it; a build with a later migration refuses it `SourceLayout`. Finish or cancel before such an upgrade,
   or keep the originating binary. Shown by the rule's own cases and a start with the build's layout moved by one
   (JVM); no later migration exists yet, so no real upgrade was run.

## Size and shape limits

Each bound is refused whole when exceeded (no truncation); the first that applies wins.

| Operation | Limit |
|---|---|
| Serving writes | 25,000 documents and 100,000 index entries a unit, 16 MiB a document, 45 s a unit, 20 s a statement; owner operations bounded by changed keys (e.g. 12,498 new jobs of a rebuild, 12,500 sessions revoked, 24,996 members of a deleted group); refusals `unit-too-large` / `unit-too-long` |
| Search and upkeep | ≤256 collection steps a namespace a turn; 1,024 Float32 pieces a unit (1,026 refused); 16 open attempts a candidate; Cards fold 1,024 readable heads (1,025 `read-budget`); exact semantic or hybrid at 768 dimensions fits 20,000 pieces, refused at 21,846; word search scanned 32,769 refused |
| Held and start | 256 legacy posting rows, 32 lineage runs, 8 MiB evidence; 128 restore prefixes a turn; reverse inventory 1,024 heads, 2 MiB reply |
| Files import | Σ(length + 1) ≤ 256 MiB an origin and ≤ 64 MiB an object (`Limit kind=FileExtent` one byte beyond, before reserve); 128 names a page |
| Import content and registry | 256 members a group, 256 admission facts a kind and namespace (257 `Limit`); revision or value 8 MiB, a raw line 4 MiB; manifest page 8 MiB |
| Importer work and publication | collector report 128 KiB, 2,048 locators; 10,000 intervals a lane; 100,000 linked locators an origin; 12,000 tags a parent |
| Search import | ≤1,024 ordered description pairs; 4 pieces advances (the fifth refused before reserve); heads initial or dead-absent at initial+1 |

A measured fit is not an archive-size guarantee; a hardening review and a rehearsal on a production-sized copy
precede any production transfer.

## Diagnostic index: code and operator action

| Code | Action |
|---|---|
| `invalid`, `config`, `credential-file` | correct the arguments, the file, the declared identity, the placement member or the password file |
| `store-grants` | grant the configured principal the privileges listed above on its database; start again |
| `store-unavailable`, `admission-full`, `admission-timeout`, `runtime-closed`, `unit-too-long`, `conflict-with-writer`, `outcome-unknown`, `unit-too-large` | reach the replica set's primary, relieve contention or narrow the unit; an unknown commit is not a rollback |
| `store-fault`, `store-layout`, `stored-row` | the store's own failure (incl. a refused login); inspect privately, it is no archive verdict |
| `migration-required`, `store-unlaid`, `store-incomplete`, `store-catalogue`, `store-evidence`, `store-unsafe` | serve a genuinely new archive once; otherwise inspect or restore the database, never initialize over it |
| `store-registry`, `store-ledger`, `store-limit` | the imported archive's registry, ledger or a checked read bound: restore a consistent store |
| `conflict`, `transfer-reserved` | observe again; leave a reserved or verified database to its transfer |
| `store-placement`, `store-binding`, `store-busy` | select the placement, pin and directory the archive has; stop the other holder |
| `collection-unavailable` | no stopped-store authority: the scheduled pass of `serve` reclaims |
| offline `NotReady` … `Interrupted` | `migrate-store`'s own codes, as in the README's transfer section |

Where the code depends on the place at which a running command notices a change:

- `search-fill` on IF: a ledger that moves during the held walk is told for that source
  (`search-fill-held ConflictingPoint session=…`); the command exits 1 and no code reaches the failure line. Nothing
  is written. On S and F the same event answers `config`.
- An anchor changed during a walk answers `store-evidence` inside the walk and `conflict` at the walk's next
  acquisition; a binding row changed during a walk answers `store-placement` inside it and `store-binding` at the
  next acquisition. A command started afterwards observes first and tells `store-evidence` or `store-placement`.

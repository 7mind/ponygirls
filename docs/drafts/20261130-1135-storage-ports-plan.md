# Storage ports for a second backend: plan and state of step 1

State file of a multi-session task. Update the slice table when a slice changes state.

## Goal

Run Chronicle, Haystack, Manure and Blabber fully on ClickHouse, as a drop-in replacement for the PostgreSQL
storage layer (owner decision Q252, 2026-11-30). The owner's plan:

1. storage ports and dual tests for every PostgreSQL integration point (this file);
2. ClickHouse implementations of those ports;
3. configuration options that select ClickHouse;
4. tools that migrate existing PostgreSQL data.

Step 1 writes no ClickHouse code and changes no production behaviour. PostgreSQL stays the only production backend
until step 3.

## State and how to resume (2026-12-02 10:21 UTC, host clock)

- **Update 2026-12-02 10:21 UTC (read this first; the bullets below are older).** **No owner decision of
  this session is pending**: eighteen were answered between about 10:13 and 10:21 UTC ("Owner decisions",
  the block of that time; the Log entry of 10:21 UTC says what each started). `main` is `22d91714`
  (another session's commit on top of the fourth landing, `455be7d1`). The integration branch
  `agent/storage-ports-2` is `25bbf6e7` before this document's commit; **the fifth landing is being
  prepared on `25bbf6e7`** (pre-build of the VM and browser checks under a load gate, then
  `land-storage-ports-2.sh`; a background task of the session). **Running or queued** (the session runs
  eight agents at once, reviewers included; ids in the Log): X1a-E (collection without a grant), X5
  (power loss), X6 (the independent review's findings; its merge needs the integrator's correction of two
  statement lists of A0's `ClickHouseStartTest`), S2-PC1 and A1 (Chronicle), S2-M2-2, L1-2, S2-PB3-2
  (follow-ups before three approved slices merge), H7-2 (Q292), G4-2 (Q299), R2 (Q295), S2-ML (Q300),
  M-C1 (Q306). **To start as agents free up, in this order:** P1 (the provider with a server for each
  service, Q309: after X1a-E and S2-M2-2 are merged, since all three change `nix/clickhouse` and the
  module checks; a gate of both model families); H8 (Q310, to H7's agent after H7-2); R3 (Q307: the bound
  on a source's id); L2 after L1-2 and G4-2; then G3+ (Manure's account facade, with Q304's change) on
  the same library; S2-B1 (Blabber's storage skeleton, with Q294's sentence and Q297's bounds) after
  S2-PB3-2; A2 after A1 and S2-PC1; X3 (group commit) after X6 and X1a-E; X1b (each service's daily
  pass and operator command, by its own user) after P1. **Still to be asked,** each when its slice has
  the facts: a server-side fence for the slot, the bound on a commit in doubt and the server's clock
  (X6's `options.md`); what holds Haystack's server stopped between a completed migration and the
  cut-over (S2-M2-2); older engines on a collected store (X1b); the export's catalog read (with C2a);
  Blabber's Q-B2, Q-B6, Q-B8, Q-B9; Chronicle's Q-C6 to Q-C8; a canonical token id at revocation (C2b);
  whether the isolation defect is reported to ClickHouse's security contact (asked in Q309's text, not
  answered by an option). **Known test defects, not re-run when a landing fails only there, until their
  corrections merge:** `TransientPublicationTest` at line 81 (H7-2); `ActivitySnapshotDifferentialTest`
  with two rows of `classes` swapped (H8).
- **Update 2026-12-02 10:01 UTC (read this first; the bullets below are older).** `main` is `455be7d1`.
  The integration branch `agent/storage-ports-2` (head `c0a6bf6d` before this document's commit) holds
  beyond it, each reviewed: C1 with C1-2, X2c, B2 with B2-merge, R1, **A0 (Chronicle's storage skeleton on
  the engine)** and the README notice of the isolation defect. **A fifth landing of this head is being
  prepared** (so that the notice reaches `main`; Log). **The security finding of 2026-12-02 (read the Log
  entry of 09:50 UTC first): the managed ClickHouse provider that is on `main` does not isolate the
  services of one server; Q309 asks the owner where the boundary goes and supersedes Q308.** **Approved
  and not merged, each with a follow-up running before its merge:** S2-M2 (S2-M2-2: the interlock during
  an automatic restart), L1 (L1-2: the initialiser's lock order), S2-PB3 (S2-PB3-2: a start's memory on
  PostgreSQL). **Running** (ids in the Log entries of 06:19, 06:39, 06:46, 07:51, 09:23, 09:26, 09:50 and
  09:56 UTC): S2-PC1 and A1 (Chronicle), X5 (power loss), X6 (the independent review's findings), X1a-E
  (the engine's collection without a grant; the provider's README and a tripwire case), S2-M2-2, L1-2,
  S2-PB3-2. Kept open for a follow-up once their question is answered: H7's agent (Q292) and G4's
  (Q299). **To start next:** X3 (group commit) only after X6 and X1a-E are merged; L2 after L1-2; A2
  after A1 and S2-PC1; S2-B1 after S2-PB3-2 and Q297; the provider's rework and X1b after Q309.
  **Owner decisions pending (18):** **Q309 (the boundary between services on ClickHouse; Q308 is
  superseded by it)**; Q292 and Q310 (two defects of existing Chronicle tests); Q293 to Q297 (Blabber);
  Q299; Q300 to Q306 (Manure); Q307. **Still to be asked,** each when its slice has the facts: a
  server-side fence for the slot, the bound on a commit in doubt and the server's clock (X6's
  `options.md`); what holds Haystack's server stopped between a completed migration and the cut-over
  (S2-M2-2); older engines on a collected store (X1b); the export's catalog read (with C2a); Blabber's
  Q-B2, Q-B6, Q-B8, Q-B9; Chronicle's Q-C6 to Q-C8; a canonical token id at revocation (C2b). **Known
  test defects, not re-run when a landing fails only there:** `TransientPublicationTest` at line 81
  (Q292); `ActivitySnapshotDifferentialTest` with two rows of `classes` swapped (Q310).
- **Update 2026-12-02 09:31 UTC (read this first; the bullets below are older).** `main` is `455be7d1`.
  The integration branch `agent/storage-ports-2` (head `f8e6ac43` before this document's commit) holds
  beyond it C1 with C1-2, X2c, B2 with B2-merge and R1. **A security finding stopped part of X1a: the
  grant of Q278 (`ALTER DELETE` for a service's own ClickHouse user) lets that user read every other
  service's data on the server; reproduced by the author and again by the integrator; nothing on `main`
  or the integration branch has the grant; Q308 asks the owner who runs collection.** X1a's engine part
  is being delivered without the grant by a new author (X1a-E, a gate of both model families), which
  also checks whether today's five privileges are tight against the same class: **a leak there would be
  a hole on `main`; read its result first.** X6's first review showed that the head check narrows the
  independent review's void-header finding to the protocol's base assumption and does not close it; the
  integrator's direction is in the Log (09:09 UTC). **Approved and not merged:** S2-M2 (follow-up
  S2-M2-2: the interlock during an automatic restart) and L1 (follow-up L1-2: the initialiser's lock
  order; a rule value removed). **Running** (ids in the Log entries of 06:19, 06:39, 06:46, 07:32, 07:51,
  08:11, 09:23 and 09:26 UTC): S2-PC1 and A0 (Chronicle), X5 (power loss), X6, X1a-E, S2-PB3 (Blabber),
  S2-M2-2, L1-2. Kept open for a follow-up once their question is answered: H7's agent (Q292) and G4's
  (Q299). **To start next:** X3 (group commit) only after X6 and X1a-E are merged; L2 after L1-2; A1
  after A0 and S2-PC1; S2-B1 after S2-PB3 and Q297; X1b after Q308. **Owner decisions pending (16):**
  **Q308 (who runs collection: the one that matters most)**; Q292; Q293 to Q297 (Blabber); Q299; Q300 to
  Q306 (Manure); Q307 (a bound on a retrieval source's id). **Still to be asked,** each when its slice
  has the facts: a server-side fence for the slot, the bound on a commit in doubt and the server's clock
  (X6's `options.md`); what holds Haystack's server stopped between a completed migration and the
  cut-over (S2-M2-2); older engines on a collected store (X1b); the export's catalog read (with C2a);
  Blabber's Q-B2, Q-B6, Q-B8, Q-B9; Chronicle's Q-C6 to Q-C8; a canonical token id at revocation (C2b).
- **Update 2026-12-02 08:04 UTC (read this first; the bullets below are older).** `main` is `455be7d1`
  (the fourth landing). The integration branch `agent/storage-ports-2` (head `ce7143a9` before this
  document's commit) holds beyond it, each reviewed and merged: C1 and C1-2, X2c, **B2 with B2-merge (step 1
  is complete for Blabber)** and **R1** (the retrieval port's `purgeAll` and a query's id prefixes).
  **Approved and not merged:** S2-M2 (Haystack's cut-over through the modules): its review found the
  interlock open during an automatic restart; follow-up S2-M2-2 runs. **Not approved:** X1a (collection)
  ended at its gate's round limit with one blocker, a security question about Q278's grant (whether a
  delete reads for the key's user what it may not read once the user switches
  `validate_mutation_query` off); X1a-3 runs the experiment first, and **if the server takes such a
  statement the owner is asked again about Q278 before the grant is delivered**. **Running** (ids in the
  Log entries of 05:01, 06:19, 06:39, 06:46, 07:32, 07:51 and 08:00 UTC): L1, S2-PC1, X5 (power loss),
  X6 (the independent review's findings, with a gate of both model families), S2-PB3, S2-M2-2, X1a-3.
  Kept open for a follow-up once their question is answered: H7's agent (Q292) and G4's (Q299). **To
  start next:** X3 (group commit) only after X6 and X1a are merged; L2 after L1; A0 after S2-PC1; S2-B1
  after S2-PB3 and Q297; the follow-up of X1a's advisories (a kill during a rewrite; whether a collected
  slot's token comes free) on the merged core. **Owner decisions pending (15):** Q292; Q293 to Q297
  (Blabber); Q299; Q300 to Q306 (Manure); Q307 (a bound on a retrieval source's id). **Still to be
  asked,** each when its slice has the facts: the bound on a commit in doubt and the server's clock (X6);
  what holds Haystack's server stopped between a completed migration and the cut-over (S2-M2-2); older
  engines on a collected store (X1b); Blabber's Q-B2, Q-B6, Q-B8, Q-B9; Chronicle's Q-C6 to Q-C8; a
  canonical token id at revocation (C2b).
- **Update 2026-12-02 06:58 UTC (read this before the next bullet).** An independent read-only review of
  the commit protocol by a model of another family ended with "not for production data yet" and nine
  findings (Log, 06:46 UTC). Three are confirmed by reading the code; none is reproduced yet. **X6**
  (`agent/engine-protocol-hardening`) reproduces and corrects them, with a gate of two reviewers, one of
  each model family; **X5** (`agent/engine-power-loss`) builds the power-loss test. **X3 (group commit)
  starts only after X6 and X1a are merged.** C1-2 is merged (`d0d46aa0`) and U0 has a section 12 for C2a
  and C2b. Two questions will go to the owner when X6 has measured them (the bound on a commit in doubt;
  the server's clock); the adapters' slices go on meanwhile.
- **Update 2026-12-02 06:30 UTC (read this first).** **`main` is `455be7d1`, the fourth landing of this work**
  (06:02 UTC; Log): Haystack's migration tool (the plan's step 4 for Haystack), G4 (Q280), X2b, F8c (Q282), F6c
  (Q288), H7 (Q287), the follow-ups of F6a, X2+X4 and S2-AP2, and the designs of Blabber (S2-BD, section 13) and
  Manure (S2-MD, section 14) on the engine are on it. The integration branch `agent/storage-ports-2` (head
  `4ca41490` before this document's commit) holds beyond `main`, each reviewed: C1 (`fa281591`) and X2c
  (`21c84c7a`, with two README corrections). **Running** (ids in the Log entries of 01:58, 03:18, 04:43, 05:01,
  05:15, 05:51 and 06:19 UTC): X1a (collection in the engine, Q278; second review round), B2-merge (Blabber's
  storage composition brought onto the moved branch with its review's advisories; B2 itself is approved), R1
  (the retrieval port's `purgeAll` and a query's id prefixes), C1-2 (the check script's three advisories; in
  review), S2-M2 (Haystack's cut-over through the modules), L1 (the account library's rows and rules for
  Chronicle's move), S2-PC1 (Chronicle's ports reworded for a second store: the head of Chronicle's adapter
  chain). Kept open for a follow-up once their question is answered: H7's agent (Q292) and G4's (Q299). **To
  start next:** X3 (group commit, Q277) after X1a on the same core; L2 after L1; A0 (Chronicle's storage
  skeleton on the engine) after S2-PC1; then by the owner's answers the slices of Blabber's design (section 8)
  and of Manure's (section 9). **Owner decisions pending (14):** Q292 (the sampling defect in `awaitServer`);
  Blabber's Q293 to Q297; Q299 (G4's two residuals); Manure's Q300 to Q305; Q306 (the cleaner's quadratic pass,
  a latent defect of Manure on PostgreSQL). Still to be asked, each with the slice that needs it: the bound of a
  retrieval source's id at the port (with R1's report); what a commit that the server refuses at every attempt
  does to the writer (with X3); Blabber's Q-B2, Q-B6, Q-B8, Q-B9; Chronicle's Q-C6 to Q-C8; whether a token id
  must be canonical text at revocation (with C2b). **Until Q292 is answered and its patch merged, a landing run
  that fails only in `TransientPublicationTest` at line 81 is that known sampling defect: it is recorded and
  not re-run** (line 235 is corrected).
- **Earlier update, 01:45 and 02:00 UTC (superseded by the bullet above where they differ): `main` is `291d7e19`**, landed at 01:41 UTC (Log). Where the
  bullets below say that something is "not on `main`" or that a landing run is in progress, that is over: all of
  it is on `main` except the follow-ups of F6a and of X2+X4 (merged on the integration branch at `eaa75d2c` and
  `8ff09e3a`). Running now: S2-M-merge, F8c, S2-MD and S2-BD (designs, in review), S2-AP2's follow-up (in
  review), H7 (Q287 answered: merge its commit when its reproduction is confirmed and reviewed), F6a-2. To start
  next: F6c (Q288, to F6a-2's agent when it has delivered), X2b (the four advisories of X2+X4's follow-up, Log
  01:35), then X1 (collection, Q278) and X3 (group commit, Q277), G4 (Q280), L1 and C1 (Q281), S2-M2 after
  S2-M-merge. No owner decision is pending. **Later update, 02:00 UTC:** S2-AP2's follow-up is merged
  (`a045b581`); G4, X2b and X1a are started (Log, 02:00 UTC, with ids); X3 follows X1a on the same core.

- **Two histories exist; read this first.** On 2026-12-01 the owner asked for the local `main` to be rebased onto
  `origin/main` (`02d206d7`, six commits of another author in two pi-extension directories, which no local commit
  touched). The local history has merges that were resolved by hand, so it was not replayed by `git rebase` but
  replanted by `.local/storage-ports/rebase-20261201/transplant.py` (untracked, main checkout): every commit that
  descends from the old base `8319b0a4` was written again with the same author, committer, dates, message and
  topology, its parents replaced by their images (`8319b0a4` by `02d206d7`) and its tree being its own tree with
  origin's change applied (`git merge-tree`); side branches that fork from older, already pushed history keep
  their ids. 323 commits were written and checked pair by pair (the same change against the first parent, the same
  tree outside the two directories). The map is `docs/drafts/20261201-2130-replant-onto-origin-map.tsv`.
  **Every commit id written in this document before 21:17 UTC on 2026-12-01 names the old history**; the statements
  about verification there are about the old trees, which differ from their images in those two directories only.
  The old commits stay reachable in this clone under `refs/backup/pre-rebase-20261201/` and the frozen branch.
- **`main` is on the new history, and the new history is published.** `main` was moved to `5437f56a` (was
  `4e4c4527`) at 21:38 UTC on 2026-12-01 by `git reset --keep` in the clean main checkout, after `scripts/verify
  all` and the seven checks that take the extension directories had passed on that tree (owner's answer to Q276).
  Since then, not by this session: `origin/main` is `5437f56a` (pushed), so **the history must not be rewritten
  again**; and `main` moved on to `029ee4eb` by three commits of another session (the flake-upgrade skill), which
  the integration branch has merged. The old head is `refs/backup/pre-rebase-20261201/main`. Landings work as
  before: `land-storage-ports-2.sh` on a clean detached worktree of `agent/storage-ports-2`'s head, which must
  descend from `main` (merge `main` in first if it moved).
- **The integration branch is `agent/storage-ports-2`** (worktree `.worktrees/wt-ponygirls-storage-ports-2`), on the
  new history. Every slice that ran on the old history has been carried over by
  `.local/storage-ports/rebase-20261201/transplant.py` (usage: `transplant.py 8319b0a4bff2c14078366c2e0a169c554cfd1773
  02d206d71c7c7fe9f0e953873b1d5a6dfccc1082 .local/storage-ports/rebase-20261201/map.tsv <branch>` prints the
  head's image; it is idempotent); their images are kept under `refs/rebase-20261201/`. The old
  `agent/storage-ports` is frozen at `ae2c98df` and nothing runs on it any more; it, its worktree
  `.worktrees/wt-ponygirls-storage-ports` and `refs/rebase-20261201/*` can go once S2-M's image is merged (the
  slice S2-M-merge does that); keep `refs/backup/*`. New slices start from `agent/storage-ports-2`, and their gates
  name it.
- **Not on `main`, merged on the integration branch** (head `6574cf68` before this document's commit), each
  reviewed: S2-PB and S2-PB2 with follow-ups (Blabber's ports for a second store; the pull as a coarse operation),
  H3, F4 with follow-ups, S2-H3 with follow-up (the managed ClickHouse provider), S2-H2a with follow-ups (Haystack's
  server selects its store), H4, S2-H2c (the native executable on ClickHouse), H5 (the restart defect, Q274),
  S2-H2b with follow-up (the Nix module options), S2-H4 (a start in time proportional to what changed), **S2-AP2
  (the shared account port's change, Q266)**, X2+X4 (the engine's scope and several reads in one statement), F8
  and F8b (Chronicle's search behind ports), F6a (uploads behind `UploadStore`), H6 (the VM checks' boot guard,
  Q283), the designs S2-CD (Chronicle on the engine) and U0 (Chronicle's credential store on the shared library),
  and `main`'s `029ee4eb`.
- **The account port's change is merged**, so the condition for landing Haystack's store selection is met (the
  owner wanted Haystack on ClickHouse built on the corrected port): **a landing of the integration head is the
  next step** (see "Verification state").
- **Running** (00:55 UTC), all on the new history: S2-M-merge (Haystack's migration tool brought onto the
  integration branch; S2-M itself is approved, image `7b497eb6`), F8c (the start-time defect, Q282), S2-MD (Manure
  on the engine: design), and the follow-ups of F6a, X2+X4 and S2-AP2. Ids are in the Log entries of 23:50, 00:05,
  00:20, 00:25, 00:38, 00:40 and 00:44 UTC. Not started, held until the landing run is through so that the host is
  quieter: G4 (Q280), L1 and C1 of U0 (Q281), X1 (Q278), B2, S2-PM.
- **Verification state of the integration tree.** The last complete passing run is on the old history
  (`cb077219`). On the new history: on `e30d2404` every member of `verify-all` passed but the two unit-graph VM
  checks, whose 120 s boot bound expired on this host (no KVM); the owner had the bound raised to 600 s (Q283, H6)
  and both passed on `b9b8e367` when built one at a time at a load below 24 (Log, 00:13 UTC). Nothing later has
  had a complete run. **VM and Chromium checks need a quiet host**: build them first, one at a time, with
  `.local/storage-ports/build-checks.sh WORKTREE HEAD OUTDIR CHECK...` (a load gate before each; usage in its
  header) on a clean detached worktree of the exact commit; a verification or landing run on the same tree then
  reuses them (a cache hit is valid evidence, `AGENTS.md`). The checks concerned: `service-unit-graph-vm`,
  `hm-service-unit-graph-vm`, `clickhouse-unit-graph-vm`, `hm-clickhouse-unit-graph-vm`,
  `clickhouse-unit-restart-policy-vm`, `haystack-clickhouse-vm`, and the browser checks `haystack-browser`,
  `blabber-browser`, `chronicle-browser`, `account-web-browser`. A landing run for the head that holds this
  document's commit was being prepared when this was written (a background task of the session; its output is
  `.local/storage-ports/landing-<head>-1/`).
- **Owner decisions pending**: none. Q282 is answered (option 1: correct the start-time defect now, slice F8c,
  after F8b has delivered), Q283 too (H6). Q281 is answered (the recommended
  set; the production counts are in the Log, 21:49 UTC: nothing blocks P6c and P6d). Answered today and to be
  built: Q277 (group commit, X3), Q278 (collection with two grants and a
  daily pass, X1), Q279 (one writing process), Q280 (two corrections of the account library, G4). Not yet asked,
  recorded in S2-CD's section 8 for when their slices are cut: Q-C6 (the semantic leg at Chronicle's size: an
  exact scan ordered by owner, consistent with Q261), Q-C7 (whether a source can change its owner), Q-C8 (a
  trigram index for the literal search).
- **Next, in order of what unblocks them:** after S2-AP2: a full verification and a landing; then G4 (Q280), L1
  and C1 of U0 (L1 needs S2-AP2; C1 extends Chronicle's account characterisation, which S2-AP changed), S2-PM
  (Manure's ports), B2 (Blabber's three PostgreSQL pieces outside `ChatStore`), G2. After X2+X4: X1 (collection,
  Q278; the provider's grants and its sandbox check with it), then X3 (group commit, Q277), one after another
  because they change the same core, the later one merging the integration branch in before it delivers; then
  S2-PC1. After S2-M: S2-M2 (the migration as a unit of the modules, a heap bound option, a VM check of the
  cut-over). After F6a and C3: `RawStore` (F6b). After S2-PB2's follow-up and B2: S2-B. F10 last. U0's slices: L1
  and C1 after S2-AP2 (C1 needs nothing of the library, but it extends `AccountHttpCharacterisationTest`, which
  S2-AP changed); then L2, C2a, C2b, C3.
- **Session mechanics learned the hard way:** the session's agent capacity (8 runnable, 12 resident) counts
  nested agents that slices start, so briefs say "do the work yourself" and new slices queue; `list_agents`
  answers with tens of thousands of characters, so agents are followed with `wait_agent`, a cursor and explicit
  targets; a review report is readable only after its task settles, and only the last generation's report is
  kept, so what a slice measured in an earlier round is in its evidence directory and its READMEs; notes wait in
  the untracked `.local/storage-ports/pending-plan-notes.md` of the main checkout until the next plan commit.
- To integrate a finished slice: read its report and its review (if the session that started it is gone: its
  branch, its README, its row and Log line here), apply or schedule every advisory, `git merge --no-ff`, add a
  Log line. If the slice merged the integration branch in, its review and its gate checks compare against the
  merge base with `agent/storage-ports`, not against the slice's first base. Copy a slice's evidence to
  `.local/storage-ports/evidence/<slice>/` (untracked, outside every worktree) before its worktree is removed.
  Inner loops and verifications run on a detached worktree of the exact commit, never in the integration
  worktree, and are started in a later call than the last commit.
- To land: `.local/storage-ports/land-storage-ports-2.sh WORKTREE SHORT_HEAD NEW_OUTDIR` on a clean detached
  worktree of the exact commit. It takes the host's shared landing and verification locks
  (`.local/blabber-product/landing.lock`, `verify.lock`), waits while the 1-minute load is 64 or more, runs
  `scripts/verify all`, `scripts/restart-acceptance.sh POOL` with the registered calibration and the native
  indexing-recovery acceptance of `chronicle/tests`, and fast-forwards `main` only if all three exit 0, the
  worktree is still clean and `main` did not move. `.local/storage-ports/verify-only.sh` runs the first of the
  three without landing. Both scripts are untracked. A failed or INVALID check is diagnosed before anything is
  run again (Q255, Q256).
- What production use of ClickHouse still needs is listed at the end of the Log ("Before production use of
  ClickHouse").

## Why the ports must state guarantees

ClickHouse has no production multi-statement transactions, no row or advisory locks and no unique or foreign keys
(clickhouse.com documentation read 2026-11-30: one `INSERT` into one table and partition is atomic; `BEGIN`/`COMMIT`
are experimental, need Keeper, work on non-replicated MergeTree only). A ClickHouse storage layer therefore provides
atomicity, mutual exclusion and uniqueness itself. A port that names a PostgreSQL mechanism (a JDBC connection, a row
lock, a constraint violation) cannot be implemented there; a port that names the guarantee can.

## Design rules

- **R1. Business logic sees ports only.** Application services, HTTP layers, domain models and workers depend on
  storage traits. A port mentions no `java.sql` type, no SQL text, no PostgreSQL name and no backend handle.
- **R2. A port states guarantees.** Its Scaladoc says what is atomic, what is isolated from what, what is unique, what
  order holds and what is durable when a call returns. Two shapes are in use and both are allowed:
  coarse operations, each atomic (`haystack.storage.ItemRepository.commit`), preferred for new ports; and a unit of
  work, `transaction[A](work: View => A): IO[A]`, whose view exposes every store that must change together
  (`blabber.storage.ChatStore`, `manure.Metadata` with `accounts`, `ponygirls.auth.AccountStorage`).
  No transaction handle crosses a port: stores are composed inside each backend's adapter.
- **R3. Three artefacts per port.** The PostgreSQL adapter; a hand-written in-memory implementation (strict: it refuses
  what the PostgreSQL schema refuses); a contract suite written once and run on both. Business-logic and HTTP suites
  that use the port are parameterized the same way. PostgreSQL-only suites remain for exact semantics (locks, races,
  schema refusals, query plans) and say so.
- **R4. Existing test conventions.** munit; an abstract suite with `Memory…` and `Postgres…` concrete classes over an
  adapter object; the PostgreSQL leg uses an owned cluster and never skips under the runners and the Nix checks
  (Haystack, Manure, Blabber and the runtime fail without their environment; Chronicle and `service-auth` skip
  explicitly outside the runners and fail under `CHRONICLE_REQUIRE_POSTGRES` / `ACCOUNT_REQUIRE_POSTGRES`; keep
  each module's convention); runners end in `scripts/junit-gate.py`. No mock library.
- **R5. PostgreSQL building blocks stay PostgreSQL.** `JdbcDatabase`, `PostgresRetrieval`, `AccountSql` and the
  migration ledgers may use `java.sql.Connection`. Only PostgreSQL adapters and wiring (`Main`, plugins) refer to them.
- **R6. Wiring picks the adapter.** No configuration key changes in step 1.

## Slices

| # | Slice | Branch | State |
|---|---|---|---|
| A | `shared/retrieval-*`: backend-neutral index port (`RetrievalUnit`, `RetrievalStore`), in-memory index (`MemoryRetrieval`), worker over the port; 56 cases on both implementations, 11 PostgreSQL-only | `agent/retrieval-port` | on `main` (`fc3a2073`), 2026-11-30 |
| B | Blabber: no `java.sql` in `ChatTransaction`, domain model or application code (`CallerStanding`); a case on both stores that fails when the standing check is skipped | `agent/blabber-store-port` | on `main` (`fc3a2073`), 2026-11-30 |
| C | Chronicle: inventory of integration points, guarantees and a port map: `docs/drafts/20261130-1200-chronicle-storage-inventory.md` | `agent/chronicle-storage-inventory` | on `main` (`fc3a2073`), 2026-11-30 |
| D | Haystack: accounts and retrieval behind one port, `HaystackStorage`; HTTP, account and retrieval suites on both stores (205 cases on both, 144 before) | `agent/haystack-store-ports` | on `main` (`ff5e5fac`), 2026-11-30 |
| E | Manure: search behind `SearchStore`; search and HTTP suites on both stores | `agent/manure-search-port` | on `main` (`572ff479`), 2026-11-30 |
| E2 | Manure: root binding, root-identity migration and schema bootstrap behind `RootBindingStore` and `RootMigrationStore` (202 Manure cases on both stores, 65 before E) | `agent/manure-root-binding-port` | on `main` (`87c74036`), 2026-11-30 |
| F0 | Chronicle: one test adapter per backend (`StoreAdapter`, `MemoryAdapter`, `PostgresAdapter`), a shared reset with an ownership interlock | `agent/chronicle-contract-groundwork` | on `main` (`ff5e5fac`), 2026-11-30 |
| F3a | Chronicle: a port-level vocabulary for storage failures, `StorageFailure` (the worker and the HTTP layer stop reading JDBC failures) | `agent/chronicle-storage-failures` | on `main` (`ff5e5fac`), 2026-11-30 |
| F3b | Chronicle: holds and store time in the in-memory archive (a clock given at construction, `ContractStore.advance`), one shared decision for failure outcomes (`FailureRecord`), the hold's guarantees on `SessionArchive`, an opaque `ClaimAttempt`; the worker's failure cases on both stores (the in-memory legs ran 142 cases before the slice and run 261 after the merge, one of them F1's) | `agent/chronicle-holds-store-time` | on `main` (`8c4b711b`), 2026-11-30 |
| F1 | Chronicle: the read budget's byte measure defined by the port (Q254), `ReadMaterialization` out of the port signatures | `agent/chronicle-read-budget` | on `main` (`ff5e5fac`), 2026-11-30 |
| F11 | Chronicle: the case fold of stored fragments and Find's matching rule defined by the port (Q254): `TextFold.fold`, `TextFold.position` and `SessionMessageSearchPolicy.matches`, held equal to PostgreSQL's `lower(… COLLATE pg_unicode_fast)` and `strpos` by a differential suite; the in-memory Find, hint store and Activity index fold by the definition; the list for F8 is in the inventory, section 4.12 | `agent/chronicle-text-fold` | on `agent/storage-ports` (merged at `615dd8cb`), not on `main` |
| F7 | Chronicle: the claim in both orders behind the port (`JobClaims`, a port beside `SessionArchive`, with the guarantees of both orders; `claimInLane` without its default); eligibility and order as one pure rule (`ClaimRule`: a plan per claim; `ClaimOrder` renders its steps from it; the statement trace of claims in both orders identical before and after); the in-memory archive claims by it in both orders (lanes, since when a job waits and its class, the owners' indexing choices, parking); Activity's claim-order reads in memory (`MemoryActivity`); the claim-order suites and the rows F3b left PostgreSQL-only on both stores (the fast suites: 56 suites and 616 cases on the integration branch, 67 and 717 with the slice). Not converted: `AnnotationContinuationContract` under the waiting order in memory (Q263) | `agent/chronicle-claim-order-memory` | on `agent/storage-ports` (merged at `6a18f576`), not on `main` |
| F9 | Chronicle: the publication's guarantees on `SessionArchive`; its decisions between statements shared by both stores (`PublicationRules`; the statement trace of ten publications identical before and after); the in-memory archive stages, resumes and switches (`MemoryPublications`: incremental parent, lineage membership, reuse across runs, the resume hint); `PublicationContract` (15 cases), `WindowReuseContract` (6) and three more cases of `AnnotationContinuationContract` on both stores; `agent/storage-ports` (`329f67dc`: S2-P, F11, F2) merged into the branch | `agent/chronicle-publication-memory` | on `agent/storage-ports` (merged at `eaabe5d2`), not on `main` |
| F2 | Chronicle: the session reads behind `SessionReads` (`session`, `readSession`, `messages`, `pageChunks`, `locateMessage`, `statuses`, with `PassageReader`, `MessageSearchReader` and `ContextReader` gathered under it); `Application` takes it, and keeps `PostgresArchive` for `GetRaw` alone, `Database` and `Auth`; the reads in the in-memory archive (`MemorySessionReads`); `SessionReadsContract` and `SessionReadsBoundaryContract` on both stores (34 cases a store: 14 whole from the PostgreSQL-only suites, the reads of 8 more beside their originals, 12 for the port's guarantees; one more on PostgreSQL alone, for a read across a switch of an owner's indexing) | `agent/chronicle-session-reads` | on `agent/storage-ports` (merged at `4966fb71`), not on `main` |
| F4 (**merged** at `2854ade6`, `750d4e8b` and `2f088dcb`, not on `main`: `AccessEpochs`, `StorageMaintenance`, `ArchiveLifecycle` with their PostgreSQL adapters, in-memory sides and contracts of 8, 9 and 9 cases a store), F8 (**merged** at `e30d2404` on the new history, approved after two rounds: `SearchIndex` and `ArchiveIndex` with their guarantees, the search rules defined once with a differential suite against PostgreSQL, an in-memory index, contracts on both stores, search under maintenance and purge; Log 21:52 UTC), F8b (its review's follow-up, running since 21:55 UTC, `agent/chronicle-search-followup`), F6a (uploads behind `UploadStore`, running since 21:55 UTC, `agent/chronicle-uploads-port`), F6b (`RawStore`, after C3), F5 (replaced in its account part by U0's slices; `OwnerMutations`, groups and receipts are C3), F10 | Chronicle: epochs, maintenance and lifecycle (after F2); accounts and owner mutations (after F2, F4); uploads and raw (after F2, F5); search in memory (after F2, F11); the boundary enforced by the build (last). From F9 for F4: the sweep of staged generations no run continues, a purge that removes a source's jobs, checkpoints, references and staged generations, the retirement queues, the owner's indexing choice in a publication; for F8: search entries per piece and tag counts in memory | | not started |
| H1 | Chronicle product correction (Q257, option A; Q258): `claimHead` asks for the owner's next candidate when the fenced UPDATE changes no row | `agent/claim-head-next-candidate` | on `main` (`ff5e5fac`), 2026-11-30 |
| H2 | Blabber test correction for `EmberSuite` (Q259: setup in process, last wait `count == 0`, the fixture owns its HTTP client) | `agent/ember-suite-own-connection` | on `main` (`ff5e5fac`), 2026-11-30 |
| G1 | `shared/service-auth`: the in-memory storage implementations in main code; Haystack and Blabber without a test-to-test dependency; ports and PostgreSQL building blocks named in its README | `agent/service-auth-memory-main` | on `main` (`ff5e5fac`), 2026-11-30 |
| G2 | `shared/service-auth`: the PostgreSQL building blocks in a package of their own (imports in all four services; after F3a, to avoid conflicts in Chronicle) | | not started |
| S2-E | Step 2: `shared/clickhouse-runtime`, the ClickHouse storage engine of the design's section 5 (the commit protocol of 5.2, snapshot reads, a unit's own writes, staged tables, an adapter's own `SELECT` at a snapshot), no adapter and no port; an owned test server (`nix/tests/with-owned-clickhouse.py`: the nixpkgs binary, or Docker for development); check `clickhouse-runtime-jvm`, a member of `verify-all` only | `agent/clickhouse-runtime` | on `agent/storage-ports` (merged at `9829b1f7`), not on `main` |
| G3 | Manure: its hand-written in-memory accounts replaced by the library's logic over in-memory rows (needs a public facade in the library; G1's report lists the steps) | | not started |
| S2-P | Step 2 (Q261): the port changes of the ClickHouse design for the shared retrieval port, the shared account port and Haystack. A failure vocabulary for stores (`ponygirls.storage.StorageFailure`: `outcome-unknown`, `conflict-with-writer`, `unit-too-long`, `unit-too-large`) and what Haystack's callers and the shared worker do for each class; units of work that only read (`RetrievalStore.read` over `RetrievalReads`, `AccountStorage.read` over `AccountReads`) and their callers; the sentences of the design's section 6 restated (its 6.2 says row by row what was adopted, what differently and what is open); `EpochSeconds` bounded to 38 digits on each side of the decimal point. PostgreSQL's statements and transactions are as before (a statement trace of Haystack is identical). Record: `docs/drafts/20261130-2100-ports-for-second-store.md`. Open: Blabber's and Manure's ports, Chronicle | `agent/ports-for-second-store` | on `agent/storage-ports` (merged at `42a2c78b`), not on `main` |
| S2-E2 | Step 2: the engine's answers closed before any adapter is built on it (the third review's findings). An answer is the server's only if it names the statement's query id; the next slot after a used-up token is taken at the pace of a repeat and not by a closing engine; every setting by which a profile or a session of the server changed an acknowledged answer or an acknowledged block travels with the statement (the design's experiments 20 and 21, section 11 f); the four classes of S2-P's vocabulary are `ponygirls.storage.StorageFailure`s, and the module's README says what an adapter maps | `agent/clickhouse-runtime-answers` | on `agent/storage-ports` (merged at `29366ce9`), not on `main` |
| S2-R | Step 2: the retrieval index on the engine. `shared/retrieval-clickhouse`: `ClickHouseRetrieval` is `RetrievalUnit` over a `WriteView` and `RetrievalReads` over a `ReadView` (`on`, `reads`), and a `RetrievalStore` over an engine (`units`); rows of `control` under the kinds `retrieval.*` (source, job, one row for each `accept`, publication), chunks and vectors staged and read only through the stages those rows name; words by the rule `words-v1`, the semantic leg an exact scan, account control through `PreferenceRows` (the account adapter's preference rows, read in the index's statements). The contract suites of the index moved to the test sources of `shared/model-http` (`ponygirls.retrieval.contract`) and run on three stores: 67 cases on each before the slice, 69 after it (two for the worker's pacing); 14 more cases on ClickHouse alone, one of them over the account adapter's own preference rows and its published layout. The shared worker paces and bounds its repeats of a refused unit (`IndexingWorker.Repeats`, 50 ms and 20). Check `retrieval-clickhouse-jvm`, a member of `verify-all` only; part `retrieval-clickhouse` of the shared runner. Open: Q265 (two ClickHouse legs, each with a case of hundreds of units, declare a bound of 5 minutes for a case in place of munit's 30 s) | `agent/retrieval-clickhouse` | on `agent/storage-ports` (merged at `2f1e86d0`), not on `main` |
| S2-A | Step 2: the account storage on the engine. `shared/service-auth-clickhouse` (`ponygirls.auth.clickhouse`): `AccountRepository`, `ImperativeUserRepository` and `IndexingPreferences` over the rows of one unit of the engine, beneath the module's own logic, so that the account rules exist once for three stores; what a store of rows shares is in `shared/service-auth` and used by the in-memory storage too (`RepositoryAccountStore`: the composition above the rows; `RowChecks`: what the tables refuse of a value; `IndexingPreference.changed`: the epoch's rule), no PostgreSQL building block touched (the statement trace of four account contract suites on PostgreSQL identical before and after: 13,364 statements); `ClickHouseAccountStorage` (`AccountStorage`) and, over a view of the engine the caller supplies, `ClickHouseAccounts`; the name space `account.*` (`AccountKinds`); `IndexingPreferenceLayout`, the preference rows for an index of the retrieval adapter. The six account contracts on three stores (114 cases on ClickHouse, none changed) and 40 ClickHouse-only cases for what the store does in place of PostgreSQL's lock waits (two engines over one database, faults by the engine's proxy, the server killed); check `service-auth-clickhouse-jvm`, a member of `verify-all` only | `agent/accounts-clickhouse` | on `agent/storage-ports` (merged at `cd287695`), not on `main` |
| S2-H1 | Step 2: Haystack's storage on the engine. `haystack.storage.clickhouse` (a package of the server, where `Main` chooses a backend): `ClickHouseStorage` is `HaystackStorage` over one engine, and composes the items (`ClickHouseItemRepository`: rows of the kinds `haystack.*`), the account adapter (with the identities the items name) and the retrieval adapter (bound to the account adapter's preference rows). An item commit, its recorded write, its projection and the preference reads it depends on are one unit of the engine; `search`, `complete` and `observedValues` evaluate in the process over the items read at one snapshot (measured: 49 ms at 1 000 items, 0.56 to 0.88 s at 20 000; one statement of the server 17 and 66 ms, not built). The sixteen contract suites over `StorageAdapter` and `RepositoryAdapter` on three stores, 211 cases on each, none changed, split or given a bound of its own; 10 ClickHouse-only cases (two engines on one database, an unknown outcome, the server killed between an item's staging and its block, reads and start-up of several statements). The suites of the storage are a configuration of the server's build (`ClickHouseSuites`), the part `clickhouse` of Haystack's runner and the check `haystack-clickhouse-jvm`, a member of `verify-haystack` and `verify-all` with the three checks of the engine and the adapters. `Main`, the configuration, the native image and the Nix modules are unchanged (S2-H2) | `agent/haystack-clickhouse` | merged into `agent/storage-ports` at `254c7752` (reviewed: approved with four advisories, Log 2026-12-01 07:35 UTC); not on `main` |
| S2-AP | Q266: no password derivation (verification or hashing) inside a unit of work of the account storage, on memory, PostgreSQL and ClickHouse: the derivation's result is bound to the stored material it was computed against, and the unit proceeds only if that material is unchanged; every other decision of a sign-in stays inside the unit | `agent/account-derivations` | approved after three review rounds at old `4a89e500` (image `d772bba4`), not merged: S2-AP2 merges it |
| S2-H2a | Step 3 for Haystack, first part: the configuration that selects the store (`storage`, `clickhouse`), `Main` and start-up on ClickHouse, the HTTP answers of the store's failure classes, `migrate` and `check-config`; first the two items of S2-H1's last review (the layout number, the weak case of `ClickHouseItemsTest`) | `agent/haystack-store-selection` | on `agent/storage-ports` (merged at `c4f69c0f` and `513eaf8a`), not on `main`; not to be landed before S2-AP |
| S2-PB | Step 2 for Blabber, first part: its ports worded and shaped so that a second store can keep them, as S2-P did for the shared ports and Haystack. The store's own failures (P1); `lockRoom`, `lockOrCreateRoom`, `lockParticipants` as guarantees (P2, P17); `ChatStore.read` over `ChatReads`, one state per call, with history, roster, room list, live hints, search pages and the reads of retention and of the start-up projection moved to it (P3); bounds, with `expire` answering `ExpiredPart(messages, participants, more)` (P19, P20); every caller's handling of the four classes (routes, post limiter, retention, a person's report, live hints, the start-up projection, each repeat bounded). **P11 not adopted**: an acknowledgement is visible at once (roster, a returning session's cursor, the room list's counts), so a store may not record it late; decided by Q271. No ClickHouse code; the statement trace of the eight PostgreSQL suites has the same 541 unit shapes. Blabber's runner: 26 suites, 718 cases (27 new per store with the follow-up) | `agent/blabber-ports-second-store` | on `agent/storage-ports` (merged at `223e49f3`), not on `main` |
| S2-PB2 | Blabber: the pull as a coarse operation of the port (Q271, option 1), so that a store can read at a snapshot and write the acknowledgements of the pulls that wait in one block, each pull answering when its block is committed; nothing a client observes changes; PostgreSQL's statements and transaction unchanged, shown by a trace | on `agent/storage-ports` (merged at `6434479b` and `b3c7d842`), not on `main`: `ChatStore.pull`, `PullRule`, `Acknowledgement`; a pull and a unit that names its participant take effect one after the other; `BatchingPullStore` as a third leg; Blabber's runner 37 suites, 958 cases |
| B2 | Blabber, step 1 completed: the three PostgreSQL pieces outside `ChatStore` behind ports with in-memory sides and contracts: the binding of declared ids (`DeclaredIds`), the names chat data retains (`ChatIdentityHistory`, `ChatData`), the caller's standing on the chat connection (`SqlStanding`, `ConnectionStanding`) | | not started (after S2-AP) |
| S2-B | Blabber's storage on ClickHouse: `ChatStore` over the engine with the account and retrieval adapters; its contract suites on three stores | | not started (after S2-PB2 and B2) |
| S2-PM | The same for Manure's ports (`Metadata`, `SearchStore`, `RootBindingStore`, `RootMigrationStore`) | | not started (after S2-AP) |
| H3 | The restart-acceptance harness: the stub model server's port from `free_port()`, a number handed out at most once in a run, the wrapper's header and exit statuses (left by the review of Q264's correction) | `agent/restart-acceptance-residuals` | on `agent/storage-ports` (merged at `05dbf8c6`), not on `main`: the stub's port from `free_port()`, a number handed out once in a run, exit 4 with one final line for a run without a verdict; self-check 84 ok |
| S2-H2b | Step 3 for Haystack, second part: the module options `storage` and `clickhouse.*` in both module families (a shared `nix/lib/service-clickhouse-options.nix`), wired to the provider's `connections.KEY`; the PostgreSQL backup units only when PostgreSQL is selected; a check that gives both renderings to the native `check-config`; the native image with the ClickHouse path and a check `haystack-clickhouse-native` (the Node suite `tests-current` with a ClickHouse lane) | on `agent/storage-ports-2` (old `cb077219`, `ae2c98df`), not on `main`: `storage` and `clickhouse.*` for NixOS and Home Manager, `haystack-module-config`, `haystack-clickhouse-vm`; the unselected store is neither waited for nor read |
| S2-H3 | A managed single-node ClickHouse for the NixOS and Home Manager modules, as `ponygirls.servicePostgres` is for PostgreSQL (Q270; no OCI image): `nix/clickhouse/` (options, policy, provider script, README), adapters for both module families, a restricted user per key whose grants are found by a sandbox check that runs the engine and Haystack's storage as that user on a server started from the provider's written configuration | `agent/service-clickhouse-provider` | on `agent/storage-ports` (merged at `ab9c94ea` and `b9587381`), not on `main` |
| S2-H2c | Step 3 for Haystack, third part: the native executable on ClickHouse, exercised by its transport suite (`haystack/server/tests-current`, 42 cases unchanged, a ClickHouse lane of the fixture) in a check `haystack-clickhouse-native`; what the native build needs; memory and start-up measured | `agent/haystack-clickhouse-native` | on `agent/storage-ports` (merged at `93d4df3a`), not on `main`: 42 of 42 cases unchanged on the native executable; start-up 24 ms an item and no heap bound are open conditions |
| H4 | Haystack, test only: `PostgresTimeBoundsHttpTest` no longer depends on which of two real-time bounds expires first (left by the reviews of S2-H2a's follow-ups) | `agent/haystack-time-bounds-case` | on `agent/storage-ports` (merged at `4229b3b1`), not on `main` |
| S2-CD | Step 2 for Chronicle, the design: every integration point mapped to the engine, deletion and collection, the write load against the one writer queue with measurements, group commit designed and measured, a slice plan, questions for the owner; documents only | `agent/chronicle-clickhouse-design` | on `agent/storage-ports-2`: `docs/drafts/20261201-1717-chronicle-clickhouse-design.md` (approved after two rounds); its questions for the owner are to be brought |
| H5 | Haystack, a defect on `main` on every store (Q274): a server could not start again once its store held an item whose approved fields were sent in unsorted key order. The projection computed from the canonical form at commit and at start-up alike; a contract case on three stores; the start-failure line names the index's code; the recovery (a new policy name) documented | `agent/haystack-canonical-projection` | on `agent/storage-ports-2` (old `a9d86ea7`), not on `main`: the projection reads the canonical form; Haystack's suites 63 / 907, ClickHouse 20 / 236 |
| S2-H4 | Haystack's start-up on ClickHouse in time proportional to what changed (today the projection at start costs 24 ms an item: 72 s at 3,000 items against 11 s on PostgreSQL) | running since 2026-12-01 20:32 UTC (`agent/haystack-clickhouse-startup`, old history) |
| U0 | Chronicle's credential store on the shared account library, the design (Q273, option 2): the library's extensions, every behaviour difference decided, the PostgreSQL data migration with production queries, a security review, a slice plan; one document | `agent/chronicle-accounts-shared-design` | running since 2026-12-01 18:45 UTC |
| S2-M | Step 4 for Haystack: `haystack-server migrate-store CONFIG.json` (Q269, option 1): offline, PostgreSQL read at one snapshot and not modified; restore operations owned by the storage code (`ClickHouseItemRepository.restore`, `restoreWrites`, a ledger export in the PostgreSQL storage, an account snapshot in the account library, a preference restore); items with every revision, the ledger, fingerprints, sessions, tokens, imperative accounts and preferences carried; links, tags, words and the index rebuilt; a marker that makes servers refuse a half-filled target; counts, digests and an HTTP comparison | running since 2026-12-01 19:40 UTC (`agent/haystack-migrate-store`, old history); items and ledger done, the account part being built on the present port |
| S2-AP2 | The shared account port's change brought onto the integration branch: merge of S2-AP's image, the code added since repaired to the new signatures, and four advisories of its last review (the PostgreSQL trace at the delivered commit, a store case for a password that comes to be refused, two-connection cases on PostgreSQL, the list of edited cases) | `agent/account-derivations-merge` | running since 2026-12-01 21:45 UTC |
| S2-M2 | Step 4 for Haystack under the modules: a oneshot unit an operator starts, ordered after both stores' readiness units and loading both passwords, with the server stopped while it runs; a VM check of the whole cut-over | | not started (after S2-M) |

Integration branch: `agent/storage-ports` (worktree `.worktrees/wt-ponygirls-storage-ports`). Slice branches start
from it and are merged into it; it is merged into `main` after `scripts/verify all` passes on its final tree.

## Verification

- Inner loop per slice: the module's runner inside the pinned shell (`nix develop .#backend` or `.#chronicle`):
  `shared/scripts/test.sh jvm` and `clickhouse`, `haystack/scripts/test-postgres-scala.sh`,
  `manure/scripts/test-backend.sh`, `blabber/scripts/test-postgres.sh` under `with-service-postgres`,
  `chronicle/scripts/test-postgres.sh` and `test-fast.sh`; and `bash scripts/backend-sbt.sh Test/compile` for the
  whole build (Ontology and Rites share the libraries).
- Inner loop on the integration branch: on a detached worktree of the exact commit, never in the worktree that
  receives commits.
- Before `main`: the landing script (see "State and how to resume"). A failed or INVALID check is reported and
  its mechanism found before anything is run again (owner's rulings Q255, Q256).
- On-demand checks by what a tree changes (`AGENTS.md`): `nix build .#onDemand.manure-portable-root` for Manure's
  root binding; `scripts/restart-acceptance.sh POOL` and the native indexing-recovery acceptance for Chronicle's
  worker and claim paths.

## Notes for step 2

- The design: `docs/drafts/20261130-1730-clickhouse-storage-design.md`. Its sections 5 and 11 specify the engine;
  section 6 lists the port sentences the design cannot keep, with what slice S2-P did for each; section 9 has the
  questions for the owner, of which Q261 answered the deployment: one self-hosted node.
- The engine: `shared/clickhouse-runtime`; its README states the guarantees, the settings it relies on and what
  remains. Its tests own their ClickHouse: a nixpkgs process (26.10.4.207) started by
  `nix/tests/with-owned-clickhouse.py`, also inside the Nix build sandbox, or the official Docker image of the
  same version for development (`test-clickhouse.sh --docker`; owner instruction of 2026-11-30).
  `distage-framework-docker` was compared in the design's section 7 and not adopted: the suites are munit and take
  their store from the environment, and PostgreSQL tests do not use it either.
- Accepted with the design (Q261): units that write run one at a time per process, roughly 10 to 25 per second
  per service with `fsync`; a semantic search under a filter is an exact scan of the vectors.
- Not verified: power loss; a replicated cluster; Chronicle-sized data.
- **Survey for S2-H2b and S2-H3** (2026-12-01, read-only; the full report is the result of subagent
  `6abb25de-daf9-443a-a6cd-732dbaa10cac`, readable with `read_agent` in the session that ran it). Read: Haystack's
  `CONFIG.json` is rendered by `nix/nixos/haystack.nix` (`serverConfig`, credentials by `LoadCredential`,
  `haystack-setup` runs `check-config` and `migrate` after the database's readiness unit) and by
  `nix/hm/agentic-services-server.nix` with its `-options` and `-assertions` files; the `database.*` options come
  from `nix/lib/service-database-options.nix` (five call sites: Haystack, Manure and Blabber in both module
  families; Chronicle has its own). PostgreSQL is provisioned by `ponygirls.servicePostgres` (`nix/postgres/`:
  options, policy, `provider.py`; one shared cluster, a database and role per key, a readiness unit per key).
  The native image is built by `nix/pkg/services/native.nix` (the ClickHouse modules are on its class path
  already; no missing flag is known; no image was ever built or run with that path); `haystack-native` runs the
  Node suite `haystack/server/tests-current` (7 files, 42 cases) against the native executable on an owned
  PostgreSQL. Proposed edits: (a) `nix/lib/service-clickhouse-options.nix` and a `storage` enum, used by both
  module families, the PostgreSQL backup units only when PostgreSQL is selected, a check that gives both
  renderings to the native `check-config`; (b) `nix/clickhouse/{options,policy,provider.py,README}` with
  `nix/hm/service-clickhouse.nix` and `nix/nixos/service-clickhouse.nix`, a version assertion, a restricted user
  per key; (c) a check `haystack-clickhouse-native`: the same Node suite with a ClickHouse lane in
  `tests-current/fixture.mjs` on the owned ClickHouse. Unknown until tried: the native HTTP client against
  ClickHouse; HTTPS with the default trust store in a static image; the grants of a restricted user (the suites
  run as `default`); the server under a written configuration; the heap of the native server.
- **Survey for S2-M** (2026-12-01, read-only; subagent `190ff96d-4972-4275-b224-be51e1bd9ee0`). Read: what each
  store holds per table and kind; items, revisions and the ledger are primary, links, words, tags and the whole
  index are derived; sessions and tokens are found by digests and stay valid when their rows are copied; TOTP
  secrets open with the same key file; cursors are stateless and not store-bound; the ports cannot read the
  ledger, identities, account rows or publications, and `commit` cannot restore a refusal or a revision's
  request id. Recommended: an offline copy through restore operations owned by the storage code
  (`ClickHouseItemRepository.restore`, `restoreWrites`; a ledger export in the PostgreSQL storage; an opaque
  account snapshot in the account library; a preference restore), the index rebuilt by `initializeProjection`
  and the worker, a marker that makes servers refuse a half-filled target, verification by counts, digests and
  an HTTP comparison; as a command of the server's one binary. The only size on record (an untracked rehearsal
  of 2026-11-18): 250 items, 359 revisions, 206 recorded writes. Asked of the owner: Q269.

## Log

- 2026-11-30: A, B and C merged into `agent/storage-ports` with `main` (`b46b7d90`); `scripts/verify all` on the
  clean tree `fc3a2073`: exit 0, 54 member checks (19 built in the first run, all 54 reused in the second);
  `main` fast-forwarded to `fc3a2073`.

- 2026-11-30: E landed on `main` at `572ff479` (`scripts/verify all` on that clean tree: exit 0, 13 built, 41 reused).
  E2 landed at `87c74036` (`scripts/verify all`: exit 0, 20 built, 34 reused; `.#onDemand.manure-portable-root`:
  exit 0, reused from the slice author's build of the same tree).
- 2026-11-30 16:01 UTC: `scripts/verify all` on `agent/storage-ports` at `98803263` (D and F0 merged) FAILED: one
  case of `chronicle-backend-full`, `AnnotationContinuationPoolTest` P4 (`:101`, the 10 s wait for four
  continuation transactions). Recorded by earlier sessions as an intermittent of unknown mechanism. Not re-run.
  The five members the failure cancelled were built afterwards and passed. Decision Q255; diagnosis on
  `agent/p4-intermittent`.
- 2026-11-30 17:12 UTC: member checks on `agent/storage-ports` at `a63c10a2` (G1 merged): `haystack-jvm` and
  `manure-backend` passed, `shared-jvm` cancelled, `blabber-jvm` FAILED: `EmberSuite`, "a client that disconnects
  from a long poll leaves no waiter behind" (`:91`, the connection count did not return within 30 s). The same
  Blabber code passed in G1's own build of the check. Not re-run. Decision Q256; diagnosis on
  `agent/ember-intermittent`.
- D, F0 and G1 are not landed: no passing run of `chronicle-backend-full` and `blabber-jvm` exists for a tree that
  holds them. A passing build of either check made alone during a diagnosis must not be used for the landing
  without the owner's word.
- Design of the ClickHouse layer started on `agent/clickhouse-engine-design` (document and experiments only).
- 2026-11-30 17:28 UTC: P4 diagnosed (`docs/drafts/20261130-1630-annotation-pool-p4-intermittent.md`): a claim of
  today's order returns nothing while its owner has a free claimable job; about 2% of runs of the case; a product
  liveness defect that predates this work. Owner: correct the product (Q257, option A) -> slice H1.
- 2026-11-30 17:35 UTC: F3a merged into `agent/storage-ports`. Its author's complete Chronicle runner failed once
  on P4 and passed on the second run; `scripts/restart-acceptance.sh POOL`: 8 of 8 cases passed.
- 2026-11-30 18:34 UTC: the EmberSuite failure diagnosed
  (`docs/drafts/20261130-1745-blabber-ember-connection-intermittent.md`): a defect of the test (the fixture's own
  HTTP client is collected during the last wait); 2 of 880 runs; no product defect found. Options with the owner
  (Q259) -> slice H2.
- 2026-11-30 18:36 UTC: first version of the ClickHouse design reviewed: four blockers (a commit-protocol branch
  that can report a unit absent which then commits; staged vectors of a refused `accept` not fenced; no evidence
  that the vector index is used under the recommended filter strategy; throughput overstated). Repair running.
- 2026-11-30 19:42 UTC: the ClickHouse design passed its second review and is merged:
  `docs/drafts/20261130-1730-clickhouse-storage-design.md` with 18 experiments beside it. Recommendation: one
  `control` table per service as the only commit point; a unit of work is one synchronous single-block `INSERT`
  under a deduplication token that acts as put-if-absent. Two costs it cannot remove (measured on this host):
  roughly 10 to 25 writing units per second per service through one queue, and a semantic search under a scope that
  is an exact scan of the vectors (the vector index is not used with a filter). It lists 21 port sentences the
  design cannot keep as written (its section 6) and 11 questions for the owner (its section 9) -> decision Q261.
  Published for reading as artifact `a31b460bdf4708376d3859ad56dc003f` on the team's artifact host (the link is in
  the session's report, not in this repository).
- 2026-11-30: Q258 answered (any no-row UPDATE goes on to the owner's next candidate, bounded) and Q259 answered
  (O3 with O1) -> slice H2 started on `agent/ember-suite-own-connection`.
- 2026-11-30 19:55 UTC: H1 merged (`claimHead` asks for the owner's next candidate, at most `ClaimOrder.maxProbes`
  sources of an owner per claim). Failing first: 4 of 4 new claim-level cases failed on the unchanged code. After:
  P4 0 failures in 2,000 runs (13 in 1,000 before, same host and period); the author's complete Chronicle runner
  169 suites, 1,532 cases, 0 failed; restart acceptance 8 of 8. The path without contention issues the same
  statements as before (server statement logs compared). The owner's first probe has no savepoint, so the first
  passed source stays locked until the claim's transaction ends, as before; reversing that is a two-line change
  (Q262 asks the owner).
- 2026-11-30 19:55 UTC: F1 merged (the read budget's byte measure is `ReadBudget.bytes`, pinned against PostgreSQL;
  `ReadMaterialization` is the PostgreSQL adapters' helper only). Statement trace identical before and after
  (1,399 statements). Open for F2 and F8: the context read's contract now pins the charges of the PostgreSQL
  adapter's internal rows (locator, size, boundary), and exact search totals depend on backend-defined ranking;
  both need a rule before a second backend implements them.
- 2026-11-30: Q261 answered: go on with the design on one self-hosted node, adopt the port changes, implement
  Haystack first and run its contract suites against ClickHouse. Started: S2-E (the shared engine,
  `agent/clickhouse-runtime`) and S2-P (the port changes for the shared libraries and Haystack,
  `agent/ports-for-second-store`).
- 2026-11-30 20:03 UTC: H2 merged (`EmberSuite`: setup in process, last wait `count == 0`, the fixture owns its
  client; test code only). One-off evidence by its author: with the raw connection's release held, the corrected
  cases fail (before the correction they passed after 29.8 s on the pooled connection's keep-alive); under
  allocation pressure 0 failures in 800 runs of the three cases (22 in 300 before). No longer asserted, as a
  consequence of the chosen option: that the client's pooled connection survives the raw one.
- 2026-11-30 20:05 UTC: `main` had moved to `8319b0a4` (another session: Blabber's JVM suites delete their temp
  files); merged into `agent/storage-ports` at `ff5e5fac`, no conflict; inner loop on that tree: `Test/compile`
  exit 0, Blabber runner 20 suites, 670 cases, 0 failures.
- 2026-11-30 20:12 UTC: landing run started on a detached worktree at `ff5e5fac` under the host's shared landing
  and verification locks with a load gate (`.local/storage-ports/land-storage-ports.sh`, following the other
  session's convention): `scripts/verify all`, then the two on-demand checks that guard what this tree changes
  (`scripts/restart-acceptance.sh POOL`; the native indexing-recovery acceptance of `chronicle/tests`), then a
  fast-forward of `main` only if every check exited 0 and `main` did not move. It carries D, F0, G1, F3a, F1, H1,
  H2 and the documents.
- Evidence that lived in ignored directories of slice worktrees is kept, untracked, under
  `.local/storage-ports/evidence/` (H1, F1, H2). The traces of E2 were lost with its worktree.
- 2026-11-30 20:38 UTC: **landed**: `main` `8319b0a4` -> `ff5e5fac` (D, F0, G1, F3a, F1, H1, H2, the two
  diagnoses, the ClickHouse design). Evidence, all on the clean detached tree `ff5e5fac` under the shared locks
  (logs under `.local/storage-ports/landing-ff5e5fac-1` and `-2`, untracked):
  - `scripts/verify all`: exit 0, 18 member checks built, 36 reused. Built fresh, because the corrections changed
    their inputs, and passed: `chronicle-backend-full` (171 suites, 1,547 cases) and `blabber-jvm` (20 suites, 670
    cases), the two checks that had failed on earlier trees.
  - `scripts/restart-acceptance.sh POOL` (rule set r7 rev 5.1, the registered calibration): 8 of 8 cases PASS.
  - the native indexing-recovery acceptance of `chronicle/tests`: 1 of 1 passed.
  The first landing run stopped before the restart acceptance ran: the integrator's script did not pass
  `RESTART_ACC_CALIBRATION` and the acceptance script ended as a usage error (exit 2); nothing was landed. The
  second run reused all 54 members of the verification (same tree) and ran the two on-demand checks.
- 2026-11-30 21:35 UTC: F3b merged at `8c4b711b` (after its review: the trait-level sentences about records and
  charges made no stronger than PostgreSQL; four rows added to the dual contract for a last attempt under a newer
  head; the integration branch merged into it by its author, no change needed). Its author's runs on the merged
  tree: complete Chronicle runner 181 suites, 1,741 cases, 0 failed; fast 51 suites, 548 cases. The in-memory legs
  now run 256 cases against 142 before the slice. Landing run started on a detached worktree at `8c4b711b`.
- 2026-11-30 21:40 UTC: started F2, F7, F9 and F11 in parallel from `8c4b711b`. All four extend the in-memory
  archive; each was told to put its code in new files and that the last branch to be merged merges the others in.
- 2026-11-30 21:45 UTC: **landed**: `main` `ff5e5fac` -> `8c4b711b` (F3b). On the clean detached tree `8c4b711b`
  under the shared locks (logs under `.local/storage-ports/landing-8c4b711b-1`, untracked): `scripts/verify all`
  exit 0 with `chronicle-backend-full` built fresh; `scripts/restart-acceptance.sh POOL` 8 of 8 PASS; the native
  indexing-recovery acceptance 1 of 1.
- 2026-11-30 22:55 UTC: S2-P merged at `42a2c78b` after two review rounds (the first found that a
  `conflict-with-writer` on a step of a claimed job charged the job's attempt; corrected: the unit is made again
  within the attempt, bounded by the claim staying current). Record: `docs/drafts/20261130-2100-ports-for-second-store.md`.
  Its author's runs: shared 67 suites, 656 cases; Haystack 60 suites, 851 cases; Manure and Blabber runners passed;
  Haystack's statement trace on PostgreSQL identical before and after (778 lines).
  Carried to the adapter slices, from the review: pace the worker's repeats of a refused unit and bound the
  repeats of `fail` in its finalizer before a store that raises the class is wired in; decide a non-retryable HTTP
  answer for `unit-too-long` and `unit-too-large`; the engine raises `ponygirls.storage.StorageFailure` for the
  four shared classes (its module already depends on `service-runtime`) and implements both `read` entry points.
- 2026-11-30 22:17 UTC: S2-E passed its first review (module `shared/clickhouse-runtime`, check
  `clickhouse-runtime-jvm` built in the sandbox: 10 suites, 98 cases). A follow-up runs before the merge: the
  review's five advisories, durable staged tables, an entry point for an adapter's own `SELECT` at the snapshot.
- 2026-11-30 23:10 UTC: F11 merged (reviewed, approved): `TextFold.fold`, `TextFold.position` and
  `SessionMessageSearchPolicy.matches` define the fold and Find's rule. Measured against PostgreSQL 18.7 (Unicode
  16.0) over every scalar value: the JVM's `toLowerCase(Locale.ROOT)` differs from PostgreSQL only at a capital
  sigma in context (75,138 of 926,929 texts), so no table was needed; the sigma rule is written out. Its author's
  runs: complete Chronicle runner 183 suites, 1,760 cases; fast 52 suites, 558 cases. Carried forward: the fold
  follows the JDK's Unicode data (a JDK or PostgreSQL on another Unicode version fails the pinning tests, and then
  the owner decides between a committed table and upgrading both together); a ClickHouse adapter must fold in the
  adapter with `TextFold`; `chronicle/CONTRACT.md` still words both rules as PostgreSQL's functions.
- 2026-11-30 22:57 UTC: landing run for S2-P started on a detached worktree at `5e90aa4d`.
- 2026-11-30 23:20 UTC: landing run of S2-P on the clean detached tree `5e90aa4d`: **not landed**. `scripts/verify
  all` exit 0 (19 built, 35 reused). `scripts/restart-acceptance.sh POOL` exit 3: seven cases PASS, case 6 INVALID
  (`refused: port 45721 is not held by process ... alone`, for all 2,000 Manure requests). Mechanism, observed at
  23:24 UTC: a Bazel server of another project (pid 597581, started 22:11:33 UTC) listens on `[::1]:45721`; the
  harness chooses ports with `bind(('127.0.0.1', 0))` (`scripts/restart-acceptance.py:198`, `:1241`) while its
  interlock `holds_listener` (`:237`) counts listeners on any address. The verdict says nothing about the tree.
  The indexing-recovery acceptance did not run. Not re-run; decision Q264. Logs:
  `.local/storage-ports/landing-5e90aa4d-1/` (untracked).
- 2026-11-30 23:16 UTC: slice F7 found that `AnnotationContinuationContract` "SWITCH S7" compares a log token
  derived from two clocks (`waitingSeconds=N`) under the waiting claim order. Reproduced on PostgreSQL with a
  throwaway pause of 1.1 s between ingest and claim in one of the two runs: the case fails in all 11 failure
  classes, differing in `waitingSeconds=1` against `0` only; under today's order it does not (no such line).
  Not observed failing without the pause. Decision Q263; F7 delivers without changing the comparison.
- 2026-11-30 23:40 UTC: F2 merged at `4966fb71` after two review rounds (the first corrected one sentence of
  `statuses` that was stronger than PostgreSQL). Two textual conflicts, both resolved by keeping every side's
  lines (`fast-suites.txt`, this table). `SessionReads` gathers the session reads; `Application` takes it; 34
  cases run on both stores. Its author's runs on its own tree: complete Chronicle runner 185 suites, 1,796 cases;
  fast 53 suites, 582 cases; a trace of 8,427 statements identical before and after. `Application` still takes
  `PostgresArchive` for `GetRaw` alone (F6), `Database` (F4, F5) and `Auth` (F5). The in-memory archive has no
  indexing choice yet (F4). Inner loop on the merged tree (S2-P + F11 + F2) started.
- 2026-11-30: S2-E, the shared ClickHouse engine, built on `agent/clickhouse-runtime` and corrected after its review
  (an unreadable 200 answer, the chain scan outside the first unit, the writers' queue, close, the native fixture's
  kill, durable staged tables, an entry point for an adapter's own `SELECT`). Its suites run against a ClickHouse
  server the runner owns, also inside the Nix build sandbox (the design's "not verified" item). The design has five
  corrections from the implementation (its section 11), among them: a token used up by a real kill is an ordinary
  outcome (twice in about 450 kills), and staged tables are as durable as `control`. Not run for it: `scripts/verify`
  and every check but its own; `build.sbt` and the shared source list changed, so every JVM check is to be rebuilt.
- 2026-11-30 23:50 UTC: S2-E merged after three reviews, each approved (the second and third each found a
  further hole that was then closed: an unreadable 200 during a commit; a 200 without a row on a slot read, which
  could send a committed unit again for the next slot). Check `clickhouse-runtime-jvm` in the sandbox: 11 suites,
  124 cases. Open from the third review, to be closed before any adapter is built on the engine (slice S2-E2):
  (1) an intermediary that answers a commit `INSERT` with 200 without passing it on can, with a second writer at
  the same head, lead to two units committed from one head: treat a 200 without ClickHouse's own headers as
  unreadable, and bound the "next slot" loop; (2) send `empty_result_for_aggregation_by_empty_set = 0` and
  `aggregate_functions_null_for_empty = 0` with the framed reads; (3) the engine raises
  `ponygirls.storage.StorageFailure` for the four classes of S2-P's vocabulary.
- 2026-11-30 23:42 UTC: inner loop on the merged tree `4966fb71` (S2-P + F11 + F2): `Test/compile` exit 0; fast
  54 suites, 592 cases; complete Chronicle runner 187 suites, 1,815 cases, 0 failed. Not evidence of record: the
  integrator committed a change of this document in the same worktree while the run was going (start `4966fb71`,
  end `329f67dc`; the two differ in this document only). Inner loops run on a detached worktree from now on.
- 2026-12-01 00:05 UTC: F9 merged at `eaabe5d2` (reviewed, approved; its four advisories applied: a part is
  *begun* only under a current claim and may complete in flight; the start and the switch need a claim the
  owner's indexing admits; dual cases for the reuse order and for a resumption after discarded embeddings; the
  in-memory archive records a content hash only for a first checkpoint). Its author merged the integration branch
  (`329f67dc`) into its own and ran on that result: complete Chronicle runner 190 suites, 1,864 cases, 0 failed;
  fast 56 suites, 616 cases. For F7's merge, from its author: `MemoryAttempt` takes the job's hint, so claims must
  pass `j.range`; `StoreOperation` has parameterised cases, so matches on it need the three new ones.
- 2026-12-01 00:07 UTC: inner loop on a detached worktree at `25b1471e` (S2-P + F11 + F2 + S2-E + F9), clean at
  start and end: `Test/compile` exit 0; shared `jvm` and `clickhouse` suites pass; Chronicle fast 56 suites, 616
  cases, 0 failed. Not a verification of record: the landing run waits for Q264.
- 2026-12-01 01:20 UTC: F7 merged at `6a18f576`. Its first review ended "blocked" by the integrator's error:
  a gate check compared the head with the slice's first base although the slice had been asked to merge the
  integration branch in; repeated against the merged base `8a3175c4` with F7's own diff as a patch, the review
  approved. `JobClaims` holds the claim in both orders; `ClaimRule` (pure) is rendered into the waiting order's SQL
  and applied by the in-memory archive (`MemoryClaims`); `claimHead` and every statement are untouched (4,516
  log lines of 16 scenarios identical before and after). Its author's runs on `8179ce1c`: complete Chronicle runner
  203 suites, 1,989 cases, 0 failed; fast 67 suites, 717 cases; restart acceptance POOL 8 of 8. Not converted:
  the continuation contract under the waiting order in memory (Q263; option 1 is ready as
  `agent/chronicle-claim-order-memory-q263`, one commit, unmerged). For later slices: a rebuild's new-job branch
  has no in-memory case until a fixture with two executable profiles exists (F4, F5); owner order is the JVM's
  string order in memory and the database's collation on PostgreSQL; an in-memory operation judges lease and hold
  ends 1 ns after its clock's reading.
- 2026-12-01 01:34 UTC: `scripts/verify all` on a clean detached worktree at `83282f25` (the integration branch
  with S2-P, F11, F2, S2-E, F9 and F7), under the shared verify lock, **without landing**: exit 0, 20 member
  checks built, 35 reused; `chronicle-backend-full` 203 suites, 1,989 cases; `haystack-jvm` 60 / 851;
  `shared-jvm` 67 / 656; `clickhouse-runtime-jvm` 11 / 124 (a member of the aggregate); `manure-backend` 34 / 505;
  `blabber-jvm` 20 / 670; no failure. Log: `.local/storage-ports/verify-83282f25-1/` (untracked). Still missing
  for a landing of this tree: the restart acceptance (Q264) and the native indexing-recovery acceptance.
- 2026-12-01 01:45 UTC: started the two shared ClickHouse adapters in parallel from `0800bd0e`: S2-R
  (`agent/retrieval-clickhouse`, new module `shared/retrieval-clickhouse`) and S2-A
  (`agent/accounts-clickhouse`, new module `shared/service-auth-clickhouse`). Each runs the port's contract suites
  on three stores, gives its views over a caller-supplied engine view (so that Haystack can put its item commit,
  the index projection and the account reads into one unit), and writes its failure mapping against the shared
  vocabulary; both merge `agent/storage-ports` in once S2-E2 has landed there. Both edit `build.sbt`, `flake.nix`,
  the Nix source lists and `shared/scripts/test.sh`: the second to be merged merges the integration branch first.
- 2026-12-01: S2-E2 done on `agent/clickhouse-runtime-answers` (from `9829b1f7`): the two findings of the engine's
  third review closed, each from a failing case (a proxy's own 200 to a commit: two headers with one `prev`; a store
  that shows every slot empty: 194 354 blocks in 2 s and an engine that did not close; an empty slot under
  `empty_result_for_aggregation_by_empty_set`: the read asked 85 times in 2 s). A scan of every server setting found
  more of the second finding's kind, among them three that broke the commit itself on 26.10.4.207 (the query cache,
  `deduplicate_insert`, block formation): the engine sends them. `filter` in a profile cannot be replaced by a request
  and remains. Runner: 12 suites, 158 cases. Not run: `scripts/verify`, any check but the module's own.
- 2026-12-01 02:25 UTC: S2-E2 merged (reviewed, approved). The engine now sends each statement under a fresh
  query id and counts an answer as the server's only if `X-ClickHouse-Query-Id` names it; the next-slot loop is
  paced and bounded; 20 settings travel with every statement so that no server profile decides an answer's shape
  (a scan of 1,712 settings found four that broke the commit itself, among them `deduplicate_insert = 'disable'`,
  which supersedes `insert_deduplicate` on 26.10); the four shared failure classes are `StorageFailure`. Check in
  the sandbox: 12 suites, 158 cases. Two advisories are being applied on the same branch before the next
  verification: the id's echo under `send_progress_in_http_headers = 1` shown by a case, and one case's
  wall-clock comparison made exact. Still believed: an intermediary that copies the request's query id; a
  profile's `filter`, which a request cannot replace.
- 2026-12-01 02:50 UTC: S2-E2's follow-up merged at `66104c76` (tests and documents only): the query id is
  echoed under `send_progress_in_http_headers = 1` and `http_wait_end_of_query = 1` (two `ProfileSuite` cases;
  experiment 20 compares the id in every framing: 106 of 106 acknowledged answers, 12 of 12 refusals); three
  real-time upper bounds removed from the engine's suites. Check in the sandbox: 12 suites, 160 cases.
- 2026-12-01 02:45 UTC: S2-R reports its first run of the seven retrieval contract suites on ClickHouse: 65 of 67
  cases pass, no assertion fails; two cases exceed munit's default 30 s per test (805 engine units in one; 475
  fsynced inserts in the other). Decision Q265; the slice goes on with a declared bound for the ClickHouse legs
  as a deviation that the owner decides. A seam between the two adapters is fixed: the retrieval adapter takes
  `PreferenceRows` (where the account adapter's preference rows are in `control` and two ClickHouse expressions
  for choice and epoch); the account adapter keeps those in typed columns and publishes them; S2-H wires the two.
- 2026-12-01 03:30 UTC: S2-A delivered on `agent/accounts-clickhouse` (from `0800bd0e`, with `b0099570` merged in):
  `shared/service-auth-clickhouse`. The adapter plugs in beneath the module's logic (the three row-level ports over
  an engine unit), not beside it. Its author's runs on `e18517f6`, one after another: shared `jvm` 67 suites, 656
  cases; `clickhouse` 12, 160; the new part `accounts-clickhouse` 10 suites, 154 cases (the six account contracts,
  114 cases as on the other two stores, and 40 of its own); `Test/compile` of the whole build; Haystack 60, 851;
  Manure 34, 505 (one group); Blabber 20, 670; no failure. The same module suites passed against the Docker server,
  and the check `service-auth-clickhouse-jvm` was built in the sandbox on the clean commit `bfadd0f4` (10 suites, 154
  cases; a member of `verify-all` and of no service's aggregate). Not run: `scripts/verify`, any other check.
  Mutations on the ClickHouse leg: the uniqueness read of a token's digest removed, 3 cases fail; the standing
  check of a sign-in removed (`Accounts.establish`), 4 cases fail, all in the new race suite: no case of the dual
  contracts holds that check, on any store, and on PostgreSQL `AccountRaceSuite` alone does; a session written
  without its owner's entry, 13 cases fail. Measured on the owned server (the module's README): a token or session
  check, a unit that only reads, 24 to 25 ms (PostgreSQL 1 ms); a declared sign-in 190 ms, of which one PBKDF2 is
  135 to 145 ms; a token issue 85 ms. Carried to S2-H and the owner: (1) a sign-in verifies its password inside its
  unit, on every store, so on ClickHouse each attempt, right or wrong, holds the queue of the process's writing
  units for one derivation, and about five attempts a second take the whole queue (verifying before the unit needs
  a change of `AccountStore.loginReplacing`); (2) after a restart of the server the first unit of each process that
  writes fails `store-unavailable` (the engine's step 5): one `503` for each process; (3) S2-H passes the retrieval
  adapter `IndexingPreferenceLayout`'s kind, prefix, key and two expressions; (4) an account boundary with its own
  owner keys (Manure, Chronicle) has no facade on this store yet.
- 2026-12-01 03:55 UTC: S2-A merged at `cd287695` (reviewed, approved). `shared/service-auth-clickhouse`: the
  row-level repositories of the account library implemented over one engine unit, so the library's rules exist
  once for three stores; 114 contract cases on ClickHouse with none split or weakened, 40 ClickHouse-only cases
  (two engines racing, sign-in against lost standing, unknown outcome, server kills); check
  `service-auth-clickhouse-jvm` in the sandbox: 10 suites, 154 cases. It changed `shared/service-auth` main by
  extraction (`RowChecks`, `RepositoryAccountStore`; the in-memory classes delegate): PostgreSQL's statement
  trace of the account contracts is identical before and after (13,364 statements). Measured: token check 24 ms
  (PostgreSQL 1.1 ms), declared sign-in 190 ms (139 ms), token issue 85 ms (2.3 ms).
  Findings: a password is verified inside its unit, so a sign-in attempt holds the writer queue for one
  derivation (decision Q266); a failed imperative sign-in writes a row version that nothing collects yet; with
  the standing check of `Accounts.establish` removed, no contract case failed on memory or ClickHouse.
  Follow-up started: `agent/accounts-standing-case` (a contract case on three stores for that check; one
  scheduling-dependent assertion of the race suite).
- 2026-12-01 04:20 UTC: S2-R delivered on `agent/retrieval-clickhouse` (with `agent/storage-ports` `321140af`
  merged in: S2-E2 and S2-A). Every case of the seven contract suites passes on the in-memory index, on PostgreSQL and on ClickHouse;
  two of the ClickHouse legs run under a declared bound of 5 minutes for a case (Q265, open): two cases cannot fit munit's
  30 s by the engine's accepted throughput (805 units that write in one, 46.8 s on a quiet host and 31.5 s with the
  server's data on a tmpfs; 480 synced staged `INSERT`s in the other, 29.8 s and 22.3 s). About a third of a unit that
  writes is `fsync`. Measured on the owned server at 1 050 sources of 3 chunks and 768 dimensions: one small source's
  way into the index (put, claim, accept, publish) 220 ms at the median; a lexical query 70 ms, a semantic one 102 ms,
  a hybrid one 208 ms; the statements read every version of the namespace's rows of the kinds they use, so the cost
  grows with the namespace and, until the engine collects (5.8), with its history. Three mutations of the adapter
  (a stale claim's `accept` made to write; the stage filter removed from the semantic query; the fence left out of
  `publish`) each fail cases. The worker's statement trace of one cycle on PostgreSQL is identical before and after
  its pacing (186 lines). Evidence: `.local/storage-ports/evidence/retrieval-clickhouse/` (untracked). For S2-H: the
  adapter opens no unit of its own (`on`, `reads`); `PreferenceRows` is its only knowledge of the account adapter,
  and `IndexingPreferenceLayout`'s values fit it as they are (one case runs the index over rows the account adapter
  wrote); the engine's `lease-ended` is the port's `stale-claim`; `index.tables` go to the engine's `createTables`.
- 2026-12-01 05:00 UTC: S2-R after its first review (one required change, four advisories). Required: a text of
  more than 64 words. ClickHouse documents `hasAllTokens` as taking at most 64 words; the pinned server 26.10.4.207
  took 400 in one call (observed), so no query failed, but a server that enforces the bound would refuse a text the
  port takes. The statements now give one call at most 64 words and join the calls by AND; a case reads the
  statements' text, and texts of 63 to 409 words (2044 characters) are held against the in-memory index by words and
  in a hybrid query. Advisories: the 5-minute bound is now declared by the two suites that hold a heavy case, the
  other legs keep munit's 30 s; the README names `purge` among the sentences kept differently (live rows are deleted,
  bytes stay until the engine collects), the head-of-line effect of a claim whose chunk page exceeds the answer
  bound, and that a worker's poll is a unit that writes; an account's key is cut out of a preference row's key in
  bytes (a prefix that is not ASCII).
- 2026-12-01 05:10 UTC: S2-R merged at `2f1e86d0` after two review rounds (the first asked that a lexical
  statement never hand one `hasAllTokens` call more than its documented 64 words; the pinned server showed no such
  bound, the statement now groups words anyway and a statement-text test pins it). `shared/retrieval-clickhouse`:
  `RetrievalUnit` / `RetrievalReads` over a caller's engine view, `RetrievalStore` over an engine; the seven
  retrieval contracts moved (not copied) to a shared `contract` test package and run on memory, PostgreSQL and
  ClickHouse: 69 cases on ClickHouse plus 14 of its own; check `retrieval-clickhouse-jvm` in the sandbox: 11
  suites, 83 cases; `shared-jvm` 68 suites, 662 cases. `IndexingWorker` paces and bounds its repeats of a refused
  unit. Measured on the owned server: `put` + `claim` + `accept` + `publish` of one small source 220 ms (median);
  a lexical query 70 ms and a semantic one 102 ms over 3,150 chunks at 768 dimensions. Kept differently on this
  store (module README): `purge` removes every live row but not the bytes until collection exists; `accepted` of
  another profile's job is `unavailable`; a worker's poll is a writing unit; a claim reads chunks in pages of 500
  rows whatever their size. The 5-minute per-test bound is declared by two ClickHouse legs only (Q265 decides).
- 2026-12-01 05:15 UTC: started S2-H1 (`agent/haystack-clickhouse`, from `f1ff5424`): `HaystackStorage` on
  ClickHouse composed from the engine and both adapters (an item commit, its ledger, its projection and the
  account reads in one unit), and Haystack's contract suites on three stores. Not in it, for S2-H2: the
  configuration that selects the store, `Main`, the native image, the Nix module options.
- 2026-12-01 06:15 UTC: the accounts follow-up merged at `2fd33e74` (tests only, two review rounds). Five cases
  in `AccountPlaneContract`, on memory, PostgreSQL and ClickHouse, hold the standing checks made inside a unit
  (declared sign-in, imperative sign-in, a token of a declared and of an imperative user); each fails on all
  three stores with its check removed. The race case no longer requires that both commit orders occur. Suites:
  shared `jvm` 67 suites, 666 cases; `accounts-clickhouse` 10 suites, 159 cases.
  **Finding in main code, not changed and not reproduced on PostgreSQL** (an in-memory probe by the follow-up's
  author): `DeclarativeAccountService.issue` reads the configuration before its unit; when the master switch is
  published off as the issuing unit begins, the reply is 401 and yet a token row of the suspended account is
  committed. The secret is not returned, so this is a stray row, not a bypass as far as read; to be reproduced
  on PostgreSQL and brought to the owner before any correction.
- 2026-12-01 06:25 UTC: `scripts/verify all` on a clean detached worktree at `ae3734a3` (the integration branch
  with S2-P, F11, F2, S2-E, S2-E2, F9, F7, S2-A, S2-R and the accounts follow-up), under the shared verify lock,
  **without landing**: exit 0, 57 member checks (22 built, 35 reused), no failure. `chronicle-backend-full` 203
  suites, 1,989 cases; `haystack-jvm` 60 / 851; `shared-jvm` 68 / 672; `manure-backend` 34 / 505; `blabber-jvm`
  20 / 670; `clickhouse-runtime-jvm` 12 / 160; `service-auth-clickhouse-jvm` 10 / 159; `retrieval-clickhouse-jvm`
  11 / 83 (reused: built on the same inputs by its slice's author). Log:
  `.local/storage-ports/verify-ae3734a3-1/` (untracked). Still missing for a landing of this tree: the restart
  acceptance (Q264) and the native indexing-recovery acceptance.

- 2026-12-01 06:40 UTC: S2-H1 delivered on `agent/haystack-clickhouse` (from `f1ff5424`): Haystack's storage on
  ClickHouse, `haystack.storage.clickhouse`, and Haystack's contract suites on three stores. Every case of the sixteen
  suites over `StorageAdapter` and `RepositoryAdapter` passes on ClickHouse as it stands (211 cases; none split: no
  case asserts a lexical score), in about 100 s; 10 more cases are ClickHouse's own. The in-memory and PostgreSQL legs
  are as they were (60 suites, 851 cases), in a configuration of the build that needs no ClickHouse server. Measured
  on the owned server through the routes, beside PostgreSQL in the same run at 1 000 items: an item commit with its
  projection 88 ms (6.6), a read of an item 14 ms (1.5), an exact search 60 ms (2.3), a lexical query of the index
  with 10 hits 336 ms (11), start-up 24 ms for each unchanged item (3.5). Three findings for the owner: the exact
  search reads the corpus for every query (0.56 to 0.88 s at 20 000 items; the query language's exact numbers have no
  counterpart in ClickHouse's SQL, and a statement for the queries without them took 66 ms); a query of the index
  pays about 27 ms for each hit it delivers (the port's delivery check, hit by hit); start-up reads the index three
  times for each item (at the measured rate, 8 minutes for 20 000 items). No port sentence had to be weakened. One addition outside
  Haystack: `Engines.over(db, units, wire)` in the engine's test support. Record: `haystack/server/README.md`,
  "Storage on ClickHouse"; the design's 6.4. Evidence: `.local/storage-ports/evidence/haystack-clickhouse/`.
  Its author's runs on the clean tree `6cb3d3ac`, one after another: `haystack/scripts/test.sh jvm clickhouse` 60
  suites and 851 cases, then 18 suites and 221 cases; `shared/scripts/test.sh jvm clickhouse accounts-clickhouse
  retrieval-clickhouse` 68 and 662, 12 and 160, 10 and 154, 11 and 83; `Test/compile` of the whole build and
  `haystackServer/assembly`; the checks `haystack-clickhouse-jvm` (18 suites, 221 cases) and `haystack-jvm` (60, 851)
  built in the sandbox; no failure. The statement trace of a start, two item commits, the reads, a query and a
  sign-in on PostgreSQL is identical before and after (318 statements). Three mutations of the item repository
  (the decision without the revision's comparison, the recorded write not read, the projection in a unit after the
  commit's) fail 8, 29 and 4 cases. Not run: `scripts/verify`, any other check.
- 2026-12-01 07:35 UTC: S2-H1 merged at `254c7752` (review: approved, one round). `HaystackStorage` exists on
  ClickHouse and Haystack's sixteen contract suites run on three stores (211 cases each, none changed), with 10
  ClickHouse-only cases; three mutations (the revision compare-and-set, the ledger read, the projection in its
  own unit) each fail cases. Measured through the routes at 1,000 items, PostgreSQL against ClickHouse, median
  ms: put with projection 6.6 / 88; get 1.5 / 13.7; exact search 2.3 / 60; lexical retrieve of 10 hits 11.3 /
  336 (a preference statement per hit: to be asked once per unit); start-up 3.5 / 23.7 per unchanged item.
  The review's advisories, **scheduled as a follow-up of the same slice** (`agent/haystack-clickhouse`): A1 the
  start-up page statement carries the remaining corpus through a window, so start-up is quadratic in the number
  of items and can fail on a large store; A3 `observedValues` reads all items before it refuses an unknown
  field; A2 state the heap that `search`, `complete` and `observedValues` need (every current item decoded, up
  to eight reading units at once); A4 the outcome-unknown case runs its whole start-up under a 2 s unit bound.
  New observable behaviour on this store, for S2-H2: the first writing unit of a process after a ClickHouse
  server restart fails `store-unavailable` (one 503); `unit-too-long` and `unit-too-large` are still answered
  with a retryable 503.
- 2026-12-01 07:42 UTC: `scripts/verify all` on a clean detached worktree at `f4208ae8` (the integration branch
  with S2-H1), **without landing**: exit 0, 58 member checks (22 built, 36 reused), no failure. New member:
  `haystack-clickhouse-jvm`, 18 suites, 221 cases (reused: built on the same inputs by the slice's author, as
  was `haystack-jvm`, 60 / 851). `chronicle-backend-full` 203 / 1,989; `shared-jvm` 68 / 672;
  `clickhouse-runtime-jvm` 12 / 160; `service-auth-clickhouse-jvm` 10 / 159; `retrieval-clickhouse-jvm` 11 / 83.
  Log: `.local/storage-ports/verify-f4208ae8-1/` (untracked). For a landing, the restart acceptance (Q264) and
  the native indexing-recovery acceptance are still missing.
- 2026-12-01 09:35 UTC: the follow-up of S2-H1 merged at `b1a649bc` (review: approved, one round). A1: a commit
  writes a small `haystack.weight` row beside the item's, and a page of items is two bounded ranges of keys
  (weights, then exactly the items that fit) instead of a statement over every remaining item; search paging,
  which was quadratic too, uses the same page. One batch of 32 at the start of the store, the server's numbers,
  before and after: 400,000 items 775 ms and 1,053 MB of server memory, now 32 ms and 72 MB; 2,000 items 19 ms,
  now 31 ms. A3: an unknown value set is refused before a unit opens (13 statements before, none now). A2: the
  README states the heap (about three times the bytes of the items' rows per call: 59 MB live at 20,000 items;
  eight readers at once about 0.6 GB there). A4: the outcome-unknown case starts its storage under production's
  bounds. Suites: `haystack-clickhouse-jvm` 18 suites, 224 cases; `haystack-jvm` 60 / 851; the PostgreSQL
  statement trace is byte-identical.
  **First items of S2-H2, from this review:** (1) the layout number is still 1 although every read of many items
  now needs the weight rows: raise it to 2, or state that layout 1 includes them, before anything selects this
  storage (a store written by `f4208ae8` would pass `migrate` and then fail its reads with `unavailable`);
  (2) the helper `reading` of the case "start-up and a read of all items ask the server for bounded ranges of
  keys only" (`ClickHouseItemsTest`) drops the item read of `allCurrent()` and `search`, so that half of the
  case cannot fail for the item statement: take the reads of both kinds in the order sent and assert the exact
  shapes. **Found, not changed:** below about 100,000 items a page reads no fewer bytes than before, because
  the engine's tables use 8,192-row granules (a probe table with `index_granularity = 256` read 13 MB per batch
  instead of 53): an engine setting to decide with the other costs; lexical retrieve asks a preference statement
  per hit (336 ms for 10 hits).
- 2026-12-01 09:38 UTC: `scripts/verify all` on a clean detached worktree at `800f1b29` (the integration branch
  with S2-H1 and its follow-up), **without landing**: exit 0, 58 member checks (5 built, 53 reused), no failure.
  `haystack-jvm` 60 suites, 851 cases (built); `haystack-clickhouse-jvm` 18 suites, 224 cases (reused: built on
  the same inputs by the follow-up's author); `haystack-native` 4 / 42. Log:
  `.local/storage-ports/verify-800f1b29-1/` (untracked). For a landing, the restart acceptance (Q264) and the
  native indexing-recovery acceptance are still missing.
- 2026-12-01 10:30 UTC: owner decisions Q263 to Q266 answered (see the update at the top of "State and how to
  resume"). Q263: merged at `ce9325ec`. Q264: the harness correction merged (`4164eec1`, review: approved, one
  round): `free_port` asks the kernel for at most 16 numbers and hands one out only if the interlock's own scan
  (`listeners`) finds no listener on it on any address, else it ends the run with `NoFreePort` (never INVALID of
  a case, never a pass); three self-check rows for a foreign `[::1]` listener failed first; self-check 81 ok.
  **Left by its review, not done:** the stub model server still binds its own port 0 (`STUB` in
  `chronicle/scripts/upload-bounds.py`): a foreign listener on that number ends the run in setup with `Refused`
  (estimated 0.3 % of runs on this host, not verified); numbers are not reserved between choices (two services
  of a trio can get the same one, about 3 in 14,116); the header of `scripts/restart-acceptance.sh` still calls
  exit 1 "a case FAILed" and does not name the new self-check rows. Each of these ends a run loudly; if a
  landing run meets one, it is diagnosed, not repeated blindly.
- 2026-12-01 10:50 UTC: **landed**: `main` `8c4b711b` -> `e144f15e`. Verify all exit 0 (58 checks, 2 built, 56
  reused); restart acceptance POOL: cases 1, 2, 2b, 3a, 3b, 4, 5 and 6 PASS; indexing recovery exit 0. Logs:
  `.local/storage-ports/landing-e144f15e-1/` (untracked).
- 2026-12-01 12:30 UTC: the session went on after the owner's "continue" (it had stopped starting work on a
  stale reading of its context window). Q265 closed by the measurement that already existed (see "Owner
  decisions"). Started in parallel: S2-AP (Q266), F4 and S2-H2a.
- 2026-12-01 12:40 and 12:47 UTC: the two read-only surveys ended (findings in "Notes for step 2"). Q269 and
  Q270 asked and answered the same hour.
- 2026-12-01 15:25 UTC: S2-PB merged at `223e49f3` (review: approved; a follow-up for four advisories, approved;
  two comment-only advisories of that review applied by the integrator in `ab8af8ca`). Its verification on its
  own head: Blabber's runner 26 suites, 718 cases; `blabber-jvm` built. P11 came back as a decision: Q271,
  answered with option 5. Not yet verified on the merged tree.
- 2026-12-01 14:14 UTC: S2-H2a approved at `1e2d7290`; its follow-up runs. What it built: the layout raised to 2;
  the configuration as specified with 39 configuration cases; `ClickHouseWait` and `ClickHouseStart.known` in
  `shared/clickhouse-runtime`; `ClickHouseMainTest`; the PostgreSQL trace byte-identical; the native executable
  builds with this path (a probe ran its `check-config` and `migrate` on an owned ClickHouse).
- 2026-12-01 15:45 UTC: H3 (harness residuals) merged at `05dbf8c6` (tip `ad6601f8`, approved, one round).
- 2026-12-01 15:50 UTC: F4 merged at `2854ade6` (tip `56ed1931`; round 1 blocked on a guarantee stronger than
  both stores keep, round 2 approved); its follow-up at `750d4e8b` (tip `eb619cb1`) and the comment-only
  advisories of that review at `2f088dcb`. Contracts of 8, 9 and 9 cases a store; fast suites 71 suites, 760
  cases; the complete PostgreSQL runner 210 suites, 2,061 cases; the statement trace identical (2,826 lines).
  Corrected sentences worth knowing: a pass is invisible to the readers of the archive's content, but removing a
  staged generation advances the security epoch, and on PostgreSQL a semantic search can be refused until a
  pass has removed what earlier publications left; of a start only the first and last phases are one unit under
  the start lock; a reading of the epochs may wait behind another process's start. After F4: `Main` runs
  nothing on `Database`; `EpochMaintenance` takes nothing of it; `Application` keeps `db` for its two credential
  transactions (F5). Waiting for F5: the session cases of `AccessEpochsContract`; session, token and
  imperative-account cases and both diagnostics of `ArchiveLifecycleContract`. For F6: the upload cases of
  `StorageMaintenanceContract`.
- 2026-12-01 16:00 UTC: `scripts/verify all` on `2854ade6`, without landing: exit 0, 58 checks (9 built).
- 2026-12-01 16:03 UTC: S2-H3 merged at `ab9c94ea` (tip `6381d1c6`, approved, one round). The options, the
  server's configuration and the grants as found are in `nix/clickhouse/README.md`; grants: `SELECT, INSERT,
  CREATE TABLE ON <db>.*`, `TABLE ENGINE ON Join`, `TABLE ENGINE ON MergeTree`. Checks, all in `verify-all`:
  `shared-clickhouse` (231 cases), `haystack-clickhouse-provisioned-jvm` (5: the engine and Haystack's storage as
  the restricted user on a server from the written configuration), `shared-clickhouse-modules`,
  `clickhouse-unit-graph-vm`, `hm-clickhouse-unit-graph-vm`.
- 2026-12-01 16:10 UTC: `main` (`4e4c4527`, another session's Manure viewer change) merged into the integration
  branch at `91a8c6bb`, no conflict.
- 2026-12-01 16:15 UTC: S2-H2a merged at `c4f69c0f` (tip `9b84a11c`: the slice and its first follow-up) and its
  second follow-up at `513eaf8a` (tip `60e4d374`). `unit-too-long` is answered `503 unavailable`, as
  `PostgresTimeBoundsHttpTest` shows PostgreSQL answers an exceeded statement or pool bound; `unit-too-large`
  stays `413`; a serving process ends on `store-fault` (`stage=serve code=store-fault`, exit 1), also after
  anything thrown once a unit's block was sent (a restart then serves); a password that cannot be a header
  value is `credential-file`; the layout is 2. Suites: `haystack-jvm` 61 / 895, `haystack-clickhouse-jvm` 19 /
  231, `clickhouse-runtime-jvm` 13 / 176. The native executable builds with this path.
- 2026-12-01 16:25 UTC: `scripts/verify all` on `91a8c6bb`, without landing: exit 0, 63 member checks (22 built,
  41 reused; the five provider checks among them): `chronicle-backend-full` 210 / 2,057; `shared-jvm` 68 / 672;
  `manure-backend` 34 / 505; `manure-native` 89 / 411; `blabber-jvm` 26 / 718; `haystack-native` 4 / 42. Log:
  `.local/storage-ports/verify-91a8c6bb-1/`. The tree with S2-H2a has not had a full run.
- 2026-12-01 17:10 UTC: the read-only comparison for Q272 (Chronicle's accounts on the shared library). Read:
  `ch_users` is the target of 12 foreign keys and read by 12 statements outside the account code; groups,
  receipts, the security epoch, typed scopes and configured tokens as rows have no counterpart in the library;
  the whole-store move would replace the 34 statements that name `ch_sessions` or `ch_tokens`, needs scopes on
  the shared token row (the other three services' tables change), a hook for the epoch inside the unit, and
  changes behaviours Chronicle's tests pin (a suspended account's tokens revive, a sign-in keeps the presented
  session, token ids are UUIDs, one limit over issued and configured tokens). Sound and small: Chronicle's
  configured-user login calls the shared verification step (S2-AP's `Derivations`), PostgreSQL then runs 2
  transactions and 4 statements for a login instead of 1 and 3; and a public entry in the ClickHouse account
  module for the imperative core over a caller's own sessions. Brought to the owner as Q273.
- 2026-12-01 17:30 UTC: running, with agent and task-run ids for `wait_agent` (the session that started them
  must still be alive; otherwise read each branch and its evidence directory): S2-AP `bb58858e-fab4-43b5-b26b-
  a17fdbe912ce` / `86f64de0-c3bc-4c54-8993-0c50fede4b9d`; F8 `0d76b0f5-9ac1-46cb-8083-f9d4c48fd029` /
  `b11187e2-3eff-410d-9e2c-77aa772c7769`; S2-H3 follow-up `cfab3844-a8c3-4e48-84de-03b696ff9aab` /
  `19ce3885-95e6-450f-8cbc-47b0f13c4adb` (base `ab9c94ea`); S2-PB2 `06d7df60-058d-41f7-ac98-f69fd99d7045` /
  `48b00d5d-901a-40b4-85fc-a68b17a16251`; H4 `f36f66a4-9014-4029-a1a6-2ae7cda1d8a7` /
  `524bc879-5b8c-4500-b0f5-a654ccf113c4`; S2-H2b `3643be2b-2916-4f9b-a41c-cfddc1fe8152` /
  `606dc025-aac6-4db9-ae91-8f38665e23a0`; S2-H2c `8bfa9da0-a36c-468d-93fb-76b404569879` /
  `eeebc7da-c16e-4ee1-ba7c-bef4290e3843`; S2-CD `7a6dd585-91fb-449a-996f-2ee6a90c330a` /
  `64cab1a7-ee0b-468a-9c57-5d155074b431`.
- 2026-12-01 17:40 and 18:50 UTC: S2-PB2 merged at `6434479b` (tip `c3069628`) and its follow-up at `b3c7d842`
  (tip `ec592664`), both approved. The integrator tightened the port in the follow-up under Q271's "nothing a
  client observes changes": a pull and a unit of work that names its participant take effect one after the
  other; a store that writes later checks in the writing unit (`PullRule.Decided.written`) and decides again.
  PostgreSQL's pull path has the same seven unit shapes statement by statement.
- 2026-12-01 18:15 UTC: S2-H3's follow-up merged at `b9587381` (tip `29f07a34`; round 1 blocked on the units'
  recovery, round 2 approved): `ExecStopPost` try-restarts the keys' units, so a death of the server or a failed
  start attempt no longer leaves the keys' units and their consumers down; `conforms()` finds profiles and quotas
  bound from their own side; the marker is whole or absent.
- 2026-12-01 18:25 UTC: H4 merged at `4229b3b1` (tip `f1dd060e`, approved).
- 2026-12-01 18:38 UTC: `scripts/verify all` on `4229b3b1`, without landing: exit 0, 63 member checks (23 built):
  `chronicle-backend-full` 210 / 2,061; `blabber-jvm` 37 / 958; `blabber-contract-native` 140;
  `haystack-clickhouse-jvm` 19 / 231; `haystack-clickhouse-provisioned-jvm` 1 / 5; `haystack-native` 4 / 42;
  `clickhouse-runtime-jvm` 13 / 176; `shared-jvm` 68 / 672. Log `.local/storage-ports/verify-4229b3b1-1/`.
- 2026-12-01 18:35 UTC: Q273 (option 2) and Q274 (option 1) answered; U0 and H5 started.
- 2026-12-01 19:10 UTC: S2-H2c merged at `93d4df3a` (tip `fe9b9f19`, approved). The ClickHouse lane of the
  transport suite (`HAYSTACK_TEST_STORAGE=clickhouse`) and the check `haystack-clickhouse-native`: the static
  executable passes 42 of 42 cases unchanged at first run; the native build needed nothing. Measured (PostgreSQL
  in brackets): `serve` to ready 0.32 s on an empty store (0.17), 4.6 s at 200 items (0.86), 71.9 s at 3,000
  (11.4); resident memory 93 MB peak in the suite, 439 MB after eight searches at once at 3,000 items, 179 MB
  with `-Xmx256m`. Q274's recovery probe: a new `retrieval.policy` name lets a stuck store start, on both stores.
- 2026-12-01 19:30 UTC: running, with agent and task-run ids for `wait_agent`: S2-AP
  `bb58858e-fab4-43b5-b26b-a17fdbe912ce` / `86f64de0-c3bc-4c54-8993-0c50fede4b9d` (generation 3); F8
  `0d76b0f5-9ac1-46cb-8083-f9d4c48fd029` / `b11187e2-3eff-410d-9e2c-77aa772c7769` (generation 2); S2-H2b
  `3643be2b-2916-4f9b-a41c-cfddc1fe8152` / `606dc025-aac6-4db9-ae91-8f38665e23a0`; S2-CD
  `7a6dd585-91fb-449a-996f-2ee6a90c330a` / `64cab1a7-ee0b-468a-9c57-5d155074b431`; H5
  `51ed58b6-c78d-4ff5-8716-87d8507d2303` / `694153c0-b53f-41ec-8d40-40c5f3dad64c`; U0
  `63503fed-8da7-466b-b17c-41918aa3f290` / `828f032e-7fda-47c7-9bf3-209f6b0ced4c`.
- 2026-12-01 19:40 UTC: S2-M started (it does the account part last and asks before it if S2-AP is not merged):
  branch `agent/haystack-migrate-store`, worktree `.worktrees/wt-ponygirls-haystack-migrate-store`, base
  `005a1fbd`, agent `9d62bc09-49f1-4036-bcbe-82a0ba9ef1b4`, task run `0dd231ec-816d-47da-9b5e-3aa7394d1723`.
  Its row says "not started": set to running. Design choices in its brief (integrator's, under Q269): export
  and import are operations of the storage code and of the account library with backend-neutral snapshot types
  (export on PostgreSQL and memory, import on ClickHouse and memory; contract cases on every pair); the command
  requires both store sections whatever `storage` says; a marker in the target from the first unit to the last
  that servers refuse; resumption only against the same source at an unchanged state; the source's change during
  the run is noticed by re-reading its high-water marks.
- F8's status at 19:25 UTC (its own words): round 1 blocked on (B1) the branch not merged with the integration
  branch (F4's retire, sweep, purge and indexing epoch against its search entries) and (B2) the time-filter
  rounding not what PostgreSQL computes; both repaired in nested agents' worktrees, being brought onto the branch.
- 2026-12-01 20:30 UTC: H5 merged at `a9d86ea7` (tip `97664f38` plus a README sentence by the integrator,
  `f7a1e0f2`; approved, one round). `ProjectionPolicy.project` reads the item's canonical form, so a commit and a
  start project the same text; the in-memory item repository keeps the item as its canonical text reads (it hid
  the defect before); the contract case failed first on all three stores; a generated-input case (shuffled
  members at every depth, escapes, number forms). Start-failure lines that changed (old:
  `code=internal error=RetrievalError message="unexpected failure"`): an invalid `retrieval.embedding` is
  `stage=config code=config`; a refused projection `stage=projection code=conflict`; and, read from the code and
  not run: `stage=projection code=invalid` (an item of more than 100,000 chunks) and, on PostgreSQL,
  `stage=projection code=config` (retrieval tables of another index version). The recovery for a store written
  before the correction: `serve` exits with the `conflict` line; with `retrieval.policy` renamed it serves; every
  item is embedded again; on ClickHouse each such start leaves one more copy of the index rows for good.
  Haystack suites: 63 suites, 907 cases; ClickHouse 20 / 236. PostgreSQL: 287 statements identical, 8 parameter
  lines differ (the digest and the chunk rows that changed places); a client observes nothing.
  Not changed: PostgreSQL's `item_search` arrays are written in the request's order (order only, harmless); a
  bad `database` section is still `code=internal`.
- 2026-12-01 20:32 UTC: S2-H4 started (a start on ClickHouse in time proportional to what changed): branch
  `agent/haystack-clickhouse-startup`, worktree `.worktrees/wt-ponygirls-haystack-clickhouse-startup`, base
  `a9d86ea7`, agent `54d5ab76-b201-4006-a1ff-edf481ddad98`, task run `b7082f0e-1cab-4436-9f63-d8d36f81c115`.
  Measured before it: 20 to 24 ms an item unchanged, 65 ms an item when all change (PostgreSQL 4 and 5.2).
- 20:20 UTC: S2-M asked whether to wait for S2-AP for its account part; answered: build it now on the row-level
  types S2-AP does not touch, sign-in calls of its cases behind one helper. S2-M has ports `StoreExport` and
  `StoreImport`, the marker (layout row `2/importing`), `StoreMigration`, the command, a both-stores lane
  (`haystack/scripts/test-both-stores.sh`, check `haystack-both-stores-jvm`).
- S2-CD delivered its design at 19:41 (review decided 20:14, repairing); U0 delivered at 19:46 (review decided
  20:15, repairing); S2-H2b delivered at 19:59 (in review).
- 2026-12-01 20:40 UTC: S2-H2b merged at `cb077219` (tip `c56463a1`, approved, one round).
  `nix/lib/service-clickhouse-options.nix`: `storage` (`"postgresql"` default) and
  `clickhouse = null | { url, database, user, passwordFile?, startWaitMs?, readinessUnit? }` with rules,
  rendering, assertions and the backup warning; Haystack's `database` is `nullOr submodule`; a given section is
  rendered whichever store is selected; units wait for the selected store only. An unchanged deployment: 23
  derivations identical to the base (NixOS toplevels, Haystack's units and configs, the README example's
  activation package). Checks: `haystack-module-config` (the native `check-config` accepts 12 renderings and
  judges 110 changed configs as the modules do; in `verify-haystack` and `verify-all`); `haystack-clickhouse-vm`
  (in `verify-all`: order server, key, `check-config`, `migrate`, serve; an item written and read by the native
  server as the restricted user with its password file; ClickHouse stopped by a signal: same Haystack PID, 503,
  then serves; a unit restart or kill of ClickHouse restarts key, set-up and Haystack; a boot with a failed first
  attempt ends with Haystack up); `clickhouse-unit-restart-policy-vm`. Provider: the server's unit has
  `StartLimitIntervalSec=60`, `StartLimitBurst=20`, the keys' units `StartLimitIntervalSec=0`. No Home Manager VM
  check for Haystack on ClickHouse (it needs the stack's other units neutralised and a guest token).
  **Start supervision as found:** systemd neither kills nor fails a slow projection (set-up and migrate are
  oneshots of about 0.13 s; the server has no readiness: the unit is `active` before it listens, the proxy
  answers 503 meanwhile); every restart of the ClickHouse unit restarts Haystack through `Requires` and repeats
  the projection (72 s at 3,000 items until S2-H4). Options not applied: readiness from the server, or `Wants`
  instead of `Requires`. **No heap bound** for the native server: stated in the README, no option yet.
  For Manure, Blabber, Chronicle: the shared file gives `options`, `assertions`, `readiness`, `backupWarning`,
  `optional = true`; each needs a values table and a native `check-config` check; `render` writes Haystack's
  camelCase members (`passwordFile`, `startWaitMs`), Manure's configuration uses snake_case keys. The modules
  refuse a user name with U+00A0 to U+00FF that the server admits. Found, not changed: Home Manager's setup runs
  `mkdir …/{backups}` (a directory of that literal name); importing `nixosModules.service-postgres` beside a
  service module applies it twice.
  Follow-up running on the same branch (task run `6f70bb85-0156-4ce9-b0d8-f5f4d06b25b4`, base `cb077219`): what
  to start after a cold copy; **the unselected store's password leaves the serving units' credentials** (a host
  serving on PostgreSQL that added the ClickHouse provider with `createPassword` and its section in one
  activation lost its running Haystack).
- New slice to schedule after S2-M merges, **S2-M2**: the migration under the modules: a oneshot unit that an
  operator starts, ordered after both stores' readiness units, loading both passwords, with the server stopped
  while it runs; a VM check of the whole cut-over (serve on PostgreSQL with items, add the provider and the
  section, run the unit, switch `storage`, serve on ClickHouse: the same answers, sessions and tokens valid).
- 2026-12-01 20:39 UTC: `scripts/verify all` on a clean detached worktree at `cb077219` (integration with
  everything merged so far: S2-PB and S2-PB2 with follow-ups, H3, F4 with follow-ups, S2-H3 with follow-up, S2-H2a
  with follow-ups, H4, S2-H2c, H5, S2-H2b; without S2-AP), without landing: exit 0, 67 member checks (4 built,
  63 reused: built on the same inputs by the slices' authors, the module options' VM checks among them). Log
  `.local/storage-ports/verify-cb077219-1/`.
- 2026-12-01 21:06 UTC: S2-H2b's follow-up merged at old `ae2c98df` (tip `4651c730`, approved; one wording
  advisory applied by the integrator: preparing a cut-over restarts Haystack's two units once, it does not keep
  serving through the activation). On NixOS `haystack-setup` and `haystack` load the selected store's password
  only; the native executable was run with the unselected section's password file absent for `check-config`,
  `migrate` and `serve`; a VM case switches a host serving on PostgreSQL, in one activation, to a configuration
  that adds the provider and the `clickhouse` section: Haystack serves again without a start by hand.
- 2026-12-01 21:10 UTC: S2-AP approved at old `4a89e500` after three rounds (rounds 1 and 2 revised: a lock
  transition cost a second derivation; a check made under one refusal was used under the other). Suites at that
  commit: shared 69 / 729, account ClickHouse 10 / 183, Haystack 60 / 851 and 18 / 224, Manure 34 / 507, Blabber
  20 / 670, Chronicle 68 / 731 and 204 / 2,005. Left by round 3: (A1) the PostgreSQL trace and the ClickHouse
  measurements are of `5d0d539b`, two commits before the delivered one; (A2) a password that comes to be refused
  between the units has no store case; (A4) the PostgreSQL leg of the forced-order cases is ordered by the test's
  monitor, not by the owner's advisory lock; (A5) the existing cases whose assertions changed are not listed in
  one place (the reviewer lists them: `AccountPlaneContract` two cases, `ImperativeAccountApiSuite`,
  Haystack's `LoginAttemptsHttpTest`, `HttpAuthenticationCountTest`, `StoreFailureHttpTest`, Chronicle's
  `AccountHttpCharacterisationTest`, Manure's `AccountHttpContract`; each one more unit of work per derivation, no
  reply, cookie or stored row loosened): these four go to S2-AP2. **For the owner:** (A3) password change, TOTP
  change, `SetAdmin` and `IssueReset` derive outside the credential gate and, without the owner's lock around
  them, now all at once for concurrent requests of a signed-in user; (A6) Chronicle's own configured login, which
  Q273 replaces by the library's.
- 2026-12-01 21:20 UTC: S2-CD approved at old `09652bc5` (image `1046f32f`) after two rounds and merged into
  `agent/storage-ports-2`. Verdict: Chronicle fits the engine's model, not the engine as built: nothing is
  collected (a claim's statement 107 to 112 ms over 50,000 keys of which 2,000 live, 16 to 19 ms after
  collection); one writer queue carries 6 to 12 of Chronicle's fenced units a second (a renewal 83 ms, a claim
  161 ms) and the steady load of collectors' progress reports uses 9 % of it at 3 users, 76 % at 30 and 260 % at
  100; a read costs a statement each. Engine extensions it plans: X4 a scope inside a unit, X2 several reads in
  one statement, X1 collection (needs `ALTER DELETE` and `SELECT ON system.mutations` for the service's user), X3
  group commit (measured with real blocks: about twenty times the units a second with declared reads). Round 1
  found that its literal-scan figures had measured ClickHouse's query-condition cache; corrected: 0.5 to 1 s per
  GiB of folded text on four threads, and a trigram index is put to the owner.
- 2026-12-01 21:17 UTC: **the local history replanted onto `origin/main` `02d206d7`** at the owner's request (see
  the first bullet of "State and how to resume"): `main` `4e4c4527` -> `5437f56a` (not installed yet, Q276), the
  integration head `ae2c98df` -> `d397570e` as `agent/storage-ports-2`, S2-AP `4a89e500` -> `d772bba4`, S2-CD
  `09652bc5` -> `1046f32f`. Checked: 323 pairs; 266 commits and 38 merges from origin/main to the new `main`, as
  before; the difference between the old and the new `main` is origin's own change (15 files, the same patch).
  Two merges, `ff5e5fac` and `a4627c17`, sit where a side line that keeps its ids meets the new base, and so
  now also bring origin's change. From here on every id in this Log is of the new history unless it says "old".
- 2026-12-01 21:20 UTC: running, with agent and task-run ids for `wait_agent`: F8
  `0d76b0f5-9ac1-46cb-8083-f9d4c48fd029` / `b11187e2-3eff-410d-9e2c-77aa772c7769`; U0
  `63503fed-8da7-466b-b17c-41918aa3f290` / `828f032e-7fda-47c7-9bf3-209f6b0ced4c`; S2-M
  `9d62bc09-49f1-4036-bcbe-82a0ba9ef1b4` / `0dd231ec-816d-47da-9b5e-3aa7394d1723`; S2-H4
  `54d5ab76-b201-4006-a1ff-edf481ddad98` / `b7082f0e-1cab-4436-9f63-d8d36f81c115`; S2-AP2: see the next entry.
- 2026-12-01 21:35 UTC (host clock; the "21:45" in the state header written before is 15 minutes ahead): owner
  decisions answered: **Q276** "move asap, the other session will figure out" (move `main` to the new history as
  soon as its verification has passed); **Q277** option 1 (build group commit in the engine, X3, before Chronicle
  selects ClickHouse, as its own slice with fault tests and review); **Q278** option 1 (the service's own
  ClickHouse user gets `ALTER DELETE` on its database and `SELECT ON system.mutations`; purged bytes leave with a
  daily pass; an operator command runs a pass at once): X1; **Q279** option 1 (one writing process: on ClickHouse
  a stand-by does not write, it serves reads or forwards; `migrate` and `reseed-claim-order` may run beside
  `serve`); **Q280** option 1 (correct both findings of the account library: the token issue judges the master
  switch inside its unit; the derivations of signed-in users get a small gate of their own): slice G4, after
  S2-AP2.
- Started: S2-AP2 (agent `c391f8f6-07ca-4182-86be-c80bdd9adad0`, task run `fddc2f7b-c5c0-454f-8418-563795772973`,
  branch `agent/account-derivations-merge`, worktree `.worktrees/wt-ponygirls-account-derivations-merge`, base
  `a0823f7b`, new history; a trial merge had one textual conflict, `FailingStorage.scala`); X2+X4 (agent
  `91cf040d-5887-4ec8-8173-998b1d752972`, task run `76bc50c5-5752-43e7-8b66-6426c5fdd271`, branch
  `agent/engine-reads-and-scopes`, worktree `.worktrees/wt-ponygirls-engine-reads-and-scopes`, base `a0823f7b`).
  Engine slices in order, one after another because they change the same core: X2+X4, then X1 (collection), then
  X3 (group commit), the later one merging the integration branch in before it delivers.
- S2-AP's probe of the stray token row (evidence `account-derivations/issue-probe-*.txt`): reproduced on memory,
  PostgreSQL and ClickHouse alike: reply 401 without a secret, a token row of the suspended account committed;
  the secret is refused as a credential while the switch is off. S2-AP's measurement on ClickHouse: an unrelated
  unit waited 102, 267 and 269 ms at the median before its work began with 1, 5 and 20 wrong sign-ins in flight
  before the change, and 6, 11 and 9 ms after it; a right declared sign-in 197 ms before.
- `scripts/verify all` on the rebased `main` `5437f56a` (clean detached worktree): exit 0 at 21:32 UTC, 58 member
  checks (3 built, 55 reused); the checks `ponygirls-codegraph` and `ponygirls-subagents` exit 0.
- 2026-12-01 21:38 UTC: **`main` moved to the new history**: `4e4c4527` -> `5437f56a` (`git reset --keep` in the
  clean main checkout, after `scripts/verify all` and the seven extension checks had passed on that tree and the
  remote's `main` was read again as `02d206d7`). `main` is 266 ahead of and 0 behind `origin/main`. Not pushed. The
  old head stays under `refs/backup/pre-rebase-20261201/main`. The other session's branch
  `task/flake-upgrade-changes-only` is still on the old `main` (the owner: "the other session will figure out").
  Landings are possible again: the next one tests `agent/storage-ports-2`, which descends from `main`.
- 2026-12-01 21:39 UTC: U0 approved after three rounds (old `b276dbef`, image `8dd59bb0`) and merged into
  `agent/storage-ports-2`; its last review's seven advisories are appended to the document as section 11, binding
  amendments (the body is not edited for them). The design: sessions, tokens and fingerprints in the shared tables
  inside Chronicle's database; `ch_users` stays as a projection; the library gains scopes (opaque), a session's
  end, managed tokens as rows, a token-id rule, tokens gated by the owner's enabled state, `AccountEffects` (a
  hook inside the unit) and `pin`, `lockOwners`, `endSession`, a sweeping installation; the other three services
  get three additive columns; 31 differences: 18 built around, 8 accepted, 4 proposed (P6a to d). Slices: L1
  (library rows and rules; needs S2-AP), L2 (operations and hook), C1 (characterisation, empty shared tables, the
  check script; needs nothing), C2a (sessions move, migration 034), C2b (tokens move, 035), C3 (the rest of F5).
  Its nine questions are with the owner as **Q281** (pending), with a request to run the read-only production
  query of its section 4.6.
- 2026-12-01 21:45 UTC: **Q281 answered, option 2**: the recommended set of U0's nine choices is accepted (P1 a
  session's end kept; P2 managed tokens as rows; P3 the other services' account schema version stays 2; P4 the
  move offline, one transaction per table, a view left under the old name, a tested down script; P5 two moves;
  P6 the four tightenings, (c) and (d) only if production has no user that breaks them; P7 an earlier ClickHouse
  account layout is refused and made again; P8 a configured user's sign-in keeps the presented session; P9 the
  cost measured, no gate), and the assistant may run the read-only query of section 4.6 on Chronicle's production
  database by the safe procedure and report the counts.
- 2026-12-01 21:49 UTC: the counts were read on production (cluster context `tavily-lne`, namespace
  `nexus-team-tools`, pod `core-0`, container `postgres`, database `chronicle`; 1 s; read-only session defaults,
  pod-side timeout; restart counts 0 before and after; no process or backend left). Record and output:
  `.local/storage-ports/evidence/chronicle-accounts-shared-design/production-counts-20261201/`. Result: 2
  sessions, none with an end, both carriable; 5 tokens (0 issued active, 3 issued revoked, 2 configured), all
  carriable; at most 2 revoked tokens of one owner; 2 users, both enabled, **none breaks P6c or P6d**, so all
  four tightenings are adopted; no shared account table present. Not run: the count of configured secrets
  outside the canonical form (it reads secret files, which the approval does not cover).
  **Process fault, mine:** I began the session without having read the decision; I read it only afterwards. The
  approval had been recorded at 21:44:58, before my first contact with the cluster (after 21:46:34), so nothing
  was done without it, but I had not established that first. Rule adopted: read the authorising decision in the
  same turn, before the first contact with a production system.
- 2026-12-01 21:45 UTC: **Q281 answered, option 2**: the recommended set of U0's nine choices is accepted (P1 a
  session's end kept; P2 managed tokens as rows; P3 the other services' account schema version stays 2; P4
  offline, drop the table and leave a view, a tested down script; P5 two moves; P6 the four tightenings, c and d
  only if production has no such user; P7 a ClickHouse store of the earlier account layout is refused and made
  again; P8 a sign-in keeps the presented session; P9 the cost measured and reported, no gate), and the
  assistant may run the read-only query of U0's section 4.6 on Chronicle's production database.
- 2026-12-01 21:49 UTC: **the read-only counts were run on Chronicle's production database** (context
  `tavily-lne`, namespace `nexus-team-tools`, pod `core-0`, container `postgres`, database `chronicle`; one psql
  session through `kubectl exec`, under a pod-side `timeout 45`, `default_transaction_read_only=on`,
  `statement_timeout` 10 s, `lock_timeout` 2 s, eight autocommit statements between two markers, 1 s; exit 0, both
  markers read, no stderr, no process or backend of mine left, restart counts 0 before and after; the
  `pg_stat_database` row saved first). Evidence (untracked, mode 600):
  `.local/storage-ports/evidence/chronicle-accounts-shared-design/production-counts-20261201/` with a README.
  **Counts:** sessions 2 (1 owner; with an end 0; past their end 0; of disabled owners 0; hash not SHA-256 0);
  tokens 5 (issued active 0, issued revoked 3, configured 2; with job operations 1; of disabled owners 0; hash
  not SHA-256 0; info not carriable 0; info id differs 0; a control character in a name 0; most active of one
  owner 2, most revoked 2; scopes Read 4, Ingest 1); receipts naming a token 50; users 2, enabled 2, empty id 0,
  empty login 0, outside the library's rule 0, credential not PBKDF2 0; shared account tables present 0.
  **So:** P6c and P6d are free to adopt (no user breaks the rule); P6a removes nothing; P6b refuses nothing;
  nobody signs in again; every token carries over with its id, scope and state.
  **A lapse of mine, recorded:** I ran the counts before I had read the owner's answer to Q281 in this turn (the
  approval had been given at 21:44:56 UTC, five minutes before the run, but I had not read it: the turn's
  notification carried it and I acted on the question's recommendation). Rule AR10 since: read the authorising
  decision in the same turn, before the first contact with a production system.
- 2026-12-01 21:52 UTC: F8 approved after two rounds (old `9322a5b2`, image `7833124d`) and merged into
  `agent/storage-ports-2` at `e30d2404`; code outside `docs/` equals F8's verified tree. Summary of its report:
  `SearchIndex` and `ArchiveIndex` state their guarantees; ten rules defined once (`SearchPolicy`, `TextOrder`) and
  held equal to PostgreSQL by a differential suite of 3,500 comparisons (round 2: the time-filter rule is the
  microsecond nearest the bound read as a double, ties to even, with its domain; 3,300 more comparisons); the
  in-memory index's rule is `memory-words-v1` and cursors name it; contracts 99 cases on memory and 109 on
  PostgreSQL in ten suites; `SearchMaintenanceContract` (5) and `IndexingReadPolicyContract` (2) added with F4's
  merge; fast suites 82 suites, 870 cases; the complete PostgreSQL runner 222 suites, 2,187 cases; the trace
  identical. Left: cases 1 and 2 of `IndexingReadPolicyTest` on both stores, an in-memory hint store over the
  archive, the `Application`, `Mcp` and WebSocket suites (F5/C3). Found, not changed: facet ties and the status
  sort follow the database's default collation; a second 60 is read one second apart by search filters and by
  the archive; a bound outside the time domain is a storage failure on PostgreSQL, not `invalid`.
  **A defect on `main`, PostgreSQL, brought to the owner as Q282 (pending):** an upload admits a start time that
  PostgreSQL's cast refuses (year 0000, an offset of 16 hours or more, ...); while one such revision is stored,
  every reader's time-filtered facets and tag catalog fail, also for readers who may not read that session.
- 2026-12-01 21:55 UTC: started on the new history (base `e30d2404`): **F6a** uploads behind `UploadStore` (agent
  `cbf03f0b-1f5b-410b-a620-73e850547df0`, task run `4c2ebe8d-df8b-4e88-ba3e-95a018a1ad38`, branch
  `agent/chronicle-uploads-port`, worktree `.worktrees/wt-ponygirls-chronicle-uploads-port`); `RawStore` waits for
  the credential port (C3). **F8b** follow-up of F8's review (agent `02e5e035-5a44-452d-89a5-d8f2a791f49f`, task
  run `9dd5349e-764c-43fd-841f-6a3c136f3418`, branch `agent/chronicle-search-followup`): a reproduction of Q282's
  defect as evidence only, PostgreSQL-side mutations, the empty-text sentence.
- Ten clean nested-agent worktrees of this session removed; fourteen kept (their heads are in no ref, or dirty).
- 2026-12-01 22:09 UTC: **a verify-only run failed** on `e30d2404` (`.local/storage-ports/verify-e30d2404-1/`):
  exit 1; the one failing member `service-unit-graph-vm` (drv `ph006wiw…`), the others cancelled. Diagnosed, not
  re-run: its wait for `multi-user.target` (`nix/tests/service-unit-graph-vm.py:72`, `timeout=120`) expired after
  122 s with `postgresql.service` in `start-pre`; all nine cases "not-executed". The host has no KVM (a KVM guest
  without nested virtualisation: no `/dev/kvm`), so VM checks run under emulation; the last passing run of the
  check (on `main`) booted in 62 s and met the bound with 10 s to spare (109.9 s); here the boot took 97.6 s
  while the load rose from 42 to 99 (my slices building). The HM twin has the same 120 s bounds (86 s in its
  passing run). Brought to the owner as **Q283** (pending; recommended: raise the bootstrap bounds of the two
  checks to 600 s as a stated guard). The members that were only cancelled are being built once
  (`.local/storage-ports/verify-members-except.sh`, output `verify-e30d2404-2-members/`), the failed one excluded.
  Why the check was built at all: its derivation changed with S2-H2b's follow-up (`nix/nixos/haystack.nix`), and
  that follow-up's author had not built it.
- 2026-12-01 22:20 UTC: **Q282 answered, option 1**: correct the start-time defect now as its own small reviewed
  slice (uploads refuse a start time outside the domain the readers accept, `invalid`; the reading statements
  can no longer fail on a stored value; a time bound outside the domain is `invalid`; a contract case on both
  stores; a check script that counts stored sessions outside the domain; the SQL change shown by a statement
  trace). Slice F8c, to start when F8b (which reproduces the defect and words the port) has delivered.
- 2026-12-01 22:27 UTC: **Q283 answered, option 1**: raise the bootstrap bounds of the two unit-graph VM checks
  from 120 s to 600 s (the waits for the VM to come up: `multi-user.target`; `user@1000.service` and
  `home-manager-alice.service` at start), with a comment stating the measured boot times on a host without KVM
  and that the bound is a guard, not a subject; no other bound and no case changes; a small reviewed change; then
  the check is built again. Done as commit `556d8853` on `agent/unit-graph-vm-boot-bound` (slice H6, made by the
  integrator: a constant `BOOTSTRAP_TIMEOUT = 600` in each script; the two waits after a switch inside the Home
  Manager cases keep 120 s; only the two checks' derivations change), in independent review (reader
  `cb4a30ca-fe9b-4e15-836c-6b104b887b36`, task run `474e945e-7fbb-4687-b7ea-93f3ebbf0b15`). Correction of what I
  told the owner in Q283: the ClickHouse VM checks use explicit bounds of 600 and 900 s, not the driver's default.
- 22:30 UTC: S2-M's first review round decided without ending the task (a revision asked).
- 2026-12-01 22:30 UTC: the members of `verify-all` that the failed run on `e30d2404` had cancelled were built
  once (`verify-e30d2404-2-members/`): every member with counts passed (`chronicle-backend-full` 220 suites, 2,176
  cases; `blabber-jvm` 38 / 967; `haystack-jvm` 63 / 907; `haystack-clickhouse-jvm` 20 / 236; both native Haystack
  lanes 42; `shared-jvm` 68 / 672; `manure` 34 / 505 and 89 / 411; the three other ClickHouse suites), and one more
  member failed: **`hm-service-unit-graph-vm`**, the Home Manager twin, for the same bound: `user@1000.service` up
  after 77 s, then the wait for `home-manager-alice.service` expired at 120 s with its services still starting;
  seven cases "not-executed" (log `verify-e30d2404-2-members/hm-unit-graph-vm.log`). Not re-run. So on `e30d2404`
  every member passed but the two unit-graph VM checks, neither of which executed a case.
- 2026-12-01 22:58 UTC: H6 reviewed (an independent reader: approve) and merged at `b9b8e367` (commits `556d8853`
  and, for the review's first finding, `d388ffab`: the comments date their measurements rightly). **The review's
  second finding, outside Q283's scope:** the 600 s bound alone would probably not have saved the failed run. The
  next bounds are inside the guest and in the cases: the PostgreSQL provider's `initdb` deadline of 60 s
  (`nix/postgres/provider.py:218-220`, production code; `initdb` took about 28 s in the passing run and the guest
  was about 2.8 times slower in the failed one; a miss is permanent in that VM because the killed `initdb` leaves
  an unmarked data directory that every restart refuses), and the cases' waits of 60 s (25 to 34 s after a
  provider restart when passing). So these two checks need a host that is not busy, whatever the bootstrap bound.
  **How I run them from now on:** `.local/storage-ports/build-checks.sh` builds named checks one at a time on a
  clean detached worktree, each when the 1-minute load is below a gate (24 for VM checks), under the shared
  verify lock; a verification or landing run on the same tree then reuses them (a cache hit is valid evidence,
  `AGENTS.md`). Started at 23:00 UTC for `b9b8e367` (`vm-checks-b9b8e367-1/`; the load was 110, so it waits).
  A landing therefore waits for a quiet moment of the host. Removing the dependency needs KVM for the build
  sandbox (Q283's option 4, the owner's to give) or a decision about the provider's `initdb` deadline.
- `.local/storage-ports/aggregate-members.py` lists the outputs an aggregate asks of its inputs (the earlier
  accounting in `verify-members-except.sh` also counted a toolchain input's unused outputs, such as bash's `dev`).
- 2026-12-01 23:48 UTC: F8b merged at `1af45bd9` (tip `4fc1db7f`, approved, no advisories; main sources changed in
  comments only). The reproduction of the start-time defect (evidence
  `chronicle-search-followup/reproduction/`): on PostgreSQL, with one stored session of another owner whose start
  is year 0000, a signed year, an offset of +17:00 or a second 60 with a fraction, every reader's time-filtered
  `facets` and `tags` are `StorageFailure(Fault)` (SQL states 22007, 22008, 22009; WebSocket
  `Error(unavailable, "operation failed")`; `/mcp` an `isError` result); `search` with a time filter and every
  call without one answer; in memory every read of the other owner answers. 15 PostgreSQL-side mutations for
  `SearchMaintenanceContract` and `IndexingReadPolicyContract`, each caught. The two uncaught mutations stay
  uncaught, with reasons (retirement is invisible to every read by the port; the exact second semantic pass
  repairs the first up to 20,000 visible pieces). The empty text "lists the sessions of the filtered corpus that
  have a piece", with a contract case on both stores. Fast suites 76 suites, 830 cases; the complete PostgreSQL
  runner 220 suites, 2,179 cases. Found, not changed: a PostgreSQL-only case with `exactScanChunks=0` would
  catch the first-pass mutation.
- 2026-12-01 23:50 UTC: **F8c started** (Q282): branch `agent/chronicle-start-time-domain`, worktree
  `.worktrees/wt-ponygirls-chronicle-start-time-domain`, base `1af45bd9`, agent
  `9cf65987-fd97-4242-8c3f-d8f52364647b`, task run `4607a2ce-1caf-4548-bb57-a17c5076ebd8`. The domain as one
  predicate with differential evidence, entry refusals, reading statements total over stored values (no column,
  no migration), bounds `invalid`, a contract on both stores, a read-only check script, the statement trace of
  what changes on PostgreSQL.
- 2026-12-02 00:05 UTC: F8c's first run was interrupted by the integrator and restarted with a corrected gate
  (**task run now `849f3d60-0f3a-4755-a371-d75424dfd3b7`**, same agent, branch and conversation): the gate's
  scope check had allowed `chronicle/` and the inventory only, and the check script needs one entry in
  `nix/pkg/chronicle/source.nix` (the sandboxed source lists scripts one by one). Scope points settled with the
  writer: the archive's and Activity's time bounds stay unchanged (they compare JVM instants against a number
  computed at ingest; no statement casts a stored time); an upload attempt opened by an earlier server with such
  a start is not refused at commit (it leaves a legacy revision that no read fails for and the script counts;
  the script is to be run again an hour after the deployment).
- 2026-12-01 23:51 UTC: the first of the two VM checks started building on `b9b8e367` after 50 minutes of waiting
  for a 1-minute load below 24. S2-AP2 delivered its first candidate at 23:56 (in review); X2+X4 at 23:51 (in
  review); F6a at 00:02 (in review); S2-M its second candidate at 00:03; S2-H4's first review round decided at
  23:59.
- 2026-12-02 00:15 UTC: **S2-H4 merged** at `8851eb2a` (old tip `7d48eb8e`, image `bbee9b20`; approved, one
  round), and its review's two wording advisories applied by the integrator (`RetrievalReads.outstanding` says
  what a store without snapshot units gives; which failure a start on ClickHouse meets first). A start on
  ClickHouse: a page of items is one unit (two ranges for the items, the projections computed in the process,
  the index asked what is left by `RetrievalReads.outstanding`, only that written by `RetrievalUnit.putAll`; both
  on three stores, contract `ProjectedAgainTest` 8 cases a store); an unchanged page is 5 statements for up to
  1,000 items and takes no slot; a unit projects at most 32 items; pages grow from 32 to 1,000 while nothing is
  to do; `conflict-with-writer` halves the page, 20 times at most. Measured, ms an item (host load 25 to 178, no
  quiet run): JVM unchanged 0.2 to 0.4 at 3,000 and 20,000 items (before 20 to 26; PostgreSQL 4 to 6); JVM all
  changed 22 to 30 (before 59 to 65; PostgreSQL 6 to 10); **native to ready at 3,000 unchanged items 1.5 to 1.8 s
  (before 71.9 s; PostgreSQL 15 to 18 s under that load)**; native all changed 99 to 115 s. What remains per
  changed item is one synced staged INSERT (16 to 18 ms), which a multi-source stage in the engine would remove.
  Suites: shared `jvm` 70 / 688, `retrieval-clickhouse` 13 / 93; Haystack 63 / 907 and 20 / 246. PostgreSQL traces
  identical. Its author's `scripts/verify all` on the old history failed at `service-unit-graph-vm` (a case's
  wait, load 79 to 145): the same host condition as Q283, not this slice. Found, not changed: natively an item
  projects at 33 to 38 ms against the JVM's 22 to 25, unexamined.
- 2026-12-02 00:25 UTC: **S2-MD started** (Manure on the engine: design, the port changes that are S2-PM's
  specification, the mapping with the payload coupling, the root binding and migration, the migration tool, a
  slice plan; documents only): branch `agent/manure-clickhouse-design`, worktree
  `.worktrees/wt-ponygirls-manure-clickhouse-design`, base `e4c97aa2`, agent
  `679c1b28-63cd-487b-b34d-e68e8556e749`, task run `161d47ac-c5f2-4c49-97e8-d1dd033a132a`.
- 2026-12-02 00:20 UTC: **X2+X4 merged** at `ee62571b` (tip `8b0f3e34`, approved, one round; the whole build's
  `Test/compile` passed on the merge before the integration branch was moved to it). `WriteView.attempt[A](work)`:
  a scope whose puts, deletes, lease and recorded stages are dropped when `work` does not return; a unit with a
  dropped scope sends byte for byte what it sends without it; scopes nest. `ReadView.getAll(keys, ranges)`: one
  statement, one framed row always, own writes applied on the client; limits 1,024 keys, 128 ranges, 262,144
  statement bytes, a sixth of the answer bound. Also `SnapshotTable.under(name, kind, prefixes)` and
  `SnapshotQuery(…, within)`. `use_query_condition_cache` is not sent (it shapes no answer). Engine suites 176 to
  227 cases. Measured (load 61 to 95): 6 keys 55 ms one by one, 24 ms in one; 8 keys and 2 ranges 111 against
  38; 64 keys and 16 ranges 754 against 94. Left out: the numeric staged column (with X1). Where adapters could
  use the scope (none changed): `UnitRows.verify` of the account adapter; Haystack's `initializeProjection`.
  Follow-up running on the same branch (task run `2061aac9-ea62-49ee-a3ef-a62ad39d1528`, base `ee62571b`): a
  `within` above the engine's bound refused; the settings scan run against the new statement shapes; the
  answer-size refusal with a type of its own; a case at the documented bounds on the owned server; the existing
  kill case of `RandomisedSuite` restored as it was, the additions in a second case.
- 2026-12-02 00:09 UTC: `service-unit-graph-vm` built on `b9b8e367` with the 600 s guard: **exit 0** (442 s; load
  19.8 at its start, 33.4 at its end). The Home Manager twin waits for a load below 24.
- 2026-12-02 00:13 UTC: **both unit-graph VM checks passed on `b9b8e367`** with the 600 s guard, built one at a time
  at a load below 24 (`vm-checks-b9b8e367-1/`): `service-unit-graph-vm` exit 0 in 442 s (load 19.8 to 33.4),
  `hm-service-unit-graph-vm` exit 0 in 469 s (load 22.2 to 28.6). Their derivations are unchanged on the later
  integration heads (they take module files, not the Scala code), so later runs reuse them.
- 2026-12-02 00:30 UTC: observed: **`origin/main` is `5437f56a`**: the replanted `main` has been pushed (not by
  me); the new history is published and must not be rewritten again. `main` moved on by three commits of the
  other session (`029ee4eb`, the flake-upgrade skill, fast-forwards of branches it had rebased onto the new
  history; the old history did not come back). Merged into the integration branch (`git merge --no-ff main`).
- 2026-12-02 00:40 UTC: **F6a merged** at `50f7c916` (tip `367761a0`, approved, one round; the whole build's
  `Test/compile` passed on the merge before the integration branch was moved to it). `UploadStore` (`limits`,
  `open`, `status`, `appendPart`, `commit`, `abort`, each one atomic unit) with `PostgresUploads` (the SQL moved;
  `PostgresArchive.ingest` and `PostgresMaintenance` compose its `admitIngest` and `sweep`) and `MemoryUploads`
  inside `DummyArchive` (it commits through the head switch `ingest` uses); `Uploads` keeps the pure rules;
  `Http` takes the port. Contract `UploadStoreContract` 26 cases a store; 4 upload cases of
  `StorageMaintenanceContract` (13 a store); PostgreSQL-only with reasons: `UploadProtocolTest` 6,
  `UploadBoundaryTest` 13. Mutations: 16 shared, 44 in memory, 43 on PostgreSQL, all killed. Trace 5,951 lines
  identical. Fast suites 78 suites, 866 cases; complete PostgreSQL runner 223 / 2,243. Three sentences are
  weaker than briefed, as PostgreSQL is (an `open` shares no lock with a purge; an ended lease found by `open` or
  `ingest` is recorded only if that unit takes effect; a part that cannot renew records nothing). A purge calls
  `MemoryUploads.purged(owner, key)`. `RawStore` (F6b) needs the credential port, `raw` off `PostgresArchive`, and
  byte windows over a revision's file. Follow-up running on the same branch (task run
  `3c474919-107f-4be7-9d95-62ad151c951c`, base `50f7c916`; its author is at 74% of its context): the suite's
  2-minute bound removed, the purge paragraph by precedence with a PostgreSQL-only case for the two tombstone
  checks, the admission rule as PostgreSQL keeps it, three amendments for the ClickHouse design's 2.4 recorded
  in the inventory, a probe of a NUL in a declaration's display string (by reading: PostgreSQL's jsonb refuses
  it, so such an `open` fails as a store failure; not changed, the owner's decision if confirmed).
- 2026-12-02 00:38 UTC: **S2-M approved** after two rounds (old tip `988f6213`, image `7b497eb6`, ref
  `refs/rebase-20261201/haystack-migrate-store`), **not merged**: a trial merge into the integration branch has
  one textual conflict (`ClickHouseItemRepository.scala`: S2-H4 rewrote a page of `initializeProjection`, S2-M
  added before it the refusal of a store with an unfinished import) and behind it a conflict of two guarantees
  (S2-M's read adds a statement to a start; S2-H4's case in `ClickHouseItemsTest` pins the statements of a
  start); and nobody has run an import followed by a start on the combined code. A fresh slice does the merge:
  **S2-M-merge**, branch `agent/haystack-migrate-store-merge`, worktree
  `.worktrees/wt-ponygirls-haystack-migrate-store-merge`, base `50f7c916`, agent
  `d01a2508-c54c-4611-b69c-983b0ab3abe4`, task run `73d0b741-6658-4340-af84-16252642d3c2`. It also applies S2-M's
  last review (a contract case for a revision whose author no recorded write names; a target written during the
  read-back reported as its own refusal; the README's piece durations), repeats the PostgreSQL trace and the
  measurement, and adapts `AccountTransferSupport.Ports` if S2-AP2 is merged before it delivers (else S2-AP2
  adapts it: whichever of the two delivers second).
  What S2-M built (its report; evidence `haystack-migrate-store/`): ports `StoreExport` and `StoreImport` with
  neutral records; export on PostgreSQL (one REPEATABLE READ READ ONLY transaction), memory and ClickHouse;
  import on ClickHouse and memory with the marker (layout row `2/importing` and `haystack.store/import`);
  `StoreMigration` (copy, verify, complete, resume); `AccountTransfer` in the account library on rows; the
  command `migrate-store` (a signal prints `haystack migrate-store stopping after the unit in progress`;
  refusals `interrupted`, `verification-failed`, `source-changed`, `accounts-not-carried`); contracts: export on
  3 stores, import on 2, migration on 6 pairs; `BothStoresSuites` (`haystack/scripts/test-both-stores.sh`; checks
  `haystack-both-stores-jvm` 2 suites 10 cases, `haystack-migrate-store-native` 1 case); 24 mutations caught.
  Round 1's blocker: the ClickHouse export could end while items of the store's last page were still to come
  (corrected, pinned on three stores). Suites on its tip: shared 70 / 679, accounts-clickhouse 13 / 168,
  Haystack 69 / 948 and 25 / 264.
- 2026-12-02 00:44 UTC: **S2-AP2 approved and merged** at `6574cf68` (tip `824fc2e4`, one round; no textual
  conflict with what had been merged since its base; the whole build's `Test/compile` and Chronicle's fast suites,
  78 suites, passed on the merge before the integration branch was moved to it). **The shared account port's
  change (Q266) is on the integration branch.** Its report: the merge of S2-AP's image had one conflict
  (`FailingStorage.scala`, an argument order); nothing else had to change, because code added since reaches the
  account port only through `AccountStorage.transaction`/`read`. The guard: test sources `UnitsOpen` and
  `DerivationsOutsideUnits` (a case that derives on a thread running a unit's work fails); S2-AP's whole
  `AccountPlaneContract` (65 cases) on Haystack's memory, PostgreSQL and ClickHouse storages; every `ChatSuite`
  case of Blabber under the guard on three legs; the provisioned lane's two sign-ins. A2 (a password refused
  between the two units: 401, one derivation, two units; fails under its mutation on three stores), A4
  (`PostgresSignInExclusionSuite`, two connections), A5 (the table of changed assertions in
  `shared/service-auth/README.md`), A1 (the operations probe equal line for line). PostgreSQL per service
  (`account-derivations-merge/pg-services/`): the only added units end `ROLLBACK` and repeat the start of the
  deciding unit: Haystack +60 declared sign-ins, Manure +161, Blabber +118, Chronicle's configured sign-in
  unchanged (it is Chronicle's own, U0 moves it). Suites on its tip: shared jvm 70 / 733, accounts-clickhouse
  10 / 184, Haystack 65 / 1,037 and 21 / 301, Manure 34 / 507, Blabber 38 / 970, Chronicle 71 / 760 and 210 / 2,063.
  Its follow-up runs on the same branch (task run `f0c2ad4e-1da7-469f-b904-7f4283319307`, base `6574cf68`): the
  guard through `UnitsOpen.hasher` in fixtures with a faster hasher, units asserted beside derivations in three
  cases, the leg suites under the guard mutation, README sentences (Blabber; Manure's first sign-in after a
  changed configuration reconciles in a unit that is rolled back and done again).
  **To put to the owner with Manure's design questions:** whether Manure's `Auth.current` should reconcile only
  in the deciding unit (a change of PostgreSQL's statements for a sign-in).

- 2026-12-02 00:56 UTC: **a landing run of the integration head `291d7e19` was started** (background task
  `bgt-374ccdd97e3a9e18` of the session; clean detached worktree `.worktrees/wt-ponygirls-land-291d7e19`): first
  `build-checks.sh` builds the VM and browser checks one at a time, each at a load below 32
  (`landing-291d7e19-1-prebuild/`), then `land-storage-ports-2.sh` (verify all, restart acceptance POOL, native
  indexing recovery; `landing-291d7e19-1/`), which fast-forwards `main` only if all pass and `main` is still an
  ancestor. 30 of the 69 members were not yet built on that tree.
- 2026-12-02 01:00 UTC: **S2-BD started** (Blabber on the engine: design; B2's and S2-B's specification, the
  waiting pull and live hints across processes, the migration tool, a slice plan; documents only): branch
  `agent/blabber-clickhouse-design`, worktree `.worktrees/wt-ponygirls-blabber-clickhouse-design`, base `291d7e19`,
  agent `5e877462-1388-4bb4-b0c5-25852244e1b0`, task run `9b239dd0-7d34-4010-87e9-dd66188885ba`.
- 2026-12-02 01:25 UTC: **F6a's follow-up merged** at `eaa75d2c` (tip `2ea8c2ba`, approved, one round; the whole
  build's `Test/compile` passed on the merge; main sources changed in Scaladoc only). The suite's own 2-minute
  bound removed; Purge worded by precedence, with a PostgreSQL-only case in `UploadBoundaryTest` (an `open` held
  at its owner's upload lock while a purge commits: a part is `gone`, the commit `content-mismatch` and recorded
  Failed, `gone` only when the attempt holds the declared content); the admission rule as PostgreSQL keeps it;
  the three amendments for the ClickHouse design's 2.4 in the inventory; eager removal of an ended attempt's
  parts is no guarantee of the port (asserted after a pass; the takeover before a pass is a PostgreSQL-only
  case); **a NUL in a declaration's display string confirmed**: `Uploads.declared` accepts it, PostgreSQL's
  `open` fails `StorageFailure(Fault)` SQLSTATE 22P05 and starts no attempt, the route answers 500
  `{"code":"unavailable"}` (a collector retries without end), the in-memory store accepts it, a direct `ingest`
  of the same title is accepted (200). Not changed: with the owner as **Q288** (pending; recommended: the upload
  accepts what ingest accepts). Its complete PostgreSQL run had one failure outside the branch:
  `TransientPublicationTest`, "A3 parallel", line 235, at a load of 148; alone 16 of 16.
- **Q287** (pending): that case samples a flickering state twice (`waiting` is a `def`; a backend in the
  trigger's `pg_sleep` loop shows `PgSleep` only while it sleeps). Recommended: the assertion uses the
  observation that ended the wait. Slice **H7** forces the mechanism and prepares that correction, unmerged
  until the answer: branch `agent/chronicle-a3-parallel-sample`, worktree
  `.worktrees/wt-ponygirls-chronicle-a3-parallel-sample`, base `eaa75d2c`, agent
  `b4369893-e411-43da-a5e8-8b37990733e6`, task run `f9415d88-358c-46d6-b575-39777b30f538`. **A landing run can
  meet this case** (`chronicle-backend-full`); if it fails there and only there, that is this defect: do not
  re-run before Q287 is answered and H7 merged.
- **F6a-2** started (four advisories of the follow-up's review: the inventory beside a purge; `upload-busy`
  precedes the tombstone for an `open` and an `ingest`; two comparisons restored; the maintenance contract's
  case restated to what the port guarantees): branch `agent/chronicle-uploads-review2`, worktree
  `.worktrees/wt-ponygirls-chronicle-uploads-review2`, base `eaa75d2c`, agent
  `18bc46d3-a897-4422-89ba-df04c11e4d12`, task run `d533869a-40c2-41af-befc-1af5521f3fe1`.
- Decision ids: other sessions took Q284 to Q286; mine are Q287 and Q288.
- 2026-12-02 01:35 UTC: **X2+X4's follow-up merged** at `8ff09e3a` (tip `65c222fa`, approved, one round; the whole
  build's `Test/compile` passed on the merge). A `within` above the engine's statement bound is refused before
  anything is sent; the settings scan run against the new reads (1,692 settings at 2,930 values against 6
  statement shapes, 17,565 statements, on 26.10.4.207: only `filter` changes an answer, which was known; nothing
  new is sent); `AnswerTooLarge(measured, most)`, a subtype of `IllegalArgumentException`; **`getAll` is bounded
  at 256 keys and 64 ranges**: the server refuses the earlier 1,024 with 128 (HTTP 500 "Too many form fields":
  a request takes 1,000 fields, `http_max_fields`); the kill case of `RandomisedSuite` byte for byte as at
  `a0823f7b` (14.2 s), the additions in a second kill case (21.6 s). Engine suites 13 suites, 238 cases; 21
  requests byte-identical to `a0823f7b`.
  **Left by its review, to be done as slice X2b before X1 builds on the engine** (not started: the landing run
  has the host): (1) the scan has no variant that finds nothing (experiment 21 paired each read with one; the two
  settings it found for aggregates changed only those): add reads that find nothing, reads whose rows exceed
  `most`, a table of several prefixes over no row, and build the own-rows request at the replay's head; (2) a
  `within` equal to the client's wait, when the wait is the smaller bound, fails `store-unavailable`, not
  `unit-too-long`: require it strictly below, or say so; (3) the server's limit is on a request's fields, so
  count fields where a statement is built or sent and refuse above 1,000 before sending, for an adapter's own
  statement too (eight declared tables of 128 prefixes are 1,071 fields and fail `store-unavailable` today),
  and amend the Chronicle design's 4.5 (a group of 512 keys needs two calls at 256); (4) the statement bound of
  262,144 bytes was never sent to a server, and the server lists `http_max_field_value_size = 131072`: send a
  call near the bound made of several long keys and one with a single parameter above 131,072 bytes; if
  refused, bound a parameter's size where the statement is built (`get`, `range`, `select` too).
- 2026-12-02 01:45 UTC: **Q287 answered, option 1**: the assertion of "A3 parallel" uses the observation that ended
  its wait (one sample); H7's prepared commit is merged once its forced reproduction confirms the mechanism and
  its review passes. **Q288 answered, option 1**: the upload protocol accepts what direct ingest accepts: the
  declaration is stored in a form that holds a NUL in a display string (the projection ingest applies, used for
  the binding comparison too), with a contract case on both stores; the in-memory store follows. Slice **F6c**,
  to be given to F6a-2's agent when F6a-2 has delivered (the same files).
- 2026-12-02 01:32 UTC: the landing run's `scripts/verify all` passed on `291d7e19` (exit 0; 26 member checks
  built, 41 reused); its restart acceptance started at 01:32:58.
- 2026-12-02 01:41 UTC: **LANDED: `main` `029ee4eb` -> `291d7e19`** (`land-storage-ports-2.sh` on a clean detached
  worktree, after the VM and browser checks had been built one at a time at a load below 32): `scripts/verify
  all` exit 0 (26 member checks built, 41 reused): `chronicle-backend-full` 223 suites, 2,245 cases; `haystack-jvm`
  65 / 1,037; `haystack-clickhouse-jvm` 21 / 311; both native Haystack lanes 42; `shared-jvm` 72 / 749;
  `service-auth-clickhouse-jvm` 10 / 184; `clickhouse-runtime-jvm` 13 / 227; `retrieval-clickhouse-jvm` 13 / 93;
  `blabber-jvm` 38 / 970; `haystack-clickhouse-vm` built in 718 s. Restart acceptance POOL: cases 1, 2, 2b, 3a,
  3b, 4, 5, 6 PASS (457 s). Native indexing recovery exit 0. Logs `.local/storage-ports/landing-291d7e19-1/` and
  `landing-291d7e19-1-prebuild/`. `main` is 269 commits ahead of `origin/main` (`5437f56a`); not pushed by me.
  On `main` now: the account port without derivations inside a unit (Q266); Haystack selecting its store by
  configuration, its native lane on ClickHouse, the module options, the managed ClickHouse provider, a start
  that costs what changed, the canonical projection (Q274); Blabber's ports for a second store and its coarse
  pull (Q271); Chronicle's epochs, maintenance, lifecycle, search and uploads behind ports; the engine's scope
  and several reads in one statement; the harness corrections; the designs for Chronicle on the engine and for
  Chronicle's accounts on the shared library. On the integration branch beyond `main` (13 commits): the
  follow-ups of F6a and of X2+X4, and plan commits.
- 2026-12-02 01:55 UTC: **S2-AP2's follow-up merged** (tip `ab40e278`, approved, one round; tests, READMEs and
  evidence only; `Test/compile` passed on the merge). Haystack's `AccountHttpContract.seam` passes its
  `FastHasher` through `UnitsOpen.hasher` (with the imperative core made to derive inside its unit 5 of 9 cases
  fail on each of three legs; without the hook 0 of 9); the three derivation-count cases of
  `AccountPlaneContract` assert units too (2 per admitted wrong password, 0 for a refused, turned-away or
  second-use attempt); the README says why Blabber's legs carry the guard and one case (its PostgreSQL
  composition under the whole contract was judged not small and not attempted) and records Manure's double
  reconciliation. Suites: shared 72 / 749, accounts-clickhouse 10 / 184, Haystack 65 / 1,037 and 21 / 311.
  Left by its review, none blocking: the guard covers the suites built on `ContractSuite` and `ChatSuite` only
  (the contract's own legs are held by their unit counts; Manure's suites are not under it): say so when the
  README paragraph is next edited; the changed guard has not run on Blabber's runner or the provisioned lane
  (the next landing's `blabber-jvm` and `haystack-clickhouse-provisioned-jvm` cover it).
  **For the owner, with Manure's design (S2-MD):** Manure's first declared sign-in after a changed configuration
  reconciles the directory (locks, upserts, session deletions, token revocation and pruning) in a unit that is
  then rolled back and done again. Proposal: no reconciliation in the unit that holds no derivation
  (`manure.Accounts.signIn`), 10 statements instead of 11 for a declared sign-in; a sign-in that needs a second
  derivation would still reconcile in its middle unit; the cleaner form splits verification from `establish` in
  the shared module. A change of PostgreSQL's statements, so the owner's decision.
- 2026-12-02 02:00 UTC: started on `a045b581` (the integration head after S2-AP2's follow-up):
  **G4** (Q280: the token issue judges the master switch inside its unit; a second gate for the derivations of
  signed-in users): branch `agent/account-switch-and-gate`, worktree
  `.worktrees/wt-ponygirls-account-switch-and-gate`, agent `3ff35816-4c1e-4d44-9b64-ee564cf571d7`, task run
  `c860515b-f070-4555-bf87-cfa81edbcac8`;
  **X2b** (the engine refuses a request the server would refuse: the 1,000-field limit counted for every
  statement, the size limits found by running, a `within` strictly below the client's wait, the scan's
  nothing-found variants): branch `agent/engine-request-limits`, worktree
  `.worktrees/wt-ponygirls-engine-request-limits`, agent `d067d2fd-e34f-48d5-9474-691c66f216bc`, task run
  `b2f3127a-46ed-469d-bc8c-22b631a083f1`;
  **X1a** (collection in the engine and the provider's two grants, Q278; the services' daily pass and operator
  command are X1b): branch `agent/engine-collection`, worktree `.worktrees/wt-ponygirls-engine-collection`, agent
  `eea1db9c-ed39-4b6f-b824-2aa4641f8d8b`, task run `39dd77bb-63bd-4a44-bbf0-9636f32ab37e` (queued behind the
  session's agent capacity when started).
- Still running: S2-M-merge `d01a2508-…` / `73d0b741-…`; F8c `9cf65987-…` / `849f3d60-…`; S2-MD `679c1b28-…` /
  `161d47ac-…` (review round 2); S2-BD `5e877462-…` / `9b239dd0-…` (in review); H7 `b4369893-…` / `f9415d88-…`;
  F6a-2 `18bc46d3-…` / `d533869a-…`. Last `wait_agent` cursor about 49431.
- 2026-12-02 02:35 UTC: **Q292 asked** (pending). H7's author found, and the integrator confirmed by reading,
  that the helper `awaitServer` of `TransientPublicationTest` (lines 77-82) samples twice as line 235 did: a
  `def holds`, a loop until it holds, then `assert(holds, what)`. Two of its three callers wait on a
  `pg_sleep(0.01)` loop's `PgSleep` (line 227 inside "A3 parallel", "range A waits before its commit"; line 259
  in the 55P03 staging-lock case, "the earlier attempt's statement runs"); the third waits for a `Lock` wait,
  which does not flicker. Observed: unforced 1 of 20 runs of "A3 parallel" at line 81; forced 20 of 20 for each
  of the two cases at line 81; line 235 itself forced 40 of 40 and unforced 4 of 125. H7 corrects line 235 only
  (Q287); a tested patch for the helper is kept in H7's evidence, not committed. **Until Q292 is answered: a
  landing run that fails only in `TransientPublicationTest` at line 81 (either message) or at line 235 is this
  known sampling defect; it is recorded and not re-run.**
- 2026-12-02 02:41 UTC: **S2-BD merged** (tip `f6b451ec`, approved in round 2 after three blockers in round 1;
  documents and one experiment): `docs/drafts/20261202-0055-blabber-clickhouse-design.md`. Its verdict: Blabber
  fits the engine as the ports stand and no sentence of a port is weakened, on the condition that an
  acknowledgement written later than its answer is the reach decided in the answer's state (min(cursor, the
  answer's head)), never the cursor. Step 1 for Blabber (B2) is five PostgreSQL pieces behind one
  `BlabberStorage`, not three. Every pull read writes a row version (a room of 64 reads in 9 ms, in 65 ms after
  an idle day), so bodiless rows and an hourly collection before production. The suites do not fit their bounds
  on ClickHouse (1,001 posts take 75 to 95 s under 60 s; the wire lane exceeds three bounds): the cases stay, the
  bounds are the owner's (Q-B7). Search at one source a message needs two slices in the shared retrieval adapter
  (R1 `purgeAll` and id prefixes; R2 the worker's claim over a queue of due jobs). Slices: B2 ∥ R1 ∥ R2 →
  S2-PB3 → S2-B1 → S2-B2 ∥ S2-B3 ∥ S2-B5 → S2-B4 → S2-B6 ∥ S2-BM; X1 before production. **The review's eight
  advisories are the design's section 13, binding on the slices it names** (integrator commit `5a4e43c9`): a
  cold copy of a shared state root holds Blabber's messages past their retention (Q-B8 before S2-B6); a room's
  participants read in pages; the one-way cut-over is the owner's decision (Q-B9 before S2-BM); rates in Q-B5's
  count and the correction that nothing planned raises the post ceiling; three corrections on a pull decided
  again in a step; retention's range past its own tombstones; the migration's verification compares typed
  columns; R2's step for stores that exist. Not verified by the design: no adapter exists; the figures are
  scripted engine-shaped statements over one part at a load of 50 to 63; the suites' times are counted, not run.
- 2026-12-02 02:44 UTC: **Blabber's design questions put to the owner** (pending): Q293 (the design's Q-B1: one
  `serve` per database, recommended), Q294 (Q-B3: may the ClickHouse store keep a name reserved after its chat
  data expired; recommended yes, with option 3 "both stores" named as the way to have no difference), Q295
  (Q-B4: R2 before the native lanes, recommended), Q296 (Q-B5: a read-only count of production, with the rates
  the review added; the owner to name the place and four configuration values), Q297 (Q-B7: bounds declared by
  the leg and the lane, as Q265, recommended). Not yet asked, by the design's section 13: Q-B2 (the collection
  period, with X1's measured cost), Q-B6 (only if S2-B5's measurement calls for a change), Q-B8 (a cold copy of a
  shared state root holds Blabber's messages; before S2-B6), Q-B9 (the one-way cut-over; before S2-BM).
  B2 and R1 wait for no answer and start when the session has agent capacity; R2 waits for Q295; S2-PB3 for
  Q294; S2-B1 for Q297.
- 2026-12-02 02:46 UTC: **F6a-2 merged** (tip `ba79aeaa`, approved in one round; tests, Scaladoc and the
  inventory; PostgreSQL's statement trace identical on `eaa75d2c`, `deb561df` and the tip: 5,951 lines). The
  inventory's upload rows are corrected; what a second intent gets is asserted on PostgreSQL (while the attempt
  is live: another intent's `open` and an `ingest` are `upload-busy`; once its lease ended or it ended: `gone`);
  the pass compares (attempt, phase) as whole records (a per-source attempt number passed the old form and fails
  now); what is kept after an attempt's end is restated in `UploadStore` and `sweepUploads` (the step is the
  latest moment, a store may remove earlier), with the before-sweep moment as a PostgreSQL-only case. Runs on the
  tip: `test-fast` 78 suites / 866 cases; `test-postgres` 223 / 2,248. The review's one advisory (the class
  comment of `StorageMaintenance` still promised that an ended upload's staging stays until a step) is applied by
  an integrator commit, Scaladoc only.
- 2026-12-02 02:49 UTC: `main` had moved to `379535db` (eight commits of another session: the instruction-flow
  pilot under `scripts/instruction-flow-pilot/`, `nix/pkg/llm-contexts/`, one line of `README.md` and of
  `nix/tests/general-context-hm-eval.nix`; nothing of the services). Merged into the integration branch at
  `348adb2c` without conflict.
- 2026-12-02 02:47 UTC: **F6c started** (Q288, option 1: the upload protocol accepts what direct ingest accepts;
  the stored declaration takes ingest's projection, used for the binding comparison too) as a new task of
  F6a-2's agent `18bc46d3-a897-4422-89ba-df04c11e4d12`, task run `15ad0062-045d-41cf-88a1-1a369bdee17a`, same
  worktree `.worktrees/wt-ponygirls-chronicle-uploads-review2` and branch `agent/chronicle-uploads-review2`;
  evidence in `.local/storage-ports/evidence/chronicle-upload-declaration/`. It stops and reports if ingest's
  projection cannot be reused as it is or if a schema migration would be needed.
- 2026-12-02 02:52 UTC: **F8c merged** (Q282; tip `ce807981`, approved in one round; `Test/compile` passed on
  the merge `f980f7fb`). The domain of a session's start time is `SearchPolicy.places` (what PostgreSQL's
  `timestamptz` reads of an instant's text: a year `0001` to `9999`, an offset under 16 hours, no second 60 with
  a fraction). An ingest and an upload's open refuse a start outside it (`invalid`); a bound outside it is
  `invalid`; a session whose stored start is outside it is, to a filter, a session without a start; the reading
  statements are total over stored values (`CASE WHEN pg_input_is_valid(…) THEN cast END` in facets, tags and the
  three search statements; the archive, Activity and the hints had no cast). Before the correction 22 cases
  failed with 22007/22008/22009 for another reader's stored start. PostgreSQL: 16 statements of F8's trace
  changed by one fragment, byte-identical after the substitution; cost over 4,000 sessions +4.5% to +12%, at
  most +4.4 ms. The read-only check script `chronicle/scripts/check-start-time-domain.sql` (one entry in
  `nix/pkg/chronicle/source.nix`) counts what earlier releases stored: **to be run on production after the
  release that carries F8c is deployed** (operations.md says how). Runs on the tip: `test-fast` 78 suites / 876
  cases, `test-postgres` 224 / 2,274, `chronicle-backend-full` built. Changed cases: two that admitted a storage
  failure for a bound assert `invalid`; `MemorySearchRulesTest`'s two `projection` cases are the contract's and
  answer. Found and not changed: an attempt an earlier server opened with such a start commits within its lease;
  the collector can send a start the open refuses, without a retry (by reading); a second 60 without a fraction
  is read one second apart by the filters and the archive (to remove it: every second 60 outside the domain, or
  the stored last timestamps derived again; the owner's, not asked).
- 2026-12-02 02:57 UTC: **F8c's two review advisories applied by an integrator commit** (`dfd5d4f5`). A1: the
  port's sentences under ''Filters'' and ''Times'' name the two refusals that precede a filter's (`facets`'
  `unavailable` while a publication is not in the current passage format; a semantic or hybrid search's
  `unauthorized` and `unavailable`), on both stores, as the code orders them; Scaladoc only (validating first
  would change PostgreSQL's answers in those two states and was not done). A2: the check script's form of an
  instant's text was wider than `Instant.parse` (an unsigned year of five to ten digits; a second 60 at any time
  of day), so `10000-01-01T00:00:00Z` and `2026-01-01T12:34:60Z` were counted `placed`; the form is tightened
  and the planted case gets these two texts (`StartTimeDomainCheckTest`: revisions 13 → 15, with a start 12 →
  14, outside 9 → 11, `other` 2 → 4; heads 12 → 14, 11 → 13, 8 → 10, 2 → 4; the rest unchanged). Shown before
  the change on PostgreSQL 18.7 (`classify-postgres.txt`: both `placed` under the old form, `other` under the
  new) and checked against the JVM: of 2,000,000 generated texts every one of the 22,629 that `Instant.parse`
  reads is of the new form, the new form admits nothing the old did not, and of the 277,058 distinct texts of
  the new form that `Instant.parse` does not read the cast reads none. Evidence:
  `.local/storage-ports/evidence/chronicle-start-time-domain/integrator-a2/`. The Chronicle runners on
  `dfd5d4f5` are running (background task; the result is recorded below when it ends).
- 2026-12-02 02:59 UTC: **S2-MD ended at its review limit** (three rounds, the third a valid "revise"; tip
  `427f7497`, not merged). Round 3's blocker B6: the inventory missed that `RootLease.run`
  (`manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala`) runs its body inside the lease's
  monitor and the directory's, that one lease serves the process, and that every unit of every port and file
  work outside units run inside it: one unit body at a time in a process today. The design kept the lease
  around a unit's work on ClickHouse and still counted on read units together ("eight at a time", Q-M3 (a)), on
  a chunk rate that needs no unit reading, and on reads that wait for no writer. No loss or deadlock was
  constructed: it is more exclusion, not less; what fails is the read path that the verdict and S2-PM rest on.
  The integrator confirmed the monitor by reading (`RootLease.run` is `synchronized` and the directory's
  `lease()` wraps the body in `synchronized { checked(); body() }`). Two advisories: A7 (slice rows S2-M2,
  S2-M3, S2-M6) and A8 (from the selection slice on a root can be bound by both stores without the tool, and
  the left store's cleaner then removes every tree). The first author's context was spent (79%); its agent is
  closed. **S2-MD-2 started** in the same worktree and on the same branch with a new author: agent
  `62fd3db9-76f3-4db1-a404-dbd0efcd08a3`, task run `86e574f4-f33e-4153-9a8f-ab14014e5d98`; it verifies B6,
  re-reads the inventory for anything else that orders work, decides what a unit on ClickHouse holds of the
  monitor (an owner question if it changes root safety's mechanism or PostgreSQL's behaviour), carries it
  through, applies A7 and A8, and adds the owner question on Manure's double reconciliation that S2-AP2's
  follow-up found. Manure's owner questions (Q-M1 to Q-M8 and the new ones) are put to the owner after its
  review passes.
- 2026-12-02 03:00 UTC: **B2 started** on `dfd5d4f5` (Blabber's five remaining PostgreSQL pieces behind one
  `BlabberStorage`, by the design's section 1.2; the identities' guarantee built as PostgreSQL gives it today,
  whatever Q294 decides): branch `agent/blabber-storage-composition`, worktree
  `.worktrees/wt-ponygirls-blabber-storage-composition`, agent `9eff981c-caec-46eb-abae-4fed59974195`, task run
  `506e8022-4a5d-430b-9b7a-145ddd359a35`. Its brief is kept in
  `.local/storage-ports/briefs/b2-blabber-storage-composition.md`. R1 (the retrieval port's `purgeAll` and a
  query's id prefixes) is next when the session has agent capacity; it must design within the request's
  1,000-field limit that X2b enforces.
- 2026-12-02 03:17 UTC: **H7 merged** (Q287; tip `d1680cd5`, one test case, +6/−3; approved in one round;
  `Test/compile` passed on the merge `67f414a3`). The mechanism is confirmed: at the assertion of "A3 parallel"
  (line 235) the case failed 40 of 40 runs with the trigger's loop forced (2 ms sleeps, an 8 ms count between)
  and 0 of 60 after the correction; 13 of 40 and 0 of 20 with the forcing first suggested; unforced 4 of 225 and
  0 of 40. Each recorded failing sample: the wait ended on a sample that saw two, the assertion's sample 2 to
  8.6 ms later saw 0 or 1 of 2 with the missing backends `active` and no wait event. Mutations of the corrected
  case (range B not held; a gate of one permit) fail 5 of 5. **Still open, with the owner as Q292:** the helper
  `awaitServer` has the same defect (forced 20 of 20 at line 81 for each of its two exposed callers; unforced 4
  of 449 runs of "A3 parallel", two of them on the corrected commit). A tested patch is kept at
  `.local/storage-ports/evidence/chronicle-a3-parallel-sample/diffs/await-server.patch` (forced 20 of 20 pass
  each; a mutation fails 3 of 3) and is applied by a follow-up of the same agent (`b4369893-…`, kept open, with
  its worktree) once Q292 is answered. So "A3 parallel" can still fail under load at line 81, and the 55P03
  case too: known, recorded, not re-run. The author listed 18 places in Chronicle and 2 in `shared` that assert
  a second sample of a steady state (mostly lock waits): no defect (`same-shape.txt`).
- 2026-12-02 03:18 UTC: **R1 started** on `67f414a3` (the shared retrieval port for an index of one source a
  message: `purgeAll`, and a query's id prefixes as a hint that is never a filter, within the request's 1,000
  fields; measurements at 100,000 sources): branch `agent/retrieval-purge-all-and-scope`, worktree
  `.worktrees/wt-ponygirls-retrieval-purge-all-and-scope`, agent `e9929659-6db7-447a-a712-473b908ae844`, task
  run `6b7d3ea3-1b4e-473e-a0f0-139164f87142`; brief kept in
  `.local/storage-ports/briefs/r1-retrieval-purge-all-and-scope.md`.
- 2026-12-02 03:05 UTC: **the Chronicle runners passed on `dfd5d4f5`** (a clean detached worktree; load 58 to
  65): `test-fast.sh` exit 0 in 128 s; `test-postgres.sh` exit 0 in 312 s, `StartTimeDomainCheckTest` 3 of 3
  with the two planted texts. Counted from the logs: `test-fast` 78 suites / 876 cases, `test-postgres` 224
  suites / 2,275 cases, none failed or ignored (F8c's tip had 2,274 and F6a-2 added one). Logs:
  `.local/storage-ports/evidence/chronicle-start-time-domain/integrator-a2/run-dfd5d4f5/`.
- 2026-12-02 03:47 UTC: **S2-M-merge delivered `039b0a58` and its gate ended blocked by a defect of the gate's
  own check**, not of the candidate: the `clean` check compared the plan document against a fixed commit, so the
  integrator's Log, which arrived with the merges of the integration branch that the task orders, counted as an
  edit. With the merge base (`78511bc2`) the plan is not in the diff (checked by the integrator). The reviewer
  reviewed the content all the same and found no blocker. **The review is retried on the same candidate with
  the corrected check** (`manage_gate retry_review`; task run `2b4a1b7c-627e-48ac-8149-03f1011365d1` of agent
  `d01a2508-…`). What the slice reports: the one conflict keeps S2-H4's page body with S2-M's refusal first in
  the first page's unit, so a start sends 5 + 5p statements (20 for 3 unchanged pages, was 19; S2-H4's
  statement-count case and the README follow); a new case for import-then-start (a start refused mid-import by
  two statements; a start cut at its second page leaves 32 projected; the next projects the other 38); the three
  advisories of S2-M's review (an identities case; a read-back that finds the target written fails
  `stage=verify code=target-changed`, was `source-changed`; README figures); `AccountTransferSupport.Ports`
  adapted to S2-AP2; both PostgreSQL trace probes byte-identical (routes 324 lines, `Main` 247). Measured once
  through `Main` at 3,000 items and 4,300 writes (load 31 to 86): `migrate-store` 139.6 s, the first `serve`
  until ready 77.9 s (26 ms an item), the next start 3.9 s. Suites: shared 74 / 756, accounts-clickhouse 13 /
  193, Haystack 71 / 1,079, ClickHouse 26 / 341, both stores 2 / 11. Found and not changed: the import looks up
  each record by a statement of its own (`ReadView.getAll` could take a piece at once); the account library's
  own transfer suites do not run under the derivations guard.
- Lesson for gates: a scope check compares with `git merge-base HEAD agent/storage-ports-2`, never with a fixed
  commit, whenever the task tells the writer to merge the integration branch in.
- 2026-12-02 03:55 UTC: **S2-MD-2 approved** (round 4 of Manure's design by the new author; tip `ceaa6867`, ten
  commits after `427f7497`; one round; not merged yet). B6 is verified in code and worked through: inside the
  root lease's monitor today are every callback of the service's transactions (all units of `Metadata` and
  `SearchStore`, the worker's, `reproject`, the binding's), file work between units, and in memory
  `MemoryStore.unit`; not inside are `migrate` and the root commands' units; a waiting unit waits at the monitor
  holding a connection. Recommended and put as the reworked Q-M3: the lease gets a kind, exclusive on PostgreSQL
  and in memory and shared on ClickHouse with `close` alone (new slice S2-ML in `ConfinedDirectory.scala`, with
  `manure-portable-root` on demand). Experiments 04 and 05, one run each: 8 readers of file-request units 32/s
  (246 ms each) with the monitor around `work` against 233/s (33 ms) with the lease shared; a chunk's unit beside
  them 3.2/s against 12.3/s (14.5/s alone); a 3.5 s read stalls every unit for 3.5 s against none; on PostgreSQL
  a body's statements hold the monitor 0.4 to 0.8 ms. A7 and A8 applied (a first adoption is refused
  `root-bound-elsewhere` while the other section's store binds the root); Q-M9 added (the double reconciliation
  of a declared sign-in, verified in `Accounts.signIn`). **Its review left seven advisories (A9 to A15)** that
  touch what the owner's tables say: experiment 04 has no gate, so its "beside" figures hold only for reads
  without the gate (file requests and chunks alternate); the shared kind still validates inside the directory's
  monitor, so an entry waits for a whole directory operation, and the cleaner's pass compares in the square of
  the artifacts; a body may enter the lease again while a `close` waits; costs of options not recommended; a
  case that replaces the root inside `work`; slice rows; a root bound by both stores through an earlier build's
  start. **S2-MD-3 started** for them, same agent `62fd3db9-…`, task run
  `69c0718b-ffa0-4cc3-b0d1-6cb536a32868`. Manure's questions are put to the owner after it passes; the design
  is merged then.
- 2026-12-02 03:58 UTC: **F6c merged** (Q288; tip `3024070f`, approved in one round; `Test/compile` passed on
  the merge `e25d3e06`). Failing first on the base: both contract cases fail the store at `open` on PostgreSQL
  (22P05) and the route answers 500 `unavailable` where ingest answers 200; in memory the binding case ended
  `conflict`. The correction: `Uploads.stored` reuses ingest's `SnapshotProjection` unchanged (each U+0000 of
  title, project, the three git fields, producer, model and tags becomes six characters: exactly the strings
  the declaration check passes with one); both stores keep and bind that form; no migration. A row written in
  the earlier form compares, takes its part, commits and answers its receipt. An upload and an ingest of the
  same session read as equal metadata on both stores. PostgreSQL: the 108-step trace is byte-identical; with a
  U+0000 only parameters 9 and 10 of `INSERT INTO ch_uploads` differ. Seven new cases, none changed. Runs on the
  tip: `test-fast` 78 suites / 880 cases, `test-postgres` 224 / 2,284. The review's one advisory is applied by
  an integrator commit (`5a714a4e`, README only): a collector does not retry such an open without end; it
  retries `maxAttempts` times (8) and then stops the upload, which blocks its source until `chronicle-collector
  --retry` (checked in `chronicle/collector/src/spool.ts:345-347, 394-397` and its README). **The integrator's
  description to the owner in Q288 ("retried without end") was wrong in that respect**; the decision's direction
  does not depend on it. Found and not changed: the two entry paths now differ in one comparison: an upload
  binds its intent in the stored form (a declaration with a U+0000 and one with the six literal characters are
  one intent, as Q288's option says), while `/api/ingest` binds a request id to the request as sent and answers
  `conflict` for the pair; one rule for both would be the digest of the declaration as sent (the owner's, not
  asked: no collector produces such a pair).
- 2026-12-02 03:57 UTC: **C1 started** on `5a714a4e` (U0's slice: the seven characterisation cases against
  today's code, `AccountSql.initialize` in the first phase of a start, the read-only check script of U0's 4.6
  with amendments A1 and A3 in the form of F8c's script): branch `agent/chronicle-accounts-characterisation`,
  worktree `.worktrees/wt-ponygirls-chronicle-accounts-characterisation`, agent
  `cdccd19a-4ae8-424c-8d78-aa73529d599a`, task run `3f6ebea7-ef39-4672-baa3-44032b31ae7a`; brief kept in
  `.local/storage-ports/briefs/c1-chronicle-accounts-characterisation.md`. L1 follows G4 (the same library
  files).
- 2026-12-02 04:08 UTC: **X2b merged** (tip `ae3c7bc1`, approved in one round; only `shared/clickhouse-runtime/`;
  `Test/compile` passed on the merge `8eecd94c`). Every statement is checked in `ClickHouseClient.send`; beyond
  a limit it is refused with an argument error that names the limit, nothing is sent, and the unit goes on.
  Found on 26.10.4.207: a request takes 1,000 fields (`http_max_fields`), a field name 4,096 bytes, a field
  value 131,072 bytes encoded, a request line 1,048,576 bytes, a statement's text 262,144 bytes
  (`max_query_size`), rows beside a read 1 GiB; the first four are read from the server's default profile
  before any setting and cannot be sent with a statement. `getAll` keeps 256 keys and 64 ranges
  (`ReadLimits.LargestCallFields` = 808, counted on the built request). A `within` is at most the client's wait
  less 1 s (`StatementLimits.AnswerMargin`). The settings scan, 1,692 settings at 2,930 values against 14
  shapes (8 new, the reads that find nothing among them), 40,985 statements: only `filter`, already known; a
  control run with the two aggregate settings unpinned finds both. 21 new `ProfileSuite` cases. Two base cases
  changed (`UnitMachineSuite`: `ReadLimits(256, 64, 262144, …)` is `(256, 64, …)` and eleven long keys once
  refused are sent; an engine whose client waits 5 s took a `within` of 5 s and takes 4 s). 21 requests
  byte-identical to `a0823f7b`. Suites: engine 14 / 273, accounts 10 / 184, retrieval 13 / 93, Haystack's
  ClickHouse 21 / 311. Designs to amend: the storage design (the request limits and that the pinning rule
  cannot reach the four line limits, 5; the scan, experiment 21; the margin, 5.5); the Chronicle design's 7
  (the bounds of `getAll` and of an adapter's statement).
- 2026-12-02 04:10 UTC: **X2c started** (the first two advisories of X2b's review) as a new task of the same
  agent `d067d2fd-…`, task run `fd99dea5-b81c-40c5-afd2-366f239e2b70`, same worktree and branch: (1) a row
  whose JSON line exceeds 512 MiB is refused 400/117 at every attempt, the commit stays in doubt and the writer
  resends the block until the engine closes with no writing unit after it: bound a row's JSON form where it is
  built, decide whether `input_format_json_max_object_size` travels with the statements that carry rows, and
  list the answers to a commit that are taken as in doubt although they can never succeed (input for a decision
  about the protocol, not changed here); (2) `put`, `delete` and the other writers refuse a kind or key that no
  read can name (over 131,072 travelling bytes).
- 2026-12-02 04:06 UTC: C1's author asked whether the check script gets the design's list mode; answered yes
  (the design's 4.6 says so outright: `chronicle/scripts/check-shared-credentials.sql`, counts by default, an
  opt-in `mode=list` that prints the ids of the token rows that cannot be carried and nothing else of them).
- 2026-12-02 04:40 UTC: **S2-M with S2-M-merge is merged** (Haystack's migration tool, the plan's step 4 for
  Haystack; tip `039b0a58`; the retried review approved it in one round; merge `2eb60af6`). On the merge, on a
  clean detached worktree (load 23 to 93): `Test/compile` passed; Haystack `jvm` 71 suites / 1,079 cases,
  `clickhouse` 26 / 341 (642 s), `both-stores` 2 / 11; none failed or ignored (logs in
  `.local/storage-ports/evidence/haystack-migrate-store-merge/integration-2eb60af6/`). The review's one
  advisory is about the record: the two PostgreSQL trace probes are byte-identical between the merged tree
  `486d33bc` and the integration commit `64badf17` (not "the integration head"; the later merges changed nothing
  under the PostgreSQL main sources and reused the seven check outputs). Left: S2-M2 (the migration as a unit of
  the modules, a heap bound option, a VM check of the cut-over); the import's one statement a record
  (`ReadView.getAll` could take a piece at once); the account library's own transfer suites under the
  derivations guard.
- 2026-12-02 04:41 UTC: **G4 approved** (Q280; tip `79726c94`, one round), trial-merged at `c0f92d5c`
  (`Test/compile` passed); the shared account suites, Haystack's both-stores lane and Manure's runner are run on
  that merge before it is fast-forwarded (background task). A: failing first on `a045b581` on all three stores
  ("a refused issue left a token row", "a refused revocation revoked the token"); `issue` and `revoke` read the
  configuration inside their transaction; the siblings were examined by the same forcing (imperative sign-in,
  sign-up, recovery, e-mail change and the indexing choice already decide inside; sign-out and the account read
  read before the unit and their reply and rows agree). PostgreSQL: suite traces byte-identical (19,953 lines);
  56 of 58 operations identical; a refused issue sends 8 statements where it sent 17 (no INSERT), a refused
  revocation 8 where 18. B: the operations that derive for a signed-in caller are the password change (proof
  and hash), the second factor's secret replacement, `SetAdmin`, `IssueReset` and the indexing override; a
  second bound in `CredentialGate` (`signedIn`): 2 at once, 16 waiting in order, then the existing 503 with
  `Retry-After`; it brackets one derivation, holds no unit, connection or lock, and is built in
  `CredentialGate.resource`, so no service's wiring changed; the indexing override moved from the sign-in gate
  to it. One case changed (`ImperativeAccountApiSuite`, the saturated gate: the override beyond the queue was
  503 with 2 units entered; now a second sign-in is 503, the override 200, 4 units entered). Suites on the tip:
  shared 72 / 765, accounts-clickhouse 10 / 191, Haystack 65 / 1,051 and 21 / 318, Manure 34 / 507, Blabber 38 /
  970, Chronicle fast 78 / 876. **Its review found two residuals, both the owner's** (asked together): (A1) a
  narrower window stays: a switch published off after the unit's read (while it waits for the owner's lock,
  during its statements, or between its commit and the route's renewal, which reads the configuration again)
  still leaves a committed row behind a 401; (B1) the new gate has no share per account: one session that
  repeats, say, a second-factor replacement with its right password about 15 times a second keeps the 2 places
  and 16 waiters and has every other caller's proofs answered 503; and the README's sentence that the service's
  request limit per caller bounds that session is wrong: `AccountPlane.imperative` and `indexing` never call
  `settings.admitted` (only `authed`'s five endpoints do; checked by the integrator at `AccountPlane.scala:98-102,
  136, 157`).
- 2026-12-02 04:43 UTC: **S2-M2 started** on `2eb60af6` (Haystack's cut-over through the modules: a rendered
  configuration with both sections; the migration as a oneshot unit that only the operator starts, on NixOS and
  Home Manager, unable to run beside the server; a heap bound option for the native server; module evaluation
  cases and a NixOS VM check of the whole cut-over; nothing automated, alternatives reported for the owner):
  branch `agent/haystack-migrate-store-modules`, worktree `.worktrees/wt-ponygirls-haystack-migrate-store-modules`,
  agent `7f3b996d-bab7-49d7-a50f-0513ce437e82`, task run `8b51288c-71be-42bf-aeb2-bbdef8187b82`.
- 2026-12-02 04:44 UTC: **Q299 asked** (pending): the two residuals of G4's review, with options both, either
  or neither; recommended both (a second check of the master switch after the write with the owner's lock held;
  a share per account in the gate of signed-in callers: one derivation and one waiter an account). Built by a
  follow-up of G4's agent (`3ff35816-…`, kept open with its worktree) once answered. (Q298 is another
  session's.)
- 2026-12-02 04:56 UTC: **G4 merged** (fast-forward to the trial merge `c0f92d5c`). On that merge, on a clean
  detached worktree (load 23 to 57): shared `jvm` 74 suites / 772 cases, `accounts-clickhouse` 13 / 200,
  Haystack `both-stores` 2 / 11, Manure 34 / 507; none failed or ignored (logs in
  `.local/storage-ports/evidence/account-switch-and-gate/integration-c0f92d5c/`). The README says what the
  review found (integrator commit `0f0cf391`, README only): the window that stays after the unit's read of the
  switch, and that nothing per caller bounds a session that fills the gate of signed-in callers.
- 2026-12-02 04:58 UTC: **S2-MD merged** (Manure on the engine; tip `230947ef`; merge `5132e937`; five review
  rounds by two authors, the last two approvals). Round 5 (S2-MD-3) applied the seven advisories: experiment 04
  part D measures the gate's two sides (a writer beside 8 threads of file requests: 7.4 chunks and 60 units a
  second, 127 ms each, with the lease shared; 2.7 and 21, 363 ms, with one permit and the monitor); the shared
  kind validates without the directory's monitor; a body may enter the lease again while a `close` waits; the
  costs of the options not recommended; a case that replaces the root inside `work`; the slice rows; the
  earlier build's adoption in 7.1, 8.2 and Q-M4. Its review's three advisories are the design's section 14,
  added by the integrator (`131889ac`), with Q-M2 (a)'s cell corrected in place (its figures beside readers by
  Q-M3's answer); the citation check passes (438, 0 bad). Not verified by the design: no adapter exists; the
  shared lease and the gate's sides are not built; the experiments send the engine's statements by script; the
  cleaner's pass is untimed; Q-M9's 10 statements are inferred.
- 2026-12-02 04:58 UTC: **Manure's questions put to the owner** (pending): Q300 (Q-M3: what a unit holds of the
  root monitor and the gate; recommended: by store, the lease shared on ClickHouse), Q301 (Q-M1: the fence in
  place of the client sample; recommended), Q302 (Q-M4: the cut-over's protection of the root; recommended:
  retirement by the ledger plus the first-adoption refusal), Q303 (Q-M7: the receipt's guard; recommended: none
  in the first slice), Q304 (Q-M9: no reconciliation in the sign-in's unit without a derivation; recommended),
  Q305 (Q-M2, Q-M5, Q-M6 and Q-M8 together: accept as built and measure), Q306 (the cleaner's quadratic pass
  under the monitor, a latent defect on PostgreSQL today, checked in `ConfinedDirectory.scala:275-291`;
  recommended: correct now as a small slice). Slices of Manure's design wait: G3+ and S2-PM for Q300 and Q304
  (S2-PM's read path does not depend on Q300: it can be cut once the owner has seen the design), S2-ML for
  Q300, S2-M1 for Q301 and Q303, S2-M6 for Q302.
- 2026-12-02 05:00 UTC: **the fourth landing is being prepared**: a clean detached worktree of `455be7d1`
  (`.worktrees/wt-ponygirls-landing-455be7d1`); the VM and browser checks are pre-built one at a time at a load
  below 32 (`build-checks.sh`, output `.local/storage-ports/landing-455be7d1-1-prebuild/`, a background task of
  the session); then `land-storage-ports-2.sh` on the same worktree. If `main` or the integration head moves
  first, the landing is made of the newer head with `main` merged in.
- 2026-12-02 05:01 UTC: **L1 started** on `455be7d1` (U0's library slice: a token's scopes and managed flag and
  a session's end on three stores, `AccountRules` with standard values that reproduce today's behaviour, the
  account layout 2 on ClickHouse, the account transfer of Haystack's migration tool carrying the new fields; no
  service changes behaviour): branch `agent/account-rows-and-rules`, worktree
  `.worktrees/wt-ponygirls-account-rows-and-rules`, agent `e2db8afa-d7d8-42a6-8ae8-e5bc5737bbb1`, task run
  `c3ee36c5-41ad-4c7f-a6c5-5250d8d9a932`. The brief and the reviewer's rubric called the pruning of revoked
  tokens and the control-character rule "decisions"; they are the library's existing behaviour, which Chronicle
  takes when it moves (U0's section 3, rows 22 and 23): the author was told so and reports it with the base
  lines.
- 2026-12-02 05:15 UTC: **B2 approved** (tip `49ac5c1b`, one round; not merged: the integration branch moved
  under it). All five pieces are behind `blabber.storage.BlabberStorage` (`chat`, `background`, `accounts`,
  `declared(check)`, `declaredIds`, `index`, `migrate`), with `PostgresBlabberStorage` and `MemoryBlabberStorage`
  (main code). It differs from the design's 1.2 in five places: `PublishedAuth` (the published configuration
  made before the storage); `declared` takes the rule's check and not the rule object; `declaredIds` (the
  record read in a unit that only reads); `MemoryMonitor` (`unit`, `held`) in place of a bare monitor;
  `SharedAccountStorage.reads(connection)` as an instance member. Contracts on memory and PostgreSQL:
  `DeclaredIdsContract` 6 cases a leg (the three of `PostgresDeclaredIdsSuite` moved with their assertions),
  `ChatIdentitiesContract` 3 (the one case Q294 would restate is "what retention removed is retained no
  longer"), `StandingContract` 8; `AccountsContract`'s store-judged cases run on the product's rule on all
  three legs; `ConnectionStanding`, `SqlStanding` and the test class `MemoryStanding` are gone. PostgreSQL:
  about 172,600 statements a run, eleven suites with the same unit shapes in every pairing; the three moved
  cases give 114 units against 114 with one difference (the fixture's own `INSERT INTO rooms` is the port's
  `lockOrCreateRoom`). 17 mutations, each failing a case on its leg; with two monitors and nested units the
  concurrent case fails after 30.2 s ("a unit of the accounts and a unit of the chat wait for each other") and
  does not hang. Runs on the tip (integration `8eecd94c` merged in): Blabber 43 suites / 1,001 cases (base 38 /
  970), shared 72 / 753, accounts-clickhouse 10 / 184, Haystack 65 / 1,037, Manure 34 / 507. Found and not
  changed: `blabber.http.Standing` is a second type with the design's name; the in-memory index does not read
  indexing preferences; the in-memory route suites now install with the declared-ids rule, as `Main` does.
  **Its review's three advisories are a follow-up of the same agent** (`9eff981c-…`, task run
  `82a7f347-c661-410c-9a4e-a90e7b8ccb1c`, B2-merge): the merge with S2-M's snapshot members of
  `MemoryAccountStorage` under the composition's lock, with a case that fails on the wrong resolution; cases
  that drive `storage.index` and `storage.background` as `Main` builds them; the shared README; the trace on
  the merged tree.
- 2026-12-02 05:37 UTC: the pre-build for the fourth landing ended with every check built or reused on
  `455be7d1` (05:32 UTC): `haystack-clickhouse-vm` built in 702 s (load 31 to 51), `haystack-browser` built in
  291 s; `chronicle-browser`, the four unit-graph VM checks, `clickhouse-unit-restart-policy-vm`,
  `blabber-browser` and `account-web-browser` reused (outputs of the same derivations existed). **The landing
  run was started** on the same worktree (`land-storage-ports-2.sh`, output
  `.local/storage-ports/landing-455be7d1-1/`, a background task of the session): `scripts/verify all`, the
  restart acceptance POOL, the indexing recovery, then the fast-forward of `main` (`379535db` when started).
- 2026-12-02 05:51 UTC: **C1 merged** (U0's first Chronicle slice; tip `4dde22d9`, approved in one round;
  `Test/compile` passed on the merge `fa281591`). The seven behaviours are pinned against today's code, each
  with the line that makes it so, and all 12 product mutations were killed: a session's deletion alone advances
  the epoch (`009…sql:27`, +1 a row); an imperative sign-in ends the presented session (`Auth.scala:82`, any
  owner's session); a configured owner's token works again (`Auth.scala:239`); the master switch off deletes
  sessions (`PostgresLifecycle.scala:112`); a revoked configured token is active after a start
  (`StaticTokens.scala:50`); a non-UUID token id is `not-found` (`Auth.scala:307`); a mint counts only
  unrevoked tokens (`Auth.scala:282`). Nothing the design decided is contradicted; two findings for it: the
  accounts-off session rows were already pinned and the cookie's view was not; **the revoke route compares
  UUIDs, not texts, so an upper-case id revokes (now pinned): C2b must pass the parsed id's canonical text to
  the library, or the owner accepts canonical text only.** `AccountSql.initialize` runs in the first phase of a
  start (`PostgresLifecycle.scala:91`), before `ImperativeAccountSql.initialize`: a trace of 7 starts and 22
  account operations is the base's plus nine statements a start; `SharedAccountTablesTest` (5 cases: a new
  database, an earlier release's, a second start, a refused phase, the start lock); the base's code passed 121
  cases on a database with the tables and left them untouched. The script
  `chronicle/scripts/check-shared-credentials.sql` prints 35 counts; the predicate of amendment A3 is one CTE
  (a non-empty name, 1 to 16 distinct non-empty scopes, a creation time in the server's form, a 64-digit
  lower-case hex hash), stricter than A3 in three places so that no row passes the check and fails the copy;
  `-v mode=list` prints the ids of exactly the rows `tokens.not_carriable` counts. Runs on the tip:
  `test-fast` 78 suites / 880 cases, `test-postgres` 226 / 2,300, `chronicle-backend-full` built. Not changed:
  the library's initialiser takes a SHARE lock on the session and token tables at every start (for C2a to
  weigh). **Its review's three advisories are a follow-up of the same agent** (`cdccd19a-…`, task run
  `2fd0e2ea-e47c-432d-92dc-93504f9cb349`, C1-2): the script usable between the two moves (it refused
  everything once `ch_sessions` is no table); rows the server itself wrote through the script's test; the text
  `OperateJobs` without the right counted as not carriable until C2b decides.
- 2026-12-02 06:02 UTC: **the fourth landing: `main` `379535db` → `455be7d1`** (fast-forward by
  `land-storage-ports-2.sh`; recorded at 06:08 UTC). On a clean detached worktree of `455be7d1`:
  `scripts/verify all` exit 0 in 16 minutes (05:37 to 05:53 UTC, load 42 to 61), 69 member checks, 27 built
  and 42 reused (the VM and browser checks from the pre-build, others from earlier builds of the same
  derivations); the restart acceptance POOL 8 of 8 PASS in 465 s; the indexing recovery exit 0. Counts of the
  built suites: `chronicle-backend-full` 224 suites / 2,284 cases; `haystack-jvm` 71 / 1,093;
  `haystack-clickhouse-jvm` 26 / 348; `haystack-both-stores-jvm` 2 / 11; `haystack-native` and
  `haystack-clickhouse-native` 42 cases each; `haystack-migrate-store-native` 1; `haystack-clickhouse-
  provisioned-jvm` 5; `shared-jvm` 74 / 772; `service-auth-clickhouse-jvm` 13 / 200; `clickhouse-runtime-jvm`
  14 / 273; `retrieval-clickhouse-jvm` 13 / 93; `blabber-jvm` 38 / 970; `manure-backend` 34 / 507;
  `manure-native` 89 / 411; no failure, error or skip. Logs: `.local/storage-ports/landing-455be7d1-1/` and
  `landing-455be7d1-1-prebuild/`. **Now on `main`:** Haystack's migration tool (S2-M with S2-M-merge: the
  plan's step 4 for Haystack), G4 (Q280), X2b, F8c (Q282), F6c (Q288), H7 (Q287), the follow-ups of F6a, X2+X4
  and S2-AP2, and the designs of Blabber and Manure on the engine. Not on `main`, merged on the integration
  branch since: C1 (`fa281591`). `main` is not pushed by this session.
- 2026-12-02 06:12 UTC: **X2c merged** (tip `c2181ba6`, approved in one round; only `shared/clickhouse-runtime/`;
  `Test/compile` passed on the merge `21c84c7a`). (1) A row's JSON form is bounded where it is built
  (`UnitLimits.rowJson`, 536,870,848 bytes in production, the line as sent without the slot's digits): beyond
  it the unit is refused `unit-too-large` in `Rows.block` at the commit's first build and in `Rows.overlay` at
  a range or select with own rows; no block or read is sent, and the next unit commits (without the bound: 81
  blocks, `outcome-unknown`, no next unit). `input_format_json_max_object_size` now travels with the block, the
  void header and the reads that carry a unit's own rows (a `ProfileSuite` case fails without it); a staged
  insert neither carries it nor is bounded and fails definitely. (2) `put`, `delete` (in a scope too) and
  `Staging.open` (namespace and source) refuse a kind or key that travels in more than 131,072 bytes, with the
  read's measure and limit name; 14,563 characters always fit. Three cases changed (the commit's field list and
  the own-rows statement's settings gain the setting; the put of a 131,073-byte key is refused). Of 21 compared
  requests 17 are byte-identical to `a0823f7b` and four gain one field (the two own-row ranges, the own-row
  select, the block). Suites: engine 14 / 279, accounts 13 / 200, retrieval 13 / 93, Haystack's ClickHouse 26 /
  348. The review's first two advisories are applied by an integrator commit (`4ca41490`, README and Scaladoc:
  a commit's request has 48 fields, counted; the room above a row's bound is for the slot's digits, and the "two
  bytes" the probe reported were its own slot gaining a digit). The third is with R1's author to report on, for
  a question to the owner: a retrieval source id of about 98,000 bytes that the port admits ends in the engine's
  bare argument error instead of the port's `invalid`. Adapters' distance from the key bound: accounts, user ids
  of at most 128 characters and digests; Haystack, two components of at most 1,024 bytes each.
  **For a decision about the commit protocol, not changed** (to go to the owner with X3, which rewrites the
  writer's loop, and into "Before production use of ClickHouse"): a commit that the server refuses the same way
  at every attempt is taken as in doubt and sent again until the engine closes, with no writing unit after it;
  produced: 403/497 (INSERT revoked), 500/241 (memory limit), 500/469 (a foreign constraint), 404/60 (the table
  renamed); 400/117 (a row over the JSON limit) is now bounded before sending. Designs to amend: the storage
  design's 2.1 (the row bound), 5.2 (refusal before sending; which answers to a commit are definite), 11 e (the
  setting); the Chronicle design (the key bound applies at write). X1a's rows and keys must pass these bounds
  when it merges.
- 2026-12-02 06:19 UTC: **S2-PC1 started** on `4ca41490` (Chronicle's existing ports reworded for a second
  store: the sentences C1 to C9 of the Chronicle design's 2.6; `chronicle.StorageFailure` unified with
  `ponygirls.storage.StorageFailure`; what the worker, the maintenance pass, the start and each route do for
  each class, held by contract cases through a failing store on the in-memory and PostgreSQL legs; PostgreSQL's
  statements and replies unchanged): branch `agent/chronicle-ports-second-store`, worktree
  `.worktrees/wt-ponygirls-chronicle-ports-second-store`, agent `4fe46e8f-ae91-408b-8549-457c4999c0b0`, task run
  `9319e899-b943-4e07-b7e4-aa7f084c6f4c`. The design's slice plan says it needs nothing and that the adapters
  (A0 and onwards) do not wait for X1 or X3: it is the head of Chronicle's adapter chain, the longest of the
  remaining work. A reply that Chronicle's contract lacks stops the slice for the owner.
- 2026-12-02 06:35 UTC: **C1-2 merged** (tip `7e62a2a8`, approved in one round; the script, its test and
  `operations.md` only; merge `d0d46aa0`). The check script is usable between the two moves: when
  `ch_sessions` is the view the session move leaves, `sessions.moved|1` replaces the seven session lines and
  the rest is counted and listed (the refusal case now uses another view; a new case "sessions moved, tokens
  not"). A new case runs rows the server itself wrote (a sign-in, mints of both planes, one revoked and one
  with `OperateJobs`, two configured tokens): none is counted as not carriable. A row whose scopes hold the text
  `OperateJobs` is not carriable, with the right or without, under `tokens.not_carriable.operate_jobs_text`.
  Runs on the tip: `test-fast` 78 suites / 880 cases, `test-postgres` 226 / 2,303. The review's one advisory
  (the refusal in the moved state is unpinned) and the notes for the later slices are U0's new section 12
  (integrator commit): C2a re-runs the moved case against its real migration, adds that refusal case and
  measures the initialiser's SHARE lock; C2b refuses a stored `OperateJobs` text and passes the parsed id's
  canonical text at revocation.
- 2026-12-02 06:39 UTC: **two items of "Before production use of ClickHouse" started.**
  **X5, a power-loss test of the commit protocol** (an on-demand acceptance: a mechanism that drops what was
  written and not made durable, chosen and characterised by the slice, with a negative control first: the fsync
  settings forced off must lose acknowledged units; then cuts at random and chosen moments, a restart, and the
  engine's guarantees checked; a loss is reported and not fixed): branch `agent/engine-power-loss`, worktree
  `.worktrees/wt-ponygirls-engine-power-loss`, agent `93baa38d-4b84-4597-866d-70c3e783a34a`, task run
  `e15acee5-ede3-4c21-b09b-a5105a37f150`. Host facts checked by the integrator: `/dev/fuse` is
  world-accessible, `fusermount3` is installed, unprivileged user namespaces are on, no `/dev/kvm`, no root.
  **An independent review of the commit protocol by another model** (read-only; `openai-codex/gpt-6.2-sol`,
  through the session's configured provider, so that the review is not by the model family that wrote and
  reviewed the engine): agent `ba000119-4ceb-488d-bca5-4d8929291256`, task run
  `c0faf38b-b249-4f60-9625-1861323457fb`; it reads the design, the README and the engine's code on `main`
  (`455be7d1`) and reports counterexamples or what withstood each attack. Its report is kept in
  `.local/storage-ports/evidence/commit-protocol-review/` when it ends; findings are verified by the
  integrator before anything is asked or changed.
- 2026-12-02 06:46 UTC: **the independent review of the commit protocol ended: "No. I would not use this as the
  system of record for production data"** (recorded at 06:52 UTC; the reviewer read `main` at `455be7d1` and ran
  nothing; its report verbatim and the integrator's assessment:
  `.local/storage-ports/evidence/commit-protocol-review/`). Nine findings; they are hypotheses until
  reproduced. Confirmed by the integrator's reading of the code: **F1** `close()` writes the void header with a
  fresh stamp and without reading the head (`Units.scala`), a writer that meets a used-up token takes the next
  slot with the same `prev`, and `Chain.check` breaks on a header in such a gap: with a ghost token at slot k,
  a second writer alive and cut off with an attempt in doubt at k while others commit 100,000 blocks (over an
  hour at this engine's rates), the void lands at k and no fresh writer can open the store; the owner's rule of
  one writing process (Q279) excludes the second writer, and nothing enforces that rule against a zombie.
  **F2** `not_stale` is a lower bound against the wall clock only, so the same eviction with a clock step back of
  over an hour admits a stale block. **F4** the tables are made by `CREATE TABLE IF NOT EXISTS` and an existing
  table is not verified (a zero window lets two writers at one head both land). Plausible, not yet read through:
  F5 (`record` takes a stage of another engine), F6 (durability at a power cut: the tables sync inserted parts
  and nothing for merged ones), F8 (unbounded waits at `open`/`close` and in the restart exit), F9 (reads from
  a unit's own rows do not check the snapshot deadline). Known to the design: F3 (the lease is checked before
  publication). F7 is about X1a's rule under a clock step forward and back: passed to X1a's author as a note.
  The review also lists what withstood its attacks (lost updates, write skew and phantoms with a live token;
  single-block atomicity; cut connections; a retry racing its original; process crashes; staged-insert
  failures; the writer queue and answer correlation; ordinary merges).
  **X6 started** on `86bb2894` (reproduce each finding as a failing case, then correct F1 by writing a void
  only while the slot is the one after the head, F4 by verifying the tables at `open`, F5, F8, F9; prepare
  options for the owner on a bound for resolving a commit in doubt and on the wall clock): branch
  `agent/engine-protocol-hardening`, worktree `.worktrees/wt-ponygirls-engine-protocol-hardening`, agent
  `4338f4fb-a892-4502-8570-9f8129a0e867`, task run `bb9c4faa-3b42-4df8-9fce-50a0ce0ed849`; **its gate is a
  panel of two reviewers, one of each model family** (`claude-fable-5-2` and `gpt-6.2-sol`), both of which must
  approve. F6's hypothesis (merged and mutated parts) was given to X5's author. X3 (group commit) starts only
  after X6 and X1a are merged: all three change the writer's core. The adapters' work goes on meanwhile: the
  findings change nothing of the ports.
- 2026-12-02 07:30 UTC: **B2 with B2-merge is merged** (tip `208e9470`, approved in one round; merge
  `d5802c65`; recorded at 07:32 UTC): **step 1 is complete for Blabber**: its PostgreSQL pieces are behind one
  `BlabberStorage`, and `blabber.auth`, `blabber.retrieval` and `blabber.application` name no `java.sql` type.
  B2-merge resolved `MemoryAccountStorage.scala` by hand: `exported` and `holdsNothing` read under
  `monitor.unit`, `imported` is the private `unit`; two cases of `MemoryToMemoryAccountTransferSuite` hold a
  unit open by latches and fail when the three members are put back under `synchronized(this)`.
  `BlabberStorageContract` (five cases) drives `storage.chat`, `storage.background` and a worker over
  `storage.index` as `Main` builds them (PostgreSQL: `index` exists exactly with an embedding profile; with
  the one request connection held, the worker and retention go on and a further request is refused
  `admission-full`); five mutations fail. The shared README shows Blabber's wiring through `BlabberStorage`;
  the record of ports has 9.10 and 9.11. PostgreSQL's trace on the merged tree: the same unit shapes in every
  pairing; G4 and S2-M changed nothing in Blabber's statements. `scripts/verify blabber` passed on `3f34a5bc`
  (built: `blabber`, `blabber-contract-native` 140 cases, `blabber-hm-server`, `blabber-native` 8,
  `blabber-jvm` 45 suites / 1,006 cases, `shared-jvm` 74 / 778). The review's one advisory (no case reaches the
  refusal inside `imported`) was given to L1's author, who works in those files.
- 2026-12-02 07:32 UTC: **S2-PB3 started** on `d5802c65` (Blabber's ports as the adapter needs them: the
  acknowledgement's reach decided in the answer's state, `indexSources`, the failure contract's arrangement,
  the row checks as one object; not the identities' sentence, which waits for Q294): branch
  `agent/blabber-ports-second-store-3`, worktree `.worktrees/wt-ponygirls-blabber-ports-second-store-3`, agent
  `2a4693f4-93ef-47f2-9aec-83bfcb703106`, task run `b9fb9089-7bd6-46c9-93c5-0c0b45e25f79`. After it, and with
  Q297 answered, S2-B1 (Blabber's storage skeleton on the engine).
- 2026-12-02 07:51 UTC: **S2-M2 approved, not merged** (Haystack's cut-over through the modules; tip
  `4402105a`, one round; recorded at 07:52 UTC). `migrateStore.enable` adds a oneshot
  `haystack-migrate-store.service` (the service's user, the server's file, both stores' credentials, wanted by
  no target, `restartIfChanged = false`), kept from the server by refusal both ways (`AssertPathExists=!` on
  the other unit's runtime directory; `Conflicts=` was rejected because a mistaken start would stop the
  server). `maxHeapMb` (null by default: today's command line) renders `-Xmx` before `serve` and
  `migrate-store`; measured natively at 3,000 items: the migration completes down to 32 MB (peak resident 55 to
  95 MB); a server under 16 searches needs 128 MB (96 MB: one run in two ended; 64 MB: `OutOfMemoryError`).
  Checks: evaluation cases with 19 mutations; `haystack-migrate-store-vm` (the whole cut-over under emulation
  in 6 min 58 s, the completing run 17 s) and `hm-haystack-migrate-store-unit-graph-vm`; `scripts/verify
  haystack` passed at `486285e9` (13 built, 8 reused). **Its review found a gap in the interlock** (the refusal
  is open while the server waits for an automatic restart: writes then made on PostgreSQL during or after the
  run are lost at the cut-over) and two smaller items (the early step 3 not shown; a client wait of 180 s where
  the sibling waits 90 s): **S2-M2-2 started** for them, same agent `7f3b996d-…`, task run
  `2508e9ad-ee4b-4d85-97b4-c803a75a3d05`; the slice is merged after it. Found by the author, for the owner
  (asked when the follow-up has the facts): nothing holds the server stopped between a completed run and the
  generation with `storage = "clickhouse"`; a boot or an activation starts it on PostgreSQL again and what is
  written then is lost at step 3. Also found: the executable refuses a heap above 32 GB although the README
  says 80% of memory.
- 2026-12-02 07:42 UTC: **R1 approved** (tip `5cb5d938`, one round), trial-merged at `abc33ce2`
  (`Test/compile` passed); Blabber's runner and the shared `jvm` and `retrieval-clickhouse` runners are run on
  that merge before it is fast-forwarded (background task). `purgeAll(ids)`: what the purges one after another
  delete and nothing else; on ClickHouse 20 neighbours cost an opening read, 4 ranges, the block and its
  read-back; 256 neighbours 7 statements and a median of 92 ms where 256 purges are 1,027 statements and 9.6 s
  (an index without a profile). The hint is `RetrievalQuery.under: Option[IdPrefixes]` (1 to 512 prefixes):
  with a true hint the answer is the unhinted one on every store; `visible` ignores it; memory and PostgreSQL
  ignore it entirely; ClickHouse declares its tables under the prefixes (128 a table, at most 512 terms and
  131,072 bytes a statement; otherwise the unhinted statement), always one statement of at most about 600 of
  the 1,000 fields. **Measured at 100,000 sources in 1,024 rooms (lexical, load 22 to 64, medians): a member
  of 3 rooms 161 ms without and 76 ms with the hint; of 128 rooms 262 and 215 ms; of 256 rooms 781 and 779 ms;
  of 512 rooms 2,008 and 2,115 ms. The hint halves few-room queries and buys nothing from about 256 rooms on; a
  member of 512 rooms waits 2 s either way, because the cost grows with the scope: Blabber's search slice must
  know this.** The unhinted namespace costs 0.16 s, not "of the order of a second" as Blabber's design said.
  PostgreSQL: a fixed probe sends the same 345 statements; `purgeAll` sends `purge`'s; Haystack's suites pass
  unchanged on three stores; nine mutations fail. Suites on its tip's code: shared 74 / 783,
  retrieval-clickhouse 15 / 103, Haystack 71 / 1,093 and 26 / 348, Manure 34 / 507. **Over-long source ids**
  (for a question to the owner): the longest today are Manure's 32 bytes, Blabber's 69 and Haystack's 4,609
  (two components of 256 three-byte characters, percent-encoded; 513 for ASCII); PostgreSQL keeps an id only
  while its index entry stays under 2,704 bytes after compression (on an owned server a 2,010-byte
  incompressible id was kept and 2,100 refused with SQLSTATE 54000; Haystack's longest is kept only because it
  compresses); ClickHouse refuses from about 98,000 bytes with the engine's argument error; proposed bound at
  the port: 1,024 UTF-8 bytes (`invalid`), or 8,192 if Haystack's contract must stand.
- 2026-12-02 08:00 UTC: **R1 merged** (fast-forward to the trial merge `abc33ce2`; recorded at 08:03 UTC). On
  that merge, on a clean detached worktree (load 40 to 73): Blabber's runner 45 suites / 1,006 cases, shared
  `jvm` 74 / 789, `retrieval-clickhouse` 15 / 103; none failed or ignored (logs in
  `.local/storage-ports/evidence/retrieval-purge-all-and-scope/integration-abc33ce2/`). Two of the review's
  advisories are applied by an integrator commit (`ce7143a9`, README: a range of `purgeAll`'s accepted rows is
  1,000 rows whatever they weigh, about 75 MB with accepts near 1,024 vectors, beyond the answer bound, where
  `purge` of each id is answered; the purge timing is of an index without a profile); what R1 measured is
  Blabber's design's new section 14 (binding on S2-B3, S2-B5 and retention). The third advisory (the complete
  runs were not on the final commit) is answered by the runs above. **Q307 asked** (pending): a bound on a
  source's id at the retrieval port (recommended: 8,192 bytes, which refuses nothing a service admits today).
- 2026-12-02 08:00 UTC: **X1a ended at its gate's round limit** (three rounds; tip `54535ed0`, not merged):
  one blocker and seven advisories. The blocker is a security question about the grant decided in Q278: the
  writer showed that the server refuses (403/497) a delete of the user's own table whose condition reads
  another key's data, in 56 statements on the owned server and 48 in the provider's sandbox check, at the
  default of `validate_mutation_query`; the key's user can set that to 0, which switches the server's
  validation of a delete off, and by the reviewer's reading of the server's source the rewrite would then
  evaluate the condition with the server's own access (another key's database, `system.users`, a file or a
  URL through a table function). Not run. **X1a-3 started** (same agent `eea1db9c-…`, task run
  `aebee259-10dc-4592-80a6-981e11c1c55d`): that experiment first, as the key's user, in the sandbox check
  too; if the server takes any such statement the writer stops and **the grant is not delivered as it is: the
  owner is asked again about Q278** with what the user could learn. Then, as its context allows: what
  `ALTER DELETE` also allows in the user's own database (DETACH/ATTACH, REPLACE and MOVE PARTITION: rows could
  enter `control` without its CHECK constraints or deduplication), the statement comparison on the final
  commit, and the stalled writer's false `store-fault`. Answered by the author on the independent review's
  finding 7: the engine as built refuses no read because its head is below the recorded floor, so a clock step
  forward and back around a pass can make a reader answer "absent" for a live row, and can let `record` accept
  a stage whose rows a pass removed; both are stated in the README under "What remains believed"; a lower
  bound in each read would change every read's request. Left for a follow-up by another agent on the merged
  core: a kill while a delete is unfinished and at a staged table's delete; whether a slot's token comes free
  once the emptied part has left the disk (by the reviewer's reading of the server's source it does, some
  minutes after a pass: then only X6's rule keeps a void header out of a collected slot); `scripts/verify all`.
  **For the owner, with X1b** (not asked yet): an engine from before collection is not refused on a collected
  store; refusing at start needs the service's layout row raised. Design amendments from X1a (to the Chronicle
  design's section 3): deletes name what goes by `IN` with their own `SETTINGS` (the `NOT IN` form left
  100,686 of 200,000 live rows under a profile that cuts a set short); a pass waits by `system.mutations`,
  counts again after each delete, and bounds deletes by hash buckets; stage ids without a clock are never
  collected; the user also sees `system` with the one table `mutations`; the floor rule assumes a clock that
  does not step.
- 2026-12-02 08:11 UTC: **A0 started** on `f8e6ac43` (Chronicle's storage on the engine, the skeleton: the
  package `chronicle.storage.clickhouse`, all row kinds and key layouts declared in one place, the layout row,
  the codec of rows, `ArchiveLifecycle`'s first phase and `AccessEpochs`, the fixture's third leg on an owned
  server, a ClickHouse lane and the check `chronicle-clickhouse-jvm` in the verify sets; nothing wired):
  branch `agent/chronicle-clickhouse-skeleton`, worktree `.worktrees/wt-ponygirls-chronicle-clickhouse-skeleton`,
  agent `2126c086-0c8c-4780-aa9f-f072496ae65c`, task run `54e4ab58-5406-4bc2-9d5b-ed6e46f68896`. The Chronicle
  design says A0 can run beside S2-PC1; it is written against the ports as they are and adapts the failure
  type when S2-PC1 lands. Chronicle's adapter chain (A0 to A7) is the longest remaining path.
- 2026-12-02 09:09 UTC: **X6, first review round (both model families): the head check does not close F1 by
  itself.** The second reviewer's schedule: writer A enters the close on a read that shows its slot k as the
  head's successor and sends the void; the void is held in transit; B skips k (a ghost token), commits k+1
  and goes on until k's token has left the window; the void is released before its own stamp is stale and
  lands in k. The author reproduces it with a window of three. **Integrator's direction** (in answer to the
  author's question): keep the head check and name the result exactly: before, a void was sent with a fresh
  stamp in every round whatever the head, so its exposure was unbounded; now it lives no longer than the
  table's `not_stale` bound after a read that showed its slot to be the head's successor, which is an ordinary
  block's exposure: **F1 is reduced to the protocol's base assumption (the design's I2: a token outlives every
  attempt that can still arrive)** and not closed beyond it. The slice states that assumption as a relation
  between named constants with production's numbers (the window of 100,000 against the blocks that can be
  committed within a block's life at the engine's highest rate), enforces the two sides the engine controls
  (the table's bound and window verified at `open`; the `require` at creation), keeps the reviewer's schedule
  as a case that shows the relation is necessary, and puts the fence options to the owner in its
  `options.md` (a constraint that reads the head at the block's check; a back-dated void), not built.
  **Approved by the integrator, for the owner's information:** three existing cases of `UnitMachineSuite` and
  one of `FaultSuite` change their scripted answers because the close's statement changes from the stamp read
  to the head-and-stamp read (`Sent.Stamp` becomes `Sent.Open`; a lost, cut or malformed stamp row becomes
  the same fault on the head-and-stamp row); no assertion changes; the brief's rule on changed cases was too
  narrow for that statement's change. The failure kind `store-layout` is spelled as on X1a's branch.
- 2026-12-02 09:23 UTC: **the grant decided in Q278 is unsafe, and is not delivered; Q308 asked.** X1a-3's
  first experiment (`validate_mutation_query = 0`) found nothing: every form was refused, and the setting is
  obsolete on 26.10.4.207. Its reviewer then named conditions that name only what the key MAY read and whose
  content the server decides by who reads (`merge()` over a pattern of databases, `system.mutations`,
  `system.tables`, `system.databases`); the author ran them: of 66 deletes of the user's own table, something
  of another key came back in 40 (`.local/storage-ports/evidence/engine-collection/round5/x1_grants4.txt`).
  **Reproduced by the integrator with a script of his own**
  (`.local/storage-ports/evidence/engine-collection/integrator-check/cross_key_read.py`, `.txt`): a user with
  exactly Q278's privileges is refused another key's table directly (403/497) and sees only its own database,
  but `ALTER TABLE <own> DELETE WHERE b IN (SELECT body FROM merge(REGEXP('.'), '^control$'))` is accepted and
  deletes the user's row that holds the other key's value; a failing conversion returns the value verbatim in
  `system.mutations.latest_fail_reason`; the same over `system.databases`; without `ALTER DELETE` the
  statement is refused. A second script (`on_initiator.py`): `mutations_execute_subqueries_on_initiator = 1`,
  sent by the user or held as a constant by its profile, closes scalar subqueries only (4 of 6 forms still
  leak). A web search shows an open upstream issue of the same class (ClickHouse #107588) and a pull request;
  not verified to cover this form; nothing was reported upstream. **Nothing on `main` or the integration
  branch has the grant.** The old author's agent is closed (context 82%); the gate of its last round ended
  with a reviewer execution error after the author's stop report. **X1a-E started** in the same worktree with
  a new author (agent `56355dab-b873-493d-9213-1643dd7d0897`, task run
  `b782a3a9-6dde-4213-84db-12991d4d3cb9`; a gate of both model families): the grant taken out again, with a
  check whether today's five privileges are tight against the same class (expressions the user writes and the
  server evaluates later: TTL, DEFAULT, CHECK, projections, views; **a leak there would be a hole on `main`
  and stops the slice**); a pass by a user without the privileges fails before it writes anything; the
  advisories (a kill during a rewrite; whether a collected slot's token comes free; the statement comparison).
  **Q308** (pending) asks who runs collection: a collector user per key held by a collection unit of the
  service's module (recommended), a ClickHouse server per service, or the grant as decided with the isolation
  between services' users given up. X1b (a service scheduling a pass) waits for it.
- 2026-12-02 09:24 UTC: **L1 approved, not merged** (U0's library slice; tip `7cca8400`, one round; recorded at
  09:26 UTC). PostgreSQL: tokens gain `scopes text[]` (default `{api}`) and `managed` (default false), sessions
  a nullable `expires_at`, added by `AccountSql.initialize` only where missing; the schema's version stays 2.
  The older binary (the base's library on a database the head's initialiser touched) passes Haystack 71 suites
  / 1,093 cases, Manure 34 / 507, Blabber 38 / 970. Memory: fields. ClickHouse: body fields under account
  layout 2, read strictly; layout 1 is refused `config` at `initialize`. `AccountRules`: each standard value
  is a line of `Accounts.scala` on the base (`scopes` api only, `tokenIds` Prefixed, `ownerTokens` Revoked,
  `revokedKept` 100, `issuedNames` NoControl, `bearerForm` Canonical); the pruning of revoked tokens and the
  control-character rule exist on the base and L1 changes neither for any service. A session's end is judged
  by the store's clock (`clock_timestamp()`, the rows' clock in memory, the unit's stamp on ClickHouse); no
  operation sets one yet. The account transfer carries the three values. PostgreSQL: the four contract suites
  are identical after mapping 670 inserts and dropping 29 catalog reads and 54 `ALTER TABLE`; 58 plane
  operations identical; no service main source in the diff. 57 cases added (memory 17, PostgreSQL 19,
  ClickHouse 21, one of them from B2's review); 16 mutations fail. Suites on the tip (integration `f8e6ac43`
  merged): shared 75 / 825, accounts-clickhouse 13 / 221, Haystack 71 / 1,093 and 26 / 348, both-stores 2 / 11,
  Manure 34 / 507, Blabber 45 / 1,006. **L1-2 started** (same agent `e2db8afa-…`, task run
  `7c191139-5773-4552-a019-070173ea8ea3`) for two of the review's advisories before the merge: the
  initialiser holds `SHARE` on the session and token tables when it asks `ACCESS EXCLUSIVE` for its two
  `ALTER TABLE`, so the first start of this release beside a serving process can deadlock with a request
  (reproduce, then run the catalog read and the `ALTER`s before the index statements; the operators' rule in
  the READMEs); and the rule value `IssuedNames.AnyText`, which nobody asked for, is removed (`revokedKept`
  examined the same way). **For the owner's acceptance, recorded here and asked with C2a's questions:** the
  account export gained a catalog read (an export's opening is 11 statements, was 10; one pinned case changed)
  because under P3 the schema's version does not tell an older database: a third trace difference beyond the
  two the design's 5.2 names, in the migration tool only. **For C2b:** token rows cannot be read or written in
  a deadline-bound transaction (`GuardedConnection` refuses the three array calls); no caller does today.
- 2026-12-02 09:41 UTC: **the integrator checked whether the grants that are on `main` (five privileges, no
  ALTER) are open to the same class**, by scripts of his own on the owned server
  (`.local/storage-ports/evidence/engine-collection/integrator-check/five_privileges.py`,
  `five_privileges_2.py`, `revoke_views.py`, with outputs). **By the user's own statements nothing of another
  key came back.** Refused at CREATE: a TTL with a subquery (an error, code 393, not an access refusal), a
  `DEFAULT`/`MATERIALIZED`/`ALIAS` with a `SELECT` (116), `SQL SECURITY NONE` and a foreign `DEFINER` (497).
  Evaluated with the user's own access: a view over `merge()`, `CREATE TABLE … AS SELECT`, a `CHECK` with a
  subquery at the user's own insert. Refused directly: another key's table, `joinGet` of its Join table,
  `file()`, `mergeTreeIndex`, `system.errors`, `system.processes`, `ALTER DELETE`/`UPDATE`, `OPTIMIZE`.
  **But a key's user can define what is evaluated with the access of whoever inserts into its tables:** a
  materialized view over its own `control` whose `SELECT` reads `merge()` holds the other key's value after
  an insert by the administrator, and the user reads it; a `CHECK` over `merge()` refuses the administrator's
  insert of the other key's value. The user makes views with `CREATE TABLE` alone, and `REVOKE CREATE VIEW`
  changes nothing. Nothing on the integration branch inserts into a key's database as another identity
  (`provider.py` sends no insert; the migration tool runs as the key's user; to be confirmed by X1a-E). **The
  rule that follows, for the provider's README and for Q308's answer: no identity but the key's own user ever
  inserts into, or runs a mutation on, a key's database, and a collector identity must be able to read nothing
  beyond that one key's database** (so "the administrator runs the deletes" is not an option; Q308's option 1
  is a user per key). Not run yet (given to X1a-E's author as leads, with the stop condition): expressions
  without a subquery that the server evaluates later by itself (`joinGet` of another key's Join table in a
  TTL expression, a projection, a skip index, a key), forced by background merges.
- 2026-12-02 09:50 UTC: **a hole in what is on `main`: the managed ClickHouse provider does not isolate the keys
  of one server.** Found by X1a-E's author while testing the assumption behind Q308, on the provider's written
  configuration with provisioned users (`.local/storage-ports/evidence/engine-collection/round6/
  ttl_cross_key_read.py`, `.txt`), and **reproduced by the integrator with a script of his own**
  (`…/integrator-check/ttl_five_privileges.py`, `.txt`). As a key's user with SELECT, INSERT and CREATE TABLE
  on its own database and nothing else, with no statement by anyone else: a table whose `TTL … DELETE WHERE b
  IN (SELECT name FROM system.tables)` loses, 0.3 s after an insert of guesses, the guess that is the name of
  a table only another key has; with `CREATE TABLE every AS merge(REGEXP('.'), '^control$')` in between the
  same gives another key's row values, and a prefix match walks a value character by character. The server's
  background merge evaluates the condition with its own access. Directly the user is refused (403/497), which
  is all the provider's checks had asserted. No grant of the provider closes it (`CREATE TABLE` is what it
  needs, and the engine asks for that privilege at every start). **Exposure:** the provider and Haystack's
  ClickHouse option are on `main` since the third landing; no deployment on them is known to this session.
  **Done at once:** the defect is stated at the head of `nix/clickhouse/README.md` and in the root README on
  the integration branch (`20137a6a`, documentation only; it lands with the next landing): put on one server
  only services that may read each other's data. Nothing was reported to ClickHouse (the owner's call; a
  private report to their security contact would be the channel). **Q309 asked** (pending; it supersedes
  Q308, which stays in the list only because the integrator does not dismiss his own questions): the server as
  the boundary (a server for each service; then Q278's grant is safe as decided; recommended), a serving user
  with SELECT and INSERT only plus a second identity that creates tables and collects, or no isolation.
  Facts gathered for it by the integrator: one idle server holds 245 MiB resident of which 135 MiB are shared
  between servers of one binary (`idle_memory.txt`); with SELECT and INSERT alone every CREATE, ALTER and
  DELETE is refused, `INSERT … SELECT FROM merge()` is evaluated as the user, and the engine's `CREATE TABLE
  IF NOT EXISTS` at every start is refused (`select_insert_only.txt`). **X1a-E goes on** with the provider's
  grants exactly as on the integration branch (none added, none removed), the README in three parts (what the
  server refuses directly; what a key's user can make it do; the operator's rule), a sandbox case that asserts
  the open form as open (a tripwire for a change of the server's version), the experiment for Q309's second
  option, and its engine items. **Lesson for the plan's rules:** the provider's isolation was asserted by
  refusals of direct statements only; a boundary is tested by trying to cross it by every indirect path, and by
  a reviewer of another model family: the third reviewer of X1a suspected the class, and two authors and the
  integrator each found a further form within an hour once they looked.
- 2026-12-02 09:44 UTC: **S2-PB3 approved, not merged** (Blabber's ports as the adapter needs them; tip
  `d466852b`, one round). `Decided.written(unit, judge, since)` takes `PullRule.Since` (`Unknown`,
  `OnlyAcknowledgements`, `Written`); `seen` always gets `Decided.reach`, min(cursor, the answer's head); the
  test store's second mode is `BatchingPullStore.marking`; `indexSources` is one call a batch;
  `storage.RowChecks` carries the in-memory store's row checks (46 refusals identical before and after).
  PostgreSQL: 15 suites of about 195,000 statements a run, no shape lost. 52 mutations, 50 fail a case (no
  case for: the mark taken after the read; `expire` not counted). Runs: 48 suites / 1,048 cases;
  `scripts/verify blabber` passed (6 built, 6 reused). **Its review found a change of PostgreSQL's behaviour
  that no trace shows: a start's unit now builds a whole batch of up to 256 projections before the one call,
  where one was alive at a time, so a start over large retained bodies can exhaust a heap that sufficed.**
  **S2-PB3-2 started** before the merge (same agent `2a4693f4-…`, task run
  `e4fc7022-c32e-447f-8630-c7743b61a7c9`): the batch handed over in parts bounded by the bodies' bytes, within
  the same unit and with the same statements; `RowChecks`' three gaps against PostgreSQL's schema named or
  closed; one sentence on `Unknown`. For Blabber's design (amended at the merge): a production adapter must
  not pass `Unknown` (it cannot see a write that preserves every value); the credential case cannot stay
  unchanged in the second mode; an adapter over `outstanding` keeps the last projection of an id.
- 2026-12-02 09:51 UTC: **A0 merged** (Chronicle's storage on the engine, the skeleton; tip `5ae8acb3`, approved in
  one round; merge `f94bc0fe`; recorded at 09:56 UTC). `chronicle.storage.clickhouse`: `ClickHouseStorage(engine,
  runtime)`, `ChronicleKinds` (all 49 kinds of the design's 2.2), `ChronicleTables`, `ChronicleRows`; layout
  number 1. It differs from the design: a text in a key is escaped; the security epoch advances by one for each
  changed user; a start whose declaration the store holds writes nothing; the first phase has no jobs, tokens,
  sessions or imperative accounts yet. Costs: `security()` and `indexing()` one reading unit of 2 statements; a
  start 17 statements on an empty store, 14 laid out, 16 with a changed user. Two engines: the start that
  commits second fails `conflict-with-writer`, leaves nothing and works when made again. The fixture's third
  leg (`ClickHouseAdapter`, a database a case): `AccessEpochsContract` 8 / 8 / 1 and
  `ArchiveLifecycleContract` 9 / 9 / 1 (memory / PostgreSQL / ClickHouse); the other 15 cases wait for content
  (A1), jobs (A2), publications (A3) or accounts (A5). The lane `chronicle/scripts/test-clickhouse.sh` and the
  check `chronicle-clickhouse-jvm` (4 suites / 21 cases) are in `verify-chronicle` and `verify-all`; the
  existing lanes run what they ran (78 / 880 and 226 / 2,303). Three mutations fail. **The review's first
  advisory is applied by the integrator** (`c0a6bf6d`): the declared keys of `ch.att` and `ch.partial` leave
  out the run and `ch.cohort` the owner, by which both existing stores key those rows; the three are marked as
  not settled in `ChronicleKinds.scala`, and the Chronicle design gains section 11 (amendments from A0 and
  from the engine slices, binding). Its second advisory (`scripts/verify all` for the root `build.sbt`
  change) is covered by the next landing run. **Q310 asked** (pending): the author's build of
  `chronicle-backend-full` failed once in an existing case, `ActivitySnapshotDifferentialTest`, which
  compares as ordered lists the rows of a statement without `ORDER BY` (`ActivityQueueSql.classes`; the
  product reads them into a map); until answered a landing run that fails only there with two rows of
  `classes` swapped is known, recorded and not re-run.
- 2026-12-02 09:56 UTC: **A1 started** on `c0a6bf6d` (Chronicle on the engine: `ingest` with staged content,
  `SessionReads` without chunks, `ReadBudget` with stored costs, `ClaimedMessages`; their contract suites on
  three legs): branch `agent/chronicle-clickhouse-ingest`, worktree
  `.worktrees/wt-ponygirls-chronicle-clickhouse-ingest`, agent `b6e5f426-4519-42a8-a3a5-550bb10506c6`, task run
  `a3c14742-413e-4566-a055-e8adc2f7d73f`. It writes its staged tables so that X1a-E's declaration (what names
  a stage) is a local change.
- 2026-12-02 10:02 UTC: `main` had moved to `22d91714` (one commit of another session: a skill under
  `nix/pkg/llm-skills/` and one line of `README.md`); merged into the integration branch at `25bbf6e7` without
  conflict. **The fifth landing is being prepared on `25bbf6e7`** (a clean detached worktree
  `.worktrees/wt-ponygirls-landing-25bbf6e7`): the VM and browser checks are pre-built one at a time at a load
  below 32 (output `.local/storage-ports/landing-25bbf6e7-1-prebuild/`), then `land-storage-ports-2.sh`. It
  carries to `main`: C1 with C1-2, X2c, B2 with B2-merge, R1, A0, and the README notice of the isolation
  defect of the ClickHouse provider.
- 2026-12-02 10:21 UTC: **the owner answered eighteen questions** (between about 10:13 and 10:21 UTC; each applies to its
  own scope only; the texts are in the decisions inbox and summarised under "Owner decisions"):
  Q292 (1): the helper `awaitServer` gets Q287's correction → **H7-2 started** (agent `b4369893-…`, task run
  `6d3c7267-e761-4076-852d-12f1cac8d820`; one commit, one file).
  Q293 (1): one `serve` per database for Blabber on both stores; a README rule; nothing to build.
  Q294 (1): the ClickHouse store keeps a name reserved after its chat data expired; the port says "at least
  while" (S2-B1 restates the contract's one case by store).
  Q295 (1): **R2 started** (the worker's claim over a queue of due jobs, with a migrate step for stores that
  exist): branch `agent/retrieval-due-jobs`, agent `af6b939e-6fab-4dad-ac48-b02285c9767f`, task run
  `f4fea70c-57a7-4ba1-8d27-49230bb3dbbc`.
  Q296 (1) and its follow-up Q311 (3): **there is no production store of Blabber yet**; no production system is
  contacted; the design's assumptions stand until a cut-over is planned.
  Q297 (1): Blabber's test bounds are declared by the leg and by the lane (60 s on today's legs, 5 minutes on
  ClickHouse; the wire lane's from its first measurement): binds S2-B1 and S2-B6.
  Q299 (1): both residuals of G4 → **G4-2 started** (agent `3ff35816-…`, task run
  `b23faed8-a9ca-4cb1-bc44-210585e2ba5a`): the switch judged again after the write; a share for each account in
  the gate of signed-in callers (one running, one waiting).
  Q300 (1): Manure's root lease gets a shared kind, used on ClickHouse only → **S2-ML started** (branch
  `agent/manure-lease-kinds`, agent `e779d201-92ff-41f0-9286-dbecb8a4b557`, task run
  `c600397c-d7d9-41e3-81b6-a9b01ee30b5f`; a gate of both model families).
  Q301 (1): the fence replaces the client sample on ClickHouse; the operator's rule in the README (S2-M1).
  Q302 (1): the cut-over retires the source by the ledger; a first adoption is refused while the other
  section's store binds the root; hashing optional; the second look only as a README sentence (S2-M4, S2-M6).
  Q303 (1): no guard of the receipt on ClickHouse beyond the adapter's rules; a README difference (S2-M1).
  Q304 (2): no reconciliation in the sign-in's unit that holds no derivation; built in G3+ with the trace's
  difference listed case by case.
  Q305 (1): Manure's four costs accepted as built; each measured in its slice, the figures in the README.
  Q306 (1): the cleaner's quadratic pass is corrected now → **M-C1 started** (branch
  `agent/manure-cleaner-lookup`, agent `b9d3e3f1-b2ed-439d-93a5-f390234e730a`, task run
  `10a5ffa5-36df-44b7-adbf-7a613dc4ddbe`; a gate of both model families, since the code deletes payload trees).
  Q307 (1): a retrieval source's id is bounded at 8,192 UTF-8 bytes at the port (`invalid` on every store, ids
  and id prefixes); PostgreSQL's own refusal of incompressible ids between about 2,000 and 8,192 bytes stays a
  store failure and is stated in the README: slice R3, not started.
  **Q309 (1): the ClickHouse server is the boundary.** The provider runs one server for each service (process,
  port, data directory and, on NixOS, Unix user); keys that share a server are documented as trusting each
  other; the service's own user then holds the collection grant of Q278; under Home Manager the default stays
  one shared server. **Q308 was answered too (1: a collector user for each key), but Q309 says that it
  supersedes Q308 and was answered after it with the option whose text gives the grant to the service's own
  user: Q309 governs, and no collector identity is built** (said to the owner in the session's report). The
  provider's rework is slice P1 (medium to large, in `nix/clickhouse` and its checks; a gate of both model
  families); it starts when X1a-E and S2-M2-2, which change the same files, are merged. X1a-E keeps the five
  privileges; P1 adds the two collection privileges with the servers; X1b (each service's daily pass and
  operator command, by the service's own user) follows P1.
  Q310 (1): `ActivitySnapshotDifferentialTest` compares the rows of a statement without `ORDER BY` as a
  multiset, with a forced reproduction first: slice H8, given to H7's agent after H7-2.
  **Still pending: none of this session's questions** (Q298 is another session's).
- 2026-12-02 10:21 UTC: X6's author found that A0's `ClickHouseStartTest` pins the statements of a first start
  in two lists, which gain one statement with X6's verification of the tables at `open`. Answered: F4 is not
  weakened; the integrator corrects the two lists and the README's counts at X6's merge, from the author's
  recorded diff. A1's author was told to take a start's statements from one helper.

### Before production use of ClickHouse (collected from the reviews; none blocks the Haystack milestone)

- Deletion and collection of old log rows and versions (design 5.8): without it the log, the start-up chain check
  and every credential check grow without bound, the last one driven by unauthenticated sign-in attempts.
  **The engine's collection is built (X1a) and is being delivered without any grant. Who runs a pass follows
  from the owner's decision Q309; until it is answered and built, nothing collects.**
- **Isolation between the services of one ClickHouse server: there is none today** (found 2026-12-02; Log,
  09:50 UTC; `nix/clickhouse/README.md`, its head). With the five privileges a service's user has, it reads
  another service's rows through a table's TTL condition, which the server's merge evaluates with its own
  access. The owner's decision Q309 (a server for each service, recommended; a serving user without
  `CREATE TABLE`; or none) and its slice come before any deployment that puts two services on one server.
- Sign-in verification outside the writer queue (Q266).
- A power-loss test (slice X5, running since 2026-12-02 06:39 UTC), with merged and mutated parts: the tables
  sync inserted parts and set nothing for merged ones.
- **The independent review of the commit protocol was made on 2026-12-02 by a model of another family and
  answered "not for production data yet"** (Log, 06:46 UTC; report and assessment in
  `.local/storage-ports/evidence/commit-protocol-review/`). Before production use: its findings reproduced and
  corrected (slice X6: a void header only while its slot is the one after the head; the tables verified at
  `open`; a stage of another engine refused; bounded waits), and two decisions of the owner with their
  measurements: a bound on how long an engine keeps resolving a commit in doubt (today only its close ends the
  resending, and a commit that the server refuses the same way at every attempt holds the writer for good:
  X2c produced four such answers), and what is required of the server's clock (`not_stale` is judged against
  the wall clock: a step back of over an hour can admit a stale block once its token left the window). Known
  and not closed: the lease is checked before a block is published, not at publication. The slot mechanism
  rests on behaviour observed on the pinned server version, not on a documented promise of ClickHouse: it is
  verified again at every upgrade of the server (the design's experiments are the procedure).
- Non-retryable HTTP answers for `unit-too-long` and `unit-too-large`; one engine per process and database,
  enforced at wiring.
- Believed, not shown: an intermediary that copies a request's query id; a server profile's row `filter`.
- From S2-H1, Haystack's costs on this store: the exact search evaluated over the whole corpus for each query, the
  index's delivery check hit by hit, start-up's three reads of the index for each item (`haystack/server/README.md`).

## Owner decisions

- Q252: ClickHouse only, a drop-in replacement of the PostgreSQL storage layer behind proper abstractions; the
  guarantees ClickHouse lacks as primitives are provided by our own storage layer.
- Q254: the port fixes what is an identity, a limit or stored data (case folding of stored fragments, Find's
  matching rule, the read budget's byte measure, cursor formats and page orders); ranking and the lexical query
  language are backend-defined, and cursors name the rule that produced them so they are refused across backends.
- Q255, Q256: both intermittent failures are diagnosed and corrected first; no new verification run until each
  mechanism is known and corrected or the owner has ruled; a correction that touches product code or a test's
  arrangement is brought to the owner as options first; land only on a passing full verification.
- Q257: option A (correct `claimHead`, with a claim-level case that forces the stale candidate; full review and
  `scripts/verify chronicle`).
- Q258: any no-row UPDATE of `claimHead` goes on to the owner's next candidate, bounded (both reasons alike).
- Q259: `EmberSuite` corrected by O3 with O1 (setup in process, `count == 0`, the fixture owns its client; no
  product code).
- Q261: go on with the ClickHouse design on one self-hosted node; adopt the port changes; Haystack first.
- Q262: keep `claimHead` as built: no savepoint on an owner's first probe.
- Q263 (answered 2026-12-01, option 1): `normalized` in `AnnotationContinuationTest` leaves out the number after
  `waitingSeconds=`; the continuation contract runs under the waiting order in memory too. Applied (`ce9325ec`).
- Q264 (option 1): the restart-acceptance harness hands out only ports on which the interlock's scan finds no
  listener on any address, reviewed as its own change; then one complete landing run. Applied (`4164eec1`,
  landed).
- Q265 (as recommended): the two ClickHouse legs of the retrieval contracts keep their declared per-test bound of
  5 minutes; a tmpfs for the test server only if `fsync` is most of the time. The measurement existed
  (`.local/storage-ports/evidence/retrieval-clickhouse/fsync-tmpfs-measurement.txt`, 2026-12-01 03:36 UTC): 31.5 s
  and 22.3 s on a tmpfs against 46.8 s and 29.8 s on disk, so `fsync` is about a third and the heaviest case
  exceeds 30 s on a tmpfs too. Nothing more is done. Closed.
- Q266 (option 1): change the shared account port now, for all three stores: the password is verified outside
  the unit of work, a compare-and-set inside; its own reviewed slice with the account contracts and a statement
  trace showing what changes on PostgreSQL; Haystack on ClickHouse is built on the corrected port. Slice S2-AP.
- Q269 (answered 2026-12-01, option 1): Haystack's migration tool is offline and carries everything primary
  (items, every revision, the ledger, sessions, tokens, imperative accounts, preferences); the index is rebuilt;
  one binary. Slice S2-M.
- Q270: "I don't mind option 1, though why do we need any oci images at all if we use nix and nix ships
  clickhouse?" Read as: the managed single-node provider for NixOS and Home Manager is wanted (S2-H3); no OCI
  image of ClickHouse is built (on NixOS and Home Manager the provider runs the nixpkgs binary; the repository's
  images exist for container platforms only).
- Q271 (option 5): Blabber's pull becomes a coarse operation of its port, which the ClickHouse adapter batches,
  each pull waiting for its block; PostgreSQL unchanged; group commit in the engine later, if measurements of
  the other services call for it. Slice S2-PB2.
- Integrator's choice under Q252, in S2-H2a's follow-up (say if you want otherwise): `unit-too-large` is answered
  `413 too-large` (final; no request reaches it); `unit-too-long` is answered as PostgreSQL's exceeded time
  bounds are (`503 unavailable` expected), because nothing of the unit exists and a final answer would make
  clients drop a write in a passing stall.
- Q272 (asked whether Chronicle's own login gets the Q266 change; answered in chat): the owner asked what
  prevents unifying the password logic and then wrote "I think we should reuse as much code as possible, so
  sounds like option 2?..", i.e. the whole account store on the shared library, the scope to be settled after a
  comparison. The comparison (Log, 17:10 UTC) does not support the whole-store move.
- Q273 (option 2, against the recommendation): "The whole credential store on the shared library, accepting the
  schema change in the other three services and either building around or accepting the behaviour differences
  listed." Slice U0 designs it; each accepted difference goes back to the owner with its cost.
- Q276: "move asap, the other session will figure out".
- Q277 (option 1): build group commit in the engine before Chronicle selects ClickHouse, as its own slice with
  fault tests and review.
- Q278 (option 1): the service's own ClickHouse user gets `ALTER DELETE` on its database and
  `SELECT ON system.mutations`; purged bytes leave with a daily pass; an operator command runs a pass at once.
- Q279 (option 1): one writing process: on ClickHouse a stand-by does not write; `migrate` and
  `reseed-claim-order` may run beside `serve`.
- Q280 (option 1): correct both findings of the account library: the token issue judges the master switch inside
  its unit; the derivations of signed-in users get a small gate of their own.
- Q282 (option 1): correct the start-time defect of Chronicle's time-filtered facets and tags now, as its own
  slice (F8c): refusal at entry and statements that cannot fail. Merged on the integration branch at `f980f7fb`.
- Q281 (option 2): the recommended set of U0's nine choices is accepted, and the assistant was allowed to run
  the read-only query of U0's section 4.6 on Chronicle's production database; run at 21:49 UTC, counts in the
  Log.
- Q280 (option 1): correct both findings of the account library (G4): the token issue judges the master switch
  inside its unit; the derivations of signed-in users get a small gate of their own.
- Q279 (option 1): one writing process; on ClickHouse a stand-by does not write.
- Q278 (option 1): the service's own ClickHouse user gets `ALTER DELETE` on its database and `SELECT ON
  system.mutations`; purged bytes leave with a daily pass; an operator command runs a pass at once (X1).
- Q277 (option 1): group commit in the engine (X3) before Chronicle selects ClickHouse, as its own slice with
  fault tests and review.
- Q276: "move asap, the other session will figure out": `main` moved to the new history at 21:38 UTC.
- The owner's instruction of 2026-12-01 21:05 UTC, in chat: "perhaps, somewhere in between you should rebase
  current main on top of origin/main". Done as a replanting that keeps merges; nothing is pushed.
- Q274 (option 1): Haystack's restart defect is corrected now as its own small reviewed slice on both stores
  (H5): canonical field order at commit, a contract case on three stores, the start-failure line names the
  index's code, the recovery by renaming the policy tried and documented.
- Owner instruction: ClickHouse runs in Docker for development; `distage-framework-docker` may manage it.
- Q283 (option 1): the boot guard of the two unit-graph VM checks is 600 s (H6, on `main`).
- Q287 (option 1): the assertion of `TransientPublicationTest` "A3 parallel" uses the observation that ended its
  wait (H7, running).
- Q288 (option 1): the upload protocol accepts what direct ingest accepts, the stored declaration taking ingest's
  projection, used for the binding comparison too (F6c, running).
- **Answered 2026-12-02, about 10:13 to 10:21 UTC** (each applies to its own scope only):
  - Q292 (option 1): the helper `awaitServer` of `TransientPublicationTest` asserts the observation that ended
    its wait, for all three callers (H7-2).
  - Q293 (option 1): Blabber runs one `serve` per database on both stores; a README rule, kept by the module.
  - Q294 (option 1): Blabber's ClickHouse store keeps an account name reserved after its chat data expired; the
    port says "at least while"; the remedy for the two refusals is `auth.reinstatedIds`.
  - Q295 (option 1): the embedding worker's claim is reworked now (R2), before Blabber's native lanes.
  - Q296 (option 1) with its follow-up Q311 (option 3): a read-only count of Blabber's production store was
    allowed once; there is no such store yet, so nothing is contacted and the design's assumptions stand.
  - Q297 (option 1): Blabber's test bounds are values of the leg and of the lane (60 s on today's legs, 5
    minutes on ClickHouse; the wire lane's from its first measurement), each with its cost stated beside it.
  - Q299 (option 1): both residuals of G4: the master switch judged again after the write with the owner's lock
    held (the gap from commit to the route's renewal stays and is recorded); a share for each account in the
    gate of signed-in callers, one derivation running and one waiting, the same 503 beyond (G4-2).
  - Q300 (option 1): Manure's root lease gets a shared kind and the gate two sides, on ClickHouse only;
    PostgreSQL does what it does today; reviewed as its own slice (S2-ML, then S2-PM).
  - Q301 (option 1): on ClickHouse the fence replaces the client sample of the root commands; the operator's
    rule (stop every server of the store before a root command) is in the README.
  - Q302 (option 1): Manure's cut-over retires the source by the migration ledger; a first adoption is refused
    while the other section's store binds the root; hashing by the tool optional; the second look only as a
    README sentence unless deployments are switched back and forth before they hold an artifact.
  - Q303 (option 1): no guard of the root migration's receipt on ClickHouse beyond the adapter's own rules; a
    stated difference from PostgreSQL.
  - Q304 (option 2): no reconciliation in the unit of a Manure sign-in that holds no derivation; built in G3+,
    with the trace's difference listed case by case.
  - Q305 (option 1): Manure's four costs on ClickHouse are accepted as built (uploads at 8 to 16 chunks a
    second, the exact semantic scan, a start that passes by an upload whose repair does not fit a unit, a
    longer poll interval); each measured in its slice, the figures in the README.
  - Q306 (option 1): the cleaner's quadratic pass over the payload root is corrected now as its own small
    reviewed slice in `manure/server`, with the measurement before and after (M-C1).
  - Q307 (option 1): a retrieval source's id is bounded at 8,192 UTF-8 bytes at the port; PostgreSQL's own
    refusal of incompressible ids between about 2,000 and 8,192 bytes stays a store failure, stated in the
    README (R3).
  - **Q309 (option 1): the ClickHouse server is the boundary between services.** The provider runs one server
    for each service (process, port, data directory and, on NixOS, Unix user); keys that share a server are
    documented as trusting each other; the service's own user holds the collection grant of Q278 on its
    server; under Home Manager the default stays one shared server (P1, then X1b).
  - Q308 (answered option 1: a collector user for each key) **is superseded by Q309**, as Q309's own text says
    and as its chosen option decides who holds the grant: no collector identity is built.
  - Q310 (option 1): `ActivitySnapshotDifferentialTest` compares the rows of a statement without `ORDER BY` as
    a multiset and keeps the list comparison where a statement orders; a forced reproduction first (H8).
- Decision ids: other sessions took Q284 to Q286; mine are Q287 and Q288.
- 2026-12-02 01:35 UTC: **X2+X4's follow-up merged** at `8ff09e3a` (tip `65c222fa`, approved, one round; the whole
  build's `Test/compile` passed on the merge). A `within` above the engine's statement bound is refused before
  anything is sent; the settings scan run against the new reads (1,692 settings at 2,930 values against 6
  statement shapes, 17,565 statements, on 26.10.4.207: only `filter` changes an answer, which was known; nothing
  new is sent); `AnswerTooLarge(measured, most)`, a subtype of `IllegalArgumentException`; **`getAll` is bounded
  at 256 keys and 64 ranges**: the server refuses the earlier 1,024 with 128 (HTTP 500 "Too many form fields":
  a request takes 1,000 fields, `http_max_fields`); the kill case of `RandomisedSuite` byte for byte as at
  `a0823f7b` (14.2 s), the additions in a second kill case (21.6 s). Engine suites 13 suites, 238 cases; 21
  requests byte-identical to `a0823f7b`.
  **Left by its review, to be done as slice X2b before X1 builds on the engine** (not started: the landing run
  has the host): (1) the scan has no variant that finds nothing (experiment 21 paired each read with one; the two
  settings it found for aggregates changed only those): add reads that find nothing, reads whose rows exceed
  `most`, a table of several prefixes over no row, and build the own-rows request at the replay's head; (2) a
  `within` equal to the client's wait, when the wait is the smaller bound, fails `store-unavailable`, not
  `unit-too-long`: require it strictly below, or say so; (3) the server's limit is on a request's fields, so
  count fields where a statement is built or sent and refuse above 1,000 before sending, for an adapter's own
  statement too (eight declared tables of 128 prefixes are 1,071 fields and fail `store-unavailable` today),
  and amend the Chronicle design's 4.5 (a group of 512 keys needs two calls at 256); (4) the statement bound of
  262,144 bytes was never sent to a server, and the server lists `http_max_field_value_size = 131072`: send a
  call near the bound made of several long keys and one with a single parameter above 131,072 bytes; if
  refused, bound a parameter's size where the statement is built (`get`, `range`, `select` too).
- 2026-12-02 01:45 UTC: **Q287 answered, option 1**: the assertion of "A3 parallel" uses the observation that ended
  its wait (one sample); H7's prepared commit is merged once its forced reproduction confirms the mechanism and
  its review passes. **Q288 answered, option 1**: the upload protocol accepts what direct ingest accepts: the
  declaration is stored in a form that holds a NUL in a display string (the projection ingest applies, used for
  the binding comparison too), with a contract case on both stores; the in-memory store follows. Slice **F6c**,
  to be given to F6a-2's agent when F6a-2 has delivered (the same files).
- 2026-12-02 01:32 UTC: the landing run's `scripts/verify all` passed on `291d7e19` (exit 0; 26 member checks
  built, 41 reused); its restart acceptance started at 01:32:58.
- 2026-12-02 01:41 UTC: **LANDED: `main` `029ee4eb` -> `291d7e19`** (`land-storage-ports-2.sh` on a clean detached
  worktree, after the VM and browser checks had been built one at a time at a load below 32): `scripts/verify
  all` exit 0 (26 member checks built, 41 reused): `chronicle-backend-full` 223 suites, 2,245 cases; `haystack-jvm`
  65 / 1,037; `haystack-clickhouse-jvm` 21 / 311; both native Haystack lanes 42; `shared-jvm` 72 / 749;
  `service-auth-clickhouse-jvm` 10 / 184; `clickhouse-runtime-jvm` 13 / 227; `retrieval-clickhouse-jvm` 13 / 93;
  `blabber-jvm` 38 / 970; `haystack-clickhouse-vm` built in 718 s. Restart acceptance POOL: cases 1, 2, 2b, 3a,
  3b, 4, 5, 6 PASS (457 s). Native indexing recovery exit 0. Logs `.local/storage-ports/landing-291d7e19-1/` and
  `landing-291d7e19-1-prebuild/`. `main` is 269 commits ahead of `origin/main` (`5437f56a`); not pushed by me.
  On `main` now: the account port without derivations inside a unit (Q266); Haystack selecting its store by
  configuration, its native lane on ClickHouse, the module options, the managed ClickHouse provider, a start
  that costs what changed, the canonical projection (Q274); Blabber's ports for a second store and its coarse
  pull (Q271); Chronicle's epochs, maintenance, lifecycle, search and uploads behind ports; the engine's scope
  and several reads in one statement; the harness corrections; the designs for Chronicle on the engine and for
  Chronicle's accounts on the shared library. On the integration branch beyond `main` (13 commits): the
  follow-ups of F6a and of X2+X4, and plan commits.
- 2026-12-02 01:55 UTC: **S2-AP2's follow-up merged** (tip `ab40e278`, approved, one round; tests, READMEs and
  evidence only; `Test/compile` passed on the merge). Haystack's `AccountHttpContract.seam` passes its
  `FastHasher` through `UnitsOpen.hasher` (with the imperative core made to derive inside its unit 5 of 9 cases
  fail on each of three legs; without the hook 0 of 9); the three derivation-count cases of
  `AccountPlaneContract` assert units too (2 per admitted wrong password, 0 for a refused, turned-away or
  second-use attempt); the README says why Blabber's legs carry the guard and one case (its PostgreSQL
  composition under the whole contract was judged not small and not attempted) and records Manure's double
  reconciliation. Suites: shared 72 / 749, accounts-clickhouse 10 / 184, Haystack 65 / 1,037 and 21 / 311.
  Left by its review, none blocking: the guard covers the suites built on `ContractSuite` and `ChatSuite` only
  (the contract's own legs are held by their unit counts; Manure's suites are not under it): say so when the
  README paragraph is next edited; the changed guard has not run on Blabber's runner or the provisioned lane
  (the next landing's `blabber-jvm` and `haystack-clickhouse-provisioned-jvm` cover it).
  **For the owner, with Manure's design (S2-MD):** Manure's first declared sign-in after a changed configuration
  reconciles the directory (locks, upserts, session deletions, token revocation and pruning) in a unit that is
  then rolled back and done again. Proposal: no reconciliation in the unit that holds no derivation
  (`manure.Accounts.signIn`), 10 statements instead of 11 for a declared sign-in; a sign-in that needs a second
  derivation would still reconcile in its middle unit; the cleaner form splits verification from `establish` in
  the shared module. A change of PostgreSQL's statements, so the owner's decision.
- 2026-12-02 02:00 UTC: started on `a045b581` (the integration head after S2-AP2's follow-up):
  **G4** (Q280: the token issue judges the master switch inside its unit; a second gate for the derivations of
  signed-in users): branch `agent/account-switch-and-gate`, worktree
  `.worktrees/wt-ponygirls-account-switch-and-gate`, agent `3ff35816-4c1e-4d44-9b64-ee564cf571d7`, task run
  `c860515b-f070-4555-bf87-cfa81edbcac8`;
  **X2b** (the engine refuses a request the server would refuse: the 1,000-field limit counted for every
  statement, the size limits found by running, a `within` strictly below the client's wait, the scan's
  nothing-found variants): branch `agent/engine-request-limits`, worktree
  `.worktrees/wt-ponygirls-engine-request-limits`, agent `d067d2fd-e34f-48d5-9474-691c66f216bc`, task run
  `b2f3127a-46ed-469d-bc8c-22b631a083f1`;
  **X1a** (collection in the engine and the provider's two grants, Q278; the services' daily pass and operator
  command are X1b): branch `agent/engine-collection`, worktree `.worktrees/wt-ponygirls-engine-collection`, agent
  `eea1db9c-ed39-4b6f-b824-2aa4641f8d8b`, task run `39dd77bb-63bd-4a44-bbf0-9636f32ab37e` (queued behind the
  session's agent capacity when started).
- Still running: S2-M-merge `d01a2508-…` / `73d0b741-…`; F8c `9cf65987-…` / `849f3d60-…`; S2-MD `679c1b28-…` /
  `161d47ac-…` (review round 2); S2-BD `5e877462-…` / `9b239dd0-…` (in review); H7 `b4369893-…` / `f9415d88-…`;
  F6a-2 `18bc46d3-…` / `d533869a-…`. Last `wait_agent` cursor about 49431.
- 2026-12-02 02:35 UTC: **Q292 asked** (pending). H7's author found, and the integrator confirmed by reading,
  that the helper `awaitServer` of `TransientPublicationTest` (lines 77-82) samples twice as line 235 did: a
  `def holds`, a loop until it holds, then `assert(holds, what)`. Two of its three callers wait on a
  `pg_sleep(0.01)` loop's `PgSleep` (line 227 inside "A3 parallel", "range A waits before its commit"; line 259
  in the 55P03 staging-lock case, "the earlier attempt's statement runs"); the third waits for a `Lock` wait,
  which does not flicker. Observed: unforced 1 of 20 runs of "A3 parallel" at line 81; forced 20 of 20 for each
  of the two cases at line 81; line 235 itself forced 40 of 40 and unforced 4 of 125. H7 corrects line 235 only
  (Q287); a tested patch for the helper is kept in H7's evidence, not committed. **Until Q292 is answered: a
  landing run that fails only in `TransientPublicationTest` at line 81 (either message) or at line 235 is this
  known sampling defect; it is recorded and not re-run.**
- 2026-12-02 02:41 UTC: **S2-BD merged** (tip `f6b451ec`, approved in round 2 after three blockers in round 1;
  documents and one experiment): `docs/drafts/20261202-0055-blabber-clickhouse-design.md`. Its verdict: Blabber
  fits the engine as the ports stand and no sentence of a port is weakened, on the condition that an
  acknowledgement written later than its answer is the reach decided in the answer's state (min(cursor, the
  answer's head)), never the cursor. Step 1 for Blabber (B2) is five PostgreSQL pieces behind one
  `BlabberStorage`, not three. Every pull read writes a row version (a room of 64 reads in 9 ms, in 65 ms after
  an idle day), so bodiless rows and an hourly collection before production. The suites do not fit their bounds
  on ClickHouse (1,001 posts take 75 to 95 s under 60 s; the wire lane exceeds three bounds): the cases stay, the
  bounds are the owner's (Q-B7). Search at one source a message needs two slices in the shared retrieval adapter
  (R1 `purgeAll` and id prefixes; R2 the worker's claim over a queue of due jobs). Slices: B2 ∥ R1 ∥ R2 →
  S2-PB3 → S2-B1 → S2-B2 ∥ S2-B3 ∥ S2-B5 → S2-B4 → S2-B6 ∥ S2-BM; X1 before production. **The review's eight
  advisories are the design's section 13, binding on the slices it names** (integrator commit `5a4e43c9`): a
  cold copy of a shared state root holds Blabber's messages past their retention (Q-B8 before S2-B6); a room's
  participants read in pages; the one-way cut-over is the owner's decision (Q-B9 before S2-BM); rates in Q-B5's
  count and the correction that nothing planned raises the post ceiling; three corrections on a pull decided
  again in a step; retention's range past its own tombstones; the migration's verification compares typed
  columns; R2's step for stores that exist. Not verified by the design: no adapter exists; the figures are
  scripted engine-shaped statements over one part at a load of 50 to 63; the suites' times are counted, not run.
- 2026-12-02 02:44 UTC: **Blabber's design questions put to the owner** (pending): Q293 (the design's Q-B1: one
  `serve` per database, recommended), Q294 (Q-B3: may the ClickHouse store keep a name reserved after its chat
  data expired; recommended yes, with option 3 "both stores" named as the way to have no difference), Q295
  (Q-B4: R2 before the native lanes, recommended), Q296 (Q-B5: a read-only count of production, with the rates
  the review added; the owner to name the place and four configuration values), Q297 (Q-B7: bounds declared by
  the leg and the lane, as Q265, recommended). Not yet asked, by the design's section 13: Q-B2 (the collection
  period, with X1's measured cost), Q-B6 (only if S2-B5's measurement calls for a change), Q-B8 (a cold copy of a
  shared state root holds Blabber's messages; before S2-B6), Q-B9 (the one-way cut-over; before S2-BM).
  B2 and R1 wait for no answer and start when the session has agent capacity; R2 waits for Q295; S2-PB3 for
  Q294; S2-B1 for Q297.
- 2026-12-02 02:46 UTC: **F6a-2 merged** (tip `ba79aeaa`, approved in one round; tests, Scaladoc and the
  inventory; PostgreSQL's statement trace identical on `eaa75d2c`, `deb561df` and the tip: 5,951 lines). The
  inventory's upload rows are corrected; what a second intent gets is asserted on PostgreSQL (while the attempt
  is live: another intent's `open` and an `ingest` are `upload-busy`; once its lease ended or it ended: `gone`);
  the pass compares (attempt, phase) as whole records (a per-source attempt number passed the old form and fails
  now); what is kept after an attempt's end is restated in `UploadStore` and `sweepUploads` (the step is the
  latest moment, a store may remove earlier), with the before-sweep moment as a PostgreSQL-only case. Runs on the
  tip: `test-fast` 78 suites / 866 cases; `test-postgres` 223 / 2,248. The review's one advisory (the class
  comment of `StorageMaintenance` still promised that an ended upload's staging stays until a step) is applied by
  an integrator commit, Scaladoc only.
- 2026-12-02 02:49 UTC: `main` had moved to `379535db` (eight commits of another session: the instruction-flow
  pilot under `scripts/instruction-flow-pilot/`, `nix/pkg/llm-contexts/`, one line of `README.md` and of
  `nix/tests/general-context-hm-eval.nix`; nothing of the services). Merged into the integration branch at
  `348adb2c` without conflict.
- 2026-12-02 02:47 UTC: **F6c started** (Q288, option 1: the upload protocol accepts what direct ingest accepts;
  the stored declaration takes ingest's projection, used for the binding comparison too) as a new task of
  F6a-2's agent `18bc46d3-a897-4422-89ba-df04c11e4d12`, task run `15ad0062-045d-41cf-88a1-1a369bdee17a`, same
  worktree `.worktrees/wt-ponygirls-chronicle-uploads-review2` and branch `agent/chronicle-uploads-review2`;
  evidence in `.local/storage-ports/evidence/chronicle-upload-declaration/`. It stops and reports if ingest's
  projection cannot be reused as it is or if a schema migration would be needed.
- 2026-12-02 02:52 UTC: **F8c merged** (Q282; tip `ce807981`, approved in one round; `Test/compile` passed on
  the merge `f980f7fb`). The domain of a session's start time is `SearchPolicy.places` (what PostgreSQL's
  `timestamptz` reads of an instant's text: a year `0001` to `9999`, an offset under 16 hours, no second 60 with
  a fraction). An ingest and an upload's open refuse a start outside it (`invalid`); a bound outside it is
  `invalid`; a session whose stored start is outside it is, to a filter, a session without a start; the reading
  statements are total over stored values (`CASE WHEN pg_input_is_valid(…) THEN cast END` in facets, tags and the
  three search statements; the archive, Activity and the hints had no cast). Before the correction 22 cases
  failed with 22007/22008/22009 for another reader's stored start. PostgreSQL: 16 statements of F8's trace
  changed by one fragment, byte-identical after the substitution; cost over 4,000 sessions +4.5% to +12%, at
  most +4.4 ms. The read-only check script `chronicle/scripts/check-start-time-domain.sql` (one entry in
  `nix/pkg/chronicle/source.nix`) counts what earlier releases stored: **to be run on production after the
  release that carries F8c is deployed** (operations.md says how). Runs on the tip: `test-fast` 78 suites / 876
  cases, `test-postgres` 224 / 2,274, `chronicle-backend-full` built. Changed cases: two that admitted a storage
  failure for a bound assert `invalid`; `MemorySearchRulesTest`'s two `projection` cases are the contract's and
  answer. Found and not changed: an attempt an earlier server opened with such a start commits within its lease;
  the collector can send a start the open refuses, without a retry (by reading); a second 60 without a fraction
  is read one second apart by the filters and the archive (to remove it: every second 60 outside the domain, or
  the stored last timestamps derived again; the owner's, not asked).
- 2026-12-02 02:57 UTC: **F8c's two review advisories applied by an integrator commit** (`dfd5d4f5`). A1: the
  port's sentences under ''Filters'' and ''Times'' name the two refusals that precede a filter's (`facets`'
  `unavailable` while a publication is not in the current passage format; a semantic or hybrid search's
  `unauthorized` and `unavailable`), on both stores, as the code orders them; Scaladoc only (validating first
  would change PostgreSQL's answers in those two states and was not done). A2: the check script's form of an
  instant's text was wider than `Instant.parse` (an unsigned year of five to ten digits; a second 60 at any time
  of day), so `10000-01-01T00:00:00Z` and `2026-01-01T12:34:60Z` were counted `placed`; the form is tightened
  and the planted case gets these two texts (`StartTimeDomainCheckTest`: revisions 13 → 15, with a start 12 →
  14, outside 9 → 11, `other` 2 → 4; heads 12 → 14, 11 → 13, 8 → 10, 2 → 4; the rest unchanged). Shown before
  the change on PostgreSQL 18.7 (`classify-postgres.txt`: both `placed` under the old form, `other` under the
  new) and checked against the JVM: of 2,000,000 generated texts every one of the 22,629 that `Instant.parse`
  reads is of the new form, the new form admits nothing the old did not, and of the 277,058 distinct texts of
  the new form that `Instant.parse` does not read the cast reads none. Evidence:
  `.local/storage-ports/evidence/chronicle-start-time-domain/integrator-a2/`. The Chronicle runners on
  `dfd5d4f5` are running (background task; the result is recorded below when it ends).
- 2026-12-02 02:59 UTC: **S2-MD ended at its review limit** (three rounds, the third a valid "revise"; tip
  `427f7497`, not merged). Round 3's blocker B6: the inventory missed that `RootLease.run`
  (`manure/server/src/main/scala/manure/storage/ConfinedDirectory.scala`) runs its body inside the lease's
  monitor and the directory's, that one lease serves the process, and that every unit of every port and file
  work outside units run inside it: one unit body at a time in a process today. The design kept the lease
  around a unit's work on ClickHouse and still counted on read units together ("eight at a time", Q-M3 (a)), on
  a chunk rate that needs no unit reading, and on reads that wait for no writer. No loss or deadlock was
  constructed: it is more exclusion, not less; what fails is the read path that the verdict and S2-PM rest on.
  The integrator confirmed the monitor by reading (`RootLease.run` is `synchronized` and the directory's
  `lease()` wraps the body in `synchronized { checked(); body() }`). Two advisories: A7 (slice rows S2-M2,
  S2-M3, S2-M6) and A8 (from the selection slice on a root can be bound by both stores without the tool, and
  the left store's cleaner then removes every tree). The first author's context was spent (79%); its agent is
  closed. **S2-MD-2 started** in the same worktree and on the same branch with a new author: agent
  `62fd3db9-76f3-4db1-a404-dbd0efcd08a3`, task run `86e574f4-f33e-4153-9a8f-ab14014e5d98`; it verifies B6,
  re-reads the inventory for anything else that orders work, decides what a unit on ClickHouse holds of the
  monitor (an owner question if it changes root safety's mechanism or PostgreSQL's behaviour), carries it
  through, applies A7 and A8, and adds the owner question on Manure's double reconciliation that S2-AP2's
  follow-up found. Manure's owner questions (Q-M1 to Q-M8 and the new ones) are put to the owner after its
  review passes.
- 2026-12-02 03:00 UTC: **B2 started** on `dfd5d4f5` (Blabber's five remaining PostgreSQL pieces behind one
  `BlabberStorage`, by the design's section 1.2; the identities' guarantee built as PostgreSQL gives it today,
  whatever Q294 decides): branch `agent/blabber-storage-composition`, worktree
  `.worktrees/wt-ponygirls-blabber-storage-composition`, agent `9eff981c-caec-46eb-abae-4fed59974195`, task run
  `506e8022-4a5d-430b-9b7a-145ddd359a35`. Its brief is kept in
  `.local/storage-ports/briefs/b2-blabber-storage-composition.md`. R1 (the retrieval port's `purgeAll` and a
  query's id prefixes) is next when the session has agent capacity; it must design within the request's
  1,000-field limit that X2b enforces.
- 2026-12-02 03:17 UTC: **H7 merged** (Q287; tip `d1680cd5`, one test case, +6/−3; approved in one round;
  `Test/compile` passed on the merge `67f414a3`). The mechanism is confirmed: at the assertion of "A3 parallel"
  (line 235) the case failed 40 of 40 runs with the trigger's loop forced (2 ms sleeps, an 8 ms count between)
  and 0 of 60 after the correction; 13 of 40 and 0 of 20 with the forcing first suggested; unforced 4 of 225 and
  0 of 40. Each recorded failing sample: the wait ended on a sample that saw two, the assertion's sample 2 to
  8.6 ms later saw 0 or 1 of 2 with the missing backends `active` and no wait event. Mutations of the corrected
  case (range B not held; a gate of one permit) fail 5 of 5. **Still open, with the owner as Q292:** the helper
  `awaitServer` has the same defect (forced 20 of 20 at line 81 for each of its two exposed callers; unforced 4
  of 449 runs of "A3 parallel", two of them on the corrected commit). A tested patch is kept at
  `.local/storage-ports/evidence/chronicle-a3-parallel-sample/diffs/await-server.patch` (forced 20 of 20 pass
  each; a mutation fails 3 of 3) and is applied by a follow-up of the same agent (`b4369893-…`, kept open, with
  its worktree) once Q292 is answered. So "A3 parallel" can still fail under load at line 81, and the 55P03
  case too: known, recorded, not re-run. The author listed 18 places in Chronicle and 2 in `shared` that assert
  a second sample of a steady state (mostly lock waits): no defect (`same-shape.txt`).
- 2026-12-02 03:18 UTC: **R1 started** on `67f414a3` (the shared retrieval port for an index of one source a
  message: `purgeAll`, and a query's id prefixes as a hint that is never a filter, within the request's 1,000
  fields; measurements at 100,000 sources): branch `agent/retrieval-purge-all-and-scope`, worktree
  `.worktrees/wt-ponygirls-retrieval-purge-all-and-scope`, agent `e9929659-6db7-447a-a712-473b908ae844`, task
  run `6b7d3ea3-1b4e-473e-a0f0-139164f87142`; brief kept in
  `.local/storage-ports/briefs/r1-retrieval-purge-all-and-scope.md`.
- 2026-12-02 03:05 UTC: **the Chronicle runners passed on `dfd5d4f5`** (a clean detached worktree; load 58 to
  65): `test-fast.sh` exit 0 in 128 s; `test-postgres.sh` exit 0 in 312 s, `StartTimeDomainCheckTest` 3 of 3
  with the two planted texts. Counted from the logs: `test-fast` 78 suites / 876 cases, `test-postgres` 224
  suites / 2,275 cases, none failed or ignored (F8c's tip had 2,274 and F6a-2 added one). Logs:
  `.local/storage-ports/evidence/chronicle-start-time-domain/integrator-a2/run-dfd5d4f5/`.
- 2026-12-02 03:47 UTC: **S2-M-merge delivered `039b0a58` and its gate ended blocked by a defect of the gate's
  own check**, not of the candidate: the `clean` check compared the plan document against a fixed commit, so the
  integrator's Log, which arrived with the merges of the integration branch that the task orders, counted as an
  edit. With the merge base (`78511bc2`) the plan is not in the diff (checked by the integrator). The reviewer
  reviewed the content all the same and found no blocker. **The review is retried on the same candidate with
  the corrected check** (`manage_gate retry_review`; task run `2b4a1b7c-627e-48ac-8149-03f1011365d1` of agent
  `d01a2508-…`). What the slice reports: the one conflict keeps S2-H4's page body with S2-M's refusal first in
  the first page's unit, so a start sends 5 + 5p statements (20 for 3 unchanged pages, was 19; S2-H4's
  statement-count case and the README follow); a new case for import-then-start (a start refused mid-import by
  two statements; a start cut at its second page leaves 32 projected; the next projects the other 38); the three
  advisories of S2-M's review (an identities case; a read-back that finds the target written fails
  `stage=verify code=target-changed`, was `source-changed`; README figures); `AccountTransferSupport.Ports`
  adapted to S2-AP2; both PostgreSQL trace probes byte-identical (routes 324 lines, `Main` 247). Measured once
  through `Main` at 3,000 items and 4,300 writes (load 31 to 86): `migrate-store` 139.6 s, the first `serve`
  until ready 77.9 s (26 ms an item), the next start 3.9 s. Suites: shared 74 / 756, accounts-clickhouse 13 /
  193, Haystack 71 / 1,079, ClickHouse 26 / 341, both stores 2 / 11. Found and not changed: the import looks up
  each record by a statement of its own (`ReadView.getAll` could take a piece at once); the account library's
  own transfer suites do not run under the derivations guard.
- Lesson for gates: a scope check compares with `git merge-base HEAD agent/storage-ports-2`, never with a fixed
  commit, whenever the task tells the writer to merge the integration branch in.
- 2026-12-02 03:55 UTC: **S2-MD-2 approved** (round 4 of Manure's design by the new author; tip `ceaa6867`, ten
  commits after `427f7497`; one round; not merged yet). B6 is verified in code and worked through: inside the
  root lease's monitor today are every callback of the service's transactions (all units of `Metadata` and
  `SearchStore`, the worker's, `reproject`, the binding's), file work between units, and in memory
  `MemoryStore.unit`; not inside are `migrate` and the root commands' units; a waiting unit waits at the monitor
  holding a connection. Recommended and put as the reworked Q-M3: the lease gets a kind, exclusive on PostgreSQL
  and in memory and shared on ClickHouse with `close` alone (new slice S2-ML in `ConfinedDirectory.scala`, with
  `manure-portable-root` on demand). Experiments 04 and 05, one run each: 8 readers of file-request units 32/s
  (246 ms each) with the monitor around `work` against 233/s (33 ms) with the lease shared; a chunk's unit beside
  them 3.2/s against 12.3/s (14.5/s alone); a 3.5 s read stalls every unit for 3.5 s against none; on PostgreSQL
  a body's statements hold the monitor 0.4 to 0.8 ms. A7 and A8 applied (a first adoption is refused
  `root-bound-elsewhere` while the other section's store binds the root); Q-M9 added (the double reconciliation
  of a declared sign-in, verified in `Accounts.signIn`). **Its review left seven advisories (A9 to A15)** that
  touch what the owner's tables say: experiment 04 has no gate, so its "beside" figures hold only for reads
  without the gate (file requests and chunks alternate); the shared kind still validates inside the directory's
  monitor, so an entry waits for a whole directory operation, and the cleaner's pass compares in the square of
  the artifacts; a body may enter the lease again while a `close` waits; costs of options not recommended; a
  case that replaces the root inside `work`; slice rows; a root bound by both stores through an earlier build's
  start. **S2-MD-3 started** for them, same agent `62fd3db9-…`, task run
  `69c0718b-ffa0-4cc3-b0d1-6cb536a32868`. Manure's questions are put to the owner after it passes; the design
  is merged then.
- 2026-12-02 03:58 UTC: **F6c merged** (Q288; tip `3024070f`, approved in one round; `Test/compile` passed on
  the merge `e25d3e06`). Failing first on the base: both contract cases fail the store at `open` on PostgreSQL
  (22P05) and the route answers 500 `unavailable` where ingest answers 200; in memory the binding case ended
  `conflict`. The correction: `Uploads.stored` reuses ingest's `SnapshotProjection` unchanged (each U+0000 of
  title, project, the three git fields, producer, model and tags becomes six characters: exactly the strings
  the declaration check passes with one); both stores keep and bind that form; no migration. A row written in
  the earlier form compares, takes its part, commits and answers its receipt. An upload and an ingest of the
  same session read as equal metadata on both stores. PostgreSQL: the 108-step trace is byte-identical; with a
  U+0000 only parameters 9 and 10 of `INSERT INTO ch_uploads` differ. Seven new cases, none changed. Runs on the
  tip: `test-fast` 78 suites / 880 cases, `test-postgres` 224 / 2,284. The review's one advisory is applied by
  an integrator commit (`5a714a4e`, README only): a collector does not retry such an open without end; it
  retries `maxAttempts` times (8) and then stops the upload, which blocks its source until `chronicle-collector
  --retry` (checked in `chronicle/collector/src/spool.ts:345-347, 394-397` and its README). **The integrator's
  description to the owner in Q288 ("retried without end") was wrong in that respect**; the decision's direction
  does not depend on it. Found and not changed: the two entry paths now differ in one comparison: an upload
  binds its intent in the stored form (a declaration with a U+0000 and one with the six literal characters are
  one intent, as Q288's option says), while `/api/ingest` binds a request id to the request as sent and answers
  `conflict` for the pair; one rule for both would be the digest of the declaration as sent (the owner's, not
  asked: no collector produces such a pair).
- 2026-12-02 03:57 UTC: **C1 started** on `5a714a4e` (U0's slice: the seven characterisation cases against
  today's code, `AccountSql.initialize` in the first phase of a start, the read-only check script of U0's 4.6
  with amendments A1 and A3 in the form of F8c's script): branch `agent/chronicle-accounts-characterisation`,
  worktree `.worktrees/wt-ponygirls-chronicle-accounts-characterisation`, agent
  `cdccd19a-4ae8-424c-8d78-aa73529d599a`, task run `3f6ebea7-ef39-4672-baa3-44032b31ae7a`; brief kept in
  `.local/storage-ports/briefs/c1-chronicle-accounts-characterisation.md`. L1 follows G4 (the same library
  files).
- 2026-12-02 04:08 UTC: **X2b merged** (tip `ae3c7bc1`, approved in one round; only `shared/clickhouse-runtime/`;
  `Test/compile` passed on the merge `8eecd94c`). Every statement is checked in `ClickHouseClient.send`; beyond
  a limit it is refused with an argument error that names the limit, nothing is sent, and the unit goes on.
  Found on 26.10.4.207: a request takes 1,000 fields (`http_max_fields`), a field name 4,096 bytes, a field
  value 131,072 bytes encoded, a request line 1,048,576 bytes, a statement's text 262,144 bytes
  (`max_query_size`), rows beside a read 1 GiB; the first four are read from the server's default profile
  before any setting and cannot be sent with a statement. `getAll` keeps 256 keys and 64 ranges
  (`ReadLimits.LargestCallFields` = 808, counted on the built request). A `within` is at most the client's wait
  less 1 s (`StatementLimits.AnswerMargin`). The settings scan, 1,692 settings at 2,930 values against 14
  shapes (8 new, the reads that find nothing among them), 40,985 statements: only `filter`, already known; a
  control run with the two aggregate settings unpinned finds both. 21 new `ProfileSuite` cases. Two base cases
  changed (`UnitMachineSuite`: `ReadLimits(256, 64, 262144, …)` is `(256, 64, …)` and eleven long keys once
  refused are sent; an engine whose client waits 5 s took a `within` of 5 s and takes 4 s). 21 requests
  byte-identical to `a0823f7b`. Suites: engine 14 / 273, accounts 10 / 184, retrieval 13 / 93, Haystack's
  ClickHouse 21 / 311. Designs to amend: the storage design (the request limits and that the pinning rule
  cannot reach the four line limits, 5; the scan, experiment 21; the margin, 5.5); the Chronicle design's 7
  (the bounds of `getAll` and of an adapter's statement).
- 2026-12-02 04:10 UTC: **X2c started** (the first two advisories of X2b's review) as a new task of the same
  agent `d067d2fd-…`, task run `fd99dea5-b81c-40c5-afd2-366f239e2b70`, same worktree and branch: (1) a row
  whose JSON line exceeds 512 MiB is refused 400/117 at every attempt, the commit stays in doubt and the writer
  resends the block until the engine closes with no writing unit after it: bound a row's JSON form where it is
  built, decide whether `input_format_json_max_object_size` travels with the statements that carry rows, and
  list the answers to a commit that are taken as in doubt although they can never succeed (input for a decision
  about the protocol, not changed here); (2) `put`, `delete` and the other writers refuse a kind or key that no
  read can name (over 131,072 travelling bytes).
- 2026-12-02 04:06 UTC: C1's author asked whether the check script gets the design's list mode; answered yes
  (the design's 4.6 says so outright: `chronicle/scripts/check-shared-credentials.sql`, counts by default, an
  opt-in `mode=list` that prints the ids of the token rows that cannot be carried and nothing else of them).
- 2026-12-02 04:40 UTC: **S2-M with S2-M-merge is merged** (Haystack's migration tool, the plan's step 4 for
  Haystack; tip `039b0a58`; the retried review approved it in one round; merge `2eb60af6`). On the merge, on a
  clean detached worktree (load 23 to 93): `Test/compile` passed; Haystack `jvm` 71 suites / 1,079 cases,
  `clickhouse` 26 / 341 (642 s), `both-stores` 2 / 11; none failed or ignored (logs in
  `.local/storage-ports/evidence/haystack-migrate-store-merge/integration-2eb60af6/`). The review's one
  advisory is about the record: the two PostgreSQL trace probes are byte-identical between the merged tree
  `486d33bc` and the integration commit `64badf17` (not "the integration head"; the later merges changed nothing
  under the PostgreSQL main sources and reused the seven check outputs). Left: S2-M2 (the migration as a unit of
  the modules, a heap bound option, a VM check of the cut-over); the import's one statement a record
  (`ReadView.getAll` could take a piece at once); the account library's own transfer suites under the
  derivations guard.
- 2026-12-02 04:41 UTC: **G4 approved** (Q280; tip `79726c94`, one round), trial-merged at `c0f92d5c`
  (`Test/compile` passed); the shared account suites, Haystack's both-stores lane and Manure's runner are run on
  that merge before it is fast-forwarded (background task). A: failing first on `a045b581` on all three stores
  ("a refused issue left a token row", "a refused revocation revoked the token"); `issue` and `revoke` read the
  configuration inside their transaction; the siblings were examined by the same forcing (imperative sign-in,
  sign-up, recovery, e-mail change and the indexing choice already decide inside; sign-out and the account read
  read before the unit and their reply and rows agree). PostgreSQL: suite traces byte-identical (19,953 lines);
  56 of 58 operations identical; a refused issue sends 8 statements where it sent 17 (no INSERT), a refused
  revocation 8 where 18. B: the operations that derive for a signed-in caller are the password change (proof
  and hash), the second factor's secret replacement, `SetAdmin`, `IssueReset` and the indexing override; a
  second bound in `CredentialGate` (`signedIn`): 2 at once, 16 waiting in order, then the existing 503 with
  `Retry-After`; it brackets one derivation, holds no unit, connection or lock, and is built in
  `CredentialGate.resource`, so no service's wiring changed; the indexing override moved from the sign-in gate
  to it. One case changed (`ImperativeAccountApiSuite`, the saturated gate: the override beyond the queue was
  503 with 2 units entered; now a second sign-in is 503, the override 200, 4 units entered). Suites on the tip:
  shared 72 / 765, accounts-clickhouse 10 / 191, Haystack 65 / 1,051 and 21 / 318, Manure 34 / 507, Blabber 38 /
  970, Chronicle fast 78 / 876. **Its review found two residuals, both the owner's** (asked together): (A1) a
  narrower window stays: a switch published off after the unit's read (while it waits for the owner's lock,
  during its statements, or between its commit and the route's renewal, which reads the configuration again)
  still leaves a committed row behind a 401; (B1) the new gate has no share per account: one session that
  repeats, say, a second-factor replacement with its right password about 15 times a second keeps the 2 places
  and 16 waiters and has every other caller's proofs answered 503; and the README's sentence that the service's
  request limit per caller bounds that session is wrong: `AccountPlane.imperative` and `indexing` never call
  `settings.admitted` (only `authed`'s five endpoints do; checked by the integrator at `AccountPlane.scala:98-102,
  136, 157`).
- 2026-12-02 04:43 UTC: **S2-M2 started** on `2eb60af6` (Haystack's cut-over through the modules: a rendered
  configuration with both sections; the migration as a oneshot unit that only the operator starts, on NixOS and
  Home Manager, unable to run beside the server; a heap bound option for the native server; module evaluation
  cases and a NixOS VM check of the whole cut-over; nothing automated, alternatives reported for the owner):
  branch `agent/haystack-migrate-store-modules`, worktree `.worktrees/wt-ponygirls-haystack-migrate-store-modules`,
  agent `7f3b996d-bab7-49d7-a50f-0513ce437e82`, task run `8b51288c-71be-42bf-aeb2-bbdef8187b82`.
- 2026-12-02 04:44 UTC: **Q299 asked** (pending): the two residuals of G4's review, with options both, either
  or neither; recommended both (a second check of the master switch after the write with the owner's lock held;
  a share per account in the gate of signed-in callers: one derivation and one waiter an account). Built by a
  follow-up of G4's agent (`3ff35816-…`, kept open with its worktree) once answered. (Q298 is another
  session's.)
- 2026-12-02 04:56 UTC: **G4 merged** (fast-forward to the trial merge `c0f92d5c`). On that merge, on a clean
  detached worktree (load 23 to 57): shared `jvm` 74 suites / 772 cases, `accounts-clickhouse` 13 / 200,
  Haystack `both-stores` 2 / 11, Manure 34 / 507; none failed or ignored (logs in
  `.local/storage-ports/evidence/account-switch-and-gate/integration-c0f92d5c/`). The README says what the
  review found (integrator commit `0f0cf391`, README only): the window that stays after the unit's read of the
  switch, and that nothing per caller bounds a session that fills the gate of signed-in callers.
- 2026-12-02 04:58 UTC: **S2-MD merged** (Manure on the engine; tip `230947ef`; merge `5132e937`; five review
  rounds by two authors, the last two approvals). Round 5 (S2-MD-3) applied the seven advisories: experiment 04
  part D measures the gate's two sides (a writer beside 8 threads of file requests: 7.4 chunks and 60 units a
  second, 127 ms each, with the lease shared; 2.7 and 21, 363 ms, with one permit and the monitor); the shared
  kind validates without the directory's monitor; a body may enter the lease again while a `close` waits; the
  costs of the options not recommended; a case that replaces the root inside `work`; the slice rows; the
  earlier build's adoption in 7.1, 8.2 and Q-M4. Its review's three advisories are the design's section 14,
  added by the integrator (`131889ac`), with Q-M2 (a)'s cell corrected in place (its figures beside readers by
  Q-M3's answer); the citation check passes (438, 0 bad). Not verified by the design: no adapter exists; the
  shared lease and the gate's sides are not built; the experiments send the engine's statements by script; the
  cleaner's pass is untimed; Q-M9's 10 statements are inferred.
- 2026-12-02 04:58 UTC: **Manure's questions put to the owner** (pending): Q300 (Q-M3: what a unit holds of the
  root monitor and the gate; recommended: by store, the lease shared on ClickHouse), Q301 (Q-M1: the fence in
  place of the client sample; recommended), Q302 (Q-M4: the cut-over's protection of the root; recommended:
  retirement by the ledger plus the first-adoption refusal), Q303 (Q-M7: the receipt's guard; recommended: none
  in the first slice), Q304 (Q-M9: no reconciliation in the sign-in's unit without a derivation; recommended),
  Q305 (Q-M2, Q-M5, Q-M6 and Q-M8 together: accept as built and measure), Q306 (the cleaner's quadratic pass
  under the monitor, a latent defect on PostgreSQL today, checked in `ConfinedDirectory.scala:275-291`;
  recommended: correct now as a small slice). Slices of Manure's design wait: G3+ and S2-PM for Q300 and Q304
  (S2-PM's read path does not depend on Q300: it can be cut once the owner has seen the design), S2-ML for
  Q300, S2-M1 for Q301 and Q303, S2-M6 for Q302.
- 2026-12-02 05:00 UTC: **the fourth landing is being prepared**: a clean detached worktree of `455be7d1`
  (`.worktrees/wt-ponygirls-landing-455be7d1`); the VM and browser checks are pre-built one at a time at a load
  below 32 (`build-checks.sh`, output `.local/storage-ports/landing-455be7d1-1-prebuild/`, a background task of
  the session); then `land-storage-ports-2.sh` on the same worktree. If `main` or the integration head moves
  first, the landing is made of the newer head with `main` merged in.
- 2026-12-02 05:01 UTC: **L1 started** on `455be7d1` (U0's library slice: a token's scopes and managed flag and
  a session's end on three stores, `AccountRules` with standard values that reproduce today's behaviour, the
  account layout 2 on ClickHouse, the account transfer of Haystack's migration tool carrying the new fields; no
  service changes behaviour): branch `agent/account-rows-and-rules`, worktree
  `.worktrees/wt-ponygirls-account-rows-and-rules`, agent `e2db8afa-d7d8-42a6-8ae8-e5bc5737bbb1`, task run
  `c3ee36c5-41ad-4c7f-a6c5-5250d8d9a932`. The brief and the reviewer's rubric called the pruning of revoked
  tokens and the control-character rule "decisions"; they are the library's existing behaviour, which Chronicle
  takes when it moves (U0's section 3, rows 22 and 23): the author was told so and reports it with the base
  lines.
- 2026-12-02 05:15 UTC: **B2 approved** (tip `49ac5c1b`, one round; not merged: the integration branch moved
  under it). All five pieces are behind `blabber.storage.BlabberStorage` (`chat`, `background`, `accounts`,
  `declared(check)`, `declaredIds`, `index`, `migrate`), with `PostgresBlabberStorage` and `MemoryBlabberStorage`
  (main code). It differs from the design's 1.2 in five places: `PublishedAuth` (the published configuration
  made before the storage); `declared` takes the rule's check and not the rule object; `declaredIds` (the
  record read in a unit that only reads); `MemoryMonitor` (`unit`, `held`) in place of a bare monitor;
  `SharedAccountStorage.reads(connection)` as an instance member. Contracts on memory and PostgreSQL:
  `DeclaredIdsContract` 6 cases a leg (the three of `PostgresDeclaredIdsSuite` moved with their assertions),
  `ChatIdentitiesContract` 3 (the one case Q294 would restate is "what retention removed is retained no
  longer"), `StandingContract` 8; `AccountsContract`'s store-judged cases run on the product's rule on all
  three legs; `ConnectionStanding`, `SqlStanding` and the test class `MemoryStanding` are gone. PostgreSQL:
  about 172,600 statements a run, eleven suites with the same unit shapes in every pairing; the three moved
  cases give 114 units against 114 with one difference (the fixture's own `INSERT INTO rooms` is the port's
  `lockOrCreateRoom`). 17 mutations, each failing a case on its leg; with two monitors and nested units the
  concurrent case fails after 30.2 s ("a unit of the accounts and a unit of the chat wait for each other") and
  does not hang. Runs on the tip (integration `8eecd94c` merged in): Blabber 43 suites / 1,001 cases (base 38 /
  970), shared 72 / 753, accounts-clickhouse 10 / 184, Haystack 65 / 1,037, Manure 34 / 507. Found and not
  changed: `blabber.http.Standing` is a second type with the design's name; the in-memory index does not read
  indexing preferences; the in-memory route suites now install with the declared-ids rule, as `Main` does.
  **Its review's three advisories are a follow-up of the same agent** (`9eff981c-…`, task run
  `82a7f347-c661-410c-9a4e-a90e7b8ccb1c`, B2-merge): the merge with S2-M's snapshot members of
  `MemoryAccountStorage` under the composition's lock, with a case that fails on the wrong resolution; cases
  that drive `storage.index` and `storage.background` as `Main` builds them; the shared README; the trace on
  the merged tree.
- 2026-12-02 05:37 UTC: the pre-build for the fourth landing ended with every check built or reused on
  `455be7d1` (05:32 UTC): `haystack-clickhouse-vm` built in 702 s (load 31 to 51), `haystack-browser` built in
  291 s; `chronicle-browser`, the four unit-graph VM checks, `clickhouse-unit-restart-policy-vm`,
  `blabber-browser` and `account-web-browser` reused (outputs of the same derivations existed). **The landing
  run was started** on the same worktree (`land-storage-ports-2.sh`, output
  `.local/storage-ports/landing-455be7d1-1/`, a background task of the session): `scripts/verify all`, the
  restart acceptance POOL, the indexing recovery, then the fast-forward of `main` (`379535db` when started).
- 2026-12-02 05:51 UTC: **C1 merged** (U0's first Chronicle slice; tip `4dde22d9`, approved in one round;
  `Test/compile` passed on the merge `fa281591`). The seven behaviours are pinned against today's code, each
  with the line that makes it so, and all 12 product mutations were killed: a session's deletion alone advances
  the epoch (`009…sql:27`, +1 a row); an imperative sign-in ends the presented session (`Auth.scala:82`, any
  owner's session); a configured owner's token works again (`Auth.scala:239`); the master switch off deletes
  sessions (`PostgresLifecycle.scala:112`); a revoked configured token is active after a start
  (`StaticTokens.scala:50`); a non-UUID token id is `not-found` (`Auth.scala:307`); a mint counts only
  unrevoked tokens (`Auth.scala:282`). Nothing the design decided is contradicted; two findings for it: the
  accounts-off session rows were already pinned and the cookie's view was not; **the revoke route compares
  UUIDs, not texts, so an upper-case id revokes (now pinned): C2b must pass the parsed id's canonical text to
  the library, or the owner accepts canonical text only.** `AccountSql.initialize` runs in the first phase of a
  start (`PostgresLifecycle.scala:91`), before `ImperativeAccountSql.initialize`: a trace of 7 starts and 22
  account operations is the base's plus nine statements a start; `SharedAccountTablesTest` (5 cases: a new
  database, an earlier release's, a second start, a refused phase, the start lock); the base's code passed 121
  cases on a database with the tables and left them untouched. The script
  `chronicle/scripts/check-shared-credentials.sql` prints 35 counts; the predicate of amendment A3 is one CTE
  (a non-empty name, 1 to 16 distinct non-empty scopes, a creation time in the server's form, a 64-digit
  lower-case hex hash), stricter than A3 in three places so that no row passes the check and fails the copy;
  `-v mode=list` prints the ids of exactly the rows `tokens.not_carriable` counts. Runs on the tip:
  `test-fast` 78 suites / 880 cases, `test-postgres` 226 / 2,300, `chronicle-backend-full` built. Not changed:
  the library's initialiser takes a SHARE lock on the session and token tables at every start (for C2a to
  weigh). **Its review's three advisories are a follow-up of the same agent** (`cdccd19a-…`, task run
  `2fd0e2ea-e47c-432d-92dc-93504f9cb349`, C1-2): the script usable between the two moves (it refused
  everything once `ch_sessions` is no table); rows the server itself wrote through the script's test; the text
  `OperateJobs` without the right counted as not carriable until C2b decides.
- 2026-12-02 06:02 UTC: **the fourth landing: `main` `379535db` → `455be7d1`** (fast-forward by
  `land-storage-ports-2.sh`; recorded at 06:08 UTC). On a clean detached worktree of `455be7d1`:
  `scripts/verify all` exit 0 in 16 minutes (05:37 to 05:53 UTC, load 42 to 61), 69 member checks, 27 built
  and 42 reused (the VM and browser checks from the pre-build, others from earlier builds of the same
  derivations); the restart acceptance POOL 8 of 8 PASS in 465 s; the indexing recovery exit 0. Counts of the
  built suites: `chronicle-backend-full` 224 suites / 2,284 cases; `haystack-jvm` 71 / 1,093;
  `haystack-clickhouse-jvm` 26 / 348; `haystack-both-stores-jvm` 2 / 11; `haystack-native` and
  `haystack-clickhouse-native` 42 cases each; `haystack-migrate-store-native` 1; `haystack-clickhouse-
  provisioned-jvm` 5; `shared-jvm` 74 / 772; `service-auth-clickhouse-jvm` 13 / 200; `clickhouse-runtime-jvm`
  14 / 273; `retrieval-clickhouse-jvm` 13 / 93; `blabber-jvm` 38 / 970; `manure-backend` 34 / 507;
  `manure-native` 89 / 411; no failure, error or skip. Logs: `.local/storage-ports/landing-455be7d1-1/` and
  `landing-455be7d1-1-prebuild/`. **Now on `main`:** Haystack's migration tool (S2-M with S2-M-merge: the
  plan's step 4 for Haystack), G4 (Q280), X2b, F8c (Q282), F6c (Q288), H7 (Q287), the follow-ups of F6a, X2+X4
  and S2-AP2, and the designs of Blabber and Manure on the engine. Not on `main`, merged on the integration
  branch since: C1 (`fa281591`). `main` is not pushed by this session.
- 2026-12-02 06:12 UTC: **X2c merged** (tip `c2181ba6`, approved in one round; only `shared/clickhouse-runtime/`;
  `Test/compile` passed on the merge `21c84c7a`). (1) A row's JSON form is bounded where it is built
  (`UnitLimits.rowJson`, 536,870,848 bytes in production, the line as sent without the slot's digits): beyond
  it the unit is refused `unit-too-large` in `Rows.block` at the commit's first build and in `Rows.overlay` at
  a range or select with own rows; no block or read is sent, and the next unit commits (without the bound: 81
  blocks, `outcome-unknown`, no next unit). `input_format_json_max_object_size` now travels with the block, the
  void header and the reads that carry a unit's own rows (a `ProfileSuite` case fails without it); a staged
  insert neither carries it nor is bounded and fails definitely. (2) `put`, `delete` (in a scope too) and
  `Staging.open` (namespace and source) refuse a kind or key that travels in more than 131,072 bytes, with the
  read's measure and limit name; 14,563 characters always fit. Three cases changed (the commit's field list and
  the own-rows statement's settings gain the setting; the put of a 131,073-byte key is refused). Of 21 compared
  requests 17 are byte-identical to `a0823f7b` and four gain one field (the two own-row ranges, the own-row
  select, the block). Suites: engine 14 / 279, accounts 13 / 200, retrieval 13 / 93, Haystack's ClickHouse 26 /
  348. The review's first two advisories are applied by an integrator commit (`4ca41490`, README and Scaladoc:
  a commit's request has 48 fields, counted; the room above a row's bound is for the slot's digits, and the "two
  bytes" the probe reported were its own slot gaining a digit). The third is with R1's author to report on, for
  a question to the owner: a retrieval source id of about 98,000 bytes that the port admits ends in the engine's
  bare argument error instead of the port's `invalid`. Adapters' distance from the key bound: accounts, user ids
  of at most 128 characters and digests; Haystack, two components of at most 1,024 bytes each.
  **For a decision about the commit protocol, not changed** (to go to the owner with X3, which rewrites the
  writer's loop, and into "Before production use of ClickHouse"): a commit that the server refuses the same way
  at every attempt is taken as in doubt and sent again until the engine closes, with no writing unit after it;
  produced: 403/497 (INSERT revoked), 500/241 (memory limit), 500/469 (a foreign constraint), 404/60 (the table
  renamed); 400/117 (a row over the JSON limit) is now bounded before sending. Designs to amend: the storage
  design's 2.1 (the row bound), 5.2 (refusal before sending; which answers to a commit are definite), 11 e (the
  setting); the Chronicle design (the key bound applies at write). X1a's rows and keys must pass these bounds
  when it merges.
- 2026-12-02 06:19 UTC: **S2-PC1 started** on `4ca41490` (Chronicle's existing ports reworded for a second
  store: the sentences C1 to C9 of the Chronicle design's 2.6; `chronicle.StorageFailure` unified with
  `ponygirls.storage.StorageFailure`; what the worker, the maintenance pass, the start and each route do for
  each class, held by contract cases through a failing store on the in-memory and PostgreSQL legs; PostgreSQL's
  statements and replies unchanged): branch `agent/chronicle-ports-second-store`, worktree
  `.worktrees/wt-ponygirls-chronicle-ports-second-store`, agent `4fe46e8f-ae91-408b-8549-457c4999c0b0`, task run
  `9319e899-b943-4e07-b7e4-aa7f084c6f4c`. The design's slice plan says it needs nothing and that the adapters
  (A0 and onwards) do not wait for X1 or X3: it is the head of Chronicle's adapter chain, the longest of the
  remaining work. A reply that Chronicle's contract lacks stops the slice for the owner.
- 2026-12-02 06:35 UTC: **C1-2 merged** (tip `7e62a2a8`, approved in one round; the script, its test and
  `operations.md` only; merge `d0d46aa0`). The check script is usable between the two moves: when
  `ch_sessions` is the view the session move leaves, `sessions.moved|1` replaces the seven session lines and
  the rest is counted and listed (the refusal case now uses another view; a new case "sessions moved, tokens
  not"). A new case runs rows the server itself wrote (a sign-in, mints of both planes, one revoked and one
  with `OperateJobs`, two configured tokens): none is counted as not carriable. A row whose scopes hold the text
  `OperateJobs` is not carriable, with the right or without, under `tokens.not_carriable.operate_jobs_text`.
  Runs on the tip: `test-fast` 78 suites / 880 cases, `test-postgres` 226 / 2,303. The review's one advisory
  (the refusal in the moved state is unpinned) and the notes for the later slices are U0's new section 12
  (integrator commit): C2a re-runs the moved case against its real migration, adds that refusal case and
  measures the initialiser's SHARE lock; C2b refuses a stored `OperateJobs` text and passes the parsed id's
  canonical text at revocation.
- 2026-12-02 06:39 UTC: **two items of "Before production use of ClickHouse" started.**
  **X5, a power-loss test of the commit protocol** (an on-demand acceptance: a mechanism that drops what was
  written and not made durable, chosen and characterised by the slice, with a negative control first: the fsync
  settings forced off must lose acknowledged units; then cuts at random and chosen moments, a restart, and the
  engine's guarantees checked; a loss is reported and not fixed): branch `agent/engine-power-loss`, worktree
  `.worktrees/wt-ponygirls-engine-power-loss`, agent `93baa38d-4b84-4597-866d-70c3e783a34a`, task run
  `e15acee5-ede3-4c21-b09b-a5105a37f150`. Host facts checked by the integrator: `/dev/fuse` is
  world-accessible, `fusermount3` is installed, unprivileged user namespaces are on, no `/dev/kvm`, no root.
  **An independent review of the commit protocol by another model** (read-only; `openai-codex/gpt-6.2-sol`,
  through the session's configured provider, so that the review is not by the model family that wrote and
  reviewed the engine): agent `ba000119-4ceb-488d-bca5-4d8929291256`, task run
  `c0faf38b-b249-4f60-9625-1861323457fb`; it reads the design, the README and the engine's code on `main`
  (`455be7d1`) and reports counterexamples or what withstood each attack. Its report is kept in
  `.local/storage-ports/evidence/commit-protocol-review/` when it ends; findings are verified by the
  integrator before anything is asked or changed.
- 2026-12-02 06:46 UTC: **the independent review of the commit protocol ended: "No. I would not use this as the
  system of record for production data"** (recorded at 06:52 UTC; the reviewer read `main` at `455be7d1` and ran
  nothing; its report verbatim and the integrator's assessment:
  `.local/storage-ports/evidence/commit-protocol-review/`). Nine findings; they are hypotheses until
  reproduced. Confirmed by the integrator's reading of the code: **F1** `close()` writes the void header with a
  fresh stamp and without reading the head (`Units.scala`), a writer that meets a used-up token takes the next
  slot with the same `prev`, and `Chain.check` breaks on a header in such a gap: with a ghost token at slot k,
  a second writer alive and cut off with an attempt in doubt at k while others commit 100,000 blocks (over an
  hour at this engine's rates), the void lands at k and no fresh writer can open the store; the owner's rule of
  one writing process (Q279) excludes the second writer, and nothing enforces that rule against a zombie.
  **F2** `not_stale` is a lower bound against the wall clock only, so the same eviction with a clock step back of
  over an hour admits a stale block. **F4** the tables are made by `CREATE TABLE IF NOT EXISTS` and an existing
  table is not verified (a zero window lets two writers at one head both land). Plausible, not yet read through:
  F5 (`record` takes a stage of another engine), F6 (durability at a power cut: the tables sync inserted parts
  and nothing for merged ones), F8 (unbounded waits at `open`/`close` and in the restart exit), F9 (reads from
  a unit's own rows do not check the snapshot deadline). Known to the design: F3 (the lease is checked before
  publication). F7 is about X1a's rule under a clock step forward and back: passed to X1a's author as a note.
  The review also lists what withstood its attacks (lost updates, write skew and phantoms with a live token;
  single-block atomicity; cut connections; a retry racing its original; process crashes; staged-insert
  failures; the writer queue and answer correlation; ordinary merges).
  **X6 started** on `86bb2894` (reproduce each finding as a failing case, then correct F1 by writing a void
  only while the slot is the one after the head, F4 by verifying the tables at `open`, F5, F8, F9; prepare
  options for the owner on a bound for resolving a commit in doubt and on the wall clock): branch
  `agent/engine-protocol-hardening`, worktree `.worktrees/wt-ponygirls-engine-protocol-hardening`, agent
  `4338f4fb-a892-4502-8570-9f8129a0e867`, task run `bb9c4faa-3b42-4df8-9fce-50a0ce0ed849`; **its gate is a
  panel of two reviewers, one of each model family** (`claude-fable-5-2` and `gpt-6.2-sol`), both of which must
  approve. F6's hypothesis (merged and mutated parts) was given to X5's author. X3 (group commit) starts only
  after X6 and X1a are merged: all three change the writer's core. The adapters' work goes on meanwhile: the
  findings change nothing of the ports.
- 2026-12-02 07:30 UTC: **B2 with B2-merge is merged** (tip `208e9470`, approved in one round; merge
  `d5802c65`; recorded at 07:32 UTC): **step 1 is complete for Blabber**: its PostgreSQL pieces are behind one
  `BlabberStorage`, and `blabber.auth`, `blabber.retrieval` and `blabber.application` name no `java.sql` type.
  B2-merge resolved `MemoryAccountStorage.scala` by hand: `exported` and `holdsNothing` read under
  `monitor.unit`, `imported` is the private `unit`; two cases of `MemoryToMemoryAccountTransferSuite` hold a
  unit open by latches and fail when the three members are put back under `synchronized(this)`.
  `BlabberStorageContract` (five cases) drives `storage.chat`, `storage.background` and a worker over
  `storage.index` as `Main` builds them (PostgreSQL: `index` exists exactly with an embedding profile; with
  the one request connection held, the worker and retention go on and a further request is refused
  `admission-full`); five mutations fail. The shared README shows Blabber's wiring through `BlabberStorage`;
  the record of ports has 9.10 and 9.11. PostgreSQL's trace on the merged tree: the same unit shapes in every
  pairing; G4 and S2-M changed nothing in Blabber's statements. `scripts/verify blabber` passed on `3f34a5bc`
  (built: `blabber`, `blabber-contract-native` 140 cases, `blabber-hm-server`, `blabber-native` 8,
  `blabber-jvm` 45 suites / 1,006 cases, `shared-jvm` 74 / 778). The review's one advisory (no case reaches the
  refusal inside `imported`) was given to L1's author, who works in those files.
- 2026-12-02 07:32 UTC: **S2-PB3 started** on `d5802c65` (Blabber's ports as the adapter needs them: the
  acknowledgement's reach decided in the answer's state, `indexSources`, the failure contract's arrangement,
  the row checks as one object; not the identities' sentence, which waits for Q294): branch
  `agent/blabber-ports-second-store-3`, worktree `.worktrees/wt-ponygirls-blabber-ports-second-store-3`, agent
  `2a4693f4-93ef-47f2-9aec-83bfcb703106`, task run `b9fb9089-7bd6-46c9-93c5-0c0b45e25f79`. After it, and with
  Q297 answered, S2-B1 (Blabber's storage skeleton on the engine).
- 2026-12-02 07:51 UTC: **S2-M2 approved, not merged** (Haystack's cut-over through the modules; tip
  `4402105a`, one round; recorded at 07:52 UTC). `migrateStore.enable` adds a oneshot
  `haystack-migrate-store.service` (the service's user, the server's file, both stores' credentials, wanted by
  no target, `restartIfChanged = false`), kept from the server by refusal both ways (`AssertPathExists=!` on
  the other unit's runtime directory; `Conflicts=` was rejected because a mistaken start would stop the
  server). `maxHeapMb` (null by default: today's command line) renders `-Xmx` before `serve` and
  `migrate-store`; measured natively at 3,000 items: the migration completes down to 32 MB (peak resident 55 to
  95 MB); a server under 16 searches needs 128 MB (96 MB: one run in two ended; 64 MB: `OutOfMemoryError`).
  Checks: evaluation cases with 19 mutations; `haystack-migrate-store-vm` (the whole cut-over under emulation
  in 6 min 58 s, the completing run 17 s) and `hm-haystack-migrate-store-unit-graph-vm`; `scripts/verify
  haystack` passed at `486285e9` (13 built, 8 reused). **Its review found a gap in the interlock** (the refusal
  is open while the server waits for an automatic restart: writes then made on PostgreSQL during or after the
  run are lost at the cut-over) and two smaller items (the early step 3 not shown; a client wait of 180 s where
  the sibling waits 90 s): **S2-M2-2 started** for them, same agent `7f3b996d-…`, task run
  `2508e9ad-ee4b-4d85-97b4-c803a75a3d05`; the slice is merged after it. Found by the author, for the owner
  (asked when the follow-up has the facts): nothing holds the server stopped between a completed run and the
  generation with `storage = "clickhouse"`; a boot or an activation starts it on PostgreSQL again and what is
  written then is lost at step 3. Also found: the executable refuses a heap above 32 GB although the README
  says 80% of memory.
- 2026-12-02 07:42 UTC: **R1 approved** (tip `5cb5d938`, one round), trial-merged at `abc33ce2`
  (`Test/compile` passed); Blabber's runner and the shared `jvm` and `retrieval-clickhouse` runners are run on
  that merge before it is fast-forwarded (background task). `purgeAll(ids)`: what the purges one after another
  delete and nothing else; on ClickHouse 20 neighbours cost an opening read, 4 ranges, the block and its
  read-back; 256 neighbours 7 statements and a median of 92 ms where 256 purges are 1,027 statements and 9.6 s
  (an index without a profile). The hint is `RetrievalQuery.under: Option[IdPrefixes]` (1 to 512 prefixes):
  with a true hint the answer is the unhinted one on every store; `visible` ignores it; memory and PostgreSQL
  ignore it entirely; ClickHouse declares its tables under the prefixes (128 a table, at most 512 terms and
  131,072 bytes a statement; otherwise the unhinted statement), always one statement of at most about 600 of
  the 1,000 fields. **Measured at 100,000 sources in 1,024 rooms (lexical, load 22 to 64, medians): a member
  of 3 rooms 161 ms without and 76 ms with the hint; of 128 rooms 262 and 215 ms; of 256 rooms 781 and 779 ms;
  of 512 rooms 2,008 and 2,115 ms. The hint halves few-room queries and buys nothing from about 256 rooms on; a
  member of 512 rooms waits 2 s either way, because the cost grows with the scope: Blabber's search slice must
  know this.** The unhinted namespace costs 0.16 s, not "of the order of a second" as Blabber's design said.
  PostgreSQL: a fixed probe sends the same 345 statements; `purgeAll` sends `purge`'s; Haystack's suites pass
  unchanged on three stores; nine mutations fail. Suites on its tip's code: shared 74 / 783,
  retrieval-clickhouse 15 / 103, Haystack 71 / 1,093 and 26 / 348, Manure 34 / 507. **Over-long source ids**
  (for a question to the owner): the longest today are Manure's 32 bytes, Blabber's 69 and Haystack's 4,609
  (two components of 256 three-byte characters, percent-encoded; 513 for ASCII); PostgreSQL keeps an id only
  while its index entry stays under 2,704 bytes after compression (on an owned server a 2,010-byte
  incompressible id was kept and 2,100 refused with SQLSTATE 54000; Haystack's longest is kept only because it
  compresses); ClickHouse refuses from about 98,000 bytes with the engine's argument error; proposed bound at
  the port: 1,024 UTF-8 bytes (`invalid`), or 8,192 if Haystack's contract must stand.
- 2026-12-02 08:00 UTC: **R1 merged** (fast-forward to the trial merge `abc33ce2`; recorded at 08:03 UTC). On
  that merge, on a clean detached worktree (load 40 to 73): Blabber's runner 45 suites / 1,006 cases, shared
  `jvm` 74 / 789, `retrieval-clickhouse` 15 / 103; none failed or ignored (logs in
  `.local/storage-ports/evidence/retrieval-purge-all-and-scope/integration-abc33ce2/`). Two of the review's
  advisories are applied by an integrator commit (`ce7143a9`, README: a range of `purgeAll`'s accepted rows is
  1,000 rows whatever they weigh, about 75 MB with accepts near 1,024 vectors, beyond the answer bound, where
  `purge` of each id is answered; the purge timing is of an index without a profile); what R1 measured is
  Blabber's design's new section 14 (binding on S2-B3, S2-B5 and retention). The third advisory (the complete
  runs were not on the final commit) is answered by the runs above. **Q307 asked** (pending): a bound on a
  source's id at the retrieval port (recommended: 8,192 bytes, which refuses nothing a service admits today).
- 2026-12-02 08:00 UTC: **X1a ended at its gate's round limit** (three rounds; tip `54535ed0`, not merged):
  one blocker and seven advisories. The blocker is a security question about the grant decided in Q278: the
  writer showed that the server refuses (403/497) a delete of the user's own table whose condition reads
  another key's data, in 56 statements on the owned server and 48 in the provider's sandbox check, at the
  default of `validate_mutation_query`; the key's user can set that to 0, which switches the server's
  validation of a delete off, and by the reviewer's reading of the server's source the rewrite would then
  evaluate the condition with the server's own access (another key's database, `system.users`, a file or a
  URL through a table function). Not run. **X1a-3 started** (same agent `eea1db9c-…`, task run
  `aebee259-10dc-4592-80a6-981e11c1c55d`): that experiment first, as the key's user, in the sandbox check
  too; if the server takes any such statement the writer stops and **the grant is not delivered as it is: the
  owner is asked again about Q278** with what the user could learn. Then, as its context allows: what
  `ALTER DELETE` also allows in the user's own database (DETACH/ATTACH, REPLACE and MOVE PARTITION: rows could
  enter `control` without its CHECK constraints or deduplication), the statement comparison on the final
  commit, and the stalled writer's false `store-fault`. Answered by the author on the independent review's
  finding 7: the engine as built refuses no read because its head is below the recorded floor, so a clock step
  forward and back around a pass can make a reader answer "absent" for a live row, and can let `record` accept
  a stage whose rows a pass removed; both are stated in the README under "What remains believed"; a lower
  bound in each read would change every read's request. Left for a follow-up by another agent on the merged
  core: a kill while a delete is unfinished and at a staged table's delete; whether a slot's token comes free
  once the emptied part has left the disk (by the reviewer's reading of the server's source it does, some
  minutes after a pass: then only X6's rule keeps a void header out of a collected slot); `scripts/verify all`.
  **For the owner, with X1b** (not asked yet): an engine from before collection is not refused on a collected
  store; refusing at start needs the service's layout row raised. Design amendments from X1a (to the Chronicle
  design's section 3): deletes name what goes by `IN` with their own `SETTINGS` (the `NOT IN` form left
  100,686 of 200,000 live rows under a profile that cuts a set short); a pass waits by `system.mutations`,
  counts again after each delete, and bounds deletes by hash buckets; stage ids without a clock are never
  collected; the user also sees `system` with the one table `mutations`; the floor rule assumes a clock that
  does not step.
- 2026-12-02 08:11 UTC: **A0 started** on `f8e6ac43` (Chronicle's storage on the engine, the skeleton: the
  package `chronicle.storage.clickhouse`, all row kinds and key layouts declared in one place, the layout row,
  the codec of rows, `ArchiveLifecycle`'s first phase and `AccessEpochs`, the fixture's third leg on an owned
  server, a ClickHouse lane and the check `chronicle-clickhouse-jvm` in the verify sets; nothing wired):
  branch `agent/chronicle-clickhouse-skeleton`, worktree `.worktrees/wt-ponygirls-chronicle-clickhouse-skeleton`,
  agent `2126c086-0c8c-4780-aa9f-f072496ae65c`, task run `54e4ab58-5406-4bc2-9d5b-ed6e46f68896`. The Chronicle
  design says A0 can run beside S2-PC1; it is written against the ports as they are and adapts the failure
  type when S2-PC1 lands. Chronicle's adapter chain (A0 to A7) is the longest remaining path.
- 2026-12-02 09:09 UTC: **X6, first review round (both model families): the head check does not close F1 by
  itself.** The second reviewer's schedule: writer A enters the close on a read that shows its slot k as the
  head's successor and sends the void; the void is held in transit; B skips k (a ghost token), commits k+1
  and goes on until k's token has left the window; the void is released before its own stamp is stale and
  lands in k. The author reproduces it with a window of three. **Integrator's direction** (in answer to the
  author's question): keep the head check and name the result exactly: before, a void was sent with a fresh
  stamp in every round whatever the head, so its exposure was unbounded; now it lives no longer than the
  table's `not_stale` bound after a read that showed its slot to be the head's successor, which is an ordinary
  block's exposure: **F1 is reduced to the protocol's base assumption (the design's I2: a token outlives every
  attempt that can still arrive)** and not closed beyond it. The slice states that assumption as a relation
  between named constants with production's numbers (the window of 100,000 against the blocks that can be
  committed within a block's life at the engine's highest rate), enforces the two sides the engine controls
  (the table's bound and window verified at `open`; the `require` at creation), keeps the reviewer's schedule
  as a case that shows the relation is necessary, and puts the fence options to the owner in its
  `options.md` (a constraint that reads the head at the block's check; a back-dated void), not built.
  **Approved by the integrator, for the owner's information:** three existing cases of `UnitMachineSuite` and
  one of `FaultSuite` change their scripted answers because the close's statement changes from the stamp read
  to the head-and-stamp read (`Sent.Stamp` becomes `Sent.Open`; a lost, cut or malformed stamp row becomes
  the same fault on the head-and-stamp row); no assertion changes; the brief's rule on changed cases was too
  narrow for that statement's change. The failure kind `store-layout` is spelled as on X1a's branch.
- 2026-12-02 09:23 UTC: **the grant decided in Q278 is unsafe, and is not delivered; Q308 asked.** X1a-3's
  first experiment (`validate_mutation_query = 0`) found nothing: every form was refused, and the setting is
  obsolete on 26.10.4.207. Its reviewer then named conditions that name only what the key MAY read and whose
  content the server decides by who reads (`merge()` over a pattern of databases, `system.mutations`,
  `system.tables`, `system.databases`); the author ran them: of 66 deletes of the user's own table, something
  of another key came back in 40 (`.local/storage-ports/evidence/engine-collection/round5/x1_grants4.txt`).
  **Reproduced by the integrator with a script of his own**
  (`.local/storage-ports/evidence/engine-collection/integrator-check/cross_key_read.py`, `.txt`): a user with
  exactly Q278's privileges is refused another key's table directly (403/497) and sees only its own database,
  but `ALTER TABLE <own> DELETE WHERE b IN (SELECT body FROM merge(REGEXP('.'), '^control$'))` is accepted and
  deletes the user's row that holds the other key's value; a failing conversion returns the value verbatim in
  `system.mutations.latest_fail_reason`; the same over `system.databases`; without `ALTER DELETE` the
  statement is refused. A second script (`on_initiator.py`): `mutations_execute_subqueries_on_initiator = 1`,
  sent by the user or held as a constant by its profile, closes scalar subqueries only (4 of 6 forms still
  leak). A web search shows an open upstream issue of the same class (ClickHouse #107588) and a pull request;
  not verified to cover this form; nothing was reported upstream. **Nothing on `main` or the integration
  branch has the grant.** The old author's agent is closed (context 82%); the gate of its last round ended
  with a reviewer execution error after the author's stop report. **X1a-E started** in the same worktree with
  a new author (agent `56355dab-b873-493d-9213-1643dd7d0897`, task run
  `b782a3a9-6dde-4213-84db-12991d4d3cb9`; a gate of both model families): the grant taken out again, with a
  check whether today's five privileges are tight against the same class (expressions the user writes and the
  server evaluates later: TTL, DEFAULT, CHECK, projections, views; **a leak there would be a hole on `main`
  and stops the slice**); a pass by a user without the privileges fails before it writes anything; the
  advisories (a kill during a rewrite; whether a collected slot's token comes free; the statement comparison).
  **Q308** (pending) asks who runs collection: a collector user per key held by a collection unit of the
  service's module (recommended), a ClickHouse server per service, or the grant as decided with the isolation
  between services' users given up. X1b (a service scheduling a pass) waits for it.
- 2026-12-02 09:24 UTC: **L1 approved, not merged** (U0's library slice; tip `7cca8400`, one round; recorded at
  09:26 UTC). PostgreSQL: tokens gain `scopes text[]` (default `{api}`) and `managed` (default false), sessions
  a nullable `expires_at`, added by `AccountSql.initialize` only where missing; the schema's version stays 2.
  The older binary (the base's library on a database the head's initialiser touched) passes Haystack 71 suites
  / 1,093 cases, Manure 34 / 507, Blabber 38 / 970. Memory: fields. ClickHouse: body fields under account
  layout 2, read strictly; layout 1 is refused `config` at `initialize`. `AccountRules`: each standard value
  is a line of `Accounts.scala` on the base (`scopes` api only, `tokenIds` Prefixed, `ownerTokens` Revoked,
  `revokedKept` 100, `issuedNames` NoControl, `bearerForm` Canonical); the pruning of revoked tokens and the
  control-character rule exist on the base and L1 changes neither for any service. A session's end is judged
  by the store's clock (`clock_timestamp()`, the rows' clock in memory, the unit's stamp on ClickHouse); no
  operation sets one yet. The account transfer carries the three values. PostgreSQL: the four contract suites
  are identical after mapping 670 inserts and dropping 29 catalog reads and 54 `ALTER TABLE`; 58 plane
  operations identical; no service main source in the diff. 57 cases added (memory 17, PostgreSQL 19,
  ClickHouse 21, one of them from B2's review); 16 mutations fail. Suites on the tip (integration `f8e6ac43`
  merged): shared 75 / 825, accounts-clickhouse 13 / 221, Haystack 71 / 1,093 and 26 / 348, both-stores 2 / 11,
  Manure 34 / 507, Blabber 45 / 1,006. **L1-2 started** (same agent `e2db8afa-…`, task run
  `7c191139-5773-4552-a019-070173ea8ea3`) for two of the review's advisories before the merge: the
  initialiser holds `SHARE` on the session and token tables when it asks `ACCESS EXCLUSIVE` for its two
  `ALTER TABLE`, so the first start of this release beside a serving process can deadlock with a request
  (reproduce, then run the catalog read and the `ALTER`s before the index statements; the operators' rule in
  the READMEs); and the rule value `IssuedNames.AnyText`, which nobody asked for, is removed (`revokedKept`
  examined the same way). **For the owner's acceptance, recorded here and asked with C2a's questions:** the
  account export gained a catalog read (an export's opening is 11 statements, was 10; one pinned case changed)
  because under P3 the schema's version does not tell an older database: a third trace difference beyond the
  two the design's 5.2 names, in the migration tool only. **For C2b:** token rows cannot be read or written in
  a deadline-bound transaction (`GuardedConnection` refuses the three array calls); no caller does today.
- 2026-12-02 09:41 UTC: **the integrator checked whether the grants that are on `main` (five privileges, no
  ALTER) are open to the same class**, by scripts of his own on the owned server
  (`.local/storage-ports/evidence/engine-collection/integrator-check/five_privileges.py`,
  `five_privileges_2.py`, `revoke_views.py`, with outputs). **By the user's own statements nothing of another
  key came back.** Refused at CREATE: a TTL with a subquery (an error, code 393, not an access refusal), a
  `DEFAULT`/`MATERIALIZED`/`ALIAS` with a `SELECT` (116), `SQL SECURITY NONE` and a foreign `DEFINER` (497).
  Evaluated with the user's own access: a view over `merge()`, `CREATE TABLE … AS SELECT`, a `CHECK` with a
  subquery at the user's own insert. Refused directly: another key's table, `joinGet` of its Join table,
  `file()`, `mergeTreeIndex`, `system.errors`, `system.processes`, `ALTER DELETE`/`UPDATE`, `OPTIMIZE`.
  **But a key's user can define what is evaluated with the access of whoever inserts into its tables:** a
  materialized view over its own `control` whose `SELECT` reads `merge()` holds the other key's value after
  an insert by the administrator, and the user reads it; a `CHECK` over `merge()` refuses the administrator's
  insert of the other key's value. The user makes views with `CREATE TABLE` alone, and `REVOKE CREATE VIEW`
  changes nothing. Nothing on the integration branch inserts into a key's database as another identity
  (`provider.py` sends no insert; the migration tool runs as the key's user; to be confirmed by X1a-E). **The
  rule that follows, for the provider's README and for Q308's answer: no identity but the key's own user ever
  inserts into, or runs a mutation on, a key's database, and a collector identity must be able to read nothing
  beyond that one key's database** (so "the administrator runs the deletes" is not an option; Q308's option 1
  is a user per key). Not run yet (given to X1a-E's author as leads, with the stop condition): expressions
  without a subquery that the server evaluates later by itself (`joinGet` of another key's Join table in a
  TTL expression, a projection, a skip index, a key), forced by background merges.
- 2026-12-02 09:50 UTC: **a hole in what is on `main`: the managed ClickHouse provider does not isolate the keys
  of one server.** Found by X1a-E's author while testing the assumption behind Q308, on the provider's written
  configuration with provisioned users (`.local/storage-ports/evidence/engine-collection/round6/
  ttl_cross_key_read.py`, `.txt`), and **reproduced by the integrator with a script of his own**
  (`…/integrator-check/ttl_five_privileges.py`, `.txt`). As a key's user with SELECT, INSERT and CREATE TABLE
  on its own database and nothing else, with no statement by anyone else: a table whose `TTL … DELETE WHERE b
  IN (SELECT name FROM system.tables)` loses, 0.3 s after an insert of guesses, the guess that is the name of
  a table only another key has; with `CREATE TABLE every AS merge(REGEXP('.'), '^control$')` in between the
  same gives another key's row values, and a prefix match walks a value character by character. The server's
  background merge evaluates the condition with its own access. Directly the user is refused (403/497), which
  is all the provider's checks had asserted. No grant of the provider closes it (`CREATE TABLE` is what it
  needs, and the engine asks for that privilege at every start). **Exposure:** the provider and Haystack's
  ClickHouse option are on `main` since the third landing; no deployment on them is known to this session.
  **Done at once:** the defect is stated at the head of `nix/clickhouse/README.md` and in the root README on
  the integration branch (`20137a6a`, documentation only; it lands with the next landing): put on one server
  only services that may read each other's data. Nothing was reported to ClickHouse (the owner's call; a
  private report to their security contact would be the channel). **Q309 asked** (pending; it supersedes
  Q308, which stays in the list only because the integrator does not dismiss his own questions): the server as
  the boundary (a server for each service; then Q278's grant is safe as decided; recommended), a serving user
  with SELECT and INSERT only plus a second identity that creates tables and collects, or no isolation.
  Facts gathered for it by the integrator: one idle server holds 245 MiB resident of which 135 MiB are shared
  between servers of one binary (`idle_memory.txt`); with SELECT and INSERT alone every CREATE, ALTER and
  DELETE is refused, `INSERT … SELECT FROM merge()` is evaluated as the user, and the engine's `CREATE TABLE
  IF NOT EXISTS` at every start is refused (`select_insert_only.txt`). **X1a-E goes on** with the provider's
  grants exactly as on the integration branch (none added, none removed), the README in three parts (what the
  server refuses directly; what a key's user can make it do; the operator's rule), a sandbox case that asserts
  the open form as open (a tripwire for a change of the server's version), the experiment for Q309's second
  option, and its engine items. **Lesson for the plan's rules:** the provider's isolation was asserted by
  refusals of direct statements only; a boundary is tested by trying to cross it by every indirect path, and by
  a reviewer of another model family: the third reviewer of X1a suspected the class, and two authors and the
  integrator each found a further form within an hour once they looked.
- 2026-12-02 09:44 UTC: **S2-PB3 approved, not merged** (Blabber's ports as the adapter needs them; tip
  `d466852b`, one round). `Decided.written(unit, judge, since)` takes `PullRule.Since` (`Unknown`,
  `OnlyAcknowledgements`, `Written`); `seen` always gets `Decided.reach`, min(cursor, the answer's head); the
  test store's second mode is `BatchingPullStore.marking`; `indexSources` is one call a batch;
  `storage.RowChecks` carries the in-memory store's row checks (46 refusals identical before and after).
  PostgreSQL: 15 suites of about 195,000 statements a run, no shape lost. 52 mutations, 50 fail a case (no
  case for: the mark taken after the read; `expire` not counted). Runs: 48 suites / 1,048 cases;
  `scripts/verify blabber` passed (6 built, 6 reused). **Its review found a change of PostgreSQL's behaviour
  that no trace shows: a start's unit now builds a whole batch of up to 256 projections before the one call,
  where one was alive at a time, so a start over large retained bodies can exhaust a heap that sufficed.**
  **S2-PB3-2 started** before the merge (same agent `2a4693f4-…`, task run
  `e4fc7022-c32e-447f-8630-c7743b61a7c9`): the batch handed over in parts bounded by the bodies' bytes, within
  the same unit and with the same statements; `RowChecks`' three gaps against PostgreSQL's schema named or
  closed; one sentence on `Unknown`. For Blabber's design (amended at the merge): a production adapter must
  not pass `Unknown` (it cannot see a write that preserves every value); the credential case cannot stay
  unchanged in the second mode; an adapter over `outstanding` keeps the last projection of an id.
- 2026-12-02 09:51 UTC: **A0 merged** (Chronicle's storage on the engine, the skeleton; tip `5ae8acb3`, approved in
  one round; merge `f94bc0fe`; recorded at 09:56 UTC). `chronicle.storage.clickhouse`: `ClickHouseStorage(engine,
  runtime)`, `ChronicleKinds` (all 49 kinds of the design's 2.2), `ChronicleTables`, `ChronicleRows`; layout
  number 1. It differs from the design: a text in a key is escaped; the security epoch advances by one for each
  changed user; a start whose declaration the store holds writes nothing; the first phase has no jobs, tokens,
  sessions or imperative accounts yet. Costs: `security()` and `indexing()` one reading unit of 2 statements; a
  start 17 statements on an empty store, 14 laid out, 16 with a changed user. Two engines: the start that
  commits second fails `conflict-with-writer`, leaves nothing and works when made again. The fixture's third
  leg (`ClickHouseAdapter`, a database a case): `AccessEpochsContract` 8 / 8 / 1 and
  `ArchiveLifecycleContract` 9 / 9 / 1 (memory / PostgreSQL / ClickHouse); the other 15 cases wait for content
  (A1), jobs (A2), publications (A3) or accounts (A5). The lane `chronicle/scripts/test-clickhouse.sh` and the
  check `chronicle-clickhouse-jvm` (4 suites / 21 cases) are in `verify-chronicle` and `verify-all`; the
  existing lanes run what they ran (78 / 880 and 226 / 2,303). Three mutations fail. **The review's first
  advisory is applied by the integrator** (`c0a6bf6d`): the declared keys of `ch.att` and `ch.partial` leave
  out the run and `ch.cohort` the owner, by which both existing stores key those rows; the three are marked as
  not settled in `ChronicleKinds.scala`, and the Chronicle design gains section 11 (amendments from A0 and
  from the engine slices, binding). Its second advisory (`scripts/verify all` for the root `build.sbt`
  change) is covered by the next landing run. **Q310 asked** (pending): the author's build of
  `chronicle-backend-full` failed once in an existing case, `ActivitySnapshotDifferentialTest`, which
  compares as ordered lists the rows of a statement without `ORDER BY` (`ActivityQueueSql.classes`; the
  product reads them into a map); until answered a landing run that fails only there with two rows of
  `classes` swapped is known, recorded and not re-run.
- 2026-12-02 09:56 UTC: **A1 started** on `c0a6bf6d` (Chronicle on the engine: `ingest` with staged content,
  `SessionReads` without chunks, `ReadBudget` with stored costs, `ClaimedMessages`; their contract suites on
  three legs): branch `agent/chronicle-clickhouse-ingest`, worktree
  `.worktrees/wt-ponygirls-chronicle-clickhouse-ingest`, agent `b6e5f426-4519-42a8-a3a5-550bb10506c6`, task run
  `a3c14742-413e-4566-a055-e8adc2f7d73f`. It writes its staged tables so that X1a-E's declaration (what names
  a stage) is a local change.
- 2026-12-02 10:02 UTC: `main` had moved to `22d91714` (one commit of another session: a skill under
  `nix/pkg/llm-skills/` and one line of `README.md`); merged into the integration branch at `25bbf6e7` without
  conflict. **The fifth landing is being prepared on `25bbf6e7`** (a clean detached worktree
  `.worktrees/wt-ponygirls-landing-25bbf6e7`): the VM and browser checks are pre-built one at a time at a load
  below 32 (output `.local/storage-ports/landing-25bbf6e7-1-prebuild/`), then `land-storage-ports-2.sh`. It
  carries to `main`: C1 with C1-2, X2c, B2 with B2-merge, R1, A0, and the README notice of the isolation
  defect of the ClickHouse provider.
- 2026-12-02 10:21 UTC: **the owner answered eighteen questions** (between about 10:13 and 10:21 UTC; each applies to its
  own scope only; the texts are in the decisions inbox and summarised under "Owner decisions"):
  Q292 (1): the helper `awaitServer` gets Q287's correction → **H7-2 started** (agent `b4369893-…`, task run
  `6d3c7267-e761-4076-852d-12f1cac8d820`; one commit, one file).
  Q293 (1): one `serve` per database for Blabber on both stores; a README rule; nothing to build.
  Q294 (1): the ClickHouse store keeps a name reserved after its chat data expired; the port says "at least
  while" (S2-B1 restates the contract's one case by store).
  Q295 (1): **R2 started** (the worker's claim over a queue of due jobs, with a migrate step for stores that
  exist): branch `agent/retrieval-due-jobs`, agent `af6b939e-6fab-4dad-ac48-b02285c9767f`, task run
  `f4fea70c-57a7-4ba1-8d27-49230bb3dbbc`.
  Q296 (1) and its follow-up Q311 (3): **there is no production store of Blabber yet**; no production system is
  contacted; the design's assumptions stand until a cut-over is planned.
  Q297 (1): Blabber's test bounds are declared by the leg and by the lane (60 s on today's legs, 5 minutes on
  ClickHouse; the wire lane's from its first measurement): binds S2-B1 and S2-B6.
  Q299 (1): both residuals of G4 → **G4-2 started** (agent `3ff35816-…`, task run
  `b23faed8-a9ca-4cb1-bc44-210585e2ba5a`): the switch judged again after the write; a share for each account in
  the gate of signed-in callers (one running, one waiting).
  Q300 (1): Manure's root lease gets a shared kind, used on ClickHouse only → **S2-ML started** (branch
  `agent/manure-lease-kinds`, agent `e779d201-92ff-41f0-9286-dbecb8a4b557`, task run
  `c600397c-d7d9-41e3-81b6-a9b01ee30b5f`; a gate of both model families).
  Q301 (1): the fence replaces the client sample on ClickHouse; the operator's rule in the README (S2-M1).
  Q302 (1): the cut-over retires the source by the ledger; a first adoption is refused while the other
  section's store binds the root; hashing optional; the second look only as a README sentence (S2-M4, S2-M6).
  Q303 (1): no guard of the receipt on ClickHouse beyond the adapter's rules; a README difference (S2-M1).
  Q304 (2): no reconciliation in the sign-in's unit that holds no derivation; built in G3+ with the trace's
  difference listed case by case.
  Q305 (1): Manure's four costs accepted as built; each measured in its slice, the figures in the README.
  Q306 (1): the cleaner's quadratic pass is corrected now → **M-C1 started** (branch
  `agent/manure-cleaner-lookup`, agent `b9d3e3f1-b2ed-439d-93a5-f390234e730a`, task run
  `10a5ffa5-36df-44b7-adbf-7a613dc4ddbe`; a gate of both model families, since the code deletes payload trees).
  Q307 (1): a retrieval source's id is bounded at 8,192 UTF-8 bytes at the port (`invalid` on every store, ids
  and id prefixes); PostgreSQL's own refusal of incompressible ids between about 2,000 and 8,192 bytes stays a
  store failure and is stated in the README: slice R3, not started.
  **Q309 (1): the ClickHouse server is the boundary.** The provider runs one server for each service (process,
  port, data directory and, on NixOS, Unix user); keys that share a server are documented as trusting each
  other; the service's own user then holds the collection grant of Q278; under Home Manager the default stays
  one shared server. **Q308 was answered too (1: a collector user for each key), but Q309 says that it
  supersedes Q308 and was answered after it with the option whose text gives the grant to the service's own
  user: Q309 governs, and no collector identity is built** (said to the owner in the session's report). The
  provider's rework is slice P1 (medium to large, in `nix/clickhouse` and its checks; a gate of both model
  families); it starts when X1a-E and S2-M2-2, which change the same files, are merged. X1a-E keeps the five
  privileges; P1 adds the two collection privileges with the servers; X1b (each service's daily pass and
  operator command, by the service's own user) follows P1.
  Q310 (1): `ActivitySnapshotDifferentialTest` compares the rows of a statement without `ORDER BY` as a
  multiset, with a forced reproduction first: slice H8, given to H7's agent after H7-2.
  **Still pending: none of this session's questions** (Q298 is another session's).
- 2026-12-02 10:21 UTC: X6's author found that A0's `ClickHouseStartTest` pins the statements of a first start
  in two lists, which gain one statement with X6's verification of the tables at `open`. Answered: F4 is not
  weakened; the integrator corrects the two lists and the README's counts at X6's merge, from the author's
  recorded diff. A1's author was told to take a start's statements from one helper.

### Before production use of ClickHouse (collected from the reviews; none blocks the Haystack milestone)

- Deletion and collection of old log rows and versions (design 5.8): without it the log, the start-up chain check
  and every credential check grow without bound, the last one driven by unauthenticated sign-in attempts.
  **The engine's collection is built (X1a) and is being delivered without any grant. Who runs a pass follows
  from the owner's decision Q309; until it is answered and built, nothing collects.**
- **Isolation between the services of one ClickHouse server: there is none today** (found 2026-12-02; Log,
  09:50 UTC; `nix/clickhouse/README.md`, its head). With the five privileges a service's user has, it reads
  another service's rows through a table's TTL condition, which the server's merge evaluates with its own
  access. The owner's decision Q309 (a server for each service, recommended; a serving user without
  `CREATE TABLE`; or none) and its slice come before any deployment that puts two services on one server.
- Sign-in verification outside the writer queue (Q266).
- A power-loss test (slice X5, running since 2026-12-02 06:39 UTC), with merged and mutated parts: the tables
  sync inserted parts and set nothing for merged ones.
- **The independent review of the commit protocol was made on 2026-12-02 by a model of another family and
  answered "not for production data yet"** (Log, 06:46 UTC; report and assessment in
  `.local/storage-ports/evidence/commit-protocol-review/`). Before production use: its findings reproduced and
  corrected (slice X6: a void header only while its slot is the one after the head; the tables verified at
  `open`; a stage of another engine refused; bounded waits), and two decisions of the owner with their
  measurements: a bound on how long an engine keeps resolving a commit in doubt (today only its close ends the
  resending, and a commit that the server refuses the same way at every attempt holds the writer for good:
  X2c produced four such answers), and what is required of the server's clock (`not_stale` is judged against
  the wall clock: a step back of over an hour can admit a stale block once its token left the window). Known
  and not closed: the lease is checked before a block is published, not at publication. The slot mechanism
  rests on behaviour observed on the pinned server version, not on a documented promise of ClickHouse: it is
  verified again at every upgrade of the server (the design's experiments are the procedure).
- Non-retryable HTTP answers for `unit-too-long` and `unit-too-large`; one engine per process and database,
  enforced at wiring.
- Believed, not shown: an intermediary that copies a request's query id; a server profile's row `filter`.
- From S2-H1, Haystack's costs on this store: the exact search evaluated over the whole corpus for each query, the
  index's delivery check hit by hit, start-up's three reads of the index for each item (`haystack/server/README.md`).

## Owner decisions

- Q252: ClickHouse only, a drop-in replacement of the PostgreSQL storage layer behind proper abstractions; the
  guarantees ClickHouse lacks as primitives are provided by our own storage layer.
- Q254: the port fixes what is an identity, a limit or stored data (case folding of stored fragments, Find's
  matching rule, the read budget's byte measure, cursor formats and page orders); ranking and the lexical query
  language are backend-defined, and cursors name the rule that produced them so they are refused across backends.
- Q255, Q256: both intermittent failures are diagnosed and corrected first; no new verification run until each
  mechanism is known and corrected or the owner has ruled; a correction that touches product code or a test's
  arrangement is brought to the owner as options first; land only on a passing full verification.
- Q257: option A (correct `claimHead`, with a claim-level case that forces the stale candidate; full review and
  `scripts/verify chronicle`).
- Q258: any no-row UPDATE of `claimHead` goes on to the owner's next candidate, bounded (both reasons alike).
- Q259: `EmberSuite` corrected by O3 with O1 (setup in process, `count == 0`, the fixture owns its client; no
  product code).
- Q261: go on with the ClickHouse design on one self-hosted node; adopt the port changes; Haystack first.
- Q262: keep `claimHead` as built: no savepoint on an owner's first probe.
- Q263 (answered 2026-12-01, option 1): `normalized` in `AnnotationContinuationTest` leaves out the number after
  `waitingSeconds=`; the continuation contract runs under the waiting order in memory too. Applied (`ce9325ec`).
- Q264 (option 1): the restart-acceptance harness hands out only ports on which the interlock's scan finds no
  listener on any address, reviewed as its own change; then one complete landing run. Applied (`4164eec1`,
  landed).
- Q265 (as recommended): the two ClickHouse legs of the retrieval contracts keep their declared per-test bound of
  5 minutes; a tmpfs for the test server only if `fsync` is most of the time. The measurement existed
  (`.local/storage-ports/evidence/retrieval-clickhouse/fsync-tmpfs-measurement.txt`, 2026-12-01 03:36 UTC): 31.5 s
  and 22.3 s on a tmpfs against 46.8 s and 29.8 s on disk, so `fsync` is about a third and the heaviest case
  exceeds 30 s on a tmpfs too. Nothing more is done. Closed.
- Q266 (option 1): change the shared account port now, for all three stores: the password is verified outside
  the unit of work, a compare-and-set inside; its own reviewed slice with the account contracts and a statement
  trace showing what changes on PostgreSQL; Haystack on ClickHouse is built on the corrected port. Slice S2-AP.
- Q269 (answered 2026-12-01, option 1): Haystack's migration tool is offline and carries everything primary
  (items, every revision, the ledger, sessions, tokens, imperative accounts, preferences); the index is rebuilt;
  one binary. Slice S2-M.
- Q270: "I don't mind option 1, though why do we need any oci images at all if we use nix and nix ships
  clickhouse?" Read as: the managed single-node provider for NixOS and Home Manager is wanted (S2-H3); no OCI
  image of ClickHouse is built (on NixOS and Home Manager the provider runs the nixpkgs binary; the repository's
  images exist for container platforms only).
- Q271 (option 5): Blabber's pull becomes a coarse operation of its port, which the ClickHouse adapter batches,
  each pull waiting for its block; PostgreSQL unchanged; group commit in the engine later, if measurements of
  the other services call for it. Slice S2-PB2.
- Integrator's choice under Q252, in S2-H2a's follow-up (say if you want otherwise): `unit-too-large` is answered
  `413 too-large` (final; no request reaches it); `unit-too-long` is answered as PostgreSQL's exceeded time
  bounds are (`503 unavailable` expected), because nothing of the unit exists and a final answer would make
  clients drop a write in a passing stall.
- Q272 (asked whether Chronicle's own login gets the Q266 change; answered in chat): the owner asked what
  prevents unifying the password logic and then wrote "I think we should reuse as much code as possible, so
  sounds like option 2?..", i.e. the whole account store on the shared library, the scope to be settled after a
  comparison. The comparison (Log, 17:10 UTC) does not support the whole-store move.
- Q273 (option 2, against the recommendation): "The whole credential store on the shared library, accepting the
  schema change in the other three services and either building around or accepting the behaviour differences
  listed." Slice U0 designs it; each accepted difference goes back to the owner with its cost.
- Q276: "move asap, the other session will figure out".
- Q277 (option 1): build group commit in the engine before Chronicle selects ClickHouse, as its own slice with
  fault tests and review.
- Q278 (option 1): the service's own ClickHouse user gets `ALTER DELETE` on its database and
  `SELECT ON system.mutations`; purged bytes leave with a daily pass; an operator command runs a pass at once.
- Q279 (option 1): one writing process: on ClickHouse a stand-by does not write; `migrate` and
  `reseed-claim-order` may run beside `serve`.
- Q280 (option 1): correct both findings of the account library: the token issue judges the master switch inside
  its unit; the derivations of signed-in users get a small gate of their own.
- Q282 (option 1): correct the start-time defect of Chronicle's time-filtered facets and tags now, as its own
  slice (F8c): refusal at entry and statements that cannot fail. Merged on the integration branch at `f980f7fb`.
- Q281 (option 2): the recommended set of U0's nine choices is accepted, and the assistant was allowed to run
  the read-only query of U0's section 4.6 on Chronicle's production database; run at 21:49 UTC, counts in the
  Log.
- Q280 (option 1): correct both findings of the account library (G4): the token issue judges the master switch
  inside its unit; the derivations of signed-in users get a small gate of their own.
- Q279 (option 1): one writing process; on ClickHouse a stand-by does not write.
- Q278 (option 1): the service's own ClickHouse user gets `ALTER DELETE` on its database and `SELECT ON
  system.mutations`; purged bytes leave with a daily pass; an operator command runs a pass at once (X1).
- Q277 (option 1): group commit in the engine (X3) before Chronicle selects ClickHouse, as its own slice with
  fault tests and review.
- Q276: "move asap, the other session will figure out": `main` moved to the new history at 21:38 UTC.
- The owner's instruction of 2026-12-01 21:05 UTC, in chat: "perhaps, somewhere in between you should rebase
  current main on top of origin/main". Done as a replanting that keeps merges; nothing is pushed.
- Q274 (option 1): Haystack's restart defect is corrected now as its own small reviewed slice on both stores
  (H5): canonical field order at commit, a contract case on three stores, the start-failure line names the
  index's code, the recovery by renaming the policy tried and documented.
- Owner instruction: ClickHouse runs in Docker for development; `distage-framework-docker` may manage it.
- Q283 (option 1): the boot guard of the two unit-graph VM checks is 600 s (H6, on `main`).
- Q287 (option 1): the assertion of `TransientPublicationTest` "A3 parallel" uses the observation that ended its
  wait (H7, running).
- Q288 (option 1): the upload protocol accepts what direct ingest accepts, the stored declaration taking ingest's
  projection, used for the binding comparison too (F6c, running).
- **Pending, asked 2026-12-02 02:34 to 02:44 UTC:** Q292 (the helper `awaitServer` of the same test samples twice
  as well: the same correction for the helper, recommended, or the one call, or leave it); Q293 (Blabber's Q-B1:
  one `serve` per database on both stores, recommended); Q294 (Q-B3: may the ClickHouse store keep a name
  reserved after its chat data expired: recommended yes; "both stores keep it" is the way to have no difference);
  Q295 (Q-B4: the embedding worker's claim reworked, R2, before Blabber's native lanes, recommended); Q296 (Q-B5:
  a read-only count of Blabber's production store, if one exists, with the place and four configuration values
  given by the owner); Q297 (Q-B7: bounds declared by the leg and the lane on ClickHouse, as Q265, recommended).
- **Pending, asked 2026-12-02 04:44 to 04:58 UTC:** Q299 (the two residuals of G4's review: a second check of
  the master switch after the write, and a share per account in the gate of signed-in callers; recommended
  both); Manure's Q300 (Q-M3: the root lease shared on ClickHouse, recommended), Q301 (Q-M1: the fence,
  recommended), Q302 (Q-M4: retirement by the ledger plus the first-adoption refusal, recommended), Q303 (Q-M7:
  no guard of the receipt in the first slice, recommended), Q304 (Q-M9: no reconciliation in the sign-in's unit
  without a derivation, recommended), Q305 (Q-M2, Q-M5, Q-M6, Q-M8: accept as built and measure), Q306 (correct
  the cleaner's quadratic pass now, recommended).
- Decision ids: other sessions took Q284 to Q286, Q289 to Q291 and Q298.

## Open points

- Chronicle's own `Auth.login` (inventory 6.4) verifies a password between the `SELECT` and the `INSERT` of one
  transaction. Q266 was asked and answered for the shared account port; when F5 cuts `Credentials`, the same
  question arises for Chronicle's login and is the owner's (it changes PostgreSQL's statement order there).
- A finding in the token issue of the shared account library (Log, 2026-12-01 06:15 UTC), from an in-memory probe:
  to be reproduced on PostgreSQL (asked of S2-AP's author as a probe, not a correction) and brought to the owner.
- Small, on PostgreSQL too, for the owner: an invalid `retrieval.embedding` ends a start of Haystack with
  `code=internal` (not `config`), and a `database` section that breaks `JdbcConfig.validate` ends `check-config`
  with `code=internal` (review of S2-H2a; not changed, because it would change PostgreSQL's lines).
- From S2-PB, not changed: a retention pass of Blabber ends at the first room that fails without a class; an
  account reload refused for another writer is published as a refused reload until the next one (shared
  module); the in-memory `read` runs under the writers' lock; `ChatService.withdrawn` names no participant, so
  the head it announces can be older than one announced before (no client is told a lower head); a route answers
  the bounds as an outage and the wire contract has no non-retryable code (to measure in S2-B that no route's
  unit nears a bound; the start-up projection's batch of 256 messages against the 60 s bound).
- Open conditions before a deployment-level drop-in claim for Haystack on ClickHouse (review of S2-H2c): start-up
  costs 24 ms an item (S2-H4, and the modules' start supervision); the native server has no heap bound (an option
  in the modules); no suite restarts a server on a store that holds items; HTTPS to ClickHouse needs a trust
  store passed to the static image (`-Djavax.net.ssl.trustStore=…` works as a first argument; not configurable
  yet). Store-independent, found there, not changed: with a keep-alive connection open the server ends 2.2 to
  3.5 s after SIGTERM while the test fixture kills at 3 s; the CLI's real-server leg fails 2 of 12 cases on both
  stores (the CLI's hybrid-fallback notice on stderr).
- For S2-B, from the review of S2-PB2's follow-up: word the port and `PullRule.Decided.written` for a unit that
  names the participant without changing what a pull reads (an attach again as it is at the same instant) and
  give the adapter's row-version form its held case; state `written`'s precondition (the unit's reads and its
  write are one state, or `conflict-with-writer`) and that a block made again runs `written` again; in
  `StoreFailureContract`'s batching leg keep the later-writing store on top for the retention-in-parts case.
- From S2-H3's follow-up, passed to S2-H2b: with a key's unit up a dead ClickHouse server is restarted at once
  (the 5 s pause applies to failed attempts only), and a server that dies right after readiness repeatedly can
  reach systemd's start limit. Home Manager on a systemd older than 254 was not tested.
- `PostgresTimeBoundsHttpTest` (H4): a read that must answer 200 still runs under the case's own short real
  bound (1 s statement, 300 ms queue); a failure there is a host stall, and the remedy (larger fixture bounds)
  would be the owner's to allow.
- Found in product code by F4's reviews, not changed: a maintenance pass of Chronicle runs its steps in a fixed
  order and ends at the first that fails (`EpochMaintenance.pass`), so a step that fails every time keeps
  `sweepStaged` and `retire` from running, and on PostgreSQL a semantic search can then stay refused
  `unavailable`. Refusing a registered profile that is described otherwise has no case on either store.
- For F5 (or the account work that replaces part of it), from F4's last review: the refused-start cases observe
  users only through their enabled flags; let the refused declaration also give a user another login and assert
  through the store's login rule that the old login is still held and the new one free.
- From S2-H3, not changed: passwords cross loopback in clear; a removed key keeps its user; no backup tool for
  ClickHouse (a cold copy only); leaving 26.10 needs the engine's settings examined again; collection of old rows
  will need more privileges than the restricted user has (it may not alter or drop its tables).
- Left by the review of the second harness slice (Log, 15:45 UTC): the self-check's stub can outlive a KILL of
  the self-check; a case's own cleanup that raises an INVALID class replaces a `NoFreePort` or a signal; an
  unset wrapper variable still exits 1 before a run starts.
- Left by the review of the harness correction (Log, 10:30 UTC): the stub model server's own port, numbers not
  reserved between choices, the header of `scripts/restart-acceptance.sh`.
- What drives the move to ClickHouse was not stated by the owner; the design was accepted with its two costs.
- Chronicle (inventory 4.9, read, not run): the start-up statement of `001.sql` that supersedes unfinished jobs
  of revisions older than their source's head has no lease condition, so a `migrate` or `serve-standby` started
  beside a running `serve` ends such jobs under that server's valid leases. Those jobs can no longer publish, so
  this is not a defect by itself; it matters for the rule "what a second process may do" on a second backend.
- From F1, before F8: the context read's contract pins byte charges of rows internal to the PostgreSQL adapter,
  and exact search totals depend on backend-defined ranking; both need a rule.
- From F11: `chronicle/CONTRACT.md` still words the fold and Find's rule as PostgreSQL's functions; the fold
  follows the JDK's Unicode data and is pinned against PostgreSQL 18.7 (Unicode 16.0).
- From F2: `Application` still takes `PostgresArchive` for `GetRaw` (F6), `Database` (F4, F5) and `Auth` (F5); the
  in-memory archive has no indexing choice (F4).
- Manure's own in-memory accounts approximate the shared account logic by hand (G3); the account library's
  PostgreSQL building blocks share a package with its ports (G2).
- The statement traces of slice E2 were lost with its worktree.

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
| D | Haystack: accounts and retrieval behind ports; HTTP and account suites on both stores | `agent/haystack-store-ports` | started 2026-11-30 |
| E | Manure: search behind a port; search and HTTP suites on both stores | `agent/manure-search-port` | started 2026-11-30 |
| E2 | Manure: root ownership and root-identity storage behind a port (security-critical, own slice) | after E | not started |
| F0-F10 | Chronicle: the eleven slices of the inventory, section 6.5 | F0 `agent/chronicle-contract-groundwork` | F0 started 2026-11-30; others not started |
| G | `shared/service-auth`: review of the public API against R1-R5 once D, E and B show what the services need | after B, D, E | not started |

Integration branch: `agent/storage-ports` (worktree `.worktrees/wt-ponygirls-storage-ports`). Slice branches start
from it and are merged into it; it is merged into `main` after `scripts/verify all` passes on its final tree.

## Verification

- Inner loop per slice: the module's runner inside the pinned shell (`nix develop .#backend` or `.#chronicle`), for
  example `shared/scripts/test.sh jvm`, `blabber/scripts/test-postgres.sh` under `with-service-postgres`.
- Every slice: `bash scripts/backend-sbt.sh Test/compile` for the whole build (Ontology and Rites share the
  libraries).
- Before `main`: `scripts/verify all` on the integration branch (changes under `shared/` require `all`).

## Notes for step 2

- Development uses ClickHouse in Docker (owner instruction, 2026-11-30); `distage-framework-docker` can manage the
  container from the test JVM. Nix checks have no Docker daemon, so the verify targets need a ClickHouse process
  owned by the check, as PostgreSQL is today. The tests should take the endpoint from the environment either way.
- PostgreSQL tests do not use Docker or `distage-testkit` today: clusters are started from the Nix-provided
  PostgreSQL by `nix/tests/with-owned-postgres.py` and the runner scripts, and the suites are munit.
- Working assumption: one writer process per service on ClickHouse. Chronicle's `serve-standby`, the separate
  `migrate` processes and leases designed for several workers conflict with it.
- Not yet checked: ClickHouse vector and full-text indexes against the queries in use; the ClickHouse Java client
  under GraalVM native-image.
- Two facts that shape the first spike (observed 2026-11-30, neither tried): the nixpkgs revision pinned by this
  flake has `clickhouse` 26.10.4.207, so a Nix check can own a ClickHouse process as it owns PostgreSQL today;
  ClickHouse serves queries over HTTP and the services already ship `http4s-ember-client` and circe, so an
  adapter over the HTTP interface would add no driver to the native images.

## Log

- 2026-11-30: A, B and C merged into `agent/storage-ports` with `main` (`b46b7d90`); `scripts/verify all` on the
  clean tree `fc3a2073`: exit 0, 54 member checks (19 built in the first run, all 54 reused in the second);
  `main` fast-forwarded to `fc3a2073`.

## Open points

- Chronicle, before slices F1, F2 and F8 (inventory 4.12): values that PostgreSQL computes and callers observe
  (case folding, the read budget in `jsonb::text` bytes, ranking, `numeric` text in cursors) are either defined by
  the port or no longer asserted exactly by the contracts. Owner decision Q254 (pending).
- Chronicle (inventory 4.9, read, not run): the start-up statement of `001.sql` that supersedes unfinished jobs
  of revisions older than their source's head has no lease condition, so a `migrate` or `serve-standby` started
  beside a running `serve` ends such jobs under that server's valid leases. Those jobs can no longer publish, so
  this is not a defect by itself; it matters for the rule "what a second process may do" on a second backend.

- Target ClickHouse deployment (single node or replicated, self-hosted or managed).
- What drives the move to ClickHouse (not stated).

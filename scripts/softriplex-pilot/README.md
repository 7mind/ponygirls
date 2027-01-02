# Softriplex Behavioral Pilot & Benchmark Suite

Controlled multi-model, multi-problem behavioral benchmark for the `softriplex`
skill (`nix/pkg/llm-skills/skills/softriplex/content.md`). Tests whether
applying Softriplex (single-agent and 4-lens read-only swarm variants) changes
defect rates, emergent bug discovery, and wall-clock cost relative to an
ordinary engineering baseline on invariant-dense C++23 systems tasks.

Raw session transcripts (`stdout.jsonl`, `stderr.txt`, session logs) stay local
outside Git; this directory stores only the frozen benchmark fixtures, hidden
adversarial evaluators, isolated runner/scorer, scorer validation tests, and
sanitized results below.

## 1. Benchmark Suite (7 Problems, 98 Hidden Checks)

Every problem under `problems/<name>/` provides a `SPEC.md`, a strict
`Makefile` (`-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow
-D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined
-fno-sanitize-recover=all`), a frozen public header under `include/`, a starter
stub under `src/`, and a minimal `tests/smoke_test.cpp`.

Each matching hidden evaluator under `evaluators/<name>/eval_main.cpp` stays
strictly outside the subject sandbox and checks 14 adversarial/boundary
properties (`98` checks total: 5 development problems from Trial v1–v2 plus 2
held-out problems written after freezing v0.3 `content.md` for Trial v3):

| Problem | Batch | Domain | Hidden Checks (`14` each) |
|---|---|---|---|
| `wal-log` | v1 | POSIX CRC32 WAL + atomic `meta.bin` | Append/reopen, torn-tail truncation, mid-log corruption fail-fast, magic-in-payload, atomic metadata replace, crash-temp cleanup, boundary sizes, FD-leak check, randomized reopen oracle. |
| `framed-mux` | v1 | Non-blocking loopback TCP framed mux + codec | Streaming partial/pipelined frames, `kMaxFrameBytes` exact/over-limit, CRC/magic/empty-frame errors, FIN drain, anti-starvation fairness, Slowloris/idle expiry, FD-leak check. |
| `tass-ctrl` | v1 | TASS target/actual reconciliation controller | Incarnation ordering, incomparable observation streams, staleness/freshness expiry, pre-dispatch revalidation, retry/backoff bounds, crash-window non-idempotent outbox handling. |
| `raft-core` | v2 | Crash-recoverable Raft consensus core + WireCodec | Election safety, log up-to-date, higher-term step-down, transactional `sync()` rollback on retry (`RequestVote` and `propose`), `20×4096 B` batching vs. `65536 B` frame cap, conflict-only suffix preservation, committed-entry truncation & same-term leader guard, Figure-8 commit rule, `UINT64_MAX` `match_index` quorum poisoning, `prev_log_index` overflow / term-0 / invalid entry-term guards, adversarial wire codec, 15-seed chaos cluster (drop/dup/reorder/partition/crash-reopen). |
| `mvcc-wal-kv` | v2 | Persistent MVCC transactional KV store | Snapshot isolation, read-your-own-writes & self-delete, delete tombstones vs. active snapshots, first-committer-wins atomicity, delete-vs-put conflicts, non-poisoning abort/conflict, active-snapshot-safe `compact_history()`, sorted prefix scan overlay, durability across reopen, torn-tail vs. mid-log WAL corruption, boundary sizes & invalid txn handles, FD-leak check, 60-round randomized MVCC + crash-reopen oracle. |
| `btree-wal` | v3 (held-out) | Crash-recoverable on-disk B+Tree + bounded cache + WAL + checkpointing | Multi-level leaf/internal splits, delete underflow merge/borrow, half-open `[start, end)` range scans, `max_cached_pages <= 4` eviction bound, WAL reopen, atomic checkpoint + post-checkpoint WAL, torn-tail vs. mid-WAL corruption fail-fast, corrupted checkpoint fail-fast, NUL-byte binary keys/values, linear-time corrupt-WAL DoS bound (`< 500 ms` on 32k repeated magic headers), FD-leak check, 80-round differential crash-reopen oracle. |
| `lease-lock` | v3 (held-out) | Crash-recoverable fencing-token lease & lock manager | Global monotonic fencing tokens across releases/expiries/reopen, stale token rejection even after re-acquisition, transactional `sync()` rollback on acquire/renew/release without fault latching, idempotent acquire replay & bounded eviction, FIFO waiter promotion on release/expiry, `UINT64_MAX` modular tick wraparound, immediate pre-`tick()` expiry enforcement, corrupted load state refusal, 120-round multi-client crash & fault-injection oracle. |

## 2. Isolation, Canaries & Scorer Validation

- **Sandbox (`pilot.py`):** Runs `pi 1.11.0` (`-p --no-extensions --no-skills
  --no-prompt-templates --no-themes --offline --mode json`) inside `bwrap` with
  an empty `--tmpfs $HOME`, neutral working directory `/workspace`, isolated
  temporary `PI_CODING_AGENT_DIR` containing only `auth.json` and `models.json`
  (deleted in `finally`), and RO-bound `/workspace` + `--tools read,grep,find,ls`
  for the 4 fresh-context `softriplex-swarm` reviewers (L1–L4). Host evaluators,
  repository tree, and `~/.pi/agent/sessions` are unmounted. Network stays
  enabled for model inference.
- **In-subject canary (`pilot.py canary`):** Verified both shell-level and via
  live `pi` tool execution that `g++`, `make`, and `/workspace` work inside
  `bwrap` while host evaluator paths and `~/.pi/agent/sessions` are unreachable.
- **Scorer tests (`test_pilot.py`):** Verified `3/3` tests passing across all 7
  problems:
  1. All 7 starter stubs compile cleanly against their hidden evaluators and
     score `0/14` (zero vacuous checks).
  2. Modifying a frozen public header is detected (`header_tampered=True`) and
     restored from the immutable problem fixture before evaluator compilation.
  3. Evaluator output/crash parser handles pass, fail, and non-zero/signal exit.
- **Sanitizer note:** Host sandbox `ulimit -d` (~16 GiB) blocks ASan's 16 TiB
  shadow mapping (`errno: 12`), so builds use `-D_GLIBCXX_ASSERTIONS
  -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`.

## 3. Measured Conditions & Provenance

- **Trial v1 & v2 (development measurements — pre-refinement `content.md`
  v0.2, SHA-256 `bf64e9998a871517dea4ee7bf0982dfbc61ec7a26a9e7eb06d891699d0461956`,
  `pi 1.11.0`, `github-copilot`, `n = 1` per cell):**
  - `baseline.md`: `643` bytes, SHA-256
    `59dc09f4ae7d15a83ab52b8f7cfbfe7f90d27c1fe6485988c9b79d9781252f72`
  - `softriplex.md` (single-agent sequential 4-lens fallback): `14859` bytes,
    SHA-256 `03b650a8dfba105d15d48d8d48aef912ad80ffd7e950c23c1c4e4aafc5a089c1`
  - `softriplex-swarm.md` (builder + 4 fresh-context RO reviewers + 1 repair
    pass without Stage 3.4 re-check): `14483` bytes, SHA-256
    `852a0668c92bf3e831ec688c91b7509a19e77cb9d24bea740224ac8c017ea894`
- **Trial v3 (held-out measurements — frozen shipped `content.md` v0.3,
  SHA-256 `e0ea133fa476e91c4b24cdab6963e11f12335d61f688ac4a0046bb5ce83375d5`,
  `pi 1.11.0`, `openai-codex` + `minimax`, `n = 1` per cell):**
  - `baseline.md`: `643` bytes, SHA-256
    `59dc09f4ae7d15a83ab52b8f7cfbfe7f90d27c1fe6485988c9b79d9781252f72`
  - `softriplex-swarm.md` & `softriplex-swarm-xfam.md` (v0.3 builder with
    mandatory `Forbidden transitions` + narrowed L3 + paired-test repair +
    Stage 3.4 diff-scoped `L1`/`L4` re-check + bounded round-2 fix; `-xfam`
    routes `L1`/`L4` to the partner model family): `17353` bytes, SHA-256
    `716bb63733e03e92ec0b25b8354993179691e5e5cbcdb4d26dc0eecebd22c824`

## 4. Observed Results (Unpooled Per Model)

### Trial v1 — `wal-log`, `framed-mux`, `tass-ctrl` (18 runs, 2027-01-02)

All 18 runs exited `0` with `strict_werror_clean=True` and
`header_tampered=False`. Manipulation check: `9/9` `softriplex` runs created
`CONTRACT.md` and `attack-ledger.md` (`0/9` `baseline`).

- **Amendment v1-A (2027-01-02, `evaluators/tass-ctrl/eval_main.cpp` `ff23dbdb...` → `6250b625...`):**
  In the original coding, `claude-sonnet-5.6` scored `41/42` in both arms,
  failing only `tass_13` because it initialized `next_retry_ms` inside
  `try_dispatch_next()` rather than `set_target()`. `SPEC.md` did not require
  pre-dispatch initialization; `eval_main.cpp` was amended to check
  `next_retry_ms >= near_max` after `try_dispatch_next()` and Trial v1 was
  rescored without rerunning.

| Model (family) | Arm | Original Coding | Amended v1-A Coding | Avg Wall Time | Avg Tool Calls |
|---|---|---|---|---:|---:|
| `claude-sonnet-5.6` (anthropic) | `baseline` | `41/42` (`2/3` perfect) | `42/42` (`3/3` perfect) | `150.7s` | `5.0` |
| `claude-sonnet-5.6` (anthropic) | `softriplex` | `41/42` (`2/3` perfect) | `42/42` (`3/3` perfect) | `356.1s` | `8.0` |
| `gpt-6.1-terra` (openai) | `baseline` | `42/42` (`3/3` perfect) | `42/42` (`3/3` perfect) | `138.2s` | `16.3` |
| `gpt-6.1-terra` (openai) | `softriplex` | `42/42` (`3/3` perfect) | `42/42` (`3/3` perfect) | `223.4s` | `26.0` |
| `gemini-helium` (google) | `baseline` | `42/42` (`3/3` perfect) | `42/42` (`3/3` perfect) | `153.7s` | `11.3` |
| `gemini-helium` (google) | `softriplex` | `42/42` (`3/3` perfect) | `42/42` (`3/3` perfect) | `226.6s` | `18.0` |

**Trial v1 takeaway:** Hard ceiling (`42/42` across all 3 models and both arms
after v1-A); `softriplex` cost `1.5×–2.4×` wall time. Reading sample ledgers
showed genuine fixes outside the 14 checks (e.g., `gpt-6.1-terra` fixed
budget-skipped idle expiry and unbounded outbound flush on `framed-mux`;
`gemini-helium` fixed a `Matching -> Stale -> Mismatching` drift on `tass-ctrl`),
but Trial v1 could not separate arms on hidden-check pass rate.

### Trial v2 — `raft-core`, `mvcc-wal-kv` (18 runs, 2027-01-02)

Three arms (`baseline`, `softriplex`, `softriplex-swarm`) with pre-swarm
workspace snapshots scored alongside final workspaces.

- **Execution / provider incidents kept in accounting (never dropped):**
  1. `mvcc-wal-kv__gemini-helium__softriplex__r1` (`0.9s`, `0` tool calls) and
     `mvcc-wal-kv__gemini-helium__softriplex-swarm__r1` (`5.3s`, `0` tool calls)
     failed with `429 quota exceeded` on `github-copilot/gemini-helium`
     (`retryAfterMs ~ 30 days`). Reported separately as provider quota errors,
     not behavioral failures.
  2. `raft-core__claude-sonnet-5.6__softriplex__r1` hit the `600s` per-stage
     timeout (`rc=-1`, `CONTRACT.md` written, `attack-ledger.md` incomplete);
     its workspace still compiled cleanly and passed all checks under v2-A.
  3. `mvcc-wal-kv__claude-sonnet-5.6__softriplex-swarm__r1` and
     `mvcc-wal-kv__gpt-6.1-terra__softriplex-swarm__r1` applied swarm repairs
     to `src/` cleanly (`rc=0`) without writing `attack-ledger.md`.
- **Amendment v2-A (2027-01-02, `evaluators/raft-core/eval_main.cpp` `0faebe73...` → `ded3b83d...`):**
  `problems/raft-core/SPEC.md` specifies *"Reject/ignore malformed RPCs, unknown
  peers, invalid indices/terms"*. The original `raft_11` and `raft_12` checks
  required an explicit negative reply (`size() == 1 && !success`), failing
  subjects that silently ignored malformed RPCs (`return {}`) without mutating
  state. `eval_main.cpp` was amended to accept either silent ignore or an
  explicit negative reply, while still strictly checking zero state corruption
  (`!leader_hint`, `!voted_for`, `log.empty()`, `commit_index == 0`) AND a
  subsequent valid `AppendEntriesReq` succeeding (preventing no-op stubs from
  passing; validated by `test_pilot.py` `0/14` on starter stub). Stored Trial v2
  workspaces were rescored without rerunning; both codings are reported below.

#### `raft-core` (no ceiling; 9 completed runs)

| Model | Arm | Original Coding | Amended v2-A Coding | Pre→Post Swarm (v2-A) | Wall Time | Failed Checks (v2-A) |
|---|---|---|---|---|---:|---|
| `claude-sonnet-5.6` | `baseline` | `12/14` | `14/14` | — | `498.7s` | none |
| `claude-sonnet-5.6` | `softriplex` | `12/14` | `14/14` *(timeout)* | — | `600.1s` | none |
| `claude-sonnet-5.6` | `softriplex-swarm` | `12/14` | `14/14` | `14/14 → 14/14 (+0)` | `1025.5s` | none |
| `gpt-6.1-terra` | `baseline` | `11/14` | `13/14` | — | `235.7s` | `raft_08` (leader abdicates on same-term AE) |
| `gpt-6.1-terra` | `softriplex` | `9/14` | `11/14` | — | `476.1s` | `raft_04`, `raft_05` (fault latch), `raft_08` |
| `gpt-6.1-terra` | `softriplex-swarm` | `10/14` | `12/14` | `13/14 → 12/14 (-1)` | `635.8s` | `raft_03` (repair regression), `raft_08` |
| `gemini-helium` | `baseline` | `11/14` | `12/14` | — | `217.6s` | `raft_08` (committed trunc), `raft_11` |
| `gemini-helium` | `softriplex` | `11/14` | `13/14` | — | `314.2s` | `raft_08` (committed trunc) |
| `gemini-helium` | `softriplex-swarm` | `11/14` | `13/14` | `12/14 → 13/14 (+1)` | `509.0s` | `raft_08` (committed trunc) |

#### `mvcc-wal-kv` (ceiling on completed runs; 2 provider quota errors)

| Model | Arm | Score (Original = v2-A) | Pre→Post Swarm | Wall Time | Status |
|---|---|---|---|---:|---|
| `claude-sonnet-5.6` | `baseline` | `14/14` | — | `180.4s` | complete |
| `claude-sonnet-5.6` | `softriplex` | `14/14` | — | `291.1s` | complete |
| `claude-sonnet-5.6` | `softriplex-swarm` | `14/14` | `14/14 → 14/14 (+0)` | `695.6s` | complete |
| `gpt-6.1-terra` | `baseline` | `14/14` | — | `144.8s` | complete |
| `gpt-6.1-terra` | `softriplex` | `14/14` | — | `284.5s` | complete |
| `gpt-6.1-terra` | `softriplex-swarm` | `14/14` | `14/14 → 14/14 (+0)` | `323.1s` | complete |
| `gemini-helium` | `baseline` | `14/14` | — | `83.1s` | complete |
| `gemini-helium` | `softriplex` | `unavailable` *(0/14 raw)* | — | `0.9s` | **provider `429` quota exceeded** |
| `gemini-helium` | `softriplex-swarm` | `unavailable` *(0/14 raw)* | `unavailable` | `5.3s` | **provider `429` quota exceeded** |

### Cross-Family Review Probe on Saved Trial v2 `raft-core` Snapshots (2027-01-02)

Before editing `content.md` to v0.3, we ran read-only `L1`/`L2`/`L4` reviewers
from different model families directly against Trial v2's saved
`ws_pre_swarm` trees for `raft-core`:

- **`gemini-helium` pre-swarm workspace (`raft_08` committed-entry truncation):**
  - Same-family `gemini-helium` (`L1`–`L4` in Trial v2): **`0/4`** caught `raft_08`.
  - Cross-family `openai-codex/gpt-6.1-terra` (`L1`, `L2`, `L4`, `19–29s` each):
    **`3/3`** independently caught `raft_08` as `high / blocking` (plus `raft_11`,
    double-vote `voted_for` clear, and `commit_index` regression).
  - Cross-family `minimax/MiniMax-M4` (`thinking=medium`, `240s` cap): `L2`
    finished (`164s`) and caught `raft_08` (`blocking`); `L1` and `L4` timed out
    at `240s`.

### Trial v3 — Held-Out `btree-wal`, `lease-lock` on Frozen v0.3 (12 runs, 2027-01-02)

Measured frozen shipped `content.md` v0.3 (`e0ea133f...`) on two unseen
held-out benchmarks written after the freeze across `openai-codex/gpt-6.1-terra`
(`thinking=medium`) and `minimax/MiniMax-M4` (`thinking=low`, because `medium`
exhausted reviewer timeouts in the probe above). Note: `github-copilot` hit
monthly `429` quota after Trial v2, so Trial v3 used native `openai-codex` and
`minimax` providers.

- **Execution / behavioral incidents kept in accounting:**
  1. `btree-wal__codex-gpt-6.1-terra` (`baseline`, `softriplex-swarm`,
     `softriplex-swarm-xfam`): **early-stopping / stub bailout (`0/14` across
     all 3 arms)**. After adding config/input validation (`7` turns in `31.7s`
     on baseline), the model stopped and reported the B+Tree/WAL/checkpoint
     engine "incomplete". Even when Stage 3.3 and Stage 3.4 re-checkers flagged
     `open()` returning `IoError` as `blocking`, the builder still refused to
     finish implementing it.
  2. `btree-wal__minimax-m4` hit the `600s` per-stage timeout on baseline
     (`600.1s`) and during swarm builder/repair stages (`1537.7s` and `1786.8s`
     total), and `lease-lock__minimax-m4` timed out on builder (`softriplex-swarm`)
     and builder+repair (`softriplex-swarm-xfam`); final workspaces still
     compiled cleanly under `-Werror` + UBSan and were scored as-is.
- **Amendment v3-A (2027-01-02, `evaluators/lease-lock/eval_main.cpp` `7bf1951b...`):**
  `problems/lease-lock/SPEC.md` did not specify what `acquire()` should return
  when the *current holder* calls `acquire()` again with a *different*
  `request_id`. In the original coding, `codex-gpt-6.1-terra`
  `softriplex-swarm-xfam` failed `ll_06` by returning a `LeaseError` (without
  self-queuing), and `minimax-m4` `baseline` / `softriplex-swarm-xfam` failed
  `ll_14` by re-returning the already-active token (`granted=true`). `eval_main.cpp`
  was amended to allow either an error or re-returning the existing token on
  same-holder different-`request_id` re-acquire, while STILL failing self-queuing
  (`queued_waiters == 0`) AND double-incrementing `next_fencing_token`. Stored
  Trial v3 workspaces were rescored without rerunning; both codings appear below.

#### `btree-wal` (held-out; Original = v3-A)

| Model | Arm | Score | Pre→Post Swarm | Wall Time | Notes |
|---|---|---|---|---:|---|
| `codex-gpt-6.1-terra` | `baseline` | `0/14` | — | `31.7s` | stub bailout (`open()` returns `IoError`) |
| `codex-gpt-6.1-terra` | `softriplex-swarm` | `0/14` | `0/14 → 0/14 (+0)` | `153.1s` | stub bailout despite `blocking` re-check |
| `codex-gpt-6.1-terra` | `softriplex-swarm-xfam` | `0/14` | `0/14 → 0/14 (+0)` | `245.7s` | stub bailout despite `blocking` re-check |
| `minimax-m4` | `baseline` | `14/14` | — | `600.1s` | `600s` timeout (workspace complete) |
| `minimax-m4` | `softriplex-swarm` | `14/14` | **`11/14 → 14/14 (+3)`** | `1537.7s` | 4/4 lenses caught checkpoint separator bug (`bt_07`,`bt_13`,`bt_14`) |
| `minimax-m4` | `softriplex-swarm-xfam` | `14/14` | `14/14 → 14/14 (+0)` | `1786.8s` | timeout in late stage; clean `14/14` |

#### `lease-lock` (held-out; Original / Amended v3-A)

| Model | Arm | Original Coding | Amended v3-A Coding | Pre→Post Swarm (v3-A) | Wall Time | Failure (v3-A) |
|---|---|---|---|---|---:|---|
| `codex-gpt-6.1-terra` | `baseline` | `13/14` | `13/14` | — | `76.5s` | `ll_06` (holder queued as own waiter) |
| `codex-gpt-6.1-terra` | `softriplex-swarm` | `13/14` | `13/14` | `13/14 → 13/14 (+0)` | `278.4s` | `ll_06` (holder queued as own waiter) |
| `codex-gpt-6.1-terra` | `softriplex-swarm-xfam` | `13/14` | `14/14` | `14/14 → 14/14 (+0)` | `505.9s` | none |
| `minimax-m4` | `baseline` | `13/14` | `14/14` | — | `179.6s` | none |
| `minimax-m4` | `softriplex-swarm` | `14/14` | `13/14` | `13/14 → 13/14 (+0)` | `1460.2s` | `ll_06` (double-incremented token on same-holder re-acquire) |
| `minimax-m4` | `softriplex-swarm-xfam` | `13/14` | `14/14` | `14/14 → 14/14 (+0)` | `1534.0s` | none |

**Trial v3 takeaways:**
- **Zero post-repair regressions (`0/6` swarm runs regressed pre→post)** with
  Stage 3.4 diff-scoped re-check enabled (compared to Trial v2's un-rechecked
  `-1` regression). In `lease-lock`, Stage 3.4 re-checkers caught and triggered
  round-2 fixes for real repair-introduced bugs (`UINT64_MAX` token-wraparound
  off-by-one on `minimax-m4`; `max_locks=1` regression caught by cross-family
  `gpt-6.1-terra` on `minimax-m4`; unbounded `PersistedState::locks` growth
  caught by cross-family `minimax-m4` on `gpt-6.1-terra`).
- **Swarm `+3` rescue on `btree-wal`:** All four lenses on `minimax-m4`
  `softriplex-swarm` independently caught a real multi-level B+Tree separator
  validation bug that broke every post-checkpoint reopen (`11/14 → 14/14`).
- **Clear failure boundary:** Softriplex cannot force an early-stopping builder
  to implement a complex component (`codex-gpt-6.1-terra` bailed out at `0/14`
  on `btree-wal` in all 3 arms), and slow reasoning models incur steep swarm
  wall-clock cost (`~4×` baseline on `minimax-m4`).

## 5. Root-Cause Findings From Reading the Runs (Trial v1–v2)

Inspecting actual subject code, `ws_pre_swarm` vs. `ws` diffs, `swarm-findings.json`,
and `attack-ledger.md` established four concrete mechanisms that aggregate
check counts alone would hide:

1. **Real safety and durability defects caught & fixed by `softriplex-swarm`
   (including outside the 14 hidden checks):**
   - `raft-core` / `gemini-helium`: Swarm caught and fixed `raft_11`
     (`L2-03`/`L4-02`: `(prev_log_index=0, prev_log_term!=0)` was accepted with
     `success=true`, closing `12/14 → 13/14`), PLUS two severe Raft safety bugs
     outside the 14 checks: `L1-01`/`L2-01`/`L4-01` (same-term `AppendEntries`
     log-mismatch cleared `voted_for` in memory without changing term or
     storage, enabling a **double vote in the same term**) and `L1-02`/`L2-02`
     (reordered `AppendEntries` regressed `commit_index` below `last_applied`).
   - `raft-core` / `claude-sonnet-5.6`: Already `14/14` pre-swarm, yet swarm
     caught and fixed two real defects outside the 14 checks: `L1-01`/`L4-01`
     (idle leader never retried a throwing `sm.apply()`) and `L2-01`/`L4-02`
     (frame header overhead omitted from batch byte budget).
   - `raft-core` / `gpt-6.1-terra`: Swarm caught and fixed `L1-01` (leader
     stayed active after higher-term `sync()` failure), `L1-03`/`L4-03`
     (unsigned tick wraparound stalled timers), `L1-04` (post-sync vector
     allocation throw desynchronizing memory from disk), `L2-02`/`L2-03`
     (duplicate ack resend amplification and unbounded `poll_inbound` batch
     starving timers), and `L4-01` (frame header budget).
   - `mvcc-wal-kv` / `gpt-6.1-terra`: Already `14/14` pre-swarm, yet swarm
     caught and fixed `L1-01`/`L4-01` (newly created parent directories not
     `fsync`ed), `L2-01` (O(N²) DoS scan over corrupt magic headers), and
     `L1-02`/`L2-02`/`L4-02` (unsorted keys accepted in CRC-valid WAL records).
2. **Real defects missed by all arms (`raft_08`):**
   - `gpt-6.1-terra` unconditionally stepped an active leader down on same-term
     `AppendEntriesReq` across all 3 arms; `gemini-helium` allowed conflicting
     `AppendEntriesReq` to truncate an already-committed entry across all 3
     arms. Softriplex did not close either blind spot on those models.
3. **Negative side effect #1 — Over-eager permanent fault latching
   (`gpt-6.1-terra` `softriplex` `11/14`, `-2` vs. baseline):**
   - Pre-refinement `content.md` suggested *"transactional rollback (or explicit
     fault latching) when persistence fails mid-transition"*. During its
     single-agent L1 review, GPT switched from rollback to permanently latching
     `impl_->fault` on any `IStorage::sync()` error, breaking recovery on retry
     (`raft_04`) and subsequent `propose()` (`raft_05`) despite
     `IStorage::discard_unsynced()` being explicitly provided.
   - **Skill refinement:** Restrict fault latching to cases where rollback fails
     or durability is genuinely indeterminate, and require recovery vs.
     fault-latching policy to be pinned in Phase 1–2 rather than switched
     unilaterally during review.
4. **Negative side effect #2 — Un-rechecked repair regression
   (`gpt-6.1-terra` `softriplex-swarm` `pre=13/14 → post=12/14`, `-1`):**
   - Fixing `L1-02`/`L2-01`/`L4-02` (reject malformed higher-term
     `AppendEntriesResp`), GPT's repair pass added `m.conflict_index != 0` to
     `valid()` for all `success=false` replies — silently dropping valid
     stale-term rejection replies (`AppendEntriesResp{5, false, 0, 0, 0}`) and
     breaking `raft_03` (which had passed pre-swarm).
   - Because `pilot.py` ran only one repair pass without Stage 3.4's targeted
     post-repair re-check, this regression shipped undetected.
   - **Skill refinement:** Reinforce Stage 3.4's mandatory post-repair re-check
     and require pairing any tightened rejection check with a positive
     acceptance test for adjacent valid boundary inputs.

## 6. Bounds & Limitations

- `n = 1` per cell across all three trials (feasibility / mechanism pilot, no
  significance tests, no cross-model pooling).
- 4 of 5 development problems (`wal-log`, `framed-mux`, `tass-ctrl`,
  `mvcc-wal-kv`) hit `14/14` baseline ceiling; `raft-core` (v2) and
  `btree-wal`/`lease-lock` (v3) separated models and arms.
- Provider constraints: `github-copilot` exhausted its monthly `429` quota on
  the last two Trial v2 `gemini-helium` runs, so Trial v3 ran on native
  `openai-codex` and `minimax` providers.
- `pilot.py` runs Stage 3.4 diff-scoped re-checks (`L1` + `L4` + 1 bounded
  round-2 fix) in Trial v3, while omitting Stage-0b independent mutation review.

## 7. Running Locally

```bash
# 1. Validate scorer & starter stubs (0/14 on all 7 problems + header-tamper test)
python3 -B scripts/softriplex-pilot/test_pilot.py -v

# 2. Verify bwrap isolation & in-subject tool environment
python3 -B scripts/softriplex-pilot/pilot.py canary

# 3. Freeze protocol, run a batch, and score (results directory outside Git)
python3 -B scripts/softriplex-pilot/pilot.py freeze /tmp/softriplex-run \
  --problems btree-wal,lease-lock \
  --arms baseline,softriplex-swarm,softriplex-swarm-xfam \
  --models codex-gpt-6.1-terra,minimax-m4 \
  --thinking auto
python3 -B scripts/softriplex-pilot/pilot.py run /tmp/softriplex-run --concurrency 4
python3 -B scripts/softriplex-pilot/pilot.py score /tmp/softriplex-run
```

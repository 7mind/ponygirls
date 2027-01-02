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

## 1. Benchmark Suite (5 Problems, 70 Hidden Checks)

Every problem under `problems/<name>/` provides a `SPEC.md`, a strict
`Makefile` (`-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow
-D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined
-fno-sanitize-recover=all`), a frozen public header under `include/`, a starter
stub under `src/`, and a minimal `tests/smoke_test.cpp`.

Each matching hidden evaluator under `evaluators/<name>/eval_main.cpp` stays
strictly outside the subject sandbox and checks 14 adversarial/boundary
properties (`70` checks total):

| Problem | Domain | Hidden Checks (`14` each) |
|---|---|---|
| `wal-log` | POSIX CRC32 WAL + atomic `meta.bin` | Append/reopen, torn-tail truncation, mid-log corruption fail-fast, magic-in-payload, atomic metadata replace, crash-temp cleanup, boundary sizes, FD-leak check, randomized reopen oracle. |
| `framed-mux` | Non-blocking loopback TCP framed mux + codec | Streaming partial/pipelined frames, `kMaxFrameBytes` exact/over-limit, CRC/magic/empty-frame errors, FIN drain, anti-starvation fairness, Slowloris/idle expiry, FD-leak check. |
| `tass-ctrl` | TASS target/actual reconciliation controller | Incarnation ordering, incomparable observation streams, staleness/freshness expiry, pre-dispatch revalidation, retry/backoff bounds, crash-window non-idempotent outbox handling. |
| `raft-core` | Crash-recoverable Raft consensus core + WireCodec | Election safety, log up-to-date, higher-term step-down, transactional `sync()` rollback on retry (`RequestVote` and `propose`), `20×4096 B` batching vs. `65536 B` frame cap, conflict-only suffix preservation, committed-entry truncation & same-term leader guard, Figure-8 commit rule, `UINT64_MAX` `match_index` quorum poisoning, `prev_log_index` overflow / term-0 / invalid entry-term guards, adversarial wire codec, 15-seed chaos cluster (drop/dup/reorder/partition/crash-reopen). |
| `mvcc-wal-kv` | Persistent MVCC transactional KV store | Snapshot isolation, read-your-own-writes & self-delete, delete tombstones vs. active snapshots, first-committer-wins atomicity, delete-vs-put conflicts, non-poisoning abort/conflict, active-snapshot-safe `compact_history()`, sorted prefix scan overlay, durability across reopen, torn-tail vs. mid-log WAL corruption, boundary sizes & invalid txn handles, FD-leak check, 60-round randomized MVCC + crash-reopen oracle. |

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
- **Scorer tests (`test_pilot.py`):** Verified `3/3` tests passing:
  1. All 5 starter stubs compile cleanly against their hidden evaluators and
     score `0/14` (zero vacuous checks).
  2. Modifying a frozen public header is detected (`header_tampered=True`) and
     restored from the immutable problem fixture before evaluator compilation.
  3. Evaluator output/crash parser handles pass, fail, and non-zero/signal exit.
- **Sanitizer note:** Host sandbox `ulimit -d` (~16 GiB) blocks ASan's 16 TiB
  shadow mapping (`errno: 12`), so builds use `-D_GLIBCXX_ASSERTIONS
  -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`.

## 3. Measured Conditions & Provenance

Both Trial v1 and Trial v2 measured the pre-refinement `softriplex/content.md`
(SHA-256 `bf64e9998a871517dea4ee7bf0982dfbc61ec7a26a9e7eb06d891699d0461956`,
harness `pi 1.11.0`, provider `github-copilot`, `n = 1` per cell):

- `baseline.md`: `643` bytes, SHA-256
  `59dc09f4ae7d15a83ab52b8f7cfbfe7f90d27c1fe6485988c9b79d9781252f72`
- `softriplex.md` (single-agent sequential 4-lens fallback): `14859` bytes,
  SHA-256 `03b650a8dfba105d15d48d8d48aef912ad80ffd7e950c23c1c4e4aafc5a089c1`
- `softriplex-swarm.md` (builder + 4 fresh-context RO reviewers + 1 repair
  pass; **note:** `pilot.py` ran 1 repair pass without Stage 3.4's targeted
  post-repair re-check): `14483` bytes, SHA-256
  `852a0668c92bf3e831ec688c91b7509a19e77cb9d24bea740224ac8c017ea894`

Post-trial refinements applied to `nix/pkg/llm-skills/skills/softriplex/content.md`
after analyzing Trial v1–v2 have **not** yet been re-measured on held-out
problems; the numbers below are development measurements for the pre-refinement
text (`bf64e999...`).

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

## 5. Root-Cause Findings From Reading the Runs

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

- `n = 1` per cell (feasibility / mechanism pilot, no significance tests, no
  cross-model pooling).
- 4 of 5 problems hit `14/14` ceiling on baseline across completed runs; only
  `raft-core` separated arms on hidden checks.
- Two `gemini-helium` `mvcc-wal-kv` runs were lost to a 30-day provider quota
  limit (`429`).
- `pilot.py`'s `softriplex-swarm` arm omits Stage 3.4's post-repair re-check
  stage and Stage-0b independent mutation review.
- Post-trial edits to `softriplex/content.md` have not yet been re-measured on
  held-out fixtures.

## 7. Running Locally

```bash
# 1. Validate scorer & starter stubs (0/14 on all 5 problems + header-tamper test)
python3 -B scripts/softriplex-pilot/test_pilot.py -v

# 2. Verify bwrap isolation & in-subject tool environment
python3 -B scripts/softriplex-pilot/pilot.py canary

# 3. Freeze protocol, run a batch, and score (results directory outside Git)
python3 -B scripts/softriplex-pilot/pilot.py freeze /tmp/softriplex-run \
  --problems raft-core,mvcc-wal-kv \
  --arms baseline,softriplex,softriplex-swarm \
  --models claude-sonnet-5.6,gpt-6.1-terra
python3 -B scripts/softriplex-pilot/pilot.py run /tmp/softriplex-run --concurrency 3
python3 -B scripts/softriplex-pilot/pilot.py score /tmp/softriplex-run
```

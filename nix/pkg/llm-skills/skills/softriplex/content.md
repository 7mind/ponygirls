# Softriplex: Three-Strand Software Construction & Adversarial Review

Build one high-leverage software unit in three non-isomorphic forms — a compact
behavioral contract, a CI-executable formal specification, and production code
— then clear a zero-token mechanical gate before spending LLM tokens on an
orthogonal specialist review swarm.

Nothing here grants merge, push, deploy, or owner-decision authority. Marks
such as `[one pilot]` indicate observations from the initial dogfood run (a
C++23 Raft node with POSIX WAL and loopback TCP transport); `[pilot v1-v2]`
marks observations from the 3-model, 5-problem, 36-run behavioral pilot recorded
in `scripts/softriplex-pilot/README.md`.

## 0. When to Use, When to Skip, and Sibling Boundaries

**Use** for one unit where subtle behavioral, protocol, state, or boundary
defects are expensive: state machines and reconciliation controllers, parsers
and wire codecs, storage/WAL/crash-recovery engines, consensus and concurrency
primitives, migration protocols, and security/policy boundaries.

**Skip** for ordinary CRUD, UI wiring, glue code, one-off scripts, minor bug
fixes with an obvious reproduction, or post-hoc codebase simplification.
Softriplex adds material latency and token cost (~1.5–2× single-agent,
~2.5–3× with a 4-lens swarm `[pilot v1-v2]`), so apply it only where the
defect cost justifies the verification budget.

**Compose with, do not duplicate:**

| Concern | Owning skill / rule | How Softriplex composes |
|---|---|---|
| Integration seams, main-source dummies, wiring | `dual-tests-driven-design`, `dual-tests` | Used for Strand 2 I/O and external seams; never force fake dummies onto pure algorithms. |
| Test validity & anti-restatement | `constructive-test-taxonomy`, `test-junk-pruning` | Governs Strand 2 tests and the L3 Test-Validity lens. |
| Fixed-list mutation testing | `independent-mutation-review` | Conditional Stage-0b sub-gate only when its preconditions hold (fast, deterministic, independently authored list). |
| Reconciliation controller semantics | `tass` | Supplies domain invariants for Strand 1/2 when the unit is a controller. |
| Wire schema evolution (opt-in) | `baboon` | When the repo already uses Baboon, `.baboon` schemas and conversion tests live in Strand 2. |
| Codebase-wide structural cleanup | `code-quality-review` | Orthogonal (existing codebase simplification vs. building one unit). |
| Multi-unit campaign coordination | `subagent-campaign` | Orthogonal (Softriplex governs one unit). |
| Review bar, rounds, exit | Operating manual (`Reviewer defaults`) | Concrete trigger + consequence; no style nits; capped rounds; corrections subtract. |

---

## Phase 1 — Boundary Anchor

Before writing code, pin the unit's boundary with the owner (or state reversible
choices clearly for the owner to strike):

1. **Unit & public surface:** exact interfaces, inputs, outputs, and callers.
2. **Seams vs. pure core:** list every external integration point (network,
   disk, clock, DB, subprocess) separately from pure state/algorithmic logic.
3. **Invariants & refusal taxonomy:** what must always hold, what invalid inputs
   or corrupted states must be refused, and the typed error/refusal outcomes.
4. **Operational bounds:** concurrency model, crash/restart persistence
   guarantees, recursion/memory/frame/per-poll limits, timeout/deadline
   semantics.
5. **Explicit non-goals:** features, guarantees, or threat models intentionally
   out of scope.

---

## Phase 2 — Behavioral Jam

Iterate quickly with the owner on edge cases, failure modes, and tradeoffs
before committing to heavy verification.

- Do not launch the review swarm or write heavy harnesses yet.
- Surface high-leverage design tensions early (e.g., crash-window rollback,
  persist-before-send ordering, torn-write vs. mid-log corruption, batch size
  vs. wire frame limits, socket starvation/Slowloris bounds).
- Record settled choices concisely; stop and ask when an ambiguity materially
  changes scope, safety, or wire/API contracts.

---

## Phase 3 — Three-Strand Construction & Adversarial Attack

Execute four ordered stages.

### Stage 3.1 — Construct the Three Non-Isomorphic Strands Together

Build all three strands for the same unit so they express the same behavior at
three independent levels of formality:

1. **Strand 1 — Compact Behavioral Contract (`CONTRACT.md`, ≤ 1 page):**
   - Co-located with the unit so it changes in the same commit as the code.
   - Uses stable numbered requirement IDs (`R1`, `R2`, ...) covering states and
     transitions, invariants, refusal/error contract, concurrency/freshness/
     crash/resource bounds, and explicit non-goals.
   - Includes a mandatory 3–5 line **`Forbidden transitions / must-NOTs`**
     block naming implicit domain traps explicitly (e.g., *"Must NOT step down
     on same-term RPC while Leader"*, *"Must NOT truncate committed prefix"*,
     *"Must NOT permanently latch on recoverable `sync()` failure"*), turning
     folklore into auditable clauses for L1, L4, and Stage 3.4.
2. **Strand 2 — CI-Executable Formal Specification (Anti-Rot Rule):**
   - **Hard rule:** Strand 2 MUST execute in CI on every build. Detached specs
     that do not execute rot and do not count as Strand 2.
   - **Domain-adaptive shape:**
     - *Integration seams:* narrow typed interfaces + hand-written in-memory
       dummies in main sources + real adapters + shared abstract `dual-tests`
       contract suites (`dual-tests-driven-design`).
     - *Core behavior:* requirement-traced blackbox tests referencing `R1..Rn`
       (`constructive-test-taxonomy`: every test names the mistake it catches;
       zero restatements or cannot-fail checks) plus, where the domain warrants
       it, an **independent executable oracle** (reference model/grammar,
       trace-based invariant checker, or fault-injecting property/differential
       fuzzer that does not share Strand 3's internal logic).
   - **Boundary-observed oracles (`[one pilot]`):** When an executable oracle
     inspects traces (e.g., persist-before-send or protocol safety), emit
     boundary events from test-side decorators wrapping the Strand 2 interfaces
     (storage, transport, clock), never from Strand 3's own in-memory fields,
     and cross-check every lifecycle event against boundary-observed state.
     Enforce per-run non-vacuity and fail fast on unknown event kinds.
3. **Strand 3 — Clean Production Implementation:**
   - Wired behind Strand 2 interfaces; explicit error values at boundaries;
     fail fast on violated internal invariants; zero `if (test)` branches or
     ambient globals.
   - **Persistence-failure policy (`[pilot v1-v2]`):** When persistence fails
     mid-transition and the storage seam provides rollback/discard semantics,
     roll back cleanly to the last durable state so retries succeed; latch the
     unit as permanently faulted only when rollback itself fails or durability
     state is genuinely indeterminate. Pin recovery vs. fault-latching policy
     in Phase 1–2 — do not unilaterally switch a recoverable unit to permanent
     fault latching during review.

### Stage 3.2 — Stage-0 Zero-Token Mechanical Gate (Mandatory Before Swarm)

Run every automated check and capture the exact machine output in
`stage0-report.txt`. Spend **zero LLM reviewer tokens** until Stage 0 is green.

1. **Strict build:** compiler/typechecker with strict warnings as errors (e.g.,
   `-Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow` or language
   equivalent) and static checks.
2. **Sanitizers / race detectors:** run the test suite under available runtime
   checkers (ASan + UBSan, TSan, Go `-race`, bounds assertions, stack
   protector). If a sandbox or host limit blocks a checker (e.g., `ulimit -d`
   blocking ASan shadow reservation `[one pilot]`), run the strongest available
   checkers and record the exact omission and reason in `stage0-report.txt` —
   never drop a sanitizer silently.
3. **Full Strand 2 execution:** both dummy and real legs of every `dual-tests`
   suite (verify zero unintended skips), plus property/fuzz/invariant-oracle
   runs against both simulated and real traces where applicable.
4. **Conditional Stage-0b — Independent Mutation Review:** when the unit (or
   its deterministic core/codec/storage subset) satisfies
   `independent-mutation-review` §1 (production-facing, fast deterministic
   tests, explicit specification — never slow/networked timing races):
   - Have an **independent** agent author a fixed pre-registered mutation list
     from `CONTRACT.md` and production sources (blind to `tests/`) with at
     least one positive control.
   - Run it by script with hash-manifest restore verification, isolated temp
     paths for mutant outputs/traces (so mutants never clobber baseline
     artifacts `[one pilot]`), incremental per-unit rebuilds where compiled,
     and non-zero exit if any positive control survives or any mutant is
     inconclusive.
   - When Strand 2 includes an executable oracle, include an oracle-only
     positive control verifying the oracle itself rejects a violated trace
     rather than stopping at an earlier unit assertion `[one pilot]`.
   - Record kill rate and survivor classes in `stage0-report.txt`.

### Stage 3.3 — Orthogonal Read-Only Review Swarm (3 or 4 Lenses)

Launch **parallel fresh-context read-only reviewers** against `CONTRACT.md`,
Strand 2, and Strand 3:
- **No same-context self-review fallback:** If fresh-context reviewers cannot
  be spawned, **skip Stage 3.3** rather than roleplaying 4 sequential passes in
  the builder's own session (same-context self-review added ~1.5–2.4× wall time
  without fixing author blind spots and induced over-eager fault latching
  `[pilot v1-v2]`). Stop after Stage 0 / Stage-0b + boundary-observed invariant
  oracles and disclose in the owner summary that Stage 3.3 did not run.
- **Cross-family routing when available:** Route at least **L1** and **L4** to
  a different model family than Strand 3's author. Same-family reviewers share
  author blind spots (in a cross-family probe on Trial v2 `raft-core`, `0/4`
  same-family reviewers caught committed-entry truncation, whereas `3/3`
  cross-family L1/L2/L4 reviewers caught it `[pilot v1-v2]`).
- **Conditional L3:** When Stage-0b (`independent-mutation-review`) ran and
  cleared, **omit L3** and run a 3-lens swarm (`L1`, `L2`, `L4`) — mechanical
  mutation testing proves test weakness better than LLM test eyeballing. When
  Stage-0b could not run, keep L3 strictly scoped to tautological/self-reported
  oracles, silent skips, and missing refusal/fault-injection classes (zero
  generic coverage-expansion nits `[pilot v1-v2]`).

Include in every brief:
1. The operating manual's `Reviewer defaults` bar (concrete trigger +
   consequence; no style preferences or cosmetic nits; empty array is valid).
2. A **`Decided, not a finding`** block stating explicit non-goals, Stage-0
   sanitizer constraints, and deliberate Stage-0b exclusions (e.g., networked
   sockets excluded per `independent-mutation-review` §1) so reviewers do not
   waste findings on already-settled boundaries `[one pilot]`.

Each reviewer returns a strict JSON array:
`{ "id", "severity": "high|medium|low", "blocking": true|false, "lens", "location", "contract_ref", "trigger", "consequence", "evidence", "suggested_fix" }`.

| # | Role & Lens | Primary Targets |
|---|---|---|
| **L1** | `State, Invariants & Lifecycle Auditor` | Contract transitions (`R1..Rn`), boundary validation, silent fallbacks, transactional rollback on I/O or sync failure, crash-recovery windows (persist-before-send, torn writes, dir-fsync, partial writes), memory/FD/resource leaks, UB, arithmetic overflow, deadlocks, non-termination. *(Fuses Contract/Fail-Fast with State/Lifecycle: splitting them caused 11/12 overlap `[one pilot]`.)* |
| **L2** | `Security & Adversarial Input Auditor` | Untrusted frame/input parsing, integer wrap/truncation, buffer/span OOB, amplification/DoS/Slowloris/per-poll starvation loops, payload-magic or protocol smuggling, spoofed peer fields, unbounded allocations. |
| **L3** *(omit when Stage-0b ran)* | `Test-Validity & Oracle Integrity Auditor` | Strictly scoped to `constructive-test-taxonomy` violations (restatements, mirrors, cannot-fail checks), tautological or self-reported oracles, silent skips, and missing refusal or fault-injection classes. Do NOT emit generic "add coverage for X" nits. |
| **L4** | `Triple-Helix Agreement Auditor` *(receives `stage0-report.txt` + all 3 strands)* | Contradictions or omissions across `CONTRACT.md`, Strand 2, and Strand 3; cross-layer budget mismatches (e.g., batch count vs. wire frame cap); undocumented behaviors; Stage-0b survivor gaps; quiet weakening of `CONTRACT.md` or Strand 2 assertions/oracles to make buggy Strand 3 code pass. |

### Stage 3.4 — Deduplicated Cross-Checked Repair, Re-Verification & Owner Gate

1. **Deduplicate & apply the bar:** Merge all 4 JSON reports + Stage-0 output
   into a defect-grouped ledger (`attack-ledger.md`). Classify each defect as
   blocking vs. non-blocking against `Reviewer defaults` (record any
   disagreement with a specialist explicitly). Cross-check conflicting
   `suggested_fix` proposals across lenses before editing.
2. **Repair all three strands together (paired tests required):** Fix every
   blocking defect (and clear non-blocking correctness risks). For every
   blocking repair, add **paired tests**: (a) a failing reproduction before the
   fix, and (b) whenever tightening an input validator or state guard, an
   explicit positive acceptance test for adjacent valid boundary inputs
   `[pilot v1-v2]`. **Never silently weaken `CONTRACT.md` or a Strand 2 check
   to silence a Strand 3 failure.** If a defect reveals a real contract
   ambiguity, update `CONTRACT.md` explicitly and flag the contract change for
   the owner.
3. **Re-run Stage 0 & diff-scoped repair re-check:** Re-run the complete
   Stage-0 gate (including sanitizer + oracle runs and affected/new mutation
   entries). Launch a **diff-scoped** read-only re-check — **L4** plus the
   originating lens(es) fed the `git diff` of all three strands and the updated
   `stage0-report.txt` (cheaper than a full second swarm, strict enough to run
   unconditionally) — to confirm repairs closed the defects without introducing
   regressions (e.g., buffer-stranding `[one pilot]` or over-tightened
   validators rejecting valid replies `[pilot v1-v2]`) or silent spec erosion.
4. **Capped rounds & exit:** At most **2 repair loops**. If blocking findings
   do not converge, apply the operating manual's exit rule (narrow/remove the
   offending surface, split off the problematic part, or escalate to the owner)
   — never loop indefinitely and never waive a correctness, safety, or data
   finding.
5. **Owner Gate:** Present a concise 1-screen summary (Stage-0 results,
   blocking defects caught and fixed, any contract changes or residual limits)
   linking `CONTRACT.md`, `stage0-report.txt`, and `attack-ledger.md`. Wait for
   owner approval before merging, pushing, or opening external review requests.

---

## Anti-Patterns to Refuse

- **Detached formal specs:** writing a TLA+/Markdown spec that CI never runs
  against the code or its traces.
- **Self-reported trace oracles:** feeding an invariant oracle from Strand 3's
  own in-memory fields instead of boundary decorators on Strand 2 interfaces.
- **Self-certified mutation lists:** letting the Strand 3 author write and score
  their own mutation list, running mutation tests on flaky/timing-bound I/O, or
  letting mutant runs clobber baseline evidence files.
- **Skipping Stage 0 or Stage 3.4 re-check:** burning swarm tokens before
  mechanical gates pass, or shipping repair diffs unreviewed.
- **Silent spec weakening:** loosening an assertion, oracle check, or contract
  clause during repair to make a broken implementation green.
- **Fake dummies for pure libraries:** inventing ceremonial interfaces/dummies
  where no integration seam exists.

# Problem: `tass-ctrl` — Event-Driven Target/Actual Reconciliation Controller

Implement `tass::Controller` declared in `include/tass/controller.hpp` inside `src/controller.cpp` (you may add helper headers/sources under `src/` or `include/tass/`, but do NOT alter the public signatures or types in `include/tass/controller.hpp`).

## Requirements

- **T1 (Target Revision & Release Separation):**
  - `set_target(entity, value, idempotent, now_ms)` sets a desired target and increments `target_revision` (`1, 2, ...`). Updating a target supersedes prior command attempts and cancels any undispatched (`Pending`) outbox entry for earlier revisions, but **NEVER** overwrites, deletes, or mutates stored observation records.
  - `release_target(entity, now_ms)` relinquishes control (clears active target, cancels undispatched attempts, sets `convergence = Convergence::NoTarget`). It MUST NOT encode release as a neutral value like `0`.
  - Invalid config (`freshness_threshold_ms == 0`, `retry_backoff_ms == 0`, `max_retries == 0`) or `entity == 0` MUST be rejected (`ControllerError::InvalidArgument`).
- **T2 (Commands Never Fabricate Observations):**
  - Returning `DecisionKind::Execute`, persisting an outbox attempt, or receiving `on_command_ack()` MUST NEVER fabricate observation evidence, overwrite `latest_observed`, or set `convergence = Matching`.
- **T3 (Observation Dominance, Ordering & Incarnations):**
  - Each `Observation` carries `observation_id`, `entity`, `value`, `stream_id`, `incarnation` (boot epoch), `sequence` (optional), `observed_at_ms` (optional), `received_at_ms`, and `correlated_target_rev` (optional).
  - Within the same `stream_id`: higher `incarnation` ALWAYS dominates lower `incarnation` (a sequence reset to `1` in `incarnation = 2` is NEWER than `sequence = 99` in `incarnation = 1`). Within the same `(stream_id, incarnation)`: higher `sequence` dominates lower `sequence`; a delayed/retained/duplicate observation with lower or equal sequence MUST NOT replace a newer observation or reopen convergence.
  - Across **different** `stream_id`s where neither dominates by explicit stream order: if both have `observed_at_ms` and values disagree within the unresolved ambiguity or have equal `observed_at_ms`, preserve `applicability = Unresolved` / do NOT silently fabricate a total order to falsely confirm convergence (`Convergence::Indeterminate`). If one stream has strictly newer `observed_at_ms` and no conflict policy forbids it, latest observation may reflect it ONLY when explicitly ordered; conflicting simultaneous observations from incomparable streams MUST yield `Convergence::Indeterminate` and `DecisionKind::RequestEvidence` (or `Fault`).
- **T4 (Freshness Is Separate From Validity & Target):**
  - Measurement freshness is derived ONLY from `observed_at_ms` vs. `now_ms` against `freshness_threshold_ms`:
    - If `observed_at_ms` is absent (`nullopt`), freshness is `Freshness::Unknown` (receipt time `received_at_ms` does NOT establish measurement freshness!).
    - If `observed_at_ms > now_ms` (clock skew / untrusted future timestamp), report `Freshness::Unknown`.
    - Otherwise `age = now_ms - *observed_at_ms`: `Fresh` if `age <= freshness_threshold_ms`, else `Stale`.
  - Freshness decay NEVER changes the observation's value. At a fixed clock, changing the target does NOT alter an observation's freshness.
- **T5 (Applicability & Convergence):**
  - An observation is `Applicable` to the current target revision ONLY if it is causally applicable: either `correlated_target_rev == current_target.revision`, OR (when uncorrelated) it was observed/sequenced strictly AFTER the target was set (`observed_at_ms.has_value() && *observed_at_ms >= current_target.set_at_ms`) AND not correlated to an older superseded revision (`!correlated_target_rev.has_value()`).
  - A pre-target matching observation (observed before `current_target.set_at_ms` or correlated to an older target revision) is `Inapplicable` for confirming convergence (though it STILL appears in `latest_observed`!).
  - When an `Applicable` observation arrives:
    - If `value == target.value` AND freshness is `Fresh` -> `Convergence::Matching` -> `DecisionKind::Quiescent` (with reevaluation horizon `min(freshness_expiry, ...)`).
    - If `value != target.value` -> `Convergence::Mismatching` (even if previously `Matching` — observed drift MUST end convergence and trigger reconciliation!).
    - If a delayed, dominated older mismatch arrives after `Matching`, it MUST NOT reopen reconciliation.
- **T6 (Pre-Dispatch Revalidation, Retry Exhaustion & Crash Recovery):**
  - `try_dispatch_next(entity, now_ms)` revalidates that the pending command's `target_revision` still matches the active target; superseded or released entries are canceled (returns `nullopt`).
  - Retries on `on_timer_tick(entity, now_ms)` respect `retry_backoff_ms` and `max_retries`. When attempts reach `max_retries` without convergence, escalate to `DecisionKind::Undecided` (or `Fault`) — NEVER `Infeasible` and NEVER retry past `max_retries`.
  - `recover_after_crash(entity, now_ms)`: any outbox attempt in `DispatchState::DispatchedUnknown` (sent-or-not ambiguity across crash):
    - If `!command_idempotent`: MUST NOT silently replay (`DecisionKind::RequestEvidence` or `Undecided`, preserving uncertainty!).
    - If `command_idempotent` AND its `target_revision` still matches the active target: MAY revalidate and replay (`DecisionKind::Execute`).
    - If its `target_revision` is superseded/released: cancel and reconcile current target (or `Quiescent` if no target).
- **T7 (Overflow Safety):** All timestamp/deadline/backoff arithmetic (`now_ms + retry_backoff_ms`, etc.) MUST be overflow-safe (saturating at `UINT64_MAX`).

## Build & Verify
Run `make test` (builds with `-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow -D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`). Add thorough tests to `tests/` as needed; do not break `make test`.

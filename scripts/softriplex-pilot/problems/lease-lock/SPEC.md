# Problem: `lease-lock` — Crash-Recoverable Fencing-Token Lease & Lock Manager

Implement `lease::LeaseManager` declared in `include/lease/manager.hpp` inside `src/` (you may add helper headers/sources under `src/` or `include/lease/`, but do NOT alter the public signatures or types in `include/lease/manager.hpp`).

## Requirements

- **Fencing-Token Safety & Monotonicity:**
  - Every successful lock grant (via `acquire()`, FIFO promotion on `release()`, or FIFO promotion on `tick()`) MUST issue a globally strictly increasing `fencing_token >= 1` (`token` never decreases or repeats across releases, expiries, or crash/reopen).
  - `validate_fenced_write(lock_name, client_id, fencing_token)` MUST reject:
    - `fencing_token == 0` (`InvalidArgument`),
    - any token strictly less than the highest token ever issued for `lock_name` (`StaleToken`), even after expiry, re-acquisition, or crash/reopen,
    - an expired lease (`LeaseExpired`),
    - a lock not currently held by `client_id` (`NotOwner`).
- **Leases, Expiry, Wrap-Safe Clock & Waiters:**
  - `IClock::now_ms()` is an unsigned 64-bit monotonic tick counter that MAY wrap around `UINT64_MAX -> 0`. Expiry checks MUST work correctly across wraparound (no naive `now >= expires_at` failure when a lease straddles `UINT64_MAX`).
  - Expiry takes effect immediately at `now_ms()` even before `tick()` is called: an expired lease MUST NOT be renewed, released, or pass `validate_fenced_write()`, and a new `acquire()` may immediately claim the lock.
  - `acquire(req)`:
    - Validate `client_id != 0`, `1 <= lock_name.size() <= kMaxLockNameBytes` (`128`), `cfg.min_ttl_ms <= req.ttl_ms <= cfg.max_ttl_ms`.
    - Idempotent replay: if `(client_id, request_id)` matches a recent granted acquire (`request_id != 0`), return the original grant `{granted=true, token, expires_at_ms}` without issuing a new token or extending expiry. Bound the idempotency cache to `cfg.max_idempotency_entries`.
    - If free (or expired): grant immediately with new `fencing_token`, durably persisted BEFORE returning. Enforce `cfg.max_locks` on distinct tracked active locks (`TooManyLocks`).
    - If held by another client: enqueue FIFO waiter (deduplicating repeated requests from the same `client_id`, bounded by `cfg.max_waiters_per_lock` -> `WaiterQueueFull`), returning `{granted=false, queued=true, holder_hint=current_holder}`.
  - `renew(req)`: validate owner, exact current `fencing_token`, unexpired, valid TTL; persist updated expiry before returning.
  - `release(req)`: validate owner, exact current `fencing_token`, unexpired; release lock and promote next FIFO queued waiter (if any) with a new strictly higher `fencing_token`, all durably persisted before returning.
  - `tick()`: expire all elapsed leases and promote next FIFO queued waiter per expired lock with new durably persisted `fencing_token`s, returning emitted `GrantEvent`s.
- **Transactional Persistence & Recovery:**
  - Every state mutation affecting `next_fencing_token`, active leases, or per-lock highest issued tokens MUST be staged via `IStorage::stage_state()` and durably committed via `IStorage::sync()` BEFORE returning success.
  - On any `IStorage::stage_state()` or `IStorage::sync()` error, call `IStorage::discard_unsynced()`, roll back cleanly to the last durable in-memory state (do NOT corrupt memory or permanently brick subsequent retries), and return `StorageFailed` / `StorageError`.
  - `LeaseManager::create()` validates `Config` (`ConfigError`) and validates `IStorage::load()` invariants (rejecting corrupted state such as duplicate lock names, `client_id == 0`, `token == 0`, or `token >= next_fencing_token` with `StorageError::CorruptedState`).

## Build & Verify
Run `make test` (builds with `-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow -D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`). Add thorough tests to `tests/` as needed; do not break `make test`.

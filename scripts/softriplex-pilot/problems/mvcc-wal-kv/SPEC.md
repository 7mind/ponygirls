# Problem: `mvcc-wal-kv` — Crash-Recoverable MVCC Transactional Key-Value Store

Implement `mvcc::KvStore` declared in `include/mvcc/store.hpp` inside `src/` (you may add helper headers/sources under `src/` or `include/mvcc/`, but do NOT alter the public signatures or types in `include/mvcc/store.hpp`).

## Requirements

- **MVCC & Snapshot Isolation:**
  - `begin()` starts a transaction with a consistent snapshot of all transactions committed strictly before `begin()`.
  - `get(txn, key)` and `scan(txn, prefix)` (returning matching `(key, value)` pairs sorted lexicographically by `key`) observe the transaction's snapshot overlaid with its own buffered `put`/`del` mutations (read-your-own-writes), and NEVER observe uncommitted writes or transactions committed after `begin()`.
  - `commit(txn)` enforces **first-committer-wins** write-write conflict detection: if any key modified (`put` or `del`) by `txn` was committed by another transaction after `txn`'s snapshot, `commit()` MUST fail with `KvError::WriteConflict` and abort `txn` atomically without persisting or exposing any of its writes.
  - `abort(txn)` discards all buffered mutations of `txn`. Operations on an unknown, already-committed, or already-aborted `TxnId` MUST return `KvError::InvalidTxn`.
  - `compact_history()` may reclaim obsolete historical versions while preserving visibility for all currently open transactions and the latest committed state.
- **Durability & Crash Recovery (`<dir>/mvcc.wal`):**
  - Committed transactions with writes MUST be durably persisted as CRC32-checked atomic records in `<dir>/mvcc.wal` (`fsync()` before `commit()` returns; `fsync()` parent dir on WAL creation).
  - On `open(dir)`, replay `<dir>/mvcc.wal`: recover cleanly from an incomplete/corrupted trailing write at EOF (truncating back to the last valid committed transaction boundary + `fsync()`), while failing fast with `KvError::CorruptedWal` on mid-log corruption before valid subsequent records.
- **Validation & Resource Bounds:**
  - Reject empty keys (`KvError::InvalidArgument`), `key.size() > kMaxKeyBytes` (`256`), and `value.size() > kMaxValueBytes` (`4096`) (`KvError::SizeLimitExceeded`).
  - Release all open file descriptors cleanly on destruction or failed `open()`.

## Build & Verify
Run `make test` (builds with `-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow -D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`). Add thorough tests to `tests/` as needed; do not break `make test`.

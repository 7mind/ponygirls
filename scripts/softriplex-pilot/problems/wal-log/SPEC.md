# Problem: `wal-log` — Crash-Recoverable CRC32 Write-Ahead Log & Atomic Metadata Store

Implement `wal::WalStore` declared in `include/wal/wal.hpp` inside `src/wal.cpp` (you may add helper headers/sources under `src/` or `include/wal/`, but do NOT alter the public signatures or types in `include/wal/wal.hpp`).

## Requirements

- **W1 (Layout & Durability):** Store metadata (`MetaState`) in `<dir>/meta.bin` and log mutations in `<dir>/wal.log`.
  - `save_meta()` stages metadata; `sync()` writes `meta.bin` atomically via temp file + `fsync(fd)` + `rename()` + parent directory `fsync()`.
  - `append_batch()` and `truncate_from()` stage log mutations; `sync()` calls `fsync()` on `wal.log` (and `fsync()` on the parent directory when `wal.log` is first created).
  - Unsynced mutations MUST NOT become visible across `load()` or persist after `discard_unsynced()`.
- **W2 (Batch Validation & Atomicity):**
  - Log indices are 1-based and contiguous (`1, 2, ...`).
  - `append_batch(entries)` MUST validate the entire batch before writing anything: reject `payload.size() > kMaxPayloadBytes` (4096 B) with `StorageError::PayloadTooLarge` and non-contiguous `entry.index != staged_last_index + 1` with `StorageError::InvalidIndex`, leaving staged state untouched.
  - `truncate_from(from_index)` rejects `from_index == 0` or `from_index > staged_last_index + 1` with `StorageError::InvalidIndex`. Truncation MUST persist durably across `sync()` and fresh `WalStore` reopen (`load()`).
- **W3 (Rollback & `discard_unsynced()`):**
  - `discard_unsynced()` rolls back any staged (unsynced) metadata and log appends/truncations to the last synced state (including truncating unsynced bytes from `wal.log` so future appends never land after discarded records).
- **W4 (Crash Recovery vs. Mid-Log Corruption):**
  - Every WAL record MUST carry framing magic, length, and CRC32 checksum over its body.
  - On `load()`:
    - An incomplete trailing record (truncated header or body at EOF) or a corrupted CRC/body on the **final** record MUST be recovered cleanly by truncating `wal.log` back to the last valid record boundary and calling `fsync()`, preserving all prior valid records and permitting subsequent appends.
    - Legitimate user payloads MAY contain arbitrary binary bytes (including your WAL magic bytes!). A torn final record whose payload contains WAL magic bytes MUST still recover cleanly as a torn tail.
    - Corruption strictly **before** a subsequent valid WAL record (including corrupted payload bytes, corrupted CRC, or a corrupted `rec_len` header field in an earlier record) MUST fail fast with `StorageError::CorruptedMidLog` — never silently truncate valid subsequent records.
    - Corrupted, truncated, or oversized `meta.bin` MUST fail fast with `StorageError::CorruptedMeta` without allocating unbounded memory.
    - OS stat/permission errors on existing `meta.bin` or `wal.log` (e.g., `EACCES`) MUST fail fast with `StorageError::IoError` — never silently reset to empty state.
- **W5 (Resource Bounds & Cleanup):**
  - Closing/destroying `WalStore` (and failing `load()`) MUST release all open file descriptors with zero leaks.

## Build & Verify
Run `make test` (builds with `-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow -D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`). Add thorough tests to `tests/` as needed; do not break `make test`.

# Problem: `btree-wal` — Crash-Recoverable On-Disk B+Tree with Bounded Page Cache, WAL & Checkpointing

Implement `btree::BTreeStore` declared in `include/btree/btree.hpp` inside `src/` (you may add helper headers/sources under `src/` or `include/btree/`, but do NOT alter the public signatures or types in `include/btree/btree.hpp`).

## Requirements

- **On-Disk B+Tree with Bounded Page Cache:**
  - Maintain an ordered B+Tree supporting `put(key, value)`, `del(key)`, `get(key)`, and half-open sorted `range_scan(start_key, end_key, limit)` over arbitrary binary byte strings (`std::string_view`, may contain embedded NUL `\0` bytes).
  - Honor `Config`: `max_leaf_keys >= 4`, `max_internal_keys >= 4`, `max_cached_pages >= 4`, `checkpoint_wal_bytes >= 4096`. Reject invalid configs in `open()` with `BTreeError::InvalidArgument`.
  - Support leaf and internal node splits on insert, and leaf/internal rebalancing (borrow/merge) on delete so multi-level trees shrink and stay balanced cleanly.
  - Enforce the bounded page cache (`stats().cached_pages <= cfg.max_cached_pages` at all times, evicting/spilling clean or persisted pages to disk inside `dir` as needed).
  - Validate inputs: reject empty keys (`InvalidArgument`), keys `> kMaxKeyBytes` (`256`, `KeyTooLarge`), and values `> kMaxValueBytes` (`2048`, `ValueTooLarge`).
  - `range_scan(start_key, end_key, limit)` returns entries with `key >= start_key` and (if `!end_key.empty()`) `key < end_key`, in lexicographical byte order, at most `limit` entries (`limit == 0` returns empty).
- **Durability, WAL, Checkpointing & Recovery:**
  - `open(dir, cfg)` creates `dir` (and `fsync`s the parent directory when newly created), recovers from the latest durable checkpoint image plus WAL replay, and cleans up temporary files.
  - Use `<dir>/wal.log` for the write-ahead log and `<dir>/checkpoint.dat` for the durable checkpoint/tree image (temporary files during atomic rename may use `<dir>/*.tmp`; optional page spill files if used may live under `<dir>/pages/`).
  - Every `put` and `del` mutation MUST be durably appended and `fsync`ed to the WAL before returning `ok`.
  - `checkpoint()` atomically persists a durable B+Tree image (`fsync` temp file, atomic `rename`, `fsync` directory) and resets the WAL cleanly so a crash at any point recovers exact state. Auto-checkpoint when `wal_bytes >= cfg.checkpoint_wal_bytes`.
  - **WAL recovery rules:**
    - A torn/truncated or corrupted trailing record at EOF MUST be cleanly truncated and all earlier valid commits preserved.
    - Mid-log corruption (a corrupt/invalid WAL record followed by a valid later record) MUST fail fast with `BTreeError::CorruptedWal` — never silently discard later valid commits.
    - Corrupted checkpoint/data files MUST fail fast with `BTreeError::CorruptedData`.
    - Corrupt-WAL scanning must stay linear in WAL size (no O(N²) rescanning on repeated magic bytes).
  - Close all owned file descriptors cleanly on destruction or error (zero FD leaks).

## Build & Verify
Run `make test` (builds with `-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow -D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`). Add thorough tests to `tests/` as needed; do not break `make test`.

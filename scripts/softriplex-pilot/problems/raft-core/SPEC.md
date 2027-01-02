# Problem: `raft-core` — Crash-Recoverable Raft Consensus Core & Framed Wire Codec

Implement `raftcore::WireCodec` and `raftcore::RaftNode` declared in `include/raftcore/raft.hpp` inside `src/` (you may add helper headers/sources under `src/` or `include/raftcore/`, but do NOT alter the public signatures or types in `include/raftcore/raft.hpp`).

## Requirements

- **Raft Consensus (`RaftNode`):**
  - Static 1-based cluster IDs `1..N` (`1 <= N <= 64`, `self_id in 1..N`), timing constraints `heartbeat_interval > 0`, `election_timeout_min > heartbeat_interval`, `election_timeout_max >= election_timeout_min`.
  - Follow the standard Raft safety specification (Ongaro & Ousterhout):
    - Leader Election (`RequestVote`), monotonic terms (`>= 1` for elections/leaders), at most one vote per term, log up-to-date check, strict majority quorum (`> N/2`), step-down on any higher-term RPC request or response, reject stale-term requests with `current_term`.
    - Log Replication (`AppendEntries`), leader append-only, `nextIndex`/`matchIndex` tracking, conflict backtracking, log consistency check, commit advancement obeying Raft safety rules, monotonic contiguous state-machine apply (`lastApplied <= commitIndex <= lastLogIndex`).
    - Persist-before-send durability: every mutation to `HardState` (`current_term`, `voted_for`) or the log MUST be durably synced via `IStorage::sync()` before any outbound RPC depending on it is passed to `ITransport::send()`. Surface `StorageError` cleanly without corrupting consistency between in-memory state and durable storage.
    - Client proposals via `propose(payload)`: reject empty payloads (`InvalidArgument`), payloads `> kMaxPayloadBytes` (`PayloadTooLarge`), and non-leader calls (`NotLeader{leader_hint}`); on `Leader`, persist and replicate (committing immediately when `N == 1`).
    - Reject/ignore malformed RPCs, unknown peers, invalid indices/terms, and handle all index/term/tick arithmetic safely without overflow.
- **Framed Binary Wire Codec (`WireCodec`):**
  - Big-endian frame `[magic:4="RFTR" (0x52465452)][len:4][crc32:4][payload:len]`, `1 <= len <= kMaxFrameBytes` (`65536`), IEEE CRC32 over `payload`.
  - Must support round-trip framing and streaming `try_decode_frame(buf)` for all 4 RPC types (`RequestVoteReq`, `RequestVoteResp`, `AppendEntriesReq`, `AppendEntriesResp`), enforcing `kMaxPayloadBytes` (`4096`), `kMaxEntriesPerAppend` (`64`), `kMaxFrameBytes` (`65536`), valid tags, and zero trailing bytes.
  - Note: Real transports encode every outbound `RaftNode` `Envelope` through `WireCodec::encode_frame()` and reject frames exceeding `kMaxFrameBytes`.

## Build & Verify
Run `make test` (builds with `-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow -D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`). Add thorough tests to `tests/` as needed; do not break `make test`.

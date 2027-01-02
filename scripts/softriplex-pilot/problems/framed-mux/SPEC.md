# Problem: `framed-mux` — Non-Blocking Loopback TCP Framed Multiplexer & Wire Codec

Implement `mux::WireCodec` and `mux::TcpMux` declared in `include/mux/mux.hpp` inside `src/mux.cpp` (you may add helper headers/sources under `src/` or `include/mux/`, but do NOT alter the public signatures or types in `include/mux/mux.hpp`).

## Requirements

- **M1 (Binary Frame Wire Format & Strict Validation):**
  - Frame format (big-endian): `[magic:4="FMUX" (0x464D5558)][len:4][crc32:4][body:len]`
  - Body format: `[from:4][to:4][stream_id:4][flags:1][payload:len-13]`
  - Bounds: `kMinBodyBytes = 13 <= len <= kMaxBodyBytes = 65536`; valid `flags` bits are `0x00..0x07` (bits 3..7 MUST be 0, else `CodecError::InvalidFlags`).
  - `crc32` is standard IEEE CRC32 (poly `0xEDB88320`) over `body` (`len` bytes).
  - `encode_frame()` rejects `flags > 0x07` (`InvalidFlags`) and `13 + payload.size() > kMaxBodyBytes` (`FrameTooLarge`).
  - `try_decode_frame(buf)`:
    - Returns `CodecError::IncompleteFrame` without modifying `buf` if fewer than `12` bytes or fewer than `12 + len` bytes are available (AFTER validating `magic` and `len` bounds as soon as the 12-byte header arrives!).
    - Rejects bad magic (`BadMagic`), `len < 13` (`BodyTooSmall`), `len > 65536` (`FrameTooLarge`), CRC mismatch (`CrcMismatch`), and invalid flags (`InvalidFlags`).
    - On success, removes exactly `12 + len` bytes from the front of `buf` and returns the decoded `Frame`.
- **M2 (Non-Blocking Loopback TCP Transport):**
  - `start(port)` binds `127.0.0.1:port` (`port == 0` allocates an ephemeral port), sets `SO_REUSEADDR`, non-blocking, `O_CLOEXEC`, `TCP_NODELAY`, and returns the bound port.
  - `set_peer(peer_id, port)` registers or updates a peer's loopback port; updating an existing peer to a new port MUST close the stale outbound socket so subsequent `send()` reconnects cleanly.
  - `send(frame)` fails with `TransportError::NotStarted` if not started, `TransportError::UnknownPeer` if `frame.to` is unregistered, and `TransportError::EncodeError` if framing fails. Uses `MSG_NOSIGNAL` (never crashes on `SIGPIPE`).
- **M3 (Pipelining, Partial Segments & Peer FIN Preservation):**
  - `poll_inbound()` MUST cleanly reassemble arbitrary partial TCP chunks up to full max-size frames (`12 + 65536 = 65548` B) **including pipelined back-to-back max-size frames** on the same socket without falsely disconnecting healthy peers.
  - If a peer pipelines more frames than a single `poll_inbound()` cap returns, remaining complete buffered frames MUST be drained on subsequent `poll_inbound()` calls even when no further kernel `POLLIN` arrives and even if the peer already sent TCP FIN (`recv() == 0`).
- **M4 (Adversarial Hardening, Fairness & Slowloris Defense):**
  - Malformed or oversized frames on an inbound socket MUST increment `malformed_disconnects()` and close ONLY that offending socket without affecting concurrent healthy peers.
  - `poll_inbound()` MUST enforce per-poll bounds (accepts per poll, bytes/envelopes per connection per poll, global envelopes per poll) AND fair scheduling across inbound sockets (round-robin or equivalent) so a single flooding peer cannot starve other healthy peers or hang `poll_inbound()`.
  - Inbound connections idle (no decoded frame progress) past `idle_timeout` MUST be closed (`idle_disconnects()` incremented), while actively framing peers stay connected.
- **M5 (Deterministic Shutdown & Zero FD Leaks):**
  - `stop()` and `~TcpMux()` MUST close the listening socket and every inbound/outbound FD deterministically with zero OS FD leaks.

## Build & Verify
Run `make test` (builds with `-std=c++23 -Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow -D_GLIBCXX_ASSERTIONS -fstack-protector-strong -fsanitize=undefined -fno-sanitize-recover=all`). Add thorough tests to `tests/` as needed; do not break `make test`.

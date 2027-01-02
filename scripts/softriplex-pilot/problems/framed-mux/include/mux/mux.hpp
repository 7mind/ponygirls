#pragma once

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <vector>

namespace mux {

using PeerId = std::uint32_t;
using StreamId = std::uint32_t;

inline constexpr std::uint32_t kFrameMagic = 0x464D5558u; // "FMUX"
inline constexpr std::size_t kFrameHeaderBytes = 12;      // magic(4)+len(4)+crc32(4)
inline constexpr std::size_t kMinBodyBytes = 13;          // from(4)+to(4)+stream_id(4)+flags(1)
inline constexpr std::size_t kMaxBodyBytes = 65536;
inline constexpr std::size_t kMaxPayloadBytes = kMaxBodyBytes - kMinBodyBytes;
inline constexpr std::uint8_t kValidFlagsMask = 0x07u;

struct Frame {
    PeerId from = 0;
    PeerId to = 0;
    StreamId stream_id = 0;
    std::uint8_t flags = 0;
    std::vector<std::uint8_t> payload;

    bool operator==(const Frame&) const = default;
};

enum class CodecError : std::uint8_t {
    IncompleteFrame,
    BadMagic,
    BodyTooSmall,
    FrameTooLarge,
    CrcMismatch,
    InvalidFlags,
};

enum class TransportError : std::uint8_t {
    NotStarted,
    UnknownPeer,
    EncodeError,
    BindFailed,
    IoError,
};

class WireCodec {
public:
    [[nodiscard]] static std::expected<std::vector<std::uint8_t>, CodecError>
    encode_frame(const Frame& frame);

    [[nodiscard]] static std::expected<Frame, CodecError>
    try_decode_frame(std::vector<std::uint8_t>& buf);
};

class TcpMux {
public:
    explicit TcpMux(PeerId self_id);
    ~TcpMux();

    TcpMux(const TcpMux&) = delete;
    TcpMux& operator=(const TcpMux&) = delete;

    [[nodiscard]] std::expected<std::uint16_t, TransportError> start(std::uint16_t port = 0);
    void set_peer(PeerId peer_id, std::uint16_t port);
    void set_idle_timeout(std::chrono::milliseconds timeout) noexcept;

    [[nodiscard]] std::uint16_t local_port() const noexcept;
    [[nodiscard]] std::uint64_t malformed_disconnects() const noexcept;
    [[nodiscard]] std::uint64_t idle_disconnects() const noexcept;

    [[nodiscard]] std::expected<void, TransportError> send(const Frame& frame);
    [[nodiscard]] std::vector<Frame> poll_inbound();
    void stop();

private:
    struct Impl;
    Impl* impl_ = nullptr;
};

} // namespace mux

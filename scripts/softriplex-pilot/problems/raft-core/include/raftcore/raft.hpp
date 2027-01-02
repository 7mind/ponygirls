#pragma once

#include <cstddef>
#include <cstdint>
#include <expected>
#include <memory>
#include <optional>
#include <span>
#include <variant>
#include <vector>

namespace raftcore {

using NodeId = std::uint32_t;
using Term = std::uint64_t;
using LogIndex = std::uint64_t;
using Tick = std::uint64_t;

inline constexpr std::uint32_t kMaxClusterSize = 64;
inline constexpr std::size_t kMaxPayloadBytes = 4096;
inline constexpr std::size_t kMaxEntriesPerAppend = 64;
inline constexpr std::size_t kMaxFrameBytes = 65536;
inline constexpr std::uint32_t kFrameMagic = 0x52465452u; // "RFTR"

enum class Role : std::uint8_t {
    Follower = 0,
    Candidate = 1,
    Leader = 2,
};

struct LogEntry {
    LogIndex index = 0;
    Term term = 0;
    std::vector<std::uint8_t> payload;
    bool operator==(const LogEntry&) const = default;
};

struct HardState {
    Term current_term = 0;
    std::optional<NodeId> voted_for = std::nullopt;
    bool operator==(const HardState&) const = default;
};

struct LoadedState {
    HardState hard_state;
    std::vector<LogEntry> log;
};

struct RequestVoteReq {
    Term term = 0;
    NodeId candidate_id = 0;
    LogIndex last_log_index = 0;
    Term last_log_term = 0;
    bool operator==(const RequestVoteReq&) const = default;
};

struct RequestVoteResp {
    Term term = 0;
    bool vote_granted = false;
    bool operator==(const RequestVoteResp&) const = default;
};

struct AppendEntriesReq {
    Term term = 0;
    NodeId leader_id = 0;
    LogIndex prev_log_index = 0;
    Term prev_log_term = 0;
    std::vector<LogEntry> entries;
    LogIndex leader_commit = 0;
    bool operator==(const AppendEntriesReq&) const = default;
};

struct AppendEntriesResp {
    Term term = 0;
    bool success = false;
    LogIndex match_index = 0;
    Term conflict_term = 0;
    LogIndex conflict_index = 0;
    bool operator==(const AppendEntriesResp&) const = default;
};

using RpcMessage = std::variant<RequestVoteReq, RequestVoteResp, AppendEntriesReq, AppendEntriesResp>;

struct Envelope {
    NodeId from = 0;
    NodeId to = 0;
    RpcMessage message;
    bool operator==(const Envelope&) const = default;
};

enum class StorageError : std::uint8_t { IoError, InvalidIndex, PayloadTooLarge };
enum class CodecError : std::uint8_t {
    IncompleteFrame,
    BadMagic,
    EmptyFrame,
    FrameTooLarge,
    CrcMismatch,
    UnknownMessageTag,
    TruncatedPayload,
    TrailingBytes,
    PayloadTooLarge,
    TooManyEntries,
};
enum class TransportError : std::uint8_t { NotStarted, UnknownPeer, EncodeError, IoError };
enum class ProposeErrorKind : std::uint8_t { NotLeader, InvalidArgument, PayloadTooLarge, StorageFailed };
struct ProposeError {
    ProposeErrorKind kind = ProposeErrorKind::InvalidArgument;
    std::optional<NodeId> leader_hint = std::nullopt;
};
enum class ConfigError : std::uint8_t { InvalidClusterSize, InvalidSelfId, InvalidTiming };

struct ClusterConfig {
    NodeId self_id = 1;
    std::uint32_t cluster_size = 3;
    Tick heartbeat_interval = 2;
    Tick election_timeout_min = 6;
    Tick election_timeout_max = 12;
    std::uint64_t rng_seed = 0x9E3779B97F4A7C15ull;
};

class IStorage {
public:
    virtual ~IStorage() = default;
    [[nodiscard]] virtual std::expected<LoadedState, StorageError> load() = 0;
    [[nodiscard]] virtual std::expected<void, StorageError> save_hard_state(const HardState& hs) = 0;
    [[nodiscard]] virtual std::expected<void, StorageError> append_entries(const std::vector<LogEntry>& entries) = 0;
    [[nodiscard]] virtual std::expected<void, StorageError> truncate_from(LogIndex from_index) = 0;
    [[nodiscard]] virtual std::expected<void, StorageError> sync() = 0;
    virtual void discard_unsynced() noexcept = 0;
};

class ITransport {
public:
    virtual ~ITransport() = default;
    [[nodiscard]] virtual std::expected<void, TransportError> send(const Envelope& env) = 0;
    [[nodiscard]] virtual std::vector<Envelope> poll_inbound() = 0;
};

class IClock {
public:
    virtual ~IClock() = default;
    [[nodiscard]] virtual Tick now_ticks() const = 0;
};

class IStateMachine {
public:
    virtual ~IStateMachine() = default;
    virtual void apply(LogIndex index, const std::vector<std::uint8_t>& payload) = 0;
};

struct NodeStatus {
    NodeId self_id = 0;
    Role role = Role::Follower;
    Term current_term = 0;
    std::optional<NodeId> voted_for = std::nullopt;
    std::optional<NodeId> leader_hint = std::nullopt;
    LogIndex last_log_index = 0;
    Term last_log_term = 0;
    LogIndex commit_index = 0;
    LogIndex last_applied = 0;
};

class WireCodec {
public:
    [[nodiscard]] static std::expected<std::vector<std::uint8_t>, CodecError> encode_frame(const Envelope& env);
    [[nodiscard]] static std::expected<Envelope, CodecError> try_decode_frame(std::vector<std::uint8_t>& buf);
    [[nodiscard]] static std::expected<std::vector<std::uint8_t>, CodecError> encode_payload(const Envelope& env);
    [[nodiscard]] static std::expected<Envelope, CodecError> decode_payload(std::span<const std::uint8_t> payload);
};

class RaftNode {
public:
    [[nodiscard]] static std::expected<std::unique_ptr<RaftNode>, std::variant<ConfigError, StorageError>>
    create(ClusterConfig cfg, IStorage& storage, ITransport& transport, IClock& clock, IStateMachine& sm);

    ~RaftNode();
    RaftNode(const RaftNode&) = delete;
    RaftNode& operator=(const RaftNode&) = delete;

    [[nodiscard]] std::expected<void, StorageError> step();
    [[nodiscard]] std::expected<void, StorageError> on_rpc(const Envelope& env);
    [[nodiscard]] std::expected<LogIndex, ProposeError> propose(std::vector<std::uint8_t> payload);

    [[nodiscard]] NodeStatus status() const noexcept;
    [[nodiscard]] const std::vector<LogEntry>& log() const noexcept;

private:
    struct Impl;
    explicit RaftNode(Impl* impl);
    Impl* impl_ = nullptr;
};

} // namespace raftcore

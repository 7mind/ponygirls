#include "raftcore/raft.hpp"

namespace raftcore {

std::expected<std::vector<std::uint8_t>, CodecError> WireCodec::encode_frame(const Envelope&) {
    return std::unexpected(CodecError::BadMagic);
}
std::expected<Envelope, CodecError> WireCodec::try_decode_frame(std::vector<std::uint8_t>&) {
    return std::unexpected(CodecError::BadMagic);
}
std::expected<std::vector<std::uint8_t>, CodecError> WireCodec::encode_payload(const Envelope&) {
    return std::unexpected(CodecError::BadMagic);
}
std::expected<Envelope, CodecError> WireCodec::decode_payload(std::span<const std::uint8_t>) {
    return std::unexpected(CodecError::BadMagic);
}

struct RaftNode::Impl {
    std::vector<LogEntry> empty_log;
};

RaftNode::RaftNode(Impl* impl) : impl_(impl) {}
RaftNode::~RaftNode() { delete impl_; }

std::expected<std::unique_ptr<RaftNode>, std::variant<ConfigError, StorageError>>
RaftNode::create(ClusterConfig, IStorage&, ITransport&, IClock&, IStateMachine&) {
    return std::unexpected(std::variant<ConfigError, StorageError>{ConfigError::InvalidClusterSize});
}
std::expected<void, StorageError> RaftNode::step() { return std::unexpected(StorageError::IoError); }
std::expected<void, StorageError> RaftNode::on_rpc(const Envelope&) { return std::unexpected(StorageError::IoError); }
std::expected<LogIndex, ProposeError> RaftNode::propose(std::vector<std::uint8_t>) {
    return std::unexpected(ProposeError{ProposeErrorKind::NotLeader, std::nullopt});
}
NodeStatus RaftNode::status() const noexcept { return {}; }
const std::vector<LogEntry>& RaftNode::log() const noexcept { return impl_->empty_log; }

} // namespace raftcore

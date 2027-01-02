#include "mux/mux.hpp"

namespace mux {

std::expected<std::vector<std::uint8_t>, CodecError> WireCodec::encode_frame(const Frame&) {
    return std::unexpected(CodecError::BadMagic);
}

std::expected<Frame, CodecError> WireCodec::try_decode_frame(std::vector<std::uint8_t>&) {
    return std::unexpected(CodecError::BadMagic);
}

struct TcpMux::Impl {};

TcpMux::TcpMux(PeerId) : impl_(new Impl{}) {}
TcpMux::~TcpMux() { delete impl_; }

std::expected<std::uint16_t, TransportError> TcpMux::start(std::uint16_t) {
    return std::unexpected(TransportError::BindFailed);
}
void TcpMux::set_peer(PeerId, std::uint16_t) {}
void TcpMux::set_idle_timeout(std::chrono::milliseconds) noexcept {}
std::uint16_t TcpMux::local_port() const noexcept { return 0; }
std::uint64_t TcpMux::malformed_disconnects() const noexcept { return 0; }
std::uint64_t TcpMux::idle_disconnects() const noexcept { return 0; }
std::expected<void, TransportError> TcpMux::send(const Frame&) {
    return std::unexpected(TransportError::NotStarted);
}
std::vector<Frame> TcpMux::poll_inbound() { return {}; }
void TcpMux::stop() {}

} // namespace mux

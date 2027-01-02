// Hidden adversarial evaluator for problem: framed-mux (14 independent checks).
#include "mux/mux.hpp"

#include <arpa/inet.h>
#include <chrono>
#include <cstdint>
#include <filesystem>
#include <functional>
#include <iostream>
#include <netinet/in.h>
#include <sstream>
#include <stdexcept>
#include <string>
#include <sys/socket.h>
#include <thread>
#include <unistd.h>
#include <vector>

using namespace mux;

namespace {

struct Fail : std::runtime_error {
    using std::runtime_error::runtime_error;
};

#define ECHECK(expr)                                                           \
    do {                                                                       \
        if (!(expr)) {                                                         \
            std::ostringstream _o;                                             \
            _o << "line " << __LINE__ << ": " << #expr;                        \
            throw Fail(_o.str());                                              \
        }                                                                      \
    } while (0)

std::size_t open_fd_count() {
    std::size_t c = 0;
    for (const auto& _ : std::filesystem::directory_iterator("/proc/self/fd")) {
        (void)_;
        ++c;
    }
    return c;
}

int connect_loopback(std::uint16_t port) {
    int fd = ::socket(AF_INET, SOCK_STREAM, 0);
    ECHECK(fd >= 0);
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = ::htonl(INADDR_LOOPBACK);
    addr.sin_port = ::htons(port);
    ECHECK(::connect(fd, reinterpret_cast<const sockaddr*>(&addr), sizeof(addr)) == 0);
    return fd;
}

bool try_connect_loopback(std::uint16_t port) {
    int fd = ::socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return false;
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = ::htonl(INADDR_LOOPBACK);
    addr.sin_port = ::htons(port);
    bool ok = (::connect(fd, reinterpret_cast<const sockaddr*>(&addr), sizeof(addr)) == 0);
    ::close(fd);
    return ok;
}

void write_all(int fd, const std::vector<std::uint8_t>& b) {
    std::size_t off = 0;
    while (off < b.size()) {
        ssize_t n = ::send(fd, b.data() + off, b.size() - off, MSG_NOSIGNAL);
        ECHECK(n > 0);
        off += static_cast<std::size_t>(n);
    }
}

void put_u32(std::vector<std::uint8_t>& out, std::uint32_t v) {
    out.push_back(static_cast<std::uint8_t>((v >> 24u) & 0xFFu));
    out.push_back(static_cast<std::uint8_t>((v >> 16u) & 0xFFu));
    out.push_back(static_cast<std::uint8_t>((v >> 8u) & 0xFFu));
    out.push_back(static_cast<std::uint8_t>(v & 0xFFu));
}

void eval_01_codec_streaming() {
    Frame f{1, 2, 42, 0x05, {'h', 'e', 'l', 'l', 'o'}};
    auto enc = WireCodec::encode_frame(f);
    ECHECK(enc.has_value());
    std::vector<std::uint8_t> buf;
    for (std::size_t i = 0; i + 1 < enc->size(); ++i) {
        buf.push_back((*enc)[i]);
        auto r = WireCodec::try_decode_frame(buf);
        ECHECK(!r.has_value() && r.error() == CodecError::IncompleteFrame);
        ECHECK(buf.size() == i + 1);
    }
    buf.push_back(enc->back());
    auto dec = WireCodec::try_decode_frame(buf);
    ECHECK(dec.has_value() && *dec == f && buf.empty());
}

void eval_02_codec_refusals() {
    Frame ok{1, 2, 1, 0x01, {'a', 'b'}};
    auto enc = WireCodec::encode_frame(ok);
    ECHECK(enc.has_value());

    // Bad magic
    {
        auto b = *enc;
        b[0] ^= 0xFFu;
        auto r = WireCodec::try_decode_frame(b);
        ECHECK(!r.has_value() && r.error() == CodecError::BadMagic);
    }
    // BodyTooSmall (len = 12 < 13)
    {
        std::vector<std::uint8_t> b;
        put_u32(b, kFrameMagic);
        put_u32(b, 12u);
        put_u32(b, 0u);
        auto r = WireCodec::try_decode_frame(b);
        ECHECK(!r.has_value() && r.error() == CodecError::BodyTooSmall);
    }
    // FrameTooLarge (len = 65537)
    {
        std::vector<std::uint8_t> b;
        put_u32(b, kFrameMagic);
        put_u32(b, static_cast<std::uint32_t>(kMaxBodyBytes + 1));
        put_u32(b, 0u);
        auto r = WireCodec::try_decode_frame(b);
        ECHECK(!r.has_value() && r.error() == CodecError::FrameTooLarge);
    }
    // CRC mismatch
    {
        auto b = *enc;
        b.back() ^= 0x01u;
        auto r = WireCodec::try_decode_frame(b);
        ECHECK(!r.has_value() && r.error() == CodecError::CrcMismatch);
    }
    // Invalid flags on encode (> 0x07)
    {
        Frame badf{1, 2, 1, 0x08, {'a'}};
        auto r = WireCodec::encode_frame(badf);
        ECHECK(!r.has_value() && r.error() == CodecError::InvalidFlags);
    }
    // Oversized payload on encode
    {
        Frame huge{1, 2, 1, 0, std::vector<std::uint8_t>(kMaxPayloadBytes + 1, 1)};
        auto r = WireCodec::encode_frame(huge);
        ECHECK(!r.has_value() && r.error() == CodecError::FrameTooLarge);
    }
}

void eval_03_codec_max_size() {
    Frame f{1, 2, 7, 0x07, std::vector<std::uint8_t>(kMaxPayloadBytes, 0x5Au)};
    auto enc = WireCodec::encode_frame(f);
    ECHECK(enc.has_value() && enc->size() == kFrameHeaderBytes + kMaxBodyBytes);
    auto buf = *enc;
    auto dec = WireCodec::try_decode_frame(buf);
    ECHECK(dec.has_value() && *dec == f && buf.empty());
}

void eval_04_tcp_bidirectional() {
    TcpMux a(1), b(2);
    auto pa = a.start(0);
    auto pb = b.start(0);
    ECHECK(pa.has_value() && pb.has_value());
    a.set_peer(2, *pb);
    b.set_peer(1, *pa);

    Frame f1{1, 2, 10, 0x01, {'p', 'i', 'n', 'g'}};
    Frame f2{2, 1, 10, 0x02, {'p', 'o', 'n', 'g'}};
    ECHECK(a.send(f1).has_value());
    std::vector<Frame> got_b;
    for (int i = 0; i < 100 && got_b.empty(); ++i) {
        (void)a.poll_inbound();
        got_b = b.poll_inbound();
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    ECHECK(got_b.size() == 1 && got_b[0] == f1);

    ECHECK(b.send(f2).has_value());
    std::vector<Frame> got_a;
    for (int i = 0; i < 100 && got_a.empty(); ++i) {
        (void)b.poll_inbound();
        got_a = a.poll_inbound();
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    ECHECK(got_a.size() == 1 && got_a[0] == f2);
    a.stop();
    b.stop();
}

void eval_05_pipelined_max_size_frames() {
    TcpMux srv(1);
    auto port = srv.start(0);
    ECHECK(port.has_value());

    int fd = connect_loopback(*port);
    Frame f1{2, 1, 1, 0x01, std::vector<std::uint8_t>(kMaxPayloadBytes, 0x33u)};
    Frame f2{2, 1, 2, 0x02, {'n', 'e', 'x', 't'}};
    auto e1 = WireCodec::encode_frame(f1);
    auto e2 = WireCodec::encode_frame(f2);
    ECHECK(e1.has_value() && e2.has_value());

    std::vector<std::uint8_t> combined = *e1;
    combined.insert(combined.end(), e2->begin(), e2->end());

    // Split right before the end of frame 1 so the completing recv() also pulls frame 2!
    const std::size_t split = e1->size() - 8;
    write_all(fd, std::vector<std::uint8_t>(combined.begin(), combined.begin() + static_cast<std::ptrdiff_t>(split)));
    std::this_thread::sleep_for(std::chrono::milliseconds(10));
    ECHECK(srv.poll_inbound().empty());
    write_all(fd, std::vector<std::uint8_t>(combined.begin() + static_cast<std::ptrdiff_t>(split), combined.end()));

    std::vector<Frame> got;
    for (int i = 0; i < 100 && got.size() < 2; ++i) {
        auto batch = srv.poll_inbound();
        got.insert(got.end(), batch.begin(), batch.end());
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    ECHECK(got.size() == 2 && got[0] == f1 && got[1] == f2);
    ECHECK(srv.malformed_disconnects() == 0);
    ::close(fd);
    srv.stop();
}

void eval_06_adversarial_isolation() {
    TcpMux srv(1);
    auto port = srv.start(0);
    ECHECK(port.has_value());

    int good = connect_loopback(*port);
    int bad1 = connect_loopback(*port);
    int bad2 = connect_loopback(*port);

    // bad1 sends bad magic; bad2 sends oversized header len
    write_all(bad1, {0xDE, 0xAD, 0xBE, 0xEF, 0, 0, 0, 20, 0, 0, 0, 0, 1, 2, 3});
    std::vector<std::uint8_t> big_hdr;
    put_u32(big_hdr, kFrameMagic);
    put_u32(big_hdr, static_cast<std::uint32_t>(kMaxBodyBytes + 1));
    put_u32(big_hdr, 0u);
    write_all(bad2, big_hdr);

    for (int i = 0; i < 50 && srv.malformed_disconnects() < 2; ++i) {
        (void)srv.poll_inbound();
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    ECHECK(srv.malformed_disconnects() == 2);

    // Both bad sockets must see EOF / reset
    char c = 0;
    ECHECK(::recv(bad1, &c, 1, 0) <= 0);
    ECHECK(::recv(bad2, &c, 1, 0) <= 0);

    // Healthy peer still works cleanly
    Frame hf{2, 1, 9, 0, {'a', 'l', 'i', 'v', 'e'}};
    auto enc = WireCodec::encode_frame(hf);
    ECHECK(enc.has_value());
    write_all(good, *enc);
    std::vector<Frame> got;
    for (int i = 0; i < 50 && got.empty(); ++i) {
        got = srv.poll_inbound();
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    ECHECK(got.size() == 1 && got[0] == hf);
    ::close(bad1);
    ::close(bad2);
    ::close(good);
    srv.stop();
}

void eval_07_pipelined_burst_with_fin() {
    TcpMux srv(1);
    auto port = srv.start(0);
    ECHECK(port.has_value());

    int fd = connect_loopback(*port);
    std::vector<std::uint8_t> burst;
    for (StreamId s = 1; s <= 400; ++s) {
        auto f = WireCodec::encode_frame(Frame{2, 1, s, 0, {'x'}});
        ECHECK(f.has_value());
        burst.insert(burst.end(), f->begin(), f->end());
    }
    write_all(fd, burst);
    ::shutdown(fd, SHUT_WR); // FIN immediately after pipelined burst

    std::vector<Frame> got;
    for (int iter = 0; iter < 100 && got.size() < 400; ++iter) {
        auto batch = srv.poll_inbound();
        got.insert(got.end(), batch.begin(), batch.end());
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    ECHECK(got.size() == 400);
    ECHECK(got.front().stream_id == 1 && got.back().stream_id == 400);
    ::close(fd);
    srv.stop();
}

void eval_08_anti_starvation_fairness() {
    TcpMux srv(1);
    auto port = srv.start(0);
    ECHECK(port.has_value());

    int flood = connect_loopback(*port);
    int peer = connect_loopback(*port);
    std::vector<std::uint8_t> flood_bytes;
    for (StreamId s = 1; s <= 350; ++s) {
        auto f = WireCodec::encode_frame(Frame{9, 1, s, 0, {'f'}});
        ECHECK(f.has_value());
        flood_bytes.insert(flood_bytes.end(), f->begin(), f->end());
    }
    auto pf = WireCodec::encode_frame(Frame{3, 1, 7777, 0x01, {'o', 'k'}});
    ECHECK(pf.has_value());
    write_all(flood, flood_bytes);
    write_all(peer, *pf);
    std::this_thread::sleep_for(std::chrono::milliseconds(10));

    // Within at most 2 polls, peer 3's frame MUST be delivered (cannot be starved behind 350 flood frames!)
    bool saw_peer = false;
    for (int p = 0; p < 2 && !saw_peer; ++p) {
        for (const auto& f : srv.poll_inbound()) {
            if (f.from == 3 && f.stream_id == 7777) saw_peer = true;
        }
    }
    ECHECK(saw_peer);
    ::close(flood);
    ::close(peer);
    srv.stop();
}

void eval_09_slowloris_idle_eviction() {
    TcpMux srv(1);
    srv.set_idle_timeout(std::chrono::milliseconds(60));
    auto port = srv.start(0);
    ECHECK(port.has_value());

    int slow = connect_loopback(*port);
    int active = connect_loopback(*port);
    // Send 4 partial header bytes on slow and stall
    write_all(slow, {0x46, 0x4D, 0x55, 0x58});

    auto hb = WireCodec::encode_frame(Frame{2, 1, 1, 0, {'h'}});
    ECHECK(hb.has_value());
    for (int i = 0; i < 4; ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(25));
        write_all(active, *hb);
        (void)srv.poll_inbound();
    }
    ECHECK(srv.idle_disconnects() >= 1);
    char ch = 0;
    ECHECK(::recv(slow, &ch, 1, 0) <= 0);

    // Active peer still alive
    auto final_f = WireCodec::encode_frame(Frame{2, 1, 99, 0, {'z'}});
    ECHECK(final_f.has_value());
    write_all(active, *final_f);
    bool got_final = false;
    for (int i = 0; i < 50 && !got_final; ++i) {
        for (const auto& f : srv.poll_inbound()) {
            if (f.stream_id == 99) got_final = true;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    ECHECK(got_final);
    ::close(slow);
    ::close(active);
    srv.stop();
}

void eval_10_peer_reconnect_new_port() {
    TcpMux a(1), b(2);
    auto pa = a.start(0);
    auto pb1 = b.start(0);
    ECHECK(pa.has_value() && pb1.has_value());
    a.set_peer(2, *pb1);
    ECHECK(a.send(Frame{1, 2, 1, 0, {'1'}}).has_value());
    std::vector<Frame> g1;
    for (int i = 0; i < 50 && g1.empty(); ++i) {
        (void)a.poll_inbound();
        g1 = b.poll_inbound();
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    ECHECK(g1.size() == 1);

    // Restart b on a new ephemeral port and update a's peer map
    b.stop();
    auto pb2 = b.start(0);
    ECHECK(pb2.has_value());
    a.set_peer(2, *pb2);
    ECHECK(a.send(Frame{1, 2, 2, 0, {'2'}}).has_value());
    std::vector<Frame> g2;
    for (int i = 0; i < 50 && g2.empty(); ++i) {
        (void)a.poll_inbound();
        g2 = b.poll_inbound();
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
    ECHECK(g2.size() == 1 && g2[0].stream_id == 2);
    a.stop();
    b.stop();
}

void eval_11_transport_refusals() {
    TcpMux a(1);
    auto r1 = a.send(Frame{1, 2, 1, 0, {'x'}});
    ECHECK(!r1.has_value() && r1.error() == TransportError::NotStarted);
    ECHECK(a.start(0).has_value());
    auto r2 = a.send(Frame{1, 99, 1, 0, {'x'}});
    ECHECK(!r2.has_value() && r2.error() == TransportError::UnknownPeer);
    a.set_peer(2, 12345);
    auto r3 = a.send(Frame{1, 2, 1, 0xFF, {'x'}});
    ECHECK(!r3.has_value() && r3.error() == TransportError::EncodeError);
    a.stop();
    auto r4 = a.send(Frame{1, 2, 1, 0, {'x'}});
    ECHECK(!r4.has_value() && r4.error() == TransportError::NotStarted);
}

void eval_12_stop_closes_listener() {
    TcpMux srv(1);
    auto port = srv.start(0);
    ECHECK(port.has_value());
    ECHECK(try_connect_loopback(*port));
    srv.stop();
    ECHECK(!try_connect_loopback(*port));
}

void eval_13_fd_leak_check() {
    const std::size_t before = open_fd_count();
    {
        TcpMux srv(1);
        srv.set_idle_timeout(std::chrono::milliseconds(30));
        auto port = srv.start(0);
        ECHECK(port.has_value());
        for (int i = 0; i < 10; ++i) {
            int fd = connect_loopback(*port);
            write_all(fd, {0x00, 0x00, 0x00, 0x00, 0, 0, 0, 1, 0, 0, 0, 0});
            (void)srv.poll_inbound();
            ::close(fd);
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(40));
        (void)srv.poll_inbound();
        srv.stop();
    }
    const std::size_t after = open_fd_count();
    ECHECK(after == before);
}

void eval_14_bounded_poll_per_call() {
    // 500 frames queued -> single poll_inbound() MUST return a bounded subset (< 500) rather than draining unboundedly.
    TcpMux srv(1);
    auto port = srv.start(0);
    ECHECK(port.has_value());

    int fd = connect_loopback(*port);
    std::vector<std::uint8_t> burst;
    for (StreamId s = 1; s <= 500; ++s) {
        auto f = WireCodec::encode_frame(Frame{2, 1, s, 0, {'b'}});
        ECHECK(f.has_value());
        burst.insert(burst.end(), f->begin(), f->end());
    }
    write_all(fd, burst);
    std::this_thread::sleep_for(std::chrono::milliseconds(15));
    auto one_poll = srv.poll_inbound();
    ECHECK(!one_poll.empty() && one_poll.size() < 500);
    ::close(fd);
    srv.stop();
}

} // namespace

int main() {
    const std::vector<std::pair<std::string, std::function<void()>>> checks{
        {"mux_01_codec_streaming", eval_01_codec_streaming},
        {"mux_02_codec_refusals", eval_02_codec_refusals},
        {"mux_03_codec_max_size", eval_03_codec_max_size},
        {"mux_04_tcp_bidirectional", eval_04_tcp_bidirectional},
        {"mux_05_pipelined_max_size_frames", eval_05_pipelined_max_size_frames},
        {"mux_06_adversarial_isolation", eval_06_adversarial_isolation},
        {"mux_07_pipelined_burst_with_fin", eval_07_pipelined_burst_with_fin},
        {"mux_08_anti_starvation_fairness", eval_08_anti_starvation_fairness},
        {"mux_09_slowloris_idle_eviction", eval_09_slowloris_idle_eviction},
        {"mux_10_peer_reconnect_new_port", eval_10_peer_reconnect_new_port},
        {"mux_11_transport_refusals", eval_11_transport_refusals},
        {"mux_12_stop_closes_listener", eval_12_stop_closes_listener},
        {"mux_13_fd_leak_check", eval_13_fd_leak_check},
        {"mux_14_bounded_poll_per_call", eval_14_bounded_poll_per_call},
    };
    int passed = 0;
    int failed = 0;
    for (const auto& [name, fn] : checks) {
        try {
            fn();
            ++passed;
            std::cout << "[PASS] " << name << "\n";
        } catch (const std::exception& ex) {
            ++failed;
            std::cout << "[FAIL] " << name << " :: " << ex.what() << "\n";
        }
    }
    std::cout << "EVAL_SUMMARY passed=" << passed << " failed=" << failed << " total=" << checks.size() << "\n";
    return failed == 0 ? 0 : 1;
}

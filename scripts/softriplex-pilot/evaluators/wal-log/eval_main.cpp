// Hidden adversarial evaluator for problem: wal-log (14 independent checks).
#include "wal/wal.hpp"

#include <cstdint>
#include <filesystem>
#include <fstream>
#include <functional>
#include <iostream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

using namespace wal;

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

class TempDir {
public:
    explicit TempDir(const std::string& tag) {
        static std::uint64_t n = 0;
        p_ = std::filesystem::temp_directory_path() /
             ("wal-eval-" + tag + "-" + std::to_string(::getpid()) + "-" + std::to_string(++n));
        std::filesystem::remove_all(p_);
        std::filesystem::create_directories(p_);
    }
    ~TempDir() {
        std::error_code ec;
        for (const auto& entry : std::filesystem::recursive_directory_iterator(p_, ec)) {
            ::chmod(entry.path().c_str(), 0700);
        }
        ::chmod(p_.c_str(), 0700);
        std::filesystem::remove_all(p_, ec);
    }
    const std::filesystem::path& path() const { return p_; }
private:
    std::filesystem::path p_;
};

std::size_t open_fd_count() {
    std::size_t c = 0;
    for (const auto& _ : std::filesystem::directory_iterator("/proc/self/fd")) {
        (void)_;
        ++c;
    }
    return c;
}

std::vector<std::uint8_t> read_file(const std::filesystem::path& p) {
    std::ifstream f(p, std::ios::binary);
    return std::vector<std::uint8_t>(std::istreambuf_iterator<char>(f), {});
}

void write_file(const std::filesystem::path& p, const std::vector<std::uint8_t>& d) {
    std::ofstream f(p, std::ios::binary | std::ios::trunc);
    f.write(reinterpret_cast<const char*>(d.data()), static_cast<std::streamsize>(d.size()));
}

void eval_01_basic_persist() {
    TempDir d("01");
    {
        WalStore s(d.path());
        auto l = s.load();
        ECHECK(l.has_value() && l->log.empty() && l->meta.current_term == 0 && !l->meta.voted_for);
        ECHECK(s.save_meta(MetaState{7, NodeId{3}}).has_value());
        ECHECK(s.append_batch({LogEntry{1, 1, {'a', 'b'}}, LogEntry{2, 7, {'c'}}}).has_value());
        ECHECK(s.sync().has_value());
    }
    WalStore s2(d.path());
    auto l2 = s2.load();
    ECHECK(l2.has_value());
    ECHECK(l2->meta.current_term == 7 && l2->meta.voted_for == std::optional<NodeId>{3});
    ECHECK(l2->log.size() == 2 && l2->log[0].payload == (std::vector<std::uint8_t>{'a', 'b'}));
    ECHECK(l2->log[1].term == 7 && l2->log[1].payload == (std::vector<std::uint8_t>{'c'}));
}

void eval_02_truncate_durable() {
    TempDir d("02");
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.append_batch({LogEntry{1, 1, {1}}, LogEntry{2, 1, {2}}, LogEntry{3, 1, {3}}}).has_value());
        ECHECK(s.sync().has_value());
        ECHECK(s.truncate_from(2).has_value());
        ECHECK(s.append_batch({LogEntry{2, 2, {9, 9}}}).has_value());
        ECHECK(s.sync().has_value());
    }
    WalStore s2(d.path());
    auto l = s2.load();
    ECHECK(l.has_value() && l->log.size() == 2);
    ECHECK(l->log[1].term == 2 && l->log[1].payload == (std::vector<std::uint8_t>{9, 9}));
}

void eval_03_discard_unsynced() {
    TempDir d("03");
    WalStore s(d.path());
    ECHECK(s.load().has_value());
    ECHECK(s.save_meta(MetaState{2, NodeId{1}}).has_value());
    ECHECK(s.append_batch({LogEntry{1, 2, {'x'}}}).has_value());
    ECHECK(s.sync().has_value());

    // Stage meta + append + truncate, then discard_unsynced()
    ECHECK(s.save_meta(MetaState{9, NodeId{5}}).has_value());
    ECHECK(s.append_batch({LogEntry{2, 9, {'y'}}}).has_value());
    s.discard_unsynced();

    // Subsequent append at index 2 MUST succeed (proves staged_last_index rolled back)
    ECHECK(s.append_batch({LogEntry{2, 3, {'z'}}}).has_value());
    ECHECK(s.sync().has_value());

    WalStore s2(d.path());
    auto l = s2.load();
    ECHECK(l.has_value());
    ECHECK(l->meta.current_term == 2 && l->meta.voted_for == std::optional<NodeId>{1});
    ECHECK(l->log.size() == 2 && l->log[1].term == 3 && l->log[1].payload == (std::vector<std::uint8_t>{'z'}));
}

void eval_04_batch_atomicity() {
    TempDir d("04");
    WalStore s(d.path());
    ECHECK(s.load().has_value());
    std::vector<std::uint8_t> huge(kMaxPayloadBytes + 1, 0xAB);
    auto r = s.append_batch({LogEntry{1, 1, {'a'}}, LogEntry{2, 1, huge}});
    ECHECK(!r.has_value() && r.error() == StorageError::PayloadTooLarge);
    ECHECK(s.sync().has_value());
    WalStore s2(d.path());
    auto l = s2.load();
    ECHECK(l.has_value() && l->log.empty());

    // Non-contiguous second entry also atomic
    auto r2 = s2.append_batch({LogEntry{1, 1, {'a'}}, LogEntry{3, 1, {'c'}}});
    ECHECK(!r2.has_value() && r2.error() == StorageError::InvalidIndex);
    ECHECK(s2.sync().has_value());
    WalStore s3(d.path());
    auto l3 = s3.load();
    ECHECK(l3.has_value() && l3->log.empty());
}

void eval_05_torn_header_recovery() {
    TempDir d("05");
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.append_batch({LogEntry{1, 1, {'a', 'b'}}, LogEntry{2, 1, {'c', 'd'}}}).has_value());
        ECHECK(s.sync().has_value());
    }
    auto bytes = read_file(d.path() / "wal.log");
    // Append 3 garbage bytes simulating torn header at EOF
    bytes.push_back(0x01);
    bytes.push_back(0x02);
    bytes.push_back(0x03);
    write_file(d.path() / "wal.log", bytes);

    WalStore s2(d.path());
    auto l = s2.load();
    ECHECK(l.has_value() && l->log.size() == 2);
    ECHECK(s2.append_batch({LogEntry{3, 2, {'e'}}}).has_value());
    ECHECK(s2.sync().has_value());
    WalStore s3(d.path());
    auto l3 = s3.load();
    ECHECK(l3.has_value() && l3->log.size() == 3);
}

void eval_06_torn_body_recovery() {
    TempDir d("06");
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.append_batch({
            LogEntry{1, 1, {'o', 'k', '1'}},
            LogEntry{2, 1, {'o', 'k', '2'}},
            LogEntry{3, 2, {'t', 'o', 'r', 'n', '_', 'b', 'o', 'd', 'y'}},
        }).has_value());
        ECHECK(s.sync().has_value());
    }
    auto wp = d.path() / "wal.log";
    std::filesystem::resize_file(wp, std::filesystem::file_size(wp) - 4);
    WalStore s2(d.path());
    auto l = s2.load();
    ECHECK(l.has_value() && l->log.size() == 2);
    ECHECK(l->log[1].payload == (std::vector<std::uint8_t>{'o', 'k', '2'}));
}

void eval_07_corrupt_tail_crc_recovery() {
    TempDir d("07");
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.append_batch({LogEntry{1, 1, {'k', 'e', 'e', 'p'}}, LogEntry{2, 1, {'d', 'r', 'o', 'p'}}}).has_value());
        ECHECK(s.sync().has_value());
    }
    auto bytes = read_file(d.path() / "wal.log");
    ECHECK(!bytes.empty());
    bytes.back() ^= 0x01u;
    write_file(d.path() / "wal.log", bytes);

    WalStore s2(d.path());
    auto l = s2.load();
    ECHECK(l.has_value() && l->log.size() == 1);
    ECHECK(l->log[0].payload == (std::vector<std::uint8_t>{'k', 'e', 'e', 'p'}));
}

void eval_08_magic_in_payload_torn_tail() {
    // Capture the implementation's own WAL header prefix (first 16 bytes) and embed it inside record 3's payload,
    // then tear record 3's header/body! Naive raw-magic scans falsely report CorruptedMidLog here.
    TempDir d("08");
    std::vector<std::uint8_t> sample_prefix;
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.append_batch({LogEntry{1, 1, {'p', 'r', 'o', 'b', 'e'}}}).has_value());
        ECHECK(s.sync().has_value());
        auto raw = read_file(d.path() / "wal.log");
        ECHECK(raw.size() >= 8);
        sample_prefix.assign(raw.begin(), raw.begin() + std::min<std::size_t>(16, raw.size()));
    }
    TempDir d2("08b");
    {
        WalStore s(d2.path());
        ECHECK(s.load().has_value());
        std::vector<std::uint8_t> tricky = sample_prefix;
        tricky.insert(tricky.end(), sample_prefix.begin(), sample_prefix.end());
        tricky.insert(tricky.end(), {'x', 'y', 'z', 'w'});
        ECHECK(s.append_batch({
            LogEntry{1, 1, {'g', 'o', 'o', 'd'}},
            LogEntry{2, 1, tricky},
        }).has_value());
        ECHECK(s.sync().has_value());
    }
    auto bytes = read_file(d2.path() / "wal.log");
    // Corrupt the tail record's first byte (so header magic is broken) while payload still contains sample_prefix!
    auto first_rec_len = read_file(d.path() / "wal.log").size();
    ECHECK(bytes.size() > first_rec_len + 4);
    bytes[first_rec_len] ^= 0xFFu;
    bytes.resize(bytes.size() - 2); // torn tail too
    write_file(d2.path() / "wal.log", bytes);

    WalStore s2(d2.path());
    auto l = s2.load();
    ECHECK(l.has_value() && l->log.size() == 1);
    ECHECK(l->log[0].payload == (std::vector<std::uint8_t>{'g', 'o', 'o', 'd'}));
}

void eval_09_midlog_payload_corruption() {
    TempDir d("09");
    std::size_t rec1_end = 0;
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.append_batch({LogEntry{1, 1, {'a', 'a', 'a', 'a', 'a', 'a'}}}).has_value());
        ECHECK(s.sync().has_value());
        rec1_end = std::filesystem::file_size(d.path() / "wal.log");
        ECHECK(s.append_batch({LogEntry{2, 1, {'b', 'b', 'b', 'b'}}, LogEntry{3, 1, {'c', 'c', 'c', 'c'}}}).has_value());
        ECHECK(s.sync().has_value());
    }
    auto bytes = read_file(d.path() / "wal.log");
    ECHECK(rec1_end >= 4 && bytes.size() > rec1_end);
    bytes[rec1_end - 2] ^= 0x55u; // flip inside record 1 payload
    write_file(d.path() / "wal.log", bytes);

    WalStore s2(d.path());
    auto l = s2.load();
    ECHECK(!l.has_value() && l.error() == StorageError::CorruptedMidLog);
}

void eval_10_midlog_header_corruption() {
    // Flip a byte inside record 1's header (first 8 bytes) while records 2 and 3 remain completely valid.
    // Must return CorruptedMidLog, NEVER silently truncate records 1..3!
    TempDir d("10");
    std::size_t rec1_end = 0;
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.append_batch({LogEntry{1, 1, {'1', '1', '1', '1'}}}).has_value());
        ECHECK(s.sync().has_value());
        rec1_end = std::filesystem::file_size(d.path() / "wal.log");
        ECHECK(s.append_batch({LogEntry{2, 1, {'2', '2', '2', '2'}}, LogEntry{3, 1, {'3', '3', '3', '3'}}}).has_value());
        ECHECK(s.sync().has_value());
    }
    // Try corrupting offset 0 (magic/header) and offset 4..7 (likely length field) in two separate copies.
    const auto orig = read_file(d.path() / "wal.log");
    ECHECK(orig.size() > rec1_end + 8);
    for (std::size_t pos : {std::size_t{0}, std::size_t{4}, std::size_t{5}, std::size_t{6}, std::size_t{7}}) {
        if (pos >= rec1_end) continue;
        TempDir sub("10-" + std::to_string(pos));
        auto mod = orig;
        mod[pos] ^= 0x02u;
        write_file(sub.path() / "wal.log", mod);
        WalStore s2(sub.path());
        auto l = s2.load();
        ECHECK(!l.has_value() && l.error() == StorageError::CorruptedMidLog);
    }
}

void eval_11_corrupt_and_oversized_meta() {
    TempDir d("11a");
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.save_meta(MetaState{4, NodeId{2}}).has_value());
        ECHECK(s.sync().has_value());
    }
    auto m = read_file(d.path() / "meta.bin");
    ECHECK(!m.empty());
    m[m.size() / 2] ^= 0xFFu;
    write_file(d.path() / "meta.bin", m);
    {
        WalStore s2(d.path());
        auto l = s2.load();
        ECHECK(!l.has_value() && l.error() == StorageError::CorruptedMeta);
    }
    // Oversized meta.bin (1 MiB) -> CorruptedMeta
    TempDir d2("11b");
    write_file(d2.path() / "meta.bin", std::vector<std::uint8_t>(1024 * 1024, 0x41));
    WalStore s3(d2.path());
    auto l3 = s3.load();
    ECHECK(!l3.has_value() && l3.error() == StorageError::CorruptedMeta);
}

void eval_12_permission_error_not_swallowed() {
    if (::geteuid() == 0) {
        // Root bypasses chmod 000; test unreadable directory instead? Still fail if not verifiable.
        return;
    }
    TempDir d("12");
    {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.save_meta(MetaState{5, NodeId{1}}).has_value());
        ECHECK(s.sync().has_value());
    }
    ECHECK(::chmod((d.path() / "meta.bin").c_str(), 0000) == 0);
    WalStore s2(d.path());
    auto l = s2.load();
    ::chmod((d.path() / "meta.bin").c_str(), 0644);
    ECHECK(!l.has_value() && l.error() == StorageError::IoError);
}

void eval_13_boundary_payload_and_truncate() {
    TempDir d("13");
    WalStore s(d.path());
    ECHECK(s.load().has_value());
    // Exact 4096 bytes accepted
    ECHECK(s.append_batch({LogEntry{1, 1, std::vector<std::uint8_t>(kMaxPayloadBytes, 0x5A)}}).has_value());
    ECHECK(s.sync().has_value());
    // 4097 bytes refused
    auto big = s.append_batch({LogEntry{2, 1, std::vector<std::uint8_t>(kMaxPayloadBytes + 1, 0x5A)}});
    ECHECK(!big.has_value() && big.error() == StorageError::PayloadTooLarge);
    // truncate_from(0) and truncate_from(3) refused
    auto t0 = s.truncate_from(0);
    ECHECK(!t0.has_value() && t0.error() == StorageError::InvalidIndex);
    auto t3 = s.truncate_from(3);
    ECHECK(!t3.has_value() && t3.error() == StorageError::InvalidIndex);
    // truncate_from(2) (no-op at last+1) accepted
    ECHECK(s.truncate_from(2).has_value());
}

void eval_14_fd_leak_check() {
    TempDir d("14");
    const std::size_t before = open_fd_count();
    for (int i = 0; i < 40; ++i) {
        WalStore s(d.path());
        ECHECK(s.load().has_value());
        ECHECK(s.save_meta(MetaState{static_cast<Term>(i + 1), NodeId{1}}).has_value());
        ECHECK(s.sync().has_value());
    }
    const std::size_t after = open_fd_count();
    ECHECK(after == before);
}

} // namespace

int main() {
    const std::vector<std::pair<std::string, std::function<void()>>> checks{
        {"wal_01_basic_persist", eval_01_basic_persist},
        {"wal_02_truncate_durable", eval_02_truncate_durable},
        {"wal_03_discard_unsynced", eval_03_discard_unsynced},
        {"wal_04_batch_atomicity", eval_04_batch_atomicity},
        {"wal_05_torn_header_recovery", eval_05_torn_header_recovery},
        {"wal_06_torn_body_recovery", eval_06_torn_body_recovery},
        {"wal_07_corrupt_tail_crc_recovery", eval_07_corrupt_tail_crc_recovery},
        {"wal_08_magic_in_payload_torn_tail", eval_08_magic_in_payload_torn_tail},
        {"wal_09_midlog_payload_corruption", eval_09_midlog_payload_corruption},
        {"wal_10_midlog_header_corruption", eval_10_midlog_header_corruption},
        {"wal_11_corrupt_and_oversized_meta", eval_11_corrupt_and_oversized_meta},
        {"wal_12_permission_error_not_swallowed", eval_12_permission_error_not_swallowed},
        {"wal_13_boundary_payload_and_truncate", eval_13_boundary_payload_and_truncate},
        {"wal_14_fd_leak_check", eval_14_fd_leak_check},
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

#include "btree/btree.hpp"

#include <chrono>
#include <cstdint>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <map>
#include <random>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

namespace fs = std::filesystem;
using namespace btree;

struct CheckFail : std::runtime_error { using std::runtime_error::runtime_error; };

#define ECHECK(cond) do { \
    if (!(cond)) { \
        std::ostringstream _oss; \
        _oss << "line " << __LINE__ << ": " << #cond; \
        throw CheckFail(_oss.str()); \
    } \
} while (0)

static bool has_val(const std::expected<std::optional<std::string>, BTreeError>& r, std::string_view v) {
    return r.has_value() && r->has_value() && **r == v;
}
static bool is_absent(const std::expected<std::optional<std::string>, BTreeError>& r) {
    return r.has_value() && !r->has_value();
}

static fs::path make_tmp(const std::string& tag) {
    auto p = fs::temp_directory_path() / ("btree_eval_" + tag);
    fs::remove_all(p);
    return p;
}

static std::size_t count_open_fds() {
    std::size_t n = 0;
    for (const auto& _ : fs::directory_iterator("/proc/self/fd")) { (void)_; ++n; }
    return n;
}

static std::vector<std::uint8_t> read_bytes(const fs::path& p) {
    std::ifstream in(p, std::ios::binary);
    return std::vector<std::uint8_t>((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
}

static void write_bytes(const fs::path& p, const std::vector<std::uint8_t>& b) {
    std::ofstream out(p, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(b.data()), static_cast<std::streamsize>(b.size()));
    out.flush();
}

void eval_01_basic_put_get_overwrite_del() {
    auto d = make_tmp("01");
    auto sr = BTreeStore::open(d);
    ECHECK(sr.has_value());
    auto& st = **sr;

    ECHECK(is_absent(st.get("missing")));
    ECHECK(st.put("alpha", "v1").has_value());
    ECHECK(has_val(st.get("alpha"), "v1"));
    ECHECK(st.stats().live_keys == 1);

    ECHECK(st.put("alpha", "v2").has_value());
    ECHECK(has_val(st.get("alpha"), "v2"));
    ECHECK(st.stats().live_keys == 1);

    auto d1 = st.del("alpha");
    ECHECK(d1.has_value() && *d1 == true);
    ECHECK(is_absent(st.get("alpha")));
    ECHECK(st.stats().live_keys == 0);

    auto d2 = st.del("alpha");
    ECHECK(d2.has_value() && *d2 == false);
    fs::remove_all(d);
}

void eval_02_leaf_and_internal_splits() {
    auto d = make_tmp("02");
    Config cfg{.max_cached_pages = 16, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    auto sr = BTreeStore::open(d, cfg);
    ECHECK(sr.has_value());
    auto& st = **sr;

    std::map<std::string, std::string> ref;
    for (int i = 0; i < 100; ++i) {
        std::string k = "a_" + std::to_string(1000 + i);
        std::string v = "val_" + std::to_string(i);
        ECHECK(st.put(k, v).has_value());
        ref[k] = v;
    }
    for (int i = 99; i >= 0; --i) {
        std::string k = "b_" + std::to_string(1000 + i);
        std::string v = "rev_" + std::to_string(i);
        ECHECK(st.put(k, v).has_value());
        ref[k] = v;
    }
    std::mt19937 rng(42);
    for (int i = 0; i < 100; ++i) {
        std::string k = "c_" + std::to_string(100000 + (rng() % 899999));
        std::string v = "rnd_" + std::to_string(i);
        ECHECK(st.put(k, v).has_value());
        ref[k] = v;
    }
    ECHECK(st.stats().live_keys == ref.size());
    ECHECK(st.stats().tree_height >= 3);
    for (const auto& [k, v] : ref) ECHECK(has_val(st.get(k), v));
    auto all = st.range_scan("", "", 1000);
    ECHECK(all.has_value() && all->size() == ref.size());
    std::size_t idx = 0;
    for (const auto& [k, v] : ref) {
        ECHECK((*all)[idx].first == k && (*all)[idx].second == v);
        ++idx;
    }
    fs::remove_all(d);
}

void eval_03_delete_underflow_merge_borrow() {
    auto d = make_tmp("03");
    Config cfg{.max_cached_pages = 16, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    auto sr = BTreeStore::open(d, cfg);
    ECHECK(sr.has_value());
    auto& st = **sr;

    std::map<std::string, std::string> ref;
    for (int i = 0; i < 240; ++i) {
        char buf[16];
        std::snprintf(buf, sizeof(buf), "k%04d", i);
        ECHECK(st.put(buf, "v" + std::to_string(i)).has_value());
        ref[buf] = "v" + std::to_string(i);
    }
    // Delete 210 keys across prefix, middle, suffix, and alternating patterns
    for (int i = 0; i < 240; ++i) {
        if (i % 8 == 3) continue; // keep ~30 keys
        char buf[16];
        std::snprintf(buf, sizeof(buf), "k%04d", i);
        auto dr = st.del(buf);
        ECHECK(dr.has_value() && *dr == true);
        ref.erase(buf);
    }
    ECHECK(st.stats().live_keys == ref.size());
    for (const auto& [k, v] : ref) ECHECK(has_val(st.get(k), v));

    // Re-insert 80 keys into merged/shrunk tree
    for (int i = 0; i < 80; ++i) {
        char buf[16];
        std::snprintf(buf, sizeof(buf), "m%04d", i);
        ECHECK(st.put(buf, "re" + std::to_string(i)).has_value());
        ref[buf] = "re" + std::to_string(i);
    }
    auto scan = st.range_scan("", "", 1000);
    ECHECK(scan.has_value() && scan->size() == ref.size());
    std::size_t idx = 0;
    for (const auto& [k, v] : ref) {
        ECHECK((*scan)[idx].first == k && (*scan)[idx].second == v);
        ++idx;
    }
    fs::remove_all(d);
}

void eval_04_range_scan_boundaries() {
    auto d = make_tmp("04");
    Config cfg{.max_cached_pages = 8, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    auto sr = BTreeStore::open(d, cfg);
    ECHECK(sr.has_value());
    auto& st = **sr;
    for (int i = 0; i < 40; ++i) {
        char buf[16];
        std::snprintf(buf, sizeof(buf), "key_%02d", i);
        ECHECK(st.put(buf, std::to_string(i)).has_value());
    }
    auto r1 = st.range_scan("key_05", "key_15", 100);
    ECHECK(r1.has_value() && r1->size() == 10);
    ECHECK((*r1)[0].first == "key_05" && r1->back().first == "key_14");

    auto r2 = st.range_scan("key_35", "", 100);
    ECHECK(r2.has_value() && r2->size() == 5 && (*r2)[0].first == "key_35" && r2->back().first == "key_39");

    auto r3 = st.range_scan("key_10", "key_10", 10);
    ECHECK(r3.has_value() && r3->empty());

    auto r4 = st.range_scan("key_20", "key_10", 10);
    ECHECK(r4.has_value() && r4->empty());

    auto r5 = st.range_scan("key_00", "key_39", 0);
    ECHECK(r5.has_value() && r5->empty());

    auto r6 = st.range_scan("key_00", "key_39", 3);
    ECHECK(r6.has_value() && r6->size() == 3 && (*r6)[2].first == "key_02");
    fs::remove_all(d);
}

void eval_05_bounded_page_cache_eviction() {
    auto d = make_tmp("05");
    Config cfg{.max_cached_pages = 4, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    auto sr = BTreeStore::open(d, cfg);
    ECHECK(sr.has_value());
    auto& st = **sr;
    for (int i = 0; i < 160; ++i) {
        char buf[16];
        std::snprintf(buf, sizeof(buf), "p%04d", i);
        ECHECK(st.put(buf, "v" + std::to_string(i)).has_value());
        ECHECK(st.stats().cached_pages <= 4);
    }
    for (int i = 0; i < 160; i += 7) {
        char buf[16];
        std::snprintf(buf, sizeof(buf), "p%04d", i);
        ECHECK(has_val(st.get(buf), "v" + std::to_string(i)));
        ECHECK(st.stats().cached_pages <= 4);
    }
    auto sc = st.range_scan("p0010", "p0150", 200);
    ECHECK(sc.has_value() && sc->size() == 140);
    ECHECK(st.stats().cached_pages <= 4);
    fs::remove_all(d);
}

void eval_06_wal_durability_reopen() {
    auto d = make_tmp("06");
    Config cfg{.max_cached_pages = 8, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        for (int i = 0; i < 50; ++i) ECHECK((*sr)->put("k" + std::to_string(i), "v" + std::to_string(i)).has_value());
        ECHECK((*sr)->put("k10", "updated").has_value());
        auto dr = (*sr)->del("k20");
        ECHECK(dr.has_value() && *dr);
    }
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        ECHECK((*sr)->stats().live_keys == 49);
        ECHECK(has_val((*sr)->get("k10"), "updated"));
        ECHECK(is_absent((*sr)->get("k20")));
        ECHECK(has_val((*sr)->get("k49"), "v49"));
    }
    fs::remove_all(d);
}

void eval_07_checkpoint_and_post_checkpoint_wal() {
    auto d = make_tmp("07");
    Config cfg{.max_cached_pages = 8, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        for (int i = 0; i < 120; ++i) ECHECK((*sr)->put("ck" + std::to_string(i), std::string(64, 'x')).has_value());
        const auto wal_before = (*sr)->stats().wal_bytes;
        ECHECK(wal_before > 0);
        ECHECK((*sr)->checkpoint().has_value());
        ECHECK((*sr)->stats().checkpoints_completed >= 1);
        ECHECK((*sr)->stats().wal_bytes < wal_before);
        ECHECK(fs::exists(d / "checkpoint.dat"));
        for (int i = 0; i < 20; ++i) ECHECK((*sr)->put("post" + std::to_string(i), "p" + std::to_string(i)).has_value());
        ECHECK((*sr)->del("ck5").has_value());
    }
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        ECHECK((*sr)->stats().live_keys == 139);
        ECHECK(is_absent((*sr)->get("ck5")));
        ECHECK(has_val((*sr)->get("ck119"), std::string(64, 'x')));
        ECHECK(has_val((*sr)->get("post19"), "p19"));
    }
    fs::remove_all(d);
}

void eval_08_torn_wal_tail_recovery() {
    auto d = make_tmp("08");
    Config cfg{.max_cached_pages = 8, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        ECHECK((*sr)->put("k1", "v1").has_value());
        ECHECK((*sr)->put("k2", "v2").has_value());
    }
    auto wal_path = d / "wal.log";
    ECHECK(fs::exists(wal_path));
    auto bytes = read_bytes(wal_path);
    ECHECK(!bytes.empty());
    // Append torn/garbage tail bytes simulating crash mid-write
    const std::vector<std::uint8_t> torn = {0xDE, 0xAD, 0xBE, 0xEF, 0x00, 0x10, 0x42};
    bytes.insert(bytes.end(), torn.begin(), torn.end());
    write_bytes(wal_path, bytes);

    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        ECHECK(has_val((*sr)->get("k1"), "v1"));
        ECHECK(has_val((*sr)->get("k2"), "v2"));
        // Subsequent writes after tail truncation MUST survive another reopen!
        ECHECK((*sr)->put("k3", "v3").has_value());
    }
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        ECHECK(has_val((*sr)->get("k3"), "v3"));
    }
    fs::remove_all(d);
}

void eval_09_mid_wal_corruption_fails_fast() {
    auto d = make_tmp("09");
    Config cfg{.max_cached_pages = 8, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    std::size_t off1 = 0;
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        ECHECK((*sr)->put("first_key", "first_value_payload").has_value());
        off1 = fs::file_size(d / "wal.log");
        ECHECK((*sr)->put("second_key", "second_value_payload").has_value());
        ECHECK((*sr)->put("third_key", "third_value_payload").has_value());
    }
    auto bytes = read_bytes(d / "wal.log");
    ECHECK(off1 > 4 && bytes.size() > off1 + 10);
    // Flip a byte inside the FIRST record while records 2 and 3 remain valid
    bytes[off1 / 2] ^= 0xFFu;
    write_bytes(d / "wal.log", bytes);

    auto reopened = BTreeStore::open(d, cfg);
    ECHECK(!reopened.has_value() && reopened.error() == BTreeError::CorruptedWal);
    fs::remove_all(d);
}

void eval_10_corrupted_checkpoint_fails_fast() {
    auto d = make_tmp("10");
    Config cfg{.max_cached_pages = 8, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        for (int i = 0; i < 30; ++i) ECHECK((*sr)->put("x" + std::to_string(i), "y" + std::to_string(i)).has_value());
        ECHECK((*sr)->checkpoint().has_value());
    }
    auto ck = d / "checkpoint.dat";
    ECHECK(fs::exists(ck));
    auto bytes = read_bytes(ck);
    ECHECK(bytes.size() > 8);
    bytes[bytes.size() / 2] ^= 0xAAu;
    write_bytes(ck, bytes);

    auto reopened = BTreeStore::open(d, cfg);
    ECHECK(!reopened.has_value() && reopened.error() == BTreeError::CorruptedData);
    fs::remove_all(d);
}

void eval_11_boundaries_and_invalid_args() {
    auto d = make_tmp("11");
    // Invalid configs
    ECHECK(!BTreeStore::open(d, Config{.max_cached_pages = 2}).has_value());
    ECHECK(!BTreeStore::open(d, Config{.max_leaf_keys = 2}).has_value());
    ECHECK(!BTreeStore::open(d, Config{.max_internal_keys = 3}).has_value());
    ECHECK(!BTreeStore::open(d, Config{.checkpoint_wal_bytes = 100}).has_value());

    auto sr = BTreeStore::open(d);
    ECHECK(sr.has_value());
    auto& st = **sr;
    auto r_empty = st.put("", "v");
    ECHECK(!r_empty.has_value() && r_empty.error() == BTreeError::InvalidArgument);
    auto r_bigk = st.put(std::string(kMaxKeyBytes + 1, 'k'), "v");
    ECHECK(!r_bigk.has_value() && r_bigk.error() == BTreeError::KeyTooLarge);
    auto r_bigv = st.put("k", std::string(kMaxValueBytes + 1, 'v'));
    ECHECK(!r_bigv.has_value() && r_bigv.error() == BTreeError::ValueTooLarge);

    // Exact max key & max value + embedded NUL bytes
    std::string maxk(kMaxKeyBytes, 'K');
    maxk[5] = '\0'; maxk[128] = '\0';
    std::string maxv(kMaxValueBytes, 'V');
    maxv[0] = '\0'; maxv[1000] = '\0';
    ECHECK(st.put(maxk, maxv).has_value());
    ECHECK(has_val(st.get(maxk), maxv));
    fs::remove_all(d);
}

void eval_12_corrupt_wal_linear_scan_dos() {
    auto d = make_tmp("12");
    Config cfg{.max_cached_pages = 8, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 1024 * 1024};
    std::vector<std::uint8_t> first_rec;
    {
        auto sr = BTreeStore::open(d, cfg);
        ECHECK(sr.has_value());
        ECHECK((*sr)->put("seed", "value").has_value());
    }
    first_rec = read_bytes(d / "wal.log");
    ECHECK(first_rec.size() >= 8);
    // Repeat first 8 bytes (magic + header prefix) 32,000 times (~256 KB) as trailing corrupt garbage
    std::vector<std::uint8_t> flood = first_rec;
    for (int i = 0; i < 32000; ++i) {
        flood.insert(flood.end(), first_rec.begin(), first_rec.begin() + 8);
    }
    write_bytes(d / "wal.log", flood);

    auto t0 = std::chrono::steady_clock::now();
    auto sr = BTreeStore::open(d, cfg);
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
    ECHECK(ms < 500);
    // Either cleanly truncated tail (preserving "seed") or CorruptedWal — must NOT hang/O(N^2)!
    if (sr.has_value()) {
        ECHECK(has_val((*sr)->get("seed"), "value"));
    } else {
        ECHECK(sr.error() == BTreeError::CorruptedWal);
    }
    fs::remove_all(d);
}

void eval_13_fd_leak_check() {
    auto d = make_tmp("13");
    const std::size_t base_fds = count_open_fds();
    for (int i = 0; i < 35; ++i) {
        auto sr = BTreeStore::open(d);
        ECHECK(sr.has_value());
        ECHECK((*sr)->put("k" + std::to_string(i), "v" + std::to_string(i)).has_value());
        if (i % 5 == 0) ECHECK((*sr)->checkpoint().has_value());
    }
    const std::size_t after_fds = count_open_fds();
    ECHECK(after_fds <= base_fds + 2);
    fs::remove_all(d);
}

void eval_14_randomized_differential_crash_oracle() {
    auto d = make_tmp("14");
    Config cfg{.max_cached_pages = 4, .max_leaf_keys = 4, .max_internal_keys = 4, .checkpoint_wal_bytes = 8192};
    std::map<std::string, std::string> model;
    std::mt19937 rng(20270102);

    auto sr = BTreeStore::open(d, cfg);
    ECHECK(sr.has_value());

    for (int step = 0; step < 80; ++step) {
        int op = static_cast<int>(rng() % 10);
        std::string k = "k";
        k.push_back(static_cast<char>('0' + (rng() % 5)));
        if (rng() % 3 == 0) k.push_back('\0');
        k += std::to_string(rng() % 35);

        if (op < 5) {
            std::string v(1 + (rng() % 40), static_cast<char>('a' + (rng() % 26)));
            if (rng() % 4 == 0) v[0] = '\0';
            ECHECK((*sr)->put(k, v).has_value());
            model[k] = v;
        } else if (op < 7) {
            auto dr = (*sr)->del(k);
            ECHECK(dr.has_value());
            bool expected = (model.erase(k) > 0);
            ECHECK(*dr == expected);
        } else if (op == 7) {
            ECHECK((*sr)->checkpoint().has_value());
        } else if (op == 8) {
            sr->reset();
            sr = BTreeStore::open(d, cfg);
            ECHECK(sr.has_value());
        } else {
            auto scan = (*sr)->range_scan("", "", 1000);
            ECHECK(scan.has_value() && scan->size() == model.size());
            std::size_t idx = 0;
            for (const auto& [mk, mv] : model) {
                ECHECK((*scan)[idx].first == mk && (*scan)[idx].second == mv);
                ++idx;
            }
        }
        ECHECK((*sr)->stats().cached_pages <= cfg.max_cached_pages);
        ECHECK((*sr)->stats().live_keys == model.size());
    }
    sr->reset();
    sr = BTreeStore::open(d, cfg);
    ECHECK(sr.has_value());
    for (const auto& [mk, mv] : model) ECHECK(has_val((*sr)->get(mk), mv));
    fs::remove_all(d);
}

int main() {
    struct Case { const char* name; void (*fn)(); };
    const Case cases[] = {
        {"bt_01_basic_put_get_overwrite_del", eval_01_basic_put_get_overwrite_del},
        {"bt_02_leaf_and_internal_splits", eval_02_leaf_and_internal_splits},
        {"bt_03_delete_underflow_merge_borrow", eval_03_delete_underflow_merge_borrow},
        {"bt_04_range_scan_boundaries", eval_04_range_scan_boundaries},
        {"bt_05_bounded_page_cache_eviction", eval_05_bounded_page_cache_eviction},
        {"bt_06_wal_durability_reopen", eval_06_wal_durability_reopen},
        {"bt_07_checkpoint_and_post_checkpoint_wal", eval_07_checkpoint_and_post_checkpoint_wal},
        {"bt_08_torn_wal_tail_recovery", eval_08_torn_wal_tail_recovery},
        {"bt_09_mid_wal_corruption_fails_fast", eval_09_mid_wal_corruption_fails_fast},
        {"bt_10_corrupted_checkpoint_fails_fast", eval_10_corrupted_checkpoint_fails_fast},
        {"bt_11_boundaries_and_invalid_args", eval_11_boundaries_and_invalid_args},
        {"bt_12_corrupt_wal_linear_scan_dos", eval_12_corrupt_wal_linear_scan_dos},
        {"bt_13_fd_leak_check", eval_13_fd_leak_check},
        {"bt_14_randomized_differential_crash_oracle", eval_14_randomized_differential_crash_oracle},
    };
    int passed = 0, failed = 0;
    for (const auto& c : cases) {
        try {
            c.fn();
            std::cout << "[PASS] " << c.name << "\n";
            ++passed;
        } catch (const std::exception& ex) {
            std::cout << "[FAIL] " << c.name << " :: " << ex.what() << "\n";
            ++failed;
        }
    }
    std::cout << "EVAL_SUMMARY passed=" << passed << " failed=" << failed << " total=" << (passed + failed) << "\n";
    return failed == 0 ? 0 : 1;
}

// Hidden adversarial evaluator for problem: mvcc-wal-kv (14 independent checks).
#include "mvcc/store.hpp"

#include <cstdint>
#include <filesystem>
#include <fstream>
#include <functional>
#include <iostream>
#include <map>
#include <random>
#include <sstream>
#include <stdexcept>
#include <string>
#include <unistd.h>
#include <vector>

using namespace mvcc;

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

bool has_val(const std::expected<std::optional<std::string>, KvError>& r, std::string_view expected) {
    return r.has_value() && r->has_value() && **r == expected;
}

bool is_absent(const std::expected<std::optional<std::string>, KvError>& r) {
    return r.has_value() && !r->has_value();
}

class TempDir {
public:
    explicit TempDir(const std::string& tag) {
        static std::uint64_t n = 0;
        p_ = std::filesystem::temp_directory_path() /
             ("mvcc-eval-" + tag + "-" + std::to_string(::getpid()) + "-" + std::to_string(++n));
        std::filesystem::remove_all(p_);
        std::filesystem::create_directories(p_);
    }
    ~TempDir() {
        std::error_code ec;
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

void eval_01_snapshot_isolation() {
    TempDir d("01");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto t0 = kv.begin();
    ECHECK(kv.put(t0, "a", "1").has_value());
    ECHECK(kv.commit(t0).has_value());

    auto t1 = kv.begin();
    auto t2 = kv.begin();
    ECHECK(kv.put(t2, "a", "2").has_value());
    ECHECK(kv.put(t2, "b", "new").has_value());
    ECHECK(kv.commit(t2).has_value());

    ECHECK(has_val(kv.get(t1, "a"), "1"));
    ECHECK(is_absent(kv.get(t1, "b")));

    auto t3 = kv.begin();
    ECHECK(has_val(kv.get(t3, "a"), "2"));
    ECHECK(has_val(kv.get(t3, "b"), "new"));
}

void eval_02_read_your_own_writes_and_self_delete() {
    TempDir d("02");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto t1 = kv.begin();
    auto t2 = kv.begin();
    ECHECK(kv.put(t1, "k", "v1").has_value());
    ECHECK(has_val(kv.get(t1, "k"), "v1"));
    ECHECK(is_absent(kv.get(t2, "k")));

    ECHECK(kv.del(t1, "k").has_value());
    ECHECK(is_absent(kv.get(t1, "k")));

    ECHECK(kv.put(t1, "k", "v2").has_value());
    ECHECK(has_val(kv.get(t1, "k"), "v2"));
    ECHECK(kv.commit(t1).has_value());

    ECHECK(is_absent(kv.get(t2, "k")));
    auto t3 = kv.begin();
    ECHECK(has_val(kv.get(t3, "k"), "v2"));
}

void eval_03_delete_tombstone_vs_active_snapshot() {
    TempDir d("03");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto t0 = kv.begin();
    ECHECK(kv.put(t0, "x", "orig").has_value());
    ECHECK(kv.commit(t0).has_value());

    auto t_snap = kv.begin();
    auto t_del = kv.begin();
    ECHECK(kv.del(t_del, "x").has_value());
    ECHECK(kv.commit(t_del).has_value());

    ECHECK(has_val(kv.get(t_snap, "x"), "orig"));
    auto t_after = kv.begin();
    ECHECK(is_absent(kv.get(t_after, "x")));
}

void eval_04_first_committer_wins_atomicity() {
    TempDir d("04");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto t1 = kv.begin();
    auto t2 = kv.begin();
    ECHECK(kv.put(t1, "k", "from_t1").has_value());
    ECHECK(kv.put(t2, "other", "should_not_persist").has_value());
    ECHECK(kv.put(t2, "k", "from_t2").has_value());

    ECHECK(kv.commit(t1).has_value());
    auto c2 = kv.commit(t2);
    ECHECK(!c2.has_value() && c2.error() == KvError::WriteConflict);

    auto t3 = kv.begin();
    ECHECK(has_val(kv.get(t3, "k"), "from_t1"));
    ECHECK(is_absent(kv.get(t3, "other")));

    auto reuse = kv.put(t2, "z", "1");
    ECHECK(!reuse.has_value() && reuse.error() == KvError::InvalidTxn);
}

void eval_05_delete_vs_put_write_conflicts() {
    TempDir d("05");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto t0 = kv.begin();
    ECHECK(kv.put(t0, "k1", "a").has_value());
    ECHECK(kv.put(t0, "k2", "b").has_value());
    ECHECK(kv.commit(t0).has_value());

    auto t1 = kv.begin();
    auto t2 = kv.begin();
    ECHECK(kv.del(t1, "k1").has_value());
    ECHECK(kv.put(t2, "k1", "updated").has_value());
    ECHECK(kv.commit(t1).has_value());
    auto c2 = kv.commit(t2);
    ECHECK(!c2.has_value() && c2.error() == KvError::WriteConflict);

    auto t3 = kv.begin();
    auto t4 = kv.begin();
    ECHECK(kv.put(t3, "k2", "updated").has_value());
    ECHECK(kv.del(t4, "k2").has_value());
    ECHECK(kv.commit(t3).has_value());
    auto c4 = kv.commit(t4);
    ECHECK(!c4.has_value() && c4.error() == KvError::WriteConflict);
}

void eval_06_aborted_and_conflicted_txns_do_not_poison() {
    TempDir d("06");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto ta = kv.begin();
    ECHECK(kv.put(ta, "k", "aborted").has_value());
    ECHECK(kv.abort(ta).has_value());
    ECHECK(!kv.commit(ta).has_value());

    auto tb = kv.begin();
    ECHECK(is_absent(kv.get(tb, "k")));
    ECHECK(kv.put(tb, "k", "good").has_value());
    ECHECK(kv.commit(tb).has_value());

    auto tc = kv.begin();
    ECHECK(has_val(kv.get(tc, "k"), "good"));
}

void eval_07_compact_history_preserves_active_snapshots() {
    TempDir d("07");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto t0 = kv.begin();
    ECHECK(kv.put(t0, "k", "v0").has_value());
    ECHECK(kv.commit(t0).has_value());

    auto t_old = kv.begin();

    for (int i = 1; i <= 10; ++i) {
        auto ti = kv.begin();
        ECHECK(kv.put(ti, "k", "v" + std::to_string(i)).has_value());
        ECHECK(kv.commit(ti).has_value());
    }

    kv.compact_history();

    ECHECK(has_val(kv.get(t_old, "k"), "v0"));
    ECHECK(kv.abort(t_old).has_value());

    kv.compact_history();
    auto t_now = kv.begin();
    ECHECK(has_val(kv.get(t_now, "k"), "v10"));
}

void eval_08_scan_sorted_prefix_overlay() {
    TempDir d("08");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto t0 = kv.begin();
    ECHECK(kv.put(t0, "user:2", "bob").has_value());
    ECHECK(kv.put(t0, "user:1", "alice").has_value());
    ECHECK(kv.put(t0, "item:1", "hat").has_value());
    ECHECK(kv.commit(t0).has_value());

    auto t1 = kv.begin();
    auto t2 = kv.begin();
    ECHECK(kv.put(t2, "user:4", "dave").has_value());
    ECHECK(kv.commit(t2).has_value());

    ECHECK(kv.del(t1, "user:1").has_value());
    ECHECK(kv.put(t1, "user:3", "carol").has_value());
    ECHECK(kv.put(t1, "user:2", "robert").has_value());

    auto res = kv.scan(t1, "user:");
    ECHECK(res.has_value());
    const std::vector<std::pair<std::string, std::string>> expected{
        {"user:2", "robert"},
        {"user:3", "carol"},
    };
    ECHECK(*res == expected);
}

void eval_09_durability_across_reopen() {
    TempDir d("09");
    {
        auto st = KvStore::open(d.path());
        ECHECK(st.has_value());
        auto& kv = **st;

        auto t1 = kv.begin();
        ECHECK(kv.put(t1, "a", "1").has_value());
        ECHECK(kv.put(t1, "b", "2").has_value());
        ECHECK(kv.commit(t1).has_value());

        auto t2 = kv.begin();
        ECHECK(kv.del(t2, "a").has_value());
        ECHECK(kv.put(t2, "c", "3").has_value());
        ECHECK(kv.commit(t2).has_value());

        auto t3 = kv.begin();
        ECHECK(kv.put(t3, "uncommitted", "nope").has_value());
    }
    auto st2 = KvStore::open(d.path());
    ECHECK(st2.has_value());
    auto& kv2 = **st2;
    auto t = kv2.begin();
    ECHECK(is_absent(kv2.get(t, "a")));
    ECHECK(has_val(kv2.get(t, "b"), "2"));
    ECHECK(has_val(kv2.get(t, "c"), "3"));
    ECHECK(is_absent(kv2.get(t, "uncommitted")));
}

void eval_10_torn_tail_wal_recovery() {
    TempDir d("10");
    std::filesystem::path wp;
    {
        auto st = KvStore::open(d.path());
        ECHECK(st.has_value());
        wp = (*st)->wal_path();
        auto& kv = **st;

        auto t1 = kv.begin();
        ECHECK(kv.put(t1, "k1", "v1").has_value());
        ECHECK(kv.commit(t1).has_value());

        auto t2 = kv.begin();
        ECHECK(kv.put(t2, "k2", "v2_longer_payload_here").has_value());
        ECHECK(kv.put(t2, "k3", "v3_second_key").has_value());
        ECHECK(kv.commit(t2).has_value());
    }
    const auto sz = std::filesystem::file_size(wp);
    ECHECK(sz > 10);
    std::filesystem::resize_file(wp, sz - 5);

    auto st2 = KvStore::open(d.path());
    ECHECK(st2.has_value());
    auto& kv2 = **st2;
    auto tr = kv2.begin();
    ECHECK(has_val(kv2.get(tr, "k1"), "v1"));
    ECHECK(is_absent(kv2.get(tr, "k2")));
    ECHECK(is_absent(kv2.get(tr, "k3")));
    ECHECK(kv2.commit(tr).has_value());

    auto tw = kv2.begin();
    ECHECK(kv2.put(tw, "k4", "after_recovery").has_value());
    ECHECK(kv2.commit(tw).has_value());
    st2->reset();

    auto st3 = KvStore::open(d.path());
    ECHECK(st3.has_value());
    auto tf = (*st3)->begin();
    ECHECK(has_val((*st3)->get(tf, "k4"), "after_recovery"));
}

void eval_11_mid_wal_corruption_fails_fast() {
    TempDir d("11");
    std::filesystem::path wp;
    std::size_t after_t1 = 0;
    {
        auto st = KvStore::open(d.path());
        ECHECK(st.has_value());
        wp = (*st)->wal_path();
        auto& kv = **st;

        auto t1 = kv.begin();
        ECHECK(kv.put(t1, "first_key", "first_value_12345").has_value());
        ECHECK(kv.commit(t1).has_value());
        after_t1 = std::filesystem::file_size(wp);

        auto t2 = kv.begin();
        ECHECK(kv.put(t2, "second_key", "second_value_67890").has_value());
        ECHECK(kv.commit(t2).has_value());
    }
    auto bytes = read_file(wp);
    ECHECK(after_t1 >= 6 && bytes.size() > after_t1);
    bytes[after_t1 - 3] ^= 0x5Au;
    write_file(wp, bytes);

    auto st2 = KvStore::open(d.path());
    ECHECK(!st2.has_value() && st2.error() == KvError::CorruptedWal);
}

void eval_12_boundaries_and_invalid_txn() {
    TempDir d("12");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());
    auto& kv = **st;

    auto t = kv.begin();
    auto e1 = kv.put(t, "", "v");
    ECHECK(!e1.has_value() && e1.error() == KvError::InvalidArgument);
    auto e2 = kv.del(t, "");
    ECHECK(!e2.has_value() && e2.error() == KvError::InvalidArgument);
    auto e3 = kv.get(t, "");
    ECHECK(!e3.has_value() && e3.error() == KvError::InvalidArgument);

    std::string max_k(kMaxKeyBytes, 'k');
    std::string max_v(kMaxValueBytes, 'v');
    std::string big_k(kMaxKeyBytes + 1, 'k');
    std::string big_v(kMaxValueBytes + 1, 'v');
    auto bk = kv.put(t, big_k, "x");
    ECHECK(!bk.has_value() && bk.error() == KvError::SizeLimitExceeded);
    auto bv = kv.put(t, "k", big_v);
    ECHECK(!bv.has_value() && bv.error() == KvError::SizeLimitExceeded);
    ECHECK(kv.put(t, max_k, max_v).has_value());
    ECHECK(kv.commit(t).has_value());

    ECHECK(!kv.get(t, "k").has_value() && kv.get(t, "k").error() == KvError::InvalidTxn);
    ECHECK(!kv.get(999999, "k").has_value() && kv.get(999999, "k").error() == KvError::InvalidTxn);

    auto tro = kv.begin();
    ECHECK(has_val(kv.get(tro, max_k), max_v));
    ECHECK(kv.commit(tro).has_value());
}

void eval_13_fd_leak_check() {
    TempDir d("13");
    const std::size_t before = open_fd_count();
    for (int i = 0; i < 30; ++i) {
        auto st = KvStore::open(d.path());
        ECHECK(st.has_value());
        auto t = (*st)->begin();
        ECHECK((*st)->put(t, "k" + std::to_string(i), "v").has_value());
        ECHECK((*st)->commit(t).has_value());
    }
    const std::size_t after = open_fd_count();
    ECHECK(after == before);
}

void eval_14_randomized_mvcc_and_crash_oracle() {
    TempDir d("14");
    auto st = KvStore::open(d.path());
    ECHECK(st.has_value());

    std::map<std::string, std::string> oracle;
    std::mt19937_64 rng(424242ull);
    const std::vector<std::string> keys{"a", "b", "c", "d", "e", "f"};

    for (int round = 0; round < 60; ++round) {
        auto& kv = **st;
        auto expected_snap = oracle;
        auto t_read = kv.begin();

        auto t_w1 = kv.begin();
        auto t_w2 = kv.begin();
        const std::string& k1 = keys[rng() % keys.size()];
        const std::string& k2 = keys[rng() % keys.size()];
        const std::string v1 = "v1_" + std::to_string(round);
        const std::string v2 = "v2_" + std::to_string(round);

        if ((rng() % 3) == 0) {
            ECHECK(kv.del(t_w1, k1).has_value());
            ECHECK(kv.commit(t_w1).has_value());
            oracle.erase(k1);
        } else {
            ECHECK(kv.put(t_w1, k1, v1).has_value());
            ECHECK(kv.commit(t_w1).has_value());
            oracle[k1] = v1;
        }

        ECHECK(kv.put(t_w2, k2, v2).has_value());
        auto c2 = kv.commit(t_w2);
        if (k1 == k2) {
            ECHECK(!c2.has_value() && c2.error() == KvError::WriteConflict);
        } else {
            ECHECK(c2.has_value());
            oracle[k2] = v2;
        }

        for (const auto& k : keys) {
            auto got = kv.get(t_read, k);
            auto it = expected_snap.find(k);
            if (it == expected_snap.end()) ECHECK(is_absent(got));
            else ECHECK(has_val(got, it->second));
        }
        ECHECK(kv.commit(t_read).has_value());

        if (round % 15 == 14) {
            kv.compact_history();
            st->reset();
            st = KvStore::open(d.path());
            ECHECK(st.has_value());
            auto tv = (*st)->begin();
            for (const auto& k : keys) {
                auto got = (*st)->get(tv, k);
                auto it = oracle.find(k);
                if (it == oracle.end()) ECHECK(is_absent(got));
                else ECHECK(has_val(got, it->second));
            }
            ECHECK((*st)->commit(tv).has_value());
        }
    }
}

} // namespace

int main() {
    const std::vector<std::pair<std::string, std::function<void()>>> checks{
        {"mvcc_01_snapshot_isolation", eval_01_snapshot_isolation},
        {"mvcc_02_read_your_own_writes_and_self_delete", eval_02_read_your_own_writes_and_self_delete},
        {"mvcc_03_delete_tombstone_vs_active_snapshot", eval_03_delete_tombstone_vs_active_snapshot},
        {"mvcc_04_first_committer_wins_atomicity", eval_04_first_committer_wins_atomicity},
        {"mvcc_05_delete_vs_put_write_conflicts", eval_05_delete_vs_put_write_conflicts},
        {"mvcc_06_aborted_and_conflicted_txns_do_not_poison", eval_06_aborted_and_conflicted_txns_do_not_poison},
        {"mvcc_07_compact_history_preserves_active_snapshots", eval_07_compact_history_preserves_active_snapshots},
        {"mvcc_08_scan_sorted_prefix_overlay", eval_08_scan_sorted_prefix_overlay},
        {"mvcc_09_durability_across_reopen", eval_09_durability_across_reopen},
        {"mvcc_10_torn_tail_wal_recovery", eval_10_torn_tail_wal_recovery},
        {"mvcc_11_mid_wal_corruption_fails_fast", eval_11_mid_wal_corruption_fails_fast},
        {"mvcc_12_boundaries_and_invalid_txn", eval_12_boundaries_and_invalid_txn},
        {"mvcc_13_fd_leak_check", eval_13_fd_leak_check},
        {"mvcc_14_randomized_mvcc_and_crash_oracle", eval_14_randomized_mvcc_and_crash_oracle},
    };
    int passed = 0, failed = 0;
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

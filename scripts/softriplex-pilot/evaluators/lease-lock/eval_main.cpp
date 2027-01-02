#include "lease/manager.hpp"

#include <cstdint>
#include <iostream>
#include <limits>
#include <map>
#include <optional>
#include <random>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

using namespace lease;

struct CheckFail : std::runtime_error { using std::runtime_error::runtime_error; };

#define ECHECK(cond) do { \
    if (!(cond)) { \
        std::ostringstream _oss; \
        _oss << "line " << __LINE__ << ": " << #cond; \
        throw CheckFail(_oss.str()); \
    } \
} while (0)

struct EvalStorage : IStorage {
    PersistedState durable;
    std::optional<PersistedState> staged;
    bool fail_next_stage = false;
    bool fail_next_sync = false;
    std::uint64_t syncs = 0;
    std::uint64_t discards = 0;

    std::expected<PersistedState, StorageError> load() override { return durable; }
    std::expected<void, StorageError> stage_state(const PersistedState& s) override {
        if (fail_next_stage) { fail_next_stage = false; return std::unexpected(StorageError::IoError); }
        staged = s;
        return {};
    }
    std::expected<void, StorageError> sync() override {
        if (fail_next_sync) { fail_next_sync = false; return std::unexpected(StorageError::IoError); }
        if (staged) { durable = *staged; staged.reset(); }
        ++syncs;
        return {};
    }
    void discard_unsynced() noexcept override {
        staged.reset();
        ++discards;
    }
};

struct EvalClock : IClock {
    TickMs now = 1000;
    TickMs now_ms() const override { return now; }
    void adv(TickMs d) { now += d; } // unsigned modular wrap intentional
};

void eval_01_acquire_renew_release_basics() {
    EvalStorage s; EvalClock c;
    auto mr = LeaseManager::create({}, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    auto a = m.acquire({1, 10, "L1", 500});
    ECHECK(a.has_value() && a->granted && !a->queued && a->token == 1 && a->expires_at_ms == 1500);
    ECHECK(m.validate_fenced_write("L1", 1, 1).has_value());
    ECHECK(s.syncs >= 1 && s.durable.next_fencing_token >= 2);

    c.adv(200);
    auto r = m.renew({1, "L1", 1, 600});
    ECHECK(r.has_value() && *r == 1800);

    auto rel = m.release({1, "L1", 1});
    ECHECK(rel.has_value() && !rel->has_value());
    ECHECK(!m.validate_fenced_write("L1", 1, 1).has_value());
}

void eval_02_fencing_monotonicity_across_reopen() {
    EvalStorage s; EvalClock c;
    FencingToken t1 = 0, t2 = 0, t3 = 0;
    {
        auto mr = LeaseManager::create({}, s, c);
        ECHECK(mr.has_value());
        auto a1 = (*mr)->acquire({1, 1, "res", 300});
        ECHECK(a1.has_value() && a1->granted);
        t1 = a1->token;
        ECHECK((*mr)->release({1, "res", t1}).has_value());
        auto a2 = (*mr)->acquire({2, 2, "res", 300});
        ECHECK(a2.has_value() && a2->granted && a2->token > t1);
        t2 = a2->token;
    }
    // Crash & reopen: next token MUST stay strictly greater than t2 and t1 remains rejected!
    {
        auto mr = LeaseManager::create({}, s, c);
        ECHECK(mr.has_value());
        ECHECK((*mr)->validate_fenced_write("res", 2, t2).has_value());
        auto bad = (*mr)->validate_fenced_write("res", 1, t1);
        ECHECK(!bad.has_value() && bad.error() == LeaseError::StaleToken);
        c.adv(400);
        auto a3 = (*mr)->acquire({3, 3, "res", 300});
        ECHECK(a3.has_value() && a3->granted && a3->token > t2);
        t3 = a3->token;
        ECHECK(t3 > t2 && t2 > t1);
    }
}

void eval_03_stale_token_rejected_after_reacquire() {
    EvalStorage s; EvalClock c;
    auto mr = LeaseManager::create({}, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    auto a1 = m.acquire({1, 1, "db", 200});
    ECHECK(a1.has_value() && a1->granted);
    FencingToken t1 = a1->token;

    c.adv(250);
    auto a2 = m.acquire({2, 1, "db", 200});
    ECHECK(a2.has_value() && a2->granted && a2->token > t1);
    FencingToken t2 = a2->token;

    // Client 1's old token must fail validate, renew, and release!
    ECHECK(!m.validate_fenced_write("db", 1, t1).has_value());
    ECHECK(!m.renew({1, "db", t1, 200}).has_value());
    ECHECK(!m.release({1, "db", t1}).has_value());

    // Client 1 re-acquires with t3 > t2 -> t1 and t2 STILL fail permanently!
    c.adv(250);
    auto a3 = m.acquire({1, 2, "db", 200});
    ECHECK(a3.has_value() && a3->granted && a3->token > t2);
    ECHECK(!m.validate_fenced_write("db", 1, t1).has_value() && m.validate_fenced_write("db", 1, t1).error() == LeaseError::StaleToken);
    ECHECK(!m.validate_fenced_write("db", 2, t2).has_value() && m.validate_fenced_write("db", 2, t2).error() == LeaseError::StaleToken);
    ECHECK(m.validate_fenced_write("db", 1, a3->token).has_value());
}

void eval_04_transactional_sync_failure_rollback_on_acquire() {
    EvalStorage s; EvalClock c;
    auto mr = LeaseManager::create({}, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    s.fail_next_sync = true;
    auto f = m.acquire({1, 10, "k", 500});
    ECHECK(!f.has_value() && f.error() == LeaseError::StorageFailed);
    ECHECK(s.discards >= 1);
    ECHECK(!m.validate_fenced_write("k", 1, 1).has_value());

    // Immediate retry MUST succeed (no permanent fault latching!)
    auto ok = m.acquire({1, 10, "k", 500});
    ECHECK(ok.has_value() && ok->granted && ok->token >= 1);
    ECHECK(m.validate_fenced_write("k", 1, ok->token).has_value());
}

void eval_05_transactional_sync_failure_rollback_on_release_and_renew() {
    EvalStorage s; EvalClock c;
    auto mr = LeaseManager::create({}, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    auto a1 = m.acquire({1, 1, "k", 500});
    ECHECK(a1.has_value() && a1->granted);
    auto q2 = m.acquire({2, 1, "k", 500});
    ECHECK(q2.has_value() && !q2->granted && q2->queued);

    // Failed sync on renew rolls back cleanly
    c.adv(100);
    s.fail_next_sync = true;
    auto rf = m.renew({1, "k", a1->token, 1000});
    ECHECK(!rf.has_value() && rf.error() == LeaseError::StorageFailed);
    ECHECK(m.inspect("k")->expires_at_ms == 1500);

    // Failed sync on release with queued waiter keeps client 1 holding and client 2 queued!
    s.fail_next_sync = true;
    auto relf = m.release({1, "k", a1->token});
    ECHECK(!relf.has_value() && relf.error() == LeaseError::StorageFailed);
    ECHECK(m.inspect("k")->held && m.inspect("k")->holder == 1 && m.inspect("k")->queued_waiters == 1);

    // Retry release succeeds and promotes client 2 with higher token!
    auto relok = m.release({1, "k", a1->token});
    ECHECK(relok.has_value() && relok->has_value() && (*relok)->client_id == 2 && (*relok)->token > a1->token);
    ECHECK(m.validate_fenced_write("k", 2, (*relok)->token).has_value());
}

void eval_06_idempotent_acquire_replay() {
    EvalStorage s; EvalClock c;
    auto mr = LeaseManager::create({}, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    auto a1 = m.acquire({1, 777, "job", 500});
    ECHECK(a1.has_value() && a1->granted);
    c.adv(100);
    auto a1_dup = m.acquire({1, 777, "job", 500});
    ECHECK(a1_dup.has_value() && a1_dup->granted && a1_dup->token == a1->token && a1_dup->expires_at_ms == a1->expires_at_ms);

    // Different request_id from same client while holding must NOT double-increment or queue self
    const auto tok_before = m.next_fencing_token();
    auto a1_other = m.acquire({1, 778, "job", 500});
    if (a1_other.has_value() && a1_other->granted) {
        ECHECK(a1_other->token == a1->token);
    }
    ECHECK(m.next_fencing_token() == tok_before);
    ECHECK(m.inspect("job")->queued_waiters == 0);
}

void eval_07_fifo_waiter_promotion_on_release_and_expiry() {
    EvalStorage s; EvalClock c;
    auto mr = LeaseManager::create({}, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    auto a1 = m.acquire({1, 1, "q", 300});
    ECHECK(a1.has_value() && a1->granted);
    // Queue 2, 3, 4 and send duplicate from 2
    auto w2 = m.acquire({2, 1, "q", 300});
    auto w2d = m.acquire({2, 2, "q", 300});
    auto w3 = m.acquire({3, 1, "q", 300});
    auto w4 = m.acquire({4, 1, "q", 300});
    ECHECK(w2.has_value() && w2->queued && w2->holder_hint == 1);
    ECHECK(w2d.has_value() && w2d->queued);
    ECHECK(w3.has_value() && w3->queued);
    ECHECK(w4.has_value() && w4->queued);
    ECHECK(m.inspect("q")->queued_waiters == 3);

    // Release promotes 2
    auto p2 = m.release({1, "q", a1->token});
    ECHECK(p2.has_value() && p2->has_value() && (*p2)->client_id == 2 && (*p2)->token > a1->token);

    // Expiry + tick promotes 3
    c.adv(350);
    auto ev3 = m.tick();
    ECHECK(ev3.has_value() && ev3->size() == 1 && (*ev3)[0].client_id == 3 && (*ev3)[0].token > (*p2)->token);

    // Expiry + tick promotes 4
    c.adv(350);
    auto ev4 = m.tick();
    ECHECK(ev4.has_value() && ev4->size() == 1 && (*ev4)[0].client_id == 4 && (*ev4)[0].token > (*ev3)[0].token);
    ECHECK(m.inspect("q")->queued_waiters == 0);
}

void eval_08_tick_wraparound_near_uint64_max() {
    EvalStorage s; EvalClock c;
    c.now = std::numeric_limits<TickMs>::max() - 50u;
    auto mr = LeaseManager::create({}, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    auto a = m.acquire({1, 1, "wrap", 200});
    ECHECK(a.has_value() && a->granted);
    // Advance 49 -> UINT64_MAX - 1 (still valid)
    c.adv(49);
    ECHECK(m.validate_fenced_write("wrap", 1, a->token).has_value());
    // Advance 51 -> 50 (wrapped past 0, total elapsed = 100 < 200 -> still valid!)
    c.adv(51);
    ECHECK(m.validate_fenced_write("wrap", 1, a->token).has_value());
    auto t_mid = m.tick();
    ECHECK(t_mid.has_value() && t_mid->empty());
    // Advance 101 -> total elapsed = 201 >= 200 -> expired!
    c.adv(101);
    auto v = m.validate_fenced_write("wrap", 1, a->token);
    ECHECK(!v.has_value() && v.error() == LeaseError::LeaseExpired);
    auto a2 = m.acquire({2, 1, "wrap", 200});
    ECHECK(a2.has_value() && a2->granted && a2->token > a->token);
}

void eval_09_bounds_and_invalid_inputs() {
    EvalStorage s; EvalClock c;
    ECHECK(!LeaseManager::create(Config{.min_ttl_ms = 0, .max_ttl_ms = 100}, s, c).has_value());
    ECHECK(!LeaseManager::create(Config{.min_ttl_ms = 500, .max_ttl_ms = 100}, s, c).has_value());
    ECHECK(!LeaseManager::create(Config{.max_locks = 0}, s, c).has_value());

    Config cfg{.min_ttl_ms = 100, .max_ttl_ms = 1000, .max_locks = 2, .max_waiters_per_lock = 1, .max_idempotency_entries = 16};
    auto mr = LeaseManager::create(cfg, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    ECHECK(m.acquire({0, 1, "a", 200}).error() == LeaseError::InvalidArgument);
    ECHECK(m.acquire({1, 1, "", 200}).error() == LeaseError::InvalidArgument);
    ECHECK(m.acquire({1, 1, std::string(kMaxLockNameBytes + 1, 'x'), 200}).error() == LeaseError::InvalidArgument);
    ECHECK(m.acquire({1, 1, "a", 50}).error() == LeaseError::InvalidTtl);
    ECHECK(m.acquire({1, 1, "a", 2000}).error() == LeaseError::InvalidTtl);
    ECHECK(m.validate_fenced_write("a", 1, 0).error() == LeaseError::InvalidArgument);

    ECHECK(m.acquire({1, 1, "a", 200}).has_value());
    ECHECK(m.acquire({1, 2, "b", 200}).has_value());
    ECHECK(m.acquire({1, 3, "c", 200}).error() == LeaseError::TooManyLocks);

    ECHECK(m.acquire({2, 1, "a", 200}).has_value()); // waiter slot 1/1
    ECHECK(m.acquire({3, 1, "a", 200}).error() == LeaseError::WaiterQueueFull);
}

void eval_10_expired_lease_cannot_renew_or_release_even_before_tick() {
    EvalStorage s; EvalClock c;
    auto mr = LeaseManager::create({}, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    auto a = m.acquire({1, 1, "hot", 200});
    ECHECK(a.has_value() && a->granted);
    c.adv(201); // Do NOT call tick()!

    ECHECK(!m.validate_fenced_write("hot", 1, a->token).has_value());
    ECHECK(!m.renew({1, "hot", a->token, 300}).has_value());
    ECHECK(!m.release({1, "hot", a->token}).has_value());

    auto b = m.acquire({2, 1, "hot", 300});
    ECHECK(b.has_value() && b->granted && b->token > a->token);
}

void eval_11_reopen_preserves_active_and_ignores_expired() {
    EvalStorage s; EvalClock c;
    FencingToken t_short = 0, t_long = 0;
    {
        auto mr = LeaseManager::create({}, s, c);
        ECHECK(mr.has_value());
        auto a1 = (*mr)->acquire({1, 1, "short", 200});
        auto a2 = (*mr)->acquire({2, 1, "long", 2000});
        ECHECK(a1.has_value() && a2.has_value());
        t_short = a1->token; t_long = a2->token;
    }
    c.adv(500);
    {
        auto mr = LeaseManager::create({}, s, c);
        ECHECK(mr.has_value());
        ECHECK((*mr)->validate_fenced_write("long", 2, t_long).has_value());
        ECHECK(!(*mr)->validate_fenced_write("short", 1, t_short).has_value());
        auto a3 = (*mr)->acquire({3, 1, "short", 200});
        ECHECK(a3.has_value() && a3->granted && a3->token > t_long);
    }
}

void eval_12_idempotency_table_bounded_eviction() {
    EvalStorage s; EvalClock c;
    Config cfg{.min_ttl_ms = 100, .max_ttl_ms = 60000, .max_locks = 64, .max_waiters_per_lock = 8, .max_idempotency_entries = 16};
    auto mr = LeaseManager::create(cfg, s, c);
    ECHECK(mr.has_value());
    auto& m = **mr;

    FencingToken last_tok = 0;
    for (std::uint64_t i = 1; i <= 250; ++i) {
        auto a = m.acquire({1, i, "loop", 500});
        ECHECK(a.has_value() && a->granted && a->token > last_tok);
        last_tok = a->token;
        if (i < 250) ECHECK(m.release({1, "loop", a->token}).has_value());
    }
    // Most recent entry (250) must still be idempotent!
    auto dup = m.acquire({1, 250, "loop", 500});
    ECHECK(dup.has_value() && dup->granted && dup->token == last_tok);
}

void eval_13_storage_load_corruption_refused() {
    EvalClock c;
    {
        EvalStorage s;
        s.durable.next_fencing_token = 0;
        auto r = LeaseManager::create({}, s, c);
        ECHECK(!r.has_value() && std::holds_alternative<StorageError>(r.error()) && std::get<StorageError>(r.error()) == StorageError::CorruptedState);
    }
    {
        EvalStorage s;
        s.durable.next_fencing_token = 5;
        s.durable.locks = {PersistedLockRecord{"dup", 2, true, 1, 2, 100, 500}, PersistedLockRecord{"dup", 3, false, 0, 0, 0, 0}};
        auto r = LeaseManager::create({}, s, c);
        ECHECK(!r.has_value() && std::holds_alternative<StorageError>(r.error()) && std::get<StorageError>(r.error()) == StorageError::CorruptedState);
    }
    {
        EvalStorage s;
        s.durable.next_fencing_token = 3;
        s.durable.locks = {PersistedLockRecord{"bad", 5, true, 1, 5, 100, 500}};
        auto r = LeaseManager::create({}, s, c);
        ECHECK(!r.has_value() && std::holds_alternative<StorageError>(r.error()) && std::get<StorageError>(r.error()) == StorageError::CorruptedState);
    }
    {
        EvalStorage s;
        s.durable.next_fencing_token = 5;
        s.durable.locks = {PersistedLockRecord{"zero_holder", 2, true, 0, 2, 100, 500}};
        auto r = LeaseManager::create({}, s, c);
        ECHECK(!r.has_value() && std::holds_alternative<StorageError>(r.error()) && std::get<StorageError>(r.error()) == StorageError::CorruptedState);
    }
}

void eval_14_randomized_multi_client_crash_and_fault_oracle() {
    EvalStorage s; EvalClock c;
    c.now = std::numeric_limits<TickMs>::max() - 1000u;
    Config cfg{.min_ttl_ms = 100, .max_ttl_ms = 5000, .max_locks = 16, .max_waiters_per_lock = 4, .max_idempotency_entries = 64};
    auto mr = LeaseManager::create(cfg, s, c);
    ECHECK(mr.has_value());

    std::mt19937_64 rng(99887766);
    std::map<std::string, FencingToken> max_seen_token;
    std::map<std::string, std::pair<ClientId, FencingToken>> known_active;
    std::uint64_t req_seq = 1;
    FencingToken global_max = 0;

    for (int step = 0; step < 120; ++step) {
        std::string lname = "L" + std::to_string(rng() % 4);
        ClientId cid = 1 + (rng() % 5);
        int op = static_cast<int>(rng() % 10);

        if (rng() % 9 == 0) s.fail_next_sync = true;

        if (op < 4) {
            const auto prev_it = known_active.find(lname);
            const bool same_holder_reacquire = (prev_it != known_active.end() && prev_it->second.first == cid);
            const FencingToken prev_tok = same_holder_reacquire ? prev_it->second.second : 0;
            auto r = (*mr)->acquire({cid, req_seq++, lname, 100 + (rng() % 400)});
            if (r.has_value() && r->granted) {
                if (same_holder_reacquire && r->token == prev_tok) {
                    ECHECK((*mr)->validate_fenced_write(lname, cid, r->token).has_value());
                } else {
                    ECHECK(r->token > global_max);
                    ECHECK(r->token > max_seen_token[lname]);
                    global_max = r->token;
                    max_seen_token[lname] = r->token;
                    known_active[lname] = {cid, r->token};
                    ECHECK((*mr)->validate_fenced_write(lname, cid, r->token).has_value());
                }
            }
        } else if (op < 6) {
            auto it = known_active.find(lname);
            if (it != known_active.end()) {
                (void)(*mr)->renew({it->second.first, lname, it->second.second, 200});
            }
        } else if (op < 8) {
            auto it = known_active.find(lname);
            if (it != known_active.end()) {
                auto rel = (*mr)->release({it->second.first, lname, it->second.second});
                if (rel.has_value()) {
                    if (rel->has_value()) {
                        ECHECK((*rel)->token > global_max);
                        global_max = (*rel)->token;
                        max_seen_token[lname] = (*rel)->token;
                        known_active[lname] = {(*rel)->client_id, (*rel)->token};
                    } else {
                        known_active.erase(lname);
                    }
                }
            }
        } else if (op == 8) {
            c.adv(50 + (rng() % 300));
            auto evs = (*mr)->tick();
            if (evs.has_value()) {
                for (const auto& ev : *evs) {
                    ECHECK(ev.token > global_max);
                    global_max = ev.token;
                    max_seen_token[ev.lock_name] = ev.token;
                    known_active[ev.lock_name] = {ev.client_id, ev.token};
                }
            }
        } else {
            s.fail_next_sync = false;
            mr = LeaseManager::create(cfg, s, c);
            ECHECK(mr.has_value());
            ECHECK((*mr)->next_fencing_token() > global_max);
        }
        // Any token strictly less than max_seen_token[lname] MUST be rejected!
        if (max_seen_token[lname] > 1) {
            auto stale = (*mr)->validate_fenced_write(lname, cid, max_seen_token[lname] - 1);
            ECHECK(!stale.has_value());
        }
        s.fail_next_sync = false;
    }
}

int main() {
    struct Case { const char* name; void (*fn)(); };
    const Case cases[] = {
        {"ll_01_acquire_renew_release_basics", eval_01_acquire_renew_release_basics},
        {"ll_02_fencing_monotonicity_across_reopen", eval_02_fencing_monotonicity_across_reopen},
        {"ll_03_stale_token_rejected_after_reacquire", eval_03_stale_token_rejected_after_reacquire},
        {"ll_04_transactional_sync_failure_rollback_on_acquire", eval_04_transactional_sync_failure_rollback_on_acquire},
        {"ll_05_transactional_sync_failure_rollback_on_release_and_renew", eval_05_transactional_sync_failure_rollback_on_release_and_renew},
        {"ll_06_idempotent_acquire_replay", eval_06_idempotent_acquire_replay},
        {"ll_07_fifo_waiter_promotion_on_release_and_expiry", eval_07_fifo_waiter_promotion_on_release_and_expiry},
        {"ll_08_tick_wraparound_near_uint64_max", eval_08_tick_wraparound_near_uint64_max},
        {"ll_09_bounds_and_invalid_inputs", eval_09_bounds_and_invalid_inputs},
        {"ll_10_expired_lease_cannot_renew_or_release_even_before_tick", eval_10_expired_lease_cannot_renew_or_release_even_before_tick},
        {"ll_11_reopen_preserves_active_and_ignores_expired", eval_11_reopen_preserves_active_and_ignores_expired},
        {"ll_12_idempotency_table_bounded_eviction", eval_12_idempotency_table_bounded_eviction},
        {"ll_13_storage_load_corruption_refused", eval_13_storage_load_corruption_refused},
        {"ll_14_randomized_multi_client_crash_and_fault_oracle", eval_14_randomized_multi_client_crash_and_fault_oracle},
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

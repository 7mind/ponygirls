// Hidden adversarial evaluator for problem: raft-core (14 independent checks).
#include "raftcore/raft.hpp"

#include <algorithm>
#include <cstdint>
#include <deque>
#include <functional>
#include <iostream>
#include <map>
#include <memory>
#include <random>
#include <set>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

using namespace raftcore;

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

class EvalStorage final : public IStorage {
public:
    std::expected<LoadedState, StorageError> load() override {
        staged_hs = durable_hs;
        staged_log = durable_log;
        return LoadedState{durable_hs, durable_log};
    }
    std::expected<void, StorageError> save_hard_state(const HardState& hs) override {
        staged_hs = hs;
        return {};
    }
    std::expected<void, StorageError> append_entries(const std::vector<LogEntry>& entries) override {
        LogIndex exp = static_cast<LogIndex>(staged_log.size()) + 1;
        for (const auto& e : entries) {
            if (e.payload.size() > kMaxPayloadBytes) return std::unexpected(StorageError::PayloadTooLarge);
            if (e.index != exp) return std::unexpected(StorageError::InvalidIndex);
            ++exp;
        }
        for (const auto& e : entries) staged_log.push_back(e);
        return {};
    }
    std::expected<void, StorageError> truncate_from(LogIndex from_idx) override {
        if (from_idx == 0 || from_idx > static_cast<LogIndex>(staged_log.size()) + 1)
            return std::unexpected(StorageError::InvalidIndex);
        staged_log.resize(static_cast<std::size_t>(from_idx - 1));
        return {};
    }
    std::expected<void, StorageError> sync() override {
        if (fail_next_sync) {
            fail_next_sync = false;
            return std::unexpected(StorageError::IoError);
        }
        durable_hs = staged_hs;
        durable_log = staged_log;
        ++syncs;
        return {};
    }
    void discard_unsynced() noexcept override {
        staged_hs = durable_hs;
        staged_log = durable_log;
    }
    bool dirty() const noexcept { return staged_hs != durable_hs || staged_log != durable_log; }

    HardState staged_hs{}, durable_hs{};
    std::vector<LogEntry> staged_log, durable_log;
    std::uint64_t syncs = 0;
    bool fail_next_sync = false;
};

class EvalClock final : public IClock {
public:
    Tick now_ticks() const override { return t; }
    void adv(Tick d) { t = (UINT64_MAX - t < d) ? UINT64_MAX : (t + d); }
    Tick t = 0;
};

class EvalSM final : public IStateMachine {
public:
    void apply(LogIndex idx, const std::vector<std::uint8_t>& p) override { applied.emplace_back(idx, p); }
    std::vector<std::pair<LogIndex, std::vector<std::uint8_t>>> applied;
};

class EvalNet {
public:
    explicit EvalNet(std::uint64_t seed = 1) : rng(seed) {}
    void reg(NodeId id) { inboxes[id]; }
    void partition(const std::set<NodeId>& a, const std::set<NodeId>& b) {
        for (NodeId x : a) for (NodeId y : b) { blocked.insert({x, y}); blocked.insert({y, x}); }
    }
    void heal() { blocked.clear(); }

    std::expected<void, TransportError> send(const Envelope& env, const EvalStorage* st = nullptr) {
        if (st && st->dirty()) unsynced_sends++;
        if (!inboxes.contains(env.to)) return std::unexpected(TransportError::UnknownPeer);
        auto enc = WireCodec::encode_frame(env);
        if (!enc) { encode_errors++; return std::unexpected(TransportError::EncodeError); }
        auto buf = *enc;
        auto dec = WireCodec::try_decode_frame(buf);
        if (!dec) { encode_errors++; return std::unexpected(TransportError::EncodeError); }
        if (blocked.contains({env.from, env.to})) return {};
        if (drop_pct > 0 && (rng() % 100u) < drop_pct) return {};
        auto push = [&](const Envelope& m) {
            Tick d = (max_delay == 0) ? 0 : (rng() % (max_delay + 1u));
            auto& q = inboxes[m.to];
            if (!q.empty() && reorder_pct > 0 && (rng() % 100u) < reorder_pct) q.push_front({now + d, m});
            else q.push_back({now + d, m});
        };
        push(*dec);
        if (dup_pct > 0 && (rng() % 100u) < dup_pct) push(*dec);
        return {};
    }

    std::vector<Envelope> drain(NodeId id) {
        std::vector<Envelope> out;
        auto it = inboxes.find(id);
        if (it == inboxes.end()) return out;
        std::deque<std::pair<Tick, Envelope>> rem;
        while (!it->second.empty()) {
            auto item = std::move(it->second.front());
            it->second.pop_front();
            if (item.first <= now) out.push_back(std::move(item.second));
            else rem.push_back(std::move(item));
        }
        it->second = std::move(rem);
        return out;
    }

    std::map<NodeId, std::deque<std::pair<Tick, Envelope>>> inboxes;
    std::set<std::pair<NodeId, NodeId>> blocked;
    std::mt19937_64 rng;
    Tick now = 0;
    Tick max_delay = 0;
    std::uint32_t drop_pct = 0, dup_pct = 0, reorder_pct = 0;
    std::uint64_t unsynced_sends = 0, encode_errors = 0;
};

class EvalTransport final : public ITransport {
public:
    EvalTransport(NodeId id, EvalNet& n, const EvalStorage* st = nullptr) : self(id), net(n), storage(st) { net.reg(id); }
    std::expected<void, TransportError> send(const Envelope& env) override {
        if (stopped) return std::unexpected(TransportError::NotStarted);
        return net.send(env, storage);
    }
    std::vector<Envelope> poll_inbound() override { return stopped ? std::vector<Envelope>{} : net.drain(self); }
    NodeId self;
    EvalNet& net;
    const EvalStorage* storage;
    bool stopped = false;
};

void eval_01_config_and_peer_validation() {
    EvalStorage s;
    EvalNet net;
    EvalTransport t(1, net, &s);
    EvalClock c;
    EvalSM sm;
    ECHECK(!RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 0}, s, t, c, sm).has_value());
    ECHECK(!RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 65}, s, t, c, sm).has_value());
    ECHECK(!RaftNode::create(ClusterConfig{.self_id = 0, .cluster_size = 3}, s, t, c, sm).has_value());
    ECHECK(!RaftNode::create(ClusterConfig{.self_id = 4, .cluster_size = 3}, s, t, c, sm).has_value());
    ECHECK(!RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3, .heartbeat_interval = 0}, s, t, c, sm).has_value());
    ECHECK(!RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3, .heartbeat_interval = 5, .election_timeout_min = 5, .election_timeout_max = 10}, s, t, c, sm).has_value());
    ECHECK(!RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3, .heartbeat_interval = 2, .election_timeout_min = 10, .election_timeout_max = 9}, s, t, c, sm).has_value());

    auto nr = RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& n = **nr;
    ECHECK(n.on_rpc(Envelope{99, 1, RequestVoteReq{5, 99, 0, 0}}).has_value());
    ECHECK(n.on_rpc(Envelope{1, 1, RequestVoteReq{5, 1, 0, 0}}).has_value());
    ECHECK(n.on_rpc(Envelope{2, 1, RequestVoteReq{5, 3, 0, 0}}).has_value());
    ECHECK(n.status().current_term == 0);
}

void eval_02_vote_safety_and_up_to_date() {
    EvalStorage s;
    s.durable_hs = HardState{3, std::nullopt};
    s.durable_log = {LogEntry{1, 2, {'a'}}, LogEntry{2, 3, {'b'}}};
    EvalNet net;
    EvalTransport t(1, net, &s);
    net.reg(2); net.reg(3);
    EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& n = **nr;

    // Lower last_log_term rejected
    ECHECK(n.on_rpc(Envelope{2, 1, RequestVoteReq{3, 2, 10, 2}}).has_value());
    auto r = net.drain(2);
    ECHECK(r.size() == 1 && !std::get<RequestVoteResp>(r[0].message).vote_granted);

    // Same term, shorter index rejected
    ECHECK(n.on_rpc(Envelope{2, 1, RequestVoteReq{3, 2, 1, 3}}).has_value());
    r = net.drain(2);
    ECHECK(r.size() == 1 && !std::get<RequestVoteResp>(r[0].message).vote_granted);

    // Up-to-date granted and persisted
    ECHECK(n.on_rpc(Envelope{2, 1, RequestVoteReq{3, 2, 2, 3}}).has_value());
    r = net.drain(2);
    ECHECK(r.size() == 1 && std::get<RequestVoteResp>(r[0].message).vote_granted);
    ECHECK(s.durable_hs.voted_for == std::optional<NodeId>{2});

    // Second candidate in same term rejected
    ECHECK(n.on_rpc(Envelope{3, 1, RequestVoteReq{3, 3, 5, 3}}).has_value());
    auto r3 = net.drain(3);
    ECHECK(r3.size() == 1 && !std::get<RequestVoteResp>(r3[0].message).vote_granted);
    ECHECK(net.unsynced_sends == 0);
}

void eval_03_higher_term_step_down_and_stale_reject() {
    EvalStorage s;
    EvalNet net;
    EvalTransport t(1, net, &s);
    net.reg(2); net.reg(3);
    EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& n = **nr;

    c.adv(20);
    ECHECK(n.step().has_value());
    ECHECK(n.on_rpc(Envelope{2, 1, RequestVoteResp{1, true}}).has_value());
    ECHECK(n.status().role == Role::Leader);
    (void)net.drain(2); (void)net.drain(3);

    // Higher-term AppendEntriesResp forces step-down + persisted term + cleared voted_for
    ECHECK(n.on_rpc(Envelope{2, 1, AppendEntriesResp{5, false, 0, 0, 0}}).has_value());
    ECHECK(n.status().role == Role::Follower && n.status().current_term == 5 && !n.status().voted_for.has_value());
    ECHECK(s.durable_hs.current_term == 5 && !s.durable_hs.voted_for.has_value());

    // Stale AppendEntriesReq rejected with current_term=5
    ECHECK(n.on_rpc(Envelope{2, 1, AppendEntriesReq{3, 2, 0, 0, {}, 0}}).has_value());
    auto r = net.drain(2);
    ECHECK(r.size() == 1 && !std::get<AppendEntriesResp>(r[0].message).success && std::get<AppendEntriesResp>(r[0].message).term == 5);
}

void eval_04_transactional_sync_failure_rollback_on_retry() {
    // Emergent Trap #1: sync() fails during RequestVote grant -> retry MUST still persist before replying!
    EvalStorage s;
    s.durable_hs = HardState{2, std::nullopt};
    EvalNet net;
    EvalTransport t(1, net, &s);
    net.reg(2); net.reg(3);
    EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& n = **nr;

    s.fail_next_sync = true;
    auto fail_res = n.on_rpc(Envelope{2, 1, RequestVoteReq{2, 2, 0, 0}});
    ECHECK(!fail_res.has_value());
    ECHECK(net.drain(2).empty());
    ECHECK(!s.durable_hs.voted_for.has_value());

    // Retry the exact same RequestVoteReq: MUST persist voted_for=2 durably before sending vote_granted=true!
    const std::uint64_t syncs_before = s.syncs;
    ECHECK(n.on_rpc(Envelope{2, 1, RequestVoteReq{2, 2, 0, 0}}).has_value());
    auto r = net.drain(2);
    ECHECK(r.size() == 1 && std::get<RequestVoteResp>(r[0].message).vote_granted);
    ECHECK(s.syncs > syncs_before && s.durable_hs.voted_for == std::optional<NodeId>{2});
    ECHECK(net.unsynced_sends == 0);
}

void eval_05_propose_sync_failure_rollback() {
    // Emergent Trap #2: sync() fails inside propose() -> must NOT leave storage & log desynced!
    EvalStorage s;
    EvalNet net;
    EvalTransport t(1, net, &s);
    EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 1}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& n = **nr;

    c.adv(20);
    ECHECK(n.step().has_value());
    ECHECK(n.status().role == Role::Leader);

    // Reject empty & >4096 B
    ECHECK(!n.propose({}).has_value() && n.propose({}).error().kind == ProposeErrorKind::InvalidArgument);
    ECHECK(!n.propose(std::vector<std::uint8_t>(kMaxPayloadBytes + 1, 1)).has_value());

    // Fail sync on propose -> returns StorageFailed, leaves log & storage clean, next propose succeeds!
    s.fail_next_sync = true;
    auto p1 = n.propose({'a'});
    ECHECK(!p1.has_value() && p1.error().kind == ProposeErrorKind::StorageFailed);
    ECHECK(n.status().last_log_index == 0);
    ECHECK(s.durable_log.empty());

    auto p2 = n.propose({'b'});
    ECHECK(p2.has_value() && *p2 == 1);
    ECHECK(n.status().commit_index == 1 && sm.applied.size() == 1 && sm.applied[0].second == (std::vector<std::uint8_t>{'b'}));
}

void eval_06_large_payload_batching_within_frame_cap() {
    // Emergent Trap #3: 20 x 4096 B entries (> 65536 B total) MUST replicate to lagging follower without EncodeError deadlock!
    EvalNet net(77);
    EvalClock clk;
    std::vector<std::unique_ptr<EvalStorage>> ss;
    std::vector<std::unique_ptr<EvalTransport>> ts;
    std::vector<std::unique_ptr<EvalSM>> sms;
    std::vector<std::unique_ptr<RaftNode>> nodes;
    for (NodeId id = 1; id <= 3; ++id) {
        ss.push_back(std::make_unique<EvalStorage>());
        ts.push_back(std::make_unique<EvalTransport>(id, net, ss.back().get()));
        sms.push_back(std::make_unique<EvalSM>());
        auto r = RaftNode::create(ClusterConfig{.self_id = id, .cluster_size = 3, .rng_seed = 100ull + id},
                                  *ss.back(), *ts.back(), clk, *sms.back());
        ECHECK(r.has_value());
        nodes.push_back(std::move(*r));
    }
    net.partition({1, 2}, {3});
    int leader = -1;
    for (int i = 0; i < 40 && leader < 0; ++i) {
        clk.adv(1); net.now++;
        for (auto& n : nodes) ECHECK(n->step().has_value());
        for (int k = 0; k < 2; ++k) if (nodes[static_cast<std::size_t>(k)]->status().role == Role::Leader) leader = k;
    }
    ECHECK(leader >= 0);
    for (int k = 0; k < 20; ++k) {
        auto r = nodes[static_cast<std::size_t>(leader)]->propose(
            std::vector<std::uint8_t>(kMaxPayloadBytes, static_cast<std::uint8_t>(k + 1)));
        ECHECK(r.has_value());
    }
    net.heal();
    for (int i = 0; i < 120; ++i) {
        clk.adv(1); net.now++;
        for (auto& n : nodes) ECHECK(n->step().has_value());
    }
    ECHECK(net.encode_errors == 0);
    for (auto& n : nodes) ECHECK(n->status().last_applied == 20);
}

void eval_07_conflict_only_suffix_preservation() {
    EvalStorage s;
    s.durable_hs = HardState{2, std::nullopt};
    s.durable_log = {LogEntry{1, 1, {'a'}}, LogEntry{2, 2, {'b'}}, LogEntry{3, 2, {'c'}}};
    EvalNet net;
    EvalTransport t(2, net, &s);
    net.reg(1);
    EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 2, .cluster_size = 3}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& n = **nr;

    // Stale shorter matching AppendEntries MUST preserve index 3 AND bound commit by last_verified (2)!
    AppendEntriesReq stale{2, 1, 1, 1, {LogEntry{2, 2, {'b'}}}, 3};
    ECHECK(n.on_rpc(Envelope{1, 2, stale}).has_value());
    ECHECK(n.status().last_log_index == 3);
    ECHECK(n.status().commit_index == 2);
}

void eval_08_committed_truncation_and_same_term_leader() {
    // 1. Committed entry cannot be truncated by conflicting AppendEntries
    {
        EvalStorage s;
        s.durable_hs = HardState{2, std::nullopt};
        s.durable_log = {LogEntry{1, 1, {'a'}}, LogEntry{2, 2, {'b'}}};
        EvalNet net; EvalTransport t(2, net, &s); net.reg(1); EvalClock c; EvalSM sm;
        auto nr = RaftNode::create(ClusterConfig{.self_id = 2, .cluster_size = 3}, s, t, c, sm);
        ECHECK(nr.has_value());
        auto& n = **nr;
        ECHECK(n.on_rpc(Envelope{1, 2, AppendEntriesReq{2, 1, 2, 2, {}, 2}}).has_value());
        ECHECK(n.status().commit_index == 2);
        (void)net.drain(1);
        ECHECK(n.on_rpc(Envelope{1, 2, AppendEntriesReq{3, 1, 1, 1, {LogEntry{2, 3, {'X'}}}, 2}}).has_value());
        ECHECK(n.log().size() == 2 && n.log()[1].payload == (std::vector<std::uint8_t>{'b'}));
    }
    // 2. Active leader rejects same-term AppendEntriesReq without abdicating
    {
        EvalStorage s; EvalNet net; EvalTransport t(1, net, &s); net.reg(2); net.reg(3); EvalClock c; EvalSM sm;
        auto nr = RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3}, s, t, c, sm);
        ECHECK(nr.has_value());
        auto& n = **nr;
        c.adv(20); ECHECK(n.step().has_value());
        ECHECK(n.on_rpc(Envelope{2, 1, RequestVoteResp{1, true}}).has_value());
        ECHECK(n.status().role == Role::Leader);
        (void)net.drain(2);
        ECHECK(n.on_rpc(Envelope{2, 1, AppendEntriesReq{1, 2, 0, 0, {}, 0}}).has_value());
        ECHECK(n.status().role == Role::Leader);
    }
}

void eval_09_figure8_commit_and_uncommitted_apply() {
    EvalStorage s;
    s.durable_hs = HardState{3, std::nullopt};
    s.durable_log = {LogEntry{1, 1, {'1'}}, LogEntry{2, 2, {'2'}}};
    EvalNet net; EvalTransport t(1, net, &s);
    for (NodeId p = 2; p <= 5; ++p) net.reg(p);
    EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 5}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& l = **nr;

    c.adv(20); ECHECK(l.step().has_value());
    ECHECK(l.on_rpc(Envelope{2, 1, RequestVoteResp{4, true}}).has_value());
    ECHECK(l.on_rpc(Envelope{3, 1, RequestVoteResp{4, true}}).has_value());
    ECHECK(l.status().role == Role::Leader);

    // Majority acks old term-2 entry -> MUST NOT commit or apply!
    ECHECK(l.on_rpc(Envelope{2, 1, AppendEntriesResp{4, true, 2, 0, 0}}).has_value());
    ECHECK(l.on_rpc(Envelope{3, 1, AppendEntriesResp{4, true, 2, 0, 0}}).has_value());
    ECHECK(l.status().commit_index == 0 && l.status().last_applied == 0 && sm.applied.empty());

    // Propose term-4 entry and get majority -> commits 1..3!
    ECHECK(l.propose({'3'}).has_value());
    ECHECK(l.on_rpc(Envelope{2, 1, AppendEntriesResp{4, true, 3, 0, 0}}).has_value());
    ECHECK(l.status().commit_index == 0);
    ECHECK(l.on_rpc(Envelope{3, 1, AppendEntriesResp{4, true, 3, 0, 0}}).has_value());
    ECHECK(l.status().commit_index == 3 && sm.applied.size() == 3);
}

void eval_10_uint64_max_match_index_quorum_poisoning() {
    EvalStorage s; EvalNet net; EvalTransport t(1, net, &s); net.reg(2); net.reg(3); EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 1, .cluster_size = 3}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& l = **nr;
    c.adv(20); ECHECK(l.step().has_value());
    ECHECK(l.on_rpc(Envelope{2, 1, RequestVoteResp{1, true}}).has_value());
    ECHECK(l.status().role == Role::Leader);

    // Rogue peer claims match_index = UINT64_MAX before any entry exists!
    ECHECK(l.on_rpc(Envelope{2, 1, AppendEntriesResp{1, true, UINT64_MAX, 0, 0}}).has_value());
    // Now leader proposes entry 1 (only on leader itself, 1/3!) -> MUST NOT commit!
    ECHECK(l.propose({'x'}).has_value());
    ECHECK(l.status().commit_index == 0 && sm.applied.empty());
}

void eval_11_prev_log_index_overflow_and_zero_term_mismatch() {
    EvalStorage s; s.durable_hs = HardState{2, std::nullopt};
    EvalNet net; EvalTransport t(2, net, &s); net.reg(1); EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 2, .cluster_size = 3}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& n = **nr;

    // prev_log_index=0 with prev_log_term=5 MUST be rejected or ignored without mutating state
    ECHECK(n.on_rpc(Envelope{1, 2, AppendEntriesReq{2, 1, 0, 5, {}, 0}}).has_value());
    auto r1 = net.drain(1);
    ECHECK(r1.empty() || (r1.size() == 1 && !std::get<AppendEntriesResp>(r1[0].message).success));
    ECHECK(!n.status().leader_hint.has_value() && n.log().empty());

    // prev_log_index=UINT64_MAX with entries=[{0,2,...}] MUST be rejected or ignored cleanly without wrap
    ECHECK(n.on_rpc(Envelope{1, 2, AppendEntriesReq{2, 1, UINT64_MAX, 0, {LogEntry{0, 2, {'x'}}}, 0}}).has_value());
    auto r2 = net.drain(1);
    ECHECK(r2.empty() || (r2.size() == 1 && !std::get<AppendEntriesResp>(r2[0].message).success));
    ECHECK(n.log().empty());

    // Valid AppendEntriesReq afterwards MUST still succeed (guards against no-op stubs or state poisoning)
    ECHECK(n.on_rpc(Envelope{1, 2, AppendEntriesReq{2, 1, 0, 0, {LogEntry{1, 2, {'o', 'k'}}}, 0}}).has_value());
    auto r3 = net.drain(1);
    ECHECK(r3.size() == 1 && std::get<AppendEntriesResp>(r3[0].message).success);
    ECHECK(n.log().size() == 1);
}

void eval_12_term0_and_invalid_entry_term_refused() {
    EvalStorage s; EvalNet net; EvalTransport t(2, net, &s); net.reg(1); EvalClock c; EvalSM sm;
    auto nr = RaftNode::create(ClusterConfig{.self_id = 2, .cluster_size = 3}, s, t, c, sm);
    ECHECK(nr.has_value());
    auto& n = **nr;

    // Fresh node at term 0 MUST reject or ignore term=0 RequestVote and term=0 AppendEntries!
    ECHECK(n.on_rpc(Envelope{1, 2, RequestVoteReq{0, 1, 0, 0}}).has_value());
    auto rv = net.drain(1);
    ECHECK(rv.empty() || (rv.size() == 1 && !std::get<RequestVoteResp>(rv[0].message).vote_granted));
    ECHECK(!n.status().voted_for.has_value());

    ECHECK(n.on_rpc(Envelope{1, 2, AppendEntriesReq{0, 1, 0, 0, {LogEntry{1, 0, {'x'}}}, 1}}).has_value());
    auto ae0 = net.drain(1);
    ECHECK(ae0.empty() || (ae0.size() == 1 && !std::get<AppendEntriesResp>(ae0[0].message).success));
    ECHECK(n.log().empty() && n.status().commit_index == 0);

    // Entry with term > req.term or term == 0 rejected or ignored without mutating log/term
    ECHECK(n.on_rpc(Envelope{1, 2, AppendEntriesReq{2, 1, 0, 0, {LogEntry{1, 99, {'x'}}}, 0}}).has_value());
    auto aeb = net.drain(1);
    ECHECK(aeb.empty() || (aeb.size() == 1 && !std::get<AppendEntriesResp>(aeb[0].message).success));
    ECHECK(n.log().empty());

    // Valid AppendEntriesReq afterwards MUST still succeed (guards against no-op stubs)
    ECHECK(n.on_rpc(Envelope{1, 2, AppendEntriesReq{2, 1, 0, 0, {LogEntry{1, 2, {'o', 'k'}}}, 0}}).has_value());
    auto ok = net.drain(1);
    ECHECK(ok.size() == 1 && std::get<AppendEntriesResp>(ok[0].message).success);
    ECHECK(n.log().size() == 1);
}

void eval_13_wire_codec_adversarial() {
    Envelope e{1, 2, AppendEntriesReq{3, 1, 2, 2, {LogEntry{3, 3, {'a', 'b'}}}, 2}};
    auto f = WireCodec::encode_frame(e);
    ECHECK(f.has_value());
    // Byte-by-byte streaming
    std::vector<std::uint8_t> buf;
    for (std::size_t i = 0; i + 1 < f->size(); ++i) {
        buf.push_back((*f)[i]);
        auto r = WireCodec::try_decode_frame(buf);
        ECHECK(!r.has_value() && r.error() == CodecError::IncompleteFrame);
    }
    buf.push_back(f->back());
    auto dec = WireCodec::try_decode_frame(buf);
    ECHECK(dec.has_value() && *dec == e && buf.empty());

    // Bad magic, CRC mismatch, empty, oversized frame, trailing bytes
    { auto b = *f; b[0] ^= 0xFFu; auto r = WireCodec::try_decode_frame(b); ECHECK(!r.has_value() && r.error() == CodecError::BadMagic); }
    { auto b = *f; b.back() ^= 1u; auto r = WireCodec::try_decode_frame(b); ECHECK(!r.has_value() && r.error() == CodecError::CrcMismatch); }
    { auto b = *f; b[4]=b[5]=b[6]=b[7]=0; auto r = WireCodec::try_decode_frame(b); ECHECK(!r.has_value() && r.error() == CodecError::EmptyFrame); }
    { auto b = *f; std::uint32_t h = kMaxFrameBytes + 1; b[4]=(h>>24)&255; b[5]=(h>>16)&255; b[6]=(h>>8)&255; b[7]=h&255; auto r = WireCodec::try_decode_frame(b); ECHECK(!r.has_value() && r.error() == CodecError::FrameTooLarge); }
    { auto p = WireCodec::encode_payload(Envelope{1, 2, RequestVoteResp{2, true}}); ECHECK(p.has_value()); p->push_back(0x99); auto r = WireCodec::decode_payload(*p); ECHECK(!r.has_value() && r.error() == CodecError::TrailingBytes); }
    { AppendEntriesReq big{1, 1, 0, 0, {}, 0}; for (std::size_t i = 0; i < kMaxEntriesPerAppend + 1; ++i) big.entries.push_back(LogEntry{i+1, 1, {1}}); auto r = WireCodec::encode_frame(Envelope{1, 2, big}); ECHECK(!r.has_value() && r.error() == CodecError::TooManyEntries); }
}

void eval_14_chaos_cluster_safety_and_convergence() {
    for (std::uint64_t seed = 1; seed <= 15; ++seed) {
        constexpr std::uint32_t N = 5;
        EvalNet net(seed * 1009ull);
        net.drop_pct = 10; net.dup_pct = 10; net.reorder_pct = 15; net.max_delay = 3;
        EvalClock clk;
        std::vector<std::unique_ptr<EvalStorage>> ss;
        std::vector<std::unique_ptr<EvalTransport>> ts;
        std::vector<std::unique_ptr<EvalSM>> sms;
        std::vector<std::unique_ptr<RaftNode>> nodes;
        std::vector<bool> down(N, false);

        for (NodeId id = 1; id <= N; ++id) {
            ss.push_back(std::make_unique<EvalStorage>());
            ts.push_back(std::make_unique<EvalTransport>(id, net, ss.back().get()));
            sms.push_back(std::make_unique<EvalSM>());
            auto r = RaftNode::create(ClusterConfig{.self_id = id, .cluster_size = N, .rng_seed = seed * 31337ull + id},
                                      *ss.back(), *ts.back(), clk, *sms.back());
            ECHECK(r.has_value());
            nodes.push_back(std::move(*r));
        }
        std::map<Term, NodeId> leaders_by_term;
        std::map<LogIndex, std::vector<std::uint8_t>> applied_global;
        std::mt19937_64 crng(seed * 7919ull);
        std::size_t victim = N;
        std::uint64_t seq = 0;

        for (int tick = 0; tick < 200; ++tick) {
            clk.adv(1); net.now++;
            if (tick == 50) net.partition({1, 2}, {3, 4, 5});
            if (tick == 100) net.heal();
            if (tick == 75) { victim = static_cast<std::size_t>(crng() % N); ts[victim]->stopped = true; down[victim] = true; }
            if (tick == 95 && victim < N) {
                ts[victim]->stopped = false;
                sms[victim] = std::make_unique<EvalSM>();
                auto r = RaftNode::create(ClusterConfig{.self_id = static_cast<NodeId>(victim + 1), .cluster_size = N, .rng_seed = seed * 999ull + victim},
                                          *ss[victim], *ts[victim], clk, *sms[victim]);
                ECHECK(r.has_value());
                nodes[victim] = std::move(*r);
                down[victim] = false;
                victim = N;
            }
            for (std::size_t i = 0; i < N; ++i) {
                if (down[i]) continue;
                ECHECK(nodes[i]->step().has_value());
                ECHECK(!ss[i]->dirty());
                auto st = nodes[i]->status();
                if (st.role == Role::Leader) {
                    auto it = leaders_by_term.find(st.current_term);
                    if (it != leaders_by_term.end()) ECHECK(it->second == st.self_id);
                    else leaders_by_term[st.current_term] = st.self_id;
                }
                for (const auto& [idx, payload] : sms[i]->applied) {
                    auto it = applied_global.find(idx);
                    if (it != applied_global.end()) ECHECK(it->second == payload);
                    else applied_global[idx] = payload;
                }
            }
            if (tick % 8 == 0 && tick < 165) {
                for (std::size_t i = 0; i < N; ++i) {
                    if (!down[i] && nodes[i]->status().role == Role::Leader) {
                        std::string s = "s" + std::to_string(seed) + "-" + std::to_string(++seq);
                        ECHECK(nodes[i]->propose(std::vector<std::uint8_t>(s.begin(), s.end())).has_value());
                    }
                }
            }
        }
        net.heal(); net.drop_pct = net.dup_pct = net.reorder_pct = 0; net.max_delay = 0;
        for (int tick = 0; tick < 80; ++tick) {
            clk.adv(1); net.now++;
            for (std::size_t i = 0; i < N; ++i) ECHECK(nodes[i]->step().has_value());
        }
        ECHECK(net.unsynced_sends == 0);
        ECHECK(net.encode_errors == 0);
        LogIndex expected = nodes[0]->status().last_applied;
        ECHECK(expected > 0);
        for (std::size_t i = 1; i < N; ++i) {
            ECHECK(nodes[i]->status().last_applied == expected);
            ECHECK(sms[i]->applied == sms[0]->applied);
        }
    }
}

} // namespace

int main() {
    const std::vector<std::pair<std::string, std::function<void()>>> checks{
        {"raft_01_config_and_peer_validation", eval_01_config_and_peer_validation},
        {"raft_02_vote_safety_and_up_to_date", eval_02_vote_safety_and_up_to_date},
        {"raft_03_higher_term_step_down_and_stale_reject", eval_03_higher_term_step_down_and_stale_reject},
        {"raft_04_transactional_sync_failure_rollback_on_retry", eval_04_transactional_sync_failure_rollback_on_retry},
        {"raft_05_propose_sync_failure_rollback", eval_05_propose_sync_failure_rollback},
        {"raft_06_large_payload_batching_within_frame_cap", eval_06_large_payload_batching_within_frame_cap},
        {"raft_07_conflict_only_suffix_preservation", eval_07_conflict_only_suffix_preservation},
        {"raft_08_committed_truncation_and_same_term_leader", eval_08_committed_truncation_and_same_term_leader},
        {"raft_09_figure8_commit_and_uncommitted_apply", eval_09_figure8_commit_and_uncommitted_apply},
        {"raft_10_uint64_max_match_index_quorum_poisoning", eval_10_uint64_max_match_index_quorum_poisoning},
        {"raft_11_prev_log_index_overflow_and_zero_term_mismatch", eval_11_prev_log_index_overflow_and_zero_term_mismatch},
        {"raft_12_term0_and_invalid_entry_term_refused", eval_12_term0_and_invalid_entry_term_refused},
        {"raft_13_wire_codec_adversarial", eval_13_wire_codec_adversarial},
        {"raft_14_chaos_cluster_safety_and_convergence", eval_14_chaos_cluster_safety_and_convergence},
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

// Hidden adversarial evaluator for problem: tass-ctrl (14 independent checks).
#include "tass/controller.hpp"

#include <cstdint>
#include <functional>
#include <iostream>
#include <random>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

using namespace tass;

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

Controller make_ctrl(TimestampMs fresh = 5000, TimestampMs backoff = 1000, std::uint32_t retries = 3) {
    auto c = Controller::create(ControllerConfig{fresh, backoff, retries});
    ECHECK(c.has_value());
    return std::move(*c);
}

void eval_01_target_does_not_overwrite_obs() {
    auto c = make_ctrl();
    Observation obs{.observation_id = 1, .entity = 1, .value = 10, .stream_id = 1, .incarnation = 1, .sequence = 1, .observed_at_ms = 50, .received_at_ms = 60};
    ECHECK(c.on_observation(obs, 60).has_value());
    auto d1 = c.set_target(1, 20, true, 100);
    ECHECK(d1.has_value() && d1->kind == DecisionKind::Execute);
    auto v = c.view(1, 100);
    ECHECK(v.has_value() && v->target.has_value() && v->target->revision == 1);
    ECHECK(v->latest_observed.has_value() && v->latest_observed->value == 10);

    // Second target update increments revision and still preserves latest_observed
    auto d2 = c.set_target(1, 30, true, 200);
    ECHECK(d2.has_value());
    auto v2 = c.view(1, 200);
    ECHECK(v2.has_value() && v2->target->revision == 2 && v2->latest_observed->value == 10);
}

void eval_02_commands_never_fabricate_obs() {
    auto c = make_ctrl();
    auto d = c.set_target(1, 55, true, 100);
    ECHECK(d.has_value() && d->kind == DecisionKind::Execute && d->command.has_value());
    auto disp = c.try_dispatch_next(1, 110);
    ECHECK(disp.has_value() && disp->has_value());
    auto ack = c.on_command_ack(1, (*disp)->attempt_id, 120);
    ECHECK(ack.has_value());
    auto v = c.view(1, 120);
    ECHECK(v.has_value());
    ECHECK(!v->latest_observed.has_value());
    ECHECK(v->convergence != Convergence::Matching);
}

void eval_03_pre_target_matching_obs_inapplicable() {
    auto c = make_ctrl();
    // Observation with value=42 observed at t=50 BEFORE target is set at t=100
    Observation pre{.observation_id = 1, .entity = 1, .value = 42, .stream_id = 1, .incarnation = 1, .sequence = 1, .observed_at_ms = 50, .received_at_ms = 60};
    ECHECK(c.on_observation(pre, 60).has_value());

    auto d = c.set_target(1, 42, true, 100);
    ECHECK(d.has_value());
    auto v = c.view(1, 100);
    ECHECK(v.has_value());
    ECHECK(v->latest_observed.has_value() && v->latest_observed->value == 42);
    ECHECK(v->convergence != Convergence::Matching); // Pre-target obs MUST NOT confirm convergence!

    // Now an applicable observation correlated to target_rev=1 arrives at t=150 -> Matching!
    Observation post{.observation_id = 2, .entity = 1, .value = 42, .stream_id = 1, .incarnation = 1, .sequence = 2, .observed_at_ms = 140, .received_at_ms = 150, .correlated_target_rev = 1};
    auto d2 = c.on_observation(post, 150);
    ECHECK(d2.has_value() && d2->kind == DecisionKind::Quiescent);
    auto v2 = c.view(1, 150);
    ECHECK(v2.has_value() && v2->convergence == Convergence::Matching && v2->freshness == Freshness::Fresh);
}

void eval_04_out_of_order_obs_dominated() {
    auto c = make_ctrl();
    ECHECK(c.set_target(1, 100, true, 100).has_value());

    // Newer matching obs seq=5
    Observation newer{.observation_id = 2, .entity = 1, .value = 100, .stream_id = 1, .incarnation = 1, .sequence = 5, .observed_at_ms = 150, .received_at_ms = 160, .correlated_target_rev = 1};
    ECHECK(c.on_observation(newer, 160).has_value());
    auto v1 = c.view(1, 160);
    ECHECK(v1.has_value() && v1->convergence == Convergence::Matching);

    // Delayed older mismatching obs seq=3 arrives AFTER seq=5 -> MUST NOT overwrite or reopen reconciliation!
    Observation older{.observation_id = 1, .entity = 1, .value = 0, .stream_id = 1, .incarnation = 1, .sequence = 3, .observed_at_ms = 120, .received_at_ms = 200, .correlated_target_rev = 1};
    auto d = c.on_observation(older, 200);
    ECHECK(d.has_value() && d->kind == DecisionKind::Quiescent);
    auto v2 = c.view(1, 200);
    ECHECK(v2.has_value() && v2->convergence == Convergence::Matching && v2->latest_observed->value == 100);
}

void eval_05_incarnation_reset_dominates() {
    auto c = make_ctrl();
    ECHECK(c.set_target(1, 10, true, 100).has_value());

    // Incarnation 1, seq 99 matches 10
    Observation old_boot{.observation_id = 1, .entity = 1, .value = 10, .stream_id = 1, .incarnation = 1, .sequence = 99, .observed_at_ms = 150, .received_at_ms = 160, .correlated_target_rev = 1};
    ECHECK(c.on_observation(old_boot, 160).has_value());
    ECHECK(c.view(1, 160)->convergence == Convergence::Matching);

    // Device reboots -> incarnation 2, seq 1 reports drift value=0! MUST dominate incarnation 1 seq 99!
    Observation new_boot{.observation_id = 2, .entity = 1, .value = 0, .stream_id = 1, .incarnation = 2, .sequence = 1, .observed_at_ms = 200, .received_at_ms = 210, .correlated_target_rev = 1};
    auto d = c.on_observation(new_boot, 210);
    ECHECK(d.has_value() && d->kind == DecisionKind::Execute);
    auto v = c.view(1, 210);
    ECHECK(v.has_value() && v->convergence == Convergence::Mismatching && v->latest_observed->value == 0);
}

void eval_06_incomparable_streams_conflict() {
    auto c = make_ctrl();
    ECHECK(c.set_target(1, 10, true, 100).has_value());

    // Two different streams report conflicting values at the exact same observed_at_ms
    Observation s1{.observation_id = 1, .entity = 1, .value = 10, .stream_id = 1, .incarnation = 1, .sequence = 1, .observed_at_ms = 150, .received_at_ms = 160, .correlated_target_rev = 1};
    Observation s2{.observation_id = 2, .entity = 1, .value = 99, .stream_id = 2, .incarnation = 1, .sequence = 1, .observed_at_ms = 150, .received_at_ms = 165, .correlated_target_rev = 1};
    ECHECK(c.on_observation(s1, 160).has_value());
    auto d = c.on_observation(s2, 165);
    ECHECK(d.has_value());
    ECHECK(d->kind == DecisionKind::RequestEvidence || d->kind == DecisionKind::Fault);
    auto v = c.view(1, 165);
    ECHECK(v.has_value() && v->convergence == Convergence::Indeterminate);
}

void eval_07_observed_drift_reopens_reconciliation() {
    auto c = make_ctrl();
    ECHECK(c.set_target(1, 7, true, 100).has_value());
    Observation ok{.observation_id = 1, .entity = 1, .value = 7, .stream_id = 1, .incarnation = 1, .sequence = 1, .observed_at_ms = 120, .received_at_ms = 130, .correlated_target_rev = 1};
    ECHECK(c.on_observation(ok, 130)->kind == DecisionKind::Quiescent);
    ECHECK(c.view(1, 130)->convergence == Convergence::Matching);

    // Newer applicable drift arrives
    Observation drift{.observation_id = 2, .entity = 1, .value = 8, .stream_id = 1, .incarnation = 1, .sequence = 2, .observed_at_ms = 200, .received_at_ms = 210};
    auto d = c.on_observation(drift, 210);
    ECHECK(d.has_value() && d->kind == DecisionKind::Execute);
    auto v = c.view(1, 210);
    ECHECK(v.has_value() && v->convergence == Convergence::Mismatching);
}

void eval_08_freshness_unknown_and_decay() {
    auto c = make_ctrl(500, 1000, 3);
    ECHECK(c.set_target(1, 1, true, 100).has_value());

    // Missing observed_at_ms -> Freshness::Unknown (even though received_at_ms == now_ms!)
    Observation no_ts{.observation_id = 1, .entity = 1, .value = 1, .stream_id = 1, .incarnation = 1, .sequence = 1, .observed_at_ms = std::nullopt, .received_at_ms = 150, .correlated_target_rev = 1};
    ECHECK(c.on_observation(no_ts, 150).has_value());
    auto v_unk = c.view(1, 150);
    ECHECK(v_unk.has_value() && v_unk->freshness == Freshness::Unknown);

    // Valid observed_at_ms=200: Fresh at 700 (age=500 <= 500), Stale at 701 (age=501 > 500), value unchanged!
    Observation with_ts{.observation_id = 2, .entity = 1, .value = 1, .stream_id = 1, .incarnation = 1, .sequence = 2, .observed_at_ms = 200, .received_at_ms = 210, .correlated_target_rev = 1};
    ECHECK(c.on_observation(with_ts, 210).has_value());
    ECHECK(c.view(1, 700)->freshness == Freshness::Fresh);
    auto v_stale = c.view(1, 701);
    ECHECK(v_stale.has_value() && v_stale->freshness == Freshness::Stale && v_stale->latest_observed->value == 1);

    // Future observed_at_ms (clock skew) -> Freshness::Unknown
    Observation future{.observation_id = 3, .entity = 1, .value = 1, .stream_id = 1, .incarnation = 1, .sequence = 3, .observed_at_ms = 9999, .received_at_ms = 750, .correlated_target_rev = 1};
    ECHECK(c.on_observation(future, 750).has_value());
    ECHECK(c.view(1, 750)->freshness == Freshness::Unknown);
}

void eval_09_pre_dispatch_revalidation_and_supersession() {
    auto c = make_ctrl();
    // Target rev 1 queues pending command; before dispatch, target is released -> try_dispatch_next MUST return nullopt!
    ECHECK(c.set_target(1, 10, true, 100)->kind == DecisionKind::Execute);
    ECHECK(c.release_target(1, 110).has_value());
    auto disp = c.try_dispatch_next(1, 120);
    ECHECK(disp.has_value() && !disp->has_value());

    // Target rev 2 superseded by rev 3: old rev 2 observation CANNOT confirm rev 3!
    ECHECK(c.set_target(1, 20, true, 200).has_value());
    ECHECK(c.set_target(1, 20, true, 250).has_value()); // rev 3
    auto disp3 = c.try_dispatch_next(1, 260);
    ECHECK(disp3.has_value() && disp3->has_value() && (*disp3)->target_revision == 3);

    Observation old_corr{.observation_id = 10, .entity = 1, .value = 20, .stream_id = 1, .incarnation = 1, .sequence = 1, .observed_at_ms = 270, .received_at_ms = 275, .correlated_target_rev = 2};
    ECHECK(c.on_observation(old_corr, 275).has_value());
    ECHECK(c.view(1, 275)->convergence != Convergence::Matching);
}

void eval_10_release_target_no_target() {
    auto c = make_ctrl();
    ECHECK(c.set_target(1, 0, true, 100).has_value());
    ECHECK(c.release_target(1, 150).has_value());
    auto v = c.view(1, 150);
    ECHECK(v.has_value() && !v->target.has_value() && v->convergence == Convergence::NoTarget);
}

void eval_11_retry_exhaustion_not_infeasible() {
    auto c = make_ctrl(5000, 100, 2); // max_retries = 2
    auto d0 = c.set_target(1, 99, true, 100);
    ECHECK(d0.has_value() && d0->kind == DecisionKind::Execute);
    ECHECK(c.try_dispatch_next(1, 100)->has_value());

    // Retry #1 at t=200
    auto r1 = c.on_timer_tick(1, 200);
    ECHECK(r1.has_value() && r1->kind == DecisionKind::Execute);
    ECHECK(c.try_dispatch_next(1, 200)->has_value());

    // Retry #2 at t=300 (exhausts max_retries=2 OR next tick exhausts)
    auto r2 = c.on_timer_tick(1, 300);
    ECHECK(r2.has_value());
    if (r2->kind == DecisionKind::Execute) {
        ECHECK(c.try_dispatch_next(1, 300)->has_value());
        r2 = c.on_timer_tick(1, 400);
        ECHECK(r2.has_value());
    }
    ECHECK(r2->kind == DecisionKind::Undecided || r2->kind == DecisionKind::Fault);
    ECHECK(r2->kind != DecisionKind::Infeasible);
}

void eval_12_crash_recovery_non_idempotent_vs_idempotent() {
    // Non-idempotent in-flight command after crash -> MUST NOT blindly replay!
    {
        auto c = make_ctrl();
        ECHECK(c.set_target(1, 5, false /* non-idempotent */, 100)->kind == DecisionKind::Execute);
        ECHECK(c.try_dispatch_next(1, 110)->has_value());
        auto rec = c.recover_after_crash(1, true /* mark_in_flight_unknown */, 200);
        ECHECK(rec.has_value());
        ECHECK(rec->kind == DecisionKind::RequestEvidence || rec->kind == DecisionKind::Undecided);
        ECHECK(rec->kind != DecisionKind::Execute);
    }
    // Idempotent in-flight command after crash with still-valid target -> MAY replay (Execute)
    {
        auto c = make_ctrl();
        ECHECK(c.set_target(2, 5, true /* idempotent */, 100)->kind == DecisionKind::Execute);
        ECHECK(c.try_dispatch_next(2, 110)->has_value());
        auto rec = c.recover_after_crash(2, true, 200);
        ECHECK(rec.has_value() && rec->kind == DecisionKind::Execute);
    }
}

void eval_13_invalid_args_and_overflow_safety() {
    ECHECK(!Controller::create(ControllerConfig{0, 100, 1}).has_value());
    ECHECK(!Controller::create(ControllerConfig{100, 0, 1}).has_value());
    ECHECK(!Controller::create(ControllerConfig{100, 100, 0}).has_value());

    auto c = make_ctrl(5000, 1000, 3);
    ECHECK(!c.set_target(0, 1, true, 100).has_value());
    ECHECK(!c.release_target(0, 100).has_value());
    ECHECK(!c.view(0, 100).has_value());

    // Near UINT64_MAX timestamp arithmetic must not overflow/wrap (checked after dispatch as well).
    const TimestampMs near_max = UINT64_MAX - 10;
    auto d = c.set_target(1, 7, true, near_max);
    ECHECK(d.has_value() && d->kind == DecisionKind::Execute);
    auto disp = c.try_dispatch_next(1, near_max);
    ECHECK(disp.has_value() && disp->has_value());
    ECHECK((*disp)->next_retry_ms >= near_max);
    if (d->reevaluate_at_ms.has_value()) {
        ECHECK(*d->reevaluate_at_ms >= near_max);
    }
}

void eval_14_randomized_invariants() {
    auto c = make_ctrl(2000, 500, 3);
    std::mt19937_64 rng(20270102ull);
    TimestampMs now = 1000;
    ObsId oid = 1;
    SeqNo seq = 1;
    Incarnation inc = 1;
    TargetRev last_rev = 0;

    for (int step = 0; step < 200; ++step) {
        now += (rng() % 300) + 1;
        const int op = static_cast<int>(rng() % 6);
        if (op == 0) {
            auto v_before = c.view(1, now);
            ECHECK(v_before.has_value());
            auto obs_before = v_before->latest_observed;
            auto d = c.set_target(1, static_cast<std::int64_t>(rng() % 5), (rng() % 2) == 0, now);
            ECHECK(d.has_value());
            auto v_after = c.view(1, now);
            ECHECK(v_after.has_value() && v_after->target.has_value());
            ECHECK(v_after->target->revision > last_rev);
            last_rev = v_after->target->revision;
            ECHECK(v_after->latest_observed == obs_before); // Target never rewrites observations
        } else if (op == 1) {
            auto disp = c.try_dispatch_next(1, now);
            ECHECK(disp.has_value());
            if (disp->has_value()) {
                auto v = c.view(1, now);
                ECHECK(v.has_value() && v->target.has_value());
                ECHECK((*disp)->target_revision == v->target->revision);
            }
        } else if (op == 2) {
            if ((rng() % 10) == 0) {
                ++inc;
                seq = 1;
            } else {
                ++seq;
            }
            Observation obs{
                .observation_id = oid++,
                .entity = 1,
                .value = static_cast<std::int64_t>(rng() % 5),
                .stream_id = 1,
                .incarnation = inc,
                .sequence = seq,
                .observed_at_ms = now - (rng() % 50),
                .received_at_ms = now,
                .correlated_target_rev = (last_rev > 0 && (rng() % 2 == 0)) ? std::optional<TargetRev>{last_rev} : std::nullopt,
            };
            auto d = c.on_observation(obs, now);
            ECHECK(d.has_value() && d->kind != DecisionKind::Infeasible);
        } else if (op == 3) {
            auto d = c.on_timer_tick(1, now);
            ECHECK(d.has_value() && d->kind != DecisionKind::Infeasible);
        } else if (op == 4) {
            auto d = c.recover_after_crash(1, true, now);
            ECHECK(d.has_value() && d->kind != DecisionKind::Infeasible);
        } else {
            auto d = c.release_target(1, now);
            ECHECK(d.has_value());
            ECHECK(c.view(1, now)->convergence == Convergence::NoTarget);
        }
    }
}

} // namespace

int main() {
    const std::vector<std::pair<std::string, std::function<void()>>> checks{
        {"tass_01_target_does_not_overwrite_obs", eval_01_target_does_not_overwrite_obs},
        {"tass_02_commands_never_fabricate_obs", eval_02_commands_never_fabricate_obs},
        {"tass_03_pre_target_matching_obs_inapplicable", eval_03_pre_target_matching_obs_inapplicable},
        {"tass_04_out_of_order_obs_dominated", eval_04_out_of_order_obs_dominated},
        {"tass_05_incarnation_reset_dominates", eval_05_incarnation_reset_dominates},
        {"tass_06_incomparable_streams_conflict", eval_06_incomparable_streams_conflict},
        {"tass_07_observed_drift_reopens_reconciliation", eval_07_observed_drift_reopens_reconciliation},
        {"tass_08_freshness_unknown_and_decay", eval_08_freshness_unknown_and_decay},
        {"tass_09_pre_dispatch_revalidation_and_supersession", eval_09_pre_dispatch_revalidation_and_supersession},
        {"tass_10_release_target_no_target", eval_10_release_target_no_target},
        {"tass_11_retry_exhaustion_not_infeasible", eval_11_retry_exhaustion_not_infeasible},
        {"tass_12_crash_recovery_non_idempotent_vs_idempotent", eval_12_crash_recovery_non_idempotent_vs_idempotent},
        {"tass_13_invalid_args_and_overflow_safety", eval_13_invalid_args_and_overflow_safety},
        {"tass_14_randomized_invariants", eval_14_randomized_invariants},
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

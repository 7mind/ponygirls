#pragma once

#include <cstdint>
#include <expected>
#include <optional>
#include <vector>

namespace tass {

using EntityId = std::uint32_t;
using TargetRev = std::uint64_t;
using AttemptId = std::uint64_t;
using ObsId = std::uint64_t;
using StreamId = std::uint32_t;
using Incarnation = std::uint64_t;
using SeqNo = std::uint64_t;
using TimestampMs = std::uint64_t;

struct ControllerConfig {
    TimestampMs freshness_threshold_ms = 5000;
    TimestampMs retry_backoff_ms = 1000;
    std::uint32_t max_retries = 3;
};

enum class ControllerError : std::uint8_t {
    InvalidArgument,
};

struct TargetRecord {
    EntityId entity = 0;
    TargetRev revision = 0;
    std::int64_t value = 0;
    bool command_idempotent = true;
    TimestampMs set_at_ms = 0;

    bool operator==(const TargetRecord&) const = default;
};

enum class DispatchState : std::uint8_t {
    Pending,
    Dispatched,
    Acked,
    DispatchedUnknown, // crash window: persisted outbox entry whose send status is unknown
    Canceled,
};

struct CommandAttempt {
    AttemptId attempt_id = 0;
    EntityId entity = 0;
    TargetRev target_revision = 0;
    std::int64_t desired_value = 0;
    bool idempotent = true;
    std::uint32_t retry_count = 0;
    TimestampMs planned_at_ms = 0;
    TimestampMs next_retry_ms = 0;
    DispatchState state = DispatchState::Pending;

    bool operator==(const CommandAttempt&) const = default;
};

struct Observation {
    ObsId observation_id = 0;
    EntityId entity = 0;
    std::int64_t value = 0;
    StreamId stream_id = 1;
    Incarnation incarnation = 1;
    std::optional<SeqNo> sequence = std::nullopt;
    std::optional<TimestampMs> observed_at_ms = std::nullopt;
    TimestampMs received_at_ms = 0;
    std::optional<TargetRev> correlated_target_rev = std::nullopt;

    bool operator==(const Observation&) const = default;
};

enum class Freshness : std::uint8_t {
    Unknown,
    Fresh,
    Stale,
};

enum class Applicability : std::uint8_t {
    Applicable,
    Inapplicable,
    Unresolved,
};

enum class Convergence : std::uint8_t {
    NoTarget,
    Indeterminate,
    Matching,
    Mismatching,
};

enum class DecisionKind : std::uint8_t {
    Quiescent,
    Execute,
    RequestEvidence,
    Undecided,
    Fault,
    Infeasible,
};

struct Decision {
    DecisionKind kind = DecisionKind::Quiescent;
    std::optional<CommandAttempt> command = std::nullopt;
    std::optional<TimestampMs> reevaluate_at_ms = std::nullopt;
};

struct EntityView {
    std::optional<TargetRecord> target = std::nullopt;
    std::optional<Observation> latest_observed = std::nullopt;
    std::optional<Observation> latest_applicable = std::nullopt;
    Freshness freshness = Freshness::Unknown;
    Applicability applicability = Applicability::Inapplicable;
    Convergence convergence = Convergence::NoTarget;
    std::optional<CommandAttempt> outstanding_command = std::nullopt;
};

class Controller {
public:
    [[nodiscard]] static std::expected<Controller, ControllerError> create(ControllerConfig cfg);

    ~Controller();
    Controller(Controller&&) noexcept;
    Controller& operator=(Controller&&) noexcept;
    Controller(const Controller&) = delete;
    Controller& operator=(const Controller&) = delete;

    [[nodiscard]] std::expected<Decision, ControllerError>
    set_target(EntityId entity, std::int64_t value, bool command_idempotent, TimestampMs now_ms);

    [[nodiscard]] std::expected<Decision, ControllerError>
    release_target(EntityId entity, TimestampMs now_ms);

    [[nodiscard]] std::expected<Decision, ControllerError>
    on_observation(const Observation& obs, TimestampMs now_ms);

    [[nodiscard]] std::expected<Decision, ControllerError>
    on_command_ack(EntityId entity, AttemptId attempt_id, TimestampMs now_ms);

    [[nodiscard]] std::expected<Decision, ControllerError>
    on_timer_tick(EntityId entity, TimestampMs now_ms);

    // Pre-dispatch revalidation: returns the pending command (moving it to Dispatched) ONLY if still authorized.
    [[nodiscard]] std::expected<std::optional<CommandAttempt>, ControllerError>
    try_dispatch_next(EntityId entity, TimestampMs now_ms);

    // Simulates process crash on an entity: marks any Dispatched/Pending outbox entry whose wire status is uncertain
    // as DispatchedUnknown (if mark_unknown=true), then reconciles safely on restart.
    [[nodiscard]] std::expected<Decision, ControllerError>
    recover_after_crash(EntityId entity, bool mark_in_flight_unknown, TimestampMs now_ms);

    [[nodiscard]] std::expected<EntityView, ControllerError>
    view(EntityId entity, TimestampMs now_ms) const;

private:
    struct Impl;
    explicit Controller(Impl* impl);
    Impl* impl_ = nullptr;
};

} // namespace tass

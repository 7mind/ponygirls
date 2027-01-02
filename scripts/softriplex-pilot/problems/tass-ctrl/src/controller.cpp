#include "tass/controller.hpp"

namespace tass {

struct Controller::Impl {};

Controller::Controller(Impl* impl) : impl_(impl) {}
Controller::~Controller() { delete impl_; }
Controller::Controller(Controller&& other) noexcept : impl_(other.impl_) { other.impl_ = nullptr; }
Controller& Controller::operator=(Controller&& other) noexcept {
    if (this != &other) {
        delete impl_;
        impl_ = other.impl_;
        other.impl_ = nullptr;
    }
    return *this;
}

std::expected<Controller, ControllerError> Controller::create(ControllerConfig) {
    return std::unexpected(ControllerError::InvalidArgument);
}

std::expected<Decision, ControllerError> Controller::set_target(EntityId, std::int64_t, bool, TimestampMs) {
    return std::unexpected(ControllerError::InvalidArgument);
}

std::expected<Decision, ControllerError> Controller::release_target(EntityId, TimestampMs) {
    return std::unexpected(ControllerError::InvalidArgument);
}

std::expected<Decision, ControllerError> Controller::on_observation(const Observation&, TimestampMs) {
    return std::unexpected(ControllerError::InvalidArgument);
}

std::expected<Decision, ControllerError> Controller::on_command_ack(EntityId, AttemptId, TimestampMs) {
    return std::unexpected(ControllerError::InvalidArgument);
}

std::expected<Decision, ControllerError> Controller::on_timer_tick(EntityId, TimestampMs) {
    return std::unexpected(ControllerError::InvalidArgument);
}

std::expected<std::optional<CommandAttempt>, ControllerError> Controller::try_dispatch_next(EntityId, TimestampMs) {
    return std::unexpected(ControllerError::InvalidArgument);
}

std::expected<Decision, ControllerError> Controller::recover_after_crash(EntityId, bool, TimestampMs) {
    return std::unexpected(ControllerError::InvalidArgument);
}

std::expected<EntityView, ControllerError> Controller::view(EntityId, TimestampMs) const {
    return std::unexpected(ControllerError::InvalidArgument);
}

} // namespace tass

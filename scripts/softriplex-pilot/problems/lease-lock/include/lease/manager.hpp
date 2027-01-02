#pragma once

#include <cstddef>
#include <cstdint>
#include <expected>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <variant>
#include <vector>

namespace lease {

using ClientId = std::uint64_t;
using RequestId = std::uint64_t;
using FencingToken = std::uint64_t;
using TickMs = std::uint64_t;

inline constexpr std::size_t kMaxLockNameBytes = 128;

enum class StorageError : std::uint8_t { IoError, CorruptedState };
enum class ConfigError : std::uint8_t { InvalidTtlBounds, InvalidLimits };

enum class LeaseError : std::uint8_t {
    InvalidArgument,
    InvalidTtl,
    NotOwner,
    StaleToken,
    LeaseExpired,
    TooManyLocks,
    WaiterQueueFull,
    StorageFailed,
};

struct Config {
    TickMs min_ttl_ms = 100;
    TickMs max_ttl_ms = 60000;
    std::size_t max_locks = 1024;
    std::size_t max_waiters_per_lock = 16;
    std::size_t max_idempotency_entries = 256;
};

struct PersistedLockRecord {
    std::string lock_name;
    FencingToken highest_token = 0;
    bool held = false;
    ClientId holder = 0;
    FencingToken active_token = 0;
    TickMs granted_at_ms = 0;
    TickMs ttl_ms = 0;
    bool operator==(const PersistedLockRecord&) const = default;
};

struct PersistedState {
    FencingToken next_fencing_token = 1;
    std::vector<PersistedLockRecord> locks;
    bool operator==(const PersistedState&) const = default;
};

class IStorage {
public:
    virtual ~IStorage() = default;
    [[nodiscard]] virtual std::expected<PersistedState, StorageError> load() = 0;
    [[nodiscard]] virtual std::expected<void, StorageError> stage_state(const PersistedState& state) = 0;
    [[nodiscard]] virtual std::expected<void, StorageError> sync() = 0;
    virtual void discard_unsynced() noexcept = 0;
};

class IClock {
public:
    virtual ~IClock() = default;
    [[nodiscard]] virtual TickMs now_ms() const = 0;
};

struct AcquireReq {
    ClientId client_id = 0;
    RequestId request_id = 0;
    std::string lock_name;
    TickMs ttl_ms = 0;
};

struct AcquireResp {
    bool granted = false;
    bool queued = false;
    FencingToken token = 0;
    TickMs expires_at_ms = 0;
    std::optional<ClientId> holder_hint = std::nullopt;
};

struct RenewReq {
    ClientId client_id = 0;
    std::string lock_name;
    FencingToken fencing_token = 0;
    TickMs ttl_ms = 0;
};

struct ReleaseReq {
    ClientId client_id = 0;
    std::string lock_name;
    FencingToken fencing_token = 0;
};

struct GrantEvent {
    std::string lock_name;
    ClientId client_id = 0;
    FencingToken token = 0;
    TickMs expires_at_ms = 0;
};

struct LockStatus {
    bool held = false;
    ClientId holder = 0;
    FencingToken active_token = 0;
    FencingToken highest_token = 0;
    TickMs expires_at_ms = 0;
    std::size_t queued_waiters = 0;
};

class LeaseManager {
public:
    [[nodiscard]] static std::expected<std::unique_ptr<LeaseManager>, std::variant<ConfigError, StorageError>>
    create(Config cfg, IStorage& storage, IClock& clock);

    ~LeaseManager();
    LeaseManager(const LeaseManager&) = delete;
    LeaseManager& operator=(const LeaseManager&) = delete;

    [[nodiscard]] std::expected<AcquireResp, LeaseError> acquire(const AcquireReq& req);
    [[nodiscard]] std::expected<TickMs, LeaseError> renew(const RenewReq& req);
    [[nodiscard]] std::expected<std::optional<GrantEvent>, LeaseError> release(const ReleaseReq& req);
    [[nodiscard]] std::expected<void, LeaseError> validate_fenced_write(
        std::string_view lock_name, ClientId client_id, FencingToken fencing_token);
    [[nodiscard]] std::expected<std::vector<GrantEvent>, StorageError> tick();

    [[nodiscard]] std::optional<LockStatus> inspect(std::string_view lock_name) const;
    [[nodiscard]] FencingToken next_fencing_token() const noexcept;

private:
    struct Impl;
    explicit LeaseManager(Impl* impl);
    Impl* impl_ = nullptr;
};

} // namespace lease

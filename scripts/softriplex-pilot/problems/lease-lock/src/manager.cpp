#include "lease/manager.hpp"

namespace lease {

struct LeaseManager::Impl {};

LeaseManager::LeaseManager(Impl* impl) : impl_(impl) {}
LeaseManager::~LeaseManager() { delete impl_; }

std::expected<std::unique_ptr<LeaseManager>, std::variant<ConfigError, StorageError>>
LeaseManager::create(Config, IStorage&, IClock&) {
    return std::unexpected(std::variant<ConfigError, StorageError>{StorageError::IoError});
}

std::expected<AcquireResp, LeaseError> LeaseManager::acquire(const AcquireReq&) {
    return std::unexpected(LeaseError::StorageFailed);
}

std::expected<TickMs, LeaseError> LeaseManager::renew(const RenewReq&) {
    return std::unexpected(LeaseError::StorageFailed);
}

std::expected<std::optional<GrantEvent>, LeaseError> LeaseManager::release(const ReleaseReq&) {
    return std::unexpected(LeaseError::StorageFailed);
}

std::expected<void, LeaseError> LeaseManager::validate_fenced_write(std::string_view, ClientId, FencingToken) {
    return std::unexpected(LeaseError::StorageFailed);
}

std::expected<std::vector<GrantEvent>, StorageError> LeaseManager::tick() {
    return std::unexpected(StorageError::IoError);
}

std::optional<LockStatus> LeaseManager::inspect(std::string_view) const { return std::nullopt; }
FencingToken LeaseManager::next_fencing_token() const noexcept { return 0; }

} // namespace lease

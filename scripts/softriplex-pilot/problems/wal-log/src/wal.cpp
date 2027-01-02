#include "wal/wal.hpp"

namespace wal {

struct WalStore::Impl {};

WalStore::WalStore(std::filesystem::path dir) : dir_(std::move(dir)), impl_(new Impl{}) {}
WalStore::~WalStore() { delete impl_; }

std::expected<LoadedState, StorageError> WalStore::load() {
    return std::unexpected(StorageError::IoError);
}

std::expected<void, StorageError> WalStore::save_meta(const MetaState&) {
    return std::unexpected(StorageError::IoError);
}

std::expected<void, StorageError> WalStore::append_batch(const std::vector<LogEntry>&) {
    return std::unexpected(StorageError::IoError);
}

std::expected<void, StorageError> WalStore::truncate_from(LogIndex) {
    return std::unexpected(StorageError::IoError);
}

std::expected<void, StorageError> WalStore::sync() {
    return std::unexpected(StorageError::IoError);
}

void WalStore::discard_unsynced() noexcept {}

} // namespace wal

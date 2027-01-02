#include "btree/btree.hpp"

namespace btree {

struct BTreeStore::Impl {};

BTreeStore::BTreeStore(Impl* impl) : impl_(impl) {}
BTreeStore::~BTreeStore() { delete impl_; }

std::expected<std::unique_ptr<BTreeStore>, BTreeError>
BTreeStore::open(const std::filesystem::path&, Config) {
    return std::unexpected(BTreeError::IoError);
}

std::expected<void, BTreeError> BTreeStore::put(std::string_view, std::string_view) {
    return std::unexpected(BTreeError::IoError);
}

std::expected<bool, BTreeError> BTreeStore::del(std::string_view) {
    return std::unexpected(BTreeError::IoError);
}

std::expected<std::optional<std::string>, BTreeError> BTreeStore::get(std::string_view) {
    return std::unexpected(BTreeError::IoError);
}

std::expected<std::vector<std::pair<std::string, std::string>>, BTreeError>
BTreeStore::range_scan(std::string_view, std::string_view, std::size_t) {
    return std::unexpected(BTreeError::IoError);
}

std::expected<void, BTreeError> BTreeStore::checkpoint() {
    return std::unexpected(BTreeError::IoError);
}

StoreStats BTreeStore::stats() const noexcept { return {}; }

} // namespace btree

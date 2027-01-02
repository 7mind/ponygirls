#pragma once

#include <cstddef>
#include <cstdint>
#include <expected>
#include <filesystem>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace btree {

inline constexpr std::size_t kMaxKeyBytes = 256;
inline constexpr std::size_t kMaxValueBytes = 2048;

enum class BTreeError : std::uint8_t {
    InvalidArgument,
    KeyTooLarge,
    ValueTooLarge,
    IoError,
    CorruptedData,
    CorruptedWal,
};

struct Config {
    std::size_t max_cached_pages = 8;
    std::size_t max_leaf_keys = 8;
    std::size_t max_internal_keys = 8;
    std::size_t checkpoint_wal_bytes = 65536;
};

struct StoreStats {
    std::size_t live_keys = 0;
    std::size_t tree_height = 0;
    std::size_t cached_pages = 0;
    std::uint64_t wal_bytes = 0;
    std::uint64_t checkpoints_completed = 0;
};

class BTreeStore {
public:
    [[nodiscard]] static std::expected<std::unique_ptr<BTreeStore>, BTreeError>
    open(const std::filesystem::path& dir, Config cfg = {});

    ~BTreeStore();
    BTreeStore(const BTreeStore&) = delete;
    BTreeStore& operator=(const BTreeStore&) = delete;

    [[nodiscard]] std::expected<void, BTreeError> put(std::string_view key, std::string_view value);
    [[nodiscard]] std::expected<bool, BTreeError> del(std::string_view key);
    [[nodiscard]] std::expected<std::optional<std::string>, BTreeError> get(std::string_view key);
    [[nodiscard]] std::expected<std::vector<std::pair<std::string, std::string>>, BTreeError>
    range_scan(std::string_view start_key, std::string_view end_key, std::size_t limit);
    [[nodiscard]] std::expected<void, BTreeError> checkpoint();

    [[nodiscard]] StoreStats stats() const noexcept;

private:
    struct Impl;
    explicit BTreeStore(Impl* impl);
    Impl* impl_ = nullptr;
};

} // namespace btree

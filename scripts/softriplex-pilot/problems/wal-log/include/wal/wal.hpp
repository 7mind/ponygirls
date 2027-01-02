#pragma once

#include <cstddef>
#include <cstdint>
#include <expected>
#include <filesystem>
#include <optional>
#include <vector>

namespace wal {

using Term = std::uint64_t;
using LogIndex = std::uint64_t;
using NodeId = std::uint32_t;

inline constexpr std::size_t kMaxPayloadBytes = 4096;

struct LogEntry {
    LogIndex index = 0;
    Term term = 0;
    std::vector<std::uint8_t> payload;

    bool operator==(const LogEntry&) const = default;
};

struct MetaState {
    Term current_term = 0;
    std::optional<NodeId> voted_for = std::nullopt;

    bool operator==(const MetaState&) const = default;
};

struct LoadedState {
    MetaState meta;
    std::vector<LogEntry> log;
};

enum class StorageError : std::uint8_t {
    IoError,
    CorruptedMidLog,
    CorruptedMeta,
    InvalidIndex,
    PayloadTooLarge,
};

class WalStore {
public:
    explicit WalStore(std::filesystem::path dir);
    ~WalStore();

    WalStore(const WalStore&) = delete;
    WalStore& operator=(const WalStore&) = delete;

    [[nodiscard]] std::expected<LoadedState, StorageError> load();
    [[nodiscard]] std::expected<void, StorageError> save_meta(const MetaState& meta);
    [[nodiscard]] std::expected<void, StorageError> append_batch(const std::vector<LogEntry>& entries);
    [[nodiscard]] std::expected<void, StorageError> truncate_from(LogIndex from_index);
    [[nodiscard]] std::expected<void, StorageError> sync();
    void discard_unsynced() noexcept;

    [[nodiscard]] std::filesystem::path wal_path() const { return dir_ / "wal.log"; }
    [[nodiscard]] std::filesystem::path meta_path() const { return dir_ / "meta.bin"; }

private:
    struct Impl;
    std::filesystem::path dir_;
    Impl* impl_ = nullptr;
};

} // namespace wal

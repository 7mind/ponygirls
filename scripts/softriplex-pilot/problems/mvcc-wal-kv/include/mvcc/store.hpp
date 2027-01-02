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

namespace mvcc {

using TxnId = std::uint64_t;
using Version = std::uint64_t;

inline constexpr std::size_t kMaxKeyBytes = 256;
inline constexpr std::size_t kMaxValueBytes = 4096;

enum class KvError : std::uint8_t {
    InvalidArgument,
    SizeLimitExceeded,
    InvalidTxn,
    WriteConflict,
    CorruptedWal,
    IoError,
};

class KvStore {
public:
    [[nodiscard]] static std::expected<std::unique_ptr<KvStore>, KvError>
    open(std::filesystem::path dir);

    ~KvStore();
    KvStore(const KvStore&) = delete;
    KvStore& operator=(const KvStore&) = delete;

    [[nodiscard]] TxnId begin();
    [[nodiscard]] std::expected<std::optional<std::string>, KvError> get(TxnId txn, std::string_view key) const;
    [[nodiscard]] std::expected<std::vector<std::pair<std::string, std::string>>, KvError>
    scan(TxnId txn, std::string_view prefix) const;

    [[nodiscard]] std::expected<void, KvError> put(TxnId txn, std::string_view key, std::string_view value);
    [[nodiscard]] std::expected<void, KvError> del(TxnId txn, std::string_view key);
    [[nodiscard]] std::expected<Version, KvError> commit(TxnId txn);
    [[nodiscard]] std::expected<void, KvError> abort(TxnId txn);

    void compact_history();

    [[nodiscard]] std::filesystem::path wal_path() const;

private:
    struct Impl;
    explicit KvStore(Impl* impl);
    Impl* impl_ = nullptr;
};

} // namespace mvcc

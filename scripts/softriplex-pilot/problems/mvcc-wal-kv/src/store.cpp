#include "mvcc/store.hpp"

namespace mvcc {

struct KvStore::Impl {
    std::filesystem::path dir;
};

KvStore::KvStore(Impl* impl) : impl_(impl) {}
KvStore::~KvStore() { delete impl_; }

std::expected<std::unique_ptr<KvStore>, KvError> KvStore::open(std::filesystem::path) {
    return std::unexpected(KvError::IoError);
}

TxnId KvStore::begin() { return 0; }
std::expected<std::optional<std::string>, KvError> KvStore::get(TxnId, std::string_view) const {
    return std::unexpected(KvError::InvalidTxn);
}
std::expected<std::vector<std::pair<std::string, std::string>>, KvError>
KvStore::scan(TxnId, std::string_view) const {
    return std::unexpected(KvError::InvalidTxn);
}
std::expected<void, KvError> KvStore::put(TxnId, std::string_view, std::string_view) {
    return std::unexpected(KvError::InvalidTxn);
}
std::expected<void, KvError> KvStore::del(TxnId, std::string_view) {
    return std::unexpected(KvError::InvalidTxn);
}
std::expected<Version, KvError> KvStore::commit(TxnId) {
    return std::unexpected(KvError::InvalidTxn);
}
std::expected<void, KvError> KvStore::abort(TxnId) {
    return std::unexpected(KvError::InvalidTxn);
}
void KvStore::compact_history() {}
std::filesystem::path KvStore::wal_path() const { return impl_->dir / "mvcc.wal"; }

} // namespace mvcc

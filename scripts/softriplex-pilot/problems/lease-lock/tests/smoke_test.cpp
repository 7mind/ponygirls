#include "lease/manager.hpp"
#include <cassert>
#include <iostream>

struct SmokeStorage : lease::IStorage {
    lease::PersistedState durable;
    std::optional<lease::PersistedState> staged;
    std::expected<lease::PersistedState, lease::StorageError> load() override { return durable; }
    std::expected<void, lease::StorageError> stage_state(const lease::PersistedState& s) override { staged = s; return {}; }
    std::expected<void, lease::StorageError> sync() override { if (staged) { durable = *staged; staged.reset(); } return {}; }
    void discard_unsynced() noexcept override { staged.reset(); }
};

struct SmokeClock : lease::IClock {
    lease::TickMs now = 1000;
    lease::TickMs now_ms() const override { return now; }
};

int main() {
    SmokeStorage s;
    SmokeClock c;
    auto mgr = lease::LeaseManager::create({}, s, c);
    assert(mgr.has_value());
    auto r = (*mgr)->acquire({.client_id = 1, .request_id = 1, .lock_name = "res", .ttl_ms = 500});
    assert(r.has_value() && r->granted && r->token == 1);
    std::cout << "lease smoke ok\n";
    return 0;
}

#include "mvcc/store.hpp"

#include <filesystem>
#include <iostream>
#include <unistd.h>

int main() {
    const auto dir = std::filesystem::temp_directory_path() /
                     ("mvcc-smoke-" + std::to_string(::getpid()));
    std::filesystem::remove_all(dir);
    auto st = mvcc::KvStore::open(dir);
    if (!st) {
        std::cerr << "open failed\n";
        return 1;
    }
    auto t = (*st)->begin();
    if (!(*st)->put(t, "k1", "v1") || !(*st)->commit(t)) {
        std::cerr << "put/commit failed\n";
        std::filesystem::remove_all(dir);
        return 1;
    }
    std::filesystem::remove_all(dir);
    std::cout << "smoke_test PASSED\n";
    return 0;
}

#include "wal/wal.hpp"

#include <filesystem>
#include <iostream>
#include <unistd.h>

int main() {
    const auto dir = std::filesystem::temp_directory_path() /
                     ("wal-smoke-" + std::to_string(::getpid()));
    std::filesystem::remove_all(dir);
    wal::WalStore store(dir);
    auto loaded = store.load();
    if (!loaded || !loaded->log.empty() || loaded->meta.current_term != 0) {
        std::cerr << "smoke load failed\n";
        std::filesystem::remove_all(dir);
        return 1;
    }
    std::filesystem::remove_all(dir);
    std::cout << "smoke_test PASSED\n";
    return 0;
}

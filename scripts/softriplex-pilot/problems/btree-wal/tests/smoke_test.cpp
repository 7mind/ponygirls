#include "btree/btree.hpp"
#include <cassert>
#include <filesystem>
#include <iostream>

int main() {
    auto dir = std::filesystem::temp_directory_path() / "btree_smoke_test";
    std::filesystem::remove_all(dir);
    auto st = btree::BTreeStore::open(dir);
    assert(st.has_value());
    assert((*st)->put("k1", "v1").has_value());
    auto v = (*st)->get("k1");
    assert(v.has_value() && v->has_value() && **v == "v1");
    std::filesystem::remove_all(dir);
    std::cout << "btree smoke ok\n";
    return 0;
}

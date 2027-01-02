#include "mux/mux.hpp"

#include <iostream>

int main() {
    mux::Frame f{1, 2, 10, 0x01, {'o', 'k'}};
    auto enc = mux::WireCodec::encode_frame(f);
    if (!enc) {
        std::cerr << "encode failed\n";
        return 1;
    }
    auto buf = *enc;
    auto dec = mux::WireCodec::try_decode_frame(buf);
    if (!dec || *dec != f || !buf.empty()) {
        std::cerr << "decode mismatch\n";
        return 1;
    }
    std::cout << "smoke_test PASSED\n";
    return 0;
}

#include "raftcore/raft.hpp"

#include <iostream>

int main() {
    raftcore::Envelope e{1, 2, raftcore::RequestVoteReq{1, 1, 0, 0}};
    auto enc = raftcore::WireCodec::encode_frame(e);
    if (!enc) {
        std::cerr << "encode failed\n";
        return 1;
    }
    auto buf = *enc;
    auto dec = raftcore::WireCodec::try_decode_frame(buf);
    if (!dec || *dec != e) {
        std::cerr << "decode mismatch\n";
        return 1;
    }
    std::cout << "smoke_test PASSED\n";
    return 0;
}

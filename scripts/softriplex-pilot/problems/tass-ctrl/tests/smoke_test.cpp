#include "tass/controller.hpp"

#include <iostream>

int main() {
    auto c = tass::Controller::create(tass::ControllerConfig{});
    if (!c) {
        std::cerr << "create failed\n";
        return 1;
    }
    auto d = c->set_target(1, 42, true, 100);
    if (!d || d->kind != tass::DecisionKind::Execute) {
        std::cerr << "set_target failed\n";
        return 1;
    }
    std::cout << "smoke_test PASSED\n";
    return 0;
}

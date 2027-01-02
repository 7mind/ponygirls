CXX := g++
CXXFLAGS := -std=c++23 -O1 -g -Iinclude \
	-Wall -Wextra -Wpedantic -Werror -Wconversion -Wshadow \
	-D_GLIBCXX_ASSERTIONS -fstack-protector-strong \
	-fsanitize=undefined -fno-sanitize-recover=all -fno-omit-frame-pointer

SRCS := $(wildcard src/*.cpp)
TEST_SRCS := $(wildcard tests/*.cpp)
BUILD_DIR := build
TEST_BIN := $(BUILD_DIR)/lease_tests

.PHONY: all test clean

all: $(TEST_BIN)

$(BUILD_DIR):
	mkdir -p $(BUILD_DIR)

$(TEST_BIN): $(SRCS) $(TEST_SRCS) include/lease/manager.hpp | $(BUILD_DIR)
	$(CXX) $(CXXFLAGS) $(SRCS) $(TEST_SRCS) -o $(TEST_BIN)

test: $(TEST_BIN)
	./$(TEST_BIN)

clean:
	rm -rf $(BUILD_DIR)

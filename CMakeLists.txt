cmake_minimum_required(VERSION 3.20)
project(firefly VERSION 0.1.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

option(FIREFLY_BUILD_TESTS "Build Firefly C++ unit and scenario tests" ON)
option(FIREFLY_ENABLE_COVERAGE "Enable gcov coverage instrumentation for firefly_core" OFF)

if(FIREFLY_BUILD_TESTS)
  enable_testing()
endif()

add_subdirectory(proto)
add_subdirectory(core)

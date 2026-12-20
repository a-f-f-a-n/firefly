if(TARGET firefly_sodium)
  set(FIREFLY_SODIUM_TARGET firefly_sodium)
else()
  find_package(PkgConfig QUIET)
  if(PkgConfig_FOUND)
    pkg_check_modules(SODIUM IMPORTED_TARGET libsodium)
  endif()

  if(NOT TARGET PkgConfig::SODIUM)
    find_path(SODIUM_INCLUDE_DIR sodium.h)
    find_library(SODIUM_LIBRARY sodium)
    if(NOT SODIUM_INCLUDE_DIR OR NOT SODIUM_LIBRARY)
      message(FATAL_ERROR "libsodium not found. Please install libsodium-dev.")
    endif()
    add_library(firefly_sodium INTERFACE)
    target_include_directories(firefly_sodium SYSTEM INTERFACE "${SODIUM_INCLUDE_DIR}")
    target_link_libraries(firefly_sodium INTERFACE "${SODIUM_LIBRARY}")
    set(FIREFLY_SODIUM_TARGET firefly_sodium)
  else()
    set(FIREFLY_SODIUM_TARGET PkgConfig::SODIUM)
  endif()
endif()

add_library(
  firefly_core STATIC
  src/types.cpp
  src/crypto.cpp
  src/framing.cpp
  src/rate_limiter.cpp
  src/storage.cpp
  src/routing_strategy.cpp
  src/mesh_node.cpp
  src/group_engine.cpp
)

target_include_directories(
  firefly_core
  PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/include"
)

target_link_libraries(
  firefly_core
  PUBLIC firefly_proto ${FIREFLY_SODIUM_TARGET}
)

target_compile_features(firefly_core PUBLIC cxx_std_20)
target_compile_options(firefly_core PRIVATE -Wall -Wextra -Wpedantic)

if(FIREFLY_ENABLE_COVERAGE)
  if(CMAKE_CXX_COMPILER_ID MATCHES "GNU|Clang")
    target_compile_options(firefly_core PRIVATE --coverage -O0 -g)
    target_link_options(firefly_core PUBLIC --coverage)
  else()
    message(WARNING "Coverage instrumentation is only supported on GCC/Clang.")
  endif()
endif()

if(FIREFLY_BUILD_TESTS)
  find_package(GTest REQUIRED)
  include(GoogleTest)

  add_executable(
    firefly_core_tests
    tests/crypto_test.cpp
    tests/framing_test.cpp
    tests/rate_limiter_test.cpp
    tests/routing_test.cpp
    tests/routing_benchmark_test.cpp
    tests/mesh_scenarios_test.cpp
    tests/group_engine_test.cpp
  )

  target_include_directories(
    firefly_core_tests
    PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/tests"
  )

  target_link_libraries(
    firefly_core_tests
    PRIVATE firefly_core GTest::gtest_main
  )

  target_compile_options(firefly_core_tests PRIVATE -Wall -Wextra -Wpedantic)
  gtest_discover_tests(firefly_core_tests)
endif()

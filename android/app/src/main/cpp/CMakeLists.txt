cmake_minimum_required(VERSION 3.22)
project(firefly_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

get_filename_component(FIREFLY_REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
if(NOT EXISTS "${FIREFLY_REPO_ROOT}/proto/firefly.proto")
  message(FATAL_ERROR "Repo root not found: ${FIREFLY_REPO_ROOT}")
endif()

set(THIRD_PARTY_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/${ANDROID_ABI}")

add_library(protobuf::libprotobuf STATIC IMPORTED GLOBAL)
set_target_properties(
  protobuf::libprotobuf
  PROPERTIES
    IMPORTED_LOCATION "${THIRD_PARTY_DIR}/lib/libprotobuf.a"
    INTERFACE_INCLUDE_DIRECTORIES "${THIRD_PARTY_DIR}/include"
)

add_library(firefly_sodium STATIC IMPORTED GLOBAL)
set_target_properties(
  firefly_sodium
  PROPERTIES
    IMPORTED_LOCATION "${THIRD_PARTY_DIR}/lib/libsodium.a"
    INTERFACE_INCLUDE_DIRECTORIES "${THIRD_PARTY_DIR}/include"
)

find_program(Protobuf_PROTOC_EXECUTABLE protoc REQUIRED NO_CMAKE_FIND_ROOT_PATH)

set(FIREFLY_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(FIREFLY_ENABLE_COVERAGE OFF CACHE BOOL "" FORCE)

add_subdirectory("${FIREFLY_REPO_ROOT}/proto" "${CMAKE_CURRENT_BINARY_DIR}/firefly_proto_build")
add_subdirectory("${FIREFLY_REPO_ROOT}/core" "${CMAKE_CURRENT_BINARY_DIR}/firefly_core_build")

find_library(LOG_LIB log REQUIRED)

add_library(firefly_jni SHARED firefly_jni.cpp)

target_link_libraries(firefly_jni PRIVATE firefly_core ${LOG_LIB})
target_compile_options(firefly_jni PRIVATE -Wall -Wextra -Wpedantic)
target_link_options(firefly_jni PRIVATE -Wl,-z,max-page-size=16384)

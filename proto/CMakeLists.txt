if(NOT TARGET protobuf::libprotobuf)
  find_package(Protobuf REQUIRED)
endif()

if(NOT Protobuf_PROTOC_EXECUTABLE)
  find_program(Protobuf_PROTOC_EXECUTABLE protoc REQUIRED NO_CMAKE_FIND_ROOT_PATH)
endif()

set(PROTO_FILE "${CMAKE_CURRENT_SOURCE_DIR}/firefly.proto")
set(PROTO_SRC "${CMAKE_CURRENT_BINARY_DIR}/firefly.pb.cc")
set(PROTO_HDR "${CMAKE_CURRENT_BINARY_DIR}/firefly.pb.h")

add_custom_command(
  OUTPUT "${PROTO_SRC}" "${PROTO_HDR}"
  COMMAND "${Protobuf_PROTOC_EXECUTABLE}"
  ARGS --cpp_out=${CMAKE_CURRENT_BINARY_DIR} -I${CMAKE_CURRENT_SOURCE_DIR} "${PROTO_FILE}"
  DEPENDS "${PROTO_FILE}"
  COMMENT "Generating C++ sources from firefly.proto"
  VERBATIM
)

add_library(firefly_proto STATIC "${PROTO_SRC}" "${PROTO_HDR}")
target_include_directories(firefly_proto SYSTEM PUBLIC "${CMAKE_CURRENT_BINARY_DIR}")
target_link_libraries(firefly_proto PUBLIC protobuf::libprotobuf)
target_compile_features(firefly_proto PUBLIC cxx_std_20)

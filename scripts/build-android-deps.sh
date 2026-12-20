#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-/opt/android-sdk/ndk/27.2.12479018}"
CMAKE_BIN="${CMAKE_BIN:-/usr/bin/cmake}"
API_LEVEL="${API_LEVEL:-26}"
ABIS=("arm64-v8a" "x86_64")

CACHE_DIR="${REPO_ROOT}/android/.deps-cache"
OUT_ROOT="${REPO_ROOT}/android/app/src/main/cpp/third_party"

LIBSODIUM_VERSION="1.0.20"
LIBSODIUM_URL="https://github.com/jedisct1/libsodium/releases/download/${LIBSODIUM_VERSION}-RELEASE/libsodium-${LIBSODIUM_VERSION}.tar.gz"
LIBSODIUM_ARCHIVE="${CACHE_DIR}/libsodium-${LIBSODIUM_VERSION}.tar.gz"

PROTOBUF_VERSION="21.12"
PROTOBUF_URL="https://github.com/protocolbuffers/protobuf/archive/refs/tags/v${PROTOBUF_VERSION}.tar.gz"
PROTOBUF_ARCHIVE="${CACHE_DIR}/protobuf-${PROTOBUF_VERSION}.tar.gz"

if [[ ! -d "${ANDROID_NDK_HOME}" ]]; then
  echo "ERROR: ANDROID_NDK_HOME not found at ${ANDROID_NDK_HOME}" >&2
  exit 1
fi

TOOLCHAIN_BIN="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/linux-x86_64/bin"
CMAKE_TOOLCHAIN="${ANDROID_NDK_HOME}/build/cmake/android.toolchain.cmake"
JOBS="$(nproc)"

mkdir -p "${CACHE_DIR}" "${OUT_ROOT}"

download_if_missing() {
  local url="$1"
  local dest="$2"
  if [[ ! -s "${dest}" ]]; then
    echo "Downloading ${url}..."
    curl -fsSL -L "${url}" -o "${dest}.tmp"
    mv "${dest}.tmp" "${dest}"
  fi
}

download_if_missing "${LIBSODIUM_URL}" "${LIBSODIUM_ARCHIVE}"
download_if_missing "${PROTOBUF_URL}" "${PROTOBUF_ARCHIVE}"

SRC_ROOT="${CACHE_DIR}/src"
mkdir -p "${SRC_ROOT}"

if [[ ! -d "${SRC_ROOT}/libsodium-${LIBSODIUM_VERSION}" ]]; then
  tar -xzf "${LIBSODIUM_ARCHIVE}" -C "${SRC_ROOT}"
fi
if [[ ! -d "${SRC_ROOT}/protobuf-${PROTOBUF_VERSION}" ]]; then
  tar -xzf "${PROTOBUF_ARCHIVE}" -C "${SRC_ROOT}"
fi

for ABI in "${ABIS[@]}"; do
  OUT_DIR="${OUT_ROOT}/${ABI}"
  if [[ -f "${OUT_DIR}/lib/libsodium.a" && -f "${OUT_DIR}/lib/libprotobuf.a" ]]; then
    echo "Skipping ${ABI}: libsodium.a and libprotobuf.a already built."
    continue
  fi

  case "${ABI}" in
    arm64-v8a)
      HOST="aarch64-linux-android"
      CLANG_TARGET="aarch64-linux-android${API_LEVEL}"
      ;;
    x86_64)
      HOST="x86_64-linux-android"
      CLANG_TARGET="x86_64-linux-android${API_LEVEL}"
      ;;
    *)
      echo "Unsupported ABI: ${ABI}" >&2
      exit 1
      ;;
  esac

  mkdir -p "${OUT_DIR}"

  if [[ ! -f "${OUT_DIR}/lib/libsodium.a" ]]; then
    echo "=== Building libsodium ${LIBSODIUM_VERSION} for ${ABI} ==="
    SODIUM_BUILD="${CACHE_DIR}/build-libsodium-${ABI}"
    rm -rf "${SODIUM_BUILD}"
    cp -r "${SRC_ROOT}/libsodium-${LIBSODIUM_VERSION}" "${SODIUM_BUILD}"
    (
      cd "${SODIUM_BUILD}"
      export CC="${TOOLCHAIN_BIN}/${CLANG_TARGET}-clang"
      export CXX="${TOOLCHAIN_BIN}/${CLANG_TARGET}-clang++"
      export AR="${TOOLCHAIN_BIN}/llvm-ar"
      export RANLIB="${TOOLCHAIN_BIN}/llvm-ranlib"
      export STRIP="${TOOLCHAIN_BIN}/llvm-strip"
      export CFLAGS="-O2 -fPIC"
      ./configure \
        --host="${HOST}" \
        --prefix="${OUT_DIR}" \
        --disable-shared \
        --enable-static \
        --disable-soname-versions \
        --disable-pie
      make -j"${JOBS}"
      make install
    )
    rm -rf "${SODIUM_BUILD}"
  fi

  if [[ ! -f "${OUT_DIR}/lib/libprotobuf.a" ]]; then
    echo "=== Building protobuf ${PROTOBUF_VERSION} for ${ABI} ==="
    PB_BUILD="${CACHE_DIR}/build-protobuf-${ABI}"
    rm -rf "${PB_BUILD}"
    "${CMAKE_BIN}" \
      -S "${SRC_ROOT}/protobuf-${PROTOBUF_VERSION}" \
      -B "${PB_BUILD}" \
      -G Ninja \
      -DCMAKE_TOOLCHAIN_FILE="${CMAKE_TOOLCHAIN}" \
      -DANDROID_ABI="${ABI}" \
      -DANDROID_PLATFORM="android-${API_LEVEL}" \
      -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
      -DCMAKE_CXX_STANDARD=17 \
      -Dprotobuf_BUILD_TESTS=OFF \
      -Dprotobuf_BUILD_PROTOC_BINARIES=OFF \
      -Dprotobuf_BUILD_LIBPROTOC=OFF \
      -Dprotobuf_WITH_ZLIB=OFF \
      -DBUILD_SHARED_LIBS=OFF \
      -DCMAKE_INSTALL_PREFIX="${OUT_DIR}"
    "${CMAKE_BIN}" --build "${PB_BUILD}" --target install -j"${JOBS}"
    rm -rf "${PB_BUILD}"
  fi

  echo "=== Completed ${ABI}: ${OUT_DIR} ==="
done

echo "All Android native dependencies built successfully."

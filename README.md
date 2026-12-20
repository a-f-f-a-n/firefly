# Firefly

An offline, decentralized, delay-tolerant mesh messaging application that enables communication without cellular service, Wi-Fi infrastructure, or an internet connection.

## Phased Roadmap

| Phase | Scope | Status |
|---|---|---|
| **Phase 1** | Repository foundation, Protobuf wire protocol (`proto/`), portable C++20 routing & crypto core (`core/`), documentation, GoogleTest suite (all 13 core testing scenarios), and CI | Complete |
| **Phase 2** | Android foundation: Kotlin/Compose scaffold, JNI/NDK bridge, Room/SQLite persistence (all 10 tables), Android Keystore, offline identity & QR verification | Complete |
| **Phase 3** | BLE discovery/GATT transport, foreground service, direct & multi-hop messaging UI (Chats, Conversation, Nearby, Message Details), and physical test playbook | Complete |
| **Phase 4** | Resource management, battery-saving mode, low-battery auto-suspension, live network map, relay dashboard, settings, and diagnostics | Complete |
| **Phase 5** | Advanced routing strategies (Gossip, Shortest-Path, Spray and Wait, Adaptive), comparative benchmarks, JNI/Android selector | Complete |
| **Phase 6** | Offline group communication (E2E group encryption, causal ordering, sync, key rotation) and Wi-Fi Direct chunked file transfers (approval, resume, SHA-256) | Complete |
| **Phase 7** | Large-scale network simulator (up to 1,000 virtual nodes) reusing the exact same C++20 core | Planned |

## Architecture Summary

- **`proto/`**: Protocol Buffers (`firefly.wire.v1`) defining encrypted envelopes, delivery/read receipts, peer beacons, and packet containers.
- **`core/`**: Portable C++20 static library (`firefly_core`) implementing:
  - End-to-end authenticated encryption via `libsodium` (Ed25519 signing + X25519 static-ephemeral ECDH + BLAKE2b-256 KDF + XChaCha20-Poly1305-IETF AEAD).
  - MTU-safe binary framing and out-of-order reassembly for constrained transports (e.g., BLE).
  - Per-peer token-bucket rate limiting.
  - Pluggable `IRoutingStrategy` with `ControlledFloodingStrategy`.
  - Store-and-forward outgoing and bounded relay queues with configurable eviction policies (`DropOldest`, `DropShortestRemainingTtl`, `DropHighestHopCount`).
  - Deduplication (`seen_messages`), TTL expiry, max-hop enforcement, receipt verification, and crash recovery via `IStorage`.
- **`docs/`**:
  - [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
  - [`docs/PROTOCOL.md`](docs/PROTOCOL.md)
  - [`docs/SECURITY_PRIVACY.md`](docs/SECURITY_PRIVACY.md)
  - [`docs/PHYSICAL_TEST_PLAYBOOK.md`](docs/PHYSICAL_TEST_PLAYBOOK.md)
  - [`docs/ROUTING_BENCHMARKS.md`](docs/ROUTING_BENCHMARKS.md)

## Dependencies

- CMake >= 3.20
- Ninja (recommended) or Make
- C++20 compiler (`g++ >= 13` or `clang++ >= 16`)
- `libsodium-dev`
- `protobuf-compiler` and `libprotobuf-dev`
- `libgtest-dev`
- `pkg-config`
- `gcovr` (optional, for coverage verification)

On Ubuntu 24.04:

```bash
sudo apt-get update && sudo apt-get install -y \
  cmake ninja-build g++ libsodium-dev protobuf-compiler libprotobuf-dev libgtest-dev pkg-config gcovr
```

## Build, Test & Coverage

```bash
cmake -B build -G Ninja -DFIREFLY_BUILD_TESTS=ON -DFIREFLY_ENABLE_COVERAGE=ON
cmake --build build
ctest --test-dir build --output-on-failure
gcovr --root . --filter 'core/src/.*' --fail-under-line 85 --print-summary
```

## Android Build & Test (Phase 2+)

Prerequisites: Android SDK Platform 35, Build-Tools 35.0.0, NDK `27.2.12479018`, CMake `3.22.1`, JDK 17, and host `protoc` (`3.21.12`).

```bash
# Cross-compile libsodium 1.0.20 and protobuf v21.12 for arm64-v8a & x86_64
bash scripts/build-android-deps.sh

# Build debug APK (with libfirefly_jni.so) and run JVM/Robolectric unit tests
cd android && ./gradlew assembleDebug testDebugUnitTest
```

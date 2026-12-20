# Firefly Architecture

Firefly separates platform-independent networking, routing, store-and-forward queuing, and end-to-end cryptography into a portable **C++20 core** (`firefly_core`) so that both the Android application and the future desktop network simulator execute identical protocol logic.

## System Overview

```text
                    ANDROID APPLICATION (Phases 2–6)
┌──────────────────────────────────────────────────┐
│               Jetpack Compose UI                 │
├──────────────────────────────────────────────────┤
│        Messaging  │  Contacts  │  Network Map    │
├──────────────────────────────────────────────────┤
│             Kotlin Application Layer             │
├───────────────────────┬──────────────────────────┤
│     Room / SQLite     │      Android Keystore    │
├───────────────────────┴──────────────────────────┤
│                   JNI Bridge                     │
├──────────────────────────────────────────────────┤
│                 C++20 ROUTING CORE               │
│  Routing │ Queues │ Deduplication │ Crypto │ MTU │
├──────────────────────────────────────────────────┤
│              Transport Interface                 │
├───────────────────────┬──────────────────────────┤
│    Bluetooth LE       │      Wi-Fi Direct        │
└───────────────────────┴──────────────────────────┘
                         ↕
                  Nearby Devices
```

```text
                NETWORK SIMULATOR (Phase 7)
┌──────────────────────────────────────────────────┐
│             React Visualization                  │
├──────────────────────────────────────────────────┤
│               WebSocket API                      │
├──────────────────────────────────────────────────┤
│           Python Simulation Controller           │
├──────────────────────────────────────────────────┤
│              Same C++20 Routing Core             │
├──────────────────────────────────────────────────┤
│    Virtual Nodes │ Movement │ Network Events     │
└──────────────────────────────────────────────────┘
```

## Core Interface Boundaries

`firefly::MeshNode` communicates with the host platform exclusively through abstract interfaces:

- **`IClock`** (`core/include/firefly/clock.hpp`): Monotonic/wall epoch milliseconds provider (`SystemClock` for production, `ManualClock` for deterministic testing and simulation).
- **`IStorage`** (`core/include/firefly/storage.hpp`): Persistence contract mirroring the FR-05 database schema (`contacts`, `outgoing_queue`, `relay_queue`, `seen_messages`, `received_messages`, `delivery_receipts`, `peers`, `network_events`). Backed by `InMemoryStorage` in tests/simulations and Room/SQLite via JNI on Android.
- **`ITransport`** (`core/include/firefly/transport.hpp`): Link-layer abstraction exposing `SendPacket(peer_id, bytes)` and `ConnectedPeers()`. Backed by BLE GATT / Wi-Fi Direct on Android and `VirtualTransport` in tests/simulations.
- **`IEventSink`** (`core/include/firefly/transport.hpp`): Optional observer receiving callbacks for delivered messages, outgoing state transitions, peer updates, and diagnostic network events.
- **`IRoutingStrategy`** (`core/include/firefly/routing_strategy.hpp`): Pluggable next-hop selector. Phase 1 ships `ControlledFloodingStrategy`; Phase 5 adds Gossip, Shortest-Path, Spray and Wait, and Adaptive strategies without modifying `MeshNode`.

## Repository Layout

- `proto/`: Protobuf wire protocol definitions (`firefly.proto`) and CMake codegen target `firefly_proto`.
- `core/include/firefly/`: Public C++20 headers.
- `core/src/`: Core library implementation (`firefly_core`).
- `core/tests/`: GoogleTest unit and multi-node virtual mesh scenario suite (`firefly_core_tests`).
- `docs/`: Architecture, protocol, and security/privacy specifications.
- `.github/workflows/`: Automated build, test, and coverage CI.
- `android/` *(Phase 2+)*: Native Kotlin/Compose Android client and JNI bridge.
- `simulator/` *(Phase 7)*: Large-scale simulator reusing `firefly_core`.

## Phased Plan

1. **Phase 1**: Monorepo foundation, Protobuf wire schema, C++20 routing/crypto core, docs, CI, and GoogleTest suite (scenarios 1–13 in virtual mesh).
2. **Phase 2**: Android scaffold, NDK/CMake JNI bridge, Room database (all 10 tables), Android Keystore wrapping, offline identity & QR contact verification.
3. **Phase 3**: BLE foreground advertising/scanning/GATT framing, direct & multi-hop messaging UI.
4. **Phase 4**: Resource management, battery-saving controls, live network map, relay dashboard, diagnostics.
5. **Phase 5**: Gossip, Shortest-Path, Spray and Wait, and Adaptive routing strategies + benchmarks.
6. **Phase 6**: Offline group messaging and Wi-Fi Direct chunked file transfers.
7. **Phase 7**: Python/FastAPI + React simulator supporting up to 1,000 virtual nodes.

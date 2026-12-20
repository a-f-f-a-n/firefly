# Firefly Routing Algorithms & Benchmarks (Phase 5)

All five FR-04 routing algorithms live behind `firefly::IRoutingStrategy` in [`core/src/routing_strategy.cpp`](../core/src/routing_strategy.cpp) and are shared by both the Android app (via JNI) and the future large-scale simulator.

## Algorithms Implemented

| Algorithm | Enum / Wire Name | Core Mechanism | Best Fit |
|---|---|---|---|
| **Controlled Flooding** | `ControlledFlooding` (`controlled_flooding`) | Forwards to all eligible connected relay-enabled neighbors (loop-suppressed via `seen_messages` and `forwarded_peers`). | Small/sparse meshes prioritizing maximum delivery certainty. |
| **Gossip Routing** | `Gossip` (`gossip`) | Deterministically selects each eligible neighbor with probability `gossip_probability` (default `0.65`) using FNV-1a/SplitMix64 hashing while enforcing `gossip_min_fanout`. | Dense meshes needing fewer duplicate broadcasts. |
| **Shortest-Path Routing** | `ShortestPath` (`shortest_path`) | Exchanges distance-vector `RouteHint`s in `PeerBeacon` and learns reverse paths from observed traffic; invalidates routes on disconnect with flooding fallback. | Connected, semi-stable topologies needing low hop count and overhead. |
| **Spray and Wait** | `SprayAndWait` (`spray_and_wait`) | Binary copy-budget routing (`MessageEnvelope.spray_copies`): hands off `floor(L/2)` copies per encounter; holds in Wait phase at `L = 1` until meeting the recipient directly. | Intermittent/mobile DTN networks with strict bandwidth/storage budgets. |
| **Adaptive Routing** | `Adaptive` (`adaptive`) | Scores peers via `0.30*rssi_norm + 0.25*stability + 0.25*reliability + 0.20*affinity`; narrows fanout (`1..3`) as confidence increases. | Mixed-quality links where weak or lossy relays coexist with strong paths. |

All algorithms share a **direct-delivery fast path**: if the recipient is directly connected, the packet is handed straight to it even when `relay_enabled = false`.

## Measured Benchmark: Static 4×4 (16-Node) Grid Mesh

Captured directly from `RoutingBenchmarkTest.CompareAllAlgorithmsOnGridMesh` (12 distant source/destination pairs; `ExchangeBeacons(6)` for Shortest-Path, `ExchangeBeacons(2)` for others; `spray_initial_copies = 12` for Spray and Wait; wire packet counts measured after beacon exchange, **including reverse delivery receipts**):

```text
Algorithm             | Delivery% | Avg Hops | Wire Pkts | Dupes Dropped
------------------------------------------------------------------------
controlled_flooding   |     100.0 |     4.00 |       696 |           336
gossip                |     100.0 |     4.50 |       632 |           280
shortest_path         |     100.0 |     4.00 |       625 |           268
spray_and_wait        |       0.0 |     0.00 |        97 |            12
adaptive              |     100.0 |     4.17 |       668 |           308
```

### Key Takeaways

- **Controlled Flooding** achieves 100% delivery at minimum hop count (`4.00`) but generates the highest traffic (`696` wire packets, `336` duplicates dropped).
- **Shortest-Path** matches optimal `4.00` average hops with 100% delivery while cutting wire packets by **10.2%** (`625` vs `696`) and duplicates by **20.2%** (`268` vs `336`). *(Receipts/fallback probes still traverse neighbors before reverse route convergence.)*
- **Gossip** preserves 100% delivery while reducing wire packets by **9.2%** (`632`) and duplicates by **16.7%** (`280`), at a small hop-count tradeoff (`4.50`).
- **Adaptive** achieves 100% delivery with fewer packets and duplicates than flooding (`668` / `308`), and in `AdaptivePrefersStrongReliablePathOverLossyWeakPath` reliably shifts traffic onto the strong link (`-52 dBm`) over a lossy weak link (`-92 dBm`, 67% drop rate).
- **Spray and Wait** caps replication strictly (`97` total packets, `12` duplicates dropped), which leaves static Wait-phase carriers (`L = 1`) stranded before reaching stationary 4-hop corners (`0.0%` on a static grid). In mobile/intermittent DTN scenarios (`SprayAndWaitDeliversAcrossDelayedDtnEncounters`), Wait-phase carriers deliver successfully upon meeting the recipient directly without flooding intermediate nodes.

## Reproducing Locally

```bash
cmake -B build -G Ninja -DFIREFLY_BUILD_TESTS=ON -DFIREFLY_ENABLE_COVERAGE=ON
cmake --build build
./build/core/firefly_core_tests --gtest_filter="RoutingBenchmarkTest.*"
```

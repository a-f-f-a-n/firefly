#include "test_harness.hpp"

#include <gtest/gtest.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <iomanip>
#include <iostream>
#include <string>
#include <utility>
#include <vector>

namespace firefly::testing {
namespace {

struct BenchmarkMetrics {
  std::string algorithm;
  double delivery_pct = 0.0;
  double avg_hops = 0.0;
  size_t wire_packets = 0;
  uint64_t dupes_dropped = 0;
};

BenchmarkMetrics RunGridBenchmark(RoutingAlgorithm algorithm) {
  constexpr size_t kRows = 4;
  constexpr size_t kCols = 4;
  constexpr size_t kNumNodes = kRows * kCols;

  VirtualMesh mesh;
  std::vector<DeviceId> node_ids;
  node_ids.reserve(kNumNodes);

  for (size_t r = 0; r < kRows; ++r) {
    for (size_t c = 0; c < kCols; ++c) {
      NodeConfig cfg;
      cfg.routing_algorithm = algorithm;
      cfg.gossip_probability = 0.65;
      cfg.gossip_min_fanout = 1;
      cfg.spray_initial_copies = 12;
      cfg.routing_seed = 42;
      const std::string label = "N" + std::to_string(r) + "_" + std::to_string(c);
      auto& entry = mesh.AddNode(label, cfg);
      node_ids.push_back(entry.node->Id());
    }
  }

  auto index_of = [](size_t r, size_t c) { return r * kCols + c; };
  for (size_t r = 0; r < kRows; ++r) {
    for (size_t c = 0; c < kCols; ++c) {
      if (c + 1 < kCols) {
        mesh.Connect(node_ids[index_of(r, c)], node_ids[index_of(r, c + 1)], -55);
      }
      if (r + 1 < kRows) {
        mesh.Connect(node_ids[index_of(r, c)], node_ids[index_of(r + 1, c)], -55);
      }
    }
  }

  const std::vector<std::pair<size_t, size_t>> pairs = {
      {index_of(0, 0), index_of(3, 3)}, {index_of(3, 3), index_of(0, 0)},
      {index_of(0, 3), index_of(3, 0)}, {index_of(3, 0), index_of(0, 3)},
      {index_of(0, 1), index_of(3, 2)}, {index_of(3, 2), index_of(0, 1)},
      {index_of(1, 0), index_of(2, 3)}, {index_of(2, 3), index_of(1, 0)},
      {index_of(0, 0), index_of(2, 3)}, {index_of(0, 3), index_of(3, 1)},
      {index_of(3, 0), index_of(1, 3)}, {index_of(1, 0), index_of(3, 3)},
  };

  for (const auto& [src_idx, dst_idx] : pairs) {
    mesh.MutualTrust(node_ids[src_idx], node_ids[dst_idx]);
  }

  // Exchange beacons before measuring text traffic wire overhead.
  const size_t beacon_rounds = (algorithm == RoutingAlgorithm::ShortestPath) ? 6U : 2U;
  mesh.ExchangeBeacons(beacon_rounds);

  const size_t wire_start = mesh.wire_history.size();
  std::vector<std::pair<DeviceId, MessageId>> sent_messages;
  sent_messages.reserve(pairs.size());

  for (size_t i = 0; i < pairs.size(); ++i) {
    const auto& [src_idx, dst_idx] = pairs[i];
    const auto sent = mesh.Get(node_ids[src_idx])
                          .node->SendTextMessage(node_ids[dst_idx],
                                                 "grid-msg-" + std::to_string(i));
    EXPECT_TRUE(sent.ok());
    if (sent.ok()) {
      sent_messages.emplace_back(node_ids[dst_idx], *sent.value);
    }
    mesh.DeliverAll(5000);
  }

  size_t delivered = 0;
  uint64_t total_hops = 0;
  for (const auto& [dst_id, msg_id] : sent_messages) {
    const auto& received = mesh.Get(dst_id).sink.received;
    const auto it = std::find_if(received.begin(), received.end(),
                                 [&](const DeliveredMessage& m) { return m.message_id == msg_id; });
    if (it != received.end()) {
      ++delivered;
      total_hops += it->hop_count;
    }
  }

  uint64_t dupes_dropped = 0;
  for (const auto& id : node_ids) {
    dupes_dropped += mesh.Get(id).node->Stats().dropped_duplicate;
  }

  BenchmarkMetrics metrics;
  metrics.algorithm = std::string(ToString(algorithm));
  metrics.delivery_pct =
      100.0 * static_cast<double>(delivered) / static_cast<double>(pairs.size());
  metrics.avg_hops =
      (delivered > 0) ? static_cast<double>(total_hops) / static_cast<double>(delivered) : 0.0;
  metrics.wire_packets = mesh.wire_history.size() - wire_start;
  metrics.dupes_dropped = dupes_dropped;
  return metrics;
}

TEST(RoutingBenchmarkTest, CompareAllAlgorithmsOnGridMesh) {
  const auto flood = RunGridBenchmark(RoutingAlgorithm::ControlledFlooding);
  const auto gossip = RunGridBenchmark(RoutingAlgorithm::Gossip);
  const auto shortest = RunGridBenchmark(RoutingAlgorithm::ShortestPath);
  const auto spray = RunGridBenchmark(RoutingAlgorithm::SprayAndWait);
  const auto adaptive = RunGridBenchmark(RoutingAlgorithm::Adaptive);

  const std::vector<BenchmarkMetrics> results = {flood, gossip, shortest, spray, adaptive};

  std::cout << "\n"
            << std::left << std::setw(21) << "Algorithm" << " | " << std::right << std::setw(9)
            << "Delivery%" << " | " << std::setw(8) << "Avg Hops" << " | " << std::setw(9)
            << "Wire Pkts" << " | " << std::setw(13) << "Dupes Dropped" << "\n"
            << std::string(72, '-') << "\n";
  for (const auto& row : results) {
    std::cout << std::left << std::setw(21) << row.algorithm << " | " << std::right << std::fixed
              << std::setprecision(1) << std::setw(9) << row.delivery_pct << " | "
              << std::setprecision(2) << std::setw(8) << row.avg_hops << " | " << std::setw(9)
              << row.wire_packets << " | " << std::setw(13) << row.dupes_dropped << "\n";
  }
  std::cout << std::endl;

  EXPECT_GE(flood.delivery_pct, 95.0);
  EXPECT_GE(shortest.delivery_pct, 95.0);
  EXPECT_GE(adaptive.delivery_pct, 95.0);
  EXPECT_LT(shortest.wire_packets, flood.wire_packets);
  EXPECT_LT(spray.wire_packets, flood.wire_packets);
}

TEST(RoutingBenchmarkTest, SprayAndWaitDeliversAcrossDelayedDtnEncounters) {
  NodeConfig cfg;
  cfg.routing_algorithm = RoutingAlgorithm::SprayAndWait;
  cfg.spray_initial_copies = 4;

  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice", cfg);
  auto& carrier1 = mesh.AddNode("Carrier1", cfg);
  auto& carrier2 = mesh.AddNode("Carrier2", cfg);
  auto& extra_relay = mesh.AddNode("ExtraRelay", cfg);
  auto& david = mesh.AddNode("David", cfg);

  const auto a = alice.node->Id();
  const auto c1 = carrier1.node->Id();
  const auto c2 = carrier2.node->Id();
  const auto extra = extra_relay.node->Id();
  const auto d = david.node->Id();

  mesh.MutualTrust(a, d);

  // Spray to Carrier2 first (4 -> 2 each), then disconnect Carrier2 and spray to Carrier1
  // (2 -> 1 each) so Carrier1 deterministically enters Wait phase (L = 1).
  mesh.Connect(a, c2);
  const auto sent = alice.node->SendTextMessage(d, "Delayed DTN message");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();
  mesh.Disconnect(a, c2);

  mesh.Connect(a, c1);
  mesh.DeliverAll();
  mesh.Disconnect(a, c1);

  const auto c2_record = carrier2.storage.GetRelay(*sent.value);
  ASSERT_TRUE(c2_record.has_value());
  EXPECT_EQ(c2_record->remaining_copies, 2U);

  const auto c1_record = carrier1.storage.GetRelay(*sent.value);
  ASSERT_TRUE(c1_record.has_value());
  EXPECT_EQ(c1_record->remaining_copies, 1U);

  const auto alice_record = alice.storage.GetOutgoing(*sent.value);
  ASSERT_TRUE(alice_record.has_value());
  EXPECT_EQ(alice_record->remaining_copies, 1U);

  // While in Wait phase (L = 1), Carrier1 must NOT forward to an extra third relay.
  mesh.Connect(c1, extra);
  mesh.DeliverAll();
  EXPECT_TRUE(extra_relay.storage.ListRelay().empty());
  mesh.Disconnect(c1, extra);

  // Later, Carrier1 encounters David directly and delivers despite being in Wait phase.
  mesh.clock.AdvanceMs(60000);
  mesh.Connect(c1, d);
  mesh.DeliverAll();

  ASSERT_EQ(david.sink.received.size(), 1U);
  EXPECT_EQ(david.sink.received[0].text_body, "Delayed DTN message");
}

TEST(RoutingBenchmarkTest, AdaptivePrefersStrongReliablePathOverLossyWeakPath) {
  NodeConfig cfg;
  cfg.routing_algorithm = RoutingAlgorithm::Adaptive;

  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice", cfg);
  auto& weak_relay = mesh.AddNode("WeakRelay", cfg);
  auto& strong_relay = mesh.AddNode("StrongRelay", cfg);
  auto& david = mesh.AddNode("David", cfg);

  const auto a = alice.node->Id();
  const auto weak = weak_relay.node->Id();
  const auto strong = strong_relay.node->Id();
  const auto d = david.node->Id();

  mesh.MutualTrust(a, d);
  mesh.Connect(a, weak, -92);
  mesh.Connect(weak, d, -92);
  mesh.Connect(a, strong, -52);
  mesh.Connect(strong, d, -52);

  mesh.ExchangeBeacons(1);

  size_t weak_to_david_attempts = 0;
  mesh.should_drop = [&](const DeviceId& from, const DeviceId& to) {
    if (from == weak && to == d) {
      return (weak_to_david_attempts++ % 3U) != 0U;  // Drop 2 out of 3 packets.
    }
    return false;
  };

  // Warmup messages so ACKs return via StrongRelay and establish path preference.
  constexpr size_t kWarmupMessages = 3;
  for (size_t i = 0; i < kWarmupMessages; ++i) {
    const auto sent = alice.node->SendTextMessage(d, "warmup-" + std::to_string(i));
    ASSERT_TRUE(sent.ok());
    mesh.DeliverAll();
  }
  ASSERT_EQ(david.sink.received.size(), kWarmupMessages);

  const uint64_t strong_before = strong_relay.node->Stats().messages_relayed;
  const uint64_t weak_before = weak_relay.node->Stats().messages_relayed;

  constexpr size_t kMeasuredMessages = 6;
  for (size_t i = 0; i < kMeasuredMessages; ++i) {
    const auto sent = alice.node->SendTextMessage(d, "measured-" + std::to_string(i));
    ASSERT_TRUE(sent.ok());
    mesh.DeliverAll();
  }

  EXPECT_EQ(david.sink.received.size(), kWarmupMessages + kMeasuredMessages);
  const uint64_t strong_relayed = strong_relay.node->Stats().messages_relayed - strong_before;
  const uint64_t weak_relayed = weak_relay.node->Stats().messages_relayed - weak_before;
  EXPECT_GT(strong_relayed, weak_relayed);
}

TEST(RoutingBenchmarkTest, RuntimeStrategySwitchPreservesConnectivity) {
  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice");
  auto& bob = mesh.AddNode("Bob");
  auto& charlie = mesh.AddNode("Charlie");

  const auto a = alice.node->Id();
  const auto b = bob.node->Id();
  const auto c = charlie.node->Id();

  mesh.MutualTrust(a, c);
  mesh.Connect(a, b);
  mesh.Connect(b, c);

  // Mode 1: ControlledFlooding (default).
  EXPECT_EQ(alice.node->RoutingStrategyName(), "controlled_flooding");
  EXPECT_EQ(bob.node->RoutingStrategyName(), "controlled_flooding");
  EXPECT_EQ(charlie.node->RoutingStrategyName(), "controlled_flooding");

  const auto msg1 = alice.node->SendTextMessage(c, "via-flooding");
  ASSERT_TRUE(msg1.ok());
  mesh.DeliverAll();
  ASSERT_EQ(charlie.sink.received.size(), 1U);
  EXPECT_EQ(charlie.sink.received[0].text_body, "via-flooding");
  EXPECT_EQ(alice.node->GetMessageState(*msg1.value), MessageState::Delivered);

  // Mode 2: ShortestPath.
  auto switch_all = [&](RoutingAlgorithm algorithm) {
    for (const auto& id : {a, b, c}) {
      NodeConfig updated = mesh.Get(id).node->Config();
      updated.routing_algorithm = algorithm;
      mesh.Get(id).node->UpdateConfig(updated);
    }
  };

  switch_all(RoutingAlgorithm::ShortestPath);
  EXPECT_EQ(alice.node->RoutingStrategyName(), "shortest_path");
  EXPECT_EQ(bob.node->RoutingStrategyName(), "shortest_path");
  EXPECT_EQ(charlie.node->RoutingStrategyName(), "shortest_path");

  mesh.ExchangeBeacons(3);
  const auto msg2 = alice.node->SendTextMessage(c, "via-shortest-path");
  ASSERT_TRUE(msg2.ok());
  mesh.DeliverAll();
  ASSERT_EQ(charlie.sink.received.size(), 2U);
  EXPECT_EQ(charlie.sink.received[1].text_body, "via-shortest-path");
  EXPECT_EQ(alice.node->GetMessageState(*msg2.value), MessageState::Delivered);

  // Mode 3: Adaptive.
  switch_all(RoutingAlgorithm::Adaptive);
  EXPECT_EQ(alice.node->RoutingStrategyName(), "adaptive");
  EXPECT_EQ(bob.node->RoutingStrategyName(), "adaptive");
  EXPECT_EQ(charlie.node->RoutingStrategyName(), "adaptive");

  const auto msg3 = alice.node->SendTextMessage(c, "via-adaptive");
  ASSERT_TRUE(msg3.ok());
  mesh.DeliverAll();
  ASSERT_EQ(charlie.sink.received.size(), 3U);
  EXPECT_EQ(charlie.sink.received[2].text_body, "via-adaptive");
  EXPECT_EQ(alice.node->GetMessageState(*msg3.value), MessageState::Delivered);
}

}  // namespace
}  // namespace firefly::testing

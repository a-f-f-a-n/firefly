#include "firefly/routing_strategy.hpp"

#include <gtest/gtest.h>

#include <algorithm>
#include <cstddef>
#include <set>
#include <string>
#include <vector>

namespace firefly {
namespace {

TEST(RoutingTest, DirectDeliveryFastPathIgnoresRelayDisabledOnRecipient) {
  ControlledFloodingStrategy strategy;
  EXPECT_EQ(strategy.Name(), "controlled_flooding");

  std::vector<PeerInfo> peers = {
      {"bob", "Bob", -50, true, true, 1000},
      {"david", "David", -60, true, /*relay_enabled=*/false, 1000},
  };

  RoutingRequest req;
  req.local_device_id = "alice";
  req.sender_id = "alice";
  req.recipient_id = "david";
  req.hop_count = 0;
  req.max_hops = 8;

  const auto next = strategy.SelectNextHops(req, peers);
  ASSERT_EQ(next.size(), 1U);
  EXPECT_EQ(next[0], "david");

  // Already forwarded to direct recipient -> empty.
  std::set<DeviceId> forwarded = {"david"};
  req.already_forwarded = &forwarded;
  EXPECT_TRUE(strategy.SelectNextHops(req, peers).empty());
}

TEST(RoutingTest, FloodingExcludesSelfSenderPrevHopForwardedDisconnectedAndNonRelay) {
  ControlledFloodingStrategy strategy;

  std::vector<PeerInfo> peers = {
      {"local", "Local", -40, true, true, 1000},
      {"sender", "Sender", -40, true, true, 1000},
      {"prev", "Prev", -40, true, true, 1000},
      {"already", "Already", -40, true, true, 1000},
      {"offline", "Offline", -40, false, true, 1000},
      {"no_relay", "NoRelay", -40, true, false, 1000},
      {"eligible_1", "E1", -55, true, true, 1000},
      {"eligible_2", "E2", -65, true, true, 1000},
  };

  std::set<DeviceId> forwarded = {"already"};
  RoutingRequest req;
  req.local_device_id = "local";
  req.sender_id = "sender";
  req.recipient_id = "distant_target";
  req.previous_hop_id = "prev";
  req.hop_count = 2;
  req.max_hops = 8;
  req.already_forwarded = &forwarded;

  const auto next = strategy.SelectNextHops(req, peers);
  ASSERT_EQ(next.size(), 2U);
  EXPECT_NE(std::find(next.begin(), next.end(), "eligible_1"), next.end());
  EXPECT_NE(std::find(next.begin(), next.end(), "eligible_2"), next.end());
}

TEST(RoutingTest, StopsForwardingAtMaxHopsWhenRecipientNotDirect) {
  ControlledFloodingStrategy strategy;
  std::vector<PeerInfo> peers = {{"next", "Next", -50, true, true, 1000}};

  RoutingRequest req;
  req.local_device_id = "local";
  req.sender_id = "alice";
  req.recipient_id = "distant";
  req.hop_count = 3;
  req.max_hops = 3;

  EXPECT_TRUE(strategy.SelectNextHops(req, peers).empty());
}

TEST(RoutingTest, RoutingAlgorithmToStringAndFactory) {
  EXPECT_EQ(ToString(RoutingAlgorithm::ControlledFlooding), "controlled_flooding");
  EXPECT_EQ(ToString(RoutingAlgorithm::Gossip), "gossip");
  EXPECT_EQ(ToString(RoutingAlgorithm::ShortestPath), "shortest_path");
  EXPECT_EQ(ToString(RoutingAlgorithm::SprayAndWait), "spray_and_wait");
  EXPECT_EQ(ToString(RoutingAlgorithm::Adaptive), "adaptive");

  const std::vector<RoutingAlgorithm> all_algorithms = {
      RoutingAlgorithm::ControlledFlooding, RoutingAlgorithm::Gossip,
      RoutingAlgorithm::ShortestPath,       RoutingAlgorithm::SprayAndWait,
      RoutingAlgorithm::Adaptive,
  };

  NodeConfig cfg;
  for (const auto algo : all_algorithms) {
    cfg.routing_algorithm = algo;
    auto strategy = CreateRoutingStrategy(algo, cfg);
    ASSERT_NE(strategy, nullptr);
    EXPECT_EQ(strategy->Name(), ToString(algo));
    EXPECT_EQ(strategy->UsesCopyBudget(), algo == RoutingAlgorithm::SprayAndWait);
  }
}

TEST(RoutingTest, GossipDirectDeliveryFastPathAndExclusions) {
  GossipRoutingStrategy strategy(/*probability=*/0.0, /*min_fanout=*/2, /*seed=*/7);
  EXPECT_EQ(strategy.Name(), "gossip");

  std::vector<PeerInfo> peers = {
      {"local", "Local", -40, true, true, 1000},
      {"sender", "Sender", -40, true, true, 1000},
      {"prev", "Prev", -40, true, true, 1000},
      {"already", "Already", -40, true, true, 1000},
      {"offline", "Offline", -40, false, true, 1000},
      {"no_relay", "NoRelay", -40, true, false, 1000},
      {"david", "David", -65, true, /*relay_enabled=*/false, 1000},
  };

  RoutingRequest direct_req;
  direct_req.local_device_id = "local";
  direct_req.sender_id = "sender";
  direct_req.recipient_id = "david";
  direct_req.hop_count = 0;
  direct_req.max_hops = 8;
  direct_req.message_id = "direct-msg-1";

  const auto direct_next = strategy.SelectNextHops(direct_req, peers);
  ASSERT_EQ(direct_next.size(), 1U);
  EXPECT_EQ(direct_next[0], "david");

  std::set<DeviceId> forwarded_to_david = {"david"};
  direct_req.already_forwarded = &forwarded_to_david;
  EXPECT_TRUE(strategy.SelectNextHops(direct_req, peers).empty());
}

TEST(RoutingTest, GossipReducesFanoutRespectsMinFanoutAndIsDeterministic) {
  std::vector<PeerInfo> peers = {
      {"p0", "P0", -50, true, true, 1000}, {"p1", "P1", -52, true, true, 1000},
      {"p2", "P2", -54, true, true, 1000}, {"p3", "P3", -56, true, true, 1000},
      {"p4", "P4", -58, true, true, 1000}, {"p5", "P5", -60, true, true, 1000},
      {"p6", "P6", -62, true, true, 1000}, {"p7", "P7", -64, true, true, 1000},
  };

  GossipRoutingStrategy gossip_a(/*probability=*/0.5, /*min_fanout=*/1, /*seed=*/42);
  GossipRoutingStrategy gossip_b(/*probability=*/0.5, /*min_fanout=*/1, /*seed=*/42);

  size_t total_selected = 0;
  constexpr size_t kNumMessages = 200;
  for (size_t i = 0; i < kNumMessages; ++i) {
    RoutingRequest req;
    req.local_device_id = "alice";
    req.sender_id = "alice";
    req.recipient_id = "distant";
    req.hop_count = 0;
    req.max_hops = 8;
    req.message_id = "msg-" + std::to_string(i);

    const auto next_a = gossip_a.SelectNextHops(req, peers);
    const auto next_b = gossip_b.SelectNextHops(req, peers);
    EXPECT_EQ(next_a, next_b);
    EXPECT_GE(next_a.size(), 1U);
    EXPECT_LE(next_a.size(), peers.size());
    total_selected += next_a.size();
  }

  const double avg_fanout =
      static_cast<double>(total_selected) / static_cast<double>(kNumMessages);
  EXPECT_GT(avg_fanout, 2.0);
  EXPECT_LT(avg_fanout, 6.5);

  // Even with probability 0.0, min_fanout guarantees at least min_fanout peers when available.
  GossipRoutingStrategy min_only(/*probability=*/0.0, /*min_fanout=*/2, /*seed=*/99);
  RoutingRequest req;
  req.local_device_id = "alice";
  req.sender_id = "alice";
  req.recipient_id = "distant";
  req.hop_count = 0;
  req.max_hops = 8;
  req.message_id = "min-fanout-msg";
  EXPECT_EQ(min_only.SelectNextHops(req, peers).size(), 2U);

  std::vector<PeerInfo> single_peer = {{"only", "Only", -55, true, true, 1000}};
  EXPECT_EQ(min_only.SelectNextHops(req, single_peer).size(), 1U);
}

TEST(RoutingTest, ShortestPathLearnsInvalidatesAndFallsBack) {
  ShortestPathStrategy strategy(/*max_hops=*/8);
  EXPECT_EQ(strategy.Name(), "shortest_path");

  const PeerInfo relay_a{"relay_a", "RelayA", -50, true, true, 100};
  const PeerInfo relay_b{"relay_b", "RelayB", -55, true, true, 100};
  const PeerInfo relay_c{"relay_c", "RelayC", -60, true, true, 100};
  strategy.OnPeerConnected(relay_a);
  strategy.OnPeerConnected(relay_b);
  strategy.OnPeerConnected(relay_c);

  const std::vector<PeerInfo> peers = {relay_a, relay_b, relay_c};

  // Learn route via route hints: relay_b offers strictly fewer hops than relay_a.
  strategy.OnRouteHintsReceived("relay_a", {{"dest", 4}}, 100);
  strategy.OnRouteHintsReceived("relay_b", {{"dest", 2}}, 100);

  RoutingRequest req;
  req.local_device_id = "alice";
  req.sender_id = "alice";
  req.recipient_id = "dest";
  req.hop_count = 0;
  req.max_hops = 8;
  req.now_ms = 100;

  const auto via_hint = strategy.SelectNextHops(req, peers);
  ASSERT_EQ(via_hint.size(), 1U);
  EXPECT_EQ(via_hint[0], "relay_b");

  // Observing a packet from dest arriving via relay_c with hop_count 0 beats relay_b.
  strategy.OnPacketObserved("relay_c", "dest", 0, 200);
  const auto via_observed = strategy.SelectNextHops(req, peers);
  ASSERT_EQ(via_observed.size(), 1U);
  EXPECT_EQ(via_observed[0], "relay_c");

  // Disconnecting relay_c invalidates the route and triggers fallback flooding across remaining
  // relay peers.
  strategy.OnPeerDisconnected("relay_c");
  const std::vector<PeerInfo> remaining_peers = {relay_a, relay_b};
  const auto fallback = strategy.SelectNextHops(req, remaining_peers);
  ASSERT_EQ(fallback.size(), 2U);
  EXPECT_NE(std::find(fallback.begin(), fallback.end(), "relay_a"), fallback.end());
  EXPECT_NE(std::find(fallback.begin(), fallback.end(), "relay_b"), fallback.end());

  const auto exported_after_disconnect = strategy.ExportRouteHints(64);
  EXPECT_EQ(std::find_if(exported_after_disconnect.begin(), exported_after_disconnect.end(),
                         [](const RouteHintEntry& e) { return e.destination_id == "dest"; }),
            exported_after_disconnect.end());
}

TEST(RoutingTest, ShortestPathExportRouteHintsOrderingAndCap) {
  ShortestPathStrategy strategy(/*max_hops=*/8);
  strategy.OnRouteHintsReceived("relay",
                                {
                                    {"d_far", 5},
                                    {"d_mid", 2},
                                    {"d_near", 1},
                                    {"d_max", 6},
                                },
                                1000);

  const auto all_hints = strategy.ExportRouteHints(64);
  ASSERT_EQ(all_hints.size(), 5U);
  for (size_t i = 1; i < all_hints.size(); ++i) {
    EXPECT_LE(all_hints[i - 1].hop_count, all_hints[i].hop_count);
  }
  EXPECT_EQ(all_hints[0].destination_id, "relay");
  EXPECT_EQ(all_hints[0].hop_count, 1U);
  EXPECT_EQ(all_hints[1].destination_id, "d_near");
  EXPECT_EQ(all_hints[1].hop_count, 2U);
  EXPECT_EQ(all_hints[2].destination_id, "d_mid");
  EXPECT_EQ(all_hints[2].hop_count, 3U);
  EXPECT_EQ(all_hints[3].destination_id, "d_far");
  EXPECT_EQ(all_hints[3].hop_count, 6U);
  EXPECT_EQ(all_hints[4].destination_id, "d_max");
  EXPECT_EQ(all_hints[4].hop_count, 7U);

  const auto capped = strategy.ExportRouteHints(2);
  ASSERT_EQ(capped.size(), 2U);
  EXPECT_EQ(capped[0].destination_id, "relay");
  EXPECT_EQ(capped[1].destination_id, "d_near");

  EXPECT_TRUE(strategy.ExportRouteHints(0).empty());
}

TEST(RoutingTest, SprayAndWaitBinaryHalvingAndWaitPhase) {
  SprayAndWaitStrategy strategy(/*initial_copies=*/6);
  EXPECT_EQ(strategy.Name(), "spray_and_wait");
  EXPECT_TRUE(strategy.UsesCopyBudget());

  std::vector<PeerInfo> one_relay = {{"relay1", "R1", -55, true, true, 1000}};

  // L = 6 -> assigns 3 copies to relay1 and retains 3 copies.
  RoutingRequest req;
  req.local_device_id = "alice";
  req.sender_id = "alice";
  req.recipient_id = "david";
  req.hop_count = 0;
  req.max_hops = 8;
  req.remaining_copies = 6;

  const auto first_split = strategy.DecideNextHops(req, one_relay);
  ASSERT_EQ(first_split.hops.size(), 1U);
  EXPECT_EQ(first_split.hops[0].peer_id, "relay1");
  EXPECT_EQ(first_split.hops[0].assigned_copies, 3U);
  EXPECT_EQ(first_split.remaining_copies_after, 3U);

  // L = 2 -> assigns 1 copy to relay2 and enters Wait phase with 1 copy remaining.
  std::vector<PeerInfo> second_relay = {{"relay2", "R2", -55, true, true, 1000}};
  req.remaining_copies = 2;
  const auto second_split = strategy.DecideNextHops(req, second_relay);
  ASSERT_EQ(second_split.hops.size(), 1U);
  EXPECT_EQ(second_split.hops[0].peer_id, "relay2");
  EXPECT_EQ(second_split.hops[0].assigned_copies, 1U);
  EXPECT_EQ(second_split.remaining_copies_after, 1U);

  // Wait phase (L = 1) stops forwarding to non-recipient relays.
  std::vector<PeerInfo> third_relay = {{"relay3", "R3", -55, true, true, 1000}};
  req.remaining_copies = 1;
  const auto wait_relay = strategy.DecideNextHops(req, third_relay);
  EXPECT_TRUE(wait_relay.hops.empty());
  EXPECT_EQ(wait_relay.remaining_copies_after, 1U);
  EXPECT_TRUE(strategy.SelectNextHops(req, third_relay).empty());

  // Wait phase (L = 1) delivers immediately when the direct recipient connects (even with
  // relay_enabled = false).
  std::vector<PeerInfo> direct_peers = {
      {"relay3", "R3", -50, true, true, 1000},
      {"david", "David", -70, true, /*relay_enabled=*/false, 1000},
  };
  const auto wait_direct = strategy.DecideNextHops(req, direct_peers);
  ASSERT_EQ(wait_direct.hops.size(), 1U);
  EXPECT_EQ(wait_direct.hops[0].peer_id, "david");
}

TEST(RoutingTest, AdaptivePrefersReliableStrongPeerDirectPathAndWidensWhenLowConfidence) {
  AdaptiveRoutingStrategy strategy;
  EXPECT_EQ(strategy.Name(), "adaptive");

  const PeerInfo strong{"strong", "Strong", -48, true, true, 1000};
  const PeerInfo weak{"weak", "Weak", -92, true, true, 1000};
  const PeerInfo medium{"medium", "Medium", -78, true, true, 1000};

  strategy.OnPeerConnected(strong);
  strategy.OnPeerConnected(medium);
  for (int i = 0; i < 3; ++i) {
    strategy.OnPeerConnected(weak);
    strategy.OnPeerDisconnected("weak");
  }
  strategy.OnPeerConnected(weak);

  for (int i = 0; i < 5; ++i) {
    strategy.OnPacketObserved("strong", "dest", 1, 1100 + i);
  }
  for (int i = 0; i < 3; ++i) {
    strategy.OnDeliveryReceipt("ack-" + std::to_string(i), "strong", 1);
  }

  RoutingRequest req;
  req.local_device_id = "alice";
  req.sender_id = "alice";
  req.recipient_id = "dest";
  req.hop_count = 0;
  req.max_hops = 8;

  const std::vector<PeerInfo> peers = {weak, medium, strong};
  const auto selected = strategy.SelectNextHops(req, peers);
  ASSERT_FALSE(selected.empty());
  EXPECT_EQ(selected[0], "strong");
  EXPECT_EQ(std::find(selected.begin(), selected.end(), "weak"), selected.end());
  EXPECT_LT(selected.size(), peers.size());

  // Direct-delivery fast path ignores relay_enabled = false and low RSSI.
  std::vector<PeerInfo> direct_peers = {
      strong,
      {"dest", "Dest", -95, true, /*relay_enabled=*/false, 1000},
  };
  const auto direct = strategy.SelectNextHops(req, direct_peers);
  ASSERT_EQ(direct.size(), 1U);
  EXPECT_EQ(direct[0], "dest");

  std::set<DeviceId> forwarded = {"dest"};
  req.already_forwarded = &forwarded;
  EXPECT_TRUE(strategy.SelectNextHops(req, direct_peers).empty());
  req.already_forwarded = nullptr;

  // Fresh strategy with weak RSSI and no history widens fanout.
  AdaptiveRoutingStrategy cold_strategy;
  const std::vector<PeerInfo> low_peers = {
      {"l1", "L1", -90, true, true, 1000},
      {"l2", "L2", -92, true, true, 1000},
      {"l3", "L3", -94, true, true, 1000},
      {"l4", "L4", -95, true, true, 1000},
  };
  for (const auto& peer : low_peers) {
    cold_strategy.OnPeerConnected(peer);
  }
  const auto widened = cold_strategy.SelectNextHops(req, low_peers);
  EXPECT_GE(widened.size(), 2U);
  EXPECT_GT(widened.size(), selected.size());
}

}  // namespace
}  // namespace firefly

#include "firefly/routing_strategy.hpp"

#include <gtest/gtest.h>

#include <algorithm>
#include <set>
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

}  // namespace
}  // namespace firefly

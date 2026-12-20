#pragma once

#include <cstdint>
#include <map>
#include <memory>
#include <set>
#include <string_view>
#include <vector>

#include "firefly/types.hpp"

namespace firefly {

struct RouteHintEntry {
  DeviceId destination_id;
  uint32_t hop_count = 0;
};

struct NextHopAction {
  DeviceId peer_id;
  uint32_t assigned_copies = 0;
};

struct RoutingDecision {
  std::vector<NextHopAction> hops;
  uint32_t remaining_copies_after = 0;
};

struct RoutingRequest {
  DeviceId local_device_id;
  DeviceId sender_id;
  DeviceId recipient_id;
  DeviceId previous_hop_id;
  uint32_t hop_count = 0;
  uint32_t max_hops = 8;
  const std::set<DeviceId>* already_forwarded = nullptr;
  MessageId message_id;
  uint32_t remaining_copies = 0;
  int64_t now_ms = 0;
};

class IRoutingStrategy {
 public:
  virtual ~IRoutingStrategy() = default;

  virtual std::string_view Name() const = 0;

  virtual std::vector<DeviceId> SelectNextHops(
      const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const = 0;

  virtual RoutingDecision DecideNextHops(const RoutingRequest& request,
                                         const std::vector<PeerInfo>& connected_peers) const {
    RoutingDecision decision;
    for (const auto& peer_id : SelectNextHops(request, connected_peers)) {
      decision.hops.push_back(NextHopAction{peer_id, 0});
    }
    decision.remaining_copies_after = request.remaining_copies;
    return decision;
  }

  virtual void OnPeerConnected(const PeerInfo&) {}
  virtual void OnPeerDisconnected(const DeviceId&) {}
  virtual void OnDeliveryReceipt(const MessageId&, const DeviceId&, uint32_t) {}
  virtual void OnPacketObserved(const DeviceId&, const DeviceId&, uint32_t, int64_t) {}
  virtual void OnRouteHintsReceived(const DeviceId&, const std::vector<RouteHintEntry>&, int64_t) {}
  virtual std::vector<RouteHintEntry> ExportRouteHints(size_t max_entries = 64) const {
    (void)max_entries;
    return {};
  }
  virtual bool UsesCopyBudget() const { return false; }
};

class ControlledFloodingStrategy final : public IRoutingStrategy {
 public:
  std::string_view Name() const override { return "controlled_flooding"; }

  std::vector<DeviceId> SelectNextHops(
      const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const override;
};

class GossipRoutingStrategy final : public IRoutingStrategy {
 public:
  explicit GossipRoutingStrategy(double probability = 0.65, uint32_t min_fanout = 1,
                                 uint64_t seed = 0);

  std::string_view Name() const override { return "gossip"; }

  std::vector<DeviceId> SelectNextHops(
      const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const override;

 private:
  double probability_;
  uint32_t min_fanout_;
  uint64_t seed_;
};

class ShortestPathStrategy final : public IRoutingStrategy {
 public:
  explicit ShortestPathStrategy(uint32_t max_hops = 8);

  std::string_view Name() const override { return "shortest_path"; }

  std::vector<DeviceId> SelectNextHops(
      const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const override;

  void OnPeerConnected(const PeerInfo& peer) override;
  void OnPeerDisconnected(const DeviceId& peer_id) override;
  void OnPacketObserved(const DeviceId& from_peer_id, const DeviceId& origin_sender_id,
                        uint32_t observed_hop_count, int64_t now_ms) override;
  void OnRouteHintsReceived(const DeviceId& from_peer_id,
                            const std::vector<RouteHintEntry>& hints, int64_t now_ms) override;
  std::vector<RouteHintEntry> ExportRouteHints(size_t max_entries = 64) const override;

 private:
  struct RouteEntry {
    DeviceId next_hop;
    uint32_t hop_count = 0;
    int64_t last_updated_ms = 0;
  };

  void UpdateRoute(const DeviceId& destination, const DeviceId& next_hop, uint32_t hop_count,
                   int64_t now_ms);

  uint32_t max_hops_;
  std::map<DeviceId, RouteEntry> routes_;
};

class SprayAndWaitStrategy final : public IRoutingStrategy {
 public:
  explicit SprayAndWaitStrategy(uint32_t initial_copies = 6);

  std::string_view Name() const override { return "spray_and_wait"; }
  bool UsesCopyBudget() const override { return true; }

  std::vector<DeviceId> SelectNextHops(
      const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const override;

  RoutingDecision DecideNextHops(const RoutingRequest& request,
                                 const std::vector<PeerInfo>& connected_peers) const override;

 private:
  uint32_t initial_copies_;
};

class AdaptiveRoutingStrategy final : public IRoutingStrategy {
 public:
  AdaptiveRoutingStrategy() = default;

  std::string_view Name() const override { return "adaptive"; }

  std::vector<DeviceId> SelectNextHops(
      const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const override;

  void OnPeerConnected(const PeerInfo& peer) override;
  void OnPeerDisconnected(const DeviceId& peer_id) override;
  void OnPacketObserved(const DeviceId& from_peer_id, const DeviceId& origin_sender_id,
                        uint32_t observed_hop_count, int64_t now_ms) override;
  void OnDeliveryReceipt(const MessageId& message_id, const DeviceId& from_device_id,
                         uint32_t observed_hop_count) override;

 private:
  struct PeerMetrics {
    int rssi_dbm = -80;
    uint32_t connect_count = 0;
    uint32_t disconnect_count = 0;
    uint32_t observed_packets = 0;
    uint32_t delivery_acks = 0;
    std::map<DeviceId, double> destination_affinity;
  };

  double ScorePeer(const PeerInfo& peer, const DeviceId& destination_id,
                   double* out_affinity) const;

  std::map<DeviceId, PeerMetrics> metrics_;
};

std::unique_ptr<IRoutingStrategy> CreateRoutingStrategy(RoutingAlgorithm algorithm,
                                                        const NodeConfig& config);

}  // namespace firefly

#pragma once

#include <cstdint>
#include <set>
#include <string_view>
#include <vector>

#include "firefly/types.hpp"

namespace firefly {

struct RoutingRequest {
  DeviceId local_device_id;
  DeviceId sender_id;
  DeviceId recipient_id;
  DeviceId previous_hop_id;
  uint32_t hop_count = 0;
  uint32_t max_hops = 8;
  const std::set<DeviceId>* already_forwarded = nullptr;
};

class IRoutingStrategy {
 public:
  virtual ~IRoutingStrategy() = default;

  virtual std::string_view Name() const = 0;

  virtual std::vector<DeviceId> SelectNextHops(
      const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const = 0;

  virtual void OnPeerConnected(const PeerInfo&) {}
  virtual void OnPeerDisconnected(const DeviceId&) {}
  virtual void OnDeliveryReceipt(const MessageId&, const DeviceId&, uint32_t) {}
};

class ControlledFloodingStrategy final : public IRoutingStrategy {
 public:
  std::string_view Name() const override { return "controlled_flooding"; }

  std::vector<DeviceId> SelectNextHops(
      const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const override;
};

}  // namespace firefly

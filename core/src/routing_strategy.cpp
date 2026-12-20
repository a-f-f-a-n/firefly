#include "firefly/routing_strategy.hpp"

namespace firefly {

namespace {

bool AlreadyForwardedTo(const RoutingRequest& request, const DeviceId& peer_id) {
  return request.already_forwarded != nullptr &&
         request.already_forwarded->find(peer_id) != request.already_forwarded->end();
}

}  // namespace

std::vector<DeviceId> ControlledFloodingStrategy::SelectNextHops(
    const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const {
  // Direct-delivery fast path: deliver straight to the recipient even if it has relay disabled.
  for (const auto& peer : connected_peers) {
    if (peer.connected && peer.device_id == request.recipient_id) {
      if (!AlreadyForwardedTo(request, peer.device_id)) {
        return {peer.device_id};
      }
      return {};
    }
  }

  if (request.hop_count >= request.max_hops) {
    return {};
  }

  std::vector<DeviceId> next_hops;
  for (const auto& peer : connected_peers) {
    if (!peer.connected || !peer.relay_enabled) {
      continue;
    }
    if (peer.device_id == request.local_device_id || peer.device_id == request.sender_id ||
        peer.device_id == request.previous_hop_id) {
      continue;
    }
    if (AlreadyForwardedTo(request, peer.device_id)) {
      continue;
    }
    next_hops.push_back(peer.device_id);
  }
  return next_hops;
}

}  // namespace firefly

#include "firefly/routing_strategy.hpp"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <string_view>
#include <vector>

namespace firefly {

namespace {

enum class DirectDeliveryStatus {
  NotConnected,
  AlreadyForwarded,
  Available,
};

bool AlreadyForwardedTo(const RoutingRequest& request, const DeviceId& peer_id) {
  return request.already_forwarded != nullptr &&
         request.already_forwarded->find(peer_id) != request.already_forwarded->end();
}

DirectDeliveryStatus CheckDirectDelivery(const RoutingRequest& request,
                                         const std::vector<PeerInfo>& connected_peers) {
  for (const auto& peer : connected_peers) {
    if (peer.connected && peer.device_id == request.recipient_id) {
      return AlreadyForwardedTo(request, peer.device_id) ? DirectDeliveryStatus::AlreadyForwarded
                                                         : DirectDeliveryStatus::Available;
    }
  }
  return DirectDeliveryStatus::NotConnected;
}

bool IsEligibleRelayPeer(const RoutingRequest& request, const PeerInfo& peer) {
  if (!peer.connected || !peer.relay_enabled) {
    return false;
  }
  if (peer.device_id == request.local_device_id || peer.device_id == request.sender_id ||
      peer.device_id == request.previous_hop_id) {
    return false;
  }
  return !AlreadyForwardedTo(request, peer.device_id);
}

std::vector<const PeerInfo*> GatherEligiblePeers(const RoutingRequest& request,
                                                 const std::vector<PeerInfo>& connected_peers) {
  std::vector<const PeerInfo*> eligible;
  for (const auto& peer : connected_peers) {
    if (IsEligibleRelayPeer(request, peer)) {
      eligible.push_back(&peer);
    }
  }
  return eligible;
}

void Fnv1aUpdateBytes(uint64_t& hash, const void* data, size_t len) {
  constexpr uint64_t kFnvPrime = 1099511628211ULL;
  const auto* bytes = static_cast<const uint8_t*>(data);
  for (size_t i = 0; i < len; ++i) {
    hash ^= static_cast<uint64_t>(bytes[i]);
    hash *= kFnvPrime;
  }
}

void Fnv1aUpdateU64(uint64_t& hash, uint64_t value) {
  uint8_t bytes[8];
  for (size_t i = 0; i < 8; ++i) {
    bytes[i] = static_cast<uint8_t>((value >> (i * 8U)) & 0xFFU);
  }
  Fnv1aUpdateBytes(hash, bytes, sizeof(bytes));
}

void Fnv1aUpdateString(uint64_t& hash, std::string_view value) {
  Fnv1aUpdateU64(hash, static_cast<uint64_t>(value.size()));
  Fnv1aUpdateBytes(hash, value.data(), value.size());
}

uint64_t SplitMix64(uint64_t x) {
  x += 0x9e3779b97f4a7c15ULL;
  x = (x ^ (x >> 30U)) * 0xbf58476d1ce4e5b9ULL;
  x = (x ^ (x >> 27U)) * 0x94d049bb133111ebULL;
  return x ^ (x >> 31U);
}

double ComputeGossipUnit(uint64_t seed, const MessageId& message_id,
                         const DeviceId& local_device_id, const DeviceId& peer_id) {
  uint64_t hash = 14695981039346656037ULL;  // FNV-1a 64-bit offset basis.
  Fnv1aUpdateU64(hash, seed);
  Fnv1aUpdateString(hash, message_id);
  Fnv1aUpdateString(hash, local_device_id);
  Fnv1aUpdateString(hash, peer_id);
  const uint64_t mixed = SplitMix64(hash);
  // Normalize the top 53 bits uniformly into [0.0, 1.0).
  return static_cast<double>(mixed >> 11U) * (1.0 / static_cast<double>(1ULL << 53U));
}

}  // namespace

std::vector<DeviceId> ControlledFloodingStrategy::SelectNextHops(
    const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const {
  // Direct-delivery fast path: deliver straight to the recipient even if it has relay disabled.
  const DirectDeliveryStatus direct = CheckDirectDelivery(request, connected_peers);
  if (direct == DirectDeliveryStatus::Available) {
    return {request.recipient_id};
  }
  if (direct == DirectDeliveryStatus::AlreadyForwarded) {
    return {};
  }

  if (request.hop_count >= request.max_hops) {
    return {};
  }

  std::vector<DeviceId> next_hops;
  for (const PeerInfo* peer : GatherEligiblePeers(request, connected_peers)) {
    next_hops.push_back(peer->device_id);
  }
  return next_hops;
}

GossipRoutingStrategy::GossipRoutingStrategy(double probability, uint32_t min_fanout, uint64_t seed)
    : probability_(std::isnan(probability) ? 0.0 : std::clamp(probability, 0.0, 1.0)),
      min_fanout_(min_fanout),
      seed_(seed) {}

std::vector<DeviceId> GossipRoutingStrategy::SelectNextHops(
    const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const {
  const DirectDeliveryStatus direct = CheckDirectDelivery(request, connected_peers);
  if (direct == DirectDeliveryStatus::Available) {
    return {request.recipient_id};
  }
  if (direct == DirectDeliveryStatus::AlreadyForwarded) {
    return {};
  }

  if (request.hop_count >= request.max_hops) {
    return {};
  }

  const auto eligible = GatherEligiblePeers(request, connected_peers);
  if (eligible.empty()) {
    return {};
  }

  struct Candidate {
    DeviceId device_id;
    double unit = 0.0;
  };

  std::vector<DeviceId> selected;
  std::vector<Candidate> unselected;
  selected.reserve(eligible.size());
  unselected.reserve(eligible.size());

  for (const PeerInfo* peer : eligible) {
    const double u =
        ComputeGossipUnit(seed_, request.message_id, request.local_device_id, peer->device_id);
    if (u < probability_) {
      selected.push_back(peer->device_id);
    } else {
      unselected.push_back(Candidate{peer->device_id, u});
    }
  }

  const size_t target_min = std::min<size_t>(min_fanout_, eligible.size());
  if (selected.size() < target_min) {
    std::sort(unselected.begin(), unselected.end(), [](const Candidate& a, const Candidate& b) {
      if (a.unit != b.unit) {
        return a.unit < b.unit;
      }
      return a.device_id < b.device_id;
    });
    const size_t needed = target_min - selected.size();
    for (size_t i = 0; i < needed && i < unselected.size(); ++i) {
      selected.push_back(unselected[i].device_id);
    }
  }

  return selected;
}

ShortestPathStrategy::ShortestPathStrategy(uint32_t max_hops) : max_hops_(max_hops) {}

std::vector<DeviceId> ShortestPathStrategy::SelectNextHops(
    const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const {
  const DirectDeliveryStatus direct = CheckDirectDelivery(request, connected_peers);
  if (direct == DirectDeliveryStatus::Available) {
    return {request.recipient_id};
  }
  if (direct == DirectDeliveryStatus::AlreadyForwarded) {
    return {};
  }

  if (request.hop_count >= request.max_hops) {
    return {};
  }

  if (const auto it = routes_.find(request.recipient_id); it != routes_.end()) {
    const DeviceId& next_hop = it->second.next_hop;
    for (const auto& peer : connected_peers) {
      if (peer.device_id == next_hop && IsEligibleRelayPeer(request, peer)) {
        return {next_hop};
      }
    }
  }

  // Fallback to controlled flooding during cold start or while repairing stale routes.
  std::vector<DeviceId> fallback;
  for (const PeerInfo* peer : GatherEligiblePeers(request, connected_peers)) {
    fallback.push_back(peer->device_id);
  }
  return fallback;
}

void ShortestPathStrategy::OnPeerConnected(const PeerInfo& peer) {
  if (peer.device_id.empty()) {
    return;
  }
  UpdateRoute(peer.device_id, peer.device_id, 1, 0);
}

void ShortestPathStrategy::OnPeerDisconnected(const DeviceId& peer_id) {
  for (auto it = routes_.begin(); it != routes_.end();) {
    if (it->first == peer_id || it->second.next_hop == peer_id) {
      it = routes_.erase(it);
    } else {
      ++it;
    }
  }
}

void ShortestPathStrategy::OnPacketObserved(const DeviceId& from_peer_id,
                                            const DeviceId& origin_sender_id,
                                            uint32_t observed_hop_count, int64_t now_ms) {
  if (from_peer_id.empty() || origin_sender_id.empty()) {
    return;
  }
  UpdateRoute(from_peer_id, from_peer_id, 1, now_ms);
  if (origin_sender_id != from_peer_id && observed_hop_count < max_hops_) {
    UpdateRoute(origin_sender_id, from_peer_id, observed_hop_count + 1, now_ms);
  }
}

void ShortestPathStrategy::OnRouteHintsReceived(const DeviceId& from_peer_id,
                                                const std::vector<RouteHintEntry>& hints,
                                                int64_t now_ms) {
  if (from_peer_id.empty()) {
    return;
  }
  UpdateRoute(from_peer_id, from_peer_id, 1, now_ms);
  for (const auto& hint : hints) {
    if (hint.destination_id.empty() || hint.destination_id == from_peer_id) {
      continue;
    }
    if (hint.hop_count < max_hops_) {
      UpdateRoute(hint.destination_id, from_peer_id, hint.hop_count + 1, now_ms);
    }
  }
}

std::vector<RouteHintEntry> ShortestPathStrategy::ExportRouteHints(size_t max_entries) const {
  if (max_entries == 0 || routes_.empty()) {
    return {};
  }
  std::vector<RouteHintEntry> hints;
  hints.reserve(routes_.size());
  for (const auto& [dest, entry] : routes_) {
    hints.push_back(RouteHintEntry{dest, entry.hop_count});
  }
  std::sort(hints.begin(), hints.end(), [](const RouteHintEntry& a, const RouteHintEntry& b) {
    if (a.hop_count != b.hop_count) {
      return a.hop_count < b.hop_count;
    }
    return a.destination_id < b.destination_id;
  });
  if (hints.size() > max_entries) {
    hints.resize(max_entries);
  }
  return hints;
}

void ShortestPathStrategy::UpdateRoute(const DeviceId& destination, const DeviceId& next_hop,
                                       uint32_t hop_count, int64_t now_ms) {
  if (destination.empty() || next_hop.empty()) {
    return;
  }
  const auto it = routes_.find(destination);
  if (it == routes_.end() || next_hop == it->second.next_hop || hop_count < it->second.hop_count ||
      (hop_count == it->second.hop_count && now_ms > it->second.last_updated_ms)) {
    routes_[destination] = RouteEntry{next_hop, hop_count, now_ms};
  }
}

SprayAndWaitStrategy::SprayAndWaitStrategy(uint32_t initial_copies)
    : initial_copies_(std::max<uint32_t>(1, initial_copies)) {}

std::vector<DeviceId> SprayAndWaitStrategy::SelectNextHops(
    const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const {
  const RoutingDecision decision = DecideNextHops(request, connected_peers);
  std::vector<DeviceId> next_hops;
  next_hops.reserve(decision.hops.size());
  for (const auto& action : decision.hops) {
    next_hops.push_back(action.peer_id);
  }
  return next_hops;
}

RoutingDecision SprayAndWaitStrategy::DecideNextHops(
    const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const {
  const DirectDeliveryStatus direct = CheckDirectDelivery(request, connected_peers);
  if (direct == DirectDeliveryStatus::Available) {
    return RoutingDecision{{NextHopAction{request.recipient_id, 1}}, 0};
  }
  if (direct == DirectDeliveryStatus::AlreadyForwarded) {
    return RoutingDecision{{}, request.remaining_copies};
  }

  if (request.hop_count >= request.max_hops) {
    return RoutingDecision{{}, request.remaining_copies};
  }

  uint32_t copies = request.remaining_copies > 0 ? request.remaining_copies : initial_copies_;
  if (copies <= 1) {
    // Wait phase: hold the single remaining copy for direct delivery to the recipient.
    return RoutingDecision{{}, copies};
  }

  auto eligible = GatherEligiblePeers(request, connected_peers);
  std::sort(eligible.begin(), eligible.end(), [](const PeerInfo* a, const PeerInfo* b) {
    if (a->rssi_dbm != b->rssi_dbm) {
      return a->rssi_dbm > b->rssi_dbm;
    }
    return a->device_id < b->device_id;
  });

  RoutingDecision decision;
  for (const PeerInfo* peer : eligible) {
    if (copies <= 1) {
      break;
    }
    const uint32_t share = copies / 2;
    copies -= share;
    decision.hops.push_back(NextHopAction{peer->device_id, share});
  }
  decision.remaining_copies_after = copies;
  return decision;
}

std::vector<DeviceId> AdaptiveRoutingStrategy::SelectNextHops(
    const RoutingRequest& request, const std::vector<PeerInfo>& connected_peers) const {
  const DirectDeliveryStatus direct = CheckDirectDelivery(request, connected_peers);
  if (direct == DirectDeliveryStatus::Available) {
    return {request.recipient_id};
  }
  if (direct == DirectDeliveryStatus::AlreadyForwarded) {
    return {};
  }

  if (request.hop_count >= request.max_hops) {
    return {};
  }

  const auto eligible = GatherEligiblePeers(request, connected_peers);
  if (eligible.empty()) {
    return {};
  }

  struct ScoredPeer {
    const PeerInfo* peer = nullptr;
    double score = 0.0;
    double affinity = 0.0;
  };

  std::vector<ScoredPeer> scored;
  scored.reserve(eligible.size());
  for (const PeerInfo* peer : eligible) {
    double affinity = 0.0;
    const double score = ScorePeer(*peer, request.recipient_id, &affinity);
    scored.push_back(ScoredPeer{peer, score, affinity});
  }

  std::sort(scored.begin(), scored.end(), [](const ScoredPeer& a, const ScoredPeer& b) {
    if (a.score != b.score) {
      return a.score > b.score;
    }
    if (a.peer->rssi_dbm != b.peer->rssi_dbm) {
      return a.peer->rssi_dbm > b.peer->rssi_dbm;
    }
    return a.peer->device_id < b.peer->device_id;
  });

  size_t fanout = 3;
  if (scored.front().affinity >= 0.35 && scored.front().score >= 0.62) {
    fanout = 1;
  } else if (scored.front().score >= 0.50) {
    fanout = 2;
  }

  const size_t count = std::min(fanout, scored.size());
  std::vector<DeviceId> next_hops;
  next_hops.reserve(count);
  for (size_t i = 0; i < count; ++i) {
    next_hops.push_back(scored[i].peer->device_id);
  }
  return next_hops;
}

void AdaptiveRoutingStrategy::OnPeerConnected(const PeerInfo& peer) {
  if (peer.device_id.empty()) {
    return;
  }
  auto& entry = metrics_[peer.device_id];
  entry.connect_count += 1;
  entry.rssi_dbm = peer.rssi_dbm;
}

void AdaptiveRoutingStrategy::OnPeerDisconnected(const DeviceId& peer_id) {
  if (peer_id.empty()) {
    return;
  }
  metrics_[peer_id].disconnect_count += 1;
}

void AdaptiveRoutingStrategy::OnPacketObserved(const DeviceId& from_peer_id,
                                               const DeviceId& origin_sender_id,
                                               uint32_t observed_hop_count, int64_t now_ms) {
  (void)now_ms;
  if (from_peer_id.empty()) {
    return;
  }
  auto& entry = metrics_[from_peer_id];
  entry.observed_packets += 1;
  if (!origin_sender_id.empty()) {
    double& affinity = entry.destination_affinity[origin_sender_id];
    affinity = std::min(1.0, affinity + 0.25 / (1.0 + static_cast<double>(observed_hop_count)));
  }
  if (origin_sender_id != from_peer_id) {
    double& peer_affinity = entry.destination_affinity[from_peer_id];
    peer_affinity = std::min(1.0, peer_affinity + 0.10);
  }
}

void AdaptiveRoutingStrategy::OnDeliveryReceipt(const MessageId& message_id,
                                                const DeviceId& from_device_id,
                                                uint32_t observed_hop_count) {
  (void)message_id;
  (void)observed_hop_count;
  if (from_device_id.empty()) {
    return;
  }
  auto& entry = metrics_[from_device_id];
  entry.delivery_acks += 1;
  double& affinity = entry.destination_affinity[from_device_id];
  affinity = std::min(1.0, affinity + 0.35);
}

double AdaptiveRoutingStrategy::ScorePeer(const PeerInfo& peer, const DeviceId& destination_id,
                                          double* out_affinity) const {
  const double rssi_norm =
      std::clamp((static_cast<double>(peer.rssi_dbm) + 100.0) / 60.0, 0.0, 1.0);

  uint32_t connect_count = 0;
  uint32_t disconnect_count = 0;
  uint32_t observed_packets = 0;
  uint32_t delivery_acks = 0;
  double affinity = 0.0;

  if (const auto it = metrics_.find(peer.device_id); it != metrics_.end()) {
    const PeerMetrics& m = it->second;
    connect_count = m.connect_count;
    disconnect_count = m.disconnect_count;
    observed_packets = m.observed_packets;
    delivery_acks = m.delivery_acks;
    if (const auto aff_it = m.destination_affinity.find(destination_id);
        aff_it != m.destination_affinity.end()) {
      affinity = aff_it->second;
    }
  }

  const double stability =
      (1.0 + static_cast<double>(connect_count)) /
      (1.0 + static_cast<double>(connect_count) + 2.0 * static_cast<double>(disconnect_count));
  const double reliability =
      (1.0 + static_cast<double>(delivery_acks) + 0.5 * static_cast<double>(observed_packets)) /
      (2.0 + static_cast<double>(delivery_acks) + 0.5 * static_cast<double>(observed_packets));

  if (out_affinity != nullptr) {
    *out_affinity = affinity;
  }
  return std::clamp(0.30 * rssi_norm + 0.25 * stability + 0.25 * reliability + 0.20 * affinity, 0.0,
                    1.0);
}

std::unique_ptr<IRoutingStrategy> CreateRoutingStrategy(RoutingAlgorithm algorithm,
                                                        const NodeConfig& config) {
  switch (algorithm) {
    case RoutingAlgorithm::ControlledFlooding:
      return std::make_unique<ControlledFloodingStrategy>();
    case RoutingAlgorithm::Gossip:
      return std::make_unique<GossipRoutingStrategy>(config.gossip_probability,
                                                     config.gossip_min_fanout, config.routing_seed);
    case RoutingAlgorithm::ShortestPath:
      return std::make_unique<ShortestPathStrategy>(
          std::clamp<uint32_t>(config.default_max_hops, 1, kHardMaxHops));
    case RoutingAlgorithm::SprayAndWait:
      return std::make_unique<SprayAndWaitStrategy>(config.spray_initial_copies);
    case RoutingAlgorithm::Adaptive:
      return std::make_unique<AdaptiveRoutingStrategy>();
  }
  return std::make_unique<ControlledFloodingStrategy>();
}

}  // namespace firefly

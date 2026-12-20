#pragma once

#include <cstddef>
#include <cstdint>
#include <deque>
#include <functional>
#include <map>
#include <memory>
#include <string>
#include <utility>
#include <vector>

#include "firefly/clock.hpp"
#include "firefly/crypto.hpp"
#include "firefly/mesh_node.hpp"
#include "firefly/storage.hpp"
#include "firefly/transport.hpp"

namespace firefly::testing {

struct WirePacket {
  DeviceId from;
  DeviceId to;
  std::vector<uint8_t> bytes;
};

class RecordingEventSink final : public IEventSink {
 public:
  void OnMessageReceived(const DeliveredMessage& msg) override { received.push_back(msg); }

  void OnMessageStateChanged(const MessageId& id, MessageState state) override {
    state_changes.emplace_back(id, state);
  }

  void OnPeerUpdated(const PeerInfo& peer) override { peer_updates.push_back(peer); }

  void OnNetworkEvent(const NetworkEvent& event) override { events.push_back(event); }

  std::vector<DeliveredMessage> received;
  std::vector<std::pair<MessageId, MessageState>> state_changes;
  std::vector<PeerInfo> peer_updates;
  std::vector<NetworkEvent> events;
};

class VirtualMesh;

class VirtualTransport final : public ITransport {
 public:
  VirtualTransport(VirtualMesh& mesh, DeviceId local_id)
      : mesh_(mesh), local_id_(std::move(local_id)) {}

  bool SendPacket(const DeviceId& peer_id, const std::vector<uint8_t>& packet) override;
  std::vector<PeerInfo> ConnectedPeers() const override;

 private:
  VirtualMesh& mesh_;
  DeviceId local_id_;
};

class VirtualMesh {
 public:
  struct NodeEntry {
    std::string label;
    IdentityKeyPair identity;
    NodeConfig config;
    InMemoryStorage storage;
    RecordingEventSink sink;
    std::unique_ptr<VirtualTransport> transport;
    std::unique_ptr<MeshNode> node;
  };

  using WiretapCallback = std::function<void(const WirePacket&)>;
  using DropPredicate = std::function<bool(const DeviceId& from, const DeviceId& to)>;

  ManualClock clock;
  std::deque<WirePacket> in_flight;
  std::vector<WirePacket> wire_history;
  WiretapCallback wiretap;
  DropPredicate should_drop;

  NodeEntry& AddNode(const std::string& label, NodeConfig config = {}) {
    auto entry = std::make_unique<NodeEntry>();
    entry->label = label;
    entry->identity = CryptoEngine::GenerateIdentity();
    if (config.display_name == "Firefly Node") {
      config.display_name = label;
    }
    entry->config = config;
    const DeviceId id = entry->identity.public_identity.device_id;
    entry->transport = std::make_unique<VirtualTransport>(*this, id);
    entry->node = std::make_unique<MeshNode>(entry->identity, entry->config, entry->storage,
                                             *entry->transport, clock, nullptr, &entry->sink);
    auto* raw = entry.get();
    nodes_.emplace(id, std::move(entry));
    return *raw;
  }

  NodeEntry& Get(const DeviceId& id) { return *nodes_.at(id); }

  const NodeEntry& Get(const DeviceId& id) const { return *nodes_.at(id); }

  void MutualTrust(const DeviceId& a, const DeviceId& b, bool verified = true) {
    auto& na = Get(a);
    auto& nb = Get(b);
    Contact cb;
    cb.identity = nb.identity.public_identity;
    cb.display_name = nb.label;
    cb.verified = verified;
    Contact ca;
    ca.identity = na.identity.public_identity;
    ca.display_name = na.label;
    ca.verified = verified;
    na.node->AddContact(cb);
    nb.node->AddContact(ca);
  }

  void Connect(const DeviceId& a, const DeviceId& b, int rssi_dbm = -55) {
    links_[a][b] = rssi_dbm;
    links_[b][a] = rssi_dbm;

    auto& na = Get(a);
    auto& nb = Get(b);

    PeerInfo pb{b, nb.label, rssi_dbm, true, nb.config.relay_enabled, clock.NowMs()};
    PeerInfo pa{a, na.label, rssi_dbm, true, na.config.relay_enabled, clock.NowMs()};
    na.node->OnPeerConnected(pb);
    nb.node->OnPeerConnected(pa);
  }

  void Disconnect(const DeviceId& a, const DeviceId& b) {
    if (auto it = links_.find(a); it != links_.end()) {
      it->second.erase(b);
    }
    if (auto it = links_.find(b); it != links_.end()) {
      it->second.erase(a);
    }
    Get(a).node->OnPeerDisconnected(b);
    Get(b).node->OnPeerDisconnected(a);
  }

  void Partition(const std::vector<DeviceId>& group_a, const std::vector<DeviceId>& group_b) {
    for (const auto& a : group_a) {
      for (const auto& b : group_b) {
        if (IsConnected(a, b)) {
          Disconnect(a, b);
        }
      }
    }
  }

  void HealAll(const std::vector<DeviceId>& group_a, const std::vector<DeviceId>& group_b,
               int rssi_dbm = -60) {
    for (const auto& a : group_a) {
      for (const auto& b : group_b) {
        Connect(a, b, rssi_dbm);
      }
    }
  }

  bool IsConnected(const DeviceId& a, const DeviceId& b) const {
    auto it = links_.find(a);
    if (it == links_.end()) {
      return false;
    }
    return it->second.find(b) != it->second.end();
  }

  bool EnqueueWirePacket(const DeviceId& from, const DeviceId& to,
                         const std::vector<uint8_t>& bytes) {
    if (!IsConnected(from, to)) {
      return false;
    }
    WirePacket pkt{from, to, bytes};
    wire_history.push_back(pkt);
    if (wiretap) {
      wiretap(pkt);
    }
    if (should_drop && should_drop(from, to)) {
      return true;
    }
    in_flight.push_back(std::move(pkt));
    return true;
  }

  std::vector<PeerInfo> ConnectedPeersFor(const DeviceId& id) const {
    std::vector<PeerInfo> out;
    auto it = links_.find(id);
    if (it == links_.end()) {
      return out;
    }
    for (const auto& [peer_id, rssi] : it->second) {
      const auto& peer_entry = Get(peer_id);
      out.push_back(PeerInfo{peer_id, peer_entry.label, rssi, true,
                             peer_entry.node->Config().relay_enabled, clock.NowMs()});
    }
    return out;
  }

  void ExchangeBeacons(size_t rounds = 1) {
    for (size_t round = 0; round < rounds; ++round) {
      for (const auto& [id, entry] : nodes_) {
        const auto beacon = entry->node->CreatePeerBeacon();
        for (const auto& peer : ConnectedPeersFor(id)) {
          EnqueueWirePacket(id, peer.device_id, beacon);
        }
      }
      DeliverAll();
    }
  }

  size_t DeliverAll(size_t max_steps = 1000) {
    size_t delivered = 0;
    while (!in_flight.empty() && delivered < max_steps) {
      WirePacket pkt = std::move(in_flight.front());
      in_flight.pop_front();
      if (IsConnected(pkt.from, pkt.to)) {
        Get(pkt.to).node->OnPacketReceived(pkt.from, pkt.bytes);
      }
      ++delivered;
    }
    return delivered;
  }

  void CrashAndRestart(const DeviceId& id) {
    auto& entry = Get(id);
    entry.node.reset();
    entry.node = std::make_unique<MeshNode>(entry.identity, entry.config, entry.storage,
                                            *entry.transport, clock, nullptr, &entry.sink);
    entry.node->RecoverFromStorage();
  }

  void TickAll() {
    for (auto& [id, entry] : nodes_) {
      entry->node->Tick();
    }
  }

 private:
  std::map<DeviceId, std::unique_ptr<NodeEntry>> nodes_;
  std::map<DeviceId, std::map<DeviceId, int>> links_;
};

inline bool VirtualTransport::SendPacket(const DeviceId& peer_id,
                                         const std::vector<uint8_t>& packet) {
  return mesh_.EnqueueWirePacket(local_id_, peer_id, packet);
}

inline std::vector<PeerInfo> VirtualTransport::ConnectedPeers() const {
  return mesh_.ConnectedPeersFor(local_id_);
}

}  // namespace firefly::testing

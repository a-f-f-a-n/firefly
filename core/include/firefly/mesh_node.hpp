#pragma once

#include <cstdint>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

#include "firefly/clock.hpp"
#include "firefly/crypto.hpp"
#include "firefly/rate_limiter.hpp"
#include "firefly/routing_strategy.hpp"
#include "firefly/storage.hpp"
#include "firefly/transport.hpp"
#include "firefly/types.hpp"

namespace firefly {

class MeshNode {
 public:
  MeshNode(IdentityKeyPair identity, NodeConfig config, IStorage& storage, ITransport& transport,
           IClock& clock, std::unique_ptr<IRoutingStrategy> routing_strategy = nullptr,
           IEventSink* event_sink = nullptr);

  const PublicIdentity& Identity() const { return identity_.public_identity; }
  const DeviceId& Id() const { return identity_.public_identity.device_id; }

  const NodeConfig& Config() const { return config_; }
  void UpdateConfig(const NodeConfig& config);
  void SetRoutingStrategy(std::unique_ptr<IRoutingStrategy> strategy);
  std::string_view RoutingStrategyName() const;

  const NodeStats& Stats() const { return stats_; }

  void RecoverFromStorage();

  Result<void> AddContact(const Contact& contact);
  Result<void> BlockContact(const DeviceId& device_id, bool blocked);
  Result<void> RemoveContact(const DeviceId& device_id);

  Result<MessageId> SendTextMessage(const DeviceId& recipient_id, const std::string& text);
  Result<void> MarkMessageRead(const MessageId& message_id);

  std::vector<uint8_t> CreatePeerBeacon(uint8_t battery_percent = 255) const;

  void OnPeerConnected(const PeerInfo& peer);
  void OnPeerDisconnected(const DeviceId& peer_id);
  void OnPacketReceived(const DeviceId& from_peer_id, const std::vector<uint8_t>& raw_bytes);

  void Tick();

  std::optional<MessageState> GetMessageState(const MessageId& message_id) const;

 private:
  void HandleEnvelope(const DeviceId& from_peer_id,
                      const firefly::wire::v1::MessageEnvelope& envelope, size_t packet_bytes);
  void HandlePeerBeacon(const DeviceId& from_peer_id, const firefly::wire::v1::PeerBeacon& beacon);
  void HandleIncomingForSelf(const firefly::wire::v1::MessageEnvelope& envelope);
  void HandleIncomingForRelay(const DeviceId& from_peer_id,
                              const firefly::wire::v1::MessageEnvelope& envelope,
                              size_t packet_bytes);

  bool ValidateEnvelopeStructure(const firefly::wire::v1::MessageEnvelope& env) const;
  bool IsKnownBlocked(const DeviceId& device_id) const;
  bool RecordSeen(const MessageId& message_id, int64_t expires_at_ms, int64_t now_ms);

  void SendReceipt(const DeviceId& recipient_id, const MessageId& acked_message_id,
                   uint32_t observed_hop_count, bool is_read);
  void FlushQueues();
  void FlushOutgoing();
  void FlushRelay();
  void ExpireQueues(int64_t now_ms);
  void EnforceRelayStorageLimit(size_t incoming_bytes);
  void EmitEvent(const std::string& category, const std::string& detail,
                 const DeviceId& peer_id = {}, const MessageId& message_id = {});
  void SetOutgoingState(OutgoingRecord& record, MessageState new_state);

  IdentityKeyPair identity_;
  NodeConfig config_;
  IStorage& storage_;
  ITransport& transport_;
  IClock& clock_;
  std::unique_ptr<IRoutingStrategy> routing_strategy_;
  IEventSink* event_sink_;
  PeerRateLimiter rate_limiter_;
  NodeStats stats_;
  uint64_t next_sequence_number_ = 1;
};

}  // namespace firefly

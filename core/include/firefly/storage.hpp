#pragma once

#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <unordered_map>
#include <vector>

#include "firefly/types.hpp"

namespace firefly {

class IStorage {
 public:
  virtual ~IStorage() = default;

  // Contacts
  virtual bool UpsertContact(const Contact& contact) = 0;
  virtual bool RemoveContact(const DeviceId& device_id) = 0;
  virtual std::optional<Contact> GetContact(const DeviceId& device_id) const = 0;
  virtual std::vector<Contact> ListContacts() const = 0;

  // Outgoing queue
  virtual bool UpsertOutgoing(const OutgoingRecord& record) = 0;
  virtual bool RemoveOutgoing(const MessageId& message_id) = 0;
  virtual std::optional<OutgoingRecord> GetOutgoing(const MessageId& message_id) const = 0;
  virtual std::vector<OutgoingRecord> ListOutgoing() const = 0;

  // Relay queue
  virtual bool UpsertRelay(const RelayRecord& record) = 0;
  virtual bool RemoveRelay(const MessageId& message_id) = 0;
  virtual std::optional<RelayRecord> GetRelay(const MessageId& message_id) const = 0;
  virtual std::vector<RelayRecord> ListRelay() const = 0;
  virtual size_t TotalRelayBytes() const = 0;

  // Seen messages (deduplication)
  virtual bool HasSeenMessage(const MessageId& message_id) const = 0;
  virtual bool MarkMessageSeen(const MessageId& message_id, int64_t expires_at_ms,
                               int64_t seen_at_ms) = 0;
  virtual size_t SeenMessageCount() const = 0;
  virtual size_t PurgeExpiredSeen(int64_t now_ms) = 0;
  virtual bool EvictOldestSeen() = 0;

  // Received (decrypted) messages
  virtual bool SaveReceivedMessage(const DeliveredMessage& message) = 0;
  virtual std::optional<DeliveredMessage> GetReceivedMessage(const MessageId& message_id) const = 0;
  virtual std::vector<DeliveredMessage> ListReceivedMessages() const = 0;

  // Delivery / read receipts
  virtual bool SaveReceipt(const DeliveryReceiptRecord& receipt) = 0;
  virtual std::vector<DeliveryReceiptRecord> ListReceipts() const = 0;

  // Peers
  virtual bool UpsertPeer(const PeerInfo& peer) = 0;
  virtual std::optional<PeerInfo> GetPeer(const DeviceId& device_id) const = 0;
  virtual std::vector<PeerInfo> ListPeers() const = 0;

  // Network diagnostic events
  virtual bool AppendNetworkEvent(const NetworkEvent& event) = 0;
  virtual std::vector<NetworkEvent> ListNetworkEvents() const = 0;

  virtual void Clear() = 0;
};

class InMemoryStorage final : public IStorage {
 public:
  bool UpsertContact(const Contact& contact) override;
  bool RemoveContact(const DeviceId& device_id) override;
  std::optional<Contact> GetContact(const DeviceId& device_id) const override;
  std::vector<Contact> ListContacts() const override;

  bool UpsertOutgoing(const OutgoingRecord& record) override;
  bool RemoveOutgoing(const MessageId& message_id) override;
  std::optional<OutgoingRecord> GetOutgoing(const MessageId& message_id) const override;
  std::vector<OutgoingRecord> ListOutgoing() const override;

  bool UpsertRelay(const RelayRecord& record) override;
  bool RemoveRelay(const MessageId& message_id) override;
  std::optional<RelayRecord> GetRelay(const MessageId& message_id) const override;
  std::vector<RelayRecord> ListRelay() const override;
  size_t TotalRelayBytes() const override;

  bool HasSeenMessage(const MessageId& message_id) const override;
  bool MarkMessageSeen(const MessageId& message_id, int64_t expires_at_ms,
                       int64_t seen_at_ms) override;
  size_t SeenMessageCount() const override;
  size_t PurgeExpiredSeen(int64_t now_ms) override;
  bool EvictOldestSeen() override;

  bool SaveReceivedMessage(const DeliveredMessage& message) override;
  std::optional<DeliveredMessage> GetReceivedMessage(const MessageId& message_id) const override;
  std::vector<DeliveredMessage> ListReceivedMessages() const override;

  bool SaveReceipt(const DeliveryReceiptRecord& receipt) override;
  std::vector<DeliveryReceiptRecord> ListReceipts() const override;

  bool UpsertPeer(const PeerInfo& peer) override;
  std::optional<PeerInfo> GetPeer(const DeviceId& device_id) const override;
  std::vector<PeerInfo> ListPeers() const override;

  bool AppendNetworkEvent(const NetworkEvent& event) override;
  std::vector<NetworkEvent> ListNetworkEvents() const override;

  void Clear() override;

 private:
  struct SeenEntry {
    int64_t expires_at_ms = 0;
    int64_t seen_at_ms = 0;
    uint64_t insertion_order = 0;
  };

  std::map<DeviceId, Contact> contacts_;
  std::map<MessageId, OutgoingRecord> outgoing_;
  std::map<MessageId, RelayRecord> relay_;
  size_t total_relay_bytes_ = 0;
  std::unordered_map<MessageId, SeenEntry> seen_;
  uint64_t next_seen_order_ = 1;
  std::map<MessageId, DeliveredMessage> received_;
  std::vector<DeliveryReceiptRecord> receipts_;
  std::map<DeviceId, PeerInfo> peers_;
  std::vector<NetworkEvent> events_;
};

}  // namespace firefly

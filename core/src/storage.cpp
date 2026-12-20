#include "firefly/storage.hpp"

namespace firefly {

bool InMemoryStorage::UpsertContact(const Contact& contact) {
  contacts_[contact.identity.device_id] = contact;
  return true;
}

bool InMemoryStorage::RemoveContact(const DeviceId& device_id) {
  return contacts_.erase(device_id) > 0;
}

std::optional<Contact> InMemoryStorage::GetContact(const DeviceId& device_id) const {
  auto it = contacts_.find(device_id);
  if (it == contacts_.end()) {
    return std::nullopt;
  }
  return it->second;
}

std::vector<Contact> InMemoryStorage::ListContacts() const {
  std::vector<Contact> out;
  out.reserve(contacts_.size());
  for (const auto& [id, contact] : contacts_) {
    out.push_back(contact);
  }
  return out;
}

bool InMemoryStorage::UpsertOutgoing(const OutgoingRecord& record) {
  outgoing_[record.message_id] = record;
  return true;
}

bool InMemoryStorage::RemoveOutgoing(const MessageId& message_id) {
  return outgoing_.erase(message_id) > 0;
}

std::optional<OutgoingRecord> InMemoryStorage::GetOutgoing(const MessageId& message_id) const {
  auto it = outgoing_.find(message_id);
  if (it == outgoing_.end()) {
    return std::nullopt;
  }
  return it->second;
}

std::vector<OutgoingRecord> InMemoryStorage::ListOutgoing() const {
  std::vector<OutgoingRecord> out;
  out.reserve(outgoing_.size());
  for (const auto& [id, record] : outgoing_) {
    out.push_back(record);
  }
  return out;
}

bool InMemoryStorage::UpsertRelay(const RelayRecord& record) {
  auto it = relay_.find(record.message_id);
  if (it != relay_.end()) {
    total_relay_bytes_ -= it->second.size_bytes;
    it->second = record;
  } else {
    relay_.emplace(record.message_id, record);
  }
  total_relay_bytes_ += record.size_bytes;
  return true;
}

bool InMemoryStorage::RemoveRelay(const MessageId& message_id) {
  auto it = relay_.find(message_id);
  if (it == relay_.end()) {
    return false;
  }
  total_relay_bytes_ -= it->second.size_bytes;
  relay_.erase(it);
  return true;
}

std::optional<RelayRecord> InMemoryStorage::GetRelay(const MessageId& message_id) const {
  auto it = relay_.find(message_id);
  if (it == relay_.end()) {
    return std::nullopt;
  }
  return it->second;
}

std::vector<RelayRecord> InMemoryStorage::ListRelay() const {
  std::vector<RelayRecord> out;
  out.reserve(relay_.size());
  for (const auto& [id, record] : relay_) {
    out.push_back(record);
  }
  return out;
}

size_t InMemoryStorage::TotalRelayBytes() const { return total_relay_bytes_; }

bool InMemoryStorage::HasSeenMessage(const MessageId& message_id) const {
  return seen_.find(message_id) != seen_.end();
}

bool InMemoryStorage::MarkMessageSeen(const MessageId& message_id, int64_t expires_at_ms,
                                      int64_t seen_at_ms) {
  auto it = seen_.find(message_id);
  if (it != seen_.end()) {
    it->second.expires_at_ms = expires_at_ms;
    return true;
  }
  seen_.emplace(message_id, SeenEntry{expires_at_ms, seen_at_ms, next_seen_order_++});
  return true;
}

size_t InMemoryStorage::SeenMessageCount() const { return seen_.size(); }

size_t InMemoryStorage::PurgeExpiredSeen(int64_t now_ms) {
  size_t removed = 0;
  for (auto it = seen_.begin(); it != seen_.end();) {
    if (it->second.expires_at_ms <= now_ms) {
      it = seen_.erase(it);
      ++removed;
    } else {
      ++it;
    }
  }
  return removed;
}

bool InMemoryStorage::EvictOldestSeen() {
  if (seen_.empty()) {
    return false;
  }
  auto oldest = seen_.begin();
  for (auto it = seen_.begin(); it != seen_.end(); ++it) {
    if (it->second.seen_at_ms < oldest->second.seen_at_ms ||
        (it->second.seen_at_ms == oldest->second.seen_at_ms &&
         it->second.insertion_order < oldest->second.insertion_order)) {
      oldest = it;
    }
  }
  seen_.erase(oldest);
  return true;
}

bool InMemoryStorage::SaveReceivedMessage(const DeliveredMessage& message) {
  received_[message.message_id] = message;
  return true;
}

std::optional<DeliveredMessage> InMemoryStorage::GetReceivedMessage(
    const MessageId& message_id) const {
  auto it = received_.find(message_id);
  if (it == received_.end()) {
    return std::nullopt;
  }
  return it->second;
}

std::vector<DeliveredMessage> InMemoryStorage::ListReceivedMessages() const {
  std::vector<DeliveredMessage> out;
  out.reserve(received_.size());
  for (const auto& [id, msg] : received_) {
    out.push_back(msg);
  }
  return out;
}

bool InMemoryStorage::SaveReceipt(const DeliveryReceiptRecord& receipt) {
  receipts_.push_back(receipt);
  return true;
}

std::vector<DeliveryReceiptRecord> InMemoryStorage::ListReceipts() const { return receipts_; }

bool InMemoryStorage::UpsertPeer(const PeerInfo& peer) {
  peers_[peer.device_id] = peer;
  return true;
}

std::optional<PeerInfo> InMemoryStorage::GetPeer(const DeviceId& device_id) const {
  auto it = peers_.find(device_id);
  if (it == peers_.end()) {
    return std::nullopt;
  }
  return it->second;
}

std::vector<PeerInfo> InMemoryStorage::ListPeers() const {
  std::vector<PeerInfo> out;
  out.reserve(peers_.size());
  for (const auto& [id, peer] : peers_) {
    out.push_back(peer);
  }
  return out;
}

bool InMemoryStorage::AppendNetworkEvent(const NetworkEvent& event) {
  events_.push_back(event);
  return true;
}

std::vector<NetworkEvent> InMemoryStorage::ListNetworkEvents() const { return events_; }

void InMemoryStorage::Clear() {
  contacts_.clear();
  outgoing_.clear();
  relay_.clear();
  total_relay_bytes_ = 0;
  seen_.clear();
  next_seen_order_ = 1;
  received_.clear();
  receipts_.clear();
  peers_.clear();
  events_.clear();
}

}  // namespace firefly

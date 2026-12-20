#include "firefly/mesh_node.hpp"

#include <algorithm>
#include <array>
#include <cctype>
#include <cstring>

#include "firefly.pb.h"

namespace firefly {

namespace {

bool IsLowerHexOfLength(const std::string& s, size_t expected_len) {
  if (s.size() != expected_len) {
    return false;
  }
  return std::all_of(s.begin(), s.end(), [](unsigned char c) {
    return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
  });
}

bool IsValidUuidV4(const std::string& s) {
  if (s.size() != kUuidV4Length) {
    return false;
  }
  for (size_t i = 0; i < s.size(); ++i) {
    const unsigned char c = static_cast<unsigned char>(s[i]);
    if (i == 8 || i == 13 || i == 18 || i == 23) {
      if (c != '-') {
        return false;
      }
    } else if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
      return false;
    }
  }
  return s[14] == '4' && (s[19] == '8' || s[19] == '9' || s[19] == 'a' || s[19] == 'b');
}

bool IsTerminalState(MessageState state) {
  return state == MessageState::Delivered || state == MessageState::Read ||
         state == MessageState::Expired || state == MessageState::Failed;
}

std::vector<uint8_t> SerializePacket(const firefly::wire::v1::MeshPacket& packet) {
  std::string bytes;
  packet.SerializeToString(&bytes);
  return std::vector<uint8_t>(bytes.begin(), bytes.end());
}

}  // namespace

MeshNode::MeshNode(IdentityKeyPair identity, NodeConfig config, IStorage& storage,
                   ITransport& transport, IClock& clock,
                   std::unique_ptr<IRoutingStrategy> routing_strategy, IEventSink* event_sink)
    : identity_(std::move(identity)),
      config_(std::move(config)),
      storage_(storage),
      transport_(transport),
      clock_(clock),
      routing_strategy_(routing_strategy
                            ? std::move(routing_strategy)
                            : CreateRoutingStrategy(config_.routing_algorithm, config_)),
      event_sink_(event_sink),
      rate_limiter_(config_.rate_limit_packets_per_sec, config_.rate_limit_burst) {
  CryptoEngine::EnsureInitialized();
}

void MeshNode::UpdateConfig(const NodeConfig& config) {
  const bool routing_changed = config.routing_algorithm != config_.routing_algorithm ||
                               config.gossip_probability != config_.gossip_probability ||
                               config.gossip_min_fanout != config_.gossip_min_fanout ||
                               config.spray_initial_copies != config_.spray_initial_copies ||
                               config.routing_seed != config_.routing_seed;
  config_ = config;
  rate_limiter_.Configure(config_.rate_limit_packets_per_sec, config_.rate_limit_burst);
  if (routing_changed) {
    routing_strategy_ = CreateRoutingStrategy(config_.routing_algorithm, config_);
    for (const auto& peer : transport_.ConnectedPeers()) {
      if (peer.connected) {
        routing_strategy_->OnPeerConnected(peer);
      }
    }
  }
}

void MeshNode::SetRoutingStrategy(std::unique_ptr<IRoutingStrategy> strategy) {
  routing_strategy_ =
      strategy ? std::move(strategy) : CreateRoutingStrategy(config_.routing_algorithm, config_);
  for (const auto& peer : transport_.ConnectedPeers()) {
    if (peer.connected) {
      routing_strategy_->OnPeerConnected(peer);
    }
  }
}

std::string_view MeshNode::RoutingStrategyName() const { return routing_strategy_->Name(); }

void MeshNode::RecoverFromStorage() {
  const int64_t now_ms = clock_.NowMs();
  uint64_t max_seq = 0;

  for (auto record : storage_.ListOutgoing()) {
    if (record.sequence_number > max_seq) {
      max_seq = record.sequence_number;
    }
    if (IsTerminalState(record.state)) {
      continue;
    }
    if (record.expires_at_ms <= now_ms) {
      SetOutgoingState(record, MessageState::Expired);
      stats_.messages_expired += 1;
      EmitEvent("expired", "Outgoing message expired during recovery", record.recipient_id,
                record.message_id);
      continue;
    }
    if (record.state == MessageState::Sending) {
      SetOutgoingState(record, MessageState::Queued);
    }
  }
  if (max_seq >= next_sequence_number_) {
    next_sequence_number_ = max_seq + 1;
  }

  ExpireQueues(now_ms);
  FlushQueues();
}

Result<void> MeshNode::AddContact(const Contact& contact) {
  if (contact.identity.device_id.empty()) {
    return Result<void>::Err(ErrorCode::InvalidArgument, "Contact device_id is empty");
  }
  const DeviceId expected_id = CryptoEngine::DeriveDeviceId(contact.identity.sign_public_key,
                                                            contact.identity.box_public_key);
  if (contact.identity.device_id != expected_id) {
    return Result<void>::Err(ErrorCode::InvalidArgument,
                             "Contact device_id does not match public keys");
  }
  if (!storage_.UpsertContact(contact)) {
    return Result<void>::Err(ErrorCode::StorageError, "Failed to persist contact");
  }
  return Result<void>::Ok();
}

Result<void> MeshNode::BlockContact(const DeviceId& device_id, bool blocked) {
  auto existing = storage_.GetContact(device_id);
  if (!existing.has_value()) {
    return Result<void>::Err(ErrorCode::NotFound, "Contact not found");
  }
  existing->blocked = blocked;
  if (!storage_.UpsertContact(*existing)) {
    return Result<void>::Err(ErrorCode::StorageError, "Failed to update contact");
  }
  return Result<void>::Ok();
}

Result<void> MeshNode::RemoveContact(const DeviceId& device_id) {
  if (!storage_.RemoveContact(device_id)) {
    return Result<void>::Err(ErrorCode::NotFound, "Contact not found");
  }
  return Result<void>::Ok();
}

Result<MessageId> MeshNode::SendTextMessage(const DeviceId& recipient_id, const std::string& text) {
  if (text.size() > config_.max_text_payload_bytes) {
    return Result<MessageId>::Err(ErrorCode::PayloadTooLarge,
                                  "Text payload exceeds max_text_payload_bytes");
  }

  const auto contact = storage_.GetContact(recipient_id);
  if (!contact.has_value()) {
    return Result<MessageId>::Err(ErrorCode::UnknownContact, "Recipient is not in contacts");
  }
  if (contact->blocked) {
    return Result<MessageId>::Err(ErrorCode::ContactBlocked, "Recipient is blocked");
  }

  const int64_t now_ms = clock_.NowMs();
  const int64_t expires_at_ms = now_ms + config_.default_ttl_ms;
  const uint32_t max_hops = std::clamp<uint32_t>(config_.default_max_hops, 1, kHardMaxHops);
  const uint32_t initial_copies =
      routing_strategy_->UsesCopyBudget() ? std::max<uint32_t>(1, config_.spray_initial_copies) : 0;
  const MessageId message_id = CryptoEngine::GenerateUuidV4();
  const uint64_t seq = next_sequence_number_++;

  firefly::wire::v1::InnerPayload inner;
  inner.set_sequence_number(seq);
  inner.mutable_text()->set_body(text);
  inner.mutable_text()->set_client_sent_at_ms(now_ms);
  std::string inner_bytes;
  inner.SerializeToString(&inner_bytes);

  firefly::wire::v1::MessageEnvelope header;
  header.set_protocol_version(kProtocolVersion);
  header.set_message_id(message_id);
  header.set_sender_id(Id());
  header.set_recipient_id(recipient_id);
  header.set_created_at_ms(now_ms);
  header.set_expires_at_ms(expires_at_ms);
  header.set_hop_count(0);
  header.set_max_hops(max_hops);
  header.set_payload_type(firefly::wire::v1::PAYLOAD_TYPE_TEXT);
  header.set_spray_copies(initial_copies);

  auto encrypted = CryptoEngine::EncryptAndSign(
      identity_, contact->identity, header,
      std::vector<uint8_t>(inner_bytes.begin(), inner_bytes.end()));
  if (!encrypted.ok()) {
    return Result<MessageId>::Err(encrypted.code, encrypted.message);
  }

  firefly::wire::v1::MeshPacket packet;
  *packet.mutable_envelope() = std::move(*encrypted.value);
  std::vector<uint8_t> serialized = SerializePacket(packet);

  if (serialized.size() > config_.max_packet_bytes) {
    return Result<MessageId>::Err(ErrorCode::PayloadTooLarge,
                                  "Serialized packet exceeds max_packet_bytes");
  }

  OutgoingRecord record;
  record.message_id = message_id;
  record.recipient_id = recipient_id;
  record.serialized_packet = std::move(serialized);
  record.state = MessageState::Queued;
  record.created_at_ms = now_ms;
  record.expires_at_ms = expires_at_ms;
  record.max_hops = max_hops;
  record.is_receipt = false;
  record.sequence_number = seq;
  record.remaining_copies = initial_copies;

  if (!storage_.UpsertOutgoing(record)) {
    return Result<MessageId>::Err(ErrorCode::StorageError, "Failed to save outgoing message");
  }
  RecordSeen(message_id, expires_at_ms, now_ms);
  stats_.messages_sent += 1;

  if (event_sink_ != nullptr) {
    event_sink_->OnMessageStateChanged(message_id, MessageState::Queued);
  }
  EmitEvent("queued", "Outgoing text message queued", recipient_id, message_id);

  FlushOutgoing();
  return Result<MessageId>::Ok(message_id);
}

Result<void> MeshNode::MarkMessageRead(const MessageId& message_id) {
  auto msg = storage_.GetReceivedMessage(message_id);
  if (!msg.has_value()) {
    return Result<void>::Err(ErrorCode::NotFound, "Received message not found");
  }
  if (config_.send_read_receipts) {
    SendReceipt(msg->sender_id, message_id, msg->hop_count, /*is_read=*/true);
  }
  return Result<void>::Ok();
}

std::vector<uint8_t> MeshNode::CreatePeerBeacon(uint8_t battery_percent) const {
  firefly::wire::v1::MeshPacket packet;
  auto* beacon = packet.mutable_beacon();
  beacon->set_protocol_version(kProtocolVersion);
  beacon->set_device_id(Id());
  beacon->set_display_name(config_.display_name);
  beacon->set_sign_public_key(identity_.public_identity.sign_public_key.data(),
                              kSignPublicKeyBytes);
  beacon->set_box_public_key(identity_.public_identity.box_public_key.data(),
                             kBoxPublicKeyBytes);
  beacon->set_relay_enabled(config_.relay_enabled);
  beacon->set_timestamp_ms(clock_.NowMs());
  beacon->set_battery_percent(battery_percent);
  for (const auto& entry : routing_strategy_->ExportRouteHints(64)) {
    auto* hint = beacon->add_known_routes();
    hint->set_destination_id(entry.destination_id);
    hint->set_hop_count(entry.hop_count);
  }
  return SerializePacket(packet);
}

void MeshNode::OnPeerConnected(const PeerInfo& peer) {
  PeerInfo stored = peer;
  stored.connected = true;
  stored.last_seen_ms = clock_.NowMs();
  storage_.UpsertPeer(stored);
  routing_strategy_->OnPeerConnected(stored);

  // Clear this peer from unacked outgoing records so reconnecting triggers a fresh delivery attempt.
  for (auto record : storage_.ListOutgoing()) {
    if (!IsTerminalState(record.state) && record.forwarded_peers.erase(peer.device_id) > 0) {
      storage_.UpsertOutgoing(record);
    }
  }

  if (event_sink_ != nullptr) {
    event_sink_->OnPeerUpdated(stored);
  }
  EmitEvent("peer_connected", "Peer connected", stored.device_id);
  FlushQueues();
}

void MeshNode::OnPeerDisconnected(const DeviceId& peer_id) {
  PeerInfo stored;
  if (auto existing = storage_.GetPeer(peer_id); existing.has_value()) {
    stored = *existing;
  } else {
    stored.device_id = peer_id;
  }
  stored.connected = false;
  stored.last_seen_ms = clock_.NowMs();
  storage_.UpsertPeer(stored);
  routing_strategy_->OnPeerDisconnected(peer_id);

  if (event_sink_ != nullptr) {
    event_sink_->OnPeerUpdated(stored);
  }
  EmitEvent("peer_disconnected", "Peer disconnected", peer_id);

  // Attempt route recovery across remaining connected peers.
  FlushQueues();
}

void MeshNode::OnPacketReceived(const DeviceId& from_peer_id,
                                const std::vector<uint8_t>& raw_bytes) {
  const int64_t now_ms = clock_.NowMs();
  if (!rate_limiter_.Allow(from_peer_id, now_ms)) {
    stats_.dropped_rate_limited += 1;
    EmitEvent("rate_limited", "Dropped packet due to peer rate limit", from_peer_id);
    return;
  }

  if (raw_bytes.empty() || raw_bytes.size() > config_.max_packet_bytes) {
    stats_.dropped_malformed += 1;
    EmitEvent("malformed", "Packet empty or exceeds max_packet_bytes", from_peer_id);
    return;
  }

  firefly::wire::v1::MeshPacket packet;
  if (!packet.ParseFromArray(raw_bytes.data(), static_cast<int>(raw_bytes.size()))) {
    stats_.dropped_malformed += 1;
    EmitEvent("malformed", "Failed to parse MeshPacket protobuf", from_peer_id);
    return;
  }

  switch (packet.content_case()) {
    case firefly::wire::v1::MeshPacket::kEnvelope:
      HandleEnvelope(from_peer_id, packet.envelope(), raw_bytes.size());
      break;
    case firefly::wire::v1::MeshPacket::kBeacon:
      HandlePeerBeacon(from_peer_id, packet.beacon());
      break;
    case firefly::wire::v1::MeshPacket::CONTENT_NOT_SET:
      stats_.dropped_malformed += 1;
      EmitEvent("malformed", "MeshPacket content not set", from_peer_id);
      break;
  }
}

void MeshNode::Tick() {
  const int64_t now_ms = clock_.NowMs();
  ExpireQueues(now_ms);
  storage_.PurgeExpiredSeen(now_ms);
  FlushQueues();
}

std::optional<MessageState> MeshNode::GetMessageState(const MessageId& message_id) const {
  auto record = storage_.GetOutgoing(message_id);
  if (!record.has_value()) {
    return std::nullopt;
  }
  return record->state;
}

void MeshNode::HandlePeerBeacon(const DeviceId& from_peer_id,
                                const firefly::wire::v1::PeerBeacon& beacon) {
  if (beacon.protocol_version() != kProtocolVersion ||
      beacon.sign_public_key().size() != kSignPublicKeyBytes ||
      beacon.box_public_key().size() != kBoxPublicKeyBytes ||
      !IsLowerHexOfLength(beacon.device_id(), kDeviceIdHexLength)) {
    stats_.dropped_malformed += 1;
    EmitEvent("malformed", "Invalid PeerBeacon fields", from_peer_id);
    return;
  }

  std::array<uint8_t, kSignPublicKeyBytes> sign_pk{};
  std::array<uint8_t, kBoxPublicKeyBytes> box_pk{};
  std::memcpy(sign_pk.data(), beacon.sign_public_key().data(), kSignPublicKeyBytes);
  std::memcpy(box_pk.data(), beacon.box_public_key().data(), kBoxPublicKeyBytes);

  if (CryptoEngine::DeriveDeviceId(sign_pk, box_pk) != beacon.device_id()) {
    stats_.dropped_auth_failed += 1;
    EmitEvent("auth_failed", "PeerBeacon device_id does not match keys", from_peer_id);
    return;
  }

  PeerInfo peer;
  if (auto existing = storage_.GetPeer(beacon.device_id()); existing.has_value()) {
    peer = *existing;
  } else {
    peer.device_id = beacon.device_id();
    peer.connected = true;
  }
  const int64_t now_ms = clock_.NowMs();
  peer.display_name = beacon.display_name();
  peer.relay_enabled = beacon.relay_enabled();
  peer.last_seen_ms = now_ms;
  storage_.UpsertPeer(peer);

  std::vector<RouteHintEntry> hints;
  const int route_count = std::min(beacon.known_routes_size(), 64);
  hints.reserve(static_cast<size_t>(route_count));
  for (int i = 0; i < route_count; ++i) {
    const auto& hint = beacon.known_routes(i);
    if (hint.destination_id() == Id() ||
        !IsLowerHexOfLength(hint.destination_id(), kDeviceIdHexLength) || hint.hop_count() == 0) {
      continue;
    }
    hints.push_back(RouteHintEntry{hint.destination_id(), hint.hop_count()});
  }
  routing_strategy_->OnRouteHintsReceived(beacon.device_id(), hints, now_ms);

  if (event_sink_ != nullptr) {
    event_sink_->OnPeerUpdated(peer);
  }
}

bool MeshNode::ValidateEnvelopeStructure(const firefly::wire::v1::MessageEnvelope& env) const {
  if (env.protocol_version() != kProtocolVersion) {
    return false;
  }
  if (!IsValidUuidV4(env.message_id())) {
    return false;
  }
  if (!IsLowerHexOfLength(env.sender_id(), kDeviceIdHexLength) ||
      !IsLowerHexOfLength(env.recipient_id(), kDeviceIdHexLength)) {
    return false;
  }
  if (env.expires_at_ms() <= env.created_at_ms()) {
    return false;
  }
  if (env.max_hops() == 0 || env.max_hops() > kHardMaxHops) {
    return false;
  }
  if (env.hop_count() > env.max_hops()) {
    return false;
  }
  if (env.payload_type() != firefly::wire::v1::PAYLOAD_TYPE_TEXT &&
      env.payload_type() != firefly::wire::v1::PAYLOAD_TYPE_DELIVERY_RECEIPT &&
      env.payload_type() != firefly::wire::v1::PAYLOAD_TYPE_READ_RECEIPT) {
    return false;
  }
  if (env.ephemeral_public_key().size() != kBoxPublicKeyBytes ||
      env.nonce().size() != kNonceBytes || env.signature().size() != kSignatureBytes ||
      env.ciphertext().size() < kAeadTagBytes) {
    return false;
  }
  return true;
}

bool MeshNode::IsKnownBlocked(const DeviceId& device_id) const {
  auto contact = storage_.GetContact(device_id);
  return contact.has_value() && contact->blocked;
}

bool MeshNode::RecordSeen(const MessageId& message_id, int64_t expires_at_ms, int64_t now_ms) {
  if (config_.max_seen_messages == 0) {
    return false;
  }
  if (!storage_.HasSeenMessage(message_id) &&
      storage_.SeenMessageCount() >= config_.max_seen_messages) {
    storage_.PurgeExpiredSeen(now_ms);
    if (storage_.SeenMessageCount() >= config_.max_seen_messages) {
      storage_.EvictOldestSeen();
    }
  }
  return storage_.MarkMessageSeen(message_id, expires_at_ms, now_ms);
}

void MeshNode::HandleEnvelope(const DeviceId& from_peer_id,
                              const firefly::wire::v1::MessageEnvelope& envelope,
                              size_t packet_bytes) {
  const int64_t now_ms = clock_.NowMs();
  if (!ValidateEnvelopeStructure(envelope)) {
    stats_.dropped_malformed += 1;
    EmitEvent("malformed", "Envelope failed structural validation", from_peer_id,
              envelope.message_id());
    return;
  }

  if (envelope.created_at_ms() > now_ms + config_.max_clock_skew_ms) {
    stats_.dropped_malformed += 1;
    EmitEvent("clock_skew", "Envelope timestamp too far in the future", from_peer_id,
              envelope.message_id());
    return;
  }

  if (envelope.expires_at_ms() <= now_ms) {
    stats_.dropped_expired += 1;
    EmitEvent("expired", "Dropped expired incoming envelope", from_peer_id, envelope.message_id());
    return;
  }

  if (storage_.HasSeenMessage(envelope.message_id())) {
    stats_.dropped_duplicate += 1;
    return;
  }

  if (IsKnownBlocked(envelope.sender_id())) {
    stats_.dropped_blocked += 1;
    RecordSeen(envelope.message_id(), envelope.expires_at_ms(), now_ms);
    EmitEvent("blocked", "Dropped envelope from blocked sender", envelope.sender_id(),
              envelope.message_id());
    return;
  }

  RecordSeen(envelope.message_id(), envelope.expires_at_ms(), now_ms);
  routing_strategy_->OnPacketObserved(from_peer_id, envelope.sender_id(), envelope.hop_count(),
                                      now_ms);

  if (envelope.recipient_id() == Id()) {
    HandleIncomingForSelf(envelope);
  } else {
    HandleIncomingForRelay(from_peer_id, envelope, packet_bytes);
  }
}

void MeshNode::HandleIncomingForSelf(const firefly::wire::v1::MessageEnvelope& envelope) {
  const auto sender = storage_.GetContact(envelope.sender_id());
  if (!sender.has_value()) {
    stats_.dropped_auth_failed += 1;
    EmitEvent("unknown_sender", "Envelope from unknown sender", envelope.sender_id(),
              envelope.message_id());
    return;
  }

  auto decrypted = CryptoEngine::VerifyAndDecrypt(identity_, sender->identity, envelope);
  if (!decrypted.ok()) {
    stats_.dropped_auth_failed += 1;
    EmitEvent("auth_failed", decrypted.message, envelope.sender_id(), envelope.message_id());
    return;
  }

  firefly::wire::v1::InnerPayload inner;
  if (!inner.ParseFromArray(decrypted.value->data(), static_cast<int>(decrypted.value->size()))) {
    stats_.dropped_malformed += 1;
    EmitEvent("malformed", "Failed to parse decrypted InnerPayload", envelope.sender_id(),
              envelope.message_id());
    return;
  }

  const int64_t now_ms = clock_.NowMs();
  if (envelope.payload_type() == firefly::wire::v1::PAYLOAD_TYPE_TEXT) {
    if (!inner.has_text() || inner.text().body().size() > config_.max_text_payload_bytes) {
      stats_.dropped_malformed += 1;
      EmitEvent("malformed", "Invalid or oversized TextMessage payload", envelope.sender_id(),
                envelope.message_id());
      return;
    }

    DeliveredMessage msg;
    msg.message_id = envelope.message_id();
    msg.sender_id = envelope.sender_id();
    msg.recipient_id = envelope.recipient_id();
    msg.text_body = inner.text().body();
    msg.created_at_ms = envelope.created_at_ms();
    msg.received_at_ms = now_ms;
    msg.hop_count = envelope.hop_count();
    msg.sequence_number = inner.sequence_number();

    storage_.SaveReceivedMessage(msg);
    stats_.messages_delivered_to_self += 1;
    if (event_sink_ != nullptr) {
      event_sink_->OnMessageReceived(msg);
    }
    EmitEvent("delivered_local", "Decrypted incoming text message", msg.sender_id, msg.message_id);

    SendReceipt(msg.sender_id, msg.message_id, msg.hop_count, /*is_read=*/false);
    return;
  }

  if (envelope.payload_type() == firefly::wire::v1::PAYLOAD_TYPE_DELIVERY_RECEIPT ||
      envelope.payload_type() == firefly::wire::v1::PAYLOAD_TYPE_READ_RECEIPT) {
    if (!inner.has_receipt()) {
      stats_.dropped_malformed += 1;
      EmitEvent("malformed", "Receipt envelope missing ReceiptPayload", envelope.sender_id(),
                envelope.message_id());
      return;
    }
    const MessageId& acked_id = inner.receipt().acked_message_id();
    auto outgoing = storage_.GetOutgoing(acked_id);
    if (!outgoing.has_value() || outgoing->recipient_id != envelope.sender_id()) {
      stats_.dropped_auth_failed += 1;
      EmitEvent("auth_failed", "Receipt does not match outgoing recipient", envelope.sender_id(),
                acked_id);
      return;
    }

    const bool is_read = (envelope.payload_type() == firefly::wire::v1::PAYLOAD_TYPE_READ_RECEIPT);
    DeliveryReceiptRecord receipt;
    receipt.acked_message_id = acked_id;
    receipt.from_device_id = envelope.sender_id();
    receipt.received_at_ms = now_ms;
    receipt.observed_hop_count = inner.receipt().observed_hop_count();
    receipt.is_read = is_read;
    storage_.SaveReceipt(receipt);
    stats_.receipts_received += 1;

    routing_strategy_->OnDeliveryReceipt(acked_id, envelope.sender_id(),
                                         inner.receipt().observed_hop_count());

    if (is_read) {
      SetOutgoingState(*outgoing, MessageState::Read);
    } else if (outgoing->state != MessageState::Read) {
      SetOutgoingState(*outgoing, MessageState::Delivered);
    }
    EmitEvent(is_read ? "read_receipt" : "delivery_receipt", "Authenticated receipt received",
              envelope.sender_id(), acked_id);
  }
}

void MeshNode::HandleIncomingForRelay(const DeviceId& from_peer_id,
                                      const firefly::wire::v1::MessageEnvelope& envelope,
                                      size_t packet_bytes) {
  if (!config_.relay_enabled) {
    stats_.dropped_relay_disabled += 1;
    EmitEvent("relay_disabled", "Relay disabled; skipped forwarding", from_peer_id,
              envelope.message_id());
    return;
  }

  if (envelope.hop_count() >= envelope.max_hops()) {
    stats_.dropped_max_hops += 1;
    EmitEvent("max_hops", "Message reached max hops; stopped forwarding", from_peer_id,
              envelope.message_id());
    return;
  }

  if (packet_bytes > config_.max_relay_storage_bytes) {
    stats_.evicted_relay_messages += 1;
    EmitEvent("relay_full", "Packet larger than max_relay_storage_bytes", from_peer_id,
              envelope.message_id());
    return;
  }

  EnforceRelayStorageLimit(packet_bytes);

  firefly::wire::v1::MeshPacket packet;
  *packet.mutable_envelope() = envelope;
  std::vector<uint8_t> serialized = SerializePacket(packet);

  RelayRecord record;
  record.message_id = envelope.message_id();
  record.sender_id = envelope.sender_id();
  record.recipient_id = envelope.recipient_id();
  record.previous_hop_id = from_peer_id;
  record.size_bytes = serialized.size();
  record.serialized_packet = std::move(serialized);
  record.received_at_ms = clock_.NowMs();
  record.expires_at_ms = envelope.expires_at_ms();
  record.hop_count = envelope.hop_count();
  record.max_hops = envelope.max_hops();
  record.remaining_copies = envelope.spray_copies();

  if (!storage_.UpsertRelay(record)) {
    EmitEvent("storage_error", "Failed to persist relay record", from_peer_id,
              envelope.message_id());
    return;
  }

  FlushRelay();
}

void MeshNode::SendReceipt(const DeviceId& recipient_id, const MessageId& acked_message_id,
                           uint32_t observed_hop_count, bool is_read) {
  const auto contact = storage_.GetContact(recipient_id);
  if (!contact.has_value() || contact->blocked) {
    return;
  }

  const int64_t now_ms = clock_.NowMs();
  const int64_t expires_at_ms = now_ms + config_.default_ttl_ms;
  const uint32_t max_hops = std::clamp<uint32_t>(config_.default_max_hops, 1, kHardMaxHops);
  const uint32_t initial_copies =
      routing_strategy_->UsesCopyBudget() ? std::max<uint32_t>(1, config_.spray_initial_copies) : 0;
  const MessageId receipt_msg_id = CryptoEngine::GenerateUuidV4();
  const uint64_t seq = next_sequence_number_++;

  firefly::wire::v1::InnerPayload inner;
  inner.set_sequence_number(seq);
  inner.mutable_receipt()->set_acked_message_id(acked_message_id);
  inner.mutable_receipt()->set_received_at_ms(now_ms);
  inner.mutable_receipt()->set_observed_hop_count(observed_hop_count);
  std::string inner_bytes;
  inner.SerializeToString(&inner_bytes);

  firefly::wire::v1::MessageEnvelope header;
  header.set_protocol_version(kProtocolVersion);
  header.set_message_id(receipt_msg_id);
  header.set_sender_id(Id());
  header.set_recipient_id(recipient_id);
  header.set_created_at_ms(now_ms);
  header.set_expires_at_ms(expires_at_ms);
  header.set_hop_count(0);
  header.set_max_hops(max_hops);
  header.set_payload_type(is_read ? firefly::wire::v1::PAYLOAD_TYPE_READ_RECEIPT
                                  : firefly::wire::v1::PAYLOAD_TYPE_DELIVERY_RECEIPT);
  header.set_spray_copies(initial_copies);

  auto encrypted = CryptoEngine::EncryptAndSign(
      identity_, contact->identity, header,
      std::vector<uint8_t>(inner_bytes.begin(), inner_bytes.end()));
  if (!encrypted.ok()) {
    return;
  }

  firefly::wire::v1::MeshPacket packet;
  *packet.mutable_envelope() = std::move(*encrypted.value);
  std::vector<uint8_t> serialized = SerializePacket(packet);

  OutgoingRecord record;
  record.message_id = receipt_msg_id;
  record.recipient_id = recipient_id;
  record.serialized_packet = std::move(serialized);
  record.state = MessageState::Queued;
  record.created_at_ms = now_ms;
  record.expires_at_ms = expires_at_ms;
  record.max_hops = max_hops;
  record.is_receipt = true;
  record.acked_message_id = acked_message_id;
  record.sequence_number = seq;
  record.remaining_copies = initial_copies;

  storage_.UpsertOutgoing(record);
  RecordSeen(receipt_msg_id, expires_at_ms, now_ms);
  FlushOutgoing();
}

void MeshNode::FlushQueues() {
  FlushOutgoing();
  FlushRelay();
}

void MeshNode::FlushOutgoing() {
  const auto peers = transport_.ConnectedPeers();
  if (peers.empty()) {
    return;
  }
  const int64_t now_ms = clock_.NowMs();

  for (auto record : storage_.ListOutgoing()) {
    if (IsTerminalState(record.state)) {
      continue;
    }
    if (record.expires_at_ms <= now_ms) {
      SetOutgoingState(record, MessageState::Expired);
      stats_.messages_expired += 1;
      continue;
    }

    RoutingRequest req;
    req.local_device_id = Id();
    req.sender_id = Id();
    req.recipient_id = record.recipient_id;
    req.previous_hop_id = {};
    req.hop_count = 0;
    req.max_hops = record.max_hops;
    req.already_forwarded = &record.forwarded_peers;
    req.message_id = record.message_id;
    req.remaining_copies = record.remaining_copies;
    req.now_ms = now_ms;

    const RoutingDecision decision = routing_strategy_->DecideNextHops(req, peers);
    if (decision.hops.empty()) {
      continue;
    }

    bool sent_any = false;
    bool parsed_base = false;
    bool parse_failed = false;
    firefly::wire::v1::MeshPacket base_packet;
    for (const auto& action : decision.hops) {
      const std::vector<uint8_t>* bytes_to_send = &record.serialized_packet;
      std::vector<uint8_t> custom_bytes;
      if (action.assigned_copies > 0) {
        if (!parsed_base) {
          if (!base_packet.ParseFromArray(record.serialized_packet.data(),
                                          static_cast<int>(record.serialized_packet.size())) ||
              !base_packet.has_envelope()) {
            parse_failed = true;
            break;
          }
          parsed_base = true;
        }
        base_packet.mutable_envelope()->set_spray_copies(action.assigned_copies);
        custom_bytes = SerializePacket(base_packet);
        bytes_to_send = &custom_bytes;
      }

      if (transport_.SendPacket(action.peer_id, *bytes_to_send)) {
        record.forwarded_peers.insert(action.peer_id);
        sent_any = true;
      }
    }
    if (parse_failed) {
      SetOutgoingState(record, MessageState::Failed);
      stats_.dropped_malformed += 1;
      continue;
    }
    if (sent_any) {
      record.remaining_copies = decision.remaining_copies_after;
      if (record.state == MessageState::Queued) {
        record.state = MessageState::Sending;
        storage_.UpsertOutgoing(record);
        if (!record.is_receipt && event_sink_ != nullptr) {
          event_sink_->OnMessageStateChanged(record.message_id, MessageState::Sending);
        }
      }
      record.state = MessageState::Relayed;
      storage_.UpsertOutgoing(record);
      if (!record.is_receipt && event_sink_ != nullptr) {
        event_sink_->OnMessageStateChanged(record.message_id, MessageState::Relayed);
      }
    } else {
      storage_.UpsertOutgoing(record);
    }
  }
}

void MeshNode::FlushRelay() {
  if (!config_.relay_enabled) {
    return;
  }
  const auto peers = transport_.ConnectedPeers();
  if (peers.empty()) {
    return;
  }
  const int64_t now_ms = clock_.NowMs();

  for (auto record : storage_.ListRelay()) {
    if (record.expires_at_ms <= now_ms) {
      storage_.RemoveRelay(record.message_id);
      stats_.messages_expired += 1;
      continue;
    }

    RoutingRequest req;
    req.local_device_id = Id();
    req.sender_id = record.sender_id;
    req.recipient_id = record.recipient_id;
    req.previous_hop_id = record.previous_hop_id;
    req.hop_count = record.hop_count;
    req.max_hops = record.max_hops;
    req.already_forwarded = &record.forwarded_peers;
    req.message_id = record.message_id;
    req.remaining_copies = record.remaining_copies;
    req.now_ms = now_ms;

    const RoutingDecision decision = routing_strategy_->DecideNextHops(req, peers);
    if (decision.hops.empty()) {
      continue;
    }

    firefly::wire::v1::MeshPacket packet;
    if (!packet.ParseFromArray(record.serialized_packet.data(),
                               static_cast<int>(record.serialized_packet.size())) ||
        !packet.has_envelope()) {
      storage_.RemoveRelay(record.message_id);
      stats_.dropped_malformed += 1;
      continue;
    }
    packet.mutable_envelope()->set_hop_count(record.hop_count + 1);
    const std::vector<uint8_t> base_forwarded_bytes = SerializePacket(packet);

    bool sent_any = false;
    for (const auto& action : decision.hops) {
      const std::vector<uint8_t>* bytes_to_send = &base_forwarded_bytes;
      std::vector<uint8_t> custom_bytes;
      if (action.assigned_copies > 0) {
        packet.mutable_envelope()->set_spray_copies(action.assigned_copies);
        custom_bytes = SerializePacket(packet);
        bytes_to_send = &custom_bytes;
      }

      if (transport_.SendPacket(action.peer_id, *bytes_to_send)) {
        record.forwarded_peers.insert(action.peer_id);
        stats_.messages_relayed += 1;
        sent_any = true;
      }
    }
    if (sent_any) {
      record.remaining_copies = decision.remaining_copies_after;
      storage_.UpsertRelay(record);
      EmitEvent("relayed", "Forwarded encrypted relay envelope", {}, record.message_id);
    }
  }
}

void MeshNode::ExpireQueues(int64_t now_ms) {
  for (auto record : storage_.ListOutgoing()) {
    if (!IsTerminalState(record.state) && record.expires_at_ms <= now_ms) {
      SetOutgoingState(record, MessageState::Expired);
      stats_.messages_expired += 1;
      EmitEvent("expired", "Outgoing message expired", record.recipient_id, record.message_id);
    }
  }

  for (const auto& record : storage_.ListRelay()) {
    if (record.expires_at_ms <= now_ms) {
      storage_.RemoveRelay(record.message_id);
      stats_.messages_expired += 1;
      EmitEvent("expired", "Relay message expired and removed", record.recipient_id,
                record.message_id);
    }
  }
}

void MeshNode::EnforceRelayStorageLimit(size_t incoming_bytes) {
  while (storage_.TotalRelayBytes() + incoming_bytes > config_.max_relay_storage_bytes) {
    auto records = storage_.ListRelay();
    if (records.empty()) {
      break;
    }

    auto victim = records.begin();
    for (auto it = std::next(records.begin()); it != records.end(); ++it) {
      bool replace = false;
      switch (config_.relay_eviction_policy) {
        case EvictionPolicy::DropOldest:
          replace = (it->received_at_ms < victim->received_at_ms) ||
                    (it->received_at_ms == victim->received_at_ms &&
                     it->message_id < victim->message_id);
          break;
        case EvictionPolicy::DropShortestRemainingTtl:
          replace = (it->expires_at_ms < victim->expires_at_ms) ||
                    (it->expires_at_ms == victim->expires_at_ms &&
                     it->received_at_ms < victim->received_at_ms);
          break;
        case EvictionPolicy::DropHighestHopCount:
          replace = (it->hop_count > victim->hop_count) ||
                    (it->hop_count == victim->hop_count &&
                     it->received_at_ms < victim->received_at_ms);
          break;
      }
      if (replace) {
        victim = it;
      }
    }

    const MessageId evicted_id = victim->message_id;
    storage_.RemoveRelay(evicted_id);
    stats_.evicted_relay_messages += 1;
    EmitEvent("evicted", "Evicted relay message due to storage limit", {}, evicted_id);
  }
}

void MeshNode::EmitEvent(const std::string& category, const std::string& detail,
                         const DeviceId& peer_id, const MessageId& message_id) {
  NetworkEvent event{clock_.NowMs(), category, detail, peer_id, message_id};
  storage_.AppendNetworkEvent(event);
  if (event_sink_ != nullptr) {
    event_sink_->OnNetworkEvent(event);
  }
}

void MeshNode::SetOutgoingState(OutgoingRecord& record, MessageState new_state) {
  record.state = new_state;
  storage_.UpsertOutgoing(record);
  if (!record.is_receipt && event_sink_ != nullptr) {
    event_sink_->OnMessageStateChanged(record.message_id, new_state);
  }
}

}  // namespace firefly

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <set>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace firefly {

using DeviceId = std::string;
using MessageId = std::string;

inline constexpr uint32_t kProtocolVersion = 1;
inline constexpr uint32_t kHardMaxHops = 32;
inline constexpr size_t kDeviceIdHexLength = 32;
inline constexpr size_t kUuidV4Length = 36;
inline constexpr size_t kSignPublicKeyBytes = 32;
inline constexpr size_t kSignSecretKeyBytes = 64;
inline constexpr size_t kBoxPublicKeyBytes = 32;
inline constexpr size_t kBoxSecretKeyBytes = 32;
inline constexpr size_t kNonceBytes = 24;
inline constexpr size_t kSignatureBytes = 64;
inline constexpr size_t kAeadTagBytes = 16;

enum class MessageState {
  Queued,
  Sending,
  Relayed,
  Delivered,
  Read,
  Expired,
  Failed,
};

std::string_view ToString(MessageState state);

enum class EvictionPolicy {
  DropOldest,
  DropShortestRemainingTtl,
  DropHighestHopCount,
};

enum class RoutingAlgorithm {
  ControlledFlooding = 0,
  Gossip = 1,
  ShortestPath = 2,
  SprayAndWait = 3,
  Adaptive = 4,
};

std::string_view ToString(RoutingAlgorithm algorithm);

enum class ErrorCode {
  Ok,
  InvalidArgument,
  PayloadTooLarge,
  UnknownContact,
  ContactBlocked,
  CryptoError,
  VerificationFailed,
  StorageError,
  NotFound,
};

template <typename T>
struct Result {
  ErrorCode code = ErrorCode::Ok;
  std::string message;
  std::optional<T> value;

  bool ok() const { return code == ErrorCode::Ok && value.has_value(); }

  static Result<T> Ok(T val) {
    Result<T> r;
    r.code = ErrorCode::Ok;
    r.value = std::move(val);
    return r;
  }

  static Result<T> Err(ErrorCode err_code, std::string err_msg) {
    Result<T> r;
    r.code = err_code;
    r.message = std::move(err_msg);
    return r;
  }
};

template <>
struct Result<void> {
  ErrorCode code = ErrorCode::Ok;
  std::string message;

  bool ok() const { return code == ErrorCode::Ok; }

  static Result<void> Ok() { return Result<void>{ErrorCode::Ok, {}}; }

  static Result<void> Err(ErrorCode err_code, std::string err_msg) {
    return Result<void>{err_code, std::move(err_msg)};
  }
};

struct PublicIdentity {
  DeviceId device_id;
  std::array<uint8_t, kSignPublicKeyBytes> sign_public_key{};
  std::array<uint8_t, kBoxPublicKeyBytes> box_public_key{};

  bool operator==(const PublicIdentity&) const = default;
};

struct Contact {
  PublicIdentity identity;
  std::string display_name;
  bool verified = false;
  bool blocked = false;
};

struct PeerInfo {
  DeviceId device_id;
  std::string display_name;
  int rssi_dbm = -127;
  bool connected = false;
  bool relay_enabled = true;
  int64_t last_seen_ms = 0;
};

struct OutgoingRecord {
  MessageId message_id;
  DeviceId recipient_id;
  std::vector<uint8_t> serialized_packet;
  MessageState state = MessageState::Queued;
  int64_t created_at_ms = 0;
  int64_t expires_at_ms = 0;
  uint32_t max_hops = 8;
  bool is_receipt = false;
  MessageId acked_message_id;
  uint64_t sequence_number = 0;
  std::set<DeviceId> forwarded_peers;
  uint32_t remaining_copies = 0;
};

struct RelayRecord {
  MessageId message_id;
  DeviceId sender_id;
  DeviceId recipient_id;
  DeviceId previous_hop_id;
  std::vector<uint8_t> serialized_packet;
  size_t size_bytes = 0;
  int64_t received_at_ms = 0;
  int64_t expires_at_ms = 0;
  uint32_t hop_count = 0;
  uint32_t max_hops = 8;
  std::set<DeviceId> forwarded_peers;
  uint32_t remaining_copies = 0;
};

struct DeliveredMessage {
  MessageId message_id;
  DeviceId sender_id;
  DeviceId recipient_id;
  std::string text_body;
  int64_t created_at_ms = 0;
  int64_t received_at_ms = 0;
  uint32_t hop_count = 0;
  uint64_t sequence_number = 0;
};

struct DeliveryReceiptRecord {
  MessageId acked_message_id;
  DeviceId from_device_id;
  int64_t received_at_ms = 0;
  uint32_t observed_hop_count = 0;
  bool is_read = false;
};

struct NetworkEvent {
  int64_t timestamp_ms = 0;
  std::string category;
  std::string detail;
  DeviceId peer_id;
  MessageId message_id;
};

struct NodeConfig {
  std::string display_name = "Firefly Node";
  uint32_t default_max_hops = 8;
  int64_t default_ttl_ms = 24LL * 60 * 60 * 1000;
  size_t max_text_payload_bytes = 4096;
  size_t max_packet_bytes = 16384;
  size_t max_relay_storage_bytes = 50ULL * 1024 * 1024;
  size_t max_seen_messages = 100000;
  bool relay_enabled = true;
  EvictionPolicy relay_eviction_policy = EvictionPolicy::DropOldest;
  int64_t max_clock_skew_ms = 5LL * 60 * 1000;
  double rate_limit_packets_per_sec = 50.0;
  double rate_limit_burst = 100.0;
  bool send_read_receipts = false;
  RoutingAlgorithm routing_algorithm = RoutingAlgorithm::ControlledFlooding;
  double gossip_probability = 0.65;
  uint32_t gossip_min_fanout = 1;
  uint32_t spray_initial_copies = 6;
  uint64_t routing_seed = 0;
};

struct NodeStats {
  uint64_t messages_sent = 0;
  uint64_t messages_delivered_to_self = 0;
  uint64_t receipts_received = 0;
  uint64_t messages_relayed = 0;
  uint64_t messages_expired = 0;
  uint64_t dropped_duplicate = 0;
  uint64_t dropped_expired = 0;
  uint64_t dropped_max_hops = 0;
  uint64_t dropped_malformed = 0;
  uint64_t dropped_auth_failed = 0;
  uint64_t dropped_rate_limited = 0;
  uint64_t dropped_blocked = 0;
  uint64_t dropped_relay_disabled = 0;
  uint64_t evicted_relay_messages = 0;
};

}  // namespace firefly

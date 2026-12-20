#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <map>
#include <set>
#include <string>
#include <vector>

#include "firefly.pb.h"
#include "firefly/clock.hpp"
#include "firefly/crypto.hpp"
#include "firefly/types.hpp"

namespace firefly {

inline constexpr size_t kGroupKeyBytes = 32;

class GroupCrypto {
 public:
  static std::array<uint8_t, kGroupKeyBytes> GenerateGroupKey();

  static std::vector<uint8_t> BuildGroupAad(const firefly::wire::v1::GroupEnvelope& env);

  static Result<firefly::wire::v1::GroupEnvelope> EncryptAndSign(
      const IdentityKeyPair& sender, const std::array<uint8_t, kGroupKeyBytes>& epoch_key,
      const firefly::wire::v1::GroupEnvelope& header_template,
      const std::vector<uint8_t>& plaintext_payload);

  static Result<std::vector<uint8_t>> VerifyAndDecrypt(
      const PublicIdentity& sender, const std::array<uint8_t, kGroupKeyBytes>& epoch_key,
      const firefly::wire::v1::GroupEnvelope& env);
};

struct GroupInfo {
  std::string group_id;
  std::string name;
  DeviceId creator_device_id;
  uint32_t epoch = 1;
  std::array<uint8_t, kGroupKeyBytes> current_key{};
  std::set<DeviceId> members;
};

struct GroupMessage {
  std::string group_id;
  MessageId message_id;
  DeviceId sender_id;
  uint32_t epoch = 1;
  uint64_t sender_seq = 0;
  uint64_t lamport_clock = 0;
  firefly::wire::v1::GroupEventType event_type = firefly::wire::v1::GROUP_EVENT_TEXT;
  std::string body;
  DeviceId target_member_id;
  int64_t created_at_ms = 0;
  int64_t received_at_ms = 0;
};

struct GroupSyncDigest {
  std::string group_id;
  std::map<DeviceId, uint64_t> vector_clock;
  std::set<MessageId> known_message_ids;
};

class GroupEngine {
 public:
  GroupEngine(IdentityKeyPair local_identity, IClock& clock,
              int64_t default_ttl_ms = 24LL * 60 * 60 * 1000);
  ~GroupEngine();

  GroupEngine(const GroupEngine&) = delete;
  GroupEngine& operator=(const GroupEngine&) = delete;

  Result<GroupInfo> CreateGroup(const std::string& name);
  Result<void> JoinGroup(const GroupInfo& group);
  Result<void> RegisterMemberKey(const PublicIdentity& identity);
  Result<void> AddMember(const std::string& group_id, const DeviceId& member_id);
  Result<std::array<uint8_t, kGroupKeyBytes>> RemoveMember(const std::string& group_id,
                                                           const DeviceId& member_id);
  Result<void> LeaveGroup(const std::string& group_id);
  Result<std::array<uint8_t, kGroupKeyBytes>> RotateGroupKey(const std::string& group_id);

  Result<firefly::wire::v1::GroupEnvelope> CreateGroupTextMessage(const std::string& group_id,
                                                                  const std::string& body);
  Result<GroupMessage> ReceiveGroupEnvelope(const firefly::wire::v1::GroupEnvelope& env);

  std::vector<GroupMessage> GetOrderedMessages(const std::string& group_id) const;
  Result<GroupSyncDigest> BuildSyncDigest(const std::string& group_id) const;
  std::vector<firefly::wire::v1::GroupEnvelope> ComputeMissingEnvelopes(
      const std::string& group_id, const GroupSyncDigest& remote_digest) const;

 private:
  struct GroupState {
    GroupInfo info;
    std::map<uint32_t, std::array<uint8_t, kGroupKeyBytes>> epoch_keys;
    uint64_t next_sender_seq = 0;
    uint64_t lamport_clock = 0;
    std::map<DeviceId, uint64_t> vector_clock;
    std::map<MessageId, GroupMessage> messages;
    std::map<MessageId, firefly::wire::v1::GroupEnvelope> envelopes;
  };

  static void ZeroizeGroupState(GroupState& state) noexcept;

  IdentityKeyPair local_identity_;
  IClock& clock_;
  int64_t default_ttl_ms_;
  std::map<DeviceId, PublicIdentity> member_keys_;
  std::map<std::string, GroupState> groups_;
};

}  // namespace firefly

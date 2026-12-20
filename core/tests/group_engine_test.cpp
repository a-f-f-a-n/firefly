#include "firefly/group_engine.hpp"

#include <gtest/gtest.h>

#include <string>
#include <vector>

#include "firefly/clock.hpp"
#include "firefly/crypto.hpp"

namespace firefly {
namespace {

std::vector<uint8_t> SerializePayload(const firefly::wire::v1::GroupMessagePayload& payload) {
  std::string bytes;
  EXPECT_TRUE(payload.SerializeToString(&bytes));
  return std::vector<uint8_t>(bytes.begin(), bytes.end());
}

firefly::wire::v1::GroupEnvelope MakeHeader(const std::string& group_id,
                                            const DeviceId& sender_id, uint32_t epoch,
                                            uint64_t lamport_clock, int64_t now_ms,
                                            int64_t ttl_ms = 60000) {
  firefly::wire::v1::GroupEnvelope header;
  header.set_protocol_version(kProtocolVersion);
  header.set_group_id(group_id);
  header.set_message_id(CryptoEngine::GenerateUuidV4());
  header.set_sender_id(sender_id);
  header.set_epoch(epoch);
  header.set_lamport_clock(lamport_clock);
  header.set_created_at_ms(now_ms);
  header.set_expires_at_ms(now_ms + ttl_ms);
  return header;
}

void RegisterAll(GroupEngine& engine, const std::vector<PublicIdentity>& identities) {
  for (const auto& id : identities) {
    ASSERT_TRUE(engine.RegisterMemberKey(id).ok());
  }
}

std::vector<std::string> ExtractBodies(const std::vector<GroupMessage>& messages) {
  std::vector<std::string> bodies;
  bodies.reserve(messages.size());
  for (const auto& msg : messages) {
    bodies.push_back(msg.body);
  }
  return bodies;
}

std::vector<std::string> ExtractIds(const std::vector<GroupMessage>& messages) {
  std::vector<std::string> ids;
  ids.reserve(messages.size());
  for (const auto& msg : messages) {
    ids.push_back(msg.message_id);
  }
  return ids;
}

TEST(GroupEngineTest, CreateJoinAndAuthenticatedMessaging) {
  ManualClock clock(1700000000000LL);
  const auto alice_id = CryptoEngine::GenerateIdentity();
  const auto bob_id = CryptoEngine::GenerateIdentity();
  const auto carol_id = CryptoEngine::GenerateIdentity();

  GroupEngine alice(alice_id, clock);
  GroupEngine bob(bob_id, clock);
  GroupEngine carol(carol_id, clock);

  EXPECT_EQ(alice.CreateGroup("   ").code, ErrorCode::InvalidArgument);

  auto created = alice.CreateGroup("Field Ops");
  ASSERT_TRUE(created.ok());
  EXPECT_EQ(created.value->group_id.size(), kUuidV4Length);
  EXPECT_EQ(created.value->epoch, 1U);
  EXPECT_EQ(created.value->creator_device_id, alice_id.public_identity.device_id);
  EXPECT_TRUE(created.value->members.contains(alice_id.public_identity.device_id));

  GroupInfo invalid_group;
  EXPECT_EQ(bob.JoinGroup(invalid_group).code, ErrorCode::InvalidArgument);
  invalid_group.group_id = created.value->group_id;
  invalid_group.epoch = 0;
  EXPECT_EQ(bob.JoinGroup(invalid_group).code, ErrorCode::InvalidArgument);

  GroupInfo shared_info = *created.value;
  shared_info.members.insert(bob_id.public_identity.device_id);
  shared_info.members.insert(carol_id.public_identity.device_id);

  ASSERT_TRUE(alice.AddMember(shared_info.group_id, bob_id.public_identity.device_id).ok());
  ASSERT_TRUE(alice.AddMember(shared_info.group_id, carol_id.public_identity.device_id).ok());
  ASSERT_TRUE(bob.JoinGroup(shared_info).ok());
  ASSERT_TRUE(carol.JoinGroup(shared_info).ok());

  const std::vector<PublicIdentity> all_pub = {
      alice_id.public_identity, bob_id.public_identity, carol_id.public_identity};
  RegisterAll(alice, all_pub);
  RegisterAll(bob, all_pub);
  RegisterAll(carol, all_pub);

  // Rejects mismatched device_id during key registration.
  PublicIdentity spoofed = bob_id.public_identity;
  spoofed.device_id = alice_id.public_identity.device_id;
  EXPECT_EQ(alice.RegisterMemberKey(spoofed).code, ErrorCode::VerificationFailed);

  // Rejects blank and oversized text bodies.
  EXPECT_EQ(alice.CreateGroupTextMessage(shared_info.group_id, " \t ").code,
            ErrorCode::InvalidArgument);
  EXPECT_EQ(alice.CreateGroupTextMessage(shared_info.group_id, std::string(4097, 'x')).code,
            ErrorCode::PayloadTooLarge);

  auto env1 = alice.CreateGroupTextMessage(shared_info.group_id, "Team check-in");
  ASSERT_TRUE(env1.ok());
  clock.AdvanceMs(500);

  auto bob_recv1 = bob.ReceiveGroupEnvelope(*env1.value);
  ASSERT_TRUE(bob_recv1.ok());
  EXPECT_EQ(bob_recv1.value->group_id, shared_info.group_id);
  EXPECT_EQ(bob_recv1.value->sender_id, alice_id.public_identity.device_id);
  EXPECT_EQ(bob_recv1.value->epoch, 1U);
  EXPECT_EQ(bob_recv1.value->sender_seq, 1U);
  EXPECT_EQ(bob_recv1.value->lamport_clock, 1U);
  EXPECT_EQ(bob_recv1.value->event_type, firefly::wire::v1::GROUP_EVENT_TEXT);
  EXPECT_EQ(bob_recv1.value->body, "Team check-in");
  EXPECT_EQ(bob_recv1.value->received_at_ms, 1700000000500LL);

  auto carol_recv1 = carol.ReceiveGroupEnvelope(*env1.value);
  ASSERT_TRUE(carol_recv1.ok());
  EXPECT_EQ(carol_recv1.value->body, "Team check-in");

  auto env2 = bob.CreateGroupTextMessage(shared_info.group_id, "Copy that");
  ASSERT_TRUE(env2.ok());
  EXPECT_EQ(env2.value->lamport_clock(), 3U);

  ASSERT_TRUE(alice.ReceiveGroupEnvelope(*env2.value).ok());
  ASSERT_TRUE(carol.ReceiveGroupEnvelope(*env2.value).ok());

  const std::vector<std::string> expected_bodies = {"Team check-in", "Copy that"};
  EXPECT_EQ(ExtractBodies(alice.GetOrderedMessages(shared_info.group_id)), expected_bodies);
  EXPECT_EQ(ExtractBodies(bob.GetOrderedMessages(shared_info.group_id)), expected_bodies);
  EXPECT_EQ(ExtractBodies(carol.GetOrderedMessages(shared_info.group_id)), expected_bodies);
}

TEST(GroupEngineTest, NonMemberCannotDecryptAndMemberCannotForgeAnotherMember) {
  ManualClock clock(1700000000000LL);
  const auto alice_id = CryptoEngine::GenerateIdentity();
  const auto bob_id = CryptoEngine::GenerateIdentity();
  const auto eve_id = CryptoEngine::GenerateIdentity();

  GroupEngine alice(alice_id, clock);
  GroupEngine bob(bob_id, clock);
  GroupEngine eve(eve_id, clock);

  auto created = alice.CreateGroup("Alpha");
  ASSERT_TRUE(created.ok());
  GroupInfo info = *created.value;
  info.members.insert(bob_id.public_identity.device_id);

  ASSERT_TRUE(alice.AddMember(info.group_id, bob_id.public_identity.device_id).ok());
  ASSERT_TRUE(bob.JoinGroup(info).ok());
  RegisterAll(alice, {alice_id.public_identity, bob_id.public_identity, eve_id.public_identity});
  RegisterAll(bob, {alice_id.public_identity, bob_id.public_identity, eve_id.public_identity});
  RegisterAll(eve, {alice_id.public_identity, bob_id.public_identity, eve_id.public_identity});

  // Eve joins with the wrong key and cannot decrypt Alice's message.
  GroupInfo eve_info = info;
  eve_info.current_key = GroupCrypto::GenerateGroupKey();
  eve_info.members.insert(eve_id.public_identity.device_id);
  ASSERT_TRUE(eve.JoinGroup(eve_info).ok());

  auto alice_env = alice.CreateGroupTextMessage(info.group_id, "Confidential");
  ASSERT_TRUE(alice_env.ok());

  EXPECT_EQ(eve.ReceiveGroupEnvelope(*alice_env.value).code, ErrorCode::VerificationFailed);
  EXPECT_EQ(GroupCrypto::VerifyAndDecrypt(alice_id.public_identity, eve_info.current_key,
                                          *alice_env.value)
                .code,
            ErrorCode::VerificationFailed);

  // Even if Eve obtains the real group key, non-member sender is rejected.
  firefly::wire::v1::GroupMessagePayload eve_payload;
  eve_payload.set_group_id(info.group_id);
  eve_payload.set_epoch(1);
  eve_payload.set_sender_seq(1);
  eve_payload.set_lamport_clock(1);
  eve_payload.set_event_type(firefly::wire::v1::GROUP_EVENT_TEXT);
  eve_payload.set_body("Intrusion");
  auto eve_env = GroupCrypto::EncryptAndSign(
      eve_id, info.current_key,
      MakeHeader(info.group_id, eve_id.public_identity.device_id, 1, 1, clock.NowMs()),
      SerializePayload(eve_payload));
  ASSERT_TRUE(eve_env.ok());
  EXPECT_EQ(alice.ReceiveGroupEnvelope(*eve_env.value).code, ErrorCode::VerificationFailed);
  EXPECT_EQ(bob.ReceiveGroupEnvelope(*eve_env.value).code, ErrorCode::VerificationFailed);

  // GroupCrypto::EncryptAndSign rejects mismatched sender_id.
  EXPECT_EQ(GroupCrypto::EncryptAndSign(
                bob_id, info.current_key,
                MakeHeader(info.group_id, alice_id.public_identity.device_id, 1, 2, clock.NowMs()),
                SerializePayload(eve_payload))
                .code,
            ErrorCode::InvalidArgument);

  // Bob signs legitimately with Bob's key, then alters sender_id to impersonate Alice.
  firefly::wire::v1::GroupMessagePayload forge_payload;
  forge_payload.set_group_id(info.group_id);
  forge_payload.set_epoch(1);
  forge_payload.set_sender_seq(1);
  forge_payload.set_lamport_clock(2);
  forge_payload.set_event_type(firefly::wire::v1::GROUP_EVENT_TEXT);
  forge_payload.set_body("Forged as Alice");
  auto forged_env = GroupCrypto::EncryptAndSign(
      bob_id, info.current_key,
      MakeHeader(info.group_id, bob_id.public_identity.device_id, 1, 2, clock.NowMs()),
      SerializePayload(forge_payload));
  ASSERT_TRUE(forged_env.ok());
  forged_env.value->set_sender_id(alice_id.public_identity.device_id);
  EXPECT_EQ(alice.ReceiveGroupEnvelope(*forged_env.value).code, ErrorCode::VerificationFailed);

  // Tampering with ciphertext, nonce, signature, or header fields fails verification.
  {
    auto tampered = *alice_env.value;
    auto ct = tampered.ciphertext();
    ct[0] ^= 0xFF;
    tampered.set_ciphertext(ct);
    EXPECT_EQ(bob.ReceiveGroupEnvelope(tampered).code, ErrorCode::VerificationFailed);
  }
  {
    auto tampered = *alice_env.value;
    auto nonce = tampered.nonce();
    nonce[0] ^= 0x01;
    tampered.set_nonce(nonce);
    EXPECT_EQ(bob.ReceiveGroupEnvelope(tampered).code, ErrorCode::VerificationFailed);
  }
  {
    auto tampered = *alice_env.value;
    auto sig = tampered.signature();
    sig[0] ^= 0x01;
    tampered.set_signature(sig);
    EXPECT_EQ(bob.ReceiveGroupEnvelope(tampered).code, ErrorCode::VerificationFailed);
  }
  {
    auto tampered = *alice_env.value;
    tampered.set_lamport_clock(tampered.lamport_clock() + 1);
    EXPECT_EQ(bob.ReceiveGroupEnvelope(tampered).code, ErrorCode::VerificationFailed);
  }
}

TEST(GroupEngineTest, OutOfOrderArrivalConvergesToIdenticalCausalOrderAndDeduplicates) {
  ManualClock clock(1700000000000LL);
  const auto alice_id = CryptoEngine::GenerateIdentity();
  const auto bob_id = CryptoEngine::GenerateIdentity();
  const auto carol_id = CryptoEngine::GenerateIdentity();

  GroupEngine alice(alice_id, clock);
  GroupEngine bob(bob_id, clock);
  GroupEngine carol(carol_id, clock);

  auto created = alice.CreateGroup("Ordering");
  ASSERT_TRUE(created.ok());
  GroupInfo info = *created.value;
  info.members.insert(bob_id.public_identity.device_id);
  info.members.insert(carol_id.public_identity.device_id);

  ASSERT_TRUE(alice.AddMember(info.group_id, bob_id.public_identity.device_id).ok());
  ASSERT_TRUE(alice.AddMember(info.group_id, carol_id.public_identity.device_id).ok());
  ASSERT_TRUE(bob.JoinGroup(info).ok());
  ASSERT_TRUE(carol.JoinGroup(info).ok());

  const std::vector<PublicIdentity> all_pub = {
      alice_id.public_identity, bob_id.public_identity, carol_id.public_identity};
  RegisterAll(alice, all_pub);
  RegisterAll(bob, all_pub);
  RegisterAll(carol, all_pub);

  // Concurrent messages at lamport=1 with distinct timestamps and sender IDs.
  auto a1 = alice.CreateGroupTextMessage(info.group_id, "A1");
  ASSERT_TRUE(a1.ok());
  clock.AdvanceMs(10);
  auto c1 = carol.CreateGroupTextMessage(info.group_id, "C1");
  ASSERT_TRUE(c1.ok());
  clock.AdvanceMs(10);
  auto b1 = bob.CreateGroupTextMessage(info.group_id, "B1");
  ASSERT_TRUE(b1.ok());

  // Bob receives A1 (lamport becomes 2) and sends B2 (lamport 3).
  clock.AdvanceMs(10);
  ASSERT_TRUE(bob.ReceiveGroupEnvelope(*a1.value).ok());
  auto b2 = bob.CreateGroupTextMessage(info.group_id, "B2");
  ASSERT_TRUE(b2.ok());
  EXPECT_EQ(b2.value->lamport_clock(), 3U);

  // Carol receives B2 first, then B1, then A1, plus duplicates.
  ASSERT_TRUE(carol.ReceiveGroupEnvelope(*b2.value).ok());
  ASSERT_TRUE(carol.ReceiveGroupEnvelope(*b1.value).ok());
  ASSERT_TRUE(carol.ReceiveGroupEnvelope(*a1.value).ok());
  EXPECT_EQ(carol.ReceiveGroupEnvelope(*a1.value).code, ErrorCode::InvalidArgument);
  EXPECT_EQ(carol.ReceiveGroupEnvelope(*c1.value).code, ErrorCode::InvalidArgument);

  // Alice receives in reverse order and duplicates.
  ASSERT_TRUE(alice.ReceiveGroupEnvelope(*b2.value).ok());
  ASSERT_TRUE(alice.ReceiveGroupEnvelope(*c1.value).ok());
  ASSERT_TRUE(alice.ReceiveGroupEnvelope(*b1.value).ok());
  EXPECT_EQ(alice.ReceiveGroupEnvelope(*b2.value).code, ErrorCode::InvalidArgument);

  // Bob receives C1 last.
  ASSERT_TRUE(bob.ReceiveGroupEnvelope(*c1.value).ok());

  const auto alice_msgs = alice.GetOrderedMessages(info.group_id);
  const auto bob_msgs = bob.GetOrderedMessages(info.group_id);
  const auto carol_msgs = carol.GetOrderedMessages(info.group_id);

  ASSERT_EQ(alice_msgs.size(), 4U);
  EXPECT_EQ(ExtractIds(alice_msgs), ExtractIds(bob_msgs));
  EXPECT_EQ(ExtractIds(alice_msgs), ExtractIds(carol_msgs));
  EXPECT_EQ(ExtractBodies(alice_msgs), (std::vector<std::string>{"A1", "C1", "B1", "B2"}));
}

TEST(GroupEngineTest, MissedMessageSyncReconcilesPartitionedMember) {
  ManualClock clock(1700000000000LL);
  const auto alice_id = CryptoEngine::GenerateIdentity();
  const auto bob_id = CryptoEngine::GenerateIdentity();
  const auto carol_id = CryptoEngine::GenerateIdentity();

  GroupEngine alice(alice_id, clock);
  GroupEngine bob(bob_id, clock);
  GroupEngine carol(carol_id, clock);

  auto created = alice.CreateGroup("SyncGroup");
  ASSERT_TRUE(created.ok());
  GroupInfo info = *created.value;
  info.members.insert(bob_id.public_identity.device_id);
  info.members.insert(carol_id.public_identity.device_id);

  ASSERT_TRUE(alice.AddMember(info.group_id, bob_id.public_identity.device_id).ok());
  ASSERT_TRUE(alice.AddMember(info.group_id, carol_id.public_identity.device_id).ok());
  ASSERT_TRUE(bob.JoinGroup(info).ok());
  ASSERT_TRUE(carol.JoinGroup(info).ok());

  const std::vector<PublicIdentity> all_pub = {
      alice_id.public_identity, bob_id.public_identity, carol_id.public_identity};
  RegisterAll(alice, all_pub);
  RegisterAll(bob, all_pub);
  RegisterAll(carol, all_pub);

  // Alice and Bob exchange M1 and M2 while Carol is partitioned and creates M3.
  auto m1 = alice.CreateGroupTextMessage(info.group_id, "Before partition 1");
  ASSERT_TRUE(m1.ok());
  ASSERT_TRUE(bob.ReceiveGroupEnvelope(*m1.value).ok());
  clock.AdvanceMs(100);
  auto m2 = bob.CreateGroupTextMessage(info.group_id, "Before partition 2");
  ASSERT_TRUE(m2.ok());
  ASSERT_TRUE(alice.ReceiveGroupEnvelope(*m2.value).ok());
  clock.AdvanceMs(100);
  auto m3 = carol.CreateGroupTextMessage(info.group_id, "During partition");
  ASSERT_TRUE(m3.ok());

  // Rotate key on Alice and Bob after M1/M2; Carol later receives epoch 2 key and syncs both epochs.
  auto epoch2_key = alice.RotateGroupKey(info.group_id);
  ASSERT_TRUE(epoch2_key.ok());
  GroupInfo epoch2_info = info;
  epoch2_info.epoch = 2;
  epoch2_info.current_key = *epoch2_key.value;
  ASSERT_TRUE(bob.JoinGroup(epoch2_info).ok());
  clock.AdvanceMs(100);
  auto m4 = alice.CreateGroupTextMessage(info.group_id, "After rotation");
  ASSERT_TRUE(m4.ok());
  ASSERT_TRUE(bob.ReceiveGroupEnvelope(*m4.value).ok());
  ASSERT_TRUE(carol.JoinGroup(epoch2_info).ok());

  auto alice_digest = alice.BuildSyncDigest(info.group_id);
  auto carol_digest = carol.BuildSyncDigest(info.group_id);
  ASSERT_TRUE(alice_digest.ok());
  ASSERT_TRUE(carol_digest.ok());
  EXPECT_EQ(alice_digest.value->vector_clock.at(alice_id.public_identity.device_id), 2U);
  EXPECT_EQ(alice_digest.value->vector_clock.at(bob_id.public_identity.device_id), 1U);
  EXPECT_EQ(carol_digest.value->vector_clock.at(carol_id.public_identity.device_id), 1U);

  const auto missing_for_carol = alice.ComputeMissingEnvelopes(info.group_id, *carol_digest.value);
  ASSERT_EQ(missing_for_carol.size(), 3U);
  EXPECT_EQ(missing_for_carol[0].message_id(), m1.value->message_id());
  EXPECT_EQ(missing_for_carol[1].message_id(), m2.value->message_id());
  EXPECT_EQ(missing_for_carol[2].message_id(), m4.value->message_id());

  for (const auto& env : missing_for_carol) {
    ASSERT_TRUE(carol.ReceiveGroupEnvelope(env).ok());
  }

  const auto missing_for_alice = carol.ComputeMissingEnvelopes(info.group_id, *alice_digest.value);
  ASSERT_EQ(missing_for_alice.size(), 1U);
  EXPECT_EQ(missing_for_alice[0].message_id(), m3.value->message_id());
  ASSERT_TRUE(alice.ReceiveGroupEnvelope(missing_for_alice[0]).ok());
  ASSERT_TRUE(bob.ReceiveGroupEnvelope(missing_for_alice[0]).ok());

  EXPECT_EQ(ExtractIds(alice.GetOrderedMessages(info.group_id)),
            ExtractIds(carol.GetOrderedMessages(info.group_id)));
  EXPECT_EQ(ExtractIds(alice.GetOrderedMessages(info.group_id)),
            ExtractIds(bob.GetOrderedMessages(info.group_id)));
  EXPECT_EQ(alice.GetOrderedMessages(info.group_id).size(), 4U);
}

TEST(GroupEngineTest, RemoveMemberRotatesKeyAndBlocksFutureEpochDecryption) {
  ManualClock clock(1700000000000LL);
  const auto alice_id = CryptoEngine::GenerateIdentity();
  const auto bob_id = CryptoEngine::GenerateIdentity();
  const auto carol_id = CryptoEngine::GenerateIdentity();

  GroupEngine alice(alice_id, clock);
  GroupEngine bob(bob_id, clock);
  GroupEngine carol(carol_id, clock);

  auto created = alice.CreateGroup("SecretTeam");
  ASSERT_TRUE(created.ok());
  GroupInfo info = *created.value;
  const auto epoch1_key = info.current_key;
  info.members.insert(bob_id.public_identity.device_id);
  info.members.insert(carol_id.public_identity.device_id);

  ASSERT_TRUE(alice.AddMember(info.group_id, bob_id.public_identity.device_id).ok());
  ASSERT_TRUE(alice.AddMember(info.group_id, carol_id.public_identity.device_id).ok());
  ASSERT_TRUE(bob.JoinGroup(info).ok());
  ASSERT_TRUE(carol.JoinGroup(info).ok());

  const std::vector<PublicIdentity> all_pub = {
      alice_id.public_identity, bob_id.public_identity, carol_id.public_identity};
  RegisterAll(alice, all_pub);
  RegisterAll(bob, all_pub);
  RegisterAll(carol, all_pub);

  auto env1 = alice.CreateGroupTextMessage(info.group_id, "Before removal");
  ASSERT_TRUE(env1.ok());
  EXPECT_EQ(env1.value->epoch(), 1U);
  ASSERT_TRUE(bob.ReceiveGroupEnvelope(*env1.value).ok());
  ASSERT_TRUE(carol.ReceiveGroupEnvelope(*env1.value).ok());

  EXPECT_EQ(alice.RemoveMember(info.group_id, "nonexistent").code, ErrorCode::NotFound);

  auto epoch2_key = alice.RemoveMember(info.group_id, carol_id.public_identity.device_id);
  ASSERT_TRUE(epoch2_key.ok());
  EXPECT_NE(*epoch2_key.value, epoch1_key);

  // Carol can no longer send messages accepted by Alice even on epoch 1.
  auto carol_msg = carol.CreateGroupTextMessage(info.group_id, "Still here?");
  ASSERT_TRUE(carol_msg.ok());
  EXPECT_EQ(alice.ReceiveGroupEnvelope(*carol_msg.value).code, ErrorCode::VerificationFailed);

  // Alice sends on epoch 2; Carol cannot decrypt with epoch 1 key or unknown epoch.
  auto env2 = alice.CreateGroupTextMessage(info.group_id, "After removal");
  ASSERT_TRUE(env2.ok());
  EXPECT_EQ(env2.value->epoch(), 2U);
  EXPECT_EQ(carol.ReceiveGroupEnvelope(*env2.value).code, ErrorCode::NotFound);
  EXPECT_EQ(GroupCrypto::VerifyAndDecrypt(alice_id.public_identity, epoch1_key, *env2.value).code,
            ErrorCode::VerificationFailed);

  // Remaining member Bob receives epoch 2 key and decrypts the new message.
  GroupInfo epoch2_info = info;
  epoch2_info.members.erase(carol_id.public_identity.device_id);
  epoch2_info.epoch = 2;
  epoch2_info.current_key = *epoch2_key.value;
  ASSERT_TRUE(bob.JoinGroup(epoch2_info).ok());

  auto bob_recv2 = bob.ReceiveGroupEnvelope(*env2.value);
  ASSERT_TRUE(bob_recv2.ok());
  EXPECT_EQ(bob_recv2.value->epoch, 2U);
  EXPECT_EQ(bob_recv2.value->body, "After removal");
}

TEST(GroupEngineTest, LeaveGroupClearsStateAndRejectsMalformedOrExpiredEnvelopes) {
  ManualClock clock(1700000000000LL);
  const int64_t ttl_ms = 60000;
  const auto alice_id = CryptoEngine::GenerateIdentity();
  const auto bob_id = CryptoEngine::GenerateIdentity();

  GroupEngine alice(alice_id, clock, ttl_ms);
  GroupEngine bob(bob_id, clock, ttl_ms);

  auto created = alice.CreateGroup("Ephemeral");
  ASSERT_TRUE(created.ok());
  GroupInfo info = *created.value;
  info.members.insert(bob_id.public_identity.device_id);
  ASSERT_TRUE(alice.AddMember(info.group_id, bob_id.public_identity.device_id).ok());
  ASSERT_TRUE(bob.JoinGroup(info).ok());
  RegisterAll(alice, {alice_id.public_identity, bob_id.public_identity});
  RegisterAll(bob, {alice_id.public_identity, bob_id.public_identity});

  auto msg1 = alice.CreateGroupTextMessage(info.group_id, "Hello Bob");
  ASSERT_TRUE(msg1.ok());
  ASSERT_TRUE(bob.ReceiveGroupEnvelope(*msg1.value).ok());

  // Leaving clears local group state and rejects subsequent operations.
  ASSERT_TRUE(bob.LeaveGroup(info.group_id).ok());
  EXPECT_EQ(bob.LeaveGroup(info.group_id).code, ErrorCode::NotFound);
  EXPECT_TRUE(bob.GetOrderedMessages(info.group_id).empty());
  EXPECT_EQ(bob.BuildSyncDigest(info.group_id).code, ErrorCode::NotFound);
  EXPECT_TRUE(bob.ComputeMissingEnvelopes(info.group_id, GroupSyncDigest{info.group_id, {}, {}})
                  .empty());
  EXPECT_EQ(bob.CreateGroupTextMessage(info.group_id, "Ghost").code, ErrorCode::NotFound);
  EXPECT_EQ(bob.ReceiveGroupEnvelope(*msg1.value).code, ErrorCode::NotFound);
  EXPECT_EQ(bob.RotateGroupKey(info.group_id).code, ErrorCode::NotFound);

  // Re-join Bob to test malformed and expired envelope rejections.
  ASSERT_TRUE(bob.JoinGroup(info).ok());

  // Unknown group.
  {
    auto bad = *msg1.value;
    bad.set_group_id(CryptoEngine::GenerateUuidV4());
    EXPECT_EQ(bob.ReceiveGroupEnvelope(bad).code, ErrorCode::NotFound);
  }
  // Wrong protocol version.
  {
    auto bad = *msg1.value;
    bad.set_protocol_version(kProtocolVersion + 1);
    EXPECT_EQ(bob.ReceiveGroupEnvelope(bad).code, ErrorCode::InvalidArgument);
  }
  // Missing required header fields and epoch 0.
  {
    auto bad = *msg1.value;
    bad.set_message_id("");
    EXPECT_EQ(bob.ReceiveGroupEnvelope(bad).code, ErrorCode::InvalidArgument);
  }
  {
    auto bad = *msg1.value;
    bad.set_epoch(0);
    EXPECT_EQ(bob.ReceiveGroupEnvelope(bad).code, ErrorCode::InvalidArgument);
  }
  // Invalid expiry window.
  {
    auto bad = *msg1.value;
    bad.set_expires_at_ms(bad.created_at_ms());
    EXPECT_EQ(bob.ReceiveGroupEnvelope(bad).code, ErrorCode::InvalidArgument);
  }
  // Member added without registered public key.
  {
    const auto charlie_id = CryptoEngine::GenerateIdentity();
    ASSERT_TRUE(bob.AddMember(info.group_id, charlie_id.public_identity.device_id).ok());
    firefly::wire::v1::GroupMessagePayload payload;
    payload.set_group_id(info.group_id);
    payload.set_epoch(1);
    payload.set_sender_seq(1);
    payload.set_lamport_clock(1);
    payload.set_event_type(firefly::wire::v1::GROUP_EVENT_TEXT);
    payload.set_body("Unregistered key");
    auto env = GroupCrypto::EncryptAndSign(
        charlie_id, info.current_key,
        MakeHeader(info.group_id, charlie_id.public_identity.device_id, 1, 1, clock.NowMs()),
        SerializePayload(payload));
    ASSERT_TRUE(env.ok());
    EXPECT_EQ(bob.ReceiveGroupEnvelope(*env.value).code, ErrorCode::UnknownContact);
  }
  // Mismatched inner payload fields (validly encrypted & signed by Alice).
  {
    firefly::wire::v1::GroupMessagePayload bad_payload;
    bad_payload.set_group_id(info.group_id);
    bad_payload.set_epoch(99);
    bad_payload.set_sender_seq(2);
    bad_payload.set_lamport_clock(5);
    bad_payload.set_event_type(firefly::wire::v1::GROUP_EVENT_TEXT);
    bad_payload.set_body("Epoch mismatch");
    auto env = GroupCrypto::EncryptAndSign(
        alice_id, info.current_key,
        MakeHeader(info.group_id, alice_id.public_identity.device_id, 1, 5, clock.NowMs()),
        SerializePayload(bad_payload));
    ASSERT_TRUE(env.ok());
    EXPECT_EQ(bob.ReceiveGroupEnvelope(*env.value).code, ErrorCode::VerificationFailed);
  }
  // Invalid inner protobuf bytes (validly encrypted & signed by Alice).
  {
    const std::vector<uint8_t> garbage = {0xFF, 0xFF, 0xFF, 0x7F};
    auto env = GroupCrypto::EncryptAndSign(
        alice_id, info.current_key,
        MakeHeader(info.group_id, alice_id.public_identity.device_id, 1, 6, clock.NowMs()),
        garbage);
    ASSERT_TRUE(env.ok());
    EXPECT_EQ(bob.ReceiveGroupEnvelope(*env.value).code, ErrorCode::VerificationFailed);
  }
  // Blank text body in decrypted payload.
  {
    firefly::wire::v1::GroupMessagePayload blank_payload;
    blank_payload.set_group_id(info.group_id);
    blank_payload.set_epoch(1);
    blank_payload.set_sender_seq(3);
    blank_payload.set_lamport_clock(7);
    blank_payload.set_event_type(firefly::wire::v1::GROUP_EVENT_TEXT);
    blank_payload.set_body("   ");
    auto env = GroupCrypto::EncryptAndSign(
        alice_id, info.current_key,
        MakeHeader(info.group_id, alice_id.public_identity.device_id, 1, 7, clock.NowMs()),
        SerializePayload(blank_payload));
    ASSERT_TRUE(env.ok());
    EXPECT_EQ(bob.ReceiveGroupEnvelope(*env.value).code, ErrorCode::InvalidArgument);
  }
  // Bad cryptographic field lengths.
  {
    firefly::wire::v1::GroupEnvelope short_env;
    EXPECT_EQ(GroupCrypto::VerifyAndDecrypt(alice_id.public_identity, info.current_key, short_env)
                  .code,
              ErrorCode::VerificationFailed);
  }
  // Expired envelope.
  {
    auto fresh = alice.CreateGroupTextMessage(info.group_id, "Expiring soon");
    ASSERT_TRUE(fresh.ok());
    clock.AdvanceMs(ttl_ms);
    EXPECT_EQ(bob.ReceiveGroupEnvelope(*fresh.value).code, ErrorCode::InvalidArgument);
  }
}

}  // namespace
}  // namespace firefly

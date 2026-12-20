#include "test_harness.hpp"

#include <gtest/gtest.h>

#include <string>
#include <vector>

namespace firefly::testing {
namespace {

TEST(MeshScenariosTest, TwoDevicesDirectDelivery) {
  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice");
  auto& bob = mesh.AddNode("Bob");
  const auto a = alice.node->Id();
  const auto b = bob.node->Id();

  mesh.MutualTrust(a, b);
  mesh.Connect(a, b);

  auto sent = alice.node->SendTextMessage(b, "Hello Bob!");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();

  ASSERT_EQ(bob.sink.received.size(), 1U);
  EXPECT_EQ(bob.sink.received[0].text_body, "Hello Bob!");
  EXPECT_EQ(bob.sink.received[0].hop_count, 0U);
  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Delivered);
  EXPECT_EQ(ToString(MessageState::Delivered), "Delivered");
}

TEST(MeshScenariosTest, ThreeDeviceChainMultiHop) {
  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice");
  auto& bob = mesh.AddNode("Bob");
  auto& charlie = mesh.AddNode("Charlie");
  const auto a = alice.node->Id();
  const auto b = bob.node->Id();
  const auto c = charlie.node->Id();

  mesh.MutualTrust(a, c);
  mesh.Connect(a, b);
  mesh.Connect(b, c);

  auto sent = alice.node->SendTextMessage(c, "Multi-hop hello");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();

  ASSERT_EQ(charlie.sink.received.size(), 1U);
  EXPECT_EQ(charlie.sink.received[0].text_body, "Multi-hop hello");
  EXPECT_EQ(charlie.sink.received[0].hop_count, 1U);
  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Delivered);
  EXPECT_EQ(bob.node->Stats().messages_relayed, 2U);  // Forward text + reverse receipt.
}

TEST(MeshScenariosTest, IntermediateDisconnectDiscoversAlternativeRoute) {
  // Topology from spec: Alice - Bob - Charlie - David, with Bob - Emily - David and Alice - Frank - David.
  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice");
  auto& bob = mesh.AddNode("Bob");
  auto& charlie = mesh.AddNode("Charlie");
  auto& emily = mesh.AddNode("Emily");
  auto& frank = mesh.AddNode("Frank");
  auto& david = mesh.AddNode("David");
  const auto a = alice.node->Id();
  const auto b = bob.node->Id();
  const auto c = charlie.node->Id();
  const auto e = emily.node->Id();
  const auto f = frank.node->Id();
  const auto d = david.node->Id();

  mesh.MutualTrust(a, d);
  mesh.Connect(a, b);
  mesh.Connect(b, c);
  mesh.Connect(c, d);
  // Disconnect Charlie before sending; add alternate routes.
  mesh.Disconnect(b, c);
  mesh.Disconnect(c, d);
  mesh.Connect(b, e);
  mesh.Connect(e, d);
  mesh.Connect(a, f);
  mesh.Connect(f, d);

  auto sent = alice.node->SendTextMessage(d, "Rerouted around Charlie");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();

  ASSERT_EQ(david.sink.received.size(), 1U);
  EXPECT_EQ(david.sink.received[0].text_body, "Rerouted around Charlie");
  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Delivered);

  // Also test dynamic reroute after a link drops while queued at Bob.
  mesh.Disconnect(b, e);
  mesh.Disconnect(a, f);
  mesh.Disconnect(e, d);
  mesh.Disconnect(f, d);
  auto sent2 = alice.node->SendTextMessage(d, "Wait for new route");
  ASSERT_TRUE(sent2.ok());
  mesh.DeliverAll();
  EXPECT_EQ(david.sink.received.size(), 1U);
  EXPECT_EQ(alice.node->GetMessageState(*sent2.value), MessageState::Relayed);

  // Connect Bob -> Emily -> David after Charlie stays offline.
  mesh.Connect(b, e);
  mesh.Connect(e, d);
  mesh.DeliverAll();
  ASSERT_EQ(david.sink.received.size(), 2U);
  EXPECT_EQ(david.sink.received[1].text_body, "Wait for new route");
  EXPECT_EQ(alice.node->GetMessageState(*sent2.value), MessageState::Delivered);
}

TEST(MeshScenariosTest, RecipientOfflineRemainsQueuedAndDeliversOnReconnect) {
  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice");
  auto& bob = mesh.AddNode("Bob");
  const auto a = alice.node->Id();
  const auto b = bob.node->Id();

  mesh.MutualTrust(a, b);
  auto sent = alice.node->SendTextMessage(b, "Stored offline");
  ASSERT_TRUE(sent.ok());
  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Queued);
  EXPECT_TRUE(bob.sink.received.empty());

  mesh.clock.AdvanceMs(30000);
  mesh.Connect(a, b);
  mesh.DeliverAll();

  ASSERT_EQ(bob.sink.received.size(), 1U);
  EXPECT_EQ(bob.sink.received[0].text_body, "Stored offline");
  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Delivered);
}

TEST(MeshScenariosTest, MultipleRoutesDeduplicatedToSingleDisplay) {
  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice");
  auto& r1 = mesh.AddNode("Relay1");
  auto& r2 = mesh.AddNode("Relay2");
  auto& bob = mesh.AddNode("Bob");
  const auto a = alice.node->Id();
  const auto b = bob.node->Id();

  mesh.MutualTrust(a, b);
  mesh.Connect(a, r1.node->Id());
  mesh.Connect(a, r2.node->Id());
  mesh.Connect(r1.node->Id(), b);
  mesh.Connect(r2.node->Id(), b);

  auto sent = alice.node->SendTextMessage(b, "Diamond route");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();

  EXPECT_EQ(bob.sink.received.size(), 1U);
  EXPECT_GE(bob.node->Stats().dropped_duplicate, 1U);
  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Delivered);
}

TEST(MeshScenariosTest, MaxHopsStopsForwarding) {
  NodeConfig alice_cfg;
  alice_cfg.default_max_hops = 1;

  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice", alice_cfg);
  auto& b1 = mesh.AddNode("B1");
  auto& b2 = mesh.AddNode("B2");
  auto& dest = mesh.AddNode("Dest");

  mesh.MutualTrust(alice.node->Id(), dest.node->Id());
  mesh.Connect(alice.node->Id(), b1.node->Id());
  mesh.Connect(b1.node->Id(), b2.node->Id());
  mesh.Connect(b2.node->Id(), dest.node->Id());

  auto sent = alice.node->SendTextMessage(dest.node->Id(), "Too far");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();

  EXPECT_TRUE(dest.sink.received.empty());
  EXPECT_GE(b2.node->Stats().dropped_max_hops, 1U);
}

TEST(MeshScenariosTest, MessageExpiresRemovedFromQueues) {
  NodeConfig short_ttl;
  short_ttl.default_ttl_ms = 5000;

  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice", short_ttl);
  auto& relay = mesh.AddNode("Relay");
  auto& bob = mesh.AddNode("Bob");

  mesh.MutualTrust(alice.node->Id(), bob.node->Id());
  mesh.Connect(alice.node->Id(), relay.node->Id());

  auto sent = alice.node->SendTextMessage(bob.node->Id(), "Ephemeral");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();
  ASSERT_EQ(relay.storage.ListRelay().size(), 1U);

  mesh.clock.AdvanceMs(6000);
  mesh.TickAll();

  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Expired);
  EXPECT_TRUE(relay.storage.ListRelay().empty());
  EXPECT_EQ(relay.storage.TotalRelayBytes(), 0U);

  // Connecting Bob after expiration must not deliver the expired message.
  mesh.Connect(relay.node->Id(), bob.node->Id());
  mesh.DeliverAll();
  EXPECT_TRUE(bob.sink.received.empty());
}

TEST(MeshScenariosTest, CrashRecoveryRestoresOutgoingAndRelayQueues) {
  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice");
  auto& relay = mesh.AddNode("Relay");
  auto& bob = mesh.AddNode("Bob");
  const auto a = alice.node->Id();
  const auto r = relay.node->Id();
  const auto b = bob.node->Id();

  mesh.MutualTrust(a, b);
  // Queue outgoing message at Alice while offline, then simulate crash while in Sending state.
  auto sent_a = alice.node->SendTextMessage(b, "Recover me");
  ASSERT_TRUE(sent_a.ok());
  auto rec = alice.storage.GetOutgoing(*sent_a.value);
  ASSERT_TRUE(rec.has_value());
  rec->state = MessageState::Sending;
  alice.storage.UpsertOutgoing(*rec);

  mesh.CrashAndRestart(a);
  EXPECT_EQ(alice.node->GetMessageState(*sent_a.value), MessageState::Queued);

  // Connect Alice -> Relay so Relay stores the encrypted packet, then crash Relay before Bob joins.
  mesh.Connect(a, r);
  mesh.DeliverAll();
  ASSERT_EQ(relay.storage.ListRelay().size(), 1U);

  mesh.CrashAndRestart(r);
  ASSERT_EQ(relay.storage.ListRelay().size(), 1U);

  // Now Bob connects to recovered Relay.
  mesh.Connect(r, b);
  mesh.DeliverAll();

  ASSERT_EQ(bob.sink.received.size(), 1U);
  EXPECT_EQ(bob.sink.received[0].text_body, "Recover me");
  EXPECT_EQ(alice.node->GetMessageState(*sent_a.value), MessageState::Delivered);
}

TEST(MeshScenariosTest, NetworkPartitionWaitsAndDeliversAfterReconnect) {
  VirtualMesh mesh;
  auto& a1 = mesh.AddNode("A1");
  auto& a2 = mesh.AddNode("A2");
  auto& b1 = mesh.AddNode("B1");
  auto& b2 = mesh.AddNode("B2");

  mesh.MutualTrust(a1.node->Id(), b2.node->Id());
  mesh.Connect(a1.node->Id(), a2.node->Id());
  mesh.Connect(b1.node->Id(), b2.node->Id());

  // Partitioned: group A and group B have no bridge.
  mesh.Partition({a1.node->Id(), a2.node->Id()}, {b1.node->Id(), b2.node->Id()});

  auto sent = a1.node->SendTextMessage(b2.node->Id(), "Across partition");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();
  EXPECT_TRUE(b2.sink.received.empty());
  EXPECT_EQ(a2.storage.ListRelay().size(), 1U);

  // Reconnect bridge between A2 and B1.
  mesh.HealAll({a2.node->Id()}, {b1.node->Id()});
  mesh.DeliverAll();

  ASSERT_EQ(b2.sink.received.size(), 1U);
  EXPECT_EQ(b2.sink.received[0].text_body, "Across partition");
  EXPECT_EQ(a1.node->GetMessageState(*sent.value), MessageState::Delivered);
}

TEST(MeshScenariosTest, RelayStorageEvictionPoliciesEnforced) {
  auto make_relay_packet = [&](const IdentityKeyPair& sender, const PublicIdentity& recipient,
                               int64_t created_ms, int64_t expires_ms, uint32_t hop_count,
                               const std::string& pad) {
    firefly::wire::v1::InnerPayload inner;
    inner.set_sequence_number(1);
    inner.mutable_text()->set_body(pad);
    std::string inner_bytes;
    inner.SerializeToString(&inner_bytes);

    firefly::wire::v1::MessageEnvelope hdr;
    hdr.set_protocol_version(kProtocolVersion);
    hdr.set_message_id(CryptoEngine::GenerateUuidV4());
    hdr.set_sender_id(sender.public_identity.device_id);
    hdr.set_recipient_id(recipient.device_id);
    hdr.set_created_at_ms(created_ms);
    hdr.set_expires_at_ms(expires_ms);
    hdr.set_hop_count(hop_count);
    hdr.set_max_hops(8);
    hdr.set_payload_type(firefly::wire::v1::PAYLOAD_TYPE_TEXT);

    auto env = CryptoEngine::EncryptAndSign(
        sender, recipient, hdr, std::vector<uint8_t>(inner_bytes.begin(), inner_bytes.end()));
    EXPECT_TRUE(env.ok());
    firefly::wire::v1::MeshPacket pkt;
    *pkt.mutable_envelope() = *env.value;
    std::string raw;
    pkt.SerializeToString(&raw);
    return std::make_pair(hdr.message_id(), std::vector<uint8_t>(raw.begin(), raw.end()));
  };

  const auto sender = CryptoEngine::GenerateIdentity();
  const auto recipient = CryptoEngine::GenerateIdentity();
  const std::string pad(200, 'P');

  auto test_policy = [&](EvictionPolicy policy, uint32_t hop1, uint32_t hop2, uint32_t hop3,
                         int64_t exp1, int64_t exp2, int64_t exp3, int expected_evicted_index) {
    ManualClock clock(1700000000000LL);
    InMemoryStorage storage;
    class NullTransport final : public ITransport {
     public:
      bool SendPacket(const DeviceId&, const std::vector<uint8_t>&) override { return false; }
      std::vector<PeerInfo> ConnectedPeers() const override { return {}; }
    } transport;

    auto p1 = make_relay_packet(sender, recipient.public_identity, clock.NowMs(), exp1, hop1, pad);
    auto p2 = make_relay_packet(sender, recipient.public_identity, clock.NowMs(), exp2, hop2, pad);
    auto p3 = make_relay_packet(sender, recipient.public_identity, clock.NowMs(), exp3, hop3, pad);

    NodeConfig cfg;
    cfg.relay_eviction_policy = policy;
    cfg.max_relay_storage_bytes = p1.second.size() + p2.second.size();  // Fit at most 2.
    MeshNode relay(CryptoEngine::GenerateIdentity(), cfg, storage, transport, clock);

    relay.OnPacketReceived(sender.public_identity.device_id, p1.second);
    clock.AdvanceMs(10);
    relay.OnPacketReceived(sender.public_identity.device_id, p2.second);
    clock.AdvanceMs(10);
    relay.OnPacketReceived(sender.public_identity.device_id, p3.second);

    EXPECT_LE(storage.TotalRelayBytes(), cfg.max_relay_storage_bytes);
    EXPECT_EQ(relay.Stats().evicted_relay_messages, 1U);
    const std::vector<MessageId> ids = {p1.first, p2.first, p3.first};
    EXPECT_FALSE(storage.GetRelay(ids[expected_evicted_index]).has_value());
  };

  const int64_t base = 1700000000000LL;
  // DropOldest evicts p1 (index 0).
  test_policy(EvictionPolicy::DropOldest, 0, 0, 0, base + 10000, base + 20000, base + 30000, 0);
  // DropShortestRemainingTtl evicts p2 (index 1).
  test_policy(EvictionPolicy::DropShortestRemainingTtl, 0, 0, 0, base + 50000, base + 5000,
              base + 60000, 1);
  // DropHighestHopCount evicts p2 (index 1).
  test_policy(EvictionPolicy::DropHighestHopCount, 1, 6, 2, base + 50000, base + 50000,
              base + 50000, 1);
}

TEST(MeshScenariosTest, RelayCannotReadOrTamperPlaintext) {
  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice");
  auto& relay = mesh.AddNode("Relay");
  auto& bob = mesh.AddNode("Bob");
  const auto a = alice.node->Id();
  const auto r = relay.node->Id();
  const auto b = bob.node->Id();

  const std::string secret_text = "ULTRA_SECRET_COORDINATES_49_2827";
  bool saw_plaintext_on_wire = false;
  mesh.wiretap = [&](const WirePacket& pkt) {
    std::string raw(pkt.bytes.begin(), pkt.bytes.end());
    if (raw.find(secret_text) != std::string::npos) {
      saw_plaintext_on_wire = true;
    }
  };

  mesh.MutualTrust(a, b);
  mesh.Connect(a, r);
  mesh.Connect(r, b);

  auto sent = alice.node->SendTextMessage(b, secret_text);
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();

  EXPECT_FALSE(saw_plaintext_on_wire);
  ASSERT_EQ(bob.sink.received.size(), 1U);
  EXPECT_EQ(bob.sink.received[0].text_body, secret_text);

  // Relay cannot decrypt stored envelope even using its own private key.
  auto stored = relay.storage.GetRelay(*sent.value);
  ASSERT_TRUE(stored.has_value());
  std::string relay_raw(stored->serialized_packet.begin(), stored->serialized_packet.end());
  EXPECT_EQ(relay_raw.find(secret_text), std::string::npos);

  firefly::wire::v1::MeshPacket pkt;
  ASSERT_TRUE(pkt.ParseFromArray(stored->serialized_packet.data(),
                                 static_cast<int>(stored->serialized_packet.size())));
  EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(relay.identity, alice.identity.public_identity,
                                              pkt.envelope())
                   .ok());

  // Relay tampering with message_id or ciphertext is rejected at Bob.
  auto tampered_id_pkt = pkt;
  tampered_id_pkt.mutable_envelope()->set_message_id(CryptoEngine::GenerateUuidV4());
  std::string tampered_id_bytes;
  tampered_id_pkt.SerializeToString(&tampered_id_bytes);
  bob.node->OnPacketReceived(r,
                             std::vector<uint8_t>(tampered_id_bytes.begin(), tampered_id_bytes.end()));

  auto tampered_ct_pkt = pkt;
  tampered_ct_pkt.mutable_envelope()->set_message_id(CryptoEngine::GenerateUuidV4());
  auto ct = tampered_ct_pkt.envelope().ciphertext();
  ct[0] ^= 0x55;
  tampered_ct_pkt.mutable_envelope()->set_ciphertext(ct);
  std::string tampered_ct_bytes;
  tampered_ct_pkt.SerializeToString(&tampered_ct_bytes);
  bob.node->OnPacketReceived(r,
                             std::vector<uint8_t>(tampered_ct_bytes.begin(), tampered_ct_bytes.end()));

  EXPECT_EQ(bob.sink.received.size(), 1U);
  EXPECT_GE(bob.node->Stats().dropped_auth_failed, 2U);
}

TEST(MeshScenariosTest, MalformedMessagesRejectedWithoutCrash) {
  NodeConfig cfg;
  cfg.rate_limit_packets_per_sec = 0.0;
  cfg.rate_limit_burst = 10.0;

  VirtualMesh mesh;
  auto& bob = mesh.AddNode("Bob", cfg);
  auto& alice = mesh.AddNode("Alice");
  bob.node->AddContact({alice.identity.public_identity, "Alice", true, false});

  // Empty & garbage bytes.
  bob.node->OnPacketReceived("p", {});
  bob.node->OnPacketReceived("p", {0xFF, 0xFE, 0xFD, 0xFC});
  // Empty MeshPacket (content not set).
  firefly::wire::v1::MeshPacket empty_pkt;
  std::string empty_bytes;
  empty_pkt.SerializeToString(&empty_bytes);
  bob.node->OnPacketReceived("p", std::vector<uint8_t>(empty_bytes.begin(), empty_bytes.end()));

  // Bad version envelope.
  firefly::wire::v1::MeshPacket bad_ver;
  bad_ver.mutable_envelope()->set_protocol_version(99);
  std::string bv;
  bad_ver.SerializeToString(&bv);
  bob.node->OnPacketReceived("p", std::vector<uint8_t>(bv.begin(), bv.end()));

  // Clock skew far in the future.
  firefly::wire::v1::InnerPayload inner;
  inner.set_sequence_number(1);
  inner.mutable_text()->set_body("future");
  std::string inner_s;
  inner.SerializeToString(&inner_s);
  firefly::wire::v1::MessageEnvelope hdr;
  hdr.set_protocol_version(kProtocolVersion);
  hdr.set_message_id(CryptoEngine::GenerateUuidV4());
  hdr.set_sender_id(alice.node->Id());
  hdr.set_recipient_id(bob.node->Id());
  hdr.set_created_at_ms(mesh.clock.NowMs() + 3600000LL);
  hdr.set_expires_at_ms(mesh.clock.NowMs() + 7200000LL);
  hdr.set_max_hops(8);
  hdr.set_payload_type(firefly::wire::v1::PAYLOAD_TYPE_TEXT);
  auto future_env = CryptoEngine::EncryptAndSign(
      alice.identity, bob.identity.public_identity, hdr,
      std::vector<uint8_t>(inner_s.begin(), inner_s.end()));
  ASSERT_TRUE(future_env.ok());
  firefly::wire::v1::MeshPacket fp;
  *fp.mutable_envelope() = *future_env.value;
  std::string fps;
  fp.SerializeToString(&fps);
  bob.node->OnPacketReceived("p", std::vector<uint8_t>(fps.begin(), fps.end()));

  // Unknown contact and max text payload size checks when sending.
  std::string huge(cfg.max_text_payload_bytes + 1, 'X');
  EXPECT_EQ(alice.node->SendTextMessage(bob.node->Id(), "hi").code, ErrorCode::UnknownContact);
  alice.node->AddContact({bob.identity.public_identity, "Bob", true, false});
  EXPECT_EQ(alice.node->SendTextMessage(bob.node->Id(), huge).code, ErrorCode::PayloadTooLarge);

  // Trigger rate limiter on peer "flooder".
  for (int i = 0; i < 15; ++i) {
    bob.node->OnPacketReceived("flooder", {0x01, 0x02});
  }

  EXPECT_GE(bob.node->Stats().dropped_malformed, 5U);
  EXPECT_GE(bob.node->Stats().dropped_rate_limited, 1U);
  EXPECT_TRUE(bob.sink.received.empty());
}

TEST(MeshScenariosTest, ReadReceiptNonRelayingPeerBeaconsAndBlocking) {
  NodeConfig alice_cfg;
  NodeConfig bob_cfg;
  bob_cfg.send_read_receipts = true;
  bob_cfg.relay_enabled = false;

  VirtualMesh mesh;
  auto& alice = mesh.AddNode("Alice", alice_cfg);
  auto& bob = mesh.AddNode("Bob", bob_cfg);
  auto& carol = mesh.AddNode("Carol");
  const auto a = alice.node->Id();
  const auto b = bob.node->Id();
  const auto c = carol.node->Id();

  mesh.MutualTrust(a, b);
  mesh.MutualTrust(a, c);
  mesh.Connect(a, b);
  mesh.Connect(b, c);

  // Peer beacon validation & update.
  auto beacon_bytes = bob.node->CreatePeerBeacon(85);
  alice.node->OnPacketReceived(b, beacon_bytes);
  auto peer_b = alice.storage.GetPeer(b);
  ASSERT_TRUE(peer_b.has_value());
  EXPECT_FALSE(peer_b->relay_enabled);

  // Direct delivery to non-relaying Bob succeeds and read receipt transitions state to Read.
  auto sent = alice.node->SendTextMessage(b, "Please read");
  ASSERT_TRUE(sent.ok());
  mesh.DeliverAll();
  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Delivered);
  ASSERT_TRUE(bob.node->MarkMessageRead(*sent.value).ok());
  mesh.DeliverAll();
  EXPECT_EQ(alice.node->GetMessageState(*sent.value), MessageState::Read);

  // Non-relaying Bob does NOT relay traffic destined for Carol.
  auto to_carol = alice.node->SendTextMessage(c, "Cannot cross Bob");
  ASSERT_TRUE(to_carol.ok());
  mesh.DeliverAll();
  EXPECT_TRUE(carol.sink.received.empty());

  // Contact blocking prevents sending and drops incoming envelopes.
  ASSERT_TRUE(alice.node->BlockContact(b, true).ok());
  EXPECT_EQ(alice.node->SendTextMessage(b, "blocked").code, ErrorCode::ContactBlocked);
  auto blocked_send = bob.node->SendTextMessage(a, "from blocked");
  ASSERT_TRUE(blocked_send.ok());
  mesh.DeliverAll();
  EXPECT_GE(alice.node->Stats().dropped_blocked, 1U);
  EXPECT_TRUE(alice.sink.received.empty());

  // Bad contact ID mismatch rejected, remove works, UpdateConfig updates limits.
  Contact bad_contact;
  bad_contact.identity = carol.identity.public_identity;
  bad_contact.identity.device_id = "00000000000000000000000000000000";
  EXPECT_EQ(alice.node->AddContact(bad_contact).code, ErrorCode::InvalidArgument);
  EXPECT_TRUE(alice.node->RemoveContact(c).ok());
  EXPECT_EQ(alice.node->RemoveContact(c).code, ErrorCode::NotFound);

  NodeConfig updated = alice.node->Config();
  updated.display_name = "Alice v2";
  alice.node->UpdateConfig(updated);
  EXPECT_EQ(alice.node->Config().display_name, "Alice v2");
}

}  // namespace
}  // namespace firefly::testing

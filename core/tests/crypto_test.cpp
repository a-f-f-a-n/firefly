#include "firefly/crypto.hpp"

#include <gtest/gtest.h>

#include <algorithm>
#include <cctype>
#include <string>
#include <vector>

namespace firefly {
namespace {

firefly::wire::v1::MessageEnvelope MakeHeader(const PublicIdentity& sender,
                                              const PublicIdentity& recipient) {
  firefly::wire::v1::MessageEnvelope env;
  env.set_protocol_version(kProtocolVersion);
  env.set_message_id(CryptoEngine::GenerateUuidV4());
  env.set_sender_id(sender.device_id);
  env.set_recipient_id(recipient.device_id);
  env.set_created_at_ms(1700000000000LL);
  env.set_expires_at_ms(1700086400000LL);
  env.set_hop_count(0);
  env.set_max_hops(8);
  env.set_payload_type(firefly::wire::v1::PAYLOAD_TYPE_TEXT);
  return env;
}

TEST(CryptoTest, IdentityGenerationAndDeterministicDeviceId) {
  const auto alice = CryptoEngine::GenerateIdentity();
  const auto bob = CryptoEngine::GenerateIdentity();

  EXPECT_EQ(alice.public_identity.device_id.size(), kDeviceIdHexLength);
  EXPECT_NE(alice.public_identity.device_id, bob.public_identity.device_id);
  EXPECT_EQ(alice.public_identity.device_id,
            CryptoEngine::DeriveDeviceId(alice.public_identity.sign_public_key,
                                         alice.public_identity.box_public_key));
}

TEST(CryptoTest, UuidV4FormatIsCanonicalLowercase) {
  const std::string id1 = CryptoEngine::GenerateUuidV4();
  const std::string id2 = CryptoEngine::GenerateUuidV4();
  ASSERT_EQ(id1.size(), kUuidV4Length);
  EXPECT_NE(id1, id2);
  EXPECT_EQ(id1[8], '-');
  EXPECT_EQ(id1[13], '-');
  EXPECT_EQ(id1[14], '4');
  EXPECT_EQ(id1[18], '-');
  EXPECT_TRUE(id1[19] == '8' || id1[19] == '9' || id1[19] == 'a' || id1[19] == 'b');
  EXPECT_EQ(id1[23], '-');
}

TEST(CryptoTest, SafetyNumberIsSymmetricAndDistinct) {
  const auto alice = CryptoEngine::GenerateIdentity();
  const auto bob = CryptoEngine::GenerateIdentity();
  const auto carol = CryptoEngine::GenerateIdentity();

  const std::string ab =
      CryptoEngine::ComputeSafetyNumber(alice.public_identity, bob.public_identity);
  const std::string ba =
      CryptoEngine::ComputeSafetyNumber(bob.public_identity, alice.public_identity);
  const std::string ac =
      CryptoEngine::ComputeSafetyNumber(alice.public_identity, carol.public_identity);

  EXPECT_EQ(ab, ba);
  EXPECT_NE(ab, ac);
  EXPECT_EQ(ab.size(), 12 * 5 + 11);
}

TEST(CryptoTest, IdentityKeyPairZeroizeOnMoveAndManualZeroize) {
  auto original = CryptoEngine::GenerateIdentity();
  original.sign_secret_key.fill(0xAA);
  original.box_secret_key.fill(0xBB);

  IdentityKeyPair moved(std::move(original));
  EXPECT_TRUE(std::all_of(original.sign_secret_key.begin(), original.sign_secret_key.end(),
                          [](uint8_t b) { return b == 0; }));
  EXPECT_TRUE(std::all_of(original.box_secret_key.begin(), original.box_secret_key.end(),
                          [](uint8_t b) { return b == 0; }));

  IdentityKeyPair moved_assign;
  moved_assign = std::move(moved);
  EXPECT_TRUE(std::all_of(moved.sign_secret_key.begin(), moved.sign_secret_key.end(),
                          [](uint8_t b) { return b == 0; }));
  moved_assign.Zeroize();
  EXPECT_TRUE(std::all_of(moved_assign.box_secret_key.begin(), moved_assign.box_secret_key.end(),
                          [](uint8_t b) { return b == 0; }));
}

TEST(CryptoTest, EncryptDecryptRoundTripAndMutableHopCount) {
  const auto alice = CryptoEngine::GenerateIdentity();
  const auto bob = CryptoEngine::GenerateIdentity();
  const std::string text = "Hello over encrypted mesh!";
  const std::vector<uint8_t> plaintext(text.begin(), text.end());

  auto env = CryptoEngine::EncryptAndSign(alice, bob.public_identity,
                                          MakeHeader(alice.public_identity, bob.public_identity),
                                          plaintext);
  ASSERT_TRUE(env.ok());

  // Relays increment hop_count and adjust spray_copies without breaking signature/AEAD.
  env.value->set_hop_count(5);
  env.value->set_spray_copies(2);

  auto dec = CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, *env.value);
  ASSERT_TRUE(dec.ok());
  EXPECT_EQ(*dec.value, plaintext);
}

TEST(CryptoTest, TamperingCiphertextOrHeadersFailsVerification) {
  const auto alice = CryptoEngine::GenerateIdentity();
  const auto bob = CryptoEngine::GenerateIdentity();
  const auto eve = CryptoEngine::GenerateIdentity();
  const std::vector<uint8_t> plaintext{'s', 'e', 'c', 'r', 'e', 't'};

  auto base = CryptoEngine::EncryptAndSign(alice, bob.public_identity,
                                           MakeHeader(alice.public_identity, bob.public_identity),
                                           plaintext);
  ASSERT_TRUE(base.ok());

  {
    auto tampered = *base.value;
    auto ct = tampered.ciphertext();
    ct[0] ^= 0xFF;
    tampered.set_ciphertext(ct);
    EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, tampered).ok());
  }
  {
    auto tampered = *base.value;
    auto nonce = tampered.nonce();
    nonce[0] ^= 0x01;
    tampered.set_nonce(nonce);
    EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, tampered).ok());
  }
  {
    auto tampered = *base.value;
    auto eph = tampered.ephemeral_public_key();
    eph[0] ^= 0x01;
    tampered.set_ephemeral_public_key(eph);
    EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, tampered).ok());
  }
  {
    auto tampered = *base.value;
    auto sig = tampered.signature();
    sig[0] ^= 0x01;
    tampered.set_signature(sig);
    EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, tampered).ok());
  }
  {
    auto tampered = *base.value;
    tampered.set_recipient_id(eve.public_identity.device_id);
    EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, tampered).ok());
  }
  {
    auto tampered = *base.value;
    tampered.set_sender_id(eve.public_identity.device_id);
    EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, tampered).ok());
  }
  {
    auto tampered = *base.value;
    tampered.set_expires_at_ms(tampered.expires_at_ms() + 1000);
    EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, tampered).ok());
  }
  {
    auto tampered = *base.value;
    tampered.set_message_id(CryptoEngine::GenerateUuidV4());
    EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, tampered).ok());
  }
  // Wrong recipient and wrong sender keys must fail.
  EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(eve, alice.public_identity, *base.value).ok());
  EXPECT_FALSE(CryptoEngine::VerifyAndDecrypt(bob, eve.public_identity, *base.value).ok());
}

TEST(CryptoTest, RejectsMismatchedIdsLowOrderKeysAndBadLengths) {
  const auto alice = CryptoEngine::GenerateIdentity();
  const auto bob = CryptoEngine::GenerateIdentity();
  const std::vector<uint8_t> plaintext{'x'};

  auto bad_header = MakeHeader(alice.public_identity, bob.public_identity);
  bad_header.set_sender_id(bob.public_identity.device_id);
  EXPECT_EQ(CryptoEngine::EncryptAndSign(alice, bob.public_identity, bad_header, plaintext).code,
            ErrorCode::InvalidArgument);

  PublicIdentity low_order = bob.public_identity;
  low_order.box_public_key.fill(0);
  auto low_order_res = CryptoEngine::EncryptAndSign(
      alice, low_order, MakeHeader(alice.public_identity, low_order), plaintext);
  EXPECT_EQ(low_order_res.code, ErrorCode::CryptoError);

  firefly::wire::v1::MessageEnvelope short_env;
  EXPECT_EQ(CryptoEngine::VerifyAndDecrypt(bob, alice.public_identity, short_env).code,
            ErrorCode::VerificationFailed);
}

}  // namespace
}  // namespace firefly

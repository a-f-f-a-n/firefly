#pragma once

#include <array>
#include <cstdint>
#include <string>
#include <vector>

#include "firefly.pb.h"
#include "firefly/types.hpp"

namespace firefly {

struct IdentityKeyPair {
  PublicIdentity public_identity;
  std::array<uint8_t, kSignSecretKeyBytes> sign_secret_key{};
  std::array<uint8_t, kBoxSecretKeyBytes> box_secret_key{};

  IdentityKeyPair() = default;
  IdentityKeyPair(const IdentityKeyPair&) = default;
  IdentityKeyPair& operator=(const IdentityKeyPair&) = default;
  IdentityKeyPair(IdentityKeyPair&& other) noexcept;
  IdentityKeyPair& operator=(IdentityKeyPair&& other) noexcept;
  ~IdentityKeyPair();

  void Zeroize() noexcept;
};

class CryptoEngine {
 public:
  static void EnsureInitialized();

  static IdentityKeyPair GenerateIdentity();

  static DeviceId DeriveDeviceId(const std::array<uint8_t, kSignPublicKeyBytes>& sign_pk,
                                 const std::array<uint8_t, kBoxPublicKeyBytes>& box_pk);

  static MessageId GenerateUuidV4();

  static std::string ComputeSafetyNumber(const PublicIdentity& a, const PublicIdentity& b);

  static std::vector<uint8_t> BuildImmutableAad(const firefly::wire::v1::MessageEnvelope& env);

  static Result<firefly::wire::v1::MessageEnvelope> EncryptAndSign(
      const IdentityKeyPair& sender, const PublicIdentity& recipient,
      const firefly::wire::v1::MessageEnvelope& header_template,
      const std::vector<uint8_t>& plaintext_inner);

  static Result<std::vector<uint8_t>> VerifyAndDecrypt(
      const IdentityKeyPair& recipient, const PublicIdentity& sender,
      const firefly::wire::v1::MessageEnvelope& env);
};

}  // namespace firefly

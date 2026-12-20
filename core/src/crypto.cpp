#include "firefly/crypto.hpp"

#include <sodium.h>

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <stdexcept>
#include <string_view>
#include <vector>

namespace firefly {

namespace {

constexpr std::string_view kDeviceIdDomain = "firefly-v1-id";
constexpr std::string_view kSafetyNumberDomain = "firefly-v1-safety";
constexpr std::string_view kAeadDomain = "firefly-v1-aead";
constexpr std::string_view kMsgKeyDomain = "firefly-v1-msgkey";
constexpr std::string_view kSigDomain = "firefly-v1-sig";
constexpr size_t kHashBytes = 32;

void AppendLe32(std::vector<uint8_t>& out, uint32_t value) {
  out.push_back(static_cast<uint8_t>(value & 0xFFU));
  out.push_back(static_cast<uint8_t>((value >> 8U) & 0xFFU));
  out.push_back(static_cast<uint8_t>((value >> 16U) & 0xFFU));
  out.push_back(static_cast<uint8_t>((value >> 24U) & 0xFFU));
}

void AppendLe64(std::vector<uint8_t>& out, uint64_t value) {
  for (unsigned int i = 0; i < 8; ++i) {
    out.push_back(static_cast<uint8_t>((value >> (i * 8U)) & 0xFFU));
  }
}

void AppendString(std::vector<uint8_t>& out, std::string_view s) {
  AppendLe32(out, static_cast<uint32_t>(s.size()));
  out.insert(out.end(), s.begin(), s.end());
}

void AppendBytes(std::vector<uint8_t>& out, const void* data, size_t len) {
  const auto* ptr = static_cast<const uint8_t*>(data);
  out.insert(out.end(), ptr, ptr + len);
}

std::string BytesToLowerHex(const uint8_t* data, size_t len) {
  static constexpr char kHex[] = "0123456789abcdef";
  std::string hex;
  hex.reserve(len * 2);
  for (size_t i = 0; i < len; ++i) {
    hex.push_back(kHex[(data[i] >> 4U) & 0x0FU]);
    hex.push_back(kHex[data[i] & 0x0FU]);
  }
  return hex;
}

std::array<uint8_t, kHashBytes> DeriveMessageKey(
    const std::array<uint8_t, kBoxPublicKeyBytes>& ss1,
    const std::array<uint8_t, kBoxPublicKeyBytes>& ss2, const uint8_t* eph_pk,
    const std::array<uint8_t, kBoxPublicKeyBytes>& sender_box_pk,
    const std::array<uint8_t, kBoxPublicKeyBytes>& recipient_box_pk) {
  std::array<uint8_t, kHashBytes> key{};
  crypto_generichash_state state;
  crypto_generichash_init(&state, nullptr, 0, key.size());
  crypto_generichash_update(&state, reinterpret_cast<const uint8_t*>(kMsgKeyDomain.data()),
                            kMsgKeyDomain.size());
  crypto_generichash_update(&state, ss1.data(), ss1.size());
  crypto_generichash_update(&state, ss2.data(), ss2.size());
  crypto_generichash_update(&state, eph_pk, kBoxPublicKeyBytes);
  crypto_generichash_update(&state, sender_box_pk.data(), sender_box_pk.size());
  crypto_generichash_update(&state, recipient_box_pk.data(), recipient_box_pk.size());
  crypto_generichash_final(&state, key.data(), key.size());
  sodium_memzero(&state, sizeof(state));
  return key;
}

std::vector<uint8_t> BuildSignatureTranscript(const std::vector<uint8_t>& aad,
                                              const std::string& eph_pk, const std::string& nonce,
                                              const std::string& ciphertext) {
  std::vector<uint8_t> transcript;
  transcript.reserve(kSigDomain.size() + aad.size() + eph_pk.size() + nonce.size() + 4 +
                     ciphertext.size());
  AppendBytes(transcript, kSigDomain.data(), kSigDomain.size());
  AppendBytes(transcript, aad.data(), aad.size());
  AppendBytes(transcript, eph_pk.data(), eph_pk.size());
  AppendBytes(transcript, nonce.data(), nonce.size());
  AppendLe32(transcript, static_cast<uint32_t>(ciphertext.size()));
  AppendBytes(transcript, ciphertext.data(), ciphertext.size());
  return transcript;
}

std::vector<uint8_t> ConcatPublicKeys(const PublicIdentity& id) {
  std::vector<uint8_t> out;
  out.reserve(kSignPublicKeyBytes + kBoxPublicKeyBytes);
  out.insert(out.end(), id.sign_public_key.begin(), id.sign_public_key.end());
  out.insert(out.end(), id.box_public_key.begin(), id.box_public_key.end());
  return out;
}

}  // namespace

IdentityKeyPair::IdentityKeyPair(IdentityKeyPair&& other) noexcept
    : public_identity(std::move(other.public_identity)),
      sign_secret_key(other.sign_secret_key),
      box_secret_key(other.box_secret_key) {
  other.Zeroize();
}

IdentityKeyPair& IdentityKeyPair::operator=(IdentityKeyPair&& other) noexcept {
  if (this != &other) {
    Zeroize();
    public_identity = std::move(other.public_identity);
    sign_secret_key = other.sign_secret_key;
    box_secret_key = other.box_secret_key;
    other.Zeroize();
  }
  return *this;
}

IdentityKeyPair::~IdentityKeyPair() { Zeroize(); }

void IdentityKeyPair::Zeroize() noexcept {
  sodium_memzero(sign_secret_key.data(), sign_secret_key.size());
  sodium_memzero(box_secret_key.data(), box_secret_key.size());
}

void CryptoEngine::EnsureInitialized() {
  static std::once_flag init_flag;
  std::call_once(init_flag, []() {
    if (sodium_init() < 0) {
      throw std::runtime_error("Failed to initialize libsodium");
    }
  });
}

IdentityKeyPair CryptoEngine::GenerateIdentity() {
  EnsureInitialized();
  IdentityKeyPair pair;
  crypto_sign_keypair(pair.public_identity.sign_public_key.data(), pair.sign_secret_key.data());
  crypto_box_keypair(pair.public_identity.box_public_key.data(), pair.box_secret_key.data());
  pair.public_identity.device_id =
      DeriveDeviceId(pair.public_identity.sign_public_key, pair.public_identity.box_public_key);
  return pair;
}

DeviceId CryptoEngine::DeriveDeviceId(const std::array<uint8_t, kSignPublicKeyBytes>& sign_pk,
                                      const std::array<uint8_t, kBoxPublicKeyBytes>& box_pk) {
  EnsureInitialized();
  std::array<uint8_t, kHashBytes> digest{};
  crypto_generichash_state state;
  crypto_generichash_init(&state, nullptr, 0, digest.size());
  crypto_generichash_update(&state, reinterpret_cast<const uint8_t*>(kDeviceIdDomain.data()),
                            kDeviceIdDomain.size());
  crypto_generichash_update(&state, sign_pk.data(), sign_pk.size());
  crypto_generichash_update(&state, box_pk.data(), box_pk.size());
  crypto_generichash_final(&state, digest.data(), digest.size());
  return BytesToLowerHex(digest.data(), 16);
}

MessageId CryptoEngine::GenerateUuidV4() {
  EnsureInitialized();
  std::array<uint8_t, 16> bytes{};
  randombytes_buf(bytes.data(), bytes.size());
  bytes[6] = static_cast<uint8_t>((bytes[6] & 0x0FU) | 0x40U);
  bytes[8] = static_cast<uint8_t>((bytes[8] & 0x3FU) | 0x80U);

  char buf[37];
  std::snprintf(buf, sizeof(buf),
                "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x", bytes[0],
                bytes[1], bytes[2], bytes[3], bytes[4], bytes[5], bytes[6], bytes[7], bytes[8],
                bytes[9], bytes[10], bytes[11], bytes[12], bytes[13], bytes[14], bytes[15]);
  return MessageId(buf);
}

std::string CryptoEngine::ComputeSafetyNumber(const PublicIdentity& a, const PublicIdentity& b) {
  EnsureInitialized();
  auto ka = ConcatPublicKeys(a);
  auto kb = ConcatPublicKeys(b);
  if (kb < ka) {
    std::swap(ka, kb);
  }

  // Produce 60 digits (12 groups of 5) deterministically from two domain-separated BLAKE2b hashes.
  std::array<uint8_t, 64> digest{};
  for (uint8_t block = 0; block < 2; ++block) {
    crypto_generichash_state state;
    crypto_generichash_init(&state, nullptr, 0, 32);
    crypto_generichash_update(&state, reinterpret_cast<const uint8_t*>(kSafetyNumberDomain.data()),
                              kSafetyNumberDomain.size());
    crypto_generichash_update(&state, &block, 1);
    crypto_generichash_update(&state, ka.data(), ka.size());
    crypto_generichash_update(&state, kb.data(), kb.size());
    crypto_generichash_final(&state, digest.data() + (block * 32), 32);
  }

  std::string formatted;
  formatted.reserve(12 * 6);
  for (size_t group = 0; group < 12; ++group) {
    const size_t offset = group * 5;
    uint64_t val = 0;
    for (size_t i = 0; i < 5; ++i) {
      val = (val << 8U) | static_cast<uint64_t>(digest[offset + i]);
    }
    const unsigned int five_digits = static_cast<unsigned int>(val % 100000ULL);
    char chunk[6];
    std::snprintf(chunk, sizeof(chunk), "%05u", five_digits);
    if (group > 0) {
      formatted.push_back(' ');
    }
    formatted.append(chunk, 5);
  }
  return formatted;
}

std::vector<uint8_t> CryptoEngine::BuildImmutableAad(
    const firefly::wire::v1::MessageEnvelope& env) {
  std::vector<uint8_t> aad;
  aad.reserve(128);
  AppendBytes(aad, kAeadDomain.data(), kAeadDomain.size());
  AppendLe32(aad, env.protocol_version());
  AppendString(aad, env.message_id());
  AppendString(aad, env.sender_id());
  AppendString(aad, env.recipient_id());
  AppendLe64(aad, static_cast<uint64_t>(env.created_at_ms()));
  AppendLe64(aad, static_cast<uint64_t>(env.expires_at_ms()));
  AppendLe32(aad, env.max_hops());
  AppendLe32(aad, static_cast<uint32_t>(env.payload_type()));
  return aad;
}

Result<firefly::wire::v1::MessageEnvelope> CryptoEngine::EncryptAndSign(
    const IdentityKeyPair& sender, const PublicIdentity& recipient,
    const firefly::wire::v1::MessageEnvelope& header_template,
    const std::vector<uint8_t>& plaintext_inner) {
  EnsureInitialized();

  firefly::wire::v1::MessageEnvelope env = header_template;
  if (env.sender_id() != sender.public_identity.device_id ||
      env.recipient_id() != recipient.device_id) {
    return Result<firefly::wire::v1::MessageEnvelope>::Err(
        ErrorCode::InvalidArgument, "Envelope sender/recipient IDs do not match identities");
  }

  std::array<uint8_t, kBoxPublicKeyBytes> eph_pk{};
  std::array<uint8_t, kBoxSecretKeyBytes> eph_sk{};
  crypto_box_keypair(eph_pk.data(), eph_sk.data());

  std::array<uint8_t, kBoxPublicKeyBytes> ss1{};
  std::array<uint8_t, kBoxPublicKeyBytes> ss2{};

  const int rc1 = crypto_scalarmult(ss1.data(), eph_sk.data(), recipient.box_public_key.data());
  const int rc2 =
      crypto_scalarmult(ss2.data(), sender.box_secret_key.data(), recipient.box_public_key.data());
  sodium_memzero(eph_sk.data(), eph_sk.size());

  if (rc1 != 0 || rc2 != 0) {
    sodium_memzero(ss1.data(), ss1.size());
    sodium_memzero(ss2.data(), ss2.size());
    return Result<firefly::wire::v1::MessageEnvelope>::Err(ErrorCode::CryptoError,
                                                           "Rejected low-order public key");
  }

  auto key = DeriveMessageKey(ss1, ss2, eph_pk.data(), sender.public_identity.box_public_key,
                              recipient.box_public_key);
  sodium_memzero(ss1.data(), ss1.size());
  sodium_memzero(ss2.data(), ss2.size());

  std::array<uint8_t, kNonceBytes> nonce{};
  randombytes_buf(nonce.data(), nonce.size());

  const std::vector<uint8_t> aad = BuildImmutableAad(env);
  std::vector<uint8_t> ciphertext(plaintext_inner.size() + kAeadTagBytes);
  unsigned long long ciphertext_len = 0;

  const int enc_rc = crypto_aead_xchacha20poly1305_ietf_encrypt(
      ciphertext.data(), &ciphertext_len, plaintext_inner.data(), plaintext_inner.size(),
      aad.data(), aad.size(), nullptr, nonce.data(), key.data());
  sodium_memzero(key.data(), key.size());

  if (enc_rc != 0) {
    return Result<firefly::wire::v1::MessageEnvelope>::Err(ErrorCode::CryptoError,
                                                           "AEAD encryption failed");
  }
  ciphertext.resize(static_cast<size_t>(ciphertext_len));

  env.set_ephemeral_public_key(eph_pk.data(), eph_pk.size());
  env.set_nonce(nonce.data(), nonce.size());
  env.set_ciphertext(ciphertext.data(), ciphertext.size());

  const std::vector<uint8_t> transcript =
      BuildSignatureTranscript(aad, env.ephemeral_public_key(), env.nonce(), env.ciphertext());
  std::array<uint8_t, kSignatureBytes> sig{};
  crypto_sign_detached(sig.data(), nullptr, transcript.data(), transcript.size(),
                       sender.sign_secret_key.data());
  env.set_signature(sig.data(), sig.size());

  return Result<firefly::wire::v1::MessageEnvelope>::Ok(std::move(env));
}

Result<std::vector<uint8_t>> CryptoEngine::VerifyAndDecrypt(
    const IdentityKeyPair& recipient, const PublicIdentity& sender,
    const firefly::wire::v1::MessageEnvelope& env) {
  EnsureInitialized();

  if (env.ephemeral_public_key().size() != kBoxPublicKeyBytes ||
      env.nonce().size() != kNonceBytes || env.signature().size() != kSignatureBytes ||
      env.ciphertext().size() < kAeadTagBytes) {
    return Result<std::vector<uint8_t>>::Err(ErrorCode::VerificationFailed,
                                             "Invalid cryptographic field lengths");
  }

  const std::vector<uint8_t> aad = BuildImmutableAad(env);
  const std::vector<uint8_t> transcript =
      BuildSignatureTranscript(aad, env.ephemeral_public_key(), env.nonce(), env.ciphertext());

  if (crypto_sign_verify_detached(reinterpret_cast<const uint8_t*>(env.signature().data()),
                                  transcript.data(), transcript.size(),
                                  sender.sign_public_key.data()) != 0) {
    return Result<std::vector<uint8_t>>::Err(ErrorCode::VerificationFailed,
                                             "Invalid Ed25519 signature");
  }

  std::array<uint8_t, kBoxPublicKeyBytes> ss1{};
  std::array<uint8_t, kBoxPublicKeyBytes> ss2{};

  const int rc1 =
      crypto_scalarmult(ss1.data(), recipient.box_secret_key.data(),
                        reinterpret_cast<const uint8_t*>(env.ephemeral_public_key().data()));
  const int rc2 =
      crypto_scalarmult(ss2.data(), recipient.box_secret_key.data(), sender.box_public_key.data());
  if (rc1 != 0 || rc2 != 0) {
    sodium_memzero(ss1.data(), ss1.size());
    sodium_memzero(ss2.data(), ss2.size());
    return Result<std::vector<uint8_t>>::Err(ErrorCode::VerificationFailed,
                                             "Rejected low-order public key");
  }

  auto key = DeriveMessageKey(ss1, ss2,
                              reinterpret_cast<const uint8_t*>(env.ephemeral_public_key().data()),
                              sender.box_public_key, recipient.public_identity.box_public_key);
  sodium_memzero(ss1.data(), ss1.size());
  sodium_memzero(ss2.data(), ss2.size());

  std::vector<uint8_t> plaintext(env.ciphertext().size() - kAeadTagBytes);
  unsigned long long plaintext_len = 0;

  const int dec_rc = crypto_aead_xchacha20poly1305_ietf_decrypt(
      plaintext.data(), &plaintext_len, nullptr,
      reinterpret_cast<const uint8_t*>(env.ciphertext().data()), env.ciphertext().size(),
      aad.data(), aad.size(), reinterpret_cast<const uint8_t*>(env.nonce().data()), key.data());
  sodium_memzero(key.data(), key.size());

  if (dec_rc != 0) {
    return Result<std::vector<uint8_t>>::Err(ErrorCode::VerificationFailed,
                                             "AEAD authentication tag mismatch");
  }

  plaintext.resize(static_cast<size_t>(plaintext_len));
  return Result<std::vector<uint8_t>>::Ok(std::move(plaintext));
}

}  // namespace firefly

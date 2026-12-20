#include "firefly/group_engine.hpp"

#include <sodium.h>

#include <algorithm>
#include <cctype>
#include <limits>
#include <string_view>
#include <tuple>
#include <utility>

namespace firefly {

namespace {

constexpr std::string_view kGroupAeadDomain = "firefly-v1-group-aead";
constexpr std::string_view kGroupSigDomain = "firefly-v1-group-sig";
constexpr size_t kMaxGroupTextPayloadBytes = 4096;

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

void AppendBytes(std::vector<uint8_t>& out, const void* data, size_t len) {
  const auto* ptr = static_cast<const uint8_t*>(data);
  out.insert(out.end(), ptr, ptr + len);
}

void AppendString(std::vector<uint8_t>& out, std::string_view s) {
  AppendLe32(out, static_cast<uint32_t>(s.size()));
  out.insert(out.end(), s.begin(), s.end());
}

std::vector<uint8_t> BuildGroupSignatureTranscript(const std::vector<uint8_t>& aad,
                                                   const std::string& nonce,
                                                   const std::string& ciphertext) {
  std::vector<uint8_t> transcript;
  transcript.reserve(kGroupSigDomain.size() + aad.size() + nonce.size() + 4 + ciphertext.size());
  AppendBytes(transcript, kGroupSigDomain.data(), kGroupSigDomain.size());
  AppendBytes(transcript, aad.data(), aad.size());
  AppendBytes(transcript, nonce.data(), nonce.size());
  AppendLe32(transcript, static_cast<uint32_t>(ciphertext.size()));
  AppendBytes(transcript, ciphertext.data(), ciphertext.size());
  return transcript;
}

bool IsBlank(const std::string& s) {
  return s.empty() || std::all_of(s.begin(), s.end(), [](unsigned char c) {
           return std::isspace(c) != 0;
         });
}

void ZeroizeKey(std::array<uint8_t, kGroupKeyBytes>& key) noexcept {
  sodium_memzero(key.data(), key.size());
}

}  // namespace

std::array<uint8_t, kGroupKeyBytes> GroupCrypto::GenerateGroupKey() {
  CryptoEngine::EnsureInitialized();
  std::array<uint8_t, kGroupKeyBytes> key{};
  randombytes_buf(key.data(), key.size());
  return key;
}

std::vector<uint8_t> GroupCrypto::BuildGroupAad(const firefly::wire::v1::GroupEnvelope& env) {
  std::vector<uint8_t> aad;
  aad.reserve(kGroupAeadDomain.size() + 12 + env.group_id().size() + env.message_id().size() +
              env.sender_id().size() + 32);
  AppendBytes(aad, kGroupAeadDomain.data(), kGroupAeadDomain.size());
  AppendString(aad, env.group_id());
  AppendString(aad, env.message_id());
  AppendString(aad, env.sender_id());
  AppendLe32(aad, env.protocol_version());
  AppendLe32(aad, env.epoch());
  AppendLe64(aad, env.lamport_clock());
  AppendLe64(aad, static_cast<uint64_t>(env.created_at_ms()));
  AppendLe64(aad, static_cast<uint64_t>(env.expires_at_ms()));
  return aad;
}

Result<firefly::wire::v1::GroupEnvelope> GroupCrypto::EncryptAndSign(
    const IdentityKeyPair& sender, const std::array<uint8_t, kGroupKeyBytes>& epoch_key,
    const firefly::wire::v1::GroupEnvelope& header_template,
    const std::vector<uint8_t>& plaintext_payload) {
  CryptoEngine::EnsureInitialized();

  firefly::wire::v1::GroupEnvelope env = header_template;
  if (env.sender_id() != sender.public_identity.device_id) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(
        ErrorCode::InvalidArgument, "Group envelope sender_id does not match sender identity");
  }

  std::array<uint8_t, kNonceBytes> nonce{};
  randombytes_buf(nonce.data(), nonce.size());

  const std::vector<uint8_t> aad = BuildGroupAad(env);
  std::vector<uint8_t> ciphertext(plaintext_payload.size() + kAeadTagBytes);
  unsigned long long ciphertext_len = 0;
  static constexpr uint8_t kEmptyByte = 0;
  const uint8_t* plaintext_ptr =
      plaintext_payload.empty() ? &kEmptyByte : plaintext_payload.data();

  const int enc_rc = crypto_aead_xchacha20poly1305_ietf_encrypt(
      ciphertext.data(), &ciphertext_len, plaintext_ptr, plaintext_payload.size(), aad.data(),
      aad.size(), nullptr, nonce.data(), epoch_key.data());
  if (enc_rc != 0) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(ErrorCode::CryptoError,
                                                         "Group AEAD encryption failed");
  }
  ciphertext.resize(static_cast<size_t>(ciphertext_len));

  env.set_nonce(nonce.data(), nonce.size());
  env.set_ciphertext(ciphertext.data(), ciphertext.size());

  const std::vector<uint8_t> transcript =
      BuildGroupSignatureTranscript(aad, env.nonce(), env.ciphertext());
  std::array<uint8_t, kSignatureBytes> sig{};
  crypto_sign_detached(sig.data(), nullptr, transcript.data(), transcript.size(),
                       sender.sign_secret_key.data());
  env.set_signature(sig.data(), sig.size());

  return Result<firefly::wire::v1::GroupEnvelope>::Ok(std::move(env));
}

Result<std::vector<uint8_t>> GroupCrypto::VerifyAndDecrypt(
    const PublicIdentity& sender, const std::array<uint8_t, kGroupKeyBytes>& epoch_key,
    const firefly::wire::v1::GroupEnvelope& env) {
  CryptoEngine::EnsureInitialized();

  if (env.nonce().size() != kNonceBytes || env.signature().size() != kSignatureBytes ||
      env.ciphertext().size() < kAeadTagBytes) {
    return Result<std::vector<uint8_t>>::Err(ErrorCode::VerificationFailed,
                                             "Invalid group cryptographic field lengths");
  }

  const std::vector<uint8_t> aad = BuildGroupAad(env);
  const std::vector<uint8_t> transcript =
      BuildGroupSignatureTranscript(aad, env.nonce(), env.ciphertext());

  if (crypto_sign_verify_detached(reinterpret_cast<const uint8_t*>(env.signature().data()),
                                  transcript.data(), transcript.size(),
                                  sender.sign_public_key.data()) != 0) {
    return Result<std::vector<uint8_t>>::Err(ErrorCode::VerificationFailed,
                                             "Invalid group Ed25519 signature");
  }

  std::vector<uint8_t> plaintext(env.ciphertext().size() - kAeadTagBytes);
  unsigned long long plaintext_len = 0;
  uint8_t empty_byte = 0;
  uint8_t* plaintext_ptr = plaintext.empty() ? &empty_byte : plaintext.data();

  const int dec_rc = crypto_aead_xchacha20poly1305_ietf_decrypt(
      plaintext_ptr, &plaintext_len, nullptr,
      reinterpret_cast<const uint8_t*>(env.ciphertext().data()), env.ciphertext().size(),
      aad.data(), aad.size(), reinterpret_cast<const uint8_t*>(env.nonce().data()),
      epoch_key.data());
  if (dec_rc != 0) {
    return Result<std::vector<uint8_t>>::Err(ErrorCode::VerificationFailed,
                                             "Group AEAD authentication tag mismatch");
  }

  plaintext.resize(static_cast<size_t>(plaintext_len));
  return Result<std::vector<uint8_t>>::Ok(std::move(plaintext));
}

GroupEngine::GroupEngine(IdentityKeyPair local_identity, IClock& clock, int64_t default_ttl_ms)
    : local_identity_(std::move(local_identity)), clock_(clock), default_ttl_ms_(default_ttl_ms) {
  CryptoEngine::EnsureInitialized();
  member_keys_[local_identity_.public_identity.device_id] = local_identity_.public_identity;
}

GroupEngine::~GroupEngine() {
  for (auto& [group_id, state] : groups_) {
    (void)group_id;
    ZeroizeGroupState(state);
  }
}

void GroupEngine::ZeroizeGroupState(GroupState& state) noexcept {
  ZeroizeKey(state.info.current_key);
  for (auto& [epoch, key] : state.epoch_keys) {
    (void)epoch;
    ZeroizeKey(key);
  }
  state.epoch_keys.clear();
}

Result<GroupInfo> GroupEngine::CreateGroup(const std::string& name) {
  if (IsBlank(name)) {
    return Result<GroupInfo>::Err(ErrorCode::InvalidArgument, "Group name cannot be blank");
  }

  const std::string group_id = CryptoEngine::GenerateUuidV4();
  const DeviceId& self_id = local_identity_.public_identity.device_id;
  member_keys_[self_id] = local_identity_.public_identity;

  auto [it, inserted] = groups_.try_emplace(group_id);
  (void)inserted;
  GroupState& state = it->second;
  state.info.group_id = group_id;
  state.info.name = name;
  state.info.creator_device_id = self_id;
  state.info.epoch = 1;
  state.info.current_key = GroupCrypto::GenerateGroupKey();
  state.info.members.insert(self_id);
  state.epoch_keys[1] = state.info.current_key;

  return Result<GroupInfo>::Ok(state.info);
}

Result<void> GroupEngine::JoinGroup(const GroupInfo& group) {
  if (IsBlank(group.group_id)) {
    return Result<void>::Err(ErrorCode::InvalidArgument, "Group ID cannot be blank");
  }
  if (group.epoch == 0) {
    return Result<void>::Err(ErrorCode::InvalidArgument, "Group epoch must be greater than zero");
  }

  auto [it, inserted] = groups_.try_emplace(group.group_id);
  GroupState& state = it->second;
  if (inserted) {
    state.info = group;
    state.info.members.insert(local_identity_.public_identity.device_id);
    state.epoch_keys[group.epoch] = group.current_key;
    return Result<void>::Ok();
  }

  if (group.epoch > state.info.epoch) {
    ZeroizeKey(state.info.current_key);
    state.info.epoch = group.epoch;
    state.info.current_key = group.current_key;
    state.info.members = group.members;
    if (!group.name.empty()) {
      state.info.name = group.name;
    }
    if (!group.creator_device_id.empty()) {
      state.info.creator_device_id = group.creator_device_id;
    }
    state.epoch_keys[group.epoch] = group.current_key;
  } else if (group.epoch == state.info.epoch) {
    ZeroizeKey(state.info.current_key);
    state.info.current_key = group.current_key;
    state.info.members.insert(group.members.begin(), group.members.end());
    auto key_it = state.epoch_keys.find(group.epoch);
    if (key_it != state.epoch_keys.end()) {
      ZeroizeKey(key_it->second);
      key_it->second = group.current_key;
    } else {
      state.epoch_keys[group.epoch] = group.current_key;
    }
  } else {
    state.info.members.insert(group.members.begin(), group.members.end());
    state.epoch_keys.try_emplace(group.epoch, group.current_key);
  }
  state.info.members.insert(local_identity_.public_identity.device_id);

  return Result<void>::Ok();
}

Result<void> GroupEngine::RegisterMemberKey(const PublicIdentity& identity) {
  const DeviceId derived =
      CryptoEngine::DeriveDeviceId(identity.sign_public_key, identity.box_public_key);
  if (identity.device_id != derived) {
    return Result<void>::Err(ErrorCode::VerificationFailed,
                             "Public identity device_id does not match derived key fingerprint");
  }
  member_keys_[identity.device_id] = identity;
  return Result<void>::Ok();
}

Result<void> GroupEngine::AddMember(const std::string& group_id, const DeviceId& member_id) {
  auto it = groups_.find(group_id);
  if (it == groups_.end()) {
    return Result<void>::Err(ErrorCode::NotFound, "Unknown group");
  }
  if (IsBlank(member_id)) {
    return Result<void>::Err(ErrorCode::InvalidArgument, "Member ID cannot be blank");
  }
  it->second.info.members.insert(member_id);
  return Result<void>::Ok();
}

Result<std::array<uint8_t, kGroupKeyBytes>> GroupEngine::RemoveMember(
    const std::string& group_id, const DeviceId& member_id) {
  auto it = groups_.find(group_id);
  if (it == groups_.end()) {
    return Result<std::array<uint8_t, kGroupKeyBytes>>::Err(ErrorCode::NotFound, "Unknown group");
  }
  if (IsBlank(member_id)) {
    return Result<std::array<uint8_t, kGroupKeyBytes>>::Err(ErrorCode::InvalidArgument,
                                                            "Member ID cannot be blank");
  }
  if (it->second.info.members.erase(member_id) == 0) {
    return Result<std::array<uint8_t, kGroupKeyBytes>>::Err(ErrorCode::NotFound,
                                                            "Member is not in group");
  }
  return RotateGroupKey(group_id);
}

Result<void> GroupEngine::LeaveGroup(const std::string& group_id) {
  auto it = groups_.find(group_id);
  if (it == groups_.end()) {
    return Result<void>::Err(ErrorCode::NotFound, "Unknown group");
  }
  ZeroizeGroupState(it->second);
  groups_.erase(it);
  return Result<void>::Ok();
}

Result<std::array<uint8_t, kGroupKeyBytes>> GroupEngine::RotateGroupKey(
    const std::string& group_id) {
  auto it = groups_.find(group_id);
  if (it == groups_.end()) {
    return Result<std::array<uint8_t, kGroupKeyBytes>>::Err(ErrorCode::NotFound, "Unknown group");
  }
  GroupState& state = it->second;
  if (state.info.epoch == std::numeric_limits<uint32_t>::max()) {
    return Result<std::array<uint8_t, kGroupKeyBytes>>::Err(ErrorCode::InvalidArgument,
                                                            "Group epoch overflow");
  }

  // Retain prior epoch_keys entries to decrypt historical messages during missed-message sync.
  const uint32_t next_epoch = state.info.epoch + 1;
  const std::array<uint8_t, kGroupKeyBytes> new_key = GroupCrypto::GenerateGroupKey();
  ZeroizeKey(state.info.current_key);
  state.info.epoch = next_epoch;
  state.info.current_key = new_key;
  state.epoch_keys[next_epoch] = new_key;

  return Result<std::array<uint8_t, kGroupKeyBytes>>::Ok(new_key);
}

Result<firefly::wire::v1::GroupEnvelope> GroupEngine::CreateGroupTextMessage(
    const std::string& group_id, const std::string& body) {
  auto it = groups_.find(group_id);
  if (it == groups_.end()) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(ErrorCode::NotFound, "Unknown group");
  }
  if (IsBlank(body)) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(ErrorCode::InvalidArgument,
                                                         "Group message body cannot be blank");
  }
  if (body.size() > kMaxGroupTextPayloadBytes) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(
        ErrorCode::PayloadTooLarge, "Group message body exceeds maximum length");
  }
  if (default_ttl_ms_ <= 0) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(ErrorCode::InvalidArgument,
                                                         "Default TTL must be positive");
  }

  const int64_t now_ms = clock_.NowMs();
  if (now_ms > std::numeric_limits<int64_t>::max() - default_ttl_ms_) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(ErrorCode::InvalidArgument,
                                                         "Group message TTL overflow");
  }

  GroupState& state = it->second;
  if (state.next_sender_seq == std::numeric_limits<uint64_t>::max() ||
      state.lamport_clock == std::numeric_limits<uint64_t>::max()) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(ErrorCode::InvalidArgument,
                                                         "Group sequence or Lamport overflow");
  }

  const uint64_t next_seq = state.next_sender_seq + 1;
  const uint64_t next_lamport = state.lamport_clock + 1;
  const DeviceId& self_id = local_identity_.public_identity.device_id;

  firefly::wire::v1::GroupMessagePayload payload;
  payload.set_group_id(group_id);
  payload.set_epoch(state.info.epoch);
  payload.set_sender_seq(next_seq);
  payload.set_lamport_clock(next_lamport);
  payload.set_event_type(firefly::wire::v1::GROUP_EVENT_TEXT);
  payload.set_body(body);
  payload.set_client_sent_at_ms(now_ms);

  std::string serialized_payload;
  if (!payload.SerializeToString(&serialized_payload)) {
    return Result<firefly::wire::v1::GroupEnvelope>::Err(ErrorCode::CryptoError,
                                                         "Failed to serialize group payload");
  }
  const std::vector<uint8_t> plaintext(serialized_payload.begin(), serialized_payload.end());

  firefly::wire::v1::GroupEnvelope header;
  header.set_protocol_version(kProtocolVersion);
  header.set_group_id(group_id);
  header.set_message_id(CryptoEngine::GenerateUuidV4());
  header.set_sender_id(self_id);
  header.set_epoch(state.info.epoch);
  header.set_lamport_clock(next_lamport);
  header.set_created_at_ms(now_ms);
  header.set_expires_at_ms(now_ms + default_ttl_ms_);

  auto env_res =
      GroupCrypto::EncryptAndSign(local_identity_, state.info.current_key, header, plaintext);
  if (!env_res.ok()) {
    return env_res;
  }

  state.next_sender_seq = next_seq;
  state.lamport_clock = next_lamport;
  uint64_t& self_seq = state.vector_clock[self_id];
  self_seq = std::max(self_seq, next_seq);

  GroupMessage msg;
  msg.group_id = group_id;
  msg.message_id = env_res.value->message_id();
  msg.sender_id = self_id;
  msg.epoch = state.info.epoch;
  msg.sender_seq = next_seq;
  msg.lamport_clock = next_lamport;
  msg.event_type = firefly::wire::v1::GROUP_EVENT_TEXT;
  msg.body = body;
  msg.created_at_ms = now_ms;
  msg.received_at_ms = now_ms;

  const MessageId msg_id = msg.message_id;
  state.messages.emplace(msg_id, std::move(msg));
  state.envelopes.emplace(msg_id, *env_res.value);

  return env_res;
}

Result<GroupMessage> GroupEngine::ReceiveGroupEnvelope(
    const firefly::wire::v1::GroupEnvelope& env) {
  if (env.protocol_version() != kProtocolVersion) {
    return Result<GroupMessage>::Err(ErrorCode::InvalidArgument, "Unsupported protocol version");
  }
  if (IsBlank(env.group_id()) || IsBlank(env.message_id()) || IsBlank(env.sender_id())) {
    return Result<GroupMessage>::Err(ErrorCode::InvalidArgument,
                                     "Envelope group_id, message_id, and sender_id are required");
  }
  if (env.epoch() == 0) {
    return Result<GroupMessage>::Err(ErrorCode::InvalidArgument,
                                     "Envelope epoch must be greater than zero");
  }
  if (env.expires_at_ms() <= env.created_at_ms()) {
    return Result<GroupMessage>::Err(ErrorCode::InvalidArgument,
                                     "Envelope expires_at_ms must be after created_at_ms");
  }

  const int64_t now_ms = clock_.NowMs();
  if (env.expires_at_ms() <= now_ms) {
    return Result<GroupMessage>::Err(ErrorCode::InvalidArgument, "Group envelope has expired");
  }

  auto group_it = groups_.find(env.group_id());
  if (group_it == groups_.end()) {
    return Result<GroupMessage>::Err(ErrorCode::NotFound, "Unknown group");
  }
  GroupState& state = group_it->second;

  if (!state.info.members.contains(env.sender_id())) {
    return Result<GroupMessage>::Err(ErrorCode::VerificationFailed,
                                     "Sender is not a member of this group");
  }

  auto sender_key_it = member_keys_.find(env.sender_id());
  if (sender_key_it == member_keys_.end()) {
    return Result<GroupMessage>::Err(ErrorCode::UnknownContact,
                                     "Missing public key for group sender");
  }

  if (state.messages.contains(env.message_id())) {
    return Result<GroupMessage>::Err(ErrorCode::InvalidArgument, "Duplicate group message_id");
  }

  auto epoch_key_it = state.epoch_keys.find(env.epoch());
  if (epoch_key_it == state.epoch_keys.end()) {
    return Result<GroupMessage>::Err(ErrorCode::NotFound, "Unknown group epoch key");
  }

  auto plaintext_res =
      GroupCrypto::VerifyAndDecrypt(sender_key_it->second, epoch_key_it->second, env);
  if (!plaintext_res.ok()) {
    return Result<GroupMessage>::Err(plaintext_res.code, plaintext_res.message);
  }

  if (plaintext_res.value->size() > static_cast<size_t>(std::numeric_limits<int>::max())) {
    return Result<GroupMessage>::Err(ErrorCode::VerificationFailed,
                                     "Decrypted group payload exceeds parser limit");
  }

  firefly::wire::v1::GroupMessagePayload payload;
  if (!payload.ParseFromArray(plaintext_res.value->data(),
                              static_cast<int>(plaintext_res.value->size()))) {
    return Result<GroupMessage>::Err(ErrorCode::VerificationFailed,
                                     "Invalid GroupMessagePayload protobuf");
  }

  if (payload.group_id() != env.group_id() || payload.epoch() != env.epoch() ||
      payload.lamport_clock() != env.lamport_clock()) {
    return Result<GroupMessage>::Err(
        ErrorCode::VerificationFailed,
        "GroupMessagePayload fields do not match outer GroupEnvelope");
  }

  if (!firefly::wire::v1::GroupEventType_IsValid(payload.event_type())) {
    return Result<GroupMessage>::Err(ErrorCode::VerificationFailed, "Invalid group event type");
  }

  if (payload.event_type() == firefly::wire::v1::GROUP_EVENT_TEXT) {
    if (IsBlank(payload.body())) {
      return Result<GroupMessage>::Err(ErrorCode::InvalidArgument,
                                       "Group text message body cannot be blank");
    }
    if (payload.body().size() > kMaxGroupTextPayloadBytes) {
      return Result<GroupMessage>::Err(ErrorCode::PayloadTooLarge,
                                       "Group text message body exceeds maximum length");
    }
  }

  const uint64_t max_lamport = std::max(state.lamport_clock, env.lamport_clock());
  state.lamport_clock =
      max_lamport < std::numeric_limits<uint64_t>::max() ? max_lamport + 1 : max_lamport;
  uint64_t& sender_seq = state.vector_clock[env.sender_id()];
  sender_seq = std::max(sender_seq, payload.sender_seq());

  GroupMessage msg;
  msg.group_id = env.group_id();
  msg.message_id = env.message_id();
  msg.sender_id = env.sender_id();
  msg.epoch = env.epoch();
  msg.sender_seq = payload.sender_seq();
  msg.lamport_clock = env.lamport_clock();
  msg.event_type = payload.event_type();
  msg.body = payload.body();
  msg.target_member_id = payload.target_member_id();
  msg.created_at_ms = env.created_at_ms();
  msg.received_at_ms = now_ms;

  state.messages.emplace(msg.message_id, msg);
  state.envelopes.emplace(env.message_id(), env);

  return Result<GroupMessage>::Ok(std::move(msg));
}

std::vector<GroupMessage> GroupEngine::GetOrderedMessages(const std::string& group_id) const {
  auto it = groups_.find(group_id);
  if (it == groups_.end()) {
    return {};
  }

  std::vector<GroupMessage> ordered;
  ordered.reserve(it->second.messages.size());
  for (const auto& [message_id, msg] : it->second.messages) {
    (void)message_id;
    ordered.push_back(msg);
  }

  std::sort(ordered.begin(), ordered.end(), [](const GroupMessage& a, const GroupMessage& b) {
    return std::tie(a.lamport_clock, a.created_at_ms, a.sender_id, a.message_id) <
           std::tie(b.lamport_clock, b.created_at_ms, b.sender_id, b.message_id);
  });

  return ordered;
}

Result<GroupSyncDigest> GroupEngine::BuildSyncDigest(const std::string& group_id) const {
  auto it = groups_.find(group_id);
  if (it == groups_.end()) {
    return Result<GroupSyncDigest>::Err(ErrorCode::NotFound, "Unknown group");
  }

  GroupSyncDigest digest;
  digest.group_id = group_id;
  digest.vector_clock = it->second.vector_clock;
  for (const auto& [message_id, msg] : it->second.messages) {
    (void)msg;
    digest.known_message_ids.insert(message_id);
  }
  return Result<GroupSyncDigest>::Ok(std::move(digest));
}

std::vector<firefly::wire::v1::GroupEnvelope> GroupEngine::ComputeMissingEnvelopes(
    const std::string& group_id, const GroupSyncDigest& remote_digest) const {
  auto it = groups_.find(group_id);
  if (it == groups_.end()) {
    return {};
  }
  if (!remote_digest.group_id.empty() && remote_digest.group_id != group_id) {
    return {};
  }

  std::vector<const firefly::wire::v1::GroupEnvelope*> missing_ptrs;
  for (const auto& [message_id, env] : it->second.envelopes) {
    if (!remote_digest.known_message_ids.contains(message_id)) {
      missing_ptrs.push_back(&env);
    }
  }

  std::sort(missing_ptrs.begin(), missing_ptrs.end(),
            [](const firefly::wire::v1::GroupEnvelope* a,
               const firefly::wire::v1::GroupEnvelope* b) {
              if (a->lamport_clock() != b->lamport_clock()) {
                return a->lamport_clock() < b->lamport_clock();
              }
              if (a->created_at_ms() != b->created_at_ms()) {
                return a->created_at_ms() < b->created_at_ms();
              }
              return a->message_id() < b->message_id();
            });

  std::vector<firefly::wire::v1::GroupEnvelope> missing;
  missing.reserve(missing_ptrs.size());
  for (const auto* ptr : missing_ptrs) {
    missing.push_back(*ptr);
  }
  return missing;
}

}  // namespace firefly

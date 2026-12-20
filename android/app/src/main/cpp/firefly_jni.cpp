#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <limits>
#include <memory>
#include <mutex>
#include <optional>
#include <set>
#include <string>
#include <utility>
#include <vector>

#include "firefly/clock.hpp"
#include "firefly/crypto.hpp"
#include "firefly/framing.hpp"
#include "firefly/mesh_node.hpp"
#include "firefly/storage.hpp"
#include "firefly/transport.hpp"
#include "firefly/types.hpp"

namespace {

constexpr const char* kLogTag = "FireflyJNI";

#define LOGE(fmt, ...) __android_log_print(ANDROID_LOG_ERROR, kLogTag, fmt __VA_OPT__(, ) __VA_ARGS__)

JavaVM* g_vm = nullptr;

struct JniCache {
  // Core Java classes & UTF-8 helpers (avoids Modified UTF-8 issues with emojis/4-byte UTF-8).
  jclass string_class = nullptr;
  jmethodID string_ctor_bytes_charset = nullptr;
  jmethodID string_get_bytes = nullptr;
  jobject utf8_charset = nullptr;
  jclass byte_array_class = nullptr;
  jclass illegal_arg_class = nullptr;
  jclass out_of_memory_class = nullptr;

  // NativeIdentity
  jclass native_identity_class = nullptr;
  jmethodID native_identity_ctor = nullptr;
  jfieldID native_identity_device_id = nullptr;
  jfieldID native_identity_sign_pk = nullptr;
  jfieldID native_identity_sign_sk = nullptr;
  jfieldID native_identity_box_pk = nullptr;
  jfieldID native_identity_box_sk = nullptr;

  // NativeSendResult
  jclass send_result_class = nullptr;
  jmethodID send_result_ctor = nullptr;

  // NativeNodeStats
  jclass node_stats_class = nullptr;
  jmethodID node_stats_ctor = nullptr;

  // ContactRecordDto
  jclass contact_class = nullptr;
  jfieldID contact_device_id = nullptr;
  jfieldID contact_sign_pk = nullptr;
  jfieldID contact_box_pk = nullptr;
  jfieldID contact_display_name = nullptr;
  jfieldID contact_verified = nullptr;
  jfieldID contact_blocked = nullptr;

  // OutgoingRecordDto
  jclass outgoing_class = nullptr;
  jmethodID outgoing_ctor = nullptr;
  jfieldID outgoing_message_id = nullptr;
  jfieldID outgoing_recipient_id = nullptr;
  jfieldID outgoing_serialized_packet = nullptr;
  jfieldID outgoing_state = nullptr;
  jfieldID outgoing_created_at_ms = nullptr;
  jfieldID outgoing_expires_at_ms = nullptr;
  jfieldID outgoing_max_hops = nullptr;
  jfieldID outgoing_is_receipt = nullptr;
  jfieldID outgoing_acked_message_id = nullptr;
  jfieldID outgoing_sequence_number = nullptr;
  jfieldID outgoing_forwarded_peers = nullptr;

  // RelayRecordDto
  jclass relay_class = nullptr;
  jmethodID relay_ctor = nullptr;
  jfieldID relay_message_id = nullptr;
  jfieldID relay_sender_id = nullptr;
  jfieldID relay_recipient_id = nullptr;
  jfieldID relay_previous_hop_id = nullptr;
  jfieldID relay_serialized_packet = nullptr;
  jfieldID relay_size_bytes = nullptr;
  jfieldID relay_received_at_ms = nullptr;
  jfieldID relay_expires_at_ms = nullptr;
  jfieldID relay_hop_count = nullptr;
  jfieldID relay_max_hops = nullptr;
  jfieldID relay_forwarded_peers = nullptr;

  // DeliveredMessageDto
  jclass delivered_class = nullptr;
  jmethodID delivered_ctor = nullptr;
  jfieldID delivered_message_id = nullptr;
  jfieldID delivered_sender_id = nullptr;
  jfieldID delivered_recipient_id = nullptr;
  jfieldID delivered_text_body = nullptr;
  jfieldID delivered_created_at_ms = nullptr;
  jfieldID delivered_received_at_ms = nullptr;
  jfieldID delivered_hop_count = nullptr;
  jfieldID delivered_sequence_number = nullptr;

  // ReceiptRecordDto
  jclass receipt_class = nullptr;
  jmethodID receipt_ctor = nullptr;
  jfieldID receipt_acked_message_id = nullptr;
  jfieldID receipt_from_device_id = nullptr;
  jfieldID receipt_received_at_ms = nullptr;
  jfieldID receipt_observed_hop_count = nullptr;
  jfieldID receipt_is_read = nullptr;

  // PeerRecordDto
  jclass peer_class = nullptr;
  jmethodID peer_ctor = nullptr;
  jfieldID peer_device_id = nullptr;
  jfieldID peer_display_name = nullptr;
  jfieldID peer_rssi_dbm = nullptr;
  jfieldID peer_connected = nullptr;
  jfieldID peer_relay_enabled = nullptr;
  jfieldID peer_last_seen_ms = nullptr;

  // NetworkEventDto
  jclass event_class = nullptr;
  jmethodID event_ctor = nullptr;
  jfieldID event_timestamp_ms = nullptr;
  jfieldID event_category = nullptr;
  jfieldID event_detail = nullptr;
  jfieldID event_peer_id = nullptr;
  jfieldID event_message_id = nullptr;

  // NodeConfigDto
  jclass config_class = nullptr;
  jfieldID config_display_name = nullptr;
  jfieldID config_default_max_hops = nullptr;
  jfieldID config_default_ttl_ms = nullptr;
  jfieldID config_max_text_payload_bytes = nullptr;
  jfieldID config_max_packet_bytes = nullptr;
  jfieldID config_max_relay_storage_bytes = nullptr;
  jfieldID config_max_seen_messages = nullptr;
  jfieldID config_relay_enabled = nullptr;
  jfieldID config_relay_eviction_policy = nullptr;
  jfieldID config_max_clock_skew_ms = nullptr;
  jfieldID config_rate_limit_packets_per_sec = nullptr;
  jfieldID config_rate_limit_burst = nullptr;
  jfieldID config_send_read_receipts = nullptr;
  jfieldID config_routing_algorithm = nullptr;

  // NativeStorageBridge
  jclass storage_bridge_class = nullptr;
  jmethodID storage_upsert_contact = nullptr;
  jmethodID storage_remove_contact = nullptr;
  jmethodID storage_get_contact = nullptr;
  jmethodID storage_list_contacts = nullptr;
  jmethodID storage_upsert_outgoing = nullptr;
  jmethodID storage_remove_outgoing = nullptr;
  jmethodID storage_get_outgoing = nullptr;
  jmethodID storage_list_outgoing = nullptr;
  jmethodID storage_upsert_relay = nullptr;
  jmethodID storage_remove_relay = nullptr;
  jmethodID storage_get_relay = nullptr;
  jmethodID storage_list_relay = nullptr;
  jmethodID storage_total_relay_bytes = nullptr;
  jmethodID storage_has_seen_message = nullptr;
  jmethodID storage_mark_message_seen = nullptr;
  jmethodID storage_seen_message_count = nullptr;
  jmethodID storage_purge_expired_seen = nullptr;
  jmethodID storage_evict_oldest_seen = nullptr;
  jmethodID storage_save_received_message = nullptr;
  jmethodID storage_get_received_message = nullptr;
  jmethodID storage_list_received_messages = nullptr;
  jmethodID storage_save_receipt = nullptr;
  jmethodID storage_list_receipts = nullptr;
  jmethodID storage_upsert_peer = nullptr;
  jmethodID storage_get_peer = nullptr;
  jmethodID storage_list_peers = nullptr;
  jmethodID storage_append_network_event = nullptr;
  jmethodID storage_list_network_events = nullptr;
  jmethodID storage_clear_all = nullptr;

  // NativeTransportBridge
  jclass transport_bridge_class = nullptr;
  jmethodID transport_send_packet = nullptr;
  jmethodID transport_connected_peers = nullptr;

  // NativeEventBridge
  jclass event_bridge_class = nullptr;
  jmethodID event_on_message_received = nullptr;
  jmethodID event_on_message_state_changed = nullptr;
  jmethodID event_on_peer_updated = nullptr;
  jmethodID event_on_network_event = nullptr;
};

JniCache g_cache;

bool CheckAndClearException(JNIEnv* env, const char* context) {
  if (env == nullptr || !env->ExceptionCheck()) {
    return false;
  }
  LOGE("JNI exception during %s", context);
  env->ExceptionDescribe();
  env->ExceptionClear();
  return true;
}

void DeleteGlobalRefIfSet(JNIEnv* env, jclass& ref) {
  if (ref != nullptr) {
    env->DeleteGlobalRef(ref);
    ref = nullptr;
  }
}

void ClearCache(JNIEnv* env) {
  DeleteGlobalRefIfSet(env, g_cache.string_class);
  if (g_cache.utf8_charset != nullptr) {
    env->DeleteGlobalRef(g_cache.utf8_charset);
    g_cache.utf8_charset = nullptr;
  }
  DeleteGlobalRefIfSet(env, g_cache.byte_array_class);
  DeleteGlobalRefIfSet(env, g_cache.illegal_arg_class);
  DeleteGlobalRefIfSet(env, g_cache.out_of_memory_class);
  DeleteGlobalRefIfSet(env, g_cache.native_identity_class);
  DeleteGlobalRefIfSet(env, g_cache.send_result_class);
  DeleteGlobalRefIfSet(env, g_cache.node_stats_class);
  DeleteGlobalRefIfSet(env, g_cache.contact_class);
  DeleteGlobalRefIfSet(env, g_cache.outgoing_class);
  DeleteGlobalRefIfSet(env, g_cache.relay_class);
  DeleteGlobalRefIfSet(env, g_cache.delivered_class);
  DeleteGlobalRefIfSet(env, g_cache.receipt_class);
  DeleteGlobalRefIfSet(env, g_cache.peer_class);
  DeleteGlobalRefIfSet(env, g_cache.event_class);
  DeleteGlobalRefIfSet(env, g_cache.config_class);
  DeleteGlobalRefIfSet(env, g_cache.storage_bridge_class);
  DeleteGlobalRefIfSet(env, g_cache.transport_bridge_class);
  DeleteGlobalRefIfSet(env, g_cache.event_bridge_class);
  g_cache = JniCache{};
}

bool CacheClass(JNIEnv* env, const char* name, jclass& out) {
  jclass local = env->FindClass(name);
  if (local == nullptr) {
    CheckAndClearException(env, name);
    LOGE("Failed to find class %s", name);
    return false;
  }
  out = static_cast<jclass>(env->NewGlobalRef(local));
  env->DeleteLocalRef(local);
  if (out == nullptr) {
    CheckAndClearException(env, name);
    LOGE("Failed to create global ref for class %s", name);
    return false;
  }
  return true;
}

bool CacheMethod(JNIEnv* env, jclass cls, const char* name, const char* sig, jmethodID& out) {
  out = env->GetMethodID(cls, name, sig);
  if (out == nullptr) {
    CheckAndClearException(env, name);
    LOGE("Failed to find method %s with sig %s", name, sig);
    return false;
  }
  return true;
}

bool CacheField(JNIEnv* env, jclass cls, const char* name, const char* sig, jfieldID& out) {
  out = env->GetFieldID(cls, name, sig);
  if (out == nullptr) {
    CheckAndClearException(env, name);
    LOGE("Failed to find field %s with sig %s", name, sig);
    return false;
  }
  return true;
}

bool InitCache(JNIEnv* env) {
  // UTF-8 charset and String helpers.
  if (!CacheClass(env, "java/lang/String", g_cache.string_class) ||
      !CacheMethod(env, g_cache.string_class, "<init>", "([BLjava/nio/charset/Charset;)V",
                   g_cache.string_ctor_bytes_charset) ||
      !CacheMethod(env, g_cache.string_class, "getBytes", "(Ljava/nio/charset/Charset;)[B",
                   g_cache.string_get_bytes) ||
      !CacheClass(env, "[B", g_cache.byte_array_class) ||
      !CacheClass(env, "java/lang/IllegalArgumentException", g_cache.illegal_arg_class) ||
      !CacheClass(env, "java/lang/OutOfMemoryError", g_cache.out_of_memory_class)) {
    return false;
  }

  {
    jclass standard_charsets = env->FindClass("java/nio/charset/StandardCharsets");
    if (standard_charsets == nullptr) {
      CheckAndClearException(env, "StandardCharsets");
      return false;
    }
    jfieldID utf8_fid =
        env->GetStaticFieldID(standard_charsets, "UTF_8", "Ljava/nio/charset/Charset;");
    if (utf8_fid == nullptr) {
      CheckAndClearException(env, "StandardCharsets.UTF_8");
      env->DeleteLocalRef(standard_charsets);
      return false;
    }
    jobject local_utf8 = env->GetStaticObjectField(standard_charsets, utf8_fid);
    env->DeleteLocalRef(standard_charsets);
    if (local_utf8 == nullptr || CheckAndClearException(env, "GetStaticObjectField(UTF_8)")) {
      return false;
    }
    g_cache.utf8_charset = env->NewGlobalRef(local_utf8);
    env->DeleteLocalRef(local_utf8);
    if (g_cache.utf8_charset == nullptr) {
      CheckAndClearException(env, "NewGlobalRef(UTF_8)");
      return false;
    }
  }

  // NativeIdentity
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/NativeIdentity",
                  g_cache.native_identity_class) ||
      !CacheMethod(env, g_cache.native_identity_class, "<init>", "(Ljava/lang/String;[B[B[B[B)V",
                   g_cache.native_identity_ctor) ||
      !CacheField(env, g_cache.native_identity_class, "deviceId", "Ljava/lang/String;",
                  g_cache.native_identity_device_id) ||
      !CacheField(env, g_cache.native_identity_class, "signPublicKey", "[B",
                  g_cache.native_identity_sign_pk) ||
      !CacheField(env, g_cache.native_identity_class, "signSecretKey", "[B",
                  g_cache.native_identity_sign_sk) ||
      !CacheField(env, g_cache.native_identity_class, "boxPublicKey", "[B",
                  g_cache.native_identity_box_pk) ||
      !CacheField(env, g_cache.native_identity_class, "boxSecretKey", "[B",
                  g_cache.native_identity_box_sk)) {
    return false;
  }

  // NativeSendResult
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/NativeSendResult",
                  g_cache.send_result_class) ||
      !CacheMethod(env, g_cache.send_result_class, "<init>",
                   "(ILjava/lang/String;Ljava/lang/String;)V", g_cache.send_result_ctor)) {
    return false;
  }

  // NativeNodeStats
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/NativeNodeStats", g_cache.node_stats_class) ||
      !CacheMethod(env, g_cache.node_stats_class, "<init>", "(JJJJJJJJJJJJJJ)V",
                   g_cache.node_stats_ctor)) {
    return false;
  }

  // ContactRecordDto
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/ContactRecordDto", g_cache.contact_class) ||
      !CacheField(env, g_cache.contact_class, "deviceId", "Ljava/lang/String;",
                  g_cache.contact_device_id) ||
      !CacheField(env, g_cache.contact_class, "signPublicKey", "[B", g_cache.contact_sign_pk) ||
      !CacheField(env, g_cache.contact_class, "boxPublicKey", "[B", g_cache.contact_box_pk) ||
      !CacheField(env, g_cache.contact_class, "displayName", "Ljava/lang/String;",
                  g_cache.contact_display_name) ||
      !CacheField(env, g_cache.contact_class, "verified", "Z", g_cache.contact_verified) ||
      !CacheField(env, g_cache.contact_class, "blocked", "Z", g_cache.contact_blocked)) {
    return false;
  }

  // OutgoingRecordDto
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/OutgoingRecordDto", g_cache.outgoing_class) ||
      !CacheMethod(env, g_cache.outgoing_class, "<init>",
                   "(Ljava/lang/String;Ljava/lang/String;[BIJJIZLjava/lang/String;J[Ljava/lang/String;)V",
                   g_cache.outgoing_ctor) ||
      !CacheField(env, g_cache.outgoing_class, "messageId", "Ljava/lang/String;",
                  g_cache.outgoing_message_id) ||
      !CacheField(env, g_cache.outgoing_class, "recipientId", "Ljava/lang/String;",
                  g_cache.outgoing_recipient_id) ||
      !CacheField(env, g_cache.outgoing_class, "serializedPacket", "[B",
                  g_cache.outgoing_serialized_packet) ||
      !CacheField(env, g_cache.outgoing_class, "state", "I", g_cache.outgoing_state) ||
      !CacheField(env, g_cache.outgoing_class, "createdAtMs", "J",
                  g_cache.outgoing_created_at_ms) ||
      !CacheField(env, g_cache.outgoing_class, "expiresAtMs", "J",
                  g_cache.outgoing_expires_at_ms) ||
      !CacheField(env, g_cache.outgoing_class, "maxHops", "I", g_cache.outgoing_max_hops) ||
      !CacheField(env, g_cache.outgoing_class, "isReceipt", "Z", g_cache.outgoing_is_receipt) ||
      !CacheField(env, g_cache.outgoing_class, "ackedMessageId", "Ljava/lang/String;",
                  g_cache.outgoing_acked_message_id) ||
      !CacheField(env, g_cache.outgoing_class, "sequenceNumber", "J",
                  g_cache.outgoing_sequence_number) ||
      !CacheField(env, g_cache.outgoing_class, "forwardedPeers", "[Ljava/lang/String;",
                  g_cache.outgoing_forwarded_peers)) {
    return false;
  }

  // RelayRecordDto
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/RelayRecordDto", g_cache.relay_class) ||
      !CacheMethod(env, g_cache.relay_class, "<init>",
                   "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[BJJJII[Ljava/lang/String;)V",
                   g_cache.relay_ctor) ||
      !CacheField(env, g_cache.relay_class, "messageId", "Ljava/lang/String;",
                  g_cache.relay_message_id) ||
      !CacheField(env, g_cache.relay_class, "senderId", "Ljava/lang/String;",
                  g_cache.relay_sender_id) ||
      !CacheField(env, g_cache.relay_class, "recipientId", "Ljava/lang/String;",
                  g_cache.relay_recipient_id) ||
      !CacheField(env, g_cache.relay_class, "previousHopId", "Ljava/lang/String;",
                  g_cache.relay_previous_hop_id) ||
      !CacheField(env, g_cache.relay_class, "serializedPacket", "[B",
                  g_cache.relay_serialized_packet) ||
      !CacheField(env, g_cache.relay_class, "sizeBytes", "J", g_cache.relay_size_bytes) ||
      !CacheField(env, g_cache.relay_class, "receivedAtMs", "J", g_cache.relay_received_at_ms) ||
      !CacheField(env, g_cache.relay_class, "expiresAtMs", "J", g_cache.relay_expires_at_ms) ||
      !CacheField(env, g_cache.relay_class, "hopCount", "I", g_cache.relay_hop_count) ||
      !CacheField(env, g_cache.relay_class, "maxHops", "I", g_cache.relay_max_hops) ||
      !CacheField(env, g_cache.relay_class, "forwardedPeers", "[Ljava/lang/String;",
                  g_cache.relay_forwarded_peers)) {
    return false;
  }

  // DeliveredMessageDto
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/DeliveredMessageDto",
                  g_cache.delivered_class) ||
      !CacheMethod(env, g_cache.delivered_class, "<init>",
                   "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;JJIJ)V",
                   g_cache.delivered_ctor) ||
      !CacheField(env, g_cache.delivered_class, "messageId", "Ljava/lang/String;",
                  g_cache.delivered_message_id) ||
      !CacheField(env, g_cache.delivered_class, "senderId", "Ljava/lang/String;",
                  g_cache.delivered_sender_id) ||
      !CacheField(env, g_cache.delivered_class, "recipientId", "Ljava/lang/String;",
                  g_cache.delivered_recipient_id) ||
      !CacheField(env, g_cache.delivered_class, "textBody", "Ljava/lang/String;",
                  g_cache.delivered_text_body) ||
      !CacheField(env, g_cache.delivered_class, "createdAtMs", "J",
                  g_cache.delivered_created_at_ms) ||
      !CacheField(env, g_cache.delivered_class, "receivedAtMs", "J",
                  g_cache.delivered_received_at_ms) ||
      !CacheField(env, g_cache.delivered_class, "hopCount", "I", g_cache.delivered_hop_count) ||
      !CacheField(env, g_cache.delivered_class, "sequenceNumber", "J",
                  g_cache.delivered_sequence_number)) {
    return false;
  }

  // ReceiptRecordDto
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/ReceiptRecordDto", g_cache.receipt_class) ||
      !CacheMethod(env, g_cache.receipt_class, "<init>",
                   "(Ljava/lang/String;Ljava/lang/String;JIZ)V", g_cache.receipt_ctor) ||
      !CacheField(env, g_cache.receipt_class, "ackedMessageId", "Ljava/lang/String;",
                  g_cache.receipt_acked_message_id) ||
      !CacheField(env, g_cache.receipt_class, "fromDeviceId", "Ljava/lang/String;",
                  g_cache.receipt_from_device_id) ||
      !CacheField(env, g_cache.receipt_class, "receivedAtMs", "J",
                  g_cache.receipt_received_at_ms) ||
      !CacheField(env, g_cache.receipt_class, "observedHopCount", "I",
                  g_cache.receipt_observed_hop_count) ||
      !CacheField(env, g_cache.receipt_class, "isRead", "Z", g_cache.receipt_is_read)) {
    return false;
  }

  // PeerRecordDto
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/PeerRecordDto", g_cache.peer_class) ||
      !CacheMethod(env, g_cache.peer_class, "<init>", "(Ljava/lang/String;Ljava/lang/String;IZZJ)V",
                   g_cache.peer_ctor) ||
      !CacheField(env, g_cache.peer_class, "deviceId", "Ljava/lang/String;",
                  g_cache.peer_device_id) ||
      !CacheField(env, g_cache.peer_class, "displayName", "Ljava/lang/String;",
                  g_cache.peer_display_name) ||
      !CacheField(env, g_cache.peer_class, "rssiDbm", "I", g_cache.peer_rssi_dbm) ||
      !CacheField(env, g_cache.peer_class, "connected", "Z", g_cache.peer_connected) ||
      !CacheField(env, g_cache.peer_class, "relayEnabled", "Z", g_cache.peer_relay_enabled) ||
      !CacheField(env, g_cache.peer_class, "lastSeenMs", "J", g_cache.peer_last_seen_ms)) {
    return false;
  }

  // NetworkEventDto
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/NetworkEventDto", g_cache.event_class) ||
      !CacheMethod(env, g_cache.event_class, "<init>",
                   "(JLjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V",
                   g_cache.event_ctor) ||
      !CacheField(env, g_cache.event_class, "timestampMs", "J", g_cache.event_timestamp_ms) ||
      !CacheField(env, g_cache.event_class, "category", "Ljava/lang/String;",
                  g_cache.event_category) ||
      !CacheField(env, g_cache.event_class, "detail", "Ljava/lang/String;", g_cache.event_detail) ||
      !CacheField(env, g_cache.event_class, "peerId", "Ljava/lang/String;",
                  g_cache.event_peer_id) ||
      !CacheField(env, g_cache.event_class, "messageId", "Ljava/lang/String;",
                  g_cache.event_message_id)) {
    return false;
  }

  // NodeConfigDto
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/NodeConfigDto", g_cache.config_class) ||
      !CacheField(env, g_cache.config_class, "displayName", "Ljava/lang/String;",
                  g_cache.config_display_name) ||
      !CacheField(env, g_cache.config_class, "defaultMaxHops", "I",
                  g_cache.config_default_max_hops) ||
      !CacheField(env, g_cache.config_class, "defaultTtlMs", "J", g_cache.config_default_ttl_ms) ||
      !CacheField(env, g_cache.config_class, "maxTextPayloadBytes", "I",
                  g_cache.config_max_text_payload_bytes) ||
      !CacheField(env, g_cache.config_class, "maxPacketBytes", "I",
                  g_cache.config_max_packet_bytes) ||
      !CacheField(env, g_cache.config_class, "maxRelayStorageBytes", "J",
                  g_cache.config_max_relay_storage_bytes) ||
      !CacheField(env, g_cache.config_class, "maxSeenMessages", "I",
                  g_cache.config_max_seen_messages) ||
      !CacheField(env, g_cache.config_class, "relayEnabled", "Z", g_cache.config_relay_enabled) ||
      !CacheField(env, g_cache.config_class, "relayEvictionPolicy", "I",
                  g_cache.config_relay_eviction_policy) ||
      !CacheField(env, g_cache.config_class, "maxClockSkewMs", "J",
                  g_cache.config_max_clock_skew_ms) ||
      !CacheField(env, g_cache.config_class, "rateLimitPacketsPerSec", "D",
                  g_cache.config_rate_limit_packets_per_sec) ||
      !CacheField(env, g_cache.config_class, "rateLimitBurst", "D",
                  g_cache.config_rate_limit_burst) ||
      !CacheField(env, g_cache.config_class, "sendReadReceipts", "Z",
                  g_cache.config_send_read_receipts) ||
      !CacheField(env, g_cache.config_class, "routingAlgorithm", "I",
                  g_cache.config_routing_algorithm)) {
    return false;
  }

  // NativeStorageBridge
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/NativeStorageBridge",
                  g_cache.storage_bridge_class) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "upsertContact",
                   "(Ljava/lang/String;[B[BLjava/lang/String;ZZ)Z",
                   g_cache.storage_upsert_contact) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "removeContact", "(Ljava/lang/String;)Z",
                   g_cache.storage_remove_contact) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "getContact",
                   "(Ljava/lang/String;)Lcom/firefly/mesh/nativebridge/ContactRecordDto;",
                   g_cache.storage_get_contact) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "listContacts",
                   "()[Lcom/firefly/mesh/nativebridge/ContactRecordDto;",
                   g_cache.storage_list_contacts) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "upsertOutgoing",
                   "(Lcom/firefly/mesh/nativebridge/OutgoingRecordDto;)Z",
                   g_cache.storage_upsert_outgoing) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "removeOutgoing", "(Ljava/lang/String;)Z",
                   g_cache.storage_remove_outgoing) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "getOutgoing",
                   "(Ljava/lang/String;)Lcom/firefly/mesh/nativebridge/OutgoingRecordDto;",
                   g_cache.storage_get_outgoing) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "listOutgoing",
                   "()[Lcom/firefly/mesh/nativebridge/OutgoingRecordDto;",
                   g_cache.storage_list_outgoing) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "upsertRelay",
                   "(Lcom/firefly/mesh/nativebridge/RelayRecordDto;)Z",
                   g_cache.storage_upsert_relay) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "removeRelay", "(Ljava/lang/String;)Z",
                   g_cache.storage_remove_relay) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "getRelay",
                   "(Ljava/lang/String;)Lcom/firefly/mesh/nativebridge/RelayRecordDto;",
                   g_cache.storage_get_relay) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "listRelay",
                   "()[Lcom/firefly/mesh/nativebridge/RelayRecordDto;", g_cache.storage_list_relay) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "totalRelayBytes", "()J",
                   g_cache.storage_total_relay_bytes) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "hasSeenMessage", "(Ljava/lang/String;)Z",
                   g_cache.storage_has_seen_message) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "markMessageSeen", "(Ljava/lang/String;JJ)Z",
                   g_cache.storage_mark_message_seen) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "seenMessageCount", "()J",
                   g_cache.storage_seen_message_count) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "purgeExpiredSeen", "(J)J",
                   g_cache.storage_purge_expired_seen) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "evictOldestSeen", "()Z",
                   g_cache.storage_evict_oldest_seen) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "saveReceivedMessage",
                   "(Lcom/firefly/mesh/nativebridge/DeliveredMessageDto;)Z",
                   g_cache.storage_save_received_message) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "getReceivedMessage",
                   "(Ljava/lang/String;)Lcom/firefly/mesh/nativebridge/DeliveredMessageDto;",
                   g_cache.storage_get_received_message) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "listReceivedMessages",
                   "()[Lcom/firefly/mesh/nativebridge/DeliveredMessageDto;",
                   g_cache.storage_list_received_messages) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "saveReceipt",
                   "(Lcom/firefly/mesh/nativebridge/ReceiptRecordDto;)Z",
                   g_cache.storage_save_receipt) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "listReceipts",
                   "()[Lcom/firefly/mesh/nativebridge/ReceiptRecordDto;",
                   g_cache.storage_list_receipts) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "upsertPeer",
                   "(Lcom/firefly/mesh/nativebridge/PeerRecordDto;)Z",
                   g_cache.storage_upsert_peer) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "getPeer",
                   "(Ljava/lang/String;)Lcom/firefly/mesh/nativebridge/PeerRecordDto;",
                   g_cache.storage_get_peer) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "listPeers",
                   "()[Lcom/firefly/mesh/nativebridge/PeerRecordDto;", g_cache.storage_list_peers) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "appendNetworkEvent",
                   "(JLjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z",
                   g_cache.storage_append_network_event) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "listNetworkEvents",
                   "()[Lcom/firefly/mesh/nativebridge/NetworkEventDto;",
                   g_cache.storage_list_network_events) ||
      !CacheMethod(env, g_cache.storage_bridge_class, "clearAll", "()V",
                   g_cache.storage_clear_all)) {
    return false;
  }

  // NativeTransportBridge
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/NativeTransportBridge",
                  g_cache.transport_bridge_class) ||
      !CacheMethod(env, g_cache.transport_bridge_class, "sendPacket", "(Ljava/lang/String;[B)Z",
                   g_cache.transport_send_packet) ||
      !CacheMethod(env, g_cache.transport_bridge_class, "connectedPeers",
                   "()[Lcom/firefly/mesh/nativebridge/PeerRecordDto;",
                   g_cache.transport_connected_peers)) {
    return false;
  }

  // NativeEventBridge
  if (!CacheClass(env, "com/firefly/mesh/nativebridge/NativeEventBridge",
                  g_cache.event_bridge_class) ||
      !CacheMethod(env, g_cache.event_bridge_class, "onMessageReceived",
                   "(Lcom/firefly/mesh/nativebridge/DeliveredMessageDto;)V",
                   g_cache.event_on_message_received) ||
      !CacheMethod(env, g_cache.event_bridge_class, "onMessageStateChanged",
                   "(Ljava/lang/String;I)V", g_cache.event_on_message_state_changed) ||
      !CacheMethod(env, g_cache.event_bridge_class, "onPeerUpdated",
                   "(Lcom/firefly/mesh/nativebridge/PeerRecordDto;)V",
                   g_cache.event_on_peer_updated) ||
      !CacheMethod(env, g_cache.event_bridge_class, "onNetworkEvent",
                   "(Lcom/firefly/mesh/nativebridge/NetworkEventDto;)V",
                   g_cache.event_on_network_event)) {
    return false;
  }

  return true;
}

class ScopedJniEnv {
 public:
  ScopedJniEnv() {
    if (g_vm == nullptr) {
      return;
    }
    const jint status = g_vm->GetEnv(reinterpret_cast<void**>(&env_), JNI_VERSION_1_6);
    if (status == JNI_OK) {
      return;
    }
    if (status == JNI_EDETACHED) {
      if (g_vm->AttachCurrentThread(&env_, nullptr) == JNI_OK) {
        attached_ = true;
      } else {
        LOGE("Failed to attach current thread to JVM");
        env_ = nullptr;
      }
      return;
    }
    LOGE("Unexpected GetEnv status: %d", status);
    env_ = nullptr;
  }

  ~ScopedJniEnv() {
    if (attached_ && g_vm != nullptr) {
      g_vm->DetachCurrentThread();
    }
  }

  ScopedJniEnv(const ScopedJniEnv&) = delete;
  ScopedJniEnv& operator=(const ScopedJniEnv&) = delete;

  JNIEnv* get() const { return env_; }
  bool valid() const { return env_ != nullptr; }

 private:
  JNIEnv* env_ = nullptr;
  bool attached_ = false;
};

class ScopedLocalFrame {
 public:
  ScopedLocalFrame(JNIEnv* env, jint capacity) : env_(env) {
    if (env_ != nullptr && env_->PushLocalFrame(capacity) == 0) {
      active_ = true;
    } else if (env_ != nullptr) {
      CheckAndClearException(env_, "PushLocalFrame");
    }
  }

  ~ScopedLocalFrame() {
    if (active_) {
      env_->PopLocalFrame(nullptr);
    }
  }

  ScopedLocalFrame(const ScopedLocalFrame&) = delete;
  ScopedLocalFrame& operator=(const ScopedLocalFrame&) = delete;

  bool active() const { return active_; }

 private:
  JNIEnv* env_ = nullptr;
  bool active_ = false;
};

void ThrowException(JNIEnv* env, jclass exc_class, const char* message) {
  if (env != nullptr && exc_class != nullptr) {
    env->ThrowNew(exc_class, message);
  }
}

jstring ToJString(JNIEnv* env, const std::string& value) {
  if (value.empty()) {
    jstring empty = env->NewStringUTF("");
    CheckAndClearException(env, "NewStringUTF(empty)");
    return empty;
  }
  if (value.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
    LOGE("String exceeds jsize max length");
    return nullptr;
  }
  const jsize len = static_cast<jsize>(value.size());
  jbyteArray bytes = env->NewByteArray(len);
  if (bytes == nullptr) {
    CheckAndClearException(env, "ToJString NewByteArray");
    return nullptr;
  }
  env->SetByteArrayRegion(bytes, 0, len, reinterpret_cast<const jbyte*>(value.data()));
  if (CheckAndClearException(env, "ToJString SetByteArrayRegion")) {
    env->DeleteLocalRef(bytes);
    return nullptr;
  }
  auto result = static_cast<jstring>(env->NewObject(
      g_cache.string_class, g_cache.string_ctor_bytes_charset, bytes, g_cache.utf8_charset));
  env->DeleteLocalRef(bytes);
  if (CheckAndClearException(env, "ToJString NewObject")) {
    return nullptr;
  }
  return result;
}

std::string FromJString(JNIEnv* env, jstring value) {
  if (value == nullptr) {
    return {};
  }
  auto bytes = static_cast<jbyteArray>(
      env->CallObjectMethod(value, g_cache.string_get_bytes, g_cache.utf8_charset));
  if (CheckAndClearException(env, "FromJString getBytes") || bytes == nullptr) {
    return {};
  }
  const jsize len = env->GetArrayLength(bytes);
  std::string out;
  if (len > 0) {
    out.resize(static_cast<size_t>(len));
    env->GetByteArrayRegion(bytes, 0, len, reinterpret_cast<jbyte*>(out.data()));
    if (CheckAndClearException(env, "FromJString GetByteArrayRegion")) {
      env->DeleteLocalRef(bytes);
      return {};
    }
  }
  env->DeleteLocalRef(bytes);
  return out;
}

std::string ReadStringField(JNIEnv* env, jobject obj, jfieldID field) {
  auto str = static_cast<jstring>(env->GetObjectField(obj, field));
  if (CheckAndClearException(env, "ReadStringField")) {
    return {};
  }
  std::string out = FromJString(env, str);
  if (str != nullptr) {
    env->DeleteLocalRef(str);
  }
  return out;
}

jbyteArray ToByteArray(JNIEnv* env, const uint8_t* data, size_t len) {
  if (len > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
    LOGE("Byte buffer exceeds jsize max length");
    return nullptr;
  }
  const jsize jlen = static_cast<jsize>(len);
  jbyteArray arr = env->NewByteArray(jlen);
  if (arr == nullptr) {
    CheckAndClearException(env, "ToByteArray NewByteArray");
    return nullptr;
  }
  if (jlen > 0 && data != nullptr) {
    env->SetByteArrayRegion(arr, 0, jlen, reinterpret_cast<const jbyte*>(data));
    if (CheckAndClearException(env, "ToByteArray SetByteArrayRegion")) {
      env->DeleteLocalRef(arr);
      return nullptr;
    }
  }
  return arr;
}

jbyteArray ToByteArray(JNIEnv* env, const std::vector<uint8_t>& bytes) {
  return ToByteArray(env, bytes.data(), bytes.size());
}

std::vector<uint8_t> FromByteArray(JNIEnv* env, jbyteArray arr) {
  if (arr == nullptr) {
    return {};
  }
  const jsize len = env->GetArrayLength(arr);
  if (len <= 0) {
    return {};
  }
  std::vector<uint8_t> out(static_cast<size_t>(len));
  env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(out.data()));
  if (CheckAndClearException(env, "FromByteArray GetByteArrayRegion")) {
    return {};
  }
  return out;
}

std::vector<uint8_t> ReadByteArrayField(JNIEnv* env, jobject obj, jfieldID field) {
  auto arr = static_cast<jbyteArray>(env->GetObjectField(obj, field));
  if (CheckAndClearException(env, "ReadByteArrayField")) {
    return {};
  }
  std::vector<uint8_t> out = FromByteArray(env, arr);
  if (arr != nullptr) {
    env->DeleteLocalRef(arr);
  }
  return out;
}

template <size_t N>
bool CopyFixedBytes(JNIEnv* env, jbyteArray arr, std::array<uint8_t, N>& out) {
  if (arr == nullptr) {
    return false;
  }
  const jsize len = env->GetArrayLength(arr);
  if (len != static_cast<jsize>(N)) {
    return false;
  }
  env->GetByteArrayRegion(arr, 0, static_cast<jsize>(N), reinterpret_cast<jbyte*>(out.data()));
  return !CheckAndClearException(env, "CopyFixedBytes GetByteArrayRegion");
}

template <size_t N>
bool ReadFixedByteArrayField(JNIEnv* env, jobject obj, jfieldID field,
                             std::array<uint8_t, N>& out) {
  auto arr = static_cast<jbyteArray>(env->GetObjectField(obj, field));
  if (CheckAndClearException(env, "ReadFixedByteArrayField")) {
    return false;
  }
  const bool ok = CopyFixedBytes(env, arr, out);
  if (arr != nullptr) {
    env->DeleteLocalRef(arr);
  }
  return ok;
}

jobjectArray ToStringArray(JNIEnv* env, const std::set<firefly::DeviceId>& values) {
  if (values.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
    return nullptr;
  }
  jobjectArray arr =
      env->NewObjectArray(static_cast<jsize>(values.size()), g_cache.string_class, nullptr);
  if (arr == nullptr) {
    CheckAndClearException(env, "ToStringArray NewObjectArray");
    return nullptr;
  }
  jsize idx = 0;
  for (const auto& item : values) {
    jstring str = ToJString(env, item);
    if (str == nullptr) {
      env->DeleteLocalRef(arr);
      return nullptr;
    }
    env->SetObjectArrayElement(arr, idx++, str);
    env->DeleteLocalRef(str);
    if (CheckAndClearException(env, "ToStringArray SetObjectArrayElement")) {
      env->DeleteLocalRef(arr);
      return nullptr;
    }
  }
  return arr;
}

std::set<firefly::DeviceId> ReadStringSetField(JNIEnv* env, jobject obj, jfieldID field) {
  std::set<firefly::DeviceId> out;
  auto arr = static_cast<jobjectArray>(env->GetObjectField(obj, field));
  if (CheckAndClearException(env, "ReadStringSetField") || arr == nullptr) {
    return out;
  }
  const jsize len = env->GetArrayLength(arr);
  for (jsize i = 0; i < len; ++i) {
    auto str = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
    if (CheckAndClearException(env, "ReadStringSetField element")) {
      break;
    }
    if (str != nullptr) {
      std::string value = FromJString(env, str);
      env->DeleteLocalRef(str);
      if (!value.empty()) {
        out.insert(std::move(value));
      }
    }
  }
  env->DeleteLocalRef(arr);
  return out;
}

firefly::MessageState ToMessageState(jint state) {
  switch (state) {
    case 0:
      return firefly::MessageState::Queued;
    case 1:
      return firefly::MessageState::Sending;
    case 2:
      return firefly::MessageState::Relayed;
    case 3:
      return firefly::MessageState::Delivered;
    case 4:
      return firefly::MessageState::Read;
    case 5:
      return firefly::MessageState::Expired;
    case 6:
      return firefly::MessageState::Failed;
    default:
      return firefly::MessageState::Failed;
  }
}

firefly::EvictionPolicy ToEvictionPolicy(jint policy) {
  switch (policy) {
    case 0:
      return firefly::EvictionPolicy::DropOldest;
    case 1:
      return firefly::EvictionPolicy::DropShortestRemainingTtl;
    case 2:
      return firefly::EvictionPolicy::DropHighestHopCount;
    default:
      return firefly::EvictionPolicy::DropOldest;
  }
}

firefly::RoutingAlgorithm ToRoutingAlgorithm(jint algorithm) {
  switch (algorithm) {
    case 0:
      return firefly::RoutingAlgorithm::ControlledFlooding;
    case 1:
      return firefly::RoutingAlgorithm::Gossip;
    case 2:
      return firefly::RoutingAlgorithm::ShortestPath;
    case 3:
      return firefly::RoutingAlgorithm::SprayAndWait;
    case 4:
      return firefly::RoutingAlgorithm::Adaptive;
    default:
      return firefly::RoutingAlgorithm::ControlledFlooding;
  }
}

firefly::NodeConfig FromNodeConfigDto(JNIEnv* env, jobject dto) {
  firefly::NodeConfig cfg;
  cfg.display_name = ReadStringField(env, dto, g_cache.config_display_name);
  cfg.default_max_hops =
      static_cast<uint32_t>(std::max<jint>(0, env->GetIntField(dto, g_cache.config_default_max_hops)));
  cfg.default_ttl_ms = std::max<int64_t>(0, env->GetLongField(dto, g_cache.config_default_ttl_ms));
  cfg.max_text_payload_bytes = static_cast<size_t>(
      std::max<jint>(0, env->GetIntField(dto, g_cache.config_max_text_payload_bytes)));
  cfg.max_packet_bytes =
      static_cast<size_t>(std::max<jint>(0, env->GetIntField(dto, g_cache.config_max_packet_bytes)));
  cfg.max_relay_storage_bytes = static_cast<size_t>(
      std::max<jlong>(0, env->GetLongField(dto, g_cache.config_max_relay_storage_bytes)));
  cfg.max_seen_messages =
      static_cast<size_t>(std::max<jint>(0, env->GetIntField(dto, g_cache.config_max_seen_messages)));
  cfg.relay_enabled = env->GetBooleanField(dto, g_cache.config_relay_enabled) == JNI_TRUE;
  cfg.relay_eviction_policy =
      ToEvictionPolicy(env->GetIntField(dto, g_cache.config_relay_eviction_policy));
  cfg.max_clock_skew_ms =
      std::max<int64_t>(0, env->GetLongField(dto, g_cache.config_max_clock_skew_ms));
  cfg.rate_limit_packets_per_sec =
      env->GetDoubleField(dto, g_cache.config_rate_limit_packets_per_sec);
  cfg.rate_limit_burst = env->GetDoubleField(dto, g_cache.config_rate_limit_burst);
  cfg.send_read_receipts = env->GetBooleanField(dto, g_cache.config_send_read_receipts) == JNI_TRUE;
  cfg.routing_algorithm =
      ToRoutingAlgorithm(env->GetIntField(dto, g_cache.config_routing_algorithm));
  return cfg;
}

jobject ToSendResult(JNIEnv* env, jint error_code, const std::string* message_id,
                     const std::string* error_message) {
  jstring j_msg_id = (message_id != nullptr) ? ToJString(env, *message_id) : nullptr;
  jstring j_err_msg = (error_message != nullptr) ? ToJString(env, *error_message) : nullptr;
  jobject result = env->NewObject(g_cache.send_result_class, g_cache.send_result_ctor, error_code,
                                  j_msg_id, j_err_msg);
  if (j_msg_id != nullptr) {
    env->DeleteLocalRef(j_msg_id);
  }
  if (j_err_msg != nullptr) {
    env->DeleteLocalRef(j_err_msg);
  }
  CheckAndClearException(env, "ToSendResult");
  return result;
}

jobject ToNodeStatsDto(JNIEnv* env, const firefly::NodeStats& s) {
  jobject obj = env->NewObject(
      g_cache.node_stats_class, g_cache.node_stats_ctor, static_cast<jlong>(s.messages_sent),
      static_cast<jlong>(s.messages_delivered_to_self), static_cast<jlong>(s.receipts_received),
      static_cast<jlong>(s.messages_relayed), static_cast<jlong>(s.messages_expired),
      static_cast<jlong>(s.dropped_duplicate), static_cast<jlong>(s.dropped_expired),
      static_cast<jlong>(s.dropped_max_hops), static_cast<jlong>(s.dropped_malformed),
      static_cast<jlong>(s.dropped_auth_failed), static_cast<jlong>(s.dropped_rate_limited),
      static_cast<jlong>(s.dropped_blocked), static_cast<jlong>(s.dropped_relay_disabled),
      static_cast<jlong>(s.evicted_relay_messages));
  CheckAndClearException(env, "ToNodeStatsDto");
  return obj;
}

std::optional<firefly::Contact> FromContactDto(JNIEnv* env, jobject dto) {
  if (dto == nullptr) {
    return std::nullopt;
  }
  firefly::Contact contact;
  contact.identity.device_id = ReadStringField(env, dto, g_cache.contact_device_id);
  if (!ReadFixedByteArrayField(env, dto, g_cache.contact_sign_pk,
                               contact.identity.sign_public_key) ||
      !ReadFixedByteArrayField(env, dto, g_cache.contact_box_pk,
                               contact.identity.box_public_key)) {
    LOGE("ContactRecordDto has invalid public key lengths");
    return std::nullopt;
  }
  contact.display_name = ReadStringField(env, dto, g_cache.contact_display_name);
  contact.verified = env->GetBooleanField(dto, g_cache.contact_verified) == JNI_TRUE;
  contact.blocked = env->GetBooleanField(dto, g_cache.contact_blocked) == JNI_TRUE;
  return contact;
}

jobject ToOutgoingDto(JNIEnv* env, const firefly::OutgoingRecord& r) {
  jstring msg_id = ToJString(env, r.message_id);
  jstring recipient_id = ToJString(env, r.recipient_id);
  jbyteArray packet = ToByteArray(env, r.serialized_packet);
  jstring acked_id = ToJString(env, r.acked_message_id);
  jobjectArray forwarded = ToStringArray(env, r.forwarded_peers);

  jobject dto = nullptr;
  if (msg_id != nullptr && recipient_id != nullptr && packet != nullptr && acked_id != nullptr &&
      forwarded != nullptr) {
    dto = env->NewObject(g_cache.outgoing_class, g_cache.outgoing_ctor, msg_id, recipient_id,
                         packet, static_cast<jint>(r.state), static_cast<jlong>(r.created_at_ms),
                         static_cast<jlong>(r.expires_at_ms), static_cast<jint>(r.max_hops),
                         static_cast<jboolean>(r.is_receipt ? JNI_TRUE : JNI_FALSE), acked_id,
                         static_cast<jlong>(r.sequence_number), forwarded);
    CheckAndClearException(env, "ToOutgoingDto");
  }

  if (msg_id != nullptr) env->DeleteLocalRef(msg_id);
  if (recipient_id != nullptr) env->DeleteLocalRef(recipient_id);
  if (packet != nullptr) env->DeleteLocalRef(packet);
  if (acked_id != nullptr) env->DeleteLocalRef(acked_id);
  if (forwarded != nullptr) env->DeleteLocalRef(forwarded);
  return dto;
}

std::optional<firefly::OutgoingRecord> FromOutgoingDto(JNIEnv* env, jobject dto) {
  if (dto == nullptr) {
    return std::nullopt;
  }
  firefly::OutgoingRecord r;
  r.message_id = ReadStringField(env, dto, g_cache.outgoing_message_id);
  r.recipient_id = ReadStringField(env, dto, g_cache.outgoing_recipient_id);
  r.serialized_packet = ReadByteArrayField(env, dto, g_cache.outgoing_serialized_packet);
  r.state = ToMessageState(env->GetIntField(dto, g_cache.outgoing_state));
  r.created_at_ms = env->GetLongField(dto, g_cache.outgoing_created_at_ms);
  r.expires_at_ms = env->GetLongField(dto, g_cache.outgoing_expires_at_ms);
  r.max_hops = static_cast<uint32_t>(std::max<jint>(0, env->GetIntField(dto, g_cache.outgoing_max_hops)));
  r.is_receipt = env->GetBooleanField(dto, g_cache.outgoing_is_receipt) == JNI_TRUE;
  r.acked_message_id = ReadStringField(env, dto, g_cache.outgoing_acked_message_id);
  r.sequence_number = static_cast<uint64_t>(env->GetLongField(dto, g_cache.outgoing_sequence_number));
  r.forwarded_peers = ReadStringSetField(env, dto, g_cache.outgoing_forwarded_peers);
  return r;
}

jobject ToRelayDto(JNIEnv* env, const firefly::RelayRecord& r) {
  jstring msg_id = ToJString(env, r.message_id);
  jstring sender_id = ToJString(env, r.sender_id);
  jstring recipient_id = ToJString(env, r.recipient_id);
  jstring prev_hop = ToJString(env, r.previous_hop_id);
  jbyteArray packet = ToByteArray(env, r.serialized_packet);
  jobjectArray forwarded = ToStringArray(env, r.forwarded_peers);

  jobject dto = nullptr;
  if (msg_id != nullptr && sender_id != nullptr && recipient_id != nullptr && prev_hop != nullptr &&
      packet != nullptr && forwarded != nullptr) {
    dto = env->NewObject(g_cache.relay_class, g_cache.relay_ctor, msg_id, sender_id, recipient_id,
                         prev_hop, packet, static_cast<jlong>(r.size_bytes),
                         static_cast<jlong>(r.received_at_ms), static_cast<jlong>(r.expires_at_ms),
                         static_cast<jint>(r.hop_count), static_cast<jint>(r.max_hops), forwarded);
    CheckAndClearException(env, "ToRelayDto");
  }

  if (msg_id != nullptr) env->DeleteLocalRef(msg_id);
  if (sender_id != nullptr) env->DeleteLocalRef(sender_id);
  if (recipient_id != nullptr) env->DeleteLocalRef(recipient_id);
  if (prev_hop != nullptr) env->DeleteLocalRef(prev_hop);
  if (packet != nullptr) env->DeleteLocalRef(packet);
  if (forwarded != nullptr) env->DeleteLocalRef(forwarded);
  return dto;
}

std::optional<firefly::RelayRecord> FromRelayDto(JNIEnv* env, jobject dto) {
  if (dto == nullptr) {
    return std::nullopt;
  }
  firefly::RelayRecord r;
  r.message_id = ReadStringField(env, dto, g_cache.relay_message_id);
  r.sender_id = ReadStringField(env, dto, g_cache.relay_sender_id);
  r.recipient_id = ReadStringField(env, dto, g_cache.relay_recipient_id);
  r.previous_hop_id = ReadStringField(env, dto, g_cache.relay_previous_hop_id);
  r.serialized_packet = ReadByteArrayField(env, dto, g_cache.relay_serialized_packet);
  r.size_bytes =
      static_cast<size_t>(std::max<jlong>(0, env->GetLongField(dto, g_cache.relay_size_bytes)));
  r.received_at_ms = env->GetLongField(dto, g_cache.relay_received_at_ms);
  r.expires_at_ms = env->GetLongField(dto, g_cache.relay_expires_at_ms);
  r.hop_count = static_cast<uint32_t>(std::max<jint>(0, env->GetIntField(dto, g_cache.relay_hop_count)));
  r.max_hops = static_cast<uint32_t>(std::max<jint>(0, env->GetIntField(dto, g_cache.relay_max_hops)));
  r.forwarded_peers = ReadStringSetField(env, dto, g_cache.relay_forwarded_peers);
  return r;
}

jobject ToDeliveredDto(JNIEnv* env, const firefly::DeliveredMessage& m) {
  jstring msg_id = ToJString(env, m.message_id);
  jstring sender_id = ToJString(env, m.sender_id);
  jstring recipient_id = ToJString(env, m.recipient_id);
  jstring text_body = ToJString(env, m.text_body);

  jobject dto = nullptr;
  if (msg_id != nullptr && sender_id != nullptr && recipient_id != nullptr &&
      text_body != nullptr) {
    dto = env->NewObject(g_cache.delivered_class, g_cache.delivered_ctor, msg_id, sender_id,
                         recipient_id, text_body, static_cast<jlong>(m.created_at_ms),
                         static_cast<jlong>(m.received_at_ms), static_cast<jint>(m.hop_count),
                         static_cast<jlong>(m.sequence_number));
    CheckAndClearException(env, "ToDeliveredDto");
  }

  if (msg_id != nullptr) env->DeleteLocalRef(msg_id);
  if (sender_id != nullptr) env->DeleteLocalRef(sender_id);
  if (recipient_id != nullptr) env->DeleteLocalRef(recipient_id);
  if (text_body != nullptr) env->DeleteLocalRef(text_body);
  return dto;
}

std::optional<firefly::DeliveredMessage> FromDeliveredDto(JNIEnv* env, jobject dto) {
  if (dto == nullptr) {
    return std::nullopt;
  }
  firefly::DeliveredMessage m;
  m.message_id = ReadStringField(env, dto, g_cache.delivered_message_id);
  m.sender_id = ReadStringField(env, dto, g_cache.delivered_sender_id);
  m.recipient_id = ReadStringField(env, dto, g_cache.delivered_recipient_id);
  m.text_body = ReadStringField(env, dto, g_cache.delivered_text_body);
  m.created_at_ms = env->GetLongField(dto, g_cache.delivered_created_at_ms);
  m.received_at_ms = env->GetLongField(dto, g_cache.delivered_received_at_ms);
  m.hop_count =
      static_cast<uint32_t>(std::max<jint>(0, env->GetIntField(dto, g_cache.delivered_hop_count)));
  m.sequence_number =
      static_cast<uint64_t>(env->GetLongField(dto, g_cache.delivered_sequence_number));
  return m;
}

jobject ToReceiptDto(JNIEnv* env, const firefly::DeliveryReceiptRecord& r) {
  jstring acked_id = ToJString(env, r.acked_message_id);
  jstring from_id = ToJString(env, r.from_device_id);

  jobject dto = nullptr;
  if (acked_id != nullptr && from_id != nullptr) {
    dto = env->NewObject(g_cache.receipt_class, g_cache.receipt_ctor, acked_id, from_id,
                         static_cast<jlong>(r.received_at_ms),
                         static_cast<jint>(r.observed_hop_count),
                         static_cast<jboolean>(r.is_read ? JNI_TRUE : JNI_FALSE));
    CheckAndClearException(env, "ToReceiptDto");
  }

  if (acked_id != nullptr) env->DeleteLocalRef(acked_id);
  if (from_id != nullptr) env->DeleteLocalRef(from_id);
  return dto;
}

std::optional<firefly::DeliveryReceiptRecord> FromReceiptDto(JNIEnv* env, jobject dto) {
  if (dto == nullptr) {
    return std::nullopt;
  }
  firefly::DeliveryReceiptRecord r;
  r.acked_message_id = ReadStringField(env, dto, g_cache.receipt_acked_message_id);
  r.from_device_id = ReadStringField(env, dto, g_cache.receipt_from_device_id);
  r.received_at_ms = env->GetLongField(dto, g_cache.receipt_received_at_ms);
  r.observed_hop_count = static_cast<uint32_t>(
      std::max<jint>(0, env->GetIntField(dto, g_cache.receipt_observed_hop_count)));
  r.is_read = env->GetBooleanField(dto, g_cache.receipt_is_read) == JNI_TRUE;
  return r;
}

jobject ToPeerDto(JNIEnv* env, const firefly::PeerInfo& p) {
  jstring device_id = ToJString(env, p.device_id);
  jstring display_name = ToJString(env, p.display_name);

  jobject dto = nullptr;
  if (device_id != nullptr && display_name != nullptr) {
    dto = env->NewObject(g_cache.peer_class, g_cache.peer_ctor, device_id, display_name,
                         static_cast<jint>(p.rssi_dbm),
                         static_cast<jboolean>(p.connected ? JNI_TRUE : JNI_FALSE),
                         static_cast<jboolean>(p.relay_enabled ? JNI_TRUE : JNI_FALSE),
                         static_cast<jlong>(p.last_seen_ms));
    CheckAndClearException(env, "ToPeerDto");
  }

  if (device_id != nullptr) env->DeleteLocalRef(device_id);
  if (display_name != nullptr) env->DeleteLocalRef(display_name);
  return dto;
}

std::optional<firefly::PeerInfo> FromPeerDto(JNIEnv* env, jobject dto) {
  if (dto == nullptr) {
    return std::nullopt;
  }
  firefly::PeerInfo p;
  p.device_id = ReadStringField(env, dto, g_cache.peer_device_id);
  p.display_name = ReadStringField(env, dto, g_cache.peer_display_name);
  p.rssi_dbm = env->GetIntField(dto, g_cache.peer_rssi_dbm);
  p.connected = env->GetBooleanField(dto, g_cache.peer_connected) == JNI_TRUE;
  p.relay_enabled = env->GetBooleanField(dto, g_cache.peer_relay_enabled) == JNI_TRUE;
  p.last_seen_ms = env->GetLongField(dto, g_cache.peer_last_seen_ms);
  return p;
}

jobject ToNetworkEventDto(JNIEnv* env, const firefly::NetworkEvent& e) {
  jstring category = ToJString(env, e.category);
  jstring detail = ToJString(env, e.detail);
  jstring peer_id = ToJString(env, e.peer_id);
  jstring message_id = ToJString(env, e.message_id);

  jobject dto = nullptr;
  if (category != nullptr && detail != nullptr && peer_id != nullptr && message_id != nullptr) {
    dto = env->NewObject(g_cache.event_class, g_cache.event_ctor,
                         static_cast<jlong>(e.timestamp_ms), category, detail, peer_id, message_id);
    CheckAndClearException(env, "ToNetworkEventDto");
  }

  if (category != nullptr) env->DeleteLocalRef(category);
  if (detail != nullptr) env->DeleteLocalRef(detail);
  if (peer_id != nullptr) env->DeleteLocalRef(peer_id);
  if (message_id != nullptr) env->DeleteLocalRef(message_id);
  return dto;
}

std::optional<firefly::NetworkEvent> FromNetworkEventDto(JNIEnv* env, jobject dto) {
  if (dto == nullptr) {
    return std::nullopt;
  }
  firefly::NetworkEvent e;
  e.timestamp_ms = env->GetLongField(dto, g_cache.event_timestamp_ms);
  e.category = ReadStringField(env, dto, g_cache.event_category);
  e.detail = ReadStringField(env, dto, g_cache.event_detail);
  e.peer_id = ReadStringField(env, dto, g_cache.event_peer_id);
  e.message_id = ReadStringField(env, dto, g_cache.event_message_id);
  return e;
}

template <typename T, typename Converter>
std::vector<T> ReadDtoVector(JNIEnv* env, jobjectArray arr, const char* context,
                             Converter convert) {
  std::vector<T> out;
  if (arr == nullptr) {
    return out;
  }
  const jsize len = env->GetArrayLength(arr);
  if (len <= 0) {
    return out;
  }
  out.reserve(static_cast<size_t>(len));
  for (jsize i = 0; i < len; ++i) {
    jobject elem = env->GetObjectArrayElement(arr, i);
    if (CheckAndClearException(env, context)) {
      break;
    }
    if (elem != nullptr) {
      auto parsed = convert(env, elem);
      env->DeleteLocalRef(elem);
      if (parsed.has_value()) {
        out.push_back(std::move(*parsed));
      }
    }
  }
  return out;
}

class JniStorage final : public firefly::IStorage {
 public:
  explicit JniStorage(jobject bridge_ref) : bridge_(bridge_ref) {}

  bool UpsertContact(const firefly::Contact& contact) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return false;

    jstring id = ToJString(env, contact.identity.device_id);
    jbyteArray sign_pk =
        ToByteArray(env, contact.identity.sign_public_key.data(), contact.identity.sign_public_key.size());
    jbyteArray box_pk =
        ToByteArray(env, contact.identity.box_public_key.data(), contact.identity.box_public_key.size());
    jstring name = ToJString(env, contact.display_name);
    if (id == nullptr || sign_pk == nullptr || box_pk == nullptr || name == nullptr) {
      return false;
    }
    const jboolean ok = env->CallBooleanMethod(
        bridge_, g_cache.storage_upsert_contact, id, sign_pk, box_pk, name,
        static_cast<jboolean>(contact.verified ? JNI_TRUE : JNI_FALSE),
        static_cast<jboolean>(contact.blocked ? JNI_TRUE : JNI_FALSE));
    if (CheckAndClearException(env, "upsertContact")) return false;
    return ok == JNI_TRUE;
  }

  bool RemoveContact(const firefly::DeviceId& device_id) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 8);
    if (!frame.active()) return false;

    jstring id = ToJString(env, device_id);
    if (id == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_remove_contact, id);
    if (CheckAndClearException(env, "removeContact")) return false;
    return ok == JNI_TRUE;
  }

  std::optional<firefly::Contact> GetContact(const firefly::DeviceId& device_id) const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return std::nullopt;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return std::nullopt;

    jstring id = ToJString(env, device_id);
    if (id == nullptr) return std::nullopt;
    jobject dto = env->CallObjectMethod(bridge_, g_cache.storage_get_contact, id);
    if (CheckAndClearException(env, "getContact") || dto == nullptr) return std::nullopt;
    return FromContactDto(env, dto);
  }

  std::vector<firefly::Contact> ListContacts() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return {};
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return {};

    auto arr =
        static_cast<jobjectArray>(env->CallObjectMethod(bridge_, g_cache.storage_list_contacts));
    if (CheckAndClearException(env, "listContacts")) return {};
    return ReadDtoVector<firefly::Contact>(env, arr, "listContacts", FromContactDto);
  }

  bool UpsertOutgoing(const firefly::OutgoingRecord& record) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return false;

    jobject dto = ToOutgoingDto(env, record);
    if (dto == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_upsert_outgoing, dto);
    if (CheckAndClearException(env, "upsertOutgoing")) return false;
    return ok == JNI_TRUE;
  }

  bool RemoveOutgoing(const firefly::MessageId& message_id) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 8);
    if (!frame.active()) return false;

    jstring id = ToJString(env, message_id);
    if (id == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_remove_outgoing, id);
    if (CheckAndClearException(env, "removeOutgoing")) return false;
    return ok == JNI_TRUE;
  }

  std::optional<firefly::OutgoingRecord> GetOutgoing(
      const firefly::MessageId& message_id) const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return std::nullopt;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return std::nullopt;

    jstring id = ToJString(env, message_id);
    if (id == nullptr) return std::nullopt;
    jobject dto = env->CallObjectMethod(bridge_, g_cache.storage_get_outgoing, id);
    if (CheckAndClearException(env, "getOutgoing") || dto == nullptr) return std::nullopt;
    return FromOutgoingDto(env, dto);
  }

  std::vector<firefly::OutgoingRecord> ListOutgoing() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return {};
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return {};

    auto arr =
        static_cast<jobjectArray>(env->CallObjectMethod(bridge_, g_cache.storage_list_outgoing));
    if (CheckAndClearException(env, "listOutgoing")) return {};
    return ReadDtoVector<firefly::OutgoingRecord>(env, arr, "listOutgoing", FromOutgoingDto);
  }

  bool UpsertRelay(const firefly::RelayRecord& record) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return false;

    jobject dto = ToRelayDto(env, record);
    if (dto == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_upsert_relay, dto);
    if (CheckAndClearException(env, "upsertRelay")) return false;
    return ok == JNI_TRUE;
  }

  bool RemoveRelay(const firefly::MessageId& message_id) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 8);
    if (!frame.active()) return false;

    jstring id = ToJString(env, message_id);
    if (id == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_remove_relay, id);
    if (CheckAndClearException(env, "removeRelay")) return false;
    return ok == JNI_TRUE;
  }

  std::optional<firefly::RelayRecord> GetRelay(
      const firefly::MessageId& message_id) const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return std::nullopt;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return std::nullopt;

    jstring id = ToJString(env, message_id);
    if (id == nullptr) return std::nullopt;
    jobject dto = env->CallObjectMethod(bridge_, g_cache.storage_get_relay, id);
    if (CheckAndClearException(env, "getRelay") || dto == nullptr) return std::nullopt;
    return FromRelayDto(env, dto);
  }

  std::vector<firefly::RelayRecord> ListRelay() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return {};
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return {};

    auto arr = static_cast<jobjectArray>(env->CallObjectMethod(bridge_, g_cache.storage_list_relay));
    if (CheckAndClearException(env, "listRelay")) return {};
    return ReadDtoVector<firefly::RelayRecord>(env, arr, "listRelay", FromRelayDto);
  }

  size_t TotalRelayBytes() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return 0;
    JNIEnv* env = scoped.get();
    const jlong bytes = env->CallLongMethod(bridge_, g_cache.storage_total_relay_bytes);
    if (CheckAndClearException(env, "totalRelayBytes")) return 0;
    return static_cast<size_t>(std::max<jlong>(0, bytes));
  }

  bool HasSeenMessage(const firefly::MessageId& message_id) const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 8);
    if (!frame.active()) return false;

    jstring id = ToJString(env, message_id);
    if (id == nullptr) return false;
    const jboolean seen = env->CallBooleanMethod(bridge_, g_cache.storage_has_seen_message, id);
    if (CheckAndClearException(env, "hasSeenMessage")) return false;
    return seen == JNI_TRUE;
  }

  bool MarkMessageSeen(const firefly::MessageId& message_id, int64_t expires_at_ms,
                       int64_t seen_at_ms) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 8);
    if (!frame.active()) return false;

    jstring id = ToJString(env, message_id);
    if (id == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_mark_message_seen, id,
                                               static_cast<jlong>(expires_at_ms),
                                               static_cast<jlong>(seen_at_ms));
    if (CheckAndClearException(env, "markMessageSeen")) return false;
    return ok == JNI_TRUE;
  }

  size_t SeenMessageCount() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return 0;
    JNIEnv* env = scoped.get();
    const jlong count = env->CallLongMethod(bridge_, g_cache.storage_seen_message_count);
    if (CheckAndClearException(env, "seenMessageCount")) return 0;
    return static_cast<size_t>(std::max<jlong>(0, count));
  }

  size_t PurgeExpiredSeen(int64_t now_ms) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return 0;
    JNIEnv* env = scoped.get();
    const jlong count =
        env->CallLongMethod(bridge_, g_cache.storage_purge_expired_seen, static_cast<jlong>(now_ms));
    if (CheckAndClearException(env, "purgeExpiredSeen")) return 0;
    return static_cast<size_t>(std::max<jlong>(0, count));
  }

  bool EvictOldestSeen() override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_evict_oldest_seen);
    if (CheckAndClearException(env, "evictOldestSeen")) return false;
    return ok == JNI_TRUE;
  }

  bool SaveReceivedMessage(const firefly::DeliveredMessage& message) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return false;

    jobject dto = ToDeliveredDto(env, message);
    if (dto == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_save_received_message, dto);
    if (CheckAndClearException(env, "saveReceivedMessage")) return false;
    return ok == JNI_TRUE;
  }

  std::optional<firefly::DeliveredMessage> GetReceivedMessage(
      const firefly::MessageId& message_id) const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return std::nullopt;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return std::nullopt;

    jstring id = ToJString(env, message_id);
    if (id == nullptr) return std::nullopt;
    jobject dto = env->CallObjectMethod(bridge_, g_cache.storage_get_received_message, id);
    if (CheckAndClearException(env, "getReceivedMessage") || dto == nullptr) return std::nullopt;
    return FromDeliveredDto(env, dto);
  }

  std::vector<firefly::DeliveredMessage> ListReceivedMessages() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return {};
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return {};

    auto arr = static_cast<jobjectArray>(
        env->CallObjectMethod(bridge_, g_cache.storage_list_received_messages));
    if (CheckAndClearException(env, "listReceivedMessages")) return {};
    return ReadDtoVector<firefly::DeliveredMessage>(env, arr, "listReceivedMessages",
                                                    FromDeliveredDto);
  }

  bool SaveReceipt(const firefly::DeliveryReceiptRecord& receipt) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return false;

    jobject dto = ToReceiptDto(env, receipt);
    if (dto == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_save_receipt, dto);
    if (CheckAndClearException(env, "saveReceipt")) return false;
    return ok == JNI_TRUE;
  }

  std::vector<firefly::DeliveryReceiptRecord> ListReceipts() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return {};
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return {};

    auto arr =
        static_cast<jobjectArray>(env->CallObjectMethod(bridge_, g_cache.storage_list_receipts));
    if (CheckAndClearException(env, "listReceipts")) return {};
    return ReadDtoVector<firefly::DeliveryReceiptRecord>(env, arr, "listReceipts", FromReceiptDto);
  }

  bool UpsertPeer(const firefly::PeerInfo& peer) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return false;

    jobject dto = ToPeerDto(env, peer);
    if (dto == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_upsert_peer, dto);
    if (CheckAndClearException(env, "upsertPeer")) return false;
    return ok == JNI_TRUE;
  }

  std::optional<firefly::PeerInfo> GetPeer(const firefly::DeviceId& device_id) const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return std::nullopt;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return std::nullopt;

    jstring id = ToJString(env, device_id);
    if (id == nullptr) return std::nullopt;
    jobject dto = env->CallObjectMethod(bridge_, g_cache.storage_get_peer, id);
    if (CheckAndClearException(env, "getPeer") || dto == nullptr) return std::nullopt;
    return FromPeerDto(env, dto);
  }

  std::vector<firefly::PeerInfo> ListPeers() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return {};
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return {};

    auto arr = static_cast<jobjectArray>(env->CallObjectMethod(bridge_, g_cache.storage_list_peers));
    if (CheckAndClearException(env, "listPeers")) return {};
    return ReadDtoVector<firefly::PeerInfo>(env, arr, "listPeers", FromPeerDto);
  }

  bool AppendNetworkEvent(const firefly::NetworkEvent& event) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return false;

    jstring category = ToJString(env, event.category);
    jstring detail = ToJString(env, event.detail);
    jstring peer_id = ToJString(env, event.peer_id);
    jstring message_id = ToJString(env, event.message_id);
    if (category == nullptr || detail == nullptr || peer_id == nullptr || message_id == nullptr) {
      return false;
    }
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.storage_append_network_event,
                                               static_cast<jlong>(event.timestamp_ms), category,
                                               detail, peer_id, message_id);
    if (CheckAndClearException(env, "appendNetworkEvent")) return false;
    return ok == JNI_TRUE;
  }

  std::vector<firefly::NetworkEvent> ListNetworkEvents() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return {};
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return {};

    auto arr = static_cast<jobjectArray>(
        env->CallObjectMethod(bridge_, g_cache.storage_list_network_events));
    if (CheckAndClearException(env, "listNetworkEvents")) return {};
    return ReadDtoVector<firefly::NetworkEvent>(env, arr, "listNetworkEvents", FromNetworkEventDto);
  }

  void Clear() override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return;
    JNIEnv* env = scoped.get();
    env->CallVoidMethod(bridge_, g_cache.storage_clear_all);
    CheckAndClearException(env, "clearAll");
  }

 private:
  jobject bridge_;
};

class JniTransport final : public firefly::ITransport {
 public:
  explicit JniTransport(jobject bridge_ref) : bridge_(bridge_ref) {}

  bool SendPacket(const firefly::DeviceId& peer_id, const std::vector<uint8_t>& packet) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return false;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return false;

    jstring id = ToJString(env, peer_id);
    jbyteArray bytes = ToByteArray(env, packet);
    if (id == nullptr || bytes == nullptr) return false;
    const jboolean ok = env->CallBooleanMethod(bridge_, g_cache.transport_send_packet, id, bytes);
    if (CheckAndClearException(env, "sendPacket")) return false;
    return ok == JNI_TRUE;
  }

  std::vector<firefly::PeerInfo> ConnectedPeers() const override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return {};
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 32);
    if (!frame.active()) return {};

    auto arr = static_cast<jobjectArray>(
        env->CallObjectMethod(bridge_, g_cache.transport_connected_peers));
    if (CheckAndClearException(env, "connectedPeers")) return {};
    return ReadDtoVector<firefly::PeerInfo>(env, arr, "connectedPeers", FromPeerDto);
  }

 private:
  jobject bridge_;
};

class JniEventSink final : public firefly::IEventSink {
 public:
  explicit JniEventSink(jobject bridge_ref) : bridge_(bridge_ref) {}

  void OnMessageReceived(const firefly::DeliveredMessage& message) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return;

    jobject dto = ToDeliveredDto(env, message);
    if (dto == nullptr) return;
    env->CallVoidMethod(bridge_, g_cache.event_on_message_received, dto);
    CheckAndClearException(env, "onMessageReceived");
  }

  void OnMessageStateChanged(const firefly::MessageId& message_id,
                             firefly::MessageState state) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 8);
    if (!frame.active()) return;

    jstring id = ToJString(env, message_id);
    if (id == nullptr) return;
    env->CallVoidMethod(bridge_, g_cache.event_on_message_state_changed, id,
                        static_cast<jint>(state));
    CheckAndClearException(env, "onMessageStateChanged");
  }

  void OnPeerUpdated(const firefly::PeerInfo& peer) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return;

    jobject dto = ToPeerDto(env, peer);
    if (dto == nullptr) return;
    env->CallVoidMethod(bridge_, g_cache.event_on_peer_updated, dto);
    CheckAndClearException(env, "onPeerUpdated");
  }

  void OnNetworkEvent(const firefly::NetworkEvent& event) override {
    ScopedJniEnv scoped;
    if (!scoped.valid()) return;
    JNIEnv* env = scoped.get();
    ScopedLocalFrame frame(env, 16);
    if (!frame.active()) return;

    jobject dto = ToNetworkEventDto(env, event);
    if (dto == nullptr) return;
    env->CallVoidMethod(bridge_, g_cache.event_on_network_event, dto);
    CheckAndClearException(env, "onNetworkEvent");
  }

 private:
  jobject bridge_;
};

struct NativeNodeContext {
  std::mutex mutex;
  jobject storage_ref = nullptr;
  jobject transport_ref = nullptr;
  jobject event_ref = nullptr;
  firefly::SystemClock clock;
  std::unique_ptr<firefly::InMemoryStorage> fallback_storage;
  std::unique_ptr<JniStorage> jni_storage;
  std::unique_ptr<JniTransport> jni_transport;
  std::unique_ptr<JniEventSink> jni_event_sink;
  std::unique_ptr<firefly::MeshNode> node;

  ~NativeNodeContext() {
    node.reset();
    jni_event_sink.reset();
    jni_transport.reset();
    jni_storage.reset();
    fallback_storage.reset();
    if (storage_ref != nullptr || transport_ref != nullptr || event_ref != nullptr) {
      ScopedJniEnv scoped;
      if (scoped.valid()) {
        ReleaseRefs(scoped.get());
      }
    }
  }

  void ReleaseRefs(JNIEnv* env) {
    if (storage_ref != nullptr) {
      env->DeleteGlobalRef(storage_ref);
      storage_ref = nullptr;
    }
    if (transport_ref != nullptr) {
      env->DeleteGlobalRef(transport_ref);
      transport_ref = nullptr;
    }
    if (event_ref != nullptr) {
      env->DeleteGlobalRef(event_ref);
      event_ref = nullptr;
    }
  }
};

NativeNodeContext* AsContext(jlong handle) {
  return reinterpret_cast<NativeNodeContext*>(handle);
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
  g_vm = vm;
  JNIEnv* env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || env == nullptr) {
    LOGE("Failed to obtain JNIEnv in JNI_OnLoad");
    return JNI_ERR;
  }
  if (!InitCache(env)) {
    ClearCache(env);
    LOGE("Failed to initialize JNI class/method/field cache");
    return JNI_ERR;
  }
  firefly::CryptoEngine::EnsureInitialized();
  return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM* vm, void* /*reserved*/) {
  JNIEnv* env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK && env != nullptr) {
    ClearCache(env);
  }
  g_vm = nullptr;
}

JNIEXPORT jobject JNICALL
Java_com_firefly_mesh_nativebridge_FireflyNative_nativeGenerateIdentity(JNIEnv* env,
                                                                        jobject /*thiz*/) {
  firefly::IdentityKeyPair identity = firefly::CryptoEngine::GenerateIdentity();

  jstring device_id = ToJString(env, identity.public_identity.device_id);
  jbyteArray sign_pk = ToByteArray(env, identity.public_identity.sign_public_key.data(),
                                   identity.public_identity.sign_public_key.size());
  jbyteArray sign_sk =
      ToByteArray(env, identity.sign_secret_key.data(), identity.sign_secret_key.size());
  jbyteArray box_pk = ToByteArray(env, identity.public_identity.box_public_key.data(),
                                  identity.public_identity.box_public_key.size());
  jbyteArray box_sk =
      ToByteArray(env, identity.box_secret_key.data(), identity.box_secret_key.size());

  jobject result = nullptr;
  if (device_id != nullptr && sign_pk != nullptr && sign_sk != nullptr && box_pk != nullptr &&
      box_sk != nullptr) {
    result = env->NewObject(g_cache.native_identity_class, g_cache.native_identity_ctor, device_id,
                            sign_pk, sign_sk, box_pk, box_sk);
    CheckAndClearException(env, "nativeGenerateIdentity NewObject");
  }

  if (device_id != nullptr) env->DeleteLocalRef(device_id);
  if (sign_pk != nullptr) env->DeleteLocalRef(sign_pk);
  if (sign_sk != nullptr) env->DeleteLocalRef(sign_sk);
  if (box_pk != nullptr) env->DeleteLocalRef(box_pk);
  if (box_sk != nullptr) env->DeleteLocalRef(box_sk);
  return result;
}

JNIEXPORT jstring JNICALL
Java_com_firefly_mesh_nativebridge_FireflyNative_nativeDeriveDeviceId(JNIEnv* env,
                                                                      jobject /*thiz*/,
                                                                      jbyteArray sign_public_key,
                                                                      jbyteArray box_public_key) {
  std::array<uint8_t, firefly::kSignPublicKeyBytes> sign_pk{};
  std::array<uint8_t, firefly::kBoxPublicKeyBytes> box_pk{};
  if (!CopyFixedBytes(env, sign_public_key, sign_pk) ||
      !CopyFixedBytes(env, box_public_key, box_pk)) {
    ThrowException(env, g_cache.illegal_arg_class,
                   "signPublicKey and boxPublicKey must be 32 bytes each");
    return nullptr;
  }
  const firefly::DeviceId device_id = firefly::CryptoEngine::DeriveDeviceId(sign_pk, box_pk);
  return ToJString(env, device_id);
}

JNIEXPORT jstring JNICALL
Java_com_firefly_mesh_nativebridge_FireflyNative_nativeComputeSafetyNumber(
    JNIEnv* env, jobject /*thiz*/, jbyteArray a_sign_pk, jbyteArray a_box_pk, jbyteArray b_sign_pk,
    jbyteArray b_box_pk) {
  firefly::PublicIdentity a;
  firefly::PublicIdentity b;
  if (!CopyFixedBytes(env, a_sign_pk, a.sign_public_key) ||
      !CopyFixedBytes(env, a_box_pk, a.box_public_key) ||
      !CopyFixedBytes(env, b_sign_pk, b.sign_public_key) ||
      !CopyFixedBytes(env, b_box_pk, b.box_public_key)) {
    ThrowException(env, g_cache.illegal_arg_class, "All public keys must be 32 bytes each");
    return nullptr;
  }
  const std::string safety = firefly::CryptoEngine::ComputeSafetyNumber(a, b);
  return ToJString(env, safety);
}

JNIEXPORT jstring JNICALL
Java_com_firefly_mesh_nativebridge_FireflyNative_nativeGenerateUuidV4(JNIEnv* env,
                                                                      jobject /*thiz*/) {
  const firefly::MessageId uuid = firefly::CryptoEngine::GenerateUuidV4();
  return ToJString(env, uuid);
}

JNIEXPORT jlong JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeInitNode(
    JNIEnv* env, jobject /*thiz*/, jobject identity_dto, jobject config_dto, jobject storage_bridge,
    jobject transport_bridge, jobject event_bridge) {
  if (identity_dto == nullptr || config_dto == nullptr || transport_bridge == nullptr) {
    ThrowException(env, g_cache.illegal_arg_class,
                   "identity, config, and transportBridge must not be null");
    return 0;
  }

  firefly::IdentityKeyPair identity;
  identity.public_identity.device_id =
      ReadStringField(env, identity_dto, g_cache.native_identity_device_id);
  if (identity.public_identity.device_id.empty()) {
    ThrowException(env, g_cache.illegal_arg_class, "identity.deviceId must not be empty");
    return 0;
  }
  if (!ReadFixedByteArrayField(env, identity_dto, g_cache.native_identity_sign_pk,
                               identity.public_identity.sign_public_key) ||
      !ReadFixedByteArrayField(env, identity_dto, g_cache.native_identity_sign_sk,
                               identity.sign_secret_key) ||
      !ReadFixedByteArrayField(env, identity_dto, g_cache.native_identity_box_pk,
                               identity.public_identity.box_public_key) ||
      !ReadFixedByteArrayField(env, identity_dto, g_cache.native_identity_box_sk,
                               identity.box_secret_key)) {
    ThrowException(env, g_cache.illegal_arg_class,
                   "identity keys must be 32/64/32/32 bytes (signPk/signSk/boxPk/boxSk)");
    return 0;
  }

  firefly::NodeConfig config = FromNodeConfigDto(env, config_dto);

  auto ctx = std::make_unique<NativeNodeContext>();
  ctx->transport_ref = env->NewGlobalRef(transport_bridge);
  if (ctx->transport_ref == nullptr) {
    CheckAndClearException(env, "NewGlobalRef(transportBridge)");
    ThrowException(env, g_cache.out_of_memory_class, "Failed to retain transportBridge");
    return 0;
  }
  ctx->jni_transport = std::make_unique<JniTransport>(ctx->transport_ref);

  firefly::IStorage* storage = nullptr;
  if (storage_bridge != nullptr) {
    ctx->storage_ref = env->NewGlobalRef(storage_bridge);
    if (ctx->storage_ref == nullptr) {
      CheckAndClearException(env, "NewGlobalRef(storageBridge)");
      ThrowException(env, g_cache.out_of_memory_class, "Failed to retain storageBridge");
      return 0;
    }
    ctx->jni_storage = std::make_unique<JniStorage>(ctx->storage_ref);
    storage = ctx->jni_storage.get();
  } else {
    ctx->fallback_storage = std::make_unique<firefly::InMemoryStorage>();
    storage = ctx->fallback_storage.get();
  }

  if (event_bridge != nullptr) {
    ctx->event_ref = env->NewGlobalRef(event_bridge);
    if (ctx->event_ref == nullptr) {
      CheckAndClearException(env, "NewGlobalRef(eventBridge)");
      ThrowException(env, g_cache.out_of_memory_class, "Failed to retain eventBridge");
      return 0;
    }
    ctx->jni_event_sink = std::make_unique<JniEventSink>(ctx->event_ref);
  }

  ctx->node = std::make_unique<firefly::MeshNode>(
      std::move(identity), std::move(config), *storage, *ctx->jni_transport, ctx->clock,
      std::make_unique<firefly::ControlledFloodingStrategy>(), ctx->jni_event_sink.get());

  return reinterpret_cast<jlong>(ctx.release());
}

JNIEXPORT void JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeDestroyNode(
    JNIEnv* env, jobject /*thiz*/, jlong handle) {
  if (handle == 0) {
    return;
  }
  auto* ctx = AsContext(handle);
  {
    std::lock_guard<std::mutex> lock(ctx->mutex);
    ctx->node.reset();
    ctx->jni_event_sink.reset();
    ctx->jni_transport.reset();
    ctx->jni_storage.reset();
    ctx->fallback_storage.reset();
    ctx->ReleaseRefs(env);
  }
  delete ctx;
}

JNIEXPORT void JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeRecoverFromStorage(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
  if (handle == 0) {
    return;
  }
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node != nullptr) {
    ctx->node->RecoverFromStorage();
  }
}

JNIEXPORT void JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeUpdateConfig(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jobject config_dto) {
  if (handle == 0 || config_dto == nullptr) {
    return;
  }
  firefly::NodeConfig config = FromNodeConfigDto(env, config_dto);
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node != nullptr) {
    ctx->node->UpdateConfig(config);
  }
}

JNIEXPORT jint JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeAddContact(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jstring device_id, jbyteArray sign_pk,
    jbyteArray box_pk, jstring display_name, jboolean verified, jboolean blocked) {
  if (handle == 0 || device_id == nullptr || display_name == nullptr) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  firefly::Contact contact;
  contact.identity.device_id = FromJString(env, device_id);
  if (!CopyFixedBytes(env, sign_pk, contact.identity.sign_public_key) ||
      !CopyFixedBytes(env, box_pk, contact.identity.box_public_key)) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  contact.display_name = FromJString(env, display_name);
  contact.verified = verified == JNI_TRUE;
  contact.blocked = blocked == JNI_TRUE;

  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node == nullptr) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  return static_cast<jint>(ctx->node->AddContact(contact).code);
}

JNIEXPORT jint JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeBlockContact(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jstring device_id, jboolean blocked) {
  if (handle == 0 || device_id == nullptr) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  const firefly::DeviceId id = FromJString(env, device_id);
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node == nullptr) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  return static_cast<jint>(ctx->node->BlockContact(id, blocked == JNI_TRUE).code);
}

JNIEXPORT jint JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeRemoveContact(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jstring device_id) {
  if (handle == 0 || device_id == nullptr) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  const firefly::DeviceId id = FromJString(env, device_id);
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node == nullptr) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  return static_cast<jint>(ctx->node->RemoveContact(id).code);
}

JNIEXPORT jobject JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeSendTextMessage(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jstring recipient_id, jstring text) {
  if (handle == 0 || recipient_id == nullptr || text == nullptr) {
    const std::string err = "Invalid native node handle or null argument";
    return ToSendResult(env, static_cast<jint>(firefly::ErrorCode::InvalidArgument), nullptr, &err);
  }
  const firefly::DeviceId recipient = FromJString(env, recipient_id);
  const std::string body = FromJString(env, text);

  firefly::Result<firefly::MessageId> res;
  {
    auto* ctx = AsContext(handle);
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->node == nullptr) {
      const std::string err = "Native node has been destroyed";
      return ToSendResult(env, static_cast<jint>(firefly::ErrorCode::InvalidArgument), nullptr,
                          &err);
    }
    res = ctx->node->SendTextMessage(recipient, body);
  }

  if (res.ok()) {
    return ToSendResult(env, static_cast<jint>(firefly::ErrorCode::Ok), &(*res.value), nullptr);
  }
  return ToSendResult(env, static_cast<jint>(res.code), nullptr, &res.message);
}

JNIEXPORT jint JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeMarkMessageRead(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jstring message_id) {
  if (handle == 0 || message_id == nullptr) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  const firefly::MessageId id = FromJString(env, message_id);
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node == nullptr) {
    return static_cast<jint>(firefly::ErrorCode::InvalidArgument);
  }
  return static_cast<jint>(ctx->node->MarkMessageRead(id).code);
}

JNIEXPORT jbyteArray JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeCreatePeerBeacon(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jint battery_percent) {
  if (handle == 0) {
    return ToByteArray(env, nullptr, 0);
  }
  std::vector<uint8_t> beacon;
  {
    auto* ctx = AsContext(handle);
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->node == nullptr) {
      return ToByteArray(env, nullptr, 0);
    }
    const auto clamped = static_cast<uint8_t>(std::clamp<jint>(battery_percent, 0, 255));
    beacon = ctx->node->CreatePeerBeacon(clamped);
  }
  return ToByteArray(env, beacon);
}

JNIEXPORT void JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeOnPeerConnected(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jobject peer_dto) {
  if (handle == 0 || peer_dto == nullptr) {
    return;
  }
  auto peer = FromPeerDto(env, peer_dto);
  if (!peer.has_value()) {
    return;
  }
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node != nullptr) {
    ctx->node->OnPeerConnected(*peer);
  }
}

JNIEXPORT void JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeOnPeerDisconnected(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jstring peer_id) {
  if (handle == 0 || peer_id == nullptr) {
    return;
  }
  const firefly::DeviceId id = FromJString(env, peer_id);
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node != nullptr) {
    ctx->node->OnPeerDisconnected(id);
  }
}

JNIEXPORT void JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeOnPacketReceived(
    JNIEnv* env, jobject /*thiz*/, jlong handle, jstring from_peer_id, jbyteArray raw_bytes) {
  if (handle == 0 || from_peer_id == nullptr || raw_bytes == nullptr) {
    return;
  }
  const firefly::DeviceId peer_id = FromJString(env, from_peer_id);
  const std::vector<uint8_t> bytes = FromByteArray(env, raw_bytes);
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node != nullptr) {
    ctx->node->OnPacketReceived(peer_id, bytes);
  }
}

JNIEXPORT void JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeTick(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
  if (handle == 0) {
    return;
  }
  auto* ctx = AsContext(handle);
  std::lock_guard<std::mutex> lock(ctx->mutex);
  if (ctx->node != nullptr) {
    ctx->node->Tick();
  }
}

JNIEXPORT jobject JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeGetStats(
    JNIEnv* env, jobject /*thiz*/, jlong handle) {
  firefly::NodeStats stats;
  if (handle != 0) {
    auto* ctx = AsContext(handle);
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->node != nullptr) {
      stats = ctx->node->Stats();
    }
  }
  return ToNodeStatsDto(env, stats);
}

JNIEXPORT jobjectArray JNICALL Java_com_firefly_mesh_nativebridge_FireflyNative_nativeFragmentPacket(
    JNIEnv* env, jobject /*thiz*/, jbyteArray packet, jint transfer_id, jint max_frame_bytes) {
  if (packet == nullptr || transfer_id < 0 || transfer_id > 0xFFFF || max_frame_bytes <= 0) {
    return nullptr;
  }
  const std::vector<uint8_t> bytes = FromByteArray(env, packet);
  const auto res = firefly::FrameCodec::Fragment(bytes, static_cast<uint16_t>(transfer_id),
                                                 static_cast<size_t>(max_frame_bytes));
  if (!res.ok()) {
    return nullptr;
  }

  const auto& frames = *res.value;
  jobjectArray out =
      env->NewObjectArray(static_cast<jsize>(frames.size()), g_cache.byte_array_class, nullptr);
  if (out == nullptr) {
    CheckAndClearException(env, "nativeFragmentPacket NewObjectArray");
    return nullptr;
  }
  for (size_t i = 0; i < frames.size(); ++i) {
    jbyteArray frame_bytes = ToByteArray(env, frames[i]);
    if (frame_bytes == nullptr) {
      env->DeleteLocalRef(out);
      return nullptr;
    }
    env->SetObjectArrayElement(out, static_cast<jsize>(i), frame_bytes);
    env->DeleteLocalRef(frame_bytes);
    if (CheckAndClearException(env, "nativeFragmentPacket SetObjectArrayElement")) {
      env->DeleteLocalRef(out);
      return nullptr;
    }
  }
  return out;
}

}  // extern "C"

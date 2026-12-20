#include "firefly/framing.hpp"

#include <algorithm>
#include <limits>

namespace firefly {

namespace {

void WriteBe16(uint8_t* dst, uint16_t val) {
  dst[0] = static_cast<uint8_t>((val >> 8U) & 0xFFU);
  dst[1] = static_cast<uint8_t>(val & 0xFFU);
}

uint16_t ReadBe16(const uint8_t* src) {
  return static_cast<uint16_t>((static_cast<uint16_t>(src[0]) << 8U) |
                               static_cast<uint16_t>(src[1]));
}

}  // namespace

Result<std::vector<std::vector<uint8_t>>> FrameCodec::Fragment(const std::vector<uint8_t>& packet,
                                                               uint16_t transfer_id,
                                                               size_t max_frame_bytes) {
  if (packet.empty()) {
    return Result<std::vector<std::vector<uint8_t>>>::Err(ErrorCode::InvalidArgument,
                                                          "Packet must not be empty");
  }
  if (max_frame_bytes <= kFrameHeaderBytes) {
    return Result<std::vector<std::vector<uint8_t>>>::Err(
        ErrorCode::InvalidArgument, "max_frame_bytes must exceed header size");
  }

  const size_t max_payload =
      std::min<size_t>(max_frame_bytes - kFrameHeaderBytes, std::numeric_limits<uint16_t>::max());
  const size_t fragment_count = (packet.size() + max_payload - 1) / max_payload;
  if (fragment_count > std::numeric_limits<uint16_t>::max()) {
    return Result<std::vector<std::vector<uint8_t>>>::Err(ErrorCode::PayloadTooLarge,
                                                          "Packet requires too many fragments");
  }

  std::vector<std::vector<uint8_t>> frames;
  frames.reserve(fragment_count);
  for (size_t i = 0; i < fragment_count; ++i) {
    const size_t offset = i * max_payload;
    const size_t chunk_len = std::min(max_payload, packet.size() - offset);
    std::vector<uint8_t> frame(kFrameHeaderBytes + chunk_len);
    frame[0] = kFrameMagic;
    frame[1] = kFrameFlagsDefault;
    WriteBe16(&frame[2], transfer_id);
    WriteBe16(&frame[4], static_cast<uint16_t>(i));
    WriteBe16(&frame[6], static_cast<uint16_t>(fragment_count));
    WriteBe16(&frame[8], static_cast<uint16_t>(chunk_len));
    std::copy_n(packet.begin() + static_cast<std::ptrdiff_t>(offset), chunk_len,
                frame.begin() + static_cast<std::ptrdiff_t>(kFrameHeaderBytes));
    frames.push_back(std::move(frame));
  }
  return Result<std::vector<std::vector<uint8_t>>>::Ok(std::move(frames));
}

FrameReassembler::FrameReassembler(size_t max_packet_bytes, size_t max_pending_per_peer,
                                   int64_t assembly_timeout_ms)
    : max_packet_bytes_(max_packet_bytes),
      max_pending_per_peer_(max_pending_per_peer),
      assembly_timeout_ms_(assembly_timeout_ms) {}

Result<std::optional<std::vector<uint8_t>>> FrameReassembler::Feed(
    const DeviceId& peer_id, const std::vector<uint8_t>& frame, int64_t now_ms) {
  PruneExpired(now_ms);

  if (frame.size() < kFrameHeaderBytes) {
    return Result<std::optional<std::vector<uint8_t>>>::Err(ErrorCode::InvalidArgument,
                                                            "Truncated frame header");
  }
  if (frame[0] != kFrameMagic) {
    return Result<std::optional<std::vector<uint8_t>>>::Err(ErrorCode::InvalidArgument,
                                                            "Invalid frame magic");
  }

  const uint16_t transfer_id = ReadBe16(&frame[2]);
  const uint16_t fragment_index = ReadBe16(&frame[4]);
  const uint16_t fragment_count = ReadBe16(&frame[6]);
  const uint16_t payload_length = ReadBe16(&frame[8]);

  if (fragment_count == 0 || fragment_index >= fragment_count) {
    return Result<std::optional<std::vector<uint8_t>>>::Err(ErrorCode::InvalidArgument,
                                                            "Invalid fragment index or count");
  }
  if (frame.size() != kFrameHeaderBytes + payload_length) {
    return Result<std::optional<std::vector<uint8_t>>>::Err(ErrorCode::InvalidArgument,
                                                            "Frame payload length mismatch");
  }

  const auto key = std::make_pair(peer_id, transfer_id);
  auto it = pending_.find(key);
  if (it == pending_.end()) {
    // Enforce per-peer pending assembly cap by evicting the oldest incomplete transfer.
    size_t peer_pending_count = 0;
    auto oldest_it = pending_.end();
    for (auto pit = pending_.begin(); pit != pending_.end(); ++pit) {
      if (pit->first.first == peer_id) {
        ++peer_pending_count;
        if (oldest_it == pending_.end() || pit->second.first_seen_ms < oldest_it->second.first_seen_ms) {
          oldest_it = pit;
        }
      }
    }
    if (peer_pending_count >= max_pending_per_peer_ && oldest_it != pending_.end()) {
      pending_.erase(oldest_it);
    }

    PendingAssembly assembly;
    assembly.fragment_count = fragment_count;
    assembly.first_seen_ms = now_ms;
    assembly.last_updated_ms = now_ms;
    assembly.fragments.resize(fragment_count);
    it = pending_.emplace(key, std::move(assembly)).first;
  } else if (it->second.fragment_count != fragment_count) {
    pending_.erase(it);
    return Result<std::optional<std::vector<uint8_t>>>::Err(
        ErrorCode::InvalidArgument, "Conflicting fragment_count for transfer");
  }

  PendingAssembly& assembly = it->second;
  if (assembly.fragments[fragment_index].has_value()) {
    // Idempotent duplicate fragment.
    return Result<std::optional<std::vector<uint8_t>>>::Ok(std::nullopt);
  }

  if (assembly.total_bytes + payload_length > max_packet_bytes_) {
    pending_.erase(it);
    return Result<std::optional<std::vector<uint8_t>>>::Err(ErrorCode::PayloadTooLarge,
                                                            "Reassembled packet exceeds limit");
  }

  assembly.fragments[fragment_index].emplace(
      frame.begin() + static_cast<std::ptrdiff_t>(kFrameHeaderBytes), frame.end());
  assembly.total_bytes += payload_length;
  assembly.received_fragments += 1;
  assembly.last_updated_ms = now_ms;

  if (assembly.received_fragments < assembly.fragment_count) {
    return Result<std::optional<std::vector<uint8_t>>>::Ok(std::nullopt);
  }

  std::vector<uint8_t> reassembled;
  reassembled.reserve(assembly.total_bytes);
  for (const auto& frag : assembly.fragments) {
    reassembled.insert(reassembled.end(), frag->begin(), frag->end());
  }
  pending_.erase(it);
  return Result<std::optional<std::vector<uint8_t>>>::Ok(std::move(reassembled));
}

void FrameReassembler::PruneExpired(int64_t now_ms) {
  for (auto it = pending_.begin(); it != pending_.end();) {
    if (now_ms - it->second.last_updated_ms >= assembly_timeout_ms_) {
      it = pending_.erase(it);
    } else {
      ++it;
    }
  }
}

}  // namespace firefly

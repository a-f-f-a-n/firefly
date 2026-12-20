#pragma once

#include <cstddef>
#include <cstdint>
#include <map>
#include <optional>
#include <utility>
#include <vector>

#include "firefly/types.hpp"

namespace firefly {

inline constexpr uint8_t kFrameMagic = 0xF1;
inline constexpr uint8_t kFrameFlagsDefault = 0x00;
inline constexpr size_t kFrameHeaderBytes = 10;

class FrameCodec {
 public:
  static Result<std::vector<std::vector<uint8_t>>> Fragment(const std::vector<uint8_t>& packet,
                                                            uint16_t transfer_id,
                                                            size_t max_frame_bytes);
};

class FrameReassembler {
 public:
  explicit FrameReassembler(size_t max_packet_bytes = 16384, size_t max_pending_per_peer = 16,
                            int64_t assembly_timeout_ms = 30000);

  Result<std::optional<std::vector<uint8_t>>> Feed(const DeviceId& peer_id,
                                                   const std::vector<uint8_t>& frame,
                                                   int64_t now_ms);

  void PruneExpired(int64_t now_ms);

 private:
  struct PendingAssembly {
    uint16_t fragment_count = 0;
    size_t received_fragments = 0;
    size_t total_bytes = 0;
    int64_t first_seen_ms = 0;
    int64_t last_updated_ms = 0;
    std::vector<std::optional<std::vector<uint8_t>>> fragments;
  };

  size_t max_packet_bytes_;
  size_t max_pending_per_peer_;
  int64_t assembly_timeout_ms_;
  std::map<std::pair<DeviceId, uint16_t>, PendingAssembly> pending_;
};

}  // namespace firefly

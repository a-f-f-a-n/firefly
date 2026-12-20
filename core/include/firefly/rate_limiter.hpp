#pragma once

#include <cstdint>
#include <unordered_map>

#include "firefly/types.hpp"

namespace firefly {

class PeerRateLimiter {
 public:
  PeerRateLimiter(double refill_per_sec, double burst_capacity);

  bool Allow(const DeviceId& peer_id, int64_t now_ms);
  void ResetPeer(const DeviceId& peer_id);

  void Configure(double refill_per_sec, double burst_capacity);

 private:
  struct Bucket {
    double tokens = 0.0;
    int64_t last_refill_ms = 0;
  };

  double refill_per_sec_;
  double burst_capacity_;
  std::unordered_map<DeviceId, Bucket> buckets_;
};

}  // namespace firefly

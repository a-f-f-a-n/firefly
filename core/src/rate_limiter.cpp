#include "firefly/rate_limiter.hpp"

#include <algorithm>

namespace firefly {

PeerRateLimiter::PeerRateLimiter(double refill_per_sec, double burst_capacity)
    : refill_per_sec_(std::max(0.0, refill_per_sec)),
      burst_capacity_(std::max(0.0, burst_capacity)) {}

void PeerRateLimiter::Configure(double refill_per_sec, double burst_capacity) {
  refill_per_sec_ = std::max(0.0, refill_per_sec);
  burst_capacity_ = std::max(0.0, burst_capacity);
}

bool PeerRateLimiter::Allow(const DeviceId& peer_id, int64_t now_ms) {
  if (burst_capacity_ <= 0.0) {
    return false;
  }

  auto it = buckets_.find(peer_id);
  if (it == buckets_.end()) {
    it = buckets_.emplace(peer_id, Bucket{burst_capacity_, now_ms}).first;
  }

  Bucket& bucket = it->second;
  if (now_ms > bucket.last_refill_ms) {
    const double elapsed_sec = static_cast<double>(now_ms - bucket.last_refill_ms) / 1000.0;
    bucket.tokens = std::min(burst_capacity_, bucket.tokens + (elapsed_sec * refill_per_sec_));
    bucket.last_refill_ms = now_ms;
  } else if (now_ms < bucket.last_refill_ms) {
    // Clock moved backwards: reset baseline without granting extra tokens.
    bucket.last_refill_ms = now_ms;
  }

  if (bucket.tokens >= 1.0) {
    bucket.tokens -= 1.0;
    return true;
  }
  return false;
}

void PeerRateLimiter::ResetPeer(const DeviceId& peer_id) { buckets_.erase(peer_id); }

}  // namespace firefly

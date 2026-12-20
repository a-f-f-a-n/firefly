#include "firefly/rate_limiter.hpp"

#include <gtest/gtest.h>

namespace firefly {
namespace {

TEST(RateLimiterTest, BurstThrottleRefillAndPeerIsolation) {
  PeerRateLimiter limiter(/*refill_per_sec=*/2.0, /*burst_capacity=*/3.0);

  EXPECT_TRUE(limiter.Allow("peer_a", 1000));
  EXPECT_TRUE(limiter.Allow("peer_a", 1000));
  EXPECT_TRUE(limiter.Allow("peer_a", 1000));
  EXPECT_FALSE(limiter.Allow("peer_a", 1000));

  // Separate peer has its own independent bucket.
  EXPECT_TRUE(limiter.Allow("peer_b", 1000));

  // After 500ms at 2 tokens/sec, 1 token refills.
  EXPECT_TRUE(limiter.Allow("peer_a", 1500));
  EXPECT_FALSE(limiter.Allow("peer_a", 1500));

  // Backwards clock does not grant tokens or fail.
  EXPECT_FALSE(limiter.Allow("peer_a", 500));

  // Reset restores full burst for peer_a.
  limiter.ResetPeer("peer_a");
  EXPECT_TRUE(limiter.Allow("peer_a", 500));

  // Zero burst rejects all packets.
  limiter.Configure(1.0, 0.0);
  EXPECT_FALSE(limiter.Allow("peer_c", 2000));
}

}  // namespace
}  // namespace firefly

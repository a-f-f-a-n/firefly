#include "firefly/framing.hpp"

#include <gtest/gtest.h>

#include <algorithm>
#include <numeric>
#include <vector>

namespace firefly {
namespace {

std::vector<uint8_t> MakePayload(size_t size) {
  std::vector<uint8_t> data(size);
  std::iota(data.begin(), data.end(), uint8_t{1});
  return data;
}

TEST(FramingTest, SingleAndMultiFrameRoundTripAcrossBleMtus) {
  for (size_t mtu : {size_t{20}, size_t{185}, size_t{512}}) {
    const auto payload = MakePayload(mtu == 20 ? 95 : 1024);
    auto frames = FrameCodec::Fragment(payload, 42, mtu);
    ASSERT_TRUE(frames.ok());
    ASSERT_GE(frames.value->size(), 2U);

    FrameReassembler reassembler(16384);
    std::optional<std::vector<uint8_t>> result;
    for (const auto& frame : *frames.value) {
      EXPECT_LE(frame.size(), mtu);
      auto feed = reassembler.Feed("peer_a", frame, 1000);
      ASSERT_TRUE(feed.ok());
      if (feed.value->has_value()) {
        result = std::move(*feed.value);
      }
    }
    ASSERT_TRUE(result.has_value());
    EXPECT_EQ(*result, payload);
  }

  // Single-frame packet.
  const auto small = MakePayload(8);
  auto single = FrameCodec::Fragment(small, 7, 64);
  ASSERT_TRUE(single.ok());
  EXPECT_EQ(single.value->size(), 1U);
  FrameReassembler reassembler;
  auto res = reassembler.Feed("peer_a", single.value->front(), 1000);
  ASSERT_TRUE(res.ok());
  ASSERT_TRUE(res.value->has_value());
  EXPECT_EQ(**res.value, small);
}

TEST(FramingTest, OutOfOrderAndDuplicateFragmentsHandledIdempotently) {
  const auto payload = MakePayload(120);
  auto frames = FrameCodec::Fragment(payload, 9, 40);
  ASSERT_TRUE(frames.ok());
  ASSERT_GE(frames.value->size(), 3U);

  FrameReassembler reassembler;
  std::vector<std::vector<uint8_t>> shuffled = *frames.value;
  std::reverse(shuffled.begin(), shuffled.end());
  // Inject a duplicate of the first reversed frame.
  shuffled.insert(shuffled.begin() + 1, shuffled.front());

  std::optional<std::vector<uint8_t>> reassembled;
  for (const auto& f : shuffled) {
    auto out = reassembler.Feed("peer_x", f, 2000);
    ASSERT_TRUE(out.ok());
    if (out.value->has_value()) {
      reassembled = std::move(*out.value);
    }
  }
  ASSERT_TRUE(reassembled.has_value());
  EXPECT_EQ(*reassembled, payload);
}

TEST(FramingTest, RejectsInvalidFramesAndConflictingCounts) {
  EXPECT_EQ(FrameCodec::Fragment({}, 1, 20).code, ErrorCode::InvalidArgument);
  EXPECT_EQ(FrameCodec::Fragment(MakePayload(5), 1, kFrameHeaderBytes).code,
            ErrorCode::InvalidArgument);

  FrameReassembler reassembler(/*max_packet_bytes=*/50, /*max_pending_per_peer=*/2,
                               /*assembly_timeout_ms=*/5000);
  // Truncated frame.
  EXPECT_FALSE(reassembler.Feed("p", {0xF1, 0x00}, 0).ok());
  // Bad magic.
  EXPECT_FALSE(reassembler.Feed("p", std::vector<uint8_t>(10, 0x00), 0).ok());
  // Zero fragment count.
  EXPECT_FALSE(reassembler.Feed("p", {0xF1, 0, 0, 1, 0, 0, 0, 0, 0, 0}, 0).ok());
  // Fragment index >= count.
  EXPECT_FALSE(reassembler.Feed("p", {0xF1, 0, 0, 1, 0, 2, 0, 2, 0, 0}, 0).ok());
  // Payload length mismatch.
  EXPECT_FALSE(reassembler.Feed("p", {0xF1, 0, 0, 1, 0, 0, 0, 1, 0, 5}, 0).ok());

  // Conflicting fragment count for same (peer, transfer_id).
  auto f1 = FrameCodec::Fragment(MakePayload(20), 5, 20);
  ASSERT_TRUE(f1.ok());
  ASSERT_TRUE(reassembler.Feed("p", f1.value->front(), 100).ok());
  std::vector<uint8_t> conflict = f1.value->front();
  conflict[7] = 9;
  EXPECT_FALSE(reassembler.Feed("p", conflict, 101).ok());

  // Oversized packet rejection.
  auto big = FrameCodec::Fragment(MakePayload(80), 6, 30);
  ASSERT_TRUE(big.ok());
  bool saw_too_large = false;
  for (const auto& f : *big.value) {
    auto r = reassembler.Feed("p", f, 200);
    if (r.code == ErrorCode::PayloadTooLarge) {
      saw_too_large = true;
      break;
    }
  }
  EXPECT_TRUE(saw_too_large);
}

TEST(FramingTest, TimeoutAndMaxPendingEviction) {
  FrameReassembler reassembler(/*max_packet_bytes=*/1024, /*max_pending_per_peer=*/2,
                               /*assembly_timeout_ms=*/1000);
  auto t1 = FrameCodec::Fragment(MakePayload(40), 1, 25);
  auto t2 = FrameCodec::Fragment(MakePayload(40), 2, 25);
  auto t3 = FrameCodec::Fragment(MakePayload(40), 3, 25);
  ASSERT_TRUE(t1.ok() && t2.ok() && t3.ok());

  // Fill pending cap (2) and trigger eviction of transfer 1 when transfer 3 arrives.
  ASSERT_TRUE(reassembler.Feed("p", t1.value->front(), 100).ok());
  ASSERT_TRUE(reassembler.Feed("p", t2.value->front(), 200).ok());
  ASSERT_TRUE(reassembler.Feed("p", t3.value->front(), 300).ok());

  // Completing evicted transfer 1 will not finish since fragment 0 was dropped.
  auto after_evict = reassembler.Feed("p", t1.value->back(), 400);
  ASSERT_TRUE(after_evict.ok());
  EXPECT_FALSE(after_evict.value->has_value());

  // Advance past timeout so remaining incomplete assemblies prune cleanly.
  reassembler.PruneExpired(2000);
  auto after_timeout = reassembler.Feed("p", t2.value->back(), 2001);
  ASSERT_TRUE(after_timeout.ok());
  EXPECT_FALSE(after_timeout.value->has_value());
}

}  // namespace
}  // namespace firefly

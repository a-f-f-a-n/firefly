#pragma once

#include <chrono>
#include <cstdint>

namespace firefly {

class IClock {
 public:
  virtual ~IClock() = default;
  virtual int64_t NowMs() const = 0;
};

class SystemClock final : public IClock {
 public:
  int64_t NowMs() const override {
    const auto now = std::chrono::system_clock::now().time_since_epoch();
    return std::chrono::duration_cast<std::chrono::milliseconds>(now).count();
  }
};

class ManualClock final : public IClock {
 public:
  explicit ManualClock(int64_t initial_ms = 1700000000000LL) : now_ms_(initial_ms) {}

  int64_t NowMs() const override { return now_ms_; }

  void SetMs(int64_t now_ms) { now_ms_ = now_ms; }

  void AdvanceMs(int64_t delta_ms) { now_ms_ += delta_ms; }

 private:
  int64_t now_ms_;
};

}  // namespace firefly

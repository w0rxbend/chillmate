#pragma once

#include <cstdint>
#include <optional>

#include "MiBeacon.h"
#include "Report.h"

// What the hub remembers about one sensor between its frames.
struct SensorState {
  SensorReading reading;
  std::optional<uint8_t> lastCounter;
  std::optional<uint32_t> lastHeardSeconds;
};

// Records a frame that decode() returned as Ok. A repeated frame still counts
// as a sign of life. True when the frame is new and the reading should be
// published.
bool applyFrame(SensorState& state, const mibeacon::Frame& frame,
                int8_t rssiDbm, uint32_t nowSeconds);

// The reading as it stands at nowSeconds, with its age filled in.
SensorReading readingAt(const SensorState& state, uint32_t nowSeconds);

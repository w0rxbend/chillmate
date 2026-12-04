#include "SensorState.h"

bool applyFrame(SensorState& state, const mibeacon::Frame& frame,
                int8_t rssiDbm, uint32_t nowSeconds) {
  state.reading.rssiDbm = rssiDbm;
  state.lastHeardSeconds = nowSeconds;
  if (state.lastCounter == frame.counter) return false;  // already published
  state.lastCounter = frame.counter;
  state.reading.measurement.merge(frame.measurement);
  return true;
}

SensorReading readingAt(const SensorState& state, uint32_t nowSeconds) {
  SensorReading reading = state.reading;
  if (state.lastHeardSeconds) {
    reading.ageSeconds = nowSeconds - *state.lastHeardSeconds;
  }
  return reading;
}

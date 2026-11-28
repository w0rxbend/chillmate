#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

#include "Measurement.h"

// The latest state of one sensor, as the hub publishes it.
struct SensorReading {
  const char* name;
  const char* mac;
  Measurement measurement;
  std::optional<int> rssiDbm;          // of the last valid frame
  std::optional<uint32_t> ageSeconds;  // since the last valid frame
};

// Body for MQTT and HTTP POST. Unknown quantities are null.
std::string toJson(const SensorReading& reading);

// Prometheus text exposition. Unknown quantities get no sample.
std::string toPrometheus(const std::vector<SensorReading>& readings);

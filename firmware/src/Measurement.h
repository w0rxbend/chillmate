#pragma once

#include <cstdint>
#include <optional>

// What a sensor reports. A field stays empty until the sensor has sent it.
struct Measurement {
  std::optional<float> temperatureCelsius;
  std::optional<float> humidityPercent;
  std::optional<uint8_t> batteryPercent;
  std::optional<float> weightKilograms;  // from a scale

  bool empty() const {
    return !temperatureCelsius && !humidityPercent && !batteryPercent &&
           !weightKilograms;
  }

  // A frame usually carries one quantity; the others keep their last value.
  void merge(const Measurement& newer) {
    if (newer.temperatureCelsius) temperatureCelsius = newer.temperatureCelsius;
    if (newer.humidityPercent) humidityPercent = newer.humidityPercent;
    if (newer.batteryPercent) batteryPercent = newer.batteryPercent;
    if (newer.weightKilograms) weightKilograms = newer.weightKilograms;
  }
};

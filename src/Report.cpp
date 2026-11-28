#include "Report.h"

#include <cstdio>
#include <type_traits>

namespace {

// Sensors report tenths, so fractions print with one decimal.
template <typename Number>
std::optional<std::string> toText(const std::optional<Number>& number) {
  if (!number) return std::nullopt;
  char text[24];
  if constexpr (std::is_floating_point_v<Number>) {
    std::snprintf(text, sizeof(text), "%.1f", static_cast<double>(*number));
  } else {
    std::snprintf(text, sizeof(text), "%lld", static_cast<long long>(*number));
  }
  return std::string(text);
}

template <typename Number>
std::string toJsonNumber(const std::optional<Number>& number) {
  return toText(number).value_or("null");
}

struct MetricFamily {
  const char* name;
  const char* help;
  std::optional<std::string> (*sample)(const SensorReading& reading);
};

const MetricFamily kMetricFamilies[] = {
    {"mijia_temperature_celsius", "Last reported temperature.",
     [](const SensorReading& reading) {
       return toText(reading.measurement.temperatureCelsius);
     }},
    {"mijia_humidity_percent", "Last reported relative humidity.",
     [](const SensorReading& reading) {
       return toText(reading.measurement.humidityPercent);
     }},
    {"mijia_battery_percent", "Last reported battery level.",
     [](const SensorReading& reading) {
       return toText(reading.measurement.batteryPercent);
     }},
    {"mijia_weight_kilograms", "Last reported body weight.",
     [](const SensorReading& reading) {
       return toText(reading.measurement.weightKilograms);
     }},
    {"mijia_rssi_dbm", "Signal strength of the last advertisement.",
     [](const SensorReading& reading) { return toText(reading.rssiDbm); }},
    {"mijia_reading_age_seconds", "Seconds since the last valid frame.",
     [](const SensorReading& reading) { return toText(reading.ageSeconds); }},
};

}  // namespace

std::string toJson(const SensorReading& reading) {
  const Measurement& measurement = reading.measurement;
  std::string json = "{\"name\":\"";
  json += reading.name;
  json += "\",\"mac\":\"";
  json += reading.mac;
  json += "\",\"temperature\":" + toJsonNumber(measurement.temperatureCelsius);
  json += ",\"humidity\":" + toJsonNumber(measurement.humidityPercent);
  json += ",\"battery\":" + toJsonNumber(measurement.batteryPercent);
  json += ",\"weight\":" + toJsonNumber(measurement.weightKilograms);
  json += ",\"rssi\":" + toJsonNumber(reading.rssiDbm);
  json += "}";
  return json;
}

std::string toPrometheus(const std::vector<SensorReading>& readings) {
  std::string text;
  for (const MetricFamily& family : kMetricFamilies) {
    text += std::string("# HELP ") + family.name + " " + family.help + "\n";
    text += std::string("# TYPE ") + family.name + " gauge\n";
    for (const SensorReading& reading : readings) {
      const std::optional<std::string> sample = family.sample(reading);
      if (!sample) continue;
      text += std::string(family.name) + "{name=\"" + reading.name +
              "\",mac=\"" + reading.mac + "\"} " + *sample + "\n";
    }
  }
  return text;
}

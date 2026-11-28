#pragma once

#include "MiBeacon.h"

// One line of the SENSORS table in include/config.h.
struct SensorConfig {
  const char* name;     // MQTT topic segment and metric label: A-Z a-z 0-9 - _
  const char* mac;      // "A4:C1:38:12:34:56"
  const char* bindkey;  // 32 hex digits; "" if the sensor is not encrypted
};

enum class ConfigError { None, Name, Mac, Bindkey };

struct ParsedSensor {
  ConfigError error;
  mibeacon::Device device;  // filled only when error is None
};

ParsedSensor parseSensor(const SensorConfig& config);

const char* describe(ConfigError error);

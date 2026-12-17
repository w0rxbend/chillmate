#pragma once

#include <string>

#include "MiBeacon.h"

// One line of the SENSORS table in include/config.h.
struct SensorConfig {
  const char* name;     // any text; parseSensor cleans it, see sanitizeName()
  const char* mac;      // "A4:C1:38:12:34:56"
  const char* bindkey;  // 32 hex digits; "" if the sensor is not encrypted
};

enum class ConfigError { None, Name, Mac, Bindkey, DuplicateName };

struct ParsedSensor {
  ConfigError error;
  mibeacon::Device device;  // filled only when error is None
  std::string name;  // sanitizeName(config.name); only when error is None
};

ParsedSensor parseSensor(const SensorConfig& config);

// The name as MQTT topics, JSON and metric labels can carry it unescaped:
// A-Z a-z 0-9 - _ kept, every other character (not byte) becomes _, and at
// most 32 characters. "T&H-1" becomes "T_H-1".
std::string sanitizeName(const char* name);

const char* describe(ConfigError error);

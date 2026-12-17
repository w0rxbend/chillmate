#pragma once

// Copy this file to include/config.h and fill it in.
// config.h is git-ignored: it holds your Wi-Fi password and sensor bindkeys.

#include "SensorConfig.h"

constexpr char WIFI_SSID[] = "your-wifi-ssid";
constexpr char WIFI_PASSWORD[] = "your-wifi-password";

// Readings are published to <MQTT_TOPIC_PREFIX>/<sensor name>.
// Example: "mqtt://user:password@192.168.1.10:1883". "" turns MQTT off.
constexpr char MQTT_URI[] = "";
constexpr char MQTT_TOPIC_PREFIX[] = "mijia";

// Every reading is also POSTed as JSON to this URL.
// Example: "http://192.168.1.10:8080/readings". "" turns the POST off.
constexpr char POST_URL[] = "";

// name: used in the MQTT topic and as a metric label. A-Z a-z 0-9 - _ stay;
// any other character becomes _ ("T&H-1" is published as "T_H-1"), and a
// name is cut to 32 characters. Serial says when it changes a name.
// mac: the hub prints it on serial, see "Find your sensors" in README.md.
// bindkey: see "Get the bindkey" in README.md. Use "" for a sensor that does
// not encrypt its frames.
constexpr SensorConfig SENSORS[] = {
    {"living-room", "A4:C1:38:00:00:01", "00000000000000000000000000000000"},
    {"bedroom", "A4:C1:38:00:00:02", "00000000000000000000000000000000"},
};

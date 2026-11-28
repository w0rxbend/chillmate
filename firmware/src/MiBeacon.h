#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <optional>

#include "Measurement.h"

// Decoder for Xiaomi MiBeacon frames: the service data a Mijia sensor
// advertises under BLE service UUID 0xFE95.
namespace mibeacon {

constexpr size_t kMacLength = 6;
constexpr size_t kBindkeyLength = 16;
constexpr size_t kMaxFrameLength = 31;  // legacy advertisement payload limit

struct Device {
  // Byte order used on air and in the cipher nonce: "A4:C1:38:..." ends in A4.
  std::array<uint8_t, kMacLength> macLittleEndian;
  // Empty for sensors that broadcast unencrypted.
  std::optional<std::array<uint8_t, kBindkeyLength>> bindkey;
};

enum class Status {
  Ok,
  NoMeasurement,         // valid frame without temperature, humidity or battery
  BindkeyRequired,       // encrypted frame, no bindkey configured
  NotEncrypted,          // clear frame for a sensor that has a bindkey
  AuthenticationFailed,  // wrong bindkey or corrupted frame
  Unsupported,           // legacy MiBeacon v2/v3 encryption
  Malformed,
};

struct Frame {
  Status status;
  uint8_t counter = 0;  // a sensor repeats one frame under the same counter
  Measurement measurement = {};
};

Frame decode(const uint8_t* serviceData, size_t length, const Device& device);

const char* describe(Status status);

// What a frame tells about its sender to anyone, bindkey or not.
struct Announcement {
  uint16_t productId;
  bool encrypted;
  bool carriesObjects;  // false: this frame holds no readings or events
};

// Empty when the frame is shorter than a MiBeacon header.
std::optional<Announcement> inspect(const uint8_t* serviceData, size_t length);

const char* modelName(uint16_t productId);

}  // namespace mibeacon

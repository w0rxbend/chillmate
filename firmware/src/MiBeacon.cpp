#include "MiBeacon.h"

#include <algorithm>
#include <cstring>
#include <iterator>

#include "MiBeaconCipher.h"

namespace mibeacon {
namespace {

// Frame layout: frame control (2), product id (2), counter (1), then the
// optional MAC, capability and objects that the frame control announces.
// An encrypted frame ends in an extended counter (3) and the CCM tag (4).
constexpr uint16_t kEncrypted = 0x0008;
constexpr uint16_t kHasMac = 0x0010;
constexpr uint16_t kHasCapability = 0x0020;
constexpr uint16_t kHasObjects = 0x0040;
constexpr unsigned kVersionShift = 12;
constexpr unsigned kFirstCcmVersion = 4;  // v2 and v3 use an older cipher
constexpr uint8_t kCapabilityHasIo = 0x20;
constexpr size_t kCapabilityLength = 1;
constexpr size_t kCapabilityWithIoLength = 2;  // an IO byte follows

constexpr size_t kFixedHeaderLength = 5;
constexpr size_t kProductIdOffset = 2;
constexpr size_t kCounterOffset = 4;
constexpr size_t kProductIdAndCounterLength = 3;
constexpr size_t kExtendedCounterLength = 3;
constexpr size_t kTrailerLength = kExtendedCounterLength + kTagLength;
// Object header: object id (2), then value length (1).
constexpr size_t kObjectValueLengthOffset = 2;
constexpr size_t kObjectHeaderLength = kObjectValueLengthOffset + 1;

struct FrameView {
  const uint8_t* bytes;
  uint16_t control;
  const uint8_t* objects;  // followed by the trailer in an encrypted frame
  size_t objectsLength;    // includes that trailer
};

static_assert(kMacLength + kProductIdAndCounterLength +
                      kExtendedCounterLength ==
                  kNonceLength,
              "nonce is MAC, product id, counter, extended counter");

std::array<uint8_t, kNonceLength> nonceFor(const FrameView& view,
                                           const Device& device,
                                           const uint8_t* extendedCounter) {
  std::array<uint8_t, kNonceLength> nonce;
  std::memcpy(nonce.data(), device.macLittleEndian.data(), kMacLength);
  std::memcpy(nonce.data() + kMacLength, view.bytes + kProductIdOffset,
              kProductIdAndCounterLength);
  std::memcpy(nonce.data() + kMacLength + kProductIdAndCounterLength,
              extendedCounter, kExtendedCounterLength);
  return nonce;
}

uint16_t readUint16(const uint8_t* bytes) {
  return static_cast<uint16_t>(bytes[0] | (bytes[1] << 8));
}

float temperatureAt(const uint8_t* tenthsOfDegree) {
  return static_cast<int16_t>(readUint16(tenthsOfDegree)) / 10.0f;
}

float humidityAt(const uint8_t* tenthsOfPercent) {
  return readUint16(tenthsOfPercent) / 10.0f;
}

// Scale object: profile id (1), then a 32-bit word whose low 11 bits hold the
// mass. Its other bits are heart rate and impedance, which the hub ignores.
// Empty for the frames a scale sends with a zero mass: impedance, stepped off.
std::optional<float> weightAt(const uint8_t* scaleObject) {
  constexpr size_t kMassWordOffset = 1;
  constexpr uint16_t kMassMask = 0x07FF;
  const uint16_t tenthsOfKilogram =
      readUint16(scaleObject + kMassWordOffset) & kMassMask;
  if (tenthsOfKilogram == 0) return std::nullopt;
  return tenthsOfKilogram / 10.0f;
}

struct ObjectType {
  uint16_t id;
  size_t valueLength;
  void (*store)(Measurement& measurement, const uint8_t* value);
};

const ObjectType kObjectTypes[] = {
    {0x1004, 2,
     [](Measurement& measurement, const uint8_t* value) {
       measurement.temperatureCelsius = temperatureAt(value);
     }},
    {0x1006, 2,
     [](Measurement& measurement, const uint8_t* value) {
       measurement.humidityPercent = humidityAt(value);
     }},
    {0x100A, 1,
     [](Measurement& measurement, const uint8_t* value) {
       measurement.batteryPercent = value[0];
     }},
    {0x100D, 4,
     [](Measurement& measurement, const uint8_t* value) {
       measurement.temperatureCelsius = temperatureAt(value);
       measurement.humidityPercent = humidityAt(value + 2);
     }},
    {0x6E16, 9,
     [](Measurement& measurement, const uint8_t* value) {
       measurement.weightKilograms = weightAt(value);
     }},
};

const ObjectType* findObjectType(uint16_t id) {
  const ObjectType* found =
      std::find_if(std::begin(kObjectTypes), std::end(kObjectTypes),
                   [id](const ObjectType& type) { return type.id == id; });
  return found == std::end(kObjectTypes) ? nullptr : found;
}

// Empty when an object runs past the payload or has the wrong length.
std::optional<Measurement> readObjects(const uint8_t* objects, size_t length) {
  Measurement measurement;
  size_t offset = 0;
  while (offset < length) {
    if (length - offset < kObjectHeaderLength) return std::nullopt;
    const uint16_t id = readUint16(objects + offset);
    const size_t valueLength = objects[offset + kObjectValueLengthOffset];
    const uint8_t* value = objects + offset + kObjectHeaderLength;
    offset += kObjectHeaderLength + valueLength;
    if (offset > length) return std::nullopt;

    const ObjectType* type = findObjectType(id);
    if (type == nullptr) continue;  // an object this hub does not report
    if (type->valueLength != valueLength) return std::nullopt;
    type->store(measurement, value);
  }
  return measurement;
}

// Empty when the header runs past the frame.
std::optional<size_t> findObjectsOffset(const uint8_t* frame, size_t length,
                                        uint16_t control) {
  size_t offset = kFixedHeaderLength;
  if (control & kHasMac) offset += kMacLength;
  if (control & kHasCapability) {
    if (offset >= length) return std::nullopt;
    offset += (frame[offset] & kCapabilityHasIo) ? kCapabilityWithIoLength
                                                 : kCapabilityLength;
  }
  if (offset > length) return std::nullopt;
  return offset;
}

Frame frameFrom(const FrameView& view,
                const std::optional<Measurement>& measurement) {
  if (!measurement) return {Status::Malformed};
  if (measurement->empty()) return {Status::NoMeasurement};
  return {Status::Ok, view.bytes[kCounterOffset], *measurement};
}

Frame decodeEncrypted(const FrameView& view, const Device& device) {
  if ((view.control >> kVersionShift) < kFirstCcmVersion) {
    return {Status::Unsupported};
  }
  if (!device.bindkey) return {Status::BindkeyRequired};
  if (view.objectsLength <= kTrailerLength) return {Status::Malformed};

  const size_t sealedLength = view.objectsLength - kTrailerLength;
  const uint8_t* extendedCounter = view.objects + sealedLength;
  const std::array<uint8_t, kNonceLength> nonce =
      nonceFor(view, device, extendedCounter);

  const SealedObjects sealed{device.bindkey->data(), nonce.data(), view.objects,
                             sealedLength,
                             extendedCounter + kExtendedCounterLength};
  uint8_t plaintext[kMaxFrameLength];
  if (!openSealedObjects(sealed, plaintext)) {
    return {Status::AuthenticationFailed};
  }
  return frameFrom(view, readObjects(plaintext, sealedLength));
}

}  // namespace

Frame decode(const uint8_t* serviceData, size_t length, const Device& device) {
  if (length < kFixedHeaderLength || length > kMaxFrameLength) {
    return {Status::Malformed};
  }
  const uint16_t control = readUint16(serviceData);
  if ((control & kHasObjects) == 0) return {Status::NoMeasurement};
  const std::optional<size_t> objectsOffset =
      findObjectsOffset(serviceData, length, control);
  if (!objectsOffset) return {Status::Malformed};

  const FrameView view{serviceData, control, serviceData + *objectsOffset,
                       length - *objectsOffset};
  if (control & kEncrypted) return decodeEncrypted(view, device);
  if (device.bindkey) return {Status::NotEncrypted};
  return frameFrom(view, readObjects(view.objects, view.objectsLength));
}

std::optional<Announcement> inspect(const uint8_t* serviceData, size_t length) {
  if (length < kFixedHeaderLength) return std::nullopt;
  const uint16_t control = readUint16(serviceData);
  return Announcement{readUint16(serviceData + kProductIdOffset),
                      (control & kEncrypted) != 0,
                      (control & kHasObjects) != 0};
}

const char* modelName(uint16_t productId) {
  switch (productId) {
    case 0x01AA:
      return "LYWSDCGQ";
    case 0x055B:
      return "LYWSD03MMC";
    case 0x3BD5:
      return "MJTZC01YM";
    default:
      return "unknown model";
  }
}

const char* describe(Status status) {
  switch (status) {
    case Status::Ok:
      return "ok";
    case Status::NoMeasurement:
      return "no measurement in frame";
    case Status::BindkeyRequired:
      return "frame is encrypted, set the sensor's bindkey";
    case Status::NotEncrypted:
      return "unencrypted frame refused, the sensor has a bindkey";
    case Status::AuthenticationFailed:
      return "decryption failed, check the sensor's bindkey";
    case Status::Unsupported:
      return "legacy MiBeacon encryption is not supported";
    case Status::Malformed:
      return "malformed frame";
  }
  return "unknown status";
}

}  // namespace mibeacon

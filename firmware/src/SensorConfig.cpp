#include "SensorConfig.h"

#include <cstring>
#include <utility>

namespace {

using mibeacon::kBindkeyLength;
using mibeacon::kMacLength;

constexpr size_t kMaxNameLength = 32;
constexpr size_t kMacTextLength = kMacLength * 3 - 1;  // "A4:" per byte
constexpr size_t kBindkeyTextLength = kBindkeyLength * 2;
// describe() and SensorConfig.h state these limits.
static_assert(kMaxNameLength == 32, "update sanitizeName() in SensorConfig.h");
static_assert(kBindkeyTextLength == 32,
              "update the Bindkey message in describe()");

std::optional<uint8_t> hexDigit(char digit) {
  if (digit >= '0' && digit <= '9') return digit - '0';
  if (digit >= 'a' && digit <= 'f') return digit - 'a' + 10;
  if (digit >= 'A' && digit <= 'F') return digit - 'A' + 10;
  return std::nullopt;
}

// Callers guarantee two readable characters.
std::optional<uint8_t> hexByte(const char* twoDigits) {
  const std::optional<uint8_t> high = hexDigit(twoDigits[0]);
  const std::optional<uint8_t> low = hexDigit(twoDigits[1]);
  if (!high || !low) return std::nullopt;
  return static_cast<uint8_t>(*high << 4 | *low);
}

bool isNameLetter(unsigned char letter) {
  return (letter >= 'A' && letter <= 'Z') || (letter >= 'a' && letter <= 'z') ||
         (letter >= '0' && letter <= '9') || letter == '-' || letter == '_';
}

// Bytes 2 to 4 of a UTF-8 character: 10xxxxxx.
bool isUtf8Continuation(unsigned char byte) {
  return (byte & 0xC0) == 0x80;
}

std::optional<std::array<uint8_t, kMacLength>> parseMac(const char* text) {
  if (std::strlen(text) != kMacTextLength) return std::nullopt;
  std::array<uint8_t, kMacLength> onAir;
  for (size_t i = 0; i < kMacLength; ++i) {
    const char* group = text + i * 3;
    const std::optional<uint8_t> byte = hexByte(group);
    const bool isLastGroup = i == kMacLength - 1;
    if (!byte || (!isLastGroup && group[2] != ':')) return std::nullopt;
    onAir[kMacLength - 1 - i] = *byte;
  }
  return onAir;
}

std::optional<std::array<uint8_t, kBindkeyLength>> parseBindkey(
    const char* text) {
  if (std::strlen(text) != kBindkeyTextLength) return std::nullopt;
  std::array<uint8_t, kBindkeyLength> bindkey;
  for (size_t i = 0; i < kBindkeyLength; ++i) {
    const std::optional<uint8_t> byte = hexByte(text + i * 2);
    if (!byte) return std::nullopt;
    bindkey[i] = *byte;
  }
  return bindkey;
}

}  // namespace

std::string sanitizeName(const char* name) {
  std::string safe;
  for (const char* byte = name; *byte != '\0' && safe.size() < kMaxNameLength;
       ++byte) {
    const auto letter = static_cast<unsigned char>(*byte);
    if (isUtf8Continuation(letter)) continue;  // one _ per character
    safe += isNameLetter(letter) ? *byte : '_';
  }
  return safe;
}

ParsedSensor parseSensor(const SensorConfig& config) {
  std::string name = sanitizeName(config.name);
  if (name.empty()) return {ConfigError::Name, {}, {}};
  const auto mac = parseMac(config.mac);
  if (!mac) return {ConfigError::Mac, {}, {}};
  if (config.bindkey[0] == '\0') {
    return {ConfigError::None, {*mac, {}}, std::move(name)};
  }
  const auto bindkey = parseBindkey(config.bindkey);
  if (!bindkey) return {ConfigError::Bindkey, {}, {}};
  return {ConfigError::None, {*mac, bindkey}, std::move(name)};
}

const char* describe(ConfigError error) {
  switch (error) {
    case ConfigError::None:
      return "ok";
    case ConfigError::Name:
      return "name must have at least one character";
    case ConfigError::Mac:
      return "mac must look like A4:C1:38:12:34:56";
    case ConfigError::Bindkey:
      return "bindkey must be 32 hex digits, or \"\" for none";
    case ConfigError::DuplicateName:
      return "name is the same as an earlier sensor's once cleaned to "
             "A-Z a-z 0-9 - _";
  }
  return "unknown config error";
}

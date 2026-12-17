#include <unity.h>

#include "SensorConfig.h"
#include "expect.h"
#include "suites.h"

namespace {

const char kMac[] = "A4:C1:38:02:83:F4";
const char kBindkey[] = "e9ea895fac7cca6d30532432a516f3a8";

// Compares enum values; the description only names the actual error.
void assertError(ConfigError expected, ConfigError actual) {
  TEST_ASSERT_EQUAL_INT_MESSAGE(static_cast<int>(expected),
                                static_cast<int>(actual), describe(actual));
}

void test_mac_is_stored_in_on_air_byte_order() {
  const ParsedSensor parsed = parseSensor({"living-room", kMac, ""});

  const std::array<uint8_t, mibeacon::kMacLength> onAir = {0xf4, 0x83, 0x02,
                                                           0x38, 0xc1, 0xa4};
  assertError(ConfigError::None, parsed.error);
  TEST_ASSERT_TRUE(parsed.device.macLittleEndian == onAir);
}

void test_lowercase_mac_is_accepted() {
  const ParsedSensor parsed = parseSensor({"hall", "a4:c1:38:02:83:f4", ""});

  assertError(ConfigError::None, parsed.error);
  TEST_ASSERT_EQUAL_UINT8(0xa4, parsed.device.macLittleEndian[5]);
}

void test_mac_with_dashes_is_rejected() {
  const ParsedSensor parsed = parseSensor({"hall", "A4-C1-38-02-83-F4", ""});

  assertError(ConfigError::Mac, parsed.error);
}

void test_mac_missing_a_byte_is_rejected() {
  const ParsedSensor parsed = parseSensor({"hall", "A4:C1:38:02:83", ""});

  assertError(ConfigError::Mac, parsed.error);
}

void test_mac_with_a_non_hex_digit_is_rejected() {
  const ParsedSensor parsed = parseSensor({"hall", "A4:C1:38:02:83:G4", ""});

  assertError(ConfigError::Mac, parsed.error);
}

void test_empty_bindkey_means_unencrypted_sensor() {
  const ParsedSensor parsed = parseSensor({"hall", kMac, ""});

  assertError(ConfigError::None, parsed.error);
  TEST_ASSERT_FALSE(parsed.device.bindkey.has_value());
}

void test_bindkey_hex_is_parsed_in_text_order() {
  const ParsedSensor parsed = parseSensor({"hall", kMac, kBindkey});

  assertError(ConfigError::None, parsed.error);
  const auto& bindkey = valueOf(parsed.device.bindkey);
  TEST_ASSERT_EQUAL_UINT8(0xe9, bindkey[0]);
  TEST_ASSERT_EQUAL_UINT8(0xa8, bindkey[15]);
}

void test_bindkey_one_digit_short_is_rejected() {
  const ParsedSensor parsed =
      parseSensor({"hall", kMac, "e9ea895fac7cca6d30532432a516f3a"});

  assertError(ConfigError::Bindkey, parsed.error);
}

void test_bindkey_with_a_non_hex_digit_is_rejected() {
  const ParsedSensor parsed =
      parseSensor({"hall", kMac, "e9ea895fac7cca6d30532432a516f3zz"});

  assertError(ConfigError::Bindkey, parsed.error);
}

void test_name_that_would_break_a_topic_is_cleaned() {
  const ParsedSensor parsed = parseSensor({"living/room", kMac, ""});

  assertError(ConfigError::None, parsed.error);
  TEST_ASSERT_EQUAL_STRING("living_room", parsed.name.c_str());
}

void test_clean_name_is_kept() {
  const ParsedSensor parsed = parseSensor({"Living-room_2", kMac, ""});

  assertError(ConfigError::None, parsed.error);
  TEST_ASSERT_EQUAL_STRING("Living-room_2", parsed.name.c_str());
}

void test_each_unsafe_character_becomes_one_underscore() {
  TEST_ASSERT_EQUAL_STRING("T_H-1", sanitizeName("T&H-1").c_str());
  TEST_ASSERT_EQUAL_STRING("a__b", sanitizeName("a #b").c_str());
}

void test_a_multibyte_character_becomes_one_underscore() {
  // "été" in UTF-8: two 2-byte letters around an ASCII one.
  TEST_ASSERT_EQUAL_STRING("_t_", sanitizeName("\xC3\xA9t\xC3\xA9").c_str());
}

void test_long_name_is_cut_to_32_characters() {
  const std::string longName(40, 'x');

  TEST_ASSERT_EQUAL_STRING(std::string(32, 'x').c_str(),
                           sanitizeName(longName.c_str()).c_str());
}

void test_empty_name_is_rejected() {
  const ParsedSensor parsed = parseSensor({"", kMac, ""});

  assertError(ConfigError::Name, parsed.error);
}

void test_name_with_nothing_left_is_rejected() {
  // Two stray UTF-8 continuation bytes, no character.
  const ParsedSensor parsed = parseSensor({"\x80\x80", kMac, ""});

  assertError(ConfigError::Name, parsed.error);
}

}  // namespace

void runSensorConfigTests() {
  RUN_TEST(test_mac_is_stored_in_on_air_byte_order);
  RUN_TEST(test_lowercase_mac_is_accepted);
  RUN_TEST(test_mac_with_dashes_is_rejected);
  RUN_TEST(test_mac_missing_a_byte_is_rejected);
  RUN_TEST(test_mac_with_a_non_hex_digit_is_rejected);
  RUN_TEST(test_empty_bindkey_means_unencrypted_sensor);
  RUN_TEST(test_bindkey_hex_is_parsed_in_text_order);
  RUN_TEST(test_bindkey_one_digit_short_is_rejected);
  RUN_TEST(test_bindkey_with_a_non_hex_digit_is_rejected);
  RUN_TEST(test_name_that_would_break_a_topic_is_cleaned);
  RUN_TEST(test_clean_name_is_kept);
  RUN_TEST(test_each_unsafe_character_becomes_one_underscore);
  RUN_TEST(test_a_multibyte_character_becomes_one_underscore);
  RUN_TEST(test_long_name_is_cut_to_32_characters);
  RUN_TEST(test_empty_name_is_rejected);
  RUN_TEST(test_name_with_nothing_left_is_rejected);
}

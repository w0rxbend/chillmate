#include <unity.h>

#include <algorithm>
#include <iterator>

#include "MiBeacon.h"
#include "expect.h"
#include "suites.h"

using mibeacon::Device;
using mibeacon::Frame;
using mibeacon::Status;

namespace {

// Frames and expected values marked "reference" come from the test suite of
// Bluetooth-Devices/xiaomi-ble (tests/test_parser.py).

// Reference: LYWSDCGQ 58:2D:34:3B:2E:BF, unencrypted MiBeacon v2.
const Device kRoundSensor{{0xbf, 0x2e, 0x3b, 0x34, 0x2d, 0x58}, std::nullopt};
const uint8_t kRoundSensorFrame[] = {
    0x50, 0x20, 0xaa, 0x01, 0xa3, 0xbf, 0x2e, 0x3b, 0x34, 0x2d, 0x58,
    0x0d, 0x10, 0x04, 0xb4, 0x00, 0x95, 0x02, 0x0a, 0x10, 0x01, 0x3b};

// Reference: LYWSD03MMC A4:C1:38:B4:94:4C, unencrypted MiBeacon v3.
const Device kClearSquareSensor{{0x4c, 0x94, 0xb4, 0x38, 0xc1, 0xa4},
                                std::nullopt};
const uint8_t kClearSquareFrame[] = {0x50, 0x30, 0x5b, 0x05, 0x03, 0x4c,
                                     0x94, 0xb4, 0x38, 0xc1, 0xa4, 0x0d,
                                     0x10, 0x04, 0x10, 0x01, 0xea, 0x01};
// Synthetic: the header of the clear frame with the object flag cleared.
const uint8_t kIdleFrame[] = {0x10, 0x30, 0x5b, 0x05, 0x03, 0x4c,
                              0x94, 0xb4, 0x38, 0xc1, 0xa4};

// Reference: LYWSD03MMC A4:C1:38:02:83:F4 on stock firmware, MiBeacon v5
// encrypted with bindkey e9ea895fac7cca6d30532432a516f3a8.
const std::array<uint8_t, mibeacon::kBindkeyLength> kBindkey = {
    0xe9, 0xea, 0x89, 0x5f, 0xac, 0x7c, 0xca, 0x6d,
    0x30, 0x53, 0x24, 0x32, 0xa5, 0x16, 0xf3, 0xa8};
const Device kStockSquareSensor{{0xf4, 0x83, 0x02, 0x38, 0xc1, 0xa4}, kBindkey};
const uint8_t kEncryptedFrame[] = {
    0x58, 0x58, 0x5b, 0x05, 0x50, 0xf4, 0x83, 0x02, 0x38, 0xc1, 0xa4, 0x95,
    0xef, 0x58, 0x76, 0x3c, 0x26, 0x00, 0x00, 0x97, 0xe2, 0xab, 0xb5};

// Reference: Body Composition Scale S400 (MJTZC01YM) 8C:D0:B2:F6:BE:EF,
// MiBeacon v5 encrypted with bindkey 0728974d657a4b60964c1b1677f35f7c. Its
// frames carry no MAC: the address comes from the advertisement.
const Device kScale{{0xef, 0xbe, 0xf6, 0xb2, 0xd0, 0x8c},
                    std::array<uint8_t, mibeacon::kBindkeyLength>{
                        0x07, 0x28, 0x97, 0x4d, 0x65, 0x7a, 0x4b, 0x60, 0x96,
                        0x4c, 0x1b, 0x16, 0x77, 0xf3, 0x5f, 0x7c}};
const uint8_t kScaleWeightFrame[] = {
    0x48, 0x59, 0xd5, 0x3b, 0x0a, 0xbc, 0x07, 0x8f, 0xf2, 0x34, 0x8c, 0x84,
    0x41, 0x38, 0xe9, 0x30, 0x22, 0x00, 0x00, 0x00, 0x9e, 0x53, 0x85, 0x99};
// Reference: the frame the scale sends next. Impedance only, the mass is zero.
const uint8_t kScaleImpedanceFrame[] = {
    0x48, 0x59, 0xd5, 0x3b, 0x0b, 0xd6, 0xef, 0x0b, 0x25, 0xdb, 0x72, 0x78,
    0x5e, 0x7e, 0x2f, 0x46, 0xd6, 0x00, 0x00, 0x00, 0xd8, 0x64, 0x2d, 0xf6};

// Compares enum values; the description only names the actual status.
void assertStatus(Status expected, Status actual) {
  TEST_ASSERT_EQUAL_INT_MESSAGE(static_cast<int>(expected),
                                static_cast<int>(actual),
                                mibeacon::describe(actual));
}

void test_clear_frame_yields_temperature_humidity_and_battery() {
  const Frame frame = mibeacon::decode(kRoundSensorFrame,
                                       sizeof(kRoundSensorFrame), kRoundSensor);

  assertStatus(Status::Ok, frame.status);
  TEST_ASSERT_EQUAL_UINT8(0xa3, frame.counter);
  TEST_ASSERT_EQUAL_FLOAT(18.0f, valueOf(frame.measurement.temperatureCelsius));
  TEST_ASSERT_EQUAL_FLOAT(66.1f, valueOf(frame.measurement.humidityPercent));
  TEST_ASSERT_EQUAL_UINT8(59, valueOf(frame.measurement.batteryPercent));
}

void test_clear_square_sensor_frame_yields_temperature_and_humidity() {
  const Frame frame = mibeacon::decode(
      kClearSquareFrame, sizeof(kClearSquareFrame), kClearSquareSensor);

  assertStatus(Status::Ok, frame.status);
  TEST_ASSERT_EQUAL_FLOAT(27.2f, valueOf(frame.measurement.temperatureCelsius));
  TEST_ASSERT_EQUAL_FLOAT(49.0f, valueOf(frame.measurement.humidityPercent));
  TEST_ASSERT_FALSE(frame.measurement.batteryPercent.has_value());
}

void test_temperature_below_zero_keeps_its_sign() {
  // Synthetic: object 0x1004 carrying -100 tenths of a degree.
  const uint8_t frostFrame[] = {0x50, 0x30, 0x5b, 0x05, 0x07, 0x4c, 0x94, 0xb4,
                                0x38, 0xc1, 0xa4, 0x04, 0x10, 0x02, 0x9c, 0xff};

  const Frame frame =
      mibeacon::decode(frostFrame, sizeof(frostFrame), kClearSquareSensor);

  assertStatus(Status::Ok, frame.status);
  TEST_ASSERT_EQUAL_FLOAT(-10.0f,
                          valueOf(frame.measurement.temperatureCelsius));
}

void test_encrypted_frame_is_opened_with_the_bindkey() {
  const Frame frame = mibeacon::decode(kEncryptedFrame, sizeof(kEncryptedFrame),
                                       kStockSquareSensor);

  assertStatus(Status::Ok, frame.status);
  TEST_ASSERT_EQUAL_UINT8(0x50, frame.counter);
  TEST_ASSERT_EQUAL_FLOAT(46.7f, valueOf(frame.measurement.humidityPercent));
  TEST_ASSERT_FALSE(frame.measurement.temperatureCelsius.has_value());
}

void test_scale_frame_yields_weight() {
  const Frame frame =
      mibeacon::decode(kScaleWeightFrame, sizeof(kScaleWeightFrame), kScale);

  assertStatus(Status::Ok, frame.status);
  TEST_ASSERT_EQUAL_UINT8(0x0a, frame.counter);
  TEST_ASSERT_EQUAL_FLOAT(69.9f, valueOf(frame.measurement.weightKilograms));
  TEST_ASSERT_FALSE(frame.measurement.temperatureCelsius.has_value());
}

void test_scale_frame_without_mass_has_no_measurement() {
  const Frame frame = mibeacon::decode(kScaleImpedanceFrame,
                                       sizeof(kScaleImpedanceFrame), kScale);

  assertStatus(Status::NoMeasurement, frame.status);
}

void test_inspect_names_the_scale() {
  const std::optional<mibeacon::Announcement> heard =
      mibeacon::inspect(kScaleWeightFrame, sizeof(kScaleWeightFrame));

  TEST_ASSERT_TRUE(heard.has_value());
  TEST_ASSERT_EQUAL_STRING("MJTZC01YM", mibeacon::modelName(heard->productId));
}

void test_encrypted_frame_with_wrong_bindkey_fails_authentication() {
  Device wrongKeySensor = kStockSquareSensor;
  (*wrongKeySensor.bindkey)[0] ^= 0x01;

  const Frame frame = mibeacon::decode(kEncryptedFrame, sizeof(kEncryptedFrame),
                                       wrongKeySensor);

  assertStatus(Status::AuthenticationFailed, frame.status);
  TEST_ASSERT_TRUE(frame.measurement.empty());
}

void test_encrypted_frame_from_another_mac_fails_authentication() {
  Device otherSensor = kStockSquareSensor;
  otherSensor.macLittleEndian[0] ^= 0x01;

  const Frame frame =
      mibeacon::decode(kEncryptedFrame, sizeof(kEncryptedFrame), otherSensor);

  assertStatus(Status::AuthenticationFailed, frame.status);
}

void test_encrypted_frame_without_bindkey_asks_for_one() {
  Device keylessSensor = kStockSquareSensor;
  keylessSensor.bindkey.reset();

  const Frame frame =
      mibeacon::decode(kEncryptedFrame, sizeof(kEncryptedFrame), keylessSensor);

  assertStatus(Status::BindkeyRequired, frame.status);
}

void test_clear_frame_for_a_sensor_with_bindkey_is_refused() {
  // Anyone in radio range can send a clear frame under a sensor's MAC.
  Device keyedSensor = kClearSquareSensor;
  keyedSensor.bindkey = kBindkey;

  const Frame frame = mibeacon::decode(kClearSquareFrame,
                                       sizeof(kClearSquareFrame), keyedSensor);

  assertStatus(Status::NotEncrypted, frame.status);
  TEST_ASSERT_TRUE(frame.measurement.empty());
}

void test_legacy_encryption_is_reported_unsupported() {
  uint8_t legacyFrame[sizeof(kEncryptedFrame)];
  std::copy(std::begin(kEncryptedFrame), std::end(kEncryptedFrame),
            legacyFrame);
  legacyFrame[1] = 0x38;  // MiBeacon version 3

  const Frame frame =
      mibeacon::decode(legacyFrame, sizeof(legacyFrame), kStockSquareSensor);

  assertStatus(Status::Unsupported, frame.status);
}

void test_frame_without_objects_has_no_measurement() {
  const Frame frame =
      mibeacon::decode(kIdleFrame, sizeof(kIdleFrame), kClearSquareSensor);

  assertStatus(Status::NoMeasurement, frame.status);
}

void test_frame_cut_inside_an_object_is_malformed() {
  const Frame frame = mibeacon::decode(
      kClearSquareFrame, sizeof(kClearSquareFrame) - 1, kClearSquareSensor);

  assertStatus(Status::Malformed, frame.status);
  TEST_ASSERT_TRUE(frame.measurement.empty());
}

void test_frame_shorter_than_its_header_is_malformed() {
  const Frame frame =
      mibeacon::decode(kClearSquareFrame, 4, kClearSquareSensor);

  assertStatus(Status::Malformed, frame.status);
}

void test_encrypted_frame_too_short_for_its_trailer_is_malformed() {
  const Frame frame = mibeacon::decode(kEncryptedFrame, 14, kStockSquareSensor);

  assertStatus(Status::Malformed, frame.status);
}

void test_inspect_reads_model_and_encryption_without_a_bindkey() {
  const std::optional<mibeacon::Announcement> heard =
      mibeacon::inspect(kEncryptedFrame, sizeof(kEncryptedFrame));

  TEST_ASSERT_TRUE(heard.has_value());
  TEST_ASSERT_EQUAL_STRING("LYWSD03MMC", mibeacon::modelName(heard->productId));
  TEST_ASSERT_TRUE(heard->encrypted);
  TEST_ASSERT_TRUE(heard->carriesObjects);
}

void test_inspect_tells_a_clear_frame_from_an_encrypted_one() {
  const std::optional<mibeacon::Announcement> heard =
      mibeacon::inspect(kRoundSensorFrame, sizeof(kRoundSensorFrame));

  TEST_ASSERT_TRUE(heard.has_value());
  TEST_ASSERT_EQUAL_STRING("LYWSDCGQ", mibeacon::modelName(heard->productId));
  TEST_ASSERT_FALSE(heard->encrypted);
}

void test_inspect_sees_that_a_frame_carries_no_objects() {
  const std::optional<mibeacon::Announcement> heard =
      mibeacon::inspect(kIdleFrame, sizeof(kIdleFrame));

  TEST_ASSERT_TRUE(heard.has_value());
  TEST_ASSERT_FALSE(heard->carriesObjects);
}

// Synthetic clear frames from kClearSquareSensor with frame control 0x3070:
// MAC, capability and objects. Each ends in object 0x1004 at 23.4 degrees.
void test_capability_byte_without_io_is_skipped() {
  const uint8_t frame[] = {0x70, 0x30, 0x5b, 0x05, 0x08, 0x4c, 0x94, 0xb4, 0x38,
                           0xc1, 0xa4, 0x08, 0x04, 0x10, 0x02, 0xea, 0x00};

  const Frame decoded =
      mibeacon::decode(frame, sizeof(frame), kClearSquareSensor);

  assertStatus(Status::Ok, decoded.status);
  TEST_ASSERT_EQUAL_FLOAT(23.4f,
                          valueOf(decoded.measurement.temperatureCelsius));
}

void test_capability_with_io_skips_its_extra_byte() {
  const uint8_t frame[] = {0x70, 0x30, 0x5b, 0x05, 0x08, 0x4c,
                           0x94, 0xb4, 0x38, 0xc1, 0xa4, 0x28,
                           0x00, 0x04, 0x10, 0x02, 0xea, 0x00};

  const Frame decoded =
      mibeacon::decode(frame, sizeof(frame), kClearSquareSensor);

  assertStatus(Status::Ok, decoded.status);
  TEST_ASSERT_EQUAL_FLOAT(23.4f,
                          valueOf(decoded.measurement.temperatureCelsius));
}

void test_frame_cut_before_its_capability_is_malformed() {
  const uint8_t frame[] = {0x70, 0x30, 0x5b, 0x05, 0x08, 0x4c,
                           0x94, 0xb4, 0x38, 0xc1, 0xa4};

  const Frame decoded =
      mibeacon::decode(frame, sizeof(frame), kClearSquareSensor);

  assertStatus(Status::Malformed, decoded.status);
}

void test_unknown_object_is_skipped() {
  // Synthetic: object 0x2001 of one byte, then object 0x1004 at 23.4 degrees.
  const uint8_t frame[] = {0x50, 0x30, 0x5b, 0x05, 0x09, 0x4c, 0x94,
                           0xb4, 0x38, 0xc1, 0xa4, 0x01, 0x20, 0x01,
                           0x7f, 0x04, 0x10, 0x02, 0xea, 0x00};

  const Frame decoded =
      mibeacon::decode(frame, sizeof(frame), kClearSquareSensor);

  assertStatus(Status::Ok, decoded.status);
  TEST_ASSERT_EQUAL_FLOAT(23.4f,
                          valueOf(decoded.measurement.temperatureCelsius));
}

void test_inspect_rejects_a_frame_shorter_than_its_header() {
  TEST_ASSERT_FALSE(mibeacon::inspect(kEncryptedFrame, 4).has_value());
}

void test_unlisted_product_has_a_placeholder_model_name() {
  TEST_ASSERT_EQUAL_STRING("unknown model", mibeacon::modelName(0xffff));
}

}  // namespace

void runMiBeaconTests() {
  RUN_TEST(test_inspect_reads_model_and_encryption_without_a_bindkey);
  RUN_TEST(test_inspect_tells_a_clear_frame_from_an_encrypted_one);
  RUN_TEST(test_inspect_sees_that_a_frame_carries_no_objects);
  RUN_TEST(test_inspect_rejects_a_frame_shorter_than_its_header);
  RUN_TEST(test_unlisted_product_has_a_placeholder_model_name);
  RUN_TEST(test_clear_frame_yields_temperature_humidity_and_battery);
  RUN_TEST(test_clear_square_sensor_frame_yields_temperature_and_humidity);
  RUN_TEST(test_temperature_below_zero_keeps_its_sign);
  RUN_TEST(test_encrypted_frame_is_opened_with_the_bindkey);
  RUN_TEST(test_scale_frame_yields_weight);
  RUN_TEST(test_scale_frame_without_mass_has_no_measurement);
  RUN_TEST(test_inspect_names_the_scale);
  RUN_TEST(test_encrypted_frame_with_wrong_bindkey_fails_authentication);
  RUN_TEST(test_encrypted_frame_from_another_mac_fails_authentication);
  RUN_TEST(test_encrypted_frame_without_bindkey_asks_for_one);
  RUN_TEST(test_clear_frame_for_a_sensor_with_bindkey_is_refused);
  RUN_TEST(test_legacy_encryption_is_reported_unsupported);
  RUN_TEST(test_frame_without_objects_has_no_measurement);
  RUN_TEST(test_frame_cut_inside_an_object_is_malformed);
  RUN_TEST(test_frame_shorter_than_its_header_is_malformed);
  RUN_TEST(test_encrypted_frame_too_short_for_its_trailer_is_malformed);
  RUN_TEST(test_capability_byte_without_io_is_skipped);
  RUN_TEST(test_capability_with_io_skips_its_extra_byte);
  RUN_TEST(test_frame_cut_before_its_capability_is_malformed);
  RUN_TEST(test_unknown_object_is_skipped);
}

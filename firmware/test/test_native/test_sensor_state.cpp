#include <unity.h>

#include "SensorState.h"
#include "expect.h"
#include "suites.h"

using mibeacon::Frame;
using mibeacon::Status;

namespace {

constexpr int8_t kNearRssiDbm = -60;
constexpr int8_t kFarRssiDbm = -85;

Frame temperatureFrame(uint8_t counter, float celsius) {
  Measurement measurement;
  measurement.temperatureCelsius = celsius;
  return {Status::Ok, counter, measurement};
}

Frame humidityFrame(uint8_t counter, float percent) {
  Measurement measurement;
  measurement.humidityPercent = percent;
  return {Status::Ok, counter, measurement};
}

void test_first_frame_is_published() {
  SensorState state{};

  const bool isNew =
      applyFrame(state, temperatureFrame(7, 21.5f), kNearRssiDbm, 100);

  TEST_ASSERT_TRUE(isNew);
  TEST_ASSERT_EQUAL_FLOAT(
      21.5f, valueOf(state.reading.measurement.temperatureCelsius));
  TEST_ASSERT_EQUAL_INT(kNearRssiDbm, valueOf(state.reading.rssiDbm));
  TEST_ASSERT_EQUAL_UINT32(100, valueOf(state.lastHeardSeconds));
}

void test_repeated_counter_is_not_published_again() {
  SensorState state{};
  applyFrame(state, temperatureFrame(7, 21.5f), kNearRssiDbm, 100);

  const bool isNew =
      applyFrame(state, temperatureFrame(7, 30.0f), kNearRssiDbm, 101);

  TEST_ASSERT_FALSE(isNew);
  TEST_ASSERT_EQUAL_FLOAT(
      21.5f, valueOf(state.reading.measurement.temperatureCelsius));
}

void test_repeated_counter_still_refreshes_rssi_and_last_heard() {
  SensorState state{};
  applyFrame(state, temperatureFrame(7, 21.5f), kNearRssiDbm, 100);

  applyFrame(state, temperatureFrame(7, 21.5f), kFarRssiDbm, 160);

  TEST_ASSERT_EQUAL_INT(kFarRssiDbm, valueOf(state.reading.rssiDbm));
  TEST_ASSERT_EQUAL_UINT32(160, valueOf(state.lastHeardSeconds));
}

void test_new_counter_merges_into_the_last_reading() {
  SensorState state{};
  applyFrame(state, temperatureFrame(7, 21.5f), kNearRssiDbm, 100);

  const bool isNew =
      applyFrame(state, humidityFrame(8, 48.0f), kNearRssiDbm, 101);

  TEST_ASSERT_TRUE(isNew);
  TEST_ASSERT_EQUAL_FLOAT(
      21.5f, valueOf(state.reading.measurement.temperatureCelsius));
  TEST_ASSERT_EQUAL_FLOAT(48.0f,
                          valueOf(state.reading.measurement.humidityPercent));
}

void test_age_counts_from_the_last_frame_heard() {
  SensorState state{};
  applyFrame(state, temperatureFrame(7, 21.5f), kNearRssiDbm, 100);
  applyFrame(state, temperatureFrame(7, 21.5f), kNearRssiDbm, 130);

  const SensorReading reading = readingAt(state, 145);

  TEST_ASSERT_EQUAL_UINT32(15, valueOf(reading.ageSeconds));
}

void test_silent_sensor_has_no_age() {
  const SensorState state{};

  const SensorReading reading = readingAt(state, 145);

  TEST_ASSERT_FALSE(reading.ageSeconds.has_value());
}

}  // namespace

void runSensorStateTests() {
  RUN_TEST(test_first_frame_is_published);
  RUN_TEST(test_repeated_counter_is_not_published_again);
  RUN_TEST(test_repeated_counter_still_refreshes_rssi_and_last_heard);
  RUN_TEST(test_new_counter_merges_into_the_last_reading);
  RUN_TEST(test_age_counts_from_the_last_frame_heard);
  RUN_TEST(test_silent_sensor_has_no_age);
}

#include <unity.h>

#include <cstring>

#include "Report.h"
#include "suites.h"

namespace {

const SensorReading kHeardSensor{"living-room",
                                 "A4:C1:38:02:83:F4",
                                 {23.4f, 46.7f, uint8_t{87}, 71.5f},
                                 -70,
                                 12};
const SensorReading kSilentSensor{
    "attic", "A4:C1:38:00:00:01", {}, std::nullopt, std::nullopt};

void test_json_carries_every_known_quantity() {
  TEST_ASSERT_EQUAL_STRING(
      "{\"name\":\"living-room\",\"mac\":\"A4:C1:38:02:83:F4\","
      "\"temperature\":23.4,\"humidity\":46.7,\"battery\":87,"
      "\"weight\":71.5,\"rssi\":-70}",
      toJson(kHeardSensor).c_str());
}

void test_json_marks_unknown_quantities_null() {
  SensorReading humidityOnly = kHeardSensor;
  humidityOnly.measurement.temperatureCelsius.reset();
  humidityOnly.measurement.batteryPercent.reset();
  humidityOnly.measurement.weightKilograms.reset();

  TEST_ASSERT_EQUAL_STRING(
      "{\"name\":\"living-room\",\"mac\":\"A4:C1:38:02:83:F4\","
      "\"temperature\":null,\"humidity\":46.7,\"battery\":null,"
      "\"weight\":null,\"rssi\":-70}",
      toJson(humidityOnly).c_str());
}

void test_json_keeps_the_sign_of_a_frost_reading() {
  SensorReading frost = kHeardSensor;
  frost.measurement.temperatureCelsius = -10.0f;

  TEST_ASSERT_NOT_NULL(strstr(toJson(frost).c_str(), "\"temperature\":-10.0,"));
}

void test_prometheus_lists_one_sample_per_known_quantity() {
  const char labels[] = "{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"}";
  const std::string expected =
      std::string(
          "# HELP mijia_temperature_celsius Last reported "
          "temperature.\n"
          "# TYPE mijia_temperature_celsius gauge\n"
          "mijia_temperature_celsius") +
      labels +
      " 23.4\n"
      "# HELP mijia_humidity_percent Last reported relative humidity.\n"
      "# TYPE mijia_humidity_percent gauge\n"
      "mijia_humidity_percent" +
      labels +
      " 46.7\n"
      "# HELP mijia_battery_percent Last reported battery level.\n"
      "# TYPE mijia_battery_percent gauge\n"
      "mijia_battery_percent" +
      labels +
      " 87\n"
      "# HELP mijia_weight_kilograms Last reported body weight.\n"
      "# TYPE mijia_weight_kilograms gauge\n"
      "mijia_weight_kilograms" +
      labels +
      " 71.5\n"
      "# HELP mijia_rssi_dbm Signal strength of the last advertisement.\n"
      "# TYPE mijia_rssi_dbm gauge\n"
      "mijia_rssi_dbm" +
      labels +
      " -70\n"
      "# HELP mijia_reading_age_seconds Seconds since the last valid frame.\n"
      "# TYPE mijia_reading_age_seconds gauge\n"
      "mijia_reading_age_seconds" +
      labels + " 12\n";

  TEST_ASSERT_EQUAL_STRING(expected.c_str(),
                           toPrometheus({kHeardSensor}).c_str());
}

void test_prometheus_gives_a_silent_sensor_no_samples() {
  const std::string text = toPrometheus({kHeardSensor, kSilentSensor});

  TEST_ASSERT_NULL(strstr(text.c_str(), "attic"));
  TEST_ASSERT_NOT_NULL(strstr(text.c_str(), "living-room"));
}

}  // namespace

void runReportTests() {
  RUN_TEST(test_json_carries_every_known_quantity);
  RUN_TEST(test_json_marks_unknown_quantities_null);
  RUN_TEST(test_json_keeps_the_sign_of_a_frost_reading);
  RUN_TEST(test_prometheus_lists_one_sample_per_known_quantity);
  RUN_TEST(test_prometheus_gives_a_silent_sensor_no_samples);
}

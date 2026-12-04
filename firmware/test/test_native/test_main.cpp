#include <unity.h>

#include "suites.h"

void setUp() {}
void tearDown() {}

int main() {
  UNITY_BEGIN();
  runMiBeaconTests();
  runSensorConfigTests();
  runSensorStateTests();
  runReportTests();
  return UNITY_END();
}

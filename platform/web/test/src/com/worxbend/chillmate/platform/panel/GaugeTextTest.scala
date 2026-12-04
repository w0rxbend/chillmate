package com.worxbend.chillmate.platform.panel

import utest.*

object GaugeTextTest extends TestSuite:
  val tests: Tests = Tests {
    test("a whole number drops the fraction") {
      assert(GaugeText.number(87d) == "87")
    }
    test("a fraction keeps its digits") {
      assert(GaugeText.number(23.4) == "23.4")
    }
    test("negative zero shows as zero") {
      assert(GaugeText.number(-0d) == "0")
    }
    test("a number past the Long range keeps the double text") {
      assert(GaugeText.number(1e21) == "1e+21")
    }
    test("a known metric has a label and a unit") {
      assert(GaugeText.label("mijia_temperature_celsius") == "Temperature")
      assert(GaugeText.unit("mijia_temperature_celsius") == "°C")
    }
    test("each known metric keeps its label and unit") {
      val metrics = Vector(
        "mijia_temperature_celsius",
        "mijia_humidity_percent",
        "mijia_battery_percent",
        "mijia_weight_kilograms",
        "mijia_rssi_dbm",
        "mijia_reading_age_seconds"
      )
      val shown = metrics.map(metric => s"${GaugeText.label(metric)} ${GaugeText.unit(metric)}")
      assert(shown == Vector("Temperature °C", "Humidity %", "Battery %", "Weight kg", "Signal dBm", "Age seconds"))
    }
    test("an unknown metric shows its own name and no unit") {
      assert(GaugeText.label("other_metric") == "other_metric")
      assert(GaugeText.unit("other_metric") == "")
    }
  }

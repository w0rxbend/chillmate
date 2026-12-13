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
    test("2^63 does not saturate to Long.MaxValue while Long.MinValue stays exact") {
      val twoTo63 = Long.MaxValue.toDouble
      assert(GaugeText.number(twoTo63) == twoTo63.toString)
      assert(GaugeText.number(twoTo63) != Long.MaxValue.toString)
      assert(GaugeText.number(Long.MinValue.toDouble) == Long.MinValue.toString)
      assert(GaugeText.number(Double.NaN) == "NaN")
      assert(GaugeText.number(Double.PositiveInfinity) == "Infinity")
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
      val shown = metrics.flatMap(Gauge.of).map(gauge => s"${gauge.label} ${gauge.unit}")
      assert(shown == Vector("Temperature °C", "Humidity %", "Battery %", "Weight kg", "Signal dBm", "Age seconds"))
    }
    test("an unknown metric has no gauge") {
      assert(Gauge.of("other_metric").isEmpty)
    }
    test("a value keeps the decimals its gauge shows") {
      assert(GaugeText.value(Gauge.Temperature, 21.04) == "21.0")
      assert(GaugeText.value(Gauge.Humidity, 48.6) == "49")
    }
    test("a value that rounds to zero drops the minus sign") {
      assert(GaugeText.value(Gauge.Temperature, -0.04) == "0.0")
      assert(GaugeText.value(Gauge.Humidity, -0.4) == "0")
      assert(GaugeText.value(Gauge.Temperature, -0.5) == "-0.5")
      assert(GaugeText.value(Gauge.Humidity, -1.0) == "-1")
    }
    test("elapsed time reads in the largest whole unit") {
      val shown = Vector(30d, 125d, 7300d, 200000d).map(GaugeText.elapsed)
      assert(shown == Vector("just now", "2 min ago", "2 h ago", "2 d ago"))
    }
    test("non-finite readings and elapsed durations are guarded and large day counts do not overflow Int") {
      assert(GaugeText.value(Gauge.Temperature, Double.NaN) == "–")
      assert(GaugeText.value(Gauge.Temperature, Double.PositiveInfinity) == "–")
      assert(GaugeText.value(Gauge.Humidity, Double.NegativeInfinity) == "–")
      assert(GaugeText.elapsed(Double.NaN) == "")
      assert(GaugeText.elapsed(Double.PositiveInfinity) == "")
      assert(GaugeText.elapsed(Double.NegativeInfinity) == "")
      val threeBillionDays = 3_000_000_000d * 86400d
      assert(GaugeText.elapsed(threeBillionDays) == "3000000000 d ago")
    }
  }

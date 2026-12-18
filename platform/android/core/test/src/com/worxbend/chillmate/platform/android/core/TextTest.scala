package com.worxbend.chillmate.platform.android.core

import java.time.ZoneId
import java.util.Locale
import wvlet.uni.test.UniTest

class TextTest extends UniTest:
  test("values use the gauge's decimals and a dot whatever the phone's locale") {
    val saved = Locale.getDefault
    try
      Locale.setDefault(Locale.forLanguageTag("uk-UA"))
      assert(GaugeText.value(Gauge.Temperature, 18.84) == "18.8")
      assert(GaugeText.value(Gauge.Humidity, 46.6) == "47")
      assert(GaugeText.value(Gauge.Signal, -66) == "-66")
    finally Locale.setDefault(saved)
  }

  test("negative zero shows as zero and non-finite as a dash") {
    assert(GaugeText.value(Gauge.Temperature, -0.04) == "0.0")
    assert(GaugeText.value(Gauge.Humidity, -0.2) == "0")
    assert(GaugeText.value(Gauge.Temperature, -0.06) == "-0.1")
    assert(GaugeText.value(Gauge.Temperature, Double.NaN) == "–")
    assert(GaugeText.maybe(Gauge.Battery, None) == "–")
  }

  test("withUnit writes percent tight and other units after a space that does not break") {
    assert(GaugeText.withUnit(Gauge.Humidity, 46) == "46%")
    assert(GaugeText.withUnit(Gauge.Temperature, 19.42) == "19.4\u00A0°C")
    assert(GaugeText.withUnit(Gauge.Signal, -70) == "-70\u00A0dBm")
    assert(!GaugeText.withUnit(Gauge.Weight, 3.2).contains(' '))
  }

  test("elapsed rounds down to minutes, hours, and days") {
    assert(GaugeText.elapsed(59) == "just now")
    assert(GaugeText.elapsed(60) == "1 min ago")
    assert(GaugeText.elapsed(3599) == "59 min ago")
    assert(GaugeText.elapsed(3600) == "1 h ago")
    assert(GaugeText.elapsed(86400) == "1 d ago")
    assert(GaugeText.elapsed(Double.PositiveInfinity) == "")
  }

  test("room names read like the web panel") {
    assert(DisplayText.roomName("living-room") == "Living room")
    assert(DisplayText.roomName("T_H-3") == "T H 3")
    assert(DisplayText.roomName("") == "")
    assert(DisplayText.roomName(null) == "")
  }

  test("a badge shows the first whole character, never half an emoji or a letter without its accent") {
    assert(DisplayText.initial("Living room") == "L")
    assert(DisplayText.initial(DisplayText.roomName("\ud83d\ude00 Kitchen")) == "\ud83d\ude00")
    assert(DisplayText.initial("e\u0301clair") == "E\u0301")
    assert(DisplayText.initial("\u01c6em") == "\u01c5")
    assert(DisplayText.initial("\ud801\udc28x") == "\ud801\udc00")
    assert(DisplayText.initial("") == "")
    assert(DisplayText.initial(null) == "")
  }

  test("clock and moment use the given zone") {
    val at = Instants.millis("2026-12-17T23:05:00Z").get
    val kyiv = ZoneId.of("Europe/Kyiv")
    assert(DisplayText.clock(at, ZoneId.of("UTC")) == "23:05")
    assert(DisplayText.clock(at, kyiv) == "01:05")
    assert(DisplayText.moment(at, Window.Hour, kyiv) == "01:05")
    assert(DisplayText.moment(at, Window.Week, kyiv) == "Fri 01:05")
    assert(DisplayText.weekday(at, ZoneId.of("UTC")) == "Thu")
  }

  test("clock and moment use ASCII digits whatever the phone's locale, as on the web panel") {
    val saved = Locale.getDefault
    val at = Instants.millis("2026-12-17T07:05:00Z").get
    try
      Vector("ar-EG", "fa-IR", "hi-IN-u-nu-deva").foreach { tag =>
        Locale.setDefault(Locale.forLanguageTag(tag))
        assert(DisplayText.clock(at, ZoneId.of("UTC")) == "07:05")
        assert(DisplayText.moment(at, Window.Week, ZoneId.of("UTC")) == "Thu 07:05")
      }
    finally Locale.setDefault(saved)
  }

  test("timestamps accept Z or an offset and refuse other text") {
    assert(Instants.millis("2026-12-02T15:04:05Z") == Some(1796223845000L))
    assert(Instants.millis("2026-12-02T17:04:05+02:00") == Some(1796223845000L))
    assert(Instants.millis("2026-12-05T09:39:05.497303Z").isDefined)
    assert(Instants.millis("2026-12-02 15:04:05") == None)
    assert(Instants.millis("2026-12-02T15:04:05") == None)
    assert(Instants.millis(null) == None)
    assert(Instants.stamp(1796223845000L) == "2026-12-02T15:04:05Z")
  }

  test("windows parse from their wire names, defaulting to 24 hours") {
    assert(Window.parse(Some("1h")) == Window.Hour)
    assert(Window.parse(Some("7d")) == Window.Week)
    assert(Window.parse(Some("2y")) == Window.Day)
    assert(Window.parse(None) == Window.Day)
    assert(Window.Week.spanMillis == 7L * 24L * 3600000L)
    assert(Window.Hour.staleAfterMillis < Window.Day.staleAfterMillis)
  }

  test("gauges look up by metric and key") {
    assert(Gauge.of("mijia_rssi_dbm") == Some(Gauge.Signal))
    assert(Gauge.of("nope") == None)
    assert(Gauge.fromKey("humidity") == Some(Gauge.Humidity))
    assert(Gauge.Temperature.scale.fraction(22.5) == 0.5)
    assert(Gauge.Temperature.scale.fraction(100) == 1d)
    assert(Gauge.Temperature.scale.fraction(Double.NaN) == 0d)
  }

  test("signal bars and palette helpers") {
    assert(Signal.bars(-55) == 4)
    assert(Signal.bars(-66) == 3)
    assert(Signal.bars(-77) == 2)
    assert(Signal.bars(-85) == 1)
    assert(Signal.bars(-95) == 0)
    assert(Signal.bars(Double.NaN) == 0)
    assert(Palette.accent(0) == 0xff338ced)
    assert(Palette.accent(6) == Palette.Neutral)
    assert(Palette.accent(-1) == Palette.Neutral)
    assert(Palette.withAlpha(0xff112233, 0x40) == 0x40112233)
    assert(Palette.mix(0xff000000, 0xffffffff, 0.5) == 0xff808080)
    assert(Palette.freshness(Freshness.Late) == Palette.Late)
  }

  test("card words: range, spoken sentence, and heard line") {
    val at = 1796223845000L
    val room = RoomTest.room(Some(3d), at, Map(Gauge.Temperature -> 18.84, Gauge.Humidity -> 46d, Gauge.Battery -> 87d))
    assert(CardText.range(Vector.empty, Some(3d)) == "Collecting the last 24 h")
    assert(CardText.range(Vector(Point(1, 18.1), Point(2, 19.44)), Some(3d)) == "24 h low 18.1°, high 19.4°")
    assert(CardText.spoken(room, at) == "Loft, 18.8 °C, humidity 46%, battery 87%, Live. Open details.")
    assert(CardText.heard(room, at) == "Live\u00A0· sensor AA:BB")
  }

  test("a sensor silent for over a day says it has no readings, not that they are coming") {
    val day = 86400d
    assert(CardText.range(Vector.empty, Some(12 * day)) == "No readings in the last 24 h")
    assert(CardText.range(Vector.empty, Some(day)) == "No readings in the last 24 h")
    // Silent, but heard within the day: its trend may still be loading.
    assert(CardText.range(Vector.empty, Some(2 * 3600d)) == "Collecting the last 24 h")
    assert(CardText.range(Vector.empty, None) == "Collecting the last 24 h")
    assert(CardText.range(Vector(Point(1, 18.8)), Some(12 * day)) == "24 h low 18.8°, high 18.8°")
  }

  test("home summary leaves silent rooms out of the means") {
    val at = 1796223845000L
    val live = RoomTest.room(Some(0d), at, Map(Gauge.Temperature -> 20d, Gauge.Humidity -> 40d))
    val silent = RoomTest.room(Some(0d), at - 3600000L, Map(Gauge.Temperature -> 10d))
    val summary = HomeSummary.of(Vector(live, silent), at)
    assert(summary == HomeSummary(Some(20d), Some(40d), 1, 2))
    assert(HomeSummary.line(summary) == "1 of 2 sensors live\u00A0· 20.0\u00A0°C\u00A0· 40%")
    // A wrap may fall only after a dot: the only breakable spaces are inside the count and after each dot.
    assert(HomeSummary.line(summary).split(' ').toVector == Vector("1", "of", "2", "sensors", "live\u00A0·", "20.0\u00A0°C\u00A0·", "40%"))
    assert(HomeSummary.line(HomeSummary.of(Vector.empty, at)) == "No sensors")
  }

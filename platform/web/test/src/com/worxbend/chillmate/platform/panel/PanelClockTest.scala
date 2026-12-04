package com.worxbend.chillmate.platform.panel

import utest.*

object PanelClockTest extends TestSuite:
  private val noonMillis: Double = 1796385600000d

  val tests: Tests = Tests {
    test("one hour ends now and starts an hour earlier") {
      val expected = Interval("2026-12-04T11:00:00.000Z", "2026-12-04T12:00:00.000Z")
      assert(PanelClock.bounds(Window.Hour, noonMillis) == expected)
    }
    test("24 hours starts a day earlier") {
      val expected = Interval("2026-12-03T12:00:00.000Z", "2026-12-04T12:00:00.000Z")
      assert(PanelClock.bounds(Window.Day, noonMillis) == expected)
    }
    test("7 days starts a week earlier") {
      val expected = Interval("2026-11-27T12:00:00.000Z", "2026-12-04T12:00:00.000Z")
      assert(PanelClock.bounds(Window.Week, noonMillis) == expected)
    }
  }

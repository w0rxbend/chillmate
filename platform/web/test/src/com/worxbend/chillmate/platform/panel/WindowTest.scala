package com.worxbend.chillmate.platform.panel

import utest.*

object WindowTest extends TestSuite:
  val tests: Tests = Tests {
    test("each window keeps its wire value and label") {
      val shown = Window.values.toVector.map(window => (window.wire, window.label))
      assert(shown == Vector(("1h", "1 hour"), ("24h", "24 hours"), ("7d", "7 days")))
    }
    test("parse reads a known wire value") {
      assert(Window.parse(Some("1h")) == Window.Hour)
    }
    test("parse falls back to 24 hours when the value is absent") {
      assert(Window.parse(None) == Window.Day)
    }
    test("parse falls back to 24 hours when the value is unknown") {
      assert(Window.parse(Some("30d")) == Window.Day)
    }
  }

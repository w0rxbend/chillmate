package com.worxbend.chillmate.platform.dash

import wvlet.uni.test.UniTest

class GaugeValueTest extends UniTest:
  test("trims trailing fractional zeros without altering integer zeros") {
    assert(GaugeValue.show(23.4) == "23.4")
    assert(GaugeValue.show(23.0) == "23")
    assert(GaugeValue.show(100.0) == "100")
    assert(GaugeValue.show(10.05) == "10.05")
    assert(GaugeValue.show(0.12345) == "0.1235")
    assert(GaugeValue.show(-12.3400) == "-12.34")
  }

  test("normalizes negative zero to zero") {
    assert(GaugeValue.show(0.0) == "0")
    assert(GaugeValue.show(-0.0) == "0")
    assert(GaugeValue.show(-0.00001) == "0")
    assert(GaugeValue.show(-0.00004) == "0")
    assert(GaugeValue.show(0.00004) == "0")
    assert(GaugeValue.show(-0.00006) == "-0.0001")
    assert(GaugeValue.show(0.0001) == "0.0001")
    assert(GaugeValue.show(-10.0) == "-10")
  }

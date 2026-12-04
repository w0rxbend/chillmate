package com.worxbend.chillmate.platform.parse

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.domain.Families
import com.worxbend.chillmate.platform.domain.GaugeSample

import wvlet.uni.test.UniTest

class PrometheusTextParserTest extends UniTest:
  private val parser = new PrometheusTextParser()

  test("parsesLivingRoomFixture") {
    val samples = acceptedSamples(ApiFixture.LivingRoom)
    assert(samples.map(_.metric) == Families.order)
    assert(samples.map(_.value) == Vector(23.4, 46.7, 87.0, 71.5, -70.0, 12.0))
    assert(samples.forall(_.displayName == "living-room"))
    assert(samples.forall(_.mac == "A4:C1:38:02:83:F4"))
  }

  test("silentSensorAddsNoSamples") {
    val samples = acceptedSamples(ApiFixture.LivingRoom)
    assert(!samples.exists(_.displayName == "attic"))
    assert(!samples.exists(_.mac == "A4:C1:38:00:00:01"))
    assert(parser.parse(ApiFixture.HelpOnly) == ParseOutcome.Accepted(Vector.empty))
  }

  test("knownFamilyWithoutTypeIsStored") {
    val samples = acceptedSamples(ApiFixture.TemperatureLine)
    assert(samples == Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:02:83:F4", 23.4)))
  }

  test("unknownMetricIsSkipped") {
    val body = ApiFixture.LivingRoom + "other_metric{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"} 1\n"
    val samples = acceptedSamples(body)
    assert(samples.length == 6)
    assert(!samples.exists(_.metric == "other_metric"))
  }

  test("badLabelFailsTheBody") {
    val body = "mijia_temperature_celsius{name=\"li\"ving\",mac=\"A4:C1:38:02:83:F4\"} 23.4\n"
    assert(parser.parse(body) == ParseOutcome.Rejected)
  }

  private def acceptedSamples(body: String): Vector[GaugeSample] =
    parser.parse(body) match
      case ParseOutcome.Accepted(samples) => samples
      case other                          => throw AssertionError(s"Expected Accepted, got $other.")

package chillmate.platform.parse

import chillmate.platform.ApiFixture

import wvlet.uni.test.UniTest

class PrometheusTextParserTest extends UniTest:
  private val parser = new PrometheusTextParser()

  test("parsesLivingRoomFixture") {
    parser.parse(ApiFixture.LivingRoom) match
      case ParseOutcome.Rejected => assert(false)
      case ParseOutcome.Accepted(samples) =>
        assert(samples.map(_.metric) == chillmate.platform.domain.Families.order)
        assert(samples.map(_.value) == Vector(23.4, 46.7, 87.0, 71.5, -70.0, 12.0))
        assert(samples.forall(_.displayName == "living-room"))
        assert(samples.forall(_.mac == "A4:C1:38:02:83:F4"))
  }

  test("silentSensorAddsNoSamples") {
    parser.parse(ApiFixture.LivingRoom) match
      case ParseOutcome.Rejected => assert(false)
      case ParseOutcome.Accepted(samples) =>
        assert(!samples.exists(_.displayName == "attic"))
        assert(!samples.exists(_.mac == "A4:C1:38:00:00:01"))
    parser.parse(ApiFixture.HelpOnly) match
      case ParseOutcome.Accepted(samples) => assert(samples.isEmpty)
      case ParseOutcome.Rejected         => assert(false)
  }

  test("knownFamilyWithoutTypeIsStored") {
    parser.parse(ApiFixture.TemperatureLine) match
      case ParseOutcome.Accepted(samples) =>
        assert(samples.length == 1)
        assert(samples.head.metric == "mijia_temperature_celsius")
        assert(samples.head.value == 23.4)
      case ParseOutcome.Rejected => assert(false)
  }

  test("unknownMetricIsSkipped") {
    val body = ApiFixture.LivingRoom + "other_metric{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"} 1\n"
    parser.parse(body) match
      case ParseOutcome.Accepted(samples) =>
        assert(samples.length == 6)
        assert(!samples.exists(_.metric == "other_metric"))
      case ParseOutcome.Rejected => assert(false)
  }

  test("badLabelFailsTheBody") {
    val body = "mijia_temperature_celsius{name=\"li\"ving\",mac=\"A4:C1:38:02:83:F4\"} 23.4\n"
    parser.parse(body) match
      case ParseOutcome.Rejected          => assert(true)
      case ParseOutcome.Accepted(samples) => assert(samples.isEmpty)
  }

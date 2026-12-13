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

  test("acceptsValidPrometheus004SyntaxVariants") {
    val body =
      "\r\n" +
        "  \t # indented comment\r\n" +
        "  \t  \r\n" +
        "up 1\r\n" +
        "job:http_requests:rate5m{} .5\r\n" +
        "other_metric{  \t } 5.\r\n" +
        "mijia_temperature_celsius { name = \"living-room\" , mac = \"A4:C1:38:02:83:F4\" , }\t2.34e+1  \t\r\n" +
        "mijia_humidity_percent{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\",} 467E-1\n" +
        "mijia_rssi_dbm{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"} -.7e2\n" +
        "mijia_battery_percent{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"} +87"
    val samples = acceptedSamples(body)
    assert(
      samples == Vector(
        GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:02:83:F4", 23.4),
        GaugeSample("mijia_humidity_percent", "living-room", "A4:C1:38:02:83:F4", 46.7),
        GaugeSample("mijia_rssi_dbm", "living-room", "A4:C1:38:02:83:F4", -70.0),
        GaugeSample("mijia_battery_percent", "living-room", "A4:C1:38:02:83:F4", 87.0),
      )
    )
  }

  test("rejectsInvalidMetricAndLabelNames") {
    val invalidLines = Vector(
      "0metric 1\n",
      "témperature 1\n",
      "metric١ 1\n",
      "other_metric{0a=\"1\"} 1\n",
      "other_metric{a:b=\"1\"} 1\n",
      "other_metric{nâme=\"1\"} 1\n",
      "other_metric{a١=\"1\"} 1\n",
    )
    invalidLines.foreach { body =>
      assert(parser.parse(body) == ParseOutcome.Rejected)
    }
  }

  test("rejectsMissingAsciiWhitespaceDelimiters") {
    val invalidLines = Vector(
      "other_metric-1\n",
      "other_metric.5\n",
      "other_metric+1\n",
      "other_metric\u00A01\n",
      "mijia_temperature_celsius{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"}23.4\n",
      "mijia_temperature_celsius{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"}\u00A023.4\n",
      "\u0000\n",
      "other_metric 1\u0000\n",
      "\f# comment\n",
      "other_metric 1\r\r\n",
    )
    invalidLines.foreach { body =>
      assert(parser.parse(body) == ParseOutcome.Rejected)
    }
  }

  test("rejectsInvalidLabelCommasAndDuplicates") {
    val invalidLines = Vector(
      "other_metric{,} 1\n",
      "other_metric{,a=\"1\"} 1\n",
      "other_metric{a=\"1\",,b=\"2\"} 1\n",
      "other_metric{a=\"1\",,} 1\n",
      "mijia_temperature_celsius{name=\"living-room\" mac=\"A4:C1:38:02:83:F4\"} 23.4\n",
      "mijia_temperature_celsius{name=\"living-room\"mac=\"A4:C1:38:02:83:F4\"} 23.4\n",
      "mijia_temperature_celsius{name=\"a\",name=\"b\",mac=\"A4:C1:38:02:83:F4\"} 23.4\n",
      "other_metric{a=\"1\",b=\"2\",a=\"1\"} 1\n",
    )
    invalidLines.foreach { body =>
      assert(parser.parse(body) == ParseOutcome.Rejected)
    }
  }

  test("rejectsNulAndBackslashInQuotedLabelValues") {
    val invalidLines = Vector(
      "mijia_temperature_celsius{name=\"living\u0000room\",mac=\"A4:C1:38:02:83:F4\"} 23.4\n",
      "other_metric{a=\"\u0000\"} 1\n",
      "mijia_temperature_celsius{name=\"living\\nroom\",mac=\"A4:C1:38:02:83:F4\"} 23.4\n",
      "mijia_temperature_celsius{name=\"li\\\"ving\",mac=\"A4:C1:38:02:83:F4\"} 23.4\n",
      "other_metric{a=\"a\\\\b\"} 1\n",
      "mijia_temperature_celsius{name=\"living\rroom\",mac=\"A4:C1:38:02:83:F4\"} 23.4\n",
      "mijia_temperature_celsius{name=\"living-room\",mac=\"A4:C1:38\r:02:83:F4\"} 23.4\r\n",
      "mijia_temperature_celsius{name=\"\r\",mac=\"A4:C1:38:02:83:F4\"} 23.4",
      "other_metric{a=\"a\rb\"} 1\r\n",
    )
    invalidLines.foreach { body =>
      assert(parser.parse(body) == ParseOutcome.Rejected)
    }
  }

  test("rejectsNonStrictOrNonFiniteNumericTokens") {
    val invalidValues = Vector(
      "23.4d",
      "23.4D",
      "23.4f",
      "23.4F",
      "0x1.0p0",
      "0X1.0P0",
      "NaN",
      "Inf",
      "+Inf",
      "-Inf",
      "Infinity",
      "1e309",
      "-1e400",
      ".",
      "+",
      "-",
      "1e",
      "1e+",
      "1_000",
      "23.4 1700000000",
    )
    invalidValues.foreach { rawValue =>
      val body = s"mijia_temperature_celsius{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"} $rawValue\n"
      assert(parser.parse(body) == ParseOutcome.Rejected)
    }
  }

  test("parsesManyLabelsWithoutStackOverflow") {
    val extraLabels = (1 to 3000).map(i => s"k$i=\"v$i\"").mkString(",")
    val body = s"mijia_temperature_celsius{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\",$extraLabels} 23.4\n"
    val samples = acceptedSamples(body)
    assert(samples == Vector(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:02:83:F4", 23.4)))
  }

  test("parsesManyLinesWithoutStackOverflowAndRejectsTrailingInvalidLine") {
    val lineCount = 5000
    val prefix = (1 to lineCount)
      .map { idx =>
        if idx % 3 == 0 then s"# comment $idx"
        else if idx % 3 == 1 then s"other_metric $idx"
        else s"""mijia_temperature_celsius{name="living-room",mac="A4:C1:38:02:83:F4"} $idx"""
      }
      .mkString("\n")
    val samples = acceptedSamples(prefix)
    val expectedCount = (1 to lineCount).count(_ % 3 == 2)
    assert(samples.length == expectedCount)
    assert(samples.head.value == 2.0)
    assert(samples.last.value == 5000.0)
    assert(parser.parse(prefix + "\ninvalid line") == ParseOutcome.Rejected)
  }

  test("enforcesRequiredLabelsAndDisplayNameAndMacLengthBounds") {
    val maxName = "n" * 128
    val tooLongName = "n" * 129
    val maxMac = "m" * 64
    val tooLongMac = "m" * 65

    val atBound = s"""mijia_temperature_celsius{name="$maxName",mac="$maxMac"} 21.5\n"""
    assert(
      acceptedSamples(atBound) ==
        Vector(GaugeSample("mijia_temperature_celsius", maxName, maxMac, 21.5))
    )

    val rejected = Vector(
      """mijia_temperature_celsius{mac="A4:C1:38:02:83:F4"} 21.5""" + "\n",
      """mijia_temperature_celsius{name="living-room"} 21.5""" + "\n",
      """mijia_temperature_celsius 21.5""" + "\n",
      """mijia_temperature_celsius{name="",mac="A4:C1:38:02:83:F4"} 21.5""" + "\n",
      """mijia_temperature_celsius{name="living-room",mac=""} 21.5""" + "\n",
      s"""mijia_temperature_celsius{name="$tooLongName",mac="A4:C1:38:02:83:F4"} 21.5\n""",
      s"""mijia_temperature_celsius{name="living-room",mac="$tooLongMac"} 21.5\n""",
      """mijia_temperature_celsius{name="living-room",mac="A4:C1:38:02:83:F4" 21.5""" + "\n",
      """mijia_temperature_celsius{name="living-room",mac="A4:C1:38:02:83:F4} 21.5""" + "\n",
    )
    rejected.foreach { body =>
      assert(parser.parse(body) == ParseOutcome.Rejected)
    }

    // Unknown metrics skip required-label and bound checks as long as Prometheus syntax is valid.
    val unknownWithLongLabel = s"""other_metric{name="$tooLongName",mac="$tooLongMac"} 1\n"""
    assert(parser.parse(unknownWithLongLabel) == ParseOutcome.Accepted(Vector.empty))
  }

  test("rejectsMalformedLabelDelimitersAndTruncatedLabelSyntax") {
    val invalidLines = Vector(
      "other_metric{",
      "other_metric{name",
      "other_metric{name=",
      "other_metric{name=\"a\"",
      "other_metric{name=\"a\",",
      "other_metric{name \"a\"} 1\n",
      "other_metric{name=a} 1\n",
      "mijia_temperature_celsius{} 21.5\n",
    )
    invalidLines.foreach { body =>
      assert(parser.parse(body) == ParseOutcome.Rejected)
    }
  }

  private def acceptedSamples(body: String): Vector[GaugeSample] =
    parser.parse(body) match
      case ParseOutcome.Accepted(samples) => samples
      case other                          => throw AssertionError(s"Expected Accepted, got $other.")

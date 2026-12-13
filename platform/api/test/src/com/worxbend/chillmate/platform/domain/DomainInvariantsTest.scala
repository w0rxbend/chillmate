package com.worxbend.chillmate.platform.domain

import java.nio.charset.StandardCharsets
import java.time.Instant
import wvlet.uni.test.UniTest

class DomainInvariantsTest extends UniTest:
  private val Now = Instant.parse("2026-12-13T10:00:00Z")

  private def utf8(text: String): Array[Byte] = text.getBytes(StandardCharsets.UTF_8)

  test("RequestFingerprint uses value-based Array[Byte] equality and hashCode with matches delegating to equals") {
    val a = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("digest-1"))
    val b = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("digest-1"))
    val diffBytes = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("digest-2"))
    val diffQuery = RequestFingerprint("POST", "/v1/hubs", "hub_id=attic", utf8("digest-1"))

    assert(a.bodySha256 ne b.bodySha256)
    assert(a == b)
    assert(a.hashCode == b.hashCode)
    assert(a.matches(b))
    assert(a != diffBytes)
    assert(!a.matches(diffBytes))
    assert(a != diffQuery)
    assert(!a.matches(diffQuery))
    assert(!a.equals("not-a-fingerprint"))

    val _ = intercept[IllegalArgumentException](RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", null))
  }

  test("IdempotencyWrite and IdempotencyClaim.Replay use value-based Array[Byte] equality and hashCode") {
    val w1 = IdempotencyWrite("key-1", 201, Some("application/json"), utf8("""{"ok":true}"""))
    val w2 = IdempotencyWrite("key-1", 201, Some("application/json"), utf8("""{"ok":true}"""))
    val wDiff = IdempotencyWrite("key-1", 201, Some("application/json"), utf8("""{"ok":false}"""))

    assert(w1.body ne w2.body)
    assert(w1 == w2)
    assert(w1.hashCode == w2.hashCode)
    assert(w1 != wDiff)
    assert(!w1.equals("other"))

    val r1 = IdempotencyClaim.Replay(201, Some("application/json"), utf8("""{"ok":true}"""))
    val r2 = IdempotencyClaim.Replay(201, Some("application/json"), utf8("""{"ok":true}"""))
    val rDiff = IdempotencyClaim.Replay(201, Some("application/json"), utf8("""{"ok":false}"""))

    assert(r1.body ne r2.body)
    assert(r1 == r2)
    assert(r1.hashCode == r2.hashCode)
    assert(r1 != rDiff)
    assert(r1 != IdempotencyClaim.InFlight)

    val _ = intercept[IllegalArgumentException](IdempotencyWrite("key-1", 201, Some("application/json"), null))
    val _ = intercept[IllegalArgumentException](IdempotencyClaim.Replay(201, Some("application/json"), null))
  }

  test("StoredKey enforces completion invariants, supports value equality, and validates via fromRow") {
    val fp1 = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("abc"))
    val fp2 = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("abc"))

    val inFlight1 = StoredKey.inFlight(fp1)
    val inFlight2 = StoredKey(fp2, None, None, None)
    assert(inFlight1.isInFlight)
    assert(inFlight1.state == StoredKey.State.InFlight)
    assert(inFlight1.claimFor(fp2) == IdempotencyClaim.InFlight)
    assert(inFlight1 == inFlight2)
    assert(inFlight1.hashCode == inFlight2.hashCode)
    assert(StoredKey.fromRow(fp1, None, None, None) == Some(inFlight1))

    val write = IdempotencyWrite("key-1", 201, Some("application/json"), utf8("body"))
    val done1 = inFlight1.completed(write)
    val done2 = StoredKey(fp2, Some(201), Some("application/json"), Some(utf8("body")))
    val doneDiffBody = StoredKey(fp1, Some(201), Some("application/json"), Some(utf8("other")))
    val fpDiffDigest = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("xyz"))
    assert(!done1.isInFlight)
    assert(done1.state == StoredKey.State.Completed(201, Some("application/json"), utf8("body")))
    assert(done1.state.hashCode == done2.state.hashCode)
    assert(done1.claimFor(fp2) == IdempotencyClaim.Replay(201, Some("application/json"), utf8("body")))
    assert(done1.claimFor(fp1.copy(rawQuery = "hub_id=other")) == IdempotencyClaim.Mismatch)
    assert(done1.claimFor(fpDiffDigest) == IdempotencyClaim.Mismatch)
    val jsonContentType = Some("application/json")
    val _ = intercept[IllegalArgumentException](StoredKey.State.Completed(201, jsonContentType, null))
    assert(done1 == done2)
    assert(done1.hashCode == done2.hashCode)
    assert(done1 != doneDiffBody)
    assert(done1 != inFlight1)
    assert(StoredKey.fromRow(fp1, Some(201), Some("application/json"), Some(utf8("body"))) == Some(done1))

    // Completed response without contentType is valid.
    val noContentType = StoredKey(fp1, Some(204), None, Some(Array.emptyByteArray))
    assert(!noContentType.isInFlight)
    assert(StoredKey.fromRow(fp1, Some(204), None, Some(Array.emptyByteArray)) == Some(noContentType))

    // Half-populated and null-body states are rejected both by constructor and by fromRow.
    val invalidRows = Vector[(Option[Int], Option[String], Option[Array[Byte]])](
      (Some(201), None, None),
      (Some(201), Some("application/json"), None),
      (None, None, Some(utf8("body"))),
      (None, Some("application/json"), Some(utf8("body"))),
      (None, Some("application/json"), None),
      (None, None, null),
      (Some(201), Some("application/json"), null),
      (Some(201), Some("application/json"), Some(null)),
      (Some(201), None, Some(null)),
    )
    invalidRows.foreach { (status, contentType, body) =>
      assert(StoredKey.fromRow(fp1, status, contentType, body).isEmpty)
      val _ = intercept[IllegalArgumentException](StoredKey(fp1, status, contentType, body))
    }
  }

  test("HubId, SensorId, and ResourceId trusted/fromToken factories enforce IdPattern and SensorId.fromHub converts safely") {
    val hub = HubId.trusted("living-room")
    assert(hub.value == "living-room")
    assert(SensorId.fromHub(hub) == SensorId.trusted("living-room"))
    assert(SensorId.fromToken("0123456789abcdef0123") == SensorId.trusted("s0123456789abcdef0123"))
    assert(ResourceId.trusted("0123456789abcdefghij").value == "0123456789abcdefghij")

    Vector("", "ab", "UPPER", "1starts-digit", "ends-dash-", "bad_char").foreach { bad =>
      intercept[IllegalArgumentException](HubId.trusted(bad))
    }
    Vector("", "ab", "UPPER", "s12", "s0123456789ABCDEF0123", "bad_char").foreach { bad =>
      intercept[IllegalArgumentException](SensorId.trusted(bad))
    }
    Vector("", "1", "abc", "living-room", "0123456789ABCDEF0123", "not-valid-token!").foreach { bad =>
      val _ = intercept[IllegalArgumentException](SensorId.fromToken(bad))
    }
    Vector("", "short", "0123456789ABCDEFGHIJ", "0123456789abcdefghijk").foreach { bad =>
      intercept[IllegalArgumentException](ResourceId.trusted(bad))
    }
  }

  test("SampleWindow rejects inverted ranges and SampleQuery requires positive limit") {
    val earlier = Now
    val later = Now.plusSeconds(60)
    assert(SampleWindow(None, None, None).start.isEmpty)
    assert(SampleWindow(None, Some(earlier), None).start.contains(earlier))
    assert(SampleWindow(None, None, Some(later)).end.contains(later))
    assert(SampleWindow(None, Some(earlier), Some(earlier)).start.contains(earlier))
    assert(SampleWindow(None, Some(earlier), Some(later)).end.contains(later))
    val _ = intercept[IllegalArgumentException](SampleWindow(None, Some(later), Some(earlier)))

    val hub = HubId.trusted("hall")
    val sensor = SensorId.fromHub(hub)
    val window = SampleWindow(None, None, None)
    assert(SampleQuery(hub, sensor, window, None, 1).limit == 1)
    val _ = intercept[IllegalArgumentException](SampleQuery(hub, sensor, window, None, 0))
    val _ = intercept[IllegalArgumentException](SampleQuery(hub, sensor, window, None, -5))
  }

  test("ScrapeTimes enforces finished not before started") {
    val earlier = Now
    val later = Now.plusSeconds(5)
    assert(ScrapeTimes(earlier, earlier, earlier).finished == earlier)
    assert(ScrapeTimes(earlier, later, later).finished == later)
    val _ = intercept[IllegalArgumentException](ScrapeTimes(later, earlier, earlier))
  }

  test("IdPattern and id factories safely reject null inputs without throwing NullPointerException") {
    assert(!IdPattern.isHub(null))
    assert(!IdPattern.isResource(null))
    assert(!IdPattern.isSensorToken(null))
    assert(!IdPattern.isSensor(null))
    assert(!IdPattern.isPageToken(null))
    assert(!IdPattern.isRequestId(null))
    assert(!IdPattern.isIdempotencyKey(null))

    assert(HubId.from(null).isEmpty)
    assert(SensorId.from(null).isEmpty)
    assert(ResourceId.from(null).isEmpty)

    val _ = intercept[IllegalArgumentException](HubId.trusted(null))
    val _ = intercept[IllegalArgumentException](SensorId.trusted(null))
    val _ = intercept[IllegalArgumentException](SensorId.fromToken(null))
    val _ = intercept[IllegalArgumentException](ResourceId.trusted(null))
  }

  test("StoredKey constructor, inFlight, State.Completed, and fromRow reject null fields") {
    val fp = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("abc"))
    val body = Some(utf8("body"))
    val nullCases = Vector[(RequestFingerprint, Option[Int], Option[String], Option[Array[Byte]])](
      (null, None, None, None),
      (fp, null, None, None),
      (fp, None, null, None),
      (fp, Some(201), null, body),
      (fp, Some(201), Some(null), body),
    )
    nullCases.foreach { (fingerprint, status, contentType, payload) =>
      assert(StoredKey.fromRow(fingerprint, status, contentType, payload).isEmpty)
      val _ = intercept[IllegalArgumentException](StoredKey(fingerprint, status, contentType, payload))
    }

    val _ = intercept[IllegalArgumentException](StoredKey.inFlight(null))
    val _ = intercept[IllegalArgumentException](StoredKey.State.Completed(201, null, utf8("body")))
    val _ = intercept[IllegalArgumentException](StoredKey.State.Completed(201, Some(null), utf8("body")))
  }

  test("GaugeSample and SampleRecord enforce finite Double values") {
    val hub = HubId.trusted("hall")
    val sensor = SensorId.fromHub(hub)
    val sampleId = ResourceId.trusted("0123456789abcdefghij")
    val scrapeId = ResourceId.trusted("0123456789abcdefghi0")

    assert(GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", -0.0).value == 0.0)
    assert(SampleRecord(hub, sensor, sampleId, "mijia_temperature_celsius", 21.5, Now, scrapeId).value == 21.5)

    Vector(Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity).foreach { nonFinite =>
      val _ = intercept[IllegalArgumentException](
        GaugeSample("mijia_temperature_celsius", "living-room", "A4:C1:38:00:00:01", nonFinite)
      )
      val _ = intercept[IllegalArgumentException](
        SampleRecord(hub, sensor, sampleId, "mijia_temperature_celsius", nonFinite, Now, scrapeId)
      )
    }
  }

  test("ScrapeRecord enforces timestamp ordering and non-null timestamps") {
    val hub = HubId.trusted("hall")
    val scrapeId = ResourceId.trusted("0123456789abcdefghij")
    val url = "http://127.0.0.1/metrics"
    val earlier = Now
    val later = Now.plusSeconds(5)

    assert(ScrapeRecord(hub, scrapeId, earlier, earlier, url, ScrapeOutcome.Succeeded(1, 1)).finishedAt == earlier)
    assert(ScrapeRecord(hub, scrapeId, earlier, later, url, ScrapeOutcome.Succeeded(1, 1)).finishedAt == later)

    val _ = intercept[IllegalArgumentException](
      ScrapeRecord(hub, scrapeId, later, earlier, url, ScrapeOutcome.Succeeded(1, 1))
    )
    val _ = intercept[IllegalArgumentException](
      ScrapeRecord(hub, scrapeId, null, later, url, ScrapeOutcome.Succeeded(1, 1))
    )
    val _ = intercept[IllegalArgumentException](
      ScrapeRecord(hub, scrapeId, earlier, null, url, ScrapeOutcome.Succeeded(1, 1))
    )
  }

  test("HubRecord, ScrapeCommit, and ScrapeRecord validate MetricsUrl without leaking raw URL in error messages") {
    val hub = HubId.trusted("hall")
    val scrapeId = ResourceId.trusted("0123456789abcdefghij")
    val times = ScrapeTimes(Now, Now, Now)
    val outcome = ScrapeOutcome.Succeeded(0, 0)
    val invalidUrls = Vector[String](
      null,
      "",
      "https://127.0.0.1/metrics",
      "http://127.0.0.1/other",
      "http://user:topsecret@127.0.0.1/metrics",
    )

    invalidUrls.foreach { badUrl =>
      val hubErr = intercept[IllegalArgumentException](HubRecord(hub, badUrl, Now, Now))
      assert(hubErr.getMessage.contains("Invalid MetricsUrl."))
      assert(!hubErr.getMessage.contains("topsecret"))

      val commitErr = intercept[IllegalArgumentException](ScrapeCommit(hub, scrapeId, times, badUrl, Right(Vector.empty)))
      assert(commitErr.getMessage.contains("Invalid MetricsUrl."))
      assert(!commitErr.getMessage.contains("topsecret"))

      val scrapeErr = intercept[IllegalArgumentException](ScrapeRecord(hub, scrapeId, Now, Now, badUrl, outcome))
      assert(scrapeErr.getMessage.contains("Invalid MetricsUrl."))
      assert(!scrapeErr.getMessage.contains("topsecret"))
    }
  }

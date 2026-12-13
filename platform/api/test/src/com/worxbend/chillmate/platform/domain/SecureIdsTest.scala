package com.worxbend.chillmate.platform.domain

import com.worxbend.chillmate.platform.config.AppConfig
import com.worxbend.chillmate.platform.config.ConfigError
import com.worxbend.chillmate.platform.http.FieldError
import com.worxbend.chillmate.platform.http.ProblemKind

import java.nio.charset.StandardCharsets
import wvlet.uni.test.UniTest

class SecureIdsTest extends UniTest:
  private val Samples = 64

  test("SecureIds produces pattern-conformant, non-colliding identifiers") {
    val ids = new SecureIds

    val resources = (1 to Samples).map(_ => ids.resourceId()).toVector
    assert(resources.forall(id => id.value.length == IdSource.ResourceIdChars && IdPattern.isResource(id.value)))
    assert(resources.distinct.size == Samples)

    val sensorTokens = (1 to Samples).map(_ => ids.sensorToken()).toVector
    assert(sensorTokens.forall(tok => tok.length == IdSource.SensorTokenBytes * 2 && tok.forall(isLowerHex)))
    assert(sensorTokens.forall(tok => IdPattern.isSensor(SensorId.fromToken(tok).value)))
    assert(sensorTokens.distinct.size == Samples)

    val pageTokens = (1 to Samples).map(_ => ids.pageToken()).toVector
    // 32 random bytes encoded in unpadded base64url is always 43 characters.
    assert(pageTokens.forall(tok => tok.length == 43 && !tok.contains('=') && IdPattern.isPageToken(tok)))
    assert(pageTokens.distinct.size == Samples)

    val requestIds = (1 to Samples).map(_ => ids.requestId()).toVector
    assert(requestIds.forall(id => id.length == IdSource.RequestIdBytes * 2 && id.forall(isLowerHex) && IdPattern.isRequestId(id)))
    assert(requestIds.distinct.size == Samples)

    assert(IdSource.hex(Array[Byte](0x00, 0x0f, 0x10, 0xff.toByte)) == "000f10ff")
    assert(IdSource.hex(Array.emptyByteArray) == "")
  }

  test("IdPattern enforces exact minimum and maximum boundaries for every identifier kind") {
    // Hub IDs: 4..63 chars, starts with lowercase letter, ends with lowercase alphanumeric.
    val minHub = "a000"
    val minHubWithDashes = "a--0"
    val maxHub = "a" + ("b" * 61) + "9"
    assert(maxHub.length == 63)
    assert(IdPattern.isHub(minHub))
    assert(IdPattern.isHub(minHubWithDashes))
    assert(IdPattern.isHub(maxHub))
    Vector(
      "",
      "a00",
      "a" + ("b" * 62) + "9",
      "0abc",
      "-abc",
      "abc-",
      "Abcd",
      "ab_cd",
    ).foreach(bad => assert(!IdPattern.isHub(bad)))

    // Resource IDs: exactly 20 lowercase alphanumeric chars.
    assert(IdPattern.isResource("0123456789abcdefghij"))
    Vector(
      "",
      "0123456789abcdefghi",
      "0123456789abcdefghijk",
      "0123456789ABCDEFGHIJ",
      "0123456789abcdefghi-",
    ).foreach(bad => assert(!IdPattern.isResource(bad)))

    // Sensor IDs: valid hub ID or 's' + 20 lowercase hex chars; SensorId.fromToken enforces exact 20-char hex token.
    assert(IdPattern.isSensor(minHub))
    assert(IdPattern.isSensor(maxHub))
    assert(IdPattern.isSensor("s0123456789abcdef0123"))
    Vector(
      "",
      "a00",
      "s12",
      "s" + ("a" * 63),
      "s0123456789ABCDEF0123",
      "0123456789abcdef01234",
      "bad_sensor",
      "ends-dash-",
    ).foreach(bad => assert(!IdPattern.isSensor(bad)))
    assert(SensorId.fromToken("0123456789abcdef0123").value == "s0123456789abcdef0123")
    Vector(
      "",
      "12",
      "a" * 63,
      "0123456789ABCDEF0123",
      "bad_token",
      "ends-dash-",
    ).foreach { badToken =>
      val _ = intercept[IllegalArgumentException](SensorId.fromToken(badToken))
    }

    // Page tokens: 1+ base64url chars [A-Za-z0-9_-].
    assert(IdPattern.isPageToken("a"))
    assert(IdPattern.isPageToken("AZaz09_-"))
    Vector("", "abc=", "abc+", "abc/", "abc def").foreach(bad => assert(!IdPattern.isPageToken(bad)))

    // Request IDs: 1..128 chars from [A-Za-z0-9._-].
    assert(IdPattern.isRequestId("a"))
    assert(IdPattern.isRequestId("A.b_0-9"))
    assert(IdPattern.isRequestId("r" * 128))
    Vector("", "r" * 129, "bad id", "bad/id", "bad:id").foreach(bad => assert(!IdPattern.isRequestId(bad)))

    // Idempotency keys: lowercase 8-4-4-4-12 UUID.
    assert(IdPattern.isIdempotencyKey("123e4567-e89b-12d3-a456-426614174000"))
    Vector(
      "",
      "123E4567-e89b-12d3-a456-426614174000",
      "123e4567-e89b-12d3-a456-42661417400",
      "123e4567-e89b-12d3-a456-4266141740000",
      "123e4567-e89b-12d3-a456-42661417400g",
      "123e4567e89b12d3a456426614174000",
    ).foreach(bad => assert(!IdPattern.isIdempotencyKey(bad)))
  }

  test("idempotency domain types implement structural Array[Byte] equality and hashCode") {
    def utf8(text: String): Array[Byte] = text.getBytes(StandardCharsets.UTF_8)

    val fpA = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("sha256-a"))
    val fpB = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("sha256-a"))
    val fpDiff = RequestFingerprint("POST", "/v1/hubs", "hub_id=hall", utf8("sha256-b"))
    assert(fpA.bodySha256 ne fpB.bodySha256)
    assert(fpA == fpB)
    assert(fpA.hashCode == fpB.hashCode)
    assert(fpA.matches(fpB))
    assert(fpA != fpDiff)
    assert(!fpA.matches(fpDiff))

    val writeA = IdempotencyWrite("key-1", 201, Some("application/json"), utf8("""{"name":"hubs/hall"}"""))
    val writeB = IdempotencyWrite("key-1", 201, Some("application/json"), utf8("""{"name":"hubs/hall"}"""))
    val writeDiff = IdempotencyWrite("key-1", 201, Some("application/json"), utf8("""{"name":"hubs/attic"}"""))
    assert(writeA.body ne writeB.body)
    assert(writeA == writeB)
    assert(writeA.hashCode == writeB.hashCode)
    assert(writeA != writeDiff)

    val storedA = StoredKey(fpA, Some(201), Some("application/json"), Some(utf8("""{"name":"hubs/hall"}""")))
    val storedB = StoredKey(fpB, Some(201), Some("application/json"), Some(utf8("""{"name":"hubs/hall"}""")))
    val storedDiff = StoredKey(fpA, Some(201), Some("application/json"), Some(utf8("""{"name":"hubs/attic"}""")))
    assert(storedA == storedB)
    assert(storedA.hashCode == storedB.hashCode)
    assert(storedA != storedDiff)
    assert(storedA.claimFor(fpB) == IdempotencyClaim.Replay(201, Some("application/json"), utf8("""{"name":"hubs/hall"}""")))
    assert(storedA.claimFor(fpDiff) == IdempotencyClaim.Mismatch)

    val replayA = IdempotencyClaim.Replay(201, Some("application/json"), utf8("""{"name":"hubs/hall"}"""))
    val replayB = IdempotencyClaim.Replay(201, Some("application/json"), utf8("""{"name":"hubs/hall"}"""))
    val replayDiff = IdempotencyClaim.Replay(201, Some("application/json"), utf8("""{"name":"hubs/attic"}"""))
    assert(replayA.body ne replayB.body)
    assert(replayA == replayB)
    assert(replayA.hashCode == replayB.hashCode)
    assert(replayA != replayDiff)
  }

  test("ScrapeOutcome, FieldError, and AppConfig.parse enforce domain boundary invariants") {
    assert(ScrapeOutcome.Succeeded(0, 0).sensorCount == 0)
    assert(ScrapeOutcome.upstreamStatus(100).upstreamStatus == Some(100))
    assert(ScrapeOutcome.upstreamStatus(599).upstreamStatus == Some(599))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Succeeded(-1, 0))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Succeeded(0, -1))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.upstreamStatus(99))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.upstreamStatus(200))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.upstreamStatus(600))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Failed(ScrapeFailure.UpstreamUnavailable, Some(503)))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Failed(ScrapeFailure.ExpositionInvalid, None))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Failed(ScrapeFailure.SensorConflict, Some(500)))

    assert(FieldError.forPointer("bad", "#/metrics_url", ProblemKind.InvalidArgument).code == "INVALID_ARGUMENT")
    assert(FieldError.forParameter("bad", "hub_id", ProblemKind.InvalidArgument).parameter == Some("hub_id"))
    val _ = intercept[IllegalArgumentException](FieldError("", Some("#/metrics_url"), None, "INVALID_ARGUMENT"))
    val _ = intercept[IllegalArgumentException](FieldError("bad", Some("#/metrics_url"), None, ""))
    val _ = intercept[IllegalArgumentException](FieldError("bad", None, None, "INVALID_ARGUMENT"))
    val _ = intercept[IllegalArgumentException](FieldError("bad", Some("#/metrics_url"), Some("hub_id"), "INVALID_ARGUMENT"))

    val base = Map("CHILLMATE_DB_PASSWORD" -> "secret")
    assert(AppConfig.parse(Map.empty) == Left(ConfigError.MissingRequired("CHILLMATE_DB_PASSWORD")))
    assert(AppConfig.parse(base + ("CHILLMATE_LISTEN_PORT" -> "-1")) == Left(ConfigError.OutOfRange("CHILLMATE_LISTEN_PORT", 0, 65535)))
    assert(AppConfig.parse(base + ("CHILLMATE_LISTEN_PORT" -> "65536")) == Left(ConfigError.OutOfRange("CHILLMATE_LISTEN_PORT", 0, 65535)))
    assert(AppConfig.parse(base + ("CHILLMATE_DB_PORT" -> "0")) == Left(ConfigError.OutOfRange("CHILLMATE_DB_PORT", 1, 65535)))
    assert(AppConfig.parse(base + ("CHILLMATE_DB_PORT" -> "not-an-int")) == Left(ConfigError.InvalidInteger("CHILLMATE_DB_PORT")))
    assert(AppConfig.parse(base + ("CHILLMATE_LISTEN_PORT" -> "0")).map(_.server.listenPort) == Right(0))
    assert(AppConfig.parse(base + ("CHILLMATE_DB_PORT" -> "65535")).map(_.database.port) == Right(65535))
  }

  private def isLowerHex(ch: Char): Boolean =
    (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f')

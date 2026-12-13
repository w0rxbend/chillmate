package com.worxbend.chillmate.platform.domain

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
    val allBytes = (0 until 256).map(_.toByte).toArray
    val expectedAllHex = (0 until 256).map(value => f"$value%02x").mkString
    assert(IdSource.hex(allBytes) == expectedAllHex)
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
    assert(IdPattern.isSensorToken("s0123456789abcdef0123"))
    Vector(minHub, maxHub, "sabc", "sliving-room", "s0123456789abcdef012", "s0123456789abcdef01234", "s0123456789ABCDEF0123").foreach {
      nonToken => assert(!IdPattern.isSensorToken(nonToken))
    }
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
      "abc",
      "living-room",
      "a" * 63,
      "0123456789ABCDEF0123",
      "bad_token",
      "ends-dash-",
    ).foreach { badToken =>
      val _ = intercept[IllegalArgumentException](SensorId.fromToken(badToken))
    }

    // Page tokens: 1..MaxPageTokenLength base64url chars [A-Za-z0-9_-].
    val maxPageToken = "a" * IdPattern.MaxPageTokenLength
    val tooLongPageToken = "a" * (IdPattern.MaxPageTokenLength + 1)
    assert(IdPattern.MaxPageTokenLength == 2048)
    assert(IdPattern.isPageToken("a"))
    assert(IdPattern.isPageToken("AZaz09_-"))
    assert(IdPattern.isPageToken(maxPageToken))
    Vector("", tooLongPageToken, "abc=", "abc+", "abc/", "abc def").foreach(bad => assert(!IdPattern.isPageToken(bad)))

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

  private def isLowerHex(ch: Char): Boolean =
    (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f')

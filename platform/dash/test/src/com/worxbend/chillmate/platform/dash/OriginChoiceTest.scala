package com.worxbend.chillmate.platform.dash

import wvlet.uni.test.UniTest

class OriginChoiceTest extends UniTest:
  test("no argument picks the default origin") {
    assert(OriginChoice.pick(Array.empty) == "http://127.0.0.1:8080")
    assert(OriginChoice.withDefault(Array.empty).toVector == Vector("http://127.0.0.1:8080"))
  }

  test("given arguments are kept") {
    assert(OriginChoice.withDefault(Array("http://10.0.0.2:8080")).toVector == Vector("http://10.0.0.2:8080"))
  }

  test("a trailing slash is dropped") {
    assert(OriginChoice.parse("http://10.0.0.2:8080/").map(_.value) == Right("http://10.0.0.2:8080"))
  }

  test("an origin with user info is refused") {
    assert(OriginChoice.parse("http://user:secret@127.0.0.1:8080") == Left(DashFailure.BadOrigin))
  }

  test("pick returns the first argument when present") {
    assert(OriginChoice.pick(Array("http://10.0.0.2:8080", "ignored")) == "http://10.0.0.2:8080")
  }

  test("multiple trailing slashes are dropped and valid http/https origins pass") {
    assert(OriginChoice.parse("http://10.0.0.2:8080///").map(_.value) == Right("http://10.0.0.2:8080"))
    assert(OriginChoice.parse("https://platform.example.com").map(_.value) == Right("https://platform.example.com"))
    assert(OriginChoice.parse("https://platform.example.com////").map(_.value) == Right("https://platform.example.com"))
    assert(
      OriginChoice.parse("https://platform.example.com:8443/").map(_.value) == Right("https://platform.example.com:8443")
    )
    assert(OriginChoice.parse("https://[::1]:8443///").map(_.value) == Right("https://[::1]:8443"))
    assert(OriginChoice.parse("http://[::1]:8080/").map(_.value) == Right("http://[::1]:8080"))
    assert(OriginChoice.parse("http://127.0.0.1:1").map(_.value) == Right("http://127.0.0.1:1"))
    assert(OriginChoice.parse("http://127.0.0.1:65535").map(_.value) == Right("http://127.0.0.1:65535"))
    assert(OriginChoice.parse("  https://example.com/  ").map(_.value) == Right("https://example.com"))
  }

  test("malformed origins are refused") {
    val bad = Vector(
      null,
      "",
      "   ",
      "http://",
      "https://",
      "http:///",
      "http://////",
      "http://:8080",
      "http:127.0.0.1:8080",
      "HTTP://127.0.0.1:8080",
      "ftp://127.0.0.1:8080",
      "http://127.0.0.1:",
      "http://[::1]:",
      "http://127.0.0.1:0",
      "http://127.0.0.1:-1",
      "http://127.0.0.1:65536",
      "http://127.0.0.1:99999999999",
      "http://127.0.0.1:abc",
      "http://127.0.0.1:80:80",
      "http://[::1",
      "http://::1]",
      "http://[]",
      "http://[not-ipv6]:8080",
      "http://[::1]extra:8080",
      "http://[::1]:0",
      "http://[::1]:65536",
      "http://[::1]:abc",
      "http://127.0.0.1:8080/v1",
      "http://127.0.0.1:8080/v1/",
      "http://127.0.0.1:8080/a/b",
      "https://example.com/path/",
      "http://127.0.0.1:8080?x=1",
      "http://127.0.0.1:8080?",
      "http://127.0.0.1:8080#frag",
      "http://127.0.0.1:8080#",
      "http://@127.0.0.1:8080",
      "https://user@example.com",
      "http://:pass@127.0.0.1:8080",
      "http://127.0.0.1 :8080",
      "http://127.0.0.1:8080\n",
      "http://127.0.0.1:8080\u0000",
      "http://bad_host:8080",
      "http://-bad.example.com",
      "http://bad-.example.com",
      "http://a.-bad.example.com",
      "http://a.bad-.example.com",
      "http://a..b.example.com",
      "http://example.com.",
      "http://m\u00fcnchen.de",
      "http://host\u0661.example.com",
      "http://" + ("a" * 64) + ".com",
      "http://" + ("a" * 63 + ".") * 3 + ("a" * 62),
      "http://" + ("a" * 60 + ".") * 5 + "com",
      "http://01.2.3.4:8080",
      "http://127.0.0.01:8080",
      "http://127.00.0.1:8080",
      "http://256.0.0.1:8080",
      "http://127.0.0.256:8080",
      "http://127.1:8080",
      "http://127.0.1:8080",
      "http://1.2.3.4.5:8080",
      "http://127.0.0.1.:8080",
      "http://127..0.1:8080",
      "http://\u0661\u0662\u0667.0.0.1:8080",
      "http://[fe80::1%25eth0]:8080",
      "http://[fe80::1%eth0]:8080",
      "http://[fe80::1%251]:8080",
      "http://[2001:db8::\u0661]:8080",
      "http://127.0.0.1:\u0668\u0660",
      "http://127.0.0.1:+80",
      "http://example.com" + ("/" * (Origin.MaxLength - "http://example.com".length + 1)),
      " " + "http://example.com" + ("/" * (Origin.MaxLength - "http://example.com".length))
    )
    bad.foreach { raw =>
      assert(OriginChoice.parse(raw) == Left(DashFailure.BadOrigin))
    }
  }

  test("accepts valid IPv4, IPv6, DNS, and boundary-length origins") {
    assert(OriginChoice.parse("http://localhost:8080").map(_.value) == Right("http://localhost:8080"))
    assert(OriginChoice.parse("http://a").map(_.value) == Right("http://a"))
    assert(OriginChoice.parse("http://0.0.0.0:8080").map(_.value) == Right("http://0.0.0.0:8080"))
    assert(OriginChoice.parse("http://255.255.255.255:8080").map(_.value) == Right("http://255.255.255.255:8080"))
    val label63 = "a" * 63
    assert(OriginChoice.parse(s"http://$label63.com").map(_.value) == Right(s"http://$label63.com"))
    val dns253 = (label63 + ".") * 3 + ("a" * 61)
    assert(dns253.length == 253)
    assert(OriginChoice.parse(s"http://$dns253").map(_.value) == Right(s"http://$dns253"))
    assert(OriginChoice.parse("http://[::1]").map(_.value) == Right("http://[::1]"))
    assert(OriginChoice.parse("https://[2001:db8::1]:8443/").map(_.value) == Right("https://[2001:db8::1]:8443"))
    assert(OriginChoice.parse("http://[::ffff:192.0.2.1]:8080/").map(_.value) == Right("http://[::ffff:192.0.2.1]:8080"))
    val exactMax = "http://example.com" + ("/" * (Origin.MaxLength - "http://example.com".length))
    assert(exactMax.length == Origin.MaxLength)
    assert(OriginChoice.parse(exactMax).map(_.value) == Right("http://example.com"))
  }

  test("validates embedded IPv4 octets in IPv4-mapped IPv6 literals") {
    assert(OriginChoice.parse("http://[::ffff:192.0.2.1]").map(_.value) == Right("http://[::ffff:192.0.2.1]"))
    assert(OriginChoice.parse("https://[::ffff:192.0.2.1]:8443/").map(_.value) == Right("https://[::ffff:192.0.2.1]:8443"))

    val rejected = Vector(
      "http://[::ffff:0177.0.0.1]",
      "http://[::ffff:0177.0.0.1]:8080",
      "http://[::ffff:127.00.0.1]",
      "http://[::ffff:127.0.0.01]",
      "http://[0:0:0:0:0:ffff:01.2.3.4]",
    )
    rejected.foreach { raw =>
      assert(OriginChoice.parse(raw) == Left(DashFailure.BadOrigin))
    }
  }

  test("Origin provides Ordering[Origin] for deterministic sorting") {
    val first = Origin.parse("http://127.0.0.1:8080").getOrElse(fail("Expected valid origin."))
    val second = Origin.parse("http://127.0.0.2:8080").getOrElse(fail("Expected valid origin."))
    val third = Origin.parse("https://example.com").getOrElse(fail("Expected valid origin."))
    assert(summon[Ordering[Origin]].compare(first, second) < 0)
    assert(summon[Ordering[Origin]].compare(second, third) < 0)
    assert(Vector(third, first, second).sorted == Vector(first, second, third))
  }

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
      "http://127.0.0.1:8080\u0000"
    )
    bad.foreach { raw =>
      assert(OriginChoice.parse(raw) == Left(DashFailure.BadOrigin))
    }
  }

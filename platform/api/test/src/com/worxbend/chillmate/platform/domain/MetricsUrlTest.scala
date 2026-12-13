package com.worxbend.chillmate.platform.domain

import wvlet.uni.test.UniTest

class MetricsUrlTest extends UniTest:
  test("accepts valid http metrics URLs with IPv4, DNS, and IPv6 hosts") {
    val valid = Seq(
      "http://127.0.0.1/metrics",
      "http://0.0.0.0:8080/metrics",
      "http://255.255.255.255:65535/metrics",
      "http://hub-1.local/metrics",
      "http://hub-1.local:80/metrics",
      "http://[::1]/metrics",
      "http://[::1]:8080/metrics",
      "http://[2001:db8::1]:9100/metrics",
    )
    valid.foreach(url => assert(MetricsUrl.accept(url) == Some(url)))
  }

  test("rejects URLs longer than 2048 characters") {
    val tooLong = "http://" + ("a" * MetricsUrl.MaxLength) + "/metrics"
    assert(tooLong.length > MetricsUrl.MaxLength)
    assert(MetricsUrl.accept(tooLong).isEmpty)
  }

  test("rejects empty trailing colon port suffixes") {
    assert(MetricsUrl.accept("http://127.0.0.1:/metrics").isEmpty)
    assert(MetricsUrl.accept("http://example.com:/metrics").isEmpty)
    assert(MetricsUrl.accept("http://[::1]:/metrics").isEmpty)
  }

  test("rejects non-ASCII digits in IPv4, IPv6, and port") {
    assert(MetricsUrl.accept("http://\u0661\u0662\u0667.\u0660.\u0660.\u0661/metrics").isEmpty)
    assert(MetricsUrl.accept("http://[::\u0661]/metrics").isEmpty)
    assert(MetricsUrl.accept("http://127.0.0.1:\u0668\u0660/metrics").isEmpty)
    assert(MetricsUrl.accept("http://[::1]:\u0668\u0660/metrics").isEmpty)
  }

  test("rejects IPv4 multi-digit leading zeros and overflowing octets without throwing") {
    assert(MetricsUrl.accept("http://01.2.3.4/metrics").isEmpty)
    assert(MetricsUrl.accept("http://127.00.0.1/metrics").isEmpty)
    assert(MetricsUrl.accept("http://127.0.0.00/metrics").isEmpty)
    assert(MetricsUrl.accept("http://256.0.0.1/metrics").isEmpty)
    assert(MetricsUrl.accept("http://1234.0.0.1/metrics").isEmpty)
    assert(MetricsUrl.accept("http://99999999999999999999.0.0.1/metrics").isEmpty)
  }

  test("rejects out-of-range ports") {
    assert(MetricsUrl.accept("http://127.0.0.1:0/metrics").isEmpty)
    assert(MetricsUrl.accept("http://127.0.0.1:65536/metrics").isEmpty)
    assert(MetricsUrl.accept("http://[::1]:0/metrics").isEmpty)
    assert(MetricsUrl.accept("http://[::1]:65536/metrics").isEmpty)
  }

  test("enforces 2048-char, DNS label/length, scheme, path, userinfo, query, fragment, and IPv6 bounds") {
    val label63 = "a" * 63
    val label64 = "a" * 64
    assert(MetricsUrl.accept(s"http://$label63.local/metrics").isDefined)
    assert(MetricsUrl.accept(s"http://$label64.local/metrics").isEmpty)

    // 63 + 1 + 63 + 1 + 63 + 1 + 61 = 253 chars (accepted); +1 = 254 chars (rejected).
    val host253 = s"$label63.$label63.$label63.${"b" * 61}"
    val host254 = s"$label63.$label63.$label63.${"b" * 62}"
    assert(host253.length == 253)
    assert(host254.length == 254)
    assert(MetricsUrl.accept(s"http://$host253/metrics") == Some(s"http://$host253/metrics"))
    assert(MetricsUrl.accept(s"http://$host254/metrics").isEmpty)

    // Exact 2048-char and 2049-char inputs return None without throwing.
    val prefix = "http://"
    val suffix = "/metrics"
    val len2048 = prefix + ("a" * (MetricsUrl.MaxLength - prefix.length - suffix.length)) + suffix
    val len2049 = prefix + ("a" * (MetricsUrl.MaxLength - prefix.length - suffix.length + 1)) + suffix
    assert(len2048.length == MetricsUrl.MaxLength)
    assert(len2049.length == MetricsUrl.MaxLength + 1)
    assert(MetricsUrl.accept(len2048).isEmpty)
    assert(MetricsUrl.accept(len2049).isEmpty)

    val rejected = Seq(
      "https://127.0.0.1/metrics",
      "http://user:pass@127.0.0.1/metrics",
      "http://127.0.0.1/metrics?a=1",
      "http://127.0.0.1/metrics#frag",
      "http://127.0.0.1/other",
      "http://127.0.0.1/metrics/",
      "http://[::1/metrics",
      "http://[]/metrics",
      "http://[gggg]/metrics",
      "http://[::1]extra/metrics",
    )
    rejected.foreach(url => assert(MetricsUrl.accept(url).isEmpty))
  }

  test("MetricsUrl.trusted validates inputs, redacts raw URLs, widens to String, and provides value and Ordering") {
    val trusted: MetricsUrl = MetricsUrl.trusted("http://127.0.0.1:8080/metrics")
    val asString: String = trusted
    assert(asString == "http://127.0.0.1:8080/metrics")
    assert(trusted.value == "http://127.0.0.1:8080/metrics")
    val acceptedAsString: Option[String] = MetricsUrl.accept(asString)
    assert(acceptedAsString == Some(asString))
    assert(MetricsUrl.accept(null).isEmpty)

    val first = MetricsUrl.trusted("http://127.0.0.1/metrics")
    val second = MetricsUrl.trusted("http://127.0.0.2/metrics")
    assert(summon[Ordering[MetricsUrl]].compare(first, second) < 0)
    assert(Vector(second, first).sorted[MetricsUrl] == Vector(first, second))

    val httpsErr = intercept[IllegalArgumentException](MetricsUrl.trusted("https://127.0.0.1/metrics"))
    assert(httpsErr.getMessage == "Invalid MetricsUrl.")
    val credErr = intercept[IllegalArgumentException](MetricsUrl.trusted("http://user:secret-pass@127.0.0.1/metrics"))
    assert(credErr.getMessage == "Invalid MetricsUrl.")
    assert(!credErr.getMessage.contains("secret-pass"))
    val nullErr = intercept[IllegalArgumentException](MetricsUrl.trusted(null))
    assert(nullErr.getMessage == "Invalid MetricsUrl.")
  }

  test("accepts valid IPv4-mapped IPv6 literals and rejects leading-zero embedded IPv4 octets") {
    assert(MetricsUrl.accept("http://[::ffff:192.0.2.1]/metrics") == Some("http://[::ffff:192.0.2.1]/metrics"))
    assert(MetricsUrl.accept("http://[::ffff:192.0.2.1]:8080/metrics") == Some("http://[::ffff:192.0.2.1]:8080/metrics"))

    val rejected = Seq(
      "http://[::ffff:0177.0.0.1]/metrics",
      "http://[::ffff:0177.0.0.1]:8080/metrics",
      "http://[::ffff:127.00.0.1]/metrics",
      "http://[::ffff:127.0.0.01]/metrics",
      "http://[0:0:0:0:0:ffff:01.2.3.4]/metrics",
    )
    rejected.foreach(url => assert(MetricsUrl.accept(url).isEmpty))
  }

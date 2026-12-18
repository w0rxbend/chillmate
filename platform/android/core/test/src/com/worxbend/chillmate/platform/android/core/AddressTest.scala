package com.worxbend.chillmate.platform.android.core

import wvlet.uni.test.UniTest

class AddressTest extends UniTest:
  private def parsed(raw: String): Option[String] = BaseUrl.parse(raw).toOption.map(_.value)

  test("addresses are trimmed, lower-cased, and lose their trailing slash") {
    assert(parsed(" http://10.0.2.2:5175/ ") == Some("http://10.0.2.2:5175"))
    assert(parsed("HTTP://MyPC.local:5175") == Some("http://mypc.local:5175"))
    assert(parsed("https://pc.example/chillmate//") == Some("https://pc.example/chillmate"))
    assert(parsed("192.168.1.20:5175") == Some("http://192.168.1.20:5175"))
    assert(parsed("http://[::1]:5175") == Some("http://[::1]:5175"))
    assert(BaseUrl.Default.value == "http://10.0.2.2:5175")
  }

  test("bad addresses explain themselves") {
    Vector("", "   ", "ftp://pc", "http://", "http://pc:0", "http://pc:70000", "http://u:p@pc", "http://pc/?a=1",
      "http://pc/#x", "http://my pc", "http://pc:abc").foreach { raw =>
      assert(BaseUrl.parse(raw).isLeft)
    }
    assert(BaseUrl.parse("") == Left("Enter the server address."))
    assert(BaseUrl.parse(null).isLeft)
  }

  test("a slip in the scheme's :// is refused, not read as a host named http") {
    Vector("http:/10.0.2.2:5175", "http//10.0.2.2:5175", "https//pc:5175", "HTTP:10.0.2.2:5175", "https:/pc").foreach {
      raw => assert(BaseUrl.parse(raw) == Left("Write the address as http://host:port."))
    }
    assert(parsed("localhost:5175") == Some("http://localhost:5175"))
    assert(parsed("192.168.1.20:5175") == Some("http://192.168.1.20:5175"))
    assert(parsed("http://[::1]:5175") == Some("http://[::1]:5175"))
    assert(parsed("http.lan:5175") == Some("http://http.lan:5175"))
    assert(parsed("https-pc:5175") == Some("http://https-pc:5175"))
  }

  test("the API's /v1 and what follows it are left out, as the app adds /v1 itself") {
    assert(parsed("http://pc:5175/v1") == Some("http://pc:5175"))
    assert(parsed("http://pc:5175/v1/") == Some("http://pc:5175"))
    assert(parsed("http://pc:5175/v1/hubs") == Some("http://pc:5175"))
    assert(parsed("https://pc.example/chillmate/v1/hubs/home") == Some("https://pc.example/chillmate"))
    assert(parsed("http://pc:5175/v10") == Some("http://pc:5175/v10"))
    assert(parsed("http://pc:5175/api-v1") == Some("http://pc:5175/api-v1"))
  }

  test("an IPv4 address written as IPv6 becomes plain IPv4, which Android's HTTP client can reach") {
    assert(parsed("http://[::ffff:127.0.0.1]:5175") == Some("http://127.0.0.1:5175"))
    assert(parsed("http://[::FFFF:7f00:1]:5175") == Some("http://127.0.0.1:5175"))
    assert(parsed("http://[::ffff:192.168.1.20]:5175/v1") == Some("http://192.168.1.20:5175"))
    assert(parsed("http://[::1]:5175") == Some("http://[::1]:5175"))
    assert(parsed("http://[fe80::1]:5175") == Some("http://[fe80::1]:5175"))
  }

  test("loopback is decided by the address, not by how the name starts") {
    def loopback(raw: String): Boolean = BaseUrl.parse(raw).toOption.exists(_.isLoopback)
    assert(loopback("http://127.1.2.3:5175"))
    assert(!loopback("http://127.foo.example:5175"))
    assert(!loopback("http://127.0.0.1.example:5175"))
    assert(loopback("http://LOCALHOST.:5175"))
    assert(loopback("http://app.localhost:5175"))
    assert(!loopback("http://notlocalhost:5175"))
    assert(loopback("http://[0:0:0:0:0:0:0:1]:5175"))
    assert(loopback("http://[::ffff:127.0.0.1]:5175"))
    assert(!loopback("http://[fe80::1]:5175"))
    assert(!loopback("http://[::]:5175"))
  }

  test("loopback hosts need no local network permission") {
    def loopback(raw: String): Boolean = BaseUrl.parse(raw).toOption.exists(_.isLoopback)
    assert(loopback("http://127.0.0.1:5175"))
    assert(loopback("http://localhost:5175"))
    assert(loopback("http://[::1]:5175"))
    assert(!loopback("http://10.0.2.2:5175"))
    assert(!loopback("http://192.168.1.20:5175"))
    assert(!loopback("http://127x.example"))
    assert(BaseUrl.Default.host == "10.0.2.2")
  }

  test("paths ask for the largest page and pass the token") {
    val base = BaseUrl.Default
    assert(ApiPaths.hubs(base, None) == "http://10.0.2.2:5175/v1/hubs?page_size=1000")
    assert(ApiPaths.hubs(base, Some("Af9k-2_x")) == "http://10.0.2.2:5175/v1/hubs?page_size=1000&page_token=Af9k-2_x")
    assert(ApiPaths.sensors(base, "hubs/home", None) == "http://10.0.2.2:5175/v1/hubs/home/sensors?page_size=1000")
  }

  test("samples carry the metric and the RFC 3339 interval") {
    val room = Room(RoomId("hubs/home/sensors/s47ff"), "hubs/home", "T", "M", Vector.empty)
    val closed = Slice(1796223845000L, Some(1796227445000L))
    val url = ApiPaths.samples(BaseUrl.Default, room.id, Gauge.Temperature, closed, Some("t"))
    assert(url == "http://10.0.2.2:5175/v1/hubs/home/sensors/s47ff/samples?metric=mijia_temperature_celsius" +
      "&interval_start=2026-12-02T15%3A04%3A05Z&interval_end=2026-12-02T16%3A04%3A05Z&page_size=1000&page_token=t")
  }

  test("an open slice leaves interval_end out, so samples past the phone's clock still come back") {
    val room = Room(RoomId("hubs/home/sensors/s47ff"), "hubs/home", "T", "M", Vector.empty)
    val url = ApiPaths.samples(BaseUrl.Default, room.id, Gauge.Humidity, Slice(1796223845000L, None), None)
    assert(url == "http://10.0.2.2:5175/v1/hubs/home/sensors/s47ff/samples?metric=mijia_humidity_percent" +
      "&interval_start=2026-12-02T15%3A04%3A05Z&page_size=1000")
  }

  test("the samples path needs only the sensor's name, so a sensor gone from the list still loads") {
    assert(RoomId("hubs/home/sensors/x").hub == "hubs/home")
    assert(RoomId("hubs/sensors/sensors/x").hub == "hubs/sensors")
    assert(RoomId("odd").hub == "")
    val gone = RoomId("hubs/attic/sensors/s47ff")
    assert(ApiPaths.samples(BaseUrl.Default, gone, Gauge.Battery, Slice(1796223845000L, None), None) ==
      "http://10.0.2.2:5175/v1/hubs/attic/sensors/s47ff/samples?metric=mijia_battery_percent" +
      "&interval_start=2026-12-02T15%3A04%3A05Z&page_size=1000")
  }

  test("windows cut into day slices, newest first, joined end to end, the newest open") {
    val now = 1796227445000L
    assert(Slice.newestFirst(Window.Hour, now) == Vector(Slice(now - Window.Hour.spanMillis, None)))
    assert(Slice.newestFirst(Window.Day, now) == Vector(Slice(now - Window.Day.spanMillis, None)))
    val week = Slice.newestFirst(Window.Week, now)
    assert(week.length == 7)
    assert(week.head == Slice(now - Slice.MaxMillis, None))
    assert(week.last == Slice(now - Window.Week.spanMillis, Some(now - 6L * Slice.MaxMillis)))
    week.zip(week.drop(1)).foreach((newer, older) => assert(older.endMillis == Some(newer.startMillis)))
  }

  test("segments are encoded and dot segments cannot climb the path") {
    assert(ApiPaths.sensors(BaseUrl.Default, "hubs/..", None).contains("/v1/hubs/%2E%2E/sensors"))
    assert(ApiPaths.sensors(BaseUrl.Default, ".", None).contains("/v1/hubs/%2E/sensors"))
    assert(ApiPaths.sensors(BaseUrl.Default, "hubs/a b?c", None).contains("/v1/hubs/a%20b%3Fc/sensors"))
    assert(ApiPaths.encode("°") == "%C2%B0")
    assert(ApiPaths.encode("\ud83d\ude00") == "%F0%9F%98%80")
    assert(ApiPaths.encode("a\ud800b") == "a%EF%BF%BDb")
    assert(ApiPaths.encode("AZaz09-_.~") == "AZaz09-_.~")
    assert(ApiPaths.encode(null) == "")
  }

package com.worxbend.chillmate.platform.android.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue
import wvlet.uni.test.UniTest

class HttpGetTest extends UniTest:
  private val seen = ConcurrentLinkedQueue[String]()

  private def reply(exchange: HttpExchange, status: Int, contentType: String, body: String): Unit =
    val bytes = body.getBytes(StandardCharsets.UTF_8)
    exchange.getResponseHeaders.add("Content-Type", contentType)
    exchange.sendResponseHeaders(status, if bytes.isEmpty then -1 else bytes.length.toLong)
    if bytes.nonEmpty then exchange.getResponseBody.write(bytes)
    exchange.close()

  private def withServer(check: String => Unit): Unit =
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext(
      "/",
      exchange =>
        val _ = seen.add(s"${exchange.getRequestMethod} ${exchange.getRequestHeaders.getFirst("Accept")}")
        exchange.getRequestURI.getPath match
          case "/ok"      => reply(exchange, 200, "application/json", """{"hubs":[]}""")
          case "/missing" => reply(exchange, 404, "application/problem+json", """{"detail":"The resource does not exist."}""")
          case "/host"    => reply(exchange, 403, "text/plain", "Host not allowed")
          case "/vite"    => reply(exchange, 403, "text/plain", HttpGetTest.ViteBlocked)
          case "/big"     => reply(exchange, 200, "application/json", "x" * 2048)
          case "/slow" =>
            Thread.sleep(1500)
            reply(exchange, 200, "application/json", "{}")
          case _ => reply(exchange, 500, "text/plain", "")
    )
    server.start()
    try check(s"http://127.0.0.1:${server.getAddress.getPort}")
    finally server.stop(0)

  private val client = HttpGet(2000, 500, 1500, 1024)

  /** One connection that gets head, then drip every 200 ms for dripMillis, then a close. */
  private def withDrip(head: String, drip: String, dripMillis: Long)(check: String => Unit): Unit =
    val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress)
    val worker = Thread(() =>
      try
        val socket = server.accept()
        try
          val out = socket.getOutputStream
          out.write(head.getBytes(StandardCharsets.US_ASCII))
          out.flush()
          val until = System.nanoTime() + dripMillis * 1000000L
          while System.nanoTime() < until do
            out.write(drip.getBytes(StandardCharsets.US_ASCII))
            out.flush()
            Thread.sleep(200L)
        finally socket.close()
      catch case _: IOException => ()
    )
    worker.setDaemon(true)
    worker.start()
    try check(s"http://127.0.0.1:${server.getLocalPort}/v1/hubs")
    finally server.close()

  /** The fetch's outcome and how long it took. */
  private def timed(url: String): (Either[LoadFailure, String], Long) =
    val start = System.nanoTime()
    val outcome = client.fetch(url)
    (outcome, (System.nanoTime() - start) / 1000000L)

  test("a 200 gives the body, and the request is a GET asking for JSON") {
    withServer { origin =>
      assert(client.fetch(s"$origin/ok") == Right("""{"hubs":[]}"""))
      assert(seen.contains("GET application/json"))
    }
  }

  test("an error status keeps the problem detail") {
    withServer { origin =>
      assert(client.fetch(s"$origin/missing") == Left(LoadFailure.Http(404, Some("The resource does not exist."))))
      assert(client.fetch(s"$origin/other") == Left(LoadFailure.Http(500, None)))
    }
  }

  test("the API's loopback Host check and Vite's host name check are told apart from other 403s") {
    withServer { origin =>
      assert(client.fetch(s"$origin/host") == Left(LoadFailure.HostRejected))
      assert(client.fetch(s"$origin/vite") == Left(LoadFailure.NameRejected))
    }
    assert(HttpGet.failureOf(403, "Forbidden") == LoadFailure.Http(403, None))
    assert(HttpGet.failureOf(200, HttpGetTest.ViteBlocked) == LoadFailure.Http(200, None))
    assert(HttpGet.failureOf(403, null) == LoadFailure.Http(403, None))
    assert(HttpGet.failureOf(-1, "") == LoadFailure.BadDocument)
  }

  test("a body over the limit is too large, a slow one times out") {
    withServer { origin =>
      assert(client.fetch(s"$origin/big") == Left(LoadFailure.TooLarge))
      assert(client.fetch(s"$origin/slow") == Left(LoadFailure.TimedOut))
    }
  }

  test("a closed port is unreachable and a broken address is refused") {
    val socket = ServerSocket(0)
    val port = socket.getLocalPort
    socket.close()
    assert(client.fetch(s"http://127.0.0.1:$port/v1/hubs") == Left(LoadFailure.Unreachable))
    assert(client.fetch("not a url") == Left(LoadFailure.BadAddress))
    assert(client.fetch("ftp://127.0.0.1/x").isLeft)
  }

  test("a body that keeps trickling in is cut off at the whole-request deadline") {
    val head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n"
    withDrip(head, " ", dripMillis = 6000L) { url =>
      val (outcome, tookMillis) = timed(url)
      assert(outcome == Left(LoadFailure.TimedOut))
      assert(tookMillis < 4000L)
    }
  }

  test("headers that keep trickling in are cut off at the whole-request deadline") {
    withDrip("HTTP/1.1 200 OK\r\n", "X-Drip: 1\r\n", dripMillis = 6000L) { url =>
      val (outcome, tookMillis) = timed(url)
      assert(outcome == Left(LoadFailure.TimedOut))
      assert(tookMillis < 4000L)
    }
  }

object HttpGetTest:
  /** Vite 6's reply to GET /v1/hubs with Host: mypc.local:5175, as the repo's dashboard sends it. */
  val ViteBlocked: String =
    "Blocked request. This host (\"mypc.local\") is not allowed.\n" +
      "To allow this host, add \"mypc.local\" to `server.allowedHosts` in vite.config.js."

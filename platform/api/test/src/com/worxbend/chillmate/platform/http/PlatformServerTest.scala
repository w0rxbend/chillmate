package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.QuietFetcher
import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.scrape.LatestExposition
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import scala.util.Try
import wvlet.uni.control.Control
import wvlet.uni.http.Http
import wvlet.uni.http.HttpServer
import wvlet.uni.http.Request
import wvlet.uni.rx.Rx
import wvlet.uni.test.UniTest

class PlatformServerTest extends UniTest:
  private def newServer(): PlatformServer =
    val ids = new SequenceIds
    ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())

  test("start after close fails and does not bind") {
    val server = newServer()
    server.close()
    val failed = Try(server.start())
    assert(failed.isFailure)
    assert(failed.failed.get.isInstanceOf[IllegalStateException])
    assert(Try(server.localPort).isFailure)
  }

  test("start cannot rebind after a running server is closed") {
    val server = newServer()
    server.start()
    try assert(server.localPort > 0)
    finally server.close()
    server.close()
    assert(Try(server.localPort).isFailure)
    val restarted = Try(server.start())
    assert(restarted.isFailure)
    assert(restarted.failed.get.isInstanceOf[IllegalStateException])
    assert(Try(server.localPort).isFailure)
  }

  test("concurrent start and close never leaves a bound server behind") {
    for _ <- 1 to 5 do
      val server = newServer()
      val go = new CountDownLatch(1)
      val startError = new AtomicReference[Throwable]()
      val closeError = new AtomicReference[Throwable]()
      val starter = new Thread(() => {
        go.await()
        try server.start()
        catch
          case _: IllegalStateException => ()
          case other: Throwable         => startError.set(other)
      })
      val closer = new Thread(() => {
        go.await()
        try server.close()
        catch case other: Throwable => closeError.set(other)
      })
      starter.start()
      closer.start()
      go.countDown()
      starter.join(10_000L)
      closer.join(10_000L)
      assert(!starter.isAlive)
      assert(!closer.isAlive)
      assert(startError.get() == null)
      assert(closeError.get() == null)
      assert(Try(server.localPort).isFailure)
  }

  test("awaitReady restores interrupt flag, stops the server, and suppresses secondary stop failures") {
    val stopCalls = new AtomicInteger(0)
    val secondary = new RuntimeException("stop failed")
    val fake = new StubHttpServer(
      ready = Rx.empty,
      onStop = () => {
        stopCalls.incrementAndGet()
        throw secondary
      },
    )
    val caught = new AtomicReference[Throwable]()
    val interruptedAfter = new AtomicBoolean(false)
    val worker = new Thread(() => {
      Thread.currentThread().interrupt()
      try PlatformServer.awaitReady(fake, 5L, TimeUnit.SECONDS)
      catch
        case failure: Throwable =>
          interruptedAfter.set(Thread.currentThread().isInterrupted)
          caught.set(failure)
    })
    worker.start()
    worker.join(5_000L)
    assert(!worker.isAlive)
    assert(caught.get().isInstanceOf[InterruptedException])
    assert(interruptedAfter.get())
    assert(stopCalls.get() == 1)
    assert(caught.get().getSuppressed.toSeq == Seq(secondary))
  }

  test("awaitReady stops the server on bind timeout and suppresses secondary stop failures") {
    val stopCalls = new AtomicInteger(0)
    val secondary = new RuntimeException("stop failed on timeout")
    val fake = new StubHttpServer(
      ready = Rx.empty,
      onStop = () => {
        stopCalls.incrementAndGet()
        throw secondary
      },
    )
    val thrown =
      try
        PlatformServer.awaitReady(fake, 20L, TimeUnit.MILLISECONDS)
        fail("Expected bind timeout.")
      catch case failure: IllegalStateException => failure
    assert(thrown.getMessage == "The server did not bind.")
    assert(stopCalls.get() == 1)
    assert(thrown.getSuppressed.toSeq == Seq(secondary))
  }

  test("awaitReady stops the server if whenReady throws a NonFatal error") {
    val stopCalls = new AtomicInteger(0)
    val primary = new IllegalArgumentException("whenReady failed")
    val secondary = new RuntimeException("stop failed after whenReady")
    val fake = new StubHttpServer(
      ready = throw primary,
      onStop = () => {
        stopCalls.incrementAndGet()
        throw secondary
      },
    )
    val thrown =
      try
        PlatformServer.awaitReady(fake, 5L, TimeUnit.SECONDS)
        fail("Expected primary failure.")
      catch case failure: IllegalArgumentException => failure
    assert(thrown eq primary)
    assert(stopCalls.get() == 1)
    assert(thrown.getSuppressed.toSeq == Seq(secondary))
  }

  test("awaitReady fails fast on OnFailure, cancels its subscription, and suppresses stop errors") {
    val stopCalls = new AtomicInteger(0)
    val primary = new IOException("address already in use")
    val secondary = new RuntimeException("stop failed after bind error")
    val fake = new StubHttpServer(
      ready = Rx.exception(primary),
      onStop = () => {
        stopCalls.incrementAndGet()
        throw secondary
      },
    )
    val startedNanos = System.nanoTime()
    val thrown =
      try
        PlatformServer.awaitReady(fake, 5L, TimeUnit.SECONDS)
        fail("Expected bind failure.")
      catch case failure: IOException => failure
    val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos)
    assert(thrown eq primary)
    assert(elapsedMillis < 2_000L)
    assert(stopCalls.get() == 1)
    assert(thrown.getSuppressed.toSeq == Seq(secondary))

    val cancelled = new AtomicBoolean(false)
    val asyncStopCalls = new AtomicInteger(0)
    val subscribed = new CountDownLatch(1)
    val source = Rx.variable[Option[Throwable]](None)
    val asyncFake = new StubHttpServer(
      ready = source.onCancel(cancelled.set(true)).flatMap {
        case None =>
          subscribed.countDown()
          Rx.empty
        case Some(err) => Rx.exception(err)
      },
      onStop = () => { val _ = asyncStopCalls.incrementAndGet() },
    )
    val trigger = new Thread(() => {
      if subscribed.await(5L, TimeUnit.SECONDS) then source.set(Some(primary))
    })
    trigger.start()
    try
      val asyncThrown =
        try
          PlatformServer.awaitReady(asyncFake, 5L, TimeUnit.SECONDS)
          fail("Expected async bind failure.")
        catch case failure: IOException => failure
      assert(asyncThrown eq primary)
      assert(cancelled.get())
      assert(asyncStopCalls.get() == 1)
    finally
      subscribed.countDown()
      trigger.join(5_000L)
  }

  test("awaitReady cancels an active subscription on timeout and stops the server on a fatal Error") {
    val cancelled = new AtomicBoolean(false)
    val timeoutStopCalls = new AtomicInteger(0)
    lazy val pendingFake: StubHttpServer = new StubHttpServer(
      ready = Rx.timer(10_000L, TimeUnit.MILLISECONDS).map(_ => pendingFake).onCancel(cancelled.set(true)),
      onStop = () => { val _ = timeoutStopCalls.incrementAndGet() },
    )
    val timedOut =
      try
        PlatformServer.awaitReady(pendingFake, 20L, TimeUnit.MILLISECONDS)
        fail("Expected bind timeout.")
      catch case failure: IllegalStateException => failure
    assert(timedOut.getMessage == "The server did not bind.")
    assert(cancelled.get())
    assert(timeoutStopCalls.get() == 1)

    val fatalStopCalls = new AtomicInteger(0)
    val fatal = new LinkageError("fatal bind error")
    val secondary = new RuntimeException("stop failed after fatal")
    val fatalFake = new StubHttpServer(
      ready = Rx.exception(fatal),
      onStop = () => {
        fatalStopCalls.incrementAndGet()
        throw secondary
      },
    )
    val thrown =
      try
        PlatformServer.awaitReady(fatalFake, 5L, TimeUnit.SECONDS)
        fail("Expected fatal error.")
      catch case failure: LinkageError => failure
    assert(thrown eq fatal)
    assert(fatalStopCalls.get() == 1)
    assert(thrown.getSuppressed.toSeq == Seq(secondary))
  }

  test("concurrent start calls bind 127.0.0.1 once and share the same localPort") {
    assert(PlatformServer.LoopbackHost == "127.0.0.1")
    val server = newServer()
    try
      val go = new CountDownLatch(1)
      val ports = Array.fill(4)(new AtomicInteger(-1))
      val errors = Array.fill(4)(new AtomicReference[Throwable]())
      val threads = (0 until 4).map { idx =>
        new Thread(() => {
          go.await()
          try
            server.start()
            ports(idx).set(server.localPort)
          catch case other: Throwable => errors(idx).set(other)
        })
      }
      threads.foreach(_.start())
      go.countDown()
      threads.foreach(_.join(10_000L))
      threads.foreach(t => assert(!t.isAlive))
      errors.foreach(err => assert(err.get() == null))
      val observed = ports.map(_.get()).distinct
      assert(observed.length == 1)
      assert(observed.head > 0)

      Control.withResource(Http.client.noRetry.newSyncClient) { client =>
        val resp = ApiFixture.call(client, Request.get(s"http://127.0.0.1:${observed.head}/v1/hubs"))
        assert(resp.statusCode == 200)
      }
    finally server.close()
  }

  test("close unblocks multiple concurrent start callers promptly without leaving a bound port") {
    for _ <- 1 to 5 do
      val server = newServer()
      val go = new CountDownLatch(1)
      val starterErrors = Array.fill(2)(new AtomicReference[Throwable]())
      val closeError = new AtomicReference[Throwable]()
      val starters = (0 until 2).map { idx =>
        new Thread(() => {
          go.await()
          try server.start()
          catch
            case closed: IllegalStateException if closed.getMessage == "The server is closed." => ()
            case other: Throwable                                                              => starterErrors(idx).set(other)
        })
      }
      val closer = new Thread(() => {
        go.await()
        try server.close()
        catch case other: Throwable => closeError.set(other)
      })
      starters.foreach(_.start())
      closer.start()
      go.countDown()
      starters.foreach(_.join(10_000L))
      closer.join(10_000L)
      starters.foreach(t => assert(!t.isAlive))
      assert(!closer.isAlive)
      starterErrors.foreach(err => assert(err.get() == null))
      assert(closeError.get() == null)
      assert(Try(server.localPort).isFailure)
  }

  test("start rolls back to Idle when binding an occupied loopback port fails") {
    val occupant = new ServerSocket(0, 1, InetAddress.getByName(PlatformServer.LoopbackHost))
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val scrapes = new ScrapeService(
      ApiFixture.openGate(new QuietFetcher().fetch),
      LatestExposition.open,
      new PrometheusTextParser(),
      store,
      ApiFixture.clock,
      ids,
    )
    val server = new PlatformServer(ServerConfig(occupant.getLocalPort), ApiFixture.clock, ids, store, scrapes)
    try
      val firstAttempt = Try(server.start())
      assert(firstAttempt.isFailure)
      val portAttempt = Try(server.localPort)
      assert(portAttempt.isFailure)
      assert(portAttempt.failed.get.getMessage == "The server is not started.")
    finally occupant.close()
    try
      server.start()
      assert(server.localPort > 0)
    finally server.close()
  }

  private final class StubHttpServer(ready: => Rx[HttpServer], onStop: () => Unit) extends HttpServer:
    override def whenReady: Rx[HttpServer] = ready
    override def localAddress: String = "127.0.0.1:0"
    override def localPort: Int = 0
    override def isRunning: Boolean = true
    override def stop(): Unit = onStop()
    override def awaitTermination(): Unit = ()

package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.QuietFetcher
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import scala.util.Try
import wvlet.uni.http.HttpServer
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

  private final class StubHttpServer(ready: => Rx[HttpServer], onStop: () => Unit) extends HttpServer:
    override def whenReady: Rx[HttpServer] = ready
    override def localAddress: String = "127.0.0.1:0"
    override def localPort: Int = 0
    override def isRunning: Boolean = true
    override def stop(): Unit = onStop()
    override def awaitTermination(): Unit = ()

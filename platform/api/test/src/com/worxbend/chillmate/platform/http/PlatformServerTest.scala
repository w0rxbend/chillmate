package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.QuietFetcher
import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.DeletePolicy
import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubInsertError
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeCommit
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SensorRecord
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.scrape.LatestExposition
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.MemoryReadingStore
import com.worxbend.chillmate.platform.store.ReadingStore

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import wvlet.uni.control.Control
import wvlet.uni.control.FiberCancelledException
import wvlet.uni.http.Http
import wvlet.uni.http.HttpServer
import wvlet.uni.http.Request
import wvlet.uni.rx.Cancelable
import wvlet.uni.rx.OnFailure
import wvlet.uni.rx.OnNext
import wvlet.uni.rx.Rx
import wvlet.uni.rx.RxEvent
import wvlet.uni.rx.RxVar
import wvlet.uni.test.UniTest

class PlatformServerTest extends UniTest:
  private def newServer(): PlatformServer =
    val ids = new SequenceIds
    ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())

  test("start after close fails and does not bind") {
    val server = newServer()
    server.close()
    val _ = intercept[IllegalStateException](server.start())
    val _ = intercept[IllegalStateException](server.localPort)
  }

  test("start cannot rebind after a running server is closed") {
    val server = newServer()
    server.start()
    try assert(server.localPort > 0)
    finally server.close()
    server.close()
    val _ = intercept[IllegalStateException](server.localPort)
    val _ = intercept[IllegalStateException](server.start())
    val _ = intercept[IllegalStateException](server.localPort)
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
      val _ = intercept[IllegalStateException](server.localPort)
  }

  test("ServerLifecycle start runs server.stop() before restoring interrupt flag and suppresses secondary stop failures") {
    val stopCalls = new AtomicInteger(0)
    val interruptedDuringStop = new AtomicBoolean(true)
    val secondary = new RuntimeException("stop failed")
    val fake = new StubHttpServer(
      ready = Rx.empty,
      onStop = () => {
        val _ = stopCalls.incrementAndGet()
        interruptedDuringStop.set(Thread.currentThread().isInterrupted)
        throw secondary
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => fake, 5L, TimeUnit.SECONDS)
    val caught = new AtomicReference[Throwable]()
    val interruptedAfter = new AtomicBoolean(false)
    val worker = new Thread(() => {
      Thread.currentThread().interrupt()
      try lifecycle.start()
      catch
        case failure: Throwable =>
          interruptedAfter.set(Thread.currentThread().isInterrupted)
          caught.set(failure)
    })
    worker.start()
    worker.join(5_000L)
    assert(!worker.isAlive)
    val caughtErr = caught.get() match
      case interrupted: InterruptedException => interrupted
      case other                             => fail(s"Expected InterruptedException, got $other.")
    assert(!interruptedDuringStop.get())
    assert(interruptedAfter.get())
    assert(stopCalls.get() == 1)
    assert(caughtErr.getSuppressed.toSeq == Seq(secondary))
  }

  test("ServerLifecycle start still restores interrupt flag if server.stop() throws a fatal Error") {
    val fatal = new LinkageError("fatal stop error")
    val interruptedDuringStop = new AtomicBoolean(true)
    val fake = new StubHttpServer(
      ready = Rx.empty,
      onStop = () => {
        interruptedDuringStop.set(Thread.currentThread().isInterrupted)
        throw fatal
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => fake, 5L, TimeUnit.SECONDS)
    val caught = new AtomicReference[Throwable]()
    val interruptedAfter = new AtomicBoolean(false)
    val worker = new Thread(() => {
      Thread.currentThread().interrupt()
      try lifecycle.start()
      catch
        case failure: Throwable =>
          interruptedAfter.set(Thread.currentThread().isInterrupted)
          caught.set(failure)
    })
    worker.start()
    worker.join(5_000L)
    assert(!worker.isAlive)
    assert(caught.get() eq fatal)
    assert(!interruptedDuringStop.get())
    assert(interruptedAfter.get())
  }

  test("ServerLifecycle start stops the server on bind timeout and suppresses secondary stop failures") {
    val stopCalls = new AtomicInteger(0)
    val secondary = new RuntimeException("stop failed on timeout")
    val fake = new StubHttpServer(
      ready = Rx.empty,
      onStop = () => {
        stopCalls.incrementAndGet()
        throw secondary
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => fake, 20L, TimeUnit.MILLISECONDS)
    val thrown = intercept[IllegalStateException](lifecycle.start())
    assert(thrown.getMessage == "The server did not bind.")
    assert(stopCalls.get() == 1)
    assert(thrown.getSuppressed.toSeq == Seq(secondary))
  }

  test("ServerLifecycle start stops the server if whenReady throws a NonFatal error") {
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
    val lifecycle = ServerLifecycle.withBinder(() => fake, 5L, TimeUnit.SECONDS)
    val thrown = intercept[IllegalArgumentException](lifecycle.start())
    assert(thrown eq primary)
    assert(stopCalls.get() == 1)
    assert(thrown.getSuppressed.toSeq == Seq(secondary))
  }

  test("ServerLifecycle start fails fast on OnFailure, cancels its subscription, and suppresses stop errors") {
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
    val lifecycle = ServerLifecycle.withBinder(() => fake, 5L, TimeUnit.SECONDS)
    val startedNanos = System.nanoTime()
    val thrown = intercept[IOException](lifecycle.start())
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
    val asyncLifecycle = ServerLifecycle.withBinder(() => asyncFake, 5L, TimeUnit.SECONDS)
    val trigger = new Thread(() => {
      if subscribed.await(5L, TimeUnit.SECONDS) then source.set(Some(primary))
    })
    trigger.start()
    try
      val asyncThrown = intercept[IOException](asyncLifecycle.start())
      assert(asyncThrown eq primary)
      assert(cancelled.get())
      assert(asyncStopCalls.get() == 1)
    finally
      subscribed.countDown()
      trigger.join(5_000L)
  }

  test("ServerLifecycle start cancels an active subscription on timeout and stops the server on a fatal Error") {
    val cancelled = new AtomicBoolean(false)
    val timeoutStopCalls = new AtomicInteger(0)
    lazy val pendingFake: StubHttpServer = new StubHttpServer(
      ready = Rx.timer(10_000L, TimeUnit.MILLISECONDS).map(_ => pendingFake).onCancel(cancelled.set(true)),
      onStop = () => { val _ = timeoutStopCalls.incrementAndGet() },
    )
    val pendingLifecycle = ServerLifecycle.withBinder(() => pendingFake, 20L, TimeUnit.MILLISECONDS)
    val timedOut = intercept[IllegalStateException](pendingLifecycle.start())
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
    val fatalLifecycle = ServerLifecycle.withBinder(() => fatalFake, 5L, TimeUnit.SECONDS)
    val thrown = intercept[LinkageError](fatalLifecycle.start())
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
      val _ = intercept[IllegalStateException](server.localPort)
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
      val _ = intercept[Exception](server.start())
      val portErr = intercept[IllegalStateException](server.localPort)
      assert(portErr.getMessage == "The server is not started.")
    finally occupant.close()
    try
      server.start()
      assert(server.localPort > 0)
    finally server.close()
  }

  test("ServerLifecycle concurrent close awaits in-flight server.stop() before returning") {
    val stopStarted = new CountDownLatch(1)
    val releaseStop = new CountDownLatch(1)
    val stopCalls = new AtomicInteger(0)
    val stopFinished = new AtomicBoolean(false)
    lazy val stub: StubHttpServer = new StubHttpServer(
      ready = Rx.single(stub),
      onStop = () => {
        val _ = stopCalls.incrementAndGet()
        stopStarted.countDown()
        val _ = releaseStop.await(5L, TimeUnit.SECONDS)
        stopFinished.set(true)
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)
    lifecycle.start()

    val firstClose = new Thread(() => lifecycle.close())
    val secondCloseReturned = new CountDownLatch(1)
    val observedFinished = new AtomicBoolean(false)
    val secondClose = new Thread(() => {
      lifecycle.close()
      observedFinished.set(stopFinished.get())
      secondCloseReturned.countDown()
    })

    try
      firstClose.start()
      assert(stopStarted.await(5L, TimeUnit.SECONDS))
      secondClose.start()
      awaitThreadWaiting(secondClose)
      assert(!secondCloseReturned.await(50L, TimeUnit.MILLISECONDS))

      val startDuringClose = intercept[IllegalStateException](lifecycle.start())
      assert(startDuringClose.getMessage == "The server is closed.")
      val portDuringClose = intercept[IllegalStateException](lifecycle.localPort)
      assert(portDuringClose.getMessage == "The server is not started.")

      releaseStop.countDown()
      firstClose.join(5_000L)
      secondClose.join(5_000L)
      assert(!firstClose.isAlive)
      assert(!secondClose.isAlive)
      assert(stopCalls.get() == 1)
      assert(observedFinished.get())
    finally
      releaseStop.countDown()
      firstClose.join(5_000L)
      secondClose.join(5_000L)
  }

  test("ServerLifecycle close awaits finishOwnedStart rollback stop on bind failure and attaches cause") {
    val bindError = new IOException("address already in use")
    val rollbackEntered = new CountDownLatch(1)
    val releaseRollback = new CountDownLatch(1)
    val stopCalls = new AtomicInteger(0)
    val rollbackFinished = new AtomicBoolean(false)
    val stub = new StubHttpServer(
      ready = Rx.exception(bindError),
      onStop = () => {
        val _ = stopCalls.incrementAndGet()
        rollbackEntered.countDown()
        val _ = releaseRollback.await(5L, TimeUnit.SECONDS)
        rollbackFinished.set(true)
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)

    val startFailure = new AtomicReference[Throwable]()
    val starter = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => startFailure.set(failure)
    })
    val closeReturned = new CountDownLatch(1)
    val observedFinished = new AtomicBoolean(false)
    val closer = new Thread(() => {
      lifecycle.close()
      observedFinished.set(rollbackFinished.get())
      closeReturned.countDown()
    })

    try
      starter.start()
      assert(rollbackEntered.await(5L, TimeUnit.SECONDS))
      closer.start()
      awaitThreadWaiting(closer)
      assert(!closeReturned.await(50L, TimeUnit.MILLISECONDS))

      releaseRollback.countDown()
      starter.join(5_000L)
      closer.join(5_000L)
      assert(!starter.isAlive)
      assert(!closer.isAlive)
      assert(stopCalls.get() == 1)
      assert(observedFinished.get())
      val thrown = startFailure.get() match
        case closed: IllegalStateException => closed
        case other                         => fail(s"Expected IllegalStateException, got $other.")
      assert(thrown.getMessage == "The server is closed.")
      assert(thrown.getCause eq bindError)
      val restartError = intercept[IllegalStateException](lifecycle.start())
      assert(restartError.getMessage == "The server is closed.")
    finally
      releaseRollback.countDown()
      starter.join(5_000L)
      closer.join(5_000L)
  }

  test("ServerLifecycle close restores interrupt flag if interrupted while awaiting in-flight stop") {
    val stopStarted = new CountDownLatch(1)
    val releaseStop = new CountDownLatch(1)
    lazy val stub: StubHttpServer = new StubHttpServer(
      ready = Rx.single(stub),
      onStop = () => {
        stopStarted.countDown()
        val _ = releaseStop.await(5L, TimeUnit.SECONDS)
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)
    lifecycle.start()

    val firstClose = new Thread(() => lifecycle.close())
    val interruptedAfter = new AtomicBoolean(false)
    val secondError = new AtomicReference[Throwable]()
    val secondClose = new Thread(() => {
      Thread.currentThread().interrupt()
      try
        lifecycle.close()
        interruptedAfter.set(Thread.currentThread().isInterrupted)
      catch case failure: Throwable => secondError.set(failure)
    })

    try
      firstClose.start()
      assert(stopStarted.await(5L, TimeUnit.SECONDS))
      secondClose.start()
      secondClose.join(5_000L)
      assert(!secondClose.isAlive)
      assert(secondError.get() == null)
      assert(interruptedAfter.get())

      releaseStop.countDown()
      firstClose.join(5_000L)
      assert(!firstClose.isAlive)
    finally
      releaseStop.countDown()
      firstClose.join(5_000L)
      secondClose.join(5_000L)
  }

  test("ServerLifecycle preserves bind failure cause on concurrent close and keeps fatal Error unwrapped") {
    val bindError = new IOException("closed during bind")
    val subscribed = new CountDownLatch(1)
    val source = Rx.variable[Option[Throwable]](None)
    val stub = new StubHttpServer(
      ready = source.flatMap {
        case None =>
          subscribed.countDown()
          Rx.empty
        case Some(err) => Rx.exception(err)
      },
      onStop = () => source.set(Some(bindError)),
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)
    val caught = new AtomicReference[Throwable]()
    val starter = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => caught.set(failure)
    })
    starter.start()
    assert(subscribed.await(5L, TimeUnit.SECONDS))
    lifecycle.close()
    starter.join(5_000L)
    assert(!starter.isAlive)
    val closedError = caught.get() match
      case closed: IllegalStateException => closed
      case other                         => fail(s"Expected IllegalStateException, got $other.")
    assert(closedError.getMessage == "The server is closed.")
    assert(closedError.getCause eq bindError)

    val fatal = new LinkageError("fatal bind during close")
    val fatalSubscribed = new CountDownLatch(1)
    val fatalSource = Rx.variable[Option[Throwable]](None)
    val fatalStub = new StubHttpServer(
      ready = fatalSource.flatMap {
        case None =>
          fatalSubscribed.countDown()
          Rx.empty
        case Some(err) => Rx.exception(err)
      },
      onStop = () => fatalSource.set(Some(fatal)),
    )
    val fatalLifecycle = ServerLifecycle.withBinder(() => fatalStub, 5L, TimeUnit.SECONDS)
    val fatalCaught = new AtomicReference[Throwable]()
    val fatalStarter = new Thread(() => {
      try fatalLifecycle.start()
      catch case failure: Throwable => fatalCaught.set(failure)
    })
    fatalStarter.start()
    assert(fatalSubscribed.await(5L, TimeUnit.SECONDS))
    fatalLifecycle.close()
    fatalStarter.join(5_000L)
    assert(!fatalStarter.isAlive)
    assert(fatalCaught.get() eq fatal)
  }

  test("ServerLifecycle start runs rollback stop before restoring interrupt flag on InterruptedException") {
    val interruptedDuringStop = new AtomicBoolean(true)
    val stopCalls = new AtomicInteger(0)
    val stub = new StubHttpServer(
      ready = Rx.empty,
      onStop = () => {
        val _ = stopCalls.incrementAndGet()
        interruptedDuringStop.set(Thread.currentThread().isInterrupted)
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)
    val caught = new AtomicReference[Throwable]()
    val interruptedAfter = new AtomicBoolean(false)
    val worker = new Thread(() => {
      Thread.currentThread().interrupt()
      try lifecycle.start()
      catch
        case failure: Throwable =>
          interruptedAfter.set(Thread.currentThread().isInterrupted)
          caught.set(failure)
    })
    worker.start()
    worker.join(5_000L)
    assert(!worker.isAlive)
    caught.get() match
      case _: InterruptedException => ()
      case other                   => fail(s"Expected InterruptedException, got $other.")
    assert(!interruptedDuringStop.get())
    assert(interruptedAfter.get())
    assert(stopCalls.get() == 1)
  }

  test("ServerLifecycle start propagates subscription.cancel failure alone after stopping server, and suppresses it alongside primary bind failure") {
    val cancelAloneError = new RuntimeException("cancel failed alone")
    val stopCallsAlone = new AtomicInteger(0)
    lazy val stubAlone: StubHttpServer = new StubHttpServer(
      ready = new CancelFailingRxVar(OnNext(stubAlone), cancelAloneError),
      onStop = () => { val _ = stopCallsAlone.incrementAndGet() },
    )
    val lifecycleAlone = ServerLifecycle.withBinder(() => stubAlone, 5L, TimeUnit.SECONDS)
    val thrownAlone = intercept[RuntimeException](lifecycleAlone.start())
    assert(thrownAlone eq cancelAloneError)
    assert(stopCallsAlone.get() == 1)

    val primaryBindError = new IOException("bind failed")
    val cancelSecondaryError = new RuntimeException("cancel failed after bind failure")
    val stopCallsBoth = new AtomicInteger(0)
    val stubBoth = new StubHttpServer(
      ready = new CancelFailingRxVar(OnFailure(primaryBindError), cancelSecondaryError),
      onStop = () => { val _ = stopCallsBoth.incrementAndGet() },
    )
    val lifecycleBoth = ServerLifecycle.withBinder(() => stubBoth, 5L, TimeUnit.SECONDS)
    val thrownPrimary = intercept[IOException](lifecycleBoth.start())
    assert(thrownPrimary eq primaryBindError)
    assert(thrownPrimary.getSuppressed.toSeq == Seq(cancelSecondaryError))
    assert(stopCallsBoth.get() == 1)
  }

  test("ServerLifecycle concurrent start peer restores interrupt flag and throws without disrupting owning start") {
    val subscribed = new CountDownLatch(1)
    val readySource = Rx.variable[Option[HttpServer]](None)
    val stopCalls = new AtomicInteger(0)
    lazy val stub: StubHttpServer = new StubHttpServer(
      ready = readySource.flatMap {
        case None =>
          subscribed.countDown()
          Rx.empty
        case Some(server) => Rx.single(server)
      },
      onStop = () => { val _ = stopCalls.incrementAndGet() },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)
    val ownerError = new AtomicReference[Throwable]()
    val owner = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => ownerError.set(failure)
    })
    val peerCaught = new AtomicReference[Throwable]()
    val peerInterruptedAfter = new AtomicBoolean(false)
    val peer = new Thread(() => {
      Thread.currentThread().interrupt()
      try lifecycle.start()
      catch
        case failure: Throwable =>
          peerInterruptedAfter.set(Thread.currentThread().isInterrupted)
          peerCaught.set(failure)
    })
    try
      owner.start()
      assert(subscribed.await(5L, TimeUnit.SECONDS))

      peer.start()
      peer.join(5_000L)
      assert(!peer.isAlive)
      peerCaught.get() match
        case _: InterruptedException => ()
        case other                   => fail(s"Expected InterruptedException for interrupted peer, got $other.")
      assert(peerInterruptedAfter.get())
      assert(stopCalls.get() == 0)

      readySource.set(Some(stub))
      owner.join(5_000L)
      assert(!owner.isAlive)
      assert(ownerError.get() == null)
      assert(lifecycle.localPort == 0)
    finally
      readySource.set(Some(stub))
      peer.join(5_000L)
      owner.join(5_000L)
      lifecycle.close()
    assert(stopCalls.get() == 1)
  }

  test("PlatformServer.route propagates InterruptedException and fatal Error without converting them to 500") {
    val interrupted = new InterruptedException("route interrupted")
    val interruptedServer = ApiFixture.platform(
      new FailingListHubsStore(interrupted),
      new SequenceIds,
      new PrometheusTextParser(),
      new QuietFetcher(),
    )
    val request = Request.get("http://127.0.0.1/v1/hubs")
    val caughtInterrupt = intercept[InterruptedException](interruptedServer.route(request))
    assert(caughtInterrupt eq interrupted)

    val fatal = new LinkageError("fatal route error")
    val fatalServer = ApiFixture.platform(
      new FailingListHubsStore(fatal),
      new SequenceIds,
      new PrometheusTextParser(),
      new QuietFetcher(),
    )
    val caughtFatal = intercept[LinkageError](fatalServer.route(request))
    assert(caughtFatal eq fatal)
  }

  test("ServerLifecycle close winning before promoteRunning stops once and keeps ready held until executeStop finishes") {
    val beforePromote = new CountDownLatch(1)
    val releasePromote = new CountDownLatch(1)
    val stopEntered = new CountDownLatch(1)
    val releaseStop = new CountDownLatch(1)
    val stopCalls = new AtomicInteger(0)
    lazy val stub: StubHttpServer = new StubHttpServer(
      ready = new CancelHookRxVar(
        OnNext(stub),
        onCancel = () => {
          beforePromote.countDown()
          val _ = releasePromote.await(5L, TimeUnit.SECONDS)
        },
      ),
      onStop = () => {
        if stopCalls.incrementAndGet() == 1 then
          stopEntered.countDown()
          val _ = releaseStop.await(5L, TimeUnit.SECONDS)
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)

    val ownerError = new AtomicReference[Throwable]()
    val owner = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => ownerError.set(failure)
    })
    val peerError = new AtomicReference[Throwable]()
    val peerDone = new CountDownLatch(1)
    val peer = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => peerError.set(failure)
      finally peerDone.countDown()
    })
    val closerError = new AtomicReference[Throwable]()
    val closer = new Thread(() => {
      try lifecycle.close()
      catch case failure: Throwable => closerError.set(failure)
    })

    try
      owner.start()
      assert(beforePromote.await(5L, TimeUnit.SECONDS))

      peer.start()
      awaitThreadWaiting(peer)

      closer.start()
      assert(stopEntered.await(5L, TimeUnit.SECONDS))

      releasePromote.countDown()
      owner.join(5_000L)
      assert(!owner.isAlive)
      val ownerClosed = ownerError.get() match
        case closed: IllegalStateException => closed
        case other                         => fail(s"Expected IllegalStateException for owner, got $other.")
      assert(ownerClosed.getMessage == "The server is closed.")
      assert(stopCalls.get() == 1)
      assert(!peerDone.await(50L, TimeUnit.MILLISECONDS))

      releaseStop.countDown()
      closer.join(5_000L)
      peer.join(5_000L)
      assert(!closer.isAlive)
      assert(!peer.isAlive)
      assert(closerError.get() == null)
      val peerClosed = peerError.get() match
        case closed: IllegalStateException => closed
        case other                         => fail(s"Expected IllegalStateException for peer, got $other.")
      assert(peerClosed.getMessage == "The server is closed.")
      assert(stopCalls.get() == 1)
    finally
      releasePromote.countDown()
      releaseStop.countDown()
      owner.join(5_000L)
      closer.join(5_000L)
      peer.join(5_000L)
  }

  test("ServerLifecycle peer start arriving during RollingBack succeeds once rollback returns to Idle") {
    val bindError = new IOException("transient bind failure")
    val rollbackEntered = new CountDownLatch(1)
    val releaseRollback = new CountDownLatch(1)
    val bindAttempts = new AtomicInteger(0)
    val healthyStopCalls = new AtomicInteger(0)
    val failingStub = new StubHttpServer(
      ready = Rx.exception(bindError),
      onStop = () => {
        rollbackEntered.countDown()
        val _ = releaseRollback.await(5L, TimeUnit.SECONDS)
      },
    )
    lazy val healthyStub: StubHttpServer = new StubHttpServer(
      ready = Rx.single(healthyStub),
      onStop = () => { val _ = healthyStopCalls.incrementAndGet() },
      port = 18081,
    )
    val lifecycle = ServerLifecycle.withBinder(
      () =>
        if bindAttempts.incrementAndGet() == 1 then failingStub
        else healthyStub,
      5L,
      TimeUnit.SECONDS,
    )

    val ownerError = new AtomicReference[Throwable]()
    val owner = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => ownerError.set(failure)
    })
    val peerError = new AtomicReference[Throwable]()
    val peerDone = new CountDownLatch(1)
    val peer = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => peerError.set(failure)
      finally peerDone.countDown()
    })

    try
      owner.start()
      assert(rollbackEntered.await(5L, TimeUnit.SECONDS))

      peer.start()
      awaitThreadWaiting(peer)
      assert(bindAttempts.get() == 1)
      assert(!peerDone.await(50L, TimeUnit.MILLISECONDS))

      releaseRollback.countDown()
      owner.join(5_000L)
      peer.join(5_000L)
      assert(!owner.isAlive)
      assert(!peer.isAlive)
      assert(ownerError.get() eq bindError)
      assert(peerError.get() == null)
      assert(bindAttempts.get() == 2)
      assert(lifecycle.localPort == 18081)
    finally
      releaseRollback.countDown()
      owner.join(5_000L)
      peer.join(5_000L)
      lifecycle.close()
    assert(healthyStopCalls.get() == 1)
  }

  test("ServerLifecycle fatal Error from server.stop() during rollback still releases latches via completeRollback") {
    val bindError = new IOException("bind failed")
    val fatalStop = new LinkageError("fatal rollback stop")
    val rollbackEntered = new CountDownLatch(1)
    val releaseRollback = new CountDownLatch(1)
    val stub = new StubHttpServer(
      ready = Rx.exception(bindError),
      onStop = () => {
        rollbackEntered.countDown()
        val _ = releaseRollback.await(5L, TimeUnit.SECONDS)
        throw fatalStop
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)

    val ownerError = new AtomicReference[Throwable]()
    val owner = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => ownerError.set(failure)
    })
    val peerError = new AtomicReference[Throwable]()
    val peer = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => peerError.set(failure)
    })
    val closerError = new AtomicReference[Throwable]()
    val closer = new Thread(() => {
      try lifecycle.close()
      catch case failure: Throwable => closerError.set(failure)
    })

    try
      owner.start()
      assert(rollbackEntered.await(5L, TimeUnit.SECONDS))

      peer.start()
      awaitThreadWaiting(peer)

      closer.start()
      awaitThreadWaiting(closer)

      releaseRollback.countDown()
      owner.join(5_000L)
      closer.join(5_000L)
      peer.join(5_000L)
      assert(!owner.isAlive)
      assert(!closer.isAlive)
      assert(!peer.isAlive)
      assert(ownerError.get() eq fatalStop)
      assert(closerError.get() == null)
      val peerClosed = peerError.get() match
        case closed: IllegalStateException => closed
        case other                         => fail(s"Expected IllegalStateException for peer, got $other.")
      assert(peerClosed.getMessage == "The server is closed.")
      val portErr = intercept[IllegalStateException](lifecycle.localPort)
      assert(portErr.getMessage == "The server is not started.")
    finally
      releaseRollback.countDown()
      owner.join(5_000L)
      closer.join(5_000L)
      peer.join(5_000L)
  }

  test("ServerLifecycle server.stop() throwing during close() still transitions Closing to Closed and releases latches") {
    val beforePromote = new CountDownLatch(1)
    val releasePromote = new CountDownLatch(1)
    val stopStarted = new CountDownLatch(1)
    val releaseStop = new CountDownLatch(1)
    val stopCalls = new AtomicInteger(0)
    val stopFailure = new RuntimeException("stop failed during close")
    lazy val stub: StubHttpServer = new StubHttpServer(
      ready = new CancelHookRxVar(
        OnNext(stub),
        onCancel = () => {
          beforePromote.countDown()
          val _ = releasePromote.await(5L, TimeUnit.SECONDS)
        },
      ),
      onStop = () => {
        val _ = stopCalls.incrementAndGet()
        stopStarted.countDown()
        val _ = releaseStop.await(5L, TimeUnit.SECONDS)
        throw stopFailure
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)

    val ownerError = new AtomicReference[Throwable]()
    val owner = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => ownerError.set(failure)
    })
    val peerError = new AtomicReference[Throwable]()
    val peer = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => peerError.set(failure)
    })
    val firstCloseError = new AtomicReference[Throwable]()
    val firstClose = new Thread(() => {
      try lifecycle.close()
      catch case failure: Throwable => firstCloseError.set(failure)
    })
    val secondCloseError = new AtomicReference[Throwable]()
    val secondClose = new Thread(() => {
      try lifecycle.close()
      catch case failure: Throwable => secondCloseError.set(failure)
    })

    try
      owner.start()
      assert(beforePromote.await(5L, TimeUnit.SECONDS))

      peer.start()
      awaitThreadWaiting(peer)

      firstClose.start()
      assert(stopStarted.await(5L, TimeUnit.SECONDS))

      secondClose.start()
      awaitThreadWaiting(secondClose)

      releaseStop.countDown()
      firstClose.join(5_000L)
      secondClose.join(5_000L)
      peer.join(5_000L)
      assert(!firstClose.isAlive)
      assert(!secondClose.isAlive)
      assert(!peer.isAlive)
      assert(firstCloseError.get() eq stopFailure)
      assert(secondCloseError.get() == null)
      val peerClosed = peerError.get() match
        case closed: IllegalStateException => closed
        case other                         => fail(s"Expected IllegalStateException for peer, got $other.")
      assert(peerClosed.getMessage == "The server is closed.")

      releasePromote.countDown()
      owner.join(5_000L)
      assert(!owner.isAlive)
      val ownerClosed = ownerError.get() match
        case closed: IllegalStateException => closed
        case other                         => fail(s"Expected IllegalStateException for owner, got $other.")
      assert(ownerClosed.getMessage == "The server is closed.")

      lifecycle.close()
      assert(stopCalls.get() == 1)
      val startAfterClose = intercept[IllegalStateException](lifecycle.start())
      assert(startAfterClose.getMessage == "The server is closed.")
      val portAfterClose = intercept[IllegalStateException](lifecycle.localPort)
      assert(portAfterClose.getMessage == "The server is not started.")
    finally
      releaseStop.countDown()
      releasePromote.countDown()
      firstClose.join(5_000L)
      secondClose.join(5_000L)
      peer.join(5_000L)
      owner.join(5_000L)
  }

  test("ServerLifecycle synchronous throw from bindServer leaves state Idle and retryable") {
    val bindError = new IOException("synchronous bind failure")
    val bindAttempts = new AtomicInteger(0)
    val stopCalls = new AtomicInteger(0)
    lazy val healthyStub: StubHttpServer = new StubHttpServer(
      ready = Rx.single(healthyStub),
      onStop = () => { val _ = stopCalls.incrementAndGet() },
      port = 18082,
    )
    val lifecycle = ServerLifecycle.withBinder(
      () =>
        if bindAttempts.incrementAndGet() == 1 then throw bindError
        else healthyStub,
      5L,
      TimeUnit.SECONDS,
    )

    val thrown = intercept[IOException](lifecycle.start())
    assert(thrown eq bindError)
    val portBeforeRetry = intercept[IllegalStateException](lifecycle.localPort)
    assert(portBeforeRetry.getMessage == "The server is not started.")

    try
      lifecycle.start()
      assert(bindAttempts.get() == 2)
      assert(lifecycle.localPort == 18082)
    finally lifecycle.close()
    assert(stopCalls.get() == 1)
  }

  test("ServerLifecycle keeps peer start blocked until executeStop finishes when server.stop() emits OnFailure") {
    val bindError = new IOException("stop aborted bind")
    val subscribed = new CountDownLatch(1)
    val stopBlocked = new CountDownLatch(1)
    val releaseStop = new CountDownLatch(1)
    val stopCalls = new AtomicInteger(0)
    val stopFinished = new AtomicBoolean(false)
    val source = Rx.variable[Option[Throwable]](None)
    val stub = new StubHttpServer(
      ready = source.flatMap {
        case None =>
          subscribed.countDown()
          Rx.empty
        case Some(err) => Rx.exception(err)
      },
      onStop = () => {
        val _ = stopCalls.incrementAndGet()
        source.set(Some(bindError))
        stopBlocked.countDown()
        val _ = releaseStop.await(5L, TimeUnit.SECONDS)
        stopFinished.set(true)
      },
    )
    val lifecycle = ServerLifecycle.withBinder(() => stub, 5L, TimeUnit.SECONDS)

    val ownerError = new AtomicReference[Throwable]()
    val owner = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => ownerError.set(failure)
    })
    val peerError = new AtomicReference[Throwable]()
    val peerObservedFinished = new AtomicBoolean(false)
    val peerDone = new CountDownLatch(1)
    val peer = new Thread(() => {
      try lifecycle.start()
      catch case failure: Throwable => peerError.set(failure)
      finally
        peerObservedFinished.set(stopFinished.get())
        peerDone.countDown()
    })
    val closerError = new AtomicReference[Throwable]()
    val closer = new Thread(() => {
      try lifecycle.close()
      catch case failure: Throwable => closerError.set(failure)
    })

    try
      owner.start()
      assert(subscribed.await(5L, TimeUnit.SECONDS))

      peer.start()
      awaitThreadWaiting(peer)

      closer.start()
      assert(stopBlocked.await(5L, TimeUnit.SECONDS))

      owner.join(5_000L)
      assert(!owner.isAlive)
      val ownerClosed = ownerError.get() match
        case closed: IllegalStateException => closed
        case other                         => fail(s"Expected IllegalStateException for owner, got $other.")
      assert(ownerClosed.getMessage == "The server is closed.")
      assert(ownerClosed.getCause eq bindError)
      assert(stopCalls.get() == 1)
      assert(!peerDone.await(50L, TimeUnit.MILLISECONDS))

      releaseStop.countDown()
      closer.join(5_000L)
      peer.join(5_000L)
      assert(!closer.isAlive)
      assert(!peer.isAlive)
      assert(closerError.get() == null)
      val peerClosed = peerError.get() match
        case closed: IllegalStateException => closed
        case other                         => fail(s"Expected IllegalStateException for peer, got $other.")
      assert(peerClosed.getMessage == "The server is closed.")
      assert(peerObservedFinished.get())
      assert(stopCalls.get() == 1)
    finally
      releaseStop.countDown()
      source.set(Some(bindError))
      owner.join(5_000L)
      closer.join(5_000L)
      peer.join(5_000L)
  }

  test("PlatformServer.route propagates FiberCancelledException without converting it to 500") {
    val cancelled = new FiberCancelledException()
    val server = ApiFixture.platform(
      new FailingListHubsStore(cancelled),
      new SequenceIds,
      new PrometheusTextParser(),
      new QuietFetcher(),
    )
    val request = Request.get("http://127.0.0.1/v1/hubs")
    val caught = intercept[FiberCancelledException](server.route(request))
    assert(caught eq cancelled)
  }

  test("ServerReadiness guards against self-suppression when cancel or stop rethrows the primary failure") {
    val sharedCancelError = new IOException("shared bind and cancel error")
    val cancelStub = new StubHttpServer(
      ready = new CancelFailingRxVar(OnFailure(sharedCancelError), sharedCancelError),
      onStop = () => (),
    )
    val caughtCancel = intercept[IOException](ServerReadiness.subscribeAndAwait(cancelStub, 5L, TimeUnit.SECONDS))
    assert(caughtCancel eq sharedCancelError)
    assert(caughtCancel.getSuppressed.isEmpty)

    val sharedStopError = new IOException("shared bind and stop error")
    val stopCalls = new AtomicInteger(0)
    val stopStub = new StubHttpServer(
      ready = Rx.exception(sharedStopError),
      onStop = () => {
        val _ = stopCalls.incrementAndGet()
        throw sharedStopError
      },
    )
    ServerReadiness.stopSuppressing(stopStub, sharedStopError)
    assert(stopCalls.get() == 1)
    assert(sharedStopError.getSuppressed.isEmpty)

    val lifecycle = ServerLifecycle.withBinder(() => stopStub, 5L, TimeUnit.SECONDS)
    val caughtStop = intercept[IOException](lifecycle.start())
    assert(caughtStop eq sharedStopError)
    assert(stopCalls.get() == 2)
    assert(caughtStop.getSuppressed.isEmpty)
  }

  test("ServerLifecycle sequential start calls are idempotent and bind only once") {
    val bindAttempts = new AtomicInteger(0)
    val stopCalls = new AtomicInteger(0)
    lazy val stub: StubHttpServer = new StubHttpServer(
      ready = Rx.single(stub),
      onStop = () => { val _ = stopCalls.incrementAndGet() },
      port = 18083,
    )
    val lifecycle = ServerLifecycle.withBinder(
      () => {
        val _ = bindAttempts.incrementAndGet()
        stub
      },
      5L,
      TimeUnit.SECONDS,
    )
    try
      lifecycle.start()
      lifecycle.start()
      assert(bindAttempts.get() == 1)
      assert(lifecycle.localPort == 18083)
    finally lifecycle.close()
    assert(stopCalls.get() == 1)
  }

  private def awaitThreadWaiting(thread: Thread): Unit =
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L)
    while thread.getState != Thread.State.WAITING && System.nanoTime() < deadline do
      LockSupport.parkNanos(TimeUnit.MICROSECONDS.toNanos(100L))
    assert(thread.getState == Thread.State.WAITING)

  private final class FailingListHubsStore(failure: Throwable) extends ReadingStore:
    def listHubs(after: Option[HubId], limit: Int): Vector[HubRecord] = throw failure
    def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[HubInsertError, HubRecord] = unused
    def findHub(id: HubId): Option[HubRecord] = unused
    def updateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant): Option[HubRecord] = unused
    def deleteHub(id: HubId, policy: DeletePolicy): DeleteResult = unused
    def findSensor(hubId: HubId, sensorId: SensorId): Option[SensorRecord] = unused
    def listSensors(hubId: HubId, after: Option[SensorId], limit: Int): Vector[SensorRecord] = unused
    def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord] = unused
    def findSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId): Option[SampleRecord] = unused
    def listSamples(query: SampleQuery): Vector[SampleRecord] = unused
    def findScrape(hubId: HubId, scrapeId: ResourceId): Option[ScrapeRecord] = unused
    def listScrapes(hubId: HubId, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] = unused
    def commitScrape(commit: ScrapeCommit, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeRecord = unused
    def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim = unused
    def abandonIdempotency(key: String): Unit = ()
    def completeIdempotency(write: IdempotencyWrite): Unit = ()
    def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit = ()
    def findCursor(token: String): Option[PageCursor] = unused
    private def unused: Nothing = throw new UnsupportedOperationException("unused")

  private final class CancelFailingRxVar(event: RxEvent, onCancelError: Throwable) extends RxVar[HttpServer](null):
    override def foreachEvent[U](effect: RxEvent => U): Cancelable =
      val _ = effect(event)
      Cancelable(() => throw onCancelError)

  private final class CancelHookRxVar(event: RxEvent, onCancel: () => Unit) extends RxVar[HttpServer](null):
    override def foreachEvent[U](effect: RxEvent => U): Cancelable =
      val _ = effect(event)
      Cancelable(() => onCancel())

  private final class StubHttpServer(ready: => Rx[HttpServer], onStop: () => Unit, port: Int = 0) extends HttpServer:
    override def whenReady: Rx[HttpServer] = ready
    override def localAddress: String = s"127.0.0.1:$port"
    override def localPort: Int = port
    override def isRunning: Boolean = true
    override def stop(): Unit = onStop()
    override def awaitTermination(): Unit = ()

package com.worxbend.chillmate.platform

import com.worxbend.chillmate.platform.config.DatabaseConfig
import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.http.PlatformServer
import com.worxbend.chillmate.platform.scrape.MetricsRead
import com.worxbend.chillmate.platform.store.ReadingStore
import com.worxbend.chillmate.platform.store.ScrapeStore

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.postgresql.ds.PGSimpleDataSource
import scala.util.Try
import scala.util.Using
import wvlet.uni.design.Design
import wvlet.uni.design.DesignException
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.test.UniTest

/** Builds the production Design, so a broken binding fails here and not at process start. */
class ApiDesignTest extends UniTest:
  test("the production design starts the server on a free port and stops it on session end") {
    val unconnected = new PGSimpleDataSource()
    val realClient = MetricsRead.sync()
    val closeCount = new AtomicInteger(0)
    val trackedClient = new DelegatingSyncClient(realClient, () => { val _ = closeCount.incrementAndGet() })
    val design = ApiDesign.design(ServerConfig(0), ApiFixture.clock, new SequenceIds, unconnected, trackedClient)
    val started =
      try
        design.run[PlatformServer, PlatformServer] { server =>
          assert(server.localPort > 0)
          assert(closeCount.get() == 0)
          server
        }
      finally
        if closeCount.get() == 0 then realClient.close()
    val _ = intercept[IllegalStateException](started.localPort)
    assert(closeCount.get() == 1)
  }

  test("the production design closes PlatformServer before closing HttpSyncClient") {
    val serverRef = new AtomicReference[PlatformServer]()
    val serverAlreadyClosed = new AtomicBoolean(false)
    val closeCount = new AtomicInteger(0)
    val recordingClient = new RecordingSyncClient(() => {
      closeCount.incrementAndGet()
      val server = serverRef.get()
      val portFailedWithIllegalState =
        server != null && Try(server.localPort).failed.toOption.exists(_.isInstanceOf[IllegalStateException])
      serverAlreadyClosed.set(portFailedWithIllegalState)
    })
    val design = ApiDesign.design(
      ServerConfig(0),
      ApiFixture.clock,
      new SequenceIds,
      new PGSimpleDataSource(),
      recordingClient,
    )
    design.run[PlatformServer, Unit] { server =>
      serverRef.set(server)
      assert(server.localPort > 0)
      assert(closeCount.get() == 0)
    }
    assert(closeCount.get() == 1)
    assert(serverAlreadyClosed.get())
  }

  test("the production design aliases ScrapeStore to the singleton ReadingStore") {
    val closeCount = new AtomicInteger(0)
    val client = new RecordingSyncClient(() => {
      val _ = closeCount.incrementAndGet()
    })
    val design = ApiDesign.design(
      ServerConfig(0),
      ApiFixture.clock,
      new SequenceIds,
      new PGSimpleDataSource(),
      client,
    )
    design.withSession { session =>
      val readingStore = session.build[ReadingStore]
      val scrapeStore = session.build[ScrapeStore]
      assert(scrapeStore eq readingStore)
    }
    assert(closeCount.get() == 1)
  }

  test("Main.dataSource configures bounded connect and socket timeouts") {
    val source = Main.dataSource(DatabaseConfig("db.internal", 5433, "chillmate", "writer", "secret"))
    assert(source.getServerNames.toSeq == Seq("db.internal"))
    assert(source.getPortNumbers.toSeq == Seq(5433))
    assert(source.getDatabaseName == "chillmate")
    assert(source.getUser == "writer")
    assert(source.getPassword == "secret")
    assert(source.getConnectTimeout == 5)
    assert(source.getSocketTimeout == 15)
  }

  test("Main.runWithClient closes the client if design.run fails before session hooks register") {
    val closeCount = new AtomicInteger(0)
    val primary = new IllegalStateException("design failed before session start")
    val secondary = new RuntimeException("client close failed")
    val client = new RecordingSyncClient(() => {
      closeCount.incrementAndGet()
      throw secondary
    })
    val thrown =
      try
        Main.runWithClient(client, throw primary)(() => ())
        fail("Expected runWithClient to rethrow primary failure.")
      catch case failure: IllegalStateException => failure
    assert(thrown eq primary)
    assert(closeCount.get() == 1)
    assert(thrown.getSuppressed.toSeq == Seq(secondary))
  }

  test("Main.runWithClient exits cleanly and closes the client once when awaitStop returns") {
    val closeCount = new AtomicInteger(0)
    val client = new RecordingSyncClient(() => {
      val _ = closeCount.incrementAndGet()
    })
    val design = ApiDesign.design(
      ServerConfig(0),
      ApiFixture.clock,
      new SequenceIds,
      new PGSimpleDataSource(),
      client,
    )
    Main.runWithClient(client, design)(() => ())
    assert(closeCount.get() == 1)
  }

  test("Main.runWithClient closes the client if Design.empty fails before hooks register") {
    val closeCount = new AtomicInteger(0)
    val client = new RecordingSyncClient(() => {
      val _ = closeCount.incrementAndGet()
    })
    val empty = Design.empty
    val caught = intercept[DesignException](Main.runWithClient(client, empty)(() => ()))
    assert(caught.getMessage.contains("PlatformServer"))
    assert(closeCount.get() == 1)
  }

  test("Main.runWithClient closes HttpSyncClient strictly once when PlatformServer bind fails") {
    Using.resource(new ServerSocket(0, 1, InetAddress.getByName(PlatformServer.LoopbackHost))) { occupant =>
      val closeCount = new AtomicInteger(0)
      val awaitCalled = new AtomicBoolean(false)
      val client = new RecordingSyncClient(() => {
        val _ = closeCount.incrementAndGet()
      })
      val design = ApiDesign.design(
        ServerConfig(occupant.getLocalPort),
        ApiFixture.clock,
        new SequenceIds,
        new PGSimpleDataSource(),
        client,
      )
      val thrown =
        try
          Main.runWithClient(client, design)(() => awaitCalled.set(true))
          fail("Expected bind failure.")
        catch case failure: Throwable => failure
      assert(!awaitCalled.get())
      assert(thrown.isInstanceOf[java.net.BindException] || thrown.getCause.isInstanceOf[java.net.BindException])
      assert(closeCount.get() == 1)
    }
  }

  test("Main.runWithClient closes the client strictly once on post-start NonFatal, InterruptedException, and Error") {
    val failures: Seq[Throwable] = Seq(
      new RuntimeException("post-start failure"),
      new InterruptedException("post-start interrupt"),
      new LinkageError("post-start fatal"),
    )
    failures.foreach { primary =>
      val closeCount = new AtomicInteger(0)
      val client = new RecordingSyncClient(() => {
        val _ = closeCount.incrementAndGet()
      })
      val design = ApiDesign.design(
        ServerConfig(0),
        ApiFixture.clock,
        new SequenceIds,
        new PGSimpleDataSource(),
        client,
      )
      val thrown =
        try
          Main.runWithClient(client, design)(() => throw primary)
          fail(s"Expected runWithClient to rethrow $primary.")
        catch case failure: Throwable => failure
      assert(thrown eq primary)
      assert(closeCount.get() == 1)
    }
  }

  test("Main.runWithClient closes the client once on pre-session InterruptedException and Error, suppressing only NonFatal close errors") {
    val preSessionFailures: Seq[Throwable] = Seq(
      new InterruptedException("pre-session interrupt"),
      new LinkageError("pre-session fatal"),
    )
    preSessionFailures.foreach { primary =>
      val closeCount = new AtomicInteger(0)
      val secondary = new RuntimeException("close failed")
      val client = new RecordingSyncClient(() => {
        val _ = closeCount.incrementAndGet()
        throw secondary
      })
      val thrown =
        try
          Main.runWithClient(client, throw primary)(() => ())
          fail(s"Expected runWithClient to rethrow $primary.")
        catch case failure: Throwable => failure
      assert(thrown eq primary)
      assert(closeCount.get() == 1)
      assert(thrown.getSuppressed.toSeq == Seq(secondary))
    }

    val fatalCloseCount = new AtomicInteger(0)
    val primary = new IllegalStateException("design failed")
    val fatalClose = new LinkageError("fatal close error")
    val client = new RecordingSyncClient(() => {
      val _ = fatalCloseCount.incrementAndGet()
      throw fatalClose
    })
    val thrown =
      try
        Main.runWithClient(client, throw primary)(() => ())
        fail("Expected fatal close error to propagate.")
      catch case failure: Throwable => failure
    assert(thrown eq fatalClose)
    assert(fatalCloseCount.get() == 1)
  }

  test("Main.awaitStop and runWithInterruptTracking keep interrupt clear during shutdown and restore it after") {
    val closeCount = new AtomicInteger(0)
    val clientCloseInterrupted = new AtomicBoolean(true)
    val serverCloseInterrupted = new AtomicBoolean(true)
    val awaitEntered = new CountDownLatch(1)
    val stop = new CountDownLatch(1)
    val hook = new Thread(() => (), "test-unused-shutdown-hook")
    val client = new RecordingSyncClient(() => {
      val _ = closeCount.incrementAndGet()
      clientCloseInterrupted.set(Thread.currentThread().isInterrupted)
    })
    val design = ApiDesign
      .design(
        ServerConfig(0),
        ApiFixture.clock,
        new SequenceIds,
        new PGSimpleDataSource(),
        client,
      )
      .bindSingleton[PlatformServer]
      .onStart(_.start())
      .beforeShutdown { server =>
        serverCloseInterrupted.set(Thread.currentThread().isInterrupted)
        server.close()
      }
      .onShutdown(_.close())

    val interruptedAfter = new AtomicBoolean(false)
    val failureRef = new AtomicReference[Throwable]()
    val worker = new Thread(() => {
      try
        Main.runWithInterruptTracking(client, design) { () =>
          awaitEntered.countDown()
          Main.awaitStop(stop, hook)
        }
        interruptedAfter.set(Thread.currentThread().isInterrupted)
      catch case failure: Throwable => failureRef.set(failure)
    })
    worker.start()
    assert(awaitEntered.await(5L, TimeUnit.SECONDS))
    worker.interrupt()
    worker.join(5_000L)
    assert(!worker.isAlive)
    assert(failureRef.get() == null)
    assert(closeCount.get() == 1)
    assert(!serverCloseInterrupted.get())
    assert(!clientCloseInterrupted.get())
    assert(interruptedAfter.get())
  }

  test("Main.runWithClient clears interrupt flag during shutdown and restores it on normal and error exits") {
    val normalClientInterrupted = new AtomicBoolean(true)
    val normalClient = new RecordingSyncClient(() => {
      normalClientInterrupted.set(Thread.currentThread().isInterrupted)
    })
    val normalDesign = ApiDesign.design(
      ServerConfig(0),
      ApiFixture.clock,
      new SequenceIds,
      new PGSimpleDataSource(),
      normalClient,
    )
    val normalInterruptedAfter = new AtomicBoolean(false)
    val normalWorker = new Thread(() => {
      Main.runWithClient(normalClient, normalDesign)(() => Thread.currentThread().interrupt())
      normalInterruptedAfter.set(Thread.currentThread().isInterrupted)
    })
    normalWorker.start()
    normalWorker.join(5_000L)
    assert(!normalWorker.isAlive)
    assert(!normalClientInterrupted.get())
    assert(normalInterruptedAfter.get())

    val failingClientInterrupted = new AtomicBoolean(true)
    val failingClient = new RecordingSyncClient(() => {
      failingClientInterrupted.set(Thread.currentThread().isInterrupted)
    })
    val failingDesign = ApiDesign.design(
      ServerConfig(0),
      ApiFixture.clock,
      new SequenceIds,
      new PGSimpleDataSource(),
      failingClient,
    )
    val primary = new RuntimeException("stop callback failed while interrupted")
    val caught = new AtomicReference[Throwable]()
    val failingInterruptedAfter = new AtomicBoolean(false)
    val failingWorker = new Thread(() => {
      try
        Main.runWithClient(failingClient, failingDesign) { () =>
          Thread.currentThread().interrupt()
          throw primary
        }
      catch
        case failure: Throwable =>
          failingInterruptedAfter.set(Thread.currentThread().isInterrupted)
          caught.set(failure)
    })
    failingWorker.start()
    failingWorker.join(5_000L)
    assert(!failingWorker.isAlive)
    assert(caught.get() eq primary)
    assert(!failingClientInterrupted.get())
    assert(failingInterruptedAfter.get())
  }

  test("Main.awaitStop returns false, keeps interrupt clear, and removes the shutdown hook on normal countdown") {
    val stop = new CountDownLatch(1)
    val entered = new CountDownLatch(1)
    val hook = new Thread(() => (), "test-normal-stop-hook")
    val stopInterrupted = new AtomicReference[Option[Boolean]](None)
    val interruptedAfter = new AtomicBoolean(true)
    val failureRef = new AtomicReference[Throwable]()
    val worker = new Thread(() => {
      try
        entered.countDown()
        stopInterrupted.set(Some(Main.awaitStop(stop, hook)))
        interruptedAfter.set(Thread.currentThread().isInterrupted)
      catch case failure: Throwable => failureRef.set(failure)
    })
    worker.start()
    assert(entered.await(5L, TimeUnit.SECONDS))
    stop.countDown()
    worker.join(5_000L)
    assert(!worker.isAlive)
    assert(failureRef.get() == null)
    assert(stopInterrupted.get() == Some(false))
    assert(!interruptedAfter.get())
    assert(!Runtime.getRuntime.removeShutdownHook(hook))
  }

  test("Main.runWithClient avoids self-suppression when client.close rethrows the primary failure") {
    val closeCount = new AtomicInteger(0)
    val shared = new IllegalStateException("shared design and close failure")
    val client = new RecordingSyncClient(() => {
      val _ = closeCount.incrementAndGet()
      throw shared
    })
    val thrown = intercept[IllegalStateException](Main.runWithClient(client, throw shared)(() => ()))
    assert(thrown eq shared)
    assert(closeCount.get() == 1)
    assert(thrown.getSuppressed.isEmpty)
  }

  private final class DelegatingSyncClient(delegate: HttpSyncClient, onClose: () => Unit) extends HttpSyncClient:
    override def config: HttpClientConfig = delegate.config
    override def send(request: Request): Response = delegate.send(request)
    override def noRetry: HttpSyncClient = delegate.noRetry
    override def withMaxRetry(maxRetry: Int): HttpSyncClient = delegate.withMaxRetry(maxRetry)
    override def withConfig(newConfig: HttpClientConfig): HttpSyncClient = delegate.withConfig(newConfig)
    override def close(): Unit =
      onClose()
      delegate.close()

  private final class RecordingSyncClient(onClose: () => Unit) extends HttpSyncClient:
    override def config: HttpClientConfig = HttpClientConfig()
    override def send(request: Request): Response = throw UnsupportedOperationException("unused in lifecycle test")
    override def noRetry: HttpSyncClient = this
    override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
    override def withConfig(newConfig: HttpClientConfig): HttpSyncClient = this
    override def close(): Unit = onClose()

package com.worxbend.chillmate.platform.dashuni

import com.worxbend.chillmate.platform.dash.DashView
import com.worxbend.chillmate.platform.dash.GaugeReading
import com.worxbend.chillmate.platform.dash.HubCard
import com.worxbend.chillmate.platform.dash.HubName
import com.worxbend.chillmate.platform.dash.OriginChoice
import com.worxbend.chillmate.platform.dash.SensorCard

import wvlet.uni.cli.TerminalIO
import wvlet.uni.cli.TerminalSize
import wvlet.uni.cli.launcher.Launcher
import wvlet.uni.cli.term.TerminalConfig
import wvlet.uni.cli.term.TerminalEmulator
import wvlet.uni.http.Http
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Cancelable
import wvlet.uni.rx.Rx
import wvlet.uni.test.UniTest

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import scala.jdk.CollectionConverters.*

class DashSessionTest extends UniTest:
  test("a tty screen shows the gauge and r reloads") {
    val loads = new AtomicInteger
    val io = TerminalIO.inMemory(
      Seq("r".getBytes(StandardCharsets.UTF_8), "q".getBytes(StandardCharsets.UTF_8)),
      TerminalSize(80, 24),
      true
    )
    DashSession.run(io, () => DashSessionTest.view(loads.incrementAndGet()), DashSessionTest.boldTitle)
    assert(io.output.contains("\u001b[1mchillmate\u001b[0m"))
    val term = TerminalEmulator(TerminalConfig().withSize(80, 24))
    term.write(io.output)
    val shown = term.screen.text
    assert(shown.contains("chillmate"))
    assert(shown.contains("hall-2"))
    assert(!shown.contains("hall-1"))
    assert(shown.contains("living-room"))
    assert(shown.contains("23.4"))
    assert(shown.contains("q quit    r reload"))
    assert(loads.get() == 2)
  }

  test("Ctrl-C and Ctrl-D quit a tty session") {
    Seq(Array[Byte](3), Array[Byte](4)).foreach { keyByte =>
      val loads = new AtomicInteger
      val io = TerminalIO.inMemory(
        Seq(keyByte, "r".getBytes(StandardCharsets.UTF_8)),
        TerminalSize(80, 24),
        true
      )
      DashSession.run(io, () => DashSessionTest.view(loads.incrementAndGet()), DashSessionTest.boldTitle)
      assert(loads.get() == 1)
      assert(io.output.contains("\u001b[?25l"))
      assert(io.output.contains("\u001b[?25h"))
    }
  }

  test("uppercase Q quits and uppercase R reloads") {
    val quitLoads = new AtomicInteger
    val quitIo = TerminalIO.inMemory(
      Seq("Q".getBytes(StandardCharsets.UTF_8), "r".getBytes(StandardCharsets.UTF_8)),
      TerminalSize(80, 24),
      true
    )
    DashSession.run(quitIo, () => DashSessionTest.view(quitLoads.incrementAndGet()), DashSessionTest.boldTitle)
    assert(quitLoads.get() == 1)

    val reloadLoads = new AtomicInteger
    val reloadIo = TerminalIO.inMemory(
      Seq("R".getBytes(StandardCharsets.UTF_8), "Q".getBytes(StandardCharsets.UTF_8)),
      TerminalSize(80, 24),
      true
    )
    DashSession.run(reloadIo, () => DashSessionTest.view(reloadLoads.incrementAndGet()), DashSessionTest.boldTitle)
    val term = TerminalEmulator(TerminalConfig().withSize(80, 24))
    term.write(reloadIo.output)
    val shown = term.screen.text
    assert(reloadLoads.get() == 2)
    assert(shown.contains("hall-2"))
    assert(!shown.contains("hall-1"))
  }

  test("unknown keys do not reload or quit") {
    val loads = new AtomicInteger
    val io = TerminalIO.inMemory(
      Seq(
        "x".getBytes(StandardCharsets.UTF_8),
        " ".getBytes(StandardCharsets.UTF_8),
        "\u001b[A".getBytes(StandardCharsets.UTF_8),
        "r".getBytes(StandardCharsets.UTF_8),
        "q".getBytes(StandardCharsets.UTF_8)
      ),
      TerminalSize(80, 24),
      true
    )
    DashSession.run(io, () => DashSessionTest.view(loads.incrementAndGet()), DashSessionTest.boldTitle)
    val term = TerminalEmulator(TerminalConfig().withSize(80, 24))
    term.write(io.output)
    val shown = term.screen.text
    assert(loads.get() == 2)
    assert(shown.contains("hall-2"))
    assert(!shown.contains("hall-1"))
  }

  test("EOF exits a tty session cleanly and restores the cursor") {
    val emptyChunkLoads = new AtomicInteger
    val emptyChunkIo = TerminalIO.inMemory(
      Seq(Array.emptyByteArray, "r".getBytes(StandardCharsets.UTF_8)),
      TerminalSize(80, 24),
      true
    )
    DashSession.run(
      emptyChunkIo,
      () => DashSessionTest.view(emptyChunkLoads.incrementAndGet()),
      DashSessionTest.boldTitle
    )
    assert(emptyChunkLoads.get() == 1)
    assert(emptyChunkIo.output.contains("\u001b[?25h"))

    val noInputLoads = new AtomicInteger
    val noInputIo = TerminalIO.inMemory(Seq.empty, TerminalSize(80, 24), true)
    DashSession.run(
      noInputIo,
      () => DashSessionTest.view(noInputLoads.incrementAndGet()),
      DashSessionTest.boldTitle
    )
    assert(noInputLoads.get() == 1)
    assert(noInputIo.output.contains("\u001b[?25h"))
  }

  test("ClearHome is emitted outside tintFirst") {
    val tinted = new AtomicReference[String]("")
    val io = TerminalIO.inMemory(Seq("q".getBytes(StandardCharsets.UTF_8)), TerminalSize(80, 24), true)
    DashSession.run(
      io,
      () => DashSessionTest.view(1),
      line =>
        tinted.set(line)
        s"<T>$line</T>"
    )
    assert(tinted.get() == "chillmate")
    assert(io.output.contains("\u001b[2J\u001b[H<T>chillmate</T>\n"))
  }

  test("a pipe prints one plain frame ending with a newline") {
    val events = new CopyOnWriteArrayList[String]()
    val written = new java.lang.StringBuilder
    val io = DashSessionTest.recordingPipe(events, written)
    DashSession.run(io, () => DashSessionTest.view(1), DashSessionTest.boldTitle)
    val output = written.toString
    assert(output.startsWith("chillmate\n"))
    assert(output.contains("living-room"))
    assert(!output.contains("\u001b[2J"))
    assert(!output.contains("\u001b"))
    assert(output.endsWith("\n"))
    val trace = events.asScala.toVector
    assert(!trace.contains("enterRawMode"))
    assert(!trace.contains("exitRawMode"))
    assert(!trace.contains("readInput"))
    assert(!trace.contains("hideCursor"))
    assert(!trace.contains("showCursor"))
    assert(trace == Vector("flush"))
  }

  test("split-chunk ANSI escape sequences do not reload or quit and allow subsequent commands") {
    val reloadLoads = new AtomicInteger
    val reloadIo = TerminalIO.inMemory(
      Seq(
        "\u001b".getBytes(StandardCharsets.UTF_8),
        "[A".getBytes(StandardCharsets.UTF_8),
        "\u001b[".getBytes(StandardCharsets.UTF_8),
        "Ar".getBytes(StandardCharsets.UTF_8),
        "q".getBytes(StandardCharsets.UTF_8)
      ),
      TerminalSize(80, 24),
      true
    )
    DashSession.run(reloadIo, () => DashSessionTest.view(reloadLoads.incrementAndGet()), DashSessionTest.boldTitle)
    val term = TerminalEmulator(TerminalConfig().withSize(80, 24))
    term.write(reloadIo.output)
    val shown = term.screen.text
    assert(reloadLoads.get() == 2)
    assert(shown.contains("hall-2"))
    assert(!shown.contains("hall-1"))

    val quitLoads = new AtomicInteger
    val quitIo = TerminalIO.inMemory(
      Seq(
        "\u001b".getBytes(StandardCharsets.UTF_8),
        "[A".getBytes(StandardCharsets.UTF_8),
        "\u001b[".getBytes(StandardCharsets.UTF_8),
        "Aq".getBytes(StandardCharsets.UTF_8),
        "r".getBytes(StandardCharsets.UTF_8)
      ),
      TerminalSize(80, 24),
      true
    )
    DashSession.run(quitIo, () => DashSessionTest.view(quitLoads.incrementAndGet()), DashSessionTest.boldTitle)
    assert(quitLoads.get() == 1)
    assert(quitIo.output.contains("\u001b[?25h"))
  }

  test("a defect in load renders as a defect view in tty and pipe modes and tty recovers on reload") {
    val expected = "The dashboard failed with IllegalStateException."

    val pipeIo = TerminalIO.inMemory(Seq.empty, TerminalSize(80, 24), false)
    DashSession.run(pipeIo, () => throw IllegalStateException("boom"), identity)
    assert(pipeIo.output.contains(expected))

    val loads = new AtomicInteger
    val ttyIo = TerminalIO.inMemory(
      Seq("r".getBytes(StandardCharsets.UTF_8), "q".getBytes(StandardCharsets.UTF_8)),
      TerminalSize(80, 24),
      true
    )
    DashSession.run(
      ttyIo,
      () =>
        if loads.incrementAndGet() == 1 then throw IllegalStateException("boom")
        else DashSessionTest.view(2),
      DashSessionTest.boldTitle
    )
    assert(ttyIo.output.contains(expected))
    val term = TerminalEmulator(TerminalConfig().withSize(80, 24))
    term.write(ttyIo.output)
    val shown = term.screen.text
    assert(shown.contains("hall-2"))
    assert(!shown.contains(expected))

    val anonymous = new RuntimeException("anon boom") {}
    assert(anonymous.getClass.getSimpleName.isEmpty)
    val anonIo = TerminalIO.inMemory(Seq.empty, TerminalSize(80, 24), false)
    DashSession.run(anonIo, () => throw anonymous, identity)
    assert(anonIo.output.contains(s"The dashboard failed with ${anonymous.getClass.getName}."))
  }

  test("ShowCursor and exitRawMode are restored when load throws a NonFatal or fatal error") {
    val nonFatalEvents = new CopyOnWriteArrayList[String]()
    val nonFatalIo = DashSessionTest.recordingTty(
      nonFatalEvents,
      Seq("q".getBytes(StandardCharsets.UTF_8))
    )
    DashSession.run(nonFatalIo, () => throw IllegalStateException("non-fatal boom"), DashSessionTest.boldTitle)
    val nfTrace = nonFatalEvents.asScala.toVector
    assert(nfTrace.contains("enterRawMode"))
    assert(nfTrace.contains("showCursor"))
    assert(nfTrace.contains("exitRawMode"))
    assert(nfTrace.indexOf("showCursor") < nfTrace.indexOf("exitRawMode"))

    val fatalEvents = new CopyOnWriteArrayList[String]()
    val fatalIo = DashSessionTest.recordingTty(fatalEvents, Seq.empty)
    val fatal = new LinkageError("fatal load failure")
    val thrown =
      try
        DashSession.run(fatalIo, () => throw fatal, DashSessionTest.boldTitle)
        None
      catch case e: Throwable => Some(e)
    assert(thrown.contains(fatal))
    val fatalTrace = fatalEvents.asScala.toVector
    assert(fatalTrace.contains("enterRawMode"))
    assert(fatalTrace.contains("showCursor"))
    assert(fatalTrace.contains("exitRawMode"))
    assert(fatalTrace.indexOf("showCursor") < fatalTrace.indexOf("exitRawMode"))
  }

  test("exitRawMode still runs when ShowCursor write fails and suppresses cleanup errors onto primary") {
    val exitedRaw = new AtomicBoolean(false)
    val flushedAfterExit = new AtomicBoolean(false)
    val primary = new IllegalStateException("input boom")
    val showCursorErr = new IOException("show cursor failed")
    val exitErr = new IOException("exit raw failed")
    val flushErr = new IOException("flush failed")

    val io = new TerminalIO:
      private var inCleanup = false
      override def isTTY: Boolean = true
      override def size: TerminalSize = TerminalSize(80, 24)
      override def enterRawMode(): Unit = ()
      override def exitRawMode(): Unit =
        exitedRaw.set(true)
        throw exitErr
      override def write(text: String): Unit =
        if text == "\u001b[?25h" then
          inCleanup = true
          throw showCursorErr
      override def flush(): Unit =
        if inCleanup then
          flushedAfterExit.set(true)
          throw flushErr
      override def readInput(onBytes: Array[Byte] => Boolean): Rx[Unit] =
        Rx.single {
          throw primary
        }
      override def onInterrupt(handler: () => Unit): Cancelable = Cancelable.empty

    val thrown =
      try
        DashSession.run(io, () => DashSessionTest.view(1), identity)
        None
      catch case e: Throwable => Some(e)

    assert(thrown.contains(primary))
    assert(exitedRaw.get())
    assert(flushedAfterExit.get())
    assert(primary.getSuppressed.toVector == Vector(showCursorErr, exitErr, flushErr))
  }

  test("cleanup errors when primary succeeds throw the first error and suppress later ones") {
    val showCursorErr = new IOException("show cursor failed")
    val exitErr = new IOException("exit raw failed")
    val flushErr = new IOException("flush failed")

    val io = new TerminalIO:
      private var inCleanup = false
      override def isTTY: Boolean = true
      override def size: TerminalSize = TerminalSize(80, 24)
      override def enterRawMode(): Unit = ()
      override def exitRawMode(): Unit = throw exitErr
      override def write(text: String): Unit =
        if text == "\u001b[?25h" then
          inCleanup = true
          throw showCursorErr
      override def flush(): Unit =
        if inCleanup then throw flushErr
      override def readInput(onBytes: Array[Byte] => Boolean): Rx[Unit] =
        Rx.single { val _ = onBytes("q".getBytes(StandardCharsets.UTF_8)) }
      override def onInterrupt(handler: () => Unit): Cancelable = Cancelable.empty

    val thrown =
      try
        DashSession.run(io, () => DashSessionTest.view(1), identity)
        None
      catch case e: Throwable => Some(e)

    assert(thrown.contains(showCursorErr))
    assert(showCursorErr.getSuppressed.toVector == Vector(exitErr, flushErr))
  }

  test("a multi-key chunk containing both reload and quit skips reloading and exits cleanly") {
    Seq("rq", "qr", "R\u0003").foreach { chunk =>
      val loads = new AtomicInteger
      val io = TerminalIO.inMemory(
        Seq(chunk.getBytes(StandardCharsets.UTF_8), "r".getBytes(StandardCharsets.UTF_8)),
        TerminalSize(80, 24),
        true
      )
      DashSession.run(io, () => DashSessionTest.view(loads.incrementAndGet()), DashSessionTest.boldTitle)
      assert(loads.get() == 1)
      assert(io.output.contains("\u001b[?25h"))
    }
  }

  test("UniDash.runCommand skips opening HttpSyncClient on BadOrigin, reuses parsed Origin, and closes client") {
    val openedBad = new AtomicBoolean(false)
    val badIo = TerminalIO.inMemory(Seq.empty, TerminalSize(80, 24), false)
    UniDash.runCommand(
      badIo,
      "ftp://127.0.0.1:8080",
      () => {
        openedBad.set(true)
        throw IllegalStateException("client should not be opened")
      },
      identity
    )
    assert(!openedBad.get())
    assert(badIo.output.contains("The platform origin must be an http URL."))

    val openedGood = new AtomicInteger(0)
    val closedGood = new AtomicInteger(0)
    val seenUrls = new CopyOnWriteArrayList[String]()
    val goodIo = TerminalIO.inMemory(Seq.empty, TerminalSize(80, 24), false)
    val stub = new HttpSyncClient:
      override def config: HttpClientConfig = Http.client.noRetry
      override def send(request: Request): Response =
        seenUrls.add(request.uri)
        Response.ok.withJsonContent("""{"hubs":[]}""")
      override def noRetry: HttpSyncClient = this
      override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
      override def withConfig(newConfig: HttpClientConfig): HttpSyncClient = this
      override def close(): Unit =
        val _ = closedGood.incrementAndGet()

    UniDash.runCommand(
      goodIo,
      "http://127.0.0.1:8080///",
      () => {
        openedGood.incrementAndGet()
        stub
      },
      identity
    )
    assert(openedGood.get() == 1)
    assert(closedGood.get() == 1)
    assert(seenUrls.asScala.toVector == Vector("http://127.0.0.1:8080/v1/hubs?page_size=100"))
    assert(goodIo.output.contains("no hubs stored"))
  }

  test("terminal restoration clears interrupt status during cleanup and restores it on exit") {
    def runInterruptedCleanup(
        setFlagInInput: Boolean,
        throwInterrupted: Option[InterruptedException]
    ): (Option[Throwable], Vector[Boolean], Boolean) =
      val interruptedDuringCleanup = new CopyOnWriteArrayList[Boolean]()
      val io = new TerminalIO:
        private var inCleanup = false
        override def isTTY: Boolean = true
        override def size: TerminalSize = TerminalSize(80, 24)
        override def enterRawMode(): Unit = ()
        override def exitRawMode(): Unit =
          val _ = interruptedDuringCleanup.add(Thread.currentThread().isInterrupted)
        override def write(text: String): Unit =
          if text == "\u001b[?25h" then
            inCleanup = true
            val _ = interruptedDuringCleanup.add(Thread.currentThread().isInterrupted)
        override def flush(): Unit =
          if inCleanup then
            val _ = interruptedDuringCleanup.add(Thread.currentThread().isInterrupted)
        override def readInput(onBytes: Array[Byte] => Boolean): Rx[Unit] =
          Rx.single {
            if setFlagInInput then Thread.currentThread().interrupt()
            throwInterrupted.foreach(throw _)
            val _ = onBytes("q".getBytes(StandardCharsets.UTF_8))
          }
        override def onInterrupt(handler: () => Unit): Cancelable = Cancelable.empty

      try
        val thrown =
          try
            DashSession.run(io, () => DashSessionTest.view(1), identity)
            None
          catch case e: Throwable => Some(e)
        (thrown, interruptedDuringCleanup.asScala.toVector, Thread.currentThread().isInterrupted)
      finally
        val _ = Thread.interrupted()

    val (normalThrown, normalCleanupFlags, normalRestored) =
      runInterruptedCleanup(setFlagInInput = true, throwInterrupted = None)
    assert(normalThrown.isEmpty)
    assert(normalCleanupFlags == Vector(false, false, false))
    assert(normalRestored)

    val ieWithoutFlag = new InterruptedException("interrupted without flag")
    val (ieThrown, ieCleanupFlags, ieRestored) =
      runInterruptedCleanup(setFlagInInput = false, throwInterrupted = Some(ieWithoutFlag))
    assert(ieThrown.contains(ieWithoutFlag))
    assert(ieCleanupFlags == Vector(false, false, false))
    assert(ieRestored)

    val ieWithFlag = new InterruptedException("interrupted with flag")
    val (bothThrown, bothCleanupFlags, bothRestored) =
      runInterruptedCleanup(setFlagInInput = true, throwInterrupted = Some(ieWithFlag))
    assert(bothThrown.contains(ieWithFlag))
    assert(bothCleanupFlags == Vector(false, false, false))
    assert(bothRestored)
  }

  test("terminal restoration avoids self-suppression when cleanup rethrows the same exception instance") {
    val sharedPrimary = new IllegalStateException("shared primary")
    val primaryIo = new TerminalIO:
      private var inCleanup = false
      override def isTTY: Boolean = true
      override def size: TerminalSize = TerminalSize(80, 24)
      override def enterRawMode(): Unit = ()
      override def exitRawMode(): Unit = throw sharedPrimary
      override def write(text: String): Unit =
        if text == "\u001b[?25h" then
          inCleanup = true
          throw sharedPrimary
      override def flush(): Unit =
        if inCleanup then throw sharedPrimary
      override def readInput(onBytes: Array[Byte] => Boolean): Rx[Unit] =
        Rx.single { throw sharedPrimary }
      override def onInterrupt(handler: () => Unit): Cancelable = Cancelable.empty

    val primaryThrown =
      try
        DashSession.run(primaryIo, () => DashSessionTest.view(1), identity)
        None
      catch case e: Throwable => Some(e)
    assert(primaryThrown.contains(sharedPrimary))
    assert(sharedPrimary.getSuppressed.isEmpty)

    val sharedCleanup = new IOException("shared cleanup")
    val cleanupIo = new TerminalIO:
      private var inCleanup = false
      override def isTTY: Boolean = true
      override def size: TerminalSize = TerminalSize(80, 24)
      override def enterRawMode(): Unit = ()
      override def exitRawMode(): Unit = throw sharedCleanup
      override def write(text: String): Unit =
        if text == "\u001b[?25h" then
          inCleanup = true
          throw sharedCleanup
      override def flush(): Unit =
        if inCleanup then throw sharedCleanup
      override def readInput(onBytes: Array[Byte] => Boolean): Rx[Unit] =
        Rx.single { val _ = onBytes("q".getBytes(StandardCharsets.UTF_8)) }
      override def onInterrupt(handler: () => Unit): Cancelable = Cancelable.empty

    val cleanupThrown =
      try
        DashSession.run(cleanupIo, () => DashSessionTest.view(1), identity)
        None
      catch case e: Throwable => Some(e)
    assert(cleanupThrown.contains(sharedCleanup))
    assert(sharedCleanup.getSuppressed.isEmpty)
  }

  test("Launcher.execute parses default origin, explicit origin, and returns null for --help") {
    val defaultCmd = Launcher.execute[DashCommand](OriginChoice.withDefault(Array.empty))
    assert(defaultCmd == DashCommand(OriginChoice.DefaultOrigin))

    val explicitOrigin = "http://192.168.1.50:9090"
    val explicitCmd = Launcher.execute[DashCommand](OriginChoice.withDefault(Array(explicitOrigin)))
    assert(explicitCmd == DashCommand(explicitOrigin))

    val helpCmd = Launcher.execute[DashCommand](OriginChoice.withDefault(Array("--help")))
    assert(helpCmd == null)
  }

  test("UniDash.runCommand in TTY mode opens one client, reloads hubs on r, quits on q, and closes once") {
    val opened = new AtomicInteger(0)
    val closed = new AtomicInteger(0)
    val hubLoads = new AtomicInteger(0)
    val seenUrls = new CopyOnWriteArrayList[String]()
    val io = TerminalIO.inMemory(
      Seq("r".getBytes(StandardCharsets.UTF_8), "q".getBytes(StandardCharsets.UTF_8)),
      TerminalSize(80, 24),
      true
    )
    val client = DashSessionTest.stubHttpClient(
      onSend = request =>
        val _ = seenUrls.add(request.uri)
        if request.uri.endsWith("/v1/hubs?page_size=100") then
          val gen = hubLoads.incrementAndGet()
          Response.ok.withJsonContent(
            s"""{"hubs":[{"name":"hubs/hall-$gen","metrics_url":"http://192.168.1.20/metrics"}]}"""
          )
        else Response.ok.withJsonContent("""{"sensors":[]}"""),
      onClose = () => {
        val _ = closed.incrementAndGet()
      }
    )

    UniDash.runCommand(
      io,
      "http://127.0.0.1:8080",
      () => {
        val _ = opened.incrementAndGet()
        client
      },
      DashSessionTest.boldTitle
    )

    assert(opened.get() == 1)
    assert(hubLoads.get() == 2)
    assert(closed.get() == 1)
    assert(
      seenUrls.asScala.toVector == Vector(
        "http://127.0.0.1:8080/v1/hubs?page_size=100",
        "http://127.0.0.1:8080/v1/hubs/hall-1/sensors?page_size=100",
        "http://127.0.0.1:8080/v1/hubs?page_size=100",
        "http://127.0.0.1:8080/v1/hubs/hall-2/sensors?page_size=100"
      )
    )
    val term = TerminalEmulator(TerminalConfig().withSize(80, 24))
    term.write(io.output)
    val shown = term.screen.text
    assert(shown.contains("hall-2"))
    assert(!shown.contains("hall-1"))
    assert(io.output.contains("\u001b[?25h"))
  }

  test("UniDash.runCommand in TTY mode closes client once on error exit and suppresses close failure onto primary") {
    val opened = new AtomicInteger(0)
    val closed = new AtomicInteger(0)
    val events = new CopyOnWriteArrayList[String]()
    val primary = new IllegalStateException("tty read failure")
    val closeErr = new IOException("client close failure")

    val io = new TerminalIO:
      override def isTTY: Boolean = true
      override def size: TerminalSize = TerminalSize(80, 24)
      override def enterRawMode(): Unit =
        val _ = events.add("enterRawMode")
      override def exitRawMode(): Unit =
        val _ = events.add("exitRawMode")
      override def write(text: String): Unit =
        if text == "\u001b[?25h" then
          val _ = events.add("showCursor")
      override def flush(): Unit = ()
      override def readInput(onBytes: Array[Byte] => Boolean): Rx[Unit] =
        Rx.single { throw primary }
      override def onInterrupt(handler: () => Unit): Cancelable = Cancelable.empty

    val client = DashSessionTest.stubHttpClient(
      onSend = _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      onClose = () => {
        val _ = closed.incrementAndGet()
        throw closeErr
      }
    )

    val thrown =
      try
        UniDash.runCommand(
          io,
          "http://127.0.0.1:8080",
          () => {
            val _ = opened.incrementAndGet()
            client
          },
          DashSessionTest.boldTitle
        )
        None
      catch case e: Throwable => Some(e)

    assert(thrown.contains(primary))
    assert(opened.get() == 1)
    assert(closed.get() == 1)
    assert(primary.getSuppressed.toVector == Vector(closeErr))
    val trace = events.asScala.toVector
    assert(trace.contains("enterRawMode"))
    assert(trace.contains("showCursor"))
    assert(trace.contains("exitRawMode"))
  }

object DashSessionTest:
  def boldTitle(line: String): String = s"\u001b[1m$line\u001b[0m"

  def stubHttpClient(onSend: Request => Response, onClose: () => Unit = () => ()): HttpSyncClient =
    new HttpSyncClient:
      override def config: HttpClientConfig = Http.client.noRetry
      override def send(request: Request): Response = onSend(request)
      override def noRetry: HttpSyncClient = this
      override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
      override def withConfig(newConfig: HttpClientConfig): HttpSyncClient = this
      override def close(): Unit = onClose()

  def recordingPipe(events: CopyOnWriteArrayList[String], written: java.lang.StringBuilder): TerminalIO =
    def record(event: String): Unit =
      val _ = events.add(event)
    new TerminalIO:
      override def isTTY: Boolean = false
      override def size: TerminalSize = TerminalSize(80, 24)
      override def enterRawMode(): Unit = record("enterRawMode")
      override def exitRawMode(): Unit = record("exitRawMode")
      override def write(text: String): Unit =
        if text.contains("\u001b[?25l") then record("hideCursor")
        if text.contains("\u001b[?25h") then record("showCursor")
        val _ = written.append(text)
      override def flush(): Unit = record("flush")
      override def readInput(onBytes: Array[Byte] => Boolean): Rx[Unit] =
        record("readInput")
        Rx.empty
      override def onInterrupt(handler: () => Unit): Cancelable = Cancelable.empty

  def recordingTty(events: CopyOnWriteArrayList[String], inputs: Seq[Array[Byte]]): TerminalIO =
    def record(event: String): Unit =
      val _ = events.add(event)
    new TerminalIO:
      override def isTTY: Boolean = true
      override def size: TerminalSize = TerminalSize(80, 24)
      override def enterRawMode(): Unit = record("enterRawMode")
      override def exitRawMode(): Unit = record("exitRawMode")
      override def write(text: String): Unit =
        if text == "\u001b[?25h" then record("showCursor")
        else if text == "\u001b[?25l" then record("hideCursor")
      override def flush(): Unit = record("flush")
      override def readInput(onBytes: Array[Byte] => Boolean): Rx[Unit] =
        Rx.single {
          val iter = inputs.iterator
          var keepGoing = true
          while iter.hasNext && keepGoing do keepGoing = onBytes(iter.next())
        }
      override def onInterrupt(handler: () => Unit): Cancelable = Cancelable.empty

  def view(generation: Int): DashView =
    val gauge = GaugeReading("mijia_temperature_celsius", "23.4")
    val card = SensorCard("living-room", "A4:C1:38:02:83:F4", Vector(gauge))
    val hub = HubCard(hubName(s"hubs/hall-$generation"), "http://192.168.1.20/metrics", Vector(card))
    DashView.Ready(Vector(hub), false)

  private def hubName(raw: String): HubName =
    HubName.from(raw).getOrElse(throw IllegalArgumentException(s"$raw is not a hub name"))

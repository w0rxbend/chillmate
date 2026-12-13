package com.worxbend.chillmate.platform.scrape

import wvlet.uni.control.FiberCancelledException
import wvlet.uni.test.UniTest
import wvlet.uni.util.Result

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import scala.annotation.tailrec

class HubScrapeLoopTest extends UniTest:
  private val HubUrl = "http://hub/metrics"
  private val WaitTimeoutNanos = 3000000000L

  test("cancel stops the loop after the current pass") {
    val calls = new AtomicInteger(0)
    val loop = new HubScrapeLoop(
      60000L,
      50L,
      2,
      _ =>
        calls.incrementAndGet()
        (),
    )
    val task = loop.start(() => Seq(HubTarget("hub", HubUrl)))
    try
      waitUntil(task.progress.contains(1))
      task.cancel()
      waitUntil(task.isDone)
      assert(task.isCancelled)
      assert(task.await() == Result.Success(()))
      assert(calls.get() == 1)
    finally
      task.cancel()
      waitUntil(task.isDone)
  }

  test("one pass runs every hub and at most two at once") {
    val firstWaveEntered = new CountDownLatch(2)
    val releaseFirstWave = new CountDownLatch(1)
    val inFlight = new AtomicInteger(0)
    val maxSeen = new AtomicInteger(0)
    val finished = new AtomicInteger(0)
    val loop = new HubScrapeLoop(
      60000L,
      50L,
      2,
      _ =>
        val now = inFlight.incrementAndGet()
        maxSeen.updateAndGet(seen => math.max(seen, now))
        firstWaveEntered.countDown()
        assert(releaseFirstWave.await(3, TimeUnit.SECONDS))
        inFlight.decrementAndGet()
        finished.incrementAndGet()
        (),
    )
    val hubs = (1 to 4).map(n => HubTarget(s"hub-$n", s"$HubUrl/$n")).toList
    val task = loop.start(() => hubs)
    try
      assert(firstWaveEntered.await(3, TimeUnit.SECONDS))
      assert(inFlight.get() == 2)
      assert(maxSeen.get() == 2)
      releaseFirstWave.countDown()
      waitUntil(task.progress.contains(4))
    finally
      releaseFirstWave.countDown()
      task.cancel()
      waitUntil(task.isDone)
    assert(task.await() == Result.Success(()))
    assert(finished.get() == 4)
    assert(maxSeen.get() == 2)
  }

  test("HubScrapeLoop rejects invalid configuration") {
    val _ = intercept[IllegalArgumentException](new HubScrapeLoop(-1L, 50L, 1, _ => ()))
    val _ = intercept[IllegalArgumentException](new HubScrapeLoop(0L, 0L, 1, _ => ()))
    val _ = intercept[IllegalArgumentException](new HubScrapeLoop(0L, -10L, 1, _ => ()))
    val _ = intercept[IllegalArgumentException](new HubScrapeLoop(0L, 50L, 0, _ => ()))
    val calls = new AtomicInteger(0)
    val valid = new HubScrapeLoop(
      0L,
      50L,
      1,
      _ =>
        val _ = calls.incrementAndGet(),
    )
    val task = valid.start(() => Seq(HubTarget("hub", HubUrl)))
    try
      waitUntil(task.progress.contains(1))
      task.cancel()
      waitUntil(task.isDone)
      assert(task.isCancelled)
      assert(task.await() == Result.Success(()))
      assert(calls.get() >= 1)
    finally
      task.cancel()
      waitUntil(task.isDone)
  }

  test("HubScrapeLoop isolates hub and listing failures so the periodic loop keeps running") {
    val listCalls = new AtomicInteger(0)
    val succeeded = new AtomicInteger(0)
    val loop = new HubScrapeLoop(
      20L,
      10L,
      2,
      target =>
        if target.hubId == "bad" then throw new RuntimeException("hub failed")
        else
          succeeded.incrementAndGet()
          (),
    )
    val targets = Seq(HubTarget("bad", s"$HubUrl/bad"), HubTarget("good", s"$HubUrl/good"))
    val task = loop.start { () =>
      if listCalls.incrementAndGet() == 1 then throw new RuntimeException("db glitch")
      else targets
    }
    try waitUntil(succeeded.get() >= 2)
    finally
      task.cancel()
      waitUntil(task.isDone)
    assert(task.await() == Result.Success(()))
    assert(listCalls.get() >= 3)
  }

  test("HubScrapeLoop exits cleanly when cancelled during an in-flight pass") {
    val entered = new CountDownLatch(1)
    val hold = new CountDownLatch(1)
    val loop = new HubScrapeLoop(
      60000L,
      50L,
      2,
      _ =>
        entered.countDown()
        val _ = hold.await(5, TimeUnit.SECONDS),
    )
    val task = loop.start(() => Seq(HubTarget("slow-1", s"$HubUrl/1"), HubTarget("slow-2", s"$HubUrl/2")))
    try
      assert(entered.await(3, TimeUnit.SECONDS))
      task.cancel()
      waitUntil(task.isDone)
      assert(task.isCancelled)
      assert(task.await() == Result.Success(()))
    finally
      hold.countDown()
      task.cancel()
      waitUntil(task.isDone)
  }

  test("HubScrapeLoop stops cleanly when listing or scraping throws cancellation exceptions") {
    val listCalls = new AtomicInteger(0)
    val listCancelLoop = new HubScrapeLoop(10L, 10L, 1, _ => ())
    val listCancelTask = listCancelLoop.start { () =>
      listCalls.incrementAndGet()
      throw new FiberCancelledException()
    }
    try
      waitUntil(listCancelTask.isDone)
      assert(listCalls.get() == 1)
      assert(listCancelTask.await() == Result.Success(()))
    finally
      listCancelTask.cancel()
      waitUntil(listCancelTask.isDone)

    val interruptCalls = new AtomicInteger(0)
    val interruptLoop = new HubScrapeLoop(10L, 10L, 1, _ => ())
    val interruptTask = interruptLoop.start { () =>
      interruptCalls.incrementAndGet()
      throw new InterruptedException("external stop")
    }
    try
      waitUntil(interruptTask.isDone)
      assert(interruptCalls.get() == 1)
      assert(interruptTask.await() == Result.Success(()))
    finally
      interruptTask.cancel()
      waitUntil(interruptTask.isDone)

    val scrapeCalls = new AtomicInteger(0)
    val scrapeCancelLoop = new HubScrapeLoop(
      10L,
      10L,
      2,
      _ =>
        scrapeCalls.incrementAndGet()
        throw new FiberCancelledException(),
    )
    val scrapeCancelTask = scrapeCancelLoop.start(() => Seq(HubTarget("hub-1", s"$HubUrl/1")))
    try
      waitUntil(scrapeCancelTask.isDone)
      assert(scrapeCalls.get() == 1)
      assert(scrapeCancelTask.await() == Result.Success(()))
    finally
      scrapeCancelTask.cancel()
      waitUntil(scrapeCancelTask.isDone)

    val scrapeInterruptCalls = new AtomicInteger(0)
    val scrapeInterruptLoop = new HubScrapeLoop(
      10L,
      10L,
      2,
      _ =>
        scrapeInterruptCalls.incrementAndGet()
        throw new InterruptedException("scrape interrupted"),
    )
    val scrapeInterruptTask = scrapeInterruptLoop.start(() => Seq(HubTarget("hub-1", s"$HubUrl/1")))
    try
      waitUntil(scrapeInterruptTask.isDone)
      assert(scrapeInterruptCalls.get() == 1)
      assert(scrapeInterruptTask.await() == Result.Success(()))
    finally
      scrapeInterruptTask.cancel()
      waitUntil(scrapeInterruptTask.isDone)
  }

  private def waitUntil(ready: => Boolean): Unit =
    val deadline = System.nanoTime() + WaitTimeoutNanos
    @tailrec
    def spin(): Unit =
      if ready || System.nanoTime() >= deadline then ()
      else
        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5))
        spin()
    spin()
    assert(ready)

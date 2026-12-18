package com.worxbend.chillmate.platform.android.core

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import wvlet.uni.test.UniTest

class LaneTest extends UniTest:
  /** Waits like a socket read: an interrupt does not end it, only the latch does. */
  @tailrec
  private def stuckUntil(latch: CountDownLatch): Unit =
    val opened =
      try latch.await(10L, TimeUnit.SECONDS)
      catch case _: InterruptedException => false
    if !opened && latch.getCount > 0 then stuckUntil(latch)

  test("tasks run one at a time, in order, and each is wanted") {
    val lane = Lane("lane-test-order")
    val order = CopyOnWriteArrayList[Int]()
    val done = CountDownLatch(3)
    (1 to 3).foreach { n =>
      lane.run { wanted =>
        val _ = if wanted() then order.add(n) else false
        done.countDown()
      }
    }
    assert(done.await(5L, TimeUnit.SECONDS))
    assert(order.toArray.toVector == Vector(1, 2, 3))
  }

  test("after a restart the next load runs at once, while the old one is still stuck, and the old one is not wanted") {
    val lane = Lane("lane-test-restart")
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val oldEnded = CountDownLatch(1)
    val oldWanted = AtomicReference[() => Boolean](() => true)
    val queuedRan = AtomicBoolean(false)
    lane.run { wanted =>
      oldWanted.set(wanted)
      started.countDown()
      stuckUntil(release)
      oldEnded.countDown()
    }
    lane.run(_ => queuedRan.set(true))
    assert(started.await(5L, TimeUnit.SECONDS))
    assert(oldWanted.get()())

    lane.restart()
    val fresh = CountDownLatch(1)
    lane.run(wanted => if wanted() then fresh.countDown())
    assert(fresh.await(5L, TimeUnit.SECONDS))
    assert(oldEnded.getCount == 1L)
    assert(!oldWanted.get()())

    release.countDown()
    assert(oldEnded.await(5L, TimeUnit.SECONDS))
    Thread.sleep(100L)
    assert(!queuedRan.get)
  }

  test("a load whose lane restarts stops before its next request and sends nothing more") {
    val lane = Lane("lane-test-fetch")
    val asked = CopyOnWriteArrayList[String]()
    val first = CountDownLatch(1)
    val release = CountDownLatch(1)
    val outcome = AtomicReference[Either[LoadFailure, Vector[Int]]]()
    val ended = CountDownLatch(1)
    val pages: Fetch = url =>
      val _ = asked.add(url)
      first.countDown()
      stuckUntil(release)
      Right(url)
    lane.run { wanted =>
      val fetch = Fetch.whileWanted(pages, wanted)
      outcome.set(
        Paging.all(token => fetch(token.getOrElse("start")).map(url => Page(Vector(url.length), Some(s"$url+"))))
      )
      ended.countDown()
    }
    assert(first.await(5L, TimeUnit.SECONDS))
    lane.restart()
    release.countDown()
    assert(ended.await(5L, TimeUnit.SECONDS))
    assert(outcome.get == Left(LoadFailure.Cancelled))
    assert(asked.toArray.toVector == Vector("start"))
  }

package com.worxbend.chillmate.platform.android.core

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** One background thread for one kind of load, such as the rooms list or the open chart.
  * Tasks run one at a time, in order. restart() drops the tasks still waiting and leaves the running
  * one behind on its old thread, interrupted, so the next task starts at once on a new thread.
  * Each task gets wanted(), which turns false on restart: a load checks it before every request.
  */
final class Lane(name: String):
  private val era = AtomicLong(0L)
  private val worker = AtomicReference[ExecutorService](fresh())

  def run(task: (() => Boolean) => Unit): Unit =
    val mine = era.get
    worker.get.execute { () =>
      try task(() => era.get == mine)
      catch case _: InterruptedException => () // stopped by restart: an uncaught one would end the app
    }

  def restart(): Unit =
    val _ = era.incrementAndGet()
    val _ = worker.getAndSet(fresh()).shutdownNow()

  /** A thread starts on the first task, so a lane that restarts while idle costs nothing. */
  private def fresh(): ExecutorService =
    val factory: ThreadFactory = task =>
      val thread = Thread(task, name)
      thread.setDaemon(true)
      thread
    Executors.newSingleThreadExecutor(factory)

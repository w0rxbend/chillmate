package com.worxbend.chillmate.platform.scrape

import wvlet.uni.control.BackgroundTask
import wvlet.uni.control.Fiber
import wvlet.uni.control.FiberCancelledException
import wvlet.uni.control.TaskContext
import wvlet.uni.log.LogSupport

import scala.annotation.tailrec
import scala.util.control.NonFatal

/** Periodic scrape. Cancel is a flag plus an interrupt of the wait, polled in short slices. */
final class HubScrapeLoop(
    periodMillis: Long,
    sliceMillis: Long,
    maxConcurrency: Int,
    scrape: HubTarget => Unit,
) extends LogSupport:
  require(
    periodMillis >= 0L && sliceMillis > 0L && maxConcurrency > 0,
    s"Invalid HubScrapeLoop configuration: periodMillis=$periodMillis, sliceMillis=$sliceMillis, maxConcurrency=$maxConcurrency",
  )

  def start(hubs: () => Seq[HubTarget]): BackgroundTask[Unit, Int] =
    BackgroundTask.start[Unit, Int] { ctx =>
      val worker = Thread.currentThread()
      ctx.onCancel(() => worker.interrupt())
      pass(ctx, hubs)
    }

  @tailrec
  private def pass(ctx: TaskContext[Int], hubs: () => Seq[HubTarget]): Unit =
    if ctx.isCancelled then ()
    else if runPass(ctx, hubs) && waitPeriod(ctx, periodMillis) then pass(ctx, hubs)
    else ()

  private def runPass(ctx: TaskContext[Int], hubs: () => Seq[HubTarget]): Boolean =
    try
      loadTargets(hubs) match
        case None => !ctx.isCancelled
        case Some(targets) =>
          val outcomes = Fiber.parMap(targets, maxConcurrency)(one(ctx))
          if !ctx.isCancelled then
            ctx.reportProgress(outcomes.size)
            true
          else false
    catch
      case _: InterruptedException | _: FiberCancelledException =>
        if !ctx.isCancelled then Thread.currentThread().interrupt()
        false

  private def loadTargets(hubs: () => Seq[HubTarget]): Option[List[HubTarget]] =
    try Some(hubs().toList)
    catch
      case interrupted: InterruptedException =>
        throw interrupted
      case cancelled: FiberCancelledException =>
        throw cancelled
      case NonFatal(failure) =>
        warn("Failed to list hubs for scrape pass.", failure)
        None

  private def one(ctx: TaskContext[Int])(target: HubTarget): Unit =
    if ctx.isCancelled then ()
    else
      try scrape(target)
      catch
        case interrupted: InterruptedException =>
          throw interrupted
        case cancelled: FiberCancelledException =>
          throw cancelled
        case NonFatal(failure) =>
          warn(s"Scrape failed for hub ${target.hubId}.", failure)

  @tailrec
  private def waitPeriod(ctx: TaskContext[Int], left: Long): Boolean =
    if ctx.isCancelled then false
    else if left <= 0 then true
    else
      val slice = math.min(left, sliceMillis)
      slept(ctx, slice) && !ctx.isCancelled && waitPeriod(ctx, left - slice)

  private def slept(ctx: TaskContext[Int], slice: Long): Boolean =
    try
      Thread.sleep(slice)
      true
    catch
      case _: InterruptedException =>
        if !ctx.isCancelled then Thread.currentThread().interrupt()
        false

object HubScrapeLoop:
  // shortcut: 60s period and 2 in flight are chosen defaults. Upgrade them when a schedule resource exists.
  val PeriodMillis: Long = 60000L
  val SliceMillis: Long = 1000L
  val MaxConcurrency: Int = 2

package chillmate.platform.scrape

import wvlet.uni.control.BackgroundTask
import wvlet.uni.control.Fiber
import wvlet.uni.control.TaskContext

import scala.annotation.tailrec

/** Periodic scrape. Cancel is a flag plus an interrupt of the wait, polled in short slices. */
final class HubScrapeLoop(
    periodMillis: Long,
    sliceMillis: Long,
    maxConcurrency: Int,
    scrape: HubTarget => Unit,
):
  def start(hubs: () => Seq[HubTarget]): BackgroundTask[Unit, Int] =
    BackgroundTask.start[Unit, Int] { ctx =>
      val worker = Thread.currentThread()
      ctx.onCancel(() => worker.interrupt())
      pass(ctx, hubs)
    }

  @tailrec
  private def pass(ctx: TaskContext[Int], hubs: () => Seq[HubTarget]): Unit =
    if ctx.isCancelled then ()
    else
      val outcomes = Fiber.parMap(hubs().toList, maxConcurrency)(one(ctx))
      ctx.reportProgress(outcomes.size)
      if waitPeriod(ctx, periodMillis) then pass(ctx, hubs) else ()

  private def one(ctx: TaskContext[Int])(target: HubTarget): Unit =
    if ctx.isCancelled then throw new InterruptedException("scrape cancelled")
    else scrape(target)

  @tailrec
  private def waitPeriod(ctx: TaskContext[Int], left: Long): Boolean =
    if ctx.isCancelled || left <= 0 then !ctx.isCancelled && left <= 0
    else
      val slice = math.min(left, sliceMillis)
      slept(slice) && !ctx.isCancelled && waitPeriod(ctx, left - slice)

  private def slept(slice: Long): Boolean =
    try
      Thread.sleep(slice)
      true
    catch
      case _: InterruptedException =>
        Thread.currentThread().interrupt()
        false

object HubScrapeLoop:
  // shortcut: 60s period, 2 in flight, and 1000 hubs per page are chosen defaults, upgrade when a schedule resource exists.
  val PeriodMillis: Long = 60000L
  val SliceMillis: Long = 1000L
  val MaxConcurrency: Int = 2
  val ListedHubs: Int = 1000

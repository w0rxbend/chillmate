package com.worxbend.chillmate.platform.android

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.worxbend.chillmate.platform.android.core.*
import scala.util.control.NonFatal

/** Owns the rooms feed, the open chart, and the connection test for the whole process.
  * Refreshes every minute while a screen that shows rooms watches, and ticks every 15 seconds so ages stay current.
  * Exception to the no-var rule: the fields are read and written on the main thread only.
  * Each kind of load runs on its own lane and posts its result back to the main thread, so a slow
  * trend, chart, or test never holds up the rooms list. A lane restarts when its work is no longer
  * wanted: for a new address, a new chart, or a new test. Stale replies are dropped by the models.
  */
final class Feed(settings: Settings, preflight: BaseUrl => Option[LoadFailure], fetch: Fetch):
  private val main = Handler(Looper.getMainLooper)
  private val roomsLane = Lane("chillmate-rooms")
  private val trendLane = Lane("chillmate-trends")
  private val chartLane = Lane("chillmate-chart")
  private val probeLane = Lane("chillmate-probe")
  private var model: FeedModel = FeedModel.Initial
  private var chart: ChartModel = ChartModel.Empty
  private var probes: ProbeModel = ProbeModel.Initial
  private var watchers: Vector[Feed.Watcher] = Vector.empty
  private val refreshTask: Runnable = () => onRefreshTimer()
  private val tickTask: Runnable = () => onTick()

  def state: FeedState = model.state

  def chartSnapshot: ChartSnapshot = chart.snapshot

  def probeState: ProbeState = probes.state

  def baseUrl: BaseUrl = settings.baseUrl

  /** A screen became visible. The first one that shows rooms starts the timers, and loads when a load is due. */
  def watch(watcher: Feed.Watcher): Unit =
    val timed = showsRooms
    watchers = watchers.filterNot(_ eq watcher) :+ watcher
    chart = chart.watchedBy(watchers.exists(_.showsChart))
    if !timed && showsRooms then startTimers()

  /** A screen was hidden. The chart stops loading once no screen shows it; the last rooms screen stops the timers. */
  def unwatch(watcher: Feed.Watcher): Unit =
    watchers = watchers.filterNot(_ eq watcher)
    chart = chart.watchedBy(watchers.exists(_.showsChart))
    if !showsRooms then
      main.removeCallbacks(refreshTask)
      main.removeCallbacks(tickTask)

  /** Loads the rooms unless a load is already running. The minute timer starts over from here. */
  def refresh(): Unit =
    model.beginRefresh(now()).foreach { (busy, gen) =>
      model = busy
      if showsRooms then schedule(refreshTask, FeedModel.RefreshMillis)
      changed()
      val base = settings.baseUrl
      preflight(base) match
        case Some(failure) => finishRooms(gen, base, Left(failure))
        case None =>
          roomsLane.run { wanted =>
            val outcome = guarded("rooms")(Loads.rooms(Fetch.whileWanted(fetch, wanted), base))
            post(() => finishRooms(gen, base, outcome))
          }
    }

  /** Forgets every row and chart, for a new server address, and loads again.
    * Loads for the old address are stopped, so the new one never waits behind them.
    */
  def reset(): Unit =
    roomsLane.restart()
    trendLane.restart()
    chartLane.restart()
    model = model.reset
    chart = chart.clear
    changed()
    refresh()

  /** Shows one gauge of one room. Loads it when it is new, failed, or older than its window allows,
    * and only while a screen that shows the chart watches. A different chart stops the old one's load.
    */
  def openChart(key: ChartKey): Unit =
    if !chart.key.contains(key) then chartLane.restart()
    chart = chart.select(key)
    loadChart(force = false)
    changed()

  /** A person asked for fresh numbers on the sensor screen. */
  def reloadChart(): Unit = loadChart(force = true)

  /** The settings screen's connection test: a one-off read of the hubs and their sensors.
    * It does not touch the feed. The same address while one runs is ignored; another replaces it.
    */
  def probe(base: BaseUrl): Unit =
    probes.begin(base).foreach { (running, id) =>
      probes = running
      probeLane.restart()
      changed()
      preflight(base) match
        case Some(failure) => finishProbe(id, Left(failure))
        case None =>
          probeLane.run { wanted =>
            val outcome = guarded("probe")(Loads.directory(Fetch.whileWanted(fetch, wanted), base))
            post(() => finishProbe(id, outcome))
          }
    }

  /** The settings screen closed: stop its test and forget the result. */
  def forgetProbe(): Unit =
    probeLane.restart()
    probes = probes.clear
    changed()

  private def finishProbe(id: Long, outcome: Either[LoadFailure, Directory]): Unit =
    probes = probes.finish(id, outcome)
    changed()

  private def finishRooms(gen: Long, base: BaseUrl, outcome: Either[LoadFailure, Vector[Room]]): Unit =
    val (next, due) = model.finishRooms(gen, outcome, now())
    model = next
    changed()
    due.foreach(loadTrend(gen, base, _))
    loadChart(force = false)

  private def loadTrend(gen: Long, base: BaseUrl, room: Room): Unit =
    trendLane.run { wanted =>
      val outcome = guarded("trend")(
        Loads.history(Fetch.whileWanted(fetch, wanted), base, room.id, Gauge.Temperature, Window.Day, now())
      )
      post(() => {
        model = model.finishTrend(gen, room.id, outcome)
        changed()
      })
    }

  /** Needs no rooms list: a sensor restored after process death, or one that has left the list,
    * still loads, and its failure shows instead of a loading note that never ends.
    */
  private def loadChart(force: Boolean): Unit =
    for
      key <- chart.key
      if chart.needsLoad(now(), force)
    do
      val (loading, id) = chart.begin
      chart = loading
      val base = settings.baseUrl
      preflight(base) match
        case Some(failure) => finishChart(id, Left(failure))
        case None =>
          chartLane.run { wanted =>
            val outcome = guarded("chart")(
              Loads.history(Fetch.whileWanted(fetch, wanted), base, key.room, key.gauge, key.window, now())
            )
            post(() => finishChart(id, outcome))
          }
      changed()

  private def finishChart(id: Long, outcome: Either[LoadFailure, Vector[Point]]): Unit =
    chart = chart.finish(id, outcome, now())
    changed()

  /** The timer fires a minute after the last load started; one that starts on time reschedules it. */
  private def startTimers(): Unit =
    val at = now()
    schedule(tickTask, FeedModel.TickMillis)
    schedule(refreshTask, model.refreshDelay(at))
    if model.isDue(at) then refresh()

  private def onRefreshTimer(): Unit =
    schedule(refreshTask, FeedModel.RefreshMillis)
    refresh()

  private def onTick(): Unit =
    changed()
    schedule(tickTask, FeedModel.TickMillis)

  private def showsRooms: Boolean = watchers.exists(_.showsRooms)

  private def schedule(task: Runnable, delayMillis: Long): Unit =
    main.removeCallbacks(task)
    val _ = main.postDelayed(task, delayMillis)

  private def post(task: Runnable): Unit =
    val _ = main.post(task)

  private def changed(): Unit = watchers.foreach(_.feedChanged())

  private def now(): Long = System.currentTimeMillis()

  /** A bug in a load shows as a bad document instead of killing the worker thread. */
  private def guarded[A](what: String)(load: => Either[LoadFailure, A]): Either[LoadFailure, A] =
    try load
    catch
      case NonFatal(error) =>
        val _ = Log.w(Feed.Tag, s"The $what load failed", error)
        Left(LoadFailure.BadDocument)

object Feed:
  private val Tag: String = "chillmate"

  /** A visible screen that redraws when the feed changes. */
  trait Watcher:
    def feedChanged(): Unit

    /** True for a screen that shows rooms. The feed refreshes only while one watches. */
    def showsRooms: Boolean = true

    /** True for a screen that draws the open chart. The chart loads only while one watches. */
    def showsChart: Boolean = false

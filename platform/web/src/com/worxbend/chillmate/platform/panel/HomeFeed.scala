package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.js
import scala.util.Failure
import scala.util.Success
import scala.util.control.NonFatal

/** Every room, each room's last day of temperature, and how the last load went. */
private[panel] final case class FeedState(
    rooms: Vector[Room],
    trends: Map[RoomId, Vector[Point]],
    status: LoadStatus,
    loadedAtMillis: Option[Double],
    nowMillis: Double,
):
  /** Colour follows the room's place in the sorted list, so it stays put between refreshes. */
  def cards: Vector[CardData] =
    rooms.iterator.zipWithIndex
      .map { (room, index) =>
        CardData(room, DisplayText.accent(index), trends.getOrElse(room.id, Vector.empty), nowMillis)
      }
      .toVector

  def summary: HomeSummary = HomeSummary.of(rooms, nowMillis)

  def accentOf(id: RoomId): String = DisplayText.accent(rooms.indexWhere(_.id == id))

/** Injectable I/O and timer callbacks for HomeFeed, defaulting to live API and browser timers. */
private[panel] final case class FeedRuntime(
    rooms: Option[RoomsLoader] = None,
    history: Option[HistoryLoader] = None,
    clock: () => Double = () => js.Date.now(),
    setInterval: (() => Unit, Double) => Int = (fn, ms) => dom.window.setInterval(fn, ms),
    clearInterval: Int => Unit = id => dom.window.clearInterval(id),
)

/** Loads the rooms on a timer and calls onChange after each change, and on each clock tick.
  * Trends are heavier, so they reload on every TrendEvery-th successful refresh, or when a room has none.
  */
private[panel] final class HomeFeed(
    onChange: FeedState => Unit,
    runtime: FeedRuntime,
)(using ExecutionContext):
  private final case class TimerIds(refresh: Int, tick: Int)

  private final case class FeedControl(
      refreshes: Int = 0,
      roomGeneration: Long = 0L,
      nextTrendGen: Long = 0L,
      roomTrendGen: Map[RoomId, Long] = Map.empty,
      stopEpoch: Long = 0L,
      timers: Option[TimerIds] = None,
  )

  private final case class FeedModel(feed: FeedState, control: FeedControl):
    def withTimers(ids: TimerIds): FeedModel =
      copy(control = control.copy(timers = Some(ids)))

    def beginRefresh: FeedModel =
      copy(control = control.copy(roomGeneration = control.roomGeneration + 1L))

    def onStop: FeedModel =
      copy(
        control = control.copy(
          refreshes = 0,
          timers = None,
          roomGeneration = control.roomGeneration + 1L,
          stopEpoch = control.stopEpoch + 1L,
          roomTrendGen = Map.empty,
        )
      )

    def onRoomsLoaded(loadedRooms: Vector[Room], nowMillis: Double): (FeedModel, Vector[Room]) =
      val withTrends = control.refreshes % HomeFeed.TrendEvery == 0
      val activeIds = loadedRooms.iterator.map(_.id).toSet
      val retainedTrends = feed.trends.view.filterKeys(activeIds.contains).toMap
      val nextFeed = feed.copy(
        rooms = loadedRooms,
        trends = retainedTrends,
        status = LoadStatus.Ready,
        loadedAtMillis = Some(nowMillis),
        nowMillis = nowMillis,
      )
      val nextControl = control.copy(
        refreshes = control.refreshes + 1,
        roomTrendGen = control.roomTrendGen.view.filterKeys(activeIds.contains).toMap,
      )
      val due = if withTrends then loadedRooms else loadedRooms.filterNot(room => retainedTrends.contains(room.id))
      (FeedModel(nextFeed, nextControl), due)

    def beginTrendLoad(dueRooms: Vector[Room]): FeedModel =
      val requestGen = control.nextTrendGen + 1L
      val updatedGens = control.roomTrendGen ++ dueRooms.iterator.map(_.id -> requestGen)
      copy(control = control.copy(nextTrendGen = requestGen, roomTrendGen = updatedGens))

    def applyTrendUpdates(
        requestEpoch: Long,
        requestGen: Long,
        found: Vector[Option[(RoomId, Vector[Point])]],
    ): Option[FeedModel] =
      if control.stopEpoch != requestEpoch then None
      else
        val activeIds = feed.rooms.iterator.map(_.id).toSet
        val activeUpdates = found.iterator.flatten
          .filter((id, _) => activeIds.contains(id) && control.roomTrendGen.get(id).contains(requestGen))
          .toVector
        Option.when(activeUpdates.nonEmpty)(copy(feed = feed.copy(trends = feed.trends ++ activeUpdates)))

  private val fetchRooms: RoomsLoader = runtime.rooms.getOrElse(() => HomeLoad.rooms())
  private val fetchHistory: HistoryLoader =
    runtime.history.getOrElse((room, gauge, window, now) => HomeLoad.history(room, gauge, window, now))

  private val store = Store(
    FeedModel(
      FeedState(Vector.empty, Map.empty, LoadStatus.Loading, None, runtime.clock()),
      FeedControl(),
    )
  )

  def state: FeedState = store.state.feed

  def start(): Unit =
    if store.state.control.timers.isEmpty then
      val runEpoch = store.state.control.stopEpoch
      val refreshId = runtime.setInterval(
        () => if isActiveRun(runEpoch) then refresh(),
        HomeFeed.RefreshMillis,
      )
      val tickId = registerTickOrRollback(refreshId, runEpoch)
      store.update(_.withTimers(TimerIds(refreshId, tickId)))
      refresh()

  def stop(): Unit =
    val activeTimers = store.state.control.timers
    store.update(_.onStop)
    activeTimers.foreach(clearTimers)

  private def isActiveRun(runEpoch: Long): Boolean =
    store.state.control.timers.isDefined && store.state.control.stopEpoch == runEpoch

  private def registerTickOrRollback(refreshId: Int, runEpoch: Long): Int =
    try
      runtime.setInterval(
        () => if isActiveRun(runEpoch) then change(_.copy(nowMillis = runtime.clock())),
        HomeFeed.TickMillis,
      )
    catch
      case primary: Throwable =>
        try runtime.clearInterval(refreshId)
        catch case NonFatal(cleanupError) => if cleanupError ne primary then primary.addSuppressed(cleanupError)
        throw primary

  private def clearTimers(ids: TimerIds): Unit =
    Vector(ids.refresh, ids.tick)
      .foldLeft(Option.empty[Throwable]) { (first, id) =>
        (first, clearTimerCatching(id)) match
          case (Some(primary), Some(cleanup)) =>
            if cleanup ne primary then primary.addSuppressed(cleanup)
            Some(primary)
          case (Some(_), None) => first
          case (None, next)    => next
      }
      .foreach(throw _)

  private def clearTimerCatching(id: Int): Option[Throwable] =
    try
      runtime.clearInterval(id)
      None
    catch case NonFatal(err) => Some(err)

  private[panel] def refresh(): Unit =
    store.update(_.beginRefresh)
    val requestGen = store.state.control.roomGeneration
    HomeLoad.onResult(fetchRooms())(finishRefresh(requestGen, _))

  private def finishRefresh(requestGen: Long, outcome: Either[LoadFailure, Vector[Room]]): Unit =
    if store.state.control.roomGeneration == requestGen then
      outcome match
        case Left(failure)      => change(_.copy(status = LoadStatus.Failed(failure), nowMillis = runtime.clock()))
        case Right(loadedRooms) => applyLoadedRooms(requestGen, loadedRooms)

  private def applyLoadedRooms(requestGen: Long, loadedRooms: Vector[Room]): Unit =
    val now = runtime.clock()
    val (nextModel, due) = store.state.onRoomsLoaded(loadedRooms, now)
    store.update(_ => nextModel)
    onChange(nextModel.feed)
    if due.nonEmpty && store.state.control.roomGeneration == requestGen then loadTrends(due, now)

  /** A room whose trend fails keeps the trend it had. */
  private def loadTrends(dueRooms: Vector[Room], nowMillis: Double): Unit =
    store.update(_.beginTrendLoad(dueRooms))
    val requestGen = store.state.control.nextTrendGen
    val requestEpoch = store.state.control.stopEpoch
    val loads = dueRooms.map(fetchRoomTrend(_, nowMillis))
    Future.sequence(loads).onComplete {
      case Success(found) => applyTrendUpdates(requestEpoch, requestGen, found)
      case Failure(_)     => ()
    }

  private def fetchRoomTrend(room: Room, nowMillis: Double): Future[Option[(RoomId, Vector[Point])]] =
    try
      fetchHistory(room, Gauge.Temperature, Window.Day, nowMillis)
        .map(_.toOption.map(room.id -> _))
        .recover { case NonFatal(_) => None }
    catch case NonFatal(_) => Future.successful(None)

  private def applyTrendUpdates(
      requestEpoch: Long,
      requestGen: Long,
      found: Vector[Option[(RoomId, Vector[Point])]],
  ): Unit =
    store.state.applyTrendUpdates(requestEpoch, requestGen, found).foreach { nextModel =>
      store.update(_ => nextModel)
      onChange(nextModel.feed)
    }

  private def change(step: FeedState => FeedState): Unit =
    store.update(model => model.copy(feed = step(model.feed)))
    onChange(store.state.feed)

private[panel] object HomeFeed:
  val RefreshMillis: Double = 60000d
  val TickMillis: Double = 15000d
  val TrendEvery: Int = 5

  def apply(onChange: FeedState => Unit, runtime: FeedRuntime = FeedRuntime())(using ExecutionContext): HomeFeed =
    new HomeFeed(onChange, runtime)

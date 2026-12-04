package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.scalajs.js
import wvlet.uni.weaver.Weaver

/** Runs the page: turns intents into screen transitions, loads data, and paints the sections.
  * A reply whose selection is no longer on screen is dropped.
  */
private[panel] final class PanelController(container: dom.Element, store: ScreenStore):
  private val hubSlot = SectionSlot(SectionId.Hubs)
  private val sensorSlot = SectionSlot(SectionId.Sensors)
  private val latestSlot = SectionSlot(SectionId.Now)
  private val sampleSlot = SectionSlot(SectionId.Samples)

  def start(): Unit =
    paint()
    reloadHubs()

  private def send(intent: Intent): Unit =
    intent match
      case Intent.PickHub(name)       => pick(_.hubSelected(name))(reloadSensors())
      case Intent.PickSensor(name)    => pick(_.sensorSelected(name))(loadLatest())
      case Intent.PickWindow(window)  => pick(_.windowSelected(window))(reloadSamples())
      case Intent.PickMetric(metric)  => pick(_.metricSelected(metric))(reloadSamples())
      case Intent.ReloadHubs          => reloadHubs()
      case Intent.ReloadSensors       => reloadSensors()
      case Intent.ReloadLatest        => loadLatest()
      case Intent.ReloadSamples       => reloadSamples()
      case Intent.MoreHubs(step)      => moreHubs(step)
      case Intent.MoreSensors(step)   => moreSensors(step)
      case Intent.MoreSamples(step)   => moreSamples(step)

  private def pick(step: Screen => Screen)(load: => Unit): Unit =
    store.update(step)
    remember()
    load

  private def reloadHubs(): Unit =
    loadPage[HubRow, HubPage](Screen.HubLane, PanelPaths.hubs(None), PageStep.First) {
      if store.screen.selection.hub.isDefined then reloadSensors()
    }

  private def moreHubs(step: PageStep): Unit =
    loadPage[HubRow, HubPage](Screen.HubLane, PanelPaths.hubs(step.token), step)(())

  private def reloadSensors(): Unit =
    store.screen.selection.hub.foreach { hub =>
      loadPage[SensorRow, SensorPage](Screen.SensorLane, PanelPaths.sensors(hub, None), PageStep.First) {
        if store.screen.selection.sensor.isDefined then loadLatest()
      }
    }

  private def moreSensors(step: PageStep): Unit =
    store.screen.selection.hub.foreach { hub =>
      loadPage[SensorRow, SensorPage](Screen.SensorLane, PanelPaths.sensors(hub, step.token), step)(())
    }

  private def reloadSamples(): Unit =
    sampleQuery().foreach { query =>
      loadPage[SampleRow, SamplePage](Screen.SampleLane, PanelPaths.samples(query, None), PageStep.First)(())
    }

  private def moreSamples(step: PageStep): Unit =
    sampleQuery().foreach { query =>
      loadPage[SampleRow, SamplePage](Screen.SampleLane, PanelPaths.samples(query, step.token), step)(())
    }

  private def sampleQuery(): Option[SampleQuery] =
    val selection = store.screen.selection
    for
      hub <- selection.hub
      sensor <- selection.sensor
      metric <- selection.metric
    yield SampleQuery(hub, sensor, metric, PanelClock.bounds(selection.window, js.Date.now()))

  private def loadPage[A, P <: WirePage[A]: Weaver](lane: Screen.Lane[A], url: String, step: PageStep)(
      followUp: => Unit
  ): Unit =
    val issued = store.screen.selection
    change(lane.update(_, _.begin))
    PanelClient.get[P](url)(
      page =>
        if lane.isSameScope(issued, store.screen.selection) then
          change(lane.update(_, _.received(step, page.rowsOnPage, page.next_page_token)))
          followUp
      ,
      status => if lane.isSameScope(issued, store.screen.selection) then change(lane.update(_, _.failed(status)))
    )

  private def loadLatest(): Unit =
    val issued = store.screen.selection
    for
      hub <- issued.hub
      sensor <- issued.sensor
    do
      change(_.latestBegun)
      PanelClient.get[SensorRow](PanelPaths.sensor(hub, sensor))(
        row => if issued.isSameSensor(store.screen.selection) then receiveLatest(row),
        status => if issued.isSameSensor(store.screen.selection) then change(_.latestFailed(status))
      )

  private def receiveLatest(row: SensorRow): Unit =
    store.update(_.latestReceived(row.latest_samples.toVector))
    remember()
    paint()
    reloadSamples()

  private def change(step: Screen => Screen): Unit =
    store.update(step)
    paint()

  private def remember(): Unit =
    val next = PanelHash.write(store.screen.selection)
    if dom.window.location.hash != next then dom.window.location.hash = next

  private def paint(): Unit =
    val focused = PanelDom.focusedKey()
    val shown = mounted(store.screen)
    PanelDom.showOnly(container, shown.map((slot, _) => slot.node))
    shown.foreach((slot, view) => slot.show(view))
    focused.foreach(PanelDom.refocus(container, _))

  /** Hubs always show. Sensors need a hub. Now and Samples need a sensor. */
  private def mounted(screen: Screen): Vector[(SectionSlot, SectionView)] =
    val hubs = Vector(hubSlot -> PanelView.hubs(screen, send))
    val sensors =
      if screen.selection.hub.isDefined then Vector(sensorSlot -> PanelView.sensors(screen, send)) else Vector.empty
    val readings =
      if screen.selection.sensor.isDefined then
        Vector(latestSlot -> PanelView.latest(screen, send), sampleSlot -> PanelView.samples(screen, send))
      else Vector.empty
    hubs ++ sensors ++ readings

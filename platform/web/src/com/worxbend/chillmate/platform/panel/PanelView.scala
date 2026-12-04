package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** Builds the content of each section from the screen. send receives the user's actions. */
private[panel] object PanelView:
  def hubs(screen: Screen, send: Intent => Unit): SectionView =
    val list = screen.hubs
    val picks = list.rows.map { hub =>
      val node = PanelDom.button(hub.name, Intent.PickHub(hub.name), send)
      if screen.selection.hub.contains(hub.name) then PanelDom.markedCurrent(node) else node
    }
    val next = list.nextStep.map(step => PanelDom.button("Next", Intent.MoreHubs(step), send))
    val body = picks ++ next ++ retry(list.phase, Intent.ReloadHubs, send)
    SectionView(list.phase, notice(SectionId.Hubs, list.phase, list.rows.isEmpty), body)

  def sensors(screen: Screen, send: Intent => Unit): SectionView =
    val list = screen.sensors
    val picks = list.rows.map { sensor =>
      val node = PanelDom.button(sensor.display_name, Intent.PickSensor(sensor.name), send)
      if screen.selection.sensor.contains(sensor.name) then PanelDom.markedCurrent(node) else node
    }
    val next = list.nextStep.map(step => PanelDom.button("Next", Intent.MoreSensors(step), send))
    val body = picks ++ next ++ retry(list.phase, Intent.ReloadSensors, send)
    SectionView(list.phase, notice(SectionId.Sensors, list.phase, list.rows.isEmpty), body)

  def latest(screen: Screen, send: Intent => Unit): SectionView =
    val temperature = screen.now.find(_.metric == Gauge.Temperature.metric)
    val rest = screen.now.filterNot(row => temperature.exists(_.metric == row.metric))
    val body = temperature.map(figure).toVector ++ rest.map(readingLine) ++
      retry(screen.nowPhase, Intent.ReloadLatest, send)
    SectionView(screen.nowPhase, notice(SectionId.Now, screen.nowPhase, screen.now.isEmpty), body)

  def samples(screen: Screen, send: Intent => Unit): SectionView =
    val list = screen.samples
    if screen.nowPhase == Phase.Ready && screen.now.isEmpty then
      SectionView(list.phase, Notice.Note(SectionId.Now.text.empty), Vector.empty)
    else
      val controls =
        if screen.now.nonEmpty then Vector(windows(screen, send), metrics(screen, send), table(screen))
        else Vector.empty
      val next = list.nextStep.map(step => PanelDom.button("Next", Intent.MoreSamples(step), send))
      val body = controls ++ next ++ retry(list.phase, Intent.ReloadSamples, send)
      SectionView(list.phase, notice(SectionId.Samples, list.phase, list.rows.isEmpty), body)

  private def notice(section: SectionId, phase: Phase, isEmpty: Boolean): Notice =
    phase match
      case Phase.Loading          => Notice.Note(section.text.loading)
      case Phase.Failed(status)   => Notice.Fault(s"${section.text.failed}${httpSuffix(status)}.")
      case Phase.Ready if isEmpty => Notice.Note(section.text.empty)
      case Phase.Ready            => Notice.Silent

  private def httpSuffix(status: Option[Int]): String = status.fold("")(code => s" HTTP $code")

  private def retry(phase: Phase, intent: Intent, send: Intent => Unit): Option[dom.Element] =
    Option.when(phase.isFailed)(PanelDom.button("Try again", intent, send))

  private def figure(row: SampleRow): dom.Element =
    val block = PanelDom.element("div")
    val number = PanelDom.text("p", GaugeText.number(row.value))
    number.setAttribute("class", "reading")
    block.appendChild(number)
    block.appendChild(PanelDom.text("p", s"${GaugeText.label(row.metric)} ${GaugeText.unit(row.metric)}"))
    block

  private def readingLine(row: SampleRow): dom.Element =
    val words = s"${GaugeText.label(row.metric)} ${GaugeText.number(row.value)} ${GaugeText.unit(row.metric)}"
    PanelDom.text("p", words.trim)

  private def windows(screen: Screen, send: Intent => Unit): dom.Element =
    val field = PanelDom.element("fieldset")
    field.appendChild(PanelDom.text("legend", "Window"))
    Window.values.foreach(window => field.appendChild(radio(screen, window, send)))
    field

  private def radio(screen: Screen, window: Window, send: Intent => Unit): dom.Element =
    val wrap = PanelDom.element("label")
    val input = PanelDom.radio("window", window.wire, Intent.PickWindow(window), send)
    wrap.appendChild(if window == screen.selection.window then PanelDom.markedChecked(input) else input)
    wrap.appendChild(dom.document.createTextNode(window.label))
    wrap

  private def metrics(screen: Screen, send: Intent => Unit): dom.Element =
    val row = PanelDom.element("div")
    screen.now.map(_.metric).distinct.foreach { metric =>
      val node = PanelDom.button(GaugeText.label(metric), Intent.PickMetric(metric), send)
      row.appendChild(if screen.selection.metric.contains(metric) then PanelDom.markedCurrent(node) else node)
    }
    row

  private def table(screen: Screen): dom.Element =
    val metric = screen.selection.metric.getOrElse("")
    val grid = PanelDom.element("table")
    grid.appendChild(PanelDom.text("caption", s"${GaugeText.label(metric)}, ${screen.selection.window.label}"))
    val head = PanelDom.element("tr")
    head.appendChild(column("Time"))
    head.appendChild(column("Value"))
    grid.appendChild(head)
    screen.samples.rows.foreach { sample =>
      val line = PanelDom.element("tr")
      line.appendChild(PanelDom.text("td", sample.observed_at))
      line.appendChild(PanelDom.text("td", GaugeText.number(sample.value)))
      grid.appendChild(line)
    }
    grid

  private def column(title: String): dom.Element =
    val node = PanelDom.text("th", title)
    node.setAttribute("scope", "col")
    node

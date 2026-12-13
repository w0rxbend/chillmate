package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** What a person can choose on the detail chart. */
private[panel] final case class ChartActions(pickGauge: Gauge => Unit, pickWindow: Window => Unit)

/** The content of the room sheet: rings for every gauge, then one gauge over a window. */
private[panel] object DetailView:
  private val RingGauges: Vector[Gauge] = Vector(Gauge.Temperature, Gauge.Humidity, Gauge.Battery, Gauge.Signal)
  private val TableRows: Int = 48

  /** The dialog names itself after this heading. */
  val TitleId: String = "sheet-title"

  /** The header and rings, which change with every refresh. */
  def live(room: Room, nowMillis: Double, onClose: () => Unit): Vector[dom.Node] =
    Vector(header(room, nowMillis, onClose), rings(room))

  /** The controls and chart, which change only when the chart choice or its points do. */
  def chart(snapshot: ChartSnapshot, nowMillis: Double, actions: ChartActions): Vector[dom.Node] =
    Vector(controls(snapshot.selection, actions), body(snapshot, nowMillis))

  private def header(room: Room, nowMillis: Double, onClose: () => Unit): dom.Element =
    val silent = room.silentSeconds(nowMillis)
    val close = Html.button("icon-button", "close", onClose)
    close.setAttribute("aria-label", "Close")
    Html.add(close, Svg.icon("icon", Icons.Close*))
    val title = Html.text("h2", "sheet-title", DisplayText.roomName(room.title))
    title.id = DetailView.TitleId
    val words = Html.append(
      Html.el("div", "sheet-words"),
      title,
      Html.append(
        Html.el("p", s"fresh ${Freshness.of(silent).css}"),
        Html.span("fresh-dot"),
        Html.textNode(s"${Freshness.text(silent)}, sensor ${room.mac}"),
      ),
    )
    val badge = Html.append(Html.span("badge"), Svg.icon("badge-icon", Icons.Thermometer*))
    Html.append(Html.el("header", "sheet-header"), badge, words, close)

  private def rings(room: Room): dom.Element =
    val row = Html.el("div", "sheet-rings")
    RingGauges.foreach(gauge => Html.add(row, Visuals.ring("ring-large", gauge, room.value(gauge))))
    row

  private def controls(selection: DashSelection, actions: ChartActions): dom.Element =
    val gauges = Gauge.Charted.map { gauge =>
      Segment(gauge.label, s"gauge:${gauge.key}", gauge == selection.gauge, () => actions.pickGauge(gauge))
    }
    val windows = Window.values.toVector.map { window =>
      Segment(window.wire, s"window:${window.wire}", window == selection.window, () => actions.pickWindow(window))
    }
    Html.append(Html.el("div", "sheet-controls"), segmented("Chart", gauges), segmented("Window", windows))

  /** One option of a segmented control. key marks it for focus after a repaint. */
  private final case class Segment(label: String, key: String, isChosen: Boolean, onPress: () => Unit)

  private def segmented(name: String, options: Vector[Segment]): dom.Element =
    val group = Html.el("div", "segmented")
    group.setAttribute("role", "group")
    group.setAttribute("aria-label", name)
    options.foreach { segment =>
      val option = Html.button("segment", segment.key, segment.onPress)
      option.textContent = segment.label
      option.setAttribute("aria-pressed", segment.isChosen.toString)
      Html.add(group, option)
    }
    group

  private def body(snapshot: ChartSnapshot, nowMillis: Double): dom.Element =
    val card = Html.el("section", "chart-card")
    card.setAttribute("aria-busy", (snapshot.status == LoadStatus.Loading).toString)
    def note(words: String): dom.Element = Html.append(card, Html.text("p", "chart-note", words))
    snapshot.status match
      case LoadStatus.Failed(failure) =>
        note(s"The history did not load${PageText.httpSuffix(failure)}.")
      case LoadStatus.Loading if snapshot.points.isEmpty => note("Loading the history.")
      case LoadStatus.Ready if snapshot.points.isEmpty   => note("No samples in this window yet.")
      case LoadStatus.Loading | LoadStatus.Ready =>
        val chart = ChartData(snapshot.points, snapshot.selection.gauge, snapshot.selection.window, nowMillis)
        Html.append(card, stats(snapshot.points, snapshot.selection.gauge), Chart.render(chart), table(chart))

  private def stats(points: Vector[Point], gauge: Gauge): dom.Element =
    val row = Html.el("dl", "stats")
    Series.stats(points).foreach { found =>
      Html.add(
        row,
        statItem("Low", found.low, gauge),
        statItem("Average", found.mean, gauge),
        statItem("High", found.high, gauge),
      )
    }
    row

  private def statItem(name: String, reading: Double, gauge: Gauge): dom.Element =
    Html.append(
      Html.el("div", "stat"),
      Html.text("dt", "stat-name", name),
      Html.text("dd", "stat-value", s"${GaugeText.value(gauge, reading)} ${gauge.unit}"),
    )

  /** The chart as a table, for screen readers and for anyone who wants the numbers. */
  private def table(chart: ChartData): dom.Element =
    val rows = Series.downsample(chart.points, TableRows).reverse
    val grid = Html.el("table", "data-table")
    Html.add(
      grid,
      Html.text("caption", "", s"${chart.gauge.label}, newest first, averaged into ${rows.length} rows"),
      tableHeader(chart.gauge),
    )
    rows.foreach(point => Html.add(grid, tableRow(point, chart)))
    Html.append(Html.el("details", "table-toggle"), Html.text("summary", "", "Show as a table"), grid)

  private def tableHeader(gauge: Gauge): dom.Element =
    val head = Html.el("tr", "")
    Vector("Time", s"${gauge.label} (${gauge.unit})").foreach { title =>
      val cell = Html.text("th", "", title)
      cell.setAttribute("scope", "col")
      Html.add(head, cell)
    }
    head

  private def tableRow(point: Point, chart: ChartData): dom.Element =
    Html.append(
      Html.el("tr", ""),
      Html.text("td", "", DisplayText.moment(point.atMillis, chart.window)),
      Html.text("td", "", GaugeText.value(chart.gauge, point.value)),
    )

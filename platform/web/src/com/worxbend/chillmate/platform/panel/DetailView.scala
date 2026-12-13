package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** What the sheet shows: one room, the chart choice, and the chart's points. */
private[panel] final case class DetailData(
    room: Room,
    selection: DashSelection,
    points: Vector[Point],
    status: LoadStatus,
    nowMillis: Double,
)

/** What a person can do in the sheet. */
private[panel] final case class DetailActions(pickGauge: Gauge => Unit, pickWindow: Window => Unit, close: () => Unit)

/** The content of the room sheet: rings for every gauge, then one gauge over a window. */
private[panel] object DetailView:
  private val RingGauges: Vector[Gauge] = Vector(Gauge.Temperature, Gauge.Humidity, Gauge.Battery, Gauge.Signal)
  private val TableRows: Int = 48

  /** The dialog names itself after this heading. */
  val TitleId: String = "sheet-title"

  /** The header and rings, which change with every refresh. */
  def live(data: DetailData, actions: DetailActions): Vector[dom.Node] = Vector(header(data, actions), rings(data.room))

  /** The controls and chart, which change only when the chart choice or its points do. */
  def chart(data: DetailData, actions: DetailActions): Vector[dom.Node] =
    Vector(controls(data.selection, actions), body(data))

  private def header(data: DetailData, actions: DetailActions): dom.Element =
    val silent = data.room.silentSeconds(data.nowMillis)
    val close = Html.button("icon-button", "close", actions.close)
    close.setAttribute("aria-label", "Close")
    close.appendChild(Svg.icon("icon", Icons.Close*))
    val title = Html.text("h2", "sheet-title", DisplayText.roomName(data.room.title))
    title.id = DetailView.TitleId
    val words = Html.append(
      Html.el("div", "sheet-words"),
      title,
      Html.append(
        Html.el("p", s"fresh ${Freshness.of(silent).css}"),
        Html.el("span", "fresh-dot"),
        dom.document.createTextNode(s"${Freshness.text(silent)}, sensor ${data.room.mac}"),
      ),
    )
    val badge = Html.append(Html.el("span", "badge"), Svg.icon("badge-icon", Icons.Thermometer*))
    Html.append(Html.el("header", "sheet-header"), badge, words, close)

  private def rings(room: Room): dom.Element =
    val row = Html.el("div", "sheet-rings")
    RingGauges.foreach(gauge => row.appendChild(Visuals.ring("ring-large", gauge, room.value(gauge))))
    row

  private def controls(selection: DashSelection, actions: DetailActions): dom.Element =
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
      group.appendChild(option)
    }
    group

  private def body(data: DetailData): dom.Element =
    val card = Html.el("section", "chart-card")
    card.setAttribute("aria-busy", (data.status == LoadStatus.Loading).toString)
    def note(words: String): dom.Element = Html.append(card, Html.text("p", "chart-note", words))
    data.status match
      case LoadStatus.Failed(failure) =>
        note(s"The history did not load${PageText.httpSuffix(failure)}.")
      case LoadStatus.Loading if data.points.isEmpty => note("Loading the history.")
      case _ if data.points.isEmpty                  => note("No samples in this window yet.")
      case _ =>
        val chart = ChartData(data.points, data.selection.gauge, data.selection.window, data.nowMillis)
        Html.append(card, stats(data), Chart.render(chart), table(chart))

  private def stats(data: DetailData): dom.Element =
    val gauge = data.selection.gauge
    val row = Html.el("dl", "stats")
    Series.stats(data.points).foreach { found =>
      row.appendChild(statItem("Low", found.low, gauge))
      row.appendChild(statItem("Average", found.mean, gauge))
      row.appendChild(statItem("High", found.high, gauge))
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
    grid.appendChild(Html.text("caption", "", s"${chart.gauge.label}, newest first, averaged into ${rows.length} rows"))
    grid.appendChild(tableHeader(chart.gauge))
    rows.foreach(point => grid.appendChild(tableRow(point, chart)))
    Html.append(Html.el("details", "table-toggle"), Html.text("summary", "", "Show as a table"), grid)

  private def tableHeader(gauge: Gauge): dom.Element =
    val head = Html.el("tr", "")
    Vector("Time", s"${gauge.label} (${gauge.unit})").foreach { title =>
      val cell = Html.text("th", "", title)
      cell.setAttribute("scope", "col")
      head.appendChild(cell)
    }
    head

  private def tableRow(point: Point, chart: ChartData): dom.Element =
    Html.append(
      Html.el("tr", ""),
      Html.text("td", "", Chart.moment(point.atMillis, chart.window)),
      Html.text("td", "", GaugeText.value(chart.gauge, point.value)),
    )

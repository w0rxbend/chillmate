package com.worxbend.chillmate.platform.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.worxbend.chillmate.platform.android.core.*
import java.time.ZoneId

/** The sensor screen: rings for the latest gauges, and one gauge over 1 hour, 24 hours, or 7 days,
  * as a chart and, on request, as a table. The room comes from the intent; the chosen gauge, window,
  * and whether the table is open survive rotation and process death in the saved state.
  * Exception to the no-var rule: the fields are this screen's views and choices, on the main thread only.
  */
final class DetailActivity extends Activity, Feed.Watcher:
  private lazy val feed: Feed = ChillmateApp.of(this).feed
  private var roomId: Option[RoomId] = None
  private var fallbackTitle: String = ""
  private var gauge: Gauge = Gauge.Temperature
  private var window: Window = Window.Day
  private var tableOpen: Boolean = false
  /** The table's rows as last built, so a redraw rebuilds them only when they change. */
  private var tableRows: Vector[TableRow] = Vector.empty
  private var views: Option[DetailViews] = None

  private final case class DetailViews(
      title: TextView,
      heard: TextView,
      rings: Vector[(Gauge, RingView)],
      extra: TextView,
      gauges: Segmented[Gauge],
      windows: Segmented[Window],
      stats: Vector[TextView],
      chart: ChartPanel,
      note: TextView,
      tableToggle: TextView,
      table: LinearLayout,
      tableCaption: TextView,
      tableHeading: TextView,
      tableBody: LinearLayout,
  )

  override def onCreate(savedInstanceState: Bundle): Unit =
    super.onCreate(savedInstanceState)
    val saved = Option(savedInstanceState)
    roomId = RoomId.from(getIntent.getStringExtra(DetailActivity.RoomKey))
    fallbackTitle = Option(getIntent.getStringExtra(DetailActivity.TitleKey)).getOrElse("")
    gauge = saved.flatMap(b => Option(b.getString(DetailActivity.GaugeKey))).flatMap(Gauge.fromKey)
      .filter(Gauge.Charted.contains).getOrElse(Gauge.Temperature)
    window = Window.parse(saved.flatMap(b => Option(b.getString(DetailActivity.WindowKey))))
    tableOpen = saved.exists(_.getBoolean(DetailActivity.TableKey, false))
    if roomId.isEmpty then finish() else setContentView(build())

  override def onSaveInstanceState(outState: Bundle): Unit =
    super.onSaveInstanceState(outState)
    outState.putString(DetailActivity.GaugeKey, gauge.key)
    outState.putString(DetailActivity.WindowKey, window.wire)
    outState.putBoolean(DetailActivity.TableKey, tableOpen)

  override def onStart(): Unit =
    super.onStart()
    feed.watch(this)
    openChart()
    render()

  override def onStop(): Unit =
    feed.unwatch(this)
    super.onStop()

  def feedChanged(): Unit = render()

  override def showsChart: Boolean = true

  private def openChart(): Unit = roomId.foreach(id => feed.openChart(ChartKey(id, gauge, window)))

  private def build(): View =
    val root = Ui.column(this)
    Ui.fitSystemBars(root, Ui.px(this, 16f))

    val header = Ui.row(this)
    header.addView(IconView(this, Icon.Back, "Back")(() => finish()))
    val words = Ui.column(this)
    words.setPadding(Ui.px(this, 8f), 0, 0, 0)
    val title = Ui.text(this, 22f, Palette.Ink, Ui.Bold)
    // A long name ends in an ellipsis, as on its card; TalkBack still reads all of it.
    title.setSingleLine(true)
    title.setEllipsize(TextUtils.TruncateAt.END)
    Ui.heading(title)
    val heard = Ui.text(this, 13f, Palette.Muted, Ui.Medium)
    words.addView(title)
    words.addView(heard)
    header.addView(words, Ui.weighted(1f))
    header.addView(IconView(this, Icon.Refresh, "Refresh")(() => {
      feed.refresh()
      feed.reloadChart()
    }))
    root.addView(header, Ui.wide())

    val scroll = ScrollView(this)
    val body = Ui.column(this)
    body.setPadding(0, Ui.px(this, 12f), 0, Ui.px(this, 12f))
    scroll.addView(body)
    root.addView(scroll, Ui.rest())

    val ringRow = Ui.row(this)
    val rings = Gauge.Rings.map(g => g -> RingView(this, g))
    rings.foreach((_, ring) => ringRow.addView(ring, Ui.weighted(1f)))
    body.addView(ringRow, Ui.wide())

    val extra = Ui.text(this, 13f, Palette.Muted, Ui.Medium)
    extra.setGravity(Gravity.CENTER_HORIZONTAL)
    body.addView(extra, spaced(4f))

    val gauges = Segmented(this, "Chart", Gauge.Charted.map(g => g -> g.label))(pickGauge)
    body.addView(gauges, spaced(16f))
    val windows = Segmented(this, "Window", Window.values.toVector.map(w => w -> w.wire))(pickWindow)
    body.addView(windows, spaced(10f))

    val statsRow = Ui.row(this)
    val stats = Vector("Low", "Average", "High").map { name =>
      val cell = Ui.column(this)
      cell.setGravity(Gravity.CENTER_HORIZONTAL)
      // TalkBack reads the name and its value as one item.
      cell.setScreenReaderFocusable(true)
      val label = Ui.text(this, 12f, Palette.Faint, Ui.Medium)
      label.setText(name)
      val value = Ui.text(this, 18f, Palette.Ink, Ui.Bold)
      // One line that shrinks to fit its third of the row; a fixed height lets auto-size see the room.
      value.setMaxLines(1)
      value.setAutoSizeTextTypeUniformWithConfiguration(10, 18, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
      cell.addView(label)
      cell.addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, value.getLineHeight))
      statsRow.addView(cell, Ui.weighted(1f))
      value
    }
    body.addView(statsRow, spaced(18f))

    val chart = ChartPanel(this)
    body.addView(chart, spaced(12f))
    val note = Ui.text(this, 15f, Palette.Muted)
    note.setGravity(Gravity.CENTER_HORIZONTAL)
    Ui.announced(note)
    body.addView(note, spaced(12f))

    val toggleRow = Ui.row(this)
    val tableToggle = Ui.pill(this, DetailActivity.ShowTable, primary = false)(() => toggleTable())
    toggleRow.addView(tableToggle, Ui.wrap())
    body.addView(toggleRow, spaced(14f))
    val table = Ui.column(this)
    val tableCaption = Ui.text(this, 13f, Palette.Muted, Ui.Medium)
    table.addView(tableCaption, Ui.wide())
    val (headings, timeHeading, tableHeading) = tableLine(Palette.Faint, Palette.Faint, 12f)
    timeHeading.setText(DetailActivity.TimeHeading)
    table.addView(headings, Ui.wide())
    val tableBody = Ui.column(this)
    table.addView(tableBody, Ui.wide())
    body.addView(table, spaced(10f))

    views = Some(
      DetailViews(
        title, heard, rings, extra, gauges, windows, stats, chart, note, tableToggle, table, tableCaption, tableHeading,
        tableBody,
      )
    )
    root

  /** One row of the table and its two cells: the time on the left, the value on the right. */
  private def tableLine(timeColour: Int, valueColour: Int, size: Float): (LinearLayout, TextView, TextView) =
    val line = Ui.row(this)
    line.setMinimumHeight(Ui.px(this, 36f))
    line.setPadding(Ui.px(this, 4f), 0, Ui.px(this, 4f), 0)
    val time = Ui.text(this, size, timeColour, Ui.Medium)
    val value = Ui.text(this, size, valueColour, Ui.Medium)
    value.setGravity(Gravity.END)
    line.addView(time, Ui.weighted(1f))
    line.addView(value, Ui.weighted(1f))
    (line, time, value)

  private def toggleTable(): Unit =
    tableOpen = !tableOpen
    render()

  private def spaced(top: Float): LinearLayout.LayoutParams =
    val params = Ui.wide()
    params.topMargin = Ui.px(this, top)
    params

  private def pickGauge(next: Gauge): Unit =
    gauge = next
    openChart()
    render()

  private def pickWindow(next: Window): Unit =
    window = next
    openChart()
    render()

  private def render(): Unit =
    for
      v <- views
      id <- roomId
    do
      val state = feed.state
      val now = System.currentTimeMillis()
      val accent = state.accent(id)
      val room = state.room(id)
      Ui.say(v.title, DisplayText.roomName(room.fold(fallbackTitle)(_.title)))
      val (heard, heardColour) = DetailText.heard(room, state, now)
      Ui.say(v.heard, heard)
      v.heard.setTextColor(heardColour)
      val stale = room.exists(_.freshness(now) == Freshness.Silent)
      v.rings.foreach { (g, ring) =>
        val value = room.flatMap(_.value(g))
        val low = g == Gauge.Battery && value.exists(_ <= Gauge.LowBatteryPercent)
        ring.show(RingReading(value, if low then Palette.Silent else accent, stale))
      }
      val weight = room.flatMap(_.value(Gauge.Weight)).map(kg => s"Weight ${GaugeText.withUnit(Gauge.Weight, kg)}")
      Ui.say(v.extra, weight.getOrElse(""))
      Ui.gone(v.extra, weight.isEmpty)
      v.gauges.choose(gauge, accent)
      v.windows.choose(window, accent)
      renderChart(v, feed.chartSnapshot, accent, now)

  private def renderChart(v: DetailViews, snapshot: ChartSnapshot, accent: Int, now: Long): Unit =
    val stats = Series.stats(snapshot.points)
    v.stats.zip(Vector[SeriesStats => Double](_.low, _.mean, _.high)).foreach { (cell, pick) =>
      cell.setText(stats.fold("–")(found => GaugeText.withUnit(gauge, pick(found))))
    }
    val note = DetailText.note(snapshot)
    Ui.say(v.note, note)
    Ui.gone(v.note, note.isEmpty)
    Ui.gone(v.chart, snapshot.points.isEmpty)
    if snapshot.points.nonEmpty then v.chart.show(ChartData(snapshot.points, gauge, window, now, accent))
    renderTable(v, snapshot.points)

  /** The toggle shows while there is a chart; the rows are built only while the table is open. */
  private def renderTable(v: DetailViews, points: Vector[Point]): Unit =
    Ui.gone(v.tableToggle, points.isEmpty)
    Ui.say(v.tableToggle, if tableOpen then DetailActivity.HideTable else DetailActivity.ShowTable)
    val rows = if tableOpen then ChartTable.rows(points, gauge, window, ZoneId.systemDefault()) else Vector.empty
    Ui.gone(v.table, rows.isEmpty)
    if rows != tableRows then
      tableRows = rows
      Ui.say(v.tableCaption, ChartTable.caption(gauge, points.length, rows.length))
      Ui.say(v.tableHeading, gauge.label)
      v.tableBody.removeAllViews()
      rows.foreach { row =>
        val (line, time, value) = tableLine(Palette.Muted, Palette.Ink, 14f)
        time.setText(row.time)
        value.setText(row.value)
        line.setScreenReaderFocusable(true)
        line.setContentDescription(row.spoken)
        v.tableBody.addView(line, Ui.wide())
      }

object DetailActivity:
  private val RoomKey: String = "room"
  private val TitleKey: String = "title"
  private val GaugeKey: String = "gauge"
  private val WindowKey: String = "window"
  private val TableKey: String = "table"
  private val ShowTable: String = "Show as a table"
  private val HideTable: String = "Hide the table"
  private val TimeHeading: String = "Time"

  def intent(context: Context, room: Room): Intent =
    Intent(context, classOf[DetailActivity])
      .putExtra(RoomKey, room.id.value)
      .putExtra(TitleKey, room.title)

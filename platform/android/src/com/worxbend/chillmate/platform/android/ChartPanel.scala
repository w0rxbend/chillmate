package com.worxbend.chillmate.platform.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.worxbend.chillmate.platform.android.core.*
import java.time.ZoneId

/** What the chart draws: one gauge over a window, in the room's colour. */
final case class ChartData(points: Vector[Point], gauge: Gauge, window: Window, nowMillis: Long, accent: Int)

/** One gauge over a window with grid lines, value words in a column on the left, time words under
  * the plot, and a touch readout. A sideways drag, or a finger held still, shows the readout; an
  * up or down drag scrolls the page instead. The finger's x is kept, not a point, so a redraw with
  * new data while the finger rests keeps the readout.
  * Exception to the no-var rule: chart, the touch fields, and plot are the view's state, on the main thread.
  */
final class ChartPanel(context: Context) extends View(context):
  private val Buckets: Int = 300
  private val GridFractions: Vector[Float] = Vector(0.25f, 0.5f, 0.75f)
  private def d(value: Float): Float = Ui.dp(context, value)

  private val touchSlop: Int = ViewConfiguration.get(context).getScaledTouchSlop
  private val holdMillis: Long = ViewConfiguration.getLongPressTimeout.toLong

  private var chart: Option[(ChartData, Vector[Point], PlotDomain)] = None
  /** Where the readout is, once the gesture is the chart's. */
  private var touchX: Option[Float] = None
  /** Where the finger went down, until the gesture is the chart's or the page's. */
  private var downAt: Option[(Float, Float)] = None
  private var lastX: Float = 0f
  private val hold: Runnable = () => claim()

  private val plot = RectF()
  private val tip = RectF()
  private val grid = Draw.line(Palette.Line, d(1f))
  private val cross = Draw.line(Palette.Muted, d(1f))
  private val axis = Draw.words(Palette.Faint, Ui.sp(context, 12f), Ui.Medium)
  private val tipWords = Draw.words(Palette.Ink, Ui.sp(context, 13f), Ui.Medium)
  private val tipFill = Draw.fill(Palette.Raised)
  private val dot = Draw.fill(Palette.Ink)

  /** The readout's height, the plot's top and height, and the time words' baseline below the plot. */
  private val tipHeight: Float = tipWords.descent() - tipWords.ascent() + d(12f)
  private val plotTop: Float = math.max(d(20f), tipHeight - d(8f))
  private val plotHeight: Float = d(196f)
  private val timeGap: Float = d(9f) - axis.ascent()
  private val axisCap: Float = Draw.capHeight(axis)

  def show(data: ChartData): Unit =
    val points = Series.downsample(data.points, Buckets)
    val domain = Plot.windowDomain(points, data.nowMillis, data.window.spanMillis, data.gauge.scale.minSpan)
    chart = Some((data, points, domain))
    val words = Series.stats(data.points).fold("no samples") { stats =>
      s"low ${GaugeText.withUnit(data.gauge, stats.low)}, high ${GaugeText.withUnit(data.gauge, stats.high)}"
    }
    setContentDescription(s"${data.gauge.label} over the last ${data.window.label}, $words")
    invalidate()

  override def onMeasure(widthSpec: Int, heightSpec: Int): Unit =
    val height = plotTop + plotHeight + timeGap + axis.descent() + d(1f)
    setMeasuredDimension(View.MeasureSpec.getSize(widthSpec), math.ceil(height).toInt)

  override def onTouchEvent(event: MotionEvent): Boolean =
    if chart.isEmpty then false
    else
      event.getActionMasked match
        case MotionEvent.ACTION_DOWN =>
          downAt = Some((event.getX, event.getY))
          lastX = event.getX
          val _ = postDelayed(hold, holdMillis)
          true
        case MotionEvent.ACTION_MOVE =>
          lastX = event.getX
          if touchX.isDefined then
            touchX = Some(lastX)
            invalidate()
            true
          else
            downAt.fold(false) { (startX, startY) =>
              val across = math.abs(event.getX - startX)
              val down = math.abs(event.getY - startY)
              if across > touchSlop && across > down then
                claim()
                true
              else if down > touchSlop then
                release()
                false
              else true
            }
        case MotionEvent.ACTION_UP | MotionEvent.ACTION_CANCEL =>
          release()
          true
        case _ => true

  override def onDetachedFromWindow(): Unit =
    val _ = removeCallbacks(hold)
    super.onDetachedFromWindow()

  /** The gesture is the chart's: the page stops scrolling and the readout follows the finger. */
  private def claim(): Unit =
    val _ = removeCallbacks(hold)
    if downAt.isDefined then
      getParent.requestDisallowInterceptTouchEvent(true)
      touchX = Some(lastX)
      invalidate()

  private def release(): Unit =
    val _ = removeCallbacks(hold)
    if touchX.isDefined then
      getParent.requestDisallowInterceptTouchEvent(false)
      touchX = None
      invalidate()
    downAt = None

  override def onDraw(canvas: Canvas): Unit =
    chart.foreach { (data, points, domain) =>
      val zone = ZoneId.systemDefault()
      val high = GaugeText.withUnit(data.gauge, domain.high)
      val low = GaugeText.withUnit(data.gauge, domain.low)
      val gutter = math.max(axis.measureText(high), axis.measureText(low)) + d(8f)
      plot.set(gutter, plotTop, getWidth.toFloat, plotTop + plotHeight)
      GridFractions.foreach { fraction =>
        val y = plot.top + plot.height * fraction
        canvas.drawLine(plot.left, y, plot.right, y, grid)
      }
      Draw.series(canvas, plot, points, domain, data.accent, d(2.5f))
      axis.setTextAlign(Paint.Align.RIGHT)
      canvas.drawText(high, gutter - d(8f), plot.top + axisCap, axis)
      canvas.drawText(low, gutter - d(8f), plot.bottom, axis)
      axis.setTextAlign(Paint.Align.LEFT)
      val times = ChartAxis.times(domain, data.window, zone)
      ChartAxis.place(times, plot.width.toDouble, text => axis.measureText(text).toDouble, d(8f).toDouble).foreach {
        (label, left) => canvas.drawText(label.text, plot.left + left.toFloat, plot.bottom + timeGap, axis)
      }
      touchX
        .flatMap(x => Plot.nearest(points, domain, (x - plot.left).toDouble, plot.width.toDouble))
        .foreach(drawReadout(canvas, data, domain, zone, _))
    }

  private def drawReadout(canvas: Canvas, data: ChartData, domain: PlotDomain, zone: ZoneId, point: Point): Unit =
    val x = plot.left + domain.x(point.atMillis, plot.width.toDouble).toFloat
    val y = plot.top + domain.y(point.value, plot.height.toDouble).toFloat
    canvas.drawLine(x, plot.top, x, plot.bottom, cross)
    dot.setColor(data.accent)
    canvas.drawCircle(x, y, d(5f), dot)
    val words = s"${GaugeText.withUnit(data.gauge, point.value)}, ${DisplayText.moment(point.atMillis, data.window, zone)}"
    val width = tipWords.measureText(words) + d(20f)
    val left = math.max(0f, math.min(x - width / 2, getWidth - width))
    tip.set(left, 0f, left + width, tipHeight)
    canvas.drawRoundRect(tip, tipHeight / 2, tipHeight / 2, tipFill)
    canvas.drawText(words, left + d(10f), (tipHeight - tipWords.ascent() - tipWords.descent()) / 2, tipWords)

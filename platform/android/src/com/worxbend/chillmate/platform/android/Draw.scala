package com.worxbend.chillmate.platform.android

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import com.worxbend.chillmate.platform.android.core.*

/** Canvas helpers shared by the card, the ring, and the chart. */
object Draw:
  /** The ring's open arc: 270 degrees with its gap at the bottom, as on the web panel. */
  val RingStart: Float = 135f
  val RingSweep: Float = 270f
  private val MinimumArc: Double = 0.02

  def fill(colour: Int): Paint =
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.setColor(colour)
    paint

  def line(colour: Int, width: Float): Paint =
    val paint = fill(colour)
    paint.setStyle(Paint.Style.STROKE)
    paint.setStrokeWidth(width)
    paint.setStrokeCap(Paint.Cap.ROUND)
    paint.setStrokeJoin(Paint.Join.ROUND)
    paint

  def words(colour: Int, size: Float, face: android.graphics.Typeface): TextPaint =
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    paint.setColor(colour)
    paint.setTextSize(size)
    paint.setTypeface(face)
    paint.setFontFeatureSettings("tnum")
    paint

  /** How far a digit reaches above the baseline, for placing numbers by what is drawn, not by line height. */
  def capHeight(paint: Paint): Float =
    val bounds = Rect()
    paint.getTextBounds("8", 0, 1, bounds)
    -bounds.top.toFloat

  /** Sets paint to size, or smaller so text fits width, but not under half of size.
    * Large fonts grow faster than a fixed column; this keeps a label inside it.
    */
  def shrinkToFit(paint: Paint, size: Float, text: String, width: Float): Unit =
    paint.setTextSize(size)
    val wide = paint.measureText(text)
    if wide > width && wide > 0f then
      val floor = size / 2
      // Text width is not quite proportional to size, so step down until it really fits.
      val fitting = Iterator
        .iterate(size * width / wide)(_ * 0.97f)
        .takeWhile(_ > floor)
        .find { candidate =>
          paint.setTextSize(candidate)
          paint.measureText(text) <= width
        }
      paint.setTextSize(fitting.getOrElse(floor))

  /** text cut with an ellipsis to fit width. */
  def fit(text: String, paint: TextPaint, width: Float): String =
    TextUtils.ellipsize(text, paint, math.max(0f, width), TextUtils.TruncateAt.END).toString

  /** A track and a value arc for gauge inside box. A small arc stays visible at the bottom of the scale. */
  def ring(canvas: Canvas, box: RectF, gauge: Gauge, value: Option[Double], track: Paint, arc: Paint): Unit =
    canvas.drawArc(box, RingStart, RingSweep, false, track)
    value.filter(_.isFinite).foreach { reading =>
      val fraction = math.max(gauge.scale.fraction(reading), MinimumArc)
      canvas.drawArc(box, RingStart, (RingSweep * fraction).toFloat, false, arc)
    }

  /** How much of a stale sensor's rings and lines show, as on the web panel (opacity 0.45). */
  val StaleAlpha: Int = 115

  /** A line over the points in box, a soft fill under it, and a dot for each isolated point.
    * alpha fades all of it, for a sensor that has gone silent.
    */
  def series(
      canvas: Canvas,
      box: RectF,
      points: Vector[Point],
      domain: PlotDomain,
      colour: Int,
      width: Float,
      alpha: Int = 255,
  ): Unit =
    val stroke = line(colour, width)
    stroke.setAlpha(alpha)
    val area = fill(colour)
    val shade = Palette.withAlpha(colour, 90 * alpha / 255)
    area.setShader(LinearGradient(0f, box.top, 0f, box.bottom, shade, Palette.withAlpha(colour, 0), Shader.TileMode.CLAMP))
    val dot = fill(colour)
    dot.setAlpha(alpha)
    def x(point: Point): Float = box.left + domain.x(point.atMillis, box.width.toDouble).toFloat
    def y(point: Point): Float = box.top + domain.y(point.value, box.height.toDouble).toFloat
    Plot.runs(points, domain).foreach { run =>
      if run.length == 1 then canvas.drawCircle(x(run.head), y(run.head), width * 1.4f, dot)
      else
        val path = Path()
        path.moveTo(x(run.head), y(run.head))
        run.tail.foreach(point => path.lineTo(x(point), y(point)))
        val under = Path(path)
        under.lineTo(x(run.last), box.bottom)
        under.lineTo(x(run.head), box.bottom)
        under.close()
        canvas.drawPath(under, area)
        canvas.drawPath(path, stroke)
    }

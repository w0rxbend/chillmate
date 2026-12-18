package com.worxbend.chillmate.platform.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.worxbend.chillmate.platform.android.core.*

/** What a ring shows: a value, its colour, and whether the sensor has gone silent. */
final case class RingReading(value: Option[Double], colour: Int, stale: Boolean)

/** A watch-style ring for one gauge on the sensor screen, with the value in the middle and the name under it.
  * The ring grows with the font size as far as its column allows; the number and name then shrink to fit.
  * Exception to the no-var rule: reading is the ring's one state value.
  */
final class RingView(context: Context, gauge: Gauge) extends View(context):
  private def d(value: Float): Float = Ui.dp(context, value)

  private val NumberSize: Float = Ui.sp(context, 18f)
  private val UnitSize: Float = Ui.sp(context, 11f)
  private val NameSize: Float = Ui.sp(context, 12f)
  private val stroke: Float = d(7f)
  private val edge: Float = d(6f)

  private var reading: RingReading = RingReading(None, Palette.accent(0), stale = false)
  private val box = RectF()
  private val track = Draw.line(Palette.Track, stroke)
  private val arc = Draw.line(Palette.accent(0), stroke)
  private val number = Draw.words(Palette.Ink, NumberSize, Ui.Bold)
  private val unitWords = Draw.words(Palette.Muted, UnitSize, Ui.Medium)
  private val name = Draw.words(Palette.Muted, NameSize, Ui.Medium)

  number.setTextAlign(Paint.Align.CENTER)
  unitWords.setTextAlign(Paint.Align.CENTER)
  name.setTextAlign(Paint.Align.CENTER)

  def show(next: RingReading): Unit =
    if reading != next then
      reading = next
      val said = next.value.fold("unknown")(GaugeText.withUnit(gauge, _))
      setContentDescription(s"${gauge.label} $said${if next.stale then ", not current" else ""}")
      invalidate()

  /** At least 34 dp, more when "-100" in the number's size needs it, and never wider than the column. */
  private def radius(width: Float): Float =
    val wanted = math.max(d(34f), number.measureText("-100") / 2 + stroke / 2 + d(4f))
    math.max(d(8f), math.min(width / 2 - edge, wanted))

  private def nameBase(radius: Float): Float = edge + 2 * radius + d(6f) - name.ascent()

  /** How wide text may be between depths top and bottom from the centre (down is positive),
    * inside a circle of radius inner. Below the centre the ring is also open between its two
    * ends, which point 45 degrees either side of straight down, so text there may use that gap.
    */
  private def across(inner: Float, top: Float, bottom: Float): Float =
    val far = math.max(math.abs(top), math.abs(bottom))
    val inside = if far < inner then 2 * math.sqrt((inner * inner - far * far).toDouble).toFloat else 0f
    val gap = if top > 0f then 2 * top - stroke else 0f
    math.max(inside, gap)

  override def onMeasure(widthSpec: Int, heightSpec: Int): Unit =
    val width = View.MeasureSpec.getSize(widthSpec)
    number.setTextSize(NumberSize)
    val height = nameBase(radius(width.toFloat)) + name.descent() + d(4f)
    setMeasuredDimension(width, math.ceil(height).toInt)

  override def onDraw(canvas: Canvas): Unit =
    val RingReading(value, colour, stale) = reading
    number.setTextSize(NumberSize)
    val ring = radius(getWidth.toFloat)
    val centreX = getWidth / 2f
    val centreY = edge + ring
    box.set(centreX - ring, centreY - ring, centreX + ring, centreY + ring)
    arc.setColor(colour)
    val alpha = if stale then Draw.StaleAlpha else 255
    arc.setAlpha(alpha)
    track.setAlpha(alpha)
    Draw.ring(canvas, box, gauge, value, track, arc)

    // The number is centred on the ring and the unit sits under it, towards the open bottom.
    // Each is fitted to the ring's width at the depth it reaches, so neither touches the stroke.
    val inner = ring - stroke / 2 - d(3f)
    val figure = GaugeText.maybe(gauge, value)
    val numberCap = Draw.capHeight(number)
    Draw.shrinkToFit(number, NumberSize, figure, across(inner, -numberCap / 2, numberCap / 2))
    val numberBase = centreY + Draw.capHeight(number) / 2
    val unitTop = numberBase - centreY + d(5f)
    unitWords.setTextSize(UnitSize)
    val unitBottom = unitTop + Draw.capHeight(unitWords)
    Draw.shrinkToFit(unitWords, UnitSize, gauge.unit, across(inner, unitTop, unitBottom))
    number.setColor(if stale then Palette.Muted else Palette.Ink)
    unitWords.setColor(if stale then Palette.Faint else Palette.Muted)
    canvas.drawText(figure, centreX, numberBase, number)
    canvas.drawText(gauge.unit, centreX, centreY + unitTop + Draw.capHeight(unitWords), unitWords)

    // Sized by the longest ring name, so the four names under a row of rings match.
    Draw.shrinkToFit(name, NameSize, RingView.LongestName, getWidth - d(4f))
    canvas.drawText(Draw.fit(gauge.label, name, getWidth - d(4f)), centreX, nameBase(ring), name)

object RingView:
  private val LongestName: String = Gauge.Rings.map(_.label).maxBy(_.length)

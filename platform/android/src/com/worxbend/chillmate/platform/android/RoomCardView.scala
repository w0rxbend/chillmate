package com.worxbend.chillmate.platform.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RoundRectShape
import android.view.View
import com.worxbend.chillmate.platform.android.core.*

/** What one card shows: the room, its colour, and its last day of temperature. */
final case class CardData(room: Room, accent: Int, trend: Vector[Point], nowMillis: Long)

/** One room as a card drawn on a canvas: name, freshness, battery, temperature, a humidity ring,
  * signal bars, and the 24-hour temperature sparkline. Tapping it opens the sensor screen.
  * Every line is placed from its paint's font metrics, so the card grows with the phone's font size.
  * A silent sensor's readings are drawn faded and grey, as on the web panel.
  * Exception to the no-var rule: data is the card's one state value, replaced on each refresh.
  */
final class RoomCardView(context: Context)(onPick: Room => Unit) extends View(context):
  private val TrendBuckets: Int = 96
  private def d(value: Float): Float = Ui.dp(context, value)

  private val BigSize: Float = Ui.sp(context, 46f)
  private val UnitSize: Float = Ui.sp(context, 18f)
  private val LabelSize: Float = Ui.sp(context, 12f)
  private val pad: Float = d(18f)
  private val badgeRadius: Float = d(18f)
  private val ringStroke: Float = d(6f)

  private var data: Option[CardData] = None
  private val box = RectF()
  private val background = Draw.fill(Palette.Surface)
  private val border = Draw.line(Palette.Line, d(1f))
  private val title = Draw.words(Palette.Ink, Ui.sp(context, 17f), Ui.Bold)
  private val small = Draw.words(Palette.Muted, Ui.sp(context, 13f), Ui.Medium)
  private val faint = Draw.words(Palette.Faint, LabelSize, android.graphics.Typeface.DEFAULT)
  private val ringName = Draw.words(Palette.Faint, LabelSize, android.graphics.Typeface.DEFAULT)
  private val big = Draw.words(Palette.Ink, BigSize, Ui.Medium)
  private val unit = Draw.words(Palette.Muted, UnitSize, Ui.Medium)
  private val ringNumber = Draw.words(Palette.Ink, Ui.sp(context, 14f), Ui.Bold)
  private val badgeLetter = Draw.words(Palette.Ink, Ui.sp(context, 16f), Ui.Bold)
  private val dot = Draw.fill(Palette.Live)
  private val badge = Draw.fill(Palette.Raised)
  private val track = Draw.line(Palette.Track, ringStroke)
  private val arc = Draw.line(Palette.accent(0), ringStroke)
  private val barOn = Draw.fill(Palette.Muted)
  private val barOff = Draw.fill(Palette.Track)
  private val batteryLine = Draw.line(Palette.Muted, d(1.3f))
  private val batteryFill = Draw.fill(Palette.Muted)

  ringNumber.setTextAlign(Paint.Align.CENTER)
  ringName.setTextAlign(Paint.Align.CENTER)
  badgeLetter.setTextAlign(Paint.Align.CENTER)

  /** Where each line sits down the card, from the top edge. */
  private final case class Rows(
      titleBase: Float,
      freshBase: Float,
      middleTop: Float,
      figureBase: Float,
      signalBase: Float,
      ringRadius: Float,
      ringCentreY: Float,
      humidityBase: Float,
      sparkTop: Float,
      rangeBase: Float,
      height: Int,
  )

  /** Text sizes are fixed for the life of the view, so the rows are worked out once. The ring is
    * at least 28 dp and grows until 100% fits inside its stroke.
    */
  private val rows: Rows =
    val titleBase = pad - title.ascent()
    val freshBase = titleBase + title.descent() + d(2f) - small.ascent()
    val middleTop = math.max(pad + 2 * badgeRadius, freshBase + small.descent()) + d(10f)
    val figureBase = middleTop + d(16f) + Draw.capHeight(big)
    val signalBase = figureBase + d(8f) - small.ascent()
    val ringRadius = math.max(d(28f), ringNumber.measureText("100%") / 2 + ringStroke / 2 + d(4f))
    val ringCentreY = middleTop + ringRadius
    val humidityBase = ringCentreY + ringRadius + d(3f) - ringName.ascent()
    val middleBottom = math.max(signalBase + small.descent(), humidityBase + ringName.descent())
    val sparkTop = middleBottom + d(8f)
    val rangeBase = sparkTop + d(40f) + d(11f) - faint.ascent()
    Rows(titleBase, freshBase, middleTop, figureBase, signalBase, ringRadius, ringCentreY, humidityBase, sparkTop,
      rangeBase, math.ceil(rangeBase + pad).toInt)

  private val bigCap: Float = Draw.capHeight(big)
  private val unitCap: Float = Draw.capHeight(unit)

  setClickable(true)
  setFocusable(true)
  setOnClickListener(_ => data.foreach(card => onPick(card.room)))

  def show(card: CardData): Unit =
    if !data.contains(card) then
      data = Some(card)
      setContentDescription(CardText.spoken(card.room, card.nowMillis))
      invalidate()

  override def onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int): Unit =
    val radius = d(24f)
    val corners = Array.fill(8)(radius)
    val mask = ShapeDrawable(RoundRectShape(corners, null, null))
    setForeground(Ui.ripple(null, mask))

  override def onMeasure(widthSpec: Int, heightSpec: Int): Unit =
    setMeasuredDimension(View.MeasureSpec.getSize(widthSpec), rows.height)

  override def onDraw(canvas: Canvas): Unit = data.foreach(draw(canvas, _))

  private def draw(canvas: Canvas, card: CardData): Unit =
    val room = card.room
    val width = getWidth.toFloat
    val height = getHeight.toFloat
    val silent = room.silentSeconds(card.nowMillis)
    val freshness = Freshness.of(silent)
    val stale = freshness == Freshness.Silent
    drawFrame(canvas, card.accent, freshness, width, height)

    // Top row: badge, name, freshness, battery.
    badge.setColor(Palette.withAlpha(card.accent, 56))
    canvas.drawCircle(pad + badgeRadius, pad + badgeRadius, badgeRadius, badge)
    badgeLetter.setColor(card.accent)
    val name = DisplayText.roomName(room.title)
    canvas.drawText(DisplayText.initial(name), pad + badgeRadius, pad + badgeRadius + Draw.capHeight(badgeLetter) / 2, badgeLetter)
    val textLeft = pad + 2 * badgeRadius + d(12f)
    val batteryWidth = drawBattery(canvas, room, width - pad, rows.titleBase - d(2f))
    canvas.drawText(Draw.fit(name, title, width - textLeft - pad - batteryWidth - d(8f)), textLeft, rows.titleBase, title)
    dot.setColor(Palette.freshness(freshness))
    canvas.drawCircle(textLeft + d(4f), rows.freshBase - Draw.capHeight(small) / 2, d(4f), dot)
    small.setColor(if freshness == Freshness.Live then Palette.Muted else Palette.freshness(freshness))
    canvas.drawText(Draw.fit(Freshness.text(silent), small, width - textLeft - d(14f) - pad), textLeft + d(14f), rows.freshBase, small)

    // Middle: the humidity ring on the right, then the temperature and the signal in the space left of it.
    val radius = rows.ringRadius
    val ringCentreX = width - pad - radius - d(4f)
    val ringWords = "Humidity"
    Draw.shrinkToFit(ringName, LabelSize, ringWords, 2 * (width - d(10f) - ringCentreX))
    val ringLeft = ringCentreX - math.max(radius, ringName.measureText(ringWords) / 2)
    box.set(ringCentreX - radius, rows.ringCentreY - radius, ringCentreX + radius, rows.ringCentreY + radius)
    arc.setColor(card.accent)
    fade(stale, track, arc)
    val humidity = room.value(Gauge.Humidity)
    Draw.ring(canvas, box, Gauge.Humidity, humidity, track, arc)
    ringNumber.setColor(if stale then Palette.Muted else Palette.Ink)
    val humidityWords = humidity.fold("–")(GaugeText.withUnit(Gauge.Humidity, _))
    val numberY = rows.ringCentreY + Draw.capHeight(ringNumber) / 2
    canvas.drawText(Draw.fit(humidityWords, ringNumber, 2 * radius - ringStroke - d(4f)), ringCentreX, numberY, ringNumber)
    canvas.drawText(ringWords, ringCentreX, rows.humidityBase, ringName)

    val figure = GaugeText.maybe(Gauge.Temperature, room.value(Gauge.Temperature))
    drawFigure(canvas, figure, stale, ringLeft - d(8f) - pad)
    drawSignal(canvas, room, pad, rows.signalBase, ringLeft - d(8f))

    // Bottom: the 24-hour sparkline and its range.
    box.set(pad, rows.sparkTop, width - pad, rows.sparkTop + d(40f))
    val points = Series.downsample(card.trend, TrendBuckets)
    if points.nonEmpty then
      val domain = Plot.windowDomain(points, card.nowMillis, Window.Day.spanMillis, Gauge.Temperature.scale.minSpan)
      Draw.series(canvas, box, points, domain, card.accent, d(2f), if stale then Draw.StaleAlpha else 255)
    // The range is a sentence, so it shrinks to fit before it would lose its end to an ellipsis.
    val range = CardText.range(card.trend, silent)
    Draw.shrinkToFit(faint, LabelSize, range, width - 2 * pad)
    canvas.drawText(Draw.fit(range, faint, width - 2 * pad), pad, rows.rangeBase, faint)

  /** The temperature and its unit, made smaller when a large font would push them into the ring. */
  private def drawFigure(canvas: Canvas, figure: String, stale: Boolean, space: Float): Unit =
    big.setTextSize(BigSize)
    unit.setTextSize(UnitSize)
    val gap = d(4f)
    val wide = big.measureText(figure) + gap + unit.measureText("°C")
    val scale = if wide > space && wide > 0f then math.max(0.5f, space / wide) else 1f
    big.setTextSize(BigSize * scale)
    unit.setTextSize(UnitSize * scale)
    big.setColor(if stale then Palette.Muted else Palette.Ink)
    unit.setColor(if stale then Palette.Faint else Palette.Muted)
    canvas.drawText(figure, pad, rows.figureBase, big)
    val unitBase = rows.figureBase - bigCap * scale + unitCap * scale
    canvas.drawText("°C", pad + big.measureText(figure) + gap * scale, unitBase, unit)

  /** Fades a ring for a silent sensor, and brings it back for a live one. */
  private def fade(stale: Boolean, paints: Paint*): Unit =
    paints.foreach(_.setAlpha(if stale then Draw.StaleAlpha else 255))

  private def drawFrame(canvas: Canvas, accent: Int, freshness: Freshness, width: Float, height: Float): Unit =
    val radius = d(24f)
    val tint = if freshness == Freshness.Silent then Palette.Surface else Palette.mix(Palette.Surface, accent, 0.16)
    background.setShader(LinearGradient(0f, 0f, width * 0.6f, height, tint, Palette.Surface, Shader.TileMode.CLAMP))
    box.set(d(0.5f), d(0.5f), width - d(0.5f), height - d(0.5f))
    canvas.drawRoundRect(box, radius, radius, background)
    val edge = freshness match
      case Freshness.Late | Freshness.Silent  => Palette.withAlpha(Palette.freshness(freshness), 140)
      case Freshness.Live | Freshness.Unknown => Palette.Line
    border.setColor(edge)
    canvas.drawRoundRect(box, radius, radius, border)

  /** Draws the battery icon and level ending at right. Returns the width used. */
  private def drawBattery(canvas: Canvas, room: Room, right: Float, baseline: Float): Float =
    val level = room.value(Gauge.Battery)
    val low = level.exists(_ <= Gauge.LowBatteryPercent)
    val colour = if low then Palette.Silent else Palette.Muted
    val words = level.fold("–")(GaugeText.withUnit(Gauge.Battery, _))
    small.setColor(colour)
    val textWidth = small.measureText(words)
    canvas.drawText(words, right - textWidth, baseline, small)
    val iconRight = right - textWidth - d(6f)
    val iconWidth = d(20f)
    val top = baseline - d(10f)
    batteryLine.setColor(colour)
    batteryFill.setColor(colour)
    box.set(iconRight - iconWidth, top, iconRight - d(2f), top + d(10f))
    canvas.drawRoundRect(box, d(2f), d(2f), batteryLine)
    canvas.drawRect(iconRight - d(1.5f), top + d(3f), iconRight, top + d(7f), batteryFill)
    level.foreach { percent =>
      val inner = (box.width - d(3f)) * Gauge.Battery.scale.fraction(percent).toFloat
      canvas.drawRect(box.left + d(1.5f), box.top + d(1.5f), box.left + d(1.5f) + inner, box.bottom - d(1.5f), batteryFill)
    }
    textWidth + d(6f) + iconWidth

  /** Four bars and the dBm figure, from left on baseline, cut to end before right. */
  private def drawSignal(canvas: Canvas, room: Room, left: Float, baseline: Float, right: Float): Unit =
    val dbm = room.value(Gauge.Signal)
    val lit = dbm.fold(0)(Signal.bars)
    (0 until 4).foreach { bar =>
      val barHeight = d(4f + bar * 3f)
      val x = left + bar * d(5f)
      canvas.drawRect(x, baseline - barHeight, x + d(3f), baseline, if bar < lit then barOn else barOff)
    }
    small.setColor(Palette.Muted)
    val words = dbm.fold("No signal reading")(GaugeText.withUnit(Gauge.Signal, _))
    canvas.drawText(Draw.fit(words, small, right - left - d(26f)), left + d(26f), baseline, small)

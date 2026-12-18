package com.worxbend.chillmate.platform.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.RippleDrawable
import android.view.View
import com.worxbend.chillmate.platform.android.core.Palette

/** The three icons the app needs, drawn on a 24-unit grid inside a 48 dp touch target. */
enum Icon:
  case Refresh, Settings, Back

final class IconView(context: Context, icon: Icon, label: String)(onPress: () => Unit) extends View(context):
  private val size: Int = Ui.px(context, 48f)
  private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
  private val path = Path()
  private val arc = RectF()

  stroke.setStyle(Paint.Style.STROKE)
  stroke.setStrokeCap(Paint.Cap.ROUND)
  stroke.setStrokeJoin(Paint.Join.ROUND)
  stroke.setColor(Palette.Ink)
  setContentDescription(label)
  setClickable(true)
  setFocusable(true)
  setBackground(RippleDrawable(ColorStateList.valueOf(Palette.withAlpha(Palette.Ink, 48)), null, null))
  setOnClickListener(_ => onPress())

  override def onMeasure(widthSpec: Int, heightSpec: Int): Unit = setMeasuredDimension(size, size)

  override def onDraw(canvas: Canvas): Unit =
    val unit = getWidth / 48f * 2f
    val origin = (getWidth - 24f * unit) / 2
    stroke.setStrokeWidth(2f * unit)
    def at(value: Float): Float = origin + value * unit
    path.reset()
    icon match
      case Icon.Refresh =>
        // A clockwise arc from 1 o'clock round to 11 o'clock. The head's tip is the arc's end,
        // (8.5, 5.94), pointing along the arc (0.87, -0.5); its arms go back at 45 degrees.
        arc.set(at(5f), at(5f), at(19f), at(19f))
        path.addArc(arc, -60f, 300f)
        path.moveTo(at(4.44f), at(4.85f))
        path.lineTo(at(8.5f), at(5.94f))
        path.lineTo(at(7.41f), at(9.99f))
      case Icon.Settings =>
        canvas.drawCircle(at(12f), at(12f), 3f * unit, stroke)
        arc.set(at(5f), at(5f), at(19f), at(19f))
        path.addOval(arc, Path.Direction.CW)
        (0 until 8).foreach { tooth =>
          val angle = math.toRadians(tooth * 45d)
          path.moveTo(at(12f + 7.5f * math.cos(angle).toFloat), at(12f + 7.5f * math.sin(angle).toFloat))
          path.lineTo(at(12f + 10f * math.cos(angle).toFloat), at(12f + 10f * math.sin(angle).toFloat))
        }
      case Icon.Back =>
        path.moveTo(at(20f), at(12f))
        path.lineTo(at(4.5f), at(12f))
        path.moveTo(at(11f), at(5f))
        path.lineTo(at(4f), at(12f))
        path.lineTo(at(11f), at(19f))
    canvas.drawPath(path, stroke)

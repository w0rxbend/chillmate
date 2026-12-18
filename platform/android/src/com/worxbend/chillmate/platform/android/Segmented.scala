package com.worxbend.chillmate.platform.android

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.worxbend.chillmate.platform.android.core.Palette

/** A row of options where one is chosen, such as 1h, 24h, 7d.
  * Each option is a 48 dp touch target; the pill drawn inside it is 40 dp. Labels stay on one line.
  * When the widest no longer fits, all of them shrink together, to half size at most, and only
  * then does a label end in an ellipsis.
  * Exception to the no-var rule: shown is what choose last drew, kept on the main thread.
  */
final class Segmented[A](context: Context, name: String, options: Vector[(A, String)])(onPick: A => Unit)
    extends LinearLayout(context):
  private val buttons: Vector[(A, TextView)] = options.map { (value, label) =>
    val button = Ui.text(context, 14f, Palette.Muted, Ui.Medium)
    button.setText(label)
    button.setGravity(Gravity.CENTER)
    button.setMaxLines(1)
    button.setEllipsize(TextUtils.TruncateAt.END)
    pad(button)
    button.setClickable(true)
    button.setFocusable(true)
    button.setOnClickListener(_ => onPick(value))
    value -> button
  }
  private var shown: Option[(A, Int)] = None

  setOrientation(LinearLayout.HORIZONTAL)
  setPadding(Ui.px(context, 4f), 0, Ui.px(context, 4f), 0)
  setBackground(Ui.rounded(Palette.Raised, Ui.dp(context, 24f)))
  setContentDescription(name)
  buttons.foreach((_, button) => addView(button, LinearLayout.LayoutParams(0, Ui.px(context, 48f), 1f)))

  private val LabelSize: Float = Ui.sp(context, 14f)
  private val measuring = TextPaint(buttons.head._2.getPaint)

  /** One text size for every label: the largest up to 14 sp at which the widest fits its option. */
  override def onMeasure(widthSpec: Int, heightSpec: Int): Unit =
    val inner = View.MeasureSpec.getSize(widthSpec) - getPaddingLeft - getPaddingRight
    val room = inner.toFloat / buttons.length - 2 * side
    val widest = buttons.map((_, button) => button.getText.toString).maxBy { label =>
      measuring.setTextSize(LabelSize)
      measuring.measureText(label)
    }
    Draw.shrinkToFit(measuring, LabelSize, widest, room)
    val size = measuring.getTextSize
    buttons.foreach((_, button) => if button.getTextSize != size then button.setTextSize(TypedValue.COMPLEX_UNIT_PX, size))
    super.onMeasure(widthSpec, heightSpec)

  /** Marks chosen as the picked option; colour shows it, and so does the selected state for TalkBack.
    * Nothing changes when that is already shown, so a redraw keeps a press in progress.
    */
  def choose(chosen: A, accent: Int): Unit =
    if !shown.contains((chosen, accent)) then
      shown = Some((chosen, accent))
      buttons.foreach { (value, button) =>
        val picked = value == chosen
        button.setSelected(picked)
        button.setTextColor(if picked then Palette.Page else Palette.Muted)
        button.setBackground(
          if picked then pill(Ui.rounded(accent, Ui.dp(context, 20f)))
          else Ui.ripple(null, pill(Ui.rounded(Palette.Ink, Ui.dp(context, 20f))))
        )
        // A background with insets replaces the padding with them, so it goes back on after.
        pad(button)
      }

  /** Keeps the words off the pill's round ends. */
  private def side: Int = Ui.px(context, 10f)

  private def pad(button: TextView): Unit = button.setPadding(side, 0, side, 0)

  /** The 40 dp pill centred in the 48 dp target. */
  private def pill(shape: Drawable): Drawable =
    val inset = Ui.px(context, 4f)
    InsetDrawable(shape, 0, inset, 0, inset)

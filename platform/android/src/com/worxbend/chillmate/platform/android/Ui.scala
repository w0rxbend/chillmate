package com.worxbend.chillmate.platform.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.TextView
import com.worxbend.chillmate.platform.android.core.Palette

/** Small builders for the plain Android views every screen uses. */
object Ui:
  val Medium: Typeface = Typeface.create(Typeface.SANS_SERIF, 500, false)
  val Bold: Typeface = Typeface.create(Typeface.SANS_SERIF, 650, false)

  def dp(context: Context, value: Float): Float = value * context.getResources.getDisplayMetrics.density

  def px(context: Context, value: Float): Int = math.round(dp(context, value))

  def sp(context: Context, value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, context.getResources.getDisplayMetrics)

  def text(context: Context, sizeSp: Float, colour: Int, face: Typeface = Typeface.DEFAULT): TextView =
    val view = TextView(context)
    view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    view.setTextColor(colour)
    view.setTypeface(face)
    view.setFontFeatureSettings("tnum")
    view

  def column(context: Context): LinearLayout =
    val layout = LinearLayout(context)
    layout.setOrientation(LinearLayout.VERTICAL)
    layout

  def row(context: Context): LinearLayout =
    val layout = LinearLayout(context)
    layout.setOrientation(LinearLayout.HORIZONTAL)
    layout.setGravity(Gravity.CENTER_VERTICAL)
    layout

  def wide(height: Int = ViewGroup.LayoutParams.WRAP_CONTENT): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)

  /** Takes the height left over in a column. */
  def rest(): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

  /** As big as the content, with a gap after it. */
  def wrap(endGap: Int = 0): LinearLayout.LayoutParams =
    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    params.rightMargin = endGap
    params

  def weighted(weight: Float): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)

  def rounded(colour: Int, radius: Float): GradientDrawable =
    val shape = GradientDrawable()
    shape.setColor(colour)
    shape.setCornerRadius(radius)
    shape

  /** A pill-shaped button. primary fills it with the accent; otherwise it is a raised grey. */
  def pill(context: Context, label: String, primary: Boolean)(onPress: () => Unit): TextView =
    val button = text(context, 15f, if primary then Palette.Page else Palette.Ink, Medium)
    button.setText(label)
    button.setGravity(Gravity.CENTER)
    button.setMinHeight(px(context, 48f))
    button.setPadding(px(context, 20f), 0, px(context, 20f), 0)
    val fill = rounded(if primary then Palette.accent(0) else Palette.Raised, dp(context, 24f))
    button.setBackground(ripple(fill, rounded(Palette.Ink, dp(context, 24f))))
    button.setClickable(true)
    button.setFocusable(true)
    button.setOnClickListener(_ => onPress())
    button

  def ripple(content: android.graphics.drawable.Drawable, mask: android.graphics.drawable.Drawable): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(Palette.withAlpha(Palette.Ink, 48)), content, mask)

  /** Pads root by the system bars, the display cutout, and the keyboard. Android 15+ draws edge to edge. */
  def fitSystemBars(root: View, extra: Int): Unit =
    root.setOnApplyWindowInsetsListener { (view, insets) =>
      val types = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime()
      val bars = insets.getInsets(types)
      view.setPadding(bars.left + extra, bars.top + extra / 2, bars.right + extra, bars.bottom + extra / 2)
      WindowInsets.CONSUMED
    }

  def gone(view: View, hidden: Boolean): Unit =
    view.setVisibility(if hidden then View.GONE else View.VISIBLE)

  /** Sets words only when they differ. Screens redraw every 15 s; an unchanged live region then stays quiet. */
  def say(view: TextView, words: String): Unit =
    if view.getText.toString != words then view.setText(words)

  /** TalkBack reads view out when its words change or it appears, without moving focus to it. */
  def announced(view: View): Unit =
    view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE)

  /** A screen's title, so TalkBack can jump between headings. */
  def heading(view: View): Unit = view.setAccessibilityHeading(true)

package com.worxbend.chillmate.platform.android.core

import wvlet.uni.test.UniTest

class PaletteTest extends UniTest:
  /** WCAG 2 relative luminance of an opaque ARGB colour. */
  private def luminance(colour: Int): Double =
    def channel(shift: Int): Double =
      val c = ((colour >> shift) & 0xff) / 255d
      if c <= 0.04045 then c / 12.92 else math.pow((c + 0.055) / 1.055, 2.4)
    0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)

  private def contrast(a: Int, b: Int): Double =
    val (high, low) = (math.max(luminance(a), luminance(b)), math.min(luminance(a), luminance(b)))
    (high + 0.05) / (low + 0.05)

  private val SmallText: Double = 4.5

  /** Every background small text sits on: the page, cards, raised controls, and a card's accent tint at its strongest. */
  private val backgrounds: Vector[Int] =
    Vector(Palette.Page, Palette.Surface, Palette.Raised) ++
      (0 to 6).map(index => Palette.mix(Palette.Surface, Palette.accent(index), 0.16))

  test("faint and muted text pass WCAG AA on every background they are drawn on") {
    backgrounds.foreach { background =>
      assert(contrast(Palette.Faint, background) >= SmallText)
      assert(contrast(Palette.Muted, background) >= SmallText)
      assert(contrast(Palette.Ink, background) >= SmallText)
    }
  }

  test("a silent sensor's grey numbers still pass AA on its untinted card") {
    assert(contrast(Palette.Muted, Palette.Surface) >= SmallText)
    assert(contrast(Palette.Faint, Palette.Surface) >= SmallText)
  }

  test("faint stays a step below muted, so the two still read as different") {
    assert(luminance(Palette.Faint) < luminance(Palette.Muted))
  }

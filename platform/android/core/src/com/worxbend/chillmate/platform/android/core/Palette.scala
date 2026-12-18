package com.worxbend.chillmate.platform.android.core

/** The web panel's night theme as ARGB colours. */
object Palette:
  val Page: Int = 0xff0e0f13
  val Surface: Int = 0xff17181e
  val Raised: Int = 0xff20222a
  val Track: Int = 0xff2c2e37
  val Line: Int = 0x14ffffff
  val Ink: Int = 0xfff1f0f4
  val Muted: Int = 0xffa3a1ad
  /** Lighter than the web's #6F6D7A so small text passes WCAG AA (4.5:1) on every surface,
    * a full card tint included.
    */
  val Faint: Int = 0xff9592a0
  val Live: Int = 0xff53c556
  val Late: Int = 0xfffbb315
  val Silent: Int = 0xffeb6263

  /** Validated dark-surface categorical slots, in fixed order. Green is left out so it never reads
    * as a status. A seventh room and later get the neutral, never a cycled hue.
    */
  private val Accents: Vector[Int] = Vector(0xff338ced, 0xffe76624, 0xff00a888, 0xffd28e05, 0xffe24d8b, 0xff9887ef)
  val Neutral: Int = 0xff8e8a99

  def accent(index: Int): Int = Accents.lift(index).getOrElse(Neutral)

  def freshness(freshness: Freshness): Int =
    freshness match
      case Freshness.Live    => Live
      case Freshness.Late    => Late
      case Freshness.Silent  => Silent
      case Freshness.Unknown => Faint

  /** colour with its alpha replaced by alpha, 0 to 255. */
  def withAlpha(colour: Int, alpha: Int): Int =
    (math.min(255, math.max(0, alpha)) << 24) | (colour & 0x00ffffff)

  /** fraction of the way from base to over, channel by channel; alpha is opaque. */
  def mix(base: Int, over: Int, fraction: Double): Int =
    val f = Plot.clamp(fraction, 0d, 1d)
    def channel(shift: Int): Int =
      val from = (base >> shift) & 0xff
      val to = (over >> shift) & 0xff
      math.round(from + (to - from) * f).toInt << shift
    0xff000000 | channel(16) | channel(8) | channel(0)

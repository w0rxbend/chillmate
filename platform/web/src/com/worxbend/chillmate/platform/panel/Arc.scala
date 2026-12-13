package com.worxbend.chillmate.platform.panel

/** A watch-style ring: an open arc of SweepDegrees with its gap at the bottom. */
private[panel] object Arc:
  val SweepDegrees: Double = 270d
  private val StartDegrees: Double = 135d

  /** The arc from the start of the ring to fraction of the way round. */
  def path(centre: Double, radius: Double, fraction: Double): String =
    val clamped = Plot.clamp(fraction, 0d, 1d)
    val endDegrees = StartDegrees + SweepDegrees * clamped
    val (startX, startY) = pointAt(centre, radius, StartDegrees)
    val (endX, endY) = pointAt(centre, radius, endDegrees)
    val largeArc = if SweepDegrees * clamped > 180 then 1 else 0
    s"M${Plot.round(startX)} ${Plot.round(startY)} A${Plot.round(radius)} ${Plot.round(radius)} 0 $largeArc 1 " +
      s"${Plot.round(endX)} ${Plot.round(endY)}"

  private def pointAt(centre: Double, radius: Double, degrees: Double): (Double, Double) =
    val radians = math.toRadians(degrees)
    (centre + radius * math.cos(radians), centre + radius * math.sin(radians))

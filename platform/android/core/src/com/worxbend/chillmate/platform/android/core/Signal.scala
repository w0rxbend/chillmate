package com.worxbend.chillmate.platform.android.core

/** Bluetooth signal strength as 0 to 4 bars, for the small icon on a card. */
object Signal:
  private val Steps: Vector[Double] = Vector(-90d, -80d, -70d, -60d)

  def bars(dbm: Double): Int =
    if !dbm.isFinite then 0 else Steps.count(dbm >= _)

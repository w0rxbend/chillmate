package com.worxbend.chillmate.platform.domain

object Families:
  val order: Vector[String] = Vector(
    "mijia_temperature_celsius",
    "mijia_humidity_percent",
    "mijia_battery_percent",
    "mijia_weight_kilograms",
    "mijia_rssi_dbm",
    "mijia_reading_age_seconds",
  )
  val known: Set[String] = order.toSet

  def rank(metric: String): Int =
    val index = order.indexOf(metric)
    if index < 0 then order.length else index

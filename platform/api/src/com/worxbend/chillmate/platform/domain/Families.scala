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
  private val RankByMetric: Map[String, Int] = order.zipWithIndex.toMap

  def rank(metric: String): Int =
    RankByMetric.getOrElse(metric, order.length)

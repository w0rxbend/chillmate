package com.worxbend.chillmate.platform.panel

private[panel] final case class Selection(
    hub: Option[String],
    sensor: Option[String],
    metric: Option[String],
    window: Window
):
  def isSameHub(other: Selection): Boolean = hub == other.hub

  def isSameSensor(other: Selection): Boolean = isSameHub(other) && sensor == other.sensor

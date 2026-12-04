package com.worxbend.chillmate.platform.dash

object DashText:
  val Title: String = "chillmate"
  val Reading: String = "reading hubs"
  val NoHubs: String = "no hubs stored"
  val NoSensors: String = "no sensors stored"
  val NoGauges: String = "no gauges stored"
  val MorePages: String = "more pages were not loaded"

  def text(view: DashView): String = lines(view).mkString("\n")

  def lines(view: DashView): Vector[String] =
    view match
      case DashView.Loading           => Vector(Title, Reading)
      case DashView.Empty             => Vector(Title, NoHubs)
      case DashView.Failed(failure)   => Vector(Title, visible(sentence(failure)))
      case DashView.Ready(hubs, more) => ready(hubs, more)

  def sentence(failure: DashFailure): String =
    failure match
      case DashFailure.Unreachable     => "The platform could not be reached."
      case DashFailure.Rejected        => "The platform document was rejected."
      case DashFailure.BadOrigin       => "The platform origin must be an http URL."
      case DashFailure.Problem(detail) => detail
      case DashFailure.Status(code)    => s"The platform returned HTTP $code."
      case DashFailure.Defect(kind)    => s"The dashboard failed with $kind."

  private def ready(hubs: Vector[HubCard], hasMore: Boolean): Vector[String] =
    val body = hubs.flatMap(hubLines)
    if hasMore then Vector(Title) ++ body :+ MorePages else Vector(Title) ++ body

  private def hubLines(hub: HubCard): Vector[String] =
    val head = Vector(visible(hub.name.value), "  " + visible(hub.metricsUrl))
    if hub.sensors.isEmpty then head :+ s"  $NoSensors" else head ++ hub.sensors.flatMap(sensorLines)

  private def sensorLines(sensor: SensorCard): Vector[String] =
    val head = s"  ${visible(sensor.displayName)}  ${visible(sensor.mac)}"
    if sensor.gauges.isEmpty then Vector(head, s"    $NoGauges")
    else Vector(head) ++ sensor.gauges.map(gaugeLine)

  private def gaugeLine(reading: GaugeReading): String =
    val label = GaugeLabel.of(reading.metric).padTo(LabelWidth, ' ')
    s"    $label ${visible(reading.value)}"

  private def visible(raw: String): String =
    val kept = raw.iterator.filter(ch => !ch.isControl).take(VisibleLimit).mkString
    if kept.isEmpty then "unknown" else kept

  private val LabelWidth: Int = 16
  private val VisibleLimit: Int = 128

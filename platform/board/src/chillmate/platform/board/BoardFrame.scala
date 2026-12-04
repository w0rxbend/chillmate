package chillmate.platform.board

object BoardFrame:
  val Title: String = "chillmate"
  val Reading: String = "reading hubs"
  val NoHubs: String = "no hubs stored"
  val NoSensors: String = "no sensors stored"
  val NoGauges: String = "no gauges stored"
  val MorePages: String = "more pages were not loaded"
  val Keys: String = "q quit    r reload"

  def text(view: BoardView): String = lines(view).mkString("\n")

  def withKeys(view: BoardView): String = text(view) + "\n\n" + Keys

  def lines(view: BoardView): Vector[String] =
    view match
      case BoardView.Loading           => Vector(Title, Reading)
      case BoardView.Empty             => Vector(Title, NoHubs)
      case BoardView.Failed(detail)    => Vector(Title, visible(detail))
      case BoardView.Ready(hubs, more) => ready(hubs, more)

  private def ready(hubs: Vector[HubCard], hasMore: Boolean): Vector[String] =
    val body = hubs.flatMap(hubLines)
    if hasMore then Vector(Title) ++ body :+ MorePages else Vector(Title) ++ body

  private def hubLines(hub: HubCard): Vector[String] =
    val head = Vector(visible(hub.name), "  " + visible(hub.metricsUrl))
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

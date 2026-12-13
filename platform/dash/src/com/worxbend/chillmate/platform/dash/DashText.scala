package com.worxbend.chillmate.platform.dash

object DashText:
  val Title: String = "chillmate"
  val Reading: String = "reading hubs"
  val NoHubs: String = "no hubs stored"
  val NoSensors: String = "no sensors stored"
  val NoGauges: String = "no gauges stored"
  val MorePages: String = "more pages were not loaded"

  private val LabelWidth: Int = 16
  private val VisibleLimit: Int = 128

  def text(view: DashView): String = lines(view).mkString("\n")

  def lines(view: DashView): Vector[String] =
    view match
      case DashView.Loading         => Vector(Title, Reading)
      case DashView.Empty           => Vector(Title, NoHubs)
      case DashView.Failed(failure) => Vector(Title, visible(sentence(failure)))
      case view: DashView.Ready     => ready(view)

  def sentence(failure: DashFailure): String =
    failure match
      case DashFailure.Unreachable     => "The platform could not be reached."
      case DashFailure.Rejected        => "The platform document was rejected."
      case DashFailure.BadOrigin       => "The platform origin must be an http URL."
      case DashFailure.Problem(detail) => detail
      case DashFailure.Status(code)    => s"The platform returned HTTP $code."
      case DashFailure.Defect(kind)    => s"The dashboard failed with $kind."

  private def ready(view: DashView.Ready): Vector[String] =
    val withTitle = Title +: view.hubs.flatMap(hubLines)
    if view.hasMore then withTitle :+ MorePages else withTitle

  private def hubLines(hub: HubCard): Vector[String] =
    val name = visible(hub.name.value)
    val url = "  " + visible(hub.metricsUrl)
    if hub.sensors.isEmpty then Vector(name, url, s"  $NoSensors")
    else name +: url +: hub.sensors.flatMap(sensorLines)

  private def sensorLines(sensor: SensorCard): Vector[String] =
    val head = s"  ${visible(sensor.displayName)}  ${visible(sensor.mac)}"
    if sensor.gauges.isEmpty then Vector(head, s"    $NoGauges")
    else head +: sensor.gauges.map(gaugeLine)

  private def gaugeLine(reading: GaugeReading): String =
    val label = visible(GaugeLabel.of(reading.metric)).padTo(LabelWidth, ' ')
    s"    $label ${visible(reading.value)}"

  private def visible(raw: String): String =
    if raw == null then "unknown"
    else
      val out = new java.lang.StringBuilder
      var offset = 0
      var kept = 0
      while offset < raw.length && kept < VisibleLimit do
        val codePoint = raw.codePointAt(offset)
        offset += Character.charCount(codePoint)
        if isPrintableCodePoint(codePoint) then
          val _ = out.appendCodePoint(codePoint)
          kept += 1
      if kept == 0 then "unknown" else out.toString

  private def isPrintableCodePoint(codePoint: Int): Boolean =
    !Character.isISOControl(codePoint) &&
      !isSurrogateCodePoint(codePoint) &&
      !isUnsafeUnicodeControl(codePoint)

  private def isSurrogateCodePoint(codePoint: Int): Boolean =
    codePoint >= Character.MIN_SURROGATE.toInt && codePoint <= Character.MAX_SURROGATE.toInt

  private def isUnsafeUnicodeControl(codePoint: Int): Boolean =
    val kind = Character.getType(codePoint)
    kind == Character.FORMAT || kind == Character.LINE_SEPARATOR || kind == Character.PARAGRAPH_SEPARATOR

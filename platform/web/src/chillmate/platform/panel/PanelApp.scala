package chillmate.platform.panel

import org.scalajs.dom
import scala.scalajs.js
import scala.util.control.NonFatal
import wvlet.uni.http.Http
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.Request
import wvlet.uni.weaver.Weaver

enum Phase:
  case Loading
  case Ready
  case Failed(status: Option[Int])

final case class Selection(hub: Option[String], sensor: Option[String], metric: Option[String], window: String)

final case class Screen(
    selection: Selection,
    hubs: Vector[HubRow],
    hubToken: Option[String],
    hubPhase: Phase,
    sensors: Vector[SensorRow],
    sensorToken: Option[String],
    sensorPhase: Phase,
    now: Vector[SampleRow],
    nowPhase: Phase,
    samples: Vector[SampleRow],
    sampleToken: Option[String],
    samplePhase: Phase
)

object Screen:
  def start(selection: Selection): Screen =
    Screen(
      selection,
      Vector.empty,
      None,
      Phase.Loading,
      Vector.empty,
      None,
      Phase.Ready,
      Vector.empty,
      Phase.Ready,
      Vector.empty,
      None,
      Phase.Ready
    )

object PanelHash:
  def read(raw: String): Selection =
    val body = if raw.startsWith("#") then raw.substring(1) else raw
    val pairs = body.split('&').flatMap(pair).toMap
    Selection(
      pairs.get("hub").filter(_.nonEmpty),
      pairs.get("sensor").filter(_.nonEmpty),
      pairs.get("metric").filter(_.nonEmpty),
      PanelClock.normalize(pairs.get("window"))
    )

  def write(selection: Selection): String =
    val pairs = Vector(
      selection.hub.map(value => "hub" -> value),
      selection.sensor.map(value => "sensor" -> value),
      selection.metric.map(value => "metric" -> value),
      Some("window" -> selection.window)
    ).flatten
    "#" + pairs.map { case (key, value) => s"${encode(key)}=${encode(value)}" }.mkString("&")

  private def pair(raw: String): Option[(String, String)] =
    val at = raw.indexOf('=')
    if at <= 0 then None
    else
      val key = decode(raw.substring(0, at))
      if key == "page_token" then None else Some(key -> decode(raw.substring(at + 1)))

  private def encode(value: String): String = js.URIUtils.encodeURIComponent(value)

  private def decode(value: String): String = js.URIUtils.decodeURIComponent(value)

object PanelClient:
  private val client = Http.client.newAsyncClient

  def get[A](url: String)(onValue: A => Unit, onError: Option[Int] => Unit)(using Weaver[A]): Unit =
    client
      .send(Request.get(url).withAccept("application/json"))
      .map { response =>
        response.contentAsString.flatMap(decode[A]) match
          case Some(value) => onValue(value)
          case None        => onError(None)
      }
      .recover { case error => onError(statusOf(error)) }
      .run(_ => ())

  private def decode[A](text: String)(using Weaver[A]): Option[A] =
    try Some(Weaver.fromJson[A](text))
    catch case NonFatal(_) => None

  private def statusOf(error: Throwable): Option[Int] =
    error match
      case http: HttpException         => http.statusCode
      case http: HttpMaxRetryException => Some(http.statusCode)
      case _                           => None

object PanelDom:
  def element(tag: String): dom.Element = dom.document.createElement(tag)

  def text(tag: String, value: String): dom.Element =
    val node = element(tag)
    node.textContent = value
    node

  def status(message: String, failed: Boolean): dom.Element =
    val node = text("p", message)
    node.setAttribute("role", "status")
    node.setAttribute("aria-live", "polite")
    if failed then node.setAttribute("class", "fault")
    node

  def button(title: String, current: Boolean, action: () => Unit): dom.Element =
    val node = text("button", title)
    node.setAttribute("type", "button")
    if current then node.setAttribute("aria-current", "true")
    node.addEventListener("click", (_: dom.Event) => action())
    node

  def section(id: String, title: String, busy: Boolean): dom.Element =
    val node = element("section")
    node.setAttribute("id", id)
    if busy then node.setAttribute("aria-busy", "true")
    node.appendChild(text("h2", title))
    node

object PanelApp:
  // One document owns this screen. Clicks replace it. Revisit if a second view is mounted.
  private var screen: Screen = Screen.start(Selection(None, None, None, PanelClock.Day))

  def main(args: Array[String]): Unit =
    screen = Screen.start(PanelHash.read(dom.window.location.hash))
    paint()
    loadHubs(replace = true)

  private def loadHubs(replace: Boolean): Unit =
    val token = if replace then None else screen.hubToken
    screen = screen.copy(hubPhase = Phase.Loading)
    paint()
    PanelClient.get[HubPage](PanelPaths.hubs(token))(
      page =>
        val rows = if replace then page.hubs.toVector else screen.hubs ++ page.hubs.toVector
        screen = screen.copy(hubs = rows, hubToken = page.next_page_token, hubPhase = Phase.Ready)
        paint()
        if replace && screen.selection.hub.isDefined then loadSensors(replace = true)
      ,
      status =>
        screen = screen.copy(hubPhase = Phase.Failed(status))
        paint()
    )

  private def loadSensors(replace: Boolean): Unit =
    screen.selection.hub match
      case None => ()
      case Some(hub) =>
        val token = if replace then None else screen.sensorToken
        screen = screen.copy(sensorPhase = Phase.Loading)
        paint()
        PanelClient.get[SensorPage](PanelPaths.sensors(hub, token))(
          page =>
            val rows = if replace then page.sensors.toVector else screen.sensors ++ page.sensors.toVector
            screen = screen.copy(sensors = rows, sensorToken = page.next_page_token, sensorPhase = Phase.Ready)
            paint()
            if replace && screen.selection.sensor.isDefined then loadNow()
          ,
          status =>
            screen = screen.copy(sensorPhase = Phase.Failed(status))
            paint()
        )

  private def loadNow(): Unit =
    (screen.selection.hub, screen.selection.sensor) match
      case (Some(hub), Some(sensor)) =>
        screen = screen.copy(nowPhase = Phase.Loading, samplePhase = Phase.Loading)
        paint()
        PanelClient.get[SensorRow](PanelPaths.sensor(hub, sensor))(
          row =>
            val latest = row.latest_samples.toVector
            val metric = choose(latest, screen.selection.metric)
            screen = screen.copy(
              now = latest,
              nowPhase = Phase.Ready,
              selection = screen.selection.copy(metric = metric),
              samples = Vector.empty,
              sampleToken = None
            )
            remember()
            paint()
            metric.foreach(_ => loadSamples(replace = true))
            if metric.isEmpty then
              screen = screen.copy(samplePhase = Phase.Ready)
              paint()
          ,
          status =>
            screen = screen.copy(nowPhase = Phase.Failed(status), samplePhase = Phase.Ready, now = Vector.empty)
            paint()
        )
      case _ => ()

  private def loadSamples(replace: Boolean): Unit =
    (screen.selection.hub, screen.selection.sensor, screen.selection.metric) match
      case (Some(hub), Some(sensor), Some(metric)) =>
        val token = if replace then None else screen.sampleToken
        val (start, end) = PanelClock.bounds(screen.selection.window, js.Date.now())
        screen = screen.copy(samplePhase = Phase.Loading)
        paint()
        PanelClient.get[SamplePage](PanelPaths.samples(hub, sensor, metric, start, end, token))(
          page =>
            val rows = if replace then page.samples.toVector else screen.samples ++ page.samples.toVector
            screen = screen.copy(samples = rows, sampleToken = page.next_page_token, samplePhase = Phase.Ready)
            paint()
          ,
          status =>
            screen = screen.copy(samplePhase = Phase.Failed(status))
            paint()
        )
      case _ => ()

  private def choose(rows: Vector[SampleRow], current: Option[String]): Option[String] =
    val ids = rows.map(_.metric)
    current.filter(ids.contains).orElse(ids.find(_ == "mijia_temperature_celsius")).orElse(ids.headOption)

  private def selectHub(name: String): Unit =
    screen = screen.copy(
      selection = screen.selection.copy(hub = Some(name), sensor = None, metric = None),
      sensors = Vector.empty,
      sensorToken = None,
      now = Vector.empty,
      samples = Vector.empty,
      sampleToken = None,
      sensorPhase = Phase.Loading
    )
    remember()
    loadSensors(replace = true)

  private def selectSensor(name: String): Unit =
    screen = screen.copy(
      selection = screen.selection.copy(sensor = Some(name), metric = None),
      now = Vector.empty,
      samples = Vector.empty,
      sampleToken = None
    )
    remember()
    loadNow()

  private def selectWindow(window: String): Unit =
    screen = screen.copy(
      selection = screen.selection.copy(window = window),
      samples = Vector.empty,
      sampleToken = None
    )
    remember()
    loadSamples(replace = true)

  private def selectMetric(metric: String): Unit =
    screen = screen.copy(
      selection = screen.selection.copy(metric = Some(metric)),
      samples = Vector.empty,
      sampleToken = None
    )
    remember()
    loadSamples(replace = true)

  private def remember(): Unit =
    val next = PanelHash.write(screen.selection)
    if dom.window.location.hash != next then dom.window.location.hash = next

  private def paint(): Unit =
    val root = dom.document.getElementById("panel")
    if root != null then
      dropAfterTitle(root)
      root.appendChild(hubSection())
      if screen.selection.hub.isDefined then root.appendChild(sensorSection())
      if screen.selection.sensor.isDefined then
        root.appendChild(nowSection())
        root.appendChild(sampleSection())

  private def dropAfterTitle(root: dom.Element): Unit =
    while root.childNodes.length > 1 do
      val last = root.lastChild
      if last != null then root.removeChild(last)

  private def hubSection(): dom.Element =
    val node = PanelDom.section("hubs", "Hubs", screen.hubPhase == Phase.Loading)
    phaseLine(node, screen.hubPhase, screen.hubs.isEmpty, "Loading hubs.", "No hubs.", "Hubs did not load.")
    screen.hubs.foreach { hub =>
      val current = screen.selection.hub.contains(hub.name)
      node.appendChild(PanelDom.button(hub.name, current, () => selectHub(hub.name)))
    }
    next(node, screen.hubToken, screen.hubPhase, () => loadHubs(replace = false))
    if screen.hubPhase.isInstanceOf[Phase.Failed] then retry(node, () => loadHubs(replace = true))
    node

  private def sensorSection(): dom.Element =
    val node = PanelDom.section("sensors", "Sensors", screen.sensorPhase == Phase.Loading)
    phaseLine(node, screen.sensorPhase, screen.sensors.isEmpty, "Loading sensors.", "No sensors on this hub.", "Sensors did not load.")
    screen.sensors.foreach { sensor =>
      val current = screen.selection.sensor.contains(sensor.name)
      node.appendChild(PanelDom.button(sensor.display_name, current, () => selectSensor(sensor.name)))
    }
    next(node, screen.sensorToken, screen.sensorPhase, () => loadSensors(replace = false))
    if screen.sensorPhase.isInstanceOf[Phase.Failed] then retry(node, () => loadSensors(replace = true))
    node

  private def nowSection(): dom.Element =
    val node = PanelDom.section("now", "Now", screen.nowPhase == Phase.Loading)
    phaseLine(node, screen.nowPhase, screen.now.isEmpty, "Loading readings.", "No readings.", "Readings did not load.")
    val (temperature, rest) = splitTemperature(screen.now)
    temperature.foreach(row => node.appendChild(figure(row)))
    rest.foreach(row => node.appendChild(readingLine(row)))
    if screen.nowPhase.isInstanceOf[Phase.Failed] then retry(node, () => loadNow())
    node

  private def sampleSection(): dom.Element =
    val node = PanelDom.section("samples", "Samples", screen.samplePhase == Phase.Loading)
    if screen.nowPhase == Phase.Ready && screen.now.isEmpty then
      node.appendChild(PanelDom.status("No readings.", false))
    else
      phaseLine(node, screen.samplePhase, screen.samples.isEmpty, "Loading samples.", "No samples in this window.", "Samples did not load.")
      if screen.now.nonEmpty then
        node.appendChild(windows())
        node.appendChild(metrics())
        node.appendChild(table())
      next(node, screen.sampleToken, screen.samplePhase, () => loadSamples(replace = false))
      if screen.samplePhase.isInstanceOf[Phase.Failed] then retry(node, () => loadSamples(replace = true))
    node

  private def phaseLine(
      node: dom.Element,
      phase: Phase,
      empty: Boolean,
      loading: String,
      none: String,
      failed: String
  ): Unit =
    phase match
      case Phase.Loading => node.appendChild(PanelDom.status(loading, false))
      case Phase.Failed(status) =>
        val suffix = status.map(code => s" HTTP $code").getOrElse("")
        node.appendChild(PanelDom.status(failed.dropRight(1) + suffix + ".", true))
      case Phase.Ready if empty => node.appendChild(PanelDom.status(none, false))
      case Phase.Ready          => ()

  private def next(node: dom.Element, token: Option[String], phase: Phase, action: () => Unit): Unit =
    if token.nonEmpty && phase == Phase.Ready then node.appendChild(PanelDom.button("Next", false, action))

  private def retry(node: dom.Element, action: () => Unit): Unit =
    node.appendChild(PanelDom.button("Try again", false, action))

  private def splitTemperature(rows: Vector[SampleRow]): (Option[SampleRow], Vector[SampleRow]) =
    rows.find(_.metric == "mijia_temperature_celsius") match
      case Some(temperature) => (Some(temperature), rows.filterNot(_.metric == temperature.metric))
      case None              => (None, rows)

  private def figure(row: SampleRow): dom.Element =
    val block = PanelDom.element("div")
    val number = PanelDom.text("p", GaugeText.number(row.value))
    number.setAttribute("class", "reading")
    block.appendChild(number)
    block.appendChild(PanelDom.text("p", s"${GaugeText.label(row.metric)} ${suffix(row.metric)}"))
    block

  private def readingLine(row: SampleRow): dom.Element =
    PanelDom.text("p", s"${GaugeText.label(row.metric)} ${GaugeText.number(row.value)} ${suffix(row.metric)}".trim)

  private def suffix(metric: String): String = GaugeText.unit(metric)

  private def windows(): dom.Element =
    val field = PanelDom.element("fieldset")
    field.appendChild(PanelDom.text("legend", "Window"))
    Vector((PanelClock.Hour, "1 hour"), (PanelClock.Day, "24 hours"), (PanelClock.Week, "7 days")).foreach {
      case (value, label) => field.appendChild(radio(value, label))
    }
    field

  private def radio(value: String, label: String): dom.Element =
    val wrap = PanelDom.element("label")
    val input = PanelDom.element("input")
    input.setAttribute("type", "radio")
    input.setAttribute("name", "window")
    input.setAttribute("value", value)
    if value == screen.selection.window then input.setAttribute("checked", "checked")
    input.addEventListener("change", (_: dom.Event) => selectWindow(value))
    wrap.appendChild(input)
    wrap.appendChild(dom.document.createTextNode(label))
    wrap

  private def metrics(): dom.Element =
    val row = PanelDom.element("div")
    screen.now.map(_.metric).distinct.foreach { metric =>
      val current = screen.selection.metric.contains(metric)
      row.appendChild(PanelDom.button(GaugeText.label(metric), current, () => selectMetric(metric)))
    }
    row

  private def table(): dom.Element =
    val metric = screen.selection.metric.getOrElse("")
    val grid = PanelDom.element("table")
    grid.appendChild(PanelDom.text("caption", s"${GaugeText.label(metric)}, ${PanelClock.windowLabel(screen.selection.window)}"))
    val head = PanelDom.element("tr")
    head.appendChild(column("Time"))
    head.appendChild(column("Value"))
    grid.appendChild(head)
    screen.samples.foreach { sample =>
      val line = PanelDom.element("tr")
      line.appendChild(cell(sample.observed_at))
      line.appendChild(cell(GaugeText.number(sample.value)))
      grid.appendChild(line)
    }
    grid

  private def column(title: String): dom.Element =
    val node = PanelDom.text("th", title)
    node.setAttribute("scope", "col")
    node

  private def cell(value: String): dom.Element = PanelDom.text("td", value)

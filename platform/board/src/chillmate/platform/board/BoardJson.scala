package chillmate.platform.board

import wvlet.uni.json.JSON
import wvlet.uni.json.JSONParseException
import JSON.*

object BoardJson:
  val Rejected: String = "The platform document was rejected."

  def failure(status: Int, body: String): String =
    detail(body).getOrElse(s"The platform returned HTTP $status.")

  def hubs(text: String): Either[String, (Vector[(String, String)], Boolean)] =
    root(text).flatMap(hubPage)

  def sensors(text: String): Either[String, (Vector[SensorCard], Boolean)] =
    root(text).flatMap(sensorPage)

  private def root(text: String): Either[String, JSONObject] =
    try
      JSON.parse(text) match
        case obj: JSONObject => Right(obj)
        case _               => Left(Rejected)
    catch case _: JSONParseException => Left(Rejected)

  private def hubPage(obj: JSONObject): Either[String, (Vector[(String, String)], Boolean)] =
    array(obj, "hubs").flatMap(hubRows).map(rows => (rows, hasMore(obj)))

  private def sensorPage(obj: JSONObject): Either[String, (Vector[SensorCard], Boolean)] =
    array(obj, "sensors").flatMap(sensorRows).map(rows => (rows, hasMore(obj)))

  private def hubRows(items: IndexedSeq[JSONValue]): Either[String, Vector[(String, String)]] =
    items.foldLeft[Either[String, Vector[(String, String)]]](Right(Vector.empty)) { (acc, item) =>
      acc.flatMap(done => hubRow(item).map(row => done :+ row))
    }

  private def sensorRows(items: IndexedSeq[JSONValue]): Either[String, Vector[SensorCard]] =
    items.foldLeft[Either[String, Vector[SensorCard]]](Right(Vector.empty)) { (acc, item) =>
      acc.flatMap(done => sensorRow(item).map(row => done :+ row))
    }

  private def hubRow(item: JSONValue): Either[String, (String, String)] =
    item match
      case obj: JSONObject => namedHub(obj)
      case _               => Left(Rejected)

  private def namedHub(obj: JSONObject): Either[String, (String, String)] =
    (string(obj, "name"), string(obj, "metrics_url")) match
      case (Some(name), Some(url)) if HubName.matches(name) => Right((name, url))
      case _                                                => Left(Rejected)

  private def sensorRow(item: JSONValue): Either[String, SensorCard] =
    item match
      case obj: JSONObject => namedSensor(obj)
      case _               => Left(Rejected)

  private def namedSensor(obj: JSONObject): Either[String, SensorCard] =
    (string(obj, "display_name"), string(obj, "mac"), obj.get("latest_samples")) match
      case (Some(display), Some(mac), Some(JSONArray(items))) =>
        Right(SensorCard(display, mac, gauges(items)))
      case _ => Left(Rejected)

  private def gauges(items: IndexedSeq[JSONValue]): Vector[GaugeReading] =
    items.flatMap(gauge).toVector

  private def gauge(item: JSONValue): Option[GaugeReading] =
    item match
      case obj: JSONObject =>
        (string(obj, "metric"), obj.get("value").flatMap(number)) match
          case (Some(metric), Some(value)) => Some(GaugeReading(metric, value))
          case _                           => None
      case _ => None

  private def array(obj: JSONObject, name: String): Either[String, IndexedSeq[JSONValue]] =
    obj.get(name) match
      case Some(JSONArray(items)) => Right(items)
      case _                      => Left(Rejected)

  private def string(obj: JSONObject, name: String): Option[String] =
    obj.get(name) match
      case Some(JSONString(text)) => Some(text)
      case _                      => None

  private def number(value: JSONValue): Option[String] =
    value match
      case JSONLong(n)                 => Some(n.toString)
      case JSONDouble(n) if n.isFinite => Some(GaugeLabel.show(n))
      case _                           => None

  private def hasMore(obj: JSONObject): Boolean =
    obj.get("next_page_token") match
      case Some(JSONString(token)) => token.nonEmpty
      case _                       => false

  private def detail(body: String): Option[String] =
    root(body).toOption.flatMap(obj => string(obj, "detail")).filter(text => text.nonEmpty && text.length <= 256)

  private val HubName = "^hubs/[a-z][a-z0-9-]{2,61}[a-z0-9]$".r

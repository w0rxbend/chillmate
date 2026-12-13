package com.worxbend.chillmate.platform.dash

import wvlet.uni.json.JSON
import wvlet.uni.json.JSONParseException
import JSON.*

import scala.annotation.tailrec

object DashJson:
  private val MaxDetailChars: Int = 256

  def failure(status: Int, body: String): DashFailure =
    detail(body).fold(DashFailure.Status(status))(DashFailure.Problem(_))

  def hubs(text: String): Either[DashFailure, Page[HubRef]] =
    root(text).flatMap(page(_, "hubs")(hubRef))

  def sensors(text: String): Either[DashFailure, Page[SensorCard]] =
    root(text).flatMap(page(_, "sensors")(sensorCard))

  private def root(text: String): Either[DashFailure, JSONObject] =
    try
      JSON.parse(text) match
        case obj: JSONObject => Right(obj)
        case _               => Left(DashFailure.Rejected)
    catch case _: JSONParseException => Left(DashFailure.Rejected)

  private def page[A](obj: JSONObject, field: String)(
      decode: JSONObject => Either[DashFailure, A]
  ): Either[DashFailure, Page[A]] =
    array(obj, field).flatMap(rows(_)(decode)).map(Page(_, hasMore(obj)))

  /** Stops at the first row that does not decode. */
  private def rows[A](items: IndexedSeq[JSONValue])(
      decode: JSONObject => Either[DashFailure, A]
  ): Either[DashFailure, Vector[A]] =
    val out = Vector.newBuilder[A]

    @tailrec
    def loop(index: Int): Either[DashFailure, Vector[A]] =
      if index >= items.length then Right(out.result())
      else
        objectOf(items(index)).flatMap(decode) match
          case Left(failure) => Left(failure)
          case Right(value) =>
            out += value
            loop(index + 1)

    loop(0)

  private def objectOf(item: JSONValue): Either[DashFailure, JSONObject] =
    item match
      case obj: JSONObject => Right(obj)
      case _               => Left(DashFailure.Rejected)

  private def hubRef(obj: JSONObject): Either[DashFailure, HubRef] =
    (string(obj, "name").flatMap(HubName.from), string(obj, "metrics_url")) match
      case (Some(name), Some(url)) => Right(HubRef(name, url))
      case _                       => Left(DashFailure.Rejected)

  private def sensorCard(obj: JSONObject): Either[DashFailure, SensorCard] =
    (string(obj, "display_name"), string(obj, "mac"), obj.get("latest_samples")) match
      case (Some(display), Some(mac), Some(JSONArray(items))) =>
        Right(SensorCard(display, mac, gauges(items)))
      case _ => Left(DashFailure.Rejected)

  private def gauges(items: IndexedSeq[JSONValue]): Vector[GaugeReading] =
    items.iterator.flatMap(gauge).toVector

  private def gauge(item: JSONValue): Option[GaugeReading] =
    item match
      case obj: JSONObject =>
        (string(obj, "metric"), obj.get("value").flatMap(shownValue)) match
          case (Some(metric), Some(value)) => Some(GaugeReading(metric, value))
          case _                           => None
      case _ => None

  private def array(obj: JSONObject, name: String): Either[DashFailure, IndexedSeq[JSONValue]] =
    obj.get(name) match
      case Some(JSONArray(items)) => Right(items)
      case _                      => Left(DashFailure.Rejected)

  private def string(obj: JSONObject, name: String): Option[String] =
    obj.get(name) match
      case Some(JSONString(text)) => Some(text)
      case _                      => None

  private def shownValue(value: JSONValue): Option[String] =
    value match
      case JSONLong(n)                 => Some(n.toString)
      case JSONDouble(n) if n.isFinite => Some(GaugeValue.show(n))
      case _                           => None

  private def hasMore(obj: JSONObject): Boolean =
    obj.get("next_page_token") match
      case Some(JSONString(token)) => token.nonEmpty
      case _                       => false

  private def detail(body: String): Option[String] =
    root(body).toOption
      .flatMap(obj => string(obj, "detail"))
      .filter(text => text.nonEmpty && text.length <= MaxDetailChars)

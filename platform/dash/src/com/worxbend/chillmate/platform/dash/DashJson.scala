package com.worxbend.chillmate.platform.dash

import wvlet.uni.json.JSON
import wvlet.uni.json.JSONParseException
import JSON.*

import scala.annotation.tailrec
import scala.collection.mutable.Builder

object DashJson:
  private val MaxDetailChars: Int = 256

  def failure(status: Int, body: String): DashFailure =
    detail(body).fold(DashFailure.Status(status))(DashFailure.Problem(_))

  def hubs(text: String): Either[DashFailure, Page[HubRef]] =
    root(text).flatMap(page(_, "hubs")(hubRef))

  def sensors(text: String): Either[DashFailure, Page[SensorCard]] =
    root(text).flatMap(page(_, "sensors")(sensorCard))

  private def root(text: String): Either[DashFailure, JSONObject] =
    if text == null then Left(DashFailure.Rejected)
    else
      try
        JSON.parse(text) match
          case envelope: JSONObject => Right(envelope)
          case _                    => Left(DashFailure.Rejected)
      catch case _: JSONParseException => Left(DashFailure.Rejected)

  private def page[A](envelope: JSONObject, field: String)(
      decode: JSONObject => Either[DashFailure, A]
  ): Either[DashFailure, Page[A]] =
    array(envelope, field).flatMap(rows(_)(decode)).map(Page(_, hasMore(envelope)))

  /** Stops at the first row that does not decode. */
  private def rows[A](elements: IndexedSeq[JSONValue])(
      decode: JSONObject => Either[DashFailure, A]
  ): Either[DashFailure, Vector[A]] =
    decodeRowAt(elements, 0, Vector.newBuilder[A], decode)

  @tailrec
  private def decodeRowAt[A](
      elements: IndexedSeq[JSONValue],
      index: Int,
      out: Builder[A, Vector[A]],
      decode: JSONObject => Either[DashFailure, A]
  ): Either[DashFailure, Vector[A]] =
    if index >= elements.length then Right(out.result())
    else
      objectOf(elements(index)).flatMap(decode) match
        case Left(failure) => Left(failure)
        case Right(row) =>
          out += row
          decodeRowAt(elements, index + 1, out, decode)

  private def objectOf(element: JSONValue): Either[DashFailure, JSONObject] =
    element match
      case jsonObject: JSONObject => Right(jsonObject)
      case _                      => Left(DashFailure.Rejected)

  private def hubRef(hubJson: JSONObject): Either[DashFailure, HubRef] =
    (string(hubJson, "name").flatMap(HubName.from), string(hubJson, "metrics_url")) match
      case (Some(name), Some(url)) => Right(HubRef(name, url))
      case _                       => Left(DashFailure.Rejected)

  private def sensorCard(sensorJson: JSONObject): Either[DashFailure, SensorCard] =
    (string(sensorJson, "display_name"), string(sensorJson, "mac"), sensorJson.get("latest_samples")) match
      case (Some(display), Some(mac), Some(JSONArray(elements))) =>
        Right(SensorCard(display, mac, gauges(elements)))
      case _ => Left(DashFailure.Rejected)

  private def gauges(elements: IndexedSeq[JSONValue]): Vector[GaugeReading] =
    elements.iterator.flatMap(gauge).toVector

  private def gauge(sampleValue: JSONValue): Option[GaugeReading] =
    sampleValue match
      case sampleJson: JSONObject =>
        (string(sampleJson, "metric"), sampleJson.get("value").flatMap(shownValue)) match
          case (Some(metric), Some(reading)) => Some(GaugeReading(metric, reading))
          case _                             => None
      case _ => None

  private def array(envelope: JSONObject, name: String): Either[DashFailure, IndexedSeq[JSONValue]] =
    envelope.get(name) match
      case Some(JSONArray(elements)) => Right(elements)
      case _                         => Left(DashFailure.Rejected)

  private def string(jsonObject: JSONObject, name: String): Option[String] =
    jsonObject.get(name) match
      case Some(JSONString(text)) => Some(text)
      case _                      => None

  private def shownValue(jsonValue: JSONValue): Option[String] =
    jsonValue match
      case JSONLong(n)                 => Some(n.toString)
      case JSONDouble(n) if n.isFinite => Some(GaugeValue.show(n))
      case _                           => None

  private def hasMore(envelope: JSONObject): Boolean =
    envelope.get("next_page_token") match
      case Some(JSONString(token)) => token.nonEmpty
      case _                       => false

  private def detail(body: String): Option[String] =
    root(body).toOption
      .flatMap(envelope => string(envelope, "detail"))
      .filter(text => text.nonEmpty && text.length <= MaxDetailChars)

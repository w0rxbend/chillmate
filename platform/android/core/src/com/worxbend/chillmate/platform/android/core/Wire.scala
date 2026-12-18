package com.worxbend.chillmate.platform.android.core

/** One page of a list. token is next_page_token; None on the last page. */
final case class Page[A](rows: Vector[A], token: Option[String])

final case class HubRow(name: String)

final case class SampleRow(metric: String, value: Double, observedAt: String)

final case class SensorRow(name: String, displayName: String, mac: String, latest: Vector[SampleRow])

/** Decodes the list documents in openapi.yaml. Unknown fields are ignored, as the contract asks.
  * A row without a field this app reads, or with the wrong type, rejects the whole page.
  */
object Wire:
  private val MaxDetailChars: Int = 256

  def hubs(text: String): Either[LoadFailure, Page[HubRow]] = page(text, "hubs")(hub)

  def sensors(text: String): Either[LoadFailure, Page[SensorRow]] = page(text, "sensors")(sensor)

  def samples(text: String): Either[LoadFailure, Page[SampleRow]] = page(text, "samples")(sample)

  /** The detail of an RFC 9457 problem document, when the body is one. */
  def problemDetail(text: String): Option[String] =
    Json.parse(text).toOption.flatMap(_.field("detail")).collect {
      case Json.Str(detail) if detail.nonEmpty && detail.length <= MaxDetailChars => detail
    }

  private def page[A](text: String, rowsField: String)(row: Json => Option[A]): Either[LoadFailure, Page[A]] =
    val decoded =
      for
        envelope <- Json.parse(text).toOption
        rows <- envelope.field(rowsField).flatMap(array(_)(row))
        token <- pageToken(envelope)
      yield Page(rows, token)
    decoded.toRight(LoadFailure.BadDocument)

  /** Some(None) when there is no further page. An empty string also ends the list. */
  private def pageToken(envelope: Json): Option[Option[String]] =
    envelope.field("next_page_token") match
      case None | Some(Json.Null) => Some(None)
      case Some(Json.Str(token))  => Some(Option.when(token.nonEmpty)(token))
      case Some(_)                => None

  /** Every element decoded, or None when one does not. */
  private def array[A](json: Json)(row: Json => Option[A]): Option[Vector[A]] =
    json match
      case Json.Arr(items) =>
        val decoded = items.map(row)
        Option.when(decoded.forall(_.isDefined))(decoded.flatten)
      case _ => None

  private def hub(json: Json): Option[HubRow] =
    nonEmptyString(json, "name").map(HubRow(_))

  private def sensor(json: Json): Option[SensorRow] =
    for
      name <- nonEmptyString(json, "name")
      display <- string(json, "display_name")
      mac <- string(json, "mac")
      latest <- json.field("latest_samples").flatMap(array(_)(sample))
    yield SensorRow(name, display, mac, latest)

  private def sample(json: Json): Option[SampleRow] =
    for
      metric <- string(json, "metric")
      value <- finite(json, "value")
      observedAt <- string(json, "observed_at")
    yield SampleRow(metric, value, observedAt)

  private def string(json: Json, key: String): Option[String] =
    json.field(key).collect { case Json.Str(value) => value }

  private def nonEmptyString(json: Json, key: String): Option[String] =
    string(json, key).filter(_.nonEmpty)

  private def finite(json: Json, key: String): Option[Double] =
    json.field(key).collect { case Json.Num(value) if value.isFinite => value }

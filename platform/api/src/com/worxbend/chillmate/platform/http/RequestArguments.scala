package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.DeletePolicy
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.MetricsUrl
import com.worxbend.chillmate.platform.domain.SampleWindow

import java.time.Instant
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON.JSONValue

/** Turns query and body arguments into domain values, or into the 400 problem for the first bad one. */
object RequestArguments:
  val SampleParams: Set[String] = Paging.Params ++ Set("metric", "interval_start", "interval_end")

  def hubId(raw: Option[String], requestId: String): Either[Response, HubId] =
    raw match
      case None =>
        Left(Problems.invalid(requestId, "hub_id is required.", Problems.field("hub_id is required.", "hub_id")))
      case Some(text) =>
        val detail = "hub_id must match the hub id pattern."
        HubId.from(text).toRight(Problems.invalid(requestId, detail, Problems.field(detail, "hub_id")))

  def requiredMetricsUrl(fields: Seq[(String, JSONValue)], requestId: String): Either[Response, String] =
    JsonBodyReader.stringFieldValue(fields, "metrics_url") match
      case JsonBodyReader.FieldValue.Missing   => Left(missingMetricsUrl(requestId))
      case JsonBodyReader.FieldValue.Invalid   => Left(invalidMetricsUrl(requestId))
      case JsonBodyReader.FieldValue.Text(url) => acceptMetricsUrl(url, requestId)

  /** Right(None) when the patch leaves metrics_url as it is. */
  def maskedMetricsUrl(
      mask: Option[String],
      fields: Seq[(String, JSONValue)],
      requestId: String,
  ): Either[Response, Option[String]] =
    mask match
      case None =>
        JsonBodyReader.stringFieldValue(fields, "metrics_url") match
          case JsonBodyReader.FieldValue.Missing   => Right(None)
          case JsonBodyReader.FieldValue.Invalid   => Left(invalidMetricsUrl(requestId))
          case JsonBodyReader.FieldValue.Text(url) => acceptMetricsUrl(url, requestId).map(Some(_))
      case Some("") =>
        JsonBodyReader.stringFieldValue(fields, "metrics_url") match
          case JsonBodyReader.FieldValue.Invalid => Left(invalidMetricsUrl(requestId))
          case _                                 => Right(None)
      case Some("*") | Some("metrics_url") => requiredMetricsUrl(fields, requestId).map(Some(_))
      case Some(_) =>
        val detail = "update_mask must be empty, *, or metrics_url."
        Left(Problems.invalid(requestId, detail, Problems.field(detail, "update_mask")))

  def deletePolicy(force: Option[String], requestId: String): Either[Response, DeletePolicy] =
    force match
      case None | Some("false") => Right(DeletePolicy.KeepChildren)
      case Some("true")         => Right(DeletePolicy.Cascade)
      case Some(_) =>
        val detail = "force must be true or false."
        Left(Problems.invalid(requestId, detail, Problems.field(detail, "force")))

  def sampleWindow(query: Map[String, String], requestId: String): Either[Response, SampleWindow] =
    for
      metric <- metricFilter(query.get("metric"), requestId)
      start <- bound(query.get("interval_start"), "interval_start", requestId)
      end <- bound(query.get("interval_end"), "interval_end", requestId)
      _ <- ordered(start, end, requestId)
    yield SampleWindow(metric, start, end)

  /** The scrape body is empty, or an empty JSON object. */
  def emptyScrapeBody(request: Request, requestId: String): Either[Response, Unit] =
    JsonBodyReader.jsonObjectOrEmpty(request, requestId).flatMap { fields =>
      if fields.isEmpty then Right(())
      else Left(Problems.invalid(requestId, "The scrape body must be an empty object.", Vector.empty))
    }

  private def acceptMetricsUrl(url: String, requestId: String): Either[Response, String] =
    MetricsUrl.accept(url).toRight(invalidMetricsUrl(requestId))

  private def invalidMetricsUrl(requestId: String): Response =
    val detail = Problems.MetricsUrlDetail
    Problems.invalid(requestId, detail, Problems.pointer(detail, "#/metrics_url"))

  private def missingMetricsUrl(requestId: String): Response =
    val detail = "metrics_url is required."
    Problems.invalid(requestId, detail, Problems.pointer(detail, "#/metrics_url"))

  private def metricFilter(raw: Option[String], requestId: String): Either[Response, Option[String]] =
    raw match
      case Some(value) if value.indexOf('\u0000') >= 0 =>
        val detail = "metric must not contain NUL characters."
        Left(Problems.invalid(requestId, detail, Problems.field(detail, "metric")))
      case other => Right(other)

  private def bound(raw: Option[String], name: String, requestId: String): Either[Response, Option[Instant]] =
    raw match
      case None => Right(None)
      case Some(text) =>
        val detail = s"$name must be an RFC 3339 timestamp."
        TimeText.read(text).map(Some(_)).toRight(Problems.invalid(requestId, detail, Problems.field(detail, name)))

  private def ordered(start: Option[Instant], end: Option[Instant], requestId: String): Either[Response, Unit] =
    (start, end) match
      case (Some(opened), Some(closed)) if closed.isBefore(opened) =>
        val detail = "interval_end must be later than interval_start."
        Left(Problems.invalid(requestId, detail, Problems.field(detail, "interval_end")))
      case _ => Right(())

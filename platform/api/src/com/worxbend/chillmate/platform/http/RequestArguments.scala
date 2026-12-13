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
  import JsonBodyReader.FieldValue

  val SampleParams: Set[String] =
    Paging.Params ++ Set(WireParams.Metric, WireParams.IntervalStart, WireParams.IntervalEnd)

  private enum UpdateMask:
    case Omitted
    case Empty
    case MetricsUrl

  def hubId(raw: Option[String], requestId: String): Either[Response, HubId] =
    raw match
      case None =>
        Left(Problems.invalidParameter(requestId, WireParams.HubId, "hub_id is required."))
      case Some(text) =>
        HubId
          .from(text)
          .toRight(Problems.invalidParameter(requestId, WireParams.HubId, "hub_id must match the hub id pattern."))

  def requiredMetricsUrl(fields: Seq[(String, JSONValue)], requestId: String): Either[Response, MetricsUrl] =
    JsonBodyReader.stringFieldValue(fields, WireParams.MetricsUrl) match
      case FieldValue.Missing   => Left(missingMetricsUrl(requestId))
      case FieldValue.Invalid   => Left(invalidMetricsUrl(requestId))
      case FieldValue.Text(url) => acceptMetricsUrl(url, requestId)

  /** Right(None) when the patch leaves metrics_url as it is. */
  def maskedMetricsUrl(
      mask: Option[String],
      fields: Seq[(String, JSONValue)],
      requestId: String,
  ): Either[Response, Option[MetricsUrl]] =
    parseUpdateMask(mask, requestId).flatMap { parsedMask =>
      (parsedMask, JsonBodyReader.stringFieldValue(fields, WireParams.MetricsUrl)) match
        case (UpdateMask.Omitted | UpdateMask.Empty, FieldValue.Missing) => Right(None)
        case (UpdateMask.MetricsUrl, FieldValue.Missing)                 => Left(missingMetricsUrl(requestId))
        case (_, FieldValue.Invalid)                                     => Left(invalidMetricsUrl(requestId))
        case (UpdateMask.Empty, FieldValue.Text(url)) =>
          acceptMetricsUrl(url, requestId).map(_ => None)
        case (UpdateMask.Omitted | UpdateMask.MetricsUrl, FieldValue.Text(url)) =>
          acceptMetricsUrl(url, requestId).map(Some(_))
    }

  def deletePolicy(force: Option[String], requestId: String): Either[Response, DeletePolicy] =
    force match
      case None | Some("false") => Right(DeletePolicy.KeepChildren)
      case Some("true")         => Right(DeletePolicy.Cascade)
      case Some(_) =>
        Left(Problems.invalidParameter(requestId, WireParams.Force, "force must be true or false."))

  def sampleWindow(query: Map[String, String], requestId: String): Either[Response, SampleWindow] =
    for
      metric <- metricFilter(query.get(WireParams.Metric), requestId)
      start <- bound(query.get(WireParams.IntervalStart), WireParams.IntervalStart, requestId)
      end <- bound(query.get(WireParams.IntervalEnd), WireParams.IntervalEnd, requestId)
      _ <- ordered(start, end, requestId)
    yield SampleWindow(metric, start, end)

  /** The scrape body is empty, or an empty JSON object. */
  def emptyScrapeBody(request: Request, requestId: String): Either[Response, Unit] =
    JsonBodyReader.jsonObjectOrEmpty(request, requestId).flatMap { fields =>
      if fields.isEmpty then Right(())
      else Left(Problems.invalid(requestId, "The scrape body must be an empty object.", Vector.empty))
    }

  private def parseUpdateMask(mask: Option[String], requestId: String): Either[Response, UpdateMask] =
    mask match
      case None                                    => Right(UpdateMask.Omitted)
      case Some("")                                => Right(UpdateMask.Empty)
      case Some("*") | Some(WireParams.MetricsUrl) => Right(UpdateMask.MetricsUrl)
      case Some(_) =>
        Left(
          Problems.invalidParameter(requestId, WireParams.UpdateMask, "update_mask must be empty, *, or metrics_url.")
        )

  private def acceptMetricsUrl(url: String, requestId: String): Either[Response, MetricsUrl] =
    MetricsUrl.accept(url).toRight(invalidMetricsUrl(requestId))

  private def invalidMetricsUrl(requestId: String): Response =
    Problems.invalidPointer(requestId, WireParams.MetricsUrlPointer, Problems.MetricsUrlDetail)

  private def missingMetricsUrl(requestId: String): Response =
    Problems.invalidPointer(requestId, WireParams.MetricsUrlPointer, "metrics_url is required.")

  private def metricFilter(raw: Option[String], requestId: String): Either[Response, Option[String]] =
    raw match
      case Some(value) if value.indexOf('\u0000') >= 0 =>
        Left(Problems.invalidParameter(requestId, WireParams.Metric, "metric must not contain NUL characters."))
      case other => Right(other)

  private def bound(raw: Option[String], name: String, requestId: String): Either[Response, Option[Instant]] =
    raw match
      case None => Right(None)
      case Some(text) =>
        TimeText
          .read(text)
          .map(Some(_))
          .toRight(Problems.invalidParameter(requestId, name, s"$name must be an RFC 3339 timestamp."))

  private def ordered(start: Option[Instant], end: Option[Instant], requestId: String): Either[Response, Unit] =
    (start, end) match
      case (Some(opened), Some(closed)) if closed.isBefore(opened) =>
        Left(
          Problems.invalidParameter(requestId, WireParams.IntervalEnd, "interval_end must be later than interval_start.")
        )
      case _ => Right(())

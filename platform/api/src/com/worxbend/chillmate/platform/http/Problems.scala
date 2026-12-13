package com.worxbend.chillmate.platform.http

import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpContent
import wvlet.uni.http.Response
import wvlet.uni.json.JSON.JSONArray
import wvlet.uni.json.JSON.JSONLong
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSON.JSONString
import wvlet.uni.json.JSON.JSONValue

object Problems:
  val PageSizeDetail: String = "page_size must be an integer greater than or equal to 0."
  val MetricsUrlDetail: String = "metrics_url must be an http URL with path /metrics and no userinfo."
  val NotFoundDetail: String = "The resource does not exist."
  val MethodDetail: String = "This method is not allowed on this path."
  val ChildrenDetail: String =
    "The hub still has sensors, samples, or scrapes. Retry with force=true to delete them, or leave the hub."
  val ExistsDetail: String = "A hub with that hub_id already exists."
  val AbortedDetail: String = "A request with this Idempotency-Key is still running."
  val ReusedDetail: String = "Idempotency-Key was reused with a different request."
  val PayloadDetail: String = s"The request body must be at most ${JsonBodyReader.MaxRequestBodyBytes} bytes."
  val MediaDetail: String = "Content-Type must be application/json."
  val InternalDetail: String = "The service failed. Retry if the method is safe to retry."
  val ShedDetail: String = "The hub scrape was shed. Retry after a short wait."
  val PausedDetail: String = "The hub scrape is paused after repeated failures."
  val PageTokenDetail: String = "page_token must be an opaque token."

  private val ProblemJson: String = "application/problem+json"
  private val problemType: ContentType = ContentType(ProblemJson)

  def invalid(requestId: String, detail: String, errors: Vector[FieldError]): Response =
    problem(ProblemKind.InvalidArgument, detail, requestId, errors)

  def invalidParameter(requestId: String, parameter: String, detail: String): Response =
    invalid(requestId, detail, field(detail, parameter))

  def invalidPointer(requestId: String, pointer: String, detail: String): Response =
    invalid(requestId, detail, Problems.pointer(detail, pointer))

  def badPageToken(requestId: String): Response =
    invalidParameter(requestId, WireParams.PageToken, PageTokenDetail)

  def notFound(requestId: String): Response =
    problem(ProblemKind.NotFound, NotFoundDetail, requestId, Vector.empty)

  def methodNotAllowed(requestId: String, allow: String): Response =
    problem(ProblemKind.MethodNotAllowed, MethodDetail, requestId, Vector.empty).setHeader("Allow", allow)

  def failedPrecondition(requestId: String): Response =
    problem(ProblemKind.FailedPrecondition, ChildrenDetail, requestId, Vector.empty)

  def alreadyExists(requestId: String): Response =
    val errors = Vector(FieldError.forParameter(ExistsDetail, WireParams.HubId, ProblemKind.AlreadyExists))
    problem(ProblemKind.AlreadyExists, ExistsDetail, requestId, errors)

  def aborted(requestId: String): Response =
    problem(ProblemKind.Aborted, AbortedDetail, requestId, Vector.empty)

  def reused(requestId: String): Response =
    val kind = ProblemKind.IdempotencyKeyReused
    problem(kind, ReusedDetail, requestId, Vector(FieldError.forParameter(ReusedDetail, Idempotency.KeyHeader, kind)))

  def payload(requestId: String): Response =
    problem(ProblemKind.PayloadTooLarge, PayloadDetail, requestId, Vector.empty)

  def media(requestId: String): Response =
    problem(ProblemKind.UnsupportedMediaType, MediaDetail, requestId, Vector.empty)

  def internal(requestId: String): Response =
    problem(ProblemKind.Internal, InternalDetail, requestId, Vector.empty)

  def shed(requestId: String): Response =
    problem(ProblemKind.ResourceExhausted, ShedDetail, requestId, Vector.empty).setHeader("Retry-After", "1")

  def paused(requestId: String): Response =
    problem(ProblemKind.Unavailable, PausedDetail, requestId, Vector.empty)

  def field(detail: String, parameter: String): Vector[FieldError] =
    Vector(FieldError.forParameter(detail, parameter, ProblemKind.InvalidArgument))

  def pointer(detail: String, pointer: String): Vector[FieldError] =
    Vector(FieldError.forPointer(detail, pointer, ProblemKind.InvalidArgument))

  def isProblem(response: Response): Boolean =
    ContentTypes.of(response).exists(ContentTypes.mediaType(_) == ProblemJson)

  private def problem(kind: ProblemKind, detail: String, requestId: String, errors: Vector[FieldError]): Response =
    Response(kind.status)
      .withContent(HttpContent.text(document(kind, detail, requestId, errors).toJSON, problemType))
      .setHeader(ContentTypes.Header, ProblemJson)

  private def document(kind: ProblemKind, detail: String, requestId: String, errors: Vector[FieldError]): JSONObject =
    val fields = Vector.newBuilder[(String, JSONValue)]
    fields += "type" -> JSONString(s"tag:chillmate,2026-12-02:${kind.suffix}")
    fields += "title" -> JSONString(kind.title)
    fields += "status" -> JSONLong(kind.status.code.toLong)
    fields += "detail" -> JSONString(detail)
    fields += "instance" -> JSONString(s"urn:chillmate:request:$requestId")
    fields += "code" -> JSONString(kind.code)
    if errors.nonEmpty then fields += "errors" -> JSONArray(errors.map(fieldJson).toIndexedSeq)
    JSONObject(fields.result())

  private def fieldJson(error: FieldError): JSONObject =
    val fields = Vector.newBuilder[(String, JSONValue)]
    fields += "detail" -> JSONString(error.detail)
    error.pointer.foreach(value => fields += "pointer" -> JSONString(value))
    error.parameter.foreach(value => fields += "parameter" -> JSONString(value))
    fields += "code" -> JSONString(error.code)
    JSONObject(fields.result())

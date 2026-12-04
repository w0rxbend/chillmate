package chillmate.platform.http

import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import JSON.*

final case class FieldError(
    detail: String,
    pointer: Option[String],
    parameter: Option[String],
    code: String
)

object Problems:
  val PageSize: String = "page_size must be an integer greater than or equal to 0."
  val MetricsUrl: String = "metrics_url must be an http URL with path /metrics and no userinfo."
  val NotFoundDetail: String = "The resource does not exist."
  val MethodDetail: String = "This method is not allowed on this path."
  val ChildrenDetail: String =
    "The hub still has sensors, samples, or scrapes. Retry with force=true to delete them, or leave the hub."
  val ExistsDetail: String = "A hub with that hub_id already exists."
  val AbortedDetail: String = "A request with this Idempotency-Key is still running."
  val ReusedDetail: String = "Idempotency-Key was reused with a different request."
  val PayloadDetail: String = "The request body must be at most 4096 bytes."
  val MediaDetail: String = "Content-Type must be application/json."
  val InternalDetail: String = "The service failed. Retry if the method is safe to retry."
  val ShedDetail: String = "The hub scrape was shed. Retry after a short wait."
  val PausedDetail: String = "The hub scrape is paused after repeated failures."

  def invalid(requestId: String, detail: String, errors: Vector[FieldError]): Response =
    problem(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", detail, requestId, errors)

  def notFound(requestId: String): Response =
    problem(404, "NOT_FOUND", "not-found", "Not found", NotFoundDetail, requestId, Vector.empty)

  def methodNotAllowed(requestId: String, allow: String): Response =
    problem(
      405,
      "METHOD_NOT_ALLOWED",
      "method-not-allowed",
      "Method not allowed",
      MethodDetail,
      requestId,
      Vector.empty
    ).setHeader("Allow", allow)

  def failedPrecondition(requestId: String): Response =
    problem(
      400,
      "FAILED_PRECONDITION",
      "failed-precondition",
      "Failed precondition",
      ChildrenDetail,
      requestId,
      Vector.empty
    )

  def alreadyExists(requestId: String): Response =
    problem(
      409,
      "ALREADY_EXISTS",
      "already-exists",
      "Already exists",
      ExistsDetail,
      requestId,
      Vector(FieldError(ExistsDetail, None, Some("hub_id"), "ALREADY_EXISTS"))
    )

  def aborted(requestId: String): Response =
    problem(409, "ABORTED", "aborted", "Request aborted", AbortedDetail, requestId, Vector.empty)

  def reused(requestId: String): Response =
    problem(
      422,
      "IDEMPOTENCY_KEY_REUSED",
      "idempotency-key-reused",
      "Idempotency key reused",
      ReusedDetail,
      requestId,
      Vector(FieldError(ReusedDetail, None, Some("Idempotency-Key"), "IDEMPOTENCY_KEY_REUSED"))
    )

  def payload(requestId: String): Response =
    problem(413, "PAYLOAD_TOO_LARGE", "payload-too-large", "Payload too large", PayloadDetail, requestId, Vector.empty)

  def media(requestId: String): Response =
    problem(
      415,
      "UNSUPPORTED_MEDIA_TYPE",
      "unsupported-media-type",
      "Unsupported media type",
      MediaDetail,
      requestId,
      Vector.empty
    )

  def internal(requestId: String): Response =
    problem(500, "INTERNAL", "internal", "Internal error", InternalDetail, requestId, Vector.empty)

  def shed(requestId: String): Response =
    problem(429, "RESOURCE_EXHAUSTED", "resource-exhausted", "Resource exhausted", ShedDetail, requestId, Vector.empty)

  def paused(requestId: String): Response =
    problem(503, "UNAVAILABLE", "unavailable", "Unavailable", PausedDetail, requestId, Vector.empty)

  def field(detail: String, parameter: String): Vector[FieldError] =
    Vector(FieldError(detail, None, Some(parameter), "INVALID_ARGUMENT"))

  def pointer(detail: String, pointer: String): Vector[FieldError] =
    Vector(FieldError(detail, Some(pointer), None, "INVALID_ARGUMENT"))

  private def problem(
      status: Int,
      code: String,
      suffix: String,
      title: String,
      detail: String,
      requestId: String,
      errors: Vector[FieldError]
  ): Response =
    statusResponse(status)
      .withContent(
        HttpContent.text(document(status, code, suffix, title, detail, requestId, errors).toJSON, problemType)
      )
      .setHeader("Content-Type", "application/problem+json")

  private def document(
      status: Int,
      code: String,
      suffix: String,
      title: String,
      detail: String,
      requestId: String,
      errors: Vector[FieldError]
  ): JSONObject =
    val fields = Vector.newBuilder[(String, JSONValue)]
    fields += "type" -> JSONString(s"tag:chillmate,2026-12-02:$suffix")
    fields += "title" -> JSONString(title)
    fields += "status" -> JSONLong(status.toLong)
    fields += "detail" -> JSONString(detail)
    fields += "instance" -> JSONString(s"urn:chillmate:request:$requestId")
    fields += "code" -> JSONString(code)
    if errors.nonEmpty then fields += "errors" -> JSONArray(errors.map(fieldJson).toIndexedSeq)
    JSONObject(fields.result())

  private def fieldJson(error: FieldError): JSONObject =
    val fields = Vector.newBuilder[(String, JSONValue)]
    fields += "detail" -> JSONString(error.detail)
    error.pointer.foreach(value => fields += "pointer" -> JSONString(value))
    error.parameter.foreach(value => fields += "parameter" -> JSONString(value))
    fields += "code" -> JSONString(error.code)
    JSONObject(fields.result())

  private def statusResponse(status: Int): Response =
    status match
      case 400 => Response.badRequest
      case 404 => Response.notFound
      case 405 => Response.methodNotAllowed
      case 409 => Response.conflict
      case 413 => Response(HttpStatus.PayloadTooLarge_413)
      case 415 => Response(HttpStatus.UnsupportedMediaType_415)
      case 422 => Response.unprocessableEntity
      case 500 => Response.internalServerError
      case code => Response(HttpStatus.ofCode(code))

  private val problemType: ContentType = ContentType("application/problem+json")

package com.worxbend.chillmate.platform.http

import wvlet.uni.http.HttpStatus

/** One problem type: its status, its code, the type tag suffix, and its title. */
enum ProblemKind(val status: HttpStatus, val code: String, val suffix: String, val title: String):
  case InvalidArgument
      extends ProblemKind(HttpStatus.BadRequest_400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument")
  case NotFound extends ProblemKind(HttpStatus.NotFound_404, "NOT_FOUND", "not-found", "Not found")
  case MethodNotAllowed
      extends ProblemKind(
        HttpStatus.MethodNotAllowed_405,
        "METHOD_NOT_ALLOWED",
        "method-not-allowed",
        "Method not allowed",
      )
  case FailedPrecondition
      extends ProblemKind(
        HttpStatus.BadRequest_400,
        "FAILED_PRECONDITION",
        "failed-precondition",
        "Failed precondition",
      )
  case AlreadyExists extends ProblemKind(HttpStatus.Conflict_409, "ALREADY_EXISTS", "already-exists", "Already exists")
  case Aborted extends ProblemKind(HttpStatus.Conflict_409, "ABORTED", "aborted", "Request aborted")
  case IdempotencyKeyReused
      extends ProblemKind(
        HttpStatus.UnprocessableEntity_422,
        "IDEMPOTENCY_KEY_REUSED",
        "idempotency-key-reused",
        "Idempotency key reused",
      )
  case PayloadTooLarge
      extends ProblemKind(HttpStatus.PayloadTooLarge_413, "PAYLOAD_TOO_LARGE", "payload-too-large", "Payload too large")
  case UnsupportedMediaType
      extends ProblemKind(
        HttpStatus.UnsupportedMediaType_415,
        "UNSUPPORTED_MEDIA_TYPE",
        "unsupported-media-type",
        "Unsupported media type",
      )
  case Internal extends ProblemKind(HttpStatus.InternalServerError_500, "INTERNAL", "internal", "Internal error")
  case ResourceExhausted
      extends ProblemKind(
        HttpStatus.TooManyRequests_429,
        "RESOURCE_EXHAUSTED",
        "resource-exhausted",
        "Resource exhausted",
      )
  case Unavailable extends ProblemKind(HttpStatus.ServiceUnavailable_503, "UNAVAILABLE", "unavailable", "Unavailable")

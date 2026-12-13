package com.worxbend.chillmate.platform.http

final case class FieldError(detail: String, pointer: Option[String], parameter: Option[String], code: String):
  require(
    detail.nonEmpty && code.nonEmpty && (pointer.isDefined ^ parameter.isDefined),
    "FieldError requires non-empty detail and code, and exactly one of pointer or parameter.",
  )

object FieldError:
  def forPointer(detail: String, pointer: String, kind: ProblemKind): FieldError =
    FieldError(detail, Some(pointer), None, kind.code)

  def forParameter(detail: String, parameter: String, kind: ProblemKind): FieldError =
    FieldError(detail, None, Some(parameter), kind.code)

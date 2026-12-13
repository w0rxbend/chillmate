package com.worxbend.chillmate.platform.http

final case class FieldError(detail: String, pointer: Option[String], parameter: Option[String], code: String):
  require(
    detail.nonEmpty && code.nonEmpty &&
      (pointer.isDefined ^ parameter.isDefined) &&
      pointer.forall(_.nonEmpty) && parameter.forall(_.nonEmpty),
    "FieldError requires non-empty detail, code, and exactly one non-empty pointer or parameter.",
  )

object FieldError:
  def forPointer(detail: String, pointer: String, kind: ProblemKind): FieldError =
    FieldError(detail, Some(pointer), None, kind.code)

  def forParameter(detail: String, parameter: String, kind: ProblemKind): FieldError =
    FieldError(detail, None, Some(parameter), kind.code)

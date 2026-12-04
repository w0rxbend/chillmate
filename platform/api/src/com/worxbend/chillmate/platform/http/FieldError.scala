package com.worxbend.chillmate.platform.http

final case class FieldError(detail: String, pointer: Option[String], parameter: Option[String], code: String)

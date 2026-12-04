package com.worxbend.chillmate.platform.domain

final case class IdempotencyWrite(key: String, status: Int, contentType: Option[String], body: Array[Byte])

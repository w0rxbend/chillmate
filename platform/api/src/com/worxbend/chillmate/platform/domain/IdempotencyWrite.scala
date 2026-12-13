package com.worxbend.chillmate.platform.domain

import java.util.Arrays
import java.util.Objects

final case class IdempotencyWrite(key: String, status: Int, contentType: Option[String], body: Array[Byte]):
  override def equals(other: Any): Boolean =
    other match
      case that: IdempotencyWrite =>
        key == that.key &&
        status == that.status &&
        contentType == that.contentType &&
        Arrays.equals(body, that.body)
      case _ => false

  override def hashCode(): Int =
    var h = Objects.hashCode(key)
    h = 31 * h + status
    h = 31 * h + Objects.hashCode(contentType)
    31 * h + Arrays.hashCode(body)

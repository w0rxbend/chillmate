package com.worxbend.chillmate.platform.domain

import java.util.Objects

final case class IdempotencyWrite(key: String, status: Int, contentType: Option[String], body: Array[Byte]):
  require(key != null, "IdempotencyWrite key must not be null.")
  require(StoredKey.isValidHttpStatus(status), s"IdempotencyWrite status ($status) must be in 100..599.")
  require(
    StoredKey.hasNonNullContentType(contentType),
    "IdempotencyWrite contentType must not be null or contain null.",
  )
  require(body != null, "IdempotencyWrite body must not be null.")

  override def equals(other: Any): Boolean =
    other match
      case that: IdempotencyWrite =>
        key == that.key &&
        status == that.status &&
        contentType == that.contentType &&
        ByteValues.same(body, that.body)
      case _ => false

  override def hashCode(): Int =
    var h = Objects.hashCode(key)
    h = 31 * h + status
    h = 31 * h + Objects.hashCode(contentType)
    31 * h + ByteValues.hash(body)

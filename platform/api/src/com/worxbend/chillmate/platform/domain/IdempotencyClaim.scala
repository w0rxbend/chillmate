package com.worxbend.chillmate.platform.domain

import java.util.Objects

sealed trait IdempotencyClaim

object IdempotencyClaim:
  case object Proceed extends IdempotencyClaim

  final case class Replay(status: Int, contentType: Option[String], body: Array[Byte]) extends IdempotencyClaim:
    require(StoredKey.isValidHttpStatus(status), s"IdempotencyClaim.Replay status ($status) must be in 100..599.")
    require(
      StoredKey.hasNonNullContentType(contentType),
      "IdempotencyClaim.Replay contentType must not be null or contain null.",
    )
    require(body != null, "IdempotencyClaim.Replay body must not be null.")

    override def equals(other: Any): Boolean =
      other match
        case that: Replay =>
          status == that.status &&
          contentType == that.contentType &&
          ByteValues.same(body, that.body)
        case _ => false

    override def hashCode(): Int =
      var h = status
      h = 31 * h + Objects.hashCode(contentType)
      31 * h + ByteValues.hash(body)

  case object InFlight extends IdempotencyClaim
  case object Mismatch extends IdempotencyClaim

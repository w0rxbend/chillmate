package com.worxbend.chillmate.platform.domain

import java.util.Arrays
import java.util.Objects

sealed trait IdempotencyClaim

object IdempotencyClaim:
  case object Proceed extends IdempotencyClaim

  final case class Replay(status: Int, contentType: Option[String], body: Array[Byte]) extends IdempotencyClaim:
    override def equals(other: Any): Boolean =
      other match
        case that: Replay =>
          status == that.status &&
          contentType == that.contentType &&
          Arrays.equals(body, that.body)
        case _ => false

    override def hashCode(): Int =
      var h = status
      h = 31 * h + Objects.hashCode(contentType)
      31 * h + Arrays.hashCode(body)

  case object InFlight extends IdempotencyClaim
  case object Mismatch extends IdempotencyClaim

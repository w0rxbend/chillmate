package com.worxbend.chillmate.platform.domain

import java.time.Duration
import java.time.Instant

final case class IdempotencyRequest(key: String, fingerprint: RequestFingerprint, receivedAt: Instant)

object IdempotencyRequest:
  /** A key older than this is forgotten and may be used again. */
  val Retention: Duration = Duration.ofHours(24)

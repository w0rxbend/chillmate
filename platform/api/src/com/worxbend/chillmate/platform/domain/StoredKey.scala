package com.worxbend.chillmate.platform.domain

/** A claimed idempotency key. The status and body stay empty until the first answer is saved. */
final case class StoredKey(
    fingerprint: RequestFingerprint,
    status: Option[Int],
    contentType: Option[String],
    body: Option[Array[Byte]],
):
  def claimFor(request: RequestFingerprint): IdempotencyClaim =
    if !fingerprint.matches(request) then IdempotencyClaim.Mismatch
    else
      (status, body) match
        case (Some(code), Some(bytes)) => IdempotencyClaim.Replay(code, contentType, bytes)
        case _                         => IdempotencyClaim.InFlight

  def completed(write: IdempotencyWrite): StoredKey =
    copy(status = Some(write.status), contentType = write.contentType, body = Some(write.body))

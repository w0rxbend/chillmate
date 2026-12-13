package com.worxbend.chillmate.platform.domain

import java.util.Arrays
import java.util.Objects

/** A claimed idempotency key. The status and body stay empty until the first answer is saved. */
final case class StoredKey(
    fingerprint: RequestFingerprint,
    status: Option[Int],
    contentType: Option[String],
    body: Option[Array[Byte]],
):
  require(
    StoredKey.isValidState(status, contentType, body),
    "StoredKey status and body must both be defined or both empty, and contentType requires a completed response.",
  )

  def isInFlight: Boolean = status.isEmpty

  def claimFor(request: RequestFingerprint): IdempotencyClaim =
    if !fingerprint.matches(request) then IdempotencyClaim.Mismatch
    else
      (status, body) match
        case (Some(code), Some(bytes)) => IdempotencyClaim.Replay(code, contentType, bytes)
        case _                         => IdempotencyClaim.InFlight

  def completed(write: IdempotencyWrite): StoredKey =
    copy(status = Some(write.status), contentType = write.contentType, body = Some(write.body))

  override def equals(other: Any): Boolean =
    other match
      case that: StoredKey =>
        fingerprint == that.fingerprint &&
        status == that.status &&
        contentType == that.contentType &&
        StoredKey.sameBody(body, that.body)
      case _ => false

  override def hashCode(): Int =
    var h = Objects.hashCode(fingerprint)
    h = 31 * h + Objects.hashCode(status)
    h = 31 * h + Objects.hashCode(contentType)
    31 * h + body.fold(0)(Arrays.hashCode)

object StoredKey:
  def inFlight(fingerprint: RequestFingerprint): StoredKey =
    StoredKey(fingerprint, None, None, None)

  def fromRow(
      fingerprint: RequestFingerprint,
      status: Option[Int],
      contentType: Option[String],
      body: Option[Array[Byte]],
  ): Option[StoredKey] =
    Option.when(isValidState(status, contentType, body))(StoredKey(fingerprint, status, contentType, body))

  private def isValidState(status: Option[Int], contentType: Option[String], body: Option[Array[Byte]]): Boolean =
    status.isDefined == body.isDefined && (status.isDefined || contentType.isEmpty)

  private def sameBody(left: Option[Array[Byte]], right: Option[Array[Byte]]): Boolean =
    (left, right) match
      case (None, None)       => true
      case (Some(a), Some(b)) => Arrays.equals(a, b)
      case _                  => false

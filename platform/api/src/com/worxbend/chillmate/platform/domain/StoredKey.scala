package com.worxbend.chillmate.platform.domain

import java.util.Objects

/** A claimed idempotency key. The status and body stay empty until the first answer is saved. */
final case class StoredKey(
    fingerprint: RequestFingerprint,
    status: Option[Int],
    contentType: Option[String],
    body: Option[Array[Byte]],
):
  require(fingerprint != null, "StoredKey fingerprint must not be null.")
  require(status != null, "StoredKey status must not be null.")
  require(StoredKey.hasNonNullContentType(contentType), "StoredKey contentType must not be null or contain null.")
  require(StoredKey.hasNonNullBody(body), "StoredKey body must not be null or contain null.")
  require(
    StoredKey.isValidState(status, contentType, body),
    "StoredKey status and body must both be defined or both empty, status must be in 100..599, and contentType requires a completed response.",
  )

  val state: StoredKey.State =
    (status, body) match
      case (Some(code), Some(bytes)) => StoredKey.State.Completed(code, contentType, bytes)
      case (None, None)              => StoredKey.State.InFlight
      case (Some(_), None) | (None, Some(_)) =>
        throw IllegalStateException("StoredKey status and body must both be defined or both empty.")

  def isInFlight: Boolean = state == StoredKey.State.InFlight

  def claimFor(request: RequestFingerprint): IdempotencyClaim =
    if !fingerprint.matches(request) then IdempotencyClaim.Mismatch
    else
      state match
        case StoredKey.State.InFlight => IdempotencyClaim.InFlight
        case StoredKey.State.Completed(code, mediaType, bytes) =>
          IdempotencyClaim.Replay(code, mediaType, bytes)

  def completed(write: IdempotencyWrite): StoredKey =
    copy(status = Some(write.status), contentType = write.contentType, body = Some(write.body))

  override def equals(other: Any): Boolean =
    other match
      case that: StoredKey =>
        fingerprint == that.fingerprint &&
        status == that.status &&
        contentType == that.contentType &&
        ByteValues.sameOption(body, that.body)
      case _ => false

  override def hashCode(): Int =
    var h = Objects.hashCode(fingerprint)
    h = 31 * h + Objects.hashCode(status)
    h = 31 * h + Objects.hashCode(contentType)
    31 * h + ByteValues.hashOption(body)

object StoredKey:
  sealed trait State

  object State:
    case object InFlight extends State

    final case class Completed(status: Int, contentType: Option[String], body: Array[Byte]) extends State:
      require(isValidHttpStatus(status), s"StoredKey.State.Completed status ($status) must be in 100..599.")
      require(hasNonNullContentType(contentType), "StoredKey.State.Completed contentType must not be null or contain null.")
      require(body != null, "StoredKey.State.Completed body must not be null.")

      override def equals(other: Any): Boolean =
        other match
          case that: Completed =>
            status == that.status &&
            contentType == that.contentType &&
            ByteValues.same(body, that.body)
          case _ => false

      override def hashCode(): Int =
        var h = status
        h = 31 * h + Objects.hashCode(contentType)
        31 * h + ByteValues.hash(body)

  def inFlight(fingerprint: RequestFingerprint): StoredKey =
    StoredKey(fingerprint, None, None, None)

  def fromRow(
      fingerprint: RequestFingerprint,
      status: Option[Int],
      contentType: Option[String],
      body: Option[Array[Byte]],
  ): Option[StoredKey] =
    Option.when(hasNonNullFields(fingerprint, status, contentType, body) && isValidState(status, contentType, body))(
      StoredKey(fingerprint, status, contentType, body)
    )

  private def hasNonNullFields(
      fingerprint: RequestFingerprint,
      status: Option[Int],
      contentType: Option[String],
      body: Option[Array[Byte]],
  ): Boolean =
    fingerprint != null &&
      status != null &&
      hasNonNullContentType(contentType) &&
      hasNonNullBody(body)

  private[domain] def isValidHttpStatus(code: Int): Boolean =
    code >= 100 && code <= 599

  private[domain] def hasNonNullContentType(contentType: Option[String]): Boolean =
    contentType != null && contentType.forall(_ != null)

  private def hasNonNullBody(body: Option[Array[Byte]]): Boolean =
    body != null && body.forall(_ != null)

  private def isValidState(status: Option[Int], contentType: Option[String], body: Option[Array[Byte]]): Boolean =
    status.isDefined == body.isDefined &&
      (status.isDefined || contentType.isEmpty) &&
      status.forall(isValidHttpStatus)

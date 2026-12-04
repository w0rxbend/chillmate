package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.RequestFingerprint
import com.worxbend.chillmate.platform.store.ReadingStore

import java.security.MessageDigest
import java.time.Clock
import scala.util.control.NonFatal
import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Request
import wvlet.uni.http.Response

/** Idempotency-Key handling for POST. Each request owns its claimed key; nothing is shared between requests. */
final class Idempotency(store: ReadingStore, clock: Clock):
  /** Runs the effect with the claimed key, or answers from the key without running it. */
  def withKey(request: Request, requestId: String)(effect: Option[String] => Response): Response =
    request.header("Idempotency-Key") match
      case None => effect(None)
      case Some(key) if !IdPattern.isIdempotencyKey(key) =>
        val detail = "Idempotency-Key must be a lowercase UUID."
        Problems.invalid(requestId, detail, Problems.field(detail, "Idempotency-Key"))
      case Some(key) =>
        store.claimIdempotency(IdempotencyRequest(key, fingerprint(request), clock.instant())) match
          case IdempotencyClaim.InFlight                          => Problems.aborted(requestId)
          case IdempotencyClaim.Mismatch                          => Problems.reused(requestId)
          case IdempotencyClaim.Replay(status, contentType, body) => replay(status, contentType, body)
          case IdempotencyClaim.Proceed                           => runClaimed(key, effect)

  /** Saves the answer under the key, if there is one, and returns the answer. */
  def remember(key: Option[String], response: Response): Response =
    key.foreach(value => store.completeIdempotency(write(value, response)))
    response

  def write(key: String, response: Response): IdempotencyWrite =
    IdempotencyWrite(
      key,
      response.statusCode,
      response.header("Content-Type"),
      response.contentAsBytes.getOrElse(Array.emptyByteArray),
    )

  /** A claimed key that fails before it is completed is released, so a retry is not answered with ABORTED. */
  private def runClaimed(key: String, effect: Option[String] => Response): Response =
    try effect(Some(key))
    catch
      case NonFatal(failure) =>
        abandon(key, failure)
        throw failure

  private def abandon(key: String, failure: Throwable): Unit =
    try store.abandonIdempotency(key)
    catch case NonFatal(cleanup) => failure.addSuppressed(cleanup)

  private def fingerprint(request: Request): RequestFingerprint =
    val body = request.content.toContentBytes
    val digest = MessageDigest.getInstance("SHA-256").digest(body)
    RequestFingerprint(request.method.name, request.path, request.query.getOrElse(""), digest)

  private def replay(status: Int, contentType: Option[String], body: Array[Byte]): Response =
    val response = Response(HttpStatus.ofCode(status))
    contentType match
      case Some(kind) => response.withContent(HttpContent.bytes(body, ContentType(kind)))
      case None       => response

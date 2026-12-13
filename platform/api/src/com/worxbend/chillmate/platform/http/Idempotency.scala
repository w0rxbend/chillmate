package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.RequestFingerprint
import com.worxbend.chillmate.platform.store.ReadingStore
import com.worxbend.chillmate.platform.text.StrictUtf8

import java.security.MessageDigest
import java.time.Clock
import scala.util.control.NonFatal
import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSONParseException

/** Idempotency-Key handling for POST. Each request owns its claimed key; nothing is shared between requests. */
final class Idempotency(store: ReadingStore, clock: Clock):
  /** Runs the effect with the claimed key, or answers from the key without running it. */
  def withKey(request: Request, requestId: String)(effect: Option[String] => Response): Response =
    request.headerValues(Idempotency.KeyHeader) match
      case Seq() => effect(None)
      case Seq(key) if !IdPattern.isIdempotencyKey(key) =>
        val detail = "Idempotency-Key must be a lowercase UUID."
        Problems.invalid(requestId, detail, Problems.field(detail, Idempotency.KeyHeader))
      case Seq(key) =>
        store.claimIdempotency(IdempotencyRequest(key, Idempotency.fingerprint(request), clock.instant())) match
          case IdempotencyClaim.InFlight                          => Problems.aborted(requestId)
          case IdempotencyClaim.Mismatch                          => Problems.reused(requestId)
          case IdempotencyClaim.Replay(status, contentType, body) => Idempotency.replay(status, contentType, body)
          case IdempotencyClaim.Proceed                           => runClaimed(key, effect)
      case _ =>
        val detail = "Idempotency-Key must not be repeated."
        Problems.invalid(requestId, detail, Problems.field(detail, Idempotency.KeyHeader))

  /** Persists a replayable snapshot for the claimed key without returning a response. */
  def complete(key: Option[String], response: Response): Unit =
    key.foreach(value => store.completeIdempotency(Idempotency.snapshot(value, response)))

  /** Releases the claimed key without caching a response, so the client can safely retry. */
  def abandonKey(key: Option[String]): Unit =
    key.foreach(store.abandonIdempotency)

  /** Saves the answer under the key, if there is one, and returns the answer. */
  @deprecated("Use complete(key, response) or transactional Idempotency.snapshot instead.", "0.1.0")
  def remember(key: Option[String], response: Response): Response =
    complete(key, response)
    response

  /** Pure response snapshot for transactional completion inside the store. */
  @deprecated("Use Idempotency.snapshot instead.", "0.1.0")
  def write(key: String, response: Response): IdempotencyWrite =
    Idempotency.snapshot(key, response)

  /** A claimed key that fails before it is completed is released, so a retry is not answered with ABORTED. */
  private def runClaimed(key: String, effect: Option[String] => Response): Response =
    try effect(Some(key))
    catch
      case interrupted: InterruptedException =>
        try abandonOnFailure(key, interrupted)
        finally Thread.currentThread().interrupt()
        throw interrupted
      case NonFatal(failure) =>
        abandonOnFailure(key, failure)
        throw failure

  private def abandonOnFailure(key: String, failure: Throwable): Unit =
    try store.abandonIdempotency(key)
    catch case NonFatal(cleanup) => failure.addSuppressed(cleanup)
end Idempotency

object Idempotency:
  private[http] val KeyHeader: String = "Idempotency-Key"

  /** Builds a pure replayable snapshot of `response` without touching the store. */
  def snapshot(key: String, response: Response): IdempotencyWrite =
    IdempotencyWrite(
      key,
      response.statusCode,
      ContentTypes.of(response),
      response.contentAsBytes.getOrElse(Array.emptyByteArray),
    )

  private def fingerprint(request: Request): RequestFingerprint =
    val body = request.content.toContentBytes
    val digest = MessageDigest.getInstance("SHA-256").digest(body)
    RequestFingerprint(request.method.name, request.path, request.query.getOrElse(""), digest)

  private def replay(status: Int, contentType: Option[String], body: Array[Byte]): Response =
    val base = Response(HttpStatus.ofCode(status))
    val withBody = contentType match
      case Some(kind) =>
        base.withContent(HttpContent.bytes(body, ContentType(kind))).setHeader(ContentTypes.Header, kind)
      case None if body.nonEmpty => base.withContent(HttpContent.bytes(body))
      case None                  => base
    if status == HttpStatus.Created_201.code then createdLocation(body).fold(withBody)(withBody.withLocation)
    else withBody

  private def createdLocation(body: Array[Byte]): Option[String] =
    if body.isEmpty then None
    else
      StrictUtf8.decode(body).flatMap { text =>
        try
          JSON.parse(text) match
            case JSONObject(fields) =>
              JsonBodyReader.stringField(fields, "name").filter(_.nonEmpty).map(name => s"/v1/$name")
            case _ => None
        catch case _: JSONParseException => None
      }

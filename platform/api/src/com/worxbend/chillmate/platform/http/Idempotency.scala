package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.RequestFingerprint
import com.worxbend.chillmate.platform.store.IdempotencyStore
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
import wvlet.uni.json.JSON.JSONValue
import wvlet.uni.json.JSONParseException

/** Total settlement instruction for a claimed idempotency key after running an endpoint effect. */
private[http] enum KeyOutcome:
  /** The response snapshot was already committed atomically with the domain write. */
  case Persisted(response: Response)

  /** Complete the claimed key by caching this response for future replay. */
  case Cache(response: Response)

  /** Abandon the claimed key without caching so the client can safely retry. */
  case Release(response: Response)

  def response: Response

/** Idempotency-Key handling for POST. Each request owns its claimed key; nothing is shared between requests. */
final class Idempotency(store: IdempotencyStore, clock: Clock):
  /** Runs `effect` with the claimed key, or replays/rejects from the existing key without running it.
    *
    * On normal return the caller owns settlement of any claimed key via `complete`, `abandonKey`, or a
    * transactional `Idempotency.snapshot` write; thrown failures abandon the key automatically.
    * Callers reading `request` inside `effect` must pass a re-readable (non-streaming) body because
    * fingerprinting reads `request` before `effect` runs without substituting a buffered copy.
    */
  def withKey(request: Request, requestId: String)(effect: Option[String] => Response): Response =
    withKeyOutcome(request, requestId)((key, _) => KeyOutcome.Persisted(effect(key)))

  /** Runs the effect with the claimed key and a body-buffered request, settling the key per its KeyOutcome. */
  private[http] def withKeyOutcome(request: Request, requestId: String)(
      effect: (Option[String], Request) => KeyOutcome
  ): Response =
    Idempotency.extractKey(request, requestId) match
      case Left(problem)    => problem
      case Right(None)      => effect(None, request).response
      case Right(Some(key)) => runWithKey(key, request, requestId, effect)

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

  private def runWithKey(
      key: String,
      request: Request,
      requestId: String,
      effect: (Option[String], Request) => KeyOutcome,
  ): Response =
    JsonBodyReader.readBoundedBytes(request, requestId) match
      case Left(problem) => problem
      case Right(body) =>
        val fingerprint = Idempotency.fingerprint(request, body)
        val buffered = Idempotency.bufferRequest(request, body)
        claimAndRun(key, fingerprint, requestId)(effect(Some(key), buffered))

  private def claimAndRun(key: String, fingerprint: RequestFingerprint, requestId: String)(
      action: => KeyOutcome
  ): Response =
    store.claimIdempotency(IdempotencyRequest(key, fingerprint, clock.instant())) match
      case IdempotencyClaim.InFlight                          => Problems.aborted(requestId)
      case IdempotencyClaim.Mismatch                          => Problems.reused(requestId)
      case IdempotencyClaim.Replay(status, contentType, body) => Idempotency.replay(status, contentType, body)
      case IdempotencyClaim.Proceed                           => runClaimed(key, action)

  /** A claimed key that fails before it is completed is released, so a retry is not answered with ABORTED. */
  private def runClaimed(key: String, action: => KeyOutcome): Response =
    guardWithAbandon(key)(action) match
      case KeyOutcome.Persisted(response) => response
      case KeyOutcome.Cache(response) =>
        guardWithAbandon(key)(complete(Some(key), response))
        response
      case KeyOutcome.Release(response) =>
        abandonKey(Some(key))
        response

  private def guardWithAbandon[A](key: String)(block: => A): A =
    try block
    catch
      case interrupted: InterruptedException =>
        val _ = Thread.interrupted()
        try abandonOnFailure(key, interrupted)
        finally Thread.currentThread().interrupt()
        throw interrupted
      case NonFatal(failure) =>
        val wasInterrupted = Thread.interrupted()
        try abandonOnFailure(key, failure)
        finally if wasInterrupted then Thread.currentThread().interrupt()
        throw failure

  private def abandonOnFailure(key: String, failure: Throwable): Unit =
    try store.abandonIdempotency(key)
    catch
      case NonFatal(cleanup) =>
        if cleanup ne failure then failure.addSuppressed(cleanup)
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

  private def extractKey(request: Request, requestId: String): Either[Response, Option[String]] =
    request.headerValues(KeyHeader) match
      case Seq() => Right(None)
      case Seq(key) if !IdPattern.isIdempotencyKey(key) =>
        Left(Problems.invalidParameter(requestId, KeyHeader, "Idempotency-Key must be a lowercase UUID."))
      case Seq(key) => Right(Some(key))
      case _ =>
        Left(Problems.invalidParameter(requestId, KeyHeader, "Idempotency-Key must not be repeated."))

  private def fingerprint(request: Request, body: Array[Byte]): RequestFingerprint =
    val digest = MessageDigest.getInstance("SHA-256").digest(body)
    RequestFingerprint(request.method.name, Route.normalizePath(request.path), request.query.getOrElse(""), digest)

  private def bufferRequest(request: Request, body: Array[Byte]): Request =
    request.content match
      case _: HttpContent.StreamContent | _: HttpContent.FileContent =>
        request.withContent(HttpContent.ByteContent(body, request.content.contentType))
      case _ => request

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
    for
      text <- Option.when(body.nonEmpty)(body).flatMap(StrictUtf8.decode)
      fields <- parseJsonObject(text)
      name <- JsonBodyReader.stringField(fields, "name").filter(_.nonEmpty)
    yield s"/v1/$name"

  private def parseJsonObject(text: String): Option[Seq[(String, JSONValue)]] =
    try
      JSON.parse(text) match
        case JSONObject(fields) => Some(fields)
        case _                  => None
    catch case _: JSONParseException => None

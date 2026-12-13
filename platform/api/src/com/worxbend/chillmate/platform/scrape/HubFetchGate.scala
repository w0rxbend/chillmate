package com.worxbend.chillmate.platform.scrape

import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.CircuitBreakerOpenException
import wvlet.uni.control.RateLimiter
import wvlet.uni.control.Retry
import wvlet.uni.control.cache.Cache
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException

import java.io.IOException
import java.util.concurrent.TimeoutException
import scala.annotation.tailrec

/** Runs one hub fetch through that hub's limiter, breaker, and retry policy. */
final class HubFetchGate(
    gates: Cache[String, HubGate],
    openGate: String => HubGate,
    retry: Retry.RetryContext,
    read: String => ReadBody,
):
  def fetch(hubId: String, metricsUrl: String): HubFetch =
    val gate = gates.get(hubId, openGate)
    if gate.limiter.tryAcquire() then pass(gate.breaker, metricsUrl) else HubFetch.Shed

  private def pass(breaker: CircuitBreaker, metricsUrl: String): HubFetch =
    try breaker.run(attempt(metricsUrl))
    catch
      case _: CircuitBreakerOpenException       => HubFetch.Open
      case expired: Retry.MaxRetryException     => failureOutcome(expired.getCause)
      case http: HttpMaxRetryException          => maxRetryOutcome(http)
      case http: HttpException                  => statusOrUnavailable(http)
      case _: IOException | _: TimeoutException => HubFetch.Unavailable

  /** Breaker outside retry: an open circuit is not retried, and one exhausted run is one failure. */
  private def attempt(metricsUrl: String): HubFetch =
    retry.run {
      read(metricsUrl) match
        case ReadBody.Text(body)   => HubFetch.Text(body)
        case ReadBody.Invalid      => HubFetch.Invalid
        case ReadBody.Status(code) => HubFetch.Status(code)
    }

  private def failureOutcome(cause: Throwable): HubFetch =
    cause match
      case http: HttpMaxRetryException => maxRetryOutcome(http)
      case http: HttpException         => statusOrUnavailable(http)
      case _                           => HubFetch.Unavailable

  // HttpMaxRetryException.fromCause synthesizes an HTTP 500 response for transport failures,
  // so the cause must be inspected before trusting the attached response status.
  @tailrec
  private def maxRetryOutcome(http: HttpMaxRetryException): HubFetch =
    http.getCause match
      case _: IOException | _: TimeoutException => HubFetch.Unavailable
      case interrupted: InterruptedException =>
        Thread.currentThread().interrupt()
        throw interrupted
      case inner: HttpException                       => statusOrUnavailable(inner)
      case inner: HttpMaxRetryException if inner ne http => maxRetryOutcome(inner)
      case _ =>
        Option(http.response).map(_.statusCode).filter(_ > 0) match
          case Some(code) => HubFetch.Status(code)
          case None       => HubFetch.Unavailable

  private def statusOrUnavailable(http: HttpException): HubFetch =
    http.statusCode.filter(_ > 0) match
      case Some(code) => HubFetch.Status(code)
      case None       => HubFetch.Unavailable

object HubFetchGate:
  // shortcut: 5 of the last 10, 2 retries, 1/s burst 1, and 64 gates are chosen defaults.
  // Upgrade them when a hub error budget exists.
  val FailuresInWindow: Int = 5
  val WindowCalls: Int = 10
  val RetryLimit: Int = 2
  val InitialBackoffMillis: Int = 100
  val MaxBackoffMillis: Int = 15000
  val PermitsPerSecond: Double = 1.0
  val BurstSize: Int = 1
  val MaxHubs: Long = 64L

  def production(read: String => ReadBody): HubFetchGate =
    val retry = RetriableHubError.policy(RetryLimit, InitialBackoffMillis, MaxBackoffMillis)
    HubFetchGate(newGates(), productionGate, retry, read)

  def newGates(): Cache[String, HubGate] = Cache.newBuilder.withMaximumSize(MaxHubs).build[String, HubGate]()

  def breakerFor(hubId: String): CircuitBreaker =
    CircuitBreaker.withFailureThreshold(FailuresInWindow, WindowCalls).withName(hubId)

  private def productionGate(hubId: String): HubGate =
    val limiter = RateLimiter.newBuilder
      .withPermitsPerSecond(PermitsPerSecond)
      .withBurstSize(BurstSize)
      .build()
    HubGate(breakerFor(hubId), limiter)

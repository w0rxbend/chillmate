package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.domain.ScrapeFailure

import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.CircuitBreakerOpenException
import wvlet.uni.control.RateLimiter
import wvlet.uni.control.Retry
import wvlet.uni.control.cache.Cache
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException

import java.io.IOException
import java.util.concurrent.TimeoutException
import scala.util.control.NonFatal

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
      case _: CircuitBreakerOpenException => HubFetch.Open
      case error @ (_: Retry.MaxRetryException | _: HttpMaxRetryException | _: HttpException | _: IOException |
          _: TimeoutException) =>
        failureOutcome(error)

  /** Breaker outside retry: an open circuit is not retried, and one exhausted run is one failure. */
  private def attempt(metricsUrl: String): HubFetch =
    try retry.run(readOnce(metricsUrl))
    catch
      case interrupted: InterruptedException =>
        rethrowInterrupted(interrupted)
      case expired: Retry.MaxRetryException =>
        ScrapeHttpError.classify(expired) match
          case ScrapeHttpError.Cause.Interrupted(interrupted) => rethrowInterrupted(interrupted)
          case _                                              => throw expired

  private def readOnce(metricsUrl: String): HubFetch =
    try
      read(metricsUrl) match
        case ReadBody.Text(body)   => HubFetch.Text(body)
        case ReadBody.Invalid      => HubFetch.Invalid
        case ReadBody.Status(code) =>
          if ScrapeFailure.isUpstreamErrorStatus(code) then HubFetch.Status(code) else HubFetch.Unavailable
    catch
      case interrupted: InterruptedException =>
        rethrowInterrupted(interrupted)
      case NonFatal(error) =>
        ScrapeHttpError.classify(error) match
          case ScrapeHttpError.Cause.Interrupted(interrupted) => rethrowInterrupted(interrupted)
          case _                                              => throw error

  private def failureOutcome(error: Throwable): HubFetch =
    ScrapeHttpError.classify(error) match
      case ScrapeHttpError.Cause.Interrupted(interrupted) =>
        rethrowInterrupted(interrupted)
      case ScrapeHttpError.Cause.Status(code, _) =>
        HubFetch.Status(code)
      case ScrapeHttpError.Cause.Transport(_) | ScrapeHttpError.Cause.Other(_) =>
        HubFetch.Unavailable

  private def rethrowInterrupted(interrupted: InterruptedException): Nothing =
    Thread.currentThread().interrupt()
    throw interrupted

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

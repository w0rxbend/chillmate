package chillmate.platform.scrape

import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.CircuitBreakerOpenException
import wvlet.uni.control.RateLimiter
import wvlet.uni.control.Retry
import wvlet.uni.control.cache.Cache

/** Per-hub token bucket and breaker. A shed does not take a connection and does not count as a failure. */
final class HubGate(val breaker: CircuitBreaker, val limiter: RateLimiter)

final class HubFetchGate(
    gates: Cache[String, HubGate],
    retry: Retry.RetryContext,
    read: String => ReadBody,
):
  // shortcut: 5 of the last 10, 2 attempts, 1/s burst 1, and 64 gates are chosen defaults, upgrade when a hub error budget exists.
  def fetch(hubId: String, metricsUrl: String): HubFetch =
    val gate = gates.get(hubId, openGate)
    if gate.limiter.tryAcquire() then pass(gate.breaker, metricsUrl) else HubFetch.Shed

  private def openGate(hubId: String): HubGate =
    val breaker = CircuitBreaker
      .withFailureThreshold(HubFetchGate.FailuresInWindow, HubFetchGate.WindowCalls)
      .withName(hubId)
    val limiter = RateLimiter.newBuilder
      .withPermitsPerSecond(HubFetchGate.PermitsPerSecond)
      .withBurstSize(HubFetchGate.BurstSize)
      .build()
    HubGate(breaker, limiter)

  private def pass(breaker: CircuitBreaker, metricsUrl: String): HubFetch =
    try breaker.run(attempt(metricsUrl))
    catch
      case _: CircuitBreakerOpenException   => HubFetch.Open
      case expired: Retry.MaxRetryException => exhausted(expired)

  /** Breaker outside retry: an open circuit is not retried, and one exhausted run is one failure. */
  private def attempt(metricsUrl: String): HubFetch =
    retry.run {
      read(metricsUrl) match
        case ReadBody.Text(body)   => HubFetch.Text(body)
        case ReadBody.Invalid      => HubFetch.Invalid
        case ReadBody.Status(code) => HubFetch.Status(code)
    }

  private def exhausted(expired: Retry.MaxRetryException): HubFetch =
    expired.getCause match
      case http: wvlet.uni.http.HttpMaxRetryException => HubFetch.Status(http.statusCode)
      case http: wvlet.uni.http.HttpException =>
        http.statusCode match
          case Some(code) => HubFetch.Status(code)
          case None       => HubFetch.Unavailable
      case _ => HubFetch.Unavailable

object HubFetchGate:
  val FailuresInWindow: Int = 5
  val WindowCalls: Int = 10
  val RetryLimit: Int = 2
  val InitialBackoffMillis: Int = 100
  val MaxBackoffMillis: Int = 15000
  val PermitsPerSecond: Double = 1.0
  val BurstSize: Int = 1
  val MaxHubs: Long = 64L

  def production(read: String => ReadBody): HubFetchGate =
    val gates = Cache.newBuilder.withMaximumSize(MaxHubs).build[String, HubGate]()
    val retry = RetriableHubError.policy(RetryLimit, InitialBackoffMillis, MaxBackoffMillis)
    HubFetchGate(gates, retry, read)

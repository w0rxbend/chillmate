package com.worxbend.chillmate.platform.scrape

import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.RateLimiter

/** Per-hub token bucket and breaker. A shed does not take a connection and does not count as a failure. */
final class HubGate(val breaker: CircuitBreaker, val limiter: RateLimiter)

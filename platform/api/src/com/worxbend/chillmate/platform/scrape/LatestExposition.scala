package com.worxbend.chillmate.platform.scrape

import wvlet.uni.control.cache.Cache

import java.util.concurrent.TimeUnit

/** Last fetched text body per hub, parsed or not. A miss is None, never a stored zero.
  * The database stays the source of truth.
  */
final class LatestExposition(cache: Cache[String, String]):
  def recall(hubId: String): Option[String] =
    cache.cleanUp()
    cache.get(hubId)

  def remember(hubId: String, body: String): Unit =
    cache.put(hubId, body)

object LatestExposition:
  // shortcut: 32 hubs and 30 seconds are chosen defaults, upgrade when a reader names a freshness budget.
  val MaxHubs: Long = 32L
  val TtlSeconds: Long = 30L

  def open: LatestExposition =
    val cache = Cache.newBuilder
      .withMaximumSize(MaxHubs)
      .withExpirationAfterWrite(TtlSeconds, TimeUnit.SECONDS)
      .build[String, String]()
    LatestExposition(cache)

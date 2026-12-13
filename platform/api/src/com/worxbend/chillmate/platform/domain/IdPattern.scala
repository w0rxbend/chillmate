package com.worxbend.chillmate.platform.domain

object IdPattern:
  val MaxPageTokenLength: Int = 2048

  private val hubRegex = "^[a-z][a-z0-9-]{2,61}[a-z0-9]$".r
  private val resourceRegex = s"^[a-z0-9]{${IdSource.ResourceIdChars}}$$".r
  private val sensorTokenRegex = s"^s[0-9a-f]{${IdSource.SensorTokenBytes * 2}}$$".r
  private val pageTokenRegex = "^[A-Za-z0-9_-]+$".r
  private val requestRegex = "^[A-Za-z0-9._-]{1,128}$".r
  private val idempotencyRegex = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$".r

  def isHub(value: String): Boolean = hubRegex.matches(value)

  def isResource(value: String): Boolean = resourceRegex.matches(value)

  def isSensorToken(value: String): Boolean = sensorTokenRegex.matches(value)

  def isSensor(value: String): Boolean = isHub(value) || isSensorToken(value)

  def isPageToken(value: String): Boolean = value.length <= MaxPageTokenLength && pageTokenRegex.matches(value)

  def isRequestId(value: String): Boolean = requestRegex.matches(value)

  def isIdempotencyKey(value: String): Boolean = idempotencyRegex.matches(value)

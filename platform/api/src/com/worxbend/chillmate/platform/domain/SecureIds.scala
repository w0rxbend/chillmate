package com.worxbend.chillmate.platform.domain

import java.security.SecureRandom
import java.util.Base64

final class SecureIds extends IdSource:
  private val random = new SecureRandom()
  private val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"

  def resourceId(): ResourceId =
    val chars = Array.fill(IdSource.ResourceIdChars)(alphabet.charAt(random.nextInt(alphabet.length)))
    ResourceId.trusted(new String(chars))

  def sensorToken(): String = IdSource.hex(randomBytes(IdSource.SensorTokenBytes))

  def pageToken(): String =
    Base64.getUrlEncoder.withoutPadding.encodeToString(randomBytes(IdSource.PageTokenBytes))

  def requestId(): String = IdSource.hex(randomBytes(IdSource.RequestIdBytes))

  private def randomBytes(count: Int): Array[Byte] =
    val bytes = new Array[Byte](count)
    random.nextBytes(bytes)
    bytes

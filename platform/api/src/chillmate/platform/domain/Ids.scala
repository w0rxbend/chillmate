package chillmate.platform.domain

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

trait IdSource:
  def resourceId(): String
  def sensorToken(): String
  def pageToken(): String
  def requestId(): String

final class SecureIds extends IdSource:
  private val random = new SecureRandom()
  private val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"

  def resourceId(): String =
    val chars = Array.fill(20)(alphabet.charAt(random.nextInt(alphabet.length)))
    new String(chars)

  def sensorToken(): String =
    val bytes = new Array[Byte](10)
    random.nextBytes(bytes)
    bytes.map(byte => f"${byte & 0xff}%02x").mkString

  def pageToken(): String =
    val bytes = new Array[Byte](32)
    random.nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)

  def requestId(): String =
    val bytes = new Array[Byte](8)
    random.nextBytes(bytes)
    bytes.map(byte => f"${byte & 0xff}%02x").mkString

final class SequenceIds extends IdSource:
  private val counter = new AtomicInteger(0)

  private def next(): Int = counter.incrementAndGet()

  def resourceId(): String =
    f"${next()}%020d"

  def sensorToken(): String =
    f"${next()}%020x"

  def pageToken(): String =
    val bytes = new Array[Byte](32)
    val value = next()
    bytes(28) = ((value >>> 24) & 0xff).toByte
    bytes(29) = ((value >>> 16) & 0xff).toByte
    bytes(30) = ((value >>> 8) & 0xff).toByte
    bytes(31) = (value & 0xff).toByte
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)

  def requestId(): String =
    f"${next()}%016x"

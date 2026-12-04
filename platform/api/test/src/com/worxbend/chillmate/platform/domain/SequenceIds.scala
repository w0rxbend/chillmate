package com.worxbend.chillmate.platform.domain

import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/** Predictable ids for tests. Each call takes the next number from one counter. */
final class SequenceIds extends IdSource:
  private val counter = new AtomicInteger(0)

  def resourceId(): ResourceId = ResourceId.trusted(f"${next()}%020d")

  def sensorToken(): String = f"${next()}%020x"

  def pageToken(): String =
    val bytes = ByteBuffer.allocate(IdSource.PageTokenBytes)
    bytes.putInt(IdSource.PageTokenBytes - Integer.BYTES, next())
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes.array())

  def requestId(): String = f"${next()}%016x"

  private def next(): Int = counter.incrementAndGet()

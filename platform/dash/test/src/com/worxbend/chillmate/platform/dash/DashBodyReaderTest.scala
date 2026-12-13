package com.worxbend.chillmate.platform.dash

import wvlet.uni.http.HttpContent
import wvlet.uni.http.Multipart
import wvlet.uni.test.UniTest

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class DashBodyReaderTest extends UniTest:
  private final class FallbackContent(
      declaredLength: Long,
      bytesValue: Option[Array[Byte]],
      stringValue: Option[String],
      onRead: () => Unit = () => ()
  ) extends HttpContent.MultipartContent(Multipart("test", Nil)):
    override def length: Long = declaredLength
    override def asString: Option[String] =
      onRead()
      stringValue
    override def asBytes: Option[Array[Byte]] =
      onRead()
      bytesValue

  test("read handles Empty and TextContent boundaries") {
    assert(DashBodyReader.read(HttpContent.Empty) == DashBodyReader.BodyRead.Empty)
    assert(DashBodyReader.read(HttpContent.text("")) == DashBodyReader.BodyRead.Empty)
    assert(DashBodyReader.read(HttpContent.text("hello")) == DashBodyReader.BodyRead.Text("hello"))

    val exactText = "a" * DashBodyReader.MaxBodyChars
    assert(DashBodyReader.read(HttpContent.text(exactText)) == DashBodyReader.BodyRead.Text(exactText))

    val overText = "a" * (DashBodyReader.MaxBodyChars + 1)
    assert(DashBodyReader.read(HttpContent.text(overText)) == DashBodyReader.BodyRead.Oversized)
  }

  test("read handles ByteContent valid, empty, cap boundaries, and malformed UTF-8") {
    assert(DashBodyReader.read(HttpContent.bytes(Array.emptyByteArray)) == DashBodyReader.BodyRead.Empty)
    assert(
      DashBodyReader.read(HttpContent.bytes("hello".getBytes(StandardCharsets.UTF_8))) ==
        DashBodyReader.BodyRead.Text("hello")
    )

    val exactBytes = new Array[Byte](DashBodyReader.MaxBodyChars)
    java.util.Arrays.fill(exactBytes, 'a'.toByte)
    assert(
      DashBodyReader.read(HttpContent.bytes(exactBytes)) ==
        DashBodyReader.BodyRead.Text("a" * DashBodyReader.MaxBodyChars)
    )

    val overCharsBytes = new Array[Byte](DashBodyReader.MaxBodyChars + 1)
    java.util.Arrays.fill(overCharsBytes, 'a'.toByte)
    assert(DashBodyReader.read(HttpContent.bytes(overCharsBytes)) == DashBodyReader.BodyRead.Oversized)

    val overBytesCap = new Array[Byte](DashBodyReader.MaxBodyBytes.toInt + 1)
    java.util.Arrays.fill(overBytesCap, 'a'.toByte)
    assert(DashBodyReader.read(HttpContent.bytes(overBytesCap)) == DashBodyReader.BodyRead.Oversized)

    assert(
      DashBodyReader.read(HttpContent.bytes(Array[Byte](0xff.toByte))) == DashBodyReader.BodyRead.MalformedUtf8
    )
  }

  test("read handles StreamContent valid, empty, exact cap, oversized declared/actual, malformed UTF-8, and null stream") {
    val validClosed = new AtomicBoolean(false)
    val validBytes = "hello stream".getBytes(StandardCharsets.UTF_8)
    val validStream = new ByteArrayInputStream(validBytes):
      override def close(): Unit =
        validClosed.set(true)
        super.close()
    assert(
      DashBodyReader.read(HttpContent.stream(validStream, validBytes.length.toLong)) ==
        DashBodyReader.BodyRead.Text("hello stream")
    )
    assert(validClosed.get())

    val emptyClosed = new AtomicBoolean(false)
    val emptyStream = new ByteArrayInputStream(Array.emptyByteArray):
      override def close(): Unit =
        emptyClosed.set(true)
        super.close()
    assert(DashBodyReader.read(HttpContent.stream(emptyStream, 0L)) == DashBodyReader.BodyRead.Empty)
    assert(emptyClosed.get())

    val exactClosed = new AtomicBoolean(false)
    val exactStr = "b" * DashBodyReader.MaxBodyChars
    val exactBytes = exactStr.getBytes(StandardCharsets.UTF_8)
    val exactStream = new ByteArrayInputStream(exactBytes):
      override def close(): Unit =
        exactClosed.set(true)
        super.close()
    assert(
      DashBodyReader.read(HttpContent.stream(exactStream, exactBytes.length.toLong)) ==
        DashBodyReader.BodyRead.Text(exactStr)
    )
    assert(exactClosed.get())

    val declaredReads = new AtomicLong(0L)
    val declaredClosed = new AtomicBoolean(false)
    val declaredStream = new InputStream:
      override def read(): Int =
        val _ = declaredReads.incrementAndGet()
        'x'
      override def close(): Unit = declaredClosed.set(true)
    assert(
      DashBodyReader.read(HttpContent.stream(declaredStream, DashBodyReader.MaxBodyBytes + 1L)) ==
        DashBodyReader.BodyRead.Oversized
    )
    assert(declaredClosed.get())
    assert(declaredReads.get() == 0L)

    val actualReads = new AtomicLong(0L)
    val actualClosed = new AtomicBoolean(false)
    val actualStream = new InputStream:
      override def read(): Int =
        val _ = actualReads.incrementAndGet()
        'y'
      override def read(buf: Array[Byte], off: Int, len: Int): Int =
        java.util.Arrays.fill(buf, off, off + len, 'y'.toByte)
        val _ = actualReads.addAndGet(len.toLong)
        len
      override def close(): Unit = actualClosed.set(true)
    assert(DashBodyReader.read(HttpContent.stream(actualStream, -1L)) == DashBodyReader.BodyRead.Oversized)
    assert(actualClosed.get())
    assert(actualReads.get() < 2L * 1024L * 1024L)

    val malformedClosed = new AtomicBoolean(false)
    val malformedStream = new ByteArrayInputStream(Array[Byte](0xe2.toByte, 0x82.toByte)):
      override def close(): Unit =
        malformedClosed.set(true)
        super.close()
    assert(DashBodyReader.read(HttpContent.stream(malformedStream, 2L)) == DashBodyReader.BodyRead.MalformedUtf8)
    assert(malformedClosed.get())

    assert(
      DashBodyReader.read(HttpContent.stream(null, DashBodyReader.MaxBodyBytes + 1L)) ==
        DashBodyReader.BodyRead.Oversized
    )
    assert(DashBodyReader.read(HttpContent.stream(null, DashBodyReader.MaxBodyBytes)) == DashBodyReader.BodyRead.Empty)
    assert(DashBodyReader.read(HttpContent.stream(null, 0L)) == DashBodyReader.BodyRead.Empty)
    assert(DashBodyReader.read(HttpContent.stream(null, -1L)) == DashBodyReader.BodyRead.Empty)
  }

  test("readFallback enforces declared byte cap, prefers asBytes, falls back to asString, and handles empty") {
    val readAttempted = new AtomicBoolean(false)
    val oversizedDeclared = new FallbackContent(
      declaredLength = DashBodyReader.MaxBodyBytes + 1L,
      bytesValue = Some("x".getBytes(StandardCharsets.UTF_8)),
      stringValue = Some("x"),
      onRead = () => readAttempted.set(true)
    )
    assert(DashBodyReader.read(oversizedDeclared) == DashBodyReader.BodyRead.Oversized)
    assert(!readAttempted.get())

    val fromBytes = new FallbackContent(
      declaredLength = 5L,
      bytesValue = Some("bytes".getBytes(StandardCharsets.UTF_8)),
      stringValue = Some("string")
    )
    assert(DashBodyReader.read(fromBytes) == DashBodyReader.BodyRead.Text("bytes"))

    val malformedBytes = new FallbackContent(
      declaredLength = 1L,
      bytesValue = Some(Array[Byte](0xff.toByte)),
      stringValue = None
    )
    assert(DashBodyReader.read(malformedBytes) == DashBodyReader.BodyRead.MalformedUtf8)

    val fromString = new FallbackContent(
      declaredLength = 6L,
      bytesValue = None,
      stringValue = Some("string")
    )
    assert(DashBodyReader.read(fromString) == DashBodyReader.BodyRead.Text("string"))

    val oversizedString = new FallbackContent(
      declaredLength = -1L,
      bytesValue = None,
      stringValue = Some("z" * (DashBodyReader.MaxBodyChars + 1))
    )
    assert(DashBodyReader.read(oversizedString) == DashBodyReader.BodyRead.Oversized)

    val emptyFallback = new FallbackContent(declaredLength = 0L, bytesValue = None, stringValue = None)
    assert(DashBodyReader.read(emptyFallback) == DashBodyReader.BodyRead.Empty)
  }

  test("closeContent closes open streams, handles null streams, swallows NonFatal errors, and ignores non-streams") {
    val closed = new AtomicBoolean(false)
    val input = new ByteArrayInputStream(Array.emptyByteArray):
      override def close(): Unit =
        closed.set(true)
        super.close()
    DashBodyReader.closeContent(HttpContent.stream(input, 0L))
    assert(closed.get())

    DashBodyReader.closeContent(HttpContent.stream(null, -1L))

    val failingClosed = new AtomicBoolean(false)
    val failingInput = new InputStream:
      override def read(): Int = -1
      override def close(): Unit =
        failingClosed.set(true)
        throw new IOException("close failure")
    DashBodyReader.closeContent(HttpContent.stream(failingInput, 0L))
    assert(failingClosed.get())

    DashBodyReader.closeContent(HttpContent.Empty)
    DashBodyReader.closeContent(HttpContent.text("ok"))
    DashBodyReader.closeContent(HttpContent.bytes(Array[Byte](1)))
  }

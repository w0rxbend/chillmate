package com.worxbend.chillmate.platform.dash

import wvlet.uni.http.HttpContent

import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import scala.annotation.tailrec
import scala.util.Using
import scala.util.control.NonFatal

private[dash] object DashBodyReader:
  val MaxBodyChars: Int = 1048576
  val MaxBodyBytes: Long = MaxBodyChars.toLong * 3L
  private val StreamBufferChars: Int = 8192

  enum BodyRead:
    case Empty
    case Text(value: String)
    case Oversized
    case MalformedUtf8

  def read(content: HttpContent): BodyRead =
    content match
      case HttpContent.Empty                 => BodyRead.Empty
      case stream: HttpContent.StreamContent => readStream(stream)
      case text: HttpContent.TextContent     => boundText(text.text)
      case bytes: HttpContent.ByteContent    => readBytes(bytes)
      case other                             => readFallback(other)

  def closeContent(content: HttpContent): Unit =
    content match
      case stream: HttpContent.StreamContent =>
        try Option(stream.openStream).foreach(_.close())
        catch case NonFatal(_) => () // Discard close errors on an already-rejected response stream.
      case _ => ()

  private def strictUtf8Decoder(): CharsetDecoder =
    StandardCharsets.UTF_8
      .newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)

  private def readStream(stream: HttpContent.StreamContent): BodyRead =
    Option(stream.openStream) match
      case None =>
        if stream.length > MaxBodyBytes then BodyRead.Oversized else BodyRead.Empty
      case Some(input) =>
        if stream.length > MaxBodyBytes then Using.resource(input)(_ => BodyRead.Oversized)
        else
          try Using.resource(new InputStreamReader(input, strictUtf8Decoder()))(readBounded)
          catch case _: CharacterCodingException => BodyRead.MalformedUtf8

  private def readBounded(reader: InputStreamReader): BodyRead =
    val buffer = new Array[Char](StreamBufferChars)
    val out = new StringBuilder

    @tailrec
    def loop(): BodyRead =
      val read = reader.read(buffer)
      if read == -1 then if out.isEmpty then BodyRead.Empty else BodyRead.Text(out.toString)
      else if out.length + read > MaxBodyChars then BodyRead.Oversized
      else
        out.appendAll(buffer, 0, read)
        loop()

    loop()

  private def readBytes(bytes: HttpContent.ByteContent): BodyRead =
    decodeBytes(bytes.bytes)

  private def readFallback(content: HttpContent): BodyRead =
    if content.length > MaxBodyBytes then BodyRead.Oversized
    else
      content.asBytes match
        case Some(raw) => decodeBytes(raw)
        case None      => content.asString.fold(BodyRead.Empty)(boundText)

  private def decodeBytes(raw: Array[Byte]): BodyRead =
    if raw.isEmpty then BodyRead.Empty
    else if raw.length.toLong > MaxBodyBytes then BodyRead.Oversized
    else
      try boundText(strictUtf8Decoder().decode(ByteBuffer.wrap(raw)).toString)
      catch case _: CharacterCodingException => BodyRead.MalformedUtf8

  private def boundText(text: String): BodyRead =
    if text.isEmpty then BodyRead.Empty
    else if text.length > MaxBodyChars then BodyRead.Oversized
    else BodyRead.Text(text)

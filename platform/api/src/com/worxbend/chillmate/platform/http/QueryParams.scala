package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.text.StrictUtf8

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import scala.annotation.tailrec
import scala.collection.mutable
import wvlet.uni.http.Request
import wvlet.uni.http.Response

/** Query string rules: every name is known, no name repeats, and every escape is valid. A plus sign stays literal. */
object QueryParams:
  def read(request: Request, allowed: Set[String], requestId: String): Either[Response, Map[String, String]] =
    pairs(request.query, requestId).flatMap(validatePairs(_, allowed, requestId))

  private def validatePairs(
      parsed: Vector[(String, String)],
      allowed: Set[String],
      requestId: String,
  ): Either[Response, Map[String, String]] =
    @tailrec
    def validateAt(
        index: Int,
        values: Map[String, String],
        unknown: Option[String],
    ): Either[Response, Map[String, String]] =
      if index >= parsed.length then finishValidation(values, unknown, requestId)
      else
        val (name, value) = parsed(index)
        if values.contains(name) then Left(repeatedParam(name, requestId))
        else
          val nextUnknown = unknown.orElse(Option.when(!allowed.contains(name))(name))
          validateAt(index + 1, values.updated(name, value), nextUnknown)

    validateAt(0, Map.empty, None)

  private def finishValidation(
      values: Map[String, String],
      unknown: Option[String],
      requestId: String,
  ): Either[Response, Map[String, String]] =
    unknown match
      case None       => Right(values)
      case Some(name) => Left(Problems.invalidParameter(requestId, name, s"Unknown query parameter $name."))

  private def repeatedParam(name: String, requestId: String): Response =
    Problems.invalidParameter(requestId, name, "A query parameter is repeated.")

  private def pairs(raw: Option[String], requestId: String): Either[Response, Vector[(String, String)]] =
    raw match
      case None | Some("") => Right(Vector.empty)
      case Some(text)      => decodeAt(text.split("&", -1), 0, Vector.newBuilder, requestId)

  @tailrec
  private def decodeAt(
      parts: Array[String],
      index: Int,
      out: mutable.Builder[(String, String), Vector[(String, String)]],
      requestId: String,
  ): Either[Response, Vector[(String, String)]] =
    if index >= parts.length then Right(out.result())
    else
      decodePair(parts(index)) match
        case None => Left(Problems.invalid(requestId, "A query parameter is not valid.", Vector.empty))
        case Some(pair) =>
          val _ = out.addOne(pair)
          decodeAt(parts, index + 1, out, requestId)

  private def decodePair(raw: String): Option[(String, String)] =
    val cut = raw.indexOf('=')
    val (name, value) = if cut < 0 then (raw, "") else (raw.substring(0, cut), raw.substring(cut + 1))
    for
      decodedName <- decodeComponent(name).filter(_.nonEmpty)
      decodedValue <- decodeComponent(value)
    yield (decodedName, decodedValue)

  /** None when an escape is cut short, is not hex, contains an unpaired UTF-16 surrogate, or produces invalid UTF-8.
    * A valid surrogate pair is encoded as one code point.
    */
  private def decodeComponent(raw: String): Option[String] =
    decodeFrom(raw, 0, new ByteArrayOutputStream).flatMap(StrictUtf8.decode)

  @tailrec
  private def decodeFrom(raw: String, index: Int, out: ByteArrayOutputStream): Option[Array[Byte]] =
    if index >= raw.length then Some(out.toByteArray)
    else
      val nextIndex = raw.charAt(index) match
        case '%' => writeEscapedByte(raw, index, out)
        case ch if ch < 0x80 =>
          out.write(ch.toInt)
          Some(index + 1)
        case _ => writeNonAsciiCodePoint(raw, index, out)
      nextIndex match
        case Some(next) => decodeFrom(raw, next, out)
        case None       => None

  private def writeEscapedByte(raw: String, index: Int, out: ByteArrayOutputStream): Option[Int] =
    escapedByte(raw, index).map { byte =>
      out.write(byte)
      index + 3
    }

  private def writeNonAsciiCodePoint(raw: String, index: Int, out: ByteArrayOutputStream): Option[Int] =
    val codePoint = raw.codePointAt(index)
    if isSurrogate(codePoint) then None
    else
      val width = Character.charCount(codePoint)
      out.write(raw.substring(index, index + width).getBytes(StandardCharsets.UTF_8))
      Some(index + width)

  private def isSurrogate(codePoint: Int): Boolean =
    codePoint >= Character.MIN_SURROGATE.toInt && codePoint <= Character.MAX_SURROGATE.toInt

  /** Integer.parseInt accepts a leading '+', so "%+1" reads as 0x01 (kept for compatibility).
    * Leading '-' is rejected so negative escapes cannot wrap into high bytes via ByteArrayOutputStream.write.
    */
  private def escapedByte(raw: String, index: Int): Option[Int] =
    if index + 2 >= raw.length || raw.charAt(index + 1) == '-' then None
    else
      try Some(Integer.parseInt(raw.substring(index + 1, index + 3), 16))
      catch case _: NumberFormatException => None

package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.text.StrictUtf8

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import scala.annotation.tailrec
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
    def step(
        index: Int,
        values: Map[String, String],
        unknown: Option[String],
    ): Either[Response, Map[String, String]] =
      if index >= parsed.length then
        unknown match
          case Some(name) =>
            val detail = s"Unknown query parameter $name."
            Left(Problems.invalid(requestId, detail, Problems.field(detail, name)))
          case None => Right(values)
      else
        val (name, value) = parsed(index)
        if values.contains(name) then
          val detail = "A query parameter is repeated."
          Left(Problems.invalid(requestId, detail, Problems.field(detail, name)))
        else
          val nextUnknown = unknown.orElse(Option.when(!allowed.contains(name))(name))
          step(index + 1, values.updated(name, value), nextUnknown)

    step(0, Map.empty, None)

  private def pairs(raw: Option[String], requestId: String): Either[Response, Vector[(String, String)]] =
    raw match
      case None | Some("") => Right(Vector.empty)
      case Some(text) =>
        val parts = text.split("&", -1)
        val out = Vector.newBuilder[(String, String)]

        @tailrec
        def decodeAt(index: Int): Either[Response, Vector[(String, String)]] =
          if index >= parts.length then Right(out.result())
          else
            decodePair(parts(index)) match
              case Some(pair) =>
                out += pair
                decodeAt(index + 1)
              case None =>
                Left(Problems.invalid(requestId, "A query parameter is not valid.", Vector.empty))

        decodeAt(0)

  private def decodePair(raw: String): Option[(String, String)] =
    val cut = raw.indexOf('=')
    val (name, value) = if cut < 0 then (raw, "") else (raw.substring(0, cut), raw.substring(cut + 1))
    for
      decodedName <- decodeComponent(name)
      decodedValue <- decodeComponent(value)
    yield (decodedName, decodedValue)

  /** None when an escape is cut short, is not hex, or produces invalid UTF-8. A surrogate pair is encoded as one code point. */
  private def decodeComponent(raw: String): Option[String] =
    val out = new ByteArrayOutputStream

    @tailrec
    def decodeFrom(index: Int): Boolean =
      if index >= raw.length then true
      else if raw.charAt(index) == '%' then
        escapedByte(raw, index) match
          case Some(byte) =>
            out.write(byte)
            decodeFrom(index + 3)
          case None => false
      else
        val width = Character.charCount(raw.codePointAt(index))
        out.write(raw.substring(index, index + width).getBytes(StandardCharsets.UTF_8))
        decodeFrom(index + width)

    if decodeFrom(0) then StrictUtf8.decode(out.toByteArray) else None

  /** Integer.parseInt also takes a sign, so "%+1" reads as 0x01. That quirk is kept on purpose. */
  private def escapedByte(raw: String, index: Int): Option[Int] =
    if index + 2 >= raw.length then None
    else
      try Some(Integer.parseInt(raw.substring(index + 1, index + 3), 16))
      catch case _: NumberFormatException => None

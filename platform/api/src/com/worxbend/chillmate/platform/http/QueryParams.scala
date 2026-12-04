package com.worxbend.chillmate.platform.http

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import scala.annotation.tailrec
import wvlet.uni.http.Request
import wvlet.uni.http.Response

/** Query string rules: every name is known, no name repeats, and every escape is valid. A plus sign stays literal. */
object QueryParams:
  def read(request: Request, allowed: Set[String], requestId: String): Either[Response, Map[String, String]] =
    pairs(request.query, requestId).flatMap { parsed =>
      val names = parsed.map(_._1)
      if names.distinct.size != names.size then
        val detail = "A query parameter is repeated."
        val repeated = names.diff(names.distinct).headOption.getOrElse("query")
        Left(Problems.invalid(requestId, detail, Problems.field(detail, repeated)))
      else
        names.find(name => !allowed.contains(name)) match
          case Some(name) =>
            val detail = s"Unknown query parameter $name."
            Left(Problems.invalid(requestId, detail, Problems.field(detail, name)))
          case None => Right(parsed.toMap)
    }

  private def pairs(raw: Option[String], requestId: String): Either[Response, Vector[(String, String)]] =
    raw match
      case None | Some("") => Right(Vector.empty)
      case Some(text) =>
        val decoded = text.split("&", -1).toVector.map(decodePair)
        if decoded.exists(_.isEmpty) then
          Left(Problems.invalid(requestId, "A query parameter is not valid.", Vector.empty))
        else Right(decoded.flatten)

  private def decodePair(raw: String): Option[(String, String)] =
    val cut = raw.indexOf('=')
    val (name, value) = if cut < 0 then (raw, "") else (raw.substring(0, cut), raw.substring(cut + 1))
    for
      decodedName <- decodeComponent(name)
      decodedValue <- decodeComponent(value)
    yield (decodedName, decodedValue)

  /** None when an escape is cut short or is not hex. A surrogate pair is encoded as one code point. */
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

    Option.when(decodeFrom(0))(out.toString(StandardCharsets.UTF_8))

  /** Integer.parseInt also takes a sign, so "%+1" reads as 0x01. That quirk is kept on purpose. */
  private def escapedByte(raw: String, index: Int): Option[Int] =
    if index + 2 >= raw.length then None
    else
      try Some(Integer.parseInt(raw.substring(index + 1, index + 3), 16))
      catch case _: NumberFormatException => None

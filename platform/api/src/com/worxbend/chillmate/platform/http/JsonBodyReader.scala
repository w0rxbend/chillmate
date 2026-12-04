package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.text.StrictUtf8

import wvlet.uni.http.ContentType
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSON.JSONString
import wvlet.uni.json.JSON.JSONValue
import wvlet.uni.json.JSONParseException

/** Request body rules: a small UTF-8 JSON object sent as application/json. */
object JsonBodyReader:
  val MaxRequestBodyBytes: Int = 4096

  def jsonObject(request: Request, requestId: String): Either[Response, Seq[(String, JSONValue)]] =
    val bytes = request.content.toContentBytes
    if bytes.length > MaxRequestBodyBytes then Left(Problems.payload(requestId))
    else if !isJsonContent(request) then Left(Problems.media(requestId))
    else
      StrictUtf8.decode(bytes) match
        case None       => Left(invalidBody(requestId, "The request body must be valid UTF-8."))
        case Some(text) => parseObject(text, requestId)

  /** An empty body counts as {}. */
  def jsonObjectOrEmpty(request: Request, requestId: String): Either[Response, Seq[(String, JSONValue)]] =
    if request.content.toContentBytes.isEmpty then Right(Seq.empty) else jsonObject(request, requestId)

  def rejectUnknown(fields: Seq[(String, JSONValue)], allowed: Set[String], requestId: String): Either[Response, Unit] =
    fields.map(_._1).find(name => !allowed.contains(name)) match
      case Some(name) =>
        val detail = "Unknown field."
        Left(Problems.invalid(requestId, detail, Problems.pointer(detail, s"#/$name")))
      case None => Right(())

  def stringField(fields: Seq[(String, JSONValue)], name: String): Option[String] =
    fields.collectFirst { case (key, JSONString(value)) if key == name => value }

  private def parseObject(text: String, requestId: String): Either[Response, Seq[(String, JSONValue)]] =
    try
      JSON.parse(text) match
        case JSONObject(fields) => Right(fields)
        case _                  => Left(invalidBody(requestId, "The request body must be a JSON object."))
    catch case _: JSONParseException => Left(invalidBody(requestId, "The request body is not valid JSON."))

  private def invalidBody(requestId: String, detail: String): Response =
    Problems.invalid(requestId, detail, Vector.empty)

  private def isJsonContent(request: Request): Boolean =
    request.header("Content-Type").orElse(request.contentType.map(ContentType.value)) match
      case None => false
      case Some(header) =>
        val parts = header.split(";").map(_.trim.toLowerCase).toVector
        parts.headOption.contains("application/json") &&
        (parts.length == 1 || (parts.length == 2 && parts(1) == "charset=utf-8"))

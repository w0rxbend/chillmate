package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.text.StrictUtf8

import java.util.ArrayDeque
import java.util.Locale
import scala.util.Using
import wvlet.uni.http.HttpContent
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.json.JSON.JSONArray
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSON.JSONString
import wvlet.uni.json.JSON.JSONValue
import wvlet.uni.json.JSONParseException

/** Request body rules: a small UTF-8 JSON object sent as application/json. */
object JsonBodyReader:
  val MaxRequestBodyBytes: Int = 4096

  private[http] enum FieldValue:
    case Missing
    case Invalid
    case Text(value: String)

  def jsonObject(request: Request, requestId: String): Either[Response, Seq[(String, JSONValue)]] =
    readBoundedBytes(request, requestId).flatMap(decodeJsonObject(request, _, requestId))

  /** An empty body counts as {} when Content-Type is omitted or valid JSON. */
  def jsonObjectOrEmpty(request: Request, requestId: String): Either[Response, Seq[(String, JSONValue)]] =
    readBoundedBytes(request, requestId).flatMap { bytes =>
      if bytes.isEmpty then
        if hasNoContentType(request) || isJsonContent(request) then Right(Seq.empty)
        else Left(Problems.media(requestId))
      else decodeJsonObject(request, bytes, requestId)
    }

  /** Reads at most MaxRequestBodyBytes from `request.content`, closing any StreamContent even on overflow. */
  private[http] def readBoundedBytes(request: Request, requestId: String): Either[Response, Array[Byte]] =
    request.content match
      case stream: HttpContent.StreamContent => readStreamBounded(stream, requestId)
      case content =>
        if content.length > MaxRequestBodyBytes then Left(Problems.payload(requestId))
        else
          val bytes = content.toContentBytes
          if bytes.length > MaxRequestBodyBytes then Left(Problems.payload(requestId))
          else Right(bytes)

  def rejectUnknown(fields: Seq[(String, JSONValue)], allowed: Set[String], requestId: String): Either[Response, Unit] =
    fields.collectFirst { case (name, _) if !allowed.contains(name) => name } match
      case Some(name) => Left(Problems.invalidPointer(requestId, jsonPointer(name), "Unknown field."))
      case None       => Right(())

  def stringField(fields: Seq[(String, JSONValue)], name: String): Option[String] =
    fields.collectFirst { case (key, JSONString(value)) if key == name => value }

  private[http] def stringFieldValue(fields: Seq[(String, JSONValue)], name: String): FieldValue =
    fields.collectFirst { case (key, value) if key == name => value } match
      case None                    => FieldValue.Missing
      case Some(JSONString(value)) => FieldValue.Text(value)
      case Some(_)                 => FieldValue.Invalid

  private def readStreamBounded(stream: HttpContent.StreamContent, requestId: String): Either[Response, Array[Byte]] =
    Option(stream.openStream) match
      case None if stream.length > MaxRequestBodyBytes => Left(Problems.payload(requestId))
      case None                                        => Right(Array.emptyByteArray)
      case Some(open) =>
        Using.resource(open) { input =>
          if stream.length > MaxRequestBodyBytes then Left(Problems.payload(requestId))
          else
            val bytes = input.readNBytes(MaxRequestBodyBytes + 1)
            if bytes.length > MaxRequestBodyBytes then Left(Problems.payload(requestId))
            else Right(bytes)
        }

  private def decodeJsonObject(
      request: Request,
      bytes: Array[Byte],
      requestId: String,
  ): Either[Response, Seq[(String, JSONValue)]] =
    if !isJsonContent(request) then Left(Problems.media(requestId))
    else
      StrictUtf8.decode(bytes) match
        case None       => Left(invalidBody(requestId, "The request body must be valid UTF-8."))
        case Some(text) => parseObject(text, requestId)

  private def parseObject(text: String, requestId: String): Either[Response, Seq[(String, JSONValue)]] =
    try
      JSON.parse(text) match
        case JSONObject(fields) => validateObjectFields(fields, requestId)
        case _                  => Left(invalidBody(requestId, "The request body must be a JSON object."))
    catch case _: JSONParseException => Left(invalidBody(requestId, "The request body is not valid JSON."))

  private def validateObjectFields(
      fields: Seq[(String, JSONValue)],
      requestId: String,
  ): Either[Response, Seq[(String, JSONValue)]] =
    firstDuplicateKey(fields) match
      case Some(name) => Left(Problems.invalidPointer(requestId, jsonPointer(name), "Duplicate field."))
      case None if fields.exists { case (_, value) => hasDuplicateKeys(value) } =>
        Left(invalidBody(requestId, "The request body must not contain duplicate keys."))
      case None => Right(fields)

  private def firstDuplicateKey(fields: Seq[(String, JSONValue)]): Option[String] =
    val seen = scala.collection.mutable.HashSet.empty[String]
    fields.collectFirst { case (key, _) if !seen.add(key) => key }

  private def hasDuplicateKeys(root: JSONValue): Boolean =
    val pending = new ArrayDeque[JSONValue]()
    pending.addLast(root)
    var duplicate = false
    while !duplicate && !pending.isEmpty do
      pending.removeLast() match
        case JSONObject(fields) =>
          val seen = scala.collection.mutable.HashSet.empty[String]
          val iter = fields.iterator
          while !duplicate && iter.hasNext do
            val (key, child) = iter.next()
            if !seen.add(key) then duplicate = true
            else enqueueContainer(pending, child)
        case JSONArray(values) =>
          values.foreach(enqueueContainer(pending, _))
        case _ => ()
    duplicate

  private def enqueueContainer(pending: ArrayDeque[JSONValue], value: JSONValue): Unit =
    value match
      case _: JSONObject | _: JSONArray => pending.addLast(value)
      case _                            => ()

  private def jsonPointer(field: String): String =
    val escaped = field.replace("~", "~0").replace("/", "~1")
    s"#/$escaped"

  private def invalidBody(requestId: String, detail: String): Response =
    Problems.invalid(requestId, detail, Vector.empty)

  private def hasNoContentType(request: Request): Boolean =
    request.headerValues(ContentTypes.Header).isEmpty && request.contentType.isEmpty

  private def isJsonContent(request: Request): Boolean =
    ContentTypes.of(request).exists { value =>
      value.split(";", -1).toSeq.map(_.trim.toLowerCase(Locale.ROOT)) match
        case Seq("application/json")                    => true
        case Seq("application/json", "charset=utf-8") => true
        case _                                        => false
    }

package com.worxbend.chillmate.platform.android.core

/** A parsed JSON document (RFC 8259). Objects keep their keys in order. */
enum Json:
  case Obj(fields: Vector[(String, Json)])
  case Arr(items: Vector[Json])
  case Str(value: String)
  case Num(value: Double)
  case Bool(value: Boolean)
  case Null

  /** The value of key when this is an object. */
  def field(key: String): Option[Json] =
    this match
      case Obj(fields) => fields.collectFirst { case (name, value) if name == key => value }
      case _           => None

object Json:
  /** Deeper nesting is refused, so a hostile body cannot overflow the stack. */
  val MaxDepth: Int = 64

  /** The document, or where and why it stopped. A repeated key in one object is an error. */
  def parse(text: String): Either[String, Json] =
    if text == null then Left("no text")
    else
      try Right(JsonReader(text).document())
      catch case error: JsonError => Left(error.getMessage)

private final class JsonError(message: String) extends RuntimeException(message, null, false, false)

/** Exception to the no-var rule: a cursor over one string, used by one parse call. */
private final class JsonReader(text: String):
  private var at: Int = 0

  def document(): Json =
    skipSpace()
    val value = readValue(0)
    skipSpace()
    if at != text.length then fail("trailing text")
    value

  /** depth is how many objects and arrays enclose this value. */
  private def readValue(depth: Int): Json =
    if at >= text.length then fail("unexpected end")
    text.charAt(at) match
      case '{'                                         => readObject(depth + 1)
      case '['                                         => readArray(depth + 1)
      case '"'                                         => Json.Str(readString())
      case 't'                                         => literal("true", Json.Bool(true))
      case 'f'                                         => literal("false", Json.Bool(false))
      case 'n'                                         => literal("null", Json.Null)
      case ch if ch == '-' || (ch >= '0' && ch <= '9') => Json.Num(readNumber())
      case _                                           => fail("unexpected character")

  private def readObject(depth: Int): Json =
    if depth > Json.MaxDepth then fail("nested too deep")
    at += 1
    skipSpace()
    if peek('}') then
      at += 1
      Json.Obj(Vector.empty)
    else
      val fields = Vector.newBuilder[(String, Json)]
      val seen = scala.collection.mutable.HashSet.empty[String]
      var more = true
      while more do
        skipSpace()
        if !peek('"') then fail("expected a key")
        val key = readString()
        if !seen.add(key) then fail("repeated key")
        skipSpace()
        expect(':')
        skipSpace()
        fields += key -> readValue(depth)
        skipSpace()
        if peek(',') then at += 1
        else
          expect('}')
          more = false
      Json.Obj(fields.result())

  private def readArray(depth: Int): Json =
    if depth > Json.MaxDepth then fail("nested too deep")
    at += 1
    skipSpace()
    if peek(']') then
      at += 1
      Json.Arr(Vector.empty)
    else
      val items = Vector.newBuilder[Json]
      var more = true
      while more do
        skipSpace()
        items += readValue(depth)
        skipSpace()
        if peek(',') then at += 1
        else
          expect(']')
          more = false
      Json.Arr(items.result())

  private def readString(): String =
    at += 1
    val out = java.lang.StringBuilder()
    var open = true
    while open do
      if at >= text.length then fail("unterminated string")
      val ch = text.charAt(at)
      at += 1
      if ch == '"' then open = false
      else if ch == '\\' then
        val _ = out.append(readEscape())
      else if ch < ' ' then fail("control character in string")
      else
        val _ = out.append(ch)
    out.toString

  private def readEscape(): Char =
    if at >= text.length then fail("unterminated escape")
    val ch = text.charAt(at)
    at += 1
    ch match
      case '"'  => '"'
      case '\\' => '\\'
      case '/'  => '/'
      case 'b'  => '\b'
      case 'f'  => '\f'
      case 'n'  => '\n'
      case 'r'  => '\r'
      case 't'  => '\t'
      case 'u'  => readHex()
      case _    => fail("bad escape")

  private def readHex(): Char =
    if at + 4 > text.length then fail("short unicode escape")
    var code = 0
    var index = 0
    while index < 4 do
      val digit = Character.digit(text.charAt(at + index), 16)
      if digit < 0 then fail("bad unicode escape")
      code = code * 16 + digit
      index += 1
    at += 4
    code.toChar

  private def readNumber(): Double =
    val start = at
    if peek('-') then at += 1
    if peek('0') then at += 1
    else digits("number")
    if peek('.') then
      at += 1
      digits("fraction")
    if peek('e') || peek('E') then
      at += 1
      if peek('+') || peek('-') then at += 1
      digits("exponent")
    java.lang.Double.parseDouble(text.substring(start, at))

  /** One or more ASCII digits. */
  private def digits(what: String): Unit =
    val start = at
    while at < text.length && text.charAt(at) >= '0' && text.charAt(at) <= '9' do at += 1
    if at == start then fail(s"expected digits in $what")

  private def literal(word: String, value: Json): Json =
    if text.startsWith(word, at) then
      at += word.length
      value
    else fail("unexpected word")

  private def skipSpace(): Unit =
    while at < text.length && isSpace(text.charAt(at)) do at += 1

  private def isSpace(ch: Char): Boolean = ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r'

  private def peek(ch: Char): Boolean = at < text.length && text.charAt(at) == ch

  private def expect(ch: Char): Unit =
    if peek(ch) then at += 1 else fail(s"expected '$ch'")

  private def fail(why: String): Nothing = throw JsonError(s"$why at $at")

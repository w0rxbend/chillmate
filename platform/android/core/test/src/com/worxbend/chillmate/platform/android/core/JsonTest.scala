package com.worxbend.chillmate.platform.android.core

import wvlet.uni.test.UniTest

class JsonTest extends UniTest:
  test("literals, numbers, strings, arrays, and objects parse") {
    assert(Json.parse("true") == Right(Json.Bool(true)))
    assert(Json.parse(" false ") == Right(Json.Bool(false)))
    assert(Json.parse("null") == Right(Json.Null))
    assert(Json.parse("-12.5e1") == Right(Json.Num(-125d)))
    assert(Json.parse("0") == Right(Json.Num(0d)))
    assert(Json.parse("\"a\"") == Right(Json.Str("a")))
    assert(Json.parse("[1, [2], {}]") == Right(Json.Arr(Vector(Json.Num(1), Json.Arr(Vector(Json.Num(2))), Json.Obj(Vector.empty)))))
    assert(Json.parse("{\"a\": 1, \"b\": [] }") == Right(Json.Obj(Vector("a" -> Json.Num(1), "b" -> Json.Arr(Vector.empty)))))
  }

  test("escapes decode, including unicode and surrogate pairs") {
    assert(Json.parse("\"\\\" \\\\ \\/ \\b \\f \\n \\r \\t\"") == Right(Json.Str("\" \\ / \b \f \n \r \t")))
    assert(Json.parse("\"\\u00b0C\"") == Right(Json.Str("°C")))
    assert(Json.parse("\"\\ud83d\\ude00\"") == Right(Json.Str("\ud83d\ude00")))
    assert(Json.parse("\"°C\"") == Right(Json.Str("°C")))
  }

  test("numbers outside the JSON grammar are rejected") {
    Vector("01", "1.", ".5", "-", "1e", "+1", "1e+", "--1", "0x10", "NaN", "Infinity").foreach { text =>
      assert(Json.parse(text).isLeft)
    }
  }

  test("a huge exponent parses to infinity, which callers reject as not finite") {
    assert(Json.parse("1e999") == Right(Json.Num(Double.PositiveInfinity)))
  }

  test("malformed documents are rejected") {
    Vector(
      "",
      " ",
      "{",
      "[1,]",
      "{\"a\":1,}",
      "{a:1}",
      "{\"a\" 1}",
      "\"open",
      "\"bad \\x escape\"",
      "\"short \\u12\"",
      "\"bad \\u12g4\"",
      "\"tab\there\"",
      "tru",
      "nul",
      "[1] 2",
      "{} {}",
    ).foreach { text =>
      assert(Json.parse(text).isLeft)
    }
    assert(Json.parse(null).isLeft)
  }

  test("a repeated key in one object rejects the document") {
    assert(Json.parse("{\"a\":1,\"a\":2}").isLeft)
    assert(Json.parse("[{\"a\":1},{\"a\":2}]").isRight)
  }

  test("nesting deeper than MaxDepth is rejected, MaxDepth itself is fine") {
    val ok = "[" * Json.MaxDepth + "]" * Json.MaxDepth
    val deep = "[" * (Json.MaxDepth + 1) + "]" * (Json.MaxDepth + 1)
    assert(Json.parse(ok).isRight)
    assert(Json.parse(deep).isLeft)
  }

  test("field finds a key on objects only") {
    val parsed = Json.parse("{\"a\":1,\"b\":\"x\"}").toOption.get
    assert(parsed.field("b") == Some(Json.Str("x")))
    assert(parsed.field("c") == None)
    assert(Json.Arr(Vector.empty).field("a") == None)
  }

  test("a large document with many rows parses") {
    val rows = (1 to 5000).map(i => s"""{"metric":"m","value":$i.5,"observed_at":"t"}""").mkString(",")
    val parsed = Json.parse(s"""{"samples":[$rows]}""")
    assert(parsed.toOption.flatMap(_.field("samples")).collect { case Json.Arr(items) => items.length } == Some(5000))
  }

package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.QuietFetcher
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class QueryParamsTest extends UniTest:
  private val RequestId = "query-test"
  private val InvalidParam =
    ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "A query parameter is not valid.")

  test("an unescaped character outside the BMP decodes to itself") {
    assert(read("metric=😀") == Right(Map("metric" -> "😀")))
  }

  test("a non-hex escape is not valid") {
    val body = expectInvalid(read("metric=%G1"), InvalidParam)
    assert(body.get("errors").isEmpty)
  }

  test("a cut short escape is not valid") {
    val body = expectInvalid(read("metric=%4"), InvalidParam)
    assert(body.get("errors").isEmpty)
  }

  test("a signed escape is read by Integer.parseInt rules") {
    assert(read("metric=%+1") == Right(Map("metric" -> "\u0001")))
  }

  test("negative percent escapes are rejected as invalid arguments") {
    Vector("metric=%-0", "metric=%-1", "metric=%-f%80%80%80", "metric=%-c%80", "%-0=1").foreach { query =>
      val body = expectInvalid(read(query), InvalidParam)
      assert(body.get("errors").isEmpty)
    }
  }

  test("unpaired UTF-16 surrogates are rejected while valid surrogate pairs still decode") {
    Vector(
      "metric=\uD800",
      "metric=\uDC00",
      "metric=\uDFFF",
      "metric=a\uD800b",
      "metric=\uD800\uD800",
      "metric=\uDC00\uD800",
      "\uD800=1",
    ).foreach { query =>
      val body = expectInvalid(read(query), InvalidParam)
      assert(body.get("errors").isEmpty)
    }
    assert(read("metric=\uD7FF\uE000") == Right(Map("metric" -> "\uD7FF\uE000")))
    assert(read("metric=\uD83D\uDE00") == Right(Map("metric" -> "😀")))
    assert(read("metric=a\uD83D\uDE00b") == Right(Map("metric" -> "a😀b")))
  }

  test("ASCII and non-ASCII boundary characters and lone percent decode with exact rules") {
    assert(read("metric=\u007F\u0080") == Right(Map("metric" -> "\u007F\u0080")))
    val body = expectInvalid(read("metric=%"), InvalidParam)
    assert(body.get("errors").isEmpty)
  }

  test("a plus sign stays literal") {
    assert(read("metric=a+b") == Right(Map("metric" -> "a+b")))
  }

  test("an escaped UTF-8 sequence decodes to one character") {
    assert(read("metric=%C3%A9") == Right(Map("metric" -> "é")))
  }

  test("empty query and valueless parameter decode cleanly") {
    assert(QueryParams.read(Request.get("http://127.0.0.1/v1/hubs"), Set("metric"), RequestId) == Right(Map.empty))
    assert(read("") == Right(Map.empty))
    assert(read("metric") == Right(Map("metric" -> "")))
  }

  test("empty parameter names are rejected without emitting empty FieldError parameter values") {
    Vector("=1", "&metric=1", "metric=1&", "&", "=", "metric=1&&metric=2").foreach { query =>
      val body = expectInvalid(read(query), InvalidParam)
      assert(body.get("errors").isEmpty)
    }

    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    Vector("=1", "&page_size=1", "page_size=1&").foreach { query =>
      val body = ApiFixture.expectProblem(server.route(Request.get(s"http://127.0.0.1/v1/hubs?$query")), InvalidParam)
      assert(body.get("errors").isEmpty)
    }
  }

  test("mixed ASCII fast path, percent escapes, and multi-byte UTF-8 decode accurately") {
    assert(read("metric=abc+1%20%C3%A9😀") == Right(Map("metric" -> "abc+1 é😀")))
  }

  test("invalid UTF-8 escape bytes are rejected in parameter values and names") {
    Vector("metric=%FF", "metric=%C3", "metric=%C0%AF", "%FF=1").foreach { query =>
      val body = expectInvalid(read(query), InvalidParam)
      assert(body.get("errors").isEmpty)
    }
  }

  test("repeated parameter reports the repeated parameter name even after an unknown parameter") {
    val body = expectInvalid(
      read("other=1&metric=a&metric=b"),
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "A query parameter is repeated."),
    )
    val err = ApiFixture.firstFieldError(body)
    assert(ApiFixture.stringField(err, "parameter") == "metric")
    assert(ApiFixture.stringField(err, "code") == "INVALID_ARGUMENT")
  }

  test("unknown parameter reports the first unknown parameter name") {
    val body = expectInvalid(
      read("metric=a&extra=1&second=2"),
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "Unknown query parameter extra."),
    )
    val err = ApiFixture.firstFieldError(body)
    assert(ApiFixture.stringField(err, "parameter") == "extra")
    assert(ApiFixture.stringField(err, "code") == "INVALID_ARGUMENT")
  }

  test("PlatformServer stamps Cache-Control: no-store on repeated, unknown, and invalid-UTF-8 query errors") {
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())

    val repeated = server.route(Request.get("http://127.0.0.1/v1/hubs?page_size=1&page_size=2"))
    val repeatedBody = ApiFixture.expectProblem(
      repeated,
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "A query parameter is repeated."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(repeatedBody), "parameter") == "page_size")

    val unknown = server.route(Request.get("http://127.0.0.1/v1/hubs?bogus=1"))
    val unknownBody = ApiFixture.expectProblem(
      unknown,
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "Unknown query parameter bogus."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(unknownBody), "parameter") == "bogus")

    val badUtf8 = server.route(Request.get("http://127.0.0.1/v1/hubs?page_token=%C0%AF"))
    ApiFixture.expectProblem(badUtf8, InvalidParam)
  }

  private def read(query: String): Either[Response, Map[String, String]] =
    QueryParams.read(Request.get(s"http://127.0.0.1/v1/hubs?$query"), Set("metric"), RequestId)

  private def expectInvalid(result: Either[Response, Map[String, String]], shape: ProblemShape): JSON.JSONObject =
    val response = result.left.toOption.getOrElse(fail(s"Expected problem ${shape.detail}."))
    ApiFixture.expectProblem(response, shape, requireNoStore = false)

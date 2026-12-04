package com.worxbend.chillmate.platform.http

import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.test.UniTest

class QueryParamsTest extends UniTest:
  private val RequestId = "query-test"

  test("an unescaped character outside the BMP decodes to itself") {
    assert(read("metric=😀") == Right(Map("metric" -> "😀")))
  }

  test("a non-hex escape is not valid") {
    assert(problemDetail(read("metric=%G1")) == Some("A query parameter is not valid."))
  }

  test("a cut short escape is not valid") {
    assert(problemDetail(read("metric=%4")) == Some("A query parameter is not valid."))
  }

  test("a signed escape is read by Integer.parseInt rules") {
    assert(read("metric=%+1") == Right(Map("metric" -> "\u0001")))
  }

  test("a plus sign stays literal") {
    assert(read("metric=a+b") == Right(Map("metric" -> "a+b")))
  }

  test("an escaped UTF-8 sequence decodes to one character") {
    assert(read("metric=%C3%A9") == Right(Map("metric" -> "é")))
  }

  private def read(query: String): Either[Response, Map[String, String]] =
    QueryParams.read(Request.get(s"http://127.0.0.1/v1/hubs?$query"), Set("metric"), RequestId)

  private def problemDetail(result: Either[Response, Map[String, String]]): Option[String] =
    result.left.toOption.flatMap(_.contentAsString).flatMap { body =>
      "\"detail\":\"([^\"]*)\"".r.findFirstMatchIn(body).map(_.group(1))
    }

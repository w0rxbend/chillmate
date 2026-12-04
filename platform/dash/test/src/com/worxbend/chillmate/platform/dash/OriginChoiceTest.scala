package com.worxbend.chillmate.platform.dash

import wvlet.uni.test.UniTest

class OriginChoiceTest extends UniTest:
  test("no argument picks the default origin") {
    assert(OriginChoice.pick(Array.empty) == OriginChoice.DefaultOrigin)
  }

  test("given arguments are kept") {
    assert(OriginChoice.withDefault(Array("http://10.0.0.2:8080")).toVector == Vector("http://10.0.0.2:8080"))
  }

  test("a trailing slash is dropped") {
    assert(OriginChoice.parse("http://10.0.0.2:8080/").map(_.value) == Right("http://10.0.0.2:8080"))
  }

  test("an origin with user info is refused") {
    assert(OriginChoice.parse("http://user:secret@127.0.0.1:8080") == Left(DashFailure.BadOrigin))
  }

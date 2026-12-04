package com.worxbend.chillmate.platform.panel

import utest.*

object PagedTest extends TestSuite:
  private val loaded: Paged[String] = Paged(Vector("a"), Some("t1"), Phase.Ready)

  val tests: Tests = Tests {
    test("the first page replaces the rows") {
      assert(loaded.received(PageStep.First, Vector("b"), None) == Paged(Vector("b"), None, Phase.Ready))
    }
    test("a later page appends to the rows") {
      val next = loaded.received(PageStep.After("t1"), Vector("b"), Some("t2"))
      assert(next == Paged(Vector("a", "b"), Some("t2"), Phase.Ready))
    }
    test("a failure keeps the rows and records the status") {
      assert(loaded.failed(Some(503)) == Paged(Vector("a"), Some("t1"), Phase.Failed(Some(503))))
    }
    test("the next page is offered only while the list is ready") {
      assert(loaded.nextStep == Some(PageStep.After("t1")))
      assert(loaded.begin.nextStep.isEmpty)
    }
    test("clearing keeps the phase") {
      assert(loaded.begin.cleared == Paged(Vector.empty, None, Phase.Loading))
    }
  }

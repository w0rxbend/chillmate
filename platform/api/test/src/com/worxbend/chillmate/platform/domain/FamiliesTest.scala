package com.worxbend.chillmate.platform.domain

import wvlet.uni.test.UniTest

class FamiliesTest extends UniTest:
  test("known metrics rank by Families.order") {
    Families.order.zipWithIndex.foreach { (metric, expectedRank) =>
      assert(Families.rank(metric) == expectedRank)
    }
  }

  test("unknown metrics rank after all known metrics") {
    assert(Families.rank("mijia_unknown_metric") == Families.order.length)

    val unsorted = Vector("mijia_unknown_metric", "mijia_reading_age_seconds", "mijia_temperature_celsius")
    val sorted = unsorted.sortBy(Families.rank)
    assert(sorted == Vector("mijia_temperature_celsius", "mijia_reading_age_seconds", "mijia_unknown_metric"))
  }

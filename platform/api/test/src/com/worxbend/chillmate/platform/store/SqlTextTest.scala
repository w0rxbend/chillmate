package com.worxbend.chillmate.platform.store

import wvlet.uni.test.UniTest

class SqlTextTest extends UniTest:
  test("sample paging compares the full sort key and inserts use placeholders") {
    assert(SqlText.listSamples.contains("(observed_at, metric, sample_id) > (?, ?, ?)"))
    assert(!SqlText.listSamples.contains("time > ?"))
    assert(SqlText.insertHub.contains("?"))
    assert(SqlText.insertScrape.contains("?"))
    assert(SqlText.insertSensor.contains("?"))
    assert(SqlText.insertSample.contains("?"))
    assert(!SqlText.insertHub.contains("'" ))
  }

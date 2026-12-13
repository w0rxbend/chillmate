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

  test("idempotent inserts use ON CONFLICT DO NOTHING and lockHub uses FOR UPDATE") {
    assert(SqlText.insertHub.contains("ON CONFLICT (hub_id) DO NOTHING"))
    assert(SqlText.insertKey.contains("ON CONFLICT (key_value) DO NOTHING"))
    assert(
      SqlText.lockHub == "SELECT hub_id, metrics_url, create_time, update_time FROM hub WHERE hub_id = ? FOR UPDATE"
    )
  }

  test("listScrapes paginates in descending started_at and scrape_id order with tuple comparison") {
    assert(SqlText.listScrapes.contains("(started_at, scrape_id) < (?, ?)"))
    assert(SqlText.listScrapes.contains("ORDER BY started_at DESC, scrape_id DESC"))
  }

  test("latestSamplesForHub batches sensors with DISTINCT ON and ANY array parameter") {
    assert(SqlText.latestSamplesForHub.contains("SELECT DISTINCT ON (sensor_id, metric)"))
    assert(SqlText.latestSamplesForHub.contains("WHERE hub_id = ? AND sensor_id = ANY(?)"))
    assert(SqlText.latestSamplesForHub.contains("ORDER BY sensor_id, metric, observed_at DESC, sample_id DESC"))
  }

  test("every SQL statement declares the expected placeholder count") {
    val expected = Vector(
      ("findHub", SqlText.findHub, 1),
      ("lockHub", SqlText.lockHub, 1),
      ("listHubs", SqlText.listHubs, 3),
      ("insertHub", SqlText.insertHub, 4),
      ("updateMetricsUrl", SqlText.updateMetricsUrl, 3),
      ("deleteHub", SqlText.deleteHub, 1),
      ("hasChildren", SqlText.hasChildren, 3),
      ("findSensor", SqlText.findSensor, 2),
      ("listSensors", SqlText.listSensors, 4),
      ("sensorsOfHub", SqlText.sensorsOfHub, 1),
      ("insertSensor", SqlText.insertSensor, 4),
      ("findSample", SqlText.findSample, 3),
      ("listSamples", SqlText.listSamples, 13),
      ("latestSamples", SqlText.latestSamples, 2),
      ("latestSamplesForHub", SqlText.latestSamplesForHub, 2),
      ("insertSample", SqlText.insertSample, 7),
      ("findScrape", SqlText.findScrape, 2),
      ("listScrapes", SqlText.listScrapes, 5),
      ("insertScrape", SqlText.insertScrape, 11),
      ("purgeKeys", SqlText.purgeKeys, 1),
      ("findKey", SqlText.findKey, 1),
      ("insertKey", SqlText.insertKey, 6),
      ("completeKey", SqlText.completeKey, 4),
      ("abandonKey", SqlText.abandonKey, 1),
      ("insertCursor", SqlText.insertCursor, 5),
      ("findCursor", SqlText.findCursor, 1),
    )
    expected.foreach { (name, sql, placeholders) =>
      assert(sql.count(_ == '?') == placeholders)
      assert(name.nonEmpty)
    }
  }

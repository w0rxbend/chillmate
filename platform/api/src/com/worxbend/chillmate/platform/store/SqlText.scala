package com.worxbend.chillmate.platform.store

private[store] object SqlText:
  val findHub: String = "SELECT hub_id, metrics_url, create_time, update_time FROM hub WHERE hub_id = ?"

  val lockHub: String = "SELECT hub_id, metrics_url, create_time, update_time FROM hub WHERE hub_id = ? FOR UPDATE"

  val listHubs: String =
    """SELECT hub_id, metrics_url, create_time, update_time
      |FROM hub
      |WHERE (? IS NULL OR hub_id > ?)
      |ORDER BY hub_id
      |LIMIT ?""".stripMargin

  val insertHub: String =
    """INSERT INTO hub (hub_id, metrics_url, create_time, update_time)
      |VALUES (?, ?, ?, ?)
      |ON CONFLICT (hub_id) DO NOTHING""".stripMargin

  val updateMetricsUrl: String = "UPDATE hub SET metrics_url = ?, update_time = ? WHERE hub_id = ?"

  val deleteHub: String = "DELETE FROM hub WHERE hub_id = ?"

  val hasChildren: String =
    """SELECT
      |  EXISTS (SELECT 1 FROM sensor WHERE hub_id = ?)
      |  OR EXISTS (SELECT 1 FROM sample WHERE hub_id = ?)
      |  OR EXISTS (SELECT 1 FROM scrape WHERE hub_id = ?)""".stripMargin

  val findSensor: String =
    """SELECT hub_id, sensor_id, display_name, mac
      |FROM sensor WHERE hub_id = ? AND sensor_id = ?""".stripMargin

  val listSensors: String =
    """SELECT hub_id, sensor_id, display_name, mac
      |FROM sensor
      |WHERE hub_id = ?
      |  AND (? IS NULL OR sensor_id > ?)
      |ORDER BY sensor_id
      |LIMIT ?""".stripMargin

  val sensorsOfHub: String = "SELECT hub_id, sensor_id, display_name, mac FROM sensor WHERE hub_id = ?"

  val insertSensor: String =
    """INSERT INTO sensor (hub_id, sensor_id, display_name, mac)
      |VALUES (?, ?, ?, ?)""".stripMargin

  val findSample: String =
    """SELECT observed_at, sample_id, metric, value, scrape_id
      |FROM sample
      |WHERE hub_id = ? AND sensor_id = ? AND sample_id = ?
      |LIMIT 1""".stripMargin

  val listSamples: String =
    """SELECT observed_at, sample_id, metric, value, scrape_id
      |FROM sample
      |WHERE hub_id = ?
      |  AND sensor_id = ?
      |  AND (? IS NULL OR metric = ?)
      |  AND (? IS NULL OR observed_at >= ?)
      |  AND (? IS NULL OR observed_at < ?)
      |  AND (? IS NULL OR (observed_at, metric, sample_id) > (?, ?, ?))
      |ORDER BY observed_at, metric, sample_id
      |LIMIT ?""".stripMargin

  val latestSamples: String =
    """SELECT DISTINCT ON (metric)
      |       observed_at, sample_id, metric, value, scrape_id
      |FROM sample
      |WHERE hub_id = ? AND sensor_id = ?
      |ORDER BY metric, observed_at DESC, sample_id DESC""".stripMargin

  val latestSamplesForHub: String =
    """SELECT DISTINCT ON (sensor_id, metric)
      |       observed_at, sample_id, metric, value, scrape_id, sensor_id
      |FROM sample
      |WHERE hub_id = ? AND sensor_id = ANY(?)
      |ORDER BY sensor_id, metric, observed_at DESC, sample_id DESC""".stripMargin

  val insertSample: String =
    """INSERT INTO sample (observed_at, hub_id, sensor_id, sample_id, metric, value, scrape_id)
      |VALUES (?, ?, ?, ?, ?, ?, ?)""".stripMargin

  val findScrape: String =
    """SELECT started_at, hub_id, scrape_id, state, finished_at, metrics_url,
      |       http_status, sensor_count, sample_count, error_code, error_detail
      |FROM scrape
      |WHERE hub_id = ? AND scrape_id = ?
      |LIMIT 1""".stripMargin

  val listScrapes: String =
    """SELECT started_at, hub_id, scrape_id, state, finished_at, metrics_url,
      |       http_status, sensor_count, sample_count, error_code, error_detail
      |FROM scrape
      |WHERE hub_id = ?
      |  AND (? IS NULL OR (started_at, scrape_id) < (?, ?))
      |ORDER BY started_at DESC, scrape_id DESC
      |LIMIT ?""".stripMargin

  val insertScrape: String =
    """INSERT INTO scrape (
      |  started_at, hub_id, scrape_id, state, finished_at, metrics_url,
      |  http_status, sensor_count, sample_count, error_code, error_detail
      |) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""".stripMargin

  val purgeKeys: String = "DELETE FROM idempotency_key WHERE received_at <= ?"

  val findKey: String =
    """SELECT method, path, raw_query, body_sha256, http_status, content_type, response_body
      |FROM idempotency_key WHERE key_value = ?""".stripMargin

  val insertKey: String =
    """INSERT INTO idempotency_key (
      |  key_value, method, path, raw_query, body_sha256, http_status, content_type, response_body, received_at
      |) VALUES (?, ?, ?, ?, ?, NULL, NULL, NULL, ?)
      |ON CONFLICT (key_value) DO NOTHING""".stripMargin

  val completeKey: String =
    "UPDATE idempotency_key SET http_status = ?, content_type = ?, response_body = ? WHERE key_value = ?"

  val abandonKey: String = "DELETE FROM idempotency_key WHERE key_value = ? AND http_status IS NULL"

  val insertCursor: String =
    """INSERT INTO page_cursor (token, list_name, fingerprint, sort_key, created_at)
      |VALUES (?, ?, ?, ?, ?)""".stripMargin

  val findCursor: String = "SELECT list_name, fingerprint, sort_key FROM page_cursor WHERE token = ?"

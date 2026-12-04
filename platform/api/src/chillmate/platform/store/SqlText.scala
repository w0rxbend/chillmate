package chillmate.platform.store

object SqlText:
  val insertHub: String =
    """INSERT INTO hub (hub_id, metrics_url, create_time, update_time)
      |VALUES (?, ?, ?, ?)""".stripMargin

  val insertScrape: String =
    """INSERT INTO scrape (
      |  started_at, hub_id, scrape_id, state, finished_at, metrics_url,
      |  http_status, sensor_count, sample_count, error_code, error_detail
      |) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""".stripMargin

  val insertSensor: String =
    """INSERT INTO sensor (hub_id, sensor_id, display_name, mac)
      |VALUES (?, ?, ?, ?)""".stripMargin

  val insertSample: String =
    """INSERT INTO sample (observed_at, hub_id, sensor_id, sample_id, metric, value, scrape_id)
      |VALUES (?, ?, ?, ?, ?, ?, ?)""".stripMargin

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

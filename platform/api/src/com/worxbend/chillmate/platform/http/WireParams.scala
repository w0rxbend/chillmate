package com.worxbend.chillmate.platform.http

/** Wire query parameter and JSON field names shared across HTTP validation and handlers. */
private[http] object WireParams:
  val HubId: String = "hub_id"
  val MetricsUrl: String = "metrics_url"
  val MetricsUrlPointer: String = s"#/$MetricsUrl"
  val UpdateMask: String = "update_mask"
  val Force: String = "force"
  val PageSize: String = "page_size"
  val PageToken: String = "page_token"
  val Metric: String = "metric"
  val IntervalStart: String = "interval_start"
  val IntervalEnd: String = "interval_end"

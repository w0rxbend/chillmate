package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.ScrapeRow
import com.worxbend.chillmate.platform.domain.SensorRecord

import wvlet.uni.json.JSON.JSONArray
import wvlet.uni.json.JSON.JSONDouble
import wvlet.uni.json.JSON.JSONLong
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSON.JSONString
import wvlet.uni.json.JSON.JSONValue

object WireJson:
  def hub(record: HubRecord): JSONObject =
    JSONObject(
      Seq(
        "name" -> JSONString(s"hubs/${record.id.value}"),
        "metrics_url" -> JSONString(record.metricsUrl),
        "create_time" -> JSONString(TimeText.write(record.createTime)),
        "update_time" -> JSONString(TimeText.write(record.updateTime)),
      )
    )

  def sensor(record: SensorRecord, latest: Vector[SampleRecord]): JSONObject =
    JSONObject(
      Seq(
        "name" -> JSONString(s"hubs/${record.hubId.value}/sensors/${record.sensorId.value}"),
        "display_name" -> JSONString(record.displayName),
        "mac" -> JSONString(record.mac),
        "latest_samples" -> JSONArray(latest.map(sample).toIndexedSeq),
      )
    )

  def sample(record: SampleRecord): JSONObject =
    val sensorName = s"hubs/${record.hubId.value}/sensors/${record.sensorId.value}"
    JSONObject(
      Seq(
        "name" -> JSONString(s"$sensorName/samples/${record.sampleId.value}"),
        "metric" -> JSONString(record.metric),
        "value" -> number(record.value),
        "observed_at" -> JSONString(TimeText.write(record.observedAt)),
        "scrape" -> JSONString(s"hubs/${record.hubId.value}/scrapes/${record.scrapeId.value}"),
      )
    )

  def scrape(record: ScrapeRecord): JSONObject =
    val row = ScrapeRow.of(record.outcome)
    val fields = Vector.newBuilder[(String, JSONValue)]
    fields += "name" -> JSONString(s"hubs/${record.hubId.value}/scrapes/${record.scrapeId.value}")
    fields += "state" -> JSONString(row.state)
    fields += "started_at" -> JSONString(TimeText.write(record.startedAt))
    fields += "finished_at" -> JSONString(TimeText.write(record.finishedAt))
    fields += "metrics_url" -> JSONString(record.metricsUrl)
    row.httpStatus.foreach(status => fields += "http_status" -> JSONLong(status.toLong))
    fields += "sensor_count" -> JSONLong(row.sensorCount.toLong)
    fields += "sample_count" -> JSONLong(row.sampleCount.toLong)
    row.errorCode.foreach(code => fields += "error_code" -> JSONString(code))
    row.errorDetail.foreach(detail => fields += "error_detail" -> JSONString(detail))
    JSONObject(fields.result())

  def list(name: String, rows: Vector[JSONValue], token: Option[String]): JSONObject =
    val fields = Vector.newBuilder[(String, JSONValue)]
    fields += name -> JSONArray(rows.toIndexedSeq)
    token.foreach(value => fields += "next_page_token" -> JSONString(value))
    JSONObject(fields.result())

  def number(value: Double): JSONValue =
    require(value.isFinite, "Sample value must be finite.")
    if value == math.rint(value) && value >= Long.MinValue.toDouble && value < Long.MaxValue.toDouble then
      JSONLong(value.toLong)
    else JSONDouble(value)

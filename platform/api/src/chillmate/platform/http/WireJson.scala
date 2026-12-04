package chillmate.platform.http

import chillmate.platform.domain.*

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import wvlet.uni.json.JSON
import JSON.*

object TimeText:
  private val formatter = DateTimeFormatter.ISO_INSTANT

  def write(instant: Instant): String = formatter.format(instant)

  def read(raw: String): Option[Instant] =
    try
      val parsed = OffsetDateTime.parse(raw)
      if parsed.getSecond == 60 then None else Some(parsed.toInstant)
    catch case _: DateTimeParseException => None

object WireJson:
  def hub(record: HubRecord): JSONObject =
    JSONObject(
      Seq(
        "name" -> JSONString(s"hubs/${record.id}"),
        "metrics_url" -> JSONString(record.metricsUrl),
        "create_time" -> JSONString(TimeText.write(record.createTime)),
        "update_time" -> JSONString(TimeText.write(record.updateTime))
      )
    )

  def sensor(record: SensorRecord, latest: Vector[SampleRecord]): JSONObject =
    JSONObject(
      Seq(
        "name" -> JSONString(s"hubs/${record.hubId}/sensors/${record.sensorId}"),
        "display_name" -> JSONString(record.displayName),
        "mac" -> JSONString(record.mac),
        "latest_samples" -> JSONArray(latest.map(sample).toIndexedSeq)
      )
    )

  def sample(record: SampleRecord): JSONObject =
    JSONObject(
      Seq(
        "name" -> JSONString(s"hubs/${record.hubId}/sensors/${record.sensorId}/samples/${record.sampleId}"),
        "metric" -> JSONString(record.metric),
        "value" -> number(record.value),
        "observed_at" -> JSONString(TimeText.write(record.observedAt)),
        "scrape" -> JSONString(s"hubs/${record.hubId}/scrapes/${record.scrapeId}")
      )
    )

  def scrape(record: ScrapeRecord): JSONObject =
    val fields = Vector.newBuilder[(String, JSONValue)]
    fields += "name" -> JSONString(s"hubs/${record.hubId}/scrapes/${record.scrapeId}")
    fields += "state" -> JSONString(record.state)
    fields += "started_at" -> JSONString(TimeText.write(record.startedAt))
    fields += "finished_at" -> JSONString(TimeText.write(record.finishedAt))
    fields += "metrics_url" -> JSONString(record.metricsUrl)
    record.httpStatus.foreach(status => fields += "http_status" -> JSONLong(status.toLong))
    fields += "sensor_count" -> JSONLong(record.sensorCount.toLong)
    fields += "sample_count" -> JSONLong(record.sampleCount.toLong)
    record.errorCode.foreach(code => fields += "error_code" -> JSONString(code))
    record.errorDetail.foreach(detail => fields += "error_detail" -> JSONString(detail))
    JSONObject(fields.result())

  def list(name: String, rows: Vector[JSONValue], token: Option[String]): JSONObject =
    val fields = Vector.newBuilder[(String, JSONValue)]
    fields += name -> JSONArray(rows.toIndexedSeq)
    token.foreach(value => fields += "next_page_token" -> JSONString(value))
    JSONObject(fields.result())

  def number(value: Double): JSONValue =
    if value.isFinite && value == math.rint(value) && math.abs(value) <= Long.MaxValue.toDouble then
      JSONLong(value.toLong)
    else JSONDouble(value)

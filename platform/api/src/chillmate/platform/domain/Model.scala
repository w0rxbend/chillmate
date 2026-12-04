package chillmate.platform.domain

import java.time.Instant

object Families:
  val order: Vector[String] = Vector(
    "mijia_temperature_celsius",
    "mijia_humidity_percent",
    "mijia_battery_percent",
    "mijia_weight_kilograms",
    "mijia_rssi_dbm",
    "mijia_reading_age_seconds"
  )
  val known: Set[String] = order.toSet
  def rank(metric: String): Int = order.indexOf(metric)

object IdPattern:
  val hub: String = "^[a-z][a-z0-9-]{2,61}[a-z0-9]$"
  val resource: String = "^[a-z0-9]{20}$"
  val sensorToken: String = "^s[0-9a-f]{20}$"
  val pageToken: String = "^[A-Za-z0-9_-]+$"
  val requestId: String = "^[A-Za-z0-9._-]{1,128}$"
  val idempotencyKey: String = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"

  private val hubRegex = hub.r
  private val resourceRegex = resource.r
  private val sensorTokenRegex = sensorToken.r
  private val pageTokenRegex = pageToken.r
  private val requestRegex = requestId.r
  private val idempotencyRegex = idempotencyKey.r

  def isHub(value: String): Boolean =
    value.length >= 4 && value.length <= 63 && hubRegex.matches(value)

  def isResource(value: String): Boolean = resourceRegex.matches(value)

  def isSensor(value: String): Boolean = isHub(value) || sensorTokenRegex.matches(value)

  def isPageToken(value: String): Boolean = pageTokenRegex.matches(value)

  def isRequestId(value: String): Boolean = requestRegex.matches(value)

  def isIdempotencyKey(value: String): Boolean = idempotencyRegex.matches(value)

final case class GaugeSample(metric: String, displayName: String, mac: String, value: Double)

final case class HubRecord(
    id: String,
    metricsUrl: String,
    createTime: Instant,
    updateTime: Instant
)

final case class SensorRecord(hubId: String, sensorId: String, displayName: String, mac: String)

final case class SampleRecord(
    hubId: String,
    sensorId: String,
    sampleId: String,
    metric: String,
    value: Double,
    observedAt: Instant,
    scrapeId: String
)

final case class ScrapeRecord(
    hubId: String,
    scrapeId: String,
    state: String,
    startedAt: Instant,
    finishedAt: Instant,
    metricsUrl: String,
    httpStatus: Option[Int],
    sensorCount: Int,
    sampleCount: Int,
    errorCode: Option[String],
    errorDetail: Option[String]
)

object ScrapeState:
  val Succeeded: String = "SUCCEEDED"
  val Failed: String = "FAILED"

object ErrorCode:
  val UpstreamUnavailable: String = "UPSTREAM_UNAVAILABLE"
  val UpstreamStatus: String = "UPSTREAM_STATUS"
  val ExpositionInvalid: String = "EXPOSITION_INVALID"
  val SensorConflict: String = "SENSOR_CONFLICT"

  def detail(code: String): String =
    code match
      case UpstreamUnavailable => "The hub could not be reached."
      case UpstreamStatus      => "The hub returned an HTTP status other than 200."
      case ExpositionInvalid   => "The metrics exposition was rejected."
      case SensorConflict      => "A sensor id on this hub is already stored with a different MAC."
      case _                   => "The metrics exposition was rejected."

final case class SampleKey(observedAt: Instant, metric: String, sampleId: String)

final case class ScrapeKey(startedAt: Instant, scrapeId: String)

final case class IdempotencyWrite(
    key: String,
    status: Int,
    contentType: Option[String],
    body: Array[Byte]
)

enum IdempotencyClaim:
  case Proceed
  case Replay(status: Int, contentType: Option[String], body: Array[Byte])
  case InFlight
  case Mismatch

enum DeleteResult:
  case Missing
  case Blocked
  case Deleted

final case class SensorGroup(sensor: SensorRecord, isNew: Boolean, gauges: Vector[GaugeSample])

enum SensorPlan:
  case Ready(groups: Vector[SensorGroup])
  case Conflict

object SensorPlan:
  def assign(
      hubId: String,
      existing: Vector[SensorRecord],
      gauges: Vector[GaugeSample],
      nextToken: () => String
  ): SensorPlan =
    val grouped = gauges.groupBy(gauge => (gauge.displayName, gauge.mac)).toVector.sortBy { case ((name, mac), _) =>
      (name, mac)
    }
    val byId = existing.map(sensor => sensor.sensorId -> sensor).toMap
    val byIdentity = existing.map(sensor => (sensor.displayName, sensor.mac) -> sensor).toMap
    val planned = grouped.map { case ((name, mac), rows) =>
      if IdPattern.isHub(name) then
        byId.get(name) match
          case Some(stored) if stored.mac != mac => Left(())
          case Some(stored)                      => Right(SensorGroup(stored, false, rows))
          case None =>
            Right(SensorGroup(SensorRecord(hubId, name, name, mac), true, rows))
      else
        byIdentity.get((name, mac)) match
          case Some(stored) => Right(SensorGroup(stored, false, rows))
          case None =>
            val id = "s" + nextToken()
            Right(SensorGroup(SensorRecord(hubId, id, name, mac), true, rows))
    }
    if planned.exists(_.isLeft) then SensorPlan.Conflict
    else SensorPlan.Ready(planned.collect { case Right(group) => group })

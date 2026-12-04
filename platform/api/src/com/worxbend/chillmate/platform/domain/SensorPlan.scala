package com.worxbend.chillmate.platform.domain

enum SensorPlan:
  case Ready(groups: Vector[SensorGroup])
  case Conflict

object SensorPlan:
  def assign(hubId: HubId, existing: Vector[SensorRecord], gauges: Vector[GaugeSample], ids: IdSource): SensorPlan =
    val byId = existing.map(sensor => sensor.sensorId -> sensor).toMap
    val byIdentity = existing.map(sensor => (sensor.displayName, sensor.mac) -> sensor).toMap
    val grouped = gauges.groupBy(gauge => (gauge.displayName, gauge.mac)).toVector.sortBy(_._1)
    val planned = grouped.map { case ((name, mac), rows) =>
      if IdPattern.isHub(name) then namedGroup(hubId, byId, name, mac, rows)
      else Some(tokenGroup(hubId, byIdentity, ids, name, mac, rows))
    }
    if planned.contains(None) then SensorPlan.Conflict else SensorPlan.Ready(planned.flatten)

  /** A hub-shaped display name is the stable sensor id. None when that id is stored with another MAC. */
  private def namedGroup(
      hubId: HubId,
      byId: Map[SensorId, SensorRecord],
      name: String,
      mac: String,
      rows: Vector[GaugeSample],
  ): Option[SensorGroup] =
    val id = SensorId.trusted(name)
    byId.get(id) match
      case Some(stored) if stored.mac != mac => None
      case Some(stored)                      => Some(SensorGroup(stored, SensorOrigin.Stored, rows))
      case None => Some(SensorGroup(SensorRecord(hubId, id, name, mac), SensorOrigin.Created, rows))

  private def tokenGroup(
      hubId: HubId,
      byIdentity: Map[(String, String), SensorRecord],
      ids: IdSource,
      name: String,
      mac: String,
      rows: Vector[GaugeSample],
  ): SensorGroup =
    byIdentity.get((name, mac)) match
      case Some(stored) => SensorGroup(stored, SensorOrigin.Stored, rows)
      case None =>
        val id = SensorId.fromToken(ids.sensorToken())
        SensorGroup(SensorRecord(hubId, id, name, mac), SensorOrigin.Created, rows)

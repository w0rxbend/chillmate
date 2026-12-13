package com.worxbend.chillmate.platform.domain

import scala.annotation.tailrec

enum SensorPlan:
  case Ready(groups: Vector[SensorGroup])
  case Conflict

object SensorPlan:
  private final case class PendingGroup(name: String, mac: String, gauges: Vector[GaugeSample])

  def assign(hubId: HubId, existing: Vector[SensorRecord], gauges: Vector[GaugeSample], ids: IdSource): SensorPlan =
    val byId = existing.map(sensor => sensor.sensorId -> sensor).toMap
    val byIdentity = existing.map(sensor => (sensor.displayName, sensor.mac) -> sensor).toMap
    val grouped = gauges
      .groupBy(gauge => (gauge.displayName, gauge.mac))
      .toVector
      .sortBy(_._1)
      .map { case ((name, mac), rows) => PendingGroup(name, mac, rows) }
    resolveNamed(hubId, byId, grouped) match
      case None => SensorPlan.Conflict
      case Some(slots) =>
        val planned = slots.map {
          case Right(named) => named
          case Left(group)  => tokenGroup(hubId, byIdentity, ids, group)
        }
        SensorPlan.Ready(planned)

  /** Resolves all hub-shaped groups before allocating tokens so conflicts never advance IdSource. */
  private def resolveNamed(
      hubId: HubId,
      initialById: Map[SensorId, SensorRecord],
      groups: Vector[PendingGroup],
  ): Option[Vector[Either[PendingGroup, SensorGroup]]] =
    val slots = Vector.newBuilder[Either[PendingGroup, SensorGroup]]

    @tailrec
    def loop(index: Int, byId: Map[SensorId, SensorRecord]): Option[Vector[Either[PendingGroup, SensorGroup]]] =
      if index >= groups.length then Some(slots.result())
      else
        val group = groups(index)
        if !IdPattern.isHub(group.name) then
          slots += Left(group)
          loop(index + 1, byId)
        else
          namedGroup(hubId, byId, group) match
            case None => None
            case Some((updatedById, resolved)) =>
              slots += Right(resolved)
              loop(index + 1, updatedById)

    loop(0, initialById)

  /** A hub-shaped display name is the stable sensor id. None when that id already maps to another MAC. */
  private def namedGroup(
      hubId: HubId,
      byId: Map[SensorId, SensorRecord],
      group: PendingGroup,
  ): Option[(Map[SensorId, SensorRecord], SensorGroup)] =
    val id = SensorId.trusted(group.name)
    byId.get(id) match
      case Some(stored) if stored.mac != group.mac => None
      case Some(stored) =>
        Some((byId, SensorGroup(stored, SensorOrigin.Stored, group.gauges)))
      case None =>
        val created = SensorRecord(hubId, id, group.name, group.mac)
        Some((byId.updated(id, created), SensorGroup(created, SensorOrigin.Created, group.gauges)))

  private def tokenGroup(
      hubId: HubId,
      byIdentity: Map[(String, String), SensorRecord],
      ids: IdSource,
      group: PendingGroup,
  ): SensorGroup =
    byIdentity.get((group.name, group.mac)) match
      case Some(stored) => SensorGroup(stored, SensorOrigin.Stored, group.gauges)
      case None =>
        val id = SensorId.fromToken(ids.sensorToken())
        SensorGroup(SensorRecord(hubId, id, group.name, group.mac), SensorOrigin.Created, group.gauges)

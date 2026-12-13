package com.worxbend.chillmate.platform.domain

import scala.annotation.tailrec

enum SensorPlan:
  case Ready(groups: Vector[SensorGroup])
  case Conflict

object SensorPlan:
  private final case class SensorIdentity(displayName: String, mac: String)

  private object SensorIdentity:
    given Ordering[SensorIdentity] = Ordering.by(identity => (identity.displayName, identity.mac))

  private final case class PendingGroup(identity: SensorIdentity, gauges: Vector[GaugeSample]):
    def name: String = identity.displayName
    def mac: String = identity.mac

  private enum SensorSlot:
    case NeedsToken(group: PendingGroup)
    case Named(group: SensorGroup)

  private final case class NamedStep(byId: Map[SensorId, SensorRecord], slot: SensorSlot)

  def assign(hubId: HubId, existing: Vector[SensorRecord], gauges: Vector[GaugeSample], ids: IdSource): SensorPlan =
    val byId = existing.iterator.map(sensor => sensor.sensorId -> sensor).toMap
    val byIdentity = existing.iterator.map(sensor => SensorIdentity(sensor.displayName, sensor.mac) -> sensor).toMap
    val grouped = gauges
      .groupBy(gauge => SensorIdentity(gauge.displayName, gauge.mac))
      .toVector
      .sortBy(_._1)
      .map { case (identity, rows) => PendingGroup(identity, rows) }
    resolveNamed(hubId, byId, grouped) match
      case None => SensorPlan.Conflict
      case Some(slots) =>
        val planned = slots.map {
          case SensorSlot.Named(named)      => named
          case SensorSlot.NeedsToken(group) => tokenGroup(hubId, byIdentity, ids, group)
        }
        SensorPlan.Ready(planned)

  /** Resolves all hub-shaped groups before allocating tokens so conflicts never advance IdSource. */
  private def resolveNamed(
      hubId: HubId,
      initialById: Map[SensorId, SensorRecord],
      groups: Vector[PendingGroup],
  ): Option[Vector[SensorSlot]] =
    val slots = Vector.newBuilder[SensorSlot]

    @tailrec
    def loop(index: Int, byId: Map[SensorId, SensorRecord]): Option[Vector[SensorSlot]] =
      if index >= groups.length then Some(slots.result())
      else
        resolveGroup(hubId, byId, groups(index)) match
          case None => None
          case Some(NamedStep(updatedById, slot)) =>
            val _ = slots.addOne(slot)
            loop(index + 1, updatedById)

    loop(0, initialById)

  private def resolveGroup(
      hubId: HubId,
      byId: Map[SensorId, SensorRecord],
      group: PendingGroup,
  ): Option[NamedStep] =
    HubId.from(group.name) match
      case None         => Some(NamedStep(byId, SensorSlot.NeedsToken(group)))
      case Some(nameId) => namedGroup(hubId, byId, SensorId.fromHub(nameId), group)

  /** A hub-shaped display name is the stable sensor id. None when that id already maps to another MAC. */
  private def namedGroup(
      hubId: HubId,
      byId: Map[SensorId, SensorRecord],
      id: SensorId,
      group: PendingGroup,
  ): Option[NamedStep] =
    byId.get(id) match
      case Some(stored) if stored.mac != group.mac => None
      case Some(stored) =>
        Some(NamedStep(byId, SensorSlot.Named(SensorGroup(stored, SensorOrigin.Stored, group.gauges))))
      case None =>
        val created = SensorRecord(hubId, id, group.name, group.mac)
        val sensorGroup = SensorGroup(created, SensorOrigin.Created, group.gauges)
        Some(NamedStep(byId.updated(id, created), SensorSlot.Named(sensorGroup)))

  private def tokenGroup(
      hubId: HubId,
      byIdentity: Map[SensorIdentity, SensorRecord],
      ids: IdSource,
      group: PendingGroup,
  ): SensorGroup =
    byIdentity.get(group.identity) match
      case Some(stored) => SensorGroup(stored, SensorOrigin.Stored, group.gauges)
      case None =>
        val id = SensorId.fromToken(ids.sensorToken())
        SensorGroup(SensorRecord(hubId, id, group.name, group.mac), SensorOrigin.Created, group.gauges)

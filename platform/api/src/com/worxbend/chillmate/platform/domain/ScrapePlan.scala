package com.worxbend.chillmate.platform.domain

/** What one commit writes: new sensors, new samples, and the scrape row. */
final case class ScrapePlan(newSensors: Vector[SensorRecord], samples: Vector[SampleRecord], record: ScrapeRecord)

object ScrapePlan:
  /** Draws sensor tokens first, then one resource id per gauge, so a sequence id source stays predictable.
    * The existing sensors are read only when the commit carries gauges.
    */
  def of(commit: ScrapeCommit, existing: => Vector[SensorRecord], ids: IdSource): ScrapePlan =
    commit.capture match
      case Left(failed) => failedPlan(commit, failed)
      case Right(gauges) =>
        SensorPlan.assign(commit.hubId, existing, gauges, ids) match
          case SensorPlan.Conflict =>
            failedPlan(commit, ScrapeOutcome.Failed(ScrapeFailure.SensorConflict, Some(ScrapeOutcome.UpstreamOk)))
          case SensorPlan.Ready(groups) => readyPlan(commit, groups, ids)

  private def failedPlan(commit: ScrapeCommit, failed: ScrapeOutcome.Failed): ScrapePlan =
    ScrapePlan(Vector.empty, Vector.empty, ScrapeRecord.of(commit, failed))

  private def readyPlan(commit: ScrapeCommit, groups: Vector[SensorGroup], ids: IdSource): ScrapePlan =
    val samples = groups.flatMap { group =>
      group.gauges.map { gauge =>
        SampleRecord(
          commit.hubId,
          group.sensor.sensorId,
          ids.resourceId(),
          gauge.metric,
          gauge.value,
          commit.times.observed,
          commit.scrapeId,
        )
      }
    }
    val created = groups.collect { case SensorGroup(sensor, SensorOrigin.Created, _) => sensor }
    val outcome = ScrapeOutcome.Succeeded(groups.size, samples.size)
    ScrapePlan(created, samples, ScrapeRecord.of(commit, outcome))

package com.worxbend.chillmate.platform.panel

/** Everything the page shows. Each method is one transition. */
private[panel] final case class Screen(
    selection: Selection,
    hubs: Paged[HubRow],
    sensors: Paged[SensorRow],
    now: Vector[SampleRow],
    nowPhase: Phase,
    samples: Paged[SampleRow]
):
  def hubSelected(name: String): Screen =
    copy(
      selection = selection.copy(hub = Some(name), sensor = None, metric = None),
      sensors = Paged.empty(Phase.Loading),
      now = Vector.empty,
      samples = samples.cleared
    )

  def sensorSelected(name: String): Screen =
    copy(
      selection = selection.copy(sensor = Some(name), metric = None),
      now = Vector.empty,
      samples = samples.cleared
    )

  def windowSelected(window: Window): Screen =
    copy(selection = selection.copy(window = window), samples = samples.cleared)

  def metricSelected(metric: String): Screen =
    copy(selection = selection.copy(metric = Some(metric)), samples = samples.cleared)

  def latestBegun: Screen =
    copy(nowPhase = Phase.Loading, samples = samples.begin)

  /** Keeps the chosen metric when the sensor still reports it. Without a metric there is no sample load. */
  def latestReceived(rows: Vector[SampleRow]): Screen =
    val metric = Screen.chooseMetric(rows, selection.metric)
    val nextSamples = metric match
      case Some(_) => samples.cleared
      case None    => samples.cleared.settled
    copy(
      selection = selection.copy(metric = metric),
      now = rows,
      nowPhase = Phase.Ready,
      samples = nextSamples
    )

  def latestFailed(status: Option[Int]): Screen =
    copy(now = Vector.empty, nowPhase = Phase.Failed(status), samples = samples.settled)

private[panel] object Screen:
  def start(selection: Selection): Screen =
    Screen(
      selection,
      Paged.empty(Phase.Loading),
      Paged.empty(Phase.Ready),
      Vector.empty,
      Phase.Ready,
      Paged.empty(Phase.Ready)
    )

  /** Prefers the current metric, then temperature, then the first one reported. */
  def chooseMetric(rows: Vector[SampleRow], current: Option[String]): Option[String] =
    val ids = rows.map(_.metric)
    current.filter(ids.contains).orElse(ids.find(_ == Gauge.Temperature.metric)).orElse(ids.headOption)

  /** One paged list on the screen. isSameScope tells whether a reply still fits the selection. */
  final case class Lane[A](
      read: Screen => Paged[A],
      write: (Screen, Paged[A]) => Screen,
      isSameScope: (Selection, Selection) => Boolean
  ):
    def update(screen: Screen, step: Paged[A] => Paged[A]): Screen = write(screen, step(read(screen)))

  val HubLane: Lane[HubRow] = Lane(_.hubs, (screen, hubs) => screen.copy(hubs = hubs), (_, _) => true)

  val SensorLane: Lane[SensorRow] =
    Lane(_.sensors, (screen, sensors) => screen.copy(sensors = sensors), _.isSameHub(_))

  val SampleLane: Lane[SampleRow] =
    Lane(_.samples, (screen, samples) => screen.copy(samples = samples), _ == _)

package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** What one card shows: the room, its colour, and its last day of temperature. */
private[panel] final case class CardData(room: Room, accent: String, trend: Vector[Point], nowMillis: Double)

/** One room as a card. The dashboard makes it a button; the TV shows it as a plain panel. */
private[panel] object RoomCard:
  private val TrendBuckets: Int = 96
  private val LowBatteryPercent: Double = 20d

  def button(card: CardData, onPick: () => Unit): dom.Element =
    val element = Html.button("card", s"room:${card.room.id.value}", onPick)
    element.setAttribute("aria-label", spoken(card))
    fill(element, card)

  def panel(card: CardData): dom.Element = fill(Html.el("article", "card"), card)

  /** The button's name: the card's figures in one sentence, since a button reads as one label. */
  private def spoken(card: CardData): String =
    val room = card.room
    def said(gauge: Gauge, missing: String)(words: String => String): String =
      room.value(gauge).fold(missing)(value => words(GaugeText.value(gauge, value)))
    val temperature = said(Gauge.Temperature, "no temperature")(value => s"$value °C")
    val humidity = said(Gauge.Humidity, "no humidity")(value => s"humidity $value%")
    val heard = Freshness.text(room.silentSeconds(card.nowMillis))
    s"${DisplayText.roomName(room.title)}, $temperature, $humidity, $heard. Open details."

  private def fill(element: dom.Element, card: CardData): dom.Element =
    val silent = card.room.silentSeconds(card.nowMillis)
    element.setAttribute("style", s"--accent: ${card.accent}")
    element.classList.add(Freshness.of(silent).css)
    Html.append(element, top(card.room, silent), main(card.room), bottom(card))

  private def top(room: Room, silent: Option[Double]): dom.Element =
    val badge = Html.append(Html.span("badge"), Svg.icon("badge-icon", Icons.Thermometer*))
    val words = Html.append(
      Html.span("card-words"),
      Html.spanText("card-title", DisplayText.roomName(room.title)),
      Html.append(Html.span("fresh"), Html.span("fresh-dot"), Html.textNode(Freshness.text(silent))),
    )
    Html.append(Html.span("card-top"), badge, words, battery(room))

  private def battery(room: Room): dom.Element =
    val level = room.value(Gauge.Battery)
    val css = if level.exists(_ <= LowBatteryPercent) then "battery low" else "battery"
    val words = level.fold("–")(value => s"${GaugeText.value(Gauge.Battery, value)}%")
    val node = Html.append(Html.span(css), Svg.icon("battery-icon", Icons.Battery*), Html.textNode(words))
    node.setAttribute("title", "Battery")
    node

  private def main(room: Room): dom.Element =
    val temperature = room.value(Gauge.Temperature)
    val figure = Html.append(
      Html.span("temp"),
      Html.spanText("temp-number", temperature.fold("–")(GaugeText.value(Gauge.Temperature, _))),
      Html.spanText("temp-unit", "°C"),
    )
    val humidity = Visuals.ring("ring-small", Gauge.Humidity, room.value(Gauge.Humidity))
    Html.append(Html.span("card-main"), figure, humidity)

  private def bottom(card: CardData): dom.Element =
    val points = Series.downsample(card.trend, TrendBuckets)
    def degrees(value: Double): String = s"${GaugeText.value(Gauge.Temperature, value)}°"
    val range = Series.stats(card.trend).fold("Collecting the last 24 h") { stats =>
      s"24 h low ${degrees(stats.low)}, high ${degrees(stats.high)}"
    }
    Html.append(
      Html.span("card-trend"),
      Visuals.trend(points, card.nowMillis, Window.Day.spanMillis),
      Html.spanText("trend-range", range),
    )

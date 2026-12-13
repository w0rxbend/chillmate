package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** What one card shows: the room, its colour, and its last day of temperature. */
private[panel] final case class CardData(room: Room, accent: String, trend: Vector[Point], nowMillis: Double)

/** One room as a card. The dashboard makes it a button; the TV shows it as a plain panel. */
private[panel] object RoomCard:
  private val TrendBuckets: Int = 96
  private val LowBatteryPercent: Double = 20d

  def button(data: CardData, onPick: () => Unit): dom.Element =
    val card = Html.button("card", s"room:${data.room.id.value}", onPick)
    card.setAttribute("aria-label", spoken(data))
    fill(card, data)

  def panel(data: CardData): dom.Element = fill(Html.el("article", "card"), data)

  /** The button's name: the card's figures in one sentence, since a button reads as one label. */
  private def spoken(data: CardData): String =
    val room = data.room
    def said(gauge: Gauge, missing: String)(words: String => String): String =
      room.value(gauge).fold(missing)(value => words(GaugeText.value(gauge, value)))
    val temperature = said(Gauge.Temperature, "no temperature")(value => s"$value °C")
    val humidity = said(Gauge.Humidity, "no humidity")(value => s"humidity $value%")
    val heard = Freshness.text(room.silentSeconds(data.nowMillis))
    s"${DisplayText.roomName(room.title)}, $temperature, $humidity, $heard. Open details."

  private def fill(card: dom.Element, data: CardData): dom.Element =
    val silent = data.room.silentSeconds(data.nowMillis)
    card.setAttribute("style", s"--accent: ${data.accent}")
    card.classList.add(Freshness.of(silent).css)
    Html.append(card, top(data.room, silent), main(data.room), bottom(data))

  private def top(room: Room, silent: Option[Double]): dom.Element =
    val badge = Html.append(Html.el("span", "badge"), Svg.icon("badge-icon", Icons.Thermometer*))
    val words = Html.append(
      Html.el("span", "card-words"),
      Html.text("span", "card-title", DisplayText.roomName(room.title)),
      Html.append(Html.el("span", "fresh"), Html.el("span", "fresh-dot"), text(Freshness.text(silent))),
    )
    Html.append(Html.el("span", "card-top"), badge, words, battery(room))

  private def battery(room: Room): dom.Element =
    val level = room.value(Gauge.Battery)
    val css = if level.exists(_ <= LowBatteryPercent) then "battery low" else "battery"
    val words = level.fold("–")(value => s"${GaugeText.value(Gauge.Battery, value)}%")
    val node = Html.append(Html.el("span", css), Svg.icon("battery-icon", Icons.Battery*), text(words))
    node.setAttribute("title", "Battery")
    node

  private def text(words: String): dom.Text = dom.document.createTextNode(words)

  private def main(room: Room): dom.Element =
    val temperature = room.value(Gauge.Temperature)
    val figure = Html.append(
      Html.el("span", "temp"),
      Html.text("span", "temp-number", temperature.fold("–")(GaugeText.value(Gauge.Temperature, _))),
      Html.text("span", "temp-unit", "°C"),
    )
    val humidity = Visuals.ring("ring-small", Gauge.Humidity, room.value(Gauge.Humidity))
    Html.append(Html.el("span", "card-main"), figure, humidity)

  private def bottom(data: CardData): dom.Element =
    val points = Series.downsample(data.trend, TrendBuckets)
    def degrees(value: Double): String = s"${GaugeText.value(Gauge.Temperature, value)}°"
    val range = Series.stats(points).fold("Collecting the last 24 h") { stats =>
      s"24 h low ${degrees(stats.low)}, high ${degrees(stats.high)}"
    }
    Html.append(
      Html.el("span", "card-trend"),
      Visuals.trend(points, data.nowMillis - Window.Day.spanMillis, data.nowMillis),
      Html.text("span", "trend-range", range),
    )

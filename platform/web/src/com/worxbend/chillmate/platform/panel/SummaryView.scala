package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** The home figures above the cards: mean temperature, mean humidity, extremes, and live count. */
private[panel] object SummaryView:
  def render(summary: HomeSummary): dom.Element =
    val hero = Html.append(
      Html.el("div", "summary-hero"),
      Html.text("p", "summary-label", "Home"),
      Html.append(
        Html.el("p", "summary-temp"),
        Html.text("span", "summary-number", summary.meanTemperature.fold("–")(GaugeText.value(Gauge.Temperature, _))),
        Html.text("span", "summary-unit", "°C"),
      ),
    )
    val facts = Html.append(
      Html.el("dl", "summary-facts"),
      fact("Humidity", summary.meanHumidity.fold("–")(value => s"${GaugeText.value(Gauge.Humidity, value)}%")),
      fact("Warmest", extreme(summary.warmest)),
      fact("Coolest", extreme(summary.coolest)),
      fact("Sensors live", s"${summary.live} of ${summary.total}"),
    )
    Html.append(Html.el("section", "summary"), hero, facts)

  private def fact(name: String, value: String): dom.Element =
    Html.append(Html.el("div", "fact"), Html.text("dt", "fact-name", name), Html.text("dd", "fact-value", value))

  private def extreme(entry: Option[RoomValue]): String =
    entry.fold("–") { found =>
      s"${DisplayText.roomName(found.room.title)} ${GaugeText.value(Gauge.Temperature, found.value)}°"
    }

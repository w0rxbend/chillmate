package chillmate.platform.board

import wvlet.uni.test.UniTest

class BoardJsonTest extends UniTest:
  private val card = SensorCard(
    "living-room",
    "A4:C1:38:02:83:F4",
    Vector(
      GaugeReading("mijia_temperature_celsius", "23.4"),
      GaugeReading("mijia_humidity_percent", "46.7")
    )
  )

  test("a hub list decodes the living-room gauges") {
    assert(BoardJson.hubs(BoardJsonTest.Hubs) == Right((Vector(("hubs/hall", "http://192.168.1.20/metrics")), false)))
    assert(BoardJson.sensors(BoardJsonTest.Sensors) == Right((Vector(card), false)))
    val text = BoardFrame.text(BoardView.Ready(Vector(HubCard("hubs/hall", "http://192.168.1.20/metrics", Vector(card))), false))
    assert(text.contains("living-room"))
    assert(text.contains("23.4"))
    assert(text.contains("temperature C"))
  }

  test("an empty hub list is an empty board") {
    assert(BoardJson.hubs("""{"hubs":[]}""") == Right((Vector.empty, false)))
    assert(BoardFrame.text(BoardView.Empty).contains(BoardFrame.NoHubs))
  }

  test("a problem document keeps its detail") {
    val detail = BoardJson.failure(404, """{"detail":"The resource does not exist."}""")
    assert(detail == "The resource does not exist.")
    assert(BoardFrame.text(BoardView.Failed(detail)).contains(detail))
  }

  test("garbage json is rejected and a page token is kept") {
    assert(BoardJson.hubs("not-json") == Left(BoardJson.Rejected))
    assert(BoardJson.hubs("""{"hubs":[],"next_page_token":"abc"}""") == Right((Vector.empty, true)))
    assert(BoardFrame.text(BoardView.Ready(Vector.empty, true)).contains(BoardFrame.MorePages))
  }

  test("a control character in a display name is not drawn") {
    val text = BoardFrame.text(BoardView.Failed("bad\u001b[2Jname"))
    assert(!text.contains("\u001b"))
    assert(text.contains("bad[2Jname"))
  }

object BoardJsonTest:
  val Hubs: String =
    """{"hubs":[{"name":"hubs/hall","metrics_url":"http://192.168.1.20/metrics","create_time":"2026-12-03T00:00:00Z","update_time":"2026-12-03T00:00:00Z"}]}"""

  val Sensors: String =
    """{"sensors":[{"name":"hubs/hall/sensors/living-room","display_name":"living-room","mac":"A4:C1:38:02:83:F4","latest_samples":[
      {"name":"hubs/hall/sensors/living-room/samples/1","metric":"mijia_temperature_celsius","value":23.4,"observed_at":"2026-12-03T00:00:00Z","scrape":"hubs/hall/scrapes/1"},
      {"name":"hubs/hall/sensors/living-room/samples/2","metric":"mijia_humidity_percent","value":46.7,"observed_at":"2026-12-03T00:00:00Z","scrape":"hubs/hall/scrapes/1"}
    ]}]}"""

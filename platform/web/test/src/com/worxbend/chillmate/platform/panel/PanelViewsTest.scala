package com.worxbend.chillmate.platform.panel

import PanelTestSupport.*
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext
import scala.scalajs.js
import utest.*

object PanelViewsTest extends TestSuite:
  private given ExecutionContext = JSExecutionContext.queue

  private val HallRoom: Room = roomWithReadings(
    "living-room",
    Vector(
      Reading(Gauge.Temperature, 21.5, Now),
      Reading(Gauge.Humidity, 48d, Now),
      Reading(Gauge.Battery, 85d, Now),
      Reading(Gauge.Signal, -62d, Now),
      Reading(Gauge.Age, 10d, Now),
    ),
    mac = "AA:BB:CC:DD:EE:FF",
  )

  private def makeTrend(count: Int, overrides: Map[Int, Double]): Vector[Point] =
    val start = Now - Window.Day.spanMillis
    val step = Window.Day.spanMillis / count.toDouble
    (0 until count).iterator.map { i =>
      Point(start + i * step, overrides.getOrElse(i, 21.0))
    }.toVector

  private def withAppDom[A](
      elementsById: Map[String, FakeNode],
      body: Option[FakeNode] = Some(new FakeNode("body")),
  )(run: => A): A =
    withFakeDom(elementsById = elementsById) {
      val globalThis = js.Dynamic.global.globalThis
      val prevDialog = globalThis.HTMLDialogElement
      globalThis.HTMLDialogElement = js.constructorOf[FakeDialog]
      globalThis.document.body = body.orNull
      try run
      finally globalThis.HTMLDialogElement = prevDialog
    }

  val tests: Tests = Tests {
    test("RoomCard renders raw 24h extrema on >96 samples and fallback text when empty") {
      withFakeDom() {
        val rawTrend = makeTrend(count = 192, overrides = Map(20 -> 11.5, 80 -> 31.2))
        val downsampled = Series.stats(Series.downsample(rawTrend, 96))
        assert(downsampled.exists(s => s.low > 11.5 && s.high < 31.2))

        val card = RoomCard.button(CardData(HallRoom, "#338ced", rawTrend, Now), () => ()).asInstanceOf[FakeNode]
        val range = card.findAll(_.attrs.get("class").contains("trend-range")).headOption.map(_.textContent)
        assert(range == Some("24 h low 11.5°, high 31.2°"))

        val emptyCard = RoomCard.panel(CardData(HallRoom, "#338ced", Vector.empty, Now)).asInstanceOf[FakeNode]
        val emptyRange = emptyCard.findAll(_.attrs.get("class").contains("trend-range")).headOption.map(_.textContent)
        assert(emptyRange == Some("Collecting the last 24 h"))
      }
    }

    test("RoomCard marks battery <= 20% with low class and handles missing battery") {
      withFakeDom() {
        def batteryNode(level: Option[Double]): FakeNode =
          val readings = level.map(v => Reading(Gauge.Battery, v, Now)).toVector :+ Reading(Gauge.Age, 5d, Now)
          val r = roomWithReadings("hall", readings)
          val card = RoomCard.panel(CardData(r, "#338ced", Vector.empty, Now)).asInstanceOf[FakeNode]
          card.findAll(_.attrs.get("title").contains("Battery")).head

        val at20 = batteryNode(Some(20.0))
        val below20 = batteryNode(Some(19.9))
        val above20 = batteryNode(Some(20.1))
        val missing = batteryNode(None)

        assert(at20.attrs.get("class") == Some("battery low"))
        assert(at20.allText == "20%")
        assert(below20.attrs.get("class") == Some("battery low"))
        assert(above20.attrs.get("class") == Some("battery"))
        assert(missing.attrs.get("class") == Some("battery"))
        assert(missing.allText == "–")
      }
    }

    test("RoomCard.button sets spoken aria-label, data-key, freshness class, and click handler; panel is view-only") {
      withFakeDom() {
        var picked = 0
        val buttonCard =
          RoomCard.button(CardData(HallRoom, "#338ced", Vector.empty, Now), () => picked += 1).asInstanceOf[FakeNode]
        assert(buttonCard.tag == "button")
        assert(buttonCard.attrs.get("aria-label") == Some("Living room, 21.5 °C, humidity 48%, Live. Open details."))
        assert(buttonCard.attrs.get(Html.KeyAttribute) == Some(s"room:${HallRoom.id.value}"))
        assert(buttonCard.attrs.get("style") == Some("--accent: #338ced"))
        assert(buttonCard.classList.contains("live"))
        buttonCard.dispatch("click")
        assert(picked == 1)

        val sparse = roomWithReadings("cellar", Vector(Reading(Gauge.Age, 600d, Now)))
        val sparseCard =
          RoomCard.button(CardData(sparse, "#e76624", Vector.empty, Now), () => ()).asInstanceOf[FakeNode]
        assert(
          sparseCard.attrs.get("aria-label") == Some("Cellar, no temperature, no humidity, 10 min ago. Open details.")
        )
        assert(sparseCard.classList.contains("late"))

        val panelCard = RoomCard.panel(CardData(HallRoom, "#338ced", Vector.empty, Now)).asInstanceOf[FakeNode]
        assert(panelCard.tag == "article")
        assert(!panelCard.attrs.contains("aria-label"))
        assert(panelCard.listenerCount("click") == 0)
      }
    }

    test("RoomCard treats non-finite room readings and non-finite trend points as missing") {
      withFakeDom() {
        val nonFiniteRoom = roomWithReadings(
          "attic",
          Vector(
            Reading(Gauge.Temperature, Double.NaN, Now),
            Reading(Gauge.Humidity, Double.PositiveInfinity, Now),
            Reading(Gauge.Battery, Double.NegativeInfinity, Now),
            Reading(Gauge.Age, 10d, Now),
          ),
        )
        val nonFiniteValueTrend = Vector(Point(Now - 60000d, Double.NaN), Point(Now, Double.PositiveInfinity))
        val card =
          RoomCard.button(CardData(nonFiniteRoom, "#338ced", nonFiniteValueTrend, Now), () => ()).asInstanceOf[FakeNode]
        assert(card.attrs.get("aria-label") == Some("Attic, no temperature, no humidity, Live. Open details."))
        assert(card.findAll(_.attrs.get("class").contains("temp-number")).head.textContent == "–")
        val battery = card.findAll(_.attrs.get("title").contains("Battery")).head
        assert(battery.attrs.get("class") == Some("battery"))
        assert(battery.allText == "–")
        assert(
          card.findAll(_.attrs.get("class").contains("trend-range")).head.textContent == "Collecting the last 24 h"
        )
        val trendSvg = card.findAll(_.attrs.get("class").contains("trend")).head
        assert(trendSvg.findAll(_.tag == "path").isEmpty)

        val nonFiniteTimeTrend = Vector(Point(Double.NaN, 20d), Point(Double.PositiveInfinity, 21d))
        val panelCard =
          RoomCard.panel(CardData(nonFiniteRoom, "#338ced", nonFiniteTimeTrend, Now)).asInstanceOf[FakeNode]
        assert(panelCard.findAll(_.attrs.get("class").contains("trend")).head.findAll(_.tag == "path").isEmpty)
      }
    }

    test("DetailView.live renders title id, freshness with mac, four rings, and close button") {
      withFakeDom() {
        var closed = 0
        val nodes = DetailView.live(HallRoom, Now, () => closed += 1).map(_.asInstanceOf[FakeNode])
        assert(nodes.length == 2)
        val header = nodes(0)
        val rings = nodes(1)

        val title = header.findAll(_.tag == "h2").head
        assert(title.id == DetailView.TitleId)
        assert(title.textContent == "Living room")
        assert(header.allText.contains("Live, sensor AA:BB:CC:DD:EE:FF"))

        val closeBtn = header.findAll(_.attrs.get(Html.KeyAttribute).contains("close")).head
        assert(closeBtn.attrs.get("aria-label") == Some("Close"))
        closeBtn.dispatch("click")
        assert(closed == 1)

        assert(rings.findAll(_.attrs.get("class").contains("ring ring-large")).length == 4)
      }
    }

    test("DetailView.chart handles Loading, Failed, Empty, and Ready states with aria-busy and 48-row newest-first cap") {
      withFakeDom() {
        val sel = DashSelection(Some(HallRoom.id), Gauge.Temperature, Window.Day)
        var pickedGauge = Option.empty[Gauge]
        var pickedWindow = Option.empty[Window]
        val actions = ChartActions(g => pickedGauge = Some(g), w => pickedWindow = Some(w))

        def chartCard(snapshot: ChartSnapshot): FakeNode =
          val nodes = DetailView.chart(snapshot, Now, actions).map(_.asInstanceOf[FakeNode])
          assert(nodes.length == 2)
          nodes(1)

        // Loading (empty)
        val loadingEmpty = chartCard(ChartSnapshot(sel, Vector.empty, LoadStatus.Loading))
        assert(loadingEmpty.attrs.get("aria-busy") == Some("true"))
        assert(loadingEmpty.findAll(_.attrs.get("class").contains("chart-note")).map(_.textContent) == Vector("Loading the history."))
        assert(loadingEmpty.findAll(_.tag == "table").isEmpty)

        // Failed with HTTP status and without HTTP status
        val failedHttp = chartCard(ChartSnapshot(sel, Vector.empty, LoadStatus.Failed(LoadFailure(Some(502)))))
        assert(failedHttp.attrs.get("aria-busy") == Some("false"))
        assert(
          failedHttp.findAll(_.attrs.get("class").contains("chart-note")).map(_.textContent) ==
            Vector("The history did not load, HTTP 502.")
        )

        val failedNet = chartCard(ChartSnapshot(sel, Vector.empty, LoadStatus.Failed(LoadFailure(None))))
        assert(failedNet.attrs.get("aria-busy") == Some("false"))
        assert(
          failedNet.findAll(_.attrs.get("class").contains("chart-note")).map(_.textContent) ==
            Vector("The history did not load.")
        )

        // Ready (empty)
        val readyEmpty = chartCard(ChartSnapshot(sel, Vector.empty, LoadStatus.Ready))
        assert(readyEmpty.attrs.get("aria-busy") == Some("false"))
        assert(
          readyEmpty.findAll(_.attrs.get("class").contains("chart-note")).map(_.textContent) ==
            Vector("No samples in this window yet.")
        )

        // Ready with 96 points (> 48 table row cap): newest first, capped at 48 rows
        val start = Now - Window.Day.spanMillis
        val step = Window.Day.spanMillis / 96d
        val points = (0 until 96).iterator.map(i => Point(start + i * step, 10d + i * 0.25)).toVector
        val readyNodes = DetailView.chart(ChartSnapshot(sel, points, LoadStatus.Ready), Now, actions).map(_.asInstanceOf[FakeNode])
        val controls = readyNodes(0)
        val readyCard = readyNodes(1)
        assert(readyCard.attrs.get("aria-busy") == Some("false"))
        assert(readyCard.findAll(_.attrs.get("class").contains("stat")).length == 3)
        assert(readyCard.findAll(_.tag == "svg").nonEmpty)

        val table = readyCard.findAll(_.tag == "table").head
        val caption = table.findAll(_.tag == "caption").head.textContent
        assert(caption == "Temperature, newest first, averaged into 48 rows")
        val rows = table.findAll(_.tag == "tr")
        // 1 header row + 48 data rows
        assert(rows.length == 49)
        val dataValues = rows.tail.map(tr => tr.findAll(_.tag == "td")(1).textContent.toDouble)
        assert(dataValues.head > dataValues.last)

        // Loading with existing points keeps aria-busy="true" while rendering chart & table
        val loadingWithPoints = chartCard(ChartSnapshot(sel, points.take(4), LoadStatus.Loading))
        assert(loadingWithPoints.attrs.get("aria-busy") == Some("true"))
        assert(loadingWithPoints.findAll(_.tag == "table").length == 1)

        // Segmented controls reflect aria-pressed and dispatch callbacks
        val tempBtn = controls.findAll(_.attrs.get(Html.KeyAttribute).contains("gauge:temperature")).head
        val humBtn = controls.findAll(_.attrs.get(Html.KeyAttribute).contains("gauge:humidity")).head
        val weekBtn = controls.findAll(_.attrs.get(Html.KeyAttribute).contains("window:7d")).head
        assert(tempBtn.attrs.get("aria-pressed") == Some("true"))
        assert(humBtn.attrs.get("aria-pressed") == Some("false"))
        humBtn.dispatch("click")
        weekBtn.dispatch("click")
        assert(pickedGauge == Some(Gauge.Humidity))
        assert(pickedWindow == Some(Window.Week))
      }
    }

    test("SummaryView renders populated and empty home summaries") {
      withFakeDom() {
        val warm = roomWithReadings(
          "sun-room",
          Vector(Reading(Gauge.Temperature, 24.5, Now), Reading(Gauge.Humidity, 40d, Now), Reading(Gauge.Age, 5d, Now)),
        )
        val cool = roomWithReadings(
          "cellar",
          Vector(Reading(Gauge.Temperature, 17.5, Now), Reading(Gauge.Humidity, 60d, Now), Reading(Gauge.Age, 5d, Now)),
        )
        val silent = room("attic", temperature = 35d, ageSeconds = 5000d)
        val populated = SummaryView.render(HomeSummary.of(Vector(warm, cool, silent), Now)).asInstanceOf[FakeNode]
        assert(populated.findAll(_.attrs.get("class").contains("summary-number")).head.textContent == "21.0")
        val facts = populated.findAll(_.attrs.get("class").contains("fact-value")).map(_.textContent)
        assert(facts == Vector("50%", "Sun room 24.5°", "Cellar 17.5°", "2 of 3"))

        val empty = SummaryView.render(HomeSummary.of(Vector.empty, Now)).asInstanceOf[FakeNode]
        assert(empty.findAll(_.attrs.get("class").contains("summary-number")).head.textContent == "–")
        val emptyFacts = empty.findAll(_.attrs.get("class").contains("fact-value")).map(_.textContent)
        assert(emptyFacts == Vector("–", "–", "–", "0 of 0"))
      }
    }

    test("PageShell.find requires all five slots and paintFrame updates clock, day, summary, and status") {
      val slotIds = Vector("clock", "day", "summary", "status", "rooms")
      val allSlots = slotIds.map(id => id -> new FakeNode("div")).toMap

      withFakeDom(elementsById = allSlots) {
        val found = PageShell.find()
        assert(found.isDefined)
        val fixedNow = new js.Date(2026, 11, 4, 9, 5, 0, 0).getTime()
        val state = FeedState(Vector(HallRoom), Map.empty, LoadStatus.Ready, Some(fixedNow), fixedNow)
        found.foreach(_.paintFrame(state))
        assert(allSlots("clock").textContent == "09:05")
        assert(allSlots("day").textContent == "Friday 4 December")
        assert(allSlots("summary").findAll(_.attrs.get("class").contains("summary")).length == 1)
        assert(allSlots("status").textContent == "")
      }

      slotIds.foreach { missingId =>
        withFakeDom(elementsById = allSlots - missingId) {
          assert(PageShell.find().isEmpty)
        }
      }
    }

    test("TvPage sets data-count, renders view-only article cards, and updates clock and freshness via injected clock") {
      val t0 = new js.Date(2026, 11, 4, 9, 5, 0, 0).getTime()
      var nowMillis = t0
      val hall = roomWithReadings("hall", Vector(Reading(Gauge.Temperature, 21d, t0), Reading(Gauge.Age, 5d, t0)))
      val loft = roomWithReadings("loft", Vector(Reading(Gauge.Temperature, 19.5, t0), Reading(Gauge.Age, 5d, t0)))
      var currentRooms = Vector.empty[Room]
      var refreshFn: () => Unit = () => ()
      var tickFn: () => Unit = () => ()
      val env = new FakePageEnv()
      env.onSetInterval = (fn, idx) =>
        if idx == 1 then refreshFn = fn
        else if idx == 2 then tickFn = fn

      env.withGlobals {
        val tv = TvPage(
          env.shell,
          rooms = Some(() => Future.successful(Right(currentRooms))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(t0, 21d))))),
          clock = () => nowMillis,
        )
        tv.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.clockEl.textContent == "09:05")
            assert(env.dayEl.textContent == "Friday 4 December")
            assert(env.roomsEl.attrs.get("data-count") == Some("0"))
            assert(env.roomsEl.children.isEmpty)

            currentRooms = Vector(hall, loft)
            refreshFn()
            flushMicrotasks()
          }
          .map { _ =>
            assert(env.roomsEl.attrs.get("data-count") == Some("2"))
            val cards = env.roomsEl.children.toVector
            assert(cards.length == 2)
            assert(cards.forall(_.tag == "article"))
            assert(cards.forall(_.attrs.get("class").contains("card")))
            assert(cards.forall(_.listenerCount("click") == 0))
            assert(cards.forall(_.classList.contains("live")))
            assert(env.roomsEl.findAll(_.tag == "button").isEmpty)

            nowMillis = t0 + 10d * 60d * 1000d
            tickFn()
            assert(env.clockEl.textContent == "09:15")
            assert(env.dayEl.textContent == "Friday 4 December")
            assert(env.roomsEl.children.toVector.forall(_.classList.contains("late")))

            nowMillis = t0 + 35d * 60d * 1000d
            tickFn()
            assert(env.clockEl.textContent == "09:40")
            assert(env.dayEl.textContent == "Friday 4 December")
            assert(env.roomsEl.children.toVector.forall(_.classList.contains("silent")))

            nowMillis = new js.Date(2026, 11, 5, 0, 10, 0, 0).getTime()
            tickFn()
            assert(env.clockEl.textContent == "00:10")
            assert(env.dayEl.textContent == "Saturday 5 December")

            tv.stop()
          }
      }
    }

    test("SheetSlots.find requires a Dialog #sheet plus #sheet-live and #sheet-chart") {
      val dialog = new FakeDialog(asyncClose = false)
      val live = new FakeNode("div")
      val chart = new FakeNode("div")
      val allSheet = Map("sheet" -> dialog, "sheet-live" -> live, "sheet-chart" -> chart)

      withAppDom(elementsById = allSheet) {
        val found = SheetSlots.find()
        assert(found.isDefined)
        assert(found.exists(s => (s.dialog.asInstanceOf[AnyRef] eq dialog) && (s.live.asInstanceOf[AnyRef] eq live) && (s.chart.asInstanceOf[AnyRef] eq chart)))
      }

      Vector("sheet", "sheet-live", "sheet-chart").foreach { missingId =>
        withAppDom(elementsById = allSheet - missingId) {
          assert(SheetSlots.find().isEmpty)
        }
      }

      withAppDom(elementsById = allSheet.updated("sheet", new FakeNode("div"))) {
        assert(SheetSlots.find().isEmpty)
      }
    }

    test("PanelApp.mount routes tv vs dashboard views and fails quietly on null body or incomplete DOM") {
      def pageShellElements: Map[String, FakeNode] =
        Vector("clock", "day", "summary", "status", "rooms").map(id => id -> new FakeNode("div")).toMap

      def sheetElements: Map[String, FakeNode] =
        Map("sheet" -> new FakeDialog(asyncClose = false), "sheet-live" -> new FakeNode("div"), "sheet-chart" -> new FakeNode("div"))

      def runMount(body: Option[FakeNode], elements: Map[String, FakeNode]): (Int, Int) =
        var tvStarts = 0
        var dashStarts = 0
        withAppDom(body = body, elementsById = elements) {
          PanelApp.mount(
            _ => tvStarts += 1,
            (_, _) => dashStarts += 1,
          )
        }
        (tvStarts, dashStarts)

      // data-view="tv" mounts TvPage without requiring SheetSlots
      val tvBody = new FakeNode("body")
      tvBody.setAttribute("data-view", "tv")
      assert(runMount(Some(tvBody), pageShellElements) == (1, 0))

      // Dashboard mode (missing or non-"tv" data-view) mounts DashPage when SheetSlots exist
      val plainBody = new FakeNode("body")
      assert(runMount(Some(plainBody), pageShellElements ++ sheetElements) == (0, 1))

      val dashBody = new FakeNode("body")
      dashBody.setAttribute("data-view", "dash")
      assert(runMount(Some(dashBody), pageShellElements ++ sheetElements) == (0, 1))

      // Null document.body does not throw; falls through to dashboard mode when SheetSlots exist, or fails quietly
      assert(runMount(None, pageShellElements ++ sheetElements) == (0, 1))
      assert(runMount(None, pageShellElements) == (0, 0))

      // Missing PageShell slots fails quietly in both TV and dashboard modes
      assert(runMount(Some(tvBody), pageShellElements - "rooms") == (0, 0))
      assert(runMount(Some(plainBody), (pageShellElements - "clock") ++ sheetElements) == (0, 0))

      // Missing SheetSlots or non-Dialog #sheet fails quietly in dashboard mode
      assert(runMount(Some(plainBody), pageShellElements) == (0, 0))
      assert(runMount(Some(plainBody), pageShellElements ++ sheetElements.updated("sheet", new FakeNode("div"))) == (0, 0))
    }

    test("RoomCard, DetailView.live, and SummaryView render HTML/script payloads as verbatim text without injecting DOM nodes") {
      val payloads = Vector(
        "<img src=x onerror=alert(1)>",
        "<script>alert(1)</script>",
        "\" onclick=\"x",
      )
      val observedIso = new js.Date(Now).toISOString()

      def assertNoInjectedElementsOrHandlers(root: FakeNode): Unit =
        assert(root.findAll(n => n.tag == "script" || n.tag == "img").isEmpty)
        assert(root.findAll(_.attrs.contains("onclick")).isEmpty)

      withFakeDom() {
        payloads.zipWithIndex.foreach { (payload, idx) =>
          val wireRow = SensorRow(
            name = s"$DefaultHub/sensors/xss-$idx",
            display_name = payload,
            mac = payload,
            latest_samples = Seq(
              SampleRow(s"t-$idx", Gauge.Temperature.metric, 21.5, observedIso, "c1"),
              SampleRow(s"h-$idx", Gauge.Humidity.metric, 48d, observedIso, "c1"),
              SampleRow(s"a-$idx", Gauge.Age.metric, 10d, observedIso, "c1"),
            ),
          )
          val room = Room.fromWire(DefaultHub, wireRow)
          assert(room.title == payload)
          assert(room.mac == payload)

          val cardData = CardData(room, "#338ced", Vector.empty, Now)

          val buttonCard = RoomCard.button(cardData, () => ()).asInstanceOf[FakeNode]
          assert(buttonCard.findAll(_.attrs.get("class").contains("card-title")).map(_.textContent) == Vector(payload))
          assert(buttonCard.attrs.get("aria-label") == Some(s"$payload, 21.5 °C, humidity 48%, Live. Open details."))
          assertNoInjectedElementsOrHandlers(buttonCard)

          val panelCard = RoomCard.panel(cardData).asInstanceOf[FakeNode]
          assert(panelCard.findAll(_.attrs.get("class").contains("card-title")).map(_.textContent) == Vector(payload))
          assertNoInjectedElementsOrHandlers(panelCard)

          val detailNodes = DetailView.live(room, Now, () => ()).map(_.asInstanceOf[FakeNode])
          assert(detailNodes.length == 2)
          val detailHeader = detailNodes(0)
          assert(detailHeader.findAll(_.tag == "h2").map(_.textContent) == Vector(payload))
          val freshTextNodes = detailHeader.findAll(_.tag == "#text").map(_.textContent)
          assert(freshTextNodes == Vector(s"Live, sensor $payload"))
          detailNodes.foreach(assertNoInjectedElementsOrHandlers)

          val summary = SummaryView.render(HomeSummary.of(Vector(room), Now)).asInstanceOf[FakeNode]
          val factValues = summary.findAll(_.attrs.get("class").contains("fact-value")).map(_.textContent)
          assert(factValues == Vector("48%", s"$payload 21.5°", s"$payload 21.5°", "1 of 1"))
          assertNoInjectedElementsOrHandlers(summary)
        }
      }
    }
  }

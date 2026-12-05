package com.worxbend.chillmate.platform.panel

import utest.*

object PanelHashTest extends TestSuite:
  val tests: Tests = Tests {
    test("read decodes the room, gauge, and window") {
      val selection = PanelHash.read("#room=hubs%2Fhome%2Fsensors%2Fkitchen&gauge=humidity&window=7d")
      assert(selection == DashSelection(Some(RoomId("hubs/home/sensors/kitchen")), Gauge.Humidity, Window.Week))
    }
    test("read drops empty values and unknown keys") {
      val selection = PanelHash.read("#room=&page_token=abc&window=1h")
      assert(selection == DashSelection(None, Gauge.Temperature, Window.Hour))
    }
    test("read falls back to temperature for a gauge the sheet does not chart") {
      assert(PanelHash.read("gauge=signal").gauge == Gauge.Temperature)
    }
    test("read falls back to 24 hours for an unknown window") {
      assert(PanelHash.read("window=2h").window == Window.Day)
    }
    test("read drops a pair whose escape does not decode") {
      val selection = PanelHash.read("#room=%E0&gauge=battery")
      assert(selection == DashSelection(None, Gauge.Battery, Window.Day))
    }
    test("write encodes the selection in a fixed order") {
      val selection = DashSelection(Some(RoomId("hubs/home/sensors/kitchen")), Gauge.Temperature, Window.Hour)
      assert(PanelHash.write(selection) == "#room=hubs%2Fhome%2Fsensors%2Fkitchen&gauge=temperature&window=1h")
    }
    test("write then read returns the same selection") {
      val selection = DashSelection(Some(RoomId("hubs/a b/sensors/s&1")), Gauge.Battery, Window.Week)
      assert(PanelHash.read(PanelHash.write(selection)) == selection)
    }
  }

package com.worxbend.chillmate.platform.panel

import utest.*

object PanelHashTest extends TestSuite:
  val tests: Tests = Tests {
    test("read decodes the hub, sensor, metric, and window") {
      val selection = PanelHash.read("#hub=hubs%2Fhall&sensor=living&metric=mijia_rssi_dbm&window=7d")
      assert(selection == Selection(Some("hubs/hall"), Some("living"), Some("mijia_rssi_dbm"), Window.Week))
    }
    test("read drops the page token and empty values") {
      val selection = PanelHash.read("#hub=&page_token=abc&sensor=living")
      assert(selection == Selection(None, Some("living"), None, Window.Day))
    }
    test("read falls back to 24 hours for an unknown window") {
      assert(PanelHash.read("window=2h").window == Window.Day)
    }
    test("read drops a pair whose escape does not decode") {
      val selection = PanelHash.read("#hub=%E0&sensor=living")
      assert(selection == Selection(None, Some("living"), None, Window.Day))
    }
    test("write encodes the selection in a fixed order") {
      val selection = Selection(Some("hubs/hall"), Some("living"), None, Window.Hour)
      assert(PanelHash.write(selection) == "#hub=hubs%2Fhall&sensor=living&window=1h")
    }
    test("write then read returns the same selection") {
      val selection = Selection(Some("hubs/a b"), Some("s&1"), Some("m=2"), Window.Week)
      assert(PanelHash.read(PanelHash.write(selection)) == selection)
    }
  }

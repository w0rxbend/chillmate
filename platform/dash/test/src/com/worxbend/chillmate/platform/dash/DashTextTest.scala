package com.worxbend.chillmate.platform.dash

import wvlet.uni.test.UniTest

class DashTextTest extends UniTest:
  test("a ready hub shows the gauge label and value") {
    val hub = HubCard(DashJsonTest.hubName("hubs/hall"), "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))
    val text = DashText.text(DashView.Ready(Vector(hub), false))
    assert(text.contains("    temperature C    23.4"))
  }

  test("an empty dashboard says no hubs are stored") {
    assert(DashText.lines(DashView.Empty) == Vector(DashText.Title, DashText.NoHubs))
  }

  test("a ready dashboard with more pages says so on the last line") {
    assert(DashText.lines(DashView.Ready(Vector.empty, true)) == Vector(DashText.Title, DashText.MorePages))
  }

  test("a problem shows its detail") {
    assert(DashText.sentence(DashFailure.Problem("The resource does not exist.")) == "The resource does not exist.")
  }

  test("a status failure names the HTTP status") {
    assert(DashText.sentence(DashFailure.Status(502)) == "The platform returned HTTP 502.")
  }

  test("an unreachable platform keeps its sentence") {
    assert(DashText.sentence(DashFailure.Unreachable) == "The platform could not be reached.")
  }

  test("a control character in a failure detail is not drawn") {
    val lines = DashText.lines(DashView.Failed(DashFailure.Problem("bad\u001b[2Jname")))
    assert(lines == Vector(DashText.Title, "bad[2Jname"))
  }

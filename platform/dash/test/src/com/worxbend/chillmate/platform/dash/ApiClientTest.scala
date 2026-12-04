package com.worxbend.chillmate.platform.dash

import wvlet.uni.http.Http
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Rx
import wvlet.uni.test.UniTest

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ApiClientTest extends UniTest:
  test("load reads hubs and sensors from the v1 json") {
    val server = ApiClientTest.listen(ApiClientTest.ok)
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      val hallName = DashJsonTest.hubName("hubs/hall")
      val hall = HubCard(hallName, "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))
      assert(view == DashView.Ready(Vector(hall), false))
    finally server.stop()
  }

  test("a missing resource becomes the problem detail") {
    val server = ApiClientTest.listen(_ => ApiClientTest.missing)
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Problem("The resource does not exist.")))
    finally server.stop()
  }

  test("a refused origin is not requested") {
    val view = ApiClient.load("http://user:secret@127.0.0.1:8080")
    assert(view == DashView.Failed(DashFailure.BadOrigin))
  }

object ApiClientTest:
  def ok(request: Request): Response =
    if request.path.contains("/sensors") then json(DashJsonTest.Sensors)
    else if request.path.contains("/v1/hubs") then json(DashJsonTest.Hubs)
    else missing

  def json(body: String): Response =
    Response.ok.withJsonContent(body)

  def missing: Response =
    Response.notFound("""{"detail":"The resource does not exist."}""")

  def listen(handler: Request => Response): wvlet.uni.http.HttpServer =
    val server = Http.server.withPort(0).withRxHandler(request => Rx.single(handler(request))).start()
    val latch = new CountDownLatch(1)
    server.whenReady.run(_ => latch.countDown())
    if !latch.await(10, TimeUnit.SECONDS) then
      server.stop()
      throw IllegalStateException("The platform stand-in did not bind.")
    server

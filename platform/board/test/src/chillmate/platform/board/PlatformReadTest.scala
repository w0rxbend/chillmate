package chillmate.platform.board

import wvlet.uni.http.Http
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Rx
import wvlet.uni.test.UniTest

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PlatformReadTest extends UniTest:
  test("load reads hubs and sensors from the v1 json") {
    val server = PlatformReadTest.listen(PlatformReadTest.ok)
    try
      val view = PlatformRead.load(s"http://127.0.0.1:${server.localPort}")
      val text = BoardFrame.text(view)
      assert(text.contains("hubs/hall"))
      assert(text.contains("living-room"))
      assert(text.contains("23.4"))
      assert(!text.contains("/uni/"))
    finally server.stop()
  }

  test("a missing resource becomes the problem detail") {
    val server = PlatformReadTest.listen(_ => PlatformReadTest.missing)
    try
      val view = PlatformRead.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == BoardView.Failed("The resource does not exist."))
    finally server.stop()
  }

  test("a refused origin is not requested") {
    val view = PlatformRead.load("http://user:secret@127.0.0.1:8080")
    assert(view == BoardView.Failed(OriginChoice.BadOrigin))
  }

object PlatformReadTest:
  def ok(request: Request): Response =
    if request.path.contains("/sensors") then json(BoardJsonTest.Sensors)
    else if request.path.contains("/v1/hubs") then json(BoardJsonTest.Hubs)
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

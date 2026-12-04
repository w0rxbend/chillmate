package chillmate.platform.http

import wvlet.uni.http.Http
import wvlet.uni.http.WebSocketContext
import wvlet.uni.http.WebSocketHandler

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** WebSocket of the same pass count the SSE event carries. Firmware has no socket of its own. */
object ScrapePassSocket:
  val ConnectTimeoutMillis: Long = 5000L

  def handler(completed: Int): WebSocketHandler =
    new WebSocketHandler:
      override def onOpen(ctx: WebSocketContext): Unit =
        ctx.send(completed.toString)
        ctx.close()

  def readCount(url: String): Int =
    val seen = new AtomicReference[Option[String]](None)
    val arrived = new CountDownLatch(1)
    Http.webSocketClient
      .withConnectTimeoutMillis(ConnectTimeoutMillis)
      .connect(url, reader(seen, arrived))
      .toSeq
    waitForCount(seen, arrived)

  private def reader(
      seen: AtomicReference[Option[String]],
      arrived: CountDownLatch
  ): WebSocketHandler =
    new WebSocketHandler:
      override def onTextMessage(ctx: WebSocketContext, message: String): Unit =
        seen.set(Some(message))
        arrived.countDown()
        ctx.close()

  private def waitForCount(seen: AtomicReference[Option[String]], arrived: CountDownLatch): Int =
    val arrivedInTime = arrived.await(ConnectTimeoutMillis, TimeUnit.MILLISECONDS)
    val count = seen.get.flatMap(_.toIntOption)
    if arrivedInTime then count.getOrElse(refuse()) else refuse()

  private def refuse(): Int =
    throw IllegalStateException("The scrape-pass socket sent no count.")

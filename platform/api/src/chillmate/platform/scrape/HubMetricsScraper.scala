package chillmate.platform.scrape

import wvlet.uni.http.HttpSyncClient

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

enum FetchAttempt:
  case Loaded(status: Int, contentType: String, body: Array[Byte])
  case Unreachable
  case OverLimit(status: Int, contentType: String)

trait MetricsFetcher extends AutoCloseable:
  def fetch(url: String): FetchAttempt
  def close(): Unit = ()

object HubMetricsScraper:
  val BodyCap: Int = MetricsRead.MaxBodyBytes

  def syncClient(): HttpSyncClient = MetricsRead.sync()

final class HubMetricsScraper(client: HttpSyncClient) extends MetricsFetcher:
  def fetch(url: String): FetchAttempt =
    MetricsRead.read(client, url) match
      case ReadBody.Text(text) =>
        FetchAttempt.Loaded(200, "text/plain", text.getBytes(StandardCharsets.UTF_8))
      case ReadBody.Invalid =>
        FetchAttempt.OverLimit(200, "text/plain")
      case ReadBody.Status(code) =>
        FetchAttempt.Loaded(code, "", Array.emptyByteArray)

  override def close(): Unit = client.close()

object BodyText:
  def utf8(bytes: Array[Byte]): Option[String] =
    val decoder = StandardCharsets.UTF_8.newDecoder()
    decoder.onMalformedInput(CodingErrorAction.REPORT)
    decoder.onUnmappableCharacter(CodingErrorAction.REPORT)
    try Some(decoder.decode(ByteBuffer.wrap(bytes)).toString)
    catch case _: CharacterCodingException => None

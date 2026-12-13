package com.worxbend.chillmate.platform

import com.worxbend.chillmate.platform.config.AppConfig
import com.worxbend.chillmate.platform.config.DatabaseConfig
import com.worxbend.chillmate.platform.domain.SecureIds
import com.worxbend.chillmate.platform.http.PlatformServer
import com.worxbend.chillmate.platform.scrape.MetricsRead

import java.time.Clock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.postgresql.ds.PGSimpleDataSource
import scala.util.control.NonFatal
import wvlet.uni.design.Design
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response

object Main:
  private val DbConnectTimeoutSeconds: Int = 5
  private val DbSocketTimeoutSeconds: Int = 15
  private val ShutdownWaitSeconds: Long = 15L

  def main(args: Array[String]): Unit =
    val config = AppConfig.load(sys.env)
    val source = dataSource(config.database)
    val client = MetricsRead.sync()
    val stop = new CountDownLatch(1)
    val done = new CountDownLatch(1)
    val hook = shutdownHook(stop, done)
    try
      runWithInterruptTracking(client, ApiDesign.design(config.server, Clock.systemUTC(), new SecureIds, source, client)) {
        () => awaitStop(stop, hook)
      }
    finally done.countDown()

  private def shutdownHook(stop: CountDownLatch, done: CountDownLatch): Thread =
    // Only signals the latch so Uni Design's session shutdown remains the single owner of close order.
    new Thread(
      () =>
        stop.countDown()
        try
          val _ = done.await(ShutdownWaitSeconds, TimeUnit.SECONDS)
        catch case _: InterruptedException => Thread.currentThread().interrupt()
      ,
      "chillmate-shutdown-signal",
    )

  private[platform] def runWithClient(client: HttpSyncClient, design: => Design)(awaitStop: () => Unit): Unit =
    runWithInterruptTracking(client, design) { () =>
      awaitStop()
      Thread.interrupted()
    }

  private[platform] def runWithInterruptTracking(
      client: HttpSyncClient,
      design: => Design,
  )(awaitStop: () => Boolean): Unit =
    val managedClient = new CloseOnceSyncClient(client)
    val interrupted = new AtomicBoolean(false)
    // Defer restoring the interrupt flag until Uni Design session shutdown finishes closing resources.
    try runSession(managedClient, design, interrupted, awaitStop)
    finally if interrupted.get() then Thread.currentThread().interrupt()

  private def runSession(
      managedClient: HttpSyncClient,
      design: => Design,
      interrupted: AtomicBoolean,
      awaitStop: () => Boolean,
  ): Unit =
    try
      design
        .bindInstance[HttpSyncClient](managedClient)
        .run[PlatformServer, Unit] { _ =>
          awaitTrackingInterrupt(interrupted, awaitStop)
        }
    catch
      case failure: Throwable =>
        captureInterrupt(interrupted)
        closeClientSuppressing(managedClient, failure)
        throw failure
    managedClient.close()

  private def awaitTrackingInterrupt(interrupted: AtomicBoolean, awaitStop: () => Boolean): Unit =
    val wasInterrupted =
      try awaitStop()
      finally captureInterrupt(interrupted)
    if wasInterrupted then interrupted.set(true)

  private def captureInterrupt(interrupted: AtomicBoolean): Unit =
    if Thread.interrupted() then interrupted.set(true)

  private[platform] def dataSource(database: DatabaseConfig): PGSimpleDataSource =
    val source = new PGSimpleDataSource()
    source.setServerNames(Array(database.host))
    source.setPortNumbers(Array(database.port))
    source.setDatabaseName(database.name)
    source.setUser(database.user)
    source.setPassword(database.password)
    source.setConnectTimeout(DbConnectTimeoutSeconds)
    source.setSocketTimeout(DbSocketTimeoutSeconds)
    source

  private[platform] def awaitStop(stop: CountDownLatch, hook: Thread): Boolean =
    if !registerShutdownHook(hook) then false
    else
      try
        stop.await()
        false
      catch case _: InterruptedException => true
      finally removeShutdownHook(hook)

  private def registerShutdownHook(hook: Thread): Boolean =
    try
      Runtime.getRuntime.addShutdownHook(hook)
      true
    catch case _: IllegalStateException => false

  private def removeShutdownHook(hook: Thread): Unit =
    try
      val _ = Runtime.getRuntime.removeShutdownHook(hook)
    catch case _: IllegalStateException => ()

  private def closeClientSuppressing(client: HttpSyncClient, primary: Throwable): Unit =
    try client.close()
    catch
      case NonFatal(secondary) =>
        if secondary ne primary then primary.addSuppressed(secondary)

  private final class CloseOnceSyncClient(delegate: HttpSyncClient) extends HttpSyncClient:
    private val closed = new AtomicBoolean(false)

    override def config: HttpClientConfig = delegate.config
    override def send(request: Request): Response = delegate.send(request)
    override def noRetry: HttpSyncClient = delegate.noRetry
    override def withMaxRetry(maxRetry: Int): HttpSyncClient = delegate.withMaxRetry(maxRetry)
    override def withConfig(newConfig: HttpClientConfig): HttpSyncClient = delegate.withConfig(newConfig)
    override def close(): Unit =
      if closed.compareAndSet(false, true) then delegate.close()

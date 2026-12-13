package com.worxbend.chillmate.platform.store

import java.sql.Array as SqlArray
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.concurrent.atomic.AtomicReference
import javax.sql.DataSource
import scala.util.Using
import scala.util.control.NonFatal
import wvlet.uni.control.Fiber

/** JDBC connection, transaction, statement lifecycle, and Fiber cancellation boundary. */
private[store] final class JdbcSession(dataSource: DataSource):
  def transaction[A](body: JdbcSession.Tx => A): A =
    withConnection(tx => runTransaction(tx, body))

  /** Runs a short JDBC-timeout-bounded cleanup transaction even on a cancelled Fiber or interrupted thread. */
  private[store] def uncancelableTransaction[A](body: JdbcSession.Tx => A): A =
    val wasInterrupted = Thread.interrupted()
    try withUncancelableConnection(tx => runTransaction(tx, body))
    finally if wasInterrupted then Thread.currentThread().interrupt()

  /** Runs a single-statement or read-only sequence without opening a write transaction. */
  def readOnly[A](body: JdbcSession.Tx => A): A =
    withConnection { tx =>
      val fetched = body(tx)
      Fiber.checkCancelled()
      fetched
    }

  def queryAll[A](sql: String, bind: PreparedStatement => Unit, read: ResultSet => A): Vector[A] =
    readOnly(tx => selectAll(tx, sql, bind, read))

  def queryOne[A](sql: String, bind: PreparedStatement => Unit, read: ResultSet => A): Option[A] =
    queryAll(sql, bind, read).headOption

  def selectAll[A](
      tx: JdbcSession.Tx,
      sql: String,
      bind: PreparedStatement => Unit,
      read: ResultSet => A,
  ): Vector[A] =
    withStatement(tx, sql) { statement =>
      bind(statement)
      Using.resource(statement.executeQuery()) { resultSet =>
        val rows = Vector.newBuilder[A]
        while resultSet.next() do rows += read(resultSet)
        rows.result()
      }
    }

  def update(tx: JdbcSession.Tx, sql: String)(bind: PreparedStatement => Unit): Int =
    withStatement(tx, sql) { statement =>
      bind(statement)
      statement.executeUpdate()
    }

  def execute(tx: JdbcSession.Tx, sql: String)(bind: PreparedStatement => Unit): Unit =
    val _ = update(tx, sql)(bind)

  def withTextArray[A](tx: JdbcSession.Tx, values: Vector[String])(use: SqlArray => A): A =
    val array = tx.connection.createArrayOf("text", values.toArray[AnyRef])
    Using.resource(array)(use)(using JdbcSession.SqlArrayReleasable)

  private def runTransaction[A](tx: JdbcSession.Tx, body: JdbcSession.Tx => A): A =
    tx.connection.setAutoCommit(false)
    try
      val saved = body(tx)
      if tx.cancelable then Fiber.checkCancelled()
      tx.connection.commit()
      saved
    catch
      case error: Throwable =>
        if error.isInstanceOf[InterruptedException] then Thread.currentThread().interrupt()
        rollback(tx.connection, error)
        throw error

  private def withConnection[A](body: JdbcSession.Tx => A): A =
    Fiber.checkCancelled()
    Using.resource(dataSource.getConnection()) { connection =>
      Fiber.checkCancelled()
      val activeStatement = new AtomicReference[Option[PreparedStatement]](None)
      // Cancel runs off-thread; cancel only the active statement without closing or retaining the connection.
      Fiber.onCancel(() => JdbcSession.cancelActive(activeStatement))
      try body(JdbcSession.Tx(connection, activeStatement))
      finally activeStatement.set(None)
    }

  private def withUncancelableConnection[A](body: JdbcSession.Tx => A): A =
    Using.resource(dataSource.getConnection()) { connection =>
      val activeStatement = new AtomicReference[Option[PreparedStatement]](None)
      body(JdbcSession.Tx(connection, activeStatement, cancelable = false))
    }

  private def withStatement[A](tx: JdbcSession.Tx, sql: String)(use: PreparedStatement => A): A =
    if tx.cancelable then Fiber.checkCancelled()
    Using.resource(tx.connection.prepareStatement(sql)) { statement =>
      if tx.cancelable then tx.activeStatement.set(Some(statement))
      try
        // Re-check after publishing so a cancel that ran before set() still aborts this statement.
        if tx.cancelable then Fiber.checkCancelled()
        use(statement)
      finally if tx.cancelable then tx.activeStatement.set(None)
    }

  private def rollback(connection: Connection, error: Throwable): Unit =
    try connection.rollback()
    catch case NonFatal(cleanup) => error.addSuppressed(cleanup)
end JdbcSession

private[store] object JdbcSession:
  final case class Tx(
      connection: Connection,
      activeStatement: AtomicReference[Option[PreparedStatement]],
      cancelable: Boolean = true,
  )

  private val SqlArrayReleasable: Using.Releasable[SqlArray] =
    (array: SqlArray) => array.free()

  private def cancelActive(activeStatement: AtomicReference[Option[PreparedStatement]]): Unit =
    activeStatement.getAndSet(None).foreach { statement =>
      try statement.cancel()
      catch case _: SQLException => () // The worker thread reports the query outcome.
    }

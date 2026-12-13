package com.worxbend.chillmate.platform.store

import java.sql.Array as SqlArray
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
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
    readOnly(tx => selectOne(tx, sql, bind, read))

  def selectAll[A](
      tx: JdbcSession.Tx,
      sql: String,
      bind: PreparedStatement => Unit,
      read: ResultSet => A,
  ): Vector[A] =
    tx.withActiveStatement(sql) { statement =>
      bind(statement)
      Using.resource(statement.executeQuery()) { resultSet =>
        val rows = Vector.newBuilder[A]
        while resultSet.next() do rows += read(resultSet)
        rows.result()
      }
    }

  def selectOne[A](
      tx: JdbcSession.Tx,
      sql: String,
      bind: PreparedStatement => Unit,
      read: ResultSet => A,
  ): Option[A] =
    tx.withActiveStatement(sql) { statement =>
      bind(statement)
      Using.resource(statement.executeQuery()) { resultSet =>
        if resultSet.next() then Some(read(resultSet)) else None
      }
    }

  def update(tx: JdbcSession.Tx, sql: String)(bind: PreparedStatement => Unit): Int =
    tx.withActiveStatement(sql) { statement =>
      bind(statement)
      statement.executeUpdate()
    }

  def execute(tx: JdbcSession.Tx, sql: String)(bind: PreparedStatement => Unit): Unit =
    val _ = update(tx, sql)(bind)

  def executeBatch[A](tx: JdbcSession.Tx, sql: String, rows: Vector[A])(bind: (PreparedStatement, A) => Unit): Unit =
    if rows.nonEmpty then
      tx.withActiveStatement(sql) { statement =>
        rows.foreach { row =>
          bind(statement, row)
          statement.addBatch()
        }
        val _ = statement.executeBatch()
      }

  def withTextArray[A](tx: JdbcSession.Tx, values: Vector[String])(use: SqlArray => A): A =
    val array = tx.connection.createArrayOf("text", values.toArray[AnyRef])
    Using.resource(array)(use)(using JdbcSession.SqlArrayReleasable)

  private def runTransaction[A](tx: JdbcSession.Tx, body: JdbcSession.Tx => A): A =
    tx.connection.setAutoCommit(false)
    try
      val saved = body(tx)
      tx.checkCancelled()
      tx.connection.commit()
      saved
    catch
      case error: Throwable =>
        // Clear interrupt before rollback so JDBC cleanup runs uninterrupted, then re-flag for withOpenConnection.
        val wasInterrupted = clearInterrupt(error)
        try rollback(tx.connection, error)
        finally if wasInterrupted then Thread.currentThread().interrupt()
        throw error

  private def withConnection[A](body: JdbcSession.Tx => A): A =
    Fiber.checkCancelled()
    withOpenConnection { connection =>
      Fiber.checkCancelled()
      val activeStatement = new AtomicReference[Option[JdbcSession.StatementHandle]](None)
      // Cancel runs off-thread; cancel only the active statement without closing or retaining the connection.
      Fiber.onCancel(() => JdbcSession.cancelActive(activeStatement))
      try body(JdbcSession.cancelableTx(connection, activeStatement))
      finally activeStatement.set(None)
    }

  private def withUncancelableConnection[A](body: JdbcSession.Tx => A): A =
    withOpenConnection(connection => body(JdbcSession.uncancelableTx(connection)))

  private def withOpenConnection[A](use: Connection => A): A =
    var restoreInterrupt = false
    try
      Using.resource(dataSource.getConnection()) { connection =>
        try use(connection)
        catch
          case error: Throwable =>
            if clearInterrupt(error) then restoreInterrupt = true
            throw error
        finally if Thread.interrupted() then restoreInterrupt = true
      }
    catch
      case interrupted: InterruptedException =>
        restoreInterrupt = true
        throw interrupted
    finally if restoreInterrupt then Thread.currentThread().interrupt()

  private def clearInterrupt(error: Throwable): Boolean =
    // Call Thread.interrupted() first so the flag is cleared even when error is InterruptedException.
    val cleared = Thread.interrupted()
    error match
      case _: InterruptedException => true
      case _                       => cleared

  private def rollback(connection: Connection, error: Throwable): Unit =
    try connection.rollback()
    catch
      case NonFatal(cleanup) =>
        if cleanup ne error then error.addSuppressed(cleanup)
end JdbcSession

private[store] object JdbcSession:
  final class Tx private[JdbcSession] (
      private[store] val connection: Connection,
      private val activeStatement: Option[AtomicReference[Option[StatementHandle]]],
  ):
    private[store] def checkCancelled(): Unit =
      if activeStatement.isDefined then Fiber.checkCancelled()

    private[store] def withActiveStatement[A](sql: String)(use: PreparedStatement => A): A =
      checkCancelled()
      activeStatement match
        case None =>
          Using.resource(connection.prepareStatement(sql))(use)
        case Some(slot) =>
          Using.resource(new StatementHandle(connection.prepareStatement(sql))) { handle =>
            slot.set(Some(handle))
            try
              // Re-check after publishing so a cancel that ran before set() still aborts this statement.
              Fiber.checkCancelled()
              use(handle.statement)
            finally slot.set(None)
          }
  end Tx

  private final class StatementHandle(val statement: PreparedStatement) extends AutoCloseable:
    private val lock = new Object
    private var closed = false

    def cancel(): Unit =
      lock.synchronized {
        if !closed then statement.cancel()
      }

    def close(): Unit =
      lock.synchronized {
        if !closed then
          closed = true
          statement.close()
      }

  private def cancelableTx(
      connection: Connection,
      activeStatement: AtomicReference[Option[StatementHandle]],
  ): Tx =
    new Tx(connection, Some(activeStatement))

  private def uncancelableTx(connection: Connection): Tx =
    new Tx(connection, None)

  private val SqlArrayReleasable: Using.Releasable[SqlArray] =
    (array: SqlArray) => array.free()

  private def cancelActive(activeStatement: AtomicReference[Option[StatementHandle]]): Unit =
    activeStatement.getAndSet(None).foreach { handle =>
      try handle.cancel()
      catch case NonFatal(_) => () // The worker thread reports the query outcome.
    }

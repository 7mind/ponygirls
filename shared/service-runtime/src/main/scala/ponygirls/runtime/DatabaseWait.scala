package ponygirls.runtime

import java.sql.{Connection, SQLException}
import java.util.concurrent.{CompletableFuture, Executor, TimeUnit, TimeoutException}
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*
import scala.util.Using
import scala.util.control.NonFatal

/** A start waits, bounded, until PostgreSQL accepts queries: a new connection through the production login, then
  * `SELECT 1` returns a row. One monotonic deadline bounds every sleep, credential read, login and probe; a state that
  * passes by itself ([[JdbcTransient.connection]]) is waited out, any other failure ends the wait at once. Report lines
  * carry codes only. The connection whose probe was answered is closed ([[await]]), or it is handed to a start that
  * reads the database before it has a pool, so that the start logs in once for both ([[connection]]); such a start
  * bounds the session as the pool bounds one before it reads ([[reset]]). */
object DatabaseWait {
  val defaultBound: FiniteDuration = 120.seconds
  /** The accepted `startWaitMs` range; its lower end leaves the first attempt its [[minimumAttempt]]. */
  val minimumBound: FiniteDuration = 1.second
  val maximumBound: FiniteDuration = 1.hour
  val interval: FiniteDuration = 1.second
  /** A login starts only with this much time left (the shortest login timeout written); less is slept away. */
  val minimumAttempt: FiniteDuration = 100.millis
  /** The probe runs only with this much time left. */
  private val minimumProbe = 1.milli
  private val Probe = "SELECT 1"
  private val TimeoutCode = "database-wait-timeout"
  private val UnavailableCode = "database-unavailable"
  private val direct: Executor = _.run()
  private[runtime] val systemNanos: () => Long = () => System.nanoTime()
  private[runtime] val threadSleep: FiniteDuration => Unit = pause => TimeUnit.NANOSECONDS.sleep(pause.toNanos)

  private enum Attempt {
    /** The probe was answered on `connection`: closed by the attempt, or open for the wait that hands it over. */
    case Ready(connection: Connection)
    case Waited(sqlState: String)
    /** The deadline came first: no time left to log in or to probe, or the caller stopped waiting. */
    case Expired
  }

  /** The connection of one attempt. Once its caller stops waiting (deadline or interrupt) it is aborted, which closes its
    * socket whatever the driver is blocked in, and a connection that arrives later is refused. */
  private final class Watch {
    private var connection: Option[Connection] = None
    private var ended = false
    def attach(opened: Connection): Boolean = synchronized {
      if (!ended) connection = Some(opened)
      !ended
    }
    def end(): Unit = synchronized {
      ended = true
      connection.foreach(c => try c.abort(direct) catch { case NonFatal(_) => () })
    }
  }

  /** A configured `startWaitMs` in the accepted range. */
  def startWait(milliseconds: Long): Option[FiniteDuration] =
    Option.when(milliseconds >= minimumBound.toMillis && milliseconds <= maximumBound.toMillis)(milliseconds.millis)

  /** Returns once the database accepts queries; at the bound throws `JdbcFailure("database-wait-timeout", last waited
    * SQLSTATE)`, on any other database refusal `JdbcFailure("database-unavailable", SQLSTATE)` at once. `report` gets
    * `database-wait code=jdbc-<SQLSTATE>` for the first waited failure and `database-wait ready seconds=<n>` after a wait.
    * An interrupt (cancellation) aborts the attempt in flight and ends the wait with `InterruptedException`. */
  def await(config: JdbcConfig, bound: FiniteDuration, report: String => Unit): Unit =
    await(config, bound, report, JdbcConnectionFactory.driverManager, systemNanos, threadSleep)

  private[runtime] def await(config: JdbcConfig, bound: FiniteDuration, report: String => Unit, factory: JdbcConnectionFactory,
      monotonicNanos: () => Long, sleep: FiniteDuration => Unit): Unit = {
    waited(config, bound, report, factory, monotonicNanos, sleep, handOver = false)
    ()
  }

  /** [[await]], but the connection whose probe was answered is not closed: it is returned, for a start that reads the
    * database before it has a pool and so needs no login of its own for that. From then on it is the caller's, to use and
    * to close. It is the production login's, in autocommit, and has run the probe and nothing else; its socket timeout is
    * the configured one, as a pooled connection's (the login's own was at most the time the wait had left). A wait that
    * ends in any other way returns no connection and leaves none open: at the bound and on an interrupt the connection
    * of the attempt in flight is aborted, on a refusal its attempt has closed it, and one whose probe was answered after
    * the deadline is closed here, as is the one answered in time when `report` throws. The waiting, its bound, its
    * failures and its report lines are [[await]]'s. */
  def connection(config: JdbcConfig, bound: FiniteDuration, report: String => Unit): Connection =
    connection(config, bound, report, JdbcConnectionFactory.driverManager, systemNanos, threadSleep)

  private[runtime] def connection(config: JdbcConfig, bound: FiniteDuration, report: String => Unit, factory: JdbcConnectionFactory,
      monotonicNanos: () => Long, sleep: FiniteDuration => Unit): Connection =
    waited(config, bound, report, factory, monotonicNanos, sleep, handOver = true)

  /** Bounds the session of a connection that [[connection]] returned, before the unit of work its caller runs on it,
    * as the pool's reset bounds the session of a connection it hands a unit: the reset's statement for the statement,
    * lock and idle-in-transaction timeouts ([[ServerTimeout.tightenSession]]; without the reset's `DISCARD ALL`, a session
    * that has run the probe alone having nothing to discard), with the three bounds of `limits`, none set above what the
    * role or the database gives the session. The statement has the reset's own cap, a quarter of the acquisition budget
    * that `limits` gives a pool and at least 250 ms: at the cap the pool's watchdog aborts the connection, whatever it
    * waits for, and a statement that ends after the cap is not accepted either. Then every read of an answer has the
    * socket timeout again that the connection came with (the configured one, as [[connection]] hands it over). Once,
    * on this connection: nothing is tried again and no other session is opened.
    * A statement that fails, is aborted or ends late throws what an acquisition threw whose resets failed,
    * `JdbcFailure("connection-unavailable", the statement's SQLSTATE if it had one)`; the connection is then good for
    * nothing but to be closed, by its caller. */
  def reset(connection: Connection, limits: JdbcLimits): Unit = {
    val until = System.nanoTime() + JdbcTransactionEngine.Acquisition(JdbcTransactionEngine.acquisitionBudget(limits.connectTimeout)).resetCap.toNanos
    def left: Long = until - System.nanoTime()
    // Armed until the statement has ended in time or the watchdog has aborted the connection: exactly one of the two.
    val armed = new AtomicBoolean(true)
    val cancel = JdbcTransactionEngine.scheduledWatchdog.arm(left.nanos, () => if (armed.compareAndSet(true, false)) { try connection.abort(direct) catch { case NonFatal(_) => () } })
    try {
      val socketTimeout = connection.getNetworkTimeout
      connection.setNetworkTimeout(direct, math.max(1L, TimeUnit.NANOSECONDS.toMillis(left + 999999L)).toInt)
      Using.resource(connection.prepareStatement(ServerTimeout.tightenSession(ServerTimeout.Statement, ServerTimeout.Lock, ServerTimeout.IdleInTransaction))) { statement =>
        statement.setLong(1, limits.statementTimeout.toMillis); statement.setLong(2, limits.lockTimeout.toMillis); statement.setLong(3, limits.idleTransactionTimeout.toMillis)
        Using.resource(statement.executeQuery())(rows => while (rows.next()) ())
      }
      if (!armed.compareAndSet(true, false) || left < 0) throw JdbcFailure(JdbcTransactionEngine.UnavailableCode, None)
      connection.setNetworkTimeout(direct, socketTimeout)
    } catch {
      case failure: JdbcFailure => throw failure
      case error: SQLException => throw JdbcFailure(JdbcTransactionEngine.UnavailableCode, Option(error.getSQLState).filter(_.matches("[A-Z0-9]{5}")))
    } finally cancel()
  }

  /** Closes a connection that was handed over by its attempt and does not reach the wait's caller. */
  private def discard(connection: Connection): Unit = try connection.close() catch { case NonFatal(_) => () }

  /** The wait. `handOver`: the attempt whose probe was answered leaves its connection open, and the wait returns it
    * ([[connection]]); otherwise every attempt closes its own, and what is returned is closed ([[await]]). */
  private def waited(config: JdbcConfig, bound: FiniteDuration, report: String => Unit, factory: JdbcConnectionFactory,
      monotonicNanos: () => Long, sleep: FiniteDuration => Unit, handOver: Boolean): Connection = {
    config.validate()
    require(bound >= minimumBound && bound <= maximumBound, "invalid database wait bound")
    Class.forName("org.postgresql.Driver")
    val start = monotonicNanos()
    val deadline = start + bound.toNanos
    def remaining: FiniteDuration = (deadline - monotonicNanos()).nanos
    /** Runs on the attempt's own thread: the credential read, the login and the probe, each only with time left. */
    def probe(watch: Watch): Either[Throwable, Attempt] = try {
      val password = CredentialFile.read(config.passwordFile)
      val left = remaining
      if (left < minimumAttempt) Right(Attempt.Expired)
      else {
        val limits = config.limits
        val login = (limits.connectTimeout min left) max minimumAttempt
        // Set once the attempt hands its connection over: every other connection of an attempt is closed by it.
        var handed = false
        Using.resource(JdbcTransactionEngine.login(config, factory, password, java.math.BigDecimal.valueOf(login.toMillis, 3).toPlainString,
            limits.connectTimeout min left, limits.socketTimeout min left)) { connection =>
          if (!watch.attach(connection) || remaining < minimumProbe) Right(Attempt.Expired)
          else {
            val row = Using.resource(connection.createStatement())(statement => Using.resource(statement.executeQuery(Probe))(_.next()))
            if (!row) Left(JdbcFailure(UnavailableCode, None))
            else {
              if (handOver) {
                // The login bounded its reads by the time the wait had left; the caller's reads have the configured bound.
                connection.setNetworkTimeout(direct, (JdbcTransactionEngine.wholeSeconds(limits.socketTimeout) * 1000L).toInt)
                handed = true
              }
              Right(Attempt.Ready(connection))
            }
          }
        }(using connection => if (!handed) connection.close())
      }
    } catch {
      case error: SQLException =>
        Option(error.getSQLState).filter(_.matches("[A-Z0-9]{5}")) match {
          case Some(state) if JdbcTransient.connection(state) => Right(Attempt.Waited(state))
          case state => Left(JdbcFailure(UnavailableCode, state))
        }
      case NonFatal(error) => Left(error)
    }
    /** Waits for one attempt until the deadline; a result that arrives after it does not count. */
    def attempt(): Attempt = {
      val watch = new Watch
      val outcome = new CompletableFuture[Either[Throwable, Attempt]]()
      Thread.ofPlatform().daemon().name("database-wait").start(() => { outcome.complete(probe(watch)); () })
      val result = try outcome.get(math.max(0L, deadline - monotonicNanos()), TimeUnit.NANOSECONDS) catch {
        case _: TimeoutException => watch.end(); Right(Attempt.Expired)
        case interrupted: InterruptedException => watch.end(); throw interrupted
      }
      result match {
        case Right(Attempt.Ready(connection)) if monotonicNanos() > deadline =>
          if (handOver) discard(connection)
          Attempt.Expired
        case Right(attempt) => attempt
        case Left(error) => throw error
      }
    }
    @annotation.tailrec def loop(last: Option[String]): Connection = {
      val left = remaining
      if (left < minimumAttempt) {
        if (left > Duration.Zero) sleep(left)
        throw JdbcFailure(TimeoutCode, last)
      }
      attempt() match {
        case Attempt.Ready(connection) =>
          try { if (last.nonEmpty) report(s"database-wait ready seconds=${(monotonicNanos() - start).nanos.toSeconds}") }
          catch { case error: Throwable => if (handOver) discard(connection); throw error }
          connection
        case Attempt.Expired => loop(last)
        case Attempt.Waited(state) =>
          if (last.isEmpty) report(s"database-wait code=jdbc-$state")
          val pause = remaining min interval
          if (pause > Duration.Zero) sleep(pause)
          loop(Some(state))
      }
    }
    loop(None)
  }
}

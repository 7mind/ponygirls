package manure.storage.postgres

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import java.sql.{Connection,SQLException}
import manure.{Config,DomainError,Jdbc,Require,RootDirectories}
import manure.storage.RootLease
import ponygirls.runtime.{DatabaseWait,JdbcFailure}
import ponygirls.runtime.StartFailure.stage
import scala.util.control.NonFatal

/** Dedicated, non-reconnecting session, not a borrow from the metadata pool. Payload units can commit even
  * while their caller holds the metadata admission and transaction lock. The session that holds the namespace
  * lock is the only one that can perform payload work; a lost session cannot resume on an unlocked connection. */
private[manure] final class PostgresPayloadSession(config: Config):
  import PostgresPayloadSession.*

  private var active: Option[Connection] = None
  private def attach(c: Connection): Unit = synchronized {
    Require(active.isEmpty,"unavailable")
    DatabaseWait.reset(c,config.database.limits)
    Require(Jdbc.rows(c,"SELECT pg_try_advisory_lock(?,?)",LockClass,LockNamespace)(_.getBoolean(1)) == Vector(true),
      "payload-store-locked")
    c.setAutoCommit(false)
    active = Some(c)
  }
  private def detach(c: Connection): Unit = synchronized {
    if active.contains(c) then active = None
    sanitized(c.close())
  }
  def lease: Resource[IO,RootLease] =
    Resource.make(stage("database-wait",IO.blocking(DatabaseWait.connection(config.database,config.databaseStartWait,
      line => System.err.println("manure " + line)))))(c => IO.blocking(detach(c)))
      .evalTap(c => stage("payload-store",IO.blocking(sanitized(attach(c))))) *>
      Resource.make(IO(RootLease.processLocal()))(RootDirectories.close)

  def unit[A](write: Boolean)(body: Connection => A): A = synchronized {
    val c = active.getOrElse(throw DomainError("unavailable"))
    sanitized {
      try
        if write then Jdbc.exec(c,"SET LOCAL synchronous_commit = on")
        val result = body(c)
        c.commit()
        result
      catch case NonFatal(error) =>
        try c.rollback() catch case _: SQLException => () // Keep the primary outcome, never the driver's diagnostics.
        throw error
    }
  }

private object PostgresPayloadSession:
  // The two-int advisory lock space is distinct from the ledger's and metadata writer's bigint locks.
  private val LockClass = 0x4d4e5552 // MNUR
  private val LockNamespace = 0x5041594c // PAYL
  private def sanitized[A](body: => A): A =
    try body catch case error: SQLException =>
      throw JdbcFailure("database-unavailable",Option(error.getSQLState).filter(_.matches("[A-Z0-9]{5}")))

package manure

import cats.effect.IO
import java.sql.Connection

trait JdbcTransactions:
  def transaction[A](body: Connection => A): IO[A]
  /** The background admission's transactions (restart-robustness spec §5); without one, these. */
  def background: JdbcTransactions = this

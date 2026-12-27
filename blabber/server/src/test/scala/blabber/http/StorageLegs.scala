package blabber.http

import blabber.support.PostgresAdapter
import cats.effect.{IO, Resource}

/** The storage composition a contract of the storage's own pieces runs on (`blabber.storage.BlabberStorage`): the
  * hand-written in-memory one, or the PostgreSQL one on an owned database. The routes of a case stand on its backend,
  * as `Main`'s stand on the storage it builds. */
trait StorageLeg {
  def label: String
  /** How long one case on this leg may run (owner decision Q297). */
  def bound: scala.concurrent.duration.FiniteDuration = blabber.support.ChatSuite.Bound
  /** Whether the storage goes on retaining an account id after retention has deleted the last row of chat data that
    * named it. The port says "at least while" (`blabber.storage.BlabberStorage.accounts`, owner decision Q294): the
    * in-memory composition and PostgreSQL release such an id, a store that records each named account once keeps
    * it. */
  def keepsIdentities: Boolean = false
  /** Whether the storage's accounts tell the time by the routes' clock, which a case moves ([[TestClock]]). Only the
    * in-memory composition does: a store on a server tells its own time. */
  def movesStoreClock: Boolean = false
  def backend: Resource[IO, Backend]
  /** A backend on which no second unit of work of the store can begin while one is open. In memory that is the
    * composition as it is (its one lock); on PostgreSQL a pool of one connection, where a unit that asked for a
    * second transaction would wait for its own connection until the pool's queue refuses it. */
  def exclusive: Resource[IO, Backend]
}
object MemoryLeg extends StorageLeg {
  val label = "memory"
  override val movesStoreClock = true
  val backend: Resource[IO, Backend] = Resource.pure(Backend.memory)
  val exclusive: Resource[IO, Backend] = backend
}
object PostgresLeg extends StorageLeg {
  val label = "postgres"
  def backend: Resource[IO, Backend] = PostgresAdapter.database(PostgresAdapter.config).map(Backend.postgres(_))
  def exclusive: Resource[IO, Backend] = {
    val config = PostgresAdapter.config
    PostgresAdapter.database(config.copy(limits = config.limits.copy(maxConnections = 1))).map(Backend.postgres(_))
  }
}

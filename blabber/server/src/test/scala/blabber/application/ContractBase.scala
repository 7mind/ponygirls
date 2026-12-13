package blabber.application

import blabber.domain.*
import blabber.support.*
import cats.effect.IO

/** The behavioural contract of the service, written once and run against every [[StoreAdapter]]: the hand-written
  * in-memory store and the production PostgreSQL store. */
abstract class ContractBase(protected val adapter: StoreAdapter) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = adapter.bound
  /** A case that the leg declares a bound for has that bound: the test whose name is that case's with this leg's
    * label, and no other. Every other case has the leg's. */
  override protected def boundOf(name: String): scala.concurrent.duration.FiniteDuration =
    adapter.bounds.collectFirst { case (declared, own) if name == s"$declared [${adapter.label}]" => own }.getOrElse(adapter.bound)
  def check(name: String)(body: World => IO[Unit]): Unit = checkWith(name, Fixtures.limits)(body)
  def checkWith(name: String, limits: Limits)(body: World => IO[Unit]): Unit =
    test(s"$name [${adapter.label}]") { run(adapter.store.use(store => World.create(store, limits).flatMap(body))) }
  /** A service whose setting refuses administrators the reading of others' direct messages. */
  def checkWithoutOthersDirect(name: String)(body: World => IO[Unit]): Unit =
    test(s"$name [${adapter.label}]") {
      run(adapter.store.use(store => World.create(store, store, Fixtures.limits, PostLimiter.Capacity, othersDirectAllowed = false).flatMap(body)))
    }
  /** A service with the given indexing answers and embedding client; `othersDirectAllowed`: the service's setting. */
  def checkSearch(name: String, setup: SearchSetup, othersDirectAllowed: Boolean)(body: World => IO[Unit]): Unit =
    test(s"$name [${adapter.label}]") {
      run(adapter.store.use(store => World.create(store, store, Fixtures.limits, PostLimiter.Capacity, othersDirectAllowed, setup).flatMap(body)))
    }
  def label: String = adapter.label
  /** A store with a test store of the case's own (`inside`) where the adapter puts it ([[StoreAdapter.around]]): the
    * store a world of the case stands on, and that test store. */
  def around[S <: blabber.storage.ChatStore](inside: blabber.storage.ChatStore => S): cats.effect.Resource[IO, (blabber.storage.ChatStore, S)] = adapter.around(inside)
  /** A world on a store of its own, beside the test's. */
  def fresh[A](body: World => IO[A]): IO[A] = fresh(SearchSetup.lexical, othersDirectAllowed = true)(body)
  def fresh[A](setup: SearchSetup, othersDirectAllowed: Boolean)(body: World => IO[A]): IO[A] =
    adapter.store.use(store => World.create(store, store, Fixtures.limits, PostLimiter.Capacity, othersDirectAllowed, setup).flatMap(body))
  /** A world on a store of its own whose index follows `indexing`. */
  def freshIndexing[A](indexing: ponygirls.auth.IndexingPolicy)(body: World => IO[A]): IO[A] =
    adapter.store(indexing).use(store => World.create(store, Fixtures.limits).flatMap(body))
  /** The service's time and limits over the same store, for what a second process or a restart sees. */
  def restarted(world: World): IO[World] = World.create(world.store, Fixtures.limits)

  def seqs(messages: Vector[Message]): Vector[Int] = messages.map(_.seq)
  def bodies(messages: Vector[Message]): Vector[String] = messages.map(_.body)
  /** The handle of the participant that posted or caused a message. */
  def from(message: Message): Option[String] = message.sender.map(_.handle)
}

abstract class ChatContract(adapter: StoreAdapter) extends ContractBase(adapter)
  with AttachContract with DetachContract with PostContract with VisibilityContract with PullContract with LimitsContract with RetentionContract
  with PeopleContract with ArchiveContract with HistoryContract with RoomListContract with OutlookContract with RefusalContract with SearchContract

final class MemoryChatSuite extends ChatContract(MemoryAdapter)
final class PostgresChatSuite extends ChatContract(PostgresAdapter)
/** On the store that reads a pull's answer in one state and writes its acknowledgement later, with others
  * ([[blabber.support.BatchingPullStore]]): the callers of a pull rely on nothing beyond what the port says. */
final class BatchingChatSuite extends ChatContract(BatchingAdapter)
/** On Blabber's storage on ClickHouse (`blabber.storage.clickhouse`), under the bound that leg declares. */
final class ClickHouseChatSuite extends ChatContract(ClickHouseAdapter)

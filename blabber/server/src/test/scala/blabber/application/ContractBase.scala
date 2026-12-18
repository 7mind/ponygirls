package blabber.application

import blabber.domain.*
import blabber.support.*
import cats.effect.IO

/** The behavioural contract of the service, written once and run against every [[StoreAdapter]]. */
abstract class ContractBase(leg: ChatLeg) extends ChatSpec(leg) {
  /** A case that the leg declares a bound for has that bound: the test whose name is that case's with this leg's
    * label, and no other. Every other case has the leg's. */
  override protected def boundOf(adapter: StoreAdapter, name: String): scala.concurrent.duration.FiniteDuration =
    adapter.bounds.collectFirst { case (declared, own) if name == s"$declared [${adapter.label}]" => own }.getOrElse(adapter.bound)
  def check(name: String)(body: World => IO[Unit]): Unit = checkWith(name, Fixtures.limits)(body)
  def checkWith(name: String, limits: Limits)(body: World => IO[Unit]): Unit =
    onStore(name)(adapter => adapter.store.use(store => World.create(store, limits).flatMap(body)))
  /** A service whose setting refuses administrators the reading of others' direct messages. */
  def checkWithoutOthersDirect(name: String)(body: World => IO[Unit]): Unit =
    checkSearch(name, SearchSetup.lexical, othersDirectAllowed = false)(body)
  /** A service with the given indexing answers and embedding client; `othersDirectAllowed`: the service's setting. */
  def checkSearch(name: String, setup: SearchSetup, othersDirectAllowed: Boolean)(body: World => IO[Unit]): Unit =
    onStore(name) { adapter =>
      adapter.store.use(store => World.create(store, store, Fixtures.limits, PostLimiter.Capacity, othersDirectAllowed, setup).flatMap(body))
    }
  /** A world on a store of its own, beside the test's. */
  def fresh[A](adapter: StoreAdapter)(body: World => IO[A]): IO[A] =
    adapter.store.use(store => World.create(store, Fixtures.limits).flatMap(body))
  /** A world on a store of its own whose index follows `indexing`. */
  def freshIndexing[A](adapter: StoreAdapter, indexing: ponygirls.auth.IndexingPolicy)(body: World => IO[A]): IO[A] =
    adapter.store(indexing).use(store => World.create(store, Fixtures.limits).flatMap(body))
  /** The service's time and limits over the same store, for what a second process or a restart sees. */
  def restarted(world: World): IO[World] = World.create(world.store, Fixtures.limits)

  def seqs(messages: Vector[Message]): Vector[Int] = messages.map(_.seq)
  def bodies(messages: Vector[Message]): Vector[String] = messages.map(_.body)
  /** The handle of the participant that posted or caused a message. */
  def from(message: Message): Option[String] = message.sender.map(_.handle)
}

abstract class ChatContract(leg: ChatLeg) extends ContractBase(leg)
  with AttachContract with DetachContract with PostContract with VisibilityContract with PullContract with LimitsContract with RetentionContract
  with PeopleContract with ArchiveContract with HistoryContract with RoomListContract with OutlookContract with RefusalContract with SearchContract

final class MemoryChatSuite extends ChatContract(ChatLeg.Memory)
final class PostgresChatSuite extends ChatContract(ChatLeg.Postgres)
/** On the store that reads a pull's answer in one state and writes its acknowledgement later, with others
  * ([[blabber.support.BatchingPullStore]]): the callers of a pull rely on nothing beyond what the port says. */
final class BatchingChatSuite extends ChatContract(ChatLeg.Batching)
/** On Blabber's storage on ClickHouse (`blabber.storage.clickhouse`), under the bound that leg declares. */
final class ClickHouseChatSuite extends ChatContract(ChatLeg.ClickHouse)

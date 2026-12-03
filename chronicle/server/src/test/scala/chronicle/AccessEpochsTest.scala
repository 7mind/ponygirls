package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID

/** The archive's epochs on both stores (AccessEpochs; slice F4 of the storage ports): both only grow; the security epoch
  * advances with a membership, a user, a purge, a deleted generation and an owner's indexing choice; the indexing epoch
  * with that choice alone; a choice that switches nothing, a read and new content advance neither. The changes are made
  * through the stores' hooks until the accounts have a port (slice F5). Not here until then: a deleted session and a
  * session's update, which PostgresRunAuthorizationTest and PersistentBrowserSessionTest hold on PostgreSQL; a start's
  * effect is ArchiveLifecycleContract's. By how much a change advances an epoch is each store's own and no case's.
  * A third store, on ClickHouse, runs the cases whose parts it has (StorePart). */
abstract class AccessEpochsContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import ArchiveStateFixtures.*
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def epochs(s: ContractStore): (Long,Long) = (s.epochs.security(),s.epochs.indexing())
  /** `change` advances the security epoch and leaves the indexing epoch. */
  private def secures(s: ContractStore,what: String)(change: => Unit): Unit = {
    val (security,indexing)=epochs(s); change; val (after,index)=epochs(s)
    assert(after>security,s"$what advances the security epoch: $security, then $after"); assertEquals(index,indexing,s"$what leaves the indexing epoch")
  }
  /** `change` advances both epochs. */
  private def switches(s: ContractStore,what: String)(change: => Unit): Unit = {
    val (security,indexing)=epochs(s); change; val (after,index)=epochs(s)
    assert(after>security && index>indexing,s"$what advances both epochs: ($security,$indexing), then ($after,$index)")
  }
  private def leaves(s: ContractStore,what: String)(work: => Unit): Unit = { val before=epochs(s); work; assertEquals(epochs(s),before,s"$what advances neither epoch") }
  /** A case that needs these parts of its store beside its users and its epochs: a case of the stores that have them
    * (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)

  on(StorePart.Accounts)("sharing, its revocation and sharing restored each advance the security epoch; a share that is there and a revocation of none advance neither") { store { s =>
    secures(s,"a share")(s.share("a","b"))
    leaves(s,"a share that is there")(s.share("a","b"))
    val shared=s.epochs.security()
    secures(s,"a revocation")(s.revokeSharing("a","b"))
    leaves(s,"a revocation of none")(s.revokeSharing("a","b"))
    secures(s,"sharing restored")(s.share("a","b"))
    assert(s.epochs.security()>shared,"restored sharing does not return the epoch to what it was while shared before")
  }}
  on()("a user disabled and enabled again each advance the security epoch; disabling a disabled user advances neither") { store { s =>
    secures(s,"disabling")(s.disable("b"))
    leaves(s,"disabling again")(s.disable("b"))
    secures(s,"enabling")(s.enable("b"))
    leaves(s,"enabling again")(s.enable("b"))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("the purge of a source advances the security epoch: of one without a publication and of a published one") { store { s =>
    val archive=s.archive
    val unpublished=archive.ingest("a",revision(source(),0,question)).sessionId
    val published=archive.ingest("b",revision(source(),0,question)).sessionId
    ArchiveStateFixtures.published(s,claim(s,"b"))
    secures(s,"the purge of an unpublished source")(s.purge(unpublished))
    secures(s,"the purge of a published source")(s.purge(published))
    assertEquals(intercept[DomainError](archive.session("b",published)).code,"not-found")
  }}
  on(StorePart.Accounts)("an owner's indexing switched off and on advances both epochs each time; a choice that leaves it as it was advances neither") { store { s =>
    leaves(s,"on while it is on")(s.chooseIndexing("a",true))
    switches(s,"off")(s.chooseIndexing("a",false))
    leaves(s,"off while it is off")(s.chooseIndexing("a",false))
    switches(s,"on again")(s.chooseIndexing("a",true))
    leaves(s,"on while it is on, after a switch")(s.chooseIndexing("a",true))
    switches(s,"another owner's choice")(s.chooseIndexing("b",false))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a staged generation that the maintenance removes advances the security epoch and leaves the indexing epoch") { store { s =>
    val archive=s.archive
    val receipt=archive.ingest("a",revision(source(),0,question))
    val attempt=claim(s,"a")
    leaves(s,"a publication's parts")(stopped(s,attempt))
    leaves(s,"a terminal failure")(archive.fail(attempt,IndexingBudget.exceededCode))
    secures(s,"the removal of the staged generation")(s.maintenance.sweepStaged.unsafeRunSync())
    assertEquals(s.staged(receipt.jobId),None)
    leaves(s,"a sweep without work")(s.maintenance.sweepStaged.unsafeRunSync())
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("reads advance neither epoch") { store { s =>
    val archive=s.archive
    val receipt=archive.ingest("a",revision(source(),0,question))
    val view=ArchiveStateFixtures.published(s,claim(s,"a"))
    s.share("a","b")
    leaves(s,"the reads of the owner, of a reader and of a stranger, and readings of the epochs") {
      List("a","b","c").foreach(reader => reads(s,reader,receipt.sessionId,List(view,ContentView(1,None))))
      (1 to 3).foreach(_ => epochs(s))
      s.queue; s.job(receipt.jobId)
    }
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("new content advances neither epoch: a source, a revision, a claim, accepted work, a publication and its retirement") { store { s =>
    val archive=s.archive
    val identity=source()
    leaves(s,"new content") {
      val receipt=archive.ingest("a",revision(identity,0,question))
      val first=claim(s,"a")
      archive.checkpoint(first,IndexCheckpoints.key(first,IndexingStage.Embedding,0,0,"synthetic",io.circe.Json.obj()),CheckpointJson.vectors(List(List(1.0,0.0,0.0))))
      assert(archive.renew(first,300)); assert(archive.progress(first,0,1))
      ArchiveStateFixtures.published(s,first)
      archive.ingest("a",revision(identity,1,answered))
      ArchiveStateFixtures.published(s,claim(s,"a"))
      archive.ingest("a",revision(identity,2,rewritten))
      ArchiveStateFixtures.published(s,claim(s,"a"))
      assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(3))
    }
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("neither epoch ever returns to an earlier value over changes of every kind") { store { s =>
    val archive=s.archive
    val id=archive.ingest("a",revision(source(),0,question)).sessionId
    val changes=List[() => Unit](() => s.share("a","b"),() => s.chooseIndexing("a",false),() => s.revokeSharing("a","b"),() => s.disable("c"),() => s.chooseIndexing("a",true),
      () => s.share("a","b"),() => s.enable("c"),() => s.purge(id),() => ArchiveStateFixtures.pass(s),() => s.chooseIndexing("b",false))
    val readings=epochs(s)::changes.map { change => change(); epochs(s) }
    readings.zip(readings.tail).foreach { case ((security,indexing),(nextSecurity,nextIndexing)) => assert(nextSecurity>=security && nextIndexing>=indexing,s"an epoch went back: $readings") }
    assert(readings.last._1>readings.head._1 && readings.last._2>readings.head._2,s"the changes advanced both epochs: $readings")
  }}
}
final class AccessEpochsDummyTest extends AccessEpochsContract(MemoryAdapter)
final class AccessEpochsPostgresTest extends AccessEpochsContract(PostgresAdapter)
final class AccessEpochsClickHouseTest extends AccessEpochsContract(chronicle.storage.clickhouse.ClickHouseAdapter)

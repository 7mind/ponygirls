package chronicle.storage.memory

import chronicle.*
import chronicle.api.{ArchiveQuery,ArchiveSort,SortDirection}
import java.util.UUID
import ponygirls.retrieval.*
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*

final class ManifestArchiveStoreMemoryTest extends ManifestArchiveStoreContract {
  import ManifestArchiveStoreContract.{Fixture as DoorFixture,RankProbe}
  protected def withFixture(config: Config)(work: DoorFixture => Unit): Unit=work(new MemoryFixture(new MemoryStore(config)))

  test("one in-memory cards cut has the thirty-second statement ceiling even with a longer page allowance") {
    val fixture=new MemoryFixture(new MemoryStore(Fixtures.config()))
    fixture.cutTime=29.seconds
    assertEquals(cut(fixture,Surface.Cards),List(Nil))
    fixture.cutTime=31.seconds
    assertEquals(intercept[DomainError](cut(fixture,Surface.Cards)).code,"deadline")
    assertEquals(fixture.observations.size,2)
  }
  test("two short cards cuts can finish after thirty seconds; table cuts use the page allowance") {
    val fixture=new MemoryFixture(new MemoryStore(Fixtures.config()))
    fixture.cutTime=16.seconds
    assertEquals(cut(fixture,Surface.Cards,"mode:semantic (copper OR zinc)"),List(Nil,Nil))
    fixture.cutTime=31.seconds
    assertEquals(cut(fixture,Surface.Table),List(Nil))
  }
  private def cut(fixture: MemoryFixture,surface: Surface,expression: String="mode:semantic copper"): List[List[RankedRef]] = {
    val joined=fixture.reader(SearchDoor.SharedIndex(1.minute,SearchDoor.Scan.Exact))
    val page=ManifestArchiveRules.page(surface,"a",ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Asc,None,1,true))
    joined.joined("a",page,ReadBudget.unrestricted) { snap =>
      ManifestArchiveRules.calls(page).windows.map(w => snap.windows.get.rank(w,None,List(1d,0d,0d)).refs)
    }
  }

  private final class MemoryFixture(val store: MemoryStore) extends DoorFixture {
    def restart(config: Config): DoorFixture=new MemoryFixture(store.under(config).asInstanceOf[MemoryStore])
    private val units=store.storage.searchUnits
    private val requests=ArrayBuffer.empty[(RetrievalScope,ReadDeadline,Option[QualifyingIds])]
    private val fetched=ArrayBuffer.empty[UUID]
    private val clock=new StoreClock(store.now)
    private var elapsed=0L
    def advanceReadClock(by: FiniteDuration): Unit={ clock.advance(by); elapsed+=by.toNanos }
    var cutTime: FiniteDuration=Duration.Zero
    private val probe=new RankProbe(() => advanceReadClock(cutTime))
    def libraryRanks: Int=probe.count
    val joined: Joined=reader(SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact))
    def reader(settings: SearchDoor.SharedIndex): Joined=new ManifestArchiveJoined(units,clock,()=>elapsed,probe.rank,settings.within) {
      override protected def rankRequested(request: RankRequest,ids: Option[QualifyingIds]): Unit={ requests+=((request.scope,request.deadline,ids)); () }
      override protected def membersRequested(request: MembersRequest): Unit={ requests+=((request.scope,request.deadline,None)); () }
      override protected def fetchedPiece(id: UUID): Unit={ fetched+=id; () }
    }
    def observations=requests.toVector
    def fetchedPieces=fetched.toVector
    def installed(corpus: ValueCorpus,id: UUID): (Incarnation,ManifestPin)=units.read { (_,pieces,heads) =>
      val ix=if(corpus==ValueCorpus.Heads) heads else pieces
      (ix.incarnation(id.toString),ix.manifestHead(id.toString).get.pin)
    }
    def replaceInstallWithoutReceipt(id: UUID): Unit = {
      val info=store.archive.session("a",id); val chunks=store.chunks("a",id,info.view).chunks
      val projection=SessionProjection.liveHead(info,None).copy(version=s"${info.view.generationId.get}.alternate",chunks=chunks.map(SessionProjection.pieceChunk))
      units.write((_,pieces,_)=>HeadDualWrite.install(pieces,projection,UUID.randomUUID().toString))
    }
  }
}

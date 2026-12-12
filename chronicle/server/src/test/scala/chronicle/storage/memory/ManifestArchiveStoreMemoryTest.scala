package chronicle.storage.memory

import chronicle.*
import chronicle.api.{ArchiveQuery,ArchiveSort,SortDirection}
import java.util.UUID
import ponygirls.retrieval.*
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*

final class ManifestArchiveStoreMemoryTest extends ManifestArchiveStoreContract {
  import ManifestArchiveStoreContract.Fixture as DoorFixture
  protected def withFixture(config: Config)(work: DoorFixture => Unit): Unit=work(new MemoryFixture(new MemoryStore(config)))

  test("a longer configuration cannot extend the in-memory cards ceiling past thirty seconds") {
    val fixture=new MemoryFixture(new MemoryStore(Fixtures.config()))
    val joined=fixture.reader(SearchDoor.SharedIndex(1.minute,SearchDoor.Scan.Exact))
    val query=ArchiveQuery("mode:semantic copper",ArchiveSort.Title,SortDirection.Asc,None,1,true)
    val page=ManifestArchiveRules.page(Surface.Cards,"a",query)
    val window=ManifestArchiveRules.calls(page).windows.head
    val east=List(1d,0d,0d)
    val refused=intercept[DomainError] { joined.joined("a",page,ReadBudget.unrestricted) { snap =>
      fixture.advanceReadClock(29.seconds)
      assertEquals(snap.windows.get.rank(window,None,east).refs,Nil)
      fixture.advanceReadClock(1.second)
      snap.windows.get.rank(window,None,east)
    }}
    assertEquals(refused.code,"deadline")
    assertEquals(fixture.observations.size,1)
  }

  private final class MemoryFixture(val store: MemoryStore) extends DoorFixture {
    def restart(config: Config): DoorFixture=new MemoryFixture(store.under(config).asInstanceOf[MemoryStore])
    private val units=store.storage.searchUnits
    private val requests=ArrayBuffer.empty[(RetrievalScope,ReadDeadline,Option[QualifyingIds])]
    private val fetched=ArrayBuffer.empty[UUID]
    private val clock=new StoreClock(store.now)
    private var elapsed=0L
    def advanceReadClock(by: FiniteDuration): Unit={ clock.advance(by); elapsed+=by.toNanos }
    val joined: Joined=reader(SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact))
    def reader(settings: SearchDoor.SharedIndex): Joined=new ManifestArchiveJoined(units,clock,()=>elapsed,ManifestArchiveRanks.rank,settings.within) {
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

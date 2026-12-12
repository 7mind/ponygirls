package chronicle

import chronicle.api.*
import chronicle.storage.memory.{ManifestArchiveJoined,MemoryArchive,MemoryPublications}
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*

final class MemoryManifestArchiveOrdinalTest extends munit.FunSuite {
  private def postings[A](store: MemoryStore)(work: MemoryPublications => A): A = {
    val archive=store.archive.asInstanceOf[MemoryArchive]
    archive.locked {
      val publications=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
      work(publications)
    }
  }
  private def read[A](store: MemoryStore,id: UUID)(work: (Hydration,(Int,UUID) => Address) => A): A = {
    val owner="a"; val units=store.storage.searchUnits
    val (life,pin)=units.read { (_,pieces,_) => (pieces.incarnation(id.toString),pieces.manifestHead(id.toString).get.pin) }
    val joined=new ManifestArchiveJoined(units,Clock.systemUTC(),()=>System.nanoTime(),(_,_,_,_)=>fail("no rank required"))
    val page=ManifestArchiveRules.page(Surface.Cards,owner,ArchiveQuery("copper",ArchiveSort.Title,SortDirection.Asc,None,10,false))
    joined.joined(owner,page,ReadBudget.unrestricted)(snap=>work(snap.hydration,(slot,piece)=>
      Address(ValueCorpus.Publications,id,pin.version,Some(pin.id),life,slot,piece.toString)))
  }
  test("a real install cannot bind or fetch a slot after its posting is removed") {
    val store=new MemoryStore(Fixtures.config())
    val owner="a"
    val request=PublicationFixtures.request(List(PublicationFixtures.message("m",0,"copper")))
    val id=store.archive.ingest(owner,request).sessionId
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
    val piece=Chunk(UUID.randomUUID(),id,"copper","summary",Nil,List(Span("m",0,6)),0d)
    assert(store.archive.publish(claim,List(IndexedChunk(piece,List(1d,0d,0d)))))
    val bound=read(store,id) { (h,address) =>
      val bound=h.bind(address(0,piece.id))
      assertEquals(h.piece(bound),PieceRead.Available(piece))
      bound
    }
    assert(postings(store)(_.entries.remove(piece.id)).nonEmpty)
    val failures=read(store,id)((h,_)=>List(scala.util.Try(h.bind(bound.address)),scala.util.Try(h.piece(bound))))
    for(failure<-failures) assertEquals(intercept[DomainError](failure.get).code,"projection")
  }
  test("a refused search-entry range resumes without changing the earlier posting, and purge takes both") {
    val store=new MemoryStore(Fixtures.config())
    val owner="a"
    val firstOfNext=PostgresArchive.searchRowsPerStatement
    val request=PublicationFixtures.request(List.tabulate(firstOfNext+1)(i=>PublicationFixtures.message(s"m$i",i,"copper")))
    val id=store.archive.ingest(owner,request).sessionId
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
    val pieces=request.messages.map(m=>Chunk(UUID.randomUUID(),id,m.text,"summary",Nil,List(Span(m.id,0,6)),0d))
    val indexed=pieces.map(IndexedChunk(_,List(1d,0d,0d)))
    val prefix=pieces(firstOfNext-1); val tail=pieces.last
    store.failing(StoreFault(StoreOperation.SearchEntries(firstOfNext),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    assertEquals(intercept[StorageFailure](store.archive.publish(claim,indexed)).failureClass,StorageFailureClass.DeadlineExceeded)
    val writer=postings(store) { p =>
      val posting=p.entries(prefix.id)
      assert(!p.entries.contains(tail.id))
      posting
    }
    assert(store.archive.publish(claim,indexed))
    assertEquals(postings(store)(_.entries(prefix.id)),writer)
    read(store,id) { (h,address) =>
      for((piece,slot)<-List(prefix->(firstOfNext-1),tail->firstOfNext)) {
        val bound=h.bind(address(slot,piece.id))
        assertEquals(bound.tieOrdinal,Some(slot))
        assertEquals(h.piece(bound),PieceRead.Available(piece))
      }
    }
    store.purge(id)
    assert(postings(store)(p=>pieces.forall(c=> !p.entries.contains(c.id))))
  }
}

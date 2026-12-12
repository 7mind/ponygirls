package chronicle

import chronicle.api.*
import chronicle.storage.memory.{ManifestArchiveJoined,MemoryArchive,MemoryPublication,MemoryPublications}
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
  private def published(store: MemoryStore,count: Int): (UUID,UUID,List[Chunk]) = {
    val owner="a"
    val request=PublicationFixtures.request(List.tabulate(count)(i=>PublicationFixtures.message(s"m$i",i,"copper")))
    val id=store.archive.ingest(owner,request).sessionId
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
    val chunks=request.messages.map(m=>Chunk(UUID.randomUUID(),id,m.text,"summary",Nil,List(Span(m.id,0,6)),0d))
    assert(store.archive.publish(claim,chunks.map(IndexedChunk(_,List(1d,0d,0d)))))
    (id,store.archive.session(owner,id).view.generationId.get,chunks)
  }
  private def repeatFirst(store: MemoryStore,generation: UUID,tail: Boolean): Unit = {
    val archive=store.archive.asInstanceOf[MemoryArchive]
    archive.locked {
      val records=classOf[MemoryArchive].getDeclaredMethod("generations").invoke(archive).asInstanceOf[scala.collection.mutable.Map[UUID,Product]]
      val old=records(generation); val args=old.productIterator.map(_.asInstanceOf[AnyRef]).toArray
      val content=args(4).asInstanceOf[Option[MemoryPublication]].get
      val chunks=if(tail) content.chunks :+ content.chunks.head else content.chunks.updated(content.chunks.size-1,content.chunks.head)
      val links=if(tail) content.links :+ content.links.head else content.links.updated(content.links.size-1,content.links.head)
      args(3)=chunks; args(4)=Some(new MemoryPublication(chunks,content.passages,content.spans,links,content.context))
      records(generation)=old.getClass.getMethods.find(_.getName=="copy").get.invoke(old,args*).asInstanceOf[Product]
    }
  }
  test("a real posting does not authorize a duplicate appended past the installed extent") {
    val store=new MemoryStore(Fixtures.config())
    val (id,generation,chunks)=published(store,1); val piece=chunks.head
    val bound=read(store,id) { (h,address) =>
      val bound=h.bind(address(0,piece.id))
      assertEquals(h.piece(bound),PieceRead.Available(piece))
      bound
    }
    repeatFirst(store,generation,tail=true)
    val outside=bound.address.copy(slot=chunks.size)
    val failures=read(store,id)((h,_)=>List(scala.util.Try(h.bind(outside)),scala.util.Try(h.piece(bound.copy(address=outside)))))
    for(failure<-failures) assertEquals(intercept[DomainError](failure.get).code,"projection")
  }
  for(surface<-List(Surface.Table,Surface.Cards)) test(s"$surface refuses a losing in-range address for an already named piece") {
    val store=new MemoryStore(Fixtures.config())
    val (id,generation,chunks)=published(store,3)
    repeatFirst(store,generation,tail=false)
    val units=store.storage.searchUnits
    val pin=units.read((_,pieces,_)=>pieces.manifestHead(id.toString).get.pin)
    var bodies=List.empty[UUID]
    val joined=new ManifestArchiveJoined(units,Clock.systemUTC(),()=>System.nanoTime(),(_,_,_,_)=>fail("no rank required")) {
      override protected def fetchedPiece(id: UUID): Unit={ bodies=id::bodies }
    }
    val page=ManifestArchiveRules.page(surface,"a",ArchiveQuery("copper",ArchiveSort.Title,SortDirection.Asc,None,10,surface==Surface.Cards))
    def candidate(slot: Int,piece: Chunk)=Candidate(0,RankedRef(id.toString,pin.version,Some(pin.id),slot,piece.id.toString,
      false,0L,Some(0.1+slot*0.1),0.3-slot*0.1,1))
    val facts=Facts(Vector.empty,Vector(candidate(0,chunks.head),candidate(1,chunks(1)),candidate(2,chunks.head)))
    val error=intercept[DomainError] {
      joined.joined("a",page,ReadBudget.unrestricted) { snap =>
        val selected=if(surface==Surface.Cards) snap.fields.finishClauses(facts) else snap.fields.finishList(facts)
        selected.places(id).foreach(place=>snap.hydration.piece(place.ref))
      }
    }
    assertEquals(error.code,"projection")
    assertEquals(bodies,Nil)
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

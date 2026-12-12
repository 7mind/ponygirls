package chronicle

import chronicle.api.*
import chronicle.storage.memory.{ManifestArchiveJoined,MemoryArchive,MemoryPublications}
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*

final class MemoryManifestArchiveOrdinalTest extends munit.FunSuite {
  test("a real install cannot bind or fetch a slot after its posting is removed") {
    val store=new MemoryStore(Fixtures.config())
    val owner="a"
    val request=PublicationFixtures.request(List(PublicationFixtures.message("m",0,"copper")))
    val id=store.archive.ingest(owner,request).sessionId
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
    val piece=Chunk(UUID.randomUUID(),id,"copper","summary",Nil,List(Span("m",0,6)),0d)
    assert(store.archive.publish(claim,List(IndexedChunk(piece,List(1d,0d,0d)))))
    val units=store.storage.searchUnits
    val address=units.read { (_,pieces,_) =>
      val pin=pieces.manifestHead(id.toString).get.pin
      Address(ValueCorpus.Publications,id,pin.version,Some(pin.id),pieces.incarnation(id.toString),0,piece.id.toString)
    }
    val joined=new ManifestArchiveJoined(units,Clock.systemUTC(),()=>System.nanoTime(),(_,_,_,_)=>fail("no rank required"))
    val page=ManifestArchiveRules.page(Surface.Cards,owner,ArchiveQuery("copper",ArchiveSort.Title,SortDirection.Asc,None,10,false))
    def read[A](work: Hydration => A): A=joined.joined(owner,page,ReadBudget.unrestricted)(snap=>work(snap.hydration))
    val bound=read { h =>
      val bound=h.bind(address)
      assertEquals(h.piece(bound),PieceRead.Available(piece))
      bound
    }
    val archive=store.archive.asInstanceOf[MemoryArchive]
    archive.locked {
      val publications=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
      assert(publications.entries.remove(piece.id).nonEmpty)
    }
    val failures=read(h=>List(scala.util.Try(h.bind(address)),scala.util.Try(h.piece(bound))))
    for(failure<-failures) assertEquals(intercept[DomainError](failure.get).code,"projection")
  }
}

package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import ponygirls.retrieval.*
import scala.collection.mutable.ArrayBuffer
import scala.concurrent.duration.FiniteDuration
import ManifestArchiveInterfaces.*

final class ManifestArchiveStoreMemoryTest extends ManifestArchiveStoreContract {
  import ManifestArchiveStoreContract.Fixture as DoorFixture
  protected def withFixture(config: Config)(work: DoorFixture => Unit): Unit=work(new MemoryFixture(new MemoryStore(config)))

  private final class MemoryFixture(val store: MemoryStore) extends DoorFixture {
    def restart(config: Config): DoorFixture=new MemoryFixture(store.under(config).asInstanceOf[MemoryStore])
    private val units=store.storage.searchUnits
    private val requests=ArrayBuffer.empty[(RetrievalScope,ReadDeadline,Option[QualifyingIds])]
    private val fetched=ArrayBuffer.empty[UUID]
    private val clock=new StoreClock(store.now)
    private var elapsed=0L
    def advanceReadClock(by: FiniteDuration): Unit={ clock.advance(by); elapsed+=by.toNanos }
    val joined: Joined=new ManifestArchiveJoined(units,clock,()=>elapsed,(pieces,request,restriction,vector)=>{
      requests+=((request.scope,request.deadline,restriction))
      // This base has no internal restriction. Exercise the real unrestricted cut, never approximate a restricted cut.
      if(restriction.nonEmpty) throw ManifestArchiveStoreContract.RestrictionObserved
      pieces.rank(request,Some(vector))
    }) {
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

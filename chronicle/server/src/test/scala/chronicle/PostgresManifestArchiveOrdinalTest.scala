package chronicle

import chronicle.api.*
import java.time.Clock
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*

final class PostgresManifestArchiveOrdinalTest extends munit.FunSuite {
  private val owner="a"
  private val east=List(1d,0d,0d)
  private def read[A](store: PostgresStore,surface: Surface)(work: Snapshot => A): A = {
    val joined=new PostgresManifestArchiveRead(store.postgres,store.config.indexingPolicy,
      SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact),Clock.systemUTC(),
      (_,_,_,_) => fail("the field finish was supplied its rank facts"))
    val query=ArchiveQuery("copper",ArchiveSort.Title,SortDirection.Asc,None,10,surface==Surface.Cards)
    joined.joined(owner,ManifestArchiveRules.page(surface,owner,query),ReadBudget.unrestricted)(work)
  }
  private def published(store: PostgresStore,count: Int): (List[Chunk],List[Address]) = {
    val request=PublicationFixtures.request(List.tabulate(count)(i=>PublicationFixtures.message(s"m$i",i,"copper")))
    val id=store.archive.ingest(owner,request).sessionId
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
    val chunks=request.messages.zipWithIndex.map((m,i)=>Chunk(new UUID(0L,count.toLong-i),id,m.text,"summary",Nil,List(Span(m.id,0,6)),0d))
    assert(store.archive.publish(claim,chunks.map(IndexedChunk(_,east))))
    val addresses=store.db.searchUnits.read { (_,pieces,_) =>
      val pin=pieces.manifestHead(id.toString).get.pin
      chunks.zipWithIndex.map((c,i)=>Address(ValueCorpus.Publications,id,pin.version,Some(pin.id),pieces.incarnation(id.toString),i,c.id.toString))
    }
    chunks -> addresses
  }
  private def refused(work: => Any): Unit=assertEquals(intercept[DomainError](work).code,"projection")

  test("a present NULL posting binds and fetches, but a missing posting refuses both in a fresh snapshot") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val (chunks,addresses)=published(store,1); val chunk=chunks.head; val address=addresses.head
      // Ordinary install controls, not historical restores.
      assertEquals(store.db.transaction(c=>Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE id=?",chunk.id)),1)
      val bound=read(store,Surface.Cards) { snap =>
        val bound=snap.hydration.bind(address)
        assertEquals(bound.tieOrdinal,None)
        assertEquals(snap.hydration.piece(bound),PieceRead.Available(chunk))
        bound
      }
      assertEquals(store.db.transaction(c=>Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id=?",chunk.id)),1)
      val failures=read(store,Surface.Cards) { snap =>
        List(scala.util.Try(snap.hydration.bind(address)),scala.util.Try(snap.hydration.piece(bound)))
      }
      for(failure<-failures) refused(failure.get)
    }
  }

  test("a real posting does not authorize a chunk moved past the installed extent") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val (chunks,addresses)=published(store,1); val chunk=chunks.head; val address=addresses.head
      val bound=read(store,Surface.Cards) { snap =>
        val bound=snap.hydration.bind(address)
        assertEquals(snap.hydration.piece(bound),PieceRead.Available(chunk))
        bound
      }
      val outside=address.copy(slot=addresses.size)
      assertEquals(store.db.transaction(c=>Sql.exec(c,"UPDATE ch_chunks SET ordinal=? WHERE id=?",outside.slot,chunk.id)),1)
      val failures=read(store,Surface.Cards) { snap =>
        List(scala.util.Try(snap.hydration.bind(outside)),scala.util.Try(snap.hydration.piece(bound.copy(address=outside))))
      }
      for(failure<-failures) refused(failure.get)
    }
  }

  test("posting ties order both evidence paths, including equal non-slot ordinals and unknowns") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val (chunks,addresses)=published(store,3)
      store.db.transaction { c =>
        assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE id=?",chunks.head.id),1)
        assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=? WHERE session_id=? AND id<>?",37,chunks.head.sessionId,chunks.head.id),2)
      }
      val facts=Facts(Vector.empty,addresses.toVector.map(a=>Candidate(0,RankedRef(a.session.toString,a.version,a.publication,a.slot,a.id,false,0L,Some(0.2),0.1,1))))
      for(surface<-List(Surface.Table,Surface.Cards)) read(store,surface) { snap =>
        val selected=if(surface==Surface.Table) snap.fields.finishList(facts) else snap.fields.finishClauses(facts)
        assertEquals(selected.places(chunks.head.sessionId).map(_.ref.address),addresses.reverse.take(2))
      }
    }
  }

  test("wrong posting attribution and duplicate slot membership cannot be hidden by a correct chunk ID") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val (chunks,addresses)=published(store,1); val chunk=chunks.head; val address=addresses.head
      val bound=read(store,Surface.Cards)(_.hydration.bind(address))
      val view=bound.view; val generation=view.generationId.get
      val foreignSource=store.archive.ingest("b",PublicationFixtures.request(List(PublicationFixtures.message("b",0,"foreign")))).sessionId
      def changed(sql: String,args: Sql.Param*): Unit=assertEquals(store.db.transaction(c=>Sql.exec(c,sql,args*)),1)
      def reject(): Unit=read(store,Surface.Cards) { snap =>
        refused(snap.hydration.bind(address)); refused(snap.hydration.piece(bound))
      }
      changed("UPDATE ch_search_chunks SET session_id=? WHERE id=?",foreignSource,chunk.id); reject()
      changed("UPDATE ch_search_chunks SET session_id=?,profile=? WHERE id=?",address.session,"other-profile",chunk.id); reject()
      changed("UPDATE ch_search_chunks SET profile=?,revision=revision+1 WHERE id=?",store.config.profile,chunk.id); reject()
      changed("UPDATE ch_search_chunks SET revision=? WHERE id=?",view.revision,chunk.id)
      changed("""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,lo_major,lo,hi_major,hi)
        SELECT lineage,origin,kind,since,lo_major,lo,hi_major,hi FROM ch_lineage_segments WHERE lineage=? AND kind='piece'""",generation)
      reject()
    }
  }

  test("the ordinary receipt must describe the published revision, not the current head") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val base=PublicationFixtures.request(List(PublicationFixtures.message("m",0,"copper")))
      val id=store.archive.ingest(owner,base).sessionId
      val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
      val chunk=Chunk(UUID.randomUUID(),id,"copper","summary",Nil,List(Span("m",0,6)),0d)
      assert(store.archive.publish(claim,List(IndexedChunk(chunk,east))))
      val view=store.archive.session(owner,id).view
      val address=store.db.searchUnits.read { (_,pieces,_) =>
        val pin=pieces.manifestHead(id.toString).get.pin
        Address(ValueCorpus.Publications,id,pin.version,Some(pin.id),pieces.incarnation(id.toString),0,chunk.id.toString)
      }
      store.archive.ingest(owner,base.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=base.metadata.copy(title="new head")))
      assertEquals(store.archive.session(owner,id).revision,2)
      val bound=read(store,Surface.Cards) { snap =>
        val bound=snap.hydration.bind(address)
        assertEquals(bound.view,view)
        assertEquals(snap.hydration.piece(bound),PieceRead.Available(chunk))
        bound
      }
      assertEquals(store.db.transaction(c=>Sql.exec(c,"""UPDATE ch_pieces_preparation p SET revision_binding=r.binding_id
        FROM ch_sources s JOIN ch_revisions r ON r.session_id=s.id AND r.revision=s.revision
        WHERE p.session_id=s.id AND p.candidate=s.published AND p.installed_pin=? AND s.id=?""",address.publication.get,id)),1)
      read(store,Surface.Cards) { snap =>
        refused(snap.hydration.bind(address)); refused(snap.hydration.piece(bound))
      }
    }
  }
}

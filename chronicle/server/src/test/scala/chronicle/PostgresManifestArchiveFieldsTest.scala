package chronicle

import chronicle.api.*
import java.util.UUID
import java.util.concurrent.{FutureTask,TimeUnit}
import java.time.Clock
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*

final class PostgresManifestArchiveFieldsTest extends ManifestArchiveStoreContract {
  protected def withFixture(config: Config)(work: ManifestArchiveStoreContract.Fixture => Unit): Unit =
    PostgresAdapter.database(config)(store => work(new Fixture(store)))

  test("binding reads the ranking ordinal of the proven slot, independently of its logical address") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val fixture=new Fixture(store)
      val request=PublicationFixtures.request(List(PublicationFixtures.message("m",0,"copper")))
      val id=store.archive.ingest("a",request).sessionId
      val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get
      val chunk=Chunk(UUID.randomUUID(),id,"copper","summary",Nil,List(Span("m",0,6)),0d)
      assert(store.archive.publish(claim,List(IndexedChunk(chunk,List(1d,0d,0d)))))
      val (life,pin)=fixture.installed(ValueCorpus.Publications,id)
      val address=Address(ValueCorpus.Publications,id,pin.version,Some(pin.id),life,0,chunk.id.toString)
      val historical=37
      assertEquals(store.db.transaction(c => Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=? WHERE id=?",historical,chunk.id)),1)
      val page=ManifestArchiveRules.page(Surface.Cards,"a",ArchiveQuery("mode:lexical copper",ArchiveSort.Title,SortDirection.Asc,None,1,false))
      fixture.joined.joined("a",page,ReadBudget.unrestricted) { snap =>
        val bound=snap.hydration.bind(address)
        assertEquals(bound.tieOrdinal,Some(historical))
        assertEquals(snap.hydration.piece(bound),PieceRead.Available(chunk))
        assertEquals(intercept[DomainError](snap.hydration.piece(bound.copy(tieOrdinal=Some(0)))).code,"projection")
      }
    }
  }

  test("a consent writer on another connection cannot change the snapshot and fences its finished page") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val fixture=new Fixture(store)
      val request=PublicationFixtures.request(List(PublicationFixtures.message("m",0,"copper")))
      val id=store.archive.ingest("a",request).sessionId
      val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get
      val chunk=Chunk(UUID.randomUUID(),id,"copper","summary",List("only-indexed"),List(Span("m",0,6)),0d)
      assert(store.archive.publish(claim,List(IndexedChunk(chunk,List(1d,0d,0d)))))
      val page=ManifestArchiveRules.page(Surface.Cards,"a",ArchiveQuery("tag:only-indexed",ArchiveSort.Title,SortDirection.Asc,None,1,false))
      var charged=false
      val budget=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charged=true })
      val error=intercept[DomainError] {
        fixture.joined.joined("a",page,budget) { snap =>
          val write=new FutureTask[Unit](() => store.chooseIndexing("a",false))
          val writer=new Thread(write); writer.start(); write.get(5,TimeUnit.SECONDS)
          assertEquals(snap.fields.browse().rows.map(_.head.id),List(id))
        }
      }
      assert(charged)
      assertEquals(error.code,"unavailable")
      assertEquals(fixture.joined.joined("a",page,ReadBudget.unrestricted)(_.fields.browse()).total,0L)
    }
  }

  test("a live readable head without an install binds only its real metadata slots") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val fixture=new Fixture(store)
      val base=PublicationFixtures.request(List(PublicationFixtures.message("m",0,"copper")))
      val metadata=base.metadata.copy(project=Some("North"),workdir=Some("work"),gitRemote=None,gitBranch=None,gitCommit=None,
        model=None,tags=List("first","last"))
      val id=store.archive.ingest("a",base.copy(metadata=metadata)).sessionId
      val life=store.db.searchUnits.writeJoined { (_,_,_,heads) =>
        val source=id.toString
        heads.purgeManifest(source,heads.incarnation(source))
        heads.createIncarnation(source,heads.incarnation(source))(true)
      }
      val page=ManifestArchiveRules.page(Surface.Cards,"a",ArchiveQuery("mode:lexical copper",ArchiveSort.Title,SortDirection.Asc,None,1,false))
      fixture.joined.joined("a",page,ReadBudget.unrestricted) { snap =>
        def address(slot: Int)=Address(ValueCorpus.Heads,id,"1",None,life,slot,slot.toString)
        for(slot <- List(0,7)) assertEquals(snap.hydration.bind(address(slot)),Bound(address(slot),ContentView(1,None),None))
        for(slot <- List(-1,8)) assertEquals(intercept[DomainError](snap.hydration.bind(address(slot))).code,"projection")
      }
    }
  }

  private final class Fixture(val store: PostgresStore) extends ManifestArchiveStoreContract.Fixture {
    def restart(config: Config): Fixture = new Fixture(store.under(config))
    private val observed=scala.collection.mutable.ArrayBuffer.empty[(RetrievalScope,ReadDeadline,Option[QualifyingIds])]
    private val fetchedIds=scala.collection.mutable.ArrayBuffer.empty[UUID]
    private var elapsed=0L
    val joined: Joined = new PostgresManifestArchiveRead(store.postgres,store.config.indexingPolicy,
      SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact),Clock.systemUTC(),
      (reads,request,ids,vector) => {
        if(ids.nonEmpty) throw ManifestArchiveStoreContract.RestrictionObserved
        reads.rank(request,Some(vector))
      },() => System.nanoTime()+elapsed,new PostgresManifestArchiveRead.Observer {
        override def retrieval(scope: RetrievalScope,deadline: ReadDeadline,ids: Option[QualifyingIds]): Unit = observed+=((scope,deadline,ids))
        override def fetched(id: UUID): Unit = fetchedIds+=id
      })
    def installed(corpus: ValueCorpus,id: UUID): (Incarnation,ManifestPin) =
      store.db.searchUnits.read { (_,pieces,heads) =>
        val index=if(corpus==ValueCorpus.Heads) heads else pieces
        val source=id.toString
        (index.incarnation(source),index.manifestHead(source).get.pin)
      }
    def replaceInstallWithoutReceipt(id: UUID): Unit = store.db.searchUnits.writeJoined { (_,_,pieces,_) =>
      import ponygirls.retrieval.lexical.LexicalRule
      val record=pieces.manifestRecords(None,100).find(_.source==id.toString).get
      val version=s"${record.head.pin.version}.without-receipt"
      val expected=Some(record.head)
      val authority=ManifestAuthority("archive-test",None)
      def permit=Some(authority)
      val description=pieces.beginDescription(DescriptionSpec(record.source,record.incarnation,
        DescriptionTarget.Install(version,expected,record.owners),UUID.randomUUID().toString,
        record.description.copy(attributes=Vector.empty),record.description.attributes.size))
      if(record.description.attributes.nonEmpty) pieces.appendDescription(description,0,record.description.attributes)
      val stage=pieces.beginStage(StageSpec(record.source,record.incarnation,version,expected,authority,LexicalRule.id,
        record.mode,record.chunkCount,description,record.owners,record.admissionOwner,Some(record.head.pin),record.digest,None))(permit)
      val progress=pieces.stagePart(stage,StagePart.Carried(0,record.chunkCount,0))(permit)
      assert(pieces.sealStage(stage,progress,0)(permit).sealedVersion)
      pieces.installStage(stage)(permit)
      ()
    }
    def observations: Vector[(RetrievalScope,ReadDeadline,Option[QualifyingIds])] = observed.toVector
    def advanceReadClock(by: FiniteDuration): Unit = elapsed+=by.toNanos
    def fetchedPieces: Vector[UUID] = fetchedIds.toVector
  }
}

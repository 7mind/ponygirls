package chronicle

import chronicle.api.*
import java.util.UUID
import java.util.concurrent.{FutureTask,TimeUnit}
import java.time.Clock
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.{ManifestAnnFixture,ManifestAnnIndex,PostgresCandidatePolicy}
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

  test("approximate Archive completes a selective window exactly but needs ANN for a wide unfiltered window") {
    PostgresAdapter.database(Fixtures.config()) { store =>
      val fixture=new Fixture(store)
      val deployed=store.config.embedding
      val east=List(1d,0d,0d); val north=List(0d,1d,0d)
      val medium=PostgresCandidatePolicy.exactScanChunks+1
      val broad=PostgresManifestArchiveRead.selectiveExactSlots+1
      val load=java.lang.management.ManagementFactory.getOperatingSystemMXBean
      val before=load.getSystemLoadAverage
      val started=System.nanoTime()
      def plant(project: String,vector: List[Double],count: Int): (UUID,ManifestPin,UUID) = {
        import ManifestSearchAdapter.Piece
        val request=Fixtures.snapshot()
        val id=ManifestSearchAdapter.Postgres.publish(store,"a",request.copy(metadata=request.metadata.copy(project=Some(project))),
          List(Piece(s"seed $project",Nil,vector))).sessionId
        val (_,pin)=fixture.installed(ValueCorpus.Publications,id)
        // Same raw vector fixture pattern as SearchSelectionPostgresTest: pad a real installed seed, with unique
        // logical slots/ids and the shared helper's real ANN links. No hydration of padded slots is exercised.
        val ns=java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(SessionProjection.piecesNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        def pieceId(slot: Int)=UUID.nameUUIDFromBytes(s"$id/$slot".getBytes(java.nio.charset.StandardCharsets.UTF_8))
        val ids=(1 until count).map(slot => pieceId(slot).toString).mkString(",")
        store.db.transaction { c =>
          val part=Sql.one(c,"SELECT part FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=?",ns,pin.id)(_.getString(1)).get
          assertEquals(Sql.exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(${ManifestAnnFixture.pieceColumns})
            SELECT namespace,part,i,rtrim(encode(convert_to(padded.id,'UTF8'),'base64'),'='),body,provenance,
              embedding,offered,segments,terms,frequencies,lex_keys,plain_starts,plain_places,parts_starts,parts_places
            FROM pony_retrieval_mf_pieces CROSS JOIN unnest(string_to_array(?,',')) WITH ORDINALITY AS padded(id,i)
            WHERE namespace=? AND part=? AND slot=0""",ids,ns,part),count-1)
          ManifestAnnFixture.link(c,ns,pin.id,part,1,count-1,repeated=true)
          assertEquals(Sql.exec(c,"UPDATE pony_retrieval_mf_parts SET count=? WHERE namespace=? AND part=?",count,ns,part),1)
          assertEquals(Sql.exec(c,"UPDATE pony_retrieval_mf_ranges SET count=? WHERE namespace=? AND token=?",count,ns,pin.id),1)
          assertEquals(Sql.exec(c,"UPDATE pony_retrieval_mf_heads SET chunk_count=? WHERE namespace=? AND token=?",count,ns,pin.id),1)
        }
        (id,pin,pieceId(1))
      }
      val (admitted,pin,second)=plant("medium",north,medium)
      val seed=store.chunks("a",admitted,store.archive.session("a",admitted).view).chunks.head.id
      val outside=(broad-medium)/2
      plant("outside-one",east,outside); plant("outside-two",east,broad-medium-outside)
      store.db.transaction { c =>
        Sql.exec(c,ManifestAnnIndex.analyzeSql)
        assertEquals(ManifestAnnIndex.state(c,deployed.dimensions),ManifestAnnIndex.State.Absent)
      }
      println(s"Archive D6 plant: $medium of $broad compatible slots in ${(System.nanoTime()-started).nanos.toMillis} ms; load $before to ${load.getSystemLoadAverage}")
      def page(text: String)=ManifestArchiveRules.page(Surface.Table,"a",ArchiveQuery(text,ArchiveSort.Title,SortDirection.Asc,None,10,false))
      val selective=page("mode:semantic project:medium AND copper")
      val wide=page("mode:semantic copper")
      def rank(reader: Joined,p: Page): Ranked = reader.joined("a",p,ReadBudget.unrestricted) { snap =>
        val calls=ManifestArchiveRules.calls(p)
        val window=calls.windows.head
        val ids=ManifestArchiveRules.restrictions(calls)(snap.fields.qualifyingIds)
        snap.windows.get.rank(window,ids.get(window.fields),east)
      }
      val within=ArchiveSearchPolicy.statementDeadlineMillis.millis
      def product(scan: SearchDoor.Scan): Joined = ManifestArchiveRanks.postgres(store.postgres,store.config.indexingPolicy,
        SearchDoor.SharedIndex(within,scan),Clock.systemUTC())
      val exact=rank(product(SearchDoor.Scan.Exact),selective)
      assertEquals(exact.refs.map(r => (r.source,r.version,r.publication,r.ordinal,r.chunkId)),
        List(seed,second).zipWithIndex.map((chunk,slot) => (admitted.toString,pin.version,Some(pin.id),slot,chunk.toString)))
      assertEquals((exact.total,exact.legRows),(1L,Some(SearchPolicy.candidatesPerLeg.toLong)))
      val unbudgeted=intercept[RetrievalError] {
        store.db.searchUnits.readSearchJoined(SearchDoor.Scan.Approximate) { (_,_,reads,_) =>
          val scope=ManifestArchiveRules.scope("a",EpochSeconds.fromInstant(Clock.systemUTC().instant()))
          val request=ManifestArchiveRules.rank(ManifestArchiveRules.calls(selective).windows.head,scope,ReadDeadline.Within(within))
          reads.rank(request.copy(restriction=Some(RankRestriction.of(Vector(admitted.toString)))),Some(east))
        }
      }
      assertEquals(unbudgeted.getCause,ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent))
      val approximate=product(SearchDoor.Scan.Approximate)
      assertEquals(rank(approximate,selective),exact)
      val refused=intercept[DomainError](rank(approximate,wide))
      assertEquals(refused.code,"unavailable")
      assertEquals(refused.getCause,ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent))
    }
  }

  private final class Fixture(val store: PostgresStore) extends ManifestArchiveStoreContract.Fixture {
    def restart(config: Config): Fixture = new Fixture(store.under(config))
    private val observed=scala.collection.mutable.ArrayBuffer.empty[(RetrievalScope,ReadDeadline,Option[QualifyingIds])]
    private val fetchedIds=scala.collection.mutable.ArrayBuffer.empty[UUID]
    private var elapsed=0L
    private val probe=new ManifestArchiveStoreContract.RankProbe(() => ())
    def libraryRanks: Int=probe.count
    val joined: Joined=reader(SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact))
    def reader(settings: SearchDoor.SharedIndex): Joined = new PostgresManifestArchiveRead(store.postgres,store.config.indexingPolicy,
      settings,Clock.systemUTC(),probe.rank,() => System.nanoTime()+elapsed,new PostgresManifestArchiveRead.Observer {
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

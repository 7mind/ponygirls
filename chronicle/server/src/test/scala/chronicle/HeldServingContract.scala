package chronicle

import chronicle.api.*
import ManifestArchiveInterfaces.Joined
import java.util.UUID
import ponygirls.retrieval.{ManifestHead,ValueCorpus}
import HeldRestorePreparation.Outcome
import PiecesPreparationContract.{Owner,claim,request,rows}

private[chronicle] abstract class HeldServingContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  protected def lane(archive: SessionArchive): HeldRestoreSwitch.Lane
  protected def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config): (SearchIndex,Joined)
  protected def seed(archive: SessionArchive,generation: java.util.UUID): Unit = ()
  protected def damage(archive: SessionArchive,id: UUID,wrong: Boolean): Unit
  protected val config=PiecesCarryFixture.config
  protected final case class Plant(f: PiecesPreparationContract.Fixture,door: SearchIndex,joined: Joined,l: HeldRestoreSwitch.Lane,p: Outcome.Prepared) {
    def view=ContentView(1,Some(p.row.seal.binding.source.generation))
    def archive=new ManifestArchiveDoor(joined,(_,_,_) => fail("no producer lookup"))
  }
  protected def restored(work: Plant => Unit): Unit = {
    val a=config
    val b=a.copy(embedding=a.embedding.copy(revision="held-serving-space-b"))
    backend.use(a,SpaceForm.Piece) { f =>
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,a)
      assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,List(3d,4d,0d)))))
      seed(f.archive,f.archive.session(Owner,id).view.generationId.get)
      f.archive.ingest(Owner,PublicationFixtures.request(List(PublicationFixtures.message("later",0,"aheadonly")),Some(c.snapshot.source),1))
      val active=f.startTransitionProfile(b)._1
      val l=lane(active)
      val writer=new HeldRestoreWriter(l.preparation)
      var out=writer.open(id)
      var steps=0
      while(out.isInstanceOf[Outcome.More] && steps<100) {
        out=writer.advance(out.asInstanceOf[Outcome.More].cursor,8); steps+=1
      }
      val prepared=out.asInstanceOf[Outcome.Prepared]
      new HeldRestoreSwitch(l).install(prepared)
      val (search,joined)=readers(f,active,b)
      work(Plant(f,search,joined,l,prepared))
    }
  }
  private val filter=SearchFilter(None,None,None,None,Nil)
  private val q=SearchQuery(PiecesPreparationContract.Marker,SearchMode.Lexical,filter,1,1)
  private def removeReceipt(l: HeldRestoreSwitch.Lane,p: Outcome.Prepared): Unit =
    l.preparation.unit(p.row.cursor.session,false) { s =>
      val installed=s.journal.current.get
      assertEquals(installed.receipt.map(_.head),s.index.manifestHead(p.row.cursor.session.toString))
      assert(installed.receipt.nonEmpty)
      s.journal.save(installed.copy(receipt=None))
    }

  private def totals(door: SearchIndex,reader: String) = {
    val tail=door.search(reader,q,SessionScope.none,None,ReadBudget.unrestricted)
    assertEquals(tail.hits,Nil)
    val fs=door.facets(reader,filter,SessionScope.none,ReadBudget.unrestricted)
    val tags=door.tags(reader,TagSearchQuery("tag0",filter,None,10,SessionScope.none),ReadBudget.unrestricted)
    (tail.total,fs,tags)
  }
  protected def hit(door: SearchIndex)=door.search(Owner,q.copy(offset=0),SessionScope.none,None,ReadBudget.unrestricted)
  test("restored aggregate contributions obey live admission and consent, including beyond the page") { restored { t =>
    val empty=(0,FacetsResult(Nil,Nil,Nil),List.empty[Facet]); val own=totals(t.door,Owner)
    assertEquals(own._1,1); assertEquals(own._2.projects.map(_.count),List(1)); assertEquals(own._3,List(Facet("tag0",1)))
    assertEquals(totals(t.door,"b"),empty)
    val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
    t.f.verifyOwners.mutate(Owner) { u => u.created(group,"held read"); u.invited(invitation,group,"b") }
    t.f.verifyOwners.mutate("b")(_.accepted(invitation,group))
    assertEquals(totals(t.door,"b"),own)
    assertEquals(t.door.search("b",q.copy(offset=0),SessionScope.none,None,ReadBudget.unrestricted).hits.map(_.session.view),List(t.view))
    t.f.verifyOwners.mutate(Owner)(_.removed(group,"b")); assertEquals(totals(t.door,"b"),empty)
    t.f.indexing(false); assertEquals(totals(t.door,Owner),empty); assertEquals(totals(t.door,"b"),empty)
    t.f.indexing(true); assertEquals(totals(t.door,Owner),own); assertEquals(hit(t.door).hits.map(_.session.view),List(t.view))
  }}
  test("corrupt state: a lost receipt refuses the hit; unbound aggregate shapes retain the index counts") { restored { t =>
    val own=totals(t.door,Owner); assertEquals(own._1,1)
    removeReceipt(t.l,t.p)
    assertEquals(intercept[DomainError](hit(t.door)).code,"projection"); assertEquals(totals(t.door,Owner),own)
  }}
  private val word=ArchiveQuery("mode:lexical "+PiecesPreparationContract.Marker,ArchiveSort.Title,SortDirection.Asc,None,10,false)
  test("table and cards use the restored publication, never the newer raw head") { restored { t =>
    val table=t.archive.planBrowse(Owner,word).execute(Owner,Nil)
    assertEquals(table.rows.map(_.matchedView),List(Some(t.view)))
    assertEquals(t.archive.planBrowse(Owner,word.copy(expression="mode:lexical aheadonly")).execute(Owner,Nil).total,0L)
    assertEquals(t.door.search(Owner,q.copy(query="aheadonly",offset=0),SessionScope.none,None,ReadBudget.unrestricted).total,0)
    val cards=t.archive.planSearch(Owner,word,ReadBudget.unrestricted).execute(Owner,Nil)
    assertEquals(cards.evidence.flatMap(_.matches.map(_.view)).distinct,List(t.view))
  }}
  test("a publication that excludes its own row needs a live receipt before the NOT count") { restored { t =>
    val not=word.copy(expression="mode:lexical NOT "+PiecesPreparationContract.Marker)
    def table=t.archive.planBrowse(Owner,not).execute(Owner,Nil)
    assertEquals(table.total,0L); removeReceipt(t.l,t.p)
    assertEquals(intercept[DomainError](table).code,"projection")
  }}
  test("the installed life and metadata revision cannot be borrowed from another head") { restored { t =>
    val id=t.p.row.cursor.session
    val original=t.l.read(id,None)(_.journal.current.get)
    val r=original.receipt.get
    for(bad <- List(r.copy(life=r.life.copy(epoch=r.life.epoch+1)),r.copy(head=r.head.copy(metadataRevision=UUID.randomUUID().toString)))) {
      t.l.preparation.unit(id,false)(_.journal.save(original.copy(receipt=Some(bad))))
      assertEquals(intercept[DomainError](hit(t.door)).code,"projection")
      assertEquals(intercept[DomainError](t.archive.planBrowse(Owner,word).execute(Owner,Nil)).code,"projection")
    }
  }}
  for(wrong <- List(false,true)) test(s"damaged posting (misattributed=$wrong) refuses a restored witness on all doors") { restored { t =>
    val chunk=hit(t.door).hits.head.chunks.head
    damage(t.f.archive,chunk.id,wrong)
    assertEquals(intercept[DomainError](hit(t.door)).code,"projection")
    assertEquals(intercept[DomainError](t.archive.planBrowse(Owner,word).execute(Owner,Nil)).code,"projection")
    assertEquals(intercept[DomainError](t.archive.planSearch(Owner,word,ReadBudget.unrestricted).execute(Owner,Nil)).code,"projection")
  }}
  test("returning to A admits A's original vector; equal width under B did not") { restored { t =>
    val direction=List(3d,4d,0d)
    def nearest(door: SearchIndex)=door.search(Owner,q.copy(mode=SearchMode.Semantic,offset=0),SessionScope.none,Some(direction),ReadBudget.unrestricted)
    assertEquals(nearest(t.door).total,0)
    val active=t.f.startTransitionProfile(config)._1; val (door,joined)=readers(t.f,active,config)
    val result=nearest(door); assertEquals(result.total,1); assertEquals(result.hits.map(_.session.view),List(t.view))
    assert(result.hits.head.score>0.999999)
    val cards=new ManifestArchiveDoor(joined,(_,_,_)=>fail("no lookup")).planSearch(Owner,word.copy(expression="mode:semantic observation",preferRelevance=true),ReadBudget.unrestricted)
    val shown=cards.execute(Owner,cards.embeddings.map(ArchiveVector(_,direction)))
    assertEquals(shown.evidence.flatMap(_.matches.map(_.view)).distinct,List(t.view))
  }}
  test("a consent change at card admission vetoes the already selected page") { restored { t =>
    var changed=false
    val budget=ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit=if(!changed) { changed=true; t.f.indexing(false) } })
    assertEquals(intercept[DomainError](t.archive.planSearch(Owner,word,budget).execute(Owner,Nil)).code,"unavailable"); assert(changed)
  }}
}

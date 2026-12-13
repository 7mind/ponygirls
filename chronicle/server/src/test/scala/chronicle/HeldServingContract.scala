package chronicle

import chronicle.api.*
import ManifestArchiveInterfaces.Joined
import java.util.UUID
import ponygirls.retrieval.{ManifestHead,ManifestVectorForm,RetrievalReads,StageToken,ValueCorpus}
import HeldRestorePreparation.Outcome
import PiecesPreparationContract.{Owner,claim,request,rows}

private[chronicle] enum HeldServingDamage(val row: HeldRestoreJournal.Row) {
  case MissingReceipt(replacement: HeldRestoreJournal.Row) extends HeldServingDamage(replacement)
  case BorrowedReceipt(replacement: HeldRestoreJournal.Row) extends HeldServingDamage(replacement)
  /** The stored installation names a birth or revision binding other than the live source's,
    * under a receipt valid for the stored row. */
  case ForeignBinding(replacement: HeldRestoreJournal.Row) extends HeldServingDamage(replacement)
}

private[chronicle] enum ForeignHeldIdentity {
  case StoredSeparately, DerivedFromBinding
}

private[chronicle] enum HeldPostingDamage {
  case Delete
  case Misattribute(writer: UUID)
}

private[chronicle] final case class HeldPostingWriter(generation: UUID, revision: Option[Int])

private[chronicle] abstract class HeldServingContract(backend: PiecesPreparationContract.Backend,
  foreignIdentity: ForeignHeldIdentity = ForeignHeldIdentity.StoredSeparately) extends munit.FunSuite {
  protected def lane(archive: SessionArchive): HeldRestoreSwitch.Lane
  protected def withServingFixture(settings: Config,form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    backend.use(settings,form)(work)
  protected def deploy(f: PiecesPreparationContract.Fixture,settings: Config): SessionArchive = f.startTransitionProfile(settings)._1
  protected def overwriteTerminal(t: Plant,damage: HeldServingDamage): Unit
  protected def readTerminal[A](t: Plant,id: UUID)(read: (HeldRestoreJournal.Reader,RetrievalReads) => A): A =
    t.l.read(id,None)(s => read(s.journal,s.index))
  protected def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config): (SearchIndex,Joined)
  protected def aggregateFence(t: Plant,change: () => Unit): (SearchIndex,ReadBudget)
  protected def tiedMessages: List[String]
  protected def seed(archive: SessionArchive,generation: java.util.UUID): Unit = ()
  /** Resolve the physical key once; every invocation reads that same key from storage. */
  protected def postingReader(archive: SessionArchive,id: UUID): () => Option[HeldPostingWriter]
  protected def damage(archive: SessionArchive,id: UUID,damage: HeldPostingDamage): Unit
  protected def observeBodies[A](t: Plant,chunk: UUID)(work: (Joined,() => Int,() => Int) => A): A
  protected def claimCarried(archive: SessionArchive,id: UUID,child: UUID): Unit
  protected val config=PiecesCarryFixture.config
  protected final case class Plant(f: PiecesPreparationContract.Fixture,active: SessionArchive,deployed: Config,door: SearchIndex,joined: Joined,l: HeldRestoreSwitch.Lane,p: Outcome.Prepared) {
    def view=ContentView(1,Some(p.row.seal.binding.source.generation))
    def archive=new ManifestArchiveDoor(joined,(_,_,_) => fail("no producer lookup"))
  }
  private def servingCase(settings: Config,form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = {
    var started=false; var completed=false
    withServingFixture(settings,form) { fixture =>
      assert(!started,"serving fixture invoked the test twice")
      started=true
      work(fixture)
      completed=true
    }
    assert(completed,s"serving fixture did not complete the $form case")
  }
  private def checkPreparedForm(prepared: Outcome.Prepared,form: SpaceForm): Unit = {
    val expected=form match {
      case SpaceForm.Piece => ManifestVectorForm.Float32
      case SpaceForm.Text => ManifestVectorForm.Float16
    }
    assertEquals(prepared.row.seal.binding.form,expected)
  }
  protected def restored(work: Plant => Unit): Unit=plant(true,SpaceForm.Piece)(work)
  private def plant(advance: Boolean,form: SpaceForm)(work: Plant => Unit): Unit = {
    val a=config
    val b=a.copy(embedding=a.embedding.copy(revision="held-serving-space-b"))
    servingCase(a,form) { f =>
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,a)
      assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,List(3d,4d,0d)))))
      seed(f.archive,f.archive.session(Owner,id).view.generationId.get)
      if(advance) f.archive.ingest(Owner,PublicationFixtures.request(List(PublicationFixtures.message("later",0,"aheadonly")),Some(c.snapshot.source),1))
      val active=deploy(f,b)
      val l=lane(active)
      val writer=new HeldRestoreWriter(l.preparation)
      var out=writer.open(id)
      var steps=0
      while(out.isInstanceOf[Outcome.More] && steps<100) {
        out=writer.advance(out.asInstanceOf[Outcome.More].cursor,8); steps+=1
      }
      val prepared=out.asInstanceOf[Outcome.Prepared]
      checkPreparedForm(prepared,form)
      new HeldRestoreSwitch(l).install(prepared)
      val (search,joined)=readers(f,active,b)
      work(Plant(f,active,b,search,joined,l,prepared))
    }
  }
  private val filter=SearchFilter(None,None,None,None,Nil)
  private val q=SearchQuery(PiecesPreparationContract.Marker,SearchMode.Lexical,filter,1,1)
  private final case class StoredTerminal(row: HeldRestoreJournal.Row,head: Option[ManifestHead],anchor: Option[StageToken])

  private def terminal(t: Plant): StoredTerminal = {
    val id=t.p.row.cursor.session; val stage=t.p.row.stage.get.stage
    readTerminal(t,id)((journal,index) => StoredTerminal(journal.current.get,index.manifestHead(id.toString),
      journal.anchor(stage.incarnation,stage.version)))
  }
  private def installed(t: Plant): StoredTerminal = {
    val original=terminal(t); val receipt=original.row.receipt.get
    assertEquals(original.head,Some(receipt.head))
    assertEquals(original.anchor,Some(receipt.token.stage))
    assertEquals(receipt,original.row.installed(receipt.life,receipt.head))
    original
  }
  protected final def writeThroughPreparation(t: Plant,damage: HeldServingDamage): Unit = {
    val id=damage.row.cursor.session
    t.l.preparation.unit(id,false) { s =>
      damage match {
        case HeldServingDamage.MissingReceipt(replacement) =>
          val installed=s.journal.current.get
          assertEquals(installed.receipt.map(_.head),s.index.manifestHead(id.toString))
          assert(installed.receipt.nonEmpty)
          assertEquals(installed.copy(receipt=None),replacement)
        case _ => ()
      }
      s.journal.save(damage.row)
    }
  }
  private def plantDamage(t: Plant,original: StoredTerminal,damage: HeldServingDamage): HeldRestoreJournal.Row = {
    val expected=damage match {
      case HeldServingDamage.ForeignBinding(row) if foreignIdentity==ForeignHeldIdentity.DerivedFromBinding =>
        // Derive the canonical expectation from the actual sealed proof, not the damage writer's reconstruction.
        val proof=t.l.read(row.cursor.session,None)(_.source.checkpoint().get)
        val seal=HeldPiecesWork.seal(row.seal.binding,proof)
        val rebuilt=row.copy(seal=seal,effective=seal.request.copy(target=row.effective.target),receipt=None)
        val receipt=row.receipt.get
        rebuilt.copy(receipt=Some(rebuilt.installed(receipt.life,receipt.head)))
      case _ => damage.row
    }
    overwriteTerminal(t,damage)
    val observed=terminal(t)
    assertEquals(observed,original.copy(row=expected))
    observed.row
  }
  private def removeReceipt(t: Plant): Unit = {
    val original=installed(t)
    val _ = plantDamage(t,original,HeldServingDamage.MissingReceipt(original.row.copy(receipt=None)))
  }

  private def totals(door: SearchIndex,reader: String,offset: Int = 1) = {
    val tail=door.search(reader,q.copy(offset=offset),SessionScope.none,None,ReadBudget.unrestricted)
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
  test("disabling the reader account removes shared held and ordinary aggregates without revoking sharing") { plant(false,SpaceForm.Piece) { t =>
    println(s"RR load shared USER disablement: ${java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage}")
    val member="b"; val control="c"
    def share(owner: String): Unit = {
      val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
      t.f.verifyOwners.mutate(owner) { u => u.created(group,"held and ordinary"); u.invited(invitation,group,member) }
      t.f.verifyOwners.mutate(member)(_.accepted(invitation,group))
    }
    share(Owner)
    def seen(door: SearchIndex,reader: String)=totals(door,reader,2)
    val held=seen(t.door,member)
    assertEquals(held,seen(t.door,Owner))
    assertEquals(held._1,1); assertEquals(held._2.projects.map(_.count),List(1)); assertEquals(held._3,List(Facet("tag0",1)))

    share(control)
    val ordinary=t.active.ingest(control,request(1,None,0)).sessionId
    val c=t.active.claim(Set(t.deployed.profile),ClaimScope.Owner(control),300).get
    assertEquals(c.sessionId,ordinary)
    assert(t.active.publishProblems(c,rows(c,2,List(0d,0d,1d))))
    val ordinaryOnly=seen(t.door,control)
    assertEquals(ordinaryOnly,held)
    val both=seen(t.door,member)
    assertEquals(both._1,2); assertEquals(both._2.projects,held._2.projects.map(_.copy(count=2)))
    assertEquals(both._3,List(Facet("tag0",2)))

    def start(enabled: Boolean): SearchIndex = {
      val declared=t.deployed.copy(users=t.deployed.users.map(u => if(u.id==member) u.copy(enabled=enabled) else u))
      val active=deploy(t.f,declared)
      readers(t.f,active,declared)._1
    }
    val disabled=start(false)
    assertEquals(seen(disabled,member),(0,FacetsResult(Nil,Nil,Nil),List.empty[Facet]))
    assertEquals(seen(disabled,Owner),held)
    assertEquals(seen(disabled,control),ordinaryOnly)
    assertEquals(seen(start(true),member),both)
  }}
  test("disabling the publication owner removes held and ordinary aggregates while the member stays enabled") { plant(false,SpaceForm.Piece) { t =>
    val member="b"
    val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
    t.f.verifyOwners.mutate(Owner) { u => u.created(group,"held and ordinary"); u.invited(invitation,group,member) }
    t.f.verifyOwners.mutate(member)(_.accepted(invitation,group))
    val ordinary=t.active.ingest(Owner,request(1,None,0)).sessionId
    def next(): Claim = t.active.claim(Set(t.deployed.profile),ClaimScope.Owner(Owner),300).get
    val first=next()
    val c=if(first.sessionId==ordinary) first else {
      assertEquals(first.sessionId,t.p.row.cursor.session)
      next()
    }
    assertEquals(c.sessionId,ordinary)
    assert(t.active.publishProblems(c,rows(c,1,List(0d,0d,1d))))
    val both=totals(t.door,member,2)
    assertEquals(both._1,2)
    assertEquals(both._2.projects.map(_.count),List(2))
    assertEquals(both._3,List(Facet("tag0",2)))
    val ordinaryView=t.active.asInstanceOf[SessionReads].session(Owner,ordinary).view
    def views(door: SearchIndex): Set[ContentView] =
      door.search(member,q.copy(limit=2,offset=0),SessionScope.none,None,ReadBudget.unrestricted).hits.map(_.session.view).toSet
    assertEquals(views(t.door),Set(t.view,ordinaryView))
    def start(enabled: Boolean): SearchIndex = {
      val declared=t.deployed.copy(users=t.deployed.users.map(u => if(u.id==Owner) u.copy(enabled=enabled) else u))
      val active=deploy(t.f,declared)
      readers(t.f,active,declared)._1
    }
    val disabled=start(false)
    assertEquals(totals(disabled,member,2),(0,FacetsResult(Nil,Nil,Nil),List.empty[Facet]))
    assertEquals(views(disabled),Set.empty[ContentView])
    val enabled=start(true)
    assertEquals(totals(enabled,member,2),both)
    assertEquals(views(enabled),Set(t.view,ordinaryView))
  }}
  test("corrupt state: a lost receipt refuses the hit; unbound aggregate shapes retain the index counts") { restored { t =>
    val own=totals(t.door,Owner); assertEquals(own._1,1)
    removeReceipt(t)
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
    assertEquals(table.total,0L); removeReceipt(t)
    assertEquals(intercept[DomainError](table).code,"projection")
  }}
  test("the installed life and metadata revision cannot be borrowed from another head") { restored { t =>
    val original=installed(t)
    val r=original.row.receipt.get
    for(bad <- List(r.copy(life=r.life.copy(epoch=r.life.epoch+1)),r.copy(head=r.head.copy(metadataRevision=UUID.randomUUID().toString)))) {
      val _ = plantDamage(t,original,HeldServingDamage.BorrowedReceipt(original.row.copy(receipt=Some(bad))))
      assertEquals(intercept[DomainError](hit(t.door)).code,"projection")
      assertEquals(intercept[DomainError](t.archive.planBrowse(Owner,word).execute(Owner,Nil)).code,"projection")
    }
  }}
  test("a consistent receipt and checkpoint for another birth or published revision binding proves neither") { restored { t =>
    val original=installed(t); val row=original.row; val receipt=row.receipt.get
    val binding=row.seal.binding; val source=binding.source
    for(foreign <- List(source.copy(firstRevision=UUID.randomUUID()),source.copy(revisionBinding=UUID.randomUUID()))) {
      val altered=row.copy(seal=row.seal.copy(binding=binding.copy(source=foreign)),receipt=None)
      val damage=HeldServingDamage.ForeignBinding(altered.copy(receipt=Some(altered.installed(receipt.life,receipt.head))))
      val observed=plantDamage(t,original,damage)
      assertNotEquals(observed.seal.binding.source,source)
      assertEquals(observed.seal.binding.source,foreign)
      assertEquals(observed.seal.copy(binding=binding,request=row.seal.request),row.seal)
      assertEquals(observed.effective.target,row.effective.target)
      assertEquals(observed.copy(seal=row.seal,effective=row.effective,receipt=row.receipt),row)
      assertEquals(observed.receipt,Some(observed.installed(receipt.life,receipt.head)))
      assertEquals(intercept[DomainError](hit(t.door)).code,"projection")
    }
  }}
  for(wrong <- List(false,true)) test(s"damaged posting (misattributed=$wrong) refuses a restored witness on all doors") { restored { t =>
    val chunk=hit(t.door).hits.head.chunks.head
    observeBodies(t,chunk.id) { (joined,delivered,validated) =>
      val archive=new ManifestArchiveDoor(joined,(_,_,_) => fail("no producer lookup"))
      def table=archive.planBrowse(Owner,word).execute(Owner,Nil)
      def cards=archive.planSearch(Owner,word,ReadBudget.unrestricted).execute(Owner,Nil)
      def bodyReads[A](request: => A): (A,Int) = {
        val before=delivered()
        val result=request
        (result,delivered()-before)
      }
      // Table validates the selected publication locator without fetching its body. The
      // posting-only fault below must reach this same validation, not just hide the row.
      val beforeTable=validated()
      val (soundTable,tableReads)=bodyReads(table)
      assertEquals(soundTable.rows.map(_.matchedView),List(Some(t.view)))
      assert(validated()>beforeTable)
      val (soundCards,cardReads)=bodyReads(cards)
      assertEquals(soundCards.evidence.flatMap(_.matches.map(_.view)),List(t.view))
      val readPosting=postingReader(t.f.archive,chunk.id)
      val before=readPosting().get
      assertEquals(before.generation,t.view.generationId.get)
      val wrongWriter=UUID.randomUUID()
      val fault=if(wrong) HeldPostingDamage.Misattribute(wrongWriter) else HeldPostingDamage.Delete
      // The versioned posting qualifies its writer by revision; the others by generation alone.
      val expected=Option.when(wrong)(before.revision match {
        case Some(revision) => before.copy(revision=Some(revision+1))
        case None => before.copy(generation=wrongWriter)
      })
      damage(t.f.archive,chunk.id,fault)
      assertEquals(readPosting(),expected)
      val noMaterialization=ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit=fail("unbound MCP reference admitted") })
      assertEquals(intercept[DomainError](t.door.search(Owner,q.copy(offset=0),SessionScope.none,None,noMaterialization)).code,"projection")
      val (refusedTable,damagedTableReads)=bodyReads(intercept[DomainError](table))
      val (refusedCards,damagedCardReads)=bodyReads(intercept[DomainError](cards))
      assertEquals(refusedTable.code,"projection")
      assertEquals(refusedCards.code,"projection")
      assertEquals((damagedTableReads,damagedCardReads),(0,0),"damaged Table and Cards body reads")
      assertEquals((tableReads,cardReads),(0,1),"sound Table and Cards body reads")
    }
  }}
  for(form <- backend.forms) test(s"returning to A admits A's original $form vector; equal width under B did not") { plant(true,form) { t =>
    val direction=List(3d,4d,0d)
    def nearest(door: SearchIndex)=door.search(Owner,q.copy(mode=SearchMode.Semantic,offset=0),SessionScope.none,Some(direction),ReadBudget.unrestricted)
    assertEquals(nearest(t.door).total,0)
    val active=deploy(t.f,config); val (door,joined)=readers(t.f,active,config)
    val result=nearest(door); assertEquals(result.total,1); assertEquals(result.hits.map(_.session.view),List(t.view))
    assert(result.hits.head.score>0.999999)
    val cards=new ManifestArchiveDoor(joined,(_,_,_)=>fail("no lookup")).planSearch(Owner,word.copy(expression="mode:semantic observation",preferRelevance=true),ReadBudget.unrestricted)
    val shown=cards.execute(Owner,cards.embeddings.map(ArchiveVector(_,direction)))
    val evidence=shown.evidence.flatMap(_.matches)
    assertEquals(evidence.map(_.view).distinct,List(t.view)); assertEquals(evidence.map(_.span.messageId),tiedMessages)
  }}
  test("a consent change at card admission vetoes the already selected page") { restored { t =>
    var changed=false
    val budget=ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit=if(!changed) { changed=true; t.f.indexing(false) } })
    assertEquals(intercept[DomainError](t.archive.planSearch(Owner,word,budget).execute(Owner,Nil)).code,"unavailable"); assert(changed)
  }}
  test("the final consent epoch veto also withholds totals, facets and tags with no piece refs") { restored { t =>
    val reads=List[(SearchIndex,ReadBudget) => Any](
      (d,b)=>d.search(Owner,q,SessionScope.none,None,b),
      (d,b)=>d.facets(Owner,filter,SessionScope.none,b),
      (d,b)=>d.tags(Owner,TagSearchQuery("tag0",filter,None,10,SessionScope.none),b))
    reads.foreach { run =>
      var moved=false
      val (index,budget)=aggregateFence(t,()=>if(!moved) { t.f.indexing(false); moved=true })
      assertEquals(intercept[DomainError](run(index,budget)).code,"unavailable"); assert(moved)
      t.f.indexing(true)
    }
  }}
  test("a lower scoring restored session cannot authorize a clause count from outside the card page") { restored { t =>
    val active=deploy(t.f,config); val (_,joined)=readers(t.f,active,config)
    val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
    t.f.verifyOwners.mutate("b") { u => u.created(group,"two publishers"); u.invited(invitation,group,Owner) }
    t.f.verifyOwners.mutate(Owner)(_.accepted(invitation,group))
    val winner=active.ingest("b",request(1,None,0)).sessionId
    val c=active.claim(Set(config.profile),ClaimScope.Owner("b"),300).get
    val direction=List(0d,0d,1d); assert(active.publishProblems(c,rows(c,2,direction)))
    val door=new ManifestArchiveDoor(joined,(_,_,_)=>fail("no lookup")); val query=word.copy(expression="mode:semantic observation",limit=1,preferRelevance=true)
    def found={ val plan=door.planSearch(Owner,query,ReadBudget.unrestricted); plan.execute(Owner,plan.embeddings.map(ArchiveVector(_,direction))) }
    val before=found; assertEquals(before.page.total,2L); assertEquals(before.page.rows.map(_.head.id),List(winner))
    removeReceipt(t); assertEquals(intercept[DomainError](found).code,"projection")
  }}
  test("a held receipt does not bypass pending or unknown standing") { plant(false,SpaceForm.Piece) { t =>
    def semantic=t.door.search(Owner,q.copy(mode=SearchMode.Semantic,offset=0),SessionScope.none,Some(List(3d,4d,0d)),ReadBudget.unrestricted)
    assertEquals(intercept[DomainError](semantic).code,"embedding-change")
    t.f.retarget("unknown-held-serving-target",2L)
    assertEquals(intercept[DomainError](semantic).code,"unavailable")
  }}
  for(purge <- List(false,true)) test(s"a previous held witness never hydrates through its successor (purge/recreate=$purge)") { restored { t =>
    import ManifestArchiveInterfaces.*
    val chunk=hit(t.door).hits.head.chunks.head; val id=t.p.row.cursor.session
    val page=ManifestArchiveRules.page(Surface.Table,Owner,word)
    val installed=t.l.read(id,None)(_.journal.current.get.receipt.get)
    val a=Address(ValueCorpus.Publications,id,installed.head.pin.version,Some(installed.head.pin.id),installed.life,0,chunk.id.toString)
    val bound=t.joined.joined(Owner,page,ReadBudget.unrestricted)(_.hydration.bind(a))
    def table=t.archive.planBrowse(Owner,word).execute(Owner,Nil)
    def cards=t.archive.planSearch(Owner,word,ReadBudget.unrestricted).execute(Owner,Nil)
    val beforeTable=table; val beforeCards=cards
    assertEquals(beforeTable.total,1L); assertEquals(beforeTable.rows.map(_.matchedView),List(Some(t.view)))
    assertEquals(beforeCards.page.total,1L); assertEquals(beforeCards.page.rows.map(_.matchedView),List(Some(t.view)))
    assertEquals(beforeCards.evidence.flatMap(_.matches.map(_.view)),List(t.view))
    if(purge) {
      t.f.purgeFilled(id)
      val next=t.f.verifyWrite { (i,_) => val absent=i.incarnation(id.toString); i.createIncarnation(id.toString,absent)(!absent.live) }
      assertNotEquals(next,installed.life)
    } else {
      val c=t.active.claim(Set(t.deployed.profile),ClaimScope.Owner(Owner),300).get
      assert(t.active.publishProblems(c,rows(c,2,List(0d,0d,1d))))
      val fresh=t.door.search(Owner,q.copy(query="aheadonly",offset=0),SessionScope.none,None,ReadBudget.unrestricted)
      assertEquals(fresh.hits.map(_.session.view.revision),List(2))
    }
    assertEquals(hit(t.door).total,0)
    val afterTable=table; val afterCards=cards
    assertEquals((afterTable.rows,afterTable.total),(Nil,0L))
    assertEquals((afterCards.page.rows,afterCards.page.total,afterCards.evidence),(Nil,0L,Nil))
    assertEquals(intercept[DomainError](t.joined.joined(Owner,page,ReadBudget.unrestricted)(_.hydration.piece(bound))).code,"projection")
  }}
  test("a carried slot belongs to its original writer but is delivered as the installed child") { servingCase(config,SpaceForm.Piece) { f =>
    val line=new PiecesCarryFixture.Line(f,config,List(3d,4d,0d),Vector(4,6),true)
    val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
    val rootView=line.view
    val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
    val b=config.copy(embedding=config.embedding.copy(revision="held-carried-B")); val active=deploy(f,b)
    val l=lane(active); val restored=HeldServingMeasurement.install(l,line.session,6)
    checkPreparedForm(restored,SpaceForm.Piece)
    val view=ContentView(2,Some(restored.row.seal.binding.source.generation)); val (door,joined)=readers(f,active,b)
    val oldId=ProblemPassages.pieceId(root.runId,0L)
    val lookup=q.copy(query="\"dense finding 0\"",offset=0)
    def found=door.search(Owner,lookup,SessionScope.none,None,ReadBudget.unrestricted)
    assertEquals(found.hits.flatMap(h=>h.chunks.map(c=>(h.session.view,c.id))),List(view -> oldId))
    val readPosting=postingReader(active,oldId)
    val before=readPosting().get
    assertEquals(before.generation,rootView.generationId.get)
    assert(before.revision.forall(_==rootView.revision))
    val childGeneration=view.generationId.get
    assertNotEquals(before.generation,childGeneration)
    val expected=HeldPostingWriter(childGeneration,before.revision.map(_ => view.revision))
    claimCarried(active,oldId,childGeneration)
    assertEquals(readPosting(),Some(expected))
    assertEquals(intercept[DomainError](found).code,"projection")
    val archive=new ManifestArchiveDoor(joined,(_,_,_)=>fail("no lookup"))
    assertEquals(intercept[DomainError](archive.planSearch(Owner,word.copy(expression="mode:lexical "+lookup.query),ReadBudget.unrestricted).execute(Owner,Nil)).code,"projection")
  }}
}

/** Reporting runs use a version-zero root; the scale is never part of a timed test case. */
private[chronicle] object HeldServingMeasurement {
  val full=80096
  def size(args: Array[String]): Int = args.toList match {
    case List("small") => 4
    case Nil =>
      val load=java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
      require(load>=0 && load<80,s"large plant not admitted at $load"); full
    case _ => throw new IllegalArgumentException("expected no arguments or small")
  }
  val direction=List.tabulate(256)(i=>((i%47)+1).toDouble/47)
  def config: Config = { val base=PiecesCarryFixture.config; base.copy(embedding=base.embedding.copy(dimensions=direction.size)) }
  def next(a: Config): Config=a.copy(embedding=a.embedding.copy(revision="serving-measure-B"))
  def install(l: HeldRestoreSwitch.Lane,id: UUID,n: Int): HeldRestorePreparation.Outcome.Prepared = {
    val writer=new HeldRestoreWriter(l.preparation); var step=writer.open(id); var units=0L
    while(step.isInstanceOf[Outcome.More] && units<n*4L+100) { step=writer.advance(step.asInstanceOf[Outcome.More].cursor,128); units+=1 }
    val h=step.asInstanceOf[Outcome.Prepared]; require(new HeldRestoreSwitch(l).install(h).content.next==n); h
  }
  def damage(l: HeldRestoreSwitch.Lane,p: Outcome.Prepared): Unit = l.preparation.unit(p.row.cursor.session,false) { s =>
    val r=s.journal.current.get; require(r.receipt.nonEmpty); s.journal.save(r.copy(receipt=None))
  }
  def read(joined: Joined,door: SearchIndex,n: Int,text: String,corrupt: Boolean)(observe: (String,() => (Int,Long)) => Unit): Unit = {
    val archive=new ManifestArchiveDoor(joined,(_,_,_)=>throw new AssertionError("no producer lookup"))
    for(terms <- List(List(0),List(0,n-1))) {
      val q=ArchiveQuery("mode:lexical "+terms.map(i=>s"\"$text $i\"").mkString("("," OR ",")"),ArchiveSort.Title,SortDirection.Asc,None,10,false)
      observe(s"cards-${terms.size}",()=>{
        var bytes=0L; val budget=ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit={ bytes+=n } })
        val plan=archive.planSearch(Owner,q,budget)
        try { val result=plan.execute(Owner,Nil); require(!corrupt && result.page.total==1); (result.evidence.flatMap(_.matches).size,bytes) }
        catch { case e: DomainError if corrupt && e.code=="projection" => (0,bytes) }
      })
    }
    observe("mcp",()=>{
      var bytes=0L; val budget=ReadBudget.admitted(new ReadAdmission { def consume(n: Long): Unit={ bytes+=n } })
      val q=SearchQuery(s"\"$text ${n-1}\"",SearchMode.Lexical,SearchFilter(None,None,None,None,Nil),1,0)
      try { val result=door.search(Owner,q,SessionScope.none,None,budget); require(!corrupt && result.total==1); (result.hits.size,bytes) }
      catch { case e: DomainError if corrupt && e.code=="projection" => (0,bytes) }
    })
  }
}

package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.collection.mutable
import scala.concurrent.duration.*

/** Search and the archive index beside the store's upkeep, on both stores: where the ports of slice F8 ([[SearchIndex]],
  * [[ArchiveIndex]]) meet those of slice F4 ([[StorageMaintenance]], [[AccessEpochs]], the worker's retirement and the
  * owner's purge). StorageMaintenanceContract holds that a pass is invisible to the reads of a session; here the same
  * is held of search, facets, the tag catalog, the archive and a source search, for a pass and for the worker's
  * retirement (after a root, an incremental version and an explicit rebuild's publication), with what the store then
  * keeps for search (ContractStore.searchRows: nothing but what is published). A purge takes a source's hits, tags and
  * archive row from every reader and leaves nothing of it for search. And the fence of the indexes' reads is the
  * indexing epoch: a read fails `unavailable` exactly when that epoch moved while it ran.
  *
  * Not here: `browse` under the fence (it charges nothing, so no case can change a choice inside one); what leftover
  * entries cost a semantic search on PostgreSQL before a pass (SemanticLegBudgetTest); how a step is bounded
  * (StagedGenerationTest, GenerationLineageTest). */
abstract class SearchMaintenanceContract(adapter: StoreAdapter) extends munit.FunSuite {
  import ArchiveStateFixtures.{claim,pass}
  import PublicationFixtures.{Scripted,Vectors,dense,request}
  override val munitTimeout=adapter.caseBound(3.minutes)
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** What every case here needs of its store: sessions, their jobs, publications, the search index and the archive
    * index, whose answers each case compares ([[answers]]) or reads. A case that asserts search entries of what is
    * not published, or stops a publication in its search entries, is a case of the stores whose publication has
    * that last phase (StoreAdapter.lastPhase), as the cases of the phase in PublicationContract are. */
  private val maintained=List(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Search,StorePart.Archive)
  private val none=SearchFilter(None,None,None,None,Nil)
  private val east=List(1.0,0.0,0.0)

  /** A revision of one message a piece, published by the port alone: staged and switched as a root, every piece with
    * the generated `tags`, and no retirement after the switch. `of`: the source and its head revision, for a later
    * revision of a source. Returns the claim that published. */
  private def publish(s: ContractStore,owner: String,texts: List[String],tags: List[String],of: Option[(UUID,Int)]=None): Claim = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,None,index))
    val raw=messages.map(value => Wire.encode(Message.codecJson,value).noSpaces).mkString("","\n","\n")
    val revision=base.copy(source=of.fold(base.source)((id,_) => s.headSnapshot(owner,id).source),expectedRevision=of.fold(0)(_._2),messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val receipt=s.archive.ingest(owner,revision); val taken=claim(s,owner)
    assertEquals((taken.sessionId,taken.revision),(receipt.sessionId,receipt.revision))
    val pieces=messages.map(message => Fragments.split(List(message)).head.copy(sessionId=receipt.sessionId,summary="synthetic summary",tags=tags))
    // The port's publication: the suites' `publish` retires after its switch, as the worker does.
    assert(s.archive.publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,pieces.map(IndexedChunk(_,east))))))
    taken
  }
  /** A worker's archive whose retirement is left undone, as when the worker stops after its switch: the claims it was
    * asked to retire, and the parents its publications were given. */
  private final class Unretired(delegate: SessionArchive) extends ForwardingArchive(delegate) {
    val left=mutable.ListBuffer.empty[Claim]; val parents=mutable.ListBuffer.empty[Option[PublicationParent]]
    override def retire(claim: Claim): Unit = { left+=claim; () }
    override def publicationParent(claim: Claim): Option[PublicationParent] = { val parent=delegate.publicationParent(claim); parents+=parent; parent }
  }
  /** Owner a's session of 120 pieces, published as a root and retired, then, with 130 messages appended, published as
    * the next version of that lineage by a worker that stops after its switch: the parent's pieces that the version
    * wrote again are left for retirement. Called while no other job is queued. Returns the session and the claim whose
    * retirement is left. */
  private def versioned(s: ContractStore): (UUID,Claim) = {
    val unretired=new Unretired(s.archive); val model=new Scripted
    def once(): Boolean = ModelFixtures.worker(unretired,model,new Vectors,s.config,new WorkerLog().logger).once.unsafeRunSync()
    val first=s.archive.ingest("a",request(dense(120))); assert(once())
    s.archive.retire(unretired.left.last)
    assertEquals(s.retirements,0)
    s.archive.ingest("a",request(dense(250),Some(s.headSnapshot("a",first.sessionId).source),1)); assert(once())
    assertEquals(s.archive.session("a",first.sessionId).view.revision,2)
    assert(unretired.parents.last.nonEmpty,"the second publication is the next version of the first one's lineage")
    (first.sessionId,unretired.left.last)
  }
  /** A session of `owner` whose one publication the store stopped in the second range of its search entries, the first
    * range written, and whose job then ended Failed: its staged generation, with the entries of 500 pieces, has no run
    * to continue it. Returns the session, the job and the staged generation. */
  private def stoppedInSearchEntries(s: ContractStore,owner: String): (UUID,UUID,UUID) = {
    val receipt=s.archive.ingest(owner,request(dense(640))); val attempt=claim(s,owner)
    assertEquals(attempt.jobId,receipt.jobId)
    val rows=ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(attempt))
    s.failing(StoreFault(StoreOperation.SearchEntries(600),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    val failure=try { s.archive.publishProblems(attempt,rows); None } catch { case failed: StorageFailure => Some(failed.failureClass) }
    assertEquals(failure,Some(StorageFailureClass.DeadlineExceeded),"the publication was to stop in its search entries")
    val staged=s.staged(receipt.jobId).getOrElse(fail("the stopped publication staged nothing"))
    s.archive.fail(attempt,IndexingBudget.exceededCode)
    assertEquals(s.job(receipt.jobId).state,JobState.Failed)
    (receipt.sessionId,receipt.jobId,staged)
  }
  /** What the published generations of the sessions hold for search: their pieces, and the distinct generated tags of
    * each one's pieces. */
  private def held(s: ContractStore,sessions: List[(String,UUID)]): SearchRows = {
    val pieces=sessions.map { (owner,id) =>
      val view=s.archive.session(owner,id).view
      assert(view.generationId.nonEmpty,s"$owner's session $id has a published generation")
      Iterator.iterate(0)(_+100).map(offset => s.chunks(owner,id,view,offset,100).chunks).takeWhile(_.nonEmpty).flatten.toList
    }
    SearchRows(pieces.map(_.size).sum,pieces.map(_.flatMap(_.tags).distinct.size).sum)
  }
  private def answer(name: String)(body: => Any): String = name+" "+(try body.toString catch { case refused: DomainError => s"refused ${refused.code}" })
  /** Everything the two indexes answer the three users, each answer as text and a refusal as its code: search in every
    * mode for the empty text and for a word, facets, the whole tag catalog by pages, and the archive with the evidence
    * of a source search, for expressions of every mode. A case compares what it read at two moments. */
  private def answers(s: ContractStore): List[String] = List("a","b","c").flatMap { reader =>
    val searches=for(mode <- SearchMode.all; text <- List("","question")) yield
      answer(s"$reader search $mode '$text'")(s.search.search(reader,SearchQuery(text,mode,none,100,0),Option.when(mode!=SearchMode.Lexical)(east)))
    val catalog=answer(s"$reader tags")(Iterator.unfold(Option.empty[String]) { after => val page=s.search.tags(reader,TagSearchQuery("",none,after,2,SessionScope.none)); page.lastOption.map(last => page -> Some(last.value)) }.flatten.toList)
    val archive=for(expression <- List("","mode:lexical question","mode:semantic question","mode:hybrid (question OR status:failed)","tag:synthetic AND NOT status:queued")) yield {
      val parsed=ArchiveExpression.parse(expression); val vectors=if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,east))
      val query=ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Asc,None,10,false)
      answer(s"$reader browse '$expression'")(s.archiveIndex.browse(reader,query.copy(limit=100),parsed,vectors))+answer(" sourceSearch")(s.archiveIndex.sourceSearch(reader,query,parsed,vectors,ReadBudget.unrestricted))
    }
    searches++List(answer(s"$reader facets")(s.search.facets(reader,none)),catalog)++archive
  }

  if(adapter.lastPhase) on(maintained++List(StorePart.Accounts)*)("a maintenance pass changes no answer of search, facets, the tag catalog, the archive or a source search, whatever it removes: a replaced generation's search entries, an incremental version's superseded ones, a staged generation's, a purged source's content; afterwards the store keeps for search what is published and nothing else") { store { s =>
    val (version,_)=versioned(s)
    val first=publish(s,"a",List("question one","alpha"),List("first"))
    s.archive.retire(first)
    publish(s,"a",List("question two"),List("second"),Some((first.sessionId,1)))
    val purged=publish(s,"a",List("question purged"),List("purged")).sessionId
    s.purge(purged)
    val (_,job,staged)=stoppedInSearchEntries(s,"b")
    s.share("b","a")
    val control=publish(s,"c",List("question control","beta"),List("control")).sessionId
    val published=List(("a",version),("a",first.sessionId),("c",control))
    val before=answers(s)
    assert(before.exists(_.contains("question two")) && before.exists(_.contains("dense finding")),"the answers compared hold hits of both publications")
    val due=(s.leftBehind(purged),s.staged(job),s.retirements)
    assert(due._1>0 && due._2.contains(staged) && due._3>0,s"the pass has work of every kind: $due")
    val kept=held(s,published)
    assert(s.searchRows.entries>=kept.entries+500,s"entries of what is not published are left for the pass: ${s.searchRows}, published $kept")
    pass(s)
    assertEquals((s.leftBehind(purged),s.staged(job),s.retirements),(0,None,0),"the pass did its work")
    assertEquals(answers(s),before)
    assertEquals(s.searchRows,kept)
    assertEquals(held(s,published),kept)
    pass(s)
    assertEquals((answers(s),s.searchRows),(before,kept),"a second pass changes nothing")
  }}

  if(adapter.lastPhase) on(maintained*)("the worker's retirement after its switch changes no answer of the indexes either, and leaves nothing of its source for the maintenance: after an incremental version, whose parent's superseded pieces no queue names, and after a root that replaced a generation") { store { s =>
    val (version,claimed)=versioned(s)
    def retired(taken: Claim,published: List[(String,UUID)]): Unit = {
      val before=answers(s); val kept=held(s,published)
      assert(s.retirements>0,"the switch left its source's retirement")
      assert(s.searchRows.entries>kept.entries,s"the replaced pieces' search entries are left: ${s.searchRows}, published $kept")
      s.archive.retire(taken)
      assertEquals(s.retirements,0)
      assertEquals(answers(s),before)
      assertEquals(s.searchRows,kept)
      s.maintenance.retire.unsafeRunSync()
      assertEquals((answers(s),s.searchRows,s.retirements),(before,kept,0),"the maintenance finds nothing left")
    }
    retired(claimed,List(("a",version)))
    val first=publish(s,"a",List("question one","alpha"),List("first"))
    s.archive.retire(first)
    assertEquals(s.retirements,0,"a first publication replaces nothing")
    val second=publish(s,"a",List("question two"),List("second"),Some((first.sessionId,1)))
    retired(second,List(("a",version),("a",first.sessionId)))
  }}

  on(maintained++List(StorePart.Accounts,StorePart.OwnerRebuild)*)("an explicit rebuild's publication retires the source's earlier generations, and once its retirement has run the store keeps nothing of them for search: not of a version of a lineage, not of a generation stored without one; the retirement changes no answer of the indexes") { store { s =>
    val lineage=publish(s,"a",List("question one","alpha"),List("first"))
    s.archive.retire(lineage)
    val planted=s.archive.ingest("a",Fixtures.snapshot()).sessionId
    s.storePublication(claim(s,"a"),List(IndexedChunk(Chunk(UUID.randomUUID(),planted,"question planted","synthetic",List("planted-tag"),Nil,0.0),east)))
    val sessions=List(("a",lineage.sessionId),("a",planted))
    val earlier=sessions.map((owner,id) => id -> s.archive.session(owner,id).view).toMap
    assertEquals((s.searchRows,s.retirements),(held(s,sessions),0))
    s.rebuild("a")
    val rebuilt=List.fill(2)(claim(s,"a"))
    assertEquals(rebuilt.map(_.sessionId).toSet,sessions.map(_._2).toSet)
    rebuilt.foreach { taken =>
      val pieces=Fragments.split(taken.messages.decoded).map(_.copy(sessionId=taken.sessionId,summary="synthetic summary",tags=List("rebuilt")))
      assert(s.archive.publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,pieces.map(IndexedChunk(_,east))))))
    }
    earlier.foreach { (id,view) =>
      assertNotEquals(s.archive.session("a",id).view,view)
      assertEquals(intercept[DomainError](s.chunks("a",id,view)).code,"indexed-view-retired")
    }
    assert(s.retirements>0,"the switches left the retired generations' retirement")
    val before=answers(s)
    assert(before.exists(_.contains("rebuilt")) && !before.exists(_.contains("planted-tag")),"the answers are of the rebuild's publications")
    rebuilt.foreach(s.archive.retire)
    assertEquals(s.retirements,0)
    assertEquals(answers(s),before)
    assertEquals(s.searchRows,held(s,sessions))
  }}

  if(adapter.lastPhase) on(maintained++List(StorePart.Accounts)*)("a purge takes a session's hits, tags and archive row from every reader at once, and the store keeps nothing of it for search: not of its published generation, of one it replaced, of one stored without a lineage, or of one still staged") { store { s =>
    val kept=publish(s,"a",List("question kept"),List("kept-tag")).sessionId
    val replaced=publish(s,"a",List("question replaced"),List("replaced-tag"))
    publish(s,"a",List("question replacing","gamma"),List("replacing-tag"),Some((replaced.sessionId,1)))
    val planted=s.archive.ingest("b",Fixtures.snapshot()).sessionId
    s.storePublication(claim(s,"b"),List(IndexedChunk(Chunk(UUID.randomUUID(),planted,"question planted","synthetic",List("planted-tag"),Nil,0.0),east)))
    val (stopped,_,_)=stoppedInSearchEntries(s,"b")
    // c has no session of its own and reads a's and b's.
    s.share("a","c"); s.share("b","c")
    def hits(reader: String): Set[UUID] = { val result=s.search.search(reader,SearchQuery("",SearchMode.Lexical,none,100,0),None); assertEquals(result.total,result.hits.size); result.hits.map(_.session.id).toSet }
    def tags(reader: String): Set[String] = { val page=s.search.tags(reader,TagSearchQuery("",none,None,100,SessionScope.none)).map(_.value).toSet; assertEquals(s.search.facets(reader,none).tags.map(_.value).toSet,page); page }
    def rows(reader: String): Set[UUID] = { val result=s.archiveIndex.browse(reader,ArchiveQuery("",ArchiveSort.Title,SortDirection.Asc,None,100,false),ArchiveExpression.parse(""),Nil); assertEquals(result.total,result.rows.size.toLong); result.rows.map(_.head.id).toSet }
    assertEquals((hits("c"),rows("c")),(Set(kept,replaced.sessionId,planted),Set(kept,replaced.sessionId,planted,stopped)))
    assertEquals(tags("c"),Set("synthetic","kept-tag","replacing-tag","planted-tag"))
    assert(s.searchRows.entries>=held(s,List(("a",kept),("a",replaced.sessionId),("b",planted))).entries+501,s"the replaced and the staged generation have search entries: ${s.searchRows}")
    List(replaced.sessionId,planted,stopped).foreach(s.purge)
    assertEquals((hits("c"),rows("c"),tags("c")),(Set(kept),Set(kept),Set("synthetic","kept-tag")))
    assertEquals((hits("a"),rows("a"),tags("a")),(Set(kept),Set(kept),Set("synthetic","kept-tag")))
    assertEquals((hits("b"),rows("b"),tags("b")),(Set.empty[UUID],Set.empty[UUID],Set.empty[String]))
    assertEquals(s.searchRows,held(s,List(("a",kept))),"what the purged sources had for search went with them")
    val after=answers(s)
    pass(s)
    assertEquals((answers(s),s.searchRows),(after,held(s,List(("a",kept)))),"the pass that removes what the purges left changes nothing of it")
    s.purge(kept)
    assertEquals((hits("c"),rows("c"),tags("c"),s.searchRows),(Set.empty[UUID],Set.empty[UUID],Set.empty[String],SearchRows(0,0)))
  }}

  on(maintained++List(StorePart.Accounts)*)("a read of the indexes fails unavailable exactly when the indexing epoch moved while it ran: by an owner's indexing switched off or on, any owner's, or written again in another epoch; a choice that switches nothing and a change that advances the security epoch alone fail no read") { store { s =>
    publish(s,"a",List("question"),List("tag"))
    val expression="mode:lexical question"
    val reads: List[(String,ReadBudget => Any)]=List(
      "search" -> (budget => s.search.search("a",SearchQuery("",SearchMode.Lexical,none,10,0),None,budget)),
      "semantic search" -> (budget => s.search.search("a",SearchQuery("",SearchMode.Semantic,none,10,0),Some(east),budget)),
      "facets" -> (budget => s.search.facets("a",none,budget)),
      "tags" -> (budget => s.search.tags("a",TagSearchQuery("",none,None,10,SessionScope.none),budget)),
      "sourceSearch" -> (budget => s.archiveIndex.sourceSearch("a",ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Asc,None,10,false),ArchiveExpression.parse(expression),Nil,budget)))
    var planted=0L
    // In this order for each read: c's indexing is on before the first change and on again after the last.
    val changes: List[(String,Boolean,Boolean,() => Unit)]=List(
      ("c's indexing switched off",true,true,() => s.chooseIndexing("c",false)),
      ("c's indexing chosen off while it is off",false,false,() => s.chooseIndexing("c",false)),
      ("c's choice written again in another epoch",true,true,() => { planted+=100; s.indexing("c",false,planted) }),
      ("b disabled",false,true,() => s.disable("b")),
      ("c's indexing switched on",true,true,() => s.chooseIndexing("c",true)),
      ("b enabled",false,true,() => s.enable("b")))
    for((name,read) <- reads; (what,indexing,security,change) <- changes) {
      val plain=read(ReadBudget.unrestricted)
      var pending=Option(change)
      val budget=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { pending.foreach(_()); pending=None } })
      val epochs=(s.epochs.security(),s.epochs.indexing())
      val outcome=try Right(read(budget)) catch { case refused: DomainError => Left((refused.code,refused.detail)) }
      assertEquals(pending,None,s"$name charged nothing: the change was not made while it ran")
      assertEquals((s.epochs.indexing()>epochs._2,s.epochs.security()>epochs._1),(indexing,security),s"$name, $what: the epochs that moved")
      assertEquals(outcome,if(indexing) Left(("unavailable",AccessEpochs.indexingChanged)) else Right(plain),s"$name, $what")
    }
  }}
}
final class SearchMaintenanceDummyTest extends SearchMaintenanceContract(MemoryAdapter)
final class SearchMaintenancePostgresTest extends SearchMaintenanceContract(PostgresAdapter)
/** The same cases on a space of the form `text` (SV.R26): the steps of a pass beside searches of a space whose
  * vectors are an owner's texts', on PostgreSQL. */
final class SearchMaintenancePostgresPieceTest extends SearchMaintenanceContract(new PostgresFormAdapter(SpaceForm.Piece))

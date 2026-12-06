package chronicle

import chronicle.api.*
import java.util.UUID
import java.sql.Connection

object CurrentIndexDatabase extends munit.Assertions {
  /** The emptied database of [[PostgresAdapter]] with the default configuration. */
  def withDatabase(run: (Config,Database,PostgresArchive) => Unit): Unit = PostgresAdapter.database(Fixtures.config())(store => run(store.config,store.db,store.postgres))
  /** [[withDatabase]] with the configured embedding space registered in `form` (SV.R26). */
  def withDatabase(form: SpaceForm)(run: (Config,Database,PostgresArchive) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(store => run(store.config,store.db,store.postgres))
  def publication(claim: Claim,contextOnly: Boolean): ProblemsPublication = {
    val source=ProblemPassages.Source(claim.messages.decoded); var state=ProblemPassages.State.start(claim.sessionId,claim.runId); var builder=ProblemsPublication.empty
    var next=source.next(state.nextSource)
    while(next.nonEmpty) {
      val window=next.get
      val part=if(contextOnly) ProblemPassages.Part.context(ProblemPassages.Point(0,0),window.terminal)
        else ProblemPassages.Part(ProblemPassages.Point(0,0),window.terminal,state.carry.nonEmpty,"synthetic goal",Nil)
      val delta=ProblemPassages.accept(state,window,ProblemPassages.Decision(Vector(part)))
      builder=builder.append(delta,delta.pieces.map(piece => IndexedChunk(piece.chunk,List(1e-10,-0.0,1.25))).toList)
      state=delta.state; next=source.next(state.nextSource)
    }
    builder.append(ProblemPassages.finish(state,source),Nil).result
  }
  def status(db: Database,id: UUID): ReindexStatusResult = db.transaction { c => c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); ReindexCohort.status(c,"a",id) }
}

/** The cases of a rebuild's cohort, on a store whose configured embedding space is registered in `form`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): once for each form. */
abstract class ReindexCohortCases(form: SpaceForm) extends munit.FunSuite {
  import CurrentIndexDatabase.*
  /** CurrentIndexDatabase.withDatabase, the configured space in the suite's form. */
  private def withDatabase(run: (Config,Database,PostgresArchive) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(store => run(store.config,store.db,store.postgres))
  // Regression-origin: observing an already committed ingest receipt must not need a current model executor.
  test("GoodCommunication: receipt replay survives an unexecutable target while new ingestion remains fail-closed") { withDatabase { (_,db,archive) =>
    val original=Fixtures.snapshot(); val receipt=archive.ingest("a",original)
    db.transaction(c => Sql.exec(c,"UPDATE ch_owner_targets SET profile='unconfigured-policy' WHERE owner='a'"))
    assertEquals(archive.ingest("a",original),receipt)
    assertEquals(intercept[DomainError](archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))).code,"unavailable")
    assertEquals(db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_revisions")(_.getLong(1)).get),1L)
  }}
  test("GoodCommunication: bulk failed retry refuses a registered but unexecutable target") { withDatabase { (config,db,archive) =>
    archive.ingest("a",Fixtures.snapshot())
    val retired=IndexProfileCatalog.current(config.copy(annotation=config.annotation.copy(revision="unconfigured-revision")))
    db.transaction { c =>
      PostgresAdapter.registered(c,retired,form)
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=? WHERE owner='a'",retired.preferred.profile)
      Sql.exec(c,"UPDATE ch_jobs SET profile=?,state='Failed'",retired.preferred.profile)
    }
    val auth=new Auth(db,config); val owner=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
    assertEquals(intercept[DomainError](auth.previewRetryFailed(owner)).code,"unavailable")
    assertEquals(db.transaction(c => Sql.one(c,"SELECT state FROM ch_jobs")(_.getString(1)).get),"Failed")
  }}
  test("GoodCommunication: fixed-current rebuild preserves prior publication until atomic replacement then retires all old derived pins") { withDatabase { (config,db,archive) =>
    val original=Fixtures.snapshot(); val receipt=archive.ingest("a",original)
    val first=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(archive.publishProblems(first,publication(first,false))); val oldest=archive.session("a",receipt.sessionId).view
    archive.retry("a",receipt.jobId)
    val second=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    val secondPublication=publication(second,false)
    assert(archive.publishProblems(second,secondPublication)); val previous=archive.session("a",receipt.sessionId).view
    db.transaction { c =>
      Sql.exec(c,"UPDATE ch_generations SET profile='obsolete-library-policy' WHERE id IN(?,?)",oldest.generationId.get,previous.generationId.get)
      Sql.exec(c,"UPDATE ch_owner_targets SET profile='unconfigured-policy' WHERE owner='a'")
    }
    val service=new PostgresOwnerReindex(db); val plan=service.preview("a"); val id=UUID.randomUUID()
    assertEquals(plan.alreadyCurrent,0L); assertEquals(plan.replacements,1L); assertEquals(plan.targetProfile,config.profile)
    val result=service("a",id,plan.targetProfile,plan.selectionHash,true)
    assertEquals(result.queued,1L); assertEquals(result.alreadyCurrent,0L)
    assertEquals(service("a",id,plan.targetProfile,plan.selectionHash,true),result)
    assertEquals(archive.session("a",receipt.sessionId).view,previous)
    assert(archive.pageChunks("a",receipt.sessionId,0,100,Some(previous)).chunks.nonEmpty)
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,1,0,0,0,1))
    val replacement=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(replacement.runId!=second.runId)
    assert(archive.publishProblems(replacement,publication(replacement,true)))
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,1,1,0,0,0))
    val current=archive.session("a",receipt.sessionId).view
    assert(current!=previous); assertEquals(archive.passages("a",receipt.sessionId,0,100,Some(current)).format,PassageFormat.ContextAwareProblems)
    assertEquals(archive.pageChunks("a",receipt.sessionId,0,100,Some(current)).total,0)
    assertEquals(archive.passages("a",receipt.sessionId,0,100,Some(current)).total,0L)
    val readOld: List[() => Any]=List(
      () => archive.readSession("a",receipt.sessionId,Some(previous)),
      () => archive.messages("a",receipt.sessionId,0,100,Some(previous)),
      () => archive.pageChunks("a",receipt.sessionId,0,100,Some(previous)),
      () => archive.locateMessage("a",receipt.sessionId,previous,"u"),
      () => archive.searchSessionMessages("a",receipt.sessionId,previous,"synthetic",None,100),
      () => archive.passages("a",receipt.sessionId,0,100,Some(previous)),
      () => archive.passageSpans("a",receipt.sessionId,secondPublication.passages.head.id,0,100,Some(previous)),
      () => archive.pageChunks("a",receipt.sessionId,0,100,Some(oldest)))
    readOld.foreach(read => assertEquals(intercept[DomainError](read()).code,"indexed-view-retired"))
    assertEquals(intercept[DomainError](archive.messages("b",receipt.sessionId,0,1,Some(previous))).code,"not-found")
    val sourceOnly=ContentView(1,None)
    assertEquals(archive.messages("a",receipt.sessionId,0,100,Some(sourceOnly)).messages,SnapshotProjection(original).messages)
    assertEquals(archive.searchSessionMessages("a",receipt.sessionId,sourceOnly,"synthetic",None,100).hits,List(MessageSearchHit("u",0)))
    assertEquals(archive.raw("a",receipt.sessionId,Some(1)).files,original.files)
    db.transaction { c =>
      assertEquals(Sql.one(c,"SELECT count(*) FROM ch_generations WHERE session_id=? AND retired",receipt.sessionId)(_.getLong(1)).get,2L)
      assertEquals(Sql.one(c,"SELECT count(*) FROM ch_chunks")(_.getLong(1)).get,0L)
      assertEquals(Sql.one(c,"SELECT count(*) FROM ch_problem_passages")(_.getLong(1)).get,0L)
      assert(Sql.one(c,"SELECT count(*) FROM ch_context_spans WHERE generation=?",current.generationId.get)(_.getLong(1)).get>0)
      assertEquals(Sql.one(c,"SELECT count(*) FROM ch_jobs WHERE id=?",receipt.jobId)(_.getLong(1)).get,1L)
      assertEquals(Sql.one(c,"SELECT count(*) FROM ch_revisions")(_.getLong(1)).get,1L)
      assertEquals(Sql.one(c,"SELECT count(*) FROM ch_ingest_receipts WHERE owner='a' AND request_id=?",original.requestId)(_.getLong(1)).get,1L)
    }
  }}
  test("GoodCommunication: cohort totals are finite, completed outcomes persist, later HEADs are superseded not chased, purge cannot shrink totals") { withDatabase { (config,db,archive) =>
    val original=Fixtures.snapshot(); val receipt=archive.ingest("a",original)
    val service=new PostgresOwnerReindex(db); val plan=service.preview("a"); val id=UUID.randomUUID()
    service("a",id,plan.targetProfile,plan.selectionHash,true)
    val claim=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(archive.publishProblems(claim,publication(claim,true)))
    assertEquals(status(db,id).complete,1L)
    val again=service.preview("a"); val next=UUID.randomUUID()
    assertEquals(again.alreadyCurrent,0L); assertEquals(again.replacements,1L)
    service("a",next,again.targetProfile,again.selectionHash,true)
    val member=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    archive.ingest("a",Fixtures.snapshot())
    assertEquals(status(db,next),ReindexStatusResult(next,config.profile,1,0,0,0,1),"a member whose job keeps running can still complete")
    archive.fail(member,"model-http")
    assertEquals(status(db,next),ReindexStatusResult(next,config.profile,1,0,1,0,0))
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,1,1,0,0,0))
    val auth=new Auth(db,config); val owner=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
    auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.Purge(receipt.sessionId)))
    assertEquals(status(db,next).total,1L); assertEquals(status(db,next).superseded,1L)
    assertEquals(status(db,id).complete,1L)
  }}
  // Regression-origin: nonempty status rows must project the new optional stage, not read an absent JDBC column.
  test("GoodCommunication regression: nonempty IngestStatus reports an unknown historical stage as None") { withDatabase { (_,_,archive) =>
    val receipt=archive.ingest("a",Fixtures.snapshot())
    val result=archive.statuses("a",0,10)
    assertEquals(result.jobs.map(_.id),List(receipt.jobId)); assertEquals(result.jobs.head.failureStage,None)
  }}
  test("GoodCommunication regression: supersession replaces the error and clears its old annotation/embedding stage") { withDatabase { (_,db,archive) =>
    val original=Fixtures.snapshot(); val receipt=archive.ingest("a",original)
    val claim=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    archive.fail(claim,"model-timeout",IndexingStage.Embedding)
    archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    val stored=db.transaction(c => Sql.one(c,"SELECT error,failure_stage FROM ch_jobs WHERE id=?",receipt.jobId)(row => (row.getString(1),Option(row.getString(2))))).get
    assertEquals(stored,("superseded-revision",None))
  }}
  test("GoodCommunication regression: fifth lease exhaustion replaces the error with an unknown failure stage") { withDatabase { (_,db,archive) =>
    val receipt=archive.ingest("a",Fixtures.snapshot())
    (1 to 4).foreach { _ => val claim=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get; archive.fail(claim,"model-timeout",IndexingStage.Embedding) }
    val fifth=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",fifth.jobId))
    assertEquals(archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300),None)
    val stored=db.transaction(c => Sql.one(c,"SELECT error,failure_stage FROM ch_jobs WHERE id=?",receipt.jobId)(row => (row.getString(1),Option(row.getString(2))))).get
    assertEquals(stored,("lease-exhausted",None))
  }}
  test("GoodCommunication regression: superseded cohort revision may retire old payload on latest accepted replacement without completing its old member") { withDatabase { (config,db,archive) =>
    val original=Fixtures.snapshot(); val receipt=archive.ingest("a",original)
    val first=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(archive.publishProblems(first,publication(first,false))); val old=archive.session("a",receipt.sessionId).view
    val service=new PostgresOwnerReindex(db); val plan=service.preview("a"); val id=UUID.randomUUID()
    service("a",id,plan.targetProfile,plan.selectionHash,true)
    archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    val latest=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get; assertEquals(latest.revision,2)
    assert(archive.publishProblems(latest,publication(latest,false)))
    val replacement=archive.session("a",receipt.sessionId).view
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,1,0,1,0,0))
    val retirement=scala.util.Try(archive.pageChunks("a",receipt.sessionId,0,100,Some(old))).failed.toOption.collect { case error: DomainError => error.code }
    assertEquals(archive.raw("a",receipt.sessionId,Some(1)).files,original.files)
    archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=2))
    val ordinary=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(archive.publishProblems(ordinary,publication(ordinary,false)))
    val preserved=scala.util.Try(archive.pageChunks("a",receipt.sessionId,0,100,Some(replacement))).toOption.exists(_.chunks.nonEmpty)
    assertEquals((retirement,preserved),(Some("indexed-view-retired"),true),"retirement is required once, never consent to discard future ordinary history")
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,1,0,1,0,0))
  }}

  test("a rebuild that a start under another embedding space interrupts (U7.R6): its unfinished member reports superseded and its published one complete; its plan from before the start is refused, conflict, by the process that started and by the earlier one; the publication of a session's new job retires no earlier generation's payload") { PostgresAdapter.database(Fixtures.config()) { store =>
    val (config,db,archive)=(store.config,store.db,store.postgres); val next=EmbeddingSpaceCases.space(config,"space-2")
    val service=new PostgresOwnerReindex(db)
    def publish(process: SessionArchive,claim: Claim): Unit = assert(process.publishProblems(claim,publication(claim,false)))
    def next1(process: SessionArchive,profile: String): Claim = process.claim(Set(profile),ClaimScope.Owner("a"),300).getOrElse(fail("no job of a to claim"))
    // Two published sessions of the owner, and a rebuild of which one member publishes before the start.
    val sessions=List.fill(2) { val receipt=archive.ingest("a",Fixtures.snapshot()); publish(archive,next1(archive,config.profile)); receipt.sessionId }
    val earlier=sessions.map(session => session -> archive.session("a",session).view).toMap
    val id=UUID.randomUUID(); val plan=service.preview("a")
    assertEquals(service("a",id,plan.targetProfile,plan.selectionHash,true).queued,2L)
    val member=next1(archive,config.profile); publish(archive,member)
    val unreached=sessions.filterNot(_==member.sessionId).head
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,2,1,0,0,1))
    def retired(generation: UUID): (Boolean,Int) = db.transaction { c =>
      (Sql.one(c,"SELECT retired FROM ch_generations WHERE id=?",generation)(_.getBoolean(1)).get,Sql.one(c,"SELECT count(*) FROM ch_generation_retirements WHERE generation=? AND payload",generation)(_.getInt(1)).get)
    }
    assertEquals(retired(earlier(member.sessionId).generationId.get)._1,true,"the member's publication retired its session's earlier generation, as the rebuild intends")
    // A plan of another rebuild, which the owner has not confirmed when the start comes.
    val pending=service.preview("a")

    val changed=store.under(next)
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,2,1,1,0,0),"the member that the start ended is superseded")
    List[OwnerReindex](service,changed.reindex).foreach { process =>
      assertEquals(intercept[DomainError](process("a",UUID.randomUUID(),pending.targetProfile,pending.selectionHash,true)).code,"conflict")
    }
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,2,1,1,0,0))
    // The session's new job is no member: its publication under the other space fulfils no intent of the rebuild.
    val again=List.fill(2)(next1(changed.archive,next.profile))
    assertEquals(again.map(_.sessionId).toSet,sessions.toSet)
    again.foreach(publish(changed.archive,_))
    assertEquals(retired(earlier(unreached).generationId.get),(false,0))
    assert(archive.pageChunks("a",unreached,0,100,Some(earlier(unreached))).chunks.nonEmpty,"the earlier generation's payload is read by its pin")
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,2,1,1,0,0))
  }}

  test("N11: after a change of the embedding space a run of a rebuild's cohort takes nothing of the earlier publication: the annotation model decides every window of a session whose published decisions the job would have taken") { PostgresAdapter.database(Fixtures.config()) { store =>
    import EmbeddingSpaceJobCases.{Lane,summaries}
    import WindowReuseFixtures.{messages,request}
    val receipt=store.archive.ingest("a",request(messages(0,128)))
    assertEquals(new Lane(store,"goal").once(),(List("s0","s64"),8))
    val changed=store.under(EmbeddingSpaceCases.space(store.config,"space-2"))
    val embedding=EmbeddingSpaceJobCases.job(changed,receipt.sessionId)
    // The owner's rebuild, confirmed before the job ran: the job has another run, a member of the cohort.
    val queued=changed.run(embedding)
    assertEquals(changed.rebuild("a").queued,1L)
    assert(changed.run(embedding)!=queued)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(List("s0","s64"),8))
    assertEquals((changed.job(embedding).state,changed.references(embedding),lane.published(embedding)),(JobState.Complete,Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)],List(0->false,1->false)))
    assertEquals(summaries(changed,"a",receipt.sessionId),List("asked s0","asked s64"))
  }}
}
class ReindexCohortTest extends ReindexCohortCases(SpaceForm.Text)
class ReindexCohortPieceTest extends ReindexCohortCases(SpaceForm.Piece)

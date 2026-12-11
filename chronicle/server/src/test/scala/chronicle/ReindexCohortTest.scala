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

  // ---- The cohort of an owner's mass retry (OwnerUnit.massRetry): its request's status and its members' rows ----
  private val unmatched=UnmatchedDecision.code
  /** The job as a failure of the code `error`, with one attempt left to it when it is queued again. */
  private def fails(db: Database,job: UUID,error: String): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_jobs SET state='Failed',attempts=1,lease_until=NULL,error=?,failure_stage='Annotation' WHERE id=?",error,job); () }
  private def massRetry(db: Database): MassRetryResult = {
    val mutations=new PostgresOwnerMutations(new PostgresAccountUnits(db))
    val plan=mutations.massRetryPlan("a")(_ => ())
    mutations.mutate("a")(_.massRetry(UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true))
  }
  /** The completion and the retirement that the request's one member records. */
  private def recorded(db: Database,request: UUID): (Option[UUID],Option[UUID]) = db.transaction { c =>
    Sql.rows(c,"SELECT completed_generation,retirement_generation FROM ch_reindex_members WHERE owner='a' AND request_id=?",request)(r => (Option(r.getObject(1,classOf[UUID])),Option(r.getObject(2,classOf[UUID])))) match {
      case List(member) => member
      case other => fail(s"the request has one member: $other")
    }
  }
  private def claimed(archive: SessionArchive,profile: String): Claim = archive.claim(Set(profile),ClaimScope.Owner("a"),300).getOrElse(fail("no job of a to claim"))
  private def pin(archive: PostgresArchive,session: UUID,view: ContentView): Either[String,Boolean] =
    scala.util.Try(archive.pageChunks("a",session,0,100,Some(view))).fold({ case error: DomainError => Left(error.code); case other => throw other },read => Right(read.chunks.nonEmpty))

  test("MR.R15: the status of a mass retry's request is of its renewed jobs alone, with the meanings of a rebuild's: each member pending at first; complete once its own run has published; failed while its job is Failed and pending again once the job is queued; superseded once its session has a newer head and no lease; the total stays whatever becomes of the members, of the re-queued job and of a job that fails afterwards") { withDatabase { (config,db,archive) =>
    val requests=List.fill(3)(Fixtures.snapshot())
    val members=requests.map(archive.ingest("a",_)); val plain=archive.ingest("a",Fixtures.snapshot())
    members.foreach(receipt => fails(db,receipt.jobId,unmatched)); fails(db,plain.jobId,"model-http")
    val applied=massRetry(db); val id=applied.requestId
    assertEquals((applied.counts.renewed,applied.counts.requeued,status(db,id)),(3L,1L,ReindexStatusResult(id,config.profile,3,0,0,0,3)))
    val claims=List.fill(4)(claimed(archive,config.profile)).map(claim => claim.sessionId -> claim).toMap
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,3,0,0,0,3),"running members are pending")
    // The first member publishes; the re-queued job publishes too, and counts for nothing.
    assert(archive.publishProblems(claims(members(0).sessionId),publication(claims(members(0).sessionId),false)))
    assert(archive.publishProblems(claims(plain.sessionId),publication(claims(plain.sessionId),false)))
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,3,1,0,0,2))
    // The second fails for good, and is queued again by the owner's retry.
    db.transaction { c => Sql.exec(c,"UPDATE ch_jobs SET attempts=? WHERE id=?",Jobs.attemptLimit,members(1).jobId); () }
    archive.fail(claims(members(1).sessionId),"model-http")
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,3,1,0,1,1))
    archive.retry("a",members(1).jobId)
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,3,1,0,0,2))
    // The third gets a newer head: pending while its job holds a lease, superseded once the lease is gone.
    archive.ingest("a",requests(2).copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,3,1,0,0,2),"a member whose job keeps running can still complete")
    archive.fail(claims(members(2).sessionId),"model-http")
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,3,1,1,0,1))
    // A job that fails afterwards is no member, and another mass retry's cohort is its own.
    val later=archive.ingest("a",Fixtures.snapshot()); fails(db,later.jobId,unmatched)
    assertEquals(status(db,id),ReindexStatusResult(id,config.profile,3,1,1,0,1))
    val second=massRetry(db)
    assertEquals((status(db,second.requestId),status(db,id)),(ReindexStatusResult(second.requestId,config.profile,1,0,0,0,1),ReindexStatusResult(id,config.profile,3,1,1,0,1)))
  }}

  for((name,failing) <- List("K11, the member still queued" -> false,"K12, the member failed" -> true))
  test(s"$name, with K13's first part (A3.1, A4.7), by the member's row: a mass retry records the generation that the renewed session publishes and no completion or retirement; the publication of a later revision's ordinary job fulfils the member's retirement and not its completion: the row records that publication as its retirement, every earlier generation of the session is retired and its pin answers indexed-view-retired, and the pin of another session of the owner reads; a further publication of the session leaves the recorded retirement the first one's, whose pin reads") { withDatabase { (config,db,archive) =>
    def publish(claim: Claim): ContentView = { assert(archive.publishProblems(claim,publication(claim,false))); archive.session("a",claim.sessionId).view }
    val other=archive.ingest("a",Fixtures.snapshot()); val otherView=publish(claimed(archive,config.profile))
    val original=Fixtures.snapshot(); val receipt=archive.ingest("a",original)
    val oldest=publish(claimed(archive,config.profile))
    archive.retry("a",receipt.jobId)
    val previous=publish(claimed(archive,config.profile))
    fails(db,receipt.jobId,unmatched)
    val applied=massRetry(db); val id=applied.requestId
    assertEquals((applied.counts.renewed,recorded(db,id),status(db,id)),(1L,(None,None),ReindexStatusResult(id,config.profile,1,0,0,0,1)))
    assertEquals(db.transaction(c => Sql.one(c,"SELECT previous_generation FROM ch_reindex_members WHERE owner='a' AND request_id=?",id)(_.getObject(1,classOf[UUID]))),Some(previous.generationId.get))
    if(failing) {
      db.transaction { c => Sql.exec(c,"UPDATE ch_jobs SET attempts=? WHERE id=?",Jobs.attemptLimit-1,receipt.jobId); () }
      archive.fail(claimed(archive,config.profile),"model-http")
      assertEquals(status(db,id),ReindexStatusResult(id,config.profile,1,0,0,1,0))
    }
    assertEquals((List(oldest,previous).map(pin(archive,receipt.sessionId,_)),recorded(db,id)),(List.fill(2)(Right(true)),(None,None)),"nothing is retired by the apply, while the member waits or when it fails")
    // The session's next revision, published by its ordinary job.
    archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    val latest=claimed(archive,config.profile)
    assertEquals(latest.revision,2)
    val replacement=publish(latest)
    assertEquals((recorded(db,id),status(db,id)),((None,replacement.generationId),ReindexStatusResult(id,config.profile,1,0,1,0,0)),"the retirement is fulfilled by the later revision's publication, and the member is superseded")
    assertEquals((List(oldest,previous).map(pin(archive,receipt.sessionId,_)),pin(archive,receipt.sessionId,replacement),pin(archive,other.sessionId,otherView)),(List.fill(2)(Left("indexed-view-retired")),Right(true),Right(true)))
    assertEquals(db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_generations WHERE retired")(_.getLong(1)).get),2L,"the two earlier generations of the renewed session, and no other")
    // K13: a further publication of the session.
    archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=2))
    val further=publish(claimed(archive,config.profile))
    assert(further!=replacement)
    assertEquals((recorded(db,id),pin(archive,receipt.sessionId,replacement),pin(archive,receipt.sessionId,further),status(db,id)),((None,replacement.generationId),Right(true),Right(true),ReindexStatusResult(id,config.profile,1,0,1,0,0)))
  }}

  test("K13, the start's arm and the rebuild's (A3.1, A4.7), by the member's row: after a start under another embedding space moved the owner's target, a publication of the session under the new target leaves the mass retry's member with no completion and no retirement, and the session's earlier generation reads by its pin; after an owner's rebuild, the publication of the rebuild's member completes and fulfils that member and leaves the mass retry's with neither, and the earlier generation is retired by the rebuild's") { PostgresAdapter.database(Fixtures.config(),form) { store =>
    val (config,db,archive)=(store.config,store.db,store.postgres); val next=EmbeddingSpaceCases.space(config,"space-2")
    def publish(process: SessionArchive,claim: Claim): Unit = assert(process.publishProblems(claim,publication(claim,false)))
    /** A published session of the owner whose job then failed as the renewed kind fails: the session, with the view of
      * what it publishes. */
    def renewable(): (UUID,ContentView) = {
      val receipt=archive.ingest("a",Fixtures.snapshot()); publish(archive,claimed(archive,config.profile))
      fails(db,receipt.jobId,unmatched)
      (receipt.sessionId,archive.session("a",receipt.sessionId).view)
    }
    // The rebuild's arm first, under the first target.
    val (rebuilt,rebuiltView)=renewable()
    val first=massRetry(db)
    val service=new PostgresOwnerReindex(db); val plan=service.preview("a"); val rebuild=UUID.randomUUID()
    assertEquals(service("a",rebuild,plan.targetProfile,plan.selectionHash,true).queued,1L)
    assertEquals((status(db,first.requestId),status(db,rebuild)),(ReindexStatusResult(first.requestId,config.profile,1,0,1,0,0),ReindexStatusResult(rebuild,config.profile,1,0,0,0,1)))
    publish(archive,claimed(archive,config.profile))
    val published=archive.session("a",rebuilt).view.generationId
    assertEquals((recorded(db,first.requestId),recorded(db,rebuild),pin(archive,rebuilt,rebuiltView)),((None,None),(published,published),Left("indexed-view-retired")))
    assertEquals(status(db,first.requestId),ReindexStatusResult(first.requestId,config.profile,1,0,1,0,0))
    // The start's arm: another session, renewed under the first target.
    val (moved,movedView)=renewable()
    val second=massRetry(db)
    assertEquals((second.counts.renewed,status(db,second.requestId)),(1L,ReindexStatusResult(second.requestId,config.profile,1,0,0,0,1)))
    val changed=store.under(next)
    assertEquals(status(db,second.requestId),ReindexStatusResult(second.requestId,config.profile,1,0,1,0,0))
    val again=List.fill(2)(claimed(changed.archive,next.profile))
    assertEquals(again.map(_.sessionId).toSet,Set(rebuilt,moved))
    again.foreach(publish(changed.archive,_))
    assertEquals((recorded(db,second.requestId),pin(archive,moved,movedView),status(db,second.requestId)),((None,None),Right(true),ReindexStatusResult(second.requestId,config.profile,1,0,1,0,0)))
    assertEquals(recorded(db,first.requestId),(None,None))
  }}

  // Two members of one session at one target epoch: a second mass retry of a session that an earlier one renewed. Its
  // contract cases are RebuildRetirementContract's, by what a reader and the two requests' statuses are answered; here
  // the same two states by the members' rows.
  for((name,fulfilled) <- List("the first fulfilled" -> true,"neither fulfilled" -> false))
  test(s"MR.R7, MR.R15 (A3.1), two members of one session at one target epoch, $name, by the members' rows: the second apply records nothing in the first member's row, and both rows hold the one target epoch; the publication by the second member's own run is that member's completion and its retirement; the first member's row keeps the completion and the retirement that its own run's publication recorded, and where it had neither it records that publication as its retirement and no completion; a further publication of the session changes no row and retires no generation") { withDatabase { (config,db,archive) =>
    def publish(claim: Claim): Option[UUID] = { assert(archive.publishProblems(claim,publication(claim,false))); archive.session("a",claim.sessionId).view.generationId }
    def retiredOf(session: UUID): Long = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_generations WHERE session_id=? AND retired",session)(_.getLong(1)).get)
    val original=Fixtures.snapshot(); val receipt=archive.ingest("a",original)
    publish(claimed(archive,config.profile))
    fails(db,receipt.jobId,unmatched)
    val first=massRetry(db)
    // Where the first member is fulfilled, its own run publishes before the session's next revision.
    val own=if(fulfilled) publish(claimed(archive,config.profile)) else None
    assertEquals((own.nonEmpty,recorded(db,first.requestId),retiredOf(receipt.sessionId)),(fulfilled,(own,own),if(fulfilled) 1L else 0L))
    val later=archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    fails(db,later.jobId,unmatched)
    val second=massRetry(db)
    assertEquals((second.counts.renewed,recorded(db,second.requestId),recorded(db,first.requestId),retiredOf(receipt.sessionId)),(1L,(None,None),(own,own),if(fulfilled) 1L else 0L),"the second apply records nothing and retires nothing")
    assertEquals(db.transaction(c => Sql.one(c,"SELECT count(*),count(DISTINCT target_epoch),count(DISTINCT revision) FROM ch_reindex_members WHERE owner='a' AND session_id=?",receipt.sessionId)(r => (r.getLong(1),r.getLong(2),r.getLong(3))).get),(2L,1L,2L),
      "two members of the session, of its two revisions, at one target epoch")
    val claim=claimed(archive,config.profile)
    assertEquals((claim.jobId,claim.revision),(later.jobId,2))
    val replacement=publish(claim)
    assert(replacement.nonEmpty && replacement!=own)
    // The first member's row: what its own run's publication recorded stays; a member that had no retirement gets this one.
    val rows=((replacement,replacement),(own,own.orElse(replacement)))
    assertEquals((recorded(db,second.requestId),recorded(db,first.requestId),retiredOf(receipt.sessionId)),(rows._1,rows._2,if(fulfilled) 2L else 1L))
    assertEquals((status(db,second.requestId),status(db,first.requestId)),
      (ReindexStatusResult(second.requestId,config.profile,1,1,0,0,0),if(fulfilled) ReindexStatusResult(first.requestId,config.profile,1,1,0,0,0) else ReindexStatusResult(first.requestId,config.profile,1,0,1,0,0)))
    // A further publication of the session, by its next revision's ordinary job.
    archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=2))
    val further=publish(claimed(archive,config.profile))
    assert(further.nonEmpty && further!=replacement)
    assertEquals((recorded(db,second.requestId),recorded(db,first.requestId),retiredOf(receipt.sessionId)),(rows._1,rows._2,if(fulfilled) 2L else 1L),"both retirements are spent")
  }}
}
class ReindexCohortTest extends ReindexCohortCases(SpaceForm.Text)
class ReindexCohortPieceTest extends ReindexCohortCases(SpaceForm.Piece)

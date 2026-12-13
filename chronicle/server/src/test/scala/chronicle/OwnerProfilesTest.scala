package chronicle

import chronicle.api.*
import io.circe.Json
import java.time.Clock
import java.util.UUID

abstract class OwnerProfileContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  def withStore(f: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(f)
  def withOwnerProfiles(f: (SessionArchive,OwnerReindex,Config,IndexProfileCatalog) => Unit): Unit = withStore(store => f(store.archive,store.reindex,store.config,store.catalog))
  private def applyPlan(service: OwnerReindex,owner: String): OwnerReindexOutcome = {
    val plan=service.preview(owner)
    service(owner,UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true)
  }
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)

  on(StorePart.OwnerRebuild)("Behavioral Blackbox Atomic/GoodCommunication regression: explicit owner rebuild preserves another owner's pending current execution") { withOwnerProfiles { (a,reindex,c,catalog) =>
    val own=a.ingest("a",Fixtures.snapshot()); val other=a.ingest("b",Fixtures.snapshot())
    val obsolete=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    val unrelated=a.claim(catalog.knownProfiles,ClaimScope.Owner("b"),300).get
    val result=applyPlan(reindex,"a")
    assertEquals(result.heads,1L); assertEquals(result.queued,1L); assertEquals(result.invalidatedClaims,1L)
    assert(!a.renew(obsolete,300)); assert(!a.progress(obsolete,1,1)); a.fail(obsolete,"late-failure"); assert(!a.publish(obsolete,Nil))
    assert(a.renew(unrelated,300)); assert(a.progress(unrelated,1,1)); assert(a.publish(unrelated,Nil))
    assertEquals(a.session("b",other.sessionId).indexedRevision,Some(1))
    val fresh=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assertEquals(fresh.owner,"a"); assertEquals(fresh.profile,catalog.preferred.profile); assert(fresh.targetEpoch>obsolete.targetEpoch)
    assert(!reindex.completed("a"),"claimed work is not publication evidence")
    assertEquals(a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300),None)
    assert(!reindex.completed("a"),"empty claim cannot establish completion when a parallel worker holds it")
    assert(ProblemPublicationFixtures.publish(a,fresh,catalog)); assert(reindex.completed("a")); assertEquals(a.session("a",own.sessionId).indexedRevision,Some(1))
  }}
  on(StorePart.OwnerRebuild)("Behavioral Blackbox Atomic/GoodCommunication: target-resolved ingestion, preview conflicts, and force-all running-target replacement") { withOwnerProfiles { (a,reindex,c,catalog) =>
    val original=Fixtures.snapshot(); val out=a.ingest("a",original)
    val stale=reindex.preview("a")
    a.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assertEquals(intercept[DomainError](reindex("a",UUID.randomUUID(),stale.targetProfile,stale.selectionHash,true)).code,"conflict")
    applyPlan(reindex,"a")
    val claimed=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assertEquals(claimed.revision,2); assertEquals(claimed.profile,catalog.preferred.profile)
    val same=applyPlan(reindex,"a"); assertEquals(same.queued,1L); assertEquals(same.invalidatedClaims,1L)
    assert(!a.renew(claimed,300))
    val replacement=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(ProblemPublicationFixtures.publish(a,replacement,catalog))
    val forced=applyPlan(reindex,"a"); assertEquals(forced.alreadyCurrent,0L); assertEquals(forced.queued,1L)
    a.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=2))
    val appended=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assertEquals(appended.profile,catalog.preferred.profile); assertEquals(appended.revision,3)
    assertEquals(a.session("a",out.sessionId).indexedRevision,Some(2))
  }}
  test("Behavioral Blackbox Atomic/GoodCommunication: owner and job identity cannot be forged in worker claims") { withStore { s =>
    val a=s.archive; val catalog=s.catalog
    a.ingest("a",Fixtures.snapshot()); val other=a.ingest("b",Fixtures.snapshot())
    val claim=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    List(claim.copy(owner="b"),claim.copy(sessionId=other.sessionId),claim.copy(revision=claim.revision+1),claim.copy(fence=claim.fence+1),claim.copy(targetEpoch=claim.targetEpoch+1)).foreach { forged =>
      assert(!a.progress(forged,1,1)); assert(!a.renew(forged,300)); assert(!a.publish(forged,Nil)); a.fail(forged,"forged-claim")
    }
    assert(a.renew(claim,300)); assert(a.publish(claim,Nil))
  }}
  on(StorePart.OwnerRebuild)("Behavioral Blackbox Atomic/GoodCommunication: owner plan preserves publication until atomic replacement and binds job versions") { withStore { s =>
    val a=s.archive; val reindex=s.reindex; val catalog=s.catalog
    val source=Fixtures.snapshot(); val out=a.ingest("a",source)
    assert(a.publish(a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get,Nil))
    val published=a.session("a",out.sessionId).view
    val plan=reindex.preview("a")
    reindex("a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true)
    assertEquals(a.session("a",out.sessionId).view,published)
    val stale=reindex.preview("a")
    val claim=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assertEquals(intercept[DomainError](reindex("a",UUID.randomUUID(),stale.targetProfile,stale.selectionHash,true)).code,"conflict")
    assertEquals(s.headSnapshot("a",out.sessionId).files,source.files)
    assert(ProblemPublicationFixtures.publish(a,claim,catalog)); assertNotEquals(a.session("a",out.sessionId).view,published)
  }}
  on(StorePart.OwnerRebuild)("Behavioral Blackbox Atomic/GoodCommunication: failed destination work is retried by an explicit confirmed owner plan") { withOwnerProfiles { (a,reindex,c,catalog) =>
    a.ingest("a",Fixtures.snapshot()); applyPlan(reindex,"a")
    (1 to 5).foreach { _ => a.fail(a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get,"synthetic-model-failure") }
    assertEquals(a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300),None)
    val plan=reindex.preview("a")
    assertEquals(intercept[DomainError](reindex("a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,false)).code,"invalid")
    assertEquals(reindex("a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true).queued,1L)
    assert(ProblemPublicationFixtures.publish(a,a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get,catalog)); assert(reindex.completed("a"))
  }}
}
final class OwnerProfilesDummyTest extends OwnerProfileContract(MemoryAdapter)
final class OwnerProfilesPostgresTest extends OwnerProfileContract(PostgresAdapter)
/** The emptied database of [[PostgresAdapter]] with the default configuration, for the suites that only PostgreSQL has. */
private[chronicle] object OwnerProfilePostgres extends munit.Assertions {
  def withDatabase(f: (Config,Database,PostgresArchive,IndexProfileCatalog) => Unit): Unit =
    PostgresAdapter.database(Fixtures.config())(store => f(store.config,store.db,store.postgres,store.catalog))
  /** [[withDatabase]] with the configured embedding space registered in `form` (SV.R26). */
  def withDatabase(form: SpaceForm)(f: (Config,Database,PostgresArchive,IndexProfileCatalog) => Unit): Unit =
    PostgresAdapter.database(Fixtures.config(),form)(store => f(store.config,store.db,store.postgres,store.catalog))
}
final class OwnerProfilePostgresTest extends munit.FunSuite {
  private def applyPlan(db: Database,owner: String): OwnerReindexOutcome = {
    val service=new PostgresOwnerReindex(db); val plan=service.preview(owner)
    service(owner,UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true)
  }
  private def fingerprint(db: Database,owner: String): List[String] = db.transaction { c =>
    Sql.rows(c,"SELECT to_jsonb(j)::text FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id WHERE s.owner=? ORDER BY j.id",owner)(_.getString(1))++
      Sql.rows(c,"SELECT to_jsonb(s)::text FROM ch_sources s WHERE owner=? ORDER BY id",owner)(_.getString(1))++
      Sql.rows(c,"SELECT to_jsonb(t)::text FROM ch_owner_targets t WHERE owner=?",owner)(_.getString(1))
  }
  // PostgreSQL-only: states no read: a rebuild's fences, by port calls alone (it could join OwnerProfileContract as it is).
  test("Blackbox GoodCommunication regression: every confirmed force-all rebuild rotates and fences Running work even at the same current profile") { OwnerProfilePostgres.withDatabase { (c,db,a,catalog) =>
    a.ingest("a",Fixtures.snapshot()); val old=a.claim(Set(c.profile),ClaimScope.Owner("a"),300).get
    applyPlan(db,"a")
    assert(!a.renew(old,300)); assert(!a.publish(old,Nil))
    val fresh=a.claim(Set(c.profile),ClaimScope.Owner("a"),300).get
    assert(fresh.fence>old.fence); assert(fresh.targetEpoch>old.targetEpoch); assertNotEquals(fresh.runId,old.runId)
    applyPlan(db,"a"); assert(!a.renew(fresh,300))
    val newest=a.claim(Set(c.profile),ClaimScope.Owner("a"),300).get
    assert(a.publish(newest,Nil)); assert(new PostgresOwnerReindex(db).completed("a"))
  }}
  // PostgreSQL-only: states no read: a rebuild's preview and status, by port calls alone (it could join OwnerProfileContract as it is).
  test("Blackbox GoodCommunication regression: accepted rebuild changes invalidate an older preview and completion requires publication") { OwnerProfilePostgres.withDatabase { (c,db,a,catalog) =>
    a.ingest("a",Fixtures.snapshot())
    val service=new PostgresOwnerReindex(db); val plan=service.preview("a")
    val accepted=applyPlan(db,"a")
    assertEquals(intercept[DomainError](service("a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true)).code,"conflict")
    assertEquals(service.status("a",accepted.requestId).pending,1L); assert(!service.completed("a"))
    assert(a.publish(a.claim(Set(c.profile),ClaimScope.Owner("a"),300).get,Nil)); assert(service.completed("a"))
  }}
  // PostgreSQL-only: the other owner's rows are compared byte for byte (to_jsonb of its jobs, sources and target);
  // SessionReadsContract states what the reads and the store's record of the job show.
  test("Effectual GoodCommunication: owner scope includes exhausted-lease cleanup and leaves other owner rows byte-identical") { OwnerProfilePostgres.withDatabase { (c,db,a,catalog) =>
    a.ingest("a",Fixtures.snapshot()); a.ingest("b",Fixtures.snapshot())
    (1 to 5).foreach(_ => assert(a.claim(catalog.knownProfiles,ClaimScope.Owner("b"),0).isDefined))
    val before=fingerprint(db,"b")
    applyPlan(db,"a")
    a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300)
    assertEquals(fingerprint(db,"b"),before)
    assertEquals(a.claim(catalog.knownProfiles,ClaimScope.Owner("b"),300),None)
    assertNotEquals(fingerprint(db,"b"),before)
    assertEquals(a.statuses("b",0,100).jobs.head.error,Some("lease-exhausted"))
  }}
  // PostgreSQL-only: states no read: a stale claim that writes nothing, asserted on the stored rows.
  test("Effectual GoodCommunication regression: repeated current-target epochs reject stale progress renew publish and fail even when profile returns") { OwnerProfilePostgres.withDatabase { (c,db,a,catalog) =>
    a.ingest("a",Fixtures.snapshot()); val old=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    applyPlan(db,"a")
    val b=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get; assert(ProblemPublicationFixtures.publish(a,b,catalog))
    applyPlan(db,"a"); assert(!new PostgresOwnerReindex(db).completed("a"))
    val back=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assertEquals(back.profile,old.profile); assert(back.targetEpoch>old.targetEpoch)
    assert(!a.progress(old,1,1)); assert(!a.renew(old,300)); assert(!a.publish(old,Nil))
    val before=fingerprint(db,"a"); a.fail(old,"stale-aba"); assertEquals(fingerprint(db,"a"),before)
    assert(a.publish(back,Nil)); assert(new PostgresOwnerReindex(db).completed("a"))
  }}
  // PostgreSQL-only: what a start keeps, seeds and moves (slice F4; a change of the embedding space, U7.R1).
  test("Effectual GoodCommunication: a restart under the same configuration, and a start under another annotation identity, retain owner targets and seed only genuinely new owners to preferred; a start under another embedding space of the owners' annotation identity moves their targets to its profile") { PostgresAdapter.database(Fixtures.config()) { store =>
    val (c,db,a,catalog)=(store.config,store.db,store.postgres,store.catalog)
    a.ingest("a",Fixtures.snapshot()); applyPlan(db,"a")
    val before=fingerprint(db,"a")++fingerprint(db,"b")
    db.initialize(); assertEquals(fingerprint(db,"a")++fingerprint(db,"b"),before)
    val owner="new-owner-"+UUID.randomUUID().toString
    val next=c.copy(users=c.users:+c.users.head.copy(id=owner,login=owner))
    // The start that declares the new owner is a process of the case's store (ContractStore.under): a user that a
    // start declared stays in the database with its target, and the adapter takes back the ones its store declared.
    store.under(next)
    assertEquals(db.transaction(x => Sql.one(x,"SELECT profile FROM ch_owner_targets WHERE owner=?",owner)(_.getString(1)).get),catalog.preferred.profile)
    scala.util.Using.resource(new Database(c,catalog))(_.initialize())
    def started(config: Config): Unit = scala.util.Using.resource(new Database(config,IndexProfileCatalog.current(config)))(_.initialize())
    def targets(): List[(String,String,Long)] = db.transaction(x => Sql.rows(x,"SELECT owner,profile,epoch FROM ch_owner_targets WHERE owner IN('a','b') ORDER BY owner")(r => (r.getString(1),r.getString(2),r.getLong(3))))
    // Another annotation identity: the owners keep their target, with everything of theirs.
    val retained=targets()
    started(EmbeddingSpaceCases.annotated(c,"another-annotation-model"))
    assertEquals(fingerprint(db,"a")++fingerprint(db,"b"),before)
    // Another embedding space of their annotation identity: each target is that deployment's profile, one epoch on.
    val moved=EmbeddingSpaceCases.space(c,"another-embedding-space")
    started(moved)
    assertEquals(targets(),retained.map((owner,_,epoch) => (owner,moved.profile,epoch+1)))
  }}
  // PostgreSQL-only: search, the archive index and Activity (slice F8).
  test("Blackbox GoodCommunication: independent current publications remain semantically readable through every retained search wire leg") { OwnerProfilePostgres.withDatabase { (c,db,a,catalog) =>
    val first=a.ingest("a",Fixtures.snapshot()); val other=a.ingest("b",Fixtures.snapshot())
    def publish(claim: Claim): Unit = assert(a.publishProblems(claim,ProblemPublicationFixtures.oneProblem(claim)))
    publish(a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get)
    publish(a.claim(catalog.knownProfiles,ClaimScope.Owner("b"),300).get)
    db.transaction { x =>
      val group=UUID.randomUUID(); Sql.exec(x,"INSERT INTO ch_groups VALUES(?,'a','synthetic')",group)
      Sql.exec(x,"INSERT INTO ch_members VALUES(?,'a'),(?,'b')",group,group)
    }
    applyPlan(db,"a")
    val search=new PostgresSearch(db,a,c)
    val query=SearchQuery("archive",SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),20,0)
    assertEquals(search.search("a",query,Some(List(1.0,0.0,0.0))).total,2,"old publication remains available during owner-only reprocessing")
    publish(a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get)
    assertEquals(search.search("a",query.copy(query="",mode=SearchMode.Hybrid),Some(List(1.0,0.0,0.0))).total,2,"hybrid search accepts empty query text")
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
      assertEquals(search.search("a",query.copy(mode=mode),Some(List(1.0,0.0,0.0))).total,2)
      assertEquals(search.searchLegacy("a",query.copy(mode=mode),Some(List(1.0,0.0,0.0))).total,2)
      val q=ArchiveQuery(s"mode:${mode.toString.toLowerCase(java.util.Locale.ROOT)} archive",ArchiveSort.Title,SortDirection.Asc,None,20,false)
      val parsed=ArchiveExpression.parse(q.expression)
      assertEquals(new PostgresArchiveIndex(db,a,c).browse("a",q,parsed,List(ArchiveVector("archive",List(1.0,0.0,0.0)))).total,2L)
    }
    val activity=new PostgresActivity(db,Clock.systemUTC()).jobs("a",ActivityJobsQuery(None,ActivityJobScope.Current,"",ActivityJobSort.JobId,SortDirection.Asc,None,20))
    assertEquals(activity.jobs.map(_.profile).distinct,List(catalog.preferred.profile)); assertEquals(activity.jobs.size,1)
    val archiveQuery=ArchiveQuery("mode:lexical",ArchiveSort.Title,SortDirection.Asc,None,20,false)
    assertEquals(new PostgresArchiveIndex(db,a,c).browse("a",archiveQuery,ArchiveExpression.parse(archiveQuery.expression),Nil).rows.find(_.head.id==first.sessionId).get.headJob.get.state,JobState.Complete)
  }}
  // PostgreSQL-only: profiles and spaces planted by SQL, read through search (slice F8).
  test("Blackbox GoodCommunication: a published profile that is not registered, or of a retired policy, is an explicit availability failure; one registered on another embedding space refuses nobody, and its session waits") { OwnerProfilePostgres.withDatabase { (c,db,a,catalog) =>
    val out=a.ingest("a",Fixtures.snapshot()); val claim=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(a.publish(claim,List(IndexedChunk(Fragments.split(claim.messages.decoded).head.copy(sessionId=out.sessionId),List(1.0,0.0,0.0)))))
    val search=new PostgresSearch(db,a,c); val q=SearchQuery("archive",SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),20,0)
    def rejected(): Unit = {
      assertEquals(intercept[DomainError](search.search("a",q,Some(List(1.0,0.0,0.0)))).code,"unavailable")
      assertEquals(intercept[DomainError](search.searchLegacy("a",q,Some(List(1.0,0.0,0.0)))).code,"unavailable")
    }
    /** U7.R19, U7.R20: the session is published under a registered profile of another embedding space and no job of it
      * is under way, so it waits. No semantic read is refused for it, none holds a piece of it, and the progress
      * read counts it. */
    def waits(): Unit = {
      assertEquals(search.search("a",q,Some(List(1.0,0.0,0.0))).total,0)
      assertEquals(search.searchLegacy("a",q,Some(List(1.0,0.0,0.0))).total,0)
      assertEquals(search.embeddingProgress("a"),EmbeddingProgress(0,0,1))
    }
    /** The rows that search serves of the session carry the profile of its generation, as a publication writes them. */
    def served(x: java.sql.Connection,profile: String): Unit = { Sql.exec(x,"UPDATE ch_search_chunks SET profile=? WHERE session_id=?",profile,out.sessionId); () }
    db.transaction(x => Sql.exec(x,"UPDATE ch_generations SET profile='opaque-same-dimensions' WHERE session_id=?",out.sessionId)); rejected()
    assertEquals(intercept[DomainError](a.claim(Set("opaque-same-dimensions"),ClaimScope.Owner("a"),300)).code,"unavailable")
    val incompatible=c.copy(embedding=c.embedding.copy(revision="different-space-same-dimensions"))
    db.transaction { x => PostgresAdapter.registered(x,IndexProfileCatalog.current(incompatible),SpaceForm.Text); Sql.exec(x,"UPDATE ch_generations SET profile=? WHERE session_id=?",incompatible.profile,out.sessionId); served(x,incompatible.profile) }
    waits()
    // The configured model on a v1 space (a transport hash prepended): no approval can bridge it any more.
    val v1=Json.arr((Vector(Json.fromString("embedding-space-v1"),Json.fromString("e"*64))++catalog.preferred.embedding.json.asArray.get.tail)*)
    db.transaction { x =>
      Sql.exec(x,"INSERT INTO ch_embedding_spaces VALUES(?,?::jsonb) ON CONFLICT DO NOTHING",Wire.hash(v1.noSpaces),v1.noSpaces)
      Sql.exec(x,"INSERT INTO ch_index_profiles SELECT 'v1-space-profile',?,policy,descriptor FROM ch_index_profiles WHERE profile=? ON CONFLICT DO NOTHING",Wire.hash(v1.noSpaces),c.profile)
      Sql.exec(x,"UPDATE ch_generations SET profile='v1-space-profile' WHERE session_id=?",out.sessionId); served(x,"v1-space-profile")
    }
    waits()
    // A retired policy's registry row on the configured space is an inert label, not a readable profile.
    db.transaction { x =>
      Sql.exec(x,"INSERT INTO ch_index_profiles SELECT 'retired-policy-profile',embedding_space,'ContiguousPassagesV1',descriptor FROM ch_index_profiles WHERE profile=? ON CONFLICT DO NOTHING",c.profile)
      Sql.exec(x,"UPDATE ch_generations SET profile='retired-policy-profile' WHERE session_id=?",out.sessionId)
    }
    rejected()
    assertEquals(search.search("a",q.copy(mode=SearchMode.Lexical),None).total,1)
    db.transaction(x => Sql.exec(x,"UPDATE ch_owner_targets SET profile='retired-policy-profile' WHERE owner='a'"))
    val target=intercept[DomainError](a.ingest("a",Fixtures.snapshot()))
    assertEquals((target.code,target.detail),("unavailable","index profile has no verified descriptor"))
    db.transaction(x => Sql.exec(x,"UPDATE ch_owner_targets SET profile='unresolved-retained' WHERE owner='a'"))
    assertEquals(new PostgresOwnerReindex(db).preview("a").targetProfile,catalog.preferred.profile)
    assertEquals(intercept[DomainError](a.ingest("a",Fixtures.snapshot())).code,"unavailable")
  }}
  // PostgreSQL-only: search (slice F8).
  test("regression: annotation-only profile changes must not disable compatible semantic reads") { OwnerProfilePostgres.withDatabase { (c,db,a,catalog) =>
    val out=a.ingest("a",Fixtures.snapshot())
    val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    val chunk=Fragments.split(claim.messages.decoded).head.copy(sessionId=out.sessionId)
    assert(a.publish(claim,List(IndexedChunk(chunk,List(1.0,0.0,0.0)))))
    val next=c.copy(annotation=c.annotation.copy(revision="owner-new-policy"))
    val q=SearchQuery("archive",SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),20,0)
    assertEquals(new PostgresSearch(db,a,next).search("a",q,Some(List(1.0,0.0,0.0))).total,1)
  }}
}

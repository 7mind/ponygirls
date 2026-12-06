package chronicle
import chronicle.api.*
import java.util.UUID

/** What only PostgreSQL has of the progress counts a job shows; the other four cases of this suite went whole to
  * SessionReadsContract, which states them for both stores. */
class IndexProgressTest extends munit.FunSuite {
  def database(f: (Config,Database,PostgresArchive) => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val c=Fixtures.config(); val db=new Database(c,IndexProfileCatalog.current(c)); db.initialize()
    db.transaction(x => { Sql.exec(x,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks CASCADE"); Sql.exec(x,"UPDATE ch_owner_targets SET profile=?,epoch=0",c.profile); PostgresAdapter.unregistered(x,c) })
    try f(c,db,new PostgresArchive(db,c)) finally db.close()
  }
  def counters(a: PostgresArchive,id: UUID): (Int,Option[Int]) = {
    val job=a.statuses("a",0,100).jobs.find(_.id==id).get
    (job.completedWindows,job.totalWindows)
  }
  // PostgreSQL-only: the owner's target moves to the profile of a second deployment, with its own start and catalog;
  // SessionReadsContract states the case with a target the store moves.
  test("an older job whose lease expired is superseded by the next claim and does not block the head job; target profiles reject progress") { database { (c,db,a) =>
    val request=Fixtures.snapshot(); val out=a.ingest("a",request)
    val first=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assert(a.progress(first,1,2))
    a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assert(a.renew(first,300))
    db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",out.jobId))
    assert(!a.progress(first,2,2))
    val current=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assertEquals(current.revision,2); assert(a.progress(current,1,2))
    val superseded=a.statuses("a",0,100).jobs.find(_.id==out.jobId).get
    assertEquals((superseded.state,superseded.error),(JobState.Failed,Some(Jobs.supersededRevision))); assertEquals(counters(a,out.jobId),(1,Some(2)))
    val next=c.copy(embedding=c.embedding.copy(revision="progress-target"))
    val nextDb=new Database(next,IndexProfileCatalog.current(next)); nextDb.initialize()
    Fixtures.rebuild(nextDb,"a")
    assert(!a.progress(current,2,2)); a.fail(current,"stale-claim")
    assertEquals(counters(a,current.jobId),(1,Some(2)))
  }}
}

package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

/** The marks of superseded revisions (unit FR, the filter's relation; migration 045): which rows of `ch_revision_info`
  * the server marks, by the worker's retirement right after a switch (`SessionArchive.retire`, for the claim's
  * session) and by the maintenance pass (`StorageMaintenance.tune`, for every session), and which it never marks.
  *
  * A row may be marked only while its session has a published generation and that generation's revision is greater
  * than the row's ([[reading]] counts the marks that break this: 0 in every state the server reaches). A search under
  * a filter is to read the unmarked rows alone, so a row that is marked wrongly would hide its session: every case
  * here reads the rows themselves, the marked and the unmarked ones, and ends with the reading at 0.
  *
  * The publications are the production ones: a worker's, or the port's (`publishProblems`, which switches and retires
  * nothing: the retirement is then the case's own call, or the pass's). One case plants its rows by SQL, as an archive
  * of the release before holds them, since it needs more of them than a statement of the pass marks. The marks do
  * not depend on the form in which a space stores its vectors: the cases run on the form in which a start registers
  * one. PostgreSQL only: the flag is this store's. */
final class SupersededRevisionsTest extends munit.FunSuite {
  import ArchiveStateFixtures.{claim,stopped,switched}
  import VectorRetentionFixtures.{Archive,Scripted,Vectors,drain,request,steady}
  override val munitTimeout=5.minutes

  /** The invariant of a mark as a reading (docs/operations.md gives it to the operator): the marked rows whose session
    * has no published generation, or one of a revision that is not greater than the row's. */
  private val reading="SELECT count(*) FROM ch_revision_info r JOIN ch_sources s ON s.id=r.session_id LEFT JOIN ch_generations g ON g.id=s.published WHERE r.superseded AND (g.id IS NULL OR r.revision>=g.revision)"
  private def broken(db: Database): Long = db.transaction(c => Sql.one(c,reading)(_.getLong(1)).get)
  /** What docs/operations.md gives the operator for a reading that is not 0: the rows that the reading counts are
    * unmarked, and no other row is changed. */
  private val unmarking="UPDATE ch_revision_info r SET superseded=false FROM ch_sources s LEFT JOIN ch_generations g ON g.id=s.published WHERE s.id=r.session_id AND r.superseded AND (g.id IS NULL OR r.revision>=g.revision)"
  /** A case on the runner's emptied archive. The invariant's reading is 0 when the case ends. */
  private def archive(run: Archive => Unit): Unit = PostgresAdapter.database(Fixtures.config()) { store =>
    val f=new Archive(store)
    run(f)
    assertEquals(broken(f.db),0L,"the invariant's reading when the case ends")
  }
  /** The session's revisions in their order, each with whether its row is marked. */
  private def rows(f: Archive,session: UUID): List[(Int,Boolean)] =
    f.db.transaction(c => Sql.rows(c,"SELECT revision,superseded FROM ch_revision_info WHERE session_id=? ORDER BY revision",session)(r => (r.getInt(1),r.getBoolean(2))))
  /** The rows of a session of `head` revisions of which those below `published` are marked, and no other. */
  private def marked(published: Int,head: Int): List[(Int,Boolean)] = (1 to head).toList.map(revision => revision -> (revision<published))
  private def unmarked(head: Int): List[(Int,Boolean)] = marked(1,head)
  /** Every row version of the revisions' rows, by its place and the transaction that wrote it. */
  private def versions(f: Archive): List[String] =
    f.db.transaction(c => Sql.rows(c,"SELECT concat_ws('|',session_id,revision,ctid,xmin,superseded) FROM ch_revision_info ORDER BY session_id,revision")(_.getString(1)))
  private def tuned(f: Archive): Unit = f.store.maintenance.tune.unsafeRunSync()
  /** A session of owner a whose revisions 1 and 2 are published one after the other by the port alone, so that no
    * retirement ran and nothing is marked, and whose head is revision 3, with the claim of the head's job. */
  private def headAhead(f: Archive,lease: Int=300): (UUID,Claim) = {
    val first=request(steady(3),None,0)
    val session=f.archive.ingest("a",first).sessionId
    assert(switched(f.store,claim(f.store,"a")))
    f.archive.ingest("a",request(steady(4),Some(first.source),1))
    assert(switched(f.store,claim(f.store,"a")))
    f.archive.ingest("a",request(steady(5),Some(first.source),2))
    val head=claim(f.store,"a",lease)
    assertEquals((head.revision,f.archive.session("a",session).view.revision,rows(f,session)),(3,2,unmarked(3)))
    (session,head)
  }
  /** The revision of the generation, which the tables still hold. */
  private def revisionOf(f: Archive,generation: UUID): Option[Int] = f.db.transaction(c => Sql.one(c,"SELECT revision FROM ch_generations WHERE id=?",generation)(_.getInt(1)))

  test("FR (b): after a publication and its retirement exactly the session's rows below the published revision are marked: none at its first publication, the earlier ones at each later one, never the published row nor a head ahead of it, also after a second publication of the same revision; another session's rows are not this retirement's") { archive { f =>
    // Another session, published twice by a worker that stops after its switch: its first revision's row is unmarked.
    val other=f.first("a",steady(3)); drain(f.switching)
    f.revise("a",other,steady(4)); drain(f.switching)
    val session=f.first("a",steady(3)); drain(f.worker)
    assertEquals(rows(f,session),unmarked(1))
    f.revise("a",session,steady(4)); drain(f.worker)
    assertEquals(rows(f,session),marked(2,2))
    // A head ahead of the publication.
    f.revise("a",session,steady(5))
    assertEquals(rows(f,session),marked(2,3))
    drain(f.worker)
    assertEquals(rows(f,session),marked(3,3))
    // The same revision published again, as a root, by a retry of its Complete job.
    val before=f.published("a",session)
    assertNotEquals(f.republish("a",session,f.rootWorker),before)
    assertEquals((f.archive.session("a",session).view.revision,rows(f,session)),(3,marked(3,3)))
    assertEquals(rows(f,other),unmarked(2),"the retirements of one session marked a row of another")
  }}

  test("FR (c): the retirement of a job that ended superseded marks the rows below the revision that is published when it runs, which is above the job's own: its own revision's row among them, and not the published one") { archive { f =>
    val first=request(steady(3),None,0)
    val session=f.archive.ingest("a",first).sessionId
    assert(switched(f.store,claim(f.store,"a")))
    f.archive.ingest("a",request(steady(4),Some(first.source),1))
    val older=claim(f.store,"a")
    f.archive.ingest("a",request(steady(5),Some(first.source),2))
    // Overlapping claims of one source, which the claims exclude, reach the publication's own check (as
    // PostgresBehaviorTest arranges them).
    def state(value: String): Unit = f.db.transaction { c => Sql.exec(c,"UPDATE ch_jobs SET state=? WHERE id=?",value,older.jobId); () }
    state("Complete"); val newer=claim(f.store,"a"); state("Running")
    assertEquals((older.revision,newer.revision),(2,3))
    assert(switched(f.store,newer))
    assert(!switched(f.store,older))
    assertEquals((f.store.job(older.jobId).error,f.archive.session("a",session).view.revision,rows(f,session)),(Some(Jobs.supersededRevision),3,unmarked(3)))
    // Its staged generation, of its own revision, is still there.
    assertEquals(f.db.transaction(c => Sql.rows(c,"SELECT g.revision FROM ch_staged_generations st JOIN ch_generations g ON g.id=st.generation WHERE st.job_id=?",older.jobId)(_.getInt(1))),List(2))
    f.archive.retire(older)
    assertEquals(rows(f,session),marked(3,3))
  }}

  test("FR (c): the retirement of a job whose publication was refused, its lease ended, marks nothing that is not below the published revision: beside its staged generation, of the head's revision, the published row and the head's stay unmarked") { archive { f =>
    val (session,head)=headAhead(f,60)
    val staged=stopped(f.store,head)
    assertEquals(revisionOf(f,staged),Some(3))
    f.store.advance(61.seconds)
    assert(!switched(f.store,head))
    assertEquals((f.store.job(head.jobId).state,f.archive.session("a",session).view.revision,revisionOf(f,staged),rows(f,session)),(JobState.Running,2,Some(3),unmarked(3)))
    f.archive.retire(head)
    assertEquals(rows(f,session),marked(2,3))
  }}

  test("FR (c): the retirement of a job whose incremental publication the switch abandoned, its parent no longer the published generation, marks nothing that is not below the published revision: the published row and the head's stay unmarked") { archive { f =>
    // Revision 2 is published twice: as a version that continues revision 1's generation, and again as a root.
    val session=f.first("a",steady(3)); drain(f.switching)
    f.revise("a",session,steady(4)); drain(f.switching)
    val continued=f.published("a",session)
    val root=f.republish("a",session,f.rootSwitching)
    assertNotEquals(root,continued)
    f.revise("a",session,steady(5))
    assertEquals((f.archive.session("a",session).view.revision,rows(f,session)),(2,unmarked(3)))
    // While the head's publication, which continues the root, writes its search rows, the other generation of
    // revision 2 is published again by hand (IncrementalPublicationDifferentialTest's arrangement): at its switch
    // the publication's parent is no longer the published generation. The worker retires after a switch alone, so
    // the archive of this worker retires after the publication that did not switch.
    val unswitched=scala.collection.mutable.ListBuffer.empty[Claim]
    val retiring=new ForwardingArchive(f.archive) {
      override def publishProblems(c: Claim,p: ProblemRows): Boolean = { val published=super.publishProblems(c,p); if(!published) { unswitched+=c; retire(c) }; published }
    }
    f.db.transaction { c =>
      Sql.exec(c,s"CREATE FUNCTION ch_test_unpublish() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN UPDATE ch_sources SET published='$continued' WHERE id='$session'; RETURN NULL; END $$$$")
      Sql.exec(c,"CREATE TRIGGER ch_test_unpublish AFTER INSERT ON ch_search_chunks FOR EACH STATEMENT EXECUTE FUNCTION ch_test_unpublish()")
    }
    try assert(f.workerOver(retiring).once.unsafeRunSync()) finally f.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_unpublish() CASCADE"))
    assertEquals(unswitched.map(_.revision).toList,List(3))
    // The switch abandoned the staged generation, of the head's revision, and the job is queued again.
    assertEquals(f.db.transaction(c => Sql.rows(c,"SELECT concat_ws('|',st.run_id=st.generation,g.revision,j.state,j.error) FROM ch_staged_generations st JOIN ch_generations g ON g.id=st.generation JOIN ch_jobs j ON j.id=st.job_id")(_.getString(1))),
      List("t|3|Queued|stale-claim"))
    assertEquals((f.published("a",session),f.archive.session("a",session).view.revision),(continued,2))
    assertEquals(rows(f,session),marked(2,3))
  }}

  test("FR (d): a session whose head is ahead of its published revision keeps both rows unmarked, before and after a pass, and the switch itself marks nothing; once the head is published a pass marks the row that was published before; a session without a publication keeps every row unmarked") { archive { f =>
    val first=request(steady(3),None,0)
    val session=f.archive.ingest("a",first).sessionId
    assert(switched(f.store,claim(f.store,"a")))
    f.archive.ingest("a",request(steady(4),Some(first.source),1))
    // A session of another owner with two revisions and no publication.
    val other=request(steady(3),None,0)
    val unpublished=f.archive.ingest("b",other).sessionId
    f.archive.ingest("b",request(steady(4),Some(other.source),1))
    assertEquals((f.archive.session("a",session).view.revision,f.archive.session("b",unpublished).view.generationId),(1,None))
    tuned(f)
    assertEquals((rows(f,session),rows(f,unpublished)),(unmarked(2),unmarked(2)))
    // The head is published by the port alone: the switch is no place of a mark.
    assert(switched(f.store,claim(f.store,"a")))
    assertEquals((f.archive.session("a",session).view.revision,rows(f,session)),(2,unmarked(2)))
    tuned(f)
    assertEquals((rows(f,session),rows(f,unpublished)),(marked(2,2),unmarked(2)))
    val after=versions(f)
    tuned(f)
    assertEquals(versions(f),after)
  }}

  test("FR (f): a pass marks what an earlier release left, in statements of at most PostgresMaintenance.rowsPerStatement rows, each a transaction of its own, and goes on while a statement was full: every row below a published revision, and no published row, no row of a head ahead of its publication and none of an unpublished session; a second pass changes no row") { archive { f =>
    val bound=PostgresMaintenance.rowsPerStatement
    // An archive as the release before leaves it, planted by SQL: two sessions published at their heads, each of two
    // fifths of the bound and one revision more; one published two revisions below its head, with a quarter of the
    // bound below that revision; and one of 3 without a publication. The rows below a published revision are more
    // than one statement marks and fewer than two mark (at a bound of 10,000: sessions of 4,001, 4,001 and 2,503
    // revisions, and 10,500 such rows), and none of them is marked.
    val planted=List(("A",bound*2/5+1,Some(bound*2/5+1)),("B",bound*2/5+1,Some(bound*2/5+1)),("C",bound/4+3,Some(bound/4+1)),("D",3,None))
    val due=planted.map((_,_,published) => published.fold(0)(_-1)).sum
    assert(due>bound && due<2*bound,s"the fixture: $due rows to mark, where a statement marks $bound")
    // A revision's row as a start accepts it: an ingest's metadata and source, in the current lexical version (a start
    // rebuilds the projection of any other, ArchiveProjection.backfill).
    val base=Fixtures.snapshot()
    val (metadata,source)=(Wire.encode(Metadata.codecJson,base.metadata).noSpaces,Wire.encode(SourceIdentity.codecJson,base.source).noSpaces)
    val ids=f.db.transaction { c =>
      planted.map { (name,head,published) =>
        val (session,generation)=(UUID.randomUUID(),UUID.randomUUID())
        Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(?,'a',?,?)",session,s"planted-$name",head)
        Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT ?,n,'{}'::jsonb FROM generate_series(1,?) n",session,head)
        Sql.exec(c,s"""INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count,lexical_version)
          SELECT ?,n,?::jsonb,?::jsonb,'Quiescent',false,1,${ArchiveProjection.lexicalVersion} FROM generate_series(1,?) n""",session,metadata,source,head)
        published.foreach { revision =>
          Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format) VALUES(?,?,?,?,'ContextAwareProblems')",generation,session,revision,f.config.profile)
          Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",generation,session)
        }
        name -> session
      }.toMap
    }
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT count(*) FILTER (WHERE superseded) FROM ch_revision_info")(_.getLong(1))),Some(0L))
    tuned(f)
    planted.foreach((name,head,published) => assertEquals(rows(f,ids(name)),marked(published.getOrElse(1),head),name))
    // The marks by the transaction that wrote them: a full statement, and the rest.
    assertEquals(f.db.transaction(c => Sql.rows(c,"SELECT count(*) FROM ch_revision_info WHERE superseded GROUP BY xmin::text ORDER BY 1 DESC")(_.getLong(1))),List(bound.toLong,(due-bound).toLong))
    val after=versions(f)
    tuned(f)
    assertEquals(versions(f),after)
  }}

  /** A session of owner a of `head` revisions whose head the port published, so that no retirement ran: the rows
    * below the head are not marked. With the claim of the head's job. */
  private def publishedAtHead(f: Archive,head: Int): (UUID,Claim) = {
    val first=request(steady(1),None,0)
    val session=f.archive.ingest("a",first).sessionId
    (1 until head).foreach(revision => f.archive.ingest("a",request(steady(revision+1),Some(first.source),revision)))
    val job=claim(f.store,"a")
    assert(switched(f.store,job))
    assertEquals((job.revision,f.archive.session("a",session).view.revision,rows(f,session)),(head,head,unmarked(head)))
    (session,job)
  }
  /** The marks of the session by the transaction that wrote them, in the order of the transactions: how many rows each marked. */
  private def markings(f: Archive,session: UUID): List[Long] =
    f.db.transaction(c => Sql.rows(c,"SELECT count(*) FROM ch_revision_info WHERE session_id=? AND superseded GROUP BY xmin::text::bigint ORDER BY xmin::text::bigint",session)(_.getLong(1)))
  private def marking(f: Archive): List[String] = f.log.lines.filter(_.startsWith("superseded revisions marked"))

  test("FR.R3 (b): a pass makes at most its bound of marking statements, each of at most its bound of rows, and the next pass goes on where it stopped; a pass that marked any row says how many in one line, and one that marked none says nothing") { archive { f =>
    val (session,_)=publishedAtHead(f,12)
    // A pass of at most 2 statements of at most 3 rows, the production's other bounds: of the 11 rows below the head.
    val pass=new PostgresMaintenance(f.db.maintenance,f.log.logger,PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait,3,2)
    pass.tune.unsafeRunSync()
    assertEquals((markings(f,session),marking(f)),(List(3L,3L),List("superseded revisions marked rows=6")))
    assertEquals(rows(f,session).filter(_._2).forall(_._1<12),true)
    pass.tune.unsafeRunSync()
    // Its second statement marked fewer than its bound: nothing was left.
    assertEquals((markings(f,session),marking(f).drop(1),rows(f,session)),(List(3L,3L,3L,2L),List("superseded revisions marked rows=5"),marked(12,12)))
    val after=versions(f)
    pass.tune.unsafeRunSync()
    assertEquals((versions(f),marking(f).size),(after,2))
  }}

  /** While `run` runs, the store refuses every marking statement but the first, as PostgreSQL refuses a statement
    * that waited for a lock too long (PostgresFaults' way: a trigger that raises the SQLSTATE; here of the
    * statement, counted by a sequence, which a refused statement does not give back). */
  private def refusedAfterTheFirst[A](f: Archive)(run: => A): A = {
    f.db.transaction { c =>
      Sql.exec(c,"CREATE SEQUENCE ch_test_markings")
      Sql.exec(c,"CREATE FUNCTION ch_test_unmarkable() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF nextval('ch_test_markings')>1 THEN RAISE EXCEPTION 'synthetic storage fault' USING ERRCODE='55P03'; END IF; RETURN NULL; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_unmarkable BEFORE UPDATE ON ch_revision_info FOR EACH STATEMENT EXECUTE FUNCTION ch_test_unmarkable()")
    }
    try run finally f.db.transaction { c => Sql.exec(c,"DROP FUNCTION ch_test_unmarkable() CASCADE"); Sql.exec(c,"DROP SEQUENCE ch_test_markings"); () }
  }
  /** How the line of a marking that failed begins: the words that name the marking. What the line says after them,
    * where the marking is left and the failure, is not compared. */
  private val failed="marking of superseded revisions failed"
  /** `lines` with each line of a marking that failed cut to those words. */
  private def named(lines: List[String]): List[String] = lines.map(line => if(line.startsWith(failed)) failed else line)
  /** A pass of at most 4 marking statements of at most 3 rows, the production's other bounds, logging to the case's log. */
  private def smallPass(f: Archive): PostgresMaintenance =
    new PostgresMaintenance(f.db.maintenance,f.log.logger,PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait,3,4)

  test("FR ruling 2: a marking unit that fails ends the marking of that pass and not the step: tune ends normally, one line says that the marking failed, the rows that the pass's earlier units marked stay marked and have their line, and the next pass, the cause gone, marks the rest") { archive { f =>
    val (session,_)=publishedAtHead(f,12)
    val pass=smallPass(f)
    val lines=f.log.lines.size
    refusedAfterTheFirst(f) {
      assertEquals(pass.tune.attempt.unsafeRunSync().left.map(StorageFailure.classOf),Right(()),"tune ends normally")
    }
    // The first unit marked its three rows; the second was refused and changed nothing; no third was made.
    assertEquals((markings(f,session),named(f.log.lines.drop(lines))),(List(3L),List("superseded revisions marked rows=3",failed)))
    pass.tune.unsafeRunSync()
    assertEquals((markings(f,session),f.log.lines.drop(lines+2),rows(f,session)),(List(3L,3L,3L,2L),List("superseded revisions marked rows=8"),marked(12,12)))
  }}

  test("FR ruling 2: in the loop's own pass a marking that fails does not end the pass: the steps after tune run in that pass, the pass is not logged as failed, and the next pass marks the rest") { archive { f =>
    val (session,_)=publishedAtHead(f,12)
    /** The store's steps, each named once it has ended. */
    final class Steps extends StorageMaintenance {
      val ended=new java.util.concurrent.ConcurrentLinkedQueue[String]()
      private val steps=smallPass(f)
      private def step(name: String,work: IO[Unit]): IO[Unit] = work *> IO { ended.add(name); () }
      def pruneCandidates: IO[Unit] = step("pruneCandidates",steps.pruneCandidates)
      def deletePurged: IO[Unit] = step("deletePurged",steps.deletePurged)
      def sweepUploads: IO[Unit] = step("sweepUploads",steps.sweepUploads)
      def tune: IO[Unit] = step("tune",steps.tune)
      def sweepStaged: IO[Unit] = step("sweepStaged",steps.sweepStaged)
      def retire: IO[Unit] = step("retire",steps.retire)
      def collectIndex: IO[Unit] = step("collectIndex",steps.collectIndex)
      def taken(): List[String] = Iterator.continually(ended.poll()).takeWhile(_!=null).toList
    }
    val steps=new Steps
    val all=List("pruneCandidates","deletePurged","sweepUploads","tune","sweepStaged","retire","collectIndex")
    val interval=11.seconds
    val sleeps=Queue.unbounded[IO,(FiniteDuration,Deferred[IO,Unit])].unsafeRunSync()
    val (_,stop)=EpochMaintenance.resource(steps,f.log.logger,interval,duration => Deferred[IO,Unit].flatMap(gate => sleeps.offer(duration -> gate) *> gate.get)).allocated.unsafeRunSync()
    /** The loop asks for its next interval: the pass before it has ended. */
    def asked(): Deferred[IO,Unit] = { val (waited,gate)=sleeps.take.timeout(90.seconds).unsafeRunSync(); assertEquals(waited,interval); gate }
    try {
      var waiting=asked()
      /** One interval ends, the loop's pass runs, and it has ended when the loop asks for the next interval. */
      def pass(): Unit = { waiting.complete(()).unsafeRunSync(); waiting=asked() }
      val lines=f.log.lines.size
      /** The lines of the marking since the case began, and those of a pass that the loop logged as failed. */
      def ofTheMarking: List[String] = f.log.lines.drop(lines).filter(line => line.startsWith("superseded revisions marked") || line.startsWith(failed))
      def failedPasses: List[String] = f.log.lines.drop(lines).filter(_.startsWith("epoch maintenance pass failed"))
      refusedAfterTheFirst(f)(pass())
      assertEquals((steps.taken(),failedPasses,markings(f,session),named(ofTheMarking)),(all,Nil,List(3L),List("superseded revisions marked rows=3",failed)))
      pass()
      assertEquals((steps.taken(),failedPasses,rows(f,session),ofTheMarking.drop(2)),(all,Nil,marked(12,12),List("superseded revisions marked rows=8")))
    } finally stop.unsafeRunSync()
  }}

  /** While `run` runs, no index has the name of the one whose pending list `tune` merges (it is renamed, and renamed
    * back afterwards): PostgreSQL itself refuses the merge's statement, as on a database that lacks the index. */
  private def withoutTheMergedIndex[A](f: Archive)(run: => A): A = {
    f.db.transaction { c => Sql.exec(c,"ALTER INDEX ch_epoch_fragments_lower_trgm RENAME TO ch_test_fragments_trgm_away"); () }
    try run finally f.db.transaction { c => Sql.exec(c,"ALTER INDEX ch_test_fragments_trgm_away RENAME TO ch_epoch_fragments_lower_trgm"); () }
  }

  test("FR ruling 2: a pass whose merge of the fragment index's pending list fails, fails at that step as before: tune fails with the merge's failure, marks no row in that call though rows wait to be marked, and logs no line of a failed marking; with the index back the next tune marks them") { archive { f =>
    val (session,_)=publishedAtHead(f,4)
    val pass=smallPass(f)
    val lines=f.log.lines.size
    // The merge's statement names the fragments' trigram index. While no index has that name PostgreSQL refuses the
    // statement itself (42P01, undefined_table), which the storage reports as a fault: no stub fails here.
    val merged=withoutTheMergedIndex(f)(pass.tune.attempt.unsafeRunSync())
    assertEquals((merged.left.map(error => (StorageFailure.state(error),StorageFailure.classOf(error))),rows(f,session),f.log.lines.drop(lines)),
      (Left((Some("42P01"),Some(StorageFailureClass.Fault))),unmarked(4),Nil))
    pass.tune.unsafeRunSync()
    assertEquals((rows(f,session),f.log.lines.drop(lines)),(marked(4,4),List("superseded revisions marked rows=3")))
  }}

  test("FR.R3: a marking waits for no row: it passes over a row that another transaction holds and marks the others while that transaction is open, in the pass and in the worker's retirement, and the pass after that transaction ended marks the row") { archive { f =>
    val (session,job)=publishedAtHead(f,5)
    OwnedDatabase.connected(f.config) { other =>
      other.setAutoCommit(false)
      // Another transaction holds the rows of revisions 2 and 4, as a purge's delete holds a row, or another marking.
      assertEquals(Sql.rows(other,"SELECT revision FROM ch_revision_info WHERE session_id=? AND revision IN (2,4) ORDER BY revision FOR UPDATE",session)(_.getInt(1)),List(2,4))
      val held=List(1->true,2->false,3->true,4->false,5->false)
      // The worker's retirement of the session's job first, then a pass: each ends while the rows are held.
      f.archive.retire(job)
      assertEquals(rows(f,session),held)
      val after=versions(f)
      tuned(f)
      assertEquals((rows(f,session),versions(f)),(held,after))
      other.rollback()
    }
    tuned(f)
    assertEquals(rows(f,session),marked(5,5))
  }}

  test("FR ruling 1: a marking that fails in the worker's retirement leaves the job Complete and its revision published, is logged as a retirement left to the maintenance, and leaves the row to the pass, which marks it; what the retirement does before its marking is done: nothing stays queued, and the embedding parts of the claim's run, stored when the retirement began, are removed") { archive { f =>
    val session=f.first("a",steady(3)); drain(f.worker)
    f.revise("a",session,steady(4))
    val job=f.job(session)
    // The update that marks a row is refused as PostgreSQL refuses a statement that waited for a lock too long
    // (PostgresFaults' way: a row trigger that raises the SQLSTATE).
    f.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_unmarkable() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic storage fault' USING ERRCODE='55P03'; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_unmarkable BEFORE UPDATE ON ch_revision_info FOR EACH ROW WHEN (NEW.superseded AND NOT OLD.superseded) EXECUTE FUNCTION ch_test_unmarkable()")
    }
    val log=new WorkerLog
    /** The embedding parts that are stored of a job's run: what a retirement removes for its claim's job and run
      * (IndexCheckpoints.removeEnded). */
    def parts(of: UUID,run: UUID): Long = f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage='Embedding'",of,run)(_.getLong(1)).get)
    // The worker's archive, read where the worker calls the retirement: the claim's job and run, and how many
    // embedding parts of that run are stored when the retirement begins.
    val began=new java.util.concurrent.atomic.AtomicReference(List.empty[(UUID,UUID,Long)])
    val observed=new ForwardingArchive(f.archive) {
      override def retire(c: Claim): Unit = { began.updateAndGet(_ :+ ((c.jobId,c.runId,parts(c.jobId,c.runId)))); super.retire(c) }
    }
    try assert(ModelFixtures.worker(observed,new Scripted,new Vectors,f.config,log.logger).once.unsafeRunSync())
    finally f.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_unmarkable() CASCADE"))
    assertEquals((f.store.job(job).state,f.archive.session("a",session).view.revision,rows(f,session)),(JobState.Complete,2,unmarked(2)))
    log.lines.filter(_.contains("left to maintenance")) match {
      case List(line) => assert(line.startsWith(s"retirement left to maintenance jobId=$job exceptionClass=") && line.endsWith(" sqlState=55P03"),line)
      case other => fail(s"one line of a retirement left to the maintenance, not $other")
    }
    // What the retirement did before its last step is done: nothing is left queued for the session.
    assertEquals(f.queued,f.nothingQueued)
    // And the embedding parts of the claim's own run, which were stored when the retirement began, are removed: the
    // marking is the retirement's last step, and the steps before it do not depend on it.
    val (retired,run,stored)=began.get match { case List(one) => one; case other => fail(s"one retirement of the worker, not $other") }
    assertEquals(retired,job)
    assert(stored>0,"the claim's run had no embedding part when its retirement began")
    assertEquals(parts(job,run),0L,s"of the $stored embedding parts of the claim's run, those that the retirement left when its marking failed")
    tuned(f)
    assertEquals(rows(f,session),marked(2,2))
  }}

  test("FR (g): the invariant's reading counts every mark that the invariant forbids and none that it allows: of a row below the published revision none; of the published revision's row, of a head ahead of it, of a row of a session without a publication, and of every marked row of a session whose published generation has no row; the operator's statement unmarks exactly the rows that the reading counts") { archive { f =>
    val (session,_)=headAhead(f)
    val other=request(steady(3),None,0)
    val unpublished=f.archive.ingest("b",other).sessionId
    OwnedDatabase.connected(f.config) { c =>
      c.setAutoCommit(false)
      def mark(of: UUID,revision: Int): Unit = assertEquals(Sql.exec(c,"UPDATE ch_revision_info SET superseded=true WHERE session_id=? AND revision=?",of,revision),1)
      def counted: Long = Sql.one(c,reading)(_.getLong(1)).get
      assertEquals(counted,0L)
      mark(session,1); assertEquals(counted,0L,"a row below the published revision")
      mark(session,2); assertEquals(counted,1L,"the published revision's row")
      mark(session,3); assertEquals(counted,2L,"a head ahead of its publication")
      mark(unpublished,1); assertEquals(counted,3L,"a row of a session without a publication")
      def marks: List[String] = Sql.rows(c,"SELECT concat_ws('|',session_id=?,revision) FROM ch_revision_info WHERE superseded ORDER BY session_id=? DESC,revision",session,session)(_.getString(1))
      assertEquals(marks,List("t|1","t|2","t|3","f|1"))
      // The operator's statement: the three rows that the reading counts are unmarked, the allowed mark stays.
      assertEquals((Sql.exec(c,unmarking),counted,marks),(3,0L,List("t|1")))
      assertEquals(Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",UUID.randomUUID(),session),1)
      assertEquals(counted,1L,"a published generation that has no row")
      assertEquals((Sql.exec(c,unmarking),counted,marks),(1,0L,Nil))
      c.rollback()
    }
    assertEquals(rows(f,session)++rows(f,unpublished),unmarked(3)++unmarked(1))
  }}
}

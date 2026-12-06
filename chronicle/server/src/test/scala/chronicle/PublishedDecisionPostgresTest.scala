package chronicle

import chronicle.api.*
import io.circe.Json
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.sql.{Connection,DriverManager,PreparedStatement,ResultSet}
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import ProblemPassages.{Decision,Part,Point}
import UnmatchedDecision.{Held,Matched}

/** The contract on PostgreSQL, and the states of the rule that no port writes
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, 10.1: N8, N10, N20, N21, N24, N25, and the
  * pair of a decision and a reference at one coordinate), each written by SQL over rows that the ports made: a
  * reference of a published run to a decision that no lookup would give it, a lineage that is not whole, and a run
  * that continues a run which no retargeting named. */
final class PublishedDecisionPostgresTest extends PublishedDecisionContract(PostgresAdapter) {
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceCases.{annotated,space}
  import PublishedDecisionCases.*
  import IndexCheckpoints.annotation
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
  private val decision=IndexingStage.Annotation
  /** A reference of `holder`'s run at `window`, as that run records one for `input`: its own input hash for the input,
    * and the coordinates of the accepted work of `named`'s run at window `at` and part `part`, with the output hash
    * that this work holds, or with `output` in its place. */
  private def refer(db: Database,holder: Claim,window: Int,input: Json,named: Claim,at: Int,part: Int,output: Option[String]): Unit = db.transaction { c =>
    assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT ?,?,'Annotation',?,0,?,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,coalesce(NULLIF(?,''),k.output_hash) FROM ch_index_checkpoints k
      WHERE k.job_id=? AND k.run_id=? AND k.stage='Annotation' AND k.window_ordinal=? AND k.part=?""",
      holder.jobId,holder.runId,window,annotation(holder,window,input).inputHash,output.getOrElse(""),named.jobId,named.runId,at,part),1)
  }
  private def refer(db: Database,holder: Claim,window: Int,input: Json,named: Claim,at: Int): Unit = refer(db,holder,window,input,named,at,0,None)
  /** A run's references with the runs they name: window -> (job, run, window, part). */
  private def references(db: Database,of: Claim): Map[Int,(UUID,UUID,Int,Int)] = db.transaction(c => Sql.rows(c,
    "SELECT window_ordinal,source_job,source_run,source_window,source_part FROM ch_index_checkpoint_refs WHERE job_id=? AND run_id=? AND stage='Annotation' AND part=0",of.jobId,of.runId)(r =>
    r.getInt(1)->(r.getObject(2,classOf[UUID]),r.getObject(3,classOf[UUID]),r.getInt(4),r.getInt(5)))).toMap

  test("N8, N21, and what only a fixture writes at a published run's coordinates: a reference that its run recorded for the input is not followed to a decision that holds another output than it recorded, to a decision for the same input of a job of another annotation identity or of another session, or to work at another part than 0; and a decision of the run's own that is not verified is never passed over for a reference at the same coordinates") { database { s =>
    val other=annotated(s.config,"another-annotation-model")
    val session=new Session; val x=Vector.tabulate(6)(window => input(s"source $window","carry"))
    // Decisions for the inputs, each genuine for the run that holds it: of the session and its profile; of another
    // session with the same text; and of the session under another annotation identity.
    val own=session.next(s)
    x.indices.foreach(window => s.archive.checkpoint(own,plain(own,window,x(window)),value(s"own $window")))
    s.archive.checkpoint(own,plain(own,5,x(5)).copy(part=1),value("own 5, part 1"))
    s.archive.ingest("b",Fixtures.snapshot()); val elsewhere=claim(s,"b",lease)
    s.archive.checkpoint(elsewhere,plain(elsewhere,3,x(3)),value("another session"))
    val identity=s.under(other)
    identity.retarget("a",other.profile)
    val foreign=session.next(identity)
    identity.archive.checkpoint(foreign,plain(foreign,2,x(2)),value("another annotation identity"))
    s.retarget("a",s.config.profile)
    // The publishing run holds a reference for the input at every window, and at window 1 a decision of its own for
    // another input beside it.
    val q=session.next(s)
    s.archive.checkpoint(q,plain(q,1,input("another source","carry")),value("own, another input"))
    refer(s.db,q,0,x(0),own,0,0,Some(IndexCheckpoints.hash(value("another output"))))
    refer(s.db,q,1,x(1),own,1)
    refer(s.db,q,2,x(2),foreign,2)
    refer(s.db,q,3,x(3),elsewhere,3)
    refer(s.db,q,4,x(4),own,4)
    refer(s.db,q,5,x(5),own,5,1,None)
    s.storePublication(q,Nil)
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals((taken.sessionId,taken.revision),(session.id,q.revision))
    val generation=published(changed,session.id)
    def ask(window: Int): WindowDecision = changed.archive.windowDecision(taken,annotation(taken,window,x(window)),true)
    assertEquals(List(0,1,2,3,5).map(window => window->ask(window)),List(0->unmatched(generation,Held.Reference,Matched.Named,false),1->unmatched(generation,Held.Own,Matched.Nothing,false),
      2->unmatched(generation,Held.Reference,Matched.Input,false),3->unmatched(generation,Held.Reference,Matched.Input,false),5->unmatched(generation,Held.Reference,Matched.Input,false)))
    assertEquals(references(changed.db,taken),Map.empty[Int,(UUID,UUID,Int,Int)])
    // The same reference to the same job's decision of the input, with the output that it holds, is followed.
    assertEquals(ask(4),WindowDecision.Reused(value("own 4")))
    assertEquals(references(changed.db,taken),Map(4->(own.jobId,own.runId,4,0)))
  }}

  test("N20: a reference that carries the genuine input hash of the window's input and names a genuine decision of another input with the same fragment geometry is not followed, although that decision passes the publication's validation for this window") { database { s =>
    import WindowReuseFixtures.{message,request}
    def texts(word: String): List[Message] = (0 until 3).map(position => message(s"s$position",position,s"$word $position about topic $position")).toList
    val (one,another)=(texts("message"),texts("massage"))
    def first(values: List[Message]): (ProblemPassages.Window,Json) = { val window=ProblemPassages.Source(values).next(ProblemPassages.SourceCursor.start).get; (window,Json.arr(window.sourceJson,Json.Null)) }
    val ((window,x),(_,y))=(first(one),first(another))
    assert(x!=y)
    // The earlier revision holds the other text, and its job decided it.
    val receipt=s.archive.ingest("a",request(another))
    val earlier=claim(s,"a",lease)
    val decided=CheckpointJson.decision(Decision(Vector(Part(Point(0,0),Point(1,0),false,"the first message",List("first")),Part.context(Point(1,0),window.terminal))))
    s.archive.checkpoint(earlier,annotation(earlier,0,y),decided)
    // The published revision holds this text. Its run holds window 0 by a reference with its own hash for this
    // window's input, to the decision of the other text.
    s.advance((lease+1).seconds)
    s.archive.ingest("a",request(one,Some(s.headSnapshot("a",receipt.sessionId).source),1))
    val q=claim(s,"a",lease)
    refer(s.db,q,0,x,earlier,0)
    s.storePublication(q,Nil)
    ProblemPassages.validate(window,false,ProblemPassages.decode(window,false,decided))
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals(changed.archive.windowDecision(taken,annotation(taken,0,x),true),unmatched(published(changed,receipt.sessionId),Held.Reference,Matched.Input,true))
    assertEquals(references(changed.db,taken),Map.empty[Int,(UUID,UUID,Int,Int)])
  }}

  for((name,damage) <- List[(String,(Database,Lineage) => Unit)](
    "a version without its lineage row" -> ((db,made) => db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ch_generation_lineage l USING ch_generations g,ch_jobs j WHERE g.id=l.generation AND j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile AND j.id=?",made.jobs(1)),1))),
    "a version without its job" -> ((db,made) => db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ch_jobs WHERE id=?",made.jobs(1)),1))),
    "a gap in the versions" -> ((db,made) => db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_generations g SET lineage_version=5 FROM ch_sources s WHERE s.published=g.id AND s.id=?",made.session),1)))))
  test(s"N10: a chain that is not whole gives no published decision at any window: $name") { database { s =>
    val made=lineage(s)
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    damage(changed.db,made)
    val generation=published(changed,made.session)
    assertEquals(made.inputs.map(_._2).zipWithIndex.map((input,window) => changed.archive.windowDecision(taken,annotation(taken,window,input),true)),
      made.inputs.map(_ => WindowDecision.Unmatched(UnmatchedDecision(generation,None,Held.Nothing,Matched.Nothing,false))))
    assertEquals(references(changed.db,taken),Map.empty[Int,(UUID,UUID,Int,Int)])
  }}

  test("N24, N25: a run that the job is said to continue gives none of its own decisions when its job is of another session, and nothing when its job does not exist; a rebuild's run takes nothing of a run that it is said to continue") { database { s =>
    val session=new Session; val x=Vector.tabulate(3)(window => input(s"source $window","carry"))
    s.storePublication(session.next(s),Nil)
    // Another session with the same text, whose run holds a decision for the input of window 0.
    s.archive.ingest("b",Fixtures.snapshot()); val elsewhere=claim(s,"b",lease)
    s.archive.checkpoint(elsewhere,plain(elsewhere,0,x(0)),value("another session"))
    // The job that is unfinished when the embedding space changes holds decisions for windows 1 and 2.
    val unfinished=session.next(s)
    List(1,2).foreach(window => s.archive.checkpoint(unfinished,plain(unfinished,window,x(window)),value(s"continued $window")))
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals(changed.continuations.get((taken.jobId,taken.runId)),Some((unfinished.jobId,unfinished.runId)))
    def continues(of: Claim,job: UUID,run: UUID): Unit = changed.db.transaction { c =>
      Sql.exec(c,"DELETE FROM ch_run_continuations WHERE job_id=? AND run_id=?",of.jobId,of.runId)
      assertEquals(Sql.exec(c,"INSERT INTO ch_run_continuations(job_id,run_id,ended_job,ended_run) VALUES(?,?,?,?)",of.jobId,of.runId,job,run),1)
    }
    def ask(of: Claim,window: Int): WindowDecision = changed.archive.windowDecision(of,annotation(of,window,x(window)),false)
    continues(taken,elsewhere.jobId,elsewhere.runId)
    assertEquals(ask(taken,0),WindowDecision.Undecided)
    continues(taken,UUID.randomUUID(),UUID.randomUUID())
    assertEquals((0 to 2).map(ask(taken,_)).toList,List.fill(3)(WindowDecision.Undecided))
    assertEquals(references(changed.db,taken),Map.empty[Int,(UUID,UUID,Int,Int)])
    // The run that the retargeting named is followed.
    continues(taken,unfinished.jobId,unfinished.runId)
    assertEquals(ask(taken,1),WindowDecision.Reused(value("continued 1")))
    // The owner's rebuild gives the job another run, a member of its cohort; a row says that this run continues the
    // same run.
    changed.rebuild("a")
    val rebuilt=claim(changed,"a",lease)
    assertEquals((rebuilt.jobId,rebuilt.runId==taken.runId),(taken.jobId,false))
    continues(rebuilt,unfinished.jobId,unfinished.runId)
    assertEquals((0 to 2).map(ask(rebuilt,_)).toList,List.fill(3)(WindowDecision.Undecided))
    assertEquals(references(changed.db,rebuilt),Map.empty[Int,(UUID,UUID,Int,Int)])
  }}

  /** The logins of a pool that keep what each of its queries answered: the labels of the result's columns, and the
    * number of rows that the store read of it. The store reads every result to its end (`Sql.rows`), so that number
    * is the number of rows which the statement returned. */
  private final class Answers extends ponygirls.runtime.JdbcConnectionFactory {
    final case class Answer(labels: List[String],rows: AtomicInteger)
    val answers=new ConcurrentLinkedQueue[Answer]()
    private def forward(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
    private def proxy[A](of: Class[A])(invoke: (Method,Array[AnyRef]) => AnyRef): A =
      Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](of),(_,method,args) => invoke(method,args)).asInstanceOf[A]
    def open(url: String,properties: java.util.Properties): Connection = {
      val connection=DriverManager.getConnection(url,properties)
      proxy(classOf[Connection]) { (method,args) => forward(connection,method,args) match {
        case statement: PreparedStatement => proxy(classOf[PreparedStatement]) { (method,args) => forward(statement,method,args) match {
          case result: ResultSet =>
            val answer=Answer((1 to result.getMetaData.getColumnCount).map(result.getMetaData.getColumnLabel).toList,new AtomicInteger(0)); answers.add(answer)
            proxy(classOf[ResultSet]) { (method,args) => val value=forward(result,method,args); if(method.getName=="next" && value==java.lang.Boolean.TRUE) answer.rows.incrementAndGet(); value }
          case other => other
        }}
        case other => other
      }}
    }
  }

  test("U7.R11, step 4, and what its lookup reads: of five candidates of one content hash the lookup takes the published run's second, after its first, which is not verified, and before a newer revision's; the candidates are returned without their payloads, and one payload is read, the one of the candidate that is taken") { database { s =>
    val session=new Session; val x=input("source","carry")
    // Two superseded jobs each decided the input.
    (1 to 2).foreach { _ => val superseded=session.next(s); s.archive.checkpoint(superseded,annotation(superseded,1,x),value(s"revision ${superseded.revision}")) }
    // The published run holds two rows under the content hash of the input: at window 7 a decision for another
    // input, and at window 8 a decision for the input.
    val q=session.next(s)
    s.archive.checkpoint(q,annotation(q,7,input("another source","carry")).copy(contentHash=Some(IndexCheckpoints.content(q.profile,x))),value("published, another input"))
    s.archive.checkpoint(q,annotation(q,8,x),value("published"))
    s.storePublication(q,Nil)
    // The head's job, unfinished when the embedding space changes, decided the input at window 2.
    val unfinished=session.next(s)
    s.archive.checkpoint(unfinished,annotation(unfinished,2,x),value("unfinished"))
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    assertEquals(changed.continuations.get((taken.jobId,taken.runId)),Some((unfinished.jobId,unfinished.runId)))
    val candidates=changed.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id WHERE j.session_id=? AND k.content_hash=?",session.id,IndexCheckpoints.content(s.config.profile,x))(_.getInt(1)).get)
    assertEquals(candidates,5)
    // The read of window 1, which no run holds at its coordinates, on a pool that keeps what its queries answered.
    val observed=new Answers; val pool=Database.withFactory(changed.config,changed.catalog,observed)
    val decided=try new PostgresArchive(pool,changed.config).windowDecision(taken,annotation(taken,1,x),false) finally pool.close()
    assertEquals(decided,WindowDecision.Reused(value("published")))
    assertEquals(references(changed.db,taken),Map(1->(q.jobId,q.runId,8,0)))
    // Each answer of the unit: whether it has a payload's column, and its rows.
    val read=observed.answers.asScala.toList.map(answer => (answer.labels.contains("value"),answer.rows.get))
    assertEquals(read.collect { case (true,rows) => rows }.sum,1,s"the rows that the unit read with a payload: $read")
    assert(read.contains((false,candidates)),s"one statement returned the $candidates candidates, without a payload: $read")
  }}

  test("CC.N13, beyond its letter (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, CC.R17): the statements that the read of a window which is not of published content sends for a job of another space, each with its bound parameters, are the pinned list in its order, written once from the tree before the count's unit changed the read: the published chain, which holds nothing at the window, the run that the job continues, and the lookup by content hash with a candidate that is not verified before the one that is taken") { database { s =>
    val session=new Session; val x=input("source","carry")
    // The state of the case before this one: two superseded jobs decided the input, the published run holds a
    // decision for another input under the input's content hash and one for the input, and the head's job, unfinished
    // when the embedding space changes, decided the input at another window.
    val superseded=(1 to 2).map { _ => val of=session.next(s); s.archive.checkpoint(of,annotation(of,1,x),value(s"revision ${of.revision}")); of }
    val q=session.next(s)
    s.archive.checkpoint(q,annotation(q,7,input("another source","carry")).copy(contentHash=Some(IndexCheckpoints.content(q.profile,x))),value("published, another input"))
    s.archive.checkpoint(q,annotation(q,8,x),value("published"))
    s.storePublication(q,Nil)
    val unfinished=session.next(s)
    s.archive.checkpoint(unfinished,annotation(unfinished,2,x),value("unfinished"))
    val generation=published(s,session.id)
    val changed=s.under(space(s.config,"space-2")); val taken=claim(changed,"a",lease)
    val recorder=new SentStatements; val pool=Database.withFactory(changed.config,changed.catalog,recorder)
    val sent=try {
      val archive=new PostgresArchive(pool,changed.config)
      recorder.taken()
      assertEquals(archive.windowDecision(taken,annotation(taken,1,x),false),WindowDecision.Reused(value("published")))
      recorder.taken()
    } finally pool.close()
    assertEquals(references(changed.db,taken),Map(1->(q.jobId,q.runId,8,0)))
    val roles=Map(
      session.id.toString->"session",generation.toString->"published generation",
      s.config.profile->"earlier profile",changed.config.profile->"destination's profile",
      superseded(0).jobId.toString->"job of the first revision",superseded(0).runId.toString->"run of the first revision's job",
      superseded(1).jobId.toString->"job of the second revision",superseded(1).runId.toString->"run of the second revision's job",
      q.jobId.toString->"job that published",q.runId.toString->"run that published",
      unfinished.jobId.toString->"job that was unfinished at the change",unfinished.runId.toString->"run that the job of another space continues",
      taken.jobId.toString->"job of another space",taken.runId.toString->"run of the job of another space",
      annotation(taken,1,x).inputHash->"input hash of the window for the job of another space",
      IndexCheckpoints.content(s.config.profile,x)->"content hash of the input under the earlier profile",
      IndexCheckpoints.content(changed.config.profile,x)->"content hash of the input under the destination's profile",
      IndexCheckpoints.hash(value("published"))->"output hash of the decision that is taken")
    // The lookup by content hash binds one content hash for each registered profile of the annotation identity, in
    // the order in which PostgreSQL returns the registry's rows to a statement without an ORDER BY: the two are
    // compared as the elements they are, not in that order (SentStatements.unordered).
    SentStatements.same(SentStatements.unordered(SentStatements.byRole(sent,roles)),SentStatements.unordered(SentStatements.pinned(java.nio.file.Path.of("server/src/test/pinned/embedding-change/window-decision-unpublished.json"))))
  }}
}

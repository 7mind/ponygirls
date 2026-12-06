package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.util.Using

/** Connections that keep the statements of each transaction apart: the text of every statement prepared on a
  * connection, in the order of the calls, from one commit of the connection to the next. A transaction that is rolled
  * back is not kept. A case can hold one transaction of these connections where it is about to prepare a statement
  * ([[hold]]): the transaction then stands between two of its statements, in the adapter and not in the code under
  * test. */
private[chronicle] final class RecordedTransactions extends ponygirls.runtime.JdbcConnectionFactory {
  private val committed=new java.util.concurrent.ConcurrentLinkedQueue[List[String]]()
  private val holding=new java.util.concurrent.atomic.AtomicReference(Option.empty[RecordedTransactions.Hold])
  def open(url: String,properties: java.util.Properties): java.sql.Connection = {
    val c=java.sql.DriverManager.getConnection(url,properties)
    // The statements of the connection's transaction in hand: a pooled connection has one user at a time.
    val sent=new java.util.concurrent.ConcurrentLinkedQueue[String]()
    def ended(): List[String] = Iterator.continually(sent.poll()).takeWhile(_!=null).toList
    java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[java.sql.Connection]),new java.lang.reflect.InvocationHandler {
      def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
        val args=Option(raw).getOrElse(Array.empty[AnyRef])
        method.getName match {
          case "prepareStatement" => args.headOption.foreach { case sql: String => holding.get.foreach(_.before(sql)); sent.add(sql); case _ => () }
          case "commit" => committed.add(ended())
          case "rollback" => ended()
          case _ => ()
        }
        try method.invoke(c,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
      }
    }).asInstanceOf[java.sql.Connection]
  }
  /** The transactions committed since the last call, each as its statements, in the order of the commits. */
  def taken(): List[List[String]] = Iterator.continually(committed.poll()).takeWhile(_!=null).toList
  /** From now on, the first transaction of these connections that is about to prepare a statement whose text has
    * `part` stands there until the hold is let go: what it sent before is executed, and nothing of the statement. */
  def hold(part: String): RecordedTransactions.Hold = { val hold=new RecordedTransactions.Hold(part); holding.set(Some(hold)); hold }
}
private[chronicle] object RecordedTransactions {
  final class Hold private[RecordedTransactions] (part: String) {
    private val reached=new java.util.concurrent.CountDownLatch(1)
    private val released=new java.util.concurrent.CountDownLatch(1)
    private val taken=new java.util.concurrent.atomic.AtomicBoolean(false)
    private[RecordedTransactions] def before(sql: String): Unit = if(sql.contains(part) && taken.compareAndSet(false,true)) { reached.countDown(); released.await() }
    /** Whether a transaction stands at the statement. */
    def standing: Boolean = reached.getCount==0
    /** Lets the transaction go on; a transaction that reaches the statement later is not held. */
    def release(): Unit = { taken.set(true); released.countDown() }
  }
}

/** The tables for which a start asks, in its first transaction and at every start, for a lock that another
  * transaction's read or write of the table waits for, in the order in which the start asks for them first: the
  * statements of the migration files that PostgresLifecycle applies which a start executes whatever the catalog
  * holds (`ALTER TABLE`, `DROP TRIGGER`, `CREATE TRIGGER`, `CREATE INDEX IF NOT EXISTS`, each of which takes its
  * lock whether or not it has anything to make), by file and line, with the mode; where the first lock admits
  * readers, the later one that does not is beside it. Then the two tables that the shared account library's
  * initialiser locks for its indexes, and the table of the start's last transaction. Last the registry of the
  * embedding spaces: no start locks it but the one that applies migration 042 for the first time
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, section 17, A9). Read from the files and observed
  * on PostgreSQL 18.7 (the unit's build log has the audit). A migration that locks a further table at every start
  * adds it here. */
private[chronicle] object StartLocks {
  val tables: List[String] = List(
    "ch_jobs",                        // 001.sql:14 SHARE; 003_index_progress.sql:1 ACCESS EXCLUSIVE
    "ch_chunks",                      // 001.sql:16 ACCESS EXCLUSIVE
    "ch_search_chunks",               // 002.sql:12 SHARE; 028_generation_lineage.sql:63 ACCESS EXCLUSIVE
    "ch_tokens",                      // 005_static_tokens.sql:1 ACCESS EXCLUSIVE
    "ch_revision_info",               // 006_archive_projection.sql:16 ACCESS EXCLUSIVE
    "ch_owner_targets",               // 007_owner_profiles.sql:16 SHARE
    "ch_generations",                 // 008_problem_passages.sql:1 ACCESS EXCLUSIVE
    "ch_members",                     // 009_transient_security_epoch.sql:18 ACCESS EXCLUSIVE
    "ch_users",                       // 009_transient_security_epoch.sql:22 ACCESS EXCLUSIVE
    "ch_sources",                     // 009_transient_security_epoch.sql:29 ACCESS EXCLUSIVE
    "ch_revisions",                   // 009_transient_security_epoch.sql:38 ACCESS EXCLUSIVE
    "ch_index_checkpoints",           // 010_index_checkpoints.sql:18 ACCESS EXCLUSIVE
    "ch_index_profiles",              // 011_context_coverage.sql:1 ACCESS EXCLUSIVE
    "ch_reindex_members",             // 012_reindex_cohorts.sql:24 ACCESS EXCLUSIVE
    "ch_epochs",                      // 024_epoch_layout.sql:11 SHARE; 025_uploads.sql:66 ACCESS EXCLUSIVE
    "ch_epoch_records",               // 024_epoch_layout.sql:32 SHARE; :116 SHARE ROW EXCLUSIVE
    "ch_epoch_fragments",             // 024_epoch_layout.sql:40 SHARE; :117 SHARE ROW EXCLUSIVE
    "ch_epoch_messages",              // 024_epoch_layout.sql:114 SHARE ROW EXCLUSIVE
    "ch_epoch_raw",                   // 024_epoch_layout.sql:115 SHARE ROW EXCLUSIVE
    "ch_uploads",                     // 025_uploads.sql:46 SHARE
    "ch_index_checkpoint_refs",       // 027_window_reuse.sql:29 SHARE
    "ch_lineage_segments",            // 028_generation_lineage.sql:34 SHARE
    "ch_mutations",                   // 030_operate_jobs.sql:6 ACCESS EXCLUSIVE
    "ch_annotation_attempts",         // 031_annotation_provenance.sql:10 ACCESS EXCLUSIVE
    "ch_security_epoch",              // 032_indexing_eligibility.sql:7 ACCESS EXCLUSIVE
    "ponygirls_indexing_preferences", // 032_indexing_eligibility.sql:20 ACCESS EXCLUSIVE
    "ponygirls_account_sessions",     // AccountSql.initialize SHARE
    "ponygirls_account_tokens",       // AccountSql.initialize SHARE
    "ch_archive_fragments",           // PostgresLifecycle.start, its last transaction SHARE
    "ch_embedding_spaces")            // 042_text_vectors.sql:31 ACCESS EXCLUSIVE, at its first application alone
  private val name="[a-z][a-z0-9_]*".r
  /** Those of [[tables]] that `statements` name, in the order in which they name them first: statement after
    * statement, and inside a statement in the order of its text. */
  def named(statements: List[String]): List[String] = statements.flatMap(statement => name.findAllIn(statement).filter(tables.contains)).distinct
}

/** A transaction that the release before the forms of stored vectors had asks for the tables that a start locks in
  * the order in which it asked for them in that release, on a space of the form `piece`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, section 17, A10). A start of another process holds
  * each table that it has locked to its transaction's end; a transaction that holds one of them and asks for one
  * that the start locked before it waits for the start while the start waits for it, and PostgreSQL ends one of the
  * two. So an order that the release before did not have is a failure that it did not have.
  *
  * Each case is of one transaction: its statements as the store's pool sends them, recorded, on the suite's
  * database. The orders are pinned from `f906b4eb2`, the last commit before the forms, where the same recording gave
  * them: the tables that the transaction named there are first named in the order of that commit. What a read of a
  * space's form adds to a transaction (StoredVector.ofProfile, ofGeneration: the registry's two tables) is first
  * named after the table that the statement after the read asked for first in that release, for which the
  * transaction now asks by a statement of its own. The transactions whose statements the forms left as they were
  * name what they named. The last case has the two processes themselves: the unit of a superseded range, held
  * between its read of the form and its statement, and a start beside it. */
final class StartLockOrderTest extends munit.FunSuite {
  import VectorRetentionFixtures.*
  /** A store of a space of the form `piece` on the suite's database, on a pool that records, with the workers of a
    * case. */
  private def recorded(run: (Archive,RecordedTransactions) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece) { base =>
    val transactions=new RecordedTransactions
    Using.resource(Database.withFactory(base.config,base.catalog,transactions)) { db =>
      val store=new PostgresStore(base.config,base.catalog,db)
      try run(new Archive(store),transactions) finally store.close()
    }
  }
  /** What a read of a space's form by a profile adds to the tables that a transaction names, and by a generation
    * beside ch_generations: the registry. */
  private val registry=List("ch_index_profiles","ch_embedding_spaces")
  private val preferences="ponygirls_indexing_preferences"
  /** A publication, an append to it that writes pieces of its open passage again, and the worker's own retirement
    * of the pieces that the append superseded. */
  private def appended(f: Archive): UUID = {
    val session=f.first("a",twoPassages(200,100)); drain(f.worker)
    f.revise("a",session,twoPassages(260,100)); drain(f.worker)
    session
  }
  /** A publication of `owner` that is stopped between its chunks and its search rows: its claim, its rows and its
    * staged generation. */
  private def stopped(f: Archive,owner: String): (Claim,ProblemRows,UUID) = {
    f.archive.ingest(owner,request(steady(4),None,0))
    val claim=ArchiveStateFixtures.claim(f.store,owner)
    val rows=ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))
    f.store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](f.archive.publishProblems(claim,rows))
    (claim,rows,f.store.staged(claim.jobId).getOrElse(fail("the stopped publication staged nothing")))
  }
  /** A transaction of the audit. `sent` tells it among the recorded ones, by its statements; `pinned` are the orders
    * in which it first named the tables that a start locks at `f906b4eb2`, one for each course that `arranged` takes
    * it through; `after`, for a transaction that reads a space's form, is the table that the statement after the
    * read asked for first at that commit. */
  private final case class Audited(name: String,sent: List[String] => Boolean,pinned: Set[List[String]],after: Option[String],arranged: Archive => Unit)
  /** The transaction that sends a statement with `part`, which no other sends. */
  private def sending(part: String): List[String] => Boolean = _.exists(_.contains(part))
  private val audited=List(
    Audited("a batch of a publication's chunks and pieces (P2), of a root and of an append",sending(PieceStatements.chunks),
      Set(List(preferences,"ch_jobs","ch_chunks","ch_generations"),List(preferences,"ch_jobs","ch_chunks","ch_generations","ch_lineage_segments")),Some("ch_chunks"),f => { appended(f); () }),
    // A publication of as many pieces as a batch holds: the batch is written with its last piece, and the batch that
    // ends the phase has none. It sends the staging's checks and the resume point, and inserts nothing.
    Audited("the batch that ends a publication's chunks and pieces (P2) without a piece, which records the resume point alone",
      statements => statements.exists(_.startsWith("UPDATE ch_staged_generations SET phase=?")) && !statements.exists(_.startsWith("INSERT")),
      Set(List(preferences,"ch_jobs")),None,f => { f.first("a",steady(PassageStorage.rowsPerBatch)); drain(f.worker) }),
    Audited("the read of the parent's pieces that an append writes again",sending(PieceStatements.members),
      Set(List(preferences,"ch_jobs","ch_generations","ch_lineage_segments","ch_chunks","ch_revisions","ch_epoch_messages")),Some("ch_generations"),f => { appended(f); () }),
    Audited("a statement of a publication's search rows (P3)",sending(PieceStatements.searchRows),
      Set(List(preferences,"ch_jobs","ch_search_chunks","ch_chunks","ch_generations")),None,f => { appended(f); () }),
    Audited("the unit of the retirement of a superseded range",sending(PieceStatements.retireRange),
      Set(List("ch_chunks","ch_search_chunks","ch_sources","ch_generations","ch_lineage_segments")),Some("ch_chunks"),f => { appended(f); () }),
    Audited("the unit of the retirement of a replaced generation",sending(PieceStatements.retireGeneration),
      Set(List("ch_sources","ch_chunks","ch_search_chunks","ch_generations","ch_lineage_segments")),Some("ch_chunks"),f => { f.republish("a",appended(f),f.rootWorker); () }),
    Audited("the unit of a rebuild's retirement, which deletes the chunks of a retired generation",sending("deleted AS(DELETE FROM ch_chunks t USING batch b WHERE t.id=b.id)"),
      Set(List("ch_sources","ch_chunks")),None,f => {
        f.first("a",steady(6)); drain(f.worker)
        val plan=f.store.reindex.preview("a")
        assertEquals(f.store.reindex("a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true).queued,1L)
        drain(f.worker)
      }),
    Audited("a purge",sending("DELETE FROM ch_chunks WHERE generation IN(SELECT id FROM ch_generations WHERE session_id=?)"),
      Set(List("ch_mutations","ch_uploads","ch_sources","ch_chunks","ch_generations","ch_jobs","ch_revisions")),None,f => {
        val session=f.first("a",steady(6)); drain(f.worker)
        f.store.purge(session)
      }),
    Audited("the removal of an abandoned staged generation",sending("DELETE FROM ch_chunks WHERE generation=? AND ordinal>=? AND ordinal<?"),
      Set(List("ch_chunks")),None,f => {
        val (_,_,staged)=stopped(f,"a")
        f.db.transaction(PassageStorage.abandon(_,staged))
        PassageStorage.deleteAbandoned(f.db.maintenance,staged)
      }),
    Audited("the deletion of a staged generation's chunks before they are written again",sending("DELETE FROM ch_chunks WHERE generation=? AND ordinal>=(SELECT min(ordinal) FROM ch_chunks WHERE generation=?)"),
      Set(List(preferences,"ch_jobs","ch_chunks")),None,f => {
        val (claim,rows,_)=stopped(f,"a")
        f.db.transaction(PassageStorage.invalidatePieces(_,claim))
        assert(f.archive.publishProblems(claim,rows))
      }))

  for(transaction <- audited)
  test(s"A10: ${transaction.name}, on a space of the form piece, asks for the tables that a start locks in the order of the release before the forms${transaction.after.fold("")(table => s", and for the registry that its read of the form adds after $table")}") { recorded { (f,transactions) =>
    transaction.arranged(f)
    val orders=transactions.taken().map(_.map(PieceStatements.text)).filter(transaction.sent).map(StartLocks.named).distinct
    assert(orders.nonEmpty,"the case did not take the transaction through its statements")
    // What the transaction did not name at f906b4eb2: the registry, where it reads a form; nothing, where it reads none.
    val known=transaction.pinned.flatten
    val added=orders.map(_.filterNot(known))
    assertEquals(added.distinct,List(transaction.after.fold(List.empty[String])(_ => registry)),s"the tables beside those of f906b4eb2, of ${orders.mkString("; ")}")
    assertEquals(orders.map(_.filter(known)).toSet,transaction.pinned,s"the order of the tables that the transaction named at f906b4eb2, of ${orders.mkString("; ")}")
    transaction.after.foreach(table => orders.foreach(order => assert(registry.forall(read => order.indexOf(read)>order.indexOf(table)),s"the registry is first named after $table: ${order.mkString(" ")}")))
  }}

  test("A10: the unit of the retirement of a superseded range, held between its read of the form and its statement, and a start of another process beside it both commit") { recorded { (f,transactions) =>
    // An append whose worker stops after its switch: the retirement of what it superseded stays queued.
    val session=f.first("a",twoPassages(200,100)); drain(f.switching)
    f.revise("a",session,twoPassages(260,100)); drain(f.switching)
    val (origin,lo,_)=f.queued._3 match { case List(range) => range; case other => fail(s"one superseded range is queued, not $other") }
    def waiting: Int = f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock'")(_.getInt(1)).get)
    val hold=transactions.hold("holding AS MATERIALIZED")
    try {
      val unit=UploadHooks.started("start-lock-order-unit")(PassageStorage.retireRange(f.db.maintenance,origin,lo))._2
      assert(UploadHooks.await(hold.standing || unit.isDone) && !unit.isDone,"the unit did not come to its statement")
      // The start of a second process of the same configuration, on a pool of its own.
      val start=UploadHooks.started("start-lock-order-start")(Fixtures.initialize(f.config))._2
      assert(UploadHooks.await(waiting>0 || start.isDone) && !start.isDone,"the start did not come to wait for a table that the unit holds")
      hold.release()
      assertEquals(UploadHooks.outcome(unit),None)
      UploadHooks.outcome(start)
    } finally hold.release()
    assertEquals((f.queued,f.broken),(f.nothingQueued,Nil))
  }}
}

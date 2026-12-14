package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.postgres.PostgresCandidatePolicy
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
  * embedding spaces: no start locks it but the one that applies migration 044 for the first time
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, section 17, A9). Read from the files and observed
  * on PostgreSQL 18.7 (the unit's build log has the audit, and the log of its merge with the storage ports the
  * second reading, with the lines as they are since). A migration that locks a further table at every start adds
  * it here. */
private[chronicle] object StartLocks {
  val tables: List[String] = List(
    "ch_jobs",                        // 001.sql:13 SHARE; 003_index_progress.sql:1 ACCESS EXCLUSIVE
    "ch_chunks",                      // 001.sql:15 ACCESS EXCLUSIVE
    "ch_search_chunks",               // 002.sql:12 SHARE; 028_generation_lineage.sql:63 ACCESS EXCLUSIVE
    "ch_tokens",                      // 005_static_tokens.sql:9 ACCESS EXCLUSIVE, while it is a table: before migration 035 alone, which leaves a view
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
    "ch_mutations",                   // 030_operate_jobs.sql:16 ACCESS EXCLUSIVE
    "ch_annotation_attempts",         // 031_annotation_provenance.sql:10 ACCESS EXCLUSIVE
    "ch_security_epoch",              // 032_indexing_eligibility.sql:7 ACCESS EXCLUSIVE
    "ponygirls_indexing_preferences", // 032_indexing_eligibility.sql:20 ACCESS EXCLUSIVE
    "ponygirls_account_sessions",     // AccountSql.initialize SHARE
    "ponygirls_account_tokens",       // AccountSql.initialize SHARE
    "ch_archive_fragments",           // PostgresLifecycle.start, its last transaction SHARE
    "ch_embedding_spaces")            // 044_text_vectors.sql:31 ACCESS EXCLUSIVE, at its first application alone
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

  // ---- The reads of the search ports (slice 5 of the unit) ----
  // A search by meaning and an Archive read with an operand in such a mode are transactions of the release before the
  // forms. Slice 5 changed one statement of them on a space of the form `piece` (the check of the configured space's
  // descriptor selects the space's form: the same table, at the same place) and gave a space of the form `text`
  // statements of its own for the leg, the exact pass and the hybrid legs, which name the space's two tables, that no
  // start locks, beside what the statements of the form `piece` name. So on either form such a read first names the
  // tables that a start locks in the order of `f906b4eb2`, and names no other of them (A10: "for a space of either
  // form").
  /** A store of a space of the form `form` on a pool that records. */
  private def reading(form: SpaceForm)(run: (PostgresStore,Database,RecordedTransactions) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form) { base =>
    val transactions=new RecordedTransactions
    Using.resource(Database.withFactory(base.config,base.catalog,transactions)) { db =>
      val store=new PostgresStore(base.config,base.catalog,db,Some(form))
      try run(store,db,transactions) finally store.close()
    }
  }
  private val everything=SearchFilter(None,None,None,None,Nil)
  private def turned(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
  /** A budget whose first pass meets one tuple (SemanticLegBudgetTest's device): beside another owner's pieces nearest
    * the query a leg through the index of the search rows comes back short, and the transaction goes on to the count
    * of the visible set and the exact pass. */
  private val onePass=SemanticLegBudget(1,50,10000,64,5000,SemanticLegBudget.gatePieces,50,50)
  /** What the reads below read: two sessions of another owner whose pieces are nearest the query, twice a batch of the
    * index's scan; a session of the reader with three stored pieces, farther; a session of the reader that the worker
    * published. Returns the reader's two sessions. */
  private def searchable(store: PostgresStore,db: Database): (UUID,UUID) = {
    val f=new Archive(store)
    def session(owner: String,label: String,pieces: List[(String,List[Span],List[Double])]): UUID = {
      val receipt=f.archive.ingest(owner,request(List(message("n0-alpha",0,s"needle $label")),None,0))
      TestPublications.stored(db,ArchiveStateFixtures.claim(store,owner),pieces.map((text,spans,vector) => IndexedChunk(Chunk(UUID.randomUUID(),receipt.sessionId,text,"synthetic",Nil,spans,0.0),vector)))
      receipt.sessionId
    }
    // The other owner's pieces have a text each: in a space of the form `text` they are as many entries of the index.
    val hidden=PostgresCandidatePolicy.efSearch
    (0 until 2).foreach(n => session("c",s"hidden $n",List.tabulate(hidden)(index => (s"needle hidden $n piece $index",Nil,turned(0.002+0.08*(n*hidden+index)/(2*hidden),index*2.399)))))
    // The reader's pieces are the message's first word, by its span: pieces that an Archive read can show as evidence.
    val own=session("a","own",List.tabulate(3)(index => ("needle",List(Span("n0-alpha",0,6)),turned(0.3+0.001*index,index*2.399))))
    val worked=f.first("a",steady(6)); drain(f.worker)
    db.transaction(c => Sql.exec(c,"ANALYZE"))
    (own,worked)
  }
  /** The transactions of a read: the read itself, and the read of the indexing epoch that verifies it afterwards. Each
    * as the tables that a start locks, in the order in which it first names them. */
  private def orders(transactions: RecordedTransactions)(read: => Any): List[List[String]] = { transactions.taken(); read; transactions.taken().map(StartLocks.named) }
  private val reader=List(preferences,"ch_users","ch_owner_targets","ch_index_profiles","ch_embedding_spaces","ch_sources","ch_generations","ch_jobs","ch_members")
  /** The orders at `f906b4eb2`, by the same recording there (the unit's build log names its output). A search by
    * meaning, whatever its mode, its filter, its scope and its budget; the oracle of the search rules, which reads the
    * chunks and no search row; an Archive read with one operand in semantic mode, and with one or two in hybrid mode,
    * which names the lineages' segments before the search rows; a source search, which reads its evidence after. */
  private val searchOrder=reader++List("ch_search_chunks","ch_revision_info","ch_lineage_segments","ch_revisions","ch_chunks","ch_security_epoch")
  private val oracleOrder=reader++List("ch_revision_info","ch_lineage_segments","ch_chunks","ch_revisions","ch_security_epoch")
  private val browseSemanticOrder=reader++List("ch_revision_info","ch_search_chunks","ch_lineage_segments","ch_security_epoch")
  private val browseHybridOrder=reader++List("ch_revision_info","ch_lineage_segments","ch_search_chunks","ch_security_epoch")
  private val evidence=List("ch_revisions","ch_chunks","ch_security_epoch")
  /** The read of the indexing epoch that follows every such read, a transaction of its own. */
  private val verified=List("ch_security_epoch")
  private val budgets=List("the production budget" -> SemanticLegBudget.production,"a first pass of one tuple" -> onePass)

  for(form <- List(SpaceForm.Piece,SpaceForm.Text))
  test(s"A10: a search by meaning, on a space of the form ${form.toString.toLowerCase}, asks for the tables that a start locks in the order of the release before the forms: in semantic and in hybrid mode, with a filter, under a scope, under the production budget and with a first pass of one tuple, and the oracle") { reading(form) { (store,db,transactions) =>
    val (own,worked)=searchable(store,db)
    val vector=Some(turned(0.0,0.0))
    def query(text: String,mode: SearchMode,filter: SearchFilter): SearchQuery = SearchQuery(text,mode,filter,10,0)
    val scope=SessionScope(List(own,worked),Nil)
    val obtained=for((budget,value) <- budgets; index=new PostgresSearch(db,store.postgres,store.config,value); (name,read) <- List[(String,() => SearchResult)](
      "semantic" -> (() => index.search("a",query("",SearchMode.Semantic,everything),vector)),
      "hybrid" -> (() => index.search("a",query("needle",SearchMode.Hybrid,everything),vector)),
      "hybrid with a filter" -> (() => index.search("a",query("needle",SearchMode.Hybrid,everything.copy(project=Some("project"))),vector)),
      "semantic under a scope" -> (() => index.search("a",query("",SearchMode.Semantic,everything),scope,vector,ReadBudget.unrestricted)),
      "hybrid under a scope" -> (() => index.search("a",query("needle",SearchMode.Hybrid,everything),scope,vector,ReadBudget.unrestricted)),
      "the oracle, semantic" -> (() => index.searchLegacy("a",query("",SearchMode.Semantic,everything),vector)),
      "the oracle, hybrid" -> (() => index.searchLegacy("a",query("needle",SearchMode.Hybrid,everything),vector)))) yield {
      val taken=orders(transactions) { val found=read(); assert(found.hits.nonEmpty,s"$name, $budget: the search found nothing") }
      s"$name, $budget" -> taken
    }
    val pinned=for((budget,_) <- budgets; (name,order) <- List("semantic" -> searchOrder,"hybrid" -> searchOrder,"hybrid with a filter" -> searchOrder,"semantic under a scope" -> searchOrder,"hybrid under a scope" -> searchOrder,
      "the oracle, semantic" -> oracleOrder,"the oracle, hybrid" -> oracleOrder)) yield s"$name, $budget" -> List(order,verified)
    assertEquals(obtained.toMap,pinned.toMap)
  }}

  for(form <- List(SpaceForm.Piece,SpaceForm.Text))
  test(s"A10: an Archive read with operands that are ranked by meaning, on a space of the form ${form.toString.toLowerCase}, asks for the tables that a start locks in the order of the release before the forms: a browse and a source search, with one operand and with two, in semantic and in hybrid mode, with a restriction, under the production budget and with a first pass of one tuple") { reading(form) { (store,db,transactions) =>
    searchable(store,db)
    val vector=turned(0.0,0.0)
    // Each expression with the number of its operands, which the case asserts of it. Since the word search's terms
    // what is typed together is one operand, with one leg; two operands are joined by a written operator.
    // Since unit LC (the list counts first) a browse under a required field counts its visible set before its page,
    // and the count names the search rows before the lineages' segments: in hybrid mode with a restriction, whose
    // page names the segments first, the browse sends the lock statement of that order before its count
    // (`project:project needle`).
    val expressions=List(("mode:semantic needle",1,browseSemanticOrder),("project:project mode:semantic needle",1,browseSemanticOrder),("needle",1,browseHybridOrder),("needle AND own",2,browseHybridOrder),
      ("project:project needle",1,browseHybridOrder))
    val obtained=for((budget,value) <- budgets; index=new PostgresArchiveIndex(db,store.postgres,store.config,value); (expression,operands,_) <- expressions; source <- List(false,true)) yield {
      val q=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true); val parsed=ArchiveExpression.parse(expression)
      assertEquals(parsed.textOperands.size,operands,s"the operands of `$expression`")
      val vectors=parsed.textOperands.map(ArchiveVector(_,vector))
      // A source search is given the vectors of its route's texts: of `needle AND own` the one of the clause `needle own`.
      val taken=orders(transactions) { if(source) assert(index.sourceSearch("a",q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,vector)),ReadBudget.unrestricted).page.rows.nonEmpty,expression) else assert(index.browse("a",q,parsed,vectors).rows.nonEmpty,expression) }
      s"${if(source) "a source search" else "a browse"} of `$expression`, $budget" -> taken
    }
    val pinned=for((budget,_) <- budgets; (expression,_,order) <- expressions; source <- List(false,true)) yield
      s"${if(source) "a source search" else "a browse"} of `$expression`, $budget" -> List(if(source) order.init++evidence else order,verified)
    assertEquals(obtained.toMap,pinned.toMap)
    // Unit LC, the coordinator's ruling 2. A page statement names the segments before the search rows exactly where
    // its first term has a word query: that term's word relations stand before its leg. A browse in the default
    // mode whose first term has none names the search rows first, as one by meaning does, before the unit and
    // with it: its count's order is its page's, and it sends no lock statement.
    val unworded="\"->\" AND needle AND project:project"
    for((budget,value) <- budgets) {
      val index=new PostgresArchiveIndex(db,store.postgres,store.config,value)
      val q=ArchiveQuery(unworded,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true); val parsed=ArchiveExpression.parse(unworded)
      assertEquals((parsed.mode,parsed.terms.map(term => OperandWords.query(term).isDefined)),(SearchMode.Hybrid,List(false,true)),"the default mode; the first term has no word, the second has one")
      val taken=orders(transactions)(assert(index.browse("a",q,parsed,parsed.textOperands.map(ArchiveVector(_,vector))).rows.nonEmpty,unworded))
      assertEquals(taken,List(browseSemanticOrder,verified),s"a browse of `$unworded`, $budget")
    }
  }}

  // Unit WW (the web's wide field). Under a field whose pieces are above the exact bound a source search walks, and
  // its walk tests each row by the clause's select for one session, which under `status:` names the owners'
  // targets and the jobs beside the sessions' tables: every table of it that a start locks is named before, by the
  // reader's checks and by the lock statement, so the transaction's order is the one that the case above pins.
  for(form <- List(SpaceForm.Piece,SpaceForm.Text))
  test(s"unit WW (the web's wide field), WW.R12: a source search whose clause is walked under `status:`, on a space of the form ${form.toString.toLowerCase}, asks for the tables that a start locks in the order of an Archive read of the release before the forms: with an exact bound below the pieces under the field, by meaning and in the default mode; and its walk tests a row by the select for one session") { reading(form) { (store,db,transactions) =>
    searchable(store,db)
    val vector=turned(0.0,0.0)
    val index=new PostgresArchiveIndex(db,store.postgres,store.config,SemanticLegBudget.production.copy(exactScanChunks=2))
    for((expression,order) <- List("status:complete mode:semantic needle" -> browseSemanticOrder,"status:complete needle" -> browseHybridOrder)) {
      val q=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true); val parsed=ArchiveExpression.parse(expression)
      transactions.taken()
      assert(index.sourceSearch("a",q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,vector)),ReadBudget.unrestricted).page.rows.nonEmpty,expression)
      val sent=transactions.taken()
      assertEquals(sent.map(StartLocks.named),List(order.init++evidence,verified),expression)
      // The clause is walked: a statement of the transaction tests a row by the select of the clause's admission,
      // which a walk alone does.
      val clause=ArchiveClauses.route(q,parsed) match { case ClauseRoute.Clauses(List(one)) => one; case other => fail(s"$expression: not one clause: $other") }
      val select=index.admitted("a",clause.filter).session.getOrElse(fail(s"$expression: the admission has no select for one session"))
      assert(sent.flatten.exists(_.contains(s"(${select("ch.session_id").sql} AND ")),s"$expression: no statement of the transaction tests a row by the select for one session")
    }
  }}

  // Unit MF (the medium filter). A leg that is short after its second pass is counted once more and ranked exactly:
  // two more statements, of texts that the transaction has sent, in a transaction of the release before the forms.
  /** A budget under which the reader's legs are above the exact bound and short after both passes through the
    * index, each of one tuple (SemanticLegBudgetTest's device), and within the completion's bound. */
  private val completed=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=0)
  /** The statements of a recorded transaction that count a visible set: the retrieval's count, and the list's. */
  private def counts(statements: List[String]): Int = statements.count(statement => statement.endsWith("(SELECT g.few FROM gate g)") || statement.endsWith("LIMIT ?) visible"))

  for(form <- List(SpaceForm.Piece,SpaceForm.Text))
  test(s"unit MF (the medium filter): a search by meaning and an Archive read whose leg is counted once more and ranked exactly after its second pass, on a space of the form ${form.toString.toLowerCase}, ask for the tables that a start locks in the order of the release before the forms: the two statements that complete a leg name no such table first") { reading(form) { (store,db,transactions) =>
    searchable(store,db)
    val vector=turned(0.0,0.0)
    /** The transactions of `read`, each as the tables that a start locks in the order of their first naming, after
      * the check that the read's own transaction counted a visible set twice: before the second pass, and after it. */
    def completing(label: String)(read: => Any): List[List[String]] = {
      transactions.taken(); read
      val taken=transactions.taken()
      assertEquals(taken.map(counts),List(2,0),s"$label: the counts of the read's transaction and of the one that verifies it")
      taken.map(StartLocks.named)
    }
    val index=new PostgresSearch(db,store.postgres,store.config,completed)
    for((name,mode,filter) <- List(("semantic",SearchMode.Semantic,everything),("hybrid",SearchMode.Hybrid,everything),("hybrid with a filter",SearchMode.Hybrid,everything.copy(project=Some("project")))))
      assertEquals(completing(name)(assert(index.search("a",SearchQuery(if(mode==SearchMode.Hybrid) "needle" else "",mode,filter,10,0),Some(vector)).hits.nonEmpty,name)),List(searchOrder,verified),name)
    val archive=new PostgresArchiveIndex(db,store.postgres,store.config,completed)
    for((expression,order) <- List("mode:semantic needle" -> browseSemanticOrder,"project:project mode:semantic needle" -> browseSemanticOrder,"needle" -> browseHybridOrder); source <- List(false,true)) {
      val q=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true); val parsed=ArchiveExpression.parse(expression)
      val label=s"${if(source) "a source search" else "a browse"} of `$expression`"
      val taken=completing(label) {
        if(source) assert(archive.sourceSearch("a",q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,vector)),ReadBudget.unrestricted).page.rows.nonEmpty,label)
        else assert(archive.browse("a",q,parsed,parsed.textOperands.map(ArchiveVector(_,vector))).rows.nonEmpty,label)
      }
      assertEquals(taken,List(if(source) order.init++evidence else order,verified),label)
    }
  }}

  // Slice 6. A maintenance pass is six steps, each a chain of transactions that the release before the forms had.
  // The erasure of a text space's unreferenced vectors is added to two of them as transactions of its own, before
  // and between the others: a read of the queue, and an erasing unit for each owner that has rows there. So no
  // statement stands in a transaction that existed, and each of those names the tables that a start locks as it
  // named them at `f906b4eb2` (and, where it reads a form, the registry, as the cases above have it). The erasure's
  // own transactions have no order of that release to keep, and name none of the tables that a start locks at every
  // start: the read names the queue alone; a unit asks for its owner's lock while it has named no relation, then
  // reads the registry of the spaces, which only the first application of migration 044 locks, then names the
  // queue and its space's two tables, which a start locks only in the transaction that creates them.
  //
  // Unit FR (the filter's relation; FR.R6, ruling 1). The marking of superseded revisions adds transactions of its
  // own, as the erasure does, and writes none of its statements into a transaction that existed: `tune` makes them
  // for every session, behind its one transaction of that release, and the worker's retirement makes them for its
  // claim's session, after everything else it does. A start locks ch_revision_info, ch_generations and ch_sources
  // exclusively, in that order (StartLocks.tables), and holds each to its transaction's end: a marking names those
  // three in that order, and its transaction names no other table that a start locks, so it waits for a start
  // before it holds anything, or a start waits for it at the first of the three.
  /** The statement of a marking, told among the recorded ones by the assignment that no other statement makes. */
  private val marks="SET superseded=true"
  /** The tables that a start locks which a marking's transaction names, in the order in which it first names them. */
  private val marked=List("ch_revision_info","ch_generations","ch_sources")
  /** The reading that every case of SupersededRevisionsTest ends with, here over the whole archive: which rows are
    * marked, each by its session and its revision, and the invariant of a mark as docs/operations.md gives it to
    * the operator: the marked rows whose session has no published generation, or one of a revision that is not
    * greater than the row's. The count of the marked rows alone passes for a mark of any row. */
  private def supersededRows(db: Database): List[(UUID,Int)] =
    db.transaction(c => Sql.rows(c,"SELECT session_id,revision FROM ch_revision_info WHERE superseded ORDER BY session_id,revision")(r => (uuid(r,1),r.getInt(2))))
  private def brokenMarks(db: Database): Long = db.transaction(c => Sql.one(c,
    "SELECT count(*) FROM ch_revision_info r JOIN ch_sources s ON s.id=r.session_id LEFT JOIN ch_generations g ON g.id=s.published WHERE r.superseded AND (g.id IS NULL OR r.revision>=g.revision)")(_.getLong(1)).get)
  /** What a pass finds to do in each of its steps: a superseded range and a replaced generation that their workers
    * did not retire, a purged session, and an abandoned staged generation. Returns the session of the superseded
    * range: the one session with a row below its published revision, its first revision's. */
  private def worked(f: Archive): UUID = {
    val session=f.first("a",twoPassages(200,100)); drain(f.switching)
    f.revise("a",session,twoPassages(260,100)); drain(f.switching)
    val replaced=f.first("a",steady(6)); drain(f.rootSwitching)
    f.republish("a",replaced,f.rootSwitching)
    val gone=f.first("b",steady(6)); drain(f.worker); f.store.purge(gone)
    val (_,_,staged)=stopped(f,"c")
    f.db.transaction(PassageStorage.abandon(_,staged))
    session
  }
  /** The steps of a pass in their order, each with the orders in which its transactions first named the tables that a
    * start locks at `f906b4eb2`, by the same course and the same recording there (the unit's build log names its
    * output). */
  private val steps: List[(String,PostgresMaintenance => cats.effect.IO[Unit],Set[List[String]])] = List(
    ("pruneCandidates",_.pruneCandidates,Set(List("ch_epochs"))),
    ("deletePurged",_.deletePurged,Set(List("ch_epochs","ch_sources"),List("ch_epoch_fragments"),List("ch_epoch_fragments","ch_epoch_records"),List("ch_epoch_fragments","ch_epoch_records","ch_epoch_raw"),
      List("ch_epoch_fragments","ch_epoch_records","ch_epoch_raw","ch_epoch_messages"),List("ch_epoch_fragments","ch_epoch_records","ch_epoch_raw","ch_epoch_messages","ch_epochs"))),
    ("sweepUploads",_.sweepUploads,Set(List("ch_uploads"))),
    ("tune",_.tune,Set(Nil)),
    ("sweepStaged",_.sweepStaged,Set(List("ch_jobs"),Nil,List("ch_chunks"),List("ch_chunks","ch_generations"))),
    ("retire",_.retire,Set(Nil,List("ch_sources","ch_generations"),List("ch_sources","ch_chunks","ch_search_chunks","ch_generations","ch_lineage_segments"),
      List("ch_chunks","ch_search_chunks","ch_sources","ch_generations","ch_lineage_segments"),List("ch_index_checkpoints","ch_jobs","ch_sources","ch_index_checkpoint_refs"))))
  for(form <- List(SpaceForm.Piece,SpaceForm.Text))
  test(s"A10: a maintenance pass, on a space of the form ${form.toString.toLowerCase}: every transaction of its six steps that the release before the forms had asks for the tables that a start locks in the order of that release; the erasure adds transactions of its own to deletePurged and to retire and to no other step: its read of the queue names none of those tables, and a unit names the registry of the spaces alone, after it has asked for its owner's lock; the marking of superseded revisions adds transactions of its own to tune and to no other step, each of which names ch_revision_info, ch_generations and ch_sources in that order and no other of those tables") { reading(form) { (store,db,transactions) =>
    val f=new Archive(store)
    val revised=worked(f)
    def superseded: Long = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_revision_info WHERE superseded")(_.getLong(1)).get)
    assertEquals(superseded,0L)
    transactions.taken()
    val pass=new PostgresMaintenance(db.maintenance,logstage.IzLogger())
    val units=steps.map { (name,step,pinned) =>
      step(pass).unsafeRunSync()
      val (marking,others)=transactions.taken().partition(_.exists(_.contains(marks)))
      val (erasing,had)=others.partition(_.exists(_.contains("ch_text_erasures")))
      val orders=had.map(StartLocks.named)
      val known=pinned.flatten
      assertEquals(orders.map(_.filter(known)).toSet,pinned,s"$name: the order of the tables that its transactions named at f906b4eb2, of ${orders.distinct.mkString("; ")}")
      assertEquals(orders.flatMap(_.filterNot(known)).distinct.filterNot(registry.contains),Nil,s"$name: the tables beside those of f906b4eb2 and the registry that a read of a form adds")
      // The erasure's own: a read of the queue where the step erases, and no transaction of it anywhere else.
      val (read,asking)=erasing.partition(sent => !sent.exists(_.contains("pg_advisory_xact_lock(hashtextextended")))
      assertEquals(read.size,if(name=="deletePurged" || name=="retire") 1 else 0,s"$name: the reads of the queue")
      read.foreach(sent => assertEquals(StartLocks.named(sent),Nil,s"$name: the read of the queue"))
      asking.foreach { sent =>
        assertEquals(StartLocks.named(sent),List("ch_embedding_spaces"),s"$name: an erasing unit")
        val asked=sent.indexWhere(_.contains("pg_advisory_xact_lock(hashtextextended"))
        assertEquals(sent.take(asked).filter(_.contains("ch_")),Nil,s"$name: an erasing unit names no relation before it has asked for its owner's lock")
        assertEquals(sent.drop(asked+1).filter(_.contains("ch_")).map(_.contains("ch_embedding_spaces")).take(1),List(true),s"$name: the unit's first relation after the lock is the registry of the spaces")
      }
      // The marking's own: in tune, which has rows to mark here (`worked` revises a session that it published), and
      // in no other step.
      assertEquals(marking.nonEmpty,name=="tune",s"$name: the markings of superseded revisions")
      marking.foreach(sent => assertEquals(StartLocks.named(sent),marked,s"$name: a marking"))
      name -> asking.size
    }
    // A space of the form piece queues nothing, and no unit runs. On one of the form text the purge's keys meet
    // the first erasure of the pass, and those of the removed staged generation and of the retirements its second.
    assertEquals(units.map((name,count) => name -> (count>0)),steps.map((name,_,_) => name -> (form==SpaceForm.Text && (name=="deletePurged" || name=="retire"))))
    // What tune's markings marked: the first revision's row of the session that `worked` revised and published again.
    assertEquals(superseded,1L)
    // Which row that is, and that no mark of the archive breaks the invariant.
    assertEquals((supersededRows(db),brokenMarks(db)),(List(revised -> 1),0L))
  }}

  test("FR.R6: the marking of superseded revisions by the worker's retirement, on a space of the form piece, is a transaction of its own that names ch_revision_info, ch_generations and ch_sources in the order in which a start locks them, and no other table that a start locks; it marks the row below the published revision") { recorded { (f,transactions) =>
    val session=f.first("a",steady(6)); drain(f.worker)
    f.revise("a",session,steady(7))
    transactions.taken()
    drain(f.worker)
    val marking=transactions.taken().filter(_.exists(_.contains(marks)))
    assert(marking.nonEmpty,"the retirement sent no marking")
    marking.foreach { sent =>
      assertEquals(StartLocks.named(sent),marked,sent.mkString("; "))
      // The transaction's own: no other statement of it names a relation of the archive.
      assertEquals(sent.filterNot(_.contains(marks)).filter(_.contains("ch_")),Nil)
    }
    assertEquals(f.db.transaction(c => Sql.rows(c,"SELECT revision FROM ch_revision_info WHERE session_id=? AND superseded ORDER BY revision",session)(_.getInt(1))),List(1))
    // The marked rows of the whole archive, and that none of them breaks the invariant.
    assertEquals((supersededRows(f.db),brokenMarks(f.db)),(List(session -> 1),0L))
  }}

  // ---- The owner's mass retry (unit MR, MR.R17; the specification's amendments A3.7 and A4.6) ----
  // Its plan and its apply are transactions that no release before had. Each first names the tables in the order of
  // the transactions that it is made of: the browser credential's reads, as the rebuild's plan and apply make them
  // in their unit; then, for the apply, the receipt; then the tables of the plan and of the apply of Retry failed,
  // in their order; and last, for an apply that renews a job, the cohort's two tables, the request's before the
  // members', after the jobs. (A rebuild's apply writes both after the jobs too, but first names the requests'
  // table before them, by its read of an earlier request under the id; no start locks that table.) Neither names a
  // generation, a chunk, a search row or a revision.
  // Each case records the admitted operation, by a browser session through `Auth`, with the imperative accounts
  // off and with them on, beside today's Retry failed and rebuild by the same recording.
  private val relation="\\b(?:ch|ponygirls)_[a-z0-9_]+".r
  private val temporary=Set("ch_retry_failed_selection",MassRetry.selection,"ch_rebuild_heads")
  /** Every table of the archive and of the account library that `statements` name, in the order in which they name
    * them first; a transaction's temporary tables are none of them. */
  private def relations(statements: List[String]): List[String] = statements.flatMap(relation.findAllIn(_)).distinct.filterNot(temporary)
  /** What the re-check of a browser's credential reads in a unit (Credentials.current): the directory of the
    * imperative accounts, whichever way the switch is; the session's row; the fingerprint of the declared user, of
    * the shared account library's own table, which no start locks at every start; and the user's projection row. */
  private val credentialTables=List("ponygirls_imperative_users","ponygirls_account_sessions","ponygirls_account_users","ch_users")
  private val planTables=List("ch_owner_targets","ch_index_profiles","ch_embedding_spaces",preferences,"ch_jobs","ch_sources")
  private val applyTables=List("ch_owner_targets","ch_index_profiles","ch_embedding_spaces",preferences,"ch_sources","ch_jobs")
  private val cohortTables=List("ch_reindex_requests","ch_reindex_members")
  private val neverNamed=Set("ch_generations","ch_chunks","ch_search_chunks","ch_revisions")
  /** A store on a pool that records, with an `Auth` of its process under the declaration that `declared` makes of
    * the fixture's, started where it is another one, and a browser session of the owner `a`. */
  private def admitted(declared: Config => Config)(run: (PostgresStore,Auth,Identity,RecordedTransactions) => Unit): Unit = PostgresAdapter.database(Fixtures.config()) { base =>
    // The fixture takes the accounts back for a case that asked its store for them.
    base.accounts
    val transactions=new RecordedTransactions
    Using.resource(Database.withFactory(base.config,base.catalog,transactions)) { db =>
      val store=new PostgresStore(base.config,base.catalog,db)
      try {
        val config=declared(base.config)
        if(config!=base.config) store.lifecycle.start(store.declaration(config),_ => ())
        val auth=store.auth(config)
        run(store,auth,AccountFixtures.session(auth,"a")._2,transactions)
      } finally store.close()
    }
  }
  /** A failed job of a new source of `a` of each treatment of a mass retry. */
  private def failures(store: PostgresStore): Unit = List(UnmatchedDecision.code,"model-http").foreach { code =>
    val job=store.archive.ingest("a",Fixtures.snapshot()).jobId
    store.plant(job)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(code)))
  }
  /** The one transaction that `work` commits and that names `table`, as its statements. */
  private def unit(transactions: RecordedTransactions,table: String)(work: => Any): List[String] = {
    transactions.taken(); work
    transactions.taken().filter(_.exists(_.contains(table))) match {
      case List(sent) => sent
      case other => fail(s"one transaction that names $table was to be recorded: $other")
    }
  }
  private val modes=List[(String,Config => Config)]("with the imperative accounts off" -> identity,"with the imperative accounts on" -> AccountFixtures.switchedOn)

  for((mode,declared) <- modes)
  test(s"MR.R17 (A3.7, A4.6): the admitted apply of a mass retry, $mode, first names the tables in this order: the directory of the imperative accounts, the sessions, the declared users' fingerprints and the users, for the browser's credential, as a rebuild's apply does; the receipts; the owners' targets, the registry of the profiles and of the spaces, the indexing preferences, the sources and the jobs, the order of the apply of Retry failed; then the cohort's requests and its members; an apply that renews no job names neither of the cohort's; none names a generation, a chunk, a search row or a revision") { admitted(declared) { (store,auth,a,transactions) =>
    def applied(operation: Operation): List[String] = relations(unit(transactions,"ch_mutations") {
      auth.mutate(a,ClientEnvelope(UUID.randomUUID(),operation)) match { case Result.Error(failure) => fail(s"the apply was refused: $failure"); case _ => () }
    })
    // Today's two, by the same recording.
    failures(store)
    val retryPlan=auth.previewRetryFailed(a)
    val retry=applied(Operation.ApplyRetryFailed(retryPlan.targetProfile,retryPlan.selectionHash,true))
    failures(store)
    val plan=auth.previewMassRetry(a)
    assertEquals((plan.counts.renewed,plan.counts.requeued),(1L,1L))
    val mass=applied(Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,true))
    // A mass retry that renews nothing: one failed job, of the other treatment.
    val plain=store.archive.ingest("a",Fixtures.snapshot()).jobId
    store.plant(plain)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some("model-http")))
    val plainPlan=auth.previewMassRetry(a)
    assertEquals((plainPlan.counts.renewed,plainPlan.counts.requeued),(0L,1L))
    val requeueing=applied(Operation.ApplyMassRetry(plainPlan.targetProfile,plainPlan.selectionHash,true))
    val rebuildPlan=auth.previewOwnerReindex(a)
    val rebuild=applied(Operation.ApplyOwnerReindex(rebuildPlan.targetProfile,rebuildPlan.selectionHash,true))
    assertEquals(mass,credentialTables++List("ch_mutations")++applyTables++cohortTables)
    assertEquals(requeueing,credentialTables++List("ch_mutations")++applyTables)
    assertEquals((mass.takeWhile(_!="ch_mutations"),mass.dropWhile(_!="ch_owner_targets").filterNot(cohortTables.contains)),(rebuild.takeWhile(_!="ch_mutations"),retry.dropWhile(_!="ch_owner_targets")),
      s"the credential's tables as the rebuild's apply names them, and from the owners' targets on the tables of the apply of Retry failed: rebuild ${rebuild.mkString(" ")}; Retry failed ${retry.mkString(" ")}")
    // No two tables that a start locks stand in the mass retry's order as they stand in neither of today's two.
    val locked=mass.filter(StartLocks.tables.contains)
    val added=for(first <- locked.indices.toList; second <- first+1 until locked.size
      if !List(retry,rebuild).exists(order => order.contains(locked(first)) && order.indexOf(locked(first))<order.indexOf(locked(second)))) yield locked(first) -> locked(second)
    assertEquals(added,Nil,s"a pair of tables that a start locks, in an order that neither the apply of Retry failed nor a rebuild's has: rebuild ${rebuild.mkString(" ")}; Retry failed ${retry.mkString(" ")}")
    assert(locked.contains("ch_reindex_members") && !StartLocks.tables.contains("ch_reindex_requests"),"of the cohort's two tables a start locks the members' alone")
    assertEquals((mass++requeueing).filter(neverNamed),Nil)
  }}

  for((mode,declared) <- modes)
  test(s"MR.R17 (A3.7, A4.6): the plan of a mass retry, $mode, first names the tables in this order: the directory of the imperative accounts, the sessions, the declared users' fingerprints and the users, for the browser's credential, as a rebuild's plan does; then the owners' targets, the registry of the profiles and of the spaces, the indexing preferences, the jobs and the sources, the order of the plan of Retry failed; it names no generation, chunk, search row or revision, and neither of the cohort's tables") { admitted(declared) { (store,auth,a,transactions) =>
    failures(store)
    val retry=relations(unit(transactions,"ch_jobs")(auth.previewRetryFailed(a)))
    val rebuild=relations(unit(transactions,"ch_sources")(auth.previewOwnerReindex(a)))
    val mass=relations(unit(transactions,"ch_jobs")(auth.previewMassRetry(a)))
    assertEquals(mass,credentialTables++planTables)
    assertEquals((mass.take(credentialTables.size),mass.drop(credentialTables.size-1)),(rebuild.take(credentialTables.size),retry),
      s"the credential's tables as the rebuild's plan names them, and from the users on the tables of the plan of Retry failed: rebuild ${rebuild.mkString(" ")}; Retry failed ${retry.mkString(" ")}")
    assertEquals(mass.filter(neverNamed++cohortTables),Nil)
  }}

  test("MR.R17: the admitted apply of a mass retry that stands before its receipt, with its jobs, its request and its members written, and a start of another process beside it both commit: the start waits for the jobs, its first table, which the apply holds, and holds nothing that the apply still asks for") { admitted(identity) { (store,auth,a,transactions) =>
    failures(store)
    val plan=auth.previewMassRetry(a)
    val request=ClientEnvelope(UUID.randomUUID(),Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,true))
    def waiting: Int = store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock'")(_.getInt(1)).get)
    val hold=transactions.hold("INSERT INTO ch_mutations")
    try {
      val applying=UploadHooks.started("mass-retry-apply")(auth.mutate(a,request))._2
      assert(UploadHooks.await(hold.standing || applying.isDone) && !applying.isDone,"the apply did not come to its receipt")
      // The start of a second process of the same configuration, on a pool of its own.
      val start=UploadHooks.started("mass-retry-start")(Fixtures.initialize(store.config))._2
      assert(UploadHooks.await(waiting>0 || start.isDone) && !start.isDone,"the start did not come to wait for a table that the apply holds")
      hold.release()
      assertEquals(UploadHooks.outcome(applying),Result.MassRetried(MassRetryResult(request.requestId,plan.targetProfile,plan.counts)))
      UploadHooks.outcome(start)
    } finally hold.release()
    assertEquals((auth.receipt(a,request.requestId),auth.reindexStatus(a,request.requestId).total),(Result.MassRetried(MassRetryResult(request.requestId,plan.targetProfile,plan.counts)),1L))
  }}
}

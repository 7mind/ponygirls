package ponygirls.retrieval.postgres

import java.sql.{Connection,DriverManager,SQLException}
import java.util.concurrent.atomic.AtomicBoolean
import java.nio.file.{Files,Path}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.provenance
import java.nio.file.{FileVisitResult,NoSuchFileException,SimpleFileVisitor}
import java.nio.file.attribute.BasicFileAttributes
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Reporting main, on a fresh isolated database for each cell. The fixture owner creates the dedicated
  * non-superuser role, database, empty schema and extension; it alone starts/stops the durable server.
  * plant ROWS GROUP; then cancel, restart the server, measure. For the no-graph control start a different
  * fresh database with plant-no-graph ROWS GROUP and measure directly. Neither path drops an index.
  * `plan` rehearses up to verification; `update-plan` executes the link UPDATE, with optional post-intern
  * statistics. Both roll back. Only `bounded` runs the real conversion under its deadlines through commit.
  * Each matrix cell can target a different owned database with `at URL ROLE` and the fixture role prefix. */
object DirectAnnUpgradeMeasurement {
  import Jdbc.*
  private val defaultRole="ov1_measure"
  private case class Cell(url: String,role: String) {
    def open(): Connection=DriverManager.getConnection(url,role,"")
  }
  private val dims=768
  private val binding=RetrievalProfile(EmbeddingSpace("upgrade-measurement","immutable",dims,false,"","","cosine"),"fixture")
  private val namespace="measured"; private val ns=key(namespace)
  private val table="pony_retrieval_chunks"; private val graph=s"pony_retrieval_hnsw_d$dims"
  private def checkCell(c: Connection,role: String): Unit = {
    require(one(c,"""SELECT current_user=? AND current_schema()=current_user AND current_database()=?
      AND current_setting('fsync')='on' AND current_setting('synchronous_commit')='on' AND current_setting('full_page_writes')='on'
      AND NOT (SELECT rolsuper FROM pg_roles WHERE rolname=current_user)""",role,role)(_.getBoolean(1)).get)
  }
  private def plant(c: Connection,n: Int,group: Int,chunkGraph: Boolean): Unit = {
    require(n>0 && n<=100000 && group>0 && group<=n/2)
    require(one(c,"SELECT to_regclass('pony_retrieval_migrations') IS NULL")(_.getBoolean(1)).get)
    val before=Schema.migrations.takeWhile(_._2!=ManifestSchema.annDdl); Schema.migrate(c,before :+ Schema.migrations.find(_._2==ManifestSchema.annDdl).get)
    val idx=new PostgresRetrieval(namespace,Some(binding),CandidatePolicy.candidatesPerLeg,SemanticScan.Exact); idx.bindRule(c)
    if(chunkGraph) LegacyCutoverCorpus.registerProfile(c,ns,binding)
    else exec(c,"INSERT INTO pony_retrieval_profiles(namespace,id,space,descriptor,policy) VALUES(?,?,?,?,?)",
      ns,binding.id,binding.space.id,binding.space.json.noSpaces,bytes(binding.policy))
    val repeated=(n/2/group)*group; val distinct=n-repeated+repeated/group
    val sources=(n+99)/100
    exec(c,s"""INSERT INTO pony_retrieval_sources(namespace,id,version,input_digest,target_profile,epoch,head_generation,published)
      SELECT ?,i::text,'v','fixture',?,1,'h'||i,'g'||i FROM generate_series(0,$sources-1) i""",ns,binding.id)
    exec(c,"""INSERT INTO pony_retrieval_generations(namespace,id,source_id,version,profile,space,policy)
      SELECT namespace,published,id,version,target_profile,?,? FROM pony_retrieval_sources""",binding.space.id,bytes(binding.policy))
    val chunk=InputChunk("ordinal","synthetic",provenance)
    // Each group gets a full-width float32 vector; the other rows get independent component patterns.
    for(start <- 0 until n by 250) {
      val stop=(start+250).min(n)
      exec(c,s"""INSERT INTO $table(namespace,generation,source_id,id,chunk_id,ordinal,body,provenance,${LexicalColumns.columns},embedding,profile)
        SELECT ?, 'g'||(i/100),(i/100)::text,i::text,(i%100)::text,i%100,?,?,
          (SELECT build FROM pony_retrieval_lex_rules WHERE namespace=?),?,?,?,?,?,?,?,?,
          ARRAY(SELECT sin((k::bigint*$dims+d)*0.000123+k%19)*cos((d+1)*(1+k%127)*0.00017) FROM generate_series(1,$dims) d)::vector,?
        FROM (SELECT i,CASE WHEN i<$repeated THEN i/$group ELSE i END AS k FROM generate_series($start,$stop-1) i) input""",
        (List[Value](ns,bytes(chunk.text),ManifestEncoding.provenance(provenance),ns)++LexicalColumns.values(chunk):+binding.id)*)
      c.commit()
    }
    exec(c,s"ANALYZE $table"); c.commit(); println(s"plant chunks=$n group=$group groups=${repeated/group} singleton=${n-repeated} distinct=$distinct sources=$sources dimensions=$dims jobs=0 chunkGraph=$chunkGraph")
  }
  private def held(c: Connection): String=one(c,s"""SELECT (SELECT max(version) FROM pony_retrieval_migrations),
    (SELECT count(*) FROM $table),(SELECT count(*) FROM ${ManifestAnn.Entries}),
    EXISTS(SELECT FROM pg_attribute WHERE attrelid='$table'::regclass AND attname='ann_entry_id'),coalesce(pg_relation_size(to_regclass('$graph')),0),
    pg_total_relation_size('$table'),pg_current_wal_insert_lsn()::text""")(r => (1 to 7).map(r.getString).mkString("/")).get
  private def load=Files.readString(Path.of("/proc/loadavg")).takeWhile(_!=' ')
  private def observe(c: Connection,cell: Cell,cancel: Boolean,temp: Path,bounded: Boolean)(body: (() => Long) => Unit): Unit = Using.resource(cell.open()) { observer =>
    val pid=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get; c.commit()
    val startLSN=one(observer,"SELECT pg_current_wal_insert_lsn()::text")(_.getString(1)).get
    val run=if(bounded) "upgrade" else "diagnostic"
    println(s"$run pid=$pid load-start=$load statement-timeout=${one(c,"SHOW statement_timeout")(_.getString(1)).get} db=${cell.role}")
    c.commit()
    println("before ledger/chunks/entries/link/graph-bytes/chunks-total/lsn="+held(observer))
    println(rows(c,"SELECT name,setting,unit FROM pg_settings WHERE name IN ('fsync','synchronous_commit','full_page_writes','statement_timeout','lock_timeout','idle_in_transaction_session_timeout','transaction_timeout','work_mem','maintenance_work_mem','shared_buffers','max_parallel_workers_per_gather','wal_compression') ORDER BY name")(
      r => s"${r.getString(1)}=${r.getString(2)}${Option(r.getString(3)).getOrElse("")}").mkString(" "))
    c.commit()
    val done=new AtomicBoolean(false); val began=System.nanoTime(); def ms=(System.nanoTime()-began)/1000000
    val watch=new java.util.concurrent.FutureTask[Unit](() => {
      var previous=""; var peak=0L; var sent=false
      while(!done.get()) {
        val q=one(observer,"SELECT trim(query),coalesce(wait_event_type||':'||wait_event,'') FROM pg_stat_activity WHERE pid=?",pid)(r => r.getString(1) -> r.getString(2)).get
        val locks=rows(observer,s"""SELECT relation::regclass::text,mode,granted FROM pg_locks WHERE pid=?
          AND relation IN ('$table'::regclass,'${ManifestAnn.Entries}'::regclass) ORDER BY 1,2""",pid)(r => s"${r.getString(1)}:${r.getString(2)}:${r.getBoolean(3)}")
        val phase=q._1.take(75).replaceAll("\\s+"," ")+" "+q._2+" "+locks.mkString(",")
        if(phase!=previous) { println(s"phase-at-ms=$ms $phase"); previous=phase }
        if(Files.exists(temp)) {
          var size=0L
          Files.walkFileTree(temp,new SimpleFileVisitor[Path] {
            override def visitFile(file: Path,attrs: BasicFileAttributes): FileVisitResult = { size+=attrs.size(); FileVisitResult.CONTINUE }
            override def visitFileFailed(file: Path,error: java.io.IOException): FileVisitResult = error match {
              case _: NoSuchFileException => FileVisitResult.CONTINUE // a sorter removed this file during the sample
              case _ => throw error
            }
          })
          peak=peak.max(size)
        }
        if(cancel && !sent && q._1.trim.startsWith("DO $$ DECLARE") && locks.exists(_.contains("AccessExclusiveLock:true"))) {
          sent=one(observer,"SELECT pg_cancel_backend(?)",pid)(_.getBoolean(1)).get; println(s"cancel-at-ms=$ms sent=$sent")
        }
        Thread.sleep(25)
      }; println(s"sampled-peak-temp-bytes=$peak")
    })
    val thread=new Thread(watch,"direct-upgrade-observer"); thread.setDaemon(true); thread.start()
    try {
      body(() => ms)
    } catch { case e: SQLException => println(s"refusal=${e.getSQLState} at-ms=$ms"); c.rollback(); println(s"rollback-ms=$ms") }
    finally { done.set(true); watch.get(10,java.util.concurrent.TimeUnit.SECONDS) }
    println(s"upgrade load-end=$load")
    println("after ledger/chunks/entries/link/graph-bytes/chunks-total/lsn="+held(observer))
    println("wal-bytes="+one(observer,"SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)",startLSN)(_.getLong(1)).get)
  }
  private def measure(c: Connection,cell: Cell,cancel: Boolean,temp: Path): Unit = observe(c,cell,cancel,temp,bounded=true) { ms =>
    DirectAnnMigration(c); println(s"entrance-return-ms=${ms()}"); c.commit(); println(s"committed-ms=${ms()}")
  }
  private[postgres] def conversionStatements: List[String] =
    org.postgresql.core.Parser.parseJdbcSql(DirectAnnMigration.step._2,true,false,true,false,true).asScala.toList.map(_.nativeSql)

  private[postgres] def verificationIndex(statements: List[String]): Int = {
    val next=statements.indexWhere(_.trim.startsWith(s"ALTER TABLE $table ALTER COLUMN ${ManifestAnn.EntryId} SET NOT NULL"))
    require(next>0)
    next-1
  }

  private def plan(c: Connection): Unit = {
    val statements=conversionStatements
    val verifyAt=verificationIndex(statements)
    val verification=statements(verifyAt)
    val expression="(?s).*?\\bIF (EXISTS \\(.*\\)) THEN.*".r
    val expression(exists)=verification
    exec(c,"SET statement_timeout = 0")
    println(s"plan load-start=$load statement-timeout=${one(c,"SHOW statement_timeout")(_.getString(1)).get}")
    try {
      statements.take(verifyAt).foreach(sql => Using.resource(c.createStatement())(_.execute(sql)))
      println(rows(c,s"EXPLAIN (ANALYZE, BUFFERS) SELECT $exists")(_.getString(1)).mkString("\n"))
    } finally { c.rollback(); println(s"plan rollback load-end=$load") }
  }

  private val inputs=List(table,"pony_retrieval_generations",ManifestAnn.Entries)
  private def statistics(c: Connection,label: String): Unit = {
    println(s"statistics $label ${rows(c,"""SELECT c.relname,c.reltuples,c.relpages,c.relallvisible,
      coalesce(s.n_live_tup,0),coalesce(s.n_mod_since_analyze,0),coalesce(s.analyze_count,0),coalesce(s.autoanalyze_count,0),
      s.last_analyze,s.last_autoanalyze,s.last_vacuum,s.last_autovacuum FROM pg_class c
      LEFT JOIN pg_stat_all_tables s ON s.relid=c.oid WHERE c.relnamespace=current_schema()::regnamespace
      AND (c.relname IN ('pony_retrieval_chunks','pony_retrieval_generations','pony_retrieval_mf_ann_entries')
        OR c.oid IN (SELECT indexrelid FROM pg_index WHERE indrelid IN ('pony_retrieval_chunks'::regclass,
          'pony_retrieval_generations'::regclass,'pony_retrieval_mf_ann_entries'::regclass))) ORDER BY c.relname""")(
        r => (1 to 12).map(r.getString).mkString("/")).mkString(" ")}")
    println(s"column statistics $label ${rows(c,"""SELECT tablename,attname,null_frac,avg_width,n_distinct,
      most_common_freqs::text FROM pg_stats WHERE schemaname=current_schema()
      AND tablename IN ('pony_retrieval_chunks','pony_retrieval_generations','pony_retrieval_mf_ann_entries')
      AND attname IN ('namespace','id','generation','profile','space','digest','embedding','lex_build','ann_entry_id')
      ORDER BY tablename,attname""")(r => (1 to 6).map(r.getString).mkString("/")).mkString(" ")}")
  }
  private def updatePlan(c: Connection,cell: Cell,temp: Path,analyze: List[String]): Unit = {
    val statements=conversionStatements
    val sql=DirectAnnMigration.linkUpdate
    val at=statements.indexWhere(_.contains(sql))
    require(at>0)
    require(one(c,"SHOW statement_timeout")(_.getString(1)).contains("30s"))
    exec(c,"SET statement_timeout='12min'"); c.commit()
    observe(c,cell,cancel=false,temp,bounded=false) { ms =>
      try {
        println(s"rollback-only UPDATE diagnostic analyze=${analyze.mkString(",")}")
        statistics(c,"as cloned")
        exec(c,"SELECT pg_advisory_xact_lock(71393722)")
        statements.take(at).foreach(query => exec(c,query))
        // These matched plants have no old lexical rows: the original link block does not alter its CHECK.
        require(one(c,s"SELECT NOT EXISTS(SELECT FROM $table WHERE lex_build IS NULL)")(_.getBoolean(1)).contains(true))
        statistics(c,"after intern")
        analyze.foreach { t => val began=ms(); exec(c,s"ANALYZE $t"); println(s"analyzed $t in ${ms()-began} ms") }
        if(analyze.nonEmpty) statistics(c,"after analyze")
        val began=ms()
        println(rows(c,"EXPLAIN (VERBOSE, SETTINGS) "+sql)(_.getString(1)).mkString("\n"))
        println(rows(c,"EXPLAIN (ANALYZE, BUFFERS, WAL, SETTINGS) "+sql)(_.getString(1)).mkString("\n"))
        println(s"executed UPDATE diagnostic ms=${ms()-began}")
      } finally { c.rollback(); println(s"diagnostic rollback-ms=${ms()}") }
    }
  }

  // The actual build at this scale exposes progress. Never count a cancellation of a later statement;
  // the durable runner also checks this backend's error/statement pair in the PostgreSQL log.
  private[postgres] def interruptIndex(c: Connection,watcher: Connection): Unit = {
    val graphState=s"""SELECT i.indexrelid,pg_get_indexdef(i.indexrelid),i.indisvalid,i.indisready,i.indislive
      FROM pg_index i WHERE i.indrelid='$table'::regclass ORDER BY 1"""
    def fingerprint(relation: String,fields: String)=one(c,s"""SELECT count(*),encode(sha256(convert_to(
      coalesce(string_agg(row_digest,'' ORDER BY namespace,id),''),'UTF8')),'hex') FROM (
        SELECT namespace,id,encode(sha256(convert_to($fields,'UTF8')),'hex') AS row_digest FROM $relation t
      ) input""")(r => r.getLong(1) -> r.getString(2)).get
    def snapshot() = {
      val chunks=fingerprint(table,"(to_jsonb(t)-'embedding')::text || encode(vector_send(embedding),'hex')")
      val pins=fingerprint("pony_retrieval_sources","to_jsonb(t)::text")
      val versions=rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(r => r.getInt(1) -> r.getString(2))
      val indexes=rows(c,graphState)(r => (1 to 5).map(r.getString).toList)
      val check=rows(c,s"""SELECT oid,pg_get_constraintdef(oid),conenforced,convalidated FROM pg_constraint
        WHERE conrelid='$table'::regclass ORDER BY oid""")(r => (1 to 4).map(r.getString).toList)
      (chunks,pins,versions,indexes,check,one(c,s"SELECT count(*) FROM ${ManifestAnn.Entries}")(_.getLong(1)).get)
    }
    require(one(c,"SHOW statement_timeout")(_.getString(1)).contains("30s"))
    val pid=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
    val prior=snapshot(); require(prior._1._1>0 && prior._4.exists(_(1).contains(graph))); c.commit()
    val reverse=conversionStatements.map(_.trim).find(_.startsWith("CREATE INDEX pony_retrieval_direct_ann_refs")).get
    val finished=new AtomicBoolean(false)
    val watch=new java.util.concurrent.FutureTask[Option[(String,Long,Long,Boolean)]](() => {
      def poll()=one(watcher,s"""SELECT p.phase,p.blocks_done,p.tuples_done,pg_cancel_backend(p.pid)
        FROM pg_stat_progress_create_index p JOIN pg_stat_activity a ON a.pid=p.pid
        WHERE p.pid=? AND p.relid='$table'::regclass AND a.state='active'
          AND regexp_replace(a.query,'(^[[:space:]]+|[[:space:]]+$$)','','g')=?
          AND (p.blocks_done>0 OR p.tuples_done>0)""",pid,reverse)(r => (r.getString(1),r.getLong(2),r.getLong(3),r.getBoolean(4)))
      var observed=poll()
      while(observed.isEmpty && !finished.get()) { Thread.sleep(1); observed=poll() }
      observed
    })
    val thread=new Thread(watch,"direct-reverse-index-progress"); thread.setDaemon(true); thread.start()
    println(s"interrupt-index pid=$pid load-start=$load")
    var failure: Option[String]=None
    try DirectAnnMigration(c)
    catch { case e: SQLException => failure=Some(e.getSQLState) }
    finally { finished.set(true); c.rollback() }
    val (phase,blocks,tuples,sent)=watch.get(10,java.util.concurrent.TimeUnit.SECONDS).getOrElse(
      throw new IllegalStateException("reverse-index build progress not observed"))
    println(s"interrupt-index pid=$pid phase=$phase blocks=$blocks tuples=$tuples sent=$sent state=$failure")
    require(sent && failure.contains("57014"))
    require(snapshot()==prior,"index interruption changed the predecessor")
    c.rollback()
    println(s"interrupt-index predecessor unchanged load-end=$load")
  }

  def main(args: Array[String]): Unit = {
    val (cell,ops)=args.toList match {
      case "at"::url::role::rest =>
        require(role.matches(s"${defaultRole}_[a-z0-9]+") && url.matches(s"jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/$role"))
        Cell(url,role) -> rest
      case rest => Cell(PostgresBackend.url,defaultRole) -> rest
    }
    Using.resource(cell.open()) { c =>
      c.setAutoCommit(false); checkCell(c,cell.role); c.commit()
      ops match {
        case op::n::g::Nil if Set("plant","plant-no-graph")(op) => plant(c,n.toInt,g.toInt,op=="plant")
        case "plan"::n::g::Nil =>
          plant(c,n.toInt,g.toInt,chunkGraph=false); plan(c)
        case "bounded"::op::n::g::dir::Nil if Set("plant","plant-no-graph")(op) =>
          require(one(c,"SHOW statement_timeout")(_.getString(1)).contains("30s"))
          plant(c,n.toInt,g.toInt,op=="plant"); measure(c,cell,cancel=false,Path.of(dir))
        case "update-plan"::stats::dir::Nil =>
          val analyze=stats match {
            case "as-planted" => Nil
            case "fresh" => inputs
            case "entries-only" => List(ManifestAnn.Entries)
            case _ => throw new IllegalArgumentException("expected as-planted, fresh, or entries-only")
          }
          updatePlan(c,cell,Path.of(dir),analyze)
        case "interrupt-index"::dir::Nil =>
          Using.resource(cell.open())(watcher => interruptIndex(c,watcher))
          measure(c,cell,cancel=false,Path.of(dir))
          require(one(c,"SELECT digest FROM pony_retrieval_migrations WHERE version=?",DirectAnnMigration.step._1)(_.getString(1))
            .contains(RetrievalChecks.hash(DirectAnnMigration.step._2)),"re-entry did not commit")
          c.rollback()
        case op::dir::Nil if Set("cancel","measure")(op) => measure(c,cell,op=="cancel",Path.of(dir))
        case _ => throw new IllegalArgumentException("[at URL ROLE] plant|plant-no-graph ROWS GROUP; plan ROWS GROUP; update-plan as-planted|fresh|entries-only OWNED_PGSQL_TMP; interrupt-index OWNED_PGSQL_TMP; bounded plant|plant-no-graph ROWS GROUP OWNED_PGSQL_TMP; cancel|measure OWNED_PGSQL_TMP")
      }
    }
  }
}

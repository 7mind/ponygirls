package ponygirls.retrieval.postgres

import java.sql.{Connection,DriverManager,SQLException}
import java.util.concurrent.atomic.AtomicBoolean
import java.nio.file.{Files,Path}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.provenance
import java.nio.file.{FileVisitResult,NoSuchFileException,SimpleFileVisitor}
import java.nio.file.attribute.BasicFileAttributes
import scala.util.Using

/** Reporting main, on a fresh isolated database for each cell. The fixture owner creates the dedicated
  * non-superuser role, database, empty schema and extension; it alone starts/stops the durable server.
  * plant ROWS GROUP; then cancel, restart the server, measure. For the no-graph control start a different
  * fresh database with plant-no-graph ROWS GROUP and measure directly. Neither path drops an index. */
object DirectAnnUpgradeMeasurement {
  import Jdbc.*
  private val role="ov1_measure"
  private val dims=768
  private val binding=RetrievalProfile(EmbeddingSpace("upgrade-measurement","immutable",dims,false,"","","cosine"),"fixture")
  private val namespace="measured"; private val ns=key(namespace)
  private val table="pony_retrieval_chunks"; private val graph=s"pony_retrieval_hnsw_d$dims"
  private def open(): Connection=DriverManager.getConnection(PostgresBackend.url,role,"")
  private def cell(c: Connection): Unit = {
    require(one(c,"""SELECT current_user=? AND current_schema()=current_user AND current_database()=?
      AND current_setting('fsync')='on' AND current_setting('synchronous_commit')='on' AND current_setting('full_page_writes')='on'""",role,role)(_.getBoolean(1)).get)
  }
  private def plant(c: Connection,n: Int,group: Int,chunkGraph: Boolean): Unit = {
    require(n>0 && group>0 && group<=n/2)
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
  private def measure(c: Connection,cancel: Boolean,temp: Path): Unit = Using.resource(open()) { observer =>
    val pid=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get; c.commit()
    val startLSN=one(observer,"SELECT pg_current_wal_insert_lsn()::text")(_.getString(1)).get
    println("before ledger/chunks/entries/link/graph-bytes/chunks-total/lsn="+held(observer))
    println(rows(observer,"SELECT name,setting,unit FROM pg_settings WHERE name IN ('fsync','synchronous_commit','full_page_writes','statement_timeout','lock_timeout','idle_in_transaction_session_timeout','transaction_timeout','work_mem','maintenance_work_mem','shared_buffers','max_parallel_workers_per_gather','wal_compression') ORDER BY name")(
      r => s"${r.getString(1)}=${r.getString(2)}${Option(r.getString(3)).getOrElse("")}").mkString(" "))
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
      DirectAnnMigration(c); println(s"entrance-return-ms=$ms"); c.commit(); println(s"committed-ms=$ms")
    } catch { case e: SQLException => println(s"refusal=${e.getSQLState} at-ms=$ms"); c.rollback(); println(s"rollback-ms=$ms") }
    finally { done.set(true); watch.get(10,java.util.concurrent.TimeUnit.SECONDS) }
    println("after ledger/chunks/entries/link/graph-bytes/chunks-total/lsn="+held(observer))
    println("wal-bytes="+one(observer,"SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)",startLSN)(_.getLong(1)).get)
  }
  def main(args: Array[String]): Unit = Using.resource(open()) { c =>
    c.setAutoCommit(false); cell(c); c.commit()
    args.toList match {
      case op::n::g::Nil if Set("plant","plant-no-graph")(op) => plant(c,n.toInt,g.toInt,op=="plant")
      case op::dir::Nil if Set("cancel","measure")(op) => measure(c,op=="cancel",Path.of(dir))
      case _ => throw new IllegalArgumentException("plant|plant-no-graph ROWS GROUP or cancel|measure OWNED_PGSQL_TMP")
    }
  }
}

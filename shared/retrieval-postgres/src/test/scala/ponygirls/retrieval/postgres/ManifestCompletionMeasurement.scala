package ponygirls.retrieval.postgres

import java.nio.file.{Files,Path}
import java.sql.{Connection,SQLException}
import ponygirls.auth.IndexingPreferenceSql
import ponygirls.retrieval.*
import scala.concurrent.duration.*

/** Reporting main, not a test. One removable plant per matrix cell, on a fresh marked server. */
object ManifestCompletionMeasurement {
  import Jdbc.*
  import ManifestRankAdmissionFixture.{policy,request,service}

  private val Corpus="manifest-completion-half-hash-v1"
  private val Dims=256
  private val Heads=24506
  private val MaxKeys=32768
  private val Distractors=2048
  private val Sizes=List(20000,125000,500000)
  private val ShapeHeads=List(0,1,100,5000,Heads) // zero denotes the unrestricted, broad shape
  private val Allowance=30.seconds
  private val prefix="3d7499cd-11b1-42ba-80b9-"
  private val reader="fixture-reader"
  private val owner="fixture-owner"
  private val window=CandidatePolicy.candidatesPerLeg
  private val profile=RetrievalProfile(EmbeddingSpace(Corpus,"hashint8",Dims,false,"","","cosine"),"measurement")
  private val namespace=Corpus
  private val ns=key(namespace)
  private val query=List.fill(Dims)(1d)
  private val exact=PostgresRetrieval.manifest(namespace,Some(profile),window,Some(service -> policy))
  private val old=PostgresRetrieval.manifest(namespace,Some(profile),window,Some(service -> policy),ManifestRankScan.Approximate)
  private val budget=ManifestCompletionBudget(selectiveExactSlots=125000,exactRescueSlots=500000)
  private val candidate=PostgresRetrieval.manifest(namespace,Some(profile),window,Some(service -> policy),budget)
  private def id(i: Int): String = prefix+f"$i%012d"
  private def loadAverage: Double = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  private def ms(nanos: Long): Double = nanos/1e6

  private def ownedRoot(): Path = {
    val root=Path.of(sys.env("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT")).toRealPath()
    val url=PostgresBackend.url
    require(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/chronicle"),"use the owned local test database")
    require(Files.readString(root.resolve(".owned-test-only")).linesIterator.contains("ponygirls-owned-chronicle-postgres-test-v1 "+url))
    root
  }

  private def plant(c: Connection,slots: Int,heads: Int): Unit = {
    val included=if(heads==0) Heads else heads
    val distractors=if(heads==0) 0 else Distractors
    val keys=slots.min(MaxKeys)
    exact.initialize(c)
    exec(c,s"""CREATE TEMP TABLE subjects ON COMMIT DROP AS
      SELECT i,raw,encode(raw,'base64') AS id,md5('token'||i)::uuid::text token,md5('part'||i)::uuid::text part,
        CASE WHEN i<=$included THEN ($slots/$included)+CASE WHEN i<=$slots%$included THEN 1 ELSE 0 END ELSE 1 END n,
        CASE WHEN i<=$included THEN (i-1)*($slots/$included)+least(i-1,$slots%$included) ELSE $slots+i-$included-1 END base
      FROM generate_series(1,${included+distractors}) i
      CROSS JOIN LATERAL (SELECT convert_to('$prefix'||lpad(i::text,12,'0'),'UTF8') raw) raw""")
    exec(c,"""INSERT INTO pony_retrieval_mf_descriptions(namespace,root,source_id,epoch,policy_epoch,pair_count,audience,eligible,archived)
      SELECT ?,token,id,1,0,0,'{}',true,false FROM subjects""",ns)
    exec(c,"""INSERT INTO pony_retrieval_mf_heads SELECT ?,id,raw,1,token,?,token,ARRAY[?::text],?,?,?,n,'' FROM subjects""",
      ns,key("held"),IndexingPreferenceSql.ownerKey(owner),bytes(owner),profile.id,profile.space.id)
    exec(c,"INSERT INTO pony_retrieval_mf_parts SELECT ?,part,n,'' FROM subjects WHERE n>0",ns)
    exec(c,"""INSERT INTO pony_retrieval_mf_ranges(namespace,token,first,count,part,part_first,end_digest)
      SELECT ?,token,0,n,part,0,'' FROM subjects WHERE n>0""",ns)
    exec(c,s"""CREATE TEMP TABLE dictionary ON COMMIT DROP AS
      SELECT i,ARRAY(SELECT (CASE WHEN i>$keys THEN 1+0.125*z ELSE z END)::real
        FROM generate_series(1,$Dims) d CROSS JOIN LATERAL
        (SELECT hashint8(i::bigint*$Dims+d)/2147483648.0 AS z) z ORDER BY d)::halfvec($Dims)::vector AS v
      FROM generate_series(1,${keys+distractors}) i""")
    exec(c,s"""INSERT INTO ${ManifestAnn.Entries}(namespace,profile,space,digest,embedding)
      SELECT ?,?,?,sha256(vector_send(v)),v FROM dictionary ORDER BY i""",ns,profile.id,profile.space.id)
    exec(c,s"""CREATE TEMP TABLE addressed ON COMMIT DROP AS SELECT d.i,d.v,e.id FROM dictionary d
      JOIN ${ManifestAnn.Entries} e ON e.namespace=? AND e.profile=? AND e.space=?
        AND e.digest=sha256(vector_send(d.v)) AND vector_send(e.embedding)=vector_send(d.v)""",ns,profile.id,profile.space.id)
    exec(c,"ANALYZE subjects,addressed")
    val linked=exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(${ManifestAnnFixture.pieceColumns},${ManifestAnn.EntryId})
      SELECT ?,s.part,j,rtrim(encode(convert_to('piece-'||j,'UTF8'),'base64'),'='),''::bytea,''::bytea,d.v,''::bytea,''::bytea,
      '{}','{}','{}','{}','{}','{}','{}',d.id FROM subjects s CROSS JOIN LATERAL generate_series(0,s.n-1) j
      JOIN addressed d ON d.i=CASE WHEN s.i<=$included THEN (s.base+j)%$keys+1 ELSE $keys+s.i-$included END ORDER BY s.i,j""",ns)
    require(linked==slots+distractors,"each synthetic slot must resolve one half-rounded vector")
    for(a <- List(owner,reader)) {
      ScopeSql.setEnabled(c,ns,a,true)
      ScopeSql.setMembership(c,ns,a,"fixture-group",true)
    }
    exec(c,"SET LOCAL maintenance_work_mem='256MB'")
    exec(c,ManifestAnnIndex.createSql(Dims))
    exec(c,"ANALYZE")
    println(s"plant=$Corpus slots=$slots heads=$heads included_heads=$included distractors=$distractors distinct_admitted=$keys linked=$linked")
  }

  private enum Fault { case None, Short, Timeout }

  // Inject only at the emitted-pick/portal boundary; do not modify admitted counts or exact SQL.
  private def sample(c: Connection,label: String,handle: PostgresRetrieval,r: RankRequest,fault: Fault,plans: Boolean): Option[Ranked] = {
    val point=c.setSavepoint()
    val phases=Vector.newBuilder[String]
    val settings="ARRAY[current_setting('hnsw.max_scan_tuples'),current_setting('hnsw.scan_mem_multiplier'),"+
      "current_setting('hnsw.ef_search'),current_setting('hnsw.iterative_scan'),current_setting('statement_timeout')]::text"
    var phase=""
    var phaseStarted=0L
    var scans=0
    var observed=""
    var stageStarted=0L
    var stageNanos=0L
    var stages=0
    def completePhase(at: Long): Unit = if(phaseStarted!=0L) {
      phases+=f"$phase:${ms(at-phaseStarted)}%.1f$observed"
      phaseStarted=0L
    }
    val traced=RankCompletionTrace.connection(c,sql => {
      if(!sql.startsWith("DECLARE ") || phase!="ann") sql
      else fault match {
        case Fault.None => sql
        case Fault.Short => RankCompletionTrace.cut(sql,window/2)
        case Fault.Timeout if scans==1 => RankCompletionTrace.cut(sql,window/2)
        case Fault.Timeout => sql.replace("SELECT gate.rule_ok,page.* FROM gate",
          s"SELECT gate.rule_ok,page.*,(SELECT pg_sleep(${Allowance.toSeconds})) AS injected_pause FROM gate")
      }
    }) { sql =>
      val at=System.nanoTime()
      if(stageStarted!=0L) { stageNanos+=at-stageStarted; stageStarted=0L }
      if(sql.startsWith("SELECT 1 WHERE set_config")) { stages+=1; stageStarted=at }
      if(sql.startsWith("DECLARE ")) {
        completePhase(at)
        phase=RankCompletionTrace.phase(sql)
        if(phase=="ann") scans+=1
        observed=if(phase=="ann") one(c,s"SELECT $settings")(_.getString(1)).get else ""
        phaseStarted=System.nanoTime()
      } else if(sql.startsWith("CLOSE ")) completePhase(System.nanoTime())
    }
    try {
      if(plans) {
        exec(c,"LOAD 'auto_explain'")
        exec(c,"SET LOCAL auto_explain.log_analyze=on")
        exec(c,"SET LOCAL auto_explain.log_timing=off")
        exec(c,"SET LOCAL auto_explain.log_buffers=on")
        exec(c,"SET LOCAL auto_explain.log_parameter_max_length=0")
        exec(c,s"DO $$$$ BEGIN RAISE LOG 'completion $label $fault pid=%',pg_backend_pid(); END $$$$")
        exec(c,"SET LOCAL auto_explain.log_min_duration=0")
      }
      val before=System.nanoTime()
      val loadBefore=loadAverage
      val result=try Right(handle.rank(traced,r,Some(query))) catch {
        case e: RetrievalError => Left(s"${e.code}/${e.reason.fold("none")(_.id)}")
        case e: SQLException => Left(s"SQLSTATE ${e.getSQLState}")
      }
      val after=System.nanoTime()
      completePhase(after)
      val outcome=result.fold(identity,a => s"leg=${a.legRows} distinct=${a.total} refs=${a.refs.size}")
      println(f"$label injection=$fault plans=$plans ms=${ms(after-before)}%.1f load=$loadBefore%.1f/$loadAverage%.1f outcome=$outcome " +
        f"staged=$stages stage_ms=${ms(stageNanos)}%.1f phases=${phases.result().mkString(" ")}")
      result.toOption
    } finally { c.rollback(point); c.releaseSavepoint(point) }
  }

  private def cursorPlan(c: Connection,label: String,plan: RetrievalPlan): Unit = {
    val text=rows(c,"EXPLAIN (SETTINGS) DECLARE completion_plan NO SCROLL CURSOR FOR "+plan.sql,plan.args*)(_.getString(1)).mkString("\n")
    println(s"unforced cursor $label\n$text")
  }

  private def matrix(slots: Int,heads: Int): Unit = {
    val schema=s"completion_${slots}_$heads"
    val started=System.nanoTime()
    PostgresBackend.tx { c =>
      exec(c,s"CREATE SCHEMA $schema")
      exec(c,s"SET LOCAL search_path TO $schema,public")
      plant(c,slots,heads)
    }
    try PostgresBackend.tx { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      exec(c,s"SET LOCAL statement_timeout=${Allowance.toMillis}")
      val r=request(reader).copy(restriction=Option.when(heads>0)(RankRestriction.of((1 to heads).map(id))),deadline=ReadDeadline.Within(Allowance))
      val compiler=new RankingSql(ns,window,true,IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,_),manifest=true)
      val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(query,Dims))
      println(f"cell=$schema setup_ms=${ms(System.nanoTime()-started)}%.1f work_mem=${one(c,"SHOW work_mem")(_.getString(1)).get}")
      cursorPlan(c,s"$schema exact",ManifestRankAdmissionFixture.plan(exact,r,query))
      val point=c.setSavepoint()
      try {
        CandidateSql.configureStatements.foreach(exec(c,_))
        cursorPlan(c,s"$schema ann",old.guardedPage(compiler.approximate(r,profile,wanted)))
      } finally { c.rollback(point); c.releaseSavepoint(point) }
      val reference=sample(c,s"$schema exact",exact,r,Fault.None,plans=true)
      val approximate=sample(c,s"$schema old",old,r,Fault.None,plans=true)
      val budgeted=sample(c,s"$schema budgeted",candidate,r,Fault.None,plans=true)
      def keys(rank: Ranked): Set[(Option[String],Int)] = rank.refs.map(ref => ref.publication -> ref.ordinal).toSet
      def compare(label: String,run: Option[Ranked]): Unit = for(a <- reference; b <- run) {
        println(s"$schema $label witness recall=${(keys(a) intersect keys(b)).size}/${keys(a).size} (after grouping, synthetic only)")
      }
      compare("old",approximate)
      compare("budgeted",budgeted)
      if(slots==budget.exactRescueSlots) {
        val short=sample(c,s"$schema budgeted",candidate,r,Fault.Short,plans=true)
        val timeout=sample(c,s"$schema budgeted",candidate,r,Fault.Timeout,plans=true)
        compare("short rescue",short)
        compare("timeout rescue",timeout)
        if(short.isEmpty || timeout.isEmpty) throw new IllegalStateException(s"$schema: a rescue did not finish in the configured allowance; see phase log")
      } else if(budgeted.isEmpty) throw new IllegalStateException(s"$schema: selective exact did not finish; see phase log")
    } finally PostgresBackend.tx(c => exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

  def main(args: Array[String]): Unit = {
    val sizes=args.headOption.fold(Sizes)(s => List(s.toInt))
    val shapes=args.lift(1).fold(ShapeHeads)(s => List(s.toInt))
    require(args.length<=2 && sizes.forall(Sizes.contains) && shapes.forall(ShapeHeads.contains))
    val root=ownedRoot()
    PostgresBackend.tx { c =>
      require(one(c,"SHOW data_directory")(r => Path.of(r.getString(1)).toRealPath()).contains(root.resolve("data")))
      require(one(c,"SELECT to_regclass('pony_retrieval_migrations') IS NULL")(_.getBoolean(1)).contains(true),"use a fresh database")
      exec(c,"CREATE EXTENSION vector WITH SCHEMA public")
      println(one(c,"SELECT version()||' vector='||extversion FROM pg_extension WHERE extname='vector'")(_.getString(1)).get)
    }
    for(slots <- sizes; heads <- shapes) matrix(slots,heads)
  }
}

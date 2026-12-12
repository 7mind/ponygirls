package ponygirls.retrieval.postgres

import java.nio.file.{Files,Path}
import java.sql.Connection
import ponygirls.auth.IndexingPreferenceSql
import ponygirls.retrieval.*

/** Run via pg-one.sh on a fresh owned server. auto_explain records the executed, bound cursors
  * (including staged parameters) in server.log; a second read without plan logging supplies timings. */
object ManifestRankRestrictionMeasurement {
  import Jdbc.*
  import ManifestRankAdmissionFixture.{policy,request,service}
  private val Heads=24506
  private val FatSlots=20001
  private val Dims=16
  private val namespace="rank-restriction-v1"
  private val ns=key(namespace)
  private val prefix="3d7499cd-11b1-42ba-80b9-"
  private def id(i: Int): String = prefix+f"$i%012d"
  private val reader="fixture-reader"
  private val owner="fixture-owner"
  private val profile=RetrievalProfile(EmbeddingSpace("restriction","fixture-v1",Dims,false,"","","cosine"),"v1")
  private def adapter(scan: ManifestRankScan): PostgresRetrieval =
    PostgresRetrieval.manifest(namespace,Some(profile),CandidatePolicy.candidatesPerLeg,Some(service -> policy),scan)

  private def load(): Unit = PostgresBackend.tx { c =>
    val root=Path.of(sys.env("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT")).toRealPath()
    val url=PostgresBackend.url.takeWhile(_!='?')
    require(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/chronicle"))
    require(Files.readString(root.resolve(".owned-test-only")).linesIterator.contains("ponygirls-owned-chronicle-postgres-test-v1 "+url))
    require(one(c,"SHOW data_directory")(r => Path.of(r.getString(1)).toRealPath()).contains(root.resolve("data")))
    require(one(c,"SELECT to_regclass('pony_retrieval_migrations') IS NULL")(_.getBoolean(1)).contains(true))
    adapter(ManifestRankScan.Exact).initialize(c)
    exec(c,s"""CREATE TEMP TABLE subjects ON COMMIT DROP AS SELECT i,raw,encode(raw,'base64') AS id,
      md5('token'||i)::uuid::text token,md5('part'||i)::uuid::text part,CASE WHEN i=1 THEN $FatSlots ELSE 1 END n
      FROM generate_series(1,$Heads) i CROSS JOIN LATERAL (SELECT convert_to('$prefix'||lpad(i::text,12,'0'),'UTF8') raw) raw""")
    exec(c,"""INSERT INTO pony_retrieval_mf_descriptions(namespace,root,source_id,epoch,policy_epoch,pair_count,audience,eligible,archived)
      SELECT ?,token,id,1,0,0,'{}',true,false FROM subjects""",ns)
    exec(c,"""INSERT INTO pony_retrieval_mf_heads SELECT ?,id,raw,1,token,?,token,ARRAY[?::text],?,?,?,n,'' FROM subjects""",
      ns,key("v1"),IndexingPreferenceSql.ownerKey(owner),bytes(owner),profile.id,profile.space.id)
    exec(c,"INSERT INTO pony_retrieval_mf_parts SELECT ?,part,n,'' FROM subjects",ns)
    exec(c,"INSERT INTO pony_retrieval_mf_ranges(namespace,token,first,count,part,part_first,end_digest) SELECT ?,token,0,n,part,0,'' FROM subjects",ns)
    exec(c,s"""CREATE TEMP TABLE payload ON COMMIT DROP AS SELECT part,j,
      ARRAY(SELECT (hashint8((i::bigint*$FatSlots+j)*$Dims+d)/2147483648.0)::real FROM generate_series(1,$Dims) d ORDER BY d)::vector AS v
      FROM subjects CROSS JOIN LATERAL generate_series(0,n-1) j""")
    exec(c,s"INSERT INTO ${ManifestAnn.Entries}(namespace,profile,space,digest,embedding) SELECT ?,?,?,sha256(vector_send(v)),v FROM payload ORDER BY part,j",ns,profile.id,profile.space.id)
    require(exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(${ManifestAnnFixture.pieceColumns},${ManifestAnn.EntryId})
      SELECT ?,p.part,p.j,rtrim(encode(convert_to('piece-'||j,'UTF8'),'base64'),'='),''::bytea,''::bytea,v,''::bytea,''::bytea,
      '{}','{}','{}','{}','{}','{}','{}',e.id FROM payload p JOIN ${ManifestAnn.Entries} e ON e.namespace=? AND e.profile=? AND e.space=?
      AND e.digest=sha256(vector_send(v)) AND vector_send(e.embedding)=vector_send(v)""",ns,ns,profile.id,profile.space.id)==Heads-1+FatSlots)
    for(a <- List(owner,reader)) {
      ScopeSql.setEnabled(c,ns,a,true)
      ScopeSql.setMembership(c,ns,a,"fixture-group",true)
    }
    exec(c,ManifestAnnIndex.createSql(Dims))
    exec(c,"ANALYZE")
  }

  private def sample(label: String,scan: ManifestRankScan,r: RankRequest,plans: Boolean): Unit = PostgresBackend.tx { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    val index=adapter(scan)
    if(plans) {
      exec(c,"LOAD 'auto_explain'")
      exec(c,"SET LOCAL auto_explain.log_analyze=on")
      exec(c,"SET LOCAL auto_explain.log_timing=off")
      exec(c,"SET LOCAL auto_explain.log_buffers=on")
      exec(c,"SET LOCAL auto_explain.log_parameter_max_length=0")
      exec(c,s"DO $$$$ BEGIN RAISE LOG 'restriction $scan $label pid=%',pg_backend_pid(); END $$$$")
      exec(c,"SET LOCAL auto_explain.log_min_duration=0")
    }
    var stageStart=0L
    var stageTime=0L
    var stages=0
    var phase=""
    var start=0L
    val phases=Vector.newBuilder[String]
    val traced=RankCompletionTrace.connection(c) { sql =>
      val now=System.nanoTime()
      if(stageStart!=0L) { stageTime+=now-stageStart; stageStart=0L }
      if(sql.startsWith("SELECT 1 WHERE set_config")) { stages+=1; stageStart=now }
      if(sql.startsWith("DECLARE ")) { phase=RankCompletionTrace.phase(sql); start=now }
      if(sql.startsWith("CLOSE ")) phases+=f"$phase:${(now-start)/1e6}%.1f"
    }
    val before=System.nanoTime()
    val result=index.rank(traced,r,Some(List.fill(Dims)(1d)))
    val ms=(System.nanoTime()-before)/1e6
    println(f"$scan $label plans=$plans ms=$ms%.1f stages=$stages stage_ms=${stageTime/1e6}%.1f phases=${phases.result().mkString(",")} total=${result.total} leg=${result.legRows}")
    val n=r.restriction.fold(Heads-1+FatSlots)(ids => ids.values.size + (if(ids.values(id(1))) FatSlots-1 else 0))
    require(result.legRows.contains(n.min(index.candidatesPerLeg).toLong) && result.refs.nonEmpty)
    require(result.refs.forall(ref => r.restriction.forall(_.values.contains(ref.source))))
  }

  def main(args: Array[String]): Unit = {
    load()
    PostgresBackend.tx { c => println(one(c,"""SELECT version()||' vector='||extversion||' work_mem='||current_setting('work_mem')||
      ' statement_timeout='||current_setting('statement_timeout') FROM pg_extension WHERE extname='vector'""")(_.getString(1)).get) }
    val base=request(reader)
    for(scan <- ManifestRankScan.values; (label,ids) <- List("absent" -> None,"small" -> Some(List(id(2)))) ++
      List(1,100,5000,Heads).map(n => n.toString -> Some((1 to n).map(id))); plans <- List(true,false)) {
      sample(label,scan,base.copy(restriction=ids.map(RankRestriction.of)),plans)
    }
  }
}

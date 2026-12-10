package ponygirls.retrieval.postgres

import java.nio.file.{Files,Path}
import java.sql.Connection
import ponygirls.auth.IndexingPreferenceSql
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.field
import scala.collection.mutable

/** Synthetic, dense Float32 payload. SQL bulk-loads the same rank layout without measuring staging or seal throughput. */
object ManifestVectorIndexMeasurement {
  import Jdbc.*
  import ManifestRankAdmissionFixture.{policy,request,service}

  private val Sources=1024
  private val Slots=196
  private val Dimensions=768
  private val Below=102
  private val Above=103
  private val Narrow=6
  private val Runs=5
  private val Warmups=2
  private val BroadReader="broad"
  private val NarrowReader="narrow"
  private val profile=RetrievalProfile(EmbeddingSpace("rank-completion","synthetic",Dimensions,false,"","","cosine"),"measurement")
  private val namespace="rank-completion-measurement"
  private val ns=key(namespace)
  private val size=CandidatePolicy.candidatesPerLeg
  private val exact=PostgresRetrieval.manifest(namespace,Some(profile),size,Some(service -> policy))
  private def coordinates(piece: String): String = s"(ARRAY(SELECT ((hashint8(($piece)*$Dimensions+d)%10009)/10009.0)::real "+
    s"FROM generate_series(1,$Dimensions) d ORDER BY d))"
  private def millis(nanos: Long): Double = nanos/1e6
  private def median(xs: Seq[Double]): String = if(xs.isEmpty) "–" else f"${xs.sorted.apply(xs.size/2)}%.1f"
  private def loadAverage: String = Files.readString(Path.of("/proc/loadavg")).trim

  private def load(): Unit = {
    val start=System.nanoTime()
    PostgresBackend.tx { c =>
      require(one(c,"SELECT to_regclass('pony_retrieval_migrations') IS NULL")(_.getBoolean(1)).contains(true),
        "use a fresh owned PostgreSQL cluster")
      exact.initialize(c)
      exec(c,"CREATE TEMP TABLE measurement_ids (i int,id text,raw bytea,token text,part text) ON COMMIT DROP")
      exec(c,s"""INSERT INTO measurement_ids
        SELECT i,translate(rtrim(encode(convert_to('session-'||lpad(i::text,4,'0'),'UTF8'),'base64'),'='),'+/','-_'),
          convert_to('session-'||lpad(i::text,4,'0'),'UTF8'),gen_random_uuid()::text,gen_random_uuid()::text
        FROM generate_series(1,$Sources) i""")
      exec(c,"""INSERT INTO pony_retrieval_mf_descriptions(namespace,root,source_id,epoch,policy_epoch,pair_count,next,audience,eligible,archived)
        SELECT ?,token,id,1,0,1,1,'{}',true,false FROM measurement_ids""",ns)
      exec(c,s"""INSERT INTO pony_retrieval_mf_pairs(namespace,root,ordinal,key,value)
        SELECT ?,token,0,?,convert_to(CASE WHEN i<=$Below THEN 'below' WHEN i<=$Above THEN 'edge' ELSE 'outside' END,'UTF8')
        FROM measurement_ids""",ns,field.value)
      exec(c,s"""INSERT INTO pony_retrieval_mf_heads
        SELECT ?,id,raw,1,token,?,token,ARRAY[?::text],raw,?,?,$Slots,'' FROM measurement_ids""",
        ns,key("v1"),IndexingPreferenceSql.ownerKey("fixture-owner"),profile.id,profile.space.id)
      exec(c,s"INSERT INTO pony_retrieval_mf_parts SELECT ?,part,$Slots,'' FROM measurement_ids",ns)
      exec(c,s"INSERT INTO pony_retrieval_mf_ranges(namespace,token,first,count,part,part_first,end_digest) " +
        s"SELECT ?,token,0,$Slots,part,0,'' FROM measurement_ids",ns)
      exec(c,s"""INSERT INTO pony_retrieval_mf_pieces
        SELECT ?,part,j,rtrim(encode(convert_to('chunk-'||j,'UTF8'),'base64'),'='),''::bytea,''::bytea,
          ${coordinates(s"i::bigint*$Slots+j")}::vector,''::bytea,''::bytea,
          '{}','{}','{}','{}','{}','{}','{}'
        FROM measurement_ids CROSS JOIN generate_series(0,${Slots-1}) j ORDER BY i,j""",ns)
      exec(c,"INSERT INTO pony_retrieval_enabled_accounts SELECT ?,raw FROM measurement_ids",ns)
      for(reader <- List(BroadReader,NarrowReader)) {
        ScopeSql.setEnabled(c,ns,reader,true)
        ScopeSql.setMembership(c,ns,reader,reader,true)
        exec(c,s"INSERT INTO pony_retrieval_memberships SELECT ?,raw,? FROM measurement_ids WHERE i<=?",
          ns,bytes(reader),if(reader==BroadReader) Sources else Narrow)
      }
    }
    val loaded=System.nanoTime()
    PostgresBackend.tx { c =>
      exec(c,"SET LOCAL maintenance_work_mem='2GB'")
      exec(c,"SET LOCAL max_parallel_maintenance_workers=4")
      exec(c,ManifestVectorIndex.createSql(Dimensions))
    }
    val indexed=System.nanoTime()
    PostgresBackend.tx { c =>
      exec(c,"ANALYZE")
      val pg=one(c,"SHOW server_version")(_.getString(1)).get
      val pgvector=one(c,"SELECT extversion FROM pg_extension WHERE extname='vector'")(_.getString(1)).get
      val indexBytes=one(c,s"SELECT pg_relation_size('pony_retrieval_mf_hnsw_$Dimensions')")(_.getLong(1)).get
      println(s"PostgreSQL $pg pgvector $pgvector index_bytes=$indexBytes sources=$Sources slots=$Slots dimensions=$Dimensions pieces=${Sources*Slots} " +
        f"load_s=${millis(loaded-start)/1000}%.1f index_s=${millis(indexed-loaded)/1000}%.1f loadavg=$loadAverage")
    }
  }

  private def measure(dir: Path,retryOnly: Boolean): Unit = {
    val broad=request(BroadReader)
    val below=AttributeFilter.Equal(field,AttributeValue("below"))
    val above=AttributeFilter.Or(below,AttributeFilter.Equal(field,AttributeValue("edge")))
    def filtered(filter: AttributeFilter): RankRequest = broad.copy(scope=broad.scope.copy(filters=Vector(filter)))
    val cases=if(retryOnly) List(("filtered-forced-short",filtered(above),true))
      else List(("broad",broad,true),("narrow",request(NarrowReader),true),
        ("filtered-below",filtered(below),false),("filtered-above",filtered(above),true))
    val approx=PostgresRetrieval.manifest(namespace,Some(profile),size,Some(service -> policy),ManifestRankScan.Approximate)
    val ranking=new RankingSql(ns,size,true,IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,_),manifest=true)
    val mem="4MB"
    // In the diagnostic only, make the first real HNSW scan short at its SQL cut. Do not change the
    // admission, counted universe, retry query, retry budgets, exact rank or scoring.
    def shorten(sql: String): String = {
      val limit=s" LIMIT $size"
      val end=sql.lastIndexOf(limit)
      require(end>=0)
      sql.patch(end,s" LIMIT ${size/2}",limit.length)
    }
    for((name,r,expectAnn) <- cases) PostgresBackend.tx { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,"SELECT set_config('work_mem',?,true)",mem)
      val v=one(c,s"SELECT ${coordinates((Slots+1).toString)}::vector::text")(_.getString(1)).get
      val query=v.stripPrefix("[").stripSuffix("]").split(',').toList.map(_.toDouble)
      val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(query,Dimensions))
      def plan(label: String,p: RetrievalPlan): String = {
        val sql=exact.guardedPage(p)
        val text=rows(c,"EXPLAIN (ANALYZE, BUFFERS) "+sql.sql,sql.args*)(_.getString(1)).mkString("\n")
        Files.writeString(dir.resolve(s"$name-$label.plan"),text+"\n")
        text
      }
      def top(answer: Ranked,n: Int): Set[(String,Int,String)] = answer.refs
        .sortBy(ref => (ref.distance.get,ref.source,ref.ordinal,ref.chunkId)).take(n).map(ref => (ref.source,ref.ordinal,ref.chunkId)).toSet
      val warmed=Vector.fill(Warmups)(exact.rank(c,r,Some(query))).last
      val exact10=top(warmed,10)
      val exact100=top(warmed,100)
      def overlap(counts: Set[Int],denominator: Int,k: Int): String =
        counts.toList.sorted.mkString(",")+s"/$denominator"+(if(denominator<k) "(truncated)" else "")
      Vector.fill(Warmups)(approx.rank(c,r,Some(query)))
      val exactTimes=mutable.ArrayBuffer.empty[Double]
      val approxTimes=mutable.ArrayBuffer.empty[Double]
      val firstTimes=mutable.ArrayBuffer.empty[Double]
      val retryTimes=mutable.ArrayBuffer.empty[Double]
      var shorts=0
      var overlap10=Set.empty[Int]
      var overlap100=Set.empty[Int]
      for(_ <- 0 until Runs) {
        val startExact=System.nanoTime()
        val answer=exact.rank(c,r,Some(query))
        exactTimes+=millis(System.nanoTime()-startExact)
        require(answer==warmed)
        var cursor=Option.empty[(String,Long)]
        var passes=0
        var fetches=0
        val traced=RankCompletionTrace.connection(c,sql =>
          if(retryOnly && passes==0 && sql.startsWith("DECLARE ") && RankCompletionTrace.phase(sql)=="ann") shorten(sql) else sql
        ) { sql =>
          if(sql.startsWith("DECLARE ")) {
            cursor=Some(RankCompletionTrace.phase(sql) -> System.nanoTime())
            fetches=0
          } else if(sql.startsWith("FETCH FORWARD ")) fetches+=1
          else if(sql.startsWith("CLOSE ")) {
            cursor.foreach { (phase,started) =>
              if(phase=="ann" || (!expectAnn && phase=="exact")) {
                val elapsed=millis(System.nanoTime()-started)
                if(passes==0) {
                  firstTimes+=elapsed
                  if(phase=="ann" && fetches-1<size) shorts+=1
                } else retryTimes+=elapsed
                passes+=1
              }
            }
            cursor=None
          }
        }
        val startApprox=System.nanoTime()
        val found=approx.rank(traced,r,Some(query))
        approxTimes+=millis(System.nanoTime()-startApprox)
        require(found.legRows==answer.legRows && passes>=1)
        overlap10+=exact10.intersect(top(found,10)).size
        overlap100+=exact100.intersect(top(found,100)).size
      }
      plan("exact",ranking.rank(r,Some(profile),Some(query)))
      if(expectAnn) {
        CandidateSql.configureStatements.foreach(exec(c,_))
        val ann=ranking.approximate(r,profile,wanted)
        val firstPlan=plan("first",if(retryOnly) ann.copy(sql=shorten(ann.sql)) else ann)
        require(firstPlan.contains(s"Index Scan using pony_retrieval_mf_hnsw_$Dimensions"),s"$name did not plan an HNSW scan")
        if(retryTimes.nonEmpty) {
          exec(c,"SET LOCAL hnsw.max_scan_tuples=1000000")
          exec(c,"SET LOCAL hnsw.scan_mem_multiplier=64")
          exec(c,"SET LOCAL statement_timeout='5s'")
          plan("wider",ann)
          exec(c,"SET LOCAL statement_timeout=0")
        }
        plan("integrity",ranking.integrity(r,profile))
      }
      if(r.scope.filters.nonEmpty) plan("count",ranking.countSlots(r,profile,math.max(PostgresCandidatePolicy.exactScanChunks.toLong,size.toLong)+1L))
      println(s"$name work_mem=$mem runs=$Runs ${size}leg exact_ms=${median(exactTimes.toVector)} approx_ms=${median(approxTimes.toVector)} " +
        s"first_ms=${median(firstTimes.toVector)} short=$shorts/$Runs retry_ms=${median(retryTimes.toVector)} " +
        s"overlap10=${overlap(overlap10,exact10.size,10)} overlap100=${overlap(overlap100,exact100.size,100)} loadavg=$loadAverage")
    }
  }

  def main(args: Array[String]): Unit = args.toList match {
    case "load" :: Nil => load()
    case "measure" :: dir :: Nil => measure(Path.of(dir),false)
    case "measure-retry" :: dir :: Nil => measure(Path.of(dir),true)
    case _ => throw new IllegalArgumentException("expected load or measure[-retry] <existing run directory>, using an owned fresh cluster")
  }
}

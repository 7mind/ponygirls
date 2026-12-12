package ponygirls.retrieval.postgres

import java.lang.management.ManagementFactory
import java.nio.file.{Files,Path}
import java.sql.{Connection,DriverManager,ResultSet}
import ponygirls.auth.IndexingPreferenceSql
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.field
import scala.collection.mutable
import scala.util.Using

/** Synthetic, dense Float32 payload. SQL bulk-loads the same rank layout without measuring staging or seal throughput. */
object ManifestVectorIndexMeasurement {
  import Jdbc.*
  import ManifestAnnIndex.{expression,predicate,relation}
  import ManifestRankAdmissionFixture.{policy,request,service}

  private enum Corpus(val sources: Int,val clustered: Boolean) {
    case Random extends Corpus(1024,false)
    case Clustered extends Corpus(1024,true)
    case ClusteredMillion extends Corpus(5102,true)
    case Threshold extends Corpus(103,true)
  }
  private val Centers=2048
  private val CentersPerSession=4
  private val CenterStride=257
  private val NoiseAmplitude=0.15
  private val Slots=196
  private val Dimensions=768
  private val Below=102
  private val Above=103
  private val Narrow=6
  private val StrongPlants=10
  private val WeakPlants=100
  private val StrongFloor=0.90
  private val StrongStep=0.01
  private val WeakCeiling=0.89
  private val WeakFloor=0.75
  private val PlantSpread=37
  private val BackgroundCeiling=0.5
  private val PlantTolerance=1e-6
  private val Runs=5
  private val Warmups=2
  private val BroadReader="broad"
  private val NarrowReader="narrow"
  private val profile=RetrievalProfile(EmbeddingSpace("rank-completion","synthetic",Dimensions,false,"","","cosine"),"measurement")
  private val namespace="rank-completion-measurement"
  private val ns=key(namespace)
  private val size=CandidatePolicy.candidatesPerLeg
  private val exact=PostgresRetrieval.manifest(namespace,Some(profile),size,Some(service -> policy))
  private def coordinates(corpus: Corpus,session: String,slot: String): String = {
    val piece=s"(($session)::bigint*$Slots+($slot))"
    def component(seed: String): String = s"((hashint8(($seed)*$Dimensions+d)%10009)/10009.0)"
    val center=s"((($session)+$CenterStride*(($slot)%$CentersPerSession))%$Centers)"
    val coordinate=if(corpus.clustered) s"${component(center)}+$NoiseAmplitude*${component(s"$piece+$Centers")}"
      else component(piece)
    s"(ARRAY(SELECT ($coordinate)::real FROM generate_series(1,$Dimensions) d ORDER BY d))"
  }
  private def millis(nanos: Long): Double = nanos/1e6
  private def median(xs: Seq[Double]): String = if(xs.isEmpty) "–" else f"${xs.sorted.apply(xs.size/2)}%.1f"
  private def loadAverage: String = f"${ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage}%.2f"

  private def load(corpus: Corpus): Unit = {
    val loadStart=loadAverage
    val start=System.nanoTime()
    PostgresBackend.tx { c =>
      require(one(c,"SELECT to_regclass('pony_retrieval_migrations') IS NULL")(_.getBoolean(1)).contains(true),
        "use a fresh owned PostgreSQL cluster")
      exact.initialize(c)
      exec(c,"CREATE TEMP TABLE measurement_ids (i int,id text,raw bytea,token text,part text) ON COMMIT DROP")
      exec(c,s"""INSERT INTO measurement_ids
        SELECT i,translate(rtrim(encode(convert_to('session-'||lpad(i::text,4,'0'),'UTF8'),'base64'),'='),'+/','-_'),
          convert_to('session-'||lpad(i::text,4,'0'),'UTF8'),gen_random_uuid()::text,gen_random_uuid()::text
        FROM generate_series(1,${corpus.sources}) i""")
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
      require(exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(${ManifestAnnFixture.pieceColumns})
        SELECT ?,part,j,rtrim(encode(convert_to('chunk-'||j,'UTF8'),'base64'),'='),''::bytea,''::bytea,
          ${coordinates(corpus,"i","j")}::vector,''::bytea,''::bytea,
          '{}','{}','{}','{}','{}','{}','{}'
        FROM measurement_ids CROSS JOIN generate_series(0,${Slots-1}) j ORDER BY i,j""",ns)==corpus.sources*Slots)
      rows(c,"SELECT token,part FROM measurement_ids ORDER BY i")(r => (r.getString(1),r.getString(2))).foreach {
        (token,part) => ManifestAnnFixture.link(c,ns,token,part,0,Slots)
      }
      exec(c,"INSERT INTO pony_retrieval_enabled_accounts SELECT ?,raw FROM measurement_ids",ns)
      for(reader <- List(BroadReader,NarrowReader)) {
        ScopeSql.setEnabled(c,ns,reader,true)
        ScopeSql.setMembership(c,ns,reader,reader,true)
        exec(c,s"INSERT INTO pony_retrieval_memberships SELECT ?,raw,? FROM measurement_ids WHERE i<=?",
          ns,bytes(reader),if(reader==BroadReader) corpus.sources else Narrow)
      }
    }
    val loaded=System.nanoTime()
    val loadEnd=loadAverage
    Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c =>
      val maintenance=if(corpus==Corpus.ClusteredMillion) "6GB" else "2GB"
      exec(c,"SELECT set_config('maintenance_work_mem',?,false)",maintenance)
      exec(c,"SET max_parallel_maintenance_workers=4")
      val pg=one(c,"SHOW server_version")(_.getString(1)).get
      val pgvector=one(c,"SELECT extversion FROM pg_extension WHERE extname='vector'")(_.getString(1)).get
      val index=ManifestAnnIndex.name(Dimensions)
      println(s"PostgreSQL $pg pgvector $pgvector corpus=$corpus sources=${corpus.sources} slots=$Slots dimensions=$Dimensions pieces=${corpus.sources*Slots} " +
        f"load_s=${millis(loaded-start)/1000}%.1f loadavg=$loadStart/$loadEnd")
      def timed(label: String)(run: => Unit): Unit = {
        val before=loadAverage
        val start=System.nanoTime()
        run
        println(f"$label seconds=${millis(System.nanoTime()-start)/1000}%.3f loadavg=$before/$loadAverage")
      }
      timed(s"Concurrent build maintenance_work_mem=$maintenance max_parallel_maintenance_workers=4") {
        exec(c,ManifestAnnIndex.buildSql(Dimensions))
      }
      require(ManifestAnnIndex.state(c,Dimensions)==ManifestAnnIndex.State.Ready)
      timed(s"ANALYZE $relation") { exec(c,ManifestAnnIndex.analyzeSql) }
      val indexBytes=one(c,"SELECT pg_relation_size(to_regclass(?))",index)(_.getLong(1)).get
      println(s"index_bytes=$indexBytes")
      exec(c,"ANALYZE pony_retrieval_mf_pieces,pony_retrieval_mf_heads,pony_retrieval_mf_ranges,pony_retrieval_mf_descriptions,pony_retrieval_mf_pairs,"+
        "pony_retrieval_enabled_accounts,pony_retrieval_memberships")
    }
  }

  private def roleWorkMem(c: Connection,expected: String): String = {
    val actual=one(c,"SHOW work_mem")(_.getString(1)).get
    require(actual==expected,s"expected role work_mem=$expected, new session has $actual")
    actual
  }

  private def measure(corpus: Corpus,dir: Path,workMem: String,retryOnly: Boolean): Unit = {
    require(Files.isDirectory(dir),"the measurement run directory must already exist")
    val broad=request(BroadReader)
    val below=AttributeFilter.Equal(field,AttributeValue("below"))
    val above=AttributeFilter.Or(below,AttributeFilter.Equal(field,AttributeValue("edge")))
    def filtered(filter: AttributeFilter): RankRequest = broad.copy(scope=broad.scope.copy(filters=Vector(filter)))
    val cases=if(retryOnly) List(("filtered-forced-short",filtered(above)))
      else List(("broad",broad),("narrow",request(NarrowReader)),
        ("filtered-below",filtered(below)),("filtered-above",filtered(above)))
    val approx=PostgresRetrieval.manifest(namespace,Some(profile),size,Some(service -> policy),ManifestRankScan.Approximate)
    val ranking=new RankingSql(ns,size,true,IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,_),manifest=true)
    // In the diagnostic only, make the first real HNSW scan short at its SQL cut. Do not change the
    // admission, counted universe, retry query, retry budgets, exact rank or scoring.
    def shorten(sql: String): String = RankCompletionTrace.cut(sql,size/2)
    for((name,r) <- cases) PostgresBackend.tx { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      val mem=roleWorkMem(c,workMem)
      println(s"$corpus $name fresh session work_mem=$mem")
      val v=one(c,s"SELECT ${coordinates(corpus,"1","1")}::vector::text")(_.getString(1)).get
      val query=v.stripPrefix("[").stripSuffix("]").split(',').toList.map(_.toDouble)
      val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(query,Dimensions))
      def plan(label: String,p: RetrievalPlan,cursor: Boolean = false): String = {
        val sql=exact.guardedPage(p)
        val order=if(label=="exact" || label=="finish") " ORDER BY page.page_order,page.place" else ""
        val explain=if(cursor) "EXPLAIN (SETTINGS) DECLARE measurement_plan NO SCROLL CURSOR FOR " else "EXPLAIN (ANALYZE, BUFFERS) "
        val text=rows(c,explain+sql.sql+order,sql.args*)(_.getString(1)).mkString("\n")
        Files.writeString(dir.resolve(s"$name-$label.plan"),text+"\n")
        text
      }
      val startLoad=loadAverage
      val warmed=Vector.fill(Warmups)(exact.rank(c,r,Some(query))).last
      Vector.fill(Warmups)(approx.rank(c,r,Some(query)))
      val exactTimes=mutable.ArrayBuffer.empty[Double]
      val approxTimes=mutable.ArrayBuffer.empty[Double]
      val firstTimes=mutable.ArrayBuffer.empty[Double]
      val exactPassTimes=mutable.ArrayBuffer.empty[Double]
      val countTimes=mutable.ArrayBuffer.empty[Double]
      val integrityTimes=mutable.ArrayBuffer.empty[Double]
      val finishTimes=mutable.ArrayBuffer.empty[Double]
      val loads=mutable.ArrayBuffer(startLoad)
      val retryTimes=mutable.ArrayBuffer.empty[Double]
      val firstRows=mutable.ArrayBuffer.empty[Int]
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
              val elapsed=millis(System.nanoTime()-started)
              phase match {
                case "ann" =>
                  if(passes==0) {
                    firstTimes+=elapsed
                    firstRows+=fetches-1
                  } else retryTimes+=elapsed
                  passes+=1
                case "exact" => exactPassTimes+=elapsed
                case "count" => countTimes+=elapsed
                case "integrity" => integrityTimes+=elapsed
                case "finish" => finishTimes+=elapsed
                case _ => ()
              }
            }
            cursor=None
          }
        }
        val startApprox=System.nanoTime()
        val found=approx.rank(traced,r,Some(query))
        approxTimes+=millis(System.nanoTime()-startApprox)
        require(found.legRows==answer.legRows)
        loads+=loadAverage
      }
      plan("exact",ranking.rank(r,Some(profile),Some(query)))
      var firstEnd=if(firstRows.isEmpty) "exact-only"
        else if(retryOnly) "forced-cut"
        else if(firstRows.forall(_==size)) "full-window"
        else "short (see bound probes)"
      if(firstTimes.nonEmpty) {
        CandidateSql.configureStatements.foreach(exec(c,_))
        val ann=ranking.approximate(r,profile,wanted)
        val firstPlan=plan("first",if(retryOnly) ann.copy(sql=shorten(ann.sql)) else ann)
        val indexScan=s"Index Scan using ${ManifestAnnIndex.name(Dimensions)}"
        require(firstPlan.contains(indexScan),s"$name did not plan an HNSW scan")
        require(plan("cursor",ann,cursor=true).contains(indexScan),s"$name did not plan an HNSW cursor")
        if(!retryOnly && firstRows.exists(_<size)) {
          // pgvector exposes neither the visited-tuple count nor the stop reason in EXPLAIN. Change one
          // bound at a time outside timing; only an increase in emitted rows identifies a limiting bound.
          val guarded=exact.guardedPage(ann)
          def slots(): Int = {
            var n=0
            RankingRead.stream(c,guarded,"",r.deadline.start()) { row =>
              require(row.getBoolean("rule_ok"))
              if(row.getString("publication")!=null) n+=1
            }
            n
          }
          val baseline=slots()
          val probes=List(("tuple-bound","hnsw.max_scan_tuples","1000000"),("scan-memory","hnsw.scan_mem_multiplier","64"))
          val limiting=probes.flatMap { (label,setting,value) =>
            val point=c.setSavepoint()
            try {
              exec(c,"SELECT set_config(?,?,true)",setting,value)
              require(plan(s"bound-$label",ann,cursor=true).contains(indexScan))
              val n=slots()
              println(s"$corpus $name work_mem=$mem relaxed_$label=$n baseline=$baseline")
              Option.when(n>baseline)(label)
            } finally { c.rollback(point); c.releaseSavepoint(point) }
          }
          firstEnd=if(limiting.size==1) limiting.head else "short-undetermined"
        }
        if(retryTimes.nonEmpty) {
          exec(c,"SET LOCAL hnsw.max_scan_tuples=1000000")
          exec(c,"SET LOCAL hnsw.scan_mem_multiplier=64")
          exec(c,"SET LOCAL statement_timeout='5s'")
          plan("wider",ann)
          exec(c,"SET LOCAL statement_timeout=0")
        }
        if(finishTimes.nonEmpty) {
          val picks=rows(c,ann.sql,ann.args*)(r => RankCompletion.Pick(r.getString("publication"),r.getInt("ordinal"))).toVector
          plan("finish",ranking.completed(r,profile,wanted,picks))
        }
      }
      if(countTimes.nonEmpty) plan("count",ranking.countSlots(r,profile,math.max(PostgresCandidatePolicy.exactScanChunks.toLong,size.toLong)+1L))
      println(s"$corpus $name work_mem=$mem runs=$Runs ${size}leg exact_ms=${median(exactTimes.toVector)} approx_ms=${median(approxTimes.toVector)} " +
        s"count_ms=${median(countTimes.toVector)} first_ms=${median(firstTimes.toVector)} exact_pass_ms=${median(exactPassTimes.toVector)} " +
        s"first_end=$firstEnd first_rows=${firstRows.mkString(",")} retry_ms=${median(retryTimes.toVector)} integrity_ms=${median(integrityTimes.toVector)} finish_ms=${median(finishTimes.toVector)} " +
        s"loadavg=${loads.mkString(",")}")
    }
  }

  private case class Scored(pick: RankCompletion.Pick,distance: Double)
  private case class Plant(pick: RankCompletion.Pick,entry: Long,cosine: Double,carried: Boolean)
  private val scanSettings=List("hnsw.ef_search","hnsw.iterative_scan","hnsw.max_scan_tuples","hnsw.scan_mem_multiplier","work_mem","statement_timeout")
  private def pick(r: ResultSet): RankCompletion.Pick = RankCompletion.Pick(r.getString("publication"),r.getInt("ordinal"))
  private def entry(r: ResultSet): Long = r.getLong("entry_id")
  private def scored(r: ResultSet): Scored = Scored(pick(r),r.getDouble("distance"))

  // Mutate only this owned fixture, in the same pinned transaction as the measurements, then roll back.
  // Rotate a range in some installs; the physical slot of a neighbour is then not its logical ordinal.
  private def plant(c: Connection): Vector[Plant] = {
    val count=StrongPlants+WeakPlants
    exec(c,s"""CREATE TEMP TABLE measurement_plants ON COMMIT DROP AS
      SELECT h.source_id,h.token,r.part,(i-1)/$Above AS slot,i,
        CASE WHEN i<=$StrongPlants THEN $StrongFloor+($StrongPlants-i)*$StrongStep
          ELSE $WeakCeiling-($WeakCeiling-$WeakFloor)*(i-$StrongPlants-1)/(${WeakPlants-1}) END AS cosine
      FROM generate_series(1,$count) i
      JOIN pony_retrieval_mf_heads h ON h.namespace=? AND
        h.raw_source=convert_to('session-'||lpad((((i-1)*$PlantSpread)%$Above+1)::text,4,'0'),'UTF8')
      JOIN pony_retrieval_mf_ranges r ON r.namespace=h.namespace AND r.token=h.token""",ns)
    require(exec(c,s"""UPDATE pony_retrieval_mf_pieces p SET embedding=(ARRAY[
         s.cosine::real,sqrt(1-s.cosine*s.cosine)::real] || array_fill(0::real,ARRAY[${Dimensions-2}]))::vector
       FROM measurement_plants s WHERE p.namespace=? AND p.part=s.part AND p.slot=s.slot""",ns)==count)
    rows(c,"SELECT token,part,slot FROM measurement_plants ORDER BY i")(r => (r.getString(1),r.getString(2),r.getInt(3))).foreach {
      (token,part,slot) => ManifestAnnFixture.link(c,ns,token,part,slot,1)
    }
    val carried=rows(c,"""SELECT source_id,part,gen_random_uuid()::text AS publication
      FROM (SELECT DISTINCT source_id,part FROM measurement_plants WHERE i%2=0) s""")(r =>
      (r.getString("source_id"),r.getString("part"),r.getString("publication")))
    for((source,part,pin) <- carried) {
      require(exec(c,"UPDATE pony_retrieval_mf_heads SET token=?,version=? WHERE namespace=? AND source_id=?",pin,key("v2"),ns,source)==1)
      require(exec(c,"""INSERT INTO pony_retrieval_mf_ranges(namespace,token,first,count,part,part_first,end_digest)
        VALUES (?,?,0,1,?,?,'') , (?,?,1,?,?,0,'')""",ns,pin,part,Slots-1,ns,pin,Slots-1,part)==2)
    }
    val result=rows(c,s"""SELECT h.token AS publication,p.ann_entry_id AS entry_id,r.first+(m.slot-r.part_first) AS ordinal,
        m.cosine,h.version<>? AS carried
      FROM measurement_plants m JOIN pony_retrieval_mf_heads h ON h.namespace=? AND h.source_id=m.source_id
      JOIN pony_retrieval_mf_ranges r ON r.namespace=h.namespace AND r.token=h.token AND r.part=m.part
        AND m.slot>=r.part_first AND m.slot<r.part_first+r.count
      JOIN pony_retrieval_mf_pieces p ON p.namespace=r.namespace AND p.part=m.part AND p.slot=m.slot
      ORDER BY m.i""",key("v1"),ns)(r => Plant(pick(r),entry(r),r.getDouble("cosine"),r.getBoolean("carried"))).toVector
    require(result.size==count && result.exists(_.carried) && result.exists(!_.carried))
    result
  }

  private def diagnose(corpus: Corpus,dir: Path,workMem: String,planted: Boolean,session: Int,slot: Int): Unit = {
    require(Files.isDirectory(dir),"the measurement run directory must already exist")
    val broad=request(BroadReader)
    val above=AttributeFilter.Or(AttributeFilter.Equal(field,AttributeValue("below")),AttributeFilter.Equal(field,AttributeValue("edge")))
    val filtered=broad.copy(scope=broad.scope.copy(filters=Vector(above)))
    require(session>=1 && session<=corpus.sources && slot>=0 && slot<Slots,"query piece is outside the fixture")
    val cases=if(corpus==Corpus.Threshold) List("broad" -> broad) else List("broad" -> broad,"filtered" -> filtered)
    val approx=PostgresRetrieval.manifest(namespace,Some(profile),size,Some(service -> policy),ManifestRankScan.Approximate)
    val ranking=new RankingSql(ns,size,true,IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,_),manifest=true)
    PostgresBackend.tx { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      println(s"$corpus fresh session work_mem=${roleWorkMem(c,workMem)}")
      val plants=if(planted) plant(c) else Vector.empty
      val query=if(planted) 1d :: List.fill(Dimensions-1)(0d) else {
        val v=one(c,s"SELECT ${coordinates(corpus,session.toString,slot.toString)}::vector::text")(_.getString(1)).get
        v.stripPrefix("[").stripSuffix("]").split(',').toList.map(_.toDouble)
      }
      println(s"$corpus query=${if(planted) "planted" else s"session-$session slot-$slot"}")
      val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(query,Dimensions))
      val distance=s"${expression(Dimensions,"e.embedding")} <=> ${expression(Dimensions,"?::vector")}"
      val entryRows=s"""SELECT e.id AS entry_id,$distance AS distance FROM $relation e
        WHERE e.namespace=? AND e.profile=? AND e.space=? AND ${predicate(Dimensions,"e.embedding")}"""
      val physical=RetrievalPlan(s"$entryRows ORDER BY distance LIMIT $size",List(wanted,ns,profile.id,profile.space.id))
      // Adding zero leaves the surrogate score unchanged but prevents PostgreSQL from matching the HNSW order.
      val physicalTruth=physical.copy(sql=s"SELECT entry_id FROM ($entryRows) p ORDER BY p.distance+0,entry_id LIMIT $size")
      def timed[A](label: String)(run: => A): A = {
        val startLoad=loadAverage
        val start=System.nanoTime()
        val result=run
        println(f"$corpus planted=$planted $label ms=${millis(System.nanoTime()-start)}%.1f loadavg=$startLoad/$loadAverage")
        result
      }
      def read[A](p: RetrievalPlan)(f: ResultSet => A): Vector[A] = rows(c,p.sql,p.args*)(f).toVector
      def savePlan(label: String,p: RetrievalPlan,cursor: Boolean): String = {
        val stmt=if(cursor) "EXPLAIN (SETTINGS) DECLARE measurement_plan NO SCROLL CURSOR FOR " else "EXPLAIN (ANALYZE, BUFFERS, SETTINGS) "
        val text=rows(c,stmt+p.sql,p.args*)(_.getString(1)).mkString("\n")
        Files.writeString(dir.resolve(s"$label.plan"),text+"\n")
        text
      }
      def hnsw(plan: String): Boolean = plan.contains(s"Index Scan using ${ManifestAnnIndex.name(Dimensions)}")
      def settings: Vector[(String,String)] = scanSettings.map(name => name -> one(c,"SELECT current_setting(?)",name)(_.getString(1)).get).toVector
      def withSettings[A](observed: Vector[(String,String)])(run: => A): A = {
        val point=c.setSavepoint()
        try {
          observed.foreach((k,v) => exec(c,"SELECT set_config(?,?,true)",k,v))
          run
        } finally { c.rollback(point); c.releaseSavepoint(point) }
      }
      val physicalReference=timed("physical-surrogate-exact")(read(physicalTruth)(entry)).toSet
      for((label,r) <- cases) {
        val ann=ranking.approximate(r,profile,wanted)
        val order=s"ORDER BY distance LIMIT $size"
        require(ann.sql.contains(order))
        val surrogateDistance=distance.replace("?::vector","(SELECT embedding FROM ann_wanted)")
        val logicalTruth=ann.copy(sql=ann.sql.replace(order,s"ORDER BY ($surrogateDistance)+0,e.id LIMIT $size"))
        // Observe the product's ungrouped stored-vector cut without duplicating its scoring expression.
        def ungrouped(p: RetrievalPlan): RetrievalPlan = {
          val end=p.sql.indexOf(",candidates AS MATERIALIZED")
          require(end>=0 && p.sql.take(end).contains("nearest AS MATERIALIZED"))
          p.copy(sql=p.sql.take(end)+" SELECT part,slot,publication,ordinal,distance FROM nearest ORDER BY distance,source_key,ordinal,chunk_key")
        }
        val truth=timed(s"$label stored-exact-cut")(read(ungrouped(ranking.rank(r,Some(profile),Some(query))))(scored))
        val surrogate=timed(s"$label logical-surrogate-exact")(read(logicalTruth)(pick)).toSet
        val scans=mutable.ArrayBuffer.empty[Vector[(String,String)]]
        val traced=RankCompletionTrace.connection(c) { sql =>
          if(sql.startsWith("DECLARE ") && RankCompletionTrace.phase(sql)=="ann") scans+=settings
        }
        val answer=timed(s"$label adapter-including-settings-probe")(approx.rank(traced,r,Some(query)))
        require(scans.nonEmpty && answer.legRows.contains(size.toLong),s"$label did not complete an ANN leg")
        def bare(name: String): Vector[Long] = {
          val hits=timed(s"$label $name")(read(physical)(entry))
          require(hnsw(timed(s"$label $name explain")(savePlan(s"$label-$name",physical,false))))
          hits
        }
        val physicalHits=withSettings(scans.head)(bare("physical-hnsw"))
        val logicalHits=scans.zipWithIndex.map { (observed,i) =>
          val pass=s"$label-pass-${i+1}"
          println(s"$corpus planted=$planted $pass ${observed.map((k,v) => s"$k=$v").mkString(" ")}")
          withSettings(observed) {
            val p=exact.guardedPage(ann)
            require(hnsw(savePlan(pass,p,true)),s"$pass cursor did not plan an HNSW scan")
            val got=Vector.newBuilder[RankCompletion.Pick]
            timed(s"$pass cursor replay") {
              RankingRead.stream(c,p,"",r.deadline.start()) { row =>
                require(row.getBoolean("rule_ok"))
                Option(row.getString("publication")).foreach(_ => got+=pick(row))
              }
            }
            got.result()
          }
        }.last
        val rescored=timed(s"$label rescore-cut")(read(ungrouped(ranking.completed(r,profile,wanted,logicalHits)))(scored))
        val rescoredByPick=rescored.map(hit => hit.pick -> hit.distance).toMap
        def refPick(ref: RankedRef): RankCompletion.Pick = RankCompletion.Pick(ref.publication.get,ref.ordinal)
        val refs=answer.refs.map(refPick).toSet
        require(logicalHits.size==size && logicalHits.toSet==rescoredByPick.keySet && answer.refs.forall(ref =>
          rescoredByPick.get(refPick(ref))==ref.distance),s"$label replay does not account for the final witnesses")
        val physicalSet=physicalHits.toSet
        val logicalSet=logicalHits.toSet
        def trueRecall[A](hits: Set[A],keyOf: Scored => A): String = List(StrongPlants,WeakPlants,size)
          .map(k => s"${truth.take(k).count(hit => hits.contains(keyOf(hit)))}/$k").mkString(",")
        println(s"$corpus planted=$planted $label physical_surrogate=${physicalSet.intersect(physicalReference).size}/$size " +
          s"logical_surrogate=${logicalSet.intersect(surrogate).size}/$size " +
          s"surrogate_stored=${trueRecall(surrogate,_.pick)} logical_stored=${trueRecall(logicalSet,_.pick)} " +
          s"witness_surrogate=${refs.intersect(surrogate).size}/$size witness_stored=${trueRecall(refs,_.pick)} witnesses=${refs.size} sources=${answer.total}")
        println(s"$corpus planted=$planted $label exact_distances_1_2_10_100_1000=" +
          List(1,2,StrongPlants,WeakPlants,size).map(k => f"${truth(k-1).distance}%.8f").mkString(",") +
          f" picked_best=${rescored.head.distance}%.8f")
        if(planted) {
          val plantedPicks=plants.map(_.pick)
          val count=plantedPicks.size
          val expected=truth.take(count).zip(plants).forall { (hit,plant) =>
            hit.pick==plant.pick && math.abs(1-hit.distance-plant.cosine)<PlantTolerance
          }
          require(expected && truth(count).distance>=1-BackgroundCeiling,
            "fixture must have the intended exact order and a gap to its nearest background piece")
          def tiers[A](hit: Set[A],id: Plant => A): String =
            Seq(plants.take(StrongPlants),plants.drop(StrongPlants),plants.filter(_.carried)).map { group =>
              s"${group.count(p => hit.contains(id(p)))}/${group.size}"
            }.mkString(",")
          val witnessOrder=answer.refs.sortBy(_.distance.get).map(refPick).filter(plantedPicks.contains)
          println(s"$corpus $label plants_strong_weak_carried physical=${tiers(physicalSet,_.entry)} logical=${tiers(logicalSet,_.pick)} " +
            s"witness=${tiers(refs,_.pick)} ordered=${Option.when(witnessOrder.nonEmpty)(witnessOrder==plantedPicks.filter(refs.contains).toList)}")
        }
      }
      if(planted) c.rollback()
    }
  }

  def main(args: Array[String]): Unit = args.toList match {
    case "load" :: Nil => load(Corpus.Random)
    case "load" :: corpus :: Nil => load(Corpus.valueOf(corpus))
    case "measure" :: dir :: mem :: corpus :: Nil => measure(Corpus.valueOf(corpus),Path.of(dir),mem,false)
    case "measure-retry" :: dir :: mem :: Nil => measure(Corpus.Random,Path.of(dir),mem,true)
    case "diagnose" :: dir :: mem :: corpus :: Nil => diagnose(Corpus.valueOf(corpus),Path.of(dir),mem,false,1,1)
    case "diagnose" :: dir :: mem :: corpus :: session :: slot :: Nil => diagnose(Corpus.valueOf(corpus),Path.of(dir),mem,false,session.toInt,slot.toInt)
    case "diagnose-planted" :: dir :: mem :: corpus :: Nil => diagnose(Corpus.valueOf(corpus),Path.of(dir),mem,true,1,1)
    case _ => throw new IllegalArgumentException("expected load [corpus], measure <dir> <work_mem> <corpus>, measure-retry <dir> <work_mem>, or diagnose[-planted] <dir> <work_mem> <corpus> [session slot for unplanted], using an owned cluster")
  }
}

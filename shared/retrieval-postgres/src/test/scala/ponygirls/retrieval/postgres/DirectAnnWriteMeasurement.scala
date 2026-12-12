package ponygirls.retrieval.postgres

import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.sql.{Connection,DriverManager,PreparedStatement,SQLException}
import java.time.Instant
import java.util.concurrent.{CountDownLatch,Executors,TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.retrieval.*
import scala.collection.mutable
import scala.util.Using

/** Opt-in durable SQL/JVM comparison. Arguments: physical rows, equal-group size, modes (comma-separated),
  * writer counts (comma-separated). Each mode owns a fresh schema. For the linked modes, splice just the
  * chunk DML into the real publish/purge so lease checks, savepoints, lock order and commit are measured
  * on both sides. Nothing in the shipped writer selects an experimental strategy. */
private[postgres] object DirectAnnWriteMeasurement {
  import DirectAnnFixture.*
  import DirectAnnMutation.{Fresh,accepted,affected,detach,insert,sweep}
  import ManifestAnn.{Entries,EntryId}
  import Jdbc.*

  private enum Mode { case Old,Control,Namespace,Entry }
  private val fence="pony_retrieval_direct_ann_fence"
  object Namespace {
    def create(c: Connection): Unit={ exec(c,s"CREATE TABLE $fence(namespace text PRIMARY KEY)"); () }
    def hold(c: Connection,ns: String): Unit={ exec(c,s"INSERT INTO $fence AS f(namespace) VALUES(?) ON CONFLICT(namespace) DO UPDATE SET namespace=f.namespace",ns); () }
    def replace(c: Connection,ns: String,src: String,f: Fresh): Unit = {
      hold(c,ns); val stored=accepted(ns,f); DirectAnnContracts.intern(c,stored)
      val n=detach(c,affected(ns,src,false)); insert(c,ns,src,f,stored); if(n!=0) sweep(c)
    }
    def erase(c: Connection,ns: String,src: String,purge: Boolean): Unit={ hold(c,ns); if(detach(c,affected(ns,src,purge))!=0) sweep(c) }
  }
  private def load=ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  private def now=System.nanoTime()
  private def ms(ns: Long)=ns/1e6
  // Host admission, outside any measured transaction. Neither the plant nor a failed SQL statement is
  // restarted if the load changes. Check again at the actual growth boundary, after the small upgrade.
  private def largeStart(): Double = {
    val until=now+TimeUnit.MINUTES.toNanos(20); var observed=load
    while(observed>=80 && now<until) { Thread.sleep(1000); observed=load }
    require(observed>=0 && observed<80,s"large plant not admitted at $observed"); observed
  }
  private def invoke(target: AnyRef,m: Method,args: Array[AnyRef]): AnyRef =
    try m.invoke(target,args*) catch { case e: InvocationTargetException => throw e.getCause }
  private def proxy[A](t: Class[A])(call: (Method,Array[AnyRef]) => AnyRef): A=t.cast(Proxy.newProxyInstance(t.getClassLoader,Array(t),(_,m,a) => call(m,Option(a).getOrElse(Array.empty[AnyRef]))))
  private final class Stats {
    var statements=0; var detached=0; var deleted=0; var fenceNs=0L
  }
  private final case class Op(p: Publication,claim: Option[WorkClaim])
  private def trace(raw: Connection,stat: Stats)(replace: (String,Map[Int,AnyRef]) => Option[Int]): Connection = proxy(classOf[Connection]) { (m,a) =>
    val out=invoke(raw,m,a)
    if(m.getName!="prepareStatement") {
      if(Set("setSavepoint","releaseSavepoint","commit","rollback")(m.getName)) stat.statements+=1
      out
    } else {
      val sql=a.head.toString; val bound=mutable.Map.empty[Int,AnyRef]
      proxy(classOf[PreparedStatement]) { (q,b) =>
        if(q.getName.startsWith("set") && b.length>=2) bound.update(b.head.asInstanceOf[Int],b(1))
        if(!q.getName.startsWith("execute")) invoke(out,q,b)
        else (if(q.getName=="executeUpdate") replace(sql,bound.toMap) else None) match {
          case Some(n) => Int.box(n)
          case None =>
            val serializer=sql.startsWith(s"INSERT INTO $fence ") || sql.startsWith(s"INSERT INTO $Entries AS held") ||
              sql.startsWith("SELECT count(*) FROM (SELECT 1 FROM pony_retrieval_chunks ch")
            stat.statements+=1; val began=now
            val result=try invoke(out,q,b) finally if(serializer) stat.fenceNs+=now-began
            if(sql.startsWith(s"DELETE FROM $Entries ")) stat.deleted+=result.asInstanceOf[Int]
            if(sql.startsWith("WITH gone AS (DELETE FROM pony_retrieval_chunks")) stat.detached+=result.asInstanceOf[Int]
            result
        }
      }
    }
  }
  private def runOp(raw: Connection,mode: Mode,op: Op,stat: Stats): Unit = {
    val p=op.p; val index=new PostgresRetrieval(p.namespace,Some(p.binding),CandidatePolicy.candidatesPerLeg,SemanticScan.Exact)
    val ns=key(p.namespace); val src=key(p.projection.id)
    val physical=trace(raw,stat)((_,_) => None)
    val c=if(mode==Mode.Old) physical else trace(raw,stat) { (sql,args) =>
      if(sql.startsWith("DELETE FROM pony_retrieval_chunks ")) {
        if(op.claim.isEmpty) mode match {
          case Mode.Namespace => Namespace.erase(physical,ns,src,true)
          case Mode.Entry => DirectAnnMutation.erase(physical,ns,src,true)
          case Mode.Control => if(detach(physical,affected(ns,src,true))!=0) sweep(physical)
          case Mode.Old => throw new IllegalStateException("old writer uses its own delete")
        }
        Some(0)
      } else if(sql.startsWith("INSERT INTO pony_retrieval_chunks(")) {
        val claim=op.claim.get; val fresh=Fresh(claim.jobId,p.binding,args(1).toString,claim.chunks.size)
        mode match {
          case Mode.Namespace => Namespace.replace(physical,ns,src,fresh)
          case Mode.Entry => DirectAnnMutation.replace(physical,ns,src,fresh)
          case Mode.Control =>
            val stored=accepted(ns,fresh); DirectAnnContracts.intern(physical,stored); val n=detach(physical,affected(ns,src,false))
            insert(physical,ns,src,fresh,stored); if(n!=0) sweep(physical)
          case Mode.Old => throw new IllegalStateException("old writer uses its own insert")
        }
        Some(fresh.count)
      } else None
    }
    op.claim match {
      case Some(claim) => index.publish(c,claim)
      case None => index.purge(c,p.projection.id)
    }
  }
  private def stage(s: Store,p: Publication): Op=s.tx { c =>
    val index=s.reader(p.namespace,p.binding,SemanticScan.Exact); index.put(c,p.projection)
    val claim=index.claim(c,120,Instant.now()).get; require(claim.sourceId==p.projection.id)
    index.accept(c,claim,0,p.vectors); Op(p,Some(claim))
  }
  private final case class Sample(pubs: Int,chunks: Int,purges: Int,stat: Stats,elapsed: Long,waitMs: Double,refusal: Option[String])
  private def run(s: Store,mode: Mode,writers: Int,label: String,groups: List[List[Op]]): Unit = {
    val pool=Executors.newFixedThreadPool(writers); val armed=new CountDownLatch(writers); val fire=new CountDownLatch(1)
    val done=new AtomicBoolean(false); val waits=new java.util.concurrent.ConcurrentHashMap[Int,Long]()
    val tag="direct-measure-"+s.schema
    // Sample actual heavyweight lock waits, independently of total serializer statement time.
    val sampler=new Thread(() => s.tx { c =>
      var before=now
      while(!done.get()) {
        val blocked=rows(c,"SELECT pid FROM pg_stat_activity WHERE application_name=? AND wait_event_type='Lock' AND cardinality(pg_blocking_pids(pid))>0",tag)(_.getInt(1))
        c.commit(); val stamp=now; blocked.foreach(id => waits.merge(id,stamp-before,(a,b) => a+b)); before=stamp; Thread.sleep(2)
      }
    },"direct-wait-sampler")
    sampler.start()
    try {
      val tasks=(0 until writers).map(i => pool.submit(() => Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c =>
        c.setAutoCommit(false); exec(c,"SELECT set_config('application_name',?,false)",tag); val id=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get; c.commit()
        armed.countDown(); require(fire.await(30,TimeUnit.SECONDS))
        groups.zipWithIndex.collect { case (ops,k) if k%writers==i =>
          val st=new Stats; val t=now; val prior=waits.getOrDefault(id,0L)
          val refused=try { s.prepare(c); ops.foreach(op => runOp(c,mode,op,st)); c.commit(); st.statements+=2; None } catch {
            case e: SQLException => c.rollback(); Some(e.getSQLState)
            case e: RetrievalError => c.rollback(); Some(e.code)
          }
          Sample(ops.count(_.claim.nonEmpty),ops.filter(_.claim.nonEmpty).map(_.p.vectors.size).sum,ops.count(_.claim.isEmpty),st,now-t,ms(waits.getOrDefault(id,0L)-prior),refused)
        }
      }))
      require(armed.await(30,TimeUnit.SECONDS)); val t=now; fire.countDown(); val samples=tasks.flatMap(_.get(5,TimeUnit.MINUTES)); val seconds=(now-t)/1e9
      val ok=samples.filter(_.refusal.isEmpty); def pct(xs: Seq[Double],q: Double)=if(xs.isEmpty) 0d else xs.sorted.apply((math.ceil(xs.size*q).toInt-1).max(0))
      val pubs=ok.map(_.pubs).sum; val n=ok.map(_.chunks).sum; val purges=ok.filter(_.purges>0); val wait=samples.map(_.waitMs)
      println(f"CELL $mode $writers $label elapsedMs=${seconds*1000}%.1f committed=${ok.size} pubs=$pubs chunks=$n pubs/s=${pubs/seconds}%.1f chunks/s=${n/seconds}%.1f statements=${samples.map(_.stat.statements).sum} lockP95ms=${pct(wait,.95)}%.1f lockMaxMs=${wait.max}%.1f serializerP95ms=${pct(samples.map(x => ms(x.stat.fenceNs)),.95)}%.1f purgeUnits=${purges.size} purgeUnitP95ms=${pct(purges.map(x => ms(x.elapsed)),.95)}%.1f detached=${ok.map(_.stat.detached).sum} deleted=${ok.map(_.stat.deleted).sum} refusals=${samples.flatMap(_.refusal).groupMapReduce(identity)(_ => 1)(_+_)} load=$load%.1f")
    } finally { fire.countDown(); done.set(true); sampler.join(TimeUnit.SECONDS.toMillis(30)); pool.shutdownNow(); require(!sampler.isAlive,"wait sampler did not exit") }
  }

  private def plant(s: Store,size: Int,group: Int,mode: Mode): List[Publication] = {
    val small=size==Window.publications.map(_.vectors.size).sum
    val dims=if(small) Window.dimensions else 768
    val ps=Window.publications.map(p => p.copy(binding=p.binding.copy(space=p.binding.space.copy(dimensions=dims)),vectors=p.vectors.map(_.padTo(dims,0d))))
    if(small) s.plant(ps)
    if(mode!=Mode.Old) s.upgrade() // The scaled corpus starts from an EMPTY upgraded store.
    if(mode==Mode.Namespace) s.tx(Namespace.create)
    if(!small) {
      val ns=key(ps.head.namespace); val p=ps.head.binding
      s.tx { c =>
        val index=s.reader(ps.head.namespace,p,SemanticScan.Exact); index.bindRule(c)
        LegacyCutoverCorpus.registerProfile(c,ns,p); index.setAdmissionEnabled(c,"reader",true)
      }
      ps.foreach { p => val op=stage(s,p); s.tx(c => runOp(c,mode,op,new Stats)) }
      if(size>=50000) println(s"GROW size=$size group=$group mode=$mode load=${largeStart()}")
      s.tx(c => exec(c,ManifestAnnIndex.createSql(dims)))
      // Bulk grow the physical corpus, never convert a large store. Across the seed generations stripe
      // runs of `group` equal vectors alternating with `group` distinct distractors, in stored precision.
      val template=s"""SELECT ?::text AS namespace,i AS ref_key,?::text AS profile,?::text AS space,
        (ARRAY[1::real,(1+CASE WHEN mod(i/2,2*n)<n THEN i/2-mod(i/2,2*n) ELSE i/2 END)::real/65536,
         CASE WHEN mod(i,2)=0 THEN 0.25::real ELSE -0.25::real END] || array_fill(0::real,ARRAY[${dims-3}]))::vector AS embedding
        FROM (VALUES (?::int)) config(n) CROSS JOIN generate_series(?::int,?::int) i"""
      val donors=List.fill(ps.size)("(?::int,?::text,?::int)").mkString(",")
      val donorArgs=ps.zipWithIndex.flatMap((p,k) => List[Value](k,key(p.projection.id)+":"+key(p.projection.chunks.head.id),p.vectors.size))
      val initial=ps.map(_.vectors.size).sum; val batch=400
      for(lo<-0 until size-initial by batch) s.tx { c =>
        val hi=(lo+batch-1).min(size-initial-1); val stored=RetrievalPlan(template,List(ns,p.id,p.space.id,group,lo,hi))
        val (cols,extra,join,args)=if(mode==Mode.Old) ("","","",List.empty[Value]) else {
          DirectAnnContracts.intern(c,stored); val v=DirectAnnContracts.verified(stored)
          (s",$EntryId",s",v.$EntryId",s" JOIN (${v.sql}) v ON v.namespace=x.namespace AND v.ref_key=x.ref_key",v.args)
        }
        val inserted=exec(c,s"""INSERT INTO pony_retrieval_chunks(namespace,generation,source_id,id,chunk_id,ordinal,body,provenance,${LexicalColumns.columns},embedding,profile$cols)
          SELECT d.namespace,d.generation,d.source_id,d.source_id||':'||chunk.id,chunk.id,shard.n+x.ref_key/${ps.size},d.body,d.provenance,${LexicalColumns.qualified("d")},x.embedding,d.profile$extra
          FROM (${stored.sql}) x $join JOIN (VALUES $donors) AS shard(k,donor,n) ON mod(x.ref_key,${ps.size})=shard.k
          JOIN pony_retrieval_chunks d ON d.namespace=x.namespace AND d.id=shard.donor
          CROSS JOIN LATERAL(SELECT translate(encode(convert_to('padding:'||x.ref_key,'UTF8'),'base64'),'+/=','-_') AS id) chunk""",
          (stored.args++args++donorArgs)*)
        require(inserted==hi-lo+1,s"incomplete padding at $lo")
      }
    }
    s.tx { c =>
      exec(c,"ANALYZE pony_retrieval_chunks"); exec(c,s"ANALYZE $Entries")
      val n=one(c,"SELECT count(*) FROM pony_retrieval_chunks")(_.getLong(1)).get; require(n==size)
      println("PLANT "+n+" parents="+one(c,s"SELECT count(*) FROM $Entries")(_.getLong(1)).get+" indexes="+
        rows(c,"SELECT indexname FROM pg_indexes WHERE schemaname=current_schema() AND tablename IN ('pony_retrieval_chunks',?) ORDER BY 1",Entries)(_.getString(1)))
    }
    ps
  }
  private def bench(s: Store,mode: Mode,ps: List[Publication],writers: Int): Unit = {
    val seed=ps.head; val dims=seed.binding.space.dimensions
    def sources(prefix: String,overlap: Boolean)=List.tabulate(16) { i =>
      val id=s"$prefix-$writers-$i"; val vectors=List.tabulate(16)(k => List(1d,if(overlap) 0.125d else 1d+(i*16+k)/512d).padTo(dims,0d))
      seed.copy(vectors=vectors,projection=seed.projection.copy(id=id,chunks=seed.projection.chunks.take(16)))
    }
    def staged(ps: List[Publication])=ps.map(stage(s,_))
    def remove(ps: List[Publication])=ps.map(Op(_,None))
    val window=ps.map(p => p.copy(projection=p.projection.copy(id=s"w-$writers-"+p.projection.id)))
    run(s,mode,writers,"window",staged(window).map(List(_)))
    for(overlap<-List(false,true)) {
      val label=if(overlap) "shared" else "private"; val all=sources(label,overlap)
      run(s,mode,writers,label+"-publish",staged(all).map(List(_)))
      run(s,mode,writers,label+"-replace",staged(all.map(p => p.copy(projection=p.projection.copy(version="replacement")))).map(List(_)))
      val twins=all.map(p => p.copy(projection=p.projection.copy(id=p.projection.id+"-other")))
      run(s,mode,writers,label+"-sharers",staged(twins).map(List(_)))
      run(s,mode,writers,label+"-purge-retain",remove(all).map(List(_)))
      run(s,mode,writers,label+"-purge-last",remove(twins).map(List(_)))
    }
    val paired=sources("multi",true).map(p => p.copy(vectors=List.fill(p.vectors.size)(seed.vectors.head))); val fresh=staged(paired)
    run(s,mode,writers,"publish+purge",fresh.zip(remove(window)).map((a,b) => List(a,b)))
    run(s,mode,writers,"multi-purge",remove(paired).grouped(2).toList)
  }
  def main(args: Array[String]): Unit = {
    val size=args(0).toInt; val group=args(1).toInt
    PostgresBackend.tx { c =>
      println("SETTINGS "+rows(c,"SELECT name,setting FROM pg_settings WHERE name IN ('server_version','statement_timeout','lock_timeout','fsync','synchronous_commit','full_page_writes','shared_buffers','work_mem','wal_level','max_connections') ORDER BY name")(r => r.getString(1)->r.getString(2)))
    }
    try args(2).split(",").map(Mode.valueOf).foreach { mode => withPredecessor { s =>
      val startLoad=if(size>=50000) largeStart() else load
      println(s"START size=$size group=$group mode=$mode load=$startLoad")
      val ps=plant(s,size,group,mode); val degrees=args(3).split(",").map(_.toInt); degrees.foreach(bench(s,mode,ps,_))
      if(size>=50000) {
        // Two equal padding cohorts, each striped across eight donor sources. Time their actual final
        // purges, not a population-wide orphan scan. Finish both ordinary writer cells before shrinking.
        require(degrees.toList==List(1,8)); degrees.zipWithIndex.foreach { (w,cohort) =>
          val ops=ps.zipWithIndex.collect { case (p,i) if i%2==cohort => List(Op(p,None)) }
          run(s,mode,w,"padding-purge",ops)
        }
      }
      println("REMAINING "+s.tx(c => one(c,s"SELECT (SELECT count(*) FROM pony_retrieval_chunks),(SELECT count(*) FROM $Entries)")(r => r.getLong(1)->r.getLong(2)).get))
    } } catch { case e: SQLException => System.err.println(s"measurement SQLSTATE=${e.getSQLState}"); throw e }
  }
}

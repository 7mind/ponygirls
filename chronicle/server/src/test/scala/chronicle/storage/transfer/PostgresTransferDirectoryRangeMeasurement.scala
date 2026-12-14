package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, PostgresFrozenTransferBatch as N, PostgresTransferBlockSeam as B, PostgresTransferOrderSeam as O, *}
import chronicle.storage.transfer.Manifest.*
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.nio.ByteBuffer
import java.nio.file.{Files,Path}
import java.security.MessageDigest
import java.sql.{Connection,DriverManager,PreparedStatement,Statement}
import java.util.{Properties,UUID}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.runtime.JdbcConnectionFactory
import scala.jdk.CollectionConverters.*
import scala.util.Using
import PostgresTransferFenceFixture.*

/** Component driver, not a seal or a timed test. Only run through the owned, durable pg-one fixture. */
object PostgresTransferDirectoryRangeMeasurement {
  private val K=Kind.Message
  private val Max=Bounds.Production.bytes
  private val Width=8192 // metadata candidates, including the reserved lookahead; not a manifest page size
  // Reserve live keys, driver rows, position objects, cut/group maps and typed array parameters before querying.
  private def metadata(n: Int): Long = { val bytes=Math.multiplyExact(n.toLong,768L); check(n>=0 && bytes<=Max,Refusal.Limit); bytes }
  private val keyOrderSpec=PostgresFrozenTransferRead.Ordered("ch_epoch_messages",Vector("epoch","position"))
  private val orders=Vector(keyOrderSpec,PostgresFrozenTransferRead.Ordered("ch_epochs",Vector("id")),
    PostgresFrozenTransferRead.Ordered("ch_sources",Vector("id")),PostgresFrozenTransferRead.Ordered("ch_revisions",Vector("session_id","revision")))
  private type S=PostgresTransferFence.ReadSession
  private def check(ok: Boolean,code: Refusal): Unit = if(!ok) throw TransferFailure(code,Some(K))
  private case class Pos(epoch: UUID,n: Int) {
    def key: Key=Key(K,Vector(Part.Archive(ArchiveOrigin.Epoch(epoch)),Part.Num(n)))
    def frontier: O.Frontier.At=O.Frontier.At(0,O.Address(Vector(B.Coordinate.Id(epoch),B.Coordinate.Number(n)),None),None,None)
  }
  private def position(f: O.Frontier): Option[Pos] = f match {
    case O.Frontier.Start => None
    case O.Frontier.At(0,O.Address(Vector(B.Coordinate.Id(e),B.Coordinate.Number(n)),None),None,None)=>Some(Pos(e,Math.toIntExact(n)))
    case _=>throw TransferFailure(Refusal.JournalGap)
  }
  private case class Cut(epoch: UUID,session: UUID,rev: Int,count: Int)
  private def array(xs: Iterable[Any]): String = xs.mkString("{",",","}")
  private def span(c: Cut): O.Entry = {
    def at(i: Int)=O.Identity.Fixed(K,Vector(Part.Archive(ArchiveOrigin.Epoch(c.epoch)),Part.Num(i)))
    O.Entry(O.Span.Closed(at(0),at(c.count-1)),O.Address(Vector(B.Coordinate.Id(c.session),B.Coordinate.Number(c.rev)),None))
  }
  private def ref(f: B.PreparedField)=N.Reference(f.entry.parent,f.entry.field,f.entry.form,f.entry.ref)
  private def digestOf(xs: Vector[Pos]): Digest = {
    val h=MessageDigest.getInstance("SHA-256"); val bytes=ByteBuffer.allocate(2*java.lang.Long.BYTES+java.lang.Integer.BYTES)
    xs.foreach { p=>bytes.clear(); bytes.putLong(p.epoch.getMostSignificantBits).putLong(p.epoch.getLeastSignificantBits).putInt(p.n); h.update(bytes.array()) }
    Digest(h.digest().toVector)
  }
  private class Meter(fixture: Fixture) extends JdbcConnectionFactory {
    private val pids=java.util.concurrent.ConcurrentHashMap.newKeySet[Int]()
    def backendPeak: Long = pids.asScala.iterator.flatMap { pid=>try Files.readAllLines(Path.of(s"/proc/$pid/status")).asScala.collectFirst {
      case line if line.startsWith("VmHWM:")=>line.trim.split("\\s+")(1).toLong*1024 } catch { case _: java.nio.file.NoSuchFileException=>None } }.maxOption.getOrElse(0L)
    def temp: Long = Using.resource(fixture.connection())(c=>Sql.one(c,"SELECT temp_bytes FROM pg_catalog.pg_stat_database WHERE datname=current_database()")(_.getLong(1)).get)

    val sql,commits,ns=new AtomicLong()
    private def proxy[A](t: Class[A])(call: (Method,Array[AnyRef])=>AnyRef): A =
      t.cast(Proxy.newProxyInstance(t.getClassLoader,Array(t),(_,m,a)=>call(m,a)))
    private def invoke(x: AnyRef,m: Method,args: Array[AnyRef]): AnyRef = try m.invoke(x,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException=>throw e.getCause }
    def open(url: String,properties: Properties): Connection = {
      val c=DriverManager.getConnection(url,properties); pids.add(c.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID)
      proxy(classOf[Connection]) { (m,a)=>if(m.getName=="commit") commits.incrementAndGet()
        val v=invoke(c,m,a)
        def stm[T](t: Class[T])=proxy(t){ (op,args)=>if(!op.getName.startsWith("execute")) invoke(v,op,args) else {
          sql.incrementAndGet(); val at=System.nanoTime(); try invoke(v,op,args) finally ns.addAndGet(System.nanoTime()-at) } }
        m.getName match { case "createStatement"=>stm(classOf[Statement]); case "prepareStatement"=>stm(classOf[PreparedStatement]); case _=>v }
      }
    }
  }
  private case class Counts(var examined: Long=0,var consumed: Long=0,var returned: Long=0,var fields: Long=0,var bytes: Long=0,
    var units: Int=0,var charge: Long=0,var recoveries: Int=0,var recoveryNs: Long=0,var recoveredBytes: Long=0,var slow: Int=0,var sourceNs: Long=0,var commitNs: Long=0,var proofNs: Long=0,var probeNs: Long=0,var backendBound: Long=0,var parents: Long=0,var rendererInput: Long=0,var rendererTextBound: Long=0,var batchScratch: Long=0) {
    def committing[A](use: => A): A = { val t=System.nanoTime(); try use finally commitNs+=System.nanoTime()-t }
  }
  private class Cost {
    var spillBytes=0L; var spills=0L; var roots=0L; var frames=0L; var reads=0L
    def observe(s: String): Unit=s match { case bytes if bytes.startsWith("spill-run-bytes:")=>spillBytes+=bytes.stripPrefix("spill-run-bytes:").toLong; case "spill"=>spills+=1; case "renamed"=>roots+=1; case "frame-body"=>frames+=1; case "read-run"=>reads+=1; case _=>() }
  }
  private def load=Files.readString(Path.of("/proc/loadavg")).takeWhile(_!=' ')
  private def size(path: Path): Long = Using.resource(Files.walk(path))(_.iterator().asScala.filter(Files.isRegularFile(_)).map(Files.size).sum)
  private def base[A](use: Path=>A): A = { val p=Files.createTempDirectory("directory-range-report"); try use(p) finally Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)) }
  private def timed(label: String,m: Meter,c: Cost,path: Path,profile: Boolean)(fn: Counts=>Unit): (Double,Counts) = {
    val beforeTemp=m.temp; val s=m.sql.get; val cm=m.commits.get; val ns=m.ns.get; val sp=c.spills; val spb=c.spillBytes; val rp=c.roots; val fr=c.frames; val previous=size(path)
    val os=ManagementFactory.getOperatingSystemMXBean.asInstanceOf[com.sun.management.OperatingSystemMXBean]; val cpu=os.getProcessCpuTime
    val recording=Option.when(profile)(new jdk.jfr.Recording()); recording.foreach { r=>r.enable("jdk.FileForce").withThreshold(java.time.Duration.ZERO); r.start() }
    val used=ManagementFactory.getMemoryMXBean; val heap=new AtomicLong(used.getHeapMemoryUsage.getUsed)
    val sampler=new Thread(()=>try { while(!Thread.interrupted()) { heap.accumulateAndGet(used.getHeapMemoryUsage.getUsed,java.lang.Math.max); Thread.sleep(10) } } catch { case _: InterruptedException=>() })
    sampler.start(); val l=load; val stats=Counts(); val at=System.nanoTime(); try fn(stats) finally { sampler.interrupt(); sampler.join() }
    val elapsed=(System.nanoTime()-at)/1e9; val trace=recording.map { r=>val p=Files.createTempFile("range-forces",".jfr"); try {
      r.stop(); r.dump(p); val events=jdk.jfr.consumer.RecordingFile.readAllEvents(p).asScala.filter(_.getEventType.getName=="jdk.FileForce"); events.size->(events.iterator.map(_.getDuration.toNanos).sum/1e6) } finally {r.close(); Files.delete(p)} }
    println(f"$label seconds=$elapsed%.4f native/s=${stats.consumed/elapsed}%.1f frameMB/s=${stats.bytes/elapsed/1e6}%.2f framed=${stats.bytes} examined=${stats.examined} consumed=${stats.consumed} retained=${stats.parents} returned=${stats.returned} hits=${stats.fields} slow=${stats.slow} peakProbeAndBatch=${stats.charge} backendBound=${stats.backendBound} singletonExpanded=${stats.rendererInput} singletonTextBound=${stats.rendererTextBound} batchScratchBound=${stats.batchScratch} ranges=${stats.units} checked=${m.commits.get-cm} executes=${m.sql.get-s} commits=${m.commits.get-cm} jdbcMs=${(m.ns.get-ns)/1e6}%.1f roots=${c.roots-rp} forces=${trace.map(_._1)} forceWaitMs=${trace.map(_._2)} spillRuns=${c.spills-sp} spillArenaBytes=${c.spillBytes-spb} diskDelta=${size(path)-previous} frames=${c.frames-fr} recoveredBytes=${stats.recoveredBytes} recoverySteps=${stats.recoveries} recoveryMs=${stats.recoveryNs/1e6}%.2f inCallbackMs=${stats.sourceNs/1e6}%.1f directoryAdvanceMs=${stats.commitNs/1e6}%.1f fieldProofMs=${stats.proofNs/1e6}%.1f scalarProbeMs=${stats.probeNs/1e6}%.1f cpuMs=${(os.getProcessCpuTime-cpu)/1e6}%.1f sampledHeap=${heap.get} backendHwm=${m.backendPeak} tempBytes=${m.temp-beforeTemp} load=$l->$load")
    elapsed->stats
  }
  private def showPlan(s: S,label: String,sql: String,args: Seq[Sql.Param]): Unit = {
    val json=io.circe.parser.parse(Sql.one(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+sql,args*)(_.getString(1)).get).toOption.get
    def walk(c: io.circe.ACursor): Unit = {
      val ns=Vector("Node Type","Relation Name","Index Name","Actual Rows","Actual Loops","Rows Removed by Filter","Temp Written Blocks")
      println("PLAN "+label+" "+ns.flatMap(n=>c.downField(n).focus.map(n+"="+_)).mkString(" ")); c.get[Vector[io.circe.Json]]("Plans").getOrElse(Vector.empty).foreach(p=>walk(p.hcursor))
    }; walk(json.hcursor.downArray.downField("Plan"))
  }
  // One committed revision per session. The last epoch row lies beyond its authoritative cut.
  private def plant(fix: Fixture,n: Int,mixed: Boolean): Unit = {
    val archive=new PostgresArchive(fix.db,fix.config); val seed=archive.ingest("a",PgFixtures.snapshot())
    var left=n; var j=0; var total=0
    while(left>0) {
      val ns=Vector.newBuilder[Int]; var i=0
      while(left>0 && i<96) { val count=math.min(left,if((j+i)%16==0) 183 else 1); ns+=count; left-=count; i+=1 }
      val widths=ns.result(); val start=total
      fix.db.transaction { c=>
        val batch="WITH shape AS (SELECT n,ord::int AS i,lpad(to_hex(?::int+ord::int),32,'0')::uuid AS session,lpad(to_hex(-(?::bigint+ord::bigint)),32,'0')::uuid AS epoch FROM unnest(?::int[]) WITH ORDINALITY t(n,ord)) "
        val args=Vector[Sql.Param](j,j,array(widths))
        Sql.exec(c,batch+"INSERT INTO ch_sources(id,owner,source_key,revision,tombstone) SELECT session,'a','range-'||session,1,false FROM shape",args*)
        Sql.exec(c,batch+"INSERT INTO ch_epochs(id,session_id,raw_path) SELECT epoch,session,'seed.jsonl' FROM shape",args*)
        Sql.exec(c,batch+"""INSERT INTO ch_revisions(session_id,revision,epoch,envelope,message_count,record_count,raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time)
          SELECT session,1,shape.epoch,r.envelope,n,r.record_count,r.raw_bytes,r.message_bytes,r.fragment_count,r.raw_state,r.message_chain,r.message_time FROM shape CROSS JOIN ch_revisions r WHERE r.session_id=? AND r.revision=?""",(args++Seq(seed.sessionId,seed.revision))*)
        Sql.exec(c,batch+""" , numbered AS (SELECT epoch,n,coalesce(sum(n) OVER(ORDER BY i ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING),0)::int+? AS base FROM shape)
          INSERT INTO ch_epoch_messages(epoch,position,message_id,value) SELECT epoch,p,'m-'||p,
            jsonb_build_object('id','m-'||p,'text',repeat(CASE WHEN (base+p)%9973=17 THEN 'w' WHEN p%2=0 THEN 'é' ELSE 'w' END,CASE
            WHEN ? AND p<n AND (base+p)%9973=17 THEN ? WHEN ? AND p<n AND (base+p)%9973=16 THEN 90000 ELSE 2+((base+p)%43) END))
          FROM numbered CROSS JOIN LATERAL generate_series(0,n) p""",(args++Seq[Sql.Param](start,mixed,BlockBytes+17,mixed))*)
      }; total+=widths.sum; j+=widths.size
    }
    fix.db.transaction(c=>{Sql.exec(c,"ANALYZE ch_epoch_messages");Sql.exec(c,"ANALYZE ch_revisions");Sql.exec(c,"ANALYZE ch_epochs")})
    println(s"population=$n+$j rejects+product control, planted origins=$j (15 short:1 long); seed deterministic, scratch row/epoch, mixed=$mixed; not a closed archive")
  }
  private def authoritative(s: S,after: Option[UUID],limit: Int,reverse: Boolean,inclusive: Boolean=false,plan: Option[String]=None): Vector[Cut] = {
    metadata(limit); val a=if(reverse) "session_id" else "id"; val source=if(reverse) s.table("ch_revisions") else s.table("ch_epochs")
    val cond=after.fold("")(_=>s" WHERE $a${if(inclusive) ">=" else ">"}?"); val args=after.toVector.map(x=>x:Sql.Param):+(limit:Sql.Param)
    val sql=if(reverse) s"""WITH c AS MATERIALIZED(SELECT session_id,revision,epoch,message_count FROM ONLY $source $cond ORDER BY session_id,revision LIMIT ?)
      SELECT c.epoch,c.session_id,c.revision,c.message_count,t.revision,e.session_id FROM c LEFT JOIN LATERAL (SELECT revision FROM ONLY ${s.table("ch_sources")} WHERE id=c.session_id LIMIT 1) t ON true
      LEFT JOIN LATERAL (SELECT session_id FROM ONLY ${s.table("ch_epochs")} WHERE id=c.epoch LIMIT 1) e ON true ORDER BY c.session_id,c.revision"""
      else s"""WITH c AS MATERIALIZED(SELECT id,session_id FROM ONLY $source $cond ORDER BY id LIMIT ?)
      SELECT c.id,c.session_id,r.revision,r.message_count,t.revision,CASE WHEN r.epoch=c.id THEN r.session_id END FROM c LEFT JOIN LATERAL (SELECT id,revision FROM ONLY ${s.table("ch_sources")} WHERE id=c.session_id LIMIT 1) t ON true
      LEFT JOIN LATERAL (SELECT session_id,revision,message_count,epoch FROM ONLY ${s.table("ch_revisions")} WHERE session_id=t.id AND revision=t.revision LIMIT 1) r ON true ORDER BY c.id"""
    plan.foreach(showPlan(s,_,sql,args)); Sql.rows(s.connection,sql,args*) { r=>val epoch=r.getObject(1,classOf[UUID]); val session=r.getObject(2,classOf[UUID]); val rev=r.getInt(3); val n=r.getInt(4)
      check(epoch!=null && rev==1 && r.getInt(5)==1 && session==r.getObject(6,classOf[UUID]) && n>0,Refusal.ManifestMismatch); Cut(epoch,session,rev,n) }.toVector
  }
  private case class Want(p: Pos,cut: Cut)
  private case class Material(p: Pos,row: Record.Message,field: Vector[B.PreparedField])
  private def material(w: Want,proof: PostgresTransferRenderSeam.Proof): Material = {
    val id=proof.json.hcursor.get[String]("id").fold(_=>throw TransferFailure(Refusal.InvalidRecord,Some(K)),identity)
    val blocked=proof.ref.length>BlockBytes
    val field=Option.when(blocked)(B.PreparedField(B.Entry(w.p.key,ValueField.Message,ValueForm.SemanticJson,proof.ref,
      B.Locator(Vector(B.Coordinate.Id(w.p.epoch),B.Coordinate.Number(w.p.n),B.Coordinate.Id(w.cut.session),B.Coordinate.Number(w.cut.rev)))),B.Grid.Datum)).toVector
    Material(w.p,Record.Message(ArchiveOrigin.Epoch(w.p.epoch),w.p.n,id,if(blocked) Value.Blocked(ValueForm.SemanticJson,proof.ref) else Value.SemanticJson(proof.json)),field)
  }
  private def singleton(s: S,w: Want,stats: Counts): Material = {
    val c=new PostgresFrozenTransferArchive.UnitRead(s,K,Placement.Store)
    val q=PostgresFrozenTransferArchive.datum(c,w.p.key,ValueField.Message,PostgresFrozenTransferArchive.epochLocator(c,w.p.key,RevisionId(w.cut.session,w.cut.rev)),false)
    val admitted=PostgresTransferDatumRenderer.admit(s,K,q); val charged=admitted.nativeCharge
    stats.backendBound=math.max(stats.backendBound,Math.addExact(stats.charge,256L*charged.expandedBytes))
    stats.rendererInput=math.max(stats.rendererInput,charged.expandedBytes); stats.rendererTextBound=math.max(stats.rendererTextBound,charged.textBytes)
    material(w,admitted.prove())
  }
  private def wants(s: S,after: Option[Pos],ask: Int,reverse: Boolean): Vector[Want] = {
    metadata(ask+2); val cuts=authoritative(s,after.map(_.epoch),ask+2,reverse,inclusive=true)
    cuts.iterator.flatMap { c=>val id=if(reverse) c.session else c.epoch; val first=after.filter(_.epoch==id).fold(0)(_.n+1)
      (first until c.count).iterator.map(i=>Want(Pos(c.epoch,i),c)) }.take(ask+1).toVector
  }
  private def requested[A](s: S,ws: Vector[Want],column: String,plan: Option[String]=None)(read: java.sql.ResultSet=>A): Vector[A] = {
    require(ws.nonEmpty); metadata(ws.size)
    val sql=s"""WITH want AS MATERIALIZED(SELECT * FROM unnest(?::uuid[],?::integer[]) WITH ORDINALITY AS u(e,n,ord))
      SELECT m.epoch,m.position,$column FROM want LEFT JOIN LATERAL(SELECT epoch,position,value FROM ONLY ${s.table("ch_epoch_messages")}
      WHERE epoch=want.e AND position=want.n LIMIT 1) m ON true ORDER BY want.ord"""
    val args=Vector(array(ws.map(_.p.epoch)),array(ws.map(_.p.n))); plan.foreach(showPlan(s,_,sql,args)); var i=0; val xs=Sql.rows(s.connection,sql,args*) { r=>
      check(i<ws.size && r.getObject(1,classOf[UUID])==ws(i).p.epoch && r.getInt(2)==ws(i).p.n,Refusal.MissingLink); i+=1; read(r) }.toVector
    check(i==ws.size,Refusal.MissingLink); xs
  }
  // The reverse batch guard admits text; it cannot omit a reference. Its exact two-string shape has no nested values
  // or decimal expansion. The owning renderer still parses and hashes every admitted datum, small or large.
  private def encodePrefix[A](s: S,ws: Vector[Want],stats: Counts,keepParents: Boolean)(consume: Material=>A): Vector[A] = {
    if(ws.isEmpty) return Vector.empty
    var used=metadata(ws.size+2); val rt=System.nanoTime(); val sizes=requested(s,ws,"""CASE WHEN pg_column_compression(value) IS NULL AND pg_column_size(value)::bigint+4<=8192 THEN
      CASE WHEN jsonb_typeof(value->'id')='string' AND jsonb_typeof(value->'text')='string' THEN CASE WHEN
      value=jsonb_build_object('id',value->'id','text',value->'text') THEN octet_length(value::text)::bigint END END END""") { r=>
      val n=r.getLong(3); Option.unless(r.wasNull())(n) }; stats.probeNs+=System.nanoTime()-rt
    var i=0
    // Dense callers retain the parent tree. Comparison retains only keys/references, plus the charged
    // JDBC and backend batch; there is one live renderer, whose scratch is debited before fetching text.
    def cost(n: Long) = if(keepParents) Math.addExact(Math.multiplyExact(n,48L),2048L) else Math.addExact(Math.multiplyExact(n,12L),512L)
    while(i<sizes.size && sizes(i).exists(n=>cost(n)<=Max-used)) { used=Math.addExact(used,cost(sizes(i).get)); i+=1 }
    val scratch=if(i==0) 0L else BlockBytes.toLong+32768L+128L*sizes.take(i).flatten.max
    PostgresTransferFrozenBudget.reserve(K,Math.addExact(used,scratch)); stats.backendBound=math.max(stats.backendBound,used+8192L*32)
    stats.batchScratch=math.max(stats.batchScratch,scratch)
    stats.charge=math.max(stats.charge,used)
    val renderAt=System.nanoTime(); try if(i==0) {stats.slow+=1; Vector(consume(singleton(s,ws.head,stats)))} else {
      var j=0; requested(s,ws.take(i),"value::text") { r=>val w=ws(j); j+=1; consume(material(w,PostgresTransferDatumRenderer.proof(K,r.getString(3)))) }
    } finally stats.proofNs+=System.nanoTime()-renderAt
  }
  private def forwardRows(s: S,after: Option[Pos],plan: Option[String]): Vector[(Pos,Boolean)] = {
      val args=after.toVector.flatMap(p=>Vector[Sql.Param](p.epoch,p.n)):+(Width+1:Sql.Param)
      metadata(Width+1); val maxDepth=PostgresTransferFrozenBudget.MaxDepth
      val numbers=s"strict $$.**{0 to $maxDepth} ? (@.type() == \"number\")"
      val sql=s"""SELECT epoch,position,CASE WHEN pg_column_compression(value) IS NULL AND 32+6*(pg_column_size(value)::bigint+4)<=? THEN
        CASE WHEN pg_catalog.jsonb_path_exists(value,'strict $$.**{${maxDepth+1}}') THEN false
        WHEN NOT pg_catalog.jsonb_path_exists(value,'$numbers') THEN true ELSE
        (SELECT coalesce(sum(CASE WHEN abs(x::numeric)<1e8 AND scale(x::numeric)<=16 THEN 26::bigint ELSE $BlockBytes::bigint+1 END),0)
         FROM pg_catalog.jsonb_path_query(value,'$numbers') n(x))<= $BlockBytes-32-6*(pg_column_size(value)::bigint+4) END ELSE false END
        FROM (SELECT epoch,position,value FROM ONLY ${s.table("ch_epoch_messages")} ${after.fold("")(_=>"WHERE (epoch,position)>(?,?)")} ORDER BY epoch,position LIMIT ?) q ORDER BY epoch,position"""
      val bound=(BlockBytes:Sql.Param)+:args; plan.foreach(showPlan(s,_,sql,bound)); Sql.rows(s.connection,sql,bound*) { r=>Pos(r.getObject(1,classOf[UUID]),r.getInt(2))->r.getBoolean(3) }.toVector
  }
  private def cutMap(s: S,ids: Set[UUID],plan: Option[String]): Map[UUID,Cut] = {
    val sql=s"""SELECT e.id,t.id,r.revision,r.message_count,t.revision,r.epoch FROM unnest(?::uuid[]) AS u(id)
      LEFT JOIN LATERAL (SELECT id,session_id FROM ONLY ${s.table("ch_epochs")} WHERE id=u.id LIMIT 1) e ON true
      LEFT JOIN LATERAL (SELECT id,revision FROM ONLY ${s.table("ch_sources")} WHERE id=e.session_id LIMIT 1) t ON true
      LEFT JOIN LATERAL (SELECT revision,message_count,epoch FROM ONLY ${s.table("ch_revisions")} WHERE session_id=t.id AND revision=t.revision LIMIT 1) r ON true"""
    val args=Vector(array(ids)); plan.foreach(showPlan(s,_,sql,args)); val rows=Sql.rows(s.connection,sql,args*) { rs=>
      val e=rs.getObject(1,classOf[UUID]); val session=rs.getObject(2,classOf[UUID]); val r=rs.getInt(3); val n=rs.getInt(4)
      check(ids(e) && rs.getObject(6,classOf[UUID])==e && session!=null && r==1 && rs.getInt(5)==1 && n>0,Refusal.ManifestMismatch); e->Cut(e,session,r,n) }
    val cuts=rows.toMap; check(rows.size==ids.size && cuts.keySet==ids,Refusal.MissingLink); cuts
  }
  private def plans(fence: PostgresTransferFence,f: Frozen): Unit = {
    val ends=fence.readFrozen(f) { s=>val t=s.table("ch_epoch_messages"); val e=Sql.one(s.connection,s"SELECT epoch FROM $t ORDER BY epoch,position LIMIT 1")(_.getObject(1,classOf[UUID])).get
      val last=Sql.one(s.connection,s"SELECT epoch,position FROM $t ORDER BY epoch DESC,position DESC LIMIT 1")(r=>Pos(r.getObject(1,classOf[UUID]),r.getInt(2))).get
      val boundary=Sql.one(s.connection,s"SELECT max(position) FROM $t WHERE epoch=?",e)(r=>Pos(e,r.getInt(1))).get
      Vector("early"->None,"transition"->Some(boundary),"sparse"->Some(Pos(new UUID(0,-1L),16)),"late"->Some(last.copy(n=last.n-1)),"EOF"->Some(last)) }.unsafeRunSync()
    ends.foreach { (label,p)=>fence.readFrozen(f) { s=>PostgresFrozenTransferRead.requireOrders(s,orders); val rows=forwardRows(s,p,Some("forward/"+label)); cutMap(s,rows.iterator.map(_._1.epoch).toSet,Some("front-cuts/"+label)); () }.unsafeRunSync() }
    for (late<-Vector(false,true)) fence.readFrozen(f) { s=>
      PostgresFrozenTransferRead.requireOrders(s,orders)
      val session=Option.when(late)(Sql.one(s.connection,s"SELECT session_id FROM ONLY ${s.table("ch_revisions")} ORDER BY session_id DESC,revision DESC LIMIT 1")(_.getObject(1,classOf[UUID])).get)
      val cuts=authoritative(s,session,Bounds.Production.records*4+2,true,true,Some(s"cuts-late=$late"))
      val w=cuts.iterator.flatMap(c=>(0 until c.count).iterator.map(i=>Want(Pos(c.epoch,i),c))).take(Bounds.Production.records*4).toVector
      requested(s,w,"pg_column_size(value)",Some(s"point-late=$late"))(_.getInt(3)); ()
    }.unsafeRunSync()
  }
  private def observeHeaps(s: S): Map[Long,O.Heap] = {
    val tables=Vector("ch_epoch_messages","ch_epochs","ch_revisions","ch_sources").map(s.table)
    Sql.exec(s.connection,"LOCK TABLE "+tables.map("ONLY "+_).mkString(",")+" IN ACCESS SHARE MODE")
    val found=Sql.rows(s.connection,s"""SELECT c.oid::bigint,CASE WHEN c.reltablespace=0 THEN d.dattablespace ELSE c.reltablespace END::bigint,
      pg_relation_filenode(c.oid)::bigint, pg_relation_size(c.oid)/current_setting('block_size')::bigint FROM pg_class c JOIN pg_database d ON d.datname=current_database()
      WHERE c.oid IN (${tables.map(_=>"?::regclass").mkString(",")}) AND c.relkind='r' AND c.relpersistence='p' AND NOT c.relispartition AND NOT c.relrowsecurity
      AND c.relam=(SELECT oid FROM pg_am WHERE amname='heap')""",tables*) { r=>
      val id=O.HeapFile(r.getLong(1),r.getLong(2),r.getLong(3)); id.relation->O.Heap(id,r.getLong(4)) }.toMap
    check(found.size==tables.size,Refusal.SourceLayout); found
  }
  private def program(path: Path,f: Frozen,fence: PostgresTransferFence,meter: Meter,mode: String,profile: Boolean,n: Int,mixed: Boolean): Unit = {
    val cost=new Cost; val dFactory=PostgresTransferOrderDirectory.configured(PostgresTransferOrderDirectory.SortBudget,cost.observe)
    var d=dFactory.open(path,f,Set(K),Set(K)); val snap=ExportWitness.Source(f).snapshot
    def unit[A](use: (S,N.Borrowed,Set[O.Heap])=>A): A = fence.readFrozen(f) { s=>val hs=observeHeaps(s)
      d.borrow(s,f,oid=>hs.get(oid).map(_.identity))(b=>use(s,b,hs.values.toSet)) }.unsafeRunSync()
    def recover(stats: Counts): Unit = { var done=false; val now=System.nanoTime(); stats.recoveredBytes+=size(path)
      while(!done) { done=unit((_,_,_)=>d.prepareStep()!=B.DirectoryState.Checking); stats.recoveries+=1 }; stats.recoveryNs+=System.nanoTime()-now }
    def reopen(stats: Counts): Unit = {d.close(); d=dFactory.open(path,f,Set(K),Set(K)); recover(stats)}
    def order(compare: Boolean,stats: Counts): Unit = {
      var last=Option.empty[UUID]; var before: O.Frontier=O.Frontier.Start; var done=false
      while(!done) {
        val next=fence.readFrozen(f) { s=>PostgresFrozenTransferRead.requireOrders(s,orders); val hs=observeHeaps(s); val cuts=authoritative(s,last,Width,compare)
          val consumed=cuts.take(Width-1); val tail=consumed.lastOption.map(c=>if(compare) c.session else c.epoch)
          val through=if(cuts.size<Width) O.Frontier.End else O.Frontier.At(0,O.Address(Vector(B.Coordinate.Id(tail.get)),None),None,None)
          val step=O.Step(before,through,consumed.map(span),Vector.empty,hs.values.toSet); val part=d.order.partition(f,K,oid=>hs.get(oid).map(_.identity))
          if(compare) part.compare(step) else part.prepare(step)
          (tail,through,consumed.size,cuts.size)
        }.unsafeRunSync(); before=next._2; last=next._1; done=before==O.Frontier.End
        stats.units+=1; stats.consumed+=next._3; stats.examined+=next._4
      }
    }
    def forward(s: S,b: N.Borrowed,from: O.Frontier,hs: Set[O.Heap],stats: Counts): Boolean = {
      stats.charge=math.max(stats.charge,metadata(Width+1)); stats.backendBound=math.max(stats.backendBound,metadata(Width+1)+256L*((BlockBytes-32)/6))
      val probeAt=System.nanoTime(); val rows=forwardRows(s,position(from),None)
      val bounded=rows.take(Width); val ids=bounded.iterator.map(_._1.epoch).toSet
      val cuts=cutMap(s,ids,None); stats.probeNs+=System.nanoTime()-probeAt
      val slow=bounded.indexWhere((p,inline)=>p.n<cuts(p.epoch).count && !inline)
      val chosen=if(slow<0) bounded else bounded.take(if(slow==0) 1 else slow)
      val fields=if(slow!=0) Vector.empty else {
        val p=chosen.head._1; val c=cuts(p.epoch); val entry=b.order.partition(f,K,_=>None).covering(p.key)
        check(entry.contains(span(c)),Refusal.ManifestMismatch); stats.slow+=1; val time=System.nanoTime(); try singleton(s,Want(p,c),stats).field finally stats.proofNs+=System.nanoTime()-time
      }
      val consumed=chosen.map(_._1); val through=if(rows.size==consumed.size) O.Frontier.End else consumed.last.frontier
      stats.committing(b.record(N.Advance(b.binding(K),N.Position.Native(from),N.Position.Native(through),digestOf(consumed),b.dependencies(Set(K),hs)),fields))
      stats.examined+=rows.size; stats.consumed+=consumed.size; stats.parents+=consumed.count(p=>p.n<cuts(p.epoch).count); stats.fields+=fields.size; through==O.Frontier.End
    }
    try {
      timed(mode+"/open",meter,cost,path,profile)(recover)
      val orderCost=Vector(false,true).map(compare=>timed(s"$mode/order-$compare",meter,cost,path,profile)(order(compare,_))._1)
      val rates=Vector(false,true).map { compare=>timed(s"$mode/${if(compare) "comparison" else "recording"}",meter,cost,path,profile) { stats=>
        var done=false; var reopened=false
        while(!done) {
          done=unit { (s,b,hs)=>val callback=System.nanoTime(); try {
            // Every range checks the named access path, even after reopening, under the checked reader.
            PostgresFrozenTransferRead.requireOrders(s,orders)
            if(mode=="dense") {
              b.dependencies(Set(K),hs); val coverage=if(compare) d.compared(K) else d.recorded(K)
              val after=coverage match { case B.Coverage.Start=>None; case B.Coverage.After(c)=>Some(c); case _=>throw TransferFailure(Refusal.JournalGap) }
              val lo=after.map(_.position match { case CursorPosition.Keyset(Key(_,Vector(Part.Archive(ArchiveOrigin.Epoch(e)),Part.Num(n))))=>Pos(e,n.toInt); case _=>throw TransferFailure(Refusal.InvalidCursor) })
              val wanted=wants(s,lo,Bounds.Production.records,reverse=false); val loaded=encodePrefix(s,wanted.take(Bounds.Production.records),stats,true)(identity)
              var bytes=0L; val held=loaded.takeWhile(v=>{ val n=encode(v.row).size; val ok=n<=Bounds.Production.bytes-bytes; if(ok) bytes+=n; ok })
              check(held.nonEmpty || wanted.isEmpty,Refusal.Limit); val records=held.map(_.row)
              val page=Page(records,Option.when(held.size<wanted.size)(Cursor(K,snap,CursorPosition.Keyset(key(records.last)))))
              stats.committing(if(compare) d.compare(K,after,Bounds.Production,page) else d.record(K,after,Bounds.Production,B.ParentPage(PostgresFrozenTransferRead.ReadPage(page,wanted.size,stats.charge,bytes),held.flatMap(_.field))))
              stats.bytes+=bytes; stats.returned+=records.size; stats.consumed+=records.size; stats.parents+=records.size; stats.fields+=held.map(_.field.size).sum; stats.examined+=wanted.size; page.next.isEmpty
            } else {
              val before=b.position(K,if(compare) N.Pass.Comparison else N.Pass.Recording).fold[O.Frontier](O.Frontier.Start) {
                case N.Position.Native(v)=>v; case _=>throw TransferFailure(Refusal.JournalGap) }
              if(!compare) forward(s,b,before,hs,stats) else {
                val limit=Bounds.Production.records*4; val wanted=wants(s,position(before),limit,reverse=true); val got=encodePrefix(s,wanted.take(limit),stats,false)(m=>m.p->m.field.map(ref))
                val refs=got.flatMap(_._2); val through=if(got.size==wanted.size) O.Frontier.End else {
                  val last=wanted(got.size-1); Pos(last.cut.session,last.p.n).frontier }
                stats.committing(b.compare(N.Advance(b.binding(K),N.Position.Native(before),N.Position.Native(through),digestOf(got.map(_._1)),b.dependencies(Set.empty,hs)),refs))
                stats.examined+=wanted.size; stats.consumed+=got.size; stats.parents+=got.size; stats.fields+=refs.size; through==O.Frontier.End
              }
            }
          } finally stats.sourceNs+=System.nanoTime()-callback }; stats.units+=1
          if(!done && !reopened) { reopen(stats); reopened=true }
        }
      }}
      val hits=if(mixed && n>17) 1L+(n-18)/9973 else 0L
      check(rates.forall(x=>x._2.parents==n+1L && x._2.fields==hits),Refusal.ManifestMismatch)
      println(f"$mode inclusiveWithOrderBuild/s=${rates.head._2.consumed/(rates.head._1+orderCost.head)}%.1f inclusiveWithCensus/s=${rates.last._2.consumed/(rates.last._1+orderCost.last)}%.1f reverseIncludingBothOrderPhases/s=${rates.last._2.consumed/(rates.last._1+orderCost.sum)}%.1f")
      unit((_,_,_)=>d.publish()); timed(mode+"/reopen-published",meter,cost,path,profile)(reopen)
      var after=Option.empty[Cursor]; var finalCut=Option.empty[Cursor]; var eof=false
      while(!eof) { val next=unit((_,_,_)=>d.seek(after)); next match {
        case None=>eof=true
        case Some(x)=>val at=x.window match { case B.Window.Datum(n)=>n; case _=>throw TransferFailure(Refusal.InvalidBytes) }
          after=Some(Cursor(Kind.ValueBlock,snap,CursorPosition.Keyset(Key(Kind.ValueBlock,Vector(Part.Parent(x.entry.parent),Part.Num(x.entry.field.ordinal),Part.Num(at)))))); finalCut=after
      }}
      timed(mode+"/late-EOF",meter,cost,path,profile)(_=>check(unit((_,_,_)=>d.seek(finalCut)).isEmpty,Refusal.ManifestMismatch))
    } finally d.close()
  }
  def main(arguments: Array[String]): Unit = {
    if(arguments.isEmpty) { run(Array("100000","inline","wall","native-first")); run(Array("100000","mixed","wall","native-first")) }
    else run(arguments)
  }
  private def run(args: Array[String]): Unit = {
    require(args.length==3 || args.length==4,"population inline|mixed wall|forces [native-first]"); val n=args(0).toInt; val mixed=args(1)=="mixed"; val profile=args(2)=="forces"
    def git(args: String*): String = { val p=new ProcessBuilder(("git"+:args)*).start(); val text=new String(p.getInputStream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8); require(p.waitFor()==0); text.trim }
    println(s"source=${git("rev-parse","HEAD")} dirty=${git("status","--porcelain").nonEmpty}; first workload in an invocation: new owned cluster/JVM; schema, product seed and native plant warm database and OS caches; no host cache drop")
    owned { fix=>fix.db.initialize(); plant(fix,n,mixed); val m=new Meter(fix)
      Using.resource(Database.withFactory(fix.config,fix.db.profiles,m)) { db=>
        val fence=current(db); val f=fence.freeze(request()).unsafeRunSync()
        for (repeat<-Vector("fresh","warm"); mode<-(if(args.drop(3).contains("native-first")) Vector("native","dense") else Vector("dense","native"))) base { path=>println(s"repeat=$repeat fixture=$n mode=$mode storage=${Files.getFileStore(path).`type`()} load=$load"); program(path,f,fence,m,mode,profile,n,mixed) }
        plans(fence,f)
        fence.readFrozen(f) { s=>val table=s.table("ch_epoch_messages"); println("shape: rows,origins,compressed,min/max stored,min/max expanded="+Sql.one(s.connection,s"""SELECT count(*),count(DISTINCT epoch),count(pg_column_compression(value)),min(pg_column_size(value)),max(pg_column_size(value)),min(pg_column_size(value#>'{}')),max(pg_column_size(value#>'{}')) FROM ONLY $table""")(r=>(1 to 7).map(r.getLong).mkString(",")).get) }.unsafeRunSync()
      }
    }
  }
}

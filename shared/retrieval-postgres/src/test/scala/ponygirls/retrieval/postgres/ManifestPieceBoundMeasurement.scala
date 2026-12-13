package ponygirls.retrieval.postgres

import java.lang.management.ManagementFactory
import java.nio.file.{Files,Path}
import java.sql.{Connection,DriverManager,SQLException}
import java.util.{Properties,SplittableRandom}
import java.util.concurrent.{Executors,TimeUnit}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,WordCandidates}
import scala.util.Using
import scala.util.control.NonFatal

/** Off-lane, disposable loopback fixture started by scripts/measure-piece-bound.sh. */
object ManifestPieceBoundMeasurement {
  import Jdbc.*

  private val SmallDimensions=3
  private val SampleDimensions=768
  private val SampleCount=100000
  private val SampleLeaf=200
  private val Leaf=ManifestEncoding.PageRows
  private val Count=RetrievalUnit.MaxManifestPieces
  private val Tail=Count/Leaf*Leaf
  private val Source="session"
  private val Owners=Set("owner")
  private val Audience=Set("reader")
  private val Authority=ManifestAuthority("offline-measurement",None)
  private val Header=ManifestDescription(Vector.empty,Audience,true,false,None)
  private val Tag=AttributeKey.parse("tag")
  private val Value=AttributeValue("benchmark")
  private val Word="alpha"
  private val Needle="sentinel"
  private val Prov=ChunkProvenance("body",None,None,None)
  private val Os=ManagementFactory.getOperatingSystemMXBean
  private def load: Double = Os.getSystemLoadAverage
  private def ms(ns: Long): Double = ns/1e6

  private def small(i: Int,replacement: Boolean): RestorePiece = {
    val changed=replacement && i>=Tail
    val text=if(i==Count-1) s"$Word $Needle" else if(changed) s"$Word replacement" else Word
    RestorePiece(InputChunk(s"${if(changed) "new" else "old"}-$i",text,Prov),HeldOrdinal.Dense,
      Some(List(1d,(i%127)/128d,(i%193)/256d)))
  }
  private def sample(i: Int): RestorePiece = {
    val draw=new SplittableRandom(i.toLong)
    def segment(n: Int): String = Array.tabulate(n)(j => if(j%8==7) ' ' else ('a'+draw.nextInt(26)).toChar).mkString
    val segments=Vector(1300,220,80).map(segment)
    val components=List.fill(SampleDimensions)((draw.nextDouble()*2-1).toFloat.toDouble)
    RestorePiece(InputChunk.withSegments(s"sample-$i","",Prov,segments),HeldOrdinal.Dense,Some(components))
  }
  private def page(first: Int,count: Int,leaf: Int,make: Int => RestorePiece): Vector[RestorePiece] =
    Vector.tabulate(math.min(leaf,count-first))(offset => make(first+offset))
  private def digest(count: Int,make: Int => RestorePiece): StageProgress =
    (0 until count).iterator.map(make).foldLeft(StageProgress.Empty)(HeldProgress.append)

  private final class Disk(base: Path) extends AutoCloseable {
    private val peak=new AtomicLong
    private val phasePeak=new AtomicLong
    private val limit=20L*1024*1024*1024
    private val sampler=Executors.newSingleThreadScheduledExecutor()
    private val future=sampler.scheduleWithFixedDelay(() => { sample(); () },0,1,TimeUnit.SECONDS)
    private def sample(): Long = synchronized {
      val p=new ProcessBuilder("du","-s","-B1",base.resolve("data").toString).start()
      val output=Using.resource(p.inputReader())(_.readLine())
      require(p.waitFor()==0,"could not measure fixture disk")
      val bytes=output.takeWhile(_.isDigit).toLong
      require(bytes<=limit,"owned fixture exceeded its 20 GiB disk allowance")
      peak.accumulateAndGet(bytes,math.max)
      phasePeak.accumulateAndGet(bytes,math.max)
    }
    def begin(): Unit = synchronized { phasePeak.set(0); sample(); () }
    def phaseBytes(): Long = { sample(); if(future.isDone) future.get(); phasePeak.get() }
    def peakBytes: Long = peak.get()
    def close(): Unit = { future.cancel(false); sampler.shutdown(); sampler.awaitTermination(10,TimeUnit.SECONDS); () }
  }

  private final class Stats {
    var units=0
    var longest=0L
    var longestStart=0d
    var longestEnd=0d
    def unit[A](run: => A): A = {
      units+=1
      val before=load
      val start=System.nanoTime()
      try run finally {
        val elapsed=System.nanoTime()-start
        if(elapsed>longest) { longest=elapsed; longestStart=before; longestEnd=load }
      }
    }
  }

  private final class Run(c: Connection,wire: ManifestStatementProfile.Wire,disk: Disk,index: PostgresRetrieval,mode: ManifestMode.Vectors) {
    private var stats=Option.empty[Stats]
    private val ns=key(index.namespace)
    private def transaction[A](run: => A): A = {
      def commit(): A = try { val result=run; c.commit(); result }
        catch { case NonFatal(e) => c.rollback(); throw e }
      stats.fold(commit())(_.unit(commit()))
    }
    private def write[A](run: RetrievalUnit => A): A =
      transaction(PostgresRetrieval.joint(c,List(index))(j => run(j.view(index))))
    private def read[A](run: RetrievalReads => A): A = transaction(run(index.reads(c)))
    private def lsn(): String = one(c,"SELECT pg_current_wal_insert_lsn()::text")(_.getString(1)).get
    private def measure[A](phase: String)(run: => A): A = {
      require(stats.isEmpty)
      val before=lsn(); c.commit()
      disk.begin()
      val tally=new Stats
      val requests=wire.requestCount
      val startLoad=load
      val start=System.nanoTime()
      stats=Some(tally)
      try run finally {
        val elapsed=System.nanoTime()-start
        val endLoad=load
        val sent=wire.requestCount-requests
        stats=None
        val wal=one(c,"SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)::bigint",before)(_.getLong(1)).get
        c.commit()
        println(f"$phase units=${tally.units} requests=$sent wal_bytes=$wal disk_peak=${disk.phaseBytes()} " +
          f"ms=${ms(elapsed)}%.1f load=$startLoad%.2f/$endLoad%.2f longest_ms=${ms(tally.longest)}%.1f longest_load=${tally.longestStart}%.2f/${tally.longestEnd}%.2f")
      }
    }
    def create(): Incarnation = measure(s"${index.namespace}.create") {
      write(_.createIncarnation(Source,Incarnation.Initial)(true))
    }
    private def stage(life: Incarnation,version: String,expected: Option[ManifestHead],parent: Option[ManifestPin],content: StageProgress): StageSpec = {
      val root=write(_.beginDescription(DescriptionSpec(Source,life,DescriptionTarget.Install(version,expected,Owners),version,Header,1)))
      require(write(_.appendDescription(root,0,Vector(ProjectionAttribute(Tag,Value))))==1)
      StageSpec(Source,life,version,expected,Authority,LexicalRule.id,mode,content.next,root,Owners,None,parent,content.digest,None)
    }
    private def seal(version: String,content: StageProgress)(step: Int => SealProgress): Unit = measure(s"$version.seal") {
      var state=SealProgress(0,false)
      while(!state.sealedVersion) {
        val after=step(state.checked)
        require(after.checked>state.checked && after.checked<=content.next)
        state=after
      }
      require(state.checked==content.next)
    }
    def publish(life: Incarnation,version: String,content: StageProgress,leaf: Int,carried: Int,make: Int => RestorePiece): ManifestPin = {
      val head=read(_.manifestHead(Source))
      val token=measure(s"$version.stage") {
        val parent=head.map(_.pin).filter(_ => carried>0)
        val spec=stage(life,version,head,parent,content)
        val t=write(_.beginStage(spec)(Some(Authority)))
        var progress=StageProgress.Empty
        for(first <- 0 until carried by ManifestEncoding.CarryRows) {
          val count=math.min(ManifestEncoding.CarryRows,carried-first)
          progress=write(_.stagePart(t,StagePart.Carried(first,count,first))(Some(Authority)))
          require(progress.next==first+count)
        }
        for(first <- carried until content.next by leaf) {
          val part=page(first,content.next,leaf,make)
          progress=write(_.stagePart(t,StagePart.Chunks(first,part.map(_.chunk),part.map(_.components)))(Some(Authority)))
          require(progress.next==first+part.size)
        }
        require(progress==content)
        t
      }
      seal(version,content)(checked => write(_.sealStage(token,content,checked)(Some(Authority))))
      measure(s"$version.install")(write(_.installStage(token)(Some(Authority))))
    }
    def readback(phase: String,pin: ManifestPin,content: StageProgress): Unit = measure(phase) {
      var actual=StageProgress.Empty
      for(first <- 0 until content.next by Leaf) {
        val count=math.min(Leaf,content.next-first)
        val rows=read(_.manifestPieces(Source,pin,first,count))
        require(rows.size==count)
        rows.foreach { piece =>
          require(piece.ordinal==actual.next && piece.hasVector)
          actual=StageProgress.combine(actual,piece.digest)
        }
      }
      require(actual==content)
      println(s"$phase verified_slots=${actual.next} digest=${actual.digest}")
    }
    def restore(life: Incarnation,parent: ManifestPin,content: StageProgress,make: Int => RestorePiece): ManifestPin = {
      val expected=read(_.manifestHead(Source)).filter(_.pin==parent)
      require(expected.nonEmpty)
      val held=HeldPublication(index.namespace,Source,life,parent,Owners,None,LexicalRule.id,mode,content.next,content.digest)
      val checkpoint="offline-export"
      val (token,proof)=measure("restore.stage") {
        val spec=RestoreSpec(stage(life,"restore",expected,None,content),held,checkpoint)
        val proof: HeldProof = {
          case HeldAccess.Import(s) => s==spec
          case HeldAccess.Export(h) => h==held
        }
        val t=write(_.beginRestore(spec)(Some(Authority),proof))
        var progress=StageProgress.Empty
        for(first <- 0 until content.next by Leaf) {
          val pieces=page(first,content.next,Leaf,make)
          progress=write(_.restorePart(t,RestorePart.Chunks(first,pieces))(Some(Authority),proof))
          require(progress.next==first+pieces.size)
        }
        require(progress==content)
        (t,proof)
      }
      seal("restore",content)(checked => write(_.sealRestore(token,content,checked)(Some(Authority),proof)))
      measure("restore.install")(write(_.restore(token)(Some(Authority),proof)))
    }
    def exportVectors(life: Incarnation,pin: ManifestPin,content: StageProgress,make: Int => RestorePiece): Unit = measure("restore.export") {
      val held=HeldPublication(index.namespace,Source,life,pin,Owners,None,LexicalRule.id,mode,content.next,content.digest)
      val proof: HeldProof = {
        case HeldAccess.Export(h) => h==held
        case HeldAccess.Import(_) => false
      }
      for(first <- 0 until content.next by Leaf) {
        val want=page(first,content.next,Leaf,make)
        val actual=read(_.publishedVectors(Source,pin,first,want.size,ReadDeadline.StoreDefault)(proof))
        require(actual.held==held && actual.pieces.size==want.size)
        actual.pieces.iterator.zip(want.iterator).zipWithIndex.foreach { case ((row,p),offset) =>
          require(row.slot==first+offset && row.chunkId==p.chunk.id && row.ordinal==p.ordinal &&
            row.components.size==mode.profile.space.dimensions && row.components.lazyZip(p.components.get).forall((a,b) =>
              java.lang.Double.doubleToRawLongBits(a)==java.lang.Double.doubleToRawLongBits(b)))
        }
      }
    }
    def queries(): Unit = {
      exec(c,"ANALYZE"); c.commit()
      val query=RetrievalQuery(Principals.of(Audience),Word,RetrievalMode.Lexical,Vector.empty,false,0,10,EpochSeconds(BigDecimal(0)))
      val scope=query.scope
      val wanted=Some(List(1d,0.125,0.25))
      val rank=RankRequest(scope,RetrievalMode.Semantic,None,Vector.empty,HybridReach.Embedded,WordCandidates.BoundedPieces,
        SemanticWindow.Chunks,RankRequest.SemanticScan.Completed,SourceOrder.Encoded,2,RankPage.Page(0,10),ReadDeadline.StoreDefault)
      val hybrid=rank.copy(mode=RetrievalMode.Hybrid,plan=Some(LexicalRule.compileWeb(Word)))
      val members=MembersRequest(scope,ValueCorpus.Publications,Vector(MemberClause(LexicalRule.compileTerm(Vector(Word)),Vector.empty,Vector.empty)),
        SourceOrder.Encoded,ReadDeadline.StoreDefault)
      def observe(label: String)(run: => String): Unit = measure(label) {
        val result=try run catch {
          case e: RetrievalError => (e.code +: e.reason.toList.map(_.id)).mkString("/")
          case e: SQLException if e.getSQLState=="57014" => s"SQLSTATE ${e.getSQLState} (statement canceled)"
        }
        println(s"$label answer=$result")
      }
      def words(text: String): String = {
        val result=read(_.search(query.copy(text=text),None))
        require(result.total==1 && result.hits.nonEmpty && result.hits.forall(_.id==Source))
        s"hits=${result.hits.size} total=${result.total} first=${result.hits.head.chunk.id}"
      }
      def ranked(request: RankRequest): String = {
        val result=read(_.rank(request,wanted))
        require(result.total==1 && result.refs.nonEmpty && result.refs.forall(_.source==Source))
        s"refs=${result.refs.size} total=${result.total} leg=${result.legRows} first=${result.refs.head.chunkId}"
      }
      def membership(): String = {
        val result=read(_.members(members,List.empty[MemberRef])((acc,row) => row::acc))
        require(result.size==1 && result.head.source==Source && result.head.matches.size==1)
        s"groups=${result.size} ordinal=${result.head.matches.head.ordinal}"
      }
      observe("read.word-selective")(words(Needle))
      observe("read.word-broad")(words(Word))
      observe("read.exact")(ranked(rank))
      observe("read.hybrid")(ranked(hybrid))
      observe("read.members")(membership())
      observe("read.values") {
        val result=read(_.values(ValuesQuery(scope,ValueCorpus.Heads,Tag,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)))
        require(result==List(ValueCount(Value,1)))
        s"$result"
      }
      observe("read.facets") {
        val result=read(_.facets(FacetsQuery(scope,ValueCorpus.Publications,Vector(FacetField(1,Tag,10)),ValuesBudget.Unrestricted)))
        require(result.size==1 && result.head.value==Value && result.head.count==1)
        s"$result"
      }
      // Same requests under the role's single-statement timeout documented in the adapter README.
      exec(c,"SET statement_timeout='1000ms'"); c.commit()
      observe("read.1s.word-selective")(words(Needle))
      observe("read.1s.word-broad")(words(Word))
      observe("read.1s.exact")(ranked(rank))
      observe("read.1s.hybrid")(ranked(hybrid))
      observe("read.1s.members")(membership())
      exec(c,"RESET statement_timeout"); c.commit()
    }
    def purgeAndCollect(life: Incarnation): Unit = {
      measure("purge")(write(_.purgeManifest(Source,life)))
      require(read(_.manifestHead(Source)).isEmpty)
      val cursor=read(_.collectionCheckpoint)
      var reclaimed=0L
      measure("collect") {
        var state=ManifestCollection(cursor,true,0)
        val maxSteps=Count*4L
        while(state.progressed) {
          val next=write(_.collectManifest(state.next))
          require(next.next==state.next+(if(next.progressed) 1 else 0) && next.next-cursor<=maxSteps)
          reclaimed+=next.reclaimedParts
          state=next
        }
      }
      val tables=List("heads","stages","pieces","parts","ranges","verified","descriptions","pair_pages","pairs","versions","carried_appends","queue","ann_entries")
      tables.foreach { table =>
        require(!one(c,s"SELECT EXISTS(SELECT 1 FROM pony_retrieval_mf_$table WHERE namespace=?)",ns)(_.getBoolean(1)).get,s"$table not drained")
      }
      c.commit()
      println(s"collect reclaimed_origins=$reclaimed; no payload, stage, receipt or queue rows remain")
    }
    def footprint(count: Int): Unit = {
      val (rows,tuples)=one(c,"SELECT count(*),sum(pg_column_size(p)) FROM pony_retrieval_mf_pieces p WHERE namespace=?",ns)(r => (r.getLong(1),r.getLong(2))).get
      require(rows==count)
      val relations=one(c,"""SELECT sum(pg_total_relation_size(oid)) FROM pg_class
        WHERE relnamespace=current_schema()::regnamespace AND relkind='r' AND starts_with(relname,'pony_retrieval_mf_')""")(_.getLong(1)).get
      c.commit()
      println(s"${index.namespace} rows=$rows piece_tuple_bytes=$tuples manifest_relation_bytes=$relations")
    }
  }

  def main(args: Array[String]): Unit = {
    require(args.isEmpty)
    val base=Path.of(sys.env("MANIFEST_BOUND_RUN_DIR"))
    val props=new Properties
    props.setProperty("user","postgres")
    props.setProperty("password",Files.readString(base.resolve("password")).stripLineEnd)
    props.setProperty("sslmode","disable")
    props.setProperty("socketTimeout","75")
    props.setProperty("socketFactory",classOf[ManifestTimingSocketFactory].getName)
    val wire=new ManifestStatementProfile.Wire
    Using.resources(new Disk(base),ManifestTimingSocketFactory.open(wire)(DriverManager.getConnection(PostgresBackend.url,props))) { (disk,c) =>
      wire.startCounting()
      c.setAutoCommit(false)
      require(one(c,"SELECT current_setting('fsync')='on' AND current_setting('synchronous_commit')='on' AND current_setting('full_page_writes')='on'")(_.getBoolean(1)).contains(true))
      def fixture(schema: String,dimensions: Int): Run = {
        exec(c,s"CREATE SCHEMA $schema")
        exec(c,s"SET search_path TO $schema,public")
        val profile=RetrievalProfile(EmbeddingSpace(schema,"offline",dimensions,false,"","","cosine"),"synthetic")
        val index=PostgresRetrieval.manifest(schema,Some(profile),CandidatePolicy.candidatesPerLeg,None)
        index.initialize(c); c.commit()
        new Run(c,wire,disk,index,ManifestMode.Vectors(profile,ManifestVectorForm.Float32))
      }
      val full=fixture("million",SmallDimensions)
      val life=full.create()
      val whole=digest(Count,small(_,false))
      val pin=full.publish(life,"whole",whole,Leaf,0,small(_,false))
      full.footprint(Count)
      full.readback("whole.readback",pin,whole)
      full.queries()
      val child=digest(Count,small(_,true))
      val carried=full.publish(life,"carry",child,Leaf,Tail,small(_,true))
      full.readback("carry.readback",carried,child)
      val restored=full.restore(life,carried,child,small(_,true))
      full.readback("restore.readback",restored,child)
      full.exportVectors(life,restored,child,small(_,true))
      full.purgeAndCollect(life)
      exec(c,"SET search_path TO public"); exec(c,"DROP SCHEMA million CASCADE"); c.commit()
      val volume=fixture("sample",SampleDimensions)
      val sampleLife=volume.create()
      volume.publish(sampleLife,"sample",digest(SampleCount,sample),SampleLeaf,0,sample)
      volume.footprint(SampleCount)
      println(s"cluster_peak_bytes=${disk.peakBytes}")
    }
  }
}

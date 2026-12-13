package ponygirls.retrieval.postgres

import java.lang.management.ManagementFactory
import java.sql.{Connection,DriverManager}
import java.util.UUID
import java.util.logging.{Handler,Level,Logger,LogRecord}
import ponygirls.auth.{IndexingPolicy,IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.collection.mutable.ArrayBuffer
import scala.util.Using

private[postgres] object ManifestStatementFixture {
  val LeafRows=1024
  val CarryLeaves=16
  val Dimensions=768
  private val authority=ManifestAuthority("chronicle-head-ingest",None)
  private val owner="owner"
  private val owners=Set(owner)
  private val headKeys=Vector("owner","producer","format","agent","project","branch","model","time")
  private val pairs=(headKeys.map(k => s"h.$k" -> k)++Vector.tabulate(12)(i => "h.tag" -> s"tag-$i")).map { (k,v) =>
    ProjectionAttribute(AttributeKey.parse(k),AttributeValue(v))
  }
  private val header=ManifestDescription(Vector.empty,Set.empty,true,false,None)
  private val provenance=ChunkProvenance("metadata",None,None,None)
  private val words=Vector.tabulate(10)(i => InputChunk.withSegments(i.toString,"",provenance,Vector(s"value $i")))
  private val wordProgress=words.foldLeft(StageProgress.Empty)((p,w) => StageProgress.append(p,w,None))
  def headDigestPass(): StageProgress = words.foldLeft(StageProgress.Empty)((p,w) =>
    HeldProgress.append(p,RestorePiece(w,HeldOrdinal.Dense,None)))
  val SmallDimensions=3
  val SmallLeaf=16
  private def offer(dimensions: Int): Option[List[Double]] = Some(List.fill(dimensions)(1.0))
  private def piece(i: Int): InputChunk = InputChunk(f"$i%05d","alpha",provenance)
  def maxFullLeaf(index: PostgresRetrieval): Int = {
    import Jdbc.*
    import ManifestEncoding.*
    val chunk=piece(0)
    val components=offer(Dimensions)
    val row=List[Value](key(index.namespace),partId("fixture",0),0,key(chunk.id),bytes(chunk.text),ManifestEncoding.provenance(chunk.provenance),
      VectorText(components.get.map(_.toFloat.toString).mkString("[",",","]")),offered(components),false,"")++LexicalColumns.values(chunk)
    val prepared=RowFramingBytes+row.map(rowBytes).sum
    val raw=RowFramingBytes+Dimensions*java.lang.Double.BYTES+
      (List(chunk.id,chunk.text,chunk.provenance.field)++chunk.segments).map(s => bytes(s).length+4).sum
    math.min(PageRows,(PageBytes/math.max(raw,prepared)).toInt)
  }

  trait PortCalls {
    def call[A](name: String)(run: => A): A
  }
  private val counterScope=new Object // Do not hold the JUL logger's monitor while workers emit records.
  final class Counter extends PortCalls {
    private val wire=Logger.getLogger("org.postgresql.core.v3.QueryExecutorImpl")
    private val counts=ArrayBuffer.empty[(String,Int)]
    // One observer owns the logger configuration; the measured threads can run concurrently.
    def observe[A](threads: Set[Thread])(run: => A): (A,Map[Thread,Int]) = counterScope.synchronized {
      val priorLevel=wire.getLevel
      val priorParents=wire.getUseParentHandlers
      val completed=threads.iterator.map(t => t.threadId() -> new java.util.concurrent.atomic.AtomicInteger()).toMap
      val counter=new Handler {
        override def publish(record: LogRecord): Unit = {
          // CommandComplete is sent by the server, including for SQL issued inside PgConnection.
          if(record.getMessage.trim=="<=BE CommandStatus({0})") completed.get(record.getLongThreadID).foreach(_.incrementAndGet())
        }
        override def flush(): Unit = ()
        override def close(): Unit = ()
      }
      wire.setUseParentHandlers(false)
      wire.setLevel(Level.FINEST)
      wire.addHandler(counter)
      try {
        val result=run
        (result,threads.iterator.map(t => t -> completed(t.threadId()).get()).toMap)
      } finally {
        wire.removeHandler(counter)
        wire.setLevel(priorLevel)
        wire.setUseParentHandlers(priorParents)
      }
    }
    def call[A](name: String)(run: => A): A = counterScope.synchronized {
      val thread=Thread.currentThread()
      val (result,completed)=observe(Set(thread))(run)
      counts+=((name,completed(thread)))
      result
    }
    def take(): Vector[(String,Int)] = { val saved=counts.toVector; counts.clear(); saved }
  }

  def onServer[A](dimensions: Option[Int])(run: (Connection,PostgresRetrieval) => A): A =
    Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c =>
      c.setAutoCommit(false)
      val index=PostgresRetrieval.manifest(s"statements-${UUID.randomUUID()}",dimensions.map(d => RetrievalProfile(EmbeddingSpace("statement-shape","offline",d,false,"","","cosine"),"synthetic")),CandidatePolicy.candidatesPerLeg,
        Some(IndexingService.Chronicle -> IndexingPolicy(true,allowOptIn=true,allowOptOut=true)))
      index.initialize(c)
      if(dimensions.isEmpty) ManifestNamespace.bind(c,index)
      c.commit()
      run(c,index)
    }

  final class Scenario(c: Connection,index: PostgresRetrieval,count: Option[PortCalls]) {
    private def call[A](name: String)(run: => A): A = count match {
      case Some(counter) => counter.call(name)(run)
      case None => run
    }
    private def tx[A](run: RetrievalUnit => A): A = {
      val result=PostgresRetrieval.joint(c,List(index))(j => run(j.view(index)))
      c.commit()
      result
    }
    private def describe(u: RetrievalUnit,id: String,version: String): (Incarnation,Option[ManifestHead],DescriptionToken) = {
      val prior=call("incarnation")(u.incarnation(id))
      val live=if(prior.live) prior else call("createIncarnation")(u.createIncarnation(id,prior)(true))
      val expected=call("manifestHead")(u.manifestHead(id))
      val description=call("beginDescription")(u.beginDescription(DescriptionSpec(id,live,DescriptionTarget.Install(version,expected,owners),version,header,pairs.size)))
      require(call("appendDescription")(u.appendDescription(description,0,pairs))==pairs.size)
      (live,expected,description)
    }
    private def spec(id: String,version: String,description: (Incarnation,Option[ManifestHead],DescriptionToken),binding: ManifestMode,
      parent: Option[ManifestPin],progress: StageProgress): StageSpec = {
      val (live,expected,root)=description
      StageSpec(id,live,version,expected,authority,LexicalRule.id,binding,progress.next,root,owners,Some(owner),parent,progress.digest,None)
    }
    def head(id: String,version: String): Unit = tx(u => writeHead(u,id,version))
    def headInTransaction(id: String,version: String): Unit =
      PostgresRetrieval.joint(c,List(index))(j => writeHead(j.view(index),id,version))
    private def writeHead(u: RetrievalUnit,id: String,version: String): Unit = {
      val description=describe(u,id,version)
      val token=call("beginStage")(u.beginStage(spec(id,version,description,ManifestMode.WordsOnly,None,wordProgress))(Some(authority)))
      require(call("stagePart")(u.stagePart(token,StagePart.Chunks(0,words,Vector.fill(words.size)(None)))(Some(authority)))==wordProgress)
      require(call("sealStage")(u.sealStage(token,wordProgress,0)(Some(authority)))==SealProgress(words.size,true))
      require(call("installStage")(u.installStage(token)(Some(authority))).version==version)
    }
    private def vectorMode: ManifestMode.Vectors = ManifestMode.Vectors(index.profile.get,ManifestVectorForm.Float32)
    def whole(id: String,sizes: Vector[Int]): (ManifestPin,StageProgress) = {
      val version="parent"
      val n=sizes.sum
      val chunks=Vector.tabulate(n)(piece)
      val components=offer(index.profile.get.space.dimensions)
      val declared=chunks.foldLeft(StageProgress.Empty)((p,w) => StageProgress.append(p,w,components))
      val token=tx { u =>
        val target=spec(id,version,describe(u,id,version),vectorMode,None,declared)
        call("beginStage")(u.beginStage(target)(Some(authority)))
      }
      val appended=sizes.foldLeft(StageProgress.Empty) { (p,n) =>
        val leaf=StagePart.Chunks(p.next,chunks.slice(p.next,p.next+n),Vector.fill(n)(components))
        tx(u => call("stagePart")(u.stagePart(token,leaf)(Some(authority))))
      }
      require(appended==declared)
      val sealedPage=sizes.foldLeft(SealProgress(0,false))((page,_) =>
        tx(u => call("sealStage")(u.sealStage(token,declared,page.checked)(Some(authority)))))
      require(sealedPage==SealProgress(n,true))
      tx(u => call("installStage")(u.installStage(token)(Some(authority)))) -> declared
    }
    def carry(id: String,parent: ManifestPin,declared: StageProgress): Unit = {
      val version="child"
      val token=tx { u =>
        val s=spec(id,version,describe(u,id,version),vectorMode,Some(parent),declared)
        call("beginStage")(u.beginStage(s)(Some(authority)))
      }
      val appended=tx(u => call("stagePart")(u.stagePart(token,StagePart.Carried(0,declared.next,0))(Some(authority))))
      require(appended==declared)
      val sealedPage=(0 until CarryLeaves).foldLeft(SealProgress(0,false))((page,_) =>
        tx(u => call("sealStage")(u.sealStage(token,declared,page.checked)(Some(authority)))))
      require(sealedPage==SealProgress(declared.next,true))
      require(tx(u => call("installStage")(u.installStage(token)(Some(authority)))).version==version)
    }
  }
}

class ManifestStatementTest extends munit.FunSuite {
  import ManifestStatementFixture.*

  private val CallerBegin=1
  private val IncarnationRead=1
  private val IncarnationCreate=7
  private val HeadRead=1
  private val DescriptionBegin=10
  private val DescriptionAppend=7
  private val StageBegin=13
  private val CarryBegin=15
  private val HeadAppend=13
  private val WholeAppend=15
  private val CarriedAppend=32
  private val SealIntermediate=12
  private val SealFinal=13
  private val CarrySealFinal=15
  private val FirstInstall=11
  private val ReplaceInstall=12

  private val open=Vector("incarnation" -> (IncarnationRead+CallerBegin))
  private val headRead="manifestHead" -> HeadRead
  private val installPreparation=open++Vector("createIncarnation" -> IncarnationCreate,headRead)
  private val replacementPreparation=open :+ headRead
  private val metadata=Vector("beginDescription" -> DescriptionBegin,"appendDescription" -> DescriptionAppend)
  private val start="beginStage" -> StageBegin
  private val headAppend="stagePart" -> HeadAppend
  private val headSeal="sealStage" -> SealFinal
  private val headInstall="installStage" -> FirstInstall
  private val replace="installStage" -> ReplaceInstall
  private val append="stagePart" -> (WholeAppend+CallerBegin)
  private val seal="sealStage" -> (SealFinal+CallerBegin)
  private val more="sealStage" -> SealIntermediate
  private val install="installStage" -> (FirstInstall+CallerBegin)

  test("Chronicle-shaped first and replacement head installs have fixed statement counts") {
    onServer(None) { (c,index) =>
      val trace=new Counter
      val f=new Scenario(c,index,Some(trace))
      f.head("head","old")
      assertEquals(trace.take(),installPreparation++metadata++Vector(start,headAppend,headSeal,headInstall))
      f.head("head","new")
      assertEquals(trace.take(),replacementPreparation++metadata++Vector(start,headAppend,headSeal,replace))
    }
  }
  test("whole vector installs have fixed statement counts across leaf sizes") {
    onServer(Some(SmallDimensions)) { (c,index) =>
      val trace=new Counter
      val f=new Scenario(c,index,Some(trace))
      f.whole("small-leaf",Vector(SmallLeaf))
      assertEquals(trace.take(),installPreparation++metadata++Vector(start,append,seal,install))
      f.whole("two-leaves",Vector(maxFullLeaf(index),LeafRows-maxFullLeaf(index)))
      assertEquals(trace.take(),installPreparation++metadata++Vector(start,append,append,more,seal,install))
    }
  }
  test("carrying sixteen ranges has fixed statement counts including all seal pages") {
    onServer(Some(SmallDimensions)) { (c,index) =>
      val (parent,declared)=new Scenario(c,index,None).whole("carried",Vector.fill(CarryLeaves)(SmallLeaf))
      val trace=new Counter
      new Scenario(c,index,Some(trace)).carry("carried",parent,declared)
      assertEquals(trace.take(),replacementPreparation++metadata++Vector(
        "beginStage" -> CarryBegin,"stagePart" -> CarriedAppend)++Vector.fill(CarryLeaves-1)(more)++
        Vector("sealStage" -> CarrySealFinal,"installStage" -> (ReplaceInstall+CallerBegin)))
    }
  }
}

/** A warmed JVM, one loopback connection, one committed caller transaction per new head. */
object ManifestStatementMeasurement {
  import ManifestStatementFixture.*
  import Jdbc.*
  private val WarmUpHeads=200
  private val MeasuredHeads=1000
  private val Repetitions=3

  def main(args: Array[String]): Unit = {
    if(args.contains("--profile-head")) { ManifestStatementProfile.run(); return }
    onServer(None) { (c,index) =>
      val trace=new Counter
      val f=new Scenario(c,index,Some(trace))
      f.head("head","old")
      println(s"first head: ${trace.take()}")
      f.head("head","new")
      println(s"replacement head: ${trace.take()}")
    }
    for(dimensions <- List(SmallDimensions,Dimensions)) onServer(Some(dimensions)) { (c,index) =>
      val trace=new Counter
      val f=new Scenario(c,index,Some(trace))
      val max=maxFullLeaf(index)
      f.whole("small-leaf",Vector(SmallLeaf))
      println(s"$dimensions dimensions, small leaf ($SmallLeaf): ${trace.take()}")
      f.whole("two-leaves",Vector(max,LeafRows-max))
      println(s"$dimensions dimensions, two leaves ($max+${LeafRows-max}): ${trace.take()}")
    }
    onServer(Some(SmallDimensions)) { (c,index) =>
      val (parent,p)=new Scenario(c,index,None).whole("carried",Vector.fill(CarryLeaves)(LeafRows))
      val trace=new Counter
      new Scenario(c,index,Some(trace)).carry("carried",parent,p)
      println(s"full carry: ${trace.take()}")
    }
    if(!args.contains("--counts-only")) timeHeads()
  }
  private def timeHeads(): Unit = onServer(None) { (c,index) =>
    println(one(c,"SELECT version(),current_setting('fsync'),current_setting('synchronous_commit'),current_setting('full_page_writes')")(
      r => s"${r.getString(1)} fsync=${r.getString(2)} synchronous_commit=${r.getString(3)} full_page_writes=${r.getString(4)}").get)
    c.commit()
    val f=new Scenario(c,index,None)
    val os=ManagementFactory.getOperatingSystemMXBean
    (0 until WarmUpHeads).foreach(i => f.head(s"warmup-$i","1"))
    val times=(1 to Repetitions).map { rep =>
      val loadBefore=os.getSystemLoadAverage
      val start=System.nanoTime()
      (0 until MeasuredHeads).foreach(i => f.head(s"run-$rep-$i","1"))
      val seconds=(System.nanoTime()-start)/1e9
      println(f"$rep: $seconds%.3f s; one-minute load $loadBefore%.2f -> ${os.getSystemLoadAverage}%.2f")
      seconds
    }
    println(f"median ${times.sorted.apply(Repetitions/2)}%.3f s")
  }
}

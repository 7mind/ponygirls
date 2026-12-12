package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.api.Chunk
import chronicle.storage.transfer.Manifest.*
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.{Files,Path}
import java.sql.{Connection, DriverManager, PreparedStatement}
import java.util.{Properties,UUID}
import ponygirls.runtime.JdbcConnectionFactory
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Same owned product control, native plants and checked, durable traversal on either side of XT5. */
object PostgresTransferPublicationMeasurement {
  import PostgresTransferFenceFixture.*

  private[transfer] val kinds = Vector(Kind.Piece,Kind.PieceLink,Kind.Span,Kind.Context,Kind.PublicationTag,Kind.LineageTag,Kind.TagDelta)
  private val Width = 256
  private val PlantUnit = 128
  private val OriginPieces = 2048
  private val VectorModulus = 509
  private[transfer] case class Control(owner: String,session: UUID,origin: UUID,chunk: Chunk,profile: String,revision: Int,space: StoredVector.Text)

  private[transfer] def control(db: Database,config: Config,owner: String): Control = {
    val archive = new PostgresArchive(db,config)
    val receipt = archive.ingest(owner,PgFixtures.snapshot())
    val vectors = new Embedder {
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List.tabulate(config.embedding.dimensions)(i => if(i==0) 1d else 0d)))
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
    }
    require(ModelFixtures.worker(archive,new WindowReuseFixtures.Annotator("running"),vectors,config,logstage.IzLogger()).once.unsafeRunSync())
    val pinned = archive.session(owner,receipt.sessionId).view
    val origin = pinned.generationId.get
    val chunks = archive.pageChunks(owner,receipt.sessionId,0,10,Some(pinned)).chunks
    require(chunks.size == 1)
    val (profile,revision) = db.transaction(c => Sql.one(c,"SELECT profile,revision FROM ch_generations WHERE id=?",origin)(r => r.getString(1) -> r.getInt(2)).get)
    val space = db.transaction(c => StoredVector.of(c,EmbeddingSpaceDescriptor.from(config.embedding).id).get.asInstanceOf[StoredVector.Text])
    Control(owner,receipt.sessionId,origin,chunks.head,profile,revision,space)
  }

  /** The control remains readable via the product. The adjacent rows measure the exporter, not product ingest. */
  private[transfer] def plant(db: Database,root: Control,n: Int,passages: Int,seed: Int): Unit = {
    val passageIds = Vector.tabulate(passages)(i => UUID.nameUUIDFromBytes(s"${root.origin}/passage/$i".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
    db.transaction { c =>
      passageIds.zipWithIndex.foreach { (passage,i) =>
        val spans = 24 + i*11%65
        Sql.exec(c,"""INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count)
          SELECT generation,?,?,'plant',value,? FROM ch_problem_passages WHERE generation=? AND ordinal=0""",passage,i+1,spans,root.origin)
        Sql.exec(c,"""INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte)
          SELECT ?,?,j,'message-'||j,j,2*j,2*j+5 FROM generate_series(0,?-1) j""",root.origin,passage,spans)
      }
      Sql.exec(c,"""INSERT INTO ch_context_spans(generation,ordinal,message_id,message_position,start_byte,end_byte)
        SELECT ?,j,'context-'||j,j,j,j+5 FROM generate_series(0,?) j""",root.origin,n/32)
      for (tag <- Vector("alpha","é","\uFF21","\uD801\uDC00")) {
        Sql.exec(c,"INSERT INTO ch_generation_tags(generation,tag) VALUES (?,?)",root.origin,tag)
        Sql.exec(c,"INSERT INTO ch_lineage_tags(lineage,tag,pieces) VALUES (?,?,?)",root.origin,tag,tag.length+1)
      }
    }
    // Distinct half words as a function of the independent series seed. Fractions are exactly representable.
    val serial = s"(i+$seed)"
    val vector = s"('[' || (SELECT string_agg(((($serial % $VectorModulus)*(j+1) + $serial/$VectorModulus*j*j) % $VectorModulus / 256.0)::text,',' ORDER BY j) FROM generate_series(1,${root.space.dimensions}) j) || ']')::${root.space.parameter}"
    for (lo <- 1 to n by PlantUnit) db.transaction { c =>
      val hi = math.min(n,lo + PlantUnit-1)
      val id = "pg_catalog.md5(?::text || '/piece/' || i)::uuid"
      val text = s"'running running ' || $serial || ' ' || CASE WHEN i%2=0 THEN repeat('compressible ',220) ELSE (SELECT string_agg(md5(i::text || '/' || x), ' ' ORDER BY x) FROM generate_series(1,30) x) END"
      Sql.exec(c,s"""WITH plant AS (SELECT $id AS id, i, $text AS text FROM generate_series(?,?) i)
        INSERT INTO ch_chunks(id,generation,value,document,ordinal)
        SELECT id,?,jsonb_build_object('id',id,'sessionId',?::uuid,'text',text,'summary','running summary',
          'tags','[\"running\"]'::jsonb,'spans','[]'::jsonb,'score',0),'',i FROM plant""",root.origin,lo,hi,root.origin,root.session)
      val key = s"pg_catalog.sha256(pg_catalog.convert_to($text,'UTF8'))"
      Sql.exec(c,s"""WITH keys AS (SELECT $id AS id,i,$key AS k FROM generate_series(?,?) i),
        vectors AS (INSERT INTO ${root.space.vectors}(owner,text_key,embedding) SELECT ?,k,$vector FROM keys)
        INSERT INTO ${root.space.pieces}(chunk,owner,text_key) SELECT id,?,k FROM keys""",root.origin,lo,hi,root.owner,root.owner)
      Sql.exec(c,s"""WITH keys AS (SELECT $id AS id,i FROM generate_series(?,?) i)
        INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal)
        SELECT ?,id,1+((i-1)/233)%?,i FROM keys""",root.origin,lo,hi,root.origin,passages)
      Sql.exec(c,s"""WITH keys AS (SELECT $id AS id,i FROM generate_series(?,?) i)
        INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,ordinal)
        SELECT id,?,?,?,?,'' AS document,CASE WHEN i%8=0 THEN NULL ELSE 100000+i END FROM keys WHERE i%4=0""",root.origin,lo,hi,root.origin,root.session,root.revision,root.profile)
    }
  }

  private[transfer] def prepare(fence: PostgresTransferFence,frozen: Frozen,reader: PostgresFrozenTransferPublication,selected: Vector[Kind]): Unit =
    for (comparison <- Vector(false,true); kind <- selected) {
      var done = false
      val start = System.nanoTime()
      var units = 0
      while (!done) {
        done = fence.readFrozen(frozen)(s => if(comparison) reader.compareOrder(s,frozen,kind) else reader.prepareOrder(s,frozen,kind)).unsafeRunSync()
        units += 1
      }
      println(f"order kind=$kind comparison=$comparison checkedUnits=$units seconds=${elapsed(start)}%.3f")
    }

  private[transfer] def withVolume[A](frozen: Frozen,selected: Vector[Kind])(use: PostgresTransferOrderSeam.CombinedDirectory => A): A = {
    val path = Files.createTempDirectory(Path.of(".").toAbsolutePath.normalize(),"publication-order-")
    try Using.resource(PostgresTransferOrderDirectory.open(path,frozen,Set(Kind.Piece),selected.toSet)) { h =>
      while (h.prepareStep() == PostgresTransferBlockSeam.DirectoryState.Checking) ()
      use(h)
    }
    finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }

  private def elapsed(start: Long): Double = (System.nanoTime()-start)/1e9
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  private final class Meter extends JdbcConnectionFactory {
    var executes = 0L; var commits = 0L; var jdbcNanos = 0L
    val times = scala.collection.mutable.Map.empty[String,Long]
    private def proxy[A <: AnyRef](kind: Class[A])(call: (Method,Array[AnyRef]) => AnyRef): A =
      kind.cast(Proxy.newProxyInstance(kind.getClassLoader,Array(kind),(ignored,method,args) => call(method,Option(args).getOrElse(Array.empty[AnyRef]))))
    private def invoke(target: AnyRef,m: Method,args: Array[AnyRef]): AnyRef =
      try m.invoke(target,args*) catch { case e: InvocationTargetException => throw e.getCause }
    def open(url: String,properties: Properties): Connection = {
      val actual = DriverManager.getConnection(url,properties)
      proxy(classOf[Connection]) { (method,args) =>
        val result = invoke(actual,method,args)
        method.getName match {
          case "commit" => commits += 1; result
          case "prepareStatement" =>
            val sql = args(0).asInstanceOf[String]
            val group = if (sql.contains("WITH want(i,id,ordinal)")) {
              if (sql.contains("value::text")) "piece-payload" else "piece-probe"
            } else if (sql.contains("WITH want(i,row_id)")) "scalar-payload"
            else if (sql.contains("ctid::pg_catalog.text")) "scalar-seek"
            else if (sql.contains("WITH want(rel,cols)")) "layout"
            else "other"
            proxy(classOf[PreparedStatement]) { (op,values) =>
            if (!op.getName.startsWith("execute")) invoke(result,op,values)
            else {
              executes += 1
              val start = System.nanoTime()
              try invoke(result,op,values) finally {
                val elapsed = System.nanoTime()-start
                jdbcNanos += elapsed
                times.update(group,times.getOrElse(group,0L)+elapsed)
              }
            }
          }
          case _ => result
        }
      }
    }
  }

  def main(args: Array[String]): Unit = owned { f =>
    val n = args.headOption.fold(10000)(_.toInt)
    val config = f.config.copy(embedding=f.config.embedding.copy(dimensions=Width))
    val profiles = IndexProfileCatalog.current(config)
    Using.resource(new Database(config,profiles)) { db =>
      db.initialize()
      val controlCount = math.max(3,(n+OriginPieces-1)/OriginPieces)
      val roots = Vector.tabulate(controlCount)(i => control(db,config,if(i%2==0) "a" else "b"))
      db.transaction(c => Sql.exec(c,s"ALTER TABLE ${roots.head.space.vectors} ALTER COLUMN embedding SET STORAGE EXTERNAL"))
      var seed = 0
      roots.zipWithIndex.foreach { (root,i) =>
        val share = n/controlCount + (if(i<n%controlCount) 1 else 0)
        plant(db,root,share,math.max(1,(share+232)/233),seed)
        seed += share
      }
      val fence = current(db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      println(s"population pieces=${n+controlCount} origins=$controlCount owners=2 plantedWidths=$Width halfvec storage=EXTERNAL seed=ordinal/$VectorModulus (product ids randomized) initialLoad=$load")
      withVolume(frozen,kinds) { h =>
        val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
        prepare(fence,frozen,reader,kinds)
        // Lower bounds on a real serial page: neither arm enumerates or emits a row.
        val floorUnits = 200
        val fixed = Vector(false,true).map { partition =>
          val initialLoad = load
          val started = System.nanoTime()
          (0 until floorUnits).foreach { _ =>
            fence.readFrozen(frozen) { s =>
              if (partition) {
                val order = new PostgresFrozenTransferPublicationOrder(h.order)
                require(order.partition(s,frozen,Kind.Span).compared == PostgresTransferOrderSeam.Frontier.End)
              }
            }.unsafeRunSync()
          }
          val secondsPerUnit = elapsed(started)/floorUnits
          println(f"floor comparedPartition=$partition checkedUnits=$floorUnits millisPerUnit=${secondsPerUnit*1000}%.3f load=$initialLoad->$load")
          secondsPerUnit
        }
        // Profile on its own pass; do not time the JDBC proxy as part of the uninstrumented wall rate.
        for (profile <- Vector(false,true)) {
          val meter = new Meter
          val readDb = if (profile) Database.withFactory(config,profiles,meter) else new Database(config,profiles)
          Using.resource(readDb) { d =>
            val checked = current(d)
            for (kind <- kinds) {
              var through = Option.empty[Cursor]; var done = false
              var records = 0L; var candidates = 0L; var charged = 0L; var framed = 0L; var units = 0
              var full = 0; var fullNanos = 0L
              var sample = Option.empty[Page]
              meter.times.clear()
              val prior = load; val started = System.nanoTime()
              val cpu = ManagementFactory.getOperatingSystemMXBean.asInstanceOf[com.sun.management.OperatingSystemMXBean]
              val cpuStart = cpu.getProcessCpuTime
              val ex0 = meter.executes; val co0 = meter.commits; val jdbc0 = meter.jdbcNanos
              while (!done) {
                val pageStart = System.nanoTime()
                val result = checked.readFrozen(frozen)(reader.parents(_,frozen,kind,through,Bounds.Production)).unsafeRunSync().read
                if(result.page.records.size == Bounds.Production.records) {
                  full += 1; fullNanos += System.nanoTime()-pageStart
                  if(profile && sample.isEmpty) sample = Some(result.page)
                }
                records += result.page.records.size; candidates += result.candidates; charged += result.nativeBytes; framed += result.frameBytes
                through = result.page.next; done = through.isEmpty; units += 1
              }
              val secs = elapsed(started)
              val sql = if(profile) s" executes=${meter.executes-ex0} commits=${meter.commits-co0} jdbcMillis=${(meter.jdbcNanos-jdbc0)/1000000}" else ""
              println(f"kind=$kind profiled=$profile seconds=$secs%.3f rows=$records rows/s=${records/secs}%.1f frameMB/s=${framed/1e6/secs}%.2f examined=$candidates nativeBytes=$charged checkedUnits=$units cpuSeconds=${(cpu.getProcessCpuTime-cpuStart)/1e9}%.3f load=$prior->$load$sql")
              if (full > 0) {
                val ms = fullNanos/1e6/full
                println(f"fullPages=$full grossMsPerPage=$ms%.3f lessFence=${ms-fixed(0)*1000}%.3f lessFencePartition=${ms-fixed(1)*1000}%.3f")
              }
              val net = secs-units*fixed(1)
              if(net>0) println(f"ownRowsPerSec=${records/net}%.1f lessFenceRowsPerSec=${records/(secs-units*fixed(0))}%.1f")
              if (profile) {
                println(s"jdbcMillisByGroup=${meter.times.toVector.sortBy(_._1).map((k,v) => s"$k=${v/1000000}").mkString(" ")}")
                sample.foreach { page =>
                  val snapshot = ExportWitness.Source(frozen).snapshot
                  val frameUnits = 200
                  val start = System.nanoTime()
                  var frameBytes = 0L
                  (0 until frameUnits).foreach { _ =>
                    frameBytes += page.records.iterator.map(r => encode(r).size.toLong).sum
                    page.check(kind,None,snapshot,Bounds.Production)
                  }
                  println(f"separateFrameControl kind=$kind passes=$frameUnits frameBytes=$frameBytes millisPerPage=${elapsed(start)*1000/frameUnits}%.3f")
                }
              }
            }
          }
        }
      }
    }
  }
}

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
  private val LinksPerPassage = 233
  private val SpansPerPassageForLargePlant = 50
  private val ScalePopulation = 100000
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
  private[transfer] def plant(db: Database,root: Control,n: Int,passages: Int,seed: Int,postingPercent: Int): Unit = {
    val linkedPassages = math.min(passages,math.max(1,(n+LinksPerPassage-1)/LinksPerPassage))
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
        SELECT ?,id,1+((i-1)/$LinksPerPassage)%?,i FROM keys""",root.origin,lo,hi,root.origin,linkedPassages)
      if(postingPercent>0) Sql.exec(c,s"""WITH keys AS (SELECT $id AS id,i FROM generate_series(?,?) i)
        INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,ordinal)
        SELECT id,?,?,?,?,'' AS document,CASE WHEN i%8=0 THEN NULL ELSE 100000+i END FROM keys WHERE ?=100 OR i%4=0""",root.origin,lo,hi,root.origin,root.session,root.revision,root.profile,postingPercent)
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

  private[transfer] def withVolume[A](frozen: Frozen,selected: Vector[Kind])(use: PostgresTransferOrderSeam.CombinedDirectory => A): A =
    withPath(path => openAt(path,frozen,selected)(use))

  private def withPath[A](use: Path => A): A = {
    val path = Files.createTempDirectory(Path.of(".").toAbsolutePath.normalize(),"publication-order-")
    try use(path)
    finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }

  private def openAt[A](path: Path,frozen: Frozen,selected: Vector[Kind])(use: PostgresTransferOrderSeam.CombinedDirectory => A): A =
    Using.resource(PostgresTransferOrderDirectory.open(path,frozen,Set(Kind.Piece),selected.toSet)) { h =>
      while (h.prepareStep() == PostgresTransferBlockSeam.DirectoryState.Checking) ()
      use(h)
    }

  private def elapsed(start: Long): Double = (System.nanoTime()-start)/1e9
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  private[transfer] final class Meter extends JdbcConnectionFactory {
    var executes = 0L; var commits = 0L; var jdbcNanos = 0L
    val times = scala.collection.mutable.Map.empty[String,Long]
    val plans = scala.collection.mutable.Map.empty[String,(PostgresFrozenTransferRead.Query,PostgresFrozenTransferRead.Query)]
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
            val group = if (sql.contains("WITH want(i,id,ordinal)") || sql.contains("x(id,ordinal,")) {
              if (sql.contains("value::text")) "piece-payload" else "piece-probe"
            } else if ((sql.contains("WITH want(i,row_id)") || sql.contains("AS w(row_id,i)") || sql.contains("WITH chosen AS MATERIALIZED"))) "scalar-payload"
            else if ((sql.contains("ctid::pg_catalog.text") || sql.contains("WITH RECURSIVE want(parent"))) "scalar-seek"
            else if (sql.contains("WITH want(rel,cols)")) "layout"
            else if (sql.startsWith("SELECT ordinal,id FROM ONLY") && sql.contains("ch_chunks")) "piece-seek"
            else "other"
            val binds = scala.collection.mutable.Map.empty[Int,Sql.Param]
            proxy(classOf[PreparedStatement]) { (op,values) =>
              if (!op.getName.startsWith("execute")) {
                if (group!="other" && op.getName.startsWith("set") && values.length==2) {
                  val i = values(0).asInstanceOf[Int]
                  values(1) match {
                    case v: String => binds(i)=v
                    case v: UUID => binds(i)=v
                    case v: java.lang.Integer => binds(i)=v.intValue
                    case v: java.lang.Long => binds(i)=v.longValue
                    case v: java.lang.Boolean => binds(i)=v.booleanValue
                    case _ => ()
                  }
                }
                invoke(result,op,values)
              } else {
                if (group!="other" && group!="layout") {
                  val actual = PostgresFrozenTransferRead.Query(sql,binds.toVector.sortBy(_._1).map(_._2))
                  plans(group) = plans.get(group).fold(actual -> actual)((first,_) => first -> actual)
                }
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

  /** Build the expected v1 stream before freeze from the fixture's committed rows, not from either
    * exporter walk. The exact stored vector is read by the product coordinates and widened here.
    * Each fixture origin is small enough for its own database operation; only digests survive it. */
  private def expectedFrames(db: Database,roots: Vector[Control]): Map[Kind,KindSummary] = {
    def originKey(root: Control): Key = Key(Kind.Piece,Vector(Part.Id(root.origin),Part.Num(0),Part.Id(root.chunk.id)))
    val ordered = roots.sortBy(originKey)(using keyOrder)
    val expected = kinds.map(k => k -> new KindAccumulator(k)).toMap
    def emit(row: Record): Unit = expected(row.kind).add(row)
    def uuid(r: java.sql.ResultSet,n: Int): UUID = r.getObject(n,classOf[UUID])
    def span(r: java.sql.ResultSet,n: Int): SpanBytes = SpanBytes(r.getString(n),r.getInt(n+1),r.getInt(n+2),r.getInt(n+3))
    ordered.foreach { root => db.transaction { c =>
      val query = s"""SELECT ch.id,ch.ordinal,ch.value::text,halfvec_send(v.embedding),l.id,l.ordinal
        FROM ch_chunks ch
        CROSS JOIN LATERAL (SELECT owner,text_key FROM ${root.space.pieces} WHERE chunk=ch.id OFFSET 0) ref
        CROSS JOIN LATERAL (SELECT embedding FROM ${root.space.vectors} WHERE owner=ref.owner AND text_key=ref.text_key OFFSET 0) v
        LEFT JOIN LATERAL (SELECT id,ordinal FROM ch_search_chunks WHERE id=ch.id OFFSET 0) l ON true
        WHERE ch.generation=? AND ref.owner=? ORDER BY ch.ordinal,ch.id"""
      Sql.rows(c,query,root.origin,root.owner) { r =>
        val id = uuid(r,1)
        val json = chronicle.Wire.parse(r.getString(3))
        val chunk = chronicle.Wire.decode(Chunk.codecJson,json)
        val native = java.nio.ByteBuffer.wrap(r.getBytes(4))
        val width = native.getShort().toInt
        require(width==root.space.dimensions && native.getShort()==0 && native.remaining()==2*width)
        val bits = VectorBits.Present(width,Vector.fill(width)(java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(native.getShort()))))
        val legacy = Option(uuid(r,5)).map { actual =>
          require(actual==id)
          val rank = Option(r.getObject(6,classOf[java.lang.Integer])).map(_.intValue)
          val terms = SearchWords.of(Vector(chunk.text,chunk.summary,chunk.tags.mkString(" ")).mkString(" "))
            .groupMapReduce(identity)(_ => 1L)(_+_).iterator.map(CountedWord.apply).toVector
          LegacySearch(rank,bits,PostingEvidence.fromWords(root.owner,root.session,IndexSubject.Publication(root.origin),id.toString,terms))
        }
        emit(Record.Piece(PieceId(root.origin,r.getInt(2),id),Value.SemanticJson(json),bits,legacy))
      }
      Sql.rows(c,"SELECT chunk_id,piece_ordinal,passage_ordinal FROM ch_problem_pieces WHERE generation=? ORDER BY chunk_id",root.origin)(r =>
        emit(Record.PieceLink(root.origin,uuid(r,1),r.getInt(2),r.getInt(3))))
      Sql.rows(c,"""SELECT passage_id,ordinal,message_id,message_position,start_byte,end_byte FROM ch_problem_spans
        WHERE generation=? ORDER BY passage_id,ordinal""",root.origin)(r => emit(Record.Span(root.origin,uuid(r,1),r.getLong(2),span(r,3))))
      Sql.rows(c,"SELECT ordinal,message_id,message_position,start_byte,end_byte FROM ch_context_spans WHERE generation=? ORDER BY ordinal",root.origin)(r =>
        emit(Record.Context(root.origin,r.getLong(1),span(r,2))))
      Sql.rows(c,"SELECT tag FROM ch_generation_tags WHERE generation=? ORDER BY tag",root.origin)(r => emit(Record.PublicationTag(root.origin,r.getString(1))))
      Sql.rows(c,"SELECT tag,pieces FROM ch_lineage_tags WHERE lineage=? ORDER BY tag",root.origin)(r => emit(Record.LineageTag(root.origin,r.getString(1),r.getLong(2))))
      Sql.rows(c,"SELECT tag,delta FROM ch_lineage_tag_deltas WHERE generation=? ORDER BY tag",root.origin)(r => emit(Record.TagDelta(root.origin,r.getString(1),r.getLong(2))))
    }}
    expected.map((kind,frames) => kind -> frames.finish())
  }

  def main(args: Array[String]): Unit = {
    if (args.headOption.contains("--cold-child")) coldRead(args.drop(1))
    else plantAndMeasure(args)
  }

  private def plantAndMeasure(args: Array[String]): Unit = owned { f =>
    val n = args.headOption.fold(10000)(_.toInt)
    val postingPercent = args.lift(1).fold(25)(_.toInt)
    require(Set(0,25,100)(postingPercent))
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
        // The large lane also supplies at least 100k spans at normal passage widths. Extra short
        // passages carry spans but no links, rather than inflating the span count of every passage.
        val width = if(n>=ScalePopulation) SpansPerPassageForLargePlant else LinksPerPassage
        plant(db,root,share,math.max(1,(share+width-1)/width),seed,postingPercent)
        seed += share
      }
      if(postingPercent==0) db.transaction(c => Sql.exec(c,"DELETE FROM ch_search_chunks"))
      val postings = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_search_chunks")(_.getLong(1)).get)
      val relationFor = Map(Kind.Piece -> "ch_chunks",Kind.PieceLink -> "ch_problem_pieces",Kind.Span -> "ch_problem_spans",
        Kind.Context -> "ch_context_spans",Kind.PublicationTag -> "ch_generation_tags",Kind.LineageTag -> "ch_lineage_tags",Kind.TagDelta -> "ch_lineage_tag_deltas")
      val population = db.transaction { c =>
        val counts = relationFor.map { (kind,relation) => kind -> Sql.one(c,s"SELECT count(*) FROM $relation")(_.getLong(1)).get }
        val sample = Sql.rows(c,"""WITH chosen AS MATERIALIZED(SELECT value FROM ch_chunks ORDER BY id LIMIT 512)
          SELECT coalesce(pg_column_compression(value),'plain'),count(*),min(pg_column_size(value)),max(pg_column_size(value)),
            min(octet_length(value::text)),max(octet_length(value::text)) FROM chosen GROUP BY pg_column_compression(value)""") { r =>
          s"${r.getString(1)}=${r.getLong(2)} stored=${r.getLong(3)}..${r.getLong(4)} text=${r.getLong(5)}..${r.getLong(6)}"
        }
        println(s"population byKind=$counts sampleJsonb ${sample.mkString(";")}")
        counts
      }
      val expected = expectedFrames(db,roots)
      require(kinds.forall(k => expected(k).count==population(k)),"independent frame oracle is incomplete")
      val fence = current(db)
      val frozen = fence.freeze(request()).unsafeRunSync()
      println(s"population pieces=${n+controlCount} origins=$controlCount owners=2 actualPostings=$postings postingPercent=$postingPercent plantedWidths=$Width halfvec storage=EXTERNAL seed=ordinal/$VectorModulus (product ids randomized) initialLoad=$load")
      withPath { path =>
        openAt(path,frozen,kinds) { h =>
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
        val seekStarted = System.nanoTime()
        val seekLoad = load
        val spanOrder = new PostgresFrozenTransferPublicationOrder(h.order)
        (0 until floorUnits).foreach { _ =>
          fence.readFrozen(frozen) { s =>
            val p = spanOrder.partition(s,frozen,Kind.Span)
            require(p.compared==PostgresTransferOrderSeam.Frontier.End)
            require(p.seek(None,8).nonEmpty)
          }.unsafeRunSync()
        }
        println(f"floor withSpanOrderSeek millisPerUnit=${elapsed(seekStarted)*1000/floorUnits}%.3f load=$seekLoad->$load")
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
              val frames = Option.when(profile)(new KindAccumulator(kind))
              meter.times.clear(); meter.plans.clear()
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
                frames.foreach(a => result.page.records.foreach(a.add))
                records += result.page.records.size; candidates += result.candidates; charged += result.nativeBytes; framed += result.frameBytes
                through = result.page.next; done = through.isEmpty; units += 1
                require(records<=population(kind) && units<=population(kind)+1,s"fixture walk exceeded $kind population")
              }
              require(records==population(kind),s"short $kind fixture walk")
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
                require(frames.get.finish()==expected(kind),s"$kind frames differ from the independent plant")
                println(s"independent frames match kind=$kind rows=$records")
                println(s"jdbcMillisByGroup=${meter.times.toVector.sortBy(_._1).map((k,v) => s"$k=${v/1000000}").mkString(" ")}")
                for ((group,(early,late)) <- meter.plans.toVector.sortBy(_._1); (when,q) <- Vector("early" -> early,"late" -> late)) {
                  fence.readFrozen(frozen) { s =>
                    PostgresFrozenTransferPublicationOrder.enableSeeks(s)
                    val plan = Sql.rows(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT) "+q.sql,q.args*)(_.getString(1))
                    println(s"plan kind=$kind group=$group $when ${plan.filter(line =>
                      (line.contains(" Scan ") || line.contains("Execution Time") || line.contains("Rows Removed") || line.contains("JIT") || line.contains("Timing:"))
                        && !line.contains("Index Cond")).mkString(" | ")}")
                    if (group=="piece-payload" && when=="early") {
                      // Attribution only: stripping the proof shows its server-side cost. No rows from
                      // this EXPLAIN are returned or used, and it is not a candidate throughput arm.
                      val variant = q.sql.replaceFirst("CASE WHEN x\\.legacy[^\\n]+ END", "NULL::boolean")
                      if(variant!=q.sql) {
                        val stripped = Sql.rows(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT) "+variant,q.args*)(_.getString(1))
                        println(s"plan-only without English proof ${stripped.find(_.contains("Execution Time")).getOrElse("unmeasured")}")
                        if (postingPercent==25) {
                          val call = "(w\\.words=)([^\\n]+?)\\(c\\.value\\)".r
                          for(kib <- Vector(1,4,16)) {
                            val chars = kib*1024
                            val resized = call.replaceAllIn(q.sql,m => java.util.regex.Matcher.quoteReplacement(
                              s"${m.group(1)}${m.group(2)}(jsonb_set(c.value,'{text}',to_jsonb(left(repeat(c.value->>'text',1+$chars/greatest(1,length(c.value->>'text'))),$chars))))"))
                            require(resized!=q.sql)
                            val plan = Sql.rows(s.connection,"EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT) "+resized,q.args*)(_.getString(1))
                            println(s"plan-only English proof textKiB=$kib ${plan.find(_.contains("Execution Time")).getOrElse("unmeasured")} " +
                              plan.find(_.contains("ch_search_words_pkey")).getOrElse("word point unmeasured"))
                          }
                        }
                      }
                    }
                  }.unsafeRunSync()
                }
                sample.foreach { page =>
                  val snapshot = ExportWitness.Source(frozen).snapshot
                  val frameUnits = 200
                  if (kind==Kind.Piece) {
                    val ids = page.records.collect {case row: Record.Piece => row.id.id}
                    val text = fence.readFrozen(frozen) { s =>
                      val relation = s.table("ch_chunks")
                      ids.map(id => Sql.one(s.connection,s"SELECT value::text FROM ONLY $relation WHERE id=?",id)(_.getString(1)).get)
                    }.unsafeRunSync()
                    val started = System.nanoTime()
                    var chars = 0L
                    (0 until frameUnits).foreach { _ => text.foreach { t =>
                      PostgresTransferFrozenBudget.preflight(kind,t,window=false)
                      val tree = chronicle.Wire.parse(t)
                      chars += chronicle.Wire.decode(Chunk.codecJson,tree).text.length
                    }}
                    println(f"separateRenderControl kind=$kind passes=$frameUnits decodedTextChars=$chars millisPerPage=${elapsed(started)*1000/frameUnits}%.3f")
                  }
                  val start = System.nanoTime()
                  var frameBytes = 0L
                  (0 until frameUnits).foreach { _ =>
                    val fresh = page.records.map {
                      case r: Record.Piece => r.copy()
                      case r: Record.PieceLink => r.copy()
                      case r: Record.Span => r.copy()
                      case r: Record.Context => r.copy()
                      case r => r
                    }
                    frameBytes += fresh.iterator.map(r => encode(r).size.toLong).sum
                    Page(fresh,page.next).check(kind,None,snapshot,Bounds.Production)
                  }
                  println(f"separateFrameControl kind=$kind passes=$frameUnits frameBytes=$frameBytes millisPerPage=${elapsed(start)*1000/frameUnits}%.3f")
                }
              }
            }
          }
        }
        }
        if(args.contains("cold")) runCold(path,config,frozen,population)
      }
    }
  }

  private def runCold(path: Path,config: Config,frozen: Frozen,population: Map[Kind,Long]): Unit = {
    // Resolve the cluster through the marker-validated base URL, then confirm that the marker
    // belongs to the directory PostgreSQL actually serves. Do not restart by port or process name.
    val base = PgFixtures.config()
    require(config.jdbcUrl.startsWith(base.jdbcUrl.take(base.jdbcUrl.lastIndexOf('/')+1)))
    val data = Using.resource(DriverManager.getConnection(base.jdbcUrl,base.databaseUser,PgFixtures.databasePassword)) { c =>
      Path.of(Sql.one(c,"SHOW data_directory")(_.getString(1)).get).toRealPath()
    }
    val marker = data.getParent.resolve(".owned-test-only")
    require(Files.readString(marker).trim.endsWith(" "+base.jdbcUrl),"cold run needs the owned cluster's marker")
    require(load.toDouble<90,"host too busy for the owned cold restart")
    val restarting = new ProcessBuilder("pg_ctl","-D",data.toString,"-l",data.getParent.resolve("server.log").toString,"-w","restart").inheritIO().start()
    require(restarting.waitFor(30,java.util.concurrent.TimeUnit.SECONDS) && restarting.exitValue()==0,"owned PostgreSQL restart failed")
    val command = Vector(Path.of(System.getProperty("java.home"),"bin","java").toString,"-cp",System.getProperty("java.class.path"),
      "chronicle.storage.transfer.PostgresTransferPublicationMeasurement","--cold-child",path.toString,config.jdbcUrl,config.databaseUser,
      frozen.request.id.value.toString) ++ kinds.map(k => population(k).toString)
    val child = new ProcessBuilder(command*).inheritIO().start()
    try require(child.waitFor(25,java.util.concurrent.TimeUnit.MINUTES) && child.exitValue()==0,"cold sweep did not complete")
    finally if(child.isAlive) { child.destroyForcibly(); child.waitFor() }
  }

  private def coldRead(args: Array[String]): Unit = {
    val base = PgFixtures.config()
    val prefix = base.jdbcUrl.take(base.jdbcUrl.lastIndexOf('/')+1)
    require(args.length==4+kinds.size && args(1).startsWith(prefix) && args(1).drop(prefix.length).matches("fence_db_[0-9a-f]{32}")
      && args(2).matches("fence_[0-9a-f]{32}"),"cold child must use the marker-validated publication fixture")
    val config = base.copy(jdbcUrl=args(1),databaseUser=args(2),embedding=base.embedding.copy(dimensions=Width))
    val expected = UUID.fromString(args(3))
    val counts = kinds.zip(args.drop(4).map(_.toLong)).toMap
    Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
      val fence = current(db)
      val frozen = fence.standing.unsafeRunSync() match {
        case SourceStanding.Frozen(witness) if witness.request.id.value==expected => witness
        case _ => throw TransferFailure(Refusal.SourceChanged)
      }
      openAt(Path.of(args(0)),frozen,kinds) { h =>
        val reader = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,h.order)
        for (kind <- kinds) {
          var after = Option.empty[Cursor]; var done = false; var n = 0L; var bytes = 0L; var units = 0L
          val before = load; val started = System.nanoTime()
          while (!done) {
            val p = fence.readFrozen(frozen)(s => reader.parents(s,frozen,kind,after,Bounds.Production)).unsafeRunSync().read
            n += p.page.records.size; bytes += p.frameBytes; units += 1
            after = p.page.next; done = after.isEmpty
            require(n<=counts(kind) && units<=counts(kind)+1,"cold fixture walk exceeded its population")
          }
          require(n==counts(kind),"short cold fixture walk")
          val seconds = elapsed(started)
          println(f"cold kind=$kind rows=$n seconds=$seconds%.3f rows/s=${n/seconds}%.1f frameMB/s=${bytes/1e6/seconds}%.2f units=$units load=$before->$load")
        }
      }
    }
  }
}

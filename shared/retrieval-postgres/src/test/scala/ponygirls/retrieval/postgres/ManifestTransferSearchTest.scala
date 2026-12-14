package ponygirls.retrieval.postgres

import java.nio.file.{Files,Path}
import java.sql.{Connection,DriverManager}
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.util.Using

final class ManifestTransferSearchTest extends munit.FunSuite {
  import ManifestTransferSearch.*

  private def owned[A](test: Connection => A): A = {
    val url = PostgresBackend.url
    val root = sys.env.get("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT").map(Path.of(_))
    root match {
      case Some(p) =>
        require(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/chronicle"))
        val marker = Files.readString(p.resolve(".owned-test-only"))
        require(marker.linesIterator.contains(s"ponygirls-owned-chronicle-postgres-test-v1 $url"),"unowned PostgreSQL fixture")
      case None =>
        require(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/(postgres|retrieval)"),"unowned PostgreSQL fixture")
    }
    Using.resource(DriverManager.getConnection(url,"postgres",root.fold("")(_ => "chronicle-test-password"))) { c =>
      c.setAutoCommit(false)
      try {
        val data = Path.of(Jdbc.one(c,"SHOW data_directory")(_.getString(1)).get).toRealPath()
        require(data.getFileName.toString == "data" && root.fold {
          val name = data.getParent.getFileName.toString
          name.startsWith("retrieval-pg.") || name.startsWith("shared-jvm-pg.")
        }(p => data.getParent == p.toRealPath()),"unowned PostgreSQL fixture")
        test(c)
      } finally c.rollback()
    }
  }
  private def fixture(test: (Connection,PostgresRetrieval,Reader) => Unit): Unit = owned { c =>
    PostgresRetrieval.migrate(c)
    val ns = "offline-search-"+UUID.randomUUID()
    val index = PostgresRetrieval.manifest(ns,None,32,None)
    index.initialize(c)
    ManifestNamespace.bind(c,index)
    val schema = Jdbc.one(c,"SELECT current_schema()")(_.getString(1)).get
    val read = new Reader(c,name => s"\"$schema\".\"$name\"",new Charge {
      def visit(rows: Int): Unit = ()
      def allocate(bytes: Long): Unit = ()
    })
    test(c,index,read)
  }
  private def publish(c: Connection,index: PostgresRetrieval,id: UUID,version: String,pairs: Vector[ProjectionAttribute],
    input: InputChunk): ManifestPin = publishParts(c,index,id,version,pairs,Vector(Vector(input)))

  private def publishParts(c: Connection,index: PostgresRetrieval,id: UUID,version: String,pairs: Vector[ProjectionAttribute],
    parts: Vector[Vector[InputChunk]]): ManifestPin = PostgresRetrieval.joint(c,List(index)) { joint =>
    val u = joint.view(index)
    val authority = ManifestAuthority("offline-test",None)
    val incarnation = u.incarnation(id.toString)
    val live = if (incarnation.live) incarnation else u.createIncarnation(id.toString,incarnation)(true)
    val expected = u.manifestHead(id.toString)
    val token = u.beginDescription(DescriptionSpec(id.toString,live,DescriptionTarget.Install(version,expected,Set("owner")),
      "metadata-"+version,ManifestDescription(Vector.empty,Set("label"),true,false,None),pairs.size))
    u.appendDescription(token,0,pairs)
    val progress = parts.iterator.flatten.foldLeft(StageProgress.Empty)((p,i) => StageProgress.append(p,i,None))
    val stage = u.beginStage(StageSpec(id.toString,live,version,expected,authority,LexicalRule.id,ManifestMode.WordsOnly,progress.next,
      token,Set("owner"),Some("owner"),None,progress.digest,None))(Some(authority))
    val starts = parts.scanLeft(0)((n,p) => n+p.size)
    parts.zip(starts).foreach { (part,first) =>
      u.stagePart(stage,StagePart.Chunks(first,part,Vector.fill(part.size)(None)))(Some(authority))
    }
    starts.dropRight(1).foreach(first => u.sealStage(stage,progress,first)(Some(authority)))
    u.installStage(stage)(Some(authority))
  }

  private def measured[A](c: Connection, clause: String)(read: Reader => A): (A,Vector[(String,Long,Long)]) = {
    import java.lang.reflect.{InvocationTargetException, Method, Proxy}
    import java.sql.PreparedStatement
    val plans = Vector.newBuilder[(String,Long,Long)]
    def call(target: Object,m: Method,args: Array[Object]): Object =
      try m.invoke(target,Option(args).getOrElse(Array.empty[Object])*) catch { case e: InvocationTargetException => throw e.getCause }
    def proxy[T](clazz: Class[T])(handle: (Method,Array[Object]) => Object): T = clazz.cast(Proxy.newProxyInstance(clazz.getClassLoader,
      Array[Class[?]](clazz),(_,m,a) => handle(m,a)))
    val wrapped = proxy(classOf[Connection]) { (method,args) =>
      val result = call(c,method,args)
      if (method.getName != "prepareStatement" || !args(0).toString.contains(clause)) result
      else {
        val sql = args(0).toString
        val statement = result.asInstanceOf[PreparedStatement]
        val bindings = scala.collection.mutable.ArrayBuffer.empty[(Method,Array[Object])]
        proxy(classOf[PreparedStatement]) { (m,a) =>
          if (m.getName.startsWith("set")) bindings += ((m,a.clone()))
          if (m.getName == "executeQuery") Using.resource(c.prepareStatement("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+sql)) { explain =>
            bindings.foreach((set,values) => call(explain,set,values))
            Using.resource(explain.executeQuery()) { result =>
              assert(result.next())
              val root = io.circe.parser.parse(result.getString(1)).toOption.get.asArray.get.head.hcursor.downField("Plan").focus.get
              def leaves(node: io.circe.Json): Vector[(String,Long,Long)] = {
                val h = node.hcursor
                val children = h.get[Vector[io.circe.Json]]("Plans").getOrElse(Vector.empty)
                if (children.nonEmpty) children.flatMap(leaves)
                else {
                  val visits = Vector("Actual Rows","Rows Removed by Filter","Rows Removed by Index Recheck").map(h.get[Long](_).getOrElse(0L)).sum
                  val loops = h.get[Long]("Actual Loops").getOrElse(0L)
                  val blocks = h.get[Long]("Shared Hit Blocks").getOrElse(0L) + h.get[Long]("Shared Read Blocks").getOrElse(0L)
                  Vector((h.get[String]("Node Type").toOption.get,visits*loops,blocks))
                }
              }
              plans ++= leaves(root)
            }
          }
          call(statement,m,a)
        }
      }
    }
    val schema = Jdbc.one(c,"SELECT current_schema()")(_.getString(1)).get
    val r = new Reader(wrapped,name => s"\"$schema\".\"$name\"",new Charge {
      def visit(rows: Int): Unit = ()
      def allocate(bytes: Long): Unit = ()
    })
    (read(r),plans.result())
  }

  test("current installs seek canonical UUIDs and resolve exact fields, not retired stages") {
    fixture { (c,index,read) =>
      val ns = index.namespace
      val lo = UUID.fromString("00000000-0000-0000-0000-000000000001")
      val hi = UUID.fromString("f0000000-0000-0000-0000-000000000001")
      val key = AttributeKey.parse("h.tag")
      val p = Vector("q", "λ", "😀").map(s => ProjectionAttribute(key,AttributeValue(s)))
      val content = InputChunk.withSegments("chunk\u0000😀","raw\u0000é",ChunkProvenance("kind",Some("/pointer"),Some(0),Some(3)),Vector("", "go go!", "世"))
      val old = publish(c,index,hi,"one",p,content.copy(text="old"))
      publish(c,index,lo,"one",p,content)
      val updated = publish(c,index,hi,"two",p,content)
      assertEquals(read.heads(ns,None,1).map(_.source),Vector(lo,hi))
      Jdbc.exec(c,"SET LOCAL enable_seqscan=off")
      Jdbc.exec(c,"SET LOCAL enable_bitmapscan=off")
      Jdbc.exec(c,"SET LOCAL enable_sort=off")
      val mid = UUID.fromString("e0000000-0000-0000-0000-000000000001")
      publish(c,index,mid,"one",p,content)
      val (small,smallPlan) = measured(c,"ORDER BY raw_source")(_.heads(ns,Some(mid),1))
      Vector.tabulate(24)(i => UUID.fromString(f"00000000-0000-0000-0000-${i+2}%012d")).foreach { id =>
        publish(c,index,id,"one",p,content)
      }
      val (large,largePlan) = measured(c,"ORDER BY raw_source")(_.heads(ns,Some(mid),1))
      assertEquals(small,large)
      assert(smallPlan.nonEmpty && smallPlan.map((node,visits,_) => (node,visits)) == largePlan.map((node,visits,_) => (node,visits)))
      println(s"SEARCH HEAD SEEK executor/buffers short-prefix=$smallPlan long-prefix=$largePlan")
      val head = large.head
      assertEquals(head.pin,updated)
      assert(read.stage(ns,old.id).exists(_.retired))
      val stage = read.stage(ns,updated.id).get
      assert(read.installed(ns,head,stage))
      assertEquals(read.pairs(ns,head.root,1,1).map(_._2),p.slice(1,2))
      val address = read.address(ns,updated.id,0).get
      val got = read.piece(ns,address,ManifestMode.WordsOnly).get
      assertEquals((got.id,got.provenance,got.segments),(content.id,content.provenance,content.segments))
      assert(got.postingMatches)
      assertEquals(provenance(read.field(ns,address,PieceField.Provenance).get),content.provenance)
      assertEquals(segments(read.field(ns,address,PieceField.Segments).get),content.segments)
      val body = Jdbc.bytes(content.text)
      assertEquals(read.proveBody(ns,address,body.length).get.inline,Some(body.toVector))
      assertEquals(read.bodyWindow(ns,address,body.length,2,body.length-2).get.toVector,body.drop(2).toVector)

    }
  }

  test("late range and exact pair seeks keep fixed suffix work across different earlier prefixes") {
    fixture { (c,index,read) =>
      val ns = index.namespace
      val marker = InputChunk.withSegments("suffix","exact",ChunkProvenance("body",None,None,None),Vector("word"))
      val prefix = Vector.tabulate(24)(n => marker.copy(id=s"prior-$n"))
      val key = AttributeKey.parse("tag")
      val suffix = ProjectionAttribute(key,AttributeValue("z-late"))
      def shape(parts: Vector[Vector[InputChunk]], n: Int) = {
        val id = UUID.randomUUID()
        val pairs = Vector.tabulate(n)(i => ProjectionAttribute(key,AttributeValue(f"pre-$i%04d"))) :+ suffix
        val pin = publishParts(c,index,id,"one",pairs,parts :+ Vector(marker))
        val root = read.head(ns,id).get.root
        Jdbc.exec(c,"SET LOCAL enable_seqscan=off")
        Jdbc.exec(c,"SET LOCAL enable_bitmapscan=off")
        Jdbc.exec(c,"SET LOCAL enable_sort=off")
        val (address,range) = measured(c,"ORDER BY first DESC")(_.address(ns,pin.id,prefix.size))
        val (actual,element) = measured(c,"ORDER BY ordinal")(_.pairs(ns,root,n,1))
        assertEquals(read.chunkId(ns,address.get),Some(marker.id))
        assertEquals(actual.map(_._2),Vector(suffix))
        (range,element)
      }
      val small = shape(Vector(prefix),1)
      val large = shape(prefix.map(Vector(_)),128)
      def visits(p: Vector[(String,Long,Long)]) = p.map(_._2)
      assert(small._1.nonEmpty && small._2.nonEmpty)
      assertEquals(visits(small._1),visits(large._1))
      assertEquals(visits(small._2),visits(large._2))
      assert((large._1++large._2).forall(_._2 == 1L))
      println(s"SEARCH INNER SEEK short-prefix=$small long-prefix=$large")
    }
  }

  test("blocked bodies are proved and re-read on the raw grid without fetching an entire JDBC body") {
    fixture { (c,index,read) =>
      val id = UUID.randomUUID()
      val chunk = InputChunk.withSegments("opaque","α\u0000😀"*190000,
        ChunkProvenance("body",Some("🙂\\\""*155000),None,None),Vector("\u0001"*180000))
      val pin = publish(c,index,id,"large",Vector(ProjectionAttribute(AttributeKey.parse("tag"),AttributeValue("raw"))),chunk)
      val address = read.address(index.namespace,pin.id,0).get
      val written = Jdbc.bytes(chunk.text)
      val grid = 1024*1024
      val (proof,plan) = measured(c,"substring(body")(_.proveBody(index.namespace,address,grid))
      val body = proof.get
      assertEquals(body.length,written.length.toLong)
      assertEquals(body.digest,java.security.MessageDigest.getInstance("SHA-256").digest(written).toVector)
      assertEquals(body.inline,None)
      assertEquals(read.bodyWindow(index.namespace,address,body.length,grid,written.length-grid).get.toVector,written.drop(grid).toVector)
      assertEquals(plan.map(_._2).sum,2L)
      println(s"SEARCH RAW BODY bytes=${body.length} slices=$plan")
      val started = System.nanoTime()
      val p = read.field(index.namespace,address,PieceField.Provenance).get
      assertEquals(provenance(p),chunk.provenance)
      val afterProvenance = System.nanoTime()
      val seg = read.field(index.namespace,address,PieceField.Segments).get
      assertEquals(segments(seg),chunk.segments)
      val afterSegments = System.nanoTime()
      println(s"SEARCH DECODED FIELDS provenance=${p.length}/${(afterProvenance-started)/1000000L} segments=${seg.length}/${(afterSegments-afterProvenance)/1000000L}")
    }
  }

  test("the admitted provenance decoder refuses an extra field rather than truncating it") {
    val bytes = Jdbc.bytes("[\"piece\",null,null,null,1]")
    assertEquals(intercept[RetrievalError](provenance(bytes)).reason,Some(UnavailableReason.Incomplete))
  }

  test("physical admission lookup returns an actual edge even when its account is disabled") {
    fixture { (c,index,read) =>
      val ns = index.namespace
      val u = index.on(c)
      val account = "owner-\u0000😀"
      val group = "group-λ"
      u.setAdmissionEnabled(account,true)
      u.setAdmissionMembership(account,group,true)
      u.setAdmissionEnabled(account,false)
      val expected = u.admissionMemberships(None,16).rows
      val table = Members
      val at = Jdbc.one(c,s"SELECT ctid::text FROM $table WHERE namespace=?",Jdbc.key(ns))(_.getString(1)).get
      val Array(block,slot) = at.drop(1).dropRight(1).split(','): @unchecked
      val low = Tuple(block.toLong,0)
      val high = Tuple(block.toLong+1,0)
      Jdbc.exec(c,"SET LOCAL enable_seqscan=off")
      val (range,plan) = measured(c,"ORDER BY ctid")(_.admissionRange(ns,true,low,high,32))
      assert(plan.nonEmpty && plan.forall(_._1=="Tid Range Scan"))
      println(s"SEARCH ADMISSION SEEK executor/buffers=$plan")
      val rows = range.filter(_.account.nonEmpty)
      assertEquals(rows.map(x => AdmissionEdge(x.account.get,x.group.get)),expected)
      assertEquals(rows.flatMap(x => read.admissionAt(ns,true,x.tuple)),rows)
      assert(u.admissionAccounts(None,16).rows.isEmpty)
    }
  }
}

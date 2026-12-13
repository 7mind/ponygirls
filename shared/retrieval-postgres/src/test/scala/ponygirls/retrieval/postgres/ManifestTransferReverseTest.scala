package ponygirls.retrieval.postgres

import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.{Files, Path}
import java.sql.{Connection, DriverManager, PreparedStatement}
import java.util.UUID
import scala.collection.mutable.ArrayBuffer
import scala.util.Using
import io.circe.Json
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

final class ManifestTransferReverseTest extends munit.FunSuite {
  import Jdbc.*
  import ManifestTransferReverse.*
  import ManifestTransferSearch.{Accounts, Charge, Descriptions, Heads, Lives, Members, Pairs, Parts, Pieces, Ranges, Stages, Tuple, Verified, Versions}

  private val Carried = "pony_retrieval_mf_carried_appends"
  private val PairPages = "pony_retrieval_mf_pair_pages"
  private val Primary = "reverse-test"
  private val Foreign = "reverse-foreign"
  private val Missing = "absent-namespace"
  private val Authority = ManifestAuthority("offline-reverse-test",None)
  private val Attr = AttributeKey.parse("tag")
  private val Attribute = ProjectionAttribute(Attr,AttributeValue("λ\u0000😀"))
  private val Content = InputChunk.withSegments("chunk\u0000😀","retained text",ChunkProvenance("text",None,None,None),Vector("word"))
  private val One = StageProgress.append(StageProgress.Empty,Content,None)
  private val A = UUID.fromString("2a000000-0000-0000-0000-000000000001")
  private val B = UUID.fromString("3a000000-0000-0000-0000-000000000001")
  private val Extra = UUID.fromString("fa000000-0000-0000-0000-000000000001")
  private val Late = "ffffffff-ffff-ffff-ffff-ffffffffffff"
  private val OrphanPart = "ffffffff-ffff-ffff-ffff-fffffffffffe"
  private val Unnamed = "ffffffff-ffff-ffff-ffff-fffffffffffd"
  private val Digest = StageProgress.Empty.digest
  private val SyntheticBinding = Vector[Byte](0, 1, -127, -1)
  private val TidBlock = "split_part(ltrim(ctid::text,'('),',',1)::bigint"
  private val TidSlot = "split_part(rtrim(ctid::text,')'),',',2)::int"

  private class Meter extends Charge {
    var visits = Vector.empty[Int]
    def visit(maxRows: Int): Unit = visits :+= maxRows
    def allocate(bytes: Long): Unit = ()
  }
  private final class Fixture(val c: Connection, val schema: String) {
    val main = index(Primary)
    val foreign = index(Foreign)
    def index(ns: String): PostgresRetrieval = {
      val made = PostgresRetrieval.manifest(ns,None,32,None)
      made.initialize(c)
      ManifestNamespace.bind(c,made)
      made
    }
    def table(name: String): String = s"\"$schema\".\"$name\""
    def reader(m: Charge = new Meter): Reader = new Reader(c,table,m)
    def write[A](run: => A): A = {
      exec(c,s"SET LOCAL search_path TO $schema,public")
      val v = run
      c.commit()
      v
    }
    def read[A](run: => A): A = {
      exec(c,"SET TRANSACTION READ ONLY")
      try run finally c.rollback()
    }
    def insert(sql: String,args: Value*): Unit = assertEquals(exec(c,sql,args*),1)
  }
  private def fixture(test: Fixture => Unit): Unit = {
    val url = PostgresBackend.url
    val root = sys.env.get("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT").map(Path.of(_))
    root match {
      case Some(p) =>
        require(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/chronicle"))
        require(Files.readString(p.resolve(".owned-test-only")).linesIterator.contains(s"ponygirls-owned-chronicle-postgres-test-v1 $url"))
      case None => require(url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/(postgres|retrieval)"))
    }
    Using.resource(DriverManager.getConnection(url,"postgres",root.fold("")(_ => "chronicle-test-password"))) { c =>
      c.setAutoCommit(false)
      val data = one(c,"SHOW data_directory")(r => Path.of(r.getString(1)).toRealPath()).get
      require(data.getFileName.toString == "data" && root.fold {
        val name = data.getParent.getFileName.toString
        name.startsWith("retrieval-pg.") || name.startsWith("shared-jvm-pg.")
      }(p => data.getParent == p.toRealPath()),"unowned PostgreSQL fixture")
      val schema = "reverse_census_" + UUID.randomUUID().toString.replace("-","")
      try {
        exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
        exec(c,s"CREATE SCHEMA $schema")
        exec(c,s"SET LOCAL search_path TO $schema,public")
        val f = new Fixture(c,schema)
        c.commit()
        test(f)
      } finally {
        c.rollback()
        exec(c,s"DROP SCHEMA IF EXISTS $schema CASCADE")
        c.commit()
      }
    }
  }

  private case class Published(pin: ManifestPin, spec: StageSpec, root: String)
  private def publish(f: Fixture, id: UUID, version: String, pieces: Boolean, parent: Option[ManifestPin]): Published =
    PostgresRetrieval.joint(f.c,List(f.main)) { joint =>
      val u = joint.view(f.main)
      val source = id.toString
      val current = u.incarnation(source)
      val live = if (current.live) current else u.createIncarnation(source,current)(true)
      val expected = u.manifestHead(source)
      val t = u.beginDescription(DescriptionSpec(source,live,DescriptionTarget.Install(version,expected,Set("owner")),
        "description-"+version,ManifestDescription(Vector.empty,Set("label"),true,false,None),1))
      u.appendDescription(t,0,Vector(Attribute))
      val progress = if (pieces) One else StageProgress.Empty
      val spec = StageSpec(source,live,version,expected,Authority,LexicalRule.id,ManifestMode.WordsOnly,progress.next,
        t,Set("owner"),Some("owner"),parent,progress.digest,None)
      val stage = u.beginStage(spec)(Some(Authority))
      if (pieces) {
        val part = parent.fold[StagePart](StagePart.Chunks(0,Vector(Content),Vector(None)))(_ => StagePart.Carried(0,1,0))
        assertEquals(u.stagePart(stage,part)(Some(Authority)),progress)
      }
      u.sealStage(stage,progress,0)(Some(Authority))
      val pin = u.installStage(stage)(Some(Authority))
      val root = one(f.c,s"SELECT root FROM $Heads WHERE namespace=? AND source_id=?",key(Primary),key(source))(_.getString(1)).get
      Published(pin,spec,root)
    }

  private case class Corpus(old: Published, child: Published, empty: Published, originalPart: String) {
    val sourceEpoch = child.spec.incarnation.epoch
    val emptyEpoch = empty.spec.incarnation.epoch
    def vk(p: Published): VersionKey = (key(p.spec.source),p.spec.incarnation.epoch,RetrievalChecks.hash(p.spec.version))
    val extraVersion: VersionKey = (key(Extra.toString),10L,RetrievalChecks.hash("uninstalled"))
  }
  private def setup(f: Fixture): Corpus = f.write {
    val c = f.c
    val ns = key(Primary)
    val old = publish(f,A,"old",true,None)
    val child = publish(f,A,"child",true,Some(old.pin))
    val empty = publish(f,B,"empty",false,None)
    val oldPart = one(c,s"SELECT part FROM $Ranges WHERE namespace=? AND token=? AND first=0",ns,old.pin.id)(_.getString(1)).get
    val fixture = Corpus(old,child,empty,oldPart)
    f.insert(s"INSERT INTO $Versions VALUES (?,?,?,?,?,?,false)",ns,fixture.extraVersion._1,fixture.extraVersion._2,fixture.extraVersion._3,
      SyntheticBinding.toArray,Late)
    f.insert(s"""INSERT INTO $Stages(namespace,token,source_id,epoch,spec,policy_epoch,description,digest,checked_digest,parent_pin)
      SELECT namespace,?,source_id,epoch,spec,policy_epoch,description,?,?,? FROM $Stages WHERE namespace=? AND token=?""",
      Late,Digest,Digest,child.pin.id,ns,child.pin.id)
    f.insert(s"INSERT INTO $Parts VALUES (?,?,1,?)",ns,OrphanPart,One.digest)
    f.insert(s"INSERT INTO $Ranges VALUES (?,?,5,1,?,0,?,NULL)",ns,Late,oldPart,One.digest)
    f.insert(s"INSERT INTO $Ranges VALUES (?,?,8,1,?,0,?,NULL)",ns,child.pin.id,oldPart,One.digest)
    f.insert(s"INSERT INTO $Carried VALUES (?,?,5,1,0,?)",ns,Late,One.digest)
    f.insert(s"""INSERT INTO $Pieces(namespace,part,slot,chunk_id,body,provenance,offered,segments,terms,frequencies,lex_keys,
      plain_starts,plain_places,parts_starts,parts_places,legacy_tie,tie_ordinal)
      SELECT namespace,part,4,?,body,provenance,offered,segments,terms,frequencies,lex_keys,
      plain_starts,plain_places,parts_starts,parts_places,true,NULL FROM $Pieces WHERE namespace=? AND part=? AND slot=0""",
      key("past declared count"),ns,oldPart)
    f.insert(s"INSERT INTO $Verified VALUES (?,?,5,?)",ns,child.pin.id,key("past final frontier"))
    f.insert(s"INSERT INTO $Verified VALUES (?,?,0,?)",ns,empty.pin.id,key("past empty frontier"))
    f.insert(s"""INSERT INTO $Descriptions(namespace,root,source_id,epoch,policy_epoch,pair_count,audience,eligible,archived,retired,drained)
      VALUES (?,?,?,10,0,0,'{}',false,true,true,true)""",ns,Late,key(Extra.toString))
    f.insert(s"INSERT INTO $Pairs VALUES (?,?,9,?,?)",ns,Unnamed,Attr.value,bytes("unnamed pair\u0000😀"))
    f.insert(s"INSERT INTO $PairPages VALUES (?,?,9,1)",ns,Unnamed)
    f.insert(s"""INSERT INTO $Heads SELECT namespace,?,?,10,token,version,root,owner_keys,admission_owner,profile,space,chunk_count,digest
      FROM $Heads WHERE namespace=? AND source_id=?""",key(Extra.toString),bytes(Extra.toString),ns,key(A.toString))
    f.insert(s"INSERT INTO $Lives VALUES (?,?,10,false)",ns,key(Extra.toString))
    fixture
  }

  private case class Leaf(kind: String, visits: Long, buffers: Long)
  private def proxy[T](clazz: Class[T])(handle: (Method,Array[Object]) => Object): T =
    clazz.cast(Proxy.newProxyInstance(clazz.getClassLoader,Array[Class[?]](clazz),(_,m,a) => handle(m,a)))
  private def call(target: Object, m: Method, args: Array[Object]): Object =
    try m.invoke(target,Option(args).getOrElse(Array.empty[Object])*) catch { case e: InvocationTargetException => throw e.getCause }
  private def observe(f: Fixture, watched: String => Boolean)(execute: (String,PreparedStatement => Unit) => Unit): Connection =
    proxy(classOf[Connection]) { (method,args) =>
      val result = call(f.c,method,args)
      if (method.getName != "prepareStatement" || !watched(args(0).toString)) result
      else {
        val sql = args(0).toString
        val statement = result.asInstanceOf[PreparedStatement]
        val bindings = ArrayBuffer.empty[(Method,Array[Object])]
        proxy(classOf[PreparedStatement]) { (m,a) =>
          if (m.getName.startsWith("set")) bindings += ((m,a.clone()))
          if (m.getName == "executeQuery") execute(sql,p => bindings.foreach((set,values) => call(p,set,values)))
          call(statement,m,a)
        }
      }
    }
  private def measured[A](f: Fixture, label: String, watch: String => Boolean)(run: Reader => A): (A,Vector[Leaf]) = {
    val leaves = Vector.newBuilder[Leaf]
    val c = observe(f,watch) { (sql,bind) =>
      Using.resource(f.c.prepareStatement("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+sql)) { explain =>
        bind(explain)
        Using.resource(explain.executeQuery()) { result =>
          assert(result.next())
          val json = io.circe.parser.parse(result.getString(1)).toOption.get
          println(s"REVERSE PLAN $label $sql ${json.noSpaces}")
          def nodes(node: Json): Vector[Leaf] = {
            val h = node.hcursor
            val children = h.get[Vector[Json]]("Plans").getOrElse(Vector.empty)
            if (children.nonEmpty) children.flatMap(nodes)
            else {
              def count(name: String) = h.get[Long](name).getOrElse(0L)
              val actual = count("Actual Rows")+count("Rows Removed by Filter")+count("Rows Removed by Index Recheck")
              Vector(Leaf(h.get[String]("Node Type").toOption.get,actual*count("Actual Loops"),
                count("Shared Hit Blocks")+count("Shared Read Blocks")+count("Local Hit Blocks")))
            }
          }
          leaves ++= nodes(json.asArray.get.head.hcursor.downField("Plan").focus.get)
        }
      }
    }
    (run(new Reader(c,f.table,new Meter)),leaves.result())
  }

  private def walk[K,A](read: (String,Option[Cursor[K]],Int) => Vector[A], at: A => Cursor[K], expected: Vector[K]): Vector[A] = {
    def loop(after: Option[Cursor[K]], rest: Vector[K]): Vector[A] = {
      val found = read(Primary,after,1)
      rest.headOption match {
        case None => assertEquals(found.size,0); Vector.empty
        case Some(next) =>
          assertEquals(found.map(x => at(x).key),Vector(next))
          found ++ loop(found.headOption.map(at),rest.tail)
      }
    }
    assertEquals(read(Missing,None,1).size,0)
    loop(None,expected)
  }
  private def incomplete(run: => Any): Unit =
    assertEquals(intercept[RetrievalError](run).reason,Some(UnavailableReason.Incomplete))

  test("every native population walks stored keys and values, including clipped frontiers and unattached rows") {
    fixture { f =>
      val p = setup(f)
      val (old,child,empty) = (p.old,p.child,p.empty)
      f.read {
        val r = f.reader()
        val point = new ManifestTransferSearch.Reader(f.c,f.table,new Meter)
        val versions = walk(r.versions,(_: Version).at,Vector(p.vk(old),p.vk(child),p.vk(empty),p.extraVersion).sorted)
        (old :: child :: empty :: Nil).foreach { v =>
          val got = versions.find(_.at.key == p.vk(v)).get
          assertEquals((got.source,got.latest,got.installed),(UUID.fromString(v.spec.source),v.pin.id,true))
          assertEquals(got.binding,ManifestEncoding.encode(ManifestEncoding.binding(v.spec)).toVector)
        }
        val extra = versions.find(_.at.key == p.extraVersion).get
        assertEquals((extra.source,extra.latest,extra.installed,extra.binding),(Extra,Late,false,SyntheticBinding))
        val stages = walk(r.stages,(_: Stage).at,Vector(old.pin.id,child.pin.id,empty.pin.id,Late).sorted)
        assert(stages.find(_.at.key == old.pin.id).exists(s => s.retired && s.sealedVersion && s.root == old.root))
        assert(stages.find(_.at.key == child.pin.id).exists(s => !s.retired && s.appended == One && s.checked == One))
        assert(stages.find(_.at.key == Late).exists(s => s.parent.contains(child.pin.id) && !s.sealedVersion && s.source == A && s.epoch == p.sourceEpoch))
        assertEquals(point.stage(Primary,child.pin.id).map(_.spec),Some(child.spec))
        val ranges = walk(r.ranges,(_: Range[PositionKey]).at,Vector(old.pin.id -> 0,child.pin.id -> 0,child.pin.id -> 8,Late -> 5).sorted)
        val carried = ranges.find(_.at.key == (child.pin.id -> 0)).get
        assertEquals((carried.part,carried.count,carried.partFirst,carried.endDigest,carried.carryDigest),(p.originalPart,1,0,One.digest,Some(One.digest)))
        assertEquals(ranges.find(_.at.key == (Late -> 5)).map(_.part),Some(p.originalPart))
        val nested = walk(r.rangesForToken(_,child.pin.id,_,_),(_: Range[Int]).at,Vector(0,8)).head
        incomplete(r.rangesForToken(Primary,old.pin.id,Some(nested.at),1))
        val appends = walk(r.carriedAppends,(_: CarriedAppend).at,Vector(child.pin.id -> 0,Late -> 5).sorted)
        assertEquals(appends.map(x => (x.count,x.parentFirst,x.endDigest)),Vector.fill(2)((1,0,One.digest)))
        incomplete(r.ranges(Primary,Some(appends.head.at),1))
        val parts = walk(r.parts,(_: Part).at,Vector(p.originalPart,OrphanPart).sorted)
        assertEquals(parts.map(x => x.count -> x.digest),Vector.fill(2)(1 -> One.digest))
        val pieces = walk(r.pieces,(_: Piece).at,Vector(p.originalPart -> 0,p.originalPart -> 4))
        assertEquals(pieces.map(x => (x.id,x.legacyTie,x.tieOrdinal)),Vector((Content.id,false,None),("past declared count",true,None)))
        val verified = walk(r.verified,(_: Verification[PositionKey]).at,
          Vector(old.pin.id -> 0,child.pin.id -> 0,child.pin.id -> 5,empty.pin.id -> 0).sorted)
        assertEquals(verified.find(_.at.key == (child.pin.id -> 5)).map(_.id),Some("past final frontier"))
        assertEquals(walk(r.verifiedForToken(_,empty.pin.id,_,_),(_: Verification[Int]).at,Vector(0)).map(_.id),Vector("past empty frontier"))
        val desc = walk(r.descriptions,(_: Description).at,Vector(old.root,child.root,empty.root,Late).sorted)
        assert(desc.find(_.at.key == old.root).exists(x => x.source == A && x.retired && !x.drained))
        assert(desc.find(_.at.key == child.root).exists(x => x.assigned.contains(child.pin.id) && x.count == 1 && x.appended == 1))
        assert(desc.find(_.at.key == Late).exists(x => x.source == Extra && x.epoch == 10L && x.assigned.isEmpty && x.drained))
        assertEquals(point.description(Primary,child.root).map(_.count),Some(1))
        val pairs = Vector(old.root -> 0,child.root -> 0,empty.root -> 0,Unnamed -> 9).sorted
        assertEquals(walk(r.pairs,(_: Pair).at,pairs).map(x => x.value),pairs.map { (root,_) =>
          if (root == Unnamed) ProjectionAttribute(Attr,AttributeValue("unnamed pair\u0000😀")) else Attribute
        })
        assertEquals(walk(r.pairPages,(_: PairPage).at,pairs).map(_.count),Vector.fill(4)(1))
        // B is after A in UUID order but before it in the stored text PK.
        val ids = Vector(B,A,Extra)
        val heads = walk(r.heads,(_: Head).at,ids.map(x => key(x.toString)))
        assertEquals(heads.map(x => x.source -> x.epoch),Vector(B -> p.emptyEpoch,A -> p.sourceEpoch,Extra -> 10L))
        assertEquals(point.head(Primary,A).map(_.pin),Some(child.pin))
        assertEquals(walk(r.lives,(_: Life).at,ids.map(x => key(x.toString))).map(x => x.source -> x.incarnation),
          Vector(B -> empty.spec.incarnation,A -> child.spec.incarnation,Extra -> Incarnation(10L,false)))
        incomplete(r.heads(Foreign,Some(heads.head.at),1))
        incomplete(r.heads(Primary,None,MaxPage+1))
        incomplete(r.heads(Primary,None,0))
      }
    }
  }

  private val LogicalStatement: String => Boolean = s => s.contains(" ORDER BY ") && s.endsWith(" LIMIT ?")
  private val PointStatement: String => Boolean = _.endsWith(" WHERE ctid=?::tid")

  private def seekPlans[K,A](f: Fixture,label: String,read: Reader => (String,Option[Cursor[K]],Int) => Vector[A],at: A => Cursor[K],
    last: Cursor[K], penultimate: Cursor[K], limit: Int): Unit = {
    Vector("early" -> None,"late" -> Some(penultimate),"eof" -> Some(last)).foreach { (seek,after) =>
      val (result,plan) = measured(f,s"$label/$seek",LogicalStatement)(r => read(r)(Primary,after,limit))
      assertEquals(plan.size,2)
      assert(plan.forall(p => Set("Index Scan","Index Only Scan")(p.kind) && p.visits == result.size.toLong))
      if (seek == "late") assertEquals(result.map(x => at(x).key),Vector(last.key))
      if (seek == "eof") assertEquals(result.size,0)
    }
  }

  test("early, late and EOF seek plans do not walk the earlier prefix below LIMIT") {
    fixture { f =>
      val p = setup(f)
      val c = f.c
      case class Check(run: (String, Int) => Unit)
      def prepare[K,A](label: String, read: Reader => (String,Option[Cursor[K]],Int) => Vector[A], at: A => Cursor[K]): Check = {
        val seed = read(f.reader())(Primary,None,MaxPage)
        assert(seed.size >= 2)
        val anchors = seed.takeRight(2).map(at)
        Check((phase,limit) => seekPlans(f,s"$phase/$label",read,at,anchors.last,anchors.head,limit))
      }
      val checks = f.read {
        Vector(
          prepare("versions",_.versions,(_: Version).at), prepare("stages",_.stages,(_: Stage).at),
          prepare("ranges",_.ranges,(_: Range[PositionKey]).at),
          prepare("ranges-token",r => r.rangesForToken(_,p.child.pin.id,_,_),(_: Range[Int]).at), prepare("carried",_.carriedAppends,(_: CarriedAppend).at),
          prepare("parts",_.parts,(_: Part).at), prepare("pieces",_.pieces,(_: Piece).at),
          prepare("verified",_.verified,(_: Verification[PositionKey]).at), prepare("desc",_.descriptions,(_: Description).at),
          prepare("pairs",_.pairs,(_: Pair).at), prepare("pair-pages",_.pairPages,(_: PairPage).at),
          prepare("heads",_.heads,(_: Head).at), prepare("lives",_.lives,(_: Life).at),
          prepare("verified-token",r => r.verifiedForToken(_,p.child.pin.id,_,_),(_: Verification[Int]).at))
      }
      f.read { checks.foreach(_.run("short",1)) }
      f.write {
        val ns = key(Primary)
        val id = key(A.toString)
        val n = 384
        val prior = s"generate_series(1,$n) AS i"
        val anchor = "'00000000-0000-0000-0000-'||lpad(i::text,12,'0')"
        val sourceAnchor = "'3a400000-0000-0000-0000-'||lpad(i::text,12,'0')"
        def encoded(sql: String): String = s"translate(rtrim(encode(convert_to($sql,'UTF8'),'base64'),'='),'+/','-_')"
        def plant(statement: String,args: Value*): Unit = assertEquals(exec(c,statement,args*),n)
        plant(s"""INSERT INTO $Versions SELECT namespace,${encoded(sourceAnchor)},epoch,version_key,binding,latest,false
          FROM $Versions CROSS JOIN $prior WHERE namespace=? AND source_id=? AND version_key=?""",ns,id,p.vk(p.child)._3)
        plant(s"""INSERT INTO $Stages(namespace,token,source_id,epoch,spec,policy_epoch,description,digest,checked_digest)
          SELECT namespace,$anchor,source_id,epoch,spec,policy_epoch,description,digest,checked_digest
          FROM $Stages CROSS JOIN $prior WHERE namespace=? AND token=?""",ns,p.child.pin.id)
        plant(s"""INSERT INTO $Ranges SELECT namespace,token,-i,count,part,part_first,end_digest,carry_digest
          FROM $Ranges CROSS JOIN $prior WHERE namespace=? AND token=? AND first=0""",ns,p.child.pin.id)
        plant(s"""INSERT INTO $Carried SELECT namespace,token,-i,count,parent_first,end_digest
          FROM $Carried CROSS JOIN $prior WHERE namespace=? AND token=? AND first=0""",ns,p.child.pin.id)
        plant(s"""INSERT INTO $Parts SELECT namespace,$anchor,count,digest
          FROM $Parts CROSS JOIN $prior WHERE namespace=? AND part=?""",ns,p.originalPart)
        val copyPiece = "slot,chunk_id,body,provenance,offered,segments,terms,frequencies,lex_keys,plain_starts,plain_places,parts_starts,parts_places"
        plant(s"""INSERT INTO $Pieces(namespace,part,$copyPiece) SELECT namespace,$anchor,$copyPiece
          FROM $Pieces CROSS JOIN $prior WHERE namespace=? AND part=? AND slot=0""",ns,p.originalPart)
        plant(s"""INSERT INTO $Verified SELECT namespace,token,-i,${encoded("'prefix-'||i::text")}
          FROM $Verified CROSS JOIN $prior WHERE namespace=? AND token=? AND ordinal=0""",ns,p.child.pin.id)
        plant(s"""INSERT INTO $Descriptions(namespace,root,source_id,epoch,policy_epoch,pair_count,audience,eligible,archived)
          SELECT namespace,$anchor,source_id,epoch,policy_epoch,pair_count,audience,eligible,archived
          FROM $Descriptions CROSS JOIN $prior WHERE namespace=? AND root=?""",ns,p.child.root)
        plant(s"""INSERT INTO $Pairs SELECT namespace,$anchor,ordinal,key,value
          FROM $Pairs CROSS JOIN $prior WHERE namespace=? AND root=? AND ordinal=0""",ns,p.child.root)
        plant(s"""INSERT INTO $PairPages SELECT namespace,$anchor,first,count
          FROM $PairPages CROSS JOIN $prior WHERE namespace=? AND root=? AND first=0""",ns,p.child.root)
        plant(s"""INSERT INTO $Heads SELECT namespace,${encoded(sourceAnchor)},convert_to($sourceAnchor,'UTF8'),epoch,token,version,root,
          owner_keys,admission_owner,profile,space,chunk_count,digest
          FROM $Heads CROSS JOIN $prior WHERE namespace=? AND source_id=?""",ns,id)
        plant(s"""INSERT INTO $Lives SELECT namespace,${encoded(sourceAnchor)},epoch,false
          FROM $Lives CROSS JOIN $prior WHERE namespace=? AND source_id=?""",ns,id)
        plant(s"UPDATE $Lives SET epoch=epoch+1 WHERE namespace=? AND source_id<?",ns,key(B.toString))
      }
      f.read { checks.foreach(_.run("grown",MaxPage)) }
    }
  }

  test("an exact donor address reads the stored slice, not its preceding prefix or another namespace") {
    fixture { f =>
      val p = setup(f)
      val token = UUID.randomUUID().toString
      val count = 384
      val slice = 3
      val grid = 4
      val offset = 1
      val commitment = RetrievalChecks.hash("the donor slice's stored commitment")
      f.write {
        val ns = key(Primary)
        assertEquals(exec(f.c,s"UPDATE $Parts SET count=? WHERE namespace=? AND part=?",offset+slice,ns,p.originalPart),1)
        assertEquals(exec(f.c,s"""INSERT INTO $Ranges
          SELECT ?,?,i*?, ?,?,?,?,? FROM generate_series(0,?) AS i""",
          ns,token,grid,slice,p.originalPart,offset,One.digest,commitment,count-1),count)
      }
      f.read {
        List("early" -> 0,"middle" -> ((count/2)*grid+1),"late" -> ((count-1)*grid+slice-1)).foreach { (label,ordinal) =>
          val (result,plan) = measured(f,s"address/$label",LogicalStatement)(_.rangeAt(Primary,token,ordinal))
          val row = result.get
          assertEquals((row.at.key,row.part,row.partFirst,row.count,row.endDigest,row.carryDigest),
            (ordinal/grid*grid,p.originalPart,offset,slice,One.digest,Some(commitment)))
          assertEquals(plan.size,2)
          assert(plan.forall(p => Set("Index Scan","Index Only Scan")(p.kind) && p.visits == 1L))
        }
        val r = f.reader()
        assertEquals(r.rangeAt(Primary,token,slice),None)
        assertEquals(r.rangeAt(Primary,token,count*grid),None)
        assertEquals(r.rangeAt(Foreign,token,0),None)
      }
    }
  }

  test("exact registry, restore and request facts read one stored row by its full key") {
    fixture { f =>
      val p = setup(f)
      f.write(assertEquals(exec(f.c,s"UPDATE $Stages SET restore_binding=? WHERE namespace=? AND token=?",SyntheticBinding.toArray,key(Primary),Late),1))
      f.read {
        val source = UUID.fromString(p.old.spec.source)
        val reads = List[(String,Reader => Any)](
          "version" -> (_.versionAt(Primary,source,p.sourceEpoch,p.old.spec.version)),
          "restore" -> (_.restoreBound(Primary,p.old.pin.id)),
          "request" -> (_.requestKey(Primary,p.old.root)))
        reads.foreach { (label,read) =>
          val (_,plan) = measured(f,s"point/$label",_.contains("FROM ONLY"))(read)
          assertEquals(plan.size,2)
          assert(plan.forall(l => Set("Index Scan","Index Only Scan")(l.kind) && l.visits == 1L))
        }
        val r = f.reader()
        assertEquals(r.versionAt(Primary,source,p.sourceEpoch,p.old.spec.version).map(x => (x.latest,x.installed)),Some((p.old.pin.id,true)))
        assertEquals(r.versionAt(Primary,source,p.sourceEpoch,"uninstalled"),None)
        assertEquals(r.versionAt(Primary,source,p.sourceEpoch+1,p.old.spec.version),None)
        assertEquals(r.versionAt(Foreign,source,p.sourceEpoch,p.old.spec.version),None)
        assertEquals(r.restoreBound(Primary,p.old.pin.id),Some(false))
        assertEquals(r.restoreBound(Primary,Late),Some(true))
        assertEquals(r.restoreBound(Primary,Unnamed),None)
        assertEquals(r.restoreBound(Foreign,p.old.pin.id),None)
        assertEquals(r.requestKey(Primary,p.old.root),Some(Some(RetrievalChecks.hash("description-old"))))
        assertEquals(r.requestKey(Primary,Late),Some(None))
        assertEquals(r.requestKey(Primary,Unnamed),None)
        assertEquals(r.requestKey(Foreign,p.old.root),None)
      }
    }
  }

  test("layout, malformed encoding and a late byte refusal never turn into short pages") {
    fixture { f =>
      val p = setup(f)
      val c = f.c
      incomplete(f.reader().parts(Primary,None,1)) // a write transaction cannot attest a checked read
      c.rollback()
      f.write {
        f.insert(s"UPDATE $Versions SET binding=convert_to(repeat('z',1048576),'UTF8') WHERE namespace=? AND source_id=?",
          key(Primary),p.extraVersion._1)
      }
      f.read {
        val sent = ArrayBuffer.empty[String]
        val tracked = observe(f,LogicalStatement)((sql,_) => sent += sql)
        val meter = new Meter {
          override def allocate(n: Long): Unit = if (n > 65536) throw RetrievalError("fixture-budget","fixture exhausted")
        }
        val e = intercept[RetrievalError](new Reader(tracked,f.table,meter).versions(Primary,None,MaxPage))
        assertEquals(e.code,"fixture-budget")
        assertEquals(sent.size,1)
        assertEquals(meter.visits.takeRight(1),Vector(MaxPage))
      }
      f.write {
        f.insert(s"UPDATE $Pieces SET chunk_id='%%%' WHERE namespace=? AND part=? AND slot=4",key(Primary),p.originalPart)
        f.insert(s"UPDATE $Heads SET raw_source=? WHERE namespace=? AND source_id=?",bytes(B.toString),key(Primary),key(A.toString))
        exec(c,s"ALTER INDEX ${Parts}_pkey RENAME TO displaced_part_key")
      }
      f.read {
        val probes = ArrayBuffer.empty[String]
        val tracked = observe(f,LogicalStatement)((sql,_) => probes += sql)
        incomplete(new Reader(tracked,f.table,new Meter).parts(Primary,None,1))
        assertEquals(probes.size,0)
        incomplete(new Reader(c,identity,new Meter).lives(Primary,None,1))
        val r = f.reader()
        val at = r.pieces(Primary,None,1).head.at
        incomplete(r.pieces(Primary,Some(at),1))
        // The separate admitted head point read checks raw-source agreement.
        incomplete(new ManifestTransferSearch.Reader(c,f.table,new Meter).head(Primary,A))
      }
    }
  }

  test("an unvalidated account constraint cannot hide a stored matching NULL") {
    fixture { f =>
      val c = f.c
      f.write { f.insert(s"INSERT INTO $Accounts VALUES (?,?)",key(Primary),bytes("keeps-first-page")) }
      val heap = f.read { f.reader().captureAdmissionHeap(false) }
      val at = f.write {
        exec(c,s"ALTER TABLE $Accounts ALTER COLUMN account DROP NOT NULL")
        val tuple = one(c,s"INSERT INTO $Accounts VALUES (?,NULL) RETURNING $TidBlock,$TidSlot",key(Primary)) { r =>
          Tuple(r.getLong(1),r.getInt(2))
        }.get
        exec(c,s"ALTER TABLE $Accounts ADD CONSTRAINT account_nn NOT NULL account NOT VALID")
        tuple
      }
      assert(at.block < heap.blocks)
      f.read {
        val probes = ArrayBuffer.empty[String]
        val tracked = observe(f,PointStatement)((sql,_) => probes += sql)
        val r = new Reader(tracked,f.table,new Meter)
        incomplete(r.admissionAt(Primary,false,heap,at))
        incomplete(r.admissions(Primary,false,heap,None,1))
        incomplete(r.captureAdmissionHeap(false))
        assertEquals(probes.size,0)
      }
    }
  }

  test("a cursor refuses a key collation change before the resumed seek") {
    fixture { f =>
      val c = f.c
      val lower = "10000000-0000-0000-0000-000000000000"
      val higher = "2aaaaaaa-0000-0000-0000-000000000000"
      f.write {
        f.insert(s"INSERT INTO $PairPages VALUES (?,?,0,1)",key(Primary),lower)
        f.insert(s"INSERT INTO $PairPages VALUES (?,?,0,1)",key(Primary),higher)
      }
      val cursor = f.read {
        val r = f.reader()
        val first = r.pairPages(Primary,None,1).head.at
        assertEquals(first.key,lower -> 0)
        assertEquals(r.pairPages(Primary,Some(first),1).map(_.at.key),Vector(higher -> 0))
        first
      }
      f.write {
        exec(c,"CREATE COLLATION rev_numeric (provider=icu,locale='und-u-kn-true')")
        exec(c,s"ALTER TABLE $PairPages ALTER COLUMN root TYPE text COLLATE rev_numeric")
      }
      f.read {
        val probes = ArrayBuffer.empty[String]
        val tracked = observe(f,LogicalStatement)((sql,_) => probes += sql)
        incomplete(new Reader(tracked,f.table,new Meter).pairPages(Primary,Some(cursor),1))
        assertEquals(probes.size,0)
      }
    }
  }

  test("a virtual range field cannot allocate in the sizing statement") {
    fixture { f =>
      setup(f)
      f.write {
        exec(f.c,s"ALTER TABLE $Ranges DROP COLUMN carry_digest")
        exec(f.c,s"ALTER TABLE $Ranges ADD COLUMN carry_digest text GENERATED ALWAYS AS (repeat('x',1048576+count)) VIRTUAL")
      }
      f.read {
        val probes = ArrayBuffer.empty[String]
        val tracked = observe(f,LogicalStatement)((sql,_) => probes += sql)
        val meter = new Meter {
          override def allocate(n: Long): Unit = if (n > 65536) throw RetrievalError("fixture-budget","fixture exhausted")
        }
        incomplete(new Reader(tracked,f.table,meter).ranges(Primary,None,1))
        assertEquals(probes.size,0)
      }
    }
  }

  test("exact physical windows advance over foreign rows and holes, and reject stale heap witnesses") {
    fixture { f =>
      val c = f.c
      val ns = key(Primary)
      val foreign = key(Foreign)
      val first = "first-λ"
      val last = "late-😀"
      val disabled = "disabled-λ"
      val group = "group-😀"
      f.read {
        val r = f.reader()
        for (member <- Vector(false,true)) {
          val heap = r.captureAdmissionHeap(member)
          val empty = r.admissions(Missing,member,heap,None,1)
          assert(empty.eof && empty.rows.isEmpty)
        }
      }
      val witnesses = f.write {
        PostgresRetrieval.joint(c,List(f.main,f.foreign)) { j =>
          val a = j.view(f.main)
          val b = j.view(f.foreign)
          a.setAdmissionEnabled(first,true)
          a.setAdmissionEnabled(disabled,true)
          a.setAdmissionMembership(disabled,group,true)
          a.setAdmissionEnabled(disabled,false)
          for (i <- 1 to 12) {
            b.setAdmissionEnabled(s"foreign-$i",true)
            b.setAdmissionMembership(s"foreign-$i",group,true)
            if (i % 3 == 0) {
              a.setAdmissionEnabled(s"main-$i",true)
              a.setAdmissionMembership(s"main-$i",group,true)
            }
          }
        }
        Vector(Accounts,Members).map { table =>
          // Force a heap page that retains no visible tuples (without filling the later free hole).
          exec(c,s"ALTER TABLE $table ALTER COLUMN account SET STORAGE PLAIN")
          def padding(i: Int): String = s"padding-$i-" + ("x" * 6800)
          val columns = if (table == Members) ",group_key" else ""
          val groupSql = if (table == Members) ",convert_to('group','UTF8')" else ""
          for (i <- 1 to 3) f.insert(s"INSERT INTO $table(namespace,account$columns) VALUES (?,?$groupSql)",foreign,bytes(padding(i)))
          f.insert(s"INSERT INTO $table(namespace,account$columns) VALUES (?,?$groupSql)",ns,bytes(last))
          val block = one(c,s"SELECT $TidBlock FROM $table WHERE namespace=? AND account=?",foreign,bytes(padding(2)))(_.getLong(1)).get
          f.insert(s"DELETE FROM $table WHERE namespace=? AND account=?",foreign,bytes(padding(2)))
          assertEquals(one(c,s"SELECT count(*) FROM $table WHERE $TidBlock=?",block)(_.getLong(1)),Some(0L))
          val hidden = one(c,s"SELECT $TidBlock,$TidSlot FROM $table WHERE namespace=? AND account=?",foreign,bytes("foreign-1"))(
            r => Tuple(r.getLong(1),r.getInt(2))).get
          table -> (block,hidden)
        }.toMap
      }
      for (member <- Vector(false,true)) {
        val name = if (member) Members else Accounts
        val (emptyBlock,hidden) = witnesses(name)
        val (heap,firstCursor) = f.read {
          val r = f.reader()
          val heap = r.captureAdmissionHeap(member)
          val (page,plans) = measured(f,s"$name/early",PointStatement)(_.admissions(Primary,member,heap,None,1))
          assert(plans.nonEmpty && plans.forall(_.kind == "Tid Scan"))
          (heap,page)
        }
        val (target,terminal) = f.read {
          val meter = new Meter
          val r = f.reader(meter)
          val found = ArrayBuffer.from(firstCursor.rows)
          var cursor = firstCursor.through
          var eof = false
          var crossedEmptyBlock = false
          var crossedForeignSlot = false
          // Stop at the captured horizon, with an explicit EOF read after the last block.
          while (!eof && cursor.next.block <= heap.blocks) {
            val prev = cursor.next
            val before = meter.visits.size
            val cut = if (prev.block == hidden.block && prev.slot <= hidden.slot) 1 else MaxPage
            val page = r.admissions(Primary,member,heap,Some(cursor),cut)
            if (prev == hidden) {
              assert(page.rows.isEmpty && !page.eof)
              crossedForeignSlot = true
            }
            val data = meter.visits.drop(before).drop(2) // mode and heap attestation are metadata probes
            if (!page.eof) {
              val consumed = if (page.through.next.block == prev.block) page.through.next.slot-prev.slot
                else heap.blockBytes/4+1-prev.slot
              assert(consumed > 0 && consumed <= MaxPage && data.size >= consumed && data.size <= consumed*2 && data.forall(_ == 1))
            }
            cursor = page.through
            eof = page.eof
            if (!eof) assert(cursor.next.block > prev.block || cursor.next.block == prev.block && cursor.next.slot > prev.slot)
            if (prev.block == emptyBlock) {
              assert(page.rows.isEmpty)
              crossedEmptyBlock ||= cursor.next.block > prev.block
            }
            found ++= page.rows
          }
          assert(eof && crossedEmptyBlock && crossedForeignSlot)
          val expected = Vector("main-3","main-6","main-9","main-12",last) :+ (if (member) disabled else first)
          val expectedPairs = expected.sorted.map(account => account -> Option.when(member)(if (account == last) "group" else group))
          assertEquals(found.map(a => a.account.get -> a.group).toVector.sortBy(_._1),expectedPairs)
          val hit = found.find(_.account.contains(last)).get
          val (point,latePlans) = measured(f,s"$name/late-point",PointStatement)(_.admissionAt(Primary,member,heap,hit.tuple))
          assertEquals(point,Some(hit))
          assert(latePlans.nonEmpty && latePlans.forall(_.kind == "Tid Scan"))
          val (_,eofPlans) = measured(f,s"$name/last-slot",PointStatement)(_.admissionAt(Primary,member,heap,Tuple(heap.blocks-1,heap.blockBytes/4)))
          assert(eofPlans.nonEmpty && eofPlans.forall(x => x.kind == "Tid Scan" && x.visits == 0L))
          incomplete(r.admissions(Foreign,member,heap,Some(firstCursor.through),MaxPage))
          (hit.tuple,cursor)
        }
        f.write { exec(c,s"CLUSTER $name USING ${if (member) "pony_retrieval_memberships_account" else "pony_retrieval_enabled_account"}") }
        val rewritten = f.read {
          val r = f.reader()
          incomplete(r.admissions(Primary,member,heap,Some(firstCursor.through),MaxPage))
          incomplete(r.admissions(Primary,member,heap,Some(terminal),MaxPage))
          incomplete(r.admissionAt(Primary,member,heap,target))
          val rewritten = r.captureAdmissionHeap(member)
          assertEquals(rewritten.oid,heap.oid)
          assertNotEquals(rewritten.filenode,heap.filenode)
          rewritten
        }
        f.write {
          val tail = if (member) ",convert_to('new-group','UTF8')" else ""
          for (i <- 1 to 3) f.insert(s"INSERT INTO $name VALUES (?,?$tail)",foreign,bytes(s"added-$i-"+"y"*6800))
        }
        f.read {
          val r = f.reader()
          val extended = r.captureAdmissionHeap(member)
          assertEquals(extended.filenode,rewritten.filenode)
          assert(extended.blocks > rewritten.blocks)
          incomplete(r.admissions(Primary,member,rewritten,None,1))
        }
      }
    }
  }
}

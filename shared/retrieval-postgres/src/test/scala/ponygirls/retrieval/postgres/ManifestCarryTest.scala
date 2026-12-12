package ponygirls.retrieval.postgres

import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.LexicalRule
import scala.collection.mutable.ListBuffer

class ManifestCarryTest extends munit.FunSuite {
  import ControlledFixtures.{profile,provenance,query}
  import StagePart.*
  import Jdbc.*

  private val id="source"
  private val writer=ManifestAuthority("writer",None)
  private val header=ManifestDescription(Vector.empty,Set("reader"),true,false,None)
  private val owner=Set("owner")
  private val admission=Some("account")

  private final class Fixture {
    val index=PostgresRetrieval.manifest("carry-"+UUID.randomUUID(),Some(profile),CandidatePolicy.candidatesPerLeg,None)
    val ns=key(index.namespace)
    PostgresBackend.tx(index.initialize)
    def unit[A](run: RetrievalUnit => A): A = withIndex(index)(run)
    def withIndex[A](handle: PostgresRetrieval)(run: RetrievalUnit => A): A = PostgresBackend.tx(c =>
      PostgresRetrieval.joint(c,List(handle))(j => run(j.view(handle))))
    def create(): Incarnation = unit(u => u.createIncarnation(id,u.incarnation(id))(true))
    def spec(v: String,pieces: Vector[InputChunk],parent: Option[ManifestPin],mode: ManifestMode,owners: Set[String],
      account: Option[String],vector: Option[List[Double]]): StageSpec = unit { u =>
      val life=u.incarnation(id); val expected=u.manifestHead(id)
      val description=u.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(v,expected,owners),v,header,0))
      val digest=pieces.foldLeft(StageProgress.Empty)((p,c) => StageProgress.append(p,c,vector)).digest
      StageSpec(id,life,v,expected,writer,LexicalRule.id,mode,pieces.size,description,owners,account,parent,digest,None)
    }
    def words(v: String,pieces: Vector[InputChunk],parent: Option[ManifestPin]): StageSpec =
      spec(v,pieces,parent,ManifestMode.WordsOnly,owner,admission,None)
    def begin(s: StageSpec): StageToken = unit(_.beginStage(s)(Some(writer)))
    def append(t: StageToken,p: StagePart): StageProgress = unit(_.stagePart(t,p)(Some(writer)))
    def seal(t: StageToken,p: StageProgress): Unit = {
      var page=unit(_.sealStage(t,p,0)(Some(writer)))
      while(!page.sealedVersion) {
        val next=unit(_.sealStage(t,p,page.checked)(Some(writer)))
        assert(next.checked>page.checked)
        page=next
      }
    }
    def install(t: StageToken): ManifestPin = unit(_.installStage(t)(Some(writer)))
    def written(t: StageToken,pieces: Vector[InputChunk],page: Int,vs: Option[List[Double]]): StageProgress =
      pieces.grouped(page).zipWithIndex.map((cs,i) => append(t,Chunks(i*page,cs,Vector.fill(cs.size)(vs)))).foldLeft(StageProgress.Empty)((_,p) => p)
    def drain(): Unit = {
      var cursor=unit(_.collectionCheckpoint)
      var idle=false
      for(_ <- 0 until 96 if !idle) {
        val result=unit(_.collectManifest(cursor)); cursor=result.next; idle= !result.progressed
      }
      assert(idle,"collection did not drain")
    }
    def exists(t: StageToken): Boolean = PostgresBackend.tx(c =>
      one(c,"SELECT 1 FROM pony_retrieval_mf_stages WHERE namespace=? AND token=?",ns,t.id)(_ => true).contains(true))
    def origins(t: StageToken): List[String] = PostgresBackend.tx(c =>
      rows(c,"SELECT part FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=? ORDER BY first",ns,t.id)(_.getString(1)))
    def partExists(part: String): Boolean = PostgresBackend.tx(c =>
      one(c,"SELECT 1 FROM pony_retrieval_mf_parts WHERE namespace=? AND part=?",ns,part)(_ => true).contains(true))
  }
  private def bits(n: Int): Vector[InputChunk] = Vector.tabulate(n)(i => InputChunk(s"id-$i","alpha",provenance))
  private def refused(code: String)(run: => Any): Unit = assertEquals(intercept[RetrievalError](run).code,code)

  test("five versions resolve the same flat origins with the same search statements at depths two and five") {
    val f=new Fixture; val pieces=bits(12); f.create()
    val first=f.begin(f.words("1",pieces,None))
    f.seal(first,f.written(first,pieces,4,None)); var pin=f.install(first)
    val origins=f.origins(first)
    def search(): (List[String],RetrievalPage) = PostgresBackend.tx { c =>
      val sql=ListBuffer.empty[String]
      val traced=Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,m,args) => {
        if(m.getName=="prepareStatement") sql+=args(0).asInstanceOf[String]
        try m.invoke(c,Option(args).getOrElse(Array.empty[Object])*)
        catch { case e: InvocationTargetException => throw e.getCause }
      }).asInstanceOf[Connection]
      val result=f.index.on(traced).search(query(RetrievalMode.Lexical),None)
      (sql.toList,result)
    }
    var atTwo=List.empty[String]
    for(v <- 2 to 5) {
      val changed=pieces.updated(11,pieces.last.copy(text=s"alpha revision $v"))
      val t=f.begin(f.words(v.toString,changed,Some(pin)))
      f.append(t,Carried(0,11,0))
      f.seal(t,f.append(t,Chunks(11,changed.takeRight(1),Vector(None))))
      pin=f.install(t); f.drain()
      assertEquals(f.origins(t).dropRight(1),origins)
      assert(!f.exists(first))
      if(v==2 || v==5) {
        val (statements,page)=search()
        assertEquals(page.hits.map(_.version),List(v.toString))
        assertEquals(statements.size,1)
        assert(statements.head.contains("pony_retrieval_mf_read_chunks"))
        if(v==2) atTwo=statements else assertEquals(statements,atTwo)
      }
    }
  }

  test("two children protect a superseded parent's manifest independently; purge drains by incarnation") {
    val f=new Fixture; val pieces=bits(4); val life=f.create()
    val parent=f.begin(f.words("parent",pieces,None))
    f.seal(parent,f.written(parent,pieces,2,None)); val pin=f.install(parent)
    val origins=f.origins(parent)
    val a=f.begin(f.words("a",pieces,Some(pin)))
    val b=f.begin(f.words("b",pieces.tail,Some(pin)))
    val original=f.append(a,Carried(0,4,0)); f.seal(a,original); val aPin=f.install(a)
    f.drain(); assert(f.exists(parent)); assert(origins.forall(f.partExists))
    val second=f.append(b,Carried(0,3,1)); f.seal(b,second)
    f.drain(); assert(!f.exists(parent)); assert(origins.forall(f.partExists))
    refused("conflict")(f.install(b))
    val before=f.unit(_.manifestPieces(id,aPin,0,4)); assertEquals(before.map(_.chunkId),pieces.map(_.id))
    PostgresBackend.tx { snapshot =>
      snapshot.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      assertEquals(f.index.on(snapshot).manifestPieces(id,aPin,0,4),before)
      f.unit(_.purgeManifest(id,life)); refused("stale-claim")(f.unit(_.stageStatus(b)))
      assert(!f.unit(_.visible(query(RetrievalMode.Lexical),id)))
      f.create()
      val recreate=f.begin(f.words("a",pieces,None)); f.seal(recreate,f.written(recreate,pieces,4,None)); val live=f.install(recreate)
      f.drain()
      assert(origins.forall(p => !f.partExists(p)))
      assertEquals(f.unit(_.manifestPieces(id,live,0,4)),before)
      assertEquals(f.index.on(snapshot).manifestPieces(id,aPin,0,4),before)
    }
  }

  test("a purge with an open child invalidates both tokens and drains their pinned origin") {
    val f=new Fixture; val pieces=bits(3); val life=f.create()
    val parent=f.begin(f.words("parent",pieces,None))
    f.seal(parent,f.written(parent,pieces,3,None)); val pin=f.install(parent)
    val origin=f.origins(parent).head
    val open=f.begin(f.words("child",pieces,Some(pin)))
    f.unit(_.purgeManifest(id,life))
    refused("stale-claim")(f.append(open,Carried(0,3,0)))
    f.drain(); assert(!f.partExists(origin)); assert(!f.exists(parent)); assert(!f.exists(open))
  }

  test("incompatible and noncurrent parents write no attempt or pin") {
    val f=new Fixture; val pieces=bits(1); val old=f.create()
    val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
    val v=Some(List.tabulate(profile.space.dimensions)(i => if(i==0) 1.0 else 0.0))
    val parent=f.begin(f.spec("parent",pieces,None,mode,owner,admission,v))
    f.seal(parent,f.written(parent,pieces,1,v)); val pin=f.install(parent)
    def draft(vs: String,owners: Set[String],account: Option[String]): StageSpec = f.spec(vs,pieces,Some(pin),mode,owners,account,v)
    def unchanged(handle: PostgresRetrieval,s: StageSpec,code: String): Unit = {
      val before=PostgresBackend.held(f.index.namespace)
      refused(code)(f.withIndex(handle)(_.beginStage(s)(Some(writer))))
      assertEquals(PostgresBackend.held(f.index.namespace),before)
    }
    val spec=draft("child",owner,admission)
    unchanged(f.index,spec.copy(rule=LexicalRule.id.copy(revision=LexicalRule.id.revision+1)),"config")
    unchanged(f.index,spec.copy(mode=ManifestMode.WordsOnly),"config")
    unchanged(f.index,spec.copy(mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float16)),"config")
    val other=profile.copy(policy="other-policy")
    val handle=PostgresRetrieval.manifest(f.index.namespace,Some(other),CandidatePolicy.candidatesPerLeg,None)
    unchanged(handle,spec.copy(mode=ManifestMode.Vectors(other,ManifestVectorForm.Float32)),"config")
    unchanged(f.index,draft("owner-mismatch",Set("other"),admission),"conflict")
    unchanged(f.index,draft("admission-mismatch",owner,Some("other")),"conflict")
    val replacement=f.begin(f.spec("replacement",pieces,None,mode,owner,admission,v))
    f.seal(replacement,f.written(replacement,pieces,1,v)); f.install(replacement)
    unchanged(f.index,draft("not-current",owner,admission),"conflict")
    f.unit(_.purgeManifest(id,old)); f.create()
    unchanged(f.index,spec,"stale-claim")
    unchanged(f.index,draft("previous-incarnation",owner,admission),"conflict")
  }

  test("a carried append replays the original span and checkpoint, including after final seal") {
    val f=new Fixture; val pieces=bits(5); f.create()
    val parent=f.begin(f.words("parent",pieces,None))
    f.seal(parent,f.written(parent,pieces,2,None)); val pin=f.install(parent)
    val t=f.begin(f.words("child",pieces,Some(pin)))
    val span=Carried(0,4,0); val p=f.append(t,span)
    assertEquals(f.begin(f.words("child",pieces,Some(pin))),t)
    assertEquals(f.append(t,span),p)
    refused("conflict")(f.append(t,Carried(0,4,1)))
    refused("conflict")(f.append(t,Carried(2,2,2)))
    refused("conflict")(f.append(t,Chunks(2,pieces.slice(2,4),Vector(None,None))))
    val full=f.append(t,Carried(4,1,4)); f.seal(t,full)
    assertEquals(f.append(t,span),p)
    assertEquals(f.append(t,Carried(4,1,4)),full)
  }

  test("carry admits the logical span bound and refuses a larger span before moving its prefix") {
    val f=new Fixture; val bound=ManifestEncoding.CarryRows; val pieces=bits(bound+1); f.create()
    val parent=f.begin(f.words("parent",pieces,None))
    f.seal(parent,f.written(parent,pieces,ManifestEncoding.PageRows,None)); val pin=f.install(parent)
    val t=f.begin(f.words("child",pieces,Some(pin)))
    assertEquals(intercept[RetrievalError](f.append(t,Carried(0,bound+1,0))).reason,Some(UnavailableReason.CapacityExceeded))
    assertEquals(f.unit(_.stageStatus(t)).appended,StageProgress.Empty)
    assertEquals(f.append(t,Carried(0,bound,0)).next,bound)
    f.seal(t,f.append(t,Carried(bound,1,bound)))
  }

  test("carry admits the intersected range bound and refuses a span crossing one more range") {
    val f=new Fixture; val bound=ManifestEncoding.CarryLeaves; val pieces=bits(bound+1); f.create()
    val parent=f.begin(f.words("parent",pieces,None))
    f.seal(parent,f.written(parent,pieces,1,None)); val pin=f.install(parent)
    val t=f.begin(f.words("child",pieces,Some(pin)))
    assertEquals(intercept[RetrievalError](f.append(t,Carried(0,bound+1,0))).reason,Some(UnavailableReason.CapacityExceeded))
    assertEquals(f.unit(_.stageStatus(t)).appended,StageProgress.Empty)
    assertEquals(f.append(t,Carried(0,bound,0)).next,bound)
  }

  test("seal verifies actual carried content again rather than trusting a parent receipt") {
    val f=new Fixture; val pieces=bits(3); f.create()
    val parent=f.begin(f.words("parent",pieces,None))
    f.seal(parent,f.written(parent,pieces,3,None)); val pin=f.install(parent)
    val t=f.begin(f.words("child",pieces.tail,Some(pin))); val progress=f.append(t,Carried(0,2,1))
    PostgresBackend.tx(c => exec(c,"UPDATE pony_retrieval_mf_pieces SET body=? WHERE namespace=? AND part=? AND slot=1",
      bytes("changed"),f.ns,f.origins(parent).head))
    refused("incomplete-generation")(f.unit(_.sealStage(t,progress,0)(Some(writer))))
    refused("incomplete-generation")(f.install(t))
  }

  test("migration 9 resumes a v8 append and can carry its unchanged origin without rewriting the piece") {
    val schema="carry_v8_"+UUID.randomUUID().toString.replace("-","")
    val index=PostgresRetrieval.manifest("v8",None,CandidatePolicy.candidatesPerLeg,None)
    val ns=key(index.namespace)
    def tx[A](run: Connection => A): A = PostgresBackend.tx { c =>
      exec(c,s"SET LOCAL search_path TO $schema,public")
      run(c)
    }
    def unit[A](run: RetrievalUnit => A): A = tx(c => PostgresRetrieval.joint(c,List(index))(j => run(j.view(index))))
    PostgresBackend.tx { c => PostgresRetrieval.migrate(c); exec(c,s"CREATE SCHEMA $schema") }
    try {
      val piece=bits(1).head; val progress=StageProgress.append(StageProgress.Empty,piece,None)
      val part=UUID.randomUUID().toString; val token=UUID.randomUUID().toString
      val (spec,old)=tx { c =>
        exec(c,s"CREATE TABLE $schema.pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
        Schema.migrations.takeWhile(_._1<9).foreach { (version,ddl) =>
          exec(c,ddl); exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",version,RetrievalChecks.hash(ddl))
        }
        val u=index.on(c)
        val life=u.createIncarnation(id,u.incarnation(id))(true)
        val d=u.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install("old",None,Set.empty),"old",header,0))
        val s=StageSpec(id,life,"old",None,writer,LexicalRule.id,ManifestMode.WordsOnly,1,d,
          Set.empty,None,None,progress.digest,None)
        val root=one(c,"SELECT root FROM pony_retrieval_mf_descriptions WHERE namespace=?",ns)(_.getString(1)).get
        exec(c,"UPDATE pony_retrieval_mf_descriptions SET assigned=? WHERE namespace=? AND root=?",token,ns,root)
        exec(c,"""INSERT INTO pony_retrieval_mf_stages(namespace,token,source_id,epoch,spec,policy_epoch,description,next,digest,checked_digest)
          VALUES(?,?,?,?,?,0,?,?,?,?)""",ns,token,key(id),life.epoch,ManifestEncoding.header(ManifestEncoding.stage(s)),root,1,progress.digest,StageProgress.Empty.digest)
        exec(c,"INSERT INTO pony_retrieval_mf_versions(namespace,source_id,epoch,version_key,binding,latest) VALUES(?,?,?,?,?,?)",
          ns,key(id),life.epoch,RetrievalChecks.hash(s.version),ManifestEncoding.encode(ManifestEncoding.binding(s)),token)
        exec(c,"INSERT INTO pony_retrieval_mf_parts VALUES(?,?,1,?)",ns,part,progress.digest)
        exec(c,"INSERT INTO pony_retrieval_mf_ranges VALUES(?,?,0,1,?,0,?)",ns,token,part,progress.digest)
        exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(namespace,part,slot,chunk_id,body,provenance,offered,${LexicalColumns.names.tail.mkString(",")})
          VALUES(?,?,0,?,?,?,?,?,?,?,?,?,?,?,?)""",
          (List[Value](ns,part,key(piece.id),bytes(piece.text),ManifestEncoding.provenance(piece.provenance),Array.emptyByteArray)++LexicalColumns.values(piece))*)
        s -> StageToken(index.namespace,id,life,s.version,token)
      }
      def address = tx(c => one(c,"SELECT xmin::text,ctid::text FROM pony_retrieval_mf_pieces WHERE namespace=? AND part=? AND slot=0",ns,part)(
        r => r.getString(1) -> r.getString(2)))
      val before=address; assert(before.nonEmpty)
      tx(PostgresRetrieval.migrate)
      val pin=unit { u =>
        assertEquals(u.beginStage(spec)(Some(writer)),old)
        assertEquals(u.stagePart(old,Chunks(0,Vector(piece),Vector(None)))(Some(writer)),progress)
        assert(u.sealStage(old,progress,0)(Some(writer)).sealedVersion)
        u.installStage(old)(Some(writer))
      }
      val child=unit { u =>
        val h=u.manifestHead(id)
        val d=u.beginDescription(DescriptionSpec(id,old.incarnation,DescriptionTarget.Install("child",h,Set.empty),"child",header,0))
        val t=u.beginStage(spec.copy(version="child",expected=h,description=d,parent=Some(pin)))(Some(writer))
        assertEquals(u.stagePart(t,Carried(0,1,0))(Some(writer)),progress)
        assert(u.sealStage(t,progress,0)(Some(writer)).sealedVersion)
        u.installStage(t)(Some(writer))
      }
      assertEquals(unit(_.manifestPieces(id,child,0,1)).map(_.chunkId),Vector(piece.id))
      assertEquals(address,before)
    } finally PostgresBackend.tx(c => exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

}

package ponygirls.retrieval.postgres

import java.sql.{Connection,DriverManager}
import java.time.Instant
import java.util.{Properties,UUID}
import java.util.concurrent.{Callable,CountDownLatch,Executors,TimeUnit}
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field,profile,provenance,query,vector}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*
import scala.util.Using

class ManifestRestoreTest extends munit.FunSuite {
  import Jdbc.*
  import ManifestRankAdmissionFixture.{authority,header,policy,request,service,unit}

  private val owner="reader"
  private val id="restored"
  private val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private val body=InputChunk("one","alpha",provenance)
  private val word=LexicalRule.compileWeb("alpha")
  private val metadata=header.copy(audience=Set(owner))
  private val deadline=ReadDeadline.StoreDefault
  private val approved: HeldProof = _ => true
  private val syncLimit=10.seconds

  private final class Database(val schema: String) {
    // Advisory guards are database-wide even when the fixture tables are in separate schemas.
    val exact=PostgresRetrieval.manifest(schema,Some(profile),1,Some(service -> policy))
    def handle(p: RetrievalProfile,scan: ManifestRankScan): PostgresRetrieval =
      PostgresRetrieval.manifest(exact.namespace,Some(p),1,Some(service -> policy),scan)
    def tx[A](run: Connection => A): A = transaction(Connection.TRANSACTION_READ_COMMITTED)(run)
    def transaction[A](isolation: Int)(run: Connection => A): A = PostgresBackend.tx { c =>
      c.setTransactionIsolation(isolation)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      run(c)
    }
    def work[A](run: RetrievalUnit => A): A = tx(c => unit(c,exact)(run))
    def consent(choice: IndexingChoice): Unit = tx(c => { IndexingPreferenceSql.store(c,service,policy).setChoice(owner,choice); () })
  }
  private def fixture(run: Database => Unit): Unit = {
    val schema="held_"+UUID.randomUUID().toString.replace("-","")
    PostgresBackend.tx { c =>
      exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
      exec(c,s"CREATE SCHEMA $schema")
    }
    val db=new Database(schema)
    try { db.tx(db.exact.initialize); run(db) }
    finally PostgresBackend.tx(c => exec(c,s"DROP SCHEMA $schema CASCADE"))
  }
  private def spec(u: RetrievalUnit,version: String,data: Vector[RestorePiece],binding: ManifestMode.Vectors,target: ManifestMode,
    parent: Option[ManifestPin]): RestoreSpec = ownedSpec(u,version,data,binding,target,parent,owner)

  private def ownedSpec(u: RetrievalUnit,version: String,data: Vector[RestorePiece],binding: ManifestMode.Vectors,target: ManifestMode,
    parent: Option[ManifestPin],account: String): RestoreSpec = {
    val owners=Set(account)
    val life=u.incarnation(id) match {
      case Incarnation.Initial => u.createIncarnation(id,Incarnation.Initial)(true)
      case live => live
    }
    val before=u.manifestHead(id)
    val attributes=Vector(ProjectionAttribute(field,AttributeValue("visible")))
    val root=u.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(version,before,owners),version,metadata.copy(audience=owners),attributes.size))
    u.appendDescription(root,0,attributes)
    val digest=data.foldLeft(StageProgress.Empty)(HeldProgress.append).digest
    RestoreSpec(StageSpec(id,life,version,before,authority,LexicalRule.id,target,data.size,root,owners,Some(account),parent,digest,None),
      HeldPublication("legacy",id,Incarnation(11,true),ManifestPin("export",s"export-$version"),owners,Some(account),LexicalRule.id,binding,data.size,digest),
      s"checkpoint-$version")
  }
  private def prepare(u: RetrievalUnit,s: RestoreSpec,data: Vector[RestorePiece]): RestoreToken = {
    val t=u.beginRestore(s)(Some(authority),approved)
    val p=u.restorePart(t,RestorePart.Chunks(0,data))(Some(authority),approved)
    assert(u.sealRestore(t,p,0)(Some(authority),approved).sealedVersion)
    t
  }
  private def ordinary(u: RetrievalUnit,version: String): StageToken = {
    val data=Vector(RestorePiece(body,HeldOrdinal.Dense,Some(vector)))
    val s=spec(u,version,data,mode,mode,None)
    val t=u.beginStage(s.target)(Some(authority))
    val p=u.stagePart(t,StagePart.Chunks(0,Vector(body),Vector(Some(vector))))(Some(authority))
    assert(u.sealStage(t,p,0)(Some(authority)).sealedVersion)
    t
  }
  private def chunkBits(page: PublishedVectors): Vector[(Int,HeldOrdinal,List[Long])] = page.pieces.map(p =>
    (p.slot,p.ordinal,p.components.map(java.lang.Double.doubleToRawLongBits)))

  test("restore proof observes pre-write preparation, seal and switch state, but not a current receipt replay") {
    fixture { db =>
      val data=Vector(RestorePiece(body,HeldOrdinal.Legacy(None),Some(vector)))
      val s=db.work(spec(_,"first",data,mode,mode,None))
      val ns=key(db.exact.namespace)
      var phases=Vector.empty[String]
      def probe(c: Connection,phase: String,stages: Int,pieces: Int,checked: Int,heads: Int): HeldProof = access => {
        phases :+= phase
        def count(relation: String) = one(c,s"SELECT count(*)::int FROM pony_retrieval_mf_$relation WHERE namespace=?",ns)(_.getInt(1)).get
        assertEquals(access,HeldAccess.Import(s))
        assertEquals((count("stages"),count("pieces"),count("verified"),count("heads")),(stages,pieces,checked,heads))
        true
      }
      val token=db.tx(c => unit(c,db.exact)(_.beginRestore(s)(Some(authority),probe(c,"begin",0,0,0,0))))
      val p=db.tx(c => unit(c,db.exact)(_.restorePart(token,RestorePart.Chunks(0,data))(Some(authority),probe(c,"append",1,0,0,0))))
      val seal=db.tx(c => unit(c,db.exact)(_.sealRestore(token,p,0)(Some(authority),probe(c,"seal",1,1,0,0))))
      assert(seal.sealedVersion)
      val pin=db.tx(c => unit(c,db.exact)(_.restore(token)(Some(authority),probe(c,"switch",1,1,1,0))))
      db.work(u => u.describeManifest(id,u.manifestHead(id).get,metadata.copy(archived=true)))
      assertEquals(db.work(_.restore(token)(fail("receipt evaluated authority"),_ => fail("receipt evaluated proof"))),pin)
      assertEquals(phases,Vector("begin","append","seal","switch"))
    }
  }

  for(rival <- List("ordinary install","purge","opt-out","opt-in")) test(s"restore serializes its proof and switch with $rival") {
    fixture { db =>
      if(rival=="opt-in") db.consent(IndexingChoice.Disable)
      val data=Vector(RestorePiece(body,HeldOrdinal.Dense,Some(vector)))
      val s=db.work(spec(_,"held",data,mode,mode,None))
      val token=db.work(prepare(_,s,data))
      val ordinaryToken=Option.when(rival=="ordinary install")(db.work(ordinary(_,"ordinary")))
      val atProof=new CountDownLatch(1)
      val release=new CountDownLatch(1)
      val writer=Executors.newSingleThreadExecutor()
      val switching=writer.submit(new Callable[ManifestPin] {
        def call(): ManifestPin = db.work(_.restore(token)(Some(authority),_ => {
          atProof.countDown()
          release.await(syncLimit.length,syncLimit.unit)
        }))
      })
      try {
        assert(atProof.await(syncLimit.length,syncLimit.unit))
        assertEquals(db.tx(c => db.exact.on(c).manifestHead(id)),None)
        val prefs=rival=="opt-in" || rival=="opt-out"
        if(prefs) {
          db.tx { c =>
            // Preference writes block rather than try-lock. PostgreSQL reports the real guard conflict without waiting.
            exec(c,"SET LOCAL lock_timeout='1ms'")
            val e=intercept[java.sql.SQLException] {
              IndexingPreferenceSql.store(c,service,policy).setChoice(owner,if(rival=="opt-in") IndexingChoice.Enable else IndexingChoice.Disable)
            }
            assertEquals(e.getSQLState,"55P03")
            c.rollback()
          }
        } else {
          val e=intercept[StorageFailure] {
            if(rival=="purge") db.work(_.purgeManifest(id,s.target.incarnation))
            else db.work(_.installStage(ordinaryToken.get)(Some(authority)))
          }
          assertEquals(e.failureClass,StorageFailureClass.ConflictWithWriter)
        }
        release.countDown()
        val pin=switching.get(syncLimit.length,syncLimit.unit)
        assertEquals(db.work(_.manifestHead(id).map(_.pin)),Some(pin))
        rival match {
          case "ordinary install" =>
            assertEquals(intercept[RetrievalError](db.work(_.installStage(ordinaryToken.get)(Some(authority)))).code,"conflict")
            assertEquals(db.work(_.manifestHead(id).map(_.pin)),Some(pin))
          case "purge" =>
            db.work(_.purgeManifest(id,s.target.incarnation))
            assertEquals(db.work(_.manifestHead(id)),None)
            assertEquals(intercept[RetrievalError](db.work(_.restore(token)(Some(authority),approved))).code,"stale-claim")
            assertEquals(intercept[RetrievalError](db.work(_.publishedVectors(id,pin,0,1,deadline)(approved))).code,"conflict")
          case choice =>
            db.consent(if(choice=="opt-in") IndexingChoice.Enable else IndexingChoice.Disable)
            assertEquals(db.work(_.visible(query(RetrievalMode.Semantic),id)),choice=="opt-in")
            assertEquals(db.work(_.publishedVectors(id,pin,0,1,deadline)(approved)).pieces.head.components,vector)
        }
      } finally { release.countDown(); writer.shutdownNow(); () }
    }
  }

  for(form <- ManifestVectorForm.values) test(s"$form and signed zero survive restore and an ordinary carried child") {
    fixture { db =>
      val bits=form match {
        case ManifestVectorForm.Float32 => List(0x3eaaaaab,0x80000000,0x00000001).map(n => java.lang.Float.intBitsToFloat(n).toDouble)
        case ManifestVectorForm.Float16 => List(0x3555,0x8000,0x0401).map(n => java.lang.Float.float16ToFloat(n.toShort).toDouble)
      }
      val data=Vector(RestorePiece(body,HeldOrdinal.Legacy(None),Some(vector)),
        RestorePiece(InputChunk("two","alpha",provenance),HeldOrdinal.Legacy(Some(1)),Some(bits)))
      val binding: ManifestMode.Vectors = ManifestMode.Vectors(profile,form)
      val parent=db.work { u => val s=spec(u,"parent",data,binding,binding,None); u.restore(prepare(u,s,data))(Some(authority),approved) }
      val read=db.work(_.publishedVectors(id,parent,1,1,deadline)(approved))
      val wanted=data.last.components.get.map(java.lang.Double.doubleToRawLongBits)
      assertEquals(chunkBits(read),Vector((1,HeldOrdinal.Legacy(Some(1)),wanted)))
      val child=db.work { u =>
        val s=spec(u,"child",data.drop(1),binding,binding,Some(parent))
        val digest=StageProgress.combine(StageProgress.Empty,u.manifestPieces(id,parent,1,1).head.digest)
        val t=u.beginStage(s.target.copy(contentDigest=digest.digest))(Some(authority))
        val p=u.stagePart(t,StagePart.Carried(0,1,1))(Some(authority))
        assertEquals(p,digest)
        assert(u.sealStage(t,p,0)(Some(authority)).sealedVersion)
        u.installStage(t)(Some(authority))
      }
      assertEquals(chunkBits(db.work(_.publishedVectors(id,child,0,1,deadline)(approved))),Vector((0,HeldOrdinal.Legacy(Some(1)),wanted)))
    }
  }

  test("the opt-in ANN path and exact reads admit only consented reachable vectors of the install's own binding") {
    fixture { db =>
      val ann=db.handle(profile,ManifestRankScan.Approximate)
      val foreign=profile.copy(space=profile.space.copy(revision="incompatible"))
      val data=Vector(RestorePiece(body,HeldOrdinal.Legacy(None),Some(vector)))
      val semantic=query(RetrievalMode.Semantic)
      val q=request(owner)
      val every=q.copy(mode=RetrievalMode.Hybrid,reach=HybridReach.Every,plan=Some(word))
      val values=ValuesQuery(semantic.scope,ValueCorpus.Publications,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)
      val members=MembersRequest(q.scope,ValueCorpus.Publications,Vector(MemberClause(LexicalRule.compileTerm(Vector("alpha")),Vector.empty,Vector.empty)),
        SourceOrder.Utf8,deadline)
      val facets=FacetsQuery(semantic.scope,ValueCorpus.Publications,Vector(FacetField(0,field,10)),ValuesBudget.Unrestricted)
      db.consent(IndexingChoice.Disable)
      val pin=db.tx { c =>
        exec(c,ManifestVectorIndex.createSql(profile.space.dimensions))
        unit(c,db.handle(foreign,ManifestRankScan.Exact)) { u =>
          u.setAdmissionEnabled(owner,true)
          val s=spec(u,"held",data,mode,mode,None)
          u.restore(prepare(u,s,data))(Some(authority),approved)
        }
      }
      def verify(expected: List[String],index: PostgresRetrieval,words: Boolean,publication: Boolean): Unit = db.transaction(Connection.TRANSACTION_REPEATABLE_READ) { c =>
        var phases=Vector.empty[String]
        val traced=RankCompletionTrace.connection(c)(sql => if(sql.startsWith("DECLARE ")) phases :+= RankCompletionTrace.phase(sql))
        val view=index.on(traced)
        val ranked=view.rank(q,Some(vector))
        assertEquals(ranked.refs.map(_.chunkId),expected)
        assertEquals(ranked.legRows,Some(expected.size.toLong))
        // The opted-in handle counts its admitted universe first and scans one of at most 20,000 pieces exactly
        // (T3.md, E7): the approximate statement is not sent for this universe, with the index present.
        assertEquals(phases,if(index eq db.exact) Vector("exact") else Vector("count","exact"))
        assertEquals(view.rank(every,Some(vector)).refs.map(_.chunkId),if(words) List(body.id) else Nil)
        assertEquals(view.visible(semantic,id),expected.nonEmpty)
        assertEquals(view.visible(query(RetrievalMode.Lexical),id),words)
        assertEquals(view.search(semantic,Some(vector)).hits.map(_.chunk.id),expected)
        assertEquals(view.search(query(RetrievalMode.Hybrid),Some(vector)).hits.map(_.chunk.id),expected)
        assertEquals(view.search(query(RetrievalMode.Lexical),None).hits.nonEmpty,words)
        assertEquals(view.values(values).nonEmpty,publication)
        assertEquals(view.facets(facets).nonEmpty,publication)
        assertEquals(view.members(members,List.empty[MemberRef])((refs,ref) => ref :: refs).nonEmpty,publication)
        assert(view.values(values.copy(corpus=ValueCorpus.Heads)).nonEmpty)
        assert(view.facets(facets.copy(corpus=ValueCorpus.Heads)).nonEmpty)
        assertEquals(view.claim(30,Instant.EPOCH),None)
      }
      verify(Nil,db.exact,false,false)
      verify(Nil,ann,false,false)
      assertEquals(db.work(_.publishedVectors(id,pin,0,1,deadline)(approved)).pieces.head.components,vector)
      db.consent(IndexingChoice.Enable)
      verify(List(body.id),db.exact,true,true)
      verify(List(body.id),ann,true,true)
      val hit=db.work(_.search(semantic,Some(vector)).hits.head)
      assert(db.work(_.visible(semantic,hit)))
      db.consent(IndexingChoice.Disable)
      assert(!db.work(_.visible(semantic,hit)))
      verify(Nil,ann,false,false)
      db.consent(IndexingChoice.Enable)
      verify(Nil,db.handle(foreign,ManifestRankScan.Approximate),true,true)
      val parked=db.work { u =>
        val s=spec(u,"parked",data,mode,ManifestMode.WordsOnly,None)
        u.restore(prepare(u,s,data))(Some(authority),approved)
      }
      verify(Nil,db.exact,true,true)
      verify(Nil,ann,true,true)
      assert(!db.work(_.visible(semantic,hit)))
      assertEquals(db.work(_.publishedVectors(id,parked,0,1,deadline)(approved)).pieces.head.components,vector)
    }
  }

  for(kind <- List("opted-out","incompatible","words-only")) test(s"the real ANN cut skips a nearer $kind restored origin") {
    fixture { db =>
      val heldOwner=s"${db.schema}-owner"
      val paddingOwner=s"${db.schema}-padding"
      val group="admitted"
      def consent(choice: IndexingChoice): Unit = db.tx(c => { IndexingPreferenceSql.store(c,service,policy).setChoice(heldOwner,choice); () })
      db.work { u =>
        u.setAdmissionEnabled(heldOwner,true)
        u.setAdmissionMembership(heldOwner,group,true)
        u.setAdmissionMembership(paddingOwner,group,true)
      }
      db.tx(c => ManifestVectorIndexFixture.pad(c,db.exact,paddingOwner))
      if(kind=="opted-out") consent(IndexingChoice.Disable)
      val binding: ManifestMode.Vectors=if(kind=="incompatible")
        ManifestMode.Vectors(profile.copy(space=profile.space.copy(revision="incompatible")),mode.form) else mode
      val target=if(kind=="words-only") ManifestMode.WordsOnly else binding
      val nearest=List(1d,-0.0,java.lang.Float.MIN_VALUE.toDouble)
      val data=Vector(RestorePiece(body,HeldOrdinal.Legacy(None),Some(nearest)))
      val pin=db.work { u =>
        val s=ownedSpec(u,kind,data,binding,target,None,heldOwner)
        u.restore(prepare(u,s,data))(Some(authority),approved)
      }
      val dims=profile.space.dimensions
      db.tx(c => exec(c,ManifestVectorIndex.createSql(dims)))
      val ann=db.handle(profile,ManifestRankScan.Approximate)
      def read(expected: String,publication: Option[String]): Unit = db.transaction(Connection.TRANSACTION_REPEATABLE_READ) { c =>
        // Exercise the real approximate statement and its halfvec ordering without a graph-recall assertion.
        exec(c,"SET LOCAL enable_indexscan=off")
        val ns=key(db.exact.namespace)
        val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(vector,dims))
        val expression=ManifestVectorIndex.expression(dims,"p.embedding")
        val queryVector=ManifestVectorIndex.expression(dims,"?::vector")
        val predicate=ManifestVectorIndex.predicate(dims,"p.embedding")
        // A physical nearest-one cut before testing the install would keep only the held origin.
        assertEquals(one(c,s"""SELECT r.token FROM pony_retrieval_mf_pieces p JOIN pony_retrieval_mf_ranges r
          ON r.namespace=p.namespace AND r.part=p.part WHERE p.namespace=? AND $predicate
          ORDER BY $expression <=> $queryVector LIMIT 1""",ns,wanted)(_.getString(1)),Some(pin.id))
        val phases=Vector.newBuilder[String]
        val traced=RankCompletionTrace.connection(c)(sql => if(sql.startsWith("DECLARE ")) phases+=RankCompletionTrace.phase(sql))
        val ranked=ann.rank(traced,request(heldOwner),Some(vector))
        assertEquals(phases.result(),Vector("count","ann","finish"))
        assertEquals(ranked.legRows,Some(1L))
        assertEquals(ranked.total,1L)
        assertEquals(ranked.refs.map(_.source),List(expected))
        publication.foreach { p => assertEquals(ranked.refs.map(r => (r.publication,r.chunkId)),List((Some(p),body.id))) }
      }
      read("padding",None)
      if(kind=="opted-out") {
        consent(IndexingChoice.Enable)
        read(id,Some(pin.id))
      }
      db.tx { c =>
        val stored=db.exact.on(c).publishedVectors(id,pin,0,1,deadline)(approved)
        assertEquals(chunkBits(stored),Vector((0,HeldOrdinal.Legacy(None),nearest.map(java.lang.Double.doubleToRawLongBits))))
        assertEquals(one(c,"SELECT count(*) FROM pony_retrieval_jobs WHERE namespace=?",key(db.exact.namespace))(_.getLong(1)),Some(0L))
      }
    }
  }

  test("tied legacy chunk IDs use String order for rank and search, not UTF-8 byte order") {
    fixture { db =>
      val bmp="\uE000"
      val supplementary=new String(Character.toChars(0x10000))
      for(key <- List(HeldOrdinal.Legacy(None),HeldOrdinal.Legacy(Some(7)))) {
        val data=Vector(bmp,supplementary).map(name => RestorePiece(InputChunk(name,"alpha",provenance),key,Some(vector)))
        val pin=db.work { u =>
          u.setAdmissionEnabled(owner,true)
          val s=spec(u,key.toString,data,mode,mode,None)
          u.restore(prepare(u,s,data))(Some(authority),approved)
        }
        db.work { u =>
          val q=request(owner)
          val exact=u.rank(q,Some(vector))
          assertEquals(exact.refs.map(r => (r.chunkId,r.ordinal,r.publication)),List((supplementary,1,Some(pin.id))))
          for(m <- RetrievalMode.values) {
            val components=Option.when(m!=RetrievalMode.Lexical)(vector)
            assertEquals(u.search(query(m),components).hits.map(_.chunk.id),List(supplementary))
          }
        }
      }
    }
  }

  test("export refuses an indivisible vector row or header exceeding pgjdbc's result buffer") {
    fixture { db =>
      val dimensions=Vectors.maxDimensions
      val largeBinding: ManifestMode.Vectors = ManifestMode.Vectors(profile.copy(space=profile.space.copy(dimensions=dimensions)),ManifestVectorForm.Float32)
      val data=Vector(RestorePiece(body,HeldOrdinal.Dense,Some(List.fill(dimensions)(0.125))))
      val bufferBytes=8192
      for(largeHeader <- List(false,true)) {
        val pin=db.work { u =>
          val base=spec(u,s"buffer-$largeHeader",data,largeBinding,largeBinding,None)
          val s=if(largeHeader) base.copy(checkpoint="x"*(2*bufferBytes)) else base
          u.restore(prepare(u,s,data))(Some(authority),approved)
        }
        assertEquals(db.work(_.publishedVectors(id,pin,0,1,deadline)(approved)).pieces.head.components.size,dimensions)
        val props=new Properties
        props.setProperty("user","postgres")
        props.setProperty("maxResultBuffer",bufferBytes.toString)
        var proofRan=false
        val error=Using.resource(DriverManager.getConnection(PostgresBackend.url,props)) { c =>
          c.setAutoCommit(false)
          exec(c,s"SET LOCAL search_path TO ${db.schema},public")
          intercept[RetrievalError](db.exact.reads(c).publishedVectors(id,pin,0,1,deadline) { _ => proofRan=true; true })
        }
        assertEquals(error.reason,Some(UnavailableReason.CapacityExceeded))
        assertEquals(proofRan,!largeHeader)
      }
    }
  }

  test("vector export and collection refuse each other without waiting") {
    fixture { db =>
      db.work { u => u.installStage(ordinary(u,"retired"))(Some(authority)) }
      val current=db.work { u => u.installStage(ordinary(u,"current"))(Some(authority)) }
      assert(db.work(_.collectManifest(0L)).progressed) // Drain the retired parent's description.
      def read(c: Connection) = db.exact.on(c).publishedVectors(id,current,0,1,deadline)(approved)
      def refused(run: => Any): Unit = {
        val failure=intercept[StorageFailure](run)
        assertEquals(failure.failureClass,StorageFailureClass.ConflictWithWriter)
        assertEquals(failure.origin,None)
      }
      db.tx { c =>
        assertEquals(read(c).pieces.map(_.chunkId),Vector(body.id))
        refused(db.tx { collector =>
          exec(collector,"SET LOCAL lock_timeout='250ms'")
          unit(collector,db.exact)(_.collectManifest(1L))
        })
        assertEquals(db.exact.on(c).collectionCheckpoint,1L)
      }
      db.tx { reader =>
        exec(reader,"SET LOCAL lock_timeout='250ms'")
        db.tx { c =>
          assertEquals(unit(c,db.exact)(_.collectManifest(1L)),ManifestCollection(2L,true,1))
          refused(read(reader))
        }
        assert(db.work(_.collectManifest(2L)).progressed)
        db.work(ordinary(_,"after-refusal")) // The refused reader is still open, but holds neither source lock.
      }
      assertEquals(db.tx(read).pieces.map(_.chunkId),Vector(body.id))
    }
  }

  for(wrongPin <- List(true,false)) test(s"refused default export (wrong pin=$wrongPin) does not block purge while reader remains open") {
    fixture { db =>
      val data=Vector(RestorePiece(body,HeldOrdinal.Dense,Some(vector)))
      val (pin,life)=db.work { u =>
        val s=spec(u,"guarded",data,mode,mode,None)
        u.restore(prepare(u,s,data))(Some(authority),approved) -> s.target.incarnation
      }
      db.tx { c =>
        val read=db.exact.reads(c)
        val name=if(wrongPin) pin.copy(id="wrong") else pin
        val error=intercept[RetrievalError](read.publishedVectors(id,name,0,1,deadline)(_ => false))
        assertEquals(error.code,if(wrongPin) "conflict" else "stale-claim")
        db.work(_.purgeManifest(id,life))
        assertEquals(read.manifestHead(id),None)
      }
    }
  }

  private val legacyQueueKinds=List("detach" -> true,"detach-descriptions" -> true,"detach-versions" -> true,"description" -> false)
  for((kind,fromPurge) <- legacyQueueKinds) test(s"a pre-backlog $kind retirement uses the migration time and preserves known purge provenance") {
    val schema="backlog_v10_"+UUID.randomUUID().toString.replace("-","")
    val db=new Database(schema)
    PostgresBackend.tx { c => PostgresRetrieval.migrate(c); exec(c,s"CREATE SCHEMA $schema") }
    def time(c: Connection): Instant = one(c,"SELECT clock_timestamp()")(_.getObject(1,classOf[java.time.OffsetDateTime]).toInstant).get
    try {
      db.tx { c =>
        exec(c,"CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
        Schema.migrations.takeWhile(_._1<=10).foreach { (version,ddl) =>
          exec(c,ddl); exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",version,RetrievalChecks.hash(ddl))
        }
        val ns=key(db.exact.namespace)
        val root=if(kind=="description") {
          val named=UUID.randomUUID().toString
          exec(c,"""INSERT INTO pony_retrieval_mf_descriptions(namespace,root,source_id,epoch,policy_epoch,pair_count,audience,eligible,archived,retired)
            VALUES(?,?,?,?,0,0,'{}',true,false,true)""",ns,named,key(id),1L)
          named
        } else ""
        exec(c,"INSERT INTO pony_retrieval_mf_queue(namespace,kind,source_id,epoch,item) VALUES(?,?,?,?,?)",
          ns,kind,key(id),1L,root)
      }
      val (before,after)=db.tx { c =>
        val before=time(c)
        db.exact.initialize(c)
        (before,time(c))
      }
      val migrated=PostgresBackend.tx { c =>
        c.setReadOnly(true)
        exec(c,s"SET LOCAL search_path TO $schema,public")
        db.exact.reads(c).collectionBacklog
      }
      assertEquals(migrated.items,1L)
      assertEquals(migrated.oldestPurge,migrated.oldest.filter(_ => fromPurge))
      assert(migrated.oldest.exists(at => !at.isBefore(before) && !at.isAfter(after)))
      var cursor=0L
      Iterator.range(0,8).takeWhile(_ => db.work(_.collectionBacklog.items)>0).foreach { _ =>
        val step=db.work(_.collectManifest(cursor)); assert(step.progressed); cursor=step.next
        val pending=db.work(_.collectionBacklog)
        if(pending.items>0) assertEquals(pending,migrated)
      }
      assertEquals(db.work(_.collectionBacklog),CollectionBacklog(0L,None,None))
    } finally PostgresBackend.tx(c => exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

  test("adding held-publication support to a populated carried-layout install keeps its head and migration checksums intact") {
    fixture { db =>
      val pin=db.work(u => u.installStage(ordinary(u,"from-carried-layout"))(Some(authority)))
      val heldVersion=Schema.migrations.find(_._2==ManifestSchema.heldDdl).get._1
      def ledger(c: Connection) = rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(
        r => r.getInt(1) -> r.getString(2))
      val before=db.tx { c =>
        exec(c,"DROP VIEW pony_retrieval_mf_read_chunks")
        exec(c,ManifestSchema.ddl.substring(ManifestSchema.ddl.indexOf("CREATE VIEW pony_retrieval_mf_read_chunks")))
        exec(c,s"ALTER TABLE pony_retrieval_mf_pieces DROP COLUMN ${ManifestAnn.EntryId},DROP COLUMN legacy_tie,DROP COLUMN tie_ordinal")
        exec(c,s"DROP TABLE ${ManifestAnn.Entries}")
        exec(c,"ALTER TABLE pony_retrieval_mf_stages DROP COLUMN restore_binding")
        exec(c,"ALTER TABLE pony_retrieval_mf_queue DROP COLUMN origin_at,DROP COLUMN from_purge")
        exec(c,"DELETE FROM pony_retrieval_migrations WHERE version>=?",heldVersion)
        ledger(c)
      }
      // Exercise the held-layout upgrade on its own: a later migration intentionally refuses this populated vector store.
      db.tx { c =>
        Using.resource(c.createStatement())(_.execute(ManifestSchema.heldDdl))
        exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",heldVersion,RetrievalChecks.hash(ManifestSchema.heldDdl))
      }
      assertEquals(db.tx(ledger).dropRight(1),before)
      assertEquals(db.work(_.manifestHead(id).map(_.pin)),Some(pin))
      val page=db.work(_.publishedVectors(id,pin,0,1,deadline)(approved))
      assertEquals(page.held.vectors,mode)
      assertEquals(page.pieces,Vector(PublishedVector(0,body.id,HeldOrdinal.Dense,vector)))
    }
  }
}

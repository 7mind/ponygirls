package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.*
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.Connection
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Using

class ScopeSqlTest extends munit.FunSuite {
  import Jdbc.*
  private val reader="reader"
  private val host="host"
  private val group="shared-group"
  private val visibleSource=source("shared","alpha",Set.empty).copy(admissionOwner=Some(host))
  private def shared(u: RetrievalUnit): Unit = {
    u.setAdmissionEnabled(reader,true); u.setAdmissionEnabled(host,true)
    u.setAdmissionMembership(reader,group,true); u.setAdmissionMembership(host,group,true)
    u.put(visibleSource)
  }
  private def readerQuery(mode: RetrievalMode): RetrievalQuery = query(mode).withReader(reader)
  private def values(q: RetrievalQuery,key: AttributeKey,budget: ValuesBudget): ValuesQuery =
    ValuesQuery(q.scope,ValueCorpus.Heads,key,ValueOrder.ByValue,None,None,10,budget)

  test("reader search chooses its scan and ranks publications in the same snapshot after a membership revocation") {
    val threshold=10; val window=2
    val f=new PgFixture(Some(profile),window,threshold)
    val nearby=source("nearby","alpha",Set.empty).copy(admissionOwner=Some(reader),
      chunks=List.tabulate(threshold-1)(i => InputChunk(s"nearby-$i","alpha",provenance)))
    val farther=source("farther","alpha",Set.empty).copy(admissionOwner=Some(reader))
    f.store.unit { u =>
      shared(u); u.putAll(Seq(nearby,farther))
      var claim=u.claim(30,java.time.Instant.now())
      while(claim.nonEmpty) {
        val work=claim.get
        val embedding=if(work.sourceId==nearby.id) vector else List(0.6,0.8,0.0)
        u.accept(work,0,List.fill(work.chunks.size)(embedding)); u.publish(work)
        claim=u.claim(30,java.time.Instant.now())
      }
      u.put(visibleSource.copy(id="pending"))
    }
    f.tx(c => DirectAnnReadFixture.ensureReady(c,profile.space.dimensions))
    val q=readerQuery(RetrievalMode.Semantic)
    val before=f.store.search(q)
    // Eleven admitted chunks take ANN. Its chunk window is eight, all from the nearest source.
    assertEquals((before.hits.map(_.id),before.total,before.pending),(List(nearby.id),1L,1L))
    f.tx { c =>
      assertEquals(c.getTransactionIsolation,Connection.TRANSACTION_READ_COMMITTED)
      var configured=false; var revoked=false
      val interleaved=Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,args) => {
        if(method.getName=="prepareStatement") {
          val sql=args(0).asInstanceOf[String]
          if(sql.startsWith("SET LOCAL hnsw.")) configured=true
          if(sql.startsWith("WITH scoped AS")) {
            assert(configured && !revoked)
            f.store.unit(_.setAdmissionMembership(reader,group,false))
            revoked=true
          }
        }
        try method.invoke(c,Option(args).getOrElse(Array.empty[AnyRef])*)
        catch { case e: InvocationTargetException => throw e.getCause }
      }).asInstanceOf[Connection]
      val result=f.index.search(interleaved,q,Some(vector))
      assert(revoked)
      // Ten remain; a fresh call takes the exact source window, regardless of chunk multiplicity.
      val after=f.index.search(c,q,Some(vector))
      assertEquals((after.hits.map(_.id),after.total,after.pending),(List(nearby.id,farther.id),2L,0L))
      assertEquals(result,after)
    }
  }

  test("an admitted value cursor delivers the measured snapshot after membership and values change") {
    val f=new PgFixture(None)
    f.store.unit(shared)
    val request=values(readerQuery(RetrievalMode.Lexical),field,ValuesBudget.Unrestricted)
    val raw=AttributeValue("controlled")
    f.tx { c =>
      val reads=f.index.reads(c)
      val charged=request.copy(budget=ValuesBudget.Admitted(5.seconds,bytes => {
        assertEquals(bytes,ValueCount.bytes(raw,1L))
        f.store.unit { u =>
          u.setAdmissionMembership(reader,group,false)
          u.describe(visibleSource.id,visibleSource.version,Vector.empty,Set.empty,true,false,None)
        }
      }))
      assertEquals(reads.values(charged),List(ValueCount(raw,1L)))
      assertEquals(reads.values(request),Nil)
    }
  }

  test("reader and group keys at the byte bound are not btree keys or digest identities") {
    val f=new PgFixture(None)
    val drawn=new java.util.Random(864201L)
    def wide(): String = "\u0000"+String.valueOf(Array.fill(RetrievalChecks.MaxSourceIdBytes-1)((33+drawn.nextInt(94)).toChar))
    val (r,o,g)=(wide(),wide(),wide())
    val q=query(RetrievalMode.Lexical).withReader(r).copy(among=Some(SourceIds.of(Set(visibleSource.id))))
    f.store.unit { u =>
      for (_ <- 1 to 2) {
        u.setAdmissionEnabled(r,true); u.setAdmissionEnabled(o,true)
        u.setAdmissionMembership(r,g,true); u.setAdmissionMembership(o,g,true)
      }
      u.put(visibleSource.copy(admissionOwner=Some(o)))
      assert(u.visible(q,visibleSource.id))
      u.setAdmissionMembership(o,g,false)
      assert(!u.visible(q,visibleSource.id))
    }
  }

  test("v7 leaves a v6 head and its raw pair alone, with an empty reader relation") {
    val schema="scope_upgrade_"+UUID.randomUUID().toString.replace("-","")
    PostgresBackend.tx { c => exec(c,"CREATE EXTENSION IF NOT EXISTS vector"); exec(c,s"CREATE SCHEMA $schema") }
    def tx[A](body: Connection => A): A = PostgresBackend.tx { c => exec(c,s"SET LOCAL search_path TO $schema,public"); body(c) }
    try {
      val index=new PostgresRetrieval("scope-upgrade",None)
      val ns=key(index.namespace); val id=key("head")
      val original=AttributeValue("\u0000İΟΣ\\000\u0000ΣA")
      val rule=ponygirls.retrieval.lexical.LexicalRule.id
      def held(c: Connection): List[String] = rows(c,"SELECT xmin::text||':'||ctid::text FROM ONLY pony_retrieval_attributes WHERE namespace=?",ns)(_.getString(1))
      val before=tx { c =>
        exec(c,"CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
        Schema.migrations.takeWhile(_._1<7).foreach { (number,ddl) =>
          Using.resource(c.createStatement())(_.execute(ddl))
          exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",number,RetrievalChecks.hash(ddl))
        }
        exec(c,"INSERT INTO pony_retrieval_lex_rules(namespace,name,revision,spec_sha256) VALUES(?,?,?,?)",ns,rule.name,rule.revision,rule.specSha256)
        exec(c,"INSERT INTO pony_retrieval_sources(namespace,id,version,input_digest,target_profile,epoch,head_generation) VALUES(?,?,?,?,?,1,?)",
          ns,id,key("one"),RetrievalChecks.hash("[]"),"","head")
        exec(c,"INSERT INTO pony_retrieval_audience VALUES(?,?,?)",ns,id,key(reader))
        exec(c,"INSERT INTO pony_retrieval_attributes VALUES(?,?,?,?)",ns,id,field.value,bytes(original.value))
        held(c)
      }
      tx(index.initialize)
      tx { c =>
        assertEquals(held(c),before)
        val principal=values(query(RetrievalMode.Lexical),field,ValuesBudget.Admitted(5.seconds,n => assertEquals(n,ValueCount.bytes(original,1L))))
        assertEquals(index.values(c,principal.copy(contains=Some("i\u0307ος\\000\u0000σa"))),List(ValueCount(original,1L)))
        assertEquals(index.values(c,principal.copy(scope=readerQuery(RetrievalMode.Lexical).scope,budget=ValuesBudget.Unrestricted)),Nil)
      }
    } finally PostgresBackend.tx(c => exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

  private val LargeNamespace=3000
  private val rare=AttributeKey.parse("rare")
  private def planFixture[A](run: (PostgresRetrieval,Connection) => A): A = PostgresBackend.tx { c =>
    val schema="scope_plan_"+UUID.randomUUID().toString.replace("-","")
    exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
    exec(c,s"CREATE SCHEMA $schema")
    exec(c,s"SET LOCAL search_path TO $schema,public")
    val index=new PostgresRetrieval("scope-plan",Some(profile),CandidatePolicy.candidatesPerLeg,SemanticScan.Exact)
    index.initialize(c)
    val u=index.on(c)
    shared(u)
    u.put(visibleSource.copy(audience=Set(reader),attributes=Vector(ProjectionAttribute(rare,AttributeValue("found")))))
    val claim=u.claim(30,java.time.Instant.now()).get
    u.accept(claim,0,List(vector)); u.publish(claim)
    val ns=key(index.namespace)
    // A representative namespace with published chunks, many disjoint owners/groups and one uncommon key.
    exec(c,"""INSERT INTO pony_retrieval_sources(namespace,id,version,input_digest,target_profile,epoch,head_generation,published)
      SELECT ?,'noise-'||n,?,?,?,1,'head-'||n,'generation-'||n FROM generate_series(1,?) n""",ns,key("one"),RetrievalChecks.hash("[]"),profile.id,LargeNamespace)
    exec(c,"""INSERT INTO pony_retrieval_generations(namespace,id,source_id,version,profile,space,policy)
      SELECT namespace,published,id,version,target_profile,?,? FROM pony_retrieval_sources WHERE namespace=? AND starts_with(id,'noise-')""",profile.space.id,bytes(profile.policy),ns)
    exec(c,s"""INSERT INTO pony_retrieval_chunks(namespace,generation,source_id,id,chunk_id,ordinal,body,provenance,${LexicalColumns.columns},embedding,profile,${ManifestAnn.EntryId})
      SELECT s.namespace,s.published,s.id,s.id||':'||ch.chunk_id,ch.chunk_id,ch.ordinal,ch.body,ch.provenance,${LexicalColumns.qualified("ch")},ch.embedding,ch.profile,ch.${ManifestAnn.EntryId}
      FROM pony_retrieval_sources s JOIN pony_retrieval_chunks ch ON ch.namespace=s.namespace AND ch.source_id=? WHERE s.namespace=? AND starts_with(s.id,'noise-')""",key(visibleSource.id),ns)
    exec(c,"""INSERT INTO pony_retrieval_audience SELECT namespace,id,? FROM pony_retrieval_sources WHERE namespace=? AND starts_with(id,'noise-')""",key(reader),ns)
    exec(c,"""INSERT INTO pony_retrieval_attributes SELECT namespace,id,?,convert_to(id,'UTF8') FROM pony_retrieval_sources WHERE namespace=? AND starts_with(id,'noise-')""",field.value,ns)
    exec(c,"""INSERT INTO pony_retrieval_source_admission SELECT namespace,id,convert_to(id,'UTF8') FROM pony_retrieval_sources WHERE namespace=? AND starts_with(id,'noise-')""",ns)
    exec(c,"""INSERT INTO pony_retrieval_enabled_accounts SELECT namespace,account FROM pony_retrieval_source_admission WHERE namespace=? AND starts_with(source_id,'noise-')""",ns)
    exec(c,"""INSERT INTO pony_retrieval_memberships SELECT namespace,account,account FROM pony_retrieval_source_admission WHERE namespace=? AND starts_with(source_id,'noise-')""",ns)
    exec(c,"ANALYZE pony_retrieval_audience,pony_retrieval_sources,pony_retrieval_generations,pony_retrieval_chunks,pony_retrieval_attributes,pony_retrieval_extra_attributes,pony_retrieval_source_admission,pony_retrieval_enabled_accounts,pony_retrieval_memberships")
    val result=run(index,c)
    exec(c,s"DROP SCHEMA $schema CASCADE")
    result
  }
  private def explain(c: Connection,plan: RetrievalPlan): String = one(c,"EXPLAIN (FORMAT JSON) "+plan.sql,plan.args*)(_.getString(1)).get

  private val ruleProbe="pony_retrieval_chunks_namespace_idx" // partial on lex_build IS NULL
  private def assertChunkProbes(plan: String,keys: Map[String,String]): Unit = {
    val root=io.circe.parser.parse(plan).toOption.get.hcursor.downArray.get[io.circe.Json]("Plan").toOption.get
    def chunkNodes(node: io.circe.Json): List[io.circe.HCursor] = {
      val current=node.hcursor
      val here=Option.when(current.get[String]("Relation Name").contains("pony_retrieval_chunks"))(current)
      here.toList++current.get[List[io.circe.Json]]("Plans").getOrElse(Nil).flatMap(chunkNodes)
    }
    chunkNodes(root).foreach { scan =>
      val index=scan.get[String]("Index Name").toOption
      val condition=scan.get[String]("Index Cond").getOrElse("")
      assert(index.flatMap(keys.get).exists(key => (s"\\b$key = ").r.findFirstIn(condition).nonEmpty),plan)
    }
  }

  test("reader search drives the exact vector leg by indexed reader groups, owner bindings and generations") {
    val q=readerQuery(RetrievalMode.Semantic)
    planFixture { (index,c) =>
      val plan=explain(c,index.plan(c,q,Some(vector)))
      assert(plan.contains("pony_retrieval_memberships_group"),plan)
      assert(plan.contains("pony_retrieval_source_admission_owner"),plan)
      assert(plan.contains("pony_retrieval_chunks_generation"),plan)
      assertChunkProbes(plan,Map(ruleProbe -> "namespace","pony_retrieval_chunks_generation" -> "generation","pony_retrieval_chunks_pkey" -> "id"))
      assertEquals(index.search(c,q,Some(vector)).hits.map(_.id),List(visibleSource.id))
    }
  }

  test("a value page seeks the attribute key instead of walking the namespace's chunks") {
    val q=values(query(RetrievalMode.Lexical),rare,ValuesBudget.Unrestricted)
    planFixture { (index,c) =>
      val plan=explain(c,index.valuesPlan(q))
      assert(plan.contains("pony_retrieval_attributes_key"),plan)
      assertChunkProbes(plan,Map(ruleProbe -> "namespace"))
      assertEquals(index.values(c,q),List(ValueCount(AttributeValue("found"),1L)))
    }
  }
}

package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.*

final class LexicalLayoutTest extends munit.FunSuite {
  test("a selective key uses the lexical GIN on 20000 head chunks; complement scans exact members") {
    val f=new PgFixture(None)
    val chunks=List.tabulate(20000)(n => InputChunk(n.toString,if(n==19999) "needle" else "common",provenance))
    f.store.put(source("one","",Set("reader")).copy(chunks=chunks))
    f.tx { c =>
      Jdbc.exec(c,"ANALYZE pony_retrieval_head_chunks"); Jdbc.exec(c,"ANALYZE pony_retrieval_sources")
      def explain(text: String): String = {
        val plan=f.index.plan(c,query(RetrievalMode.Lexical).copy(text=text),None)
        Jdbc.rows(c,"EXPLAIN (ANALYZE, COSTS OFF) "+plan.sql,plan.args*)(_.getString(1)).mkString("\n")
      }
      val positive=explain("needle"); val negative=explain("-needle")
      assert(positive.contains("Bitmap Index Scan on pony_retrieval_head_lex_keys"),positive)
      assert(!negative.contains("pony_retrieval_head_lex_keys"),negative)
      for((q,id,score) <- List(("needle","19999",1.0),("-needle","0",0.0))) {
        val page=f.index.search(c,query(RetrievalMode.Lexical).copy(text=q),None)
        assertEquals(page.hits.map(h => h.chunk.id -> h.score),List(id -> score))
      }
    }
  }

  test("lossy prefilter hits still compare the entire long term for positive and negative atoms") {
    val f=new PgFixture(Some(profile)); val word="界"*1500
    f.store.put(source("exact",word,Set("reader"))); f.store.put(source("collision",word.dropRight(1)+"橋",Set("reader")))
    f.store.publishAll()
    f.tx { c =>
      for(table <- List("pony_retrieval_head_chunks","pony_retrieval_chunks")) {
        val ns=Jdbc.key(f.index.namespace)
        assertEquals(Jdbc.exec(c,s"UPDATE $table SET lex_keys=(SELECT lex_keys FROM $table WHERE namespace=? AND source_id=?) WHERE namespace=? AND source_id=?",ns,Jdbc.key("exact"),ns,Jdbc.key("collision")),1)
      }
    }
    def hits(q: String)=f.store.search(query(RetrievalMode.Lexical).copy(text=q)).hits.map(h => h.id -> h.score)
    assertEquals(hits(word),List("exact" -> 1.0)); assertEquals(hits("-"+word),List("collision" -> 0.0))
    val pos=f.store.search(query(RetrievalMode.Hybrid).copy(text=word)).hits
    assertEquals(pos.map(_.id),List("exact","collision")); assertEquals(pos(1).score,1d/61)
  }

  test("empty lexical reads do not bind the namespace; the first projection binds it and an incomplete build refuses live handles") {
    val f=new PgFixture(None); val ns=Jdbc.key(f.index.namespace)
    def ruleRows=f.tx(c => Jdbc.one(c,"SELECT count(*) FROM pony_retrieval_lex_rules WHERE namespace=?",ns)(_.getInt(1)).get)
    assertEquals(f.store.search(query(RetrievalMode.Lexical)).total,0L); assertEquals(ruleRows,0)
    f.store.put(source("one","alpha",Set("reader"))); assertEquals(ruleRows,1)
    f.tx(c => Jdbc.exec(c,"UPDATE pony_retrieval_lex_rules SET ready=false WHERE namespace=?",ns))
    val error=intercept[RetrievalError](f.store.search(query(RetrievalMode.Lexical)))
    assertEquals(error.code,"config"); assert(error.detail.contains("rebuild")); assert(error.detail.contains(f.index.namespace))
    assertEquals(intercept[RetrievalError](f.store.put(source("two","beta",Set("reader")))).code,"config")
  }

  test("outstanding checks attribution's rule even when the projection itself is invalid") {
    val f=new PgFixture(Some(profile)); val s=source("published","alpha",Set("reader"))
    f.store.put(s); f.store.publishAll()
    val policy=ponygirls.auth.IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val controlled=PostgresBackend.adapter(f.index.namespace,Some(profile),Some(policy))
    f.tx(controlled.initialize)
    val invalid=List(s.copy(version=""))
    assertEquals(f.tx(c => controlled.outstanding(c,invalid)),Outstanding(Set(s.id),Set(s.id)))
    assert(PostgresBackend.replaceRuleDigest(f.index.namespace,lexical.LexicalRule.id.specSha256,RetrievalChecks.hash("another rule")))
    assertEquals(intercept[RetrievalError](f.tx(c => controlled.outstanding(c,invalid))).code,"config")
  }

  test("a page planned before a rule change does not execute its corpus ranking or pending count on the new snapshot") {
    val f=new PgFixture(Some(profile)); f.store.put(source("one","alpha",Set("reader"))); f.store.publishAll()
    val plans=f.tx(c => List(RetrievalMode.Lexical,RetrievalMode.Hybrid).map(m => f.index.plan(c,query(m).copy(text="-absent"),Some(vector))))
    def loops(plan: RetrievalPlan): List[Int] = f.tx { c =>
      val explain=Jdbc.one(c,"EXPLAIN (ANALYZE, FORMAT JSON) "+plan.sql,plan.args*)(_.getString(1)).get
      def visits(node: io.circe.Json): List[Int] = {
        val cursor=node.hcursor
        // The entity count and page read the ranked set. The pending count also reads scoped sources as `s`.
        val relevant=cursor.get[String]("CTE Name").contains("result_entities") ||
          (cursor.get[String]("Relation Name").contains("pony_retrieval_sources") && cursor.get[String]("Alias").exists(_.matches("s(_[0-9]+)?")))
        Option.when(relevant)(cursor.get[Int]("Actual Loops").toOption.get).toList ++ cursor.get[List[io.circe.Json]]("Plans").getOrElse(Nil).flatMap(visits)
      }
      visits(io.circe.parser.parse(explain).toOption.get.asArray.get.head.hcursor.downField("Plan").focus.get)
    }
    plans.foreach(p => assert(loops(p).exists(_>0)))
    f.tx(c => Jdbc.exec(c,"UPDATE pony_retrieval_lex_rules SET ready=false WHERE namespace=?",Jdbc.key(f.index.namespace)))
    plans.foreach { p => val actual=loops(p); assert(actual.nonEmpty && actual.forall(_==0),actual) }
  }

  test("the adaptive scan refuses an incompatible rule while choosing its window, before the ranked statement") {
    val f=new PgFixture(Some(profile),1,0); f.store.put(source("one","alpha",Set("reader"))); f.store.publishAll()
    f.tx(c => Jdbc.exec(c,"UPDATE pony_retrieval_lex_rules SET ready=false WHERE namespace=?",Jdbc.key(f.index.namespace)))
    val d=profile.space.dimensions; val q=query(RetrievalMode.Hybrid)
    f.tx { c =>
      def refused(): Unit = {
        val error=intercept[RetrievalError](f.index.search(c,q,Some(vector)))
        assertEquals(error.code,"config"); assert(!error.getCause.isInstanceOf[ManifestAnnIndex.NotReady])
        val nodes=DirectAnnReadFixture.nodes(DirectAnnReadFixture.explain(c,f.index.plan(c,q,Some(vector))))
        assert(!nodes.exists(n => DirectAnnReadFixture.ran(n) && (n.get[String]("CTE Name").exists(Set("ranked","result_entities")) ||
          n.get[String]("Relation Name").exists(Set(ManifestAnn.Entries,"pg_index")))),nodes.map(_.value))
      }
      DirectAnnReadFixture.ensureReady(c,d); refused(); Jdbc.exec(c,s"DROP INDEX ${ManifestAnnIndex.name(d)}"); refused()
    }
  }

  test("the statements and their parameter types do not depend on the words or phrase offsets") {
    val f=new PgFixture(Some(profile))
    f.tx { c =>
      for(mode <- List(RetrievalMode.Lexical,RetrievalMode.Hybrid)) {
        def plan(text: String)=f.index.plan(c,query(mode).copy(text=text),Some(vector))
        val a=plan("\"gold the bridge\" -fog"); val b=plan("\"nickel river\" -rain")
        assertEquals(a.sql,b.sql); assertEquals(a.args.map(_.getClass.getName),b.args.map(_.getClass.getName))
        assert(!a.sql.contains("bridge") && !b.sql.contains("nickel"))
        assertEquals(plan("alpha beta or alpha gamma").sql,plan("alpha beta or delta gamma").sql)
      }
    }
  }
}

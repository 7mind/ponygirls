package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreferenceSql}
import scala.util.Random
import ponygirls.retrieval.{Vectors as _,*}
import ponygirls.retrieval.contract.ControlledFixtures

/** Plant, queries and executed-page observations shared with the measurement. The same Store can be
  * read through search without changing the generation, insertion order, query or expected hit. */
private[postgres] object DirectAnnReadFixture {
  import Jdbc.*
  import DirectAnnFixture.{Publication,Store}
  val namespace="direct-ann-measurement"
  private val ns=key(namespace)
  val window=CandidatePolicy.candidatesPerLeg
  final case class Chunk(source: String,ordinal: Int,v: List[Double])
  final case class Ask(id: String,v: List[Double],limit: Int)
  def profile(d: Int)=DirectAnnFixture.Window.profile.copy(space=DirectAnnFixture.Window.profile.space.copy(dimensions=d))
  def vector(v: List[Double])=VectorText(Vectors.sql(v,v.size))

  def analyze(c: Connection): Unit = {
    exec(c,s"ANALYZE ${ManifestAnn.Entries},pony_retrieval_chunks,pony_retrieval_sources,pony_retrieval_generations,"+
      "pony_retrieval_audience,pony_retrieval_attributes,pony_retrieval_source_admission,pony_retrieval_enabled_accounts,pony_retrieval_memberships")
    ()
  }

  /** The fixture supplies pinned versions and genuine lexical fields. Seed a single chunk per source,
    * convert the small store, then insert the experiment's chunks in declared order against an empty old
    * graph. Entries are in first-appearance order, one per wire value. Check bytes when resolving links. */
  def plant(store: Store,p: RetrievalProfile,chunks: Seq[Chunk]): Unit = {
    val first=chunks.distinctBy(_.source)
    store.plant(first.map { ch =>
      Publication(namespace,p,ControlledFixtures.source(ch.source,"alpha",Set("reader",ch.source)),List(ch.v))
    }.toList)
    store.upgrade()
    store.tx { c =>
      exec(c,"CREATE TEMP TABLE seed ON COMMIT DROP AS SELECT * FROM pony_retrieval_chunks")
      exec(c,"TRUNCATE pony_retrieval_chunks"); exec(c,s"DELETE FROM ${ManifestAnn.Entries}")
      exec(c,"CREATE TEMP TABLE feed (pos integer PRIMARY KEY, source_id text, ordinal integer, chunk_id text, embedding vector) ON COMMIT DROP")
      // A byte-verified input relation in the caller's store. Keep large vector lists out of a single bind.
      val batch=128
      chunks.iterator.zipWithIndex.grouped(batch).foreach { xs =>
        val args=xs.toList.flatMap { (ch,i) => List[Value](i,key(ch.source),ch.ordinal,key(s"chunk-${ch.ordinal}"),vector(ch.v)) }
        exec(c,s"INSERT INTO feed VALUES ${xs.map(_ => "(?,?,?,?,?::vector)").mkString(",")}",args*)
      }
      exec(c,s"""INSERT INTO ${ManifestAnn.Entries}(namespace,profile,space,digest,embedding)
        SELECT ?,?,?,sha256(bits),embedding FROM (SELECT DISTINCT ON (bits) pos,bits,embedding
        FROM (SELECT pos,vector_send(embedding) AS bits,embedding FROM feed) wires ORDER BY bits,pos) distinct_inputs ORDER BY pos""",ns,p.id,p.space.id)
      exec(c,s"ANALYZE ${ManifestAnn.Entries}"); exec(c,"ANALYZE feed"); exec(c,"ANALYZE seed")
      for(start <- chunks.indices by batch) {
        val inserted=exec(c,s"""INSERT INTO pony_retrieval_chunks(namespace,generation,source_id,id,chunk_id,ordinal,body,provenance,${LexicalColumns.columns},embedding,profile,${ManifestAnn.EntryId})
          SELECT s.namespace,s.generation,s.source_id,s.source_id||':'||f.chunk_id,f.chunk_id,f.ordinal,s.body,s.provenance,${LexicalColumns.qualified("s")},f.embedding,s.profile,e.id
          FROM feed f JOIN seed s ON s.source_id=f.source_id JOIN ${ManifestAnn.Entries} e ON e.namespace=s.namespace AND e.profile=s.profile AND e.space=?
            AND e.digest=sha256(vector_send(f.embedding)) AND vector_send(e.embedding)=vector_send(f.embedding)
          WHERE f.pos>=? AND f.pos<? ORDER BY f.pos""",p.space.id,start,start+batch)
        require(inserted==batch.min(chunks.size-start),"incomplete synthetic links")
      }
      exec(c,ManifestAnnIndex.createSql(p.space.dimensions)); analyze(c)
    }
  }

  def explain(c: Connection,plan: RetrievalPlan): String =
    one(c,"EXPLAIN (ANALYZE, BUFFERS, SETTINGS, FORMAT JSON) "+plan.sql,plan.args*)(_.getString(1)).get
  def nodes(json: String): List[io.circe.HCursor] = nodes(json,Set.empty)
  def nodes(json: String,excludeSubplans: Set[String]): List[io.circe.HCursor] = {
    def walk(n: io.circe.Json): List[io.circe.HCursor] = {
      val h=n.hcursor
      if(h.get[String]("Subplan Name").exists(excludeSubplans)) Nil
      else h :: h.get[List[io.circe.Json]]("Plans").getOrElse(Nil).flatMap(walk)
    }
    walk(io.circe.parser.parse(json).toOption.get.hcursor.downArray.get[io.circe.Json]("Plan").toOption.get)
  }
  def ran(n: io.circe.HCursor): Boolean = n.get[Int]("Actual Loops").exists(_>0)
  def walked(json: String,dimensions: Int): Boolean =
    nodes(json).exists(n => ran(n) && n.get[String]("Index Name").contains(ManifestAnnIndex.name(dimensions)))
  def ensureReady(c: Connection,dimensions: Int): Unit = {
    if(ManifestAnnIndex.state(c,dimensions)==ManifestAnnIndex.State.Absent) exec(c,ManifestAnnIndex.createSql(dimensions))
    ManifestAnnIndex.requireReady(c,dimensions)
  }
  def randomVectors(d: Int): (List[Double],Vector[Chunk],Vector[Chunk]) = {
    val rng=new Random(873219L)
    def draw(): List[Double]={ val v=List.fill(d)(rng.nextGaussian()); val norm=math.sqrt(v.map(x => x*x).sum); v.map(_/norm) }
    val centre=draw(); val drawn=Vector.fill(408)(draw())
    val ordered=drawn.sortBy(v => -v.zip(centre).map((a,b) => a*b).sum)
    val targets=ordered.take(8).zipWithIndex.map((v,i) => Chunk(s"target-$i",0,v))
    val rest=drawn.filterNot(targets.map(_.v).toSet).zipWithIndex.map((v,i) => Chunk(s"distinct-${i/100}",i%100,v))
    (centre,targets,rest)
  }
  val orders=List("forward","reverse","seeded")
  def inOrder[A](xs: Vector[A],order: String): Vector[A] = order match {
    case "forward" => xs
    case "reverse" => xs.reverse
    case "seeded" => new Random(93671L).shuffle(xs)
  }
  def corpus(p: RetrievalProfile,g: Int,order: String): (Seq[Chunk],Seq[Ask]) = {
    val (centre,targets,rest)=randomVectors(p.space.dimensions)
    val equal=Vector.tabulate(g)(i => Chunk(s"duplicate-${i%4}",i/4,centre))
    val input=equal++rest++targets
    val chunks=inOrder(input,order)
    (chunks,targets.map(t => Ask(t.source,t.v,1)) :+ Ask("centre",centre,if(g==0) 1 else 4))
  }
}

class DirectAnnReadTest extends munit.FunSuite {
  import DirectAnnFixture.{Mixed,Window,Store}
  import Jdbc.*
  private val productionFetch=CandidatePolicy.candidatesPerLeg.toLong*PostgresCandidatePolicy.annChunksPerCandidate

  private def provision(store: Store,profile: RetrievalProfile): Unit = store.tx { c =>
    exec(c,ManifestAnnIndex.createSql(profile.space.dimensions)); DirectAnnReadFixture.analyze(c)
  }
  private def statement(ns: String,p: RetrievalProfile,q: RetrievalQuery,v: List[Double],fetch: Long,
    allowed: String => String,broad: String): RetrievalPlan = {
    val n=key(ns); val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(v,p.space.dimensions))
    val g=DirectAnnScan.gate(p.space.dimensions,broad)
    val l=DirectAnnScan.leg(n,p,wanted,ScopeSql.sources(n,q.scope,false),allowed,fetch)
    RetrievalPlan(s"""WITH wanted AS MATERIALIZED(SELECT ?::vector AS v),${g.sql},picked AS MATERIALIZED(${l.sql})
      SELECT ann_gate.state AS ann_state,ch.source_id,ch.ordinal,ch.chunk_id,ch.generation,picked.distance FROM ann_gate
      LEFT JOIN picked ON true LEFT JOIN pony_retrieval_chunks ch ON ch.namespace=? AND ch.id=picked.id
      ORDER BY picked.distance,picked.source_id,picked.ordinal""",List[Value](wanted)++g.args++l.args:+n)
  }
  private final case class Ref(id: String,ordinal: Int,chunk: String,pin: String)
  private def read(c: Connection,p: RetrievalProfile,plan: RetrievalPlan): List[Ref] = {
    DirectAnnScan.read(c,p.space.dimensions,plan) { r =>
      Option(r.getString("source_id")).map(s => Ref(unkey(s),r.getInt("ordinal"),unkey(r.getString("chunk_id")),r.getString("generation")))
    }.flatten
  }

  for(g <- List(0,400,4000); order <- DirectAnnReadFixture.orders) test(s"equal-vector centre $g with $order insertion order") {
    import DirectAnnReadFixture.*
    val p=profile(Window.dimensions); val (chunks,asks)=corpus(p,g,order)
    DirectAnnFixture.withPredecessor { store =>
      plant(store,p,chunks)
      val control=store.reader(namespace,p,SemanticScan.Exact)
      val broad=store.reader(namespace,p,SemanticScan.Adaptive(0))
      store.tx { c => asks.foreach { a =>
        val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",limit=a.limit)
        val exact=control.search(c,q,Some(a.v)); val actual=broad.search(c,q,Some(a.v))
        val (hits,total,pending)=(actual.hits,actual.total,actual.pending)
        if(a.id!="centre") assertEquals(hits.head.id,a.id)
        else if(g>0 && chunks.size<=productionFetch) assertEquals(hits.map(h => h.id -> h.chunk.id),(0 until 4).map(i => s"duplicate-$i" -> "chunk-0").toList)
        if(chunks.size<=productionFetch) { assertEquals(hits,exact.hits); assertEquals(total,exact.total) }
        else assertEquals(hits.head,exact.hits.head)
        assertEquals(pending,exact.pending)
      } }
      if(chunks.size>productionFetch) {
        val q=ControlledFixtures.query(RetrievalMode.Hybrid).copy(text="alpha")
        store.tx(c => exec(c,s"DROP INDEX ${ManifestAnnIndex.name(p.space.dimensions)}"))
        store.tx { c =>
          val e=intercept[RetrievalError](broad.search(c,q,Some(asks.head.v)))
          assertEquals(e.code,"config"); assertEquals(e.getCause,ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent))
        }
      }
    }
  }

  test("ordinary broad search walks the shared entry graph on the measured crowding corpus") {
    import DirectAnnReadFixture.*
    val p=profile(Window.dimensions); val (chunks,asks)=corpus(p,400,"forward")
    DirectAnnFixture.withPredecessor { store =>
      plant(store,p,chunks)
      store.tx { c =>
        val index=store.reader(namespace,p,SemanticScan.Adaptive(0))
        val exact=store.reader(namespace,p,SemanticScan.Exact)
        val target=asks.head
        val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",limit=target.limit)
        val result=index.search(c,q,Some(target.v))
        val plan=index.plan(c,q,Some(target.v))
        val json=explain(c,plan)
        println(s"ordinary crowding page hits=${result.hits.map(_.id)} total=${result.total}\n${plan.sql}\n${plan.args.mkString("\n")}\n$json")
        assert(walked(json,p.space.dimensions))
        assertEquals(result.hits,exact.search(c,q,Some(target.v)).hits)
      }
    }
  }

  test("serving pin, compatible binding, reader scope and consent of every indexed owner intersect") {
    val p=Mixed.profile; val n=key(Mixed.namespace); val service=PostgresBackend.service
    val policy=IndexingPolicy(defaultEnabled=false,allowOptIn=true,allowOptOut=true)
    val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(principals=SourceAdmission.Reader("guest"),text="")
    val oldOwners=List("author","editor"); val headOwner="replacement-editor"
    val grant=(c: Connection,id: String,choice: IndexingChoice) => IndexingPreferenceSql.store(c,service,policy).setChoice(id,choice)
    val exact=new PostgresRetrieval(Mixed.namespace,Some(p),service,policy,SemanticScan.Exact)
    val broad=new PostgresRetrieval(Mixed.namespace,Some(p),service,policy,SemanticScan.Adaptive(0))
    val leg=statement(Mixed.namespace,p,q,Mixed.vector,productionFetch,
      owners => IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,owners),"true")
    DirectAnnFixture.withLinked { store =>
      provision(store,p)
      store.tx { c =>
        IndexingPreferenceSql.initialize(c)
        // The predecessor fixture is uncontrolled. Give generations the old attributed owners and set the
        // current heads independently; reading through the controlled handle must not substitute those heads.
        exec(c,"UPDATE pony_retrieval_generations SET owner_keys=ARRAY[?::text,?::text] WHERE namespace=?",
          IndexingPreferenceSql.ownerKey(oldOwners.head),IndexingPreferenceSql.ownerKey(oldOwners.last),n)
        exec(c,"UPDATE pony_retrieval_sources SET owner_keys=ARRAY[?::text] WHERE namespace=?",IndexingPreferenceSql.ownerKey(headOwner),n)
        grant(c,oldOwners.head,IndexingChoice.Enable); grant(c,headOwner,IndexingChoice.Enable)
        exact.setAdmissionEnabled(c,"guest",true)
        for(g <- List("g1","g2"); who <- List("reader","guest")) exact.setAdmissionMembership(c,who,g,true)
        assertEquals(read(c,p,leg),Nil); assertEquals(exact.search(c,q,Some(Mixed.vector)).hits,Nil)
        assertEquals(broad.search(c,q,Some(Mixed.vector)).hits,Nil)
        grant(c,oldOwners.last,IndexingChoice.Enable); grant(c,headOwner,IndexingChoice.Disable)
        val serving=Mixed.publications.head
        assertEquals(read(c,p,leg).map(h => (h.id,h.ordinal,h.pin)).sortBy(_._2),serving.vectors.indices.toList.map(i => (serving.projection.id,i,serving.pin)))
        val oracle=exact.search(c,q,Some(Mixed.vector))
        assertEquals(oracle.hits.map(h => h.id -> h.generation),List(serving.projection.id -> serving.pin))
        assertEquals(broad.search(c,q,Some(Mixed.vector)),oracle)
        grant(c,oldOwners.last,IndexingChoice.Disable)
        assertEquals(broad.search(c,q,Some(Mixed.vector)).hits,Nil)
        grant(c,oldOwners.last,IndexingChoice.Enable)
        exact.setAdmissionMembership(c,"guest","g1",false); exact.setAdmissionMembership(c,"guest","g2",false)
        assertEquals(read(c,p,leg),Nil); assertEquals(broad.search(c,q,Some(Mixed.vector)).hits,Nil)
      }
    }
  }

  private def item(ns: String,p: RetrievalProfile,id: String,vs: List[List[Double]]): DirectAnnFixture.Publication = {
    val src=ControlledFixtures.source(id,"alpha",Set("reader"))
    DirectAnnFixture.Publication(ns,p,src.copy(chunks=vs.indices.map(i => src.chunks.head.copy(id=s"chunk-$i")).toList),vs)
  }

  for(build <- DirectAnnReadFixture.orders) test(s"equal half-distances merge by encoded source and ordinal on adjacent pages ($build)") {
    DirectAnnFixture.withPredecessor { store =>
      val ns=DirectAnnReadFixture.namespace; val p=Mixed.profile; val nearest=List(1d,0d,0d)
      val a=List(1d,0.25d,0d); val b=List(1d,-0.25d,0d); val far=List(0d,0d,1d)
      val chunks=Vector("n" -> List(nearest),"a" -> List(a,b,a),"b" -> List(a),
        "c" -> List.tabulate(13)(i => if(i%2==0) b else a),"d" -> List(far)).flatMap { (id,vs) =>
        vs.zipWithIndex.map((v,i) => DirectAnnReadFixture.Chunk(id,i,v))
      }
      DirectAnnReadFixture.plant(store,p,DirectAnnReadFixture.inOrder(chunks,build))
      store.tx { c =>
        val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="")
        val exact=store.reader(ns,p,SemanticScan.Exact)
        assertEquals(exact.search(c,q,Some(nearest)).hits.map(h => h.id -> h.chunk.id),List("n","a","b","c","d").map(_ -> "chunk-0"))
        val order=List("n" -> 0,"a" -> 0,"a" -> 1,"a" -> 2,"b" -> 0)++(0 until 13).map("c" -> _)++List("d" -> 0)
        val slots=4; val pagedFetch=slots.toLong*PostgresCandidatePolicy.annChunksPerCandidate
        for(fetch <- List(4L,5L,6L,pagedFetch,productionFetch)) {
          val plan=statement(ns,p,q,nearest,fetch,_ => "true","true")
          assertEquals(read(c,p,plan).map(h => h.id -> h.ordinal),order.take(fetch.toInt))
        }
        val index=new PostgresRetrieval(ns,Some(p),slots,0)
        val exactWindow=new PostgresRetrieval(ns,Some(p),slots,SemanticScan.Exact)
        val pages=List(0,2).map { offset =>
          val ask=q.copy(limit=2,offset=offset)
          val actual=index.search(c,ask,Some(nearest))
          val (hits,total,pending)=(actual.hits,actual.total,actual.pending)
          val control=exactWindow.search(c,ask,Some(nearest))
          assertEquals((hits,total,pending),(control.hits,control.total,control.pending))
          assertEquals(hits.map(h => java.lang.Double.doubleToRawLongBits(h.score)),control.hits.map(h => java.lang.Double.doubleToRawLongBits(h.score)))
          assertEquals(total,4L); assertEquals(pending,0L); hits.map(h => h.id -> h.chunk.id)
        }
        assertEquals(pages,List(List("n" -> "chunk-0","a" -> "chunk-0"),List("b" -> "chunk-0","c" -> "chunk-0")))
      }
    }
  }

  test("empty nearer entries cost no slots; complete, crossing and partially admitted groups keep the chunk budget") {
    DirectAnnFixture.withPredecessor { store =>
      val ns="crossing"; val p=Mixed.profile; val nearest=List(1d,0d,0d); val tied=List(1d,0.5d,0d); val far=List(0d,1d,0d)
      val ids=List("a","b","c","d"); val groups=ids.map(id => item(ns,p,id,List.fill(100)(tied)))
      val excluded=List("private","filtered","expired","archived","ineligible").zipWithIndex.map { (id,i) =>
        val row=item(ns,p,id,List(List(1d,i*0.001d,0d)))
        val s=row.projection; row.copy(projection=id match {
          case "private" => s.copy(audience=Set("somebody-else"))
          case "filtered" => s.copy(attributes=Vector.empty)
          case "expired" => s.copy(expiresAt=Some(EpochSeconds(1)))
          case "archived" => s.copy(archived=true)
          case _ => s.copy(eligible=false)
        })
      }
      store.plant(excluded.map(row => row.copy(projection=row.projection.copy(eligible=true,expiresAt=None))) ++ groups ++ List(item(ns,p,"n",List(List(1d,0.1d,0d))),item(ns,p,"z",List(far))))
      store.upgrade(); provision(store,p)
      val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="",filters=Vector(AttributeFilter.Equal(ControlledFixtures.field,AttributeValue("controlled"))))
      store.tx { c =>
        val exact=store.reader(ns,p,SemanticScan.Exact)
        excluded.foreach { row =>
          val s=row.projection
          exact.describe(c,s.id,s.version,s.attributes,s.audience,s.eligible,s.archived,s.expiresAt)
        }
        val broad=store.reader(ns,p,SemanticScan.Adaptive(0))
        def check(admitted: List[String],cuts: Long*): Unit = {
          val answers="n" :: admitted ::: List("z")
          val oracle=exact.search(c,q,Some(nearest))
          assertEquals(oracle.hits.map(h => h.id -> h.chunk.id),answers.map(_ -> "chunk-0"))
          assertEquals(broad.search(c,q,Some(nearest)),oracle)
          val prefix=List("n" -> 0)++admitted.flatMap(id => (0 until 100).map(i => id -> i))++List("z" -> 0)
          cuts.foreach { f =>
            val st=statement(ns,p,q,nearest,f,_ => "true","true")
            assertEquals(read(c,p,st).map(h => h.id -> h.ordinal),prefix.take(f.toInt))
          }
        }
        check(ids,2,5,400,401,productionFetch)
        val s=groups(1).projection
        exact.describe(c,s.id,s.version,s.attributes,s.audience,s.eligible,true,s.expiresAt)
        check(List("a","c","d"),101,102,301,302)
      }
    }
  }

  test("inline distance reverses the encoded-source and ordinal preference of equal half-distances") {
    DirectAnnFixture.withPredecessor { store =>
      val ns="inline"; val p=Mixed.profile; val wanted=List(1d,0d,0d)
      val a=item(ns,p,"A",List(List(1d,1.0001d,0d),List(1d,1d,0d))); val b=item(ns,p,"B",List(List(1d,0.9999d,0d)))
      store.plant(List(a,b)); store.upgrade(); provision(store,p)
      store.tx { c =>
        val q=ControlledFixtures.query(RetrievalMode.Semantic).copy(text="")
        val exact=store.reader(ns,p,SemanticScan.Exact).search(c,q,Some(wanted))
        assertEquals(exact.hits.map(h => h.id -> h.chunk.id),List("B" -> "chunk-0","A" -> "chunk-1"))
        val matches=read(c,p,statement(ns,p,q,wanted,4,_ => "true","true"))
        assertEquals(matches.map(h => h.id -> h.ordinal),List("B" -> 0,"A" -> 1,"A" -> 0))
        assertEquals(store.reader(ns,p,SemanticScan.Adaptive(0)).search(c,q,Some(wanted)),exact)
      }
    }
  }

  test("Hybrid adds a word-only candidate and does not veto a vector hit with typed minus") {
    import DirectAnnReadFixture.namespace
    DirectAnnFixture.withPredecessor { store =>
      val p=Mixed.profile; val wanted=Mixed.vector
      def named(id: String,word: String,vs: List[List[Double]]) = {
        val pub=item(namespace,p,id,vs)
        pub.copy(projection=pub.projection.copy(chunks=pub.projection.chunks.map(ch => InputChunk(ch.id,word,ch.provenance))))
      }
      val word=named("word","alpha",List(List(0d,1d,0d)))
      store.plant(List(named("vector","veto",List.fill(4)(wanted)),word))
      store.tx(c => store.reader(namespace,p,SemanticScan.Exact).put(c,word.projection.copy(version="next",
        chunks=List(InputChunk("next","replacement",ControlledFixtures.provenance)))))
      store.upgrade(); provision(store,p)
      store.tx { c =>
        val q=ControlledFixtures.query(RetrievalMode.Hybrid).copy(text="alpha -veto")
        val exact=new PostgresRetrieval(namespace,Some(p),1,SemanticScan.Exact).search(c,q,Some(wanted))
        val broad=new PostgresRetrieval(namespace,Some(p),1,0)
        val page=broad.search(c,q,Some(wanted))
        assertEquals(page.hits.map(_.id),List("word","vector")); assertEquals(page.hits,exact.hits)
        assertEquals(page.total,2L); assertEquals(page.pending,1L); assertEquals(page.hits.head.generation,word.pin)
        val plan=broad.plan(c,q,Some(wanted))
        exec(c,s"DROP INDEX ${ManifestAnnIndex.name(p.space.dimensions)}")
        val absent=intercept[RetrievalError](broad.search(c,q,Some(wanted)))
        assertEquals(absent.code,"config"); assertEquals(absent.getCause,ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent))
        exec(c,"UPDATE pony_retrieval_lex_rules SET ready=false WHERE namespace=?",key(namespace))
        val failure=intercept[RetrievalError](broad.search(c,q,Some(wanted))); assertEquals(failure.code,"config")
        assert(!failure.getCause.isInstanceOf[ManifestAnnIndex.NotReady])
        assert(!visits(c,plan).exists((name,loops) => loops>0 && Set(ManifestAnn.Entries,"pg_index").contains(name)))
      }
    }
  }

  private def visits(c: Connection,plan: RetrievalPlan): List[(String,Int)] =
    DirectAnnReadFixture.nodes(DirectAnnReadFixture.explain(c,plan)).flatMap(h =>
      h.get[String]("Relation Name").toOption.map(_ -> h.get[Int]("Actual Loops").toOption.get))

  test("a revoked reader path changes the executing scoped choice without requiring a Ready index") {
    DirectAnnFixture.withPredecessor { store =>
      val ns="choice"; val p=Mixed.profile; val nearest=List(1d,0d,0d)
      val q=ControlledFixtures.query(RetrievalMode.Semantic).withReader("self").copy(text="")
      val self=item(ns,p,"own",List(nearest)); val peer=item(ns,p,"shared",List.fill(4)(List(0d,1d,0d)))
      store.plant(List(self.copy(projection=self.projection.copy(admissionOwner=Some("self"))),peer.copy(projection=peer.projection.copy(admissionOwner=Some("peer")))))
      store.upgrade(); provision(store,p)
      val index=store.reader(ns,p,SemanticScan.Adaptive(1))
      // Probe the chunk prefix separately: a page would collapse all peer references to one source.
      val n=key(ns)
      val scoped=ScopeSql.sources(n,q.scope,false)
      val wanted=DirectAnnReadFixture.vector(nearest)
      val gate=DirectAnnScan.gate(p.space.dimensions,"NOT (SELECT use_exact FROM scan_choice)")
      val leg=DirectAnnScan.leg(n,p,wanted,RetrievalPlan("SELECT * FROM scoped",Nil),_ => "true",4)
      val prefix=RetrievalPlan(s"""WITH scoped AS MATERIALIZED(${scoped.sql}),wanted AS MATERIALIZED(SELECT ?::vector AS v),
        admitted AS NOT MATERIALIZED(SELECT ch.* FROM scoped s JOIN pony_retrieval_chunks ch ON ch.namespace=s.namespace AND ch.source_id=s.id AND ch.generation=s.published WHERE ch.profile=?),
        scan_choice AS MATERIALIZED(SELECT count(*)<=1 AS use_exact FROM (SELECT FROM admitted LIMIT 2) bounded),${gate.sql},
        retained AS MATERIALIZED((${leg.sql}) UNION ALL SELECT id,source_id,ordinal,embedding <=> (SELECT v FROM wanted) AS distance FROM admitted WHERE (SELECT use_exact FROM scan_choice))
        SELECT ann_gate.state AS ann_state,retained.source_id FROM ann_gate LEFT JOIN retained ON true ORDER BY distance,source_id,ordinal""",
        scoped.args++List[Value](wanted,p.id)++gate.args++leg.args)
      store.tx { c =>
        for(a <- List("self","peer")) { index.setAdmissionEnabled(c,a,true); index.setAdmissionMembership(c,a,"group",true) }
      }
      store.tx { c =>
        val plan=index.plan(c,q,Some(nearest))
        def ids(saved: RetrievalPlan): List[String] =
          DirectAnnScan.read(c,p.space.dimensions,saved)(r => unkey(r.getString("source_id")))
        assertEquals(ids(prefix),List("own","shared","shared","shared"))
        assertEquals(index.search(c,q,Some(nearest)).hits.map(_.id),List("own","shared"))
        store.tx { other =>
          index.setAdmissionMembership(other,"peer","group",false)
          // Invalid in the next snapshot; no DDL lock upgrade is needed while the first reader is open.
          exec(other,"UPDATE pg_index SET indisvalid=false WHERE indexrelid=to_regclass(?)",ManifestAnnIndex.name(p.space.dimensions))
        }
        assertEquals(ids(prefix),List("own"))
        assertEquals(ids(plan),List("own"))
        assertEquals(index.search(c,q,Some(nearest)).hits.map(_.id),List("own"))
        for(saved <- List(prefix,plan))
          assert(!visits(c,saved).exists((name,loops) => loops>0 && Set(ManifestAnn.Entries,"pg_index").contains(name)))
      }
    }
  }

  test("a plan made while Ready reports the executing snapshot's non-ready state, even with no matches") {
    DirectAnnFixture.withLinked { store =>
      val p=Window.profile; val d=p.space.dimensions; val name=ManifestAnnIndex.name(d)
      provision(store,p)
      val index=store.reader(Window.namespace,p,SemanticScan.Adaptive(0))
      val target=Window.targets.head._2; val base=Window.answers.head.query
      val queries=List(base.copy(principals=Principals.one("nobody")),base.copy(offset=Window.publications.size))
      val plans=store.tx(c => queries.map(q => index.plan(c,q,Some(target))))
      def savedHits(c: Connection,plan: RetrievalPlan): List[String] =
        DirectAnnScan.read(c,d,plan)(r => Option(r.getString("source_id")).map(unkey)).flatten
      def ready(): Unit = store.tx { c =>
        queries.zip(plans).foreach { (q,plan) =>
          assertEquals(index.search(c,q,Some(target)).hits,Nil)
          assertEquals(savedHits(c,plan),Nil)
        }
      }
      ready()
      def refused(expected: ManifestAnnIndex.State): Unit = store.tx { c =>
        def check(run: => Any): Unit = {
          val failure=intercept[RetrievalError](run)
          assertEquals(failure.code,"config"); assertEquals(failure.getCause,ManifestAnnIndex.NotReady(expected))
        }
        queries.zip(plans).foreach { (q,plan) =>
          check(index.search(c,q,Some(target)))
          check(savedHits(c,plan))
          import DirectAnnReadFixture.*
          // Unlike the isolated leg, the ordinary page must read the lexical marker and count chunks to choose ANN.
          // Neither those probes nor readiness is ranked work; every other chunk access must remain unexecuted.
          val json=explain(c,plan)
          val outsideChoice=nodes(json,Set("CTE gate","CTE scan_choice"))
          assert(!outsideChoice.exists(n => ran(n) && n.get[String]("Relation Name").exists(Set(ManifestAnn.Entries,"pony_retrieval_chunks"))),json)
        }
      }
      store.tx(c => exec(c,s"DROP INDEX $name")); refused(ManifestAnnIndex.State.Absent)
      store.tx(c => exec(c,s"CREATE INDEX $name ON pony_retrieval_chunks(namespace)")); refused(ManifestAnnIndex.State.Foreign)
      store.tx { c => exec(c,s"DROP INDEX $name"); exec(c,ManifestAnnIndex.createSql(d)); exec(c,"UPDATE pg_index SET indisvalid=false WHERE indexrelid=to_regclass(?)",name) }
      refused(ManifestAnnIndex.State.Invalid)
      store.tx(c => exec(c,s"DROP INDEX $name")); provision(store,p)
      store.tx { holder =>
        exec(holder,"SELECT pg_current_xact_id()")
        store.tx(c => exec(c,"UPDATE pg_index SET indcheckxmin=true WHERE indexrelid=to_regclass(?)",name))
        refused(ManifestAnnIndex.State.Pending)
      }
      ready()
    }
  }

  test("registered publications replace their broad page pin and reauthorize delivery after consent and removal") {
    DirectAnnFixture.withPredecessor { store =>
      val seed=Mixed.publications.head; val p=seed.binding
      val service=PostgresBackend.service
      val policy=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
      val index=new PostgresRetrieval(seed.namespace,Some(p),service,policy,SemanticScan.Adaptive(0))
      val before=seed.projection.copy(owners=Set("author","editor"))
      val after=before.copy(version="replacement",chunks=before.chunks.map(ch => ch.copy(text="replacement text")))
      val q=ControlledFixtures.query(RetrievalMode.Semantic).withReader("reader").copy(text="")
      store.tx { c => index.initialize(c); index.setAdmissionEnabled(c,"reader",true) }
      provision(store,p)
      def publish(projection: SourceProjection): String = store.tx { c =>
        index.put(c,projection)
        val claim=index.claim(c,RetrievalUnit.MaxLeaseSeconds,java.time.Instant.now()).get
        index.accept(c,claim,0,seed.vectors)
        index.publish(c,claim)
      }
      val first=publish(before)
      def readPage(c: Connection)=index.search(c,q,Some(Mixed.vector))
      val old=store.tx { c =>
        val page=readPage(c); val h=page.hits.head
        assertEquals((h.version,h.generation,h.chunk,page.total,page.pending),(before.version,first,before.chunks.head,1L,0L))
        assert(index.visible(c,q,h)); h
      }
      val replacement=publish(after)
      val current=store.tx { c =>
        val h=readPage(c).hits.head
        assertEquals((h.version,h.generation,h.chunk),(after.version,replacement,after.chunks.head))
        assert(index.visible(c,q,h)); assert(!index.visible(c,q,old)); h
      }
      store.tx { c =>
        val preferences=IndexingPreferenceSql.store(c,service,policy)
        preferences.setChoice("editor",IndexingChoice.Disable)
        assertEquals(readPage(c).hits,Nil); assert(!index.visible(c,q,current))
        preferences.setChoice("editor",IndexingChoice.Enable)
        assertEquals(readPage(c).hits,List(current))
        index.remove(c,before.id)
        assertEquals(readPage(c).hits,Nil); assert(!index.visible(c,q,current)); assert(!index.visible(c,q,old))
      }
    }
  }

}

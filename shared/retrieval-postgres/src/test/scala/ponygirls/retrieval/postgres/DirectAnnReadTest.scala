package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreferenceSql}
import scala.util.Random
import ponygirls.retrieval.{Vectors as _,*}
import ponygirls.retrieval.contract.ControlledFixtures

/** Plant, queries and dark-page instrumentation shared with the measurement. The same Store can be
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

  // Dark instrumentation only: keep the frozen page, lexical gate, pending and payload SQL and their real
  // bindings from plan(). Replace just ann_scan, projecting the in-statement observation even on an empty
  // page. This is deliberately not a member of the production adapter; replace with its route at integration.
  def withEntry(old: RetrievalPlan,p: RetrievalProfile,q: RetrievalQuery,w: VectorText,fetch: Long): RetrievalPlan = {
    val start=old.sql.indexOf(",ann_scan AS MATERIALIZED("); val stop=old.sql.indexOf("),ann_best AS(",start)
    val guard=old.sql.lastIndexOf(",gate AS MATERIALIZED("); val select=old.sql.indexOf("SELECT gate.rule_ok,answer.*",guard)
    require(start>0 && stop>start && guard>stop && select>guard,"expected the ordinary vector page")
    // Hoist its lexical guard so an invalid marker need not even observe readiness. Keep its original binds.
    val lexical=old.sql.substring(guard+1,select).trim
    val beforeGuard=old.sql.take(guard).count(_=='?'); val afterGuard=old.sql.take(select).count(_=='?')
    val g=DirectAnnScan.gate(p.space.dimensions,"(SELECT rule_ok FROM gate)")
    val l=DirectAnnScan.leg(ns,p,w,ScopeSql.sources(ns,q.scope,false),_ => "true",fetch)
    val suffix=old.sql.substring(select).replace("SELECT gate.rule_ok,answer.*","SELECT gate.rule_ok,ann_gate.state AS ann_state,answer.*")
      .replace("FROM gate LEFT JOIN LATERAL","FROM gate CROSS JOIN ann_gate LEFT JOIN LATERAL")
      .replace("CASE WHEN gate.rule_ok THEN NULL::bigint","CASE WHEN gate.rule_ok AND ann_gate.state='Ready' THEN NULL::bigint")
    val between=old.sql.substring(stop,guard)
    RetrievalPlan("WITH "+lexical+","+old.sql.take(start).stripPrefix("WITH ")+","+g.sql+",ann_scan AS MATERIALIZED("+l.sql+between+" "+suffix,
      old.args.slice(beforeGuard,afterGuard)++old.args.take(old.sql.take(start).count(_=='?'))++g.args++l.args++
        old.args.slice(beforeGuard-between.count(_=='?'),beforeGuard)++old.args.drop(afterGuard))
  }
  def page(c: Connection,p: RetrievalProfile,plan: RetrievalPlan): (List[RetrievalHit],Long,Long) = {
    val found=DirectAnnScan.read(c,p.space.dimensions,plan) { r =>
      RetrievalChecks(r.getBoolean("rule_ok"),"config","incompatible fixture rule")
      val hit=Option(r.getString("source_id")).map(s => RetrievalHit(unkey(s),unkey(r.getString("version")),r.getString("generation"),
        Option(r.getString("profile")),Option(r.getString("space")),ManifestEncoding.chunk(r),r.getDouble("score")))
      (hit,r.getLong("total"),r.getLong("pending"))
    }
    (found.flatMap(_._1),found.head._2,found.head._3)
  }
  def plans(c: Connection,p: RetrievalProfile,q: RetrievalQuery,query: List[Double],budget: Int): List[(String,RetrievalPlan)] = {
    val exact=new PostgresRetrieval(namespace,Some(p),budget,SemanticScan.Exact).plan(c,q,Some(query))
    val old=new PostgresRetrieval(namespace,Some(p),budget,SemanticScan.Adaptive(0)).plan(c,q,Some(query))
    List("exact" -> exact,"old" -> old,"entry" -> withEntry(old,p,q,vector(query),budget.toLong*PostgresCandidatePolicy.annChunksPerCandidate))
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
        val plan=withEntry(broad.plan(c,q,Some(a.v)),p,q,vector(a.v),productionFetch)
        val exact=control.search(c,q,Some(a.v)); val (hits,total,pending)=page(c,p,plan)
        if(a.id!="centre") assertEquals(hits.head.id,a.id)
        else if(g>0 && chunks.size<=productionFetch) assertEquals(hits.map(h => h.id -> h.chunk.id),(0 until 4).map(i => s"duplicate-$i" -> "chunk-0").toList)
        if(chunks.size<=productionFetch) { assertEquals(hits,exact.hits); assertEquals(total,exact.total) }
        else assertEquals(hits.head,exact.hits.head)
        assertEquals(pending,exact.pending)
      } }
      if(chunks.size>productionFetch) {
        val q=ControlledFixtures.query(RetrievalMode.Hybrid).copy(text="alpha")
        val plan=store.tx(c => withEntry(broad.plan(c,q,Some(asks.head.v)),p,q,vector(asks.head.v),productionFetch))
        store.tx(c => exec(c,s"DROP INDEX ${ManifestAnnIndex.name(p.space.dimensions)}"))
        store.tx { c =>
          val e=intercept[RetrievalError](DirectAnnScan.read(c,p.space.dimensions,plan)(_.getString("source_id")))
          assertEquals(e.code,"config"); assertEquals(e.getCause,ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent))
        }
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
        grant(c,oldOwners.last,IndexingChoice.Enable); grant(c,headOwner,IndexingChoice.Disable)
        val serving=Mixed.publications.head
        assertEquals(read(c,p,leg).map(h => (h.id,h.ordinal,h.pin)).sortBy(_._2),serving.vectors.indices.toList.map(i => (serving.projection.id,i,serving.pin)))
        assertEquals(exact.search(c,q,Some(Mixed.vector)).hits.map(h => h.id -> h.generation),List(serving.projection.id -> serving.pin))
        exact.setAdmissionMembership(c,"guest","g1",false); exact.setAdmissionMembership(c,"guest","g2",false)
        assertEquals(read(c,p,leg),Nil)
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
          val ask=q.copy(limit=2,offset=offset); val v=DirectAnnReadFixture.vector(nearest)
          val st=DirectAnnReadFixture.withEntry(index.plan(c,ask,Some(nearest)),p,ask,v,pagedFetch)
          val (hits,total,pending)=DirectAnnReadFixture.page(c,p,st)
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
        def check(admitted: List[String],cuts: Long*): Unit = {
          val answers="n" :: admitted ::: List("z")
          assertEquals(exact.search(c,q,Some(nearest)).hits.map(h => h.id -> h.chunk.id),answers.map(_ -> "chunk-0"))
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
      }
    }
  }

  test("Hybrid adds a word-only candidate and does not veto a vector hit with typed minus") {
    import DirectAnnReadFixture.{namespace,page,vector,withEntry}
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
        val st=new PostgresRetrieval(namespace,Some(p),1,0).plan(c,q,Some(wanted))
        val (hits,total,pending)=page(c,p,withEntry(st,p,q,vector(wanted),PostgresCandidatePolicy.annChunksPerCandidate))
        assertEquals(hits.map(_.id),List("word","vector")); assertEquals(hits,exact.hits)
        assertEquals(total,2L); assertEquals(pending,1L); assertEquals(hits.head.generation,word.pin)
        exec(c,"UPDATE pony_retrieval_lex_rules SET ready=false WHERE namespace=?",key(namespace))
        val guarded=withEntry(st,p,q,vector(wanted),PostgresCandidatePolicy.annChunksPerCandidate)
        val failure=intercept[RetrievalError](page(c,p,guarded)); assertEquals(failure.code,"config")
        assert(!failure.getCause.isInstanceOf[ManifestAnnIndex.NotReady])
        assert(!visits(c,guarded).exists((name,loops) => loops>0 && Set(ManifestAnn.Entries,"pg_index").contains(name)))
      }
    }
  }

  private def visits(c: Connection,plan: RetrievalPlan): List[(String,Int)] = {
    def walk(n: io.circe.Json): List[(String,Int)] = {
      val h=n.hcursor
      h.get[String]("Relation Name").toOption.map(_ -> h.get[Int]("Actual Loops").toOption.get).toList ++
        h.get[List[io.circe.Json]]("Plans").getOrElse(Nil).flatMap(walk)
    }
    val json=one(c,"EXPLAIN (ANALYZE, FORMAT JSON) "+plan.sql,plan.args*)(_.getString(1)).get
    walk(io.circe.parser.parse(json).toOption.get.hcursor.downArray.get[io.circe.Json]("Plan").toOption.get)
  }

  test("a revoked reader path changes the executing scoped choice without requiring a Ready index") {
    DirectAnnFixture.withPredecessor { store =>
      val ns="choice"; val n=key(ns); val p=Mixed.profile; val nearest=List(1d,0d,0d)
      val q=ControlledFixtures.query(RetrievalMode.Semantic).withReader("self").copy(text="")
      val self=item(ns,p,"own",List(nearest)); val peer=item(ns,p,"shared",List.fill(4)(List(0d,1d,0d)))
      store.plant(List(self.copy(projection=self.projection.copy(admissionOwner=Some("self"))),peer.copy(projection=peer.projection.copy(admissionOwner=Some("peer")))))
      store.upgrade(); provision(store,p)
      val index=store.reader(ns,p,SemanticScan.Adaptive(1))
      val scoped=ScopeSql.sources(n,q.scope,false)
      val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(nearest,p.space.dimensions))
      val gate=DirectAnnScan.gate(p.space.dimensions,"NOT (SELECT use_exact FROM scan_choice)")
      val l=DirectAnnScan.leg(n,p,wanted,RetrievalPlan("SELECT * FROM scoped",Nil),_ => "true",4)
      val plan=RetrievalPlan(s"""WITH scoped AS MATERIALIZED(${scoped.sql}),wanted AS MATERIALIZED(SELECT ?::vector AS v),
        admitted AS NOT MATERIALIZED(SELECT ch.* FROM scoped s JOIN pony_retrieval_chunks ch ON ch.namespace=s.namespace AND ch.source_id=s.id AND ch.generation=s.published WHERE ch.profile=?),
        scan_choice AS MATERIALIZED(SELECT count(*)<=1 AS use_exact FROM (SELECT FROM admitted LIMIT 2) bounded),${gate.sql},
        retained AS MATERIALIZED((${l.sql}) UNION ALL SELECT id,source_id,ordinal,embedding <=> (SELECT v FROM wanted) AS distance FROM admitted WHERE (SELECT use_exact FROM scan_choice))
        SELECT ann_gate.state AS ann_state,retained.source_id FROM ann_gate LEFT JOIN retained ON true ORDER BY distance,source_id,ordinal""",
        scoped.args++List[Value](wanted,p.id)++gate.args++l.args)
      store.tx { c =>
        for(a <- List("self","peer")) { index.setAdmissionEnabled(c,a,true); index.setAdmissionMembership(c,a,"group",true) }
      }
      store.tx { c =>
        def ids=DirectAnnScan.read(c,p.space.dimensions,plan)(r => unkey(r.getString("source_id")))
        assertEquals(ids,List("own","shared","shared","shared"))
        store.tx { other =>
          index.setAdmissionMembership(other,"peer","group",false)
          // Invalid in the next snapshot; no DDL lock upgrade is needed while the first reader is open.
          exec(other,"UPDATE pg_index SET indisvalid=false WHERE indexrelid=to_regclass(?)",ManifestAnnIndex.name(p.space.dimensions))
        }
        assertEquals(ids,List("own")); assertEquals(index.search(c,q,Some(nearest)).hits.map(_.id),List("own"))
        assert(!visits(c,plan).exists((name,loops) => loops>0 && Set(ManifestAnn.Entries,"pg_index").contains(name)))
      }
    }
  }

  test("a plan made while Ready reports the executing snapshot's non-ready state, even with no matches") {
    DirectAnnFixture.withLinked { store =>
      val p=Window.profile; val d=p.space.dimensions; val name=ManifestAnnIndex.name(d)
      provision(store,p)
      val q=Window.answers.head.query.copy(principals=Principals.one("nobody"))
      val plan=statement(Window.namespace,p,q,Window.targets.head._2,productionFetch,_ => "true","true")
      def refused(expected: ManifestAnnIndex.State): Unit = store.tx { c =>
        val failure=intercept[RetrievalError](read(c,p,plan))
        assertEquals(failure.code,"config"); assertEquals(failure.getCause,ManifestAnnIndex.NotReady(expected))
        assert(!visits(c,plan).exists((name,loops) => loops>0 && Set(ManifestAnn.Entries,"pony_retrieval_chunks").contains(name)))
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
      store.tx(c => assertEquals(read(c,p,plan),Nil))
    }
  }
}

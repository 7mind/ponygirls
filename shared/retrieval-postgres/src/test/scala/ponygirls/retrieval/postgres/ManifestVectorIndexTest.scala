package ponygirls.retrieval.postgres

import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.{Connection,DriverManager,SQLException}
import java.util.UUID
import scala.util.Using
import io.circe.{Json,parser}
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field,profile,provenance,vector}
import ponygirls.retrieval.lexical.LexicalRule

private[postgres] object RankCompletionTrace {
  def connection(c: Connection)(sql: String => Unit): Connection = connection(c,identity)(sql)

  def connection(c: Connection,rewrite: String => String)(sql: String => Unit): Connection =
    Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),(_,method,args) => {
      val parameters=Option(args).getOrElse(Array.empty[Object])
      if(method.getName=="prepareStatement") {
        val original=parameters.head.asInstanceOf[String]
        sql(original)
        parameters(0)=rewrite(original)
      }
      try method.invoke(c,parameters*) catch { case e: InvocationTargetException => throw e.getCause }
    }).asInstanceOf[Connection]

  // Test/diagnostic fault at the emitted-pick boundary, outside admission and quota selection.
  def cut(sql: String,limit: Int): String = {
    val start=sql.indexOf("SELECT publication,ordinal FROM picked ch")
    require(start>=0)
    // guardedPage closes the inner statement immediately before the selected alias.
    val end=sql.indexOf(") selected",start)
    sql.patch(if(end<0) sql.length else end,s" LIMIT $limit",0)
  }

  def phase(sql: String): String = {
    if(sql.contains("FROM picked ch")) "ann"
    else if(sql.contains(" AS slots FROM")) "count"
    else if(sql.contains("coverage AS (")) "integrity"
    else if(sql.contains("vector_universe AS MATERIALIZED")) "exact"
    else if(sql.contains("nearest AS MATERIALIZED")) "finish"
    else "other"
  }
}

private[postgres] object ManifestVectorIndexFixture {
  import Jdbc.*
  import ManifestRankAdmissionFixture.*

  def padMixed(c: Connection,index: PostgresRetrieval,owner: String): ManifestPin =
    fillPadding(c,index,owner,Some(43*47 -> "ARRAY[-1::real,(1+i%43)::real/43,(i%47)::real/47]::vector"))
  def padIdentical(c: Connection,index: PostgresRetrieval,owner: String): ManifestPin =
    fillPadding(c,index,owner,None)

  private def fillPadding(c: Connection,index: PostgresRetrieval,owner: String,variation: Option[(Int,String)]): ManifestPin = {
    val padding=unit(c,index) { u =>
      u.setAdmissionEnabled(owner,true)
      val rows=Vector(InputChunk("seed","distant",provenance) -> Some(List(-1d,0d,0d)))
      val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
      install(u,"padding","whole",owner,header.copy(attributes=attributes("padding")),mode,rows,Vector(pieces(0,rows)),None)
    }
    val ns=key(index.namespace)
    val count=PostgresCandidatePolicy.exactScanChunks+1
    // Bulk-fill one distant range to cross the real threshold.
    val part=one(c,"SELECT part FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=?",ns,padding.id)(_.getString(1)).get
    // Give the unforced planner the same distinct graph keys, without rediscovering each key across the
    // entire 20,001-piece load. The rest of the physical slots share the distant seed entry.
    val varied=variation.fold(0)(_._1)
    val embedding=variation.fold("embedding") { (rows,value) => s"CASE WHEN i<=$rows THEN $value ELSE embedding END" }
    require(exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(${ManifestAnnFixture.pieceColumns})
      SELECT namespace,part,i,rtrim(encode(convert_to('padding-'||i,'UTF8'),'base64'),'='),body,provenance,$embedding,
        offered,segments,terms,frequencies,lex_keys,plain_starts,plain_places,parts_starts,parts_places
      FROM pony_retrieval_mf_pieces CROSS JOIN generate_series(1,?) i
      WHERE namespace=? AND part=? AND slot=0""",count-1,ns,part)==count-1)
    if(varied>0) ManifestAnnFixture.link(c,ns,padding.id,part,1,varied)
    ManifestAnnFixture.link(c,ns,padding.id,part,varied+1,count-1-varied,repeated=true)
    require(exec(c,"UPDATE pony_retrieval_mf_parts SET count=? WHERE namespace=? AND part=?",count,ns,part)==1)
    require(exec(c,"UPDATE pony_retrieval_mf_ranges SET count=? WHERE namespace=? AND token=?",count,ns,padding.id)==1)
    require(exec(c,"UPDATE pony_retrieval_mf_heads SET chunk_count=? WHERE namespace=? AND token=?",count,ns,padding.id)==1)
    padding
  }
}

class ManifestVectorIndexTest extends munit.FunSuite {
  import Jdbc.*
  import ManifestRankAdmissionFixture.*
  import ManifestAnnIndex.{State,createSql,name,relation,state}
  import ManifestVectorIndexFixture.{padMixed,padIdentical}

  private val window=2
  private val dimensions=profile.space.dimensions
  private val indexName=name(dimensions)
  private val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private val reader="reader"
  private val group="shared"
  private val description=header.copy(attributes=attributes("active"))
  private def fixture(run: (Connection,String,PostgresRetrieval,PostgresRetrieval) => Unit): Unit = fixtureAtWindow(window)(run)
  private def fixtureAtWindow(window: Int,initialIndex: Boolean = true)(run: (Connection,String,PostgresRetrieval,PostgresRetrieval) => Unit): Unit = PostgresBackend.tx { c =>
    val schema="rank_completion_"+UUID.randomUUID().toString.replace("-","")
    exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
    exec(c,s"CREATE SCHEMA $schema")
    exec(c,s"SET LOCAL search_path TO $schema,public")
    val exact=index(schema,profile,window)
    val approx=PostgresRetrieval.manifest(exact.namespace,Some(profile),window,Some(service -> policy),ManifestRankScan.Approximate)
    exact.initialize(c)
    assertEquals(state(c,dimensions),State.Absent)
    if(initialIndex) exec(c,createSql(dimensions))
    try run(c,schema,exact,approx)
    finally {
      c.rollback()
      exec(c,s"DROP SCHEMA IF EXISTS $schema CASCADE")
    }
  }
  private def row(id: String,text: String,v: List[Double]) = InputChunk(id,text,provenance) -> Some(v)
  private def publish(u: RetrievalUnit,id: String,owner: String,rows: Vector[(InputChunk,Option[List[Double]])]): ManifestPin =
    install(u,id,"whole",owner,description,mode,rows,Vector(pieces(0,rows)),None)

  test("ANN cuts admitted current logical pieces, including multiple installs reached from one origin") {
    fixture { (c,schema,exact,approx) =>
      val retained=row("kept","blocked",List(1d,0.2,0d))
      val discarded=row("clipped","different",vector)
      val wordOwner="word-owner"
      val paddingOwner="padding-owner"
      val admissibleWord=row("word","copper",List(0d,1d,0d))
      val (carried,other,word)=unit(c,exact) { u =>
        List(reader,"denied").foreach { account =>
          u.setAdmissionEnabled(account,true)
          u.setAdmissionMembership(account,group,true)
        }
        val first=publish(u,"a",reader,Vector(discarded,retained))
        val carried=install(u,"a","carried",reader,description,mode,Vector(retained),Vector(StagePart.Carried(0,1,1)),Some(first))
        val other=publish(u,"b",reader,Vector(retained))
        publish(u,"hidden","not-a-member",Vector(discarded))
        publish(u,"denied","denied",Vector(discarded))
        publish(u,"incompatible",reader,Vector(discarded))
        u.setAdmissionEnabled(wordOwner,true)
        val word=publish(u,"word",wordOwner,Vector(admissibleWord))
        (carried,other,word)
      }
      padIdentical(c,exact,paddingOwner)
      // Manifest publication writes use READ COMMITTED; the rank's own writes below use its pinned view.
      c.commit()
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      // T4 carry is normally source-local. Deliberately alias the second install's identical sealed payload to
      // the carried origin as an adversarial join fixture; both current (pin,ordinal)s must survive the cut.
      assertEquals(exec(c,"""UPDATE pony_retrieval_mf_ranges r SET part=c.part,part_first=c.part_first
        FROM pony_retrieval_mf_ranges c WHERE r.namespace=c.namespace AND r.token=? AND c.token=?""",other.id,carried.id),1)
      assertEquals(exec(c,"UPDATE pony_retrieval_mf_heads SET space=? WHERE namespace=? AND source_id=?",
        "other-space",key(exact.namespace),key("incompatible")),1)
      IndexingPreferenceSql.store(c,service,policy).setChoice("denied",IndexingChoice.Disable)
      // Exercise the ANN SQL's logical cut deterministically, without asserting HNSW recall.
      exec(c,"SET LOCAL enable_indexscan=off")
      val r=request(reader)
      var phases=Vector.empty[String]
      val observed=RankCompletionTrace.connection(c) { sql =>
        if(sql.startsWith("DECLARE ")) phases :+= RankCompletionTrace.phase(sql)
      }
      val narrow=approx.rank(observed,r,Some(vector))
      assertEquals(narrow,exact.rank(c,r,Some(vector)))
      assertEquals(phases,Vector("count","exact"))
      ScopeSql.setMembership(c,key(exact.namespace),paddingOwner,group,true)
      phases=Vector.empty
      val ann=approx.rank(observed,r,Some(vector))
      assertEquals(ann,exact.rank(c,r,Some(vector)))
      assertEquals(ann.refs.map(ref => (ref.source,ref.publication,ref.ordinal,ref.chunkId)),
        List(("a",Some(carried.id),0,"kept"),("b",Some(other.id),0,"kept")))
      assertEquals(phases,Vector("count","ann","finish"))
      phases=Vector.empty
      val active=AttributeFilter.Equal(field,AttributeValue("active"))
      val filtered=r.copy(scope=r.scope.copy(filters=Vector(active)))
      assertEquals(approx.rank(observed,filtered,Some(vector)),ann)
      assertEquals(phases,Vector("count","exact"))
      phases=Vector.empty
      val largeFilter=AttributeFilter.Or(active,AttributeFilter.Equal(field,AttributeValue("padding")))
      val largeFiltered=r.copy(scope=r.scope.copy(filters=Vector(largeFilter)))
      assertEquals(approx.rank(observed,largeFiltered,Some(vector)),ann)
      assertEquals(phases,Vector("count","ann","finish"))
      phases=Vector.empty
      val short=RankCompletionTrace.connection(c,sql => {
        if(sql.startsWith("DECLARE ") && RankCompletionTrace.phase(sql)=="ann") {
          RankCompletionTrace.cut(sql,1)
        } else sql
      }) { sql => if(sql.startsWith("DECLARE ")) phases :+= RankCompletionTrace.phase(sql) }
      assertEquals(intercept[RetrievalError](approx.rank(short,largeFiltered,Some(vector))).reason,Some(UnavailableReason.Incomplete))
      assertEquals(phases,Vector("count","ann","ann"))
      phases=Vector.empty
      val among=filtered.copy(scope=filtered.scope.copy(among=Some(SourceIds.of(Set("a")))))
      assertEquals(approx.rank(observed,among,Some(vector)).refs.map(_.source),List("a"))
      assertEquals(phases,Vector("exact"))

      // The word's vector is now admissible. Fix the two ANN picks for the veto tests without constraining
      // recall: final Hybrid rank can still find the word independently of the two vector picks.
      ScopeSql.setMembership(c,key(exact.namespace),wordOwner,group,true)
      val membership="AND r.token IN"
      val selected=RankCompletionTrace.connection(c,sql => {
        if(sql.startsWith("DECLARE ") && RankCompletionTrace.phase(sql)=="ann") {
          assert(sql.contains(membership))
          sql.replace(membership,s"AND r.token <> '${word.id}' $membership")
        } else sql
      })(_ => ())
      val veto=Vector(LexicalRule.compileTerm(Vector("blocked")))
      val excluded=approx.rank(selected,r.copy(excluded=veto),Some(vector))
      assertEquals(excluded.legRows,Some(2L))
      assertEquals(excluded.refs,Nil)
      val hybrid=r.copy(mode=RetrievalMode.Hybrid,plan=Some(LexicalRule.compileWeb("copper")),excluded=veto)
      val fused=approx.rank(selected,hybrid,Some(vector))
      assertEquals(fused.legRows,Some(2L))
      assertEquals(fused.refs.map(ref => (ref.source,ref.matched,ref.distance)),List(("word",true,Some(1d))))

      def restricted(base: RankRequest,ids: String*): Ranked = {
        phases=Vector.empty
        approx.rank(observed,base.copy(restriction=Some(RankRestriction.of(ids))),Some(vector))
      }
      val onlyOther=restricted(r,"b")
      assertEquals(onlyOther.refs.map(ref => (ref.source,ref.publication,ref.ordinal)),List(("b",Some(other.id),0)))
      assertEquals(onlyOther.legRows,Some(1L))
      assertEquals(phases,Vector("count","exact"))
      val aliasAndPad=restricted(r,"b","padding")
      assertEquals(aliasAndPad.refs.map(_.source),List("b","padding"))
      assertEquals(aliasAndPad.refs.head.publication,Some(other.id))
      assertEquals(phases,Vector("count","ann","finish"))
      val ids=List("a","b","word","padding")
      assertEquals(restricted(r,ids*).refs.map(_.source),List("a","b"))
      // The aliases fill the vector cut and are both vetoed. Only the independent word cut can return this pin.
      val wordOnly=restricted(hybrid,ids*)
      assertEquals(wordOnly.refs.map(ref => (ref.source,ref.publication,ref.matched)),List(("word",Some(word.id),true)))
      assertEquals(wordOnly.legRows,Some(2L))
      assertEquals(phases,Vector("count","ann","finish"))
      val pad=restricted(hybrid,"padding")
      assertEquals(pad.refs.map(_.source).distinct,List("padding"))
      assertEquals(pad.legRows,Some(2L))
      assertEquals(phases,Vector("count","ann","finish"))

      // The farther word's vector is outside the selected window: ANN cannot certify its payload, while exact must.
      assertEquals(exec(c,"UPDATE pony_retrieval_mf_pieces SET embedding=NULL WHERE namespace=? AND chunk_id=?",
        key(exact.namespace),key("word")),1)
      phases=Vector.empty
      assertEquals(approx.rank(observed,r,Some(vector)),ann)
      assertEquals(phases,Vector("count","ann","finish"))
      assertEquals(intercept[RetrievalError](exact.rank(c,r,Some(vector))).reason,Some(UnavailableReason.Incomplete))

      // Inject a fault only at final scoring, after ANN has already retained the carried origin.
      for(fault <- List("UPDATE pony_retrieval_mf_pieces p SET embedding=NULL FROM", "DELETE FROM pony_retrieval_mf_pieces p USING")) {
        phases=Vector.empty
        val missingSelected=RankCompletionTrace.connection(c) { sql =>
          if(sql.startsWith("DECLARE ")) {
            val phase=RankCompletionTrace.phase(sql)
            phases :+= phase
            if(phase=="finish") assertEquals(exec(c,s"""$fault
              pony_retrieval_mf_ranges r WHERE p.namespace=r.namespace AND p.part=r.part AND p.slot=r.part_first
                AND r.namespace=? AND r.token=?""",key(exact.namespace),carried.id),1)
          }
        }
        assertEquals(intercept[RetrievalError](approx.rank(missingSelected,r,Some(vector))).reason,Some(UnavailableReason.Incomplete))
        assertEquals(phases,Vector("count","ann","finish"))
      }
      val duplicatePicks=RankCompletionTrace.connection(c,sql => {
        if(sql.startsWith("DECLARE ") && RankCompletionTrace.phase(sql)=="ann") {
          val publication="SELECT publication,ordinal FROM picked ch"
          assert(sql.contains(publication))
          sql.replace(publication,s"SELECT '${carried.id}'::text AS publication,ordinal FROM picked ch")
        } else sql
      })(_ => ())
      assertEquals(intercept[RetrievalError](approx.rank(duplicatePicks,r,Some(vector))).reason,Some(UnavailableReason.Incomplete))
    }
  }

  test("D6 exact completion preserves the restricted cuts, current carry pin and evidence") {
    val legSize=3
    fixtureAtWindow(legSize) { (c,schema,exact,approx) =>
      val ns=key(exact.namespace)
      val admitted=Vector(row("one","plain",List(0d,1d,0d)),row("two","plain",List(0d,-1d,0d)))
      val (carried,word)=unit(c,exact) { u =>
        for(account <- List(reader,"denied")) {
          u.setAdmissionEnabled(account,true)
          u.setAdmissionMembership(account,group,true)
        }
        val origin=publish(u,"a",reader,row("clipped","plain",vector) +: admitted)
        val pin=install(u,"a","carried",reader,description,mode,admitted,Vector(StagePart.Carried(0,2,1)),Some(origin))
        publish(u,"veto",reader,Vector(row("veto","blocked",vector)))
        publish(u,"outside",reader,Vector(row("outside","copper copper",vector)))
        publish(u,"denied","denied",Vector(row("denied","copper copper",vector)))
        val words=Vector(InputChunk("word","copper",provenance) -> None)
        val word=install(u,"words","words-v1",reader,description,ManifestMode.WordsOnly,words,Vector(pieces(0,words)),None)
        (pin,word)
      }
      padIdentical(c,exact,reader)
      c.commit()
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      exec(c,"SET LOCAL enable_indexscan=off")
      IndexingPreferenceSql.store(c,service,policy).setChoice("denied",IndexingChoice.Disable)
      val restricted=request(reader).copy(mode=RetrievalMode.Hybrid,reach=HybridReach.Every,
        policy=ponygirls.retrieval.lexical.WordCandidates.BoundedPieces,plan=Some(LexicalRule.compileWeb("copper")),
        excluded=Vector(LexicalRule.compileTerm(Vector("blocked"))),
        restriction=Some(RankRestriction.of(List("a","veto","words","padding","denied"))))
      val first=RankedRef("a","carried",Some(carried.id),0,"one",false,0L,Some(1d),1d/61,1)
      val second=first.copy(ordinal=1,chunkId="two",score=1d/62,placeInSource=2)
      val words=RankedRef("words","words-v1",Some(word.id),0,"word",true,1L,None,1d/61,1)
      val expected=Ranked(List(first,second,words),2L,CountScope.CandidateWindow,Some(6L),Some(3L))
      val selective=PostgresRetrieval.manifest(exact.namespace,Some(profile),legSize,Some(service -> policy),
        ManifestCompletionBudget(selectiveExactSlots=125000,exactRescueSlots=500000))
      // A caller can keep the earlier threshold and opt into rescue on the very same install set.
      val rescue=PostgresRetrieval.manifest(exact.namespace,Some(profile),legSize,Some(service -> policy),
        ManifestCompletionBudget(selectiveExactSlots=20000,exactRescueSlots=500000))
      var phases=Vector.empty[String]
      def read(handle: PostgresRetrieval,r: RankRequest,short: Boolean = true): Ranked = {
        phases=Vector.empty
        val traced=RankCompletionTrace.connection(c,sql => {
          if(short && sql.startsWith("DECLARE ") && RankCompletionTrace.phase(sql)=="ann") RankCompletionTrace.cut(sql,1) else sql
        }) { sql =>
          if(sql.startsWith("DECLARE ")) phases :+= RankCompletionTrace.phase(sql)
          else if(sql.contains("pg_catalog.pg_index")) phases :+= "index"
        }
        handle.rank(traced,r,Some(vector))
      }
      val selectivePhases=Vector("count","exact")
      val rescuePhases=Vector("count","index","ann","ann","exact")
      assertEquals(read(exact,restricted),expected)
      assertEquals(phases,Vector("exact"))
      assertEquals(read(approx,restricted,short=false),expected)
      assertEquals(phases,Vector("count","index","ann","finish"))
      val deep=restricted.copy(page=RankPage.Page(1,2))
      val exactPage=read(exact,deep)
      assertEquals(exactPage,expected.copy(refs=List(words)))
      for((handle,expectedPhases) <- List(selective -> selectivePhases,rescue -> rescuePhases)) {
        assertEquals(read(handle,restricted),expected)
        assertEquals(phases,expectedPhases)
        assertEquals(read(handle,restricted.copy(page=RankPage.Page(0,1))),expected.copy(refs=List(first,second)))
        assertEquals(phases,expectedPhases)
        assertEquals(read(handle,deep),exactPage)
        assertEquals(phases,expectedPhases)
      }
      assertEquals(intercept[RetrievalError](read(approx,restricted)).reason,Some(UnavailableReason.Incomplete))
      assertEquals(phases,rescuePhases.dropRight(1))
      assertEquals(intercept[RetrievalError](read(approx,deep)).reason,Some(UnavailableReason.Incomplete))
      assertEquals(phases,rescuePhases.dropRight(1))
      for(cancelWider <- List(false,true)) {
        phases=Vector.empty
        var scans=0
        val traced=RankCompletionTrace.connection(c,sql => {
          if(!sql.startsWith("DECLARE ") || RankCompletionTrace.phase(sql)!="ann") sql
          else if(scans==1) RankCompletionTrace.cut(sql,1)
          else if(cancelWider) sql.replace("SELECT gate.rule_ok,page.* FROM gate",
            "SELECT gate.rule_ok,page.*,(SELECT pg_sleep(30)) AS injected_pause FROM gate")
          else sql
        }) { sql =>
          if(sql.startsWith("DECLARE ")) {
            val phase=RankCompletionTrace.phase(sql)
            phases :+= phase
            if(phase=="ann") {
              scans+=1
              // Only the injected timeout's portal is tightened. The rescue must not inherit it.
              if(scans==2 && cancelWider) exec(c,"SET LOCAL statement_timeout='100ms'")
            }
            if(phase=="exact") assertEquals(one(c,"SHOW statement_timeout")(_.getString(1)),Some("0"))
          }
        }
        assertEquals(rescue.rank(traced,restricted,Some(vector)),expected)
        assertEquals(phases,Vector("count","ann","ann",if(cancelWider) "exact" else "finish"))
      }
      locally {
        import scala.concurrent.duration.*
        val within=30.seconds
        var now=0L
        phases=Vector.empty
        val traced=RankCompletionTrace.connection(c,sql => {
          if(sql.startsWith("DECLARE ") && phases.last=="ann") RankCompletionTrace.cut(sql,1) else sql
        }) { sql =>
          if(sql.startsWith("DECLARE ")) phases :+= RankCompletionTrace.phase(sql)
          if(sql.startsWith("FETCH ") && phases.last=="exact") now=within.toNanos
        }
        val r=restricted.copy(deadline=ReadDeadline.within(within,() => now))
        assertEquals(intercept[RetrievalError](rescue.rank(traced,r,Some(vector))).reason,Some(UnavailableReason.DeadlineExceeded))
        assertEquals(phases,Vector("count","ann","ann","exact"))
      }
      val among=restricted.copy(scope=restricted.scope.copy(among=Some(SourceIds.of(Set("a","outside")))))
      assertEquals(read(rescue,among),expected.copy(refs=List(first,second),total=1L,legRows=Some(2L)))
      assertEquals(phases,Vector("exact"))

      def omit(chunk: String): Unit =
        assertEquals(exec(c,"UPDATE pony_retrieval_mf_pieces SET embedding=NULL WHERE namespace=? AND chunk_id=?",ns,key(chunk)),1)
      omit("outside")
      for((handle,expectedPhases) <- List(selective -> selectivePhases,rescue -> rescuePhases)) {
        assertEquals(read(handle,restricted),expected)
        assertEquals(phases,expectedPhases)
        val includingMissing=restricted.copy(restriction=Some(RankRestriction.of(restricted.restriction.get.values+"outside")))
        assertEquals(intercept[RetrievalError](read(handle,includingMissing)).reason,Some(UnavailableReason.Incomplete))
        assertEquals(phases,expectedPhases)
        assertEquals(intercept[RetrievalError](read(handle,includingMissing.copy(page=deep.page))).reason,Some(UnavailableReason.Incomplete))
        assertEquals(phases,expectedPhases)
      }
      drop(c)
      assertEquals(read(selective,restricted),expected)
      assertEquals(phases,selectivePhases)
      assertEquals(intercept[RetrievalError](read(rescue,restricted)).code,"config")
      assertEquals(phases,Vector("count","index"))
    }
  }

  private def setGraphBudget(c: Connection): Unit = {
    CandidateSql.configureStatements.foreach(exec(c,_))
    exec(c,"SET LOCAL hnsw.iterative_scan=strict_order")
    ()
  }
  private def analyze(c: Connection): Unit = {
    exec(c,ManifestAnnIndex.analyzeSql)
    exec(c,"ANALYZE pony_retrieval_mf_pieces,pony_retrieval_mf_ranges,pony_retrieval_mf_heads")
    ()
  }
  private def guarded(index: PostgresRetrieval,request: RankRequest): RetrievalPlan = {
    val sql=new RankingSql(key(index.namespace),index.candidatesPerLeg,index.controlsIndexing,
      IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,_),manifest=true)
    index.guardedPage(sql.approximate(request,profile,VectorText(ponygirls.retrieval.postgres.Vectors.sql(vector,dimensions))))
  }
  private def orderedGraph(c: Connection,plan: RetrievalPlan): Unit = {
    val raw=one(c,"EXPLAIN (FORMAT JSON, COSTS OFF) DECLARE ann_plan NO SCROLL CURSOR FOR "+plan.sql,plan.args*)(_.getString(1)).get
    val root=parser.parse(raw).toOption.get.hcursor.downArray.get[Json]("Plan").toOption.get
    def children(n: Json): Vector[Json] = n.hcursor.get[Vector[Json]]("Plans").getOrElse(Vector.empty)
    def field(n: Json,k: String): String = n.hcursor.get[String](k).getOrElse("")
    def nodes(n: Json): Vector[Json] = n +: children(n).flatMap(nodes)
    val hits=nodes(root).find(field(_,"Subplan Name")=="CTE hits").getOrElse(fail(raw))
    val path=Iterator.iterate(Option(hits))(_.flatMap(n => children(n).find(field(_,"Parent Relationship")=="Outer")))
      .takeWhile(_.nonEmpty).flatten.toVector
    assertEquals(field(hits,"Node Type"),"Limit",raw)
    assert(!path.exists(n => field(n,"Node Type").endsWith("Sort")),raw)
    assert(path.exists(n => field(n,"Node Type")=="Index Scan" && field(n,"Index Name")==indexName &&
      field(n,"Order By").contains("<=>")),raw)
    assert(nodes(hits).exists(n => field(n,"Index Name")==ManifestAnn.Refs &&
      field(n,"Index Cond").contains(ManifestAnn.EntryId)),raw)
  }

  test("all twelve public ANN reads fill their admitted windows on fresh equal-vector graphs") {
    val legSize=CandidatePolicy.candidatesPerLeg
    fixtureAtWindow(legSize,initialIndex=false) { (c,schema,exact,approx) =>
      val hidden="hidden"
      unit(c,exact) { u =>
        u.setAdmissionEnabled(hidden,true)
        publish(u,hidden,hidden,Vector(row("private","near",vector)))
      }
      val admitted=padIdentical(c,exact,reader)
      c.commit()
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      val r=request(reader)
      val plan=guarded(approx,r)
      val expected=Vector.tabulate(legSize)(i => RankCompletion.Pick(admitted.id,i))
      for(build <- 1 to 12) {
        exec(c,s"SET LOCAL search_path TO $schema,public")
        exec(c,createSql(dimensions))
        analyze(c)
        // Two distinct entries: make the graph (rather than a cheaper table sort) the test subject.
        exec(c,"SET LOCAL enable_seqscan=off")
        exec(c,"SET LOCAL enable_sort=off")
        setGraphBudget(c)
        orderedGraph(c,plan)
        val got=Vector.newBuilder[RankCompletion.Pick]
        RankingRead.stream(c,plan,"",r.deadline.start()) { row =>
          assert(row.getBoolean("rule_ok"))
          got+=RankCompletion.Pick(row.getString("publication"),row.getInt("ordinal"))
        }
        assertEquals(got.result(),expected,s"fresh build $build")
        val phases=Vector.newBuilder[String]
        val traced=RankCompletionTrace.connection(c)(sql => if(sql.startsWith("DECLARE ")) phases+=RankCompletionTrace.phase(sql))
        val found=approx.rank(traced,r,Some(vector))
        assertEquals(found.legRows,Some(legSize.toLong))
        assertEquals(found.total,1L)
        assertEquals(found.refs.map(_.publication).toSet,Set(Option(admitted.id)))
        assertEquals(phases.result(),Vector("count","ann","finish"))
        c.rollback()
      }
    }
  }

  test("the full public cursor plans an ordered HNSW scan over a broad corpus with mixed entries") {
    fixtureAtWindow(CandidatePolicy.candidatesPerLeg,initialIndex=false) { (c,schema,exact,approx) =>
      padMixed(c,exact,reader)
      exec(c,createSql(dimensions))
      analyze(c)
      c.commit()
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      setGraphBudget(c)
      val r=request(reader)
      orderedGraph(c,guarded(approx,r))
      assertEquals(approx.rank(c,r,Some(vector)).legRows,Some(CandidatePolicy.candidatesPerLeg.toLong))
    }
  }

  for((phase,expression) <- List("count" -> " AS slots FROM", "finish" -> "(SELECT count(*) FROM nearest) AS leg_rows")) {
    test(s"SQL failure during $phase leaves earlier writes and the caller's transaction usable") {
      fixture { (c,schema,exact,approx) =>
        if(phase=="finish") padIdentical(c,exact,reader)
        c.commit()
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
        exec(c,s"SET LOCAL search_path TO $schema,public")
        exec(c,"CREATE TEMP TABLE earlier_rank_write (n int)")
        exec(c,"INSERT INTO earlier_rank_write VALUES (1)")
        val r=request(reader)
        val query=if(phase=="count") r.copy(scope=r.scope.copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("active"))))) else r
        val fault=RankCompletionTrace.connection(c,sql => {
          if(sql.startsWith("DECLARE ") && RankCompletionTrace.phase(sql)==phase) {
            assert(sql.contains(expression))
            sql.replace(expression,expression.replace(" AS ","/0 AS "))
          } else sql
        })(_ => ())
        val error=intercept[SQLException](approx.rank(fault,query,Some(vector)))
        assertEquals(error.getSQLState,"22012")
        assertEquals(rows(c,"SELECT n FROM earlier_rank_write")(_.getInt(1)),List(1))
        assertEquals(exec(c,"INSERT INTO earlier_rank_write VALUES (2)"),1)
        val found=approx.rank(c,query,Some(vector))
        if(phase=="count") assertEquals(found,exact.rank(c,query,Some(vector)))
        else assertEquals(found.legRows,Some(window.toLong))
      }
    }
  }

  private def drop(c: Connection): Unit = { exec(c,s"DROP INDEX $indexName"); () }
  private def replace(c: Connection,original: String,replacement: String): Unit = {
    drop(c)
    val definition=createSql(dimensions)
    assert(definition.contains(original))
    exec(c,definition.replace(original,replacement))
    ()
  }
  // Set the two failure bits independently in the owned superuser fixture rather than racing an interrupted build.
  private val indexCases: List[(String,State,Connection => Unit)] = List(
    ("ready",State.Ready,_ => ()),
    ("absent",State.Absent,drop),
    ("old index only",State.Absent,c => { drop(c); exec(c,ManifestVectorIndex.createSql(dimensions)); () }),
    ("both indexes",State.Ready,c => { exec(c,ManifestVectorIndex.createSql(dimensions)); () }),
    ("invalid",State.Invalid,c => { exec(c,"UPDATE pg_index SET indisvalid=false WHERE indexrelid=to_regclass(?)",indexName); () }),
    ("not ready",State.Invalid,c => { exec(c,"UPDATE pg_index SET indisready=false WHERE indexrelid=to_regclass(?)",indexName); () }),
    ("wrong name",State.Absent,c => { exec(c,s"ALTER INDEX $indexName RENAME TO another_vector_index"); () }),
    ("wrong access method",State.Foreign,c => { drop(c); exec(c,s"CREATE INDEX $indexName ON $relation (id)"); () }),
    ("wrong relation",State.Foreign,c => {
      drop(c)
      exec(c,ManifestVectorIndex.createSql(dimensions).replace(ManifestVectorIndex.name(dimensions),indexName))
      ()
    }),
    ("wrong operator class",State.Foreign,c => replace(c,"halfvec_cosine_ops","halfvec_l2_ops")),
    ("wrong expression",State.Foreign,c => replace(c,"l2_normalize(embedding)","embedding")),
    ("wrong predicate",State.Foreign,c => replace(c,s"= $dimensions",s"= ${dimensions+1}"))
  )
  for((label,expected,configure) <- indexCases) test(s"opted-in rank above the threshold checks index state: $label") {
    fixture { (c,schema,exact,approx) =>
      padIdentical(c,exact,reader)
      configure(c)
      c.commit()
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      exec(c,"CREATE TEMP TABLE earlier_index_check_write (n int)")
      exec(c,"INSERT INTO earlier_index_check_write VALUES (1)")
      assertEquals(state(c,dimensions),expected)
      var phases=Vector.empty[String]
      val traced=RankCompletionTrace.connection(c) { sql =>
        if(sql.startsWith("DECLARE ")) phases :+= RankCompletionTrace.phase(sql)
        else if(sql.contains("pg_catalog.pg_index")) phases :+= "index"
      }
      if(expected==State.Ready) {
        // Test the production ANN statement with deterministic surrogate ordering, not graph recall.
        exec(c,"SET LOCAL enable_indexscan=off")
        assertEquals(approx.rank(traced,request(reader),Some(vector)).legRows,Some(window.toLong))
        assertEquals(phases,Vector("count","index","ann","finish"))
      } else {
        val refused=intercept[RetrievalError](approx.rank(traced,request(reader),Some(vector)))
        assertEquals(refused.code,"config")
        assertEquals(refused.getCause,ManifestAnnIndex.NotReady(expected))
        assertEquals(phases,Vector("count","index"))
      }
      assertEquals(rows(c,"SELECT n FROM earlier_index_check_write")(_.getInt(1)),List(1))
      assertEquals(exec(c,"INSERT INTO earlier_index_check_write VALUES (2)"),1)
    }
  }

  test("operator commands leave an invalid index unchanged until it is dropped and rebuilt") {
    fixture { (c,schema,_,_) =>
      exec(c,"UPDATE pg_index SET indisvalid=false WHERE indexrelid=to_regclass(?)",indexName)
      c.commit()
      c.setAutoCommit(true)
      try {
        exec(c,s"SET search_path TO $schema,public")
        exec(c,ManifestAnnIndex.buildSql(dimensions))
        assertEquals(state(c,dimensions),State.Invalid)
        exec(c,ManifestAnnIndex.dropSql(c,dimensions))
        assertEquals(state(c,dimensions),State.Absent)
        exec(c,ManifestAnnIndex.buildSql(dimensions))
        exec(c,ManifestAnnIndex.analyzeSql)
        assertEquals(state(c,dimensions),State.Ready)
      } finally c.setAutoCommit(false)
    }
  }

  test("an index the planner cannot use yet in the caller's snapshot is not Ready until the snapshot permits") {
    fixture { (c,schema,exact,approx) =>
      padIdentical(c,exact,reader)
      c.commit()
      // The planner's own answer, to hold the catalog statement to it: with the alternatives disabled, an ordered
      // scan uses the index exactly when the planner may.
      def plannerUsesIndex(): Boolean = {
        exec(c,"SET LOCAL enable_seqscan=off")
        exec(c,"SET LOCAL enable_sort=off")
        val plan=rows(c,s"""EXPLAIN SELECT 1 FROM $relation ch WHERE ch.namespace=? AND ${ManifestAnnIndex.predicate(dimensions,"ch.embedding")}
          ORDER BY ${ManifestAnnIndex.expression(dimensions,"ch.embedding")} <=> ${ManifestAnnIndex.expression(dimensions,"?::vector")} LIMIT $window""",
          key(exact.namespace),VectorText(ponygirls.retrieval.postgres.Vectors.sql(vector,dimensions)))(_.getString(1)).mkString("\n")
        exec(c,"SET LOCAL enable_seqscan=on")
        exec(c,"SET LOCAL enable_sort=on")
        plan.contains(s"Index Scan using $indexName")
      }
      def begin(): Unit = {
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
        exec(c,s"SET LOCAL search_path TO $schema,public")
      }
      val phases=Vector.newBuilder[String]
      val traced=RankCompletionTrace.connection(c) { sql =>
        if(sql.startsWith("DECLARE ")) phases += RankCompletionTrace.phase(sql)
        else if(sql.contains("pg_catalog.pg_index")) phases += "index"
      }
      // Three sessions. The first holds the xmin horizon back with an assigned transaction id. The second sets, as a
      // plain CREATE INDEX over broken HOT chains would, the flag on the catalog row and commits after the first's id.
      // The third, `c`, is the caller: it sees the row and cannot pass the horizon.
      Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { holder =>
        holder.setAutoCommit(false)
        exec(holder,"SELECT pg_current_xact_id()")
        PostgresBackend.tx { flagger =>
          assertEquals(exec(flagger,"UPDATE pg_index SET indcheckxmin=true WHERE indexrelid=to_regclass(?)",s"$schema.$indexName"),1)
        }
        begin()
        assertEquals(state(c,dimensions),State.Pending)
        assert(!plannerUsesIndex())
        exec(c,"CREATE TEMP TABLE earlier_index_check_write (n int)")
        exec(c,"INSERT INTO earlier_index_check_write VALUES (1)")
        val refused=intercept[RetrievalError](approx.rank(traced,request(reader),Some(vector)))
        assertEquals(refused.code,"config")
        assertEquals(refused.getCause,ManifestAnnIndex.NotReady(State.Pending))
        assertEquals(phases.result(),Vector("count","index"))
        assertEquals(rows(c,"SELECT n FROM earlier_index_check_write")(_.getInt(1)),List(1))
        assertEquals(exec(c,"INSERT INTO earlier_index_check_write VALUES (2)"),1)
        c.rollback()
        holder.rollback()
      }
      // The horizon has passed the catalog row: the flag is still set and no longer excludes the index.
      begin()
      assertEquals(state(c,dimensions),State.Ready)
      assert(plannerUsesIndex())
      exec(c,"SET LOCAL enable_indexscan=off")
      phases.clear()
      assertEquals(approx.rank(traced,request(reader),Some(vector)).legRows,Some(window.toLong))
      assertEquals(phases.result(),Vector("count","index","ann","finish"))
    }
  }

  test("the index is the entries relation's own, whatever same-named index another schema of the path holds") {
    fixture { (c,schema,_,_) =>
      val other="vector_index_other_"+UUID.randomUUID().toString.replace("-","")
      exec(c,s"CREATE SCHEMA $other")
      // An unrelated table of another schema, with an index of the adapter's own definition and name.
      exec(c,s"CREATE TABLE $other.unrelated (embedding vector)")
      val unrelated=createSql(dimensions).replace(s"INDEX $indexName ON $relation",s"INDEX $indexName ON $other.unrelated")
      assertNotEquals(unrelated,createSql(dimensions))
      exec(c,unrelated)
      c.commit()
      c.setAutoCommit(true)
      def registered(owner: String): Boolean = one(c,"SELECT to_regclass(?) IS NOT NULL",s"$owner.$indexName")(_.getBoolean(1)).get
      try for(path <- List(List(other,schema,"public"),List(schema,other,"public"))) {
        exec(c,s"SET search_path TO ${path.mkString(",")}")
        assert(registered(schema) && registered(other))
        assertEquals(state(c,dimensions),State.Ready)
        val drop=ManifestAnnIndex.dropSql(c,dimensions)
        assertEquals(drop,s"DROP INDEX CONCURRENTLY IF EXISTS $schema.$indexName")
        exec(c,drop)
        assert(!registered(schema) && registered(other))
        assertEquals(state(c,dimensions),State.Absent)
        exec(c,ManifestAnnIndex.buildSql(dimensions))
        assert(registered(schema) && registered(other))
        assertEquals(state(c,dimensions),State.Ready)
      } finally {
        c.setAutoCommit(false)
        exec(c,s"DROP SCHEMA IF EXISTS $other CASCADE")
        c.commit()
      }
    }
  }

  test("with the index absent, exact rank and the small counted branch add no catalog statement") {
    fixture { (c,schema,exact,approx) =>
      drop(c)
      padIdentical(c,exact,reader)
      unit(c,exact)(u => publish(u,"current",reader,Vector(row("one","copper",vector))))
      c.commit()
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      def read(index: PostgresRetrieval,r: RankRequest): (Ranked,Vector[String]) = {
        val statements=Vector.newBuilder[String]
        val traced=RankCompletionTrace.connection(c) { sql =>
          statements+=(if(sql.startsWith("DECLARE ")) RankCompletionTrace.phase(sql)
            else if(sql.startsWith("FETCH ")) "fetch" else if(sql.startsWith("CLOSE ")) "close" else sql)
        }
        index.rank(traced,r,Some(vector)) -> statements.result()
      }
      val broad=request(reader)
      val (large,largeStatements)=read(exact,broad)
      assertEquals(large.legRows,Some(window.toLong))
      assertEquals(largeStatements,Vector("exact","fetch","fetch","fetch","close"))
      val small=broad.copy(scope=broad.scope.copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("active")))))
      val (wanted,exactStatements)=read(exact,small)
      assertEquals(wanted.refs.map(_.source),List("current"))
      assertEquals(read(approx,small),wanted -> (Vector("count","fetch","fetch","close")++exactStatements))
      val among=broad.copy(scope=broad.scope.copy(among=Some(SourceIds.of(Set("current")))))
      assertEquals(read(approx,among),wanted -> exactStatements)
    }
  }

  test("READ COMMITTED refuses opted-in ANN rather than falling back, while exact rank is unchanged") {
    fixture { (c,_,exact,approx) =>
      unit(c,exact) { u =>
        u.setAdmissionEnabled(reader,true)
        publish(u,"current",reader,Vector(row("one","copper",vector)))
      }
      val r=request(reader)
      val refused=intercept[RetrievalError](approx.rank(c,r,Some(vector)))
      assertEquals(refused.code,"config")
      assertEquals(refused.getCause,null)
      val expected=exact.rank(c,r,Some(vector))
      assertEquals(expected.refs.map(_.source),List("current"))
      assertEquals(approx.rank(c,r.copy(scope=r.scope.copy(among=Some(SourceIds.of(Set("current"))))),Some(vector)),expected)
    }
  }
}

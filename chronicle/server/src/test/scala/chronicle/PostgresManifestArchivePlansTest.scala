package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.lang.reflect.{InvocationHandler,InvocationTargetException,Method,Proxy}
import java.sql.{Connection,DriverManager,PreparedStatement}
import java.time.Clock
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*
import ReadSources.Query

/** An owned and analyzed corpus; these are the product builders, not hand-written lookalike plans. */
final class PostgresManifestArchivePlansTest extends munit.FunSuite {
  override val munitTimeout=10.minutes
  private val sources=24506
  private val publications=23977
  private val skew=23700
  private val revisionCount=117325
  private val generationTags=977995
  private val lineageTags=293965
  private val reader="a"
  private def uuid(c: Connection,prefix: String,n: Int): UUID =
    Sql.one(c,"SELECT md5(?||?::text)::uuid",prefix,n)(_.getObject(1,classOf[UUID])).get

  private def seeded(c: Connection,store: PostgresStore): Unit = {
    def run(sql: String,args: Sql.Param*): Unit = { Sql.exec(c,sql,args*); () }
    val metadata=Wire.encode(Metadata.codecJson,Fixtures.snapshot().metadata).noSpaces
    val source=Wire.encode(SourceIdentity.codecJson,Fixtures.snapshot().source).noSpaces
    run(s"""INSERT INTO ch_sources(id,owner,source_key,revision)
      SELECT md5('source-'||x)::uuid,CASE WHEN x<=$skew THEN 'a' ELSE 'b' END,'plan-'||x,
        CASE WHEN x<=${revisionCount-sources*4} THEN 5 ELSE 4 END FROM generate_series(1,$sources) x""")
    run("""INSERT INTO ch_revisions(session_id,revision,snapshot)
      SELECT s.id,r,'{}'::jsonb FROM ch_sources s CROSS JOIN LATERAL generate_series(1,s.revision) r""")
    run(s"""INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,last_timestamp,last_timestamp_order,message_count)
      SELECT s.id,r.revision,?::jsonb||jsonb_build_object('title','session-'||lpad(x::text,5,'0'),
        'project',CASE WHEN x=$sources THEN 'rare' ELSE 'wide' END,'tags',jsonb_build_array('from-head','rank-'||x%17)),
        ?::jsonb,?,false,'2026-03-01T00:00:00Z',1772323200+x::numeric/1000000000,1+x%200
      FROM ch_revisions r JOIN ch_sources s ON s.id=r.session_id CROSS JOIN LATERAL (SELECT substring(s.source_key from 6)::int AS x) n""",
      metadata,source,Fixtures.snapshot().completion.toString)
    run(s"""INSERT INTO ch_jobs(id,session_id,revision,profile,state)
      SELECT md5('job-'||s.id||'-'||r.revision||'-'||p.n)::uuid,s.id,r.revision,
        CASE WHEN p.n=1 THEN ? ELSE 'old-profile' END,CASE WHEN r.revision=s.revision AND x>$publications THEN 'Queued' ELSE 'Complete' END
      FROM ch_revisions r JOIN ch_sources s ON s.id=r.session_id CROSS JOIN LATERAL (SELECT substring(s.source_key from 6)::int AS x) n
      CROSS JOIN generate_series(1,2) p(n) WHERE p.n=1 OR (x<=7365 AND r.revision<5)""",store.config.profile)
    val generationCount=79720
    run(s"""INSERT INTO ch_generations(id,session_id,revision,profile,passage_format)
      SELECT md5('generation-'||n)::uuid,md5('source-'||((n-1)%$publications+1))::uuid,
        1+(n-1)/$publications,?,'ContextAwareProblems' FROM generate_series(1,$generationCount) n""",store.config.profile)
    // Published generations 1..23,977. Half have a versioned lineage and a pinned origin at slot zero.
    val lineages=11988
    run(s"""UPDATE ch_generations g SET lineage=g.id,lineage_version=0
      FROM generate_series(1,$lineages) n WHERE g.id=md5('generation-'||n)::uuid""")
    run(s"""UPDATE ch_sources s SET published=md5('generation-'||n)::uuid
      FROM generate_series(1,$publications) n WHERE s.id=md5('source-'||n)::uuid""")
    run(s"""INSERT INTO ch_generation_tags(generation,tag)
      SELECT md5('generation-'||((n-1)%$generationCount+1))::uuid,'gen-'||((n-1)/$generationCount)
      FROM generate_series(1,$generationTags) n""")
    run(s"""INSERT INTO ch_lineage_tags(lineage,tag,pieces)
      SELECT md5('generation-'||((n-1)%$lineages+1))::uuid,'line-'||((n-1)/$lineages),1
      FROM generate_series(1,$lineageTags) n""")
    val intervalCount=321568
    run(s"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,lo_major,lo,hi_major,hi)
      SELECT md5('generation-'||((n-1)%$lineages+1))::uuid,md5('generation-'||((n-1)%$lineages+1+$publications))::uuid,
        'piece',0,0,(n-1)/$lineages,0,1+(n-1)/$lineages FROM generate_series(1,$intervalCount) n""")
    // The chunk table is sampled, not scaled to 30 million. Each measured slot has a 3 KB logical body.
    run(s"""INSERT INTO ch_chunks(id,generation,value,embedding,ordinal)
      SELECT md5('piece-'||n)::uuid,md5('generation-'||n)::uuid,jsonb_build_object('text','copper'||repeat(' ',2994),'summary','sample','tags',jsonb_build_array('fixture')),
        '[1,0,0]'::vector,0 FROM generate_series(1,$generationCount) n""")
    run(s"""INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,ordinal)
      SELECT md5('piece-'||n)::uuid,md5('generation-'||n)::uuid,md5('source-'||((n-1)%$publications+1))::uuid,
        1+(n-1)/$publications,?,0 FROM generate_series(1,$generationCount) n""",store.config.profile)
    run(s"""INSERT INTO ch_pieces_preparation(session_id,candidate,attempt,job_id,run_id,fence,owner,target_epoch,indexing_epoch,
      profile,revision,revision_binding,staged_identity,piece_count,incarnation,version,content_digest,stage_token,state,pairs,appended,
      appended_digest,checked,installed_pin)
      SELECT s.id,s.published,1,gen_random_uuid(),gen_random_uuid(),1,s.owner,0,0,?,1,r.binding_id,'staged',1,1,
        s.published::text||'.plan','digest','stage','sealed',0,1,'digest',1,'receipt'
      FROM ch_sources s JOIN ch_revisions r ON r.session_id=s.id AND r.revision=1
      WHERE s.source_key IN ('plan-1','plan-$publications')""",store.config.profile)
    for(table <- List("ch_users","ch_members","ch_sources","ch_revisions","ch_revision_info","ch_jobs","ch_generations",
      "ch_generation_tags","ch_lineage_tags","ch_lineage_segments","ch_chunks","ch_search_chunks","ch_pieces_preparation")) run(s"ANALYZE $table")
  }
  private def bytes(args: List[Sql.Param]): Long = args.iterator.map {
    case x: String => x.getBytes(UTF_8).length.toLong
    case _ => 0L // report UTF-8 parameter payload separately from scalar binary fields and protocol headers
  }.sum
  private def plan(c: Connection,label: String,source: Query): Unit = {
    val json=Sql.one(c,"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) "+source.sql,source.args*)(_.getString(1)).get
    println(s"archive-plan $label params=${source.args.size} utf8BindBytes=${bytes(source.args)} $json")
  }
  private def query(text: String,ranked: Boolean=false)=ArchiveQuery(text,ArchiveSort.Title,SortDirection.Asc,None,10,ranked)
  private def compiler(store: PostgresStore,q: ArchiveQuery,surface: Surface): (Page,PostgresManifestArchiveSql) = {
    val page=ManifestArchiveRules.page(surface,reader,q)
    (page,new PostgresManifestArchiveSql(store.postgres,reader,page))
  }
  private val empty=Facts(Vector.empty,Vector.empty)

  private final class Statements extends ponygirls.runtime.JdbcConnectionFactory {
    val calls=scala.collection.mutable.ListBuffer.empty[String]
    private def invoke(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
    private def proxy[A](tpe: Class[A])(run: (Method,Array[AnyRef]) => AnyRef): A =
      tpe.cast(Proxy.newProxyInstance(getClass.getClassLoader,Array(tpe),new InvocationHandler {
        def invoke(proxy: AnyRef,m: Method,args: Array[AnyRef]): AnyRef = run(m,args)
      }))
    def open(url: String,properties: java.util.Properties): Connection = {
      val connection=DriverManager.getConnection(url,properties)
      proxy(classOf[Connection]) { (method,args) =>
        val result=invoke(connection,method,args)
        if(method.getName=="prepareStatement") {
          val text=args(0).asInstanceOf[String]
          proxy(classOf[PreparedStatement]) { (statement,bind) =>
            if(Set("execute","executeQuery","executeUpdate")(statement.getName)) calls.synchronized { calls+=text }
            invoke(result,statement,bind)
          }
        } else result
      }
    }
  }
  private def browseTraffic(store: PostgresStore): Unit = {
    val trace=new Statements
    val db=Database.withFactory(store.config,store.catalog,trace)
    try {
      val archive=new PostgresArchive(db,store.config)
      val joined=new PostgresManifestArchiveRead(archive,store.config.indexingPolicy,
        SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis,SearchDoor.Scan.Exact),Clock.systemUTC(),
        (_,_,_,_) => fail("field browse ranked"))
      for(surface <- List(Surface.Table,Surface.Cards)) {
        val page=ManifestArchiveRules.page(surface,reader,query("project:wide OR project:rare"))
        var charged=0L
        val budget=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charged+=bytes })
        trace.calls.clear()
        val found=joined.joined(reader,page,budget)(_.fields.browse())
        assertEquals((found.rows.size,found.total,found.nextCursor.nonEmpty),(10,sources.toLong,true))
        val groups=trace.calls.toList.groupMapReduce { text =>
          if(text.contains("SELECT indexing_revision")) "epoch"
          else if(text.startsWith("FETCH")) "cursor-fetch"
          else if(text.startsWith("CLOSE")) "cursor-close"
          else if(text.contains("corpus AS")) "browse"
          else if(text.contains("statement_timeout")) "timeout"
          else "other"
        }(_ => 1)(_+_)
        println(s"archive-traffic surface=$surface statements=$groups charged=$charged wireResultBytes=${JsonUtf8Size(Wire.encode(ArchiveResult.codecJson,found))}")
      }
    } finally db.close()
  }

  test("authoritative statements use actual full-size bindings and count before an early or deep seek") {
    PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece) { store =>
      store.share("b",reader)
      store.db.transaction(c => seeded(c,store))
      browseTraffic(store)
      store.db.transaction { c =>
        val all=Sql.rows(c,"SELECT id FROM ch_sources ORDER BY substring(source_key from 6)::int")(_.getObject(1,classOf[UUID])).toVector
        assertEquals(all.size,sources)
        def deep(n: Int,last: String,score: Option[String])=Some(ArchiveCursor("","","","",Some(last),all(n-1),None,score))
        val deepTitle=deep(sources-15,f"session-${sources-15}%05d",None)
        val nearOldest=SearchPolicy.candidatesPerLeg*2+15
        val time=BigDecimal(1772323200)+BigDecimal(nearOldest)/BigDecimal(1000000000)
        val newest=deep(nearOldest,time.bigDecimal.toPlainString,Some("0"))
        val words=all.zipWithIndex.map { (id,i) => Word(0,ValueCorpus.Heads,id.toString,(if(i<revisionCount-sources*4) 5 else 4).toString,None,MemberMatch(0,0,"0")) }
        val pieceIds=all.take(SearchPolicy.candidatesPerLeg*2)
        val pieces=pieceIds.flatMap(id => Vector(0,1).map(leg => Candidate(leg,RankedRef(id.toString,"version",Some("pin"),0,id.toString,false,0L,Some(0.5),0.5,1))))
        for(text <- List("project:wide OR project:rare","(tag:from-head AND NOT tag:missing) AND (status:complete OR status:queued)")) {
          val (page,sql)=compiler(store,query(text),Surface.Table)
          for((label,position)<-List("first"->None,"deep"->deepTitle)) plan(c,s"browse/$text/$label",sql.browse(position))
          val ids=sql.ids(page.parsed.expression)
          plan(c,s"ids/$text/full",ids)
          val actual=Sql.rows(c,ids.sql,ids.args*)(_.getObject(1,classOf[UUID]))
          assertEquals(actual.toSet,all.toSet)
          println(s"archive-ids count=${actual.size} uuid-text-bytes=${actual.size*36}")
        }
        for((text,expected)<-List("project:rare"->List(all.last),"project:missing AND NOT tag:from-head"->Nil)) {
          val (page,sql)=compiler(store,query(text),Surface.Table)
          val ids=sql.ids(page.parsed.expression)
          plan(c,s"ids/$text",ids)
          assertEquals(Sql.rows(c,ids.sql,ids.args*)(_.getObject(1,classOf[UUID])),expected)
        }
        for(text<-List("mode:lexical (copper OR user:a)","mode:lexical (NOT copper OR tag:from-head)")) {
          val (page,sql)=compiler(store,query(text),Surface.Table)
          for((label,position)<-List("first"->None,"deep"->deepTitle); facts<-List(empty,Facts(words,Vector.empty)))
            plan(c,s"list/$text/$label/facts=${facts.words.size}",sql.list(facts,position,true))
          val selected=sql.list(Facts(words,Vector.empty),deepTitle,true)
          assertEquals(Sql.rows(c,selected.sql,selected.args*)(_.getLong("total")).distinct,List(sources.toLong))
          plan(c,"anchor",sql.anchor(deepTitle.get,if(sources-15<=revisionCount-sources*4) 5 else 4))
        }
        val (_,ranked)=compiler(store,query("copper OR NOT project:absent",true),Surface.Table)
        val rankedFacts=Facts(words,pieces.filter(_.index==0).take(SearchPolicy.candidatesPerLeg))
        val nextRank=newest.map(_.copy(relevanceScore=Some("0.01639344262295081967")))
        plan(c,"list/relevance/first",ranked.list(rankedFacts,None,true))
        plan(c,"list/relevance/deep",ranked.list(rankedFacts,nextRank,true))
        for(text<-List("(project:wide AND copper) OR (project:rare AND zinc)","(tag:from-head AND NOT tag:missing AND copper) OR (status:queued AND zinc)")) {
          val (page,sql)=compiler(store,query(text,true),Surface.Cards)
          val clauses=page.route match { case ClauseRoute.Clauses(xs) => xs; case _ => fail("not clauses") }
          val pos=newest.map(_.copy(relevanceScore=Some(ManifestArchiveRules.flatScore.toPlainString)))
          for((label,position)<-List("first"->None,"deep"->pos); facts<-List(empty,Facts(words,pieces)))
            plan(c,s"clauses/$text/$label/facts=${facts.words.size}+${facts.candidates.size}",sql.clauses(facts,clauses,position))
        }
        val carried=uuid(c,"generation-",1)
        val own=uuid(c,"generation-",publications)
        for((label,generation,origin,n)<-List(("carried",carried,uuid(c,"generation-",publications+1),publications+1),("own",own,own,publications))) {
          val source=uuid(c,"source-",if(label=="carried") 1 else publications)
          plan(c,s"pin/$label",PostgresManifestArchiveHydration.pinQuery(store.postgres,reader,source,generation.toString+".plan","receipt",1L))
          plan(c,s"slot/$label",PostgresManifestArchiveHydration.slotQuery(generation,0))
          plan(c,s"payload/$label",PostgresManifestArchiveHydration.payloadQuery(origin,0,uuid(c,"piece-",n)))
        }
      }
    }
  }
}

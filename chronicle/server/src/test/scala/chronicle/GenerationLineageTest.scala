package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.retrieval.postgres.{CandidateSql,PostgresCandidatePolicy}
import scala.concurrent.duration.*
import ProblemPassages.{Decision,Part,Point}
import GenerationRows.Kind

/** Generation lineage, migration 028 (ingest-limits spec §5.6.2–§5.6.4, unit L5e-1): readers over rows shared by the
  * versions of a lineage (built here by hand as an incremental publication writes them; this release publishes roots),
  * the per-tuple membership probe's plan, the ranking tie-break, the roots' lineage rows and down-028.
  *
  * PostgreSQL only. What a reader sees of a lineage is PublicationContract's, on both stores, by the worker's own
  * incremental publications (a version reads as the whole content; a staged version is no view; earlier versions read
  * on). The cases here work on lineage rows written by SQL and read rows, search results (the search slice's), the plans
  * of the search statements, and the down-script through psql. */
abstract class GenerationLineageCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=3.minutes
  private final case class Fixture(config: Config,db: Database,archive: PostgresArchive,search: PostgresSearch,index: PostgresArchiveIndex) {
    /** The stored form of the vectors of the configured space, by which a statement of a search by meaning is built. */
    def stored: Option[StoredVector] = Some(PostgresAdapter.stored(db,config))
  }
  private def database(run: Fixture => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val config=Fixtures.config(); val db=new Database(config,IndexProfileCatalog.current(config)); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_epochs,ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    PostgresAdapter.formed(db,config,form)
    val archive=new PostgresArchive(db,config)
    try run(Fixture(config,db,archive,new PostgresSearch(db,archive,config),new PostgresArchiveIndex(db,archive,config))) finally { try PostgresAdapter.unformed(db,config,form) finally db.close() }
  }
  private val texts=List("apple orchard","banana grove","context bootstrap","cherry tree","date palm","elder berry","fig leaf","grape vine","honey melon")
  private def request(count: Int,source: Option[SourceIdentity]=None,revision: Int=0): IngestRequest = {
    val base=ProblemPublicationFixtures.request(texts.take(count))
    base.copy(source=source.getOrElse(base.source),expectedRevision=revision)
  }
  /** Passages alpha (m0, m1), Context (m2), beta (m3, m4), omega (m5, m6): six pieces, three passages, one Context span. */
  private def decide(window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): Decision = Decision(Vector(
    Part(Point(0,0),Point(1,0),false,"alpha goal",List("t-alpha")),Part(Point(1,0),Point(2,0),true,"alpha goal",List("t-alpha")),
    Part.context(Point(2,0),Point(3,0)),
    Part(Point(3,0),Point(4,0),false,"beta goal",List("t-beta")),Part(Point(4,0),Point(5,0),true,"beta goal",List("t-beta")),
    Part(Point(5,0),Point(6,0),false,"omega goal",List("t-omega")),Part(Point(6,0),window.terminal,true,"omega goal",List("t-omega"))))
  /** A source of `owner` whose first revision (seven messages) is published as a root by the production publication. */
  private def root(f: Fixture,owner: String): UUID = {
    val receipt=f.archive.ingest(owner,request(7))
    val claim=f.archive.claim(Set(f.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(claim.sessionId,receipt.sessionId)
    assert(f.archive.publishProblems(claim,ProblemPublicationFixtures.build(claim,decide)))
    receipt.sessionId
  }
  private def revise(f: Fixture,owner: String,session: UUID,count: Int): Int = {
    val head=f.archive.headSnapshot(owner,session)
    f.archive.ingest(owner,request(count,Some(head.source),f.archive.session(owner,session).revision)).revision
  }
  private def uuid(r: java.sql.ResultSet,column: Int): UUID = r.getObject(column,classOf[UUID])
  /** Version v+1 of the lineage of the source's published generation (version v), written by hand as an incremental
    * publication of `revision` writes it: the last passage B rewritten with `summary` and `tag` (its row, its spans, and
    * its pieces as twins with new ids, the same texts and vectors) and one new passage of one piece (summary, tag,
    * message position); published (superseded segment rows closed, their pieces' search rows queued, the lineage's tags
    * those of the pieces it holds) or staged for `job` (its own segments invisible). */
  private def grow(f: Fixture,session: UUID,revision: Int,summary: String,tag: String,added: Option[(String,String,Int)],staged: Option[UUID]=None): UUID = { val twinVector=PostgresAdapter.vectorText(f.stored.get,"ch"); f.db.transaction { c =>
    val (parent,lineage,version,profile,passages)=Sql.one(c,"SELECT g.id,g.lineage,g.lineage_version,g.profile,g.passage_count FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",session)(r =>
      (uuid(r,1),uuid(r,2),r.getInt(3),r.getString(4),r.getInt(5))).get
    val pieces=GenerationRows.pieceCount(c,parent)
    val b=passages-1
    val generation=UUID.randomUUID()
    val next=version+1
    def held(kind: Kind): String = GenerationRows.members(kind,s"'$parent'::uuid")
    Sql.exec(c,s"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,lineage_version) VALUES(?,?,?,?,?,?,?,?,${if(staged.isEmpty) next else "NULL"})",
      generation,session,revision,profile,GenerationRows.lineageFormat,(passages+added.size).toLong,UUID.randomUUID(),lineage)
    val (passage,initial,spanCount)=Sql.one(c,s"SELECT p.value,p.initial_summary,p.span_count FROM (${held(Kind.Passage)}) m JOIN ch_problem_passages p ON p.generation=m.origin AND p.ordinal>=m.lo AND p.ordinal<m.hi WHERE p.ordinal=?",b)(r =>
      (Wire.decode(PassageInfo.codecJson,Sql.json(r,"value")),r.getString(2),r.getLong(3))).get
    def passageRow(info: PassageInfo,initialSummary: String,spans: Long): Unit =
      Sql.exec(c,"INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count) VALUES(?,?,?,?,?::jsonb,?)",generation,info.id,info.ordinal,initialSummary,Wire.encode(PassageInfo.codecJson,info).noSpaces,spans)
    passageRow(passage.copy(summary=summary,tags=List(tag)),initial,spanCount)
    // B's last span (the one a window can extend) is rewritten; its earlier spans stay the parent's.
    Sql.exec(c,s"""INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte) SELECT ?,sp.passage_id,sp.ordinal,sp.message_id,sp.message_position,sp.start_byte,sp.end_byte
      FROM (${held(Kind.Span)}) m JOIN ch_problem_spans sp ON sp.generation=m.origin AND sp.passage_id=? AND sp.ordinal=? AND (?,sp.ordinal)>=(m.lo_major,m.lo) AND (?,sp.ordinal)<(m.hi_major,m.hi)""",generation,passage.id,spanCount-1,b,b)
    def piece(ordinal: Int,value: Chunk,vector: String,passageOrdinal: Int): Unit = {
      Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(?,?,?::jsonb,to_tsvector('english',?),?::vector,?)",
        value.id,generation,Wire.encode(Chunk.codecJson,value).noSpaces,s"${value.text} ${value.summary} ${value.tags.mkString(" ")}",vector,ordinal)
      Sql.exec(c,"INSERT INTO ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) VALUES(?,?,?,?)",generation,value.id,passageOrdinal,ordinal)
    }
    val twins=Sql.rows(c,s"""SELECT ch.ordinal,ch.value,$twinVector FROM (${held(Kind.Piece)}) m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi
      JOIN ch_problem_pieces pc ON pc.generation=ch.generation AND pc.chunk_id=ch.id WHERE pc.passage_ordinal=? ORDER BY ch.ordinal""",b)(r => (r.getInt(1),Wire.decode(Chunk.codecJson,Sql.json(r,"value")),r.getString(3)))
    twins.foreach((ordinal,value,vector) => piece(ordinal,value.copy(id=UUID.randomUUID(),summary=summary,tags=List(tag)),vector,b))
    added.foreach { (addedSummary,addedTag,position) =>
      val message=s"m$position"; val bytes=texts(position).getBytes(UTF_8).length
      val info=PassageInfo(UUID.randomUUID(),b+1,addedSummary,List(addedTag),PassagePoint(message,position,0),PassagePoint(message,position,bytes),bytes.toLong,1L,1L)
      passageRow(info,addedSummary,1L)
      Sql.exec(c,"INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte) VALUES(?,?,0,?,?,0,?)",generation,info.id,message,position,bytes)
      piece(pieces,Chunk(UUID.randomUUID(),session,texts(position),addedSummary,List(addedTag),List(Span(message,0,bytes)),0.0),"[1,0,0]",b+1)
    }
    Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=?",generation)
    // The rows above hold their vectors as a `piece` space keeps them: of the form `text` each piece gets its
    // reference, a twin to the vector that its owner has of its text, which is its original's.
    PostgresAdapter.settled(c,f.config)
    Sql.exec(c,"INSERT INTO ch_generation_lineage(generation,parent,pieces) VALUES(?,?,?)",generation,parent,(pieces+added.size).toLong)
    val from=twins.map(_._1).min
    val cuts=List((Kind.Piece,0,from.toLong),(Kind.Passage,0,b.toLong),(Kind.Span,b,spanCount-1))
    def own(kind: Kind,major: Int,lo: Long): Unit =
      Sql.exec(c,s"INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,staged_by) VALUES(?,?,?,${if(staged.isEmpty) next else "NULL"},NULL,?,?,?,?,?)",
        lineage,generation,kind.sql,major,lo,GenerationRows.openMajor,GenerationRows.openEnd,generation)
    staged match {
      case Some(job) =>
        cuts.foreach(own.tupled)
        Sql.exec(c,"INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Pieces','{\"step\":0}'::jsonb)",generation,job,UUID.randomUUID())
      case None =>
        val valid="lineage=? AND kind=? AND since<=? AND (until IS NULL OR until>?)"
        Sql.exec(c,s"INSERT INTO ch_search_retirements(session_id,origin,piece_lo,piece_hi) SELECT ?,origin,greatest(lo,?)::int,least(hi,?)::int FROM ch_lineage_segments WHERE $valid AND least(hi,?)>greatest(lo,?)",
          session,from,pieces,lineage,Kind.Piece.sql,version,version,pieces,from)
        cuts.foreach { (kind,major,lo) =>
          Sql.exec(c,s"INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,staged_by) SELECT lineage,origin,kind,?,NULL,lo_major,lo,?,?,staged_by FROM ch_lineage_segments WHERE $valid AND (lo_major,lo)<(?,?) AND (hi_major,hi)>(?,?)",
            next,major,lo,lineage,kind.sql,version,version,major,lo,major,lo)
          Sql.exec(c,s"UPDATE ch_lineage_segments SET until=? WHERE $valid AND (hi_major,hi)>(?,?)",next,lineage,kind.sql,version,version,major,lo)
          own(kind,major,lo)
        }
        Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",generation,session)
        Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",lineage)
        Sql.exec(c,s"""INSERT INTO ch_lineage_tags(lineage,tag,pieces) SELECT ?,tag,count(*) FROM (${GenerationRows.members(Kind.Piece,s"'$generation'::uuid")}) m
          JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi CROSS JOIN LATERAL jsonb_array_elements_text(ch.value->'tags') tag GROUP BY tag""",lineage)
    }
    generation
  } }
  private val emptyFilter=SearchFilter(None,None,None,None,Nil)
  private val vector=List(1.0,0.0,0.0)
  /** A down-script of chronicle/scripts on the fixture's database, as the operator runs it. */
  private def downScript(f: Fixture,script: String,variables: (String,String)*): CheckChild.Result = {
    val psql=java.nio.file.Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=f.config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->f.config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGDATABASE"->OwnedDatabase.name(f.config))
    CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1")++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",java.nio.file.Path.of("scripts",script).toString),sys.env,connection,CheckChild.limit)
  }
  /** What a run of down-028 changed although it had to refuse for the word lists: nothing, when it exits 3 with that
    * refusal as its last line, names the script to run first, and 028's tables and the lists are as they were. */
  private def wordListsRefusal(f: Fixture,variables: (String,String)*): Option[String] = {
    def rows(): String = f.db.transaction(c => Sql.one(c,"""SELECT concat_ws('|',(SELECT count(*) FROM ch_lineage_segments),(SELECT count(*) FROM ch_generations WHERE lineage IS NOT NULL),(SELECT count(*) FROM ch_search_words),
      (SELECT md5(coalesce(string_agg(concat_ws(':',id,generation,revision),',' ORDER BY id),'')) FROM ch_search_chunks))""")(_.getString(1)).get)
    val before=rows()
    val ran=downScript(f,"down-028-generation-lineage.sql",variables*)
    val refused=ran.exit==3 && ran.out.linesIterator.toList.lastOption.contains("DOWN028.result|refused-word-lists") && ran.err.contains("chronicle/scripts/down-036-search-words.sql")
    Option.when(!refused || rows()!=before)(s"exit ${ran.exit}\n${ran.out}\n${ran.err}\n$before\n${rows()}")
  }
  /** down-036 applied: the operator's step before down-028. */
  private def wordListsDown(f: Fixture): Unit = {
    val name=OwnedDatabase.name(f.config)
    val preflight=downScript(f,"down-036-search-words.sql").out.linesIterator.toList
    val plan=preflight.collectFirst { case line if line.startsWith("DOWN036.plan|") => line.stripPrefix("DOWN036.plan|") }.getOrElse(fail(preflight.mkString("\n")))
    val applied=downScript(f,"down-036-search-words.sql","mode"->"apply","apply_irreversible"->"yes","confirm_database"->name,"expect_plan"->plan)
    assertEquals((applied.exit,applied.out.linesIterator.toList.lastOption),(0,Some("DOWN036.result|applied")),applied.out+applied.err)
  }
  private def encode(result: Result): String = Wire.encode(Result.codecJson,result).noSpaces
  /** What the owner reads of each view: the session (`session`: its head and published revision move on), chunk pages
    * (three per page: pages cross segment ranges), passage pages and every passage's span pages. */
  private def content(f: Fixture,owner: String,views: List[(UUID,Option[ContentView])],session: Boolean=true): List[String] = views.flatMap { (id,view) =>
    val total=f.archive.pageChunks(owner,id,0,1,view).total
    val passages=f.archive.passages(owner,id,0,100,view)
    Option.when(session)(encode(Result.Session(f.archive.readSession(owner,id,view)))).toList++(0 until math.max(total,1) by 3).map(offset => encode(Result.Chunks(f.archive.pageChunks(owner,id,offset,3,view))))++
      (0 until math.max(passages.total.toInt,1) by 2).map(offset => encode(Result.Passages(f.archive.passages(owner,id,offset,2,view))))++
      passages.passages.flatMap(passage => (0 until passage.spanCount.toInt).map(offset => encode(Result.PassageSpans(f.archive.passageSpans(owner,id,passage.id,offset,1,view)))))
  }
  /** What the owner finds: searches in each mode and with generated-tag filters, facets, the tag catalog, Archive searches
    * with their witnesses. */
  private def found(f: Fixture,owner: String): List[String] = {
    val searches=for {
      text <- List("goal","alpha","omega","revised","interim","final","epsilon","secret","grape")
      mode <- List(SearchMode.Lexical,SearchMode.Semantic,SearchMode.Hybrid)
    } yield encode(Result.Search(f.search.search(owner,SearchQuery(text,mode,emptyFilter,10,0),Option.when(mode!=SearchMode.Lexical)(vector))))
    val filtered=List("t-final","t-omega","t-interim").map(tag => encode(Result.Search(f.search.search(owner,SearchQuery("goal",SearchMode.Lexical,emptyFilter.copy(tags=List(tag)),10,0),None))))
    val archive=List("mode:lexical grape","mode:semantic goal","goal","tag:t-final").map { expression =>
      val parsed=ArchiveExpression.parse(expression)
      val vectors=if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,vector))
      encode(Result.ArchiveSearch(f.index.sourceSearch(owner,ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true),parsed,vectors,ReadBudget.unrestricted)))
    }
    searches++filtered++archive++List(encode(Result.Facets(f.search.facets(owner,emptyFilter))),encode(Result.Facets(FacetsResult(Nil,Nil,f.search.tags(owner,TagSearchQuery("t-",emptyFilter,None,100,SessionScope.none))))))
  }
  private def hits(f: Fixture,text: String,mode: SearchMode,tags: List[String]=Nil): List[(UUID,ContentView,String)] =
    f.search.search("a",SearchQuery(text,mode,emptyFilter.copy(tags=tags),10,0),Option.when(mode!=SearchMode.Lexical)(vector)).hits.map(hit => (hit.session.id,hit.session.view,hit.chunks.head.summary))
  private def summaries(f: Fixture,session: UUID,view: Option[ContentView]): List[String] = f.archive.pageChunks("a",session,0,100,view).chunks.map(_.summary)
  private def published(f: Fixture,session: UUID): UUID = f.archive.session("a",session).view.generationId.get
  /** A generation as an earlier release left it: no lineage, no ordinals on its search rows. */
  private def classic(f: Fixture,session: UUID): Unit = f.db.transaction { c =>
    val generation=Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",session)(uuid(_,1)).get
    Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=?",generation)
    Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",generation)
    Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",generation)
    Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",generation)
    Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE generation=?",generation)
  }

  test("a lineage generation's readers answer as its flat copy: superseded and staged rows are invisible, earlier versions read as before, retirement deletes exactly the superseded ranges; roots' lineage rows; down-028 keeps a previous release from starting until it ran, restartable per source") { database { f =>
    val s1=root(f,"a")
    val r1=published(f,s1)
    // A root: the first version of its own lineage, four open segment rows, the tags of its pieces counted, ordinals on
    // its search rows.
    f.db.transaction { c =>
      assertEquals(Sql.one(c,"SELECT concat_ws('|',lineage=id,lineage_version,passage_format,(SELECT pieces FROM ch_generation_lineage WHERE generation=g.id)) FROM ch_generations g WHERE id=?",r1)(_.getString(1)),Some("t|0|ContextAwareProblems|6"))
      assertEquals(Sql.rows(c,"SELECT concat_ws('|',kind,since,until,lo,hi=9223372036854775807) FROM ch_lineage_segments WHERE lineage=? AND origin=? ORDER BY kind",r1,r1)(_.getString(1)),
        List("context|0|0|t","passage|0|0|t","piece|0|0|t","span|0|0|t"))
      assertEquals(Sql.rows(c,"SELECT tag||':'||pieces FROM ch_lineage_tags WHERE lineage=? ORDER BY tag",r1)(_.getString(1)),List("t-alpha:2","t-beta:2","t-omega:2"))
      assertEquals(Sql.one(c,"SELECT count(*) FILTER(WHERE sc.ordinal=ch.ordinal) FROM ch_search_chunks sc JOIN ch_chunks ch ON ch.id=sc.id WHERE ch.generation=?",r1)(_.getInt(1)),Some(6))
    }
    // The next root's switch retires the previous root's lineage: its tag rows go with its search rows.
    val s2=root(f,"a")
    val replaced=published(f,s2)
    val second=f.archive.ingest("a",request(7,Some(f.archive.headSnapshot("a",s2).source),1))
    val claim=f.archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(claim.sessionId,second.sessionId)
    assert(f.archive.publishProblems(claim,ProblemPublicationFixtures.build(claim,decide)))
    val r2=published(f,s2)
    f.db.transaction { c =>
      assertEquals(Sql.one(c,"SELECT concat_ws('|',(SELECT count(*) FROM ch_lineage_tags WHERE lineage=?),(SELECT count(*) FROM ch_lineage_tags WHERE lineage=?),(SELECT count(*) FROM ch_lineage_retirements),(SELECT count(*) FROM ch_search_chunks WHERE generation=?))",
        replaced,r2,replaced)(_.getString(1)),Some("0|3|0|0"))
    }
    val s3=root(f,"a")
    classic(f,s3)
    // s1 grows by two versions (published; the first one is then an earlier version, a pin) and a staged third; s2 by one.
    val rootPin=List(s1 -> Some(f.archive.session("a",s1).view))
    val rootContent=content(f,"a",rootPin,false)
    val g1=grow(f,s1,revise(f,"a",s1,8),"revised goal","t-revised",Some(("interim goal","t-interim",7)))
    val g1Pin=List(s1 -> Some(f.archive.session("a",s1).view))
    val g1Content=content(f,"a",g1Pin,false)
    val g2=grow(f,s1,revise(f,"a",s1,9),"final goal","t-final",Some(("epsilon goal","t-epsilon",8)))
    val job=f.db.transaction(c => Sql.one(c,"SELECT id FROM ch_jobs WHERE session_id=? ORDER BY revision DESC LIMIT 1",s1)(uuid(_,1))).get
    val g3=grow(f,s1,f.archive.session("a",s1).revision,"secret goal","t-secret",None,Some(job))
    val h1=grow(f,s2,revise(f,"a",s2,8),"revised goal","t-revised",Some(("interim goal","t-interim",7)))
    // s1 at version 2: alpha and beta of the root, its B as version 1 rewrote it (revised), version 1's new passage as
    // version 2 rewrote it (final), version 2's new one (epsilon); never the root's omega, version 1's interim nor the
    // staged secret, in content, search or generated tags.
    assertEquals(summaries(f,s1,None),List("alpha goal","alpha goal","beta goal","beta goal","revised goal","revised goal","final goal","epsilon goal"))
    assertEquals(f.archive.passages("a",s1,0,100,None).passages.map(_.summary),List("alpha goal","beta goal","revised goal","final goal","epsilon goal"))
    for(text <- List("omega","interim","secret")) {
      assertEquals(hits(f,text,SearchMode.Lexical).filter(_._1==s1),Nil,text)
      // Hybrid: every chunk is a semantic candidate here (one vector); none carries the token.
      assertEquals(hits(f,text,SearchMode.Hybrid).filter(hit => hit._1==s1 && hit._3.startsWith(text)),Nil,text)
    }
    assertEquals(hits(f,"final",SearchMode.Lexical),List((s1,ContentView(3,Some(g2)),"final goal")))
    assertEquals(hits(f,"apple",SearchMode.Lexical).filter(_._1==s1),List((s1,ContentView(3,Some(g2)),"alpha goal")))
    assertEquals(List("t-final","t-omega","t-interim","t-secret").map(tag => hits(f,"goal",SearchMode.Lexical,List(tag)).map(_._1).toSet),List(Set(s1),Set(s3),Set(s2),Set.empty[UUID]))
    assertEquals(intercept[DomainError](f.archive.pageChunks("a",s1,0,10,Some(ContentView(3,Some(g3))))).code,"not-found")
    // Earlier versions read as they did while they were published.
    assertEquals(content(f,"a",rootPin,false),rootContent)
    assertEquals(content(f,"a",g1Pin,false),g1Content)
    // Retirement deletes the search rows of the superseded ranges and nothing else.
    def searchRows: List[String] = f.db.transaction(c => Sql.rows(c,"SELECT ch.generation||':'||ch.ordinal FROM ch_search_chunks sc JOIN ch_chunks ch ON ch.id=sc.id WHERE sc.session_id=? ORDER BY 1",s1)(_.getString(1)))
    val before=searchRows
    f.db.transaction(PassageStorage.retiringRanges(_,None)).foreach(PassageStorage.retireRange(f.db,_,_))
    assertEquals(before.diff(searchRows).sorted,List(s"$r1:4",s"$r1:5",s"$g1:6").sorted)
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_search_retirements")(_.getInt(1))),Some(0))
    val views=List(s1,s2,s3).map(_ -> Option.empty[ContentView])
    val lineageContent=content(f,"a",views)
    val lineageFound=found(f,"a")
    val chunks=List(s1,s2).map(source => source -> f.archive.pageChunks("a",source,0,100,None).chunks).toMap
    // The previous release's start re-creates 011's check without the lineage label: it fails while lineage
    // generations exist, and succeeds once down-028 flattened them.
    def previousRelease(): Unit = f.db.transaction { c =>
      Sql.exec(c,"ALTER TABLE ch_generations DROP CONSTRAINT IF EXISTS ch_generations_passage_format_check")
      Sql.exec(c,"ALTER TABLE ch_generations ADD CONSTRAINT ch_generations_passage_format_check CHECK(passage_format IN ('LegacyAnnotations','ContiguousProblems','ContextAwareProblems'))")
    }
    assertEquals(intercept[StorageFailure](previousRelease()).state,Some("23514"))
    val name=f.config.jdbcUrl.drop(f.config.jdbcUrl.lastIndexOf('/')+1)
    def down(variables: (String,String)*): (Int,List[String]) = { val ran=downScript(f,"down-028-generation-lineage.sql",variables*); (ran.exit,ran.out.linesIterator.toList) }
    def plan(): Map[String,String] = {
      val (exit,lines)=down()
      assertEquals((exit,lines.lastOption),(0,Some("DOWN028.result|preflight-complete")),lines.mkString("\n"))
      lines.map(_.split('|')).collect { case Array(key,value) => key.stripPrefix("DOWN028.")->value }.toMap
    }
    def apply(token: String): (Int,List[String]) = down("mode"->"apply","apply_irreversible"->"yes","confirm_database"->name,"expect_plan"->token)
    // The index over the search rows of the configured dimensions, which down-028 drops and gives back where the
    // database has it: a start under a `piece` space makes it, one under a `text` space asks for none (SV.R21), so
    // there the database has it only if an earlier store of those dimensions left it.
    val pieceIndex=StoredVector.Piece.index(f.config.embedding.dimensions)
    val indexed=f.db.transaction(c => Sql.one(c,"SELECT to_regclass(?) IS NOT NULL",pieceIndex)(_.getBoolean(1))).get
    form match { case SpaceForm.Piece => assert(indexed,pieceIndex); case SpaceForm.Text => () }
    try {
      // The word lists repeat the generation and the revision that down-028 relabels: it refuses until down-036 has run.
      assertEquals(wordListsRefusal(f,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->name,"expect_plan"->"stale"),None)
      wordListsDown(f)
      val first=plan()
      assertEquals(List("sources","lineage.published","lineage.staged","lineage.unpublished","retired.generations","relabeled.chunks","relabeled.passages").map(first),List("2","2","1","1","3","10","5"))
      assertEquals(apply("stale")._1,3)
      // Stopped in its second source (sources go in id order): the first one's flattening is committed, the second's not.
      val (flattened,stopped)=if(s1.toString<s2.toString) (s1,s2) else (s2,s1)
      f.db.transaction { c =>
        Sql.exec(c,s"CREATE FUNCTION ch_test_stop() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN IF NEW.session_id='$stopped' THEN RAISE EXCEPTION 'stopped'; END IF; RETURN NEW; END $$$$")
        Sql.exec(c,"CREATE TRIGGER ch_test_stop BEFORE UPDATE ON ch_generations FOR EACH ROW EXECUTE FUNCTION ch_test_stop()")
      }
      try assertEquals(apply(first("plan"))._1,3) finally f.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_stop() CASCADE"))
      f.db.transaction { c =>
        def lineageGenerations(source: UUID): Int = Sql.one(c,"SELECT count(*) FROM ch_generations WHERE session_id=? AND passage_format=?",source,GenerationRows.lineageFormat)(_.getInt(1)).get
        assertEquals((lineageGenerations(flattened),lineageGenerations(stopped)>0),(0,true))
      }
      val resumed=plan()
      assertEquals(List("sources","resumed").map(resumed),List("1","t"))
      val (exit,applied)=apply(resumed("plan"))
      assertEquals((exit,applied.lastOption),(0,Some("DOWN028.result|applied")),applied.mkString("\n"))
      assertEquals(down()._2.lastOption,Some("DOWN028.result|absent"))
      previousRelease()
      // The previous release's reads (generation=?, s.published=ch.generation): each published generation's own rows are
      // its whole content; every other generation of its lineage is retired, without rows; the staged one is gone.
      f.db.transaction { c =>
        List(s1,s2).foreach { source =>
          val generation=Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",source)(uuid(_,1)).get
          assertEquals(Sql.rows(c,"SELECT value FROM ch_chunks WHERE generation=? ORDER BY ordinal",generation)(r => Wire.decode(Chunk.codecJson,Sql.json(r,"value"))),chunks(source))
          assertEquals(Sql.one(c,"SELECT count(*) FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_search_chunks ch ON ch.generation=s.published AND ch.revision=g.revision WHERE s.id=?",source)(_.getInt(1)),Some(chunks(source).size))
          assertEquals(Sql.one(c,"SELECT count(*) FROM ch_problem_passages p WHERE generation=? AND span_count=(SELECT count(*) FROM ch_problem_spans s WHERE s.generation=p.generation AND s.passage_id=p.id)",generation)(_.getLong(1)),
            Sql.one(c,"SELECT passage_count FROM ch_generations WHERE id=?",generation)(_.getLong(1)))
        }
        assertEquals(Sql.rows(c,"SELECT id FROM ch_generations WHERE retired")(uuid(_,1)).toSet,Set(r1,g1,r2))
        assertEquals(Sql.one(c,"SELECT count(*) FROM ch_chunks WHERE generation IN(SELECT id FROM ch_generations WHERE retired)")(_.getInt(1)),Some(0))
        assertEquals(Sql.one(c,"SELECT count(*) FROM ch_generations WHERE id=?",g3)(_.getInt(1)),Some(0))
        // 028's objects are gone, the foreign keys and the vector index are back.
        assertEquals(Sql.one(c,"""SELECT concat_ws('|',to_regclass('ch_lineage_segments') IS NULL,to_regclass('ch_down028_vector_indexes') IS NULL,
          (SELECT count(*) FROM information_schema.columns WHERE table_name IN('ch_generations','ch_search_chunks') AND column_name IN('lineage','lineage_version','ordinal')),
          (SELECT count(*) FROM pg_constraint WHERE contype='f' AND conrelid IN('ch_problem_spans'::regclass,'ch_problem_pieces'::regclass)),
          to_regclass(?) IS NOT NULL)""",pieceIndex)(_.getString(1)),Some(s"t|t|0|3|${if(indexed) "t" else "f"}"))
      }
    } finally f.db.initialize()
    assertEquals(intercept[DomainError](f.archive.pageChunks("a",s1,0,10,Some(ContentView(2,Some(g1))))).code,"indexed-view-retired")
    // The flat copy: down-028's flattening read by this release, with the ordinals of its search rows restored (down-028
    // drops the column with 028).
    f.db.transaction(c => Sql.exec(c,"UPDATE ch_search_chunks sc SET ordinal=ch.ordinal FROM ch_chunks ch WHERE ch.id=sc.id AND sc.session_id<>?",s3))
    assertEquals(content(f,"a",views),lineageContent)
    assertEquals(found(f,"a"),lineageFound)
  }}

  test("specified: down-028 refuses while the word lists exist") { database { f =>
    val s1=root(f,"a")
    grow(f,s1,revise(f,"a",s1,8),"revised goal","t-revised",Some(("interim goal","t-interim",7)))
    // In every mode, before the plan: a preflight that printed a plan would invite the apply.
    assertEquals(List[List[(String,String)]](Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(f.config),"expect_plan"->"stale")).map(variables => wordListsRefusal(f,variables*)),List(None,None,None))
    try {
      // Once the lists are gone it goes on: the preflight prints its plan.
      wordListsDown(f)
      val preflight=downScript(f,"down-028-generation-lineage.sql")
      assertEquals((preflight.exit,preflight.out.linesIterator.toList.lastOption),(0,Some("DOWN028.result|preflight-complete")),preflight.out+preflight.err)
    } finally f.db.initialize()
  }}

  test("the semantic legs' per-tuple membership probe is correlated on lineage and origin with a freshly analyzed near-empty segment table, and an index probe on both once it holds 10,000 rows, analyzed or not") { database { f =>
    val s1=root(f,"a")
    grow(f,s1,revise(f,"a",s1,8),"revised goal","t-revised",Some(("interim goal","t-interim",7)))
    /** The scans of ch_lineage_segments in the plans of a hybrid search and a semantic Archive search: node type and
      * condition (the index condition, else the filter). */
    def probes(): List[(String,String)] = {
      val q=SearchQuery("goal",SearchMode.Hybrid,emptyFilter,10,0)
      val search=f.search.pageStatement(f.search.statement("a",q,Some(vector),f.stored),q)
      val parsed=ArchiveExpression.parse("mode:semantic goal")
      val archive=f.index.statement("a",ArchiveQuery("mode:semantic goal",ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true),parsed,parsed.textOperands.map(ArchiveVector(_,vector)),None,f.stored)
      List(search.sql -> search.args,archive.text -> archive.args).flatMap { (sql,args) =>
        val plan=f.db.transaction(c => Sql.one(c,"EXPLAIN (FORMAT JSON) "+sql,args*)(_.getString(1))).get
        def nodes(node: io.circe.Json): List[io.circe.Json] = node :: node.hcursor.downField("Plans").values.toList.flatten.flatMap(nodes)
        val scans=nodes(Wire.parse(plan).asArray.get.head.hcursor.downField("Plan").focus.get).filter(_.hcursor.get[String]("Relation Name").toOption.contains("ch_lineage_segments"))
        assert(scans.nonEmpty,plan)
        scans.map { node =>
          val c=node.hcursor
          (c.get[String]("Node Type").getOrElse(""),c.get[String]("Index Cond").orElse(c.get[String]("Filter")).getOrElse(""))
        }
      }
    }
    /** Per tuple: the published generation's lineage and the row's origin (E7's hashed form probes by origin alone).
      * The row is a search row `ch`, or in the word leg of the retrieval of pieces a list row `w` or a row `r` of
      * the read through both indexes, which carries its session's lineage. */
    def correlated(scans: List[(String,String)],index: Boolean): Unit = scans.foreach { (node,condition) =>
      assert(raw".*\(lineage = [pcr](_[0-9]+)?\.lineage\).*".r.matches(condition) && raw".*\(origin = (ch|w|r)(_[0-9]+)?\.generation\).*".r.matches(condition) && (!index || node.startsWith("Index")),scans.mkString("\n"))
    }
    // E7's statistics: many generations analyzed, a near-empty segment table freshly analyzed.
    f.db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,retired) SELECT gen_random_uuid(),?,1,?,'ContextAwareProblems',0,true FROM generate_series(1,6000)",s1,f.config.profile)
      Sql.exec(c,"ANALYZE ch_generations")
      Sql.exec(c,"ANALYZE ch_lineage_segments")
    }
    correlated(probes(),false)
    f.db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi) SELECT g.id,g.id,'piece',v,v+1,0,v*10,0,v*10+10 FROM (SELECT id FROM ch_generations WHERE session_id=? AND retired ORDER BY id LIMIT 100) g CROSS JOIN generate_series(0,99) v",s1)
    }
    correlated(probes(),true)
    f.db.transaction(c => Sql.exec(c,"ANALYZE ch_lineage_segments"))
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT reltuples>=10000 FROM pg_class WHERE oid='ch_lineage_segments'::regclass")(_.getBoolean(1))),Some(true))
    correlated(probes(),true)
  }}

  /** Rows reader `a` must not find, each holding `hiddenWord` and a vector nearer `hiddenVector` than any visible row: of `s1` (a lineage at version 2) the superseded pieces of its root and version 1 (outside version 2's piece
    * segments) and a staged version 3's pieces; of `s2`, re-published as a new root, the replaced root's pieces, marked
    * retired and not yet purged; every row of `private` (owner `c`, grown once), `pieces` more of its own pieces among
    * them (400 unless a case gives another). `s2`'s published root holds 200 more pieces. `otherOrigin`: the index's
    * rows of a generation other than their source's published one.
    *
    * Whether a first index pass meets a visible row depends on `pieces`. Whatever its scan budget, a pass through the
    * vector index reads the index's first batch whole: `hnsw.ef_search` elements, 1,000 (`PostgresCandidatePolicy.efSearch`
    * says how). With 400 extra pieces the fixture has 633 search rows, 419 of them hidden: that batch is the whole
    * index, a first pass returns each of the 214 visible rows, and no second pass runs. A case that is to reach a
    * second pass asks for twice the constant, so that its number follows the constant: 2,019 hidden rows of 2,233
    * at 1,000.
    *
    * Of the form `text` a pass walks the space's own index, whose elements are the entries of the space's vector
    * table, each an owner's text, and it tests the pieces of each entry. The hidden entries are those all of whose
    * pieces are hidden: 407 of 615 entries with 400 extra pieces, 2,007 of 2,215 with 2,000 (the other 208 have a
    * visible piece; the staged, retired and superseded pieces have the text, and so the entry, of a visible one).
    * The same holds of them: with 400 the first batch is the whole index, and with twice the constant a first pass
    * under a scan budget of one tuple ends among the hidden entries (the visibility case has the numbers).
    *
    * After the vector index is rebuilt the fixture asserts that a scan which tests no row returns every search row
    * (of the form `text`: every entry of the space's vector table). */
  private final case class Hidden(s1: UUID,s2: UUID,secret: UUID,invisible: Set[UUID],otherOrigin: Long,visibleOwn: Long)
  private val hiddenWord="hiddenword"
  private val hiddenVector=List(0.0,0.0,1.0)
  private def hidden(f: Fixture,pieces: Int=400): Hidden = {
    f.db.transaction(c => Sql.exec(c,"TRUNCATE ch_groups CASCADE"))
    val s1=root(f,"a")
    val s2=root(f,"a")
    val replaced=published(f,s2)
    f.archive.ingest("a",request(7,Some(f.archive.headSnapshot("a",s2).source),1))
    val claim=f.archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(claim.sessionId,s2)
    assert(f.archive.publishProblems(claim,ProblemsPublication.rows(ProblemPublicationFixtures.build(claim,decide))))
    val secret=root(f,"c")
    grow(f,s1,revise(f,"a",s1,8),"revised goal","t-revised",Some(("interim goal","t-interim",7)))
    val g2=grow(f,s1,revise(f,"a",s1,9),"final goal","t-final",Some(("epsilon goal","t-epsilon",8)))
    val job=f.db.transaction(c => Sql.one(c,"SELECT id FROM ch_jobs WHERE session_id=? ORDER BY revision DESC LIMIT 1",s1)(uuid(_,1))).get
    val staged=grow(f,s1,f.archive.session("a",s1).revision,"secret goal","t-secret",None,Some(job))
    grow(f,secret,revise(f,"c",secret,8),"revised goal","t-revised",Some(("interim goal","t-interim",7)))
    val stored=f.stored.get
    f.db.transaction { c =>
      Sql.exec(c,"UPDATE ch_generations SET retired=true WHERE id=?",replaced)
      List((published(f,s2),200),(f.archive.session("c",secret).view.generationId.get,pieces)).foreach { (generation,count) =>
        stored match {
          case StoredVector.Piece =>
            Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) SELECT x.id,?,model.value||jsonb_build_object('id',x.id),model.document,model.embedding,1000+x.i
              FROM (SELECT i,gen_random_uuid() AS id FROM generate_series(1,?) i) x,(SELECT value,document,embedding FROM ch_chunks WHERE generation=? ORDER BY ordinal LIMIT 1) model""",generation,count,generation)
          // Of the form `text` a copy has a text of its own: copies of one text would be one entry of the space's
          // index, and the hidden ones are to be more entries than a first pass meets. The model's vector is read
          // where the form keeps it. A copy is a piece as the product writes one (Fragments.split): its one span has
          // the length of its own text, so that a search which shows it as a word's place passes the place's check.
          case text: StoredVector.Text =>
            Sql.exec(c,s"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) SELECT x.id,?,model.value||jsonb_build_object('id',x.id,'text',(model.value->>'text')||' copy '||x.i,
                'spans',jsonb_build_array(jsonb_set(model.value#>'{spans,0}','{end}',to_jsonb((model.value#>>'{spans,0,start}')::integer+octet_length((model.value->>'text')||' copy '||x.i))))),model.document,model.embedding,1000+x.i
              FROM (SELECT i,gen_random_uuid() AS id FROM generate_series(1,?) i) x,(SELECT ch.value,ch.document,${PostgresAdapter.vectorText(text,"ch")}::vector AS embedding FROM ch_chunks ch WHERE ch.generation=? ORDER BY ch.ordinal LIMIT 1) model""",generation,count,generation)
        }
        Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=? AND ch.ordinal>=1000",generation)
      }
      PostgresAdapter.settled(c,f.config)
    }
    val (invisible,otherOrigin,visibleOwn)=f.db.transaction { c =>
      val superseded=s"sc.session_id=? AND sc.generation NOT IN(?,?) AND NOT EXISTS(SELECT 1 FROM (${GenerationRows.members(Kind.Piece)}) m WHERE m.origin=sc.generation AND sc.ordinal>=m.lo AND sc.ordinal<m.hi)"
      val rows=Sql.rows(c,s"SELECT sc.id,sc.generation=? AS staged,sc.generation=? AS retired,s.owner='c' AS private,$superseded AS superseded FROM ch_search_chunks sc JOIN ch_sources s ON s.id=sc.session_id",staged,replaced,s1,g2,staged,g2)(r =>
        (uuid(r,1),List(2,3,4,5).filter(r.getBoolean(_)).map(List("","","staged","retired","private","superseded")(_))))
      // By construction: the root's omega pieces and version 1's interim piece are outside version 2's segments; each
      // hidden row is hidden for one reason.
      val reasons=rows.flatMap(_._2).groupBy(identity).view.mapValues(_.size).toMap
      assertEquals(reasons-"private",Map("staged"->1,"retired"->6,"superseded"->3))
      assert(reasons("private")>pieces && rows.forall(_._2.size<=1),reasons.toString)
      val invisible=rows.filter(_._2.nonEmpty).map(_._1).toSet
      // Vectors on a cone around the query, every hidden row nearer than every visible one for any number of them: the
      // visible ones at 0.3-0.52 rad; the hidden ones 0.0002 rad apart from 0.002 on while that keeps them within
      // 0.252 rad (up to 1,250 rows: the default's 419 lie within 0.09 rad), and a larger number spread over that cap
      // with an equal area a row. Not 2,019 rows on the line at a smaller step: the rows nearest the query then lie
      // close together, and a scan of the rebuilt index that tests no row did not return two or three of them (the
      // first, fifth and seventh of the heap, in 30 of 30 builds; with the equal areas every row, in 30 of 30). The
      // rows are re-inserted hidden first and the vector index is rebuilt in that order: an HNSW graph built over
      // interleaved groups can leave one group unreachable from the other, which no visibility rule explains.
      Sql.exec(c,s"""CREATE TEMP TABLE marked ON COMMIT DROP AS SELECT sc.id,sc.generation,sc.session_id,sc.revision,sc.profile,sc.ordinal,h.hidden,h.k,
        CASE WHEN h.hidden THEN sc.document||to_tsvector('english','$hiddenWord') ELSE sc.document END AS document,ARRAY[sin(h.theta)*cos(h.k*2.399),sin(h.theta)*sin(h.k*2.399),cos(h.theta)]::vector AS embedding
        FROM ch_search_chunks sc JOIN (SELECT id,hidden,k,CASE WHEN hidden AND 0.0002*n<=0.25 THEN 0.002+0.0002*k WHEN hidden THEN 0.002+0.25*sqrt(k::float8/n) ELSE 0.3+0.001*k END AS theta FROM (SELECT id,hidden,row_number() OVER(PARTITION BY hidden ORDER BY id) AS k,count(*) OVER(PARTITION BY hidden) AS n
        FROM (SELECT sc.id,(sc.generation=? OR sc.generation=? OR s.owner='c' OR $superseded) AS hidden FROM ch_search_chunks sc JOIN ch_sources s ON s.id=sc.session_id) x) y) h ON h.id=sc.id""",
        staged,replaced,s1,g2,staged,g2)
      // The search rows go with their lists, and the heap is left empty: no row of before lies among the rows below.
      Sql.exec(c,"TRUNCATE ch_search_chunks,ch_search_words")
      // The hidden rows' chunks hold the word in their summary before their search rows are inserted again: the lists are made from the
      // chunks. Not in their text, which stays the bytes of its one span, as a publication stores a piece.
      Sql.exec(c,s"UPDATE ch_chunks ch SET value=jsonb_set(ch.value,'{summary}',to_jsonb((ch.value->>'summary')||' $hiddenWord')) FROM marked WHERE marked.id=ch.id AND marked.hidden")
      stored match {
        case StoredVector.Piece =>
          Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT id,generation,session_id,revision,profile,document,embedding,ordinal FROM marked ORDER BY hidden DESC,k")
        // Of the form `text` a search row holds no vector, and a vector is of an owner's text: a superseded or staged
        // piece has the text, and so the vector, of the visible piece that took its place. The cone is of the
        // entries, by the rule of the rows above: those all of whose pieces are hidden lie 0.0002 rad apart from
        // 0.002 on while that keeps them within 0.252 rad, and a larger number is spread over that cap with an equal
        // area an entry, as the hidden rows of a `piece` space are; every entry with a visible piece lies beyond
        // 0.3 rad. The space's vectors are written again in that order, with the references as they were; the keys
        // that the removal of the references queued for erasure are all referred again, and go. Each is of unit
        // length as it is computed, so that the cast alone gives what the store's conversion stores of it (the
        // specification's section 17, A14), or a value that differs from it in a last place.
        case text: StoredVector.Text =>
          Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT id,generation,session_id,revision,profile,document,NULL,ordinal FROM marked ORDER BY hidden DESC,k")
          Sql.exec(c,s"""CREATE TEMP TABLE entries ON COMMIT DROP AS SELECT owner,text_key,hidden,row_number() OVER(PARTITION BY hidden ORDER BY owner,text_key) AS k,count(*) OVER(PARTITION BY hidden) AS n
            FROM (SELECT r.owner,r.text_key,bool_and(coalesce(m.hidden,true)) AS hidden FROM ${text.pieces} r LEFT JOIN marked m ON m.id=r.chunk GROUP BY r.owner,r.text_key) e""")
          Sql.exec(c,s"CREATE TEMP TABLE referred ON COMMIT DROP AS SELECT chunk,owner,text_key FROM ${text.pieces}")
          Sql.exec(c,s"DELETE FROM ${text.pieces}")
          Sql.exec(c,s"DELETE FROM ${text.vectors}")
          Sql.exec(c,s"""INSERT INTO ${text.vectors}(owner,text_key,embedding) SELECT owner,text_key,ARRAY[sin(theta)*cos(k*2.399),sin(theta)*sin(k*2.399),cos(theta)]::${text.parameter}
            FROM (SELECT owner,text_key,hidden,k,CASE WHEN hidden AND 0.0002*n<=0.25 THEN 0.002+0.0002*k WHEN hidden THEN 0.002+0.25*sqrt(k::float8/n) ELSE 0.3+0.001*k END AS theta FROM entries) placed ORDER BY hidden DESC,k""")
          Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) SELECT chunk,owner,text_key FROM referred")
          Sql.exec(c,"DELETE FROM ch_text_erasures WHERE space=?",text.space)
      }
      assertEquals(Sql.rows(c,s"SELECT id FROM ch_search_words WHERE words @@ to_tsquery('english','$hiddenWord')")(uuid(_,1)).toSet,invisible)
      // The hidden rows lie before the visible ones in the heap, which the index is rebuilt over (below): the table is
      // written again in the order of the rows' distance from the query, and every hidden row is nearer than every
      // visible one. The order of the INSERT does not give that, on an empty heap either: a row that does not fit the
      // page being filled goes to an earlier page with room for it, and since the product writes no `document`
      // (word-search specification R24) its rows, most of the visible ones, are shorter than the rows this fixture
      // gives one. Visible rows then lay among the hidden ones, and the index built over that order left visible rows
      // out of reach of any scan.
      stored match {
        case StoredVector.Piece =>
          Sql.exec(c,s"CREATE INDEX ch_test_nearest ON ch_search_chunks((embedding <=> '${hiddenVector.mkString("[",",","]")}'::vector))")
          Sql.exec(c,"CLUSTER ch_search_chunks USING ch_test_nearest")
          Sql.exec(c,"DROP INDEX ch_test_nearest")
          assertEquals(Sql.one(c,"SELECT (SELECT max(sc.ctid) FROM ch_search_chunks sc JOIN marked m ON m.id=sc.id WHERE m.hidden)<(SELECT min(sc.ctid) FROM ch_search_chunks sc JOIN marked m ON m.id=sc.id WHERE NOT m.hidden)")(_.getBoolean(1)),
            Some(true),"the hidden rows lie before the visible ones")
        // Of the form `text` the index that is rebuilt (below) is over the space's vector table, and a search row
        // holds no vector to order the search rows by. The same is asserted of that table: its rows, which are of
        // one length and were inserted above in the order of their distance from the query into pages that hold
        // only the rows deleted before them, lie in that order, the entries all of whose pieces are hidden first.
        case text: StoredVector.Text =>
          assertEquals(Sql.one(c,s"""SELECT (SELECT max(v.ctid) FROM ${text.vectors} v JOIN entries e ON e.owner=v.owner AND e.text_key=v.text_key WHERE e.hidden)
            <(SELECT min(v.ctid) FROM ${text.vectors} v JOIN entries e ON e.owner=v.owner AND e.text_key=v.text_key WHERE NOT e.hidden)""")(_.getBoolean(1)),
            Some(true),"the entries all of whose pieces are hidden lie before the others")
      }
      (invisible,Sql.one(c,"SELECT count(*) FROM ch_search_chunks sc JOIN ch_sources s ON s.id=sc.session_id WHERE sc.generation<>s.published")(_.getLong(1)).get,
        Sql.one(c,"SELECT count(*) FROM ch_search_chunks sc JOIN ch_sources s ON s.id=sc.session_id WHERE sc.generation=s.published AND s.owner='a'")(_.getLong(1)).get)
    }
    val vectorIndex=stored match { case StoredVector.Piece => StoredVector.Piece.index(f.config.embedding.dimensions); case text: StoredVector.Text => text.index }
    f.db.transaction { c => Sql.exec(c,s"REINDEX INDEX $vectorIndex"); Sql.exec(c,"ANALYZE") }
    // The rebuilt index gives every search row to a scan that tests none, in the product's order and under a scan
    // budget beyond the table. A search of a case that then lacks rows (it is refused as incomplete, or runs a second
    // pass where one was to do) lacks them for its own tests of the rows, not for the index: without this, an index
    // that keeps rows from every scan, as a graph built over another order of the heap did (above), reads as a
    // fault of visibility.
    //
    // The check is a precondition of this spread of the vectors at these sizes, not a property of the index.
    // Measured 2026-12-07 by rebuilding the index: the scan returned every row with 400 and with 2,000 extra pieces
    // in every build (2,000: 30 builds in the unit and 72 in its review), at every size the review tried up to 3,000
    // and with 4,000 in 30 builds of 30; with 6,000 it did not, in 2 builds of 2 (6,213 of 6,233 rows returned). A
    // case that asks for more pieces, as the visibility case does when `PostgresCandidatePolicy.efSearch` is raised, may
    // fail here for that reason, before any search of it runs.
    //
    // Of the form `text` the rebuilt index is the space's, over its vector table, and what a scan of it returns are
    // that table's entries, each an owner's text: the same is asserted of them, every entry to a scan that tests
    // none, in the order of that form's leg (`StoredVector.Text.nearest`) and with the query's vector as that form
    // converts it.
    f.db.transaction { c =>
      val dimensions=SearchPolicy.dimensions(f.config)
      val (index,scan,nearest,indexed,what)=stored match {
        case StoredVector.Piece =>
          (s"ch_search_hnsw_d$dimensions",s"SELECT sc.id FROM ch_search_chunks sc WHERE vector_dims(sc.embedding)=$dimensions ORDER BY ${CandidateSql.annDistance(dimensions,"sc.embedding")} LIMIT 1000000",
            SearchPolicy.vector(hiddenVector,f.config),"ch_search_chunks","search row")
        case text: StoredVector.Text =>
          (text.index,s"SELECT v.text_key FROM ${text.vectors} v ORDER BY ${text.distance("v.embedding")} LIMIT 1000000",PostgresSearch.queryVector(text,hiddenVector,f.config),text.vectors,"entry of the space's vector table")
      }
      SearchPolicy.configure(c)
      List("enable_seqscan = off","hnsw.max_scan_tuples = 1000000","hnsw.scan_mem_multiplier = 64").foreach(setting => Sql.exec(c,s"SET LOCAL $setting"))
      val plan=Sql.rows(c,s"EXPLAIN $scan",nearest)(_.getString(1)).mkString("\n")
      assert(plan.contains(s"Index Scan using $index"),plan)
      assertEquals(Sql.one(c,s"SELECT count(*) FROM ($scan) reached",nearest)(_.getLong(1)),Sql.one(c,s"SELECT count(*) FROM $indexed")(_.getLong(1)),s"a scan of $index that tests no row, under a budget beyond the table, does not return every $what: what a search lacks on this index is no fault of a visibility rule")
    }
    Hidden(s1,s2,secret,invisible,otherOrigin,visibleOwn)
  }

  /** `f`'s database on a second pool that keeps the text of every statement sent on it ([[RecordedStatements]]), with
    * an archive of its own: for a case that proves which executions a search made. */
  private def recording(f: Fixture)(run: (Fixture,RecordedStatements) => Unit): Unit = {
    val statements=new RecordedStatements()
    val db=Database.withFactory(f.config,IndexProfileCatalog.current(f.config),statements)
    val archive=new PostgresArchive(db,f.config)
    try run(Fixture(f.config,db,archive,new PostgresSearch(db,archive,f.config),new PostgresArchiveIndex(db,archive,f.config)),statements) finally db.close()
  }

  test("visibility: no search path finds a staged, retired, superseded or unreadable row, through the index, its wider second pass or the exact one; Archive search's semantic and literal matches neither") { database { f => recording(f) { (r,statements) =>
    val h=hidden(f,2*PostgresCandidatePolicy.efSearch)
    def chunks(result: SearchResult): Set[UUID] = result.hits.flatMap(_.chunks.map(_.id)).toSet
    assertEquals(f.search.search("a",SearchQuery(hiddenWord,SearchMode.Lexical,emptyFilter,10,0),None).hits,Nil)
    assertEquals(f.search.search("a",SearchQuery(hiddenWord,SearchMode.Lexical,emptyFilter.copy(tags=List("t-secret")),10,0),None).hits,Nil)
    assertEquals(f.search.search("c",SearchQuery(hiddenWord,SearchMode.Lexical,emptyFilter,10,0),None).hits.map(_.session.id),List(h.secret))
    // The empty lexical query lists the sessions with a published piece the reader may read, each by such a piece,
    // without a scope and under one.
    val browse=SearchQuery("",SearchMode.Lexical,emptyFilter,10,0)
    val listed=List[(String,SessionScope,Set[UUID])](("a",SessionScope.none,Set(h.s1,h.s2)),("a",SessionScope(List(h.s1,h.secret),Nil),Set(h.s1)),("a",SessionScope(List(h.secret),Nil),Set.empty),
      ("c",SessionScope.none,Set(h.secret)),("c",SessionScope(List(h.s1,h.secret),Nil),Set(h.secret)))
    listed.foreach { (reader,scope,sessions) =>
      val result=f.search.search(reader,browse,scope,None,ReadBudget.unrestricted)
      assertEquals((result.hits.map(_.session.id).toSet,result.total),(sessions,sessions.size),s"$reader $scope")
      if(reader=="a") assertEquals(chunks(result).intersect(h.invisible),Set.empty[UUID],s"$reader $scope")
    }
    // A first pass with a scan budget of one tuple does not end with its first row. Measured on this fixture
    // (2026-12-07: the search's index pass, semantic and hybrid, over 12 rebuilt graphs, and every first and control
    // execution of the case over 2 more in the unit's review): the index gave the pass 1,358 rows, the pass tested
    // and rejected each, and it returned no visible row. That is what was measured, not a number the extension
    // documents; it is more than the first batch of `hnsw.ef_search` elements (1,000, `PostgresCandidatePolicy.efSearch`),
    // which the scan reads whole before the budget is asked. The fixture has twice the constant of hidden rows nearer
    // the query than every visible one (2,019 at 1,000), and follows it: the margin is then about 660 hidden rows.
    // Of the form `text` the index gives a pass entries of the space's vector table, and the pass tests each entry's
    // pieces. Measured on this fixture in that form (2026-12-07, the same pass of Semantic and of Hybrid over 12
    // rebuilt graphs): the index gave the pass 1,377 to 1,381 of the 2,007 entries all of whose pieces are hidden,
    // no piece of any of them passed the pass's tests, and the pass returned no row: a margin of about 630 hidden
    // entries. The same measurement in the form `piece` gave 1,358 rows in each of the 12 graphs.
    // The leg comes back short (the control below holds that), and the second pass is exact (visible set within
    // the exact limit) or the wider index scan (exact limit 0). Under production's budget ("index") the first pass
    // goes on to the visible rows and is whole.
    val passes=List("index"->SemanticLegBudget.production,"exact"->SemanticLegBudget(1,10000,10000,64,5000,SemanticLegBudget.gatePieces,10000,10000),"wider"->SemanticLegBudget(1,0,10000,64,5000,SemanticLegBudget.gatePieces,0,0))
    // That each label's pass runs is proved twice. By a control: under a budget without an exact ranking and with a
    // second scan no wider than the first, the search is refused as incomplete, so the first pass through the index
    // is short on this fixture, and so is the control's second execution, the index pass again under that budget (a
    // fault of the second index execution that does not depend on the budget's size shows there too). And by what
    // each search sent (`r`'s pool keeps it): the executions of its page statement, each as the index pass or the
    // exact one, and the scan budgets set before and between them.
    val control=SemanticLegBudget(1,0,1,64,5000,SemanticLegBudget.gatePieces,0,0)
    def scanBudget(tuples: Int): String = s"SET LOCAL hnsw.max_scan_tuples = $tuples"
    /** What the search of a label sends under its budget: the policy's scan budget and the first pass's, the index
      * pass, and then nothing more ("index"), the exact pass ("exact"), or the second pass's scan budget and the
      * index pass again ("wider"). */
    def executions(pass: String,budget: SemanticLegBudget): List[String] = List(scanBudget(PostgresCandidatePolicy.maxScanTuples),scanBudget(budget.firstScanTuples),"index pass")++
      (pass match { case "index" => Nil; case "exact" => List("exact pass"); case "wider" => List(scanBudget(budget.secondScanTuples),"index pass") })
    /** `read`'s answer, and of what it sent, in order, every scan budget and every page statement as `page` names
      * it, each with its text. A refusal fails the case under `label`. */
    def traced[A](label: String,page: String => Option[String])(read: => A): (A,List[(String,String)]) = {
      statements.taken()
      val answer=try read catch { case refused: DomainError => fail(s"$label: refused, ${refused.code}: ${refused.detail}",refused) }
      (answer,statements.taken().flatMap(text => (if(text.startsWith("SET LOCAL hnsw.max_scan_tuples")) Some(text) else page(text)).map(_ -> text)))
    }
    /** The control: `read` is refused as incomplete. */
    def incomplete(label: String)(read: => Any): Unit = {
      val outcome=try { read; "answered" } catch { case refused: DomainError => s"${refused.code}: ${refused.detail}" }
      assertEquals(outcome,s"unavailable: ${SemanticLeg.incompleteDetail}",s"$label: without an exact ranking and with a second scan no wider than the first, the search must be refused as incomplete. Where it answers, its first pass through the index was not short on this fixture, or its second execution (the index pass again, under a scan budget no larger) answered where it had to be short")
    }
    def query(mode: SearchMode): SearchQuery = SearchQuery(hiddenWord,mode,emptyFilter,10,0)
    /** A search of `a` and its executions. The page statements are known by their texts, which do not hold a scope's
      * sessions (they are bound): any scope gives the texts of a search under one. */
    def searched(label: String,budget: SemanticLegBudget,mode: SearchMode,scope: SessionScope=SessionScope.none): (SearchResult,List[String]) = {
      val search=new PostgresSearch(r.db,r.archive,r.config,budget)
      val pages=List(LegPass.Index -> "index pass",LegPass.Exact -> "exact pass").map((pass,name) => search.pageStatement(search.statement("a",query(mode),Some(hiddenVector),f.stored,pass,Option.when(!scope.isEmpty)("{}")),query(mode)).sql -> name).toMap
      val (result,sent)=traced(label,text => Option.when(text.contains("result_sessions"))(pages.getOrElse(text,text)))(search.search("a",query(mode),scope,Some(hiddenVector),ReadBudget.unrestricted))
      (result,sent.map(_._1))
    }
    for(mode <- List(SearchMode.Semantic,SearchMode.Hybrid)) incomplete(s"control $mode")(new PostgresSearch(r.db,r.archive,r.config,control).search("a",query(mode),Some(hiddenVector)))
    for((pass,budget) <- passes; mode <- List(SearchMode.Semantic,SearchMode.Hybrid)) {
      val (result,sent)=searched(s"$pass $mode",budget,mode)
      assertEquals(sent,executions(pass,budget),s"$pass $mode")
      assertEquals(chunks(result).intersect(h.invisible),Set.empty[UUID],s"$pass $mode")
      assertEquals(result.hits.map(_.session.id).toSet,Set(h.s1,h.s2),s"$pass $mode")
    }
    // Under a scope a leg takes no walk of the index: its one execution is the exact pass, whatever the budget. Here
    // under the control's, with which the search without a scope is refused.
    for(mode <- List(SearchMode.Semantic,SearchMode.Hybrid)) {
      val (result,sent)=searched(s"scope $mode",control,mode,SessionScope(List(h.s1,h.s2,h.secret),Nil))
      assertEquals(sent,List(scanBudget(PostgresCandidatePolicy.maxScanTuples),scanBudget(control.firstScanTuples),"exact pass"),s"scope $mode")
      assertEquals(chunks(result).intersect(h.invisible),Set.empty[UUID],s"scope $mode")
      assertEquals(result.hits.map(_.session.id).toSet,Set(h.s1,h.s2),s"scope $mode")
    }
    def archiveSearch(budget: SemanticLegBudget,expression: String,reader: String): ArchiveSearchResult = {
      val parsed=ArchiveExpression.parse(expression)
      val q=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
      new PostgresArchiveIndex(r.db,r.archive,r.config,budget).sourceSearch(reader,q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,hiddenVector)),ReadBudget.unrestricted)
    }
    /** A search that is answered by clauses sends, for its one clause, the statements of the retrieval of pieces
      * ([[PieceRetrieval]]), each with the vector leg `ann`, and no page statement of the list. A pass is known by how
      * its leg reaches the search rows: the pass through the index by the test of each row the index returns (the
      * row's session among the admitted ones), the exact pass from the admitted sessions' pieces. */
    def archivePage(text: String): Option[String] = Option.when(text.contains("ann AS MATERIALIZED(")) {
      (text.contains("CASE WHEN ch.session_id IN (SELECT a.id FROM admitted a)"),text.contains(" FROM admitted c CROSS JOIN LATERAL(")) match { case (true,false) => "index pass"; case (false,true) => "exact pass"; case _ => text }
    }
    val legged=List("mode:semantic goal","goal")
    for(expression <- legged) incomplete(s"control $expression")(archiveSearch(control,expression,"a"))
    for((pass,budget) <- passes; expression <- legged:+s"mode:lexical \"${texts.head}\"") {
      def archive(reader: String) = archiveSearch(budget,expression,reader)
      // A semantic witness is read as a piece of the row's published generation: a hidden one fails the search.
      val (found,sent)=traced(s"$pass $expression",archivePage)(archive("a"))
      if(legged.contains(expression)) {
        assertEquals(sent.map(_._1),executions(pass,budget),s"$pass $expression")
        // Both index passes of "wider" are one text: they differ in their settings alone.
        assertEquals(sent.filter(_._1=="index pass").map(_._2).distinct.size,1,s"$pass $expression")
      }
      assertEquals(found.page.rows.map(_.head.id).toSet,Set(h.s1,h.s2),s"$pass $expression")
      assert(found.evidence.flatMap(_.matches).nonEmpty,s"$pass $expression")
      // What the reader is given as evidence. A match does not carry its piece's id; a semantic one carries the
      // piece's summary, and of the fixture's pieces the hidden ones, and they alone, hold the word in theirs (the
      // lists that hold it are those of `invisible`, asserted in `hidden`). No summary given holds the word; and
      // by meaning each row is given a piece's summary: the comparison is of something. In the default mode the two
      // best pieces of each row hold the searched word, and a word's place carries no summary, as the matches of the
      // lexical expression carry none.
      val shown=found.evidence.map(evidence => evidence.sessionId -> evidence.matches.flatMap(_.summary))
      assertEquals((shown.flatMap(_._2).filter(_.contains(hiddenWord)),shown.filter(_._2.nonEmpty).map(_._1).toSet),(List.empty[String],if(expression=="mode:semantic goal") Set(h.s1,h.s2) else Set.empty[UUID]),
        s"$pass $expression: the summaries of hidden pieces among the evidence given to the reader (none), and the rows given a piece's summary")
      if(expression=="goal") assertEquals(found.evidence.map(_.matches.map(_.kind)),List.fill(2)(List.fill(ArchiveSearchPolicy.maximumMatches)(ArchiveMatchKind.Literal)),s"$pass $expression: each row's two best pieces hold the word")
      assertEquals(archive("c").page.rows.map(_.head.id),List(h.secret),s"$pass $expression")
    }
  }}}

  test("specified: the statement for many matches returns what the statement of today returns over a lineage: held pieces of an earlier origin, superseded, staged and retired pieces, an unpublished head, another owner's pieces") { database { f =>
    val h=hidden(f)
    // A head newer than the publication, beside the published generation.
    revise(f,"a",h.s2,8)
    assert(f.archive.session("a",h.s2).revision>f.archive.session("a",h.s2).indexedRevision.get)
    val searches=new RankedSearches(f.config)
    try {
      val texts=List("goal","alpha","beta","omega","revised","interim","final","epsilon","secret","grape","orchard",hiddenWord,"\"final goal\"","goal -final","alpha OR epsilon","final-goal",s"goal -$hiddenWord")
      val filters=emptyFilter::List("t-final","t-omega","t-interim","t-secret","t-alpha").map(tag => emptyFilter.copy(tags=List(tag)))
      val answers=for(reader <- List("a","c"); mode <- List(SearchMode.Lexical); text <- texts; filter <- filters) yield
        (reader,mode,text,filter.tags) -> searches.same(reader,SearchQuery(text,mode,filter,10,0),vector=Option.when(mode==SearchMode.Hybrid)(hiddenVector))
      val found=answers.toMap.view.mapValues(_.toOption.get.hits.map(_.session.id).toSet).toMap
      // What the fixture hides stays hidden, and what a version holds of an earlier origin is found: the root's alpha
      // pieces under version 2 of `s1`, of which no piece is the published generation's own.
      assertEquals(found(("a",SearchMode.Lexical,hiddenWord,Nil)),Set.empty[UUID])
      assertEquals(found(("c",SearchMode.Lexical,hiddenWord,Nil)),Set(h.secret))
      assertEquals(found(("a",SearchMode.Lexical,"alpha",Nil)),Set(h.s1,h.s2))
      assertEquals(found(("a",SearchMode.Lexical,"secret",Nil)),Set.empty[UUID])
      assertEquals(found(("a",SearchMode.Lexical,"final",Nil)),Set(h.s1))
      assertEquals(found(("a",SearchMode.Lexical,"goal",List("t-final"))),Set(h.s1))
      val origins=f.db.transaction(c => Sql.rows(c,"SELECT w.generation=s.published FROM ch_search_words w JOIN ch_sources s ON s.id=w.session_id WHERE w.session_id=? AND w.words @@ to_tsquery('english','alpha')",h.s1)(_.getBoolean(1)))
      assert(origins.nonEmpty && origins.forall(!_),origins.toString)
      // Unindexable texts: today's page statement against the statement for many matches.
      for(reader <- List("a","c"); text <- List("-goal","-final",s"-$hiddenWord"); filter <- filters.take(2)) searches.same(reader,SearchQuery(text,SearchMode.Lexical,filter,10,0),unindexable=true)
    } finally searches.close()
  }}

  test("specified: the window of the statement for many matches changes no answer over a lineage: held pieces of an earlier origin, superseded, staged and retired pieces, another owner's pieces, and hundreds of own pieces far beyond the lineage's") { database { f =>
    val h=hidden(f)
    revise(f,"a",h.s2,8)
    val searches=new RankedSearches(f.config)
    try {
      // The fixture's ordinals: the pieces of the lineages from 0, and 200 and 400 pieces of two published generations from 1001 on.
      val windows=RankedSearches.windows(1100)
      // A session by its first piece, by its first 8, by its first two and by more than any session has, and with every piece ranked.
      val numbers=List((0,1),(0,SearchPolicy.rankedSessionPieces),(2,2),(1000,2),(0,Int.MaxValue))
      val totals=for(reader <- List("a","c"); mode <- List(SearchMode.Lexical); text <- List("goal","alpha","final",hiddenWord)) yield
        (reader,mode,text) -> searches.unchanged(reader,SearchQuery(text,mode,emptyFilter,10,0),Nil,Option.when(mode==SearchMode.Hybrid)(hiddenVector))(numbers,windows).view.mapValues(_._1).toMap
      val found=totals.toMap
      assertEquals(found(("a",SearchMode.Lexical,"goal")),numbers.map(_ -> 2).toMap)
      assertEquals(found(("a",SearchMode.Lexical,"final")),numbers.map(_ -> 1).toMap)
      assertEquals((found(("a",SearchMode.Lexical,hiddenWord)),found(("c",SearchMode.Lexical,hiddenWord))),(numbers.map(_ -> 0).toMap,numbers.map(_ -> 1).toMap))
    } finally searches.close()
  }}

  test("the per-row authorization reads the published generation's row and probes the segments only for rows of another origin: in the production statements' plans both are bounded by those rows, not by the candidates") { database { f =>
    val h=hidden(f)
    val limit=10
    // Discriminating: the own rows each leg checks outnumber the bound of both legs.
    assert(h.visibleOwn>2*h.otherOrigin+limit,h.toString)
    /** Per relation, its executions (scan loops, or for a hashed scan the loops of the join probing it); and the aliases of
      * the generation reads outside the page's view (`hp`) not under the other-origin gate (a one-time `<>` filter).
      * Both without the plans of the two relations that a search by meaning makes once a statement, neither of
      * them a read for a candidate: `admitted`, the admitted sessions, which reads each of their generations once
      * where it is the admission's relation; and `lineages`, which the walk without a filter and a scope has for
      * its word leg's read through both indexes, where the walk's `admitted` is a list of ids that reads no
      * generation: the list's sessions, each joined once with its generation (PieceRetrieval.wordLeg). And how
      * often the plan of each of the two was executed (none: the statement has no such relation). */
    def loops(sql: String,args: List[Sql.Param]): (Map[String,Long],List[String],List[Long],List[Long]) = {
      val plan=f.db.transaction { c =>
        SemanticLeg.configure(c,SemanticLegBudget.production)
        Sql.one(c,"EXPLAIN (ANALYZE,FORMAT JSON) "+sql,args*)(_.getString(1)).get
      }
      def planOf(relation: String,node: io.circe.Json): Boolean = node.hcursor.get[String]("Subplan Name").toOption.contains(s"CTE $relation")
      def madeOnce(node: io.circe.Json): Boolean = planOf("admitted",node) || planOf("lineages",node)
      def below(node: io.circe.Json): List[io.circe.Json] = node :: node.hcursor.downField("Plans").values.toList.flatten.flatMap(below)
      def ungated(node: io.circe.Json,gated: Boolean): List[String] = if(madeOnce(node)) Nil else {
        val c=node.hcursor
        val here=gated || c.get[String]("One-Time Filter").toOption.exists(_.contains("<>"))
        val alias=c.get[String]("Alias").getOrElse("")
        Option.when(c.get[String]("Relation Name").toOption.contains("ch_generations") && alias!="hp" && !here)(alias).toList++
          c.downField("Plans").values.toList.flatten.flatMap(ungated(_,here))
      }
      // A relation's executions: its scan's loops, or for a hashed scan, the loops of the join probing the hash table.
      def loops(node: io.circe.Json): Long = node.hcursor.get[Long]("Actual Loops").getOrElse(fail(plan))
      def scans(node: io.circe.Json,probes: Long): List[(String,Long)] = if(madeOnce(node)) Nil else {
        val c=node.hcursor
        val children=c.downField("Plans").values.toList.flatten
        val hashed=c.get[String]("Node Type").toOption.contains("Hash Join")
        c.get[String]("Relation Name").toOption.map(_ -> math.max(loops(node),probes)).toList++
          children.flatMap(child => scans(child,if(hashed && child.hcursor.get[String]("Node Type").toOption.contains("Hash")) loops(node) else if(c.get[String]("Node Type").toOption.contains("Hash")) probes else 0L))
      }
      val root=Wire.parse(plan).asArray.get.head.hcursor.downField("Plan").focus.get
      (scans(root,0L).groupMapReduce(_._1)(_._2)(_+_),ungated(root,false),below(root).filter(planOf("admitted",_)).map(loops),below(root).filter(planOf("lineages",_)).map(loops))
    }
    // The semantic leg through the index, and its exact second pass over the visible set.
    val pages=List(SearchMode.Semantic,SearchMode.Hybrid,SearchMode.Lexical).flatMap { mode =>
      val q=SearchQuery("goal",mode,emptyFilter,limit,0)
      val passes=if(mode==SearchMode.Lexical) List(LegPass.Index) else List(LegPass.Index,LegPass.Exact)
      passes.map(pass => s"$mode $pass" -> f.search.pageStatement(f.search.statement("a",q,Option.when(mode!=SearchMode.Lexical)(hiddenVector),Option.when(mode!=SearchMode.Lexical)(f.stored).flatten,pass),q))
    }
    pages.foreach { (name,page) =>
      val mode=if(name.startsWith("Hybrid")) SearchMode.Hybrid else SearchMode.Semantic
      val (read,ungated,admitted,lineages)=loops(page.sql,page.args)
      val candidates=if(name.startsWith("Lexical")) "ch_search_words" else "ch_search_chunks"
      assert(read.getOrElse(candidates,0L)>0,s"$name $read")
      assertEquals(ungated,Nil,name)
      assertEquals(admitted,if(name.startsWith("Lexical")) Nil else List(1L),s"$name: the relation of the admitted sessions is made once")
      // The walk of a hybrid search with a word, and no other statement here, has the relation of their lineages.
      assertEquals((lineages.size,lineages.forall(_<=1L)),(if(name=="Hybrid Index") 1 else 0,true),s"$name: the relation of the admitted sessions' lineages is made at most once: $lineages")
      // The page's hits read their view (limit); each leg's authorization reads the generation for another origin's rows.
      val legs=if(mode==SearchMode.Hybrid) 2 else 1
      assert(read.getOrElse("ch_generations",0L)<=legs*h.otherOrigin+limit,s"$name $read $h")
      assert(read.getOrElse("ch_lineage_segments",0L)<=legs*h.otherOrigin,s"$name $read $h")
    }
    val parsed=ArchiveExpression.parse("mode:semantic goal")
    val archive=f.index.statement("a",ArchiveQuery("mode:semantic goal",ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,true),parsed,parsed.textOperands.map(ArchiveVector(_,hiddenVector)),None,f.stored)
    val (read,_,_,_)=loops(archive.text,archive.args)
    // The corpus reads each readable source's published generation once; the semantic leg reads it only for a row of another origin.
    assert(read.getOrElse("ch_generations",0L)<=2+h.otherOrigin,read.toString)
    assert(read.getOrElse("ch_lineage_segments",0L)<=h.otherOrigin,read.toString)
  }}

  test("exact score ties are ordered by session and ordinal, not by chunk id: two id assignments rank alike in every mode") { database { f =>
    val sessions=List.fill(2)(f.archive.ingest("a",request(2)).sessionId).sortBy(_.toString)
    val text="tie token"
    /** Publishes two chunks of equal text and vector per session with the ids `ids(session)(ordinal)`; the hits of each
      * mode as (session, ordinal of the chunk, score). */
    def ranked(ids: Map[UUID,List[Long]]): List[List[(UUID,Int,Double)]] = {
      val ordinals=ids.toList.flatMap((session,values) => values.zipWithIndex.map((id,ordinal) => new UUID(0L,id) -> ordinal)).toMap
      sessions.foreach { _ =>
        val claim=f.archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
        TestPublications.stored(f.db,claim,ids(claim.sessionId).map(id => IndexedChunk(Chunk(new UUID(0L,id),claim.sessionId,text,"tie goal",List("t-tie"),List(Span("m0",0,1)),0.0),vector)))
        f.db.transaction(c => Sql.exec(c,"UPDATE ch_search_chunks sc SET ordinal=ch.ordinal FROM ch_chunks ch WHERE ch.id=sc.id AND sc.session_id=?",claim.sessionId))
      }
      List(SearchMode.Lexical,SearchMode.Semantic,SearchMode.Hybrid).map { mode =>
        f.search.search("a",SearchQuery("tie",mode,emptyFilter,10,0),Option.when(mode!=SearchMode.Lexical)(vector)).hits.map(hit => (hit.session.id,ordinals(hit.chunks.head.id),hit.score))
      }
    }
    // Ids in the reverse order of (session, ordinal), then in that order.
    val reversed=ranked(Map(sessions(0) -> List(4L,3L),sessions(1) -> List(2L,1L)))
    sessions.foreach(session => f.archive.ingest("a",request(2,Some(f.archive.headSnapshot("a",session).source),1)))
    val ordered=ranked(Map(sessions(0) -> List(11L,12L),sessions(1) -> List(13L,14L)))
    assertEquals(reversed,ordered)
    assertEquals(ordered.map(_.map(hit => (hit._1,hit._2))),List.fill(3)(sessions.map(_ -> 0)))
  }}
}
class GenerationLineageTest extends GenerationLineageCases(SpaceForm.Text)
class GenerationLineagePieceTest extends GenerationLineageCases(SpaceForm.Piece)

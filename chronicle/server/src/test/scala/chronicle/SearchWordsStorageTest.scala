package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.*
import ProblemPassages.{Decision,Part,Point}

/** Sessions and their publications for the suites of the word lists: one passage of one piece a message, annotated and
  * embedded by scripts, published by the production worker. */
private[chronicle] object SearchWordsFixtures {
  def messages(count: Int,first: String): List[Message] = (0 until count).map(p => Message(s"m$p",None,"user",if(p==0) first else s"finding$p in gateway_deploy.py",None,p)).toList
  def request(values: List[Message],source: Option[SourceIdentity],revision: Int): IngestRequest = {
    val raw=values.map(m => Json.obj("id"->Json.fromString(m.id),"text"->Json.fromString(m.text)).noSpaces+"\n").mkString
    val base=Fixtures.snapshot()
    base.copy(source=source.getOrElse(base.source),expectedRevision=revision,messages=values,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** One passage of one piece a message. `changing`: its summary names the window that was annotated last, so every
    * appended window changes the metadata of all its pieces; else the summary never changes. */
  final class OnePassage(changing: Boolean) extends ScriptedAnnotator {
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
      val summary=if(changing) s"summary of window${window.fragments.head.messagePosition}" else "steady ArchiveIndex summary"
      val decision=Decision(window.fragments.indices.map(i => Part(Point(i,0),Point(i+1,0),previous.nonEmpty || i>0,summary,List("wordtag"))).toVector)
      ProblemPassages.validate(window,previous.nonEmpty,decision); decision
    }
  }
  object Vectors extends Embedder {
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO(text.map { value => val h=Wire.hash(value); List(1.0,Integer.parseInt(h.take(4),16)/65536.0,Integer.parseInt(h.slice(4,8),16)/65536.0) })
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker queried embedding"))
  }
  def worker(archive: SessionArchive,config: Config,changing: Boolean): Worker = ModelFixtures.worker(archive,new OnePassage(changing),Vectors,config,logstage.IzLogger())
  def drain(worker: Worker): Unit = while(worker.once.unsafeRunSync()) {}
}
/** The stored word lists (word-search specification, sections 5 and 8; migration 036): the database writes the list of
  * every search row in the statement that inserts the row and removes it with the row, and writes the metadata lists of
  * every revision as it is stored. The publications, retirements and ingests are the production ones; the cases read
  * the rows.
  *
  * PostgreSQL only: the lists are this store's. No case reads a list through a search; that is ArchiveWordSearchTest's. */
final class SearchWordsStorageTest extends munit.FunSuite {
  override val munitTimeout=5.minutes
  private def database(f: (Config,Database,PostgresArchive) => Unit): Unit = {
    PostgresAdapter.required()
    val config=Fixtures.config(); val db=new Database(config,IndexProfileCatalog.current(config)); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_epochs,ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    try f(config,db,new PostgresArchive(db,config)) finally db.close()
  }
  import SearchWordsFixtures.*
  /** Inserting a search row of a piece with an ordinal of 500 or more fails while `body` runs: the first statement of a
    * publication's search rows commits, the next one stops the publication (StagedGenerationTest's device). */
  private def stopped[A](db: Database)(body: => A): A = {
    db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_stop() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF (SELECT ordinal FROM ch_chunks ch WHERE ch.id=NEW.id)>=500 THEN RAISE EXCEPTION 'stopped'; END IF; RETURN NEW; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_stop BEFORE INSERT ON ch_search_chunks FOR EACH ROW EXECUTE FUNCTION ch_test_stop()")
    }
    try body finally db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_stop() CASCADE"))
  }
  private def count(db: Database,sql: String,args: Sql.Param*): Int = db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)
  private def published(archive: PostgresArchive,owner: String,session: UUID): UUID = archive.session(owner,session).view.generationId.getOrElse(fail("not published"))
  private def parent(db: Database,generation: UUID): Option[UUID] =
    db.transaction(c => Sql.one(c,"SELECT parent FROM ch_generation_lineage WHERE generation=?",generation)(r => Option(r.getObject(1,classOf[UUID]))).get)
  /** The search rows, the lists, and the lists that are their search row's: the same id, the search row's generation,
    * session, revision and profile, the chunk's ordinal, and the list of the stored chunk. */
  private def rowsAndLists(db: Database): (Int,Int,Int) = db.transaction(c => Sql.one(c,"""SELECT (SELECT count(*) FROM ch_search_chunks),(SELECT count(*) FROM ch_search_words),
    (SELECT count(*) FROM ch_search_chunks s JOIN ch_chunks ch ON ch.id=s.id JOIN ch_search_words w ON w.id=s.id
      WHERE w.generation=s.generation AND w.session_id=s.session_id AND w.revision=s.revision AND w.profile=s.profile AND w.ordinal=ch.ordinal AND w.words=ch_passage_words(ch.value))""")(r =>
    (r.getInt(1),r.getInt(2),r.getInt(3))).get)
  private def complete(db: Database,rows: Int): Unit = assertEquals(rowsAndLists(db),(rows,rows,rows))
  private def searchRows(db: Database,generation: UUID): Int = count(db,"SELECT count(*) FROM ch_search_chunks WHERE generation=?",generation)
  private def lists(db: Database,generation: UUID): Int = count(db,"SELECT count(*) FROM ch_search_words WHERE generation=?",generation)
  private def listsWithoutSearchRow(db: Database): Int = count(db,"SELECT count(*) FROM ch_search_words w WHERE NOT EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=w.id)")
  /** The lists of the generation that hold the phrase. */
  private def holding(db: Database,generation: UUID,phrase: String): Int = count(db,"SELECT count(*) FROM ch_search_words WHERE generation=? AND words @@ phraseto_tsquery('english',?)",generation,phrase)

  test("specified: every search row has its word list, and it is the list of its stored chunk") { database { (config,db,archive) =>
    val steady=worker(archive,config,false)
    // A root publication.
    val first=archive.ingest("a",request(messages(130,"opening kubectl"),None,0))
    drain(steady)
    val root=published(archive,"a",first.sessionId)
    assertEquals(parent(db,root),None)
    complete(db,130)
    // Text, summary and tags are in a list (R16): a word of one piece's text, of every piece's summary and tag, and no other.
    assertEquals(List("kubectl","gateway deploy py","archive index","ArchiveIndex","wordtag","terraform").map(holding(db,root,_)),List(1,129,130,130,130,0))
    // An incremental publication: the appended windows' pieces are the new generation's, the others stay the root's.
    val head=archive.headSnapshot("a",first.sessionId)
    archive.ingest("a",request(messages(200,"opening kubectl"),Some(head.source),1))
    drain(steady)
    val grown=published(archive,"a",first.sessionId)
    assertEquals(parent(db,grown),Some(root))
    val pieces=archive.pageChunks("a",first.sessionId,0,1,None).total
    assertEquals(pieces,200)
    complete(db,pieces)
    assert(lists(db,grown)>0 && lists(db,root)>0,"the lists of both origins")
    // A publication stopped between two statements of its search rows, and resumed: each statement's rows have their lists.
    val second=archive.ingest("b",request(messages(600,"opening terraform"),None,0))
    stopped(db)(assert(steady.once.unsafeRunSync()))
    assertEquals(count(db,"SELECT count(*) FROM ch_search_chunks s JOIN ch_staged_generations st ON st.generation=s.generation"),500)
    complete(db,pieces+500)
    assert(steady.once.unsafeRunSync())
    assertEquals(archive.pageChunks("b",second.sessionId,0,1,None).total,600)
    assertEquals(count(db,"SELECT count(*) FROM ch_staged_generations"),0)
    complete(db,pieces+600)
  }}
  // The old document columns (word-search specification R24; OldSearchColumnsTest has the schema's cases): no search
  // reads them, so a publication writes no value there. It would miss a writer that no publication of this case runs
  // (the two statements of PassageStorage, writePieces and writeSearchRows, are the product's only ones), and what a
  // statement sends: a value that is sent and not stored.
  test("specified: a publication writes NULL into the old document columns of every piece and every search row: a root, an incremental publication, and a publication stopped in its search rows and resumed") { database { (config,db,archive) =>
    val steady=worker(archive,config,false)
    /** Chunks, chunks with a document, search rows, search rows with a document. */
    def written(): (Int,Int,Int,Int) = db.transaction(c => Sql.one(c,"SELECT (SELECT count(*) FROM ch_chunks),(SELECT count(document) FROM ch_chunks),(SELECT count(*) FROM ch_search_chunks),(SELECT count(document) FROM ch_search_chunks)")(r =>
      (r.getInt(1),r.getInt(2),r.getInt(3),r.getInt(4))).get)
    val first=archive.ingest("a",request(messages(130,"opening kubectl"),None,0))
    drain(steady)
    val root=published(archive,"a",first.sessionId)
    assertEquals(written(),(130,0,130,0),"a root")
    archive.ingest("a",request(messages(200,"opening kubectl"),Some(archive.headSnapshot("a",first.sessionId).source),1))
    drain(steady)
    assertEquals(parent(db,published(archive,"a",first.sessionId)),Some(root))
    // The incremental publication writes the pieces of the root's last window again: 2 more chunks than search rows.
    assertEquals(written(),(202,0,200,0),"an incremental publication")
    val second=archive.ingest("b",request(messages(600,"opening terraform"),None,0))
    stopped(db)(assert(steady.once.unsafeRunSync()))
    assertEquals(written(),(802,0,700,0),"stopped in its search rows")
    assert(steady.once.unsafeRunSync())
    assertEquals(archive.pageChunks("b",second.sessionId,0,1,None).total,600)
    assertEquals(written(),(802,0,800,0),"resumed")
    // The lists, which every search reads, are complete beside them.
    complete(db,800)
  }}
  test("specified: a list goes with its search row") { database { (config,db,archive) =>
    // A replaced generation: a revision that changes the first message is published as a root, and the worker retires the one before.
    val first=archive.ingest("a",request(messages(130,"opening kubectl"),None,0))
    drain(worker(archive,config,false))
    val replaced=published(archive,"a",first.sessionId)
    assertEquals((searchRows(db,replaced),lists(db,replaced)),(130,130))
    archive.ingest("a",request(messages(130,"opening terraform"),Some(archive.headSnapshot("a",first.sessionId).source),1))
    drain(worker(archive,config,false))
    val root=published(archive,"a",first.sessionId)
    assertEquals(parent(db,root),None)
    assertEquals((searchRows(db,replaced),lists(db,replaced),searchRows(db,root),lists(db,root)),(0,0,130,130))
    assertEquals((rowsAndLists(db),listsWithoutSearchRow(db)),((130,130,130),0))
    // A superseded range: an appended window changes the summary of the one passage, so the incremental publication
    // writes every piece again and the worker retires the root's search rows.
    val changing=archive.ingest("b",request(messages(130,"opening kubectl"),None,0))
    drain(worker(archive,config,true))
    val origin=published(archive,"b",changing.sessionId)
    assertEquals((searchRows(db,origin),lists(db,origin)),(130,130))
    archive.ingest("b",request(messages(200,"opening kubectl"),Some(archive.headSnapshot("b",changing.sessionId).source),1))
    drain(worker(archive,config,true))
    val grown=published(archive,"b",changing.sessionId)
    assertEquals(parent(db,grown),Some(origin))
    assertEquals(count(db,"SELECT count(*) FROM ch_search_retirements"),0)
    assertEquals((searchRows(db,origin),lists(db,origin),searchRows(db,grown),lists(db,grown)),(0,0,200,200))
    assertEquals((rowsAndLists(db),listsWithoutSearchRow(db)),((330,330,330),0))
    // An abandoned staged generation: stopped in its search rows, no run continues it, the maintenance deletes it.
    archive.ingest("c",request(messages(600,"opening terraform"),None,0))
    stopped(db)(assert(worker(archive,config,false).once.unsafeRunSync()))
    val staged=db.transaction(c => Sql.one(c,"SELECT generation FROM ch_staged_generations")(_.getObject(1,classOf[UUID])).get)
    assertEquals((searchRows(db,staged),lists(db,staged)),(500,500))
    db.transaction(PassageStorage.abandon(_,staged))
    PassageStorage.deleteAbandoned(db,staged)
    assertEquals((count(db,"SELECT count(*) FROM ch_generations WHERE id=?",staged),searchRows(db,staged),lists(db,staged)),(0,0,0))
    assertEquals((rowsAndLists(db),listsWithoutSearchRow(db)),((330,330,330),0))
  }}
  test("specified: the planner has no statistics of the lists") { database { (config,db,archive) =>
    archive.ingest("a",request(messages(130,"opening kubectl"),None,0))
    drain(worker(archive,config,false))
    db.transaction(c => Sql.exec(c,"ANALYZE ch_search_words"))
    def statistics(column: String): Int = count(db,"SELECT count(*) FROM pg_stats WHERE schemaname=current_schema() AND tablename='ch_search_words' AND attname=?",column)
    // The table was analyzed and has rows: its other columns have statistics.
    assertEquals(List("words","session_id","ordinal").map(statistics),List(0,1,1))
    assertEquals(count(db,"SELECT attstattarget FROM pg_attribute WHERE attrelid='ch_search_words'::regclass AND attname='words'"),0)
  }}
  test("specified: a search row whose chunk is outside the domain fails its insert") { database { (config,db,archive) =>
    val receipt=archive.ingest("a",request(messages(1,"opening kubectl"),None,0))
    val generation=UUID.randomUUID()
    def stored(value: String,ordinal: Int): UUID = db.transaction { c =>
      val id=UUID.randomUUID()
      Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(?,?,?::jsonb,''::tsvector,'[1,0,0]'::vector,?)",id,generation,value,ordinal); id
    }
    db.transaction(c => Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,'ContextAwareProblems',0,?)",generation,receipt.sessionId,receipt.revision,config.profile,UUID.randomUUID()))
    // The statement of PassageStorage.writeSearchRows as it was while it copied the old `document` column (this
    // release's no longer names that column), for the chunks of the given ordinals.
    def search(from: Int,until: Int): Unit = db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=? AND ch.ordinal>=? AND ch.ordinal<? ON CONFLICT DO NOTHING",generation,from,until); ()
    }
    def refused(from: Int,until: Int): Option[String] = intercept[StorageFailure](search(from,until)).state
    val inside=stored("""{"text":"alpha","summary":"gamma","tags":["delta"]}""",0)
    val outside=List("{}","""{"text":"alpha","tags":[]}""","""{"summary":"gamma","tags":[]}""","""{"text":null,"summary":"gamma","tags":[]}""","""{"text":"alpha","summary":"gamma","tags":"delta"}""","""{"text":"alpha","summary":"gamma","tags":{"a":1}}""")
    outside.zipWithIndex.foreach((value,index) => stored(value,index+1))
    // not_null_violation for a text or summary that is missing or null, invalid_parameter_value for tags that are no array.
    assertEquals(outside.indices.toList.map(index => refused(index+1,index+2)),List("23502","23502","23502","23502","22023","22023").map(Some(_)))
    // One chunk outside the domain fails the whole statement: no search row of it is stored, with or without a list.
    assertEquals(refused(0,2),Some("23502"))
    assertEquals(rowsAndLists(db),(0,0,0))
    search(0,1)
    assertEquals(rowsAndLists(db),(1,1,1))
    assertEquals(db.transaction(c => Sql.one(c,"SELECT words::text FROM ch_search_words WHERE id=?",inside)(_.getString(1))),Some("'alpha':1,1026 'delta':4101,5126 'gamma':2051,3076"))
  }}
  test("specified: every stored revision has its metadata lists") { database { (config,db,archive) =>
    def revision(title: String,branch: String,source: Option[SourceIdentity]=None,expected: Int=0): IngestRequest = {
      val base=request(messages(2,"opening kubectl"),source,expected)
      base.copy(metadata=base.metadata.copy(title=title,gitBranch=Some(branch),tags=List("flaky test","ci")))
    }
    /** The stored lists as text, whether they are the function's of the stored row, and how many there are. */
    def stored(session: UUID,revision: Int): (Option[String],Boolean,Int) = db.transaction(c => Sql.one(c,
      "SELECT words::text,words=ch_metadata_words(metadata,source),cardinality(words) FROM ch_revision_info WHERE session_id=? AND revision=?",session,revision)(r => (Option(r.getString(1)),r.getBoolean(2),r.getInt(3))).get)
    def values(request: IngestRequest): Int = ArchiveProjection.metadataValues(request.metadata,request.source).size
    def own(session: UUID,revision: Int): (Boolean,Int) = { val (_,own,size)=stored(session,revision); (own,size) }
    // The epoch layout, and a second revision of it.
    val epoch=revision("Fix gateway_deploy.py","agent/ArchiveIndex")
    val first=archive.ingest("a",epoch)
    assertEquals(count(db,"SELECT count(*) FROM ch_revisions WHERE session_id=? AND epoch IS NOT NULL",first.sessionId),1)
    assertEquals(own(first.sessionId,1),(true,values(epoch)))
    val lists=stored(first.sessionId,1)._1
    assert(lists.exists(_.contains(""""'deploy':3,1031 'fix':1,1029 'gateway':2,1030 'py':4,1032"""")),lists)
    assert(lists.exists(_.contains(""""'agent':1,1027 'archiv':1028 'archiveindex':2 'index':1029"""")),lists)
    val next=revision("Fix the HTTPServer","main",Some(archive.headSnapshot("a",first.sessionId).source),1)
    assertEquals(archive.ingest("a",next).revision,2)
    assertEquals(own(first.sessionId,2),(true,values(next)))
    // The layout before epochs.
    val legacy=revision("Legacy kubectl title","legacy/branch")
    val kept=new PostgresArchive(db,config,RevisionLayoutPolicy.Legacy).ingest("a",legacy)
    assertEquals(count(db,"SELECT count(*) FROM ch_revisions WHERE session_id=? AND epoch IS NULL",kept.sessionId),1)
    assertEquals(own(kept.sessionId,1),(true,values(legacy)))
    // The backfill of a start: a revision of the layout before epochs without its projection gets its row again.
    db.transaction { c =>
      Sql.exec(c,"DELETE FROM ch_revision_info WHERE session_id=?",kept.sessionId)
      Sql.exec(c,"DELETE FROM ch_messages WHERE session_id=?",kept.sessionId)
      Sql.exec(c,"DELETE FROM ch_archive_fragments WHERE session_id=?",kept.sessionId)
    }
    ArchiveProjection.backfill(db)
    assertEquals(own(kept.sessionId,1),(true,values(legacy)))
    assertEquals(count(db,"SELECT count(*) FROM ch_revision_info WHERE words IS NULL"),0)
    assertEquals(count(db,"SELECT count(*) FROM ch_revision_info"),3)
  }}
}

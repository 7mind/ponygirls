package chronicle

import chronicle.api.*
import java.sql.ResultSet
import java.util.UUID
import munit.Assertions.assertEquals

/** The archive of the suites of the retrieval of pieces, planted by SQL in a store whose configured embedding space
  * is of the form `form`: PieceRetrievalTest's fixture ([[plant]]; its sizes are stated at [[groups]]), which
  * OneRetrievalTest plants too. Moved here from PieceRetrievalCases as it stood there. */
private[chronicle] final class PieceArchive(form: SpaceForm) {
  private def uuid(r: ResultSet,column: Int): UUID = r.getObject(column,classOf[UUID])
  private def count(s: PostgresStore,sql: String,args: Sql.Param*): Int = s.db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)
  /** A group of sessions of the archive: `sessions` sessions of `owner` in `project`, `pieces` pieces each. */
  final case class Group(owner: String,project: String,sessions: Int,pieces: Int)
  /** The archive's groups, in the order of their distance from the query (the first nearest). Reader `a` is admitted
    * to `main`, `narrow` and `rare`, and to `twin` of owner `b`, who shares a group with `a`: 96 of the archive's
    * 106 published sessions, 28,800 of its 31,800 pieces. Why these sizes:
    *
    *  - `hidden`, owner `c`, 3,000 pieces: three batches of the vector scan (`PostgresCandidatePolicy.efSearch`) of rows of
    *    sessions that are not admitted stand nearest the query, so that a walk of the vector index rejects before
    *    it keeps, and every one of them holds every word a case asks for.
    *  - `narrow`, 900 pieces in 3 sessions: fewer than a window, and one thirty-second of the reader's rows, so that
    *    "the admitted sessions' rows alone" and "every row of the reader" are far apart ([NF] 4.1 asks for a tenth).
    *  - `rare`, 9,000 pieces in 30 sessions: more than a window, at most the exact bound of the product's budget,
    *    and fewer than half of the published sessions, so that a filter by it takes the read through both indexes;
    *    without a filter 96 of 106 are admitted, and the word index form reads.
    *  - `twin` has the texts of `narrow`, piece by piece, under another owner and at other vectors.
    *  - 31,800 list rows in all: about the 28,896 of SearchManyMatchesTest's archive (`crowd`), on which that suite
    *    holds the intersection of the word index with the index of a list's place.
    *
    * The table's statistics are taken after the rows are written, and the word index has no pending entry. */
  val groups=List(Group("c","hidden",10,300),Group("a","main",60,300),Group("b","twin",3,300),Group("a","narrow",3,300),Group("a","rare",30,300))
  private val (hiddenGroup,twinGroup,narrowGroup,rareGroup)=(0,2,3,4)
  private val admittedSessions=96
  private val publishedSessions=106
  private val lastRare=29
  /** The pieces of `rare` that lie at one distance from the query, at one vector: `tiedPlaces` pieces, as many of
    * each of `tiedSessions` sessions, from the group's fourth session on. 995 of `rare`'s pieces lie nearer, so
    * under a filter by `rare` the window's last five places are taken among ten pieces at one distance. The level
    * has a gap of `tiedGap` places on the spiral to either side, more than a stored form rounds a vector by; and it
    * is no more pieces than the vector index keeps at one of its elements (ten): 600 pieces at one vector left
    * pieces of another group out of the walk's reach in one run. */
  val tiedSessions=5
  val tiedPlaces=10
  private val tiedGap=1000
  /** The words of a piece, in SQL over its group `g`, its session `n` and its place `o`. Every piece holds `needle`
    * but two of the last session of `rare` and the first of each session of `hidden`; every second `half`, every
    * tenth `tenth`. In the last session of `rare`, which lies outside every window: three hold `trio`, four `quad`,
    * two the phrase `amber lantern` and one more its two words apart. Every piece of `hidden` holds them all. */
  private val wordsOf="""CASE WHEN g=4 AND n=29 AND o IN (298,299) OR g=0 AND o=0 THEN 'bare' ELSE 'needle' END
    ||CASE WHEN o%2=0 THEN ' half' ELSE '' END||CASE WHEN o%10=3 THEN ' tenth' ELSE '' END
    ||CASE WHEN g=0 OR g=4 AND n=29 AND o IN (200,201,202) THEN ' trio' ELSE '' END
    ||CASE WHEN g=0 OR g=4 AND n=29 AND o IN (210,211,212,213) THEN ' quad' ELSE '' END
    ||CASE WHEN g=0 OR g=4 AND n=29 AND o IN (220,221) THEN ' amber lantern' WHEN g=4 AND n=29 AND o=222 THEN ' lantern filler amber' ELSE '' END
    ||' u'||CASE WHEN g IN (2,3) THEN 'twin'||n||'x'||o ELSE place::text END"""
  /** The rows of the archive that no reader is admitted to although their session is reader `a`'s, five of each
    * kind, each nearer the query than every piece and holding every word: 0 a staged generation of an admitted
    * session, 1 a retired generation of an admitted session, 2 a generation of a session without a published one,
    * 3 the published generation of a source that is a tombstone. */
  val extraKinds=4
  /** The places of the archive that one transaction of the planting writes. */
  private val plantedAtOnce=1000L
  val extraRows=5
  /** `extra`: the session without a published generation and the tombstone; `withExtra`: the two sessions of
    * `main` that have a staged and a retired generation's rows beside their published pieces. */
  final case class Archive(hidden: List[UUID],main: List[UUID],twin: List[UUID],narrow: List[UUID],rare: List[UUID],extra: List[UUID],withExtra: List[UUID]) {
    val admitted: Set[UUID] = (main++twin++narrow++rare).toSet
  }
  def plant(s: PostgresStore): Archive = {
    s.share("b","a")
    // What the planting spends, step by step: a statement of a transaction it runs in is ended after the fixtures'
    // statement timeout (Fixtures.databaseLimits), and a run's log says how far the longest was from it.
    val began=System.nanoTime()
    val spent=scala.collection.mutable.ListBuffer.empty[(String,Long)]
    def timed[A](step: String)(work: => A): A = { val from=System.nanoTime(); try work finally spent+=step -> (System.nanoTime()-from)/1000000 }
    val base=Fixtures.snapshot()
    val metadata=Wire.encode(Metadata.codecJson,base.metadata.copy(tags=Nil)).noSpaces
    val source=Wire.encode(SourceIdentity.codecJson,base.source).noSpaces
    val chunk=Wire.encode(Chunk.codecJson,Chunk(new UUID(0,0),new UUID(0,0),"","",Nil,Nil,0.0)).noSpaces
    val listed=groups.zipWithIndex.map((group,index) => s"($index,'${group.owner}','${group.project}',${group.sessions},${group.pieces})").mkString(",")
    val total=groups.map(group => group.sessions*group.pieces).sum
    // The pieces lie on a spiral around the query's vector, evenly over a cap of 1.3 rad, in the order of their
    // groups, sessions and places (SemanticLegCorpusTest.plant), with a gap of 0.11 rad after `hidden`, more than
    // a stored form rounds a vector by; the extra rows inside 0.0002 rad.
    val gap=2000
    // The place of the first of the pieces at one distance: 995 pieces of `rare` stand before it.
    val tiedAt=groups.take(rareGroup).map(group => group.sessions*group.pieces).sum+3*groups(rareGroup).pieces+95+1
    timed("the plan and the sessions (one transaction)")(s.db.transaction { c =>
      Sql.exec(c,s"""CREATE TABLE piece_plan AS SELECT g,n,o,place,owner,project,md5('piece-plan-source-'||g||'-'||n)::uuid AS sid,md5('piece-plan-generation-'||g||'-'||n)::uuid AS gid,
          md5('piece-plan-chunk-'||place)::uuid AS cid,${1.3/math.sqrt(total.toDouble+gap)}*sqrt(at+CASE WHEN g=$hiddenGroup THEN 0 ELSE $gap END) AS theta,at*2.399 AS turn,false AS extra,$wordsOf AS words
        FROM (SELECT numbered.*,CASE WHEN g=$rareGroup AND n>=3 AND n<${3+tiedSessions} AND o>=95 AND o<${95+tiedPlaces/tiedSessions} THEN $tiedAt+$tiedGap WHEN g=$rareGroup AND place>=$tiedAt THEN place+2*$tiedGap ELSE place END AS at
          FROM (SELECT g,n,o,owner,project,row_number() OVER(ORDER BY g,n,o) AS place FROM (VALUES $listed) grp(g,owner,project,sessions,pieces) CROSS JOIN LATERAL generate_series(0,sessions-1) n CROSS JOIN LATERAL generate_series(0,pieces-1) o) numbered) placed""")
      Sql.exec(c,s"""INSERT INTO piece_plan SELECT -1-k,k,o,-1-k*$extraRows-o,'a','main',CASE k WHEN 0 THEN md5('piece-plan-source-1-0')::uuid WHEN 1 THEN md5('piece-plan-source-1-1')::uuid ELSE md5('piece-plan-source-extra-'||k)::uuid END,
          md5('piece-plan-generation-extra-'||k)::uuid,md5('piece-plan-chunk-extra-'||k||'-'||o)::uuid,0.00001*(k*$extraRows+o+1),(-1-k*$extraRows-o)*2.399,true,'needle half tenth trio quad amber lantern bare extra'||k||'x'||o
        FROM generate_series(0,${extraKinds-1}) k CROSS JOIN generate_series(0,${extraRows-1}) o""")
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone) SELECT DISTINCT sid,owner,'piece-plan-'||g||'-'||n,1,CASE WHEN g=-3 THEN NULL ELSE gid END,g=-4 FROM piece_plan WHERE NOT extra OR g IN (-3,-4)")
      Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT DISTINCT sid,1,'{}'::jsonb FROM piece_plan WHERE NOT extra OR g IN (-3,-4)")
      Sql.exec(c,"""INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count)
        SELECT DISTINCT sid,1,jsonb_set(jsonb_set(?::jsonb,'{title}',to_jsonb('plan '||g||' '||n)),'{project}',to_jsonb(project)),?::jsonb,'Quiescent',false,1 FROM piece_plan WHERE NOT extra OR g IN (-3,-4)""",metadata,source)
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,retired) SELECT DISTINCT gid,sid,1,?,'ContextAwareProblems',g=-2 FROM piece_plan",s.config.profile)
    })
    // The pieces, `plantedAtOnce` places a transaction, so that no statement of the planting comes near the fixtures'
    // statement timeout of 30 s: one statement over all the pieces took 12 s and more of it under a load of 30.
    // A search row of the form text is written without a vector, as that form holds it (PostgresAdapter.settled
    // takes a piece's vector from its chunk): written with one, each row passed through the index over the search
    // rows' vectors that an earlier suite of the form piece leaves in the database, 13 to 19 s of a planting and
    // 80 s of one, with 24 s for one statement over 3,000 rows.
    val served=form match { case SpaceForm.Text => "NULL::vector"; case SpaceForm.Piece => "ch.embedding" }
    try (-extraKinds*extraRows.toLong to total.toLong by plantedAtOnce).foreach { from =>
      s.db.transaction { c =>
        timed("the chunks")(Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
          SELECT cid,gid,?::jsonb||jsonb_build_object('id',cid,'sessionId',sid,'text',words),''::tsvector,ARRAY[cos(theta),sin(theta)*cos(turn),sin(theta)*sin(turn)]::vector,o FROM piece_plan WHERE place>=? AND place<? ORDER BY place""",chunk,from,from+plantedAtOnce))
        timed("the search rows and their lists")(Sql.exec(c,s"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,$served,ch.ordinal FROM piece_plan f JOIN ch_chunks ch ON ch.id=f.cid JOIN ch_generations g ON g.id=ch.generation WHERE f.place>=? AND f.place<? ORDER BY f.place",from,from+plantedAtOnce))
        timed("the form's vectors (4 statements)")(PostgresAdapter.settled(c,s.config))
      }
    } finally s.db.transaction { c => Sql.exec(c,"DROP TABLE IF EXISTS piece_plan"); () }
    // As ArchiveOneTermTest's fixture ends since unit U11F: no entry of the word index stays pending, and the
    // planner's estimates are of these rows.
    timed("the word index's pending list")(s.db.transaction { c =>
      Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1))
      assertEquals(Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)),Some(0L),"the word index's pending list was flushed and is not empty")
    })
    timed("the statistics")(s.db.transaction(c => Sql.exec(c,"ANALYZE")))
    val steps=spent.toList.map(_._1).distinct.map(step => step -> spent.toList.collect { case (`step`,millis) => millis })
    println(s"PIECE RETRIEVAL FIXTURE the archive, form $form: planted in ${(System.nanoTime()-began)/1000000} ms: ${steps.map((step,millis) => s"$step ${millis.sum}"+(if(millis.size>1) s" in ${millis.size}, the longest ${millis.max}" else "")).mkString("; ")}")
    def sessions(group: Int): List[UUID] = s.db.transaction(c => Sql.rows(c,"SELECT id FROM ch_sources WHERE source_key LIKE ? ORDER BY id",s"piece-plan-$group-%")(uuid(_,1)))
    val made=Archive(sessions(hiddenGroup),sessions(1),sessions(twinGroup),sessions(narrowGroup),sessions(rareGroup),sessions(-3)++sessions(-4),
      s.db.transaction(c => Sql.rows(c,"SELECT md5('piece-plan-source-1-'||n)::uuid FROM generate_series(0,1) n")(uuid(_,1))))
    assertEquals((made.hidden.size,made.admitted.size,made.extra.size,count(s,"SELECT count(*) FROM ch_search_chunks"),count(s,"SELECT count(*) FROM ch_search_words"),count(s,"SELECT count(*) FROM ch_sources WHERE published IS NOT NULL")),
      (10,admittedSessions,2,31800+extraKinds*extraRows,31800+extraKinds*extraRows,publishedSessions+1))
    made
  }

  // ---- The sessions that are new with the reach of the word leg (unit W of the campaign of 2026-12-08) ----

  /** A generation of [[waiting]]'s rows: of the session `session` of `owner` in `project`; `own`: of the store's
    * profile, else of the profile of the second embedding space; `near`: its pieces lie nearer the query than every
    * other row of the archive, else farther than every one; `pieces`: the words of each piece in the order of the
    * places, and whether its search row and its list are labelled with the second space's profile. */
  private final case class Rows(key: String,session: String,owner: String,project: String,own: Boolean,published: Boolean,tombstone: Boolean,retired: Boolean,near: Boolean,pieces: List[(String,Boolean)])
  /** What every row that no reader may find holds: each word that a case of the reach asks for, more often than any
    * piece a reader is admitted to, so that it would be the best by words wherever it were a candidate. */
  private val hiddenWords="wide wide wide wide wide wide calm calm calm veto"
  private def concealed(key: String,session: String,owner: String,published: Boolean,tombstone: Boolean=false,retired: Boolean=false): Rows =
    Rows(key,session,owner,"rare",false,published,tombstone,retired,true,List(hiddenWords -> false,hiddenWords -> false))
  /** The rows. Sessions published under the second space, as a session is that waits after a change of the
    * embedding model: `waiting` (reader `a`'s own, in `rare`), `shared` (owner `b`'s, who shares with `a`, in `rare`)
    * and `aside` (`a`'s, in `narrow`). `mixed` (`a`'s, in `rare`): published under the store's profile, three of its
    * six pieces with a search row and a list labelled with the second space's profile, as OneRetrievalTest's
    * fixture of the profiles labels one. And what no reader `a` may find, every piece holding [[hiddenWords]]: beside
    * the published generation of `waiting` a staged one, a retired one and a replaced one that is not retired; the
    * session `unread` of owner `c`; a tombstone; a session without a published generation. The words: `wide` in
    * eight admitted pieces of `rare`'s filter (five of them without a vector of the store's space) and one of
    * `aside`; `calm` in one piece of `waiting` and, twice, in one embedded piece of `mixed`; `veto` in the piece of
    * `waiting` that holds `wide` most often. */
  private val waitingRows=List(
    Rows("waiting","waiting","a","rare",false,true,false,false,true,List("wide wide wide veto" -> false,"wide wide" -> false,"wide" -> false,"calm" -> false)),
    concealed("waiting-staged","waiting","a",false),concealed("waiting-retired","waiting","a",false,retired=true),concealed("waiting-replaced","waiting","a",false),
    Rows("shared","shared","b","rare",false,true,false,false,true,List("wide wide wide wide" -> false,"plain" -> false)),
    Rows("aside","aside","a","narrow",false,true,false,false,true,List("wide wide" -> false,"plain" -> false)),
    Rows("mixed","mixed","a","rare",true,true,false,false,false,List("wide wide" -> false,"wide" -> false,"calm calm" -> false,"wide wide wide wide wide" -> true,"wide" -> true,"plain" -> true)),
    concealed("unread","unread","c",true),concealed("gone","gone","a",true,tombstone=true),concealed("unpublished","unpublished","a",false))
  /** The sessions of [[waiting]] that reader `a` is admitted to, the three sessions it is not, the pieces of `mixed`
    * that are labelled with the second space's profile, and the pieces that no search of reader `a` may find, by
    * the kind of what hides them. `space`: the configuration whose embedding space is the second one. */
  final case class Waiting(space: Config,waiting: UUID,shared: UUID,aside: UUID,mixed: UUID,unread: UUID,gone: UUID,unpublished: UUID,relabelled: Set[UUID],hidden: Map[String,Set[UUID]]) {
    val admitted: Set[UUID] = Set(waiting,shared,aside,mixed)
    /** The sessions published under the second space that reader `a` is admitted to. */
    val published: Set[UUID] = Set(waiting,shared,aside)
  }
  /** Plants [[waitingRows]] into a planted archive, by SQL: a second embedding space of the store's dimensions is
    * registered in the store's form, as a release before a change of the embedding model left it; a piece of a
    * generation of that space has its vector where that space stores it (of the form `piece` in its rows, with the
    * dimensions of the store's space; of the form `text` in the second space's tables), and none of the store's
    * space. The word index has no pending entry afterwards and the statistics are of these rows. */
  def waiting(s: PostgresStore,made: Archive): Waiting = {
    val other=s.config.copy(embedding=s.config.embedding.copy(revision="piece-plan-second-space"))
    assertEquals(other.embedding.dimensions,s.config.embedding.dimensions)
    val base=Fixtures.snapshot()
    val metadata=Wire.encode(Metadata.codecJson,base.metadata.copy(tags=Nil)).noSpaces
    val source=Wire.encode(SourceIdentity.codecJson,base.source).noSpaces
    val chunk=Wire.encode(Chunk.codecJson,Chunk(new UUID(0,0),new UUID(0,0),"","",Nil,Nil,0.0)).noSpaces
    val values=(for((rows,index) <- waitingRows.zipWithIndex; (((words,labelled),place)) <- rows.pieces.zipWithIndex) yield
      s"('${rows.key}','${rows.session}','${rows.owner}','${rows.project}',${rows.own},${rows.published},${rows.tombstone},${rows.retired},$place,'$words x${rows.key.replace("-","")}$place',$labelled,${if(rows.near) 0.0000001*(index*10+place+1) else 1.35+0.001*place},${(index*10+place)*2.399})").mkString(",")
    val served=form match { case SpaceForm.Text => "NULL::vector"; case SpaceForm.Piece => "ch.embedding" }
    s.db.transaction { c =>
      PostgresAdapter.registered(c,IndexProfileCatalog.current(other),form)
      Sql.exec(c,s"""CREATE TABLE piece_wait AS SELECT v.*,md5('piece-wait-source-'||session)::uuid AS sid,md5('piece-wait-generation-'||key)::uuid AS gid,md5('piece-wait-chunk-'||key||'-'||o)::uuid AS cid
        FROM (VALUES $values) v(key,session,owner,project,own,published,tombstone,retired,o,words,labelled,theta,turn)""")
      try {
        Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone) SELECT sid,owner,'piece-wait-'||session,1,(array_agg(DISTINCT gid) FILTER (WHERE published))[1],bool_or(tombstone) FROM piece_wait GROUP BY sid,owner,session")
        Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT DISTINCT sid,1,'{}'::jsonb FROM piece_wait")
        Sql.exec(c,"""INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count)
          SELECT DISTINCT sid,1,jsonb_set(jsonb_set(?::jsonb,'{title}',to_jsonb('wait '||session)),'{project}',to_jsonb(project)),?::jsonb,'Quiescent',false,1 FROM piece_wait""",metadata,source)
        Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,retired) SELECT DISTINCT gid,sid,1,CASE WHEN own THEN ? ELSE ? END,'ContextAwareProblems',retired FROM piece_wait",s.config.profile,other.profile)
        Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
          SELECT cid,gid,?::jsonb||jsonb_build_object('id',cid,'sessionId',sid,'text',words),''::tsvector,ARRAY[cos(theta),sin(theta)*cos(turn),sin(theta)*sin(turn)]::vector,o FROM piece_wait ORDER BY key,o""",chunk)
        Sql.exec(c,s"""INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal)
          SELECT ch.id,ch.generation,g.session_id,g.revision,CASE WHEN f.labelled THEN ? ELSE g.profile END,ch.document,$served,ch.ordinal FROM piece_wait f JOIN ch_chunks ch ON ch.id=f.cid JOIN ch_generations g ON g.id=ch.generation ORDER BY f.key,f.o""",other.profile)
        PostgresAdapter.settled(c,s.config)
        PostgresAdapter.settled(c,other)
      } finally { Sql.exec(c,"DROP TABLE piece_wait"); () }
    }
    s.db.transaction { c =>
      Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1))
      assertEquals(Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)),Some(0L),"the word index's pending list was flushed and is not empty")
    }
    s.db.transaction(c => Sql.exec(c,"ANALYZE"))
    def session(name: String): UUID = s.db.transaction(c => Sql.one(c,"SELECT id FROM ch_sources WHERE source_key=?",s"piece-wait-$name")(uuid(_,1)).get)
    def pieces(key: String): List[UUID] = s.db.transaction(c => Sql.rows(c,"SELECT ch.id FROM ch_chunks ch WHERE ch.generation=md5('piece-wait-generation-'||?)::uuid ORDER BY ch.ordinal",key)(uuid(_,1)))
    val planted=Waiting(other,session("waiting"),session("shared"),session("aside"),session("mixed"),session("unread"),session("gone"),session("unpublished"),pieces("mixed").drop(3).toSet,
      Map("a staged generation of an admitted session" -> "waiting-staged","a retired generation of an admitted session" -> "waiting-retired","a replaced generation of an admitted session" -> "waiting-replaced",
        "a session of an owner the reader may not read" -> "unread","a tombstone" -> "gone","a session without a published generation" -> "unpublished").map((kind,key) => kind -> pieces(key).toSet))
    // What the fixture is: the lists as planted, each labelled as its search row; the published generations.
    assertEquals((count(s,"SELECT count(*) FROM ch_search_words w JOIN ch_search_chunks sc ON sc.id=w.id AND sc.profile=w.profile WHERE w.profile=?",other.profile),planted.relabelled.size,planted.hidden.values.map(_.size).toList,
      count(s,"SELECT count(*) FROM ch_sources WHERE published IS NOT NULL"),count(s,"SELECT count(*) FROM ch_search_words w WHERE w.words @@ websearch_to_tsquery('english','wide')")),
      (waitingRows.filterNot(_.own).map(_.pieces.size).sum+3,3,List(2,2,2,2,2,2),publishedSessions+1+6,9+12))
    planted
  }
}

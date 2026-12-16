package chronicle

import chronicle.api.*
import io.circe.Json
import java.sql.ResultSet
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Try

/** The exact ranking of the admitted sessions' pieces in a space of the form `text`, where the retrieval ranks the
  * set as a set ([[StoredVector.Text.ranked]], the statement of way `Sessions` of [[PieceRetrieval]]): the rows of
  * the leg, executed, against an oracle that this suite computes from its own plan of the fixture.
  *
  * ''The fixture'' ([[plant]]), by SQL, made once: every piece lies at a level of angle from the query's vector,
  * [[step]] rad from the next, and the pieces of one level have one vector, so that they lie at one distance
  * exactly, whatever a stored form rounds. Every stored vector is of length one but those of one group, which are
  * four times and twice as long ([[lengthOf]]): the level says the angle, and so the cosine distance, of every
  * piece, and the distance in space and the inner product of those pieces say another order. The plan (each
  * piece's id, session, place, owner, project and level) is read back from the planting's own table, and a case of
  * its own holds that the stored distances are what the plan says: one distance a level, farther with each level.
  *
  * ''The oracle'' ([[expected]]): the pieces of the project's sessions that the reader may read, without a piece
  * that a case has taken the reference from, in the order of level, session, place and id, cut at the window. It
  * reads no stored vector and no statement of the product. The order of two ids is PostgreSQL's order of the type
  * `uuid`, which is the order of their texts.
  *
  * A piece without a reference is a state that the fixtures' own invariant of a text space refuses at a case's
  * end ([[TextVectorInvariant]]), so the cases that need one take the reference away for their reads and give it
  * back ([[withoutReference]]), as PieceRetrievalTest's case of a lost reference does.
  *
  * ''The floor of working memory'' ([[SemanticLeg.underSetMemory]]): two more cases, one through each door on a
  * pool of this suite's own ([[Watched]]) and over sessions published as the product publishes them, hold which
  * `work_mem` is in force when a door sends its exact ranking and when it sends a walk of the index, and at the
  * commit. The value is read on the door's own connection by a statement of this suite, at the moment the door
  * prepares each of its statements; which of those is the ranking is told by the retrieval's own builder.
  *
  * No case asks anything of a plan, of a statement's text or of a time. PostgreSQL only: the statement is this
  * store's, of this form. */
class ExactSetRankingTest extends munit.FunSuite {
  override val munitTimeout=20.minutes
  private val east=List(1.0,0.0,0.0)
  private val window=SearchPolicy.candidatesPerLeg
  private val roomy="64MB"
  private val tight="4MB"
  /** The angle of level 0 from the query's vector, and the angle between two levels: far more than a stored form
    * rounds a vector by. */
  private val first=0.20
  private val step=0.05
  private val semantic=PieceText(SearchMode.Semantic,east,None,WordReach.Embedded,Nil)
  private def project(name: String): SearchFilter = SearchFilter(None,None,None,None,Nil).copy(project=Some(name))
  private def uuid(r: ResultSet,column: Int): UUID = r.getObject(column,classOf[UUID])

  // ---- The fixture ----

  /** A group of sessions: `sessions` sessions of `owner` in `project`, `pieces` pieces each. */
  private final case class Group(owner: String,project: String,sessions: Int,pieces: Int)
  /** The groups, by their number `g`. Reader `a` reads its own sessions and those of `b`, who shares with it;
    * nothing of `c`.
    *
    *  - 0, `c` in `thousand`: 30 pieces that the reader may not read, at level 0, nearer than every other piece.
    *  - 1, `tied`: 1,600 pieces, each of a text of its own. Of each session's 200 the first 50 lie at level 1, the
    *    next 140 at level 2 and the last 10 at level 3: 400 pieces, then 1,120 at one distance, across which the
    *    window ends, in eight sessions.
    *  - 2, `same`: 60 pieces of four texts, fifteen pieces a text, in three sessions.
    *  - 3 and 4, `twin`: the same ten texts under owner `a` (levels 1 to 3) and under owner `b` (levels 6 to 8):
    *    one key, two owners, two vectors.
    *  - 5, `bare`: twelve pieces; a case takes the reference of the first of them, which no piece of the set lies
    *    nearer than, for its reads ([[withoutReference]]).
    *  - 6, `thousand`: exactly 1,000 pieces. 7, `thousand1`: 1,001.
    *  - 8, `large`: 90,000 pieces of 2,000 texts, 4,500 of them at the nearest level. Its references, three narrow
    *    columns a piece, do not fit in 4 MB of working memory, and neither do the rows that are sorted.
    *  - 9, `lengths`: 1,200 pieces, each of a text of its own, at three levels of their own. Of each session's
    *    300 the first 150 lie at level 21 with a stored vector of length 4, the next 100 at level 22 with one of
    *    length 1 and the last 50 at level 23 with one of length 2: 600, 400 and 200 pieces in four sessions. By
    *    the angle the window is the 600 and the 400. In space the 400 are the nearest, then the 200, then the
    *    600; by the inner product the 600 come first, then the 200, then the 400: either order has the 200 in
    *    its first 1,000. */
  private val groups=List(Group("c","thousand",1,30),Group("a","tied",8,200),Group("a","same",3,20),Group("a","twin",2,10),Group("b","twin",2,10),Group("a","bare",1,12),
    Group("a","thousand",5,200),Group("a","thousand1",7,143),Group("a","large",90,1000),Group("a","lengths",4,300))
  /** The level of a piece, in SQL over its group `g`, its session `n` and its place `o`. */
  private val levelOf="""CASE g WHEN 0 THEN 0 WHEN 1 THEN CASE WHEN o<50 THEN 1 WHEN o<190 THEN 2 ELSE 3 END WHEN 2 THEN 1+o%4 WHEN 3 THEN 1+o%3 WHEN 4 THEN 6+o%3
    WHEN 5 THEN 1+o%5 WHEN 6 THEN 1+o%9 WHEN 7 THEN 1+o%9 WHEN 9 THEN CASE WHEN o<150 THEN 21 WHEN o<250 THEN 22 ELSE 23 END ELSE 1+((n*1000+o)%2000)%20 END"""
  /** The length of a piece's stored vector, in SQL over its group `g` and its place `o`: one, but in the group
    * `lengths`. The lengths are powers of two, which a stored form rounds as it rounds the vector of length one.
    * A vector of another length than one is data that the space's vector table takes (its check asks for a length
    * above zero); the fixture writes it there itself, before the references are made, since the fixture's way to
    * the form's vectors brings every vector to length one ([[PostgresAdapter.settled]]). */
  private val lengthOf="""CASE WHEN g=9 THEN CASE WHEN o<150 THEN 4 WHEN o<250 THEN 1 ELSE 2 END ELSE 1 END"""
  /** The text of a piece, in SQL: pieces of one text of an owner have one level ([[levelOf]]), since the first of
    * them gives the owner's vector of the text ([[PostgresAdapter.settled]]). */
  private val textOf="""CASE g WHEN 2 THEN 'same text '||(o%4) WHEN 3 THEN 'twin text '||o WHEN 4 THEN 'twin text '||o WHEN 8 THEN 'large text '||((n*1000+o)%2000) ELSE 'own text '||place END"""
  private val plantedAtOnce=1000L
  private final case class Planned(id: UUID,session: UUID,ordinal: Int,owner: String,project: String,level: Int)
  /** The plan as it was planted, the piece of `bare` that a case takes the reference from, and each piece's stored
    * distance from the query's vector and the length of its stored vector. */
  private final case class Fixture(plan: List[Planned],lost: UUID,distances: Map[UUID,Double],lengths: Map[UUID,Double])

  private def stored(s: PostgresStore): StoredVector.Text = PostgresAdapter.stored(s.db,s.config) match {
    case text: StoredVector.Text => text
    case other => fail(s"the store's space is of the form ${other.form}")
  }
  private def plant(s: PostgresStore): Fixture = {
    s.share("b","a")
    val base=Fixtures.snapshot()
    val metadata=Wire.encode(Metadata.codecJson,base.metadata.copy(tags=Nil)).noSpaces
    val source=Wire.encode(SourceIdentity.codecJson,base.source).noSpaces
    val chunk=Wire.encode(Chunk.codecJson,Chunk(new UUID(0,0),new UUID(0,0),"","",Nil,Nil,0.0)).noSpaces
    val listed=groups.zipWithIndex.map((group,index) => s"($index,'${group.owner}','${group.project}',${group.sessions},${group.pieces})").mkString(",")
    val total=groups.map(group => group.sessions*group.pieces).sum
    s.db.transaction { c =>
      Sql.exec(c,s"""CREATE TABLE exact_set_plan AS SELECT g,n,o,place,owner,project,md5('exact-set-source-'||g||'-'||n)::uuid AS sid,md5('exact-set-generation-'||g||'-'||n)::uuid AS gid,
          md5('exact-set-chunk-'||place)::uuid AS cid,$levelOf AS level,$textOf AS words,$lengthOf AS vlen
        FROM (SELECT g,n,o,owner,project,row_number() OVER(ORDER BY g,n,o) AS place FROM (VALUES $listed) grp(g,owner,project,sessions,pieces) CROSS JOIN LATERAL generate_series(0,sessions-1) n CROSS JOIN LATERAL generate_series(0,pieces-1) o) numbered""")
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone) SELECT DISTINCT sid,owner,'exact-set-'||g||'-'||n,1,gid,false FROM exact_set_plan")
      Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT DISTINCT sid,1,'{}'::jsonb FROM exact_set_plan")
      Sql.exec(c,"""INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count)
        SELECT DISTINCT sid,1,jsonb_set(jsonb_set(?::jsonb,'{title}',to_jsonb('exact set '||g||' '||n)),'{project}',to_jsonb(project)),?::jsonb,'Quiescent',false,1 FROM exact_set_plan""",metadata,source)
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,retired) SELECT DISTINCT gid,sid,1,?,'ContextAwareProblems',false FROM exact_set_plan",s.config.profile)
    }
    // The pieces, `plantedAtOnce` places a transaction, as PieceArchive plants its own: a search row of the form
    // text is written without a vector, and the form's vectors and references are made from the chunks' vectors.
    val text=stored(s)
    val (plan,lost)=try {
      (1L to total.toLong by plantedAtOnce).foreach { from =>
        s.db.transaction { c =>
          Sql.exec(c,s"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
            SELECT cid,gid,?::jsonb||jsonb_build_object('id',cid,'sessionId',sid,'text',words),''::tsvector,ARRAY[cos(($first+$step*level)::float8),sin(($first+$step*level)::float8),0::float8]::vector,o FROM exact_set_plan WHERE place>=? AND place<? ORDER BY place""",chunk,from,from+plantedAtOnce)
          Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,NULL::vector,ch.ordinal FROM exact_set_plan f JOIN ch_chunks ch ON ch.id=f.cid JOIN ch_generations g ON g.id=ch.generation WHERE f.place>=? AND f.place<? ORDER BY f.place",from,from+plantedAtOnce)
          // The vectors of another length than one, under the key that the form gives their texts: the form's
          // vectors of the other texts, and every reference, are made after them and leave them as they are.
          Sql.exec(c,s"""INSERT INTO ${text.vectors}(owner,text_key,embedding)
            SELECT owner,sha256(convert_to(words,'UTF8')),ARRAY[vlen*cos(($first+$step*level)::float8),vlen*sin(($first+$step*level)::float8),0::float8]::${text.parameter}
            FROM exact_set_plan WHERE vlen<>1 AND place>=? AND place<?""",from,from+plantedAtOnce)
          PostgresAdapter.settled(c,s.config)
        }
      }
      s.db.transaction { c =>
        (Sql.rows(c,"SELECT cid,sid,o,owner,project,level FROM exact_set_plan ORDER BY place")(r => Planned(uuid(r,1),uuid(r,2),r.getInt(3),r.getString(4),r.getString(5),r.getInt(6))),
          Sql.one(c,"SELECT cid FROM exact_set_plan WHERE g=5 AND n=0 AND o=0")(uuid(_,1)).get)
      }
    } finally s.db.transaction { c => Sql.exec(c,"DROP TABLE IF EXISTS exact_set_plan"); () }
    val read=s.db.transaction { c =>
      Sql.exec(c,"ANALYZE")
      Sql.rows(c,s"SELECT r.chunk,${text.distance("v.embedding")},l2_norm(v.embedding) FROM ${text.pieces} r JOIN ${text.vectors} v ON v.owner=r.owner AND v.text_key=r.text_key",PostgresSearch.queryVector(text,east,s.config))(r => (uuid(r,1),r.getDouble(2),r.getDouble(3)))
    }
    assertEquals((plan.size,plan.map(_.id).toSet.size,s.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_search_chunks")(_.getInt(1)).get)),(total,total,total),"the fixture's pieces and search rows")
    Fixture(plan,lost,read.map((id,distance,_) => id -> distance).toMap,read.map((id,_,length) => id -> length).toMap)
  }
  /** The cases of the one fixture, which is made at the first of them that runs; each is reported by itself. */
  private def cases(checks: (String,(PostgresStore,Fixture) => Unit)*): Unit = {
    lazy val outcomes: Try[Map[String,Try[Unit]]] = Try {
      var results=Map.empty[String,Try[Unit]]
      PostgresAdapter.database(Fixtures.config(),SpaceForm.Text) { s =>
        val made=plant(s)
        checks.foreach((name,check) => results+=name -> Try(check(s,made)))
      }
      results
    }
    checks.foreach((name,_) => test(name) { outcomes.get.getOrElse(name,fail("the fixture did not reach this case")).get })
  }

  // ---- The oracle, and the leg ----

  /** Whether reader `a` may read a session of `owner`. */
  private def readable(owner: String): Boolean = owner!="c"
  /** The pieces of `project` that reader `a` is admitted to and that have a vector, nearest first and then in the
    * order of the tie-break; `without`: the pieces that have no reference while the case reads. */
  private def admitted(f: Fixture,project: String,without: Set[UUID]=Set.empty): List[Planned] =
    f.plan.filter(piece => piece.project==project && readable(piece.owner) && !without(piece.id)).sortBy(piece => (piece.level,piece.session.toString,piece.ordinal,piece.id.toString))
  private def expected(f: Fixture,project: String,without: Set[UUID]=Set.empty): List[UUID] = admitted(f,project,without).take(window).map(_.id)
  /** `work` while the piece `f.lost` has no reference: its reference is deleted before and written again after,
    * whatever `work` ends with. The vector of its text stays (no other piece has that text), as it stays in the
    * product until the erasure that the deletion queued. */
  private def withoutReference[A](s: PostgresStore,f: Fixture)(work: => A): A = {
    val text=stored(s)
    val (owner,key)=s.db.transaction(c => Sql.one(c,s"DELETE FROM ${text.pieces} WHERE chunk=? RETURNING owner,encode(text_key,'hex')",f.lost)(r => (r.getString(1),r.getString(2))).getOrElse(fail("the piece had no reference to take")))
    try work finally s.db.transaction { c => Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) VALUES(?,?,decode(?,'hex'))",f.lost,owner,key); () }
  }
  private def statement(s: PostgresStore,name: String): SearchStatement =
    new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production).candidates(s.search.admitted("a",project(name),None),semantic,stored(s),VectorWay.Sessions)
  /** The select that a case reads after the statement's relations: the rows of the leg, and the candidates with
    * their vector rank, which the fusion gives by the distance and the tie-break. */
  private val rows="SELECT 0,id,0::bigint FROM ann UNION ALL SELECT 1,id,vr::bigint FROM scored"
  /** What a case holds of an execution: the ids of the leg's rows, sorted as texts (a row twice stands twice), and
    * the candidates in the order of their vector rank. */
  private final case class Leg(rows: List[String],ranked: List[UUID])
  private def leg(read: List[(Int,UUID,Long)]): Leg = Leg(read.collect { case (0,id,_) => id.toString }.sorted,read.collect { case (1,id,rank) => rank -> id }.sortBy(_._1).map(_._2))
  private def wanted(ids: List[UUID]): Leg = Leg(ids.map(_.toString).sorted,ids)
  private def row(r: ResultSet): (Int,UUID,Long) = (r.getInt(1),uuid(r,2),r.getLong(3))
  /** The leg of reader `a` under the filter of `project`, executed as a read sends it (the driver's prepared
    * statement, planned with its values), under `memory` of `work_mem` in the read's transaction. */
  private def executed(s: PostgresStore,name: String,memory: String=roomy): Leg = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    SemanticLeg.configure(c,SemanticLegBudget.production)
    val built=statement(s,name)
    leg(Sql.rows(c,built.sql+" "+rows,built.args*)(row))
  }
  /** The same leg as a named statement of the case's own session whose parameters have the types that the driver
    * declares for the product's values, executed under `plan_cache_mode = force_generic_plan`: planned without its
    * values. What it shows is the answer under such a plan, not the plan. */
  private def withoutValues(s: PostgresStore,name: String,memory: String=roomy): Leg = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    SemanticLeg.configure(c,SemanticLegBudget.production)
    val built=statement(s,name)
    val parts=(built.sql+" "+rows).split("\\?",-1)
    assertEquals(parts.size-1,built.args.size,"one bound value a parameter")
    def declared(value: Sql.Param): String = value match { case _: String => "character varying"; case _: Int => "integer"; case _: Long => "bigint"; case _: Boolean => "boolean"; case _: UUID => "uuid" }
    def constant(value: Sql.Param): String = value match { case text: String => "'"+text.replace("'","''")+"'"; case id: UUID => s"'$id'"; case other => other.toString }
    Sql.exec(c,s"PREPARE exact_set_case(${built.args.map(declared).mkString(",")}) AS "+parts.head+parts.tail.zipWithIndex.map((part,index) => s"$$${index+1}$part").mkString)
    try {
      Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
      leg(Sql.rows(c,s"EXECUTE exact_set_case(${built.args.map(constant).mkString(",")})")(row))
    } finally { Sql.exec(c,"DEALLOCATE exact_set_case"); () }
  }
  private def counted(s: PostgresStore,name: String): Long = {
    val count=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production).count(s.search.admitted("a",project(name),None),stored(s))
    s.db.transaction(c => Sql.one(c,count.sql,count.args*)(_.getLong(1)).get)
  }

  cases(
    "the fixture: the pieces of a level lie at one stored distance from the query's vector, the distance of the level's angle, and a higher level lies farther" -> { (s,f) =>
      val byLevel=f.plan.groupBy(_.level).view.mapValues(_.map(piece => f.distances.getOrElse(piece.id,fail(s"no stored distance of ${piece.id}"))).distinct).toList.sortBy(_._1)
      assertEquals(byLevel.map((level,distances) => level -> distances.size),byLevel.map((level,_) => level -> 1),"one distance a level")
      val distances=byLevel.map((level,found) => level -> found.head)
      assert(distances.zip(distances.drop(1)).forall { case ((_,nearer),(_,farther)) => farther-nearer>0.005 },s"a higher level lies farther: $distances")
      assert(distances.forall((level,distance) => math.abs(distance-(1-math.cos(first+step*level)))<0.002),s"the distance of the level's angle: $distances")
      assertEquals((byLevel.map(_._1),f.distances.size),((0 to 23).toList,f.plan.size))
    },
    "a tie across the cut: where 1,120 pieces of eight sessions lie at one distance behind 400 nearer ones, the leg has the 400 and the first 600 of the tie in the order of session, place and id" -> { (s,f) =>
      val all=admitted(f,"tied")
      assertEquals((all.size,all.count(_.level==1),all.count(_.level==2),all(window-1).level,all(window).level),(1600,400,1120,2,2),"the fixture")
      val tie=all.filter(_.level==2)
      assert(tie.take(600).map(_.id).toSet!=tie.sortBy(_.id.toString).take(600).map(_.id).toSet && tie.take(600).map(_.session).distinct.size==5,"the fixture: the order of the ids alone cuts the tie otherwise, and the cut falls inside a session")
      assertEquals(executed(s,"tied"),wanted(expected(f,"tied")))
    },
    "several pieces of one text: each of the fifteen pieces of each of four texts is a row of the leg, once, at its text's distance" -> { (s,f) =>
      assertEquals((admitted(f,"same").size,admitted(f,"same").groupBy(_.level).view.mapValues(_.size).toMap),(60,Map(1 -> 15,2 -> 15,3 -> 15,4 -> 15)),"the fixture")
      assertEquals(s.db.transaction(c => Sql.one(c,s"SELECT count(DISTINCT r.text_key) FROM ${stored(s).pieces} r WHERE r.chunk=ANY(?::uuid[])",admitted(f,"same").map(_.id).mkString("{",",","}"))(_.getInt(1)).get),4,"the fixture: four keys")
      assertEquals(executed(s,"same"),wanted(expected(f,"same")))
    },
    "two owners of one text: where the reader reads the same ten texts under its own name and under a sharing owner's, each piece is a row once, at its own owner's vector" -> { (s,f) =>
      val all=admitted(f,"twin")
      assertEquals((all.size,all.filter(_.owner=="a").map(_.level).max,all.filter(_.owner=="b").map(_.level).min),(40,3,6),"the fixture")
      assertEquals(s.db.transaction(c => Sql.one(c,s"SELECT count(*),count(DISTINCT r.text_key),count(DISTINCT (r.owner,r.text_key)) FROM ${stored(s).pieces} r WHERE r.chunk=ANY(?::uuid[])",all.map(_.id).mkString("{",",","}"))(r => (r.getInt(1),r.getInt(2),r.getInt(3))).get),
        (40,10,20),"the fixture: ten keys, each under two owners")
      assertEquals(executed(s,"twin"),wanted(expected(f,"twin")))
    },
    "a piece without a vector: with its reference the first piece of its set is the first row of the leg; while it has none it is counted with the set and is no row of the leg, which has the eleven others" -> { (s,f) =>
      val whole=expected(f,"bare")
      assertEquals((whole.size,whole.head,admitted(f,"bare",Set(f.lost)).size),(12,f.lost,11),"the fixture")
      assertEquals(executed(s,"bare"),wanted(whole),"with its reference")
      withoutReference(s,f) {
        assertEquals(counted(s,"bare"),12L,"the count, without the reference")
        assertEquals(executed(s,"bare"),wanted(expected(f,"bare",Set(f.lost))),"without the reference")
      }
      assertEquals(executed(s,"bare"),wanted(whole),"with its reference again")
    },
    "a set of exactly 1,000 pieces is the leg, in the order of distance, session, place and id; of a set of 1,001 the leg has all but the last in that order" -> { (s,f) =>
      assertEquals((admitted(f,"thousand").size,admitted(f,"thousand1").size),(window,window+1),"the fixture")
      assertEquals(executed(s,"thousand"),wanted(expected(f,"thousand")))
      assertEquals(executed(s,"thousand1"),wanted(expected(f,"thousand1")))
      assertEquals(executed(s,"thousand1").rows.toSet,admitted(f,"thousand1").map(_.id.toString).toSet-admitted(f,"thousand1").last.id.toString)
    },
    "a session that the reader may not read: its thirty pieces, of the filter's project and nearer than every piece of the reader, are no rows of the leg" -> { (s,f) =>
      val hidden=f.plan.filter(piece => piece.project=="thousand" && !readable(piece.owner))
      assertEquals((hidden.size,hidden.map(piece => f.distances(piece.id)).max<admitted(f,"thousand").map(piece => f.distances(piece.id)).min),(30,true),"the fixture")
      val found=executed(s,"thousand")
      assertEquals((found.rows.toSet.intersect(hidden.map(_.id.toString).toSet),found),(Set.empty[String],wanted(expected(f,"thousand"))))
    },
    "planned without its values: the leg as a named statement under plan_cache_mode = force_generic_plan in the case's session has the rows that it has planned with them, for each set of the cases above" -> { (s,f) =>
      for(name <- List("tied","same","twin","bare","thousand","thousand1")) {
        val found=withoutValues(s,name)
        assertEquals(found,wanted(expected(f,name)),name)
        assertEquals(found,executed(s,name),name)
      }
      withoutReference(s,f) {
        val found=withoutValues(s,"bare")
        assertEquals(found,wanted(expected(f,"bare",Set(f.lost))),"bare, without the reference")
        assertEquals(found,executed(s,"bare"),"bare, without the reference")
      }
    },
    "little working memory: the leg of a set of 90,000 pieces, whose references and whose sorted rows 4 MB of work_mem do not hold, has under 4 MB the rows that it has under 64 MB, the oracle's, planned with its values and without them" -> { (s,f) =>
      val all=admitted(f,"large")
      assertEquals((all.size,all.count(_.level==1),all.take(window).map(_.session).distinct.size),(90000,4500,20),"the fixture")
      val want=wanted(expected(f,"large"))
      val (little,much)=(executed(s,"large",tight),executed(s,"large",roomy))
      assertEquals(little,want,tight)
      assertEquals(much,want,roomy)
      assertEquals(little,much)
      assertEquals(withoutValues(s,"large",tight),want,s"$tight, without its values")
    },
    "vectors of different lengths: where the 600 pieces nearest by the angle have stored vectors four times as long as the 400 behind them, and the 200 farthest twice as long, the leg has the 600 and the 400, the nearest by the cosine distance, in the order of distance, session, place and id; the nearest in space and those of the largest inner product are other pieces" -> { (s,f) =>
      val all=admitted(f,"lengths")
      // The fixture, from what is stored: the three levels, and the length of each level's vectors.
      assertEquals(all.groupBy(_.level).view.mapValues(pieces => (pieces.size,pieces.map(piece => math.round(f.lengths(piece.id)*100)).distinct)).toMap,Map(21 -> (600,List(400L)),22 -> (400,List(100L)),23 -> (200,List(200L))),"the fixture")
      // What another distance would keep, from the planted angles and the stored lengths: the first 1,000 by the
      // distance in space, and by the inner product, largest first, each with the tie's order. The three levels'
      // values lie far apart; they are compared in millionths.
      def angle(piece: Planned): Double = first+step*piece.level
      def kept(by: Planned => Double): Set[UUID] = all.sortBy(piece => (math.round(by(piece)*1000000),piece.session.toString,piece.ordinal,piece.id.toString)).take(window).map(_.id).toSet
      val inSpace=kept(piece => { val length=f.lengths(piece.id); math.sqrt(length*length-2*length*math.cos(angle(piece))+1) })
      val byProduct=kept(piece => -f.lengths(piece.id)*math.cos(angle(piece)))
      val want=expected(f,"lengths")
      assertEquals((want.size,want.toSet.diff(inSpace).size,want.toSet.diff(byProduct).size),(window,200,200),"the fixture: of the window by the angle, the pieces that the window in space has not, and that the window by the inner product has not")
      assertEquals(want.toSet,all.filter(_.level<=22).map(_.id).toSet,"the fixture: the window by the angle is the 600 and the 400")
      assertEquals(executed(s,"lengths"),wanted(want))
    })

  // ---- The floor of the ranking's working memory, through each door ----

  /** What a door did in an open transaction: a statement that it prepared, or the commit (`sql` empty), and the
    * `work_mem` in force at that moment. */
  private final case class Seen(sql: String,memory: String)
  /** Connections of sessions with `memory` of `work_mem` that read the value in force, by a statement of this
    * suite's own on the same connection, whenever the pool's user prepares a statement in an open transaction and
    * before it commits one. Nothing is read where no transaction is open: the first statement of a transaction is
    * the pool's own. */
  private final class Watched(memory: String) extends ponygirls.runtime.JdbcConnectionFactory {
    private val seen=new java.util.concurrent.ConcurrentLinkedQueue[Seen]()
    private def inForce(c: java.sql.Connection): Option[String] =
      Option.when(c.unwrap(classOf[org.postgresql.core.BaseConnection]).getTransactionState==org.postgresql.core.TransactionState.OPEN) {
        scala.util.Using.resource(c.createStatement())(statement => scala.util.Using.resource(statement.executeQuery("SELECT current_setting('work_mem')")) { r => r.next(); r.getString(1) })
      }
    def open(url: String,properties: java.util.Properties): java.sql.Connection = {
      val own=new java.util.Properties(); own.putAll(properties); own.setProperty("options",s"-c work_mem=$memory")
      val c=java.sql.DriverManager.getConnection(url,own)
      java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[java.sql.Connection]),new java.lang.reflect.InvocationHandler {
        def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
          val args=Option(raw).getOrElse(Array.empty[AnyRef])
          method.getName match {
            case "prepareStatement" => args.headOption.foreach { case sql: String => inForce(c).foreach(value => seen.add(Seen(sql,value))); case _ => () }
            case "commit" => inForce(c).foreach(value => seen.add(Seen("",value)))
            case _ => ()
          }
          try method.invoke(c,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        }
      }).asInstanceOf[java.sql.Connection]
    }
    /** What was seen since the last call. */
    def taken(): List[Seen] = Iterator.continually(seen.poll()).takeWhile(_!=null).toList
  }
  /** Both doors as the service builds them, on a pool of sessions with `memory` of `work_mem`. */
  private final class Doors(s: PostgresStore,memory: String) extends AutoCloseable {
    private val watched=new Watched(memory)
    private val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),watched)
    private val archive=new PostgresArchive(db,s.config)
    val agents: PostgresSearch = new PostgresSearch(db,archive,s.config,SemanticLegBudget.production,LexicalRanking.production)
    val web: PostgresArchiveIndex = new PostgresArchiveIndex(db,archive,s.config,SemanticLegBudget.production,LexicalRanking.production)
    /** `read`'s answer and what the pool saw of it, in order. */
    def seen[A](read: => A): (A,List[Seen]) = { watched.taken(); val result=read; (result,watched.taken()) }
    def close(): Unit = db.close()
  }
  private def doors[A](s: PostgresStore,memory: String)(run: Doors => A): A = { val opened=new Doors(s,memory); try run(opened) finally opened.close() }
  /** PostgreSQL's least `work_mem`, and a value above the floor. */
  private val least="64kB"
  private val more="128MB"

  /** Three sessions of reader `a`, three pieces each, published as the product publishes: one in the project
    * `main`, two in `other`. */
  private final case class Published(main: UUID,others: List[UUID])
  private def publish(s: PostgresStore,title: String,name: String,theta: Double): UUID = {
    val base=Fixtures.snapshot()
    val messages=List("a copper kettle","a pipe of copper","plain words").zipWithIndex.map((text,index) => Message(s"m$index",None,"user",s"$title: $text",None,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    val request=base.copy(metadata=base.metadata.copy(title=title,project=Some(name),tags=Nil),messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val session=s.postgres.ingest("a",request).sessionId
    val claim=Iterator.continually(s.postgres.claim(Set(s.config.profile),ClaimScope.Owner("a"),300)).take(4).takeWhile(_.isDefined).flatten.find(_.sessionId==session).getOrElse(fail(s"no job of $session to claim"))
    val pieces=Fragments.split(request.messages).zipWithIndex.map { (chunk,index) =>
      val angle=theta+0.01*index
      IndexedChunk(chunk.copy(sessionId=session),List(math.cos(angle),math.sin(angle)*math.cos(index*2.399),math.sin(angle)*math.sin(index*2.399)))
    }
    assert(s.postgres.publish(claim,pieces),s"the publication of $title")
    session
  }
  private def published(s: PostgresStore): Published = Published(publish(s,"main notes","main",0.2),List(publish(s,"other notes","other",0.3),publish(s,"more notes","other",0.4)))
  /** The cases of the doors, over one state of their own, made at the first of them that runs. */
  private def atDoors(checks: (String,(PostgresStore,Published) => Unit)*): Unit = {
    lazy val outcomes: Try[Map[String,Try[Unit]]] = Try {
      var results=Map.empty[String,Try[Unit]]
      PostgresAdapter.database(Fixtures.config(),SpaceForm.Text) { s =>
        val made=published(s)
        checks.foreach((name,check) => results+=name -> Try(check(s,made)))
      }
      results
    }
    checks.foreach((name,_) => test(name) { outcomes.get.getOrElse(name,fail("the fixture did not reach this case")).get })
  }
  /** What one door does in a session with the least `work_mem` and in one with more than the floor. `ask(d,under)`:
    * the door's read, under the project `main` or under no filter. `built(d,under,way)`: the text that the
    * retrieval builds for that read's leg in `way`, which the door's own statement begins with. `shown`: an
    * answer's total and its sessions in order. */
  private def floorAt[A](s: PostgresStore,f: Published,door: String)(ask: (Doors,Boolean) => A)(built: (Doors,Boolean,VectorWay) => String)(shown: A => (Long,List[UUID])): Unit = {
    val answers=for((session,floored) <- List(least -> SemanticLegBudget.exactSetWorkMemory,more -> more)) yield doors(s,session) { d =>
      val clue=s"$door, a session with $session of work_mem"
      // Under the filter: the set is counted and ranked exactly, and no walk is sent.
      val (underFilter,sent)=d.seen(ask(d,true))
      val exact=built(d,true,VectorWay.Sessions)
      val at=sent.indexWhere(_.sql.startsWith(exact))
      assertEquals(sent.filter(_.sql.startsWith(exact)).map(_.memory),List(floored),s"$clue: the exact ranking is sent once, and the work_mem in force when it is sent")
      assert(!sent.exists(_.sql.startsWith(built(d,true,VectorWay.Index))),s"$clue: no walk of the index is sent under the filter")
      assertEquals(sent.take(at).map(_.memory).distinct,List(session),s"$clue: the work_mem in force at what the transaction sent before the ranking")
      val after=sent.drop(at+1)
      assertEquals(after.find(_.sql.isEmpty).map(_.memory),Some(session),s"$clue: the work_mem in force at the commit of the transaction that ranked")
      assertEquals(after.drop(1).map(_.memory).distinct,List(session),s"$clue: after the ranking one statement, which gives the value back, is sent under the ranking's value, and whatever follows under the session's")
      // Under no filter: the walk of the index, and nothing of its request under another value than the session's.
      val (unfiltered,walked)=d.seen(ask(d,false))
      val walk=built(d,false,VectorWay.Index)
      assert(walked.exists(_.sql.startsWith(walk)) && !walked.exists(_.sql.startsWith(built(d,false,VectorWay.Sessions))),s"$clue: under no filter the walk is sent and no exact ranking")
      assertEquals(walked.filter(_.sql.startsWith(walk)).map(_.memory).distinct,List(session),s"$clue: the work_mem in force when the walk is sent")
      assertEquals(walked.map(_.memory).distinct,List(session),s"$clue: the work_mem in force at everything that a search which walks sends")
      assertEquals(shown(underFilter)._2,List(f.main),s"$clue: the sessions under the filter")
      assertEquals(shown(unfiltered)._2.toSet,(f.main::f.others).toSet,s"$clue: the sessions under no filter")
      (shown(underFilter),shown(unfiltered))
    }
    assertEquals(answers.head,answers.last,s"$door: the answers of the session with $least and of the session with $more")
  }
  private def module(s: PostgresStore): PieceRetrieval = new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production)
  private val noFilter=SearchFilter(None,None,None,None,Nil)

  atDoors(
    "the agents' door: in a session with PostgreSQL's least work_mem a search by meaning under a filter sends its exact ranking under the floor and its transaction has the session's value again after it, to its commit; a search under no filter walks the index under the session's own value; a session with more than the floor keeps what it has; and the answers of the two sessions are the same" -> { (s,f) =>
      def asked(under: Boolean): SearchQuery = SearchQuery("copper",SearchMode.Semantic,if(under) project("main") else noFilter,100,0)
      floorAt(s,f,"the agents' door")((d,under) => d.agents.search("a",asked(under),Some(east)))((d,under,way) =>
        module(s).candidates(d.agents.admitted("a",asked(under).filter,None),semantic,stored(s),way).sql)(result => (result.total.toLong,result.hits.map(_.session.id)))
    },
    "the web's door: in a session with PostgreSQL's least work_mem a clause by meaning under a field sends its exact ranking under the floor and its transaction has the session's value again after it, to its commit; a clause under no field walks the index under the session's own value; a session with more than the floor keeps what it has; and the answers of the two sessions are the same" -> { (s,f) =>
      def card(under: Boolean): ArchiveQuery = ArchiveQuery(if(under) "mode:semantic project:main copper" else "mode:semantic copper",ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
      def clause(under: Boolean): ArchiveClause = ArchiveClauses.route(card(under),ArchiveExpression.parse(card(under).expression)) match {
        case ClauseRoute.Clauses(List(one)) => one
        case other => fail(s"the fixture: not one clause: $other")
      }
      assertEquals((clause(true).text,clause(false).text,clause(true).excluded.size+clause(false).excluded.size),("copper","copper",0),"the fixture")
      floorAt(s,f,"the web's door") { (d,under) =>
        val parsed=ArchiveExpression.parse(card(under).expression)
        d.web.sourceSearch("a",card(under),parsed,SearchTexts.of(card(under),parsed).map(ArchiveVector(_,east)),ReadBudget.unrestricted)
      }((d,under,way) => module(s).candidates(d.web.admitted("a",clause(under).filter),semantic,stored(s),way).sql)(found => (found.page.total,found.page.rows.map(_.head.id)))
    })
}

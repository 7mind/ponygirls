package chronicle

import chronicle.api.*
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
  * exactly, whatever a stored form rounds. The plan (each piece's id, session, place, owner, project and level) is
  * read back from the planting's own table, and a case of its own holds that the stored distances are what the
  * plan says: one distance a level, farther with each level.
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
    *    columns a piece, do not fit in 4 MB of working memory, and neither do the rows that are sorted. */
  private val groups=List(Group("c","thousand",1,30),Group("a","tied",8,200),Group("a","same",3,20),Group("a","twin",2,10),Group("b","twin",2,10),Group("a","bare",1,12),
    Group("a","thousand",5,200),Group("a","thousand1",7,143),Group("a","large",90,1000))
  /** The level of a piece, in SQL over its group `g`, its session `n` and its place `o`. */
  private val levelOf="""CASE g WHEN 0 THEN 0 WHEN 1 THEN CASE WHEN o<50 THEN 1 WHEN o<190 THEN 2 ELSE 3 END WHEN 2 THEN 1+o%4 WHEN 3 THEN 1+o%3 WHEN 4 THEN 6+o%3
    WHEN 5 THEN 1+o%5 WHEN 6 THEN 1+o%9 WHEN 7 THEN 1+o%9 ELSE 1+((n*1000+o)%2000)%20 END"""
  /** The text of a piece, in SQL: pieces of one text of an owner have one level ([[levelOf]]), since the first of
    * them gives the owner's vector of the text ([[PostgresAdapter.settled]]). */
  private val textOf="""CASE g WHEN 2 THEN 'same text '||(o%4) WHEN 3 THEN 'twin text '||o WHEN 4 THEN 'twin text '||o WHEN 8 THEN 'large text '||((n*1000+o)%2000) ELSE 'own text '||place END"""
  private val plantedAtOnce=1000L
  private final case class Planned(id: UUID,session: UUID,ordinal: Int,owner: String,project: String,level: Int)
  /** The plan as it was planted, the piece of `bare` that a case takes the reference from, and each piece's stored
    * distance from the query's vector. */
  private final case class Fixture(plan: List[Planned],lost: UUID,distances: Map[UUID,Double])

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
          md5('exact-set-chunk-'||place)::uuid AS cid,$levelOf AS level,$textOf AS words
        FROM (SELECT g,n,o,owner,project,row_number() OVER(ORDER BY g,n,o) AS place FROM (VALUES $listed) grp(g,owner,project,sessions,pieces) CROSS JOIN LATERAL generate_series(0,sessions-1) n CROSS JOIN LATERAL generate_series(0,pieces-1) o) numbered""")
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone) SELECT DISTINCT sid,owner,'exact-set-'||g||'-'||n,1,gid,false FROM exact_set_plan")
      Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT DISTINCT sid,1,'{}'::jsonb FROM exact_set_plan")
      Sql.exec(c,"""INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count)
        SELECT DISTINCT sid,1,jsonb_set(jsonb_set(?::jsonb,'{title}',to_jsonb('exact set '||g||' '||n)),'{project}',to_jsonb(project)),?::jsonb,'Quiescent',false,1 FROM exact_set_plan""",metadata,source)
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,retired) SELECT DISTINCT gid,sid,1,?,'ContextAwareProblems',false FROM exact_set_plan",s.config.profile)
    }
    // The pieces, `plantedAtOnce` places a transaction, as PieceArchive plants its own: a search row of the form
    // text is written without a vector, and the form's vectors and references are made from the chunks' vectors.
    val (plan,lost)=try {
      (1L to total.toLong by plantedAtOnce).foreach { from =>
        s.db.transaction { c =>
          Sql.exec(c,s"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
            SELECT cid,gid,?::jsonb||jsonb_build_object('id',cid,'sessionId',sid,'text',words),''::tsvector,ARRAY[cos(($first+$step*level)::float8),sin(($first+$step*level)::float8),0::float8]::vector,o FROM exact_set_plan WHERE place>=? AND place<? ORDER BY place""",chunk,from,from+plantedAtOnce)
          Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,NULL::vector,ch.ordinal FROM exact_set_plan f JOIN ch_chunks ch ON ch.id=f.cid JOIN ch_generations g ON g.id=ch.generation WHERE f.place>=? AND f.place<? ORDER BY f.place",from,from+plantedAtOnce)
          PostgresAdapter.settled(c,s.config)
        }
      }
      s.db.transaction { c =>
        (Sql.rows(c,"SELECT cid,sid,o,owner,project,level FROM exact_set_plan ORDER BY place")(r => Planned(uuid(r,1),uuid(r,2),r.getInt(3),r.getString(4),r.getString(5),r.getInt(6))),
          Sql.one(c,"SELECT cid FROM exact_set_plan WHERE g=5 AND n=0 AND o=0")(uuid(_,1)).get)
      }
    } finally s.db.transaction { c => Sql.exec(c,"DROP TABLE IF EXISTS exact_set_plan"); () }
    val text=stored(s)
    val distances=s.db.transaction { c =>
      Sql.exec(c,"ANALYZE")
      Sql.rows(c,s"SELECT r.chunk,${text.distance("v.embedding")} FROM ${text.pieces} r JOIN ${text.vectors} v ON v.owner=r.owner AND v.text_key=r.text_key",PostgresSearch.queryVector(text,east,s.config))(r => uuid(r,1) -> r.getDouble(2)).toMap
    }
    assertEquals((plan.size,plan.map(_.id).toSet.size,s.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_search_chunks")(_.getInt(1)).get)),(total,total,total),"the fixture's pieces and search rows")
    Fixture(plan,lost,distances)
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
      assertEquals((byLevel.map(_._1),f.distances.size),((0 to 20).toList,f.plan.size))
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
    })
}

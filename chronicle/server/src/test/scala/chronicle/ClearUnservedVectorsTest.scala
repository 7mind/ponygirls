package chronicle

import chronicle.api.*
import java.nio.file.Path
import java.util.UUID
import scala.concurrent.duration.*

/** The operator's script `scripts/clear-unserved-vectors.sql` (vector-retention spec E2.R10 to E2.R13): the vectors of
  * the pieces that search no longer serves, cleared on an archive that earlier releases wrote. The script runs as the
  * operator runs it, through psql.
  *
  * No earlier release can be run here, so what one leaves is made from this release's: publications by workers that
  * stop after their switch, and then the retirements of the release before migration 039, which deleted search rows
  * and left the vectors (VectorRetentionFixtures.retireAsBefore). What the script may clear is computed by the case
  * from the tables (VectorRetentionFixtures.clearable), and stated once more by the rows the case arranged. Each case
  * ends with the count of the chunks that break invariant I1: none.
  *
  * Of every part of the script's "clearable" a case holds a chunk whose answer that part decides, but for three parts
  * that decide no row of an archive: `p.lineage_version IS NOT NULL`, which `m.since <= p.lineage_version` implies;
  * and the two joins that find the chunk's source (`g.id = ch.generation`, `s.id = g.session_id`), because a published
  * generation holds a chunk as its own or through a segment of its lineage, and a lineage's segments name generations
  * of the lineage's own source. Nor does a row show the cursor of a statement (`(ch.ordinal, ch.id) > …`): what a
  * statement cleared is no longer clearable, so a statement that began at its generation's first chunk again would
  * take the same chunks; the cursor spares it reading them. */
final class ClearUnservedVectorsTest extends munit.FunSuite {
  import VectorRetentionFixtures.*
  override val munitTimeout=5.minutes
  private val script=Path.of("scripts","clear-unserved-vectors.sql")
  /** A run takes well under a second on a case's rows, a run that waits its waits; the bound only stops a hung child. */
  private val childLimit=2.minutes
  private val batch="""UNSERVED\.batch\|(\d+)\|generation=([0-9a-f-]{36})\|rows=(\d+)\|wal_bytes=(\d+)\|ms=(\d+)""".r

  private final case class Ran(exit: Int,lines: List[String],err: String) {
    def value(key: String): String = lines.filter(_.startsWith(s"$key|")) match { case List(line) => line.drop(key.length+1); case other => fail(s"$key: $other\n$all") }
    def last: String = lines.lastOption.getOrElse("")
    def all: String = lines.mkString("\n")+"\n"+err
    /** The statements of an apply as its notices name them: (number, generation, chunks cleared). */
    def batches: List[(Int,UUID,Int)] = batch.findAllMatchIn(err).map(found => (found.group(1).toInt,UUID.fromString(found.group(2)),found.group(3).toInt)).toList
  }
  /** psql as the operator runs it, as the service's database role. */
  private def psql(config: Config,variables: (String,String)*): Ran = {
    val executable=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGDATABASE"->OwnedDatabase.name(config))
    val ran=CheckChild.run(List(executable,"-X","-q","-v","ON_ERROR_STOP=1")++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",script.toString),sys.env,connection,childLimit)
    Ran(ran.exit,ran.out.linesIterator.toList,ran.err)
  }
  private def confirmed(config: Config): List[(String,String)] = List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config))
  /** A confirmed apply that reached its end. */
  private def applied(config: Config,variables: (String,String)*): Ran = {
    val ran=psql(config,(confirmed(config)++variables)*)
    assertEquals(ran.exit,0,ran.all); ran
  }
  private val counts=List("UNSERVED.chunks","UNSERVED.chunks.with_search_row","UNSERVED.chunks.staged","UNSERVED.chunks.cleared","UNSERVED.chunks.to_clear","UNSERVED.chunks.published_without_search_row")
  /** Every row version of the chunks and of the search rows: equal before and after a run that wrote nothing. */
  private def versions(f: Archive): List[String] = f.db.transaction { c =>
    Sql.rows(c,"SELECT concat_ws('|','chunk',id,ctid,xmin,xmax,coalesce(embedding::text,'no vector')) FROM ch_chunks ORDER BY id")(_.getString(1))++
      Sql.rows(c,"SELECT concat_ws('|','search row',id,ctid,xmin,xmax) FROM ch_search_chunks ORDER BY id")(_.getString(1))
  }
  /** A publication of `owner`'s new source stopped between its chunks and its search rows: (its claim, its rows, its staged generation). */
  private def stopped(f: Archive,owner: String): (Claim,ProblemRows,UUID) = {
    f.archive.ingest(owner,request(steady(4),None,0))
    val claim=ArchiveStateFixtures.claim(f.store,owner)
    val rows=ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))
    f.store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](f.store.archive.publishProblems(claim,rows))
    val staged=f.store.staged(claim.jobId).getOrElse(fail("the stopped publication staged nothing"))
    val chunks=f.chunks(staged)
    assert(chunks.nonEmpty && chunks.forall(row => row.vector.nonEmpty && row.searchVector.isEmpty),chunks.toString)
    (claim,rows,staged)
  }
  /** A source whose published root replaced `replaced` (20 pieces), retired as the release before migration 039 retired
    * it: its search rows are gone and its vectors are there. */
  private def replacedBefore(f: Archive): UUID = {
    val session=f.first("a",steady(20)); drain(f.worker)
    val replaced=f.published("a",session)
    f.republish("a",session,f.rootSwitching); retireAsBefore(f.db,session)
    replaced
  }
  /** What an archive of the release before migration 039 holds, and beside it what this release leaves. */
  private final case class Kept(replaced: UUID,root: UUID,version: UUID,cleared: UUID,queued: UUID,staged: UUID,classic: UUID,unserved: Set[UUID])
  /** - `replaced`: a replaced generation of 20 chunks whose search rows are gone and whose vectors are there;
    * - `root`: the first version of a lineage of 200 pieces, whose second version `version` superseded its pieces
    *   [100, 200): their search rows are gone and their vectors are there; its pieces [0, 100) are pieces of `version`;
    * - `cleared`: a replaced generation of 10 chunks that this release retired: no search row, no vector;
    * - `queued`: a replaced generation of 10 chunks whose retirement is queued and has not run: search rows and vectors;
    * - `staged`: the generation of a publication stopped before its search rows;
    * - `classic`: a published generation of 10 chunks as a release before migration 028 published it: it has no lineage
    *   and holds its own chunks by its id alone;
    * - `unserved`: three published pieces whose search rows were deleted by SQL, a state no release produces, in which
    *   the script clears nothing more: a chunk of `version`, the first of the pieces that it holds of `root`, and a
    *   chunk of `classic`. Each is a piece by another part of the rule (GenerationRows.piece): by the segment of the
    *   version's own chunks, by the segment that holds a range of an earlier origin, and by the generation's id. */
  private def kept(f: Archive): Kept = {
    val replaced=replacedBefore(f)
    val grown=f.first("a",twoPassages(200,100)); drain(f.worker)
    val root=f.published("a",grown)
    f.revise("a",grown,twoPassages(260,100)); drain(f.switching); retireAsBefore(f.db,grown)
    val version=f.published("a",grown)
    val third=f.first("a",steady(10)); drain(f.worker)
    val cleared=f.published("a",third)
    f.republish("a",third,f.rootWorker)
    val fourth=f.first("a",steady(10)); drain(f.worker)
    val queued=f.published("a",fourth)
    f.republish("a",fourth,f.rootSwitching)
    val (_,_,staged)=stopped(f,"b")
    val fifth=f.first("a",steady(10)); drain(f.worker)
    val classic=f.published("a",fifth)
    f.db.transaction { c =>
      List("DELETE FROM ch_lineage_segments WHERE lineage=?","DELETE FROM ch_lineage_tags WHERE lineage=?","DELETE FROM ch_generation_lineage WHERE generation=?",
        "UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?").foreach(Sql.exec(c,_,classic))
    }
    assertEquals(f.archive.pageChunks("a",fifth,0,100,None).chunks.map(_.id).toSet,f.chunks(classic).map(_.id).toSet)
    val unserved=Set(f.chunks(version).find(_.ordinal==250).get.id,f.chunks(root).find(_.ordinal==0).get.id,f.chunks(classic).find(_.ordinal==3).get.id)
    assertEquals(unserved.toList.map(id => f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id=?",id))),List(1,1,1))
    assertEquals(f.broken,Nil)
    Kept(replaced,root,version,cleared,queued,staged,classic,unserved)
  }
  /** The chunks that an apply on `kept` clears: those of the replaced generation and of the superseded range. */
  private def toClear(f: Archive,k: Kept): Set[UUID] = {
    val expected=f.db.transaction(clearable).map(_.id).toSet
    assertEquals(expected,(f.chunks(k.replaced)++f.chunks(k.root).filter(_.ordinal>=100)).map(_.id).toSet)
    assertEquals(expected.size,120)
    expected
  }
  /** A generation of the session, neither published nor staged and without a lineage, whose chunks at the ordinals
    * [from, until) have vectors and no search rows, written by SQL. */
  private def unserved(f: Archive,session: UUID,from: Int,until: Int): UUID = f.db.transaction { c =>
    val generation=UUID.randomUUID()
    Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) SELECT ?,s.id,s.revision,?,'ContextAwareProblems',0,? FROM ch_sources s WHERE s.id=?",generation,f.config.profile,UUID.randomUUID(),session)
    Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) SELECT gen_random_uuid(),?,jsonb_build_object('text','planted '||i),to_tsvector('english','planted'),'[1,0,0]'::vector,i FROM generate_series(?,?) i",generation,from,until-1)
    generation
  }

  test("E2.R11: the preflight changes nothing and its counts are the oracle's") { archive { f =>
    val k=kept(f)
    val before=versions(f)
    val ran=psql(f.config)
    assertEquals((ran.exit,ran.last),(0,"UNSERVED.result|preflight-complete"),ran.all)
    assertEquals((ran.value("UNSERVED.database"),ran.value("UNSERVED.role")),(OwnedDatabase.name(f.config),f.config.databaseUser))
    val rows=f.chunks; val pieces=f.db.transaction(publishedPieces)
    val oracle=List(rows.size,rows.count(_.searchVector.nonEmpty),f.chunks(k.staged).size,rows.count(_.vector.isEmpty),toClear(f,k).size,rows.count(row => pieces(row.id) && row.searchVector.isEmpty))
    assertEquals(counts.map(ran.value),oracle.map(_.toString))
    assertEquals(oracle.drop(3),List(10,120,3),"what the case arranged")
    assertEquals(versions(f),before)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: it refuses an unknown mode, an unconfirmed apply, an invalid variable and a column that is not nullable, before any change") { archive { f =>
    val replaced=replacedBefore(f)
    val before=versions(f)
    assert(f.chunks(replaced).forall(row => row.vector.nonEmpty && row.searchVector.isEmpty))
    val name=OwnedDatabase.name(f.config)
    def refused(outcome: String,variables: (String,String)*): Unit = {
      val ran=psql(f.config,variables*)
      assertEquals((ran.exit,ran.last),(3,s"UNSERVED.result|$outcome"),s"$variables\n${ran.all}")
      assertEquals(versions(f),before,variables.toString)
    }
    refused("refused-unknown-mode","mode"->"clear")
    refused("refused-unknown-mode",(confirmed(f.config).filterNot(_._1=="mode"):+("mode"->"APPLY"))*)
    refused("refused-unconfirmed","mode"->"apply")
    refused("refused-unconfirmed","mode"->"apply","apply_irreversible"->"yes")
    refused("refused-unconfirmed","mode"->"apply","confirm_database"->name)
    refused("refused-unconfirmed","mode"->"apply","apply_irreversible"->"yes","confirm_database"->s"${name}_other")
    refused("refused-unconfirmed","mode"->"apply","apply_irreversible"->"y","confirm_database"->name)
    List("batch_rows"->"0","batch_rows"->"10001","batch_rows"->"many","batch_rows"->"-5","pause_seconds"->"-1","pause_seconds"->"soon","pause_seconds"->"NaN","max_batches"->"0","max_batches"->"all","from_generation"->"first")
      .foreach(variable => refused("refused-invalid-variable",(confirmed(f.config):+variable)*))
    // The column as the release before migration 039 has it; the start that follows makes it nullable again.
    f.db.transaction(c => Sql.exec(c,"ALTER TABLE ch_chunks ALTER COLUMN embedding SET NOT NULL"))
    try { refused("refused-not-nullable"); refused("refused-not-nullable",confirmed(f.config)*) } finally f.db.initialize()
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT attnotnull FROM pg_attribute WHERE attrelid='ch_chunks'::regclass AND attname='embedding'")(_.getBoolean(1))),Some(false))
    // The largest batch and no wait are within the variables' domains: such a run is not refused.
    val ran=applied(f.config,"batch_rows"->"10000","pause_seconds"->"0","max_batches"->"1000000","from_generation"->"00000000-0000-0000-0000-000000000000")
    assertEquals((ran.last,ran.value("UNSERVED.cleared")),("UNSERVED.result|cleared","20"),ran.all)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: it refuses a database without the service's tables, naming them") {
    OwnedDatabase.created("unserved_vectors") { config =>
      List(Nil,confirmed(config)).foreach { variables =>
        val ran=psql(config,variables*)
        assertEquals((ran.exit,ran.last),(3,"UNSERVED.result|refused-missing-tables"),ran.all)
        assertEquals(ran.value("UNSERVED.missing"),"ch_chunks,ch_generations,ch_lineage_segments,ch_search_chunks,ch_sources,ch_staged_generations")
      }
    }
  }
  test("E2.R10, E2.R11: apply clears exactly the clearable chunks: those of a replaced generation and of a superseded range whose search rows are gone; a staged generation, the published pieces, a generation whose search rows are still there and a published piece without its search row keep their vectors; every chunk keeps its value, document and ordinal") { archive { f =>
    val k=kept(f)
    val before=f.chunks; val expected=toClear(f,k)
    def relations(): Int = f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_class")(_.getInt(1)).get)
    val objects=relations()
    // With the script's own batch and wait: fewer chunks than a batch are cleared, so it does not wait.
    val ran=applied(f.config)
    assertEquals(ran.last,"UNSERVED.result|cleared",ran.all)
    assertEquals(List("UNSERVED.cleared","UNSERVED.passed_over","UNSERVED.waits","UNSERVED.batch_rows","UNSERVED.pause_seconds","UNSERVED.max_batches","UNSERVED.from_generation").map(ran.value),
      List("120","0","0","2500","5","none","00000000-0000-0000-0000-000000000000"))
    assertEquals(f.chunks,before.map(row => if(expected(row.id)) row.unserved else row))
    // The same by what the case arranged.
    assert(f.chunks(k.replaced).forall(row => row==row.unserved) && f.chunks(k.cleared).forall(row => row==row.unserved))
    val root=f.chunks(k.root)
    assert(root.filter(_.ordinal>=100).forall(row => row==row.unserved) && root.filter(row => row.ordinal<100 && !k.unserved(row.id)).forall(_.served),root.toString)
    assert((f.chunks(k.version)++f.chunks(k.classic)).filterNot(row => k.unserved(row.id)).forall(_.served) && f.chunks(k.queued).forall(_.served))
    assert(f.chunks(k.staged).forall(row => row.vector.nonEmpty && row.searchVector.isEmpty))
    assertEquals(f.chunks.filter(row => k.unserved(row.id)).map(row => (row.vector.nonEmpty,row.searchVector)),List.fill(3)((true,None)))
    // Its statements: one for each generation at least, in the order of their ids, their chunks summing to the total.
    val generations=f.db.transaction(c => Sql.rows(c,"SELECT id FROM ch_generations ORDER BY id")(uuid(_,1)))
    assertEquals(ran.batches.map(_._2),generations)
    assertEquals((ran.batches.map(_._1),ran.batches.map(_._3).sum,ran.value("UNSERVED.batches")),((1 to generations.size).toList,120,generations.size.toString))
    assertEquals(ran.batches.filter(_._3>0).map(found => found._2 -> found._3).toMap,Map(k.replaced -> 20,k.root -> 100))
    // Names, counts and ids, and no stored text; no object made.
    assert(!ran.all.contains("finding"),ran.all)
    assertEquals(relations(),objects)
    val after=psql(f.config)
    assertEquals((after.exit,counts.drop(3).map(after.value)),(0,List("130","0","3")),after.all)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R10: the fourth clause is the rule by which search and a view take the pieces of a generation (GenerationRows.piece): of each of its parts a chunk whose answer that part decides, in a lineage whose published generation is not its latest version") { archive { f =>
    val first=f.first("a",steady(3)); val second=f.first("a",steady(3)); drain(f.worker)
    // Chunks that have vectors and no search rows, in generations that are not staged: clause 4 alone decides each.
    val (a,b,c)=(unserved(f,first,0,60),unserved(f,first,60,70),unserved(f,first,70,80))
    val earlier=unserved(f,first,10,20); val plain=unserved(f,second,0,5)
    f.db.transaction { conn =>
      // A lineage of three versions a, b and c whose second is its source's published generation: a state no release
      // produces (a published generation is its lineage's latest version), and the one in which every part of the rule
      // has a segment that it alone decides. `earlier` is the one version of a lineage the source had before, `plain`
      // the published generation of the other source, which has no lineage.
      List(a -> 0,b -> 1,c -> 2).foreach((generation,version) => assertEquals(Sql.exec(conn,"UPDATE ch_generations SET lineage=?,lineage_version=? WHERE id=?",a,version,generation),1))
      assertEquals(Sql.exec(conn,"UPDATE ch_generations SET lineage=id,lineage_version=0 WHERE id=?",earlier),1)
      def segment(lineage: UUID,origin: UUID,kind: String,since: Int,until: Int,lo: Int,hi: Int): Unit =
        Sql.exec(conn,"INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi) VALUES(?,?,?,?,NULLIF(?,-1),0,?,0,?)",lineage,origin,kind,since,until,lo.toLong,hi.toLong)
      val open= -1
      segment(a,a,"piece",0,1,0,10); segment(a,a,"piece",0,open,10,20); segment(a,a,"piece",0,2,20,30); segment(a,a,"piece",2,open,30,40)
      segment(a,a,"span",0,open,40,50); segment(a,a,"piece",1,open,50,55); segment(a,b,"piece",1,open,60,70); segment(a,c,"piece",2,open,70,80)
      segment(earlier,earlier,"piece",0,open,10,20)
      assertEquals(Sql.exec(conn,"UPDATE ch_sources SET published=? WHERE id=?",b,first),1)
      assertEquals(Sql.exec(conn,"UPDATE ch_sources SET published=? WHERE id=?",plain,second),1)
    }
    // The planted chunks by what the rule says of them at version 1 of the lineage: (the chunks, whether they are pieces).
    val classes=List(
      ("in a segment that the published version closed",a,0 until 10,false),("in an open segment",a,10 until 20,true),
      ("in a segment that a later version closed",a,20 until 30,true),("in a segment of a later version",a,30 until 40,false),
      ("in a segment that is not of pieces",a,40 until 50,false),("in a segment that begins with the published version",a,50 until 55,true),
      ("in no segment, above every one of its origin",a,55 until 60,false),("the published version's own",b,60 until 70,true),
      ("a later version's own",c,70 until 80,false),("of another lineage of the source, at ordinals that the published lineage holds of another origin",earlier,10 until 20,false),
      ("of a published generation without a lineage",plain,0 until 5,true))
    def rows(generation: UUID,ordinals: Range): List[Stored] = f.chunks(generation).filter(row => ordinals.contains(row.ordinal))
    classes.foreach((what,generation,ordinals,_) => assertEquals(rows(generation,ordinals).size,ordinals.size,what))
    val pieces=classes.filter(_._4).flatMap((_,generation,ordinals,_) => rows(generation,ordinals)).map(_.id).toSet
    val expected=classes.filterNot(_._4).flatMap((_,generation,ordinals,_) => rows(generation,ordinals)).map(_.id).toSet
    assertEquals((pieces.size,expected.size),(40,55))
    // What a view of each published generation reads says the same.
    assertEquals(f.db.transaction(publishedPieces),pieces)
    assertEquals(f.db.transaction(clearable).map(_.id).toSet,expected)
    val before=f.chunks
    val preflight=psql(f.config)
    assertEquals((preflight.exit,counts.map(preflight.value)),(0,List(before.size,6,0,0,55,40).map(_.toString)),preflight.all)
    val ran=applied(f.config)
    assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","55","0"),ran.all)
    assertEquals(f.chunks,before.map(row => if(expected(row.id)) row.unserved else row))
    classes.foreach((what,generation,ordinals,piece) => assert(rows(generation,ordinals).forall(_.vector.nonEmpty==piece),what))
    val after=psql(f.config)
    assertEquals((after.exit,counts.drop(3).map(after.value)),(0,List("55","0","40")),after.all)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11, E2.R12: a chunk whose row another transaction holds locked is passed over without a wait, the outcome is incomplete, and the next run clears it") { archive { f =>
    val k=kept(f)
    val before=f.chunks; val expected=toClear(f,k)
    val held=f.chunks(k.replaced)(7)
    OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      assertEquals(Sql.one(holder,"SELECT 1 FROM ch_chunks WHERE id=? FOR UPDATE",held.id)(_.getInt(1)),Some(1))
      val ran=applied(f.config)
      assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.passed_over")),("UNSERVED.result|incomplete","119","1"),ran.all)
      assertEquals(f.chunks,before.map(row => if(expected(row.id) && row.id!=held.id) row.unserved else row))
      assertEquals(f.broken,Nil)
      holder.rollback()
    }
    val again=applied(f.config)
    assertEquals((again.last,again.value("UNSERVED.cleared"),again.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","1","0"),again.all)
    assertEquals(f.chunks,before.map(row => if(expected(row.id)) row.unserved else row))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: runs of max_batches 1 with from_generation clear together what one run clears") { archive { f =>
    val k=kept(f)
    val before=f.chunks; val expected=toClear(f,k)
    val generations=f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_generations")(_.getInt(1)).get)
    var from=Option.empty[String]; var runs=0; var cleared=0; var ended=false
    while(!ended) {
      val ran=applied(f.config,(List("max_batches"->"1","batch_rows"->"32","pause_seconds"->"0")++from.map("from_generation"->_))*)
      runs+=1
      assert(runs<=4*generations,s"$runs runs for $generations generations")
      assertEquals((ran.value("UNSERVED.batches"),ran.batches.size),("1",1),ran.all)
      assert(ran.batches.head._3<=32,ran.all)
      cleared+=ran.value("UNSERVED.cleared").toInt
      if(ran.last=="UNSERVED.result|slice-complete") from=Some(ran.value("UNSERVED.next_generation"))
      else { assertEquals(ran.last,"UNSERVED.result|cleared",ran.all); ended=true }
    }
    // A statement of every generation, and three more for the superseded range's 100 chunks, 32 a statement.
    assertEquals((runs,cleared),(generations+3,120))
    assertEquals(f.chunks,before.map(row => if(expected(row.id)) row.unserved else row))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: a second run after cleared changes nothing: it writes no row") { archive { f =>
    val k=kept(f)
    toClear(f,k)
    assertEquals(applied(f.config).last,"UNSERVED.result|cleared")
    val done=versions(f)
    val again=applied(f.config)
    assertEquals((again.last,again.value("UNSERVED.cleared"),again.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","0","0"),again.all)
    assert(again.batches.forall(_._3==0),again.all)
    assertEquals(versions(f),done)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: a statement clears at most batch_rows chunks, and continues after the last chunk of the statement before it") { archive { f =>
    val k=kept(f)
    val before=f.chunks; val expected=toClear(f,k)
    val ran=applied(f.config,"batch_rows"->"32","pause_seconds"->"0")
    assertEquals(ran.last,"UNSERVED.result|cleared",ran.all)
    assertEquals(ran.batches.filter(_._2==k.root).map(_._3),List(32,32,32,4))
    assertEquals(ran.batches.filter(_._2==k.replaced).map(_._3),List(20))
    assertEquals((ran.batches.map(_._3).max,ran.value("UNSERVED.cleared")),(32,"120"))
    assertEquals(f.chunks,before.map(row => if(expected(row.id)) row.unserved else row))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: the script waits pause_seconds each time it has cleared batch_rows chunks since its last wait, counted across generations") { archive { f =>
    val k=kept(f)
    toClear(f,k)
    val pause=500.millis
    val started=System.nanoTime()
    val ran=applied(f.config,"batch_rows"->"25","pause_seconds"->"0.5")
    val elapsed=(System.nanoTime()-started).nanos
    // 120 chunks, 20 of one generation and 100 of another: a wait for each 25 of them, whichever generation comes first.
    assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.waits")),("UNSERVED.result|cleared","120","4"),ran.all)
    assert(elapsed>=pause*4,s"four waits of $pause in $elapsed")
    assertEquals(f.broken,Nil)
  }}
  test("E2.R12: a publication stopped between its chunks and its search rows is left whole by a run of the script, and resumed it publishes; a later run clears nothing of it") { archive { f =>
    val (claim,rows,staged)=stopped(f,"b")
    val before=f.chunks(staged)
    val ran=applied(f.config)
    assertEquals((ran.last,ran.value("UNSERVED.cleared")),("UNSERVED.result|cleared","0"),ran.all)
    assertEquals(f.chunks(staged),before)
    assert(f.store.archive.publishProblems(claim,rows),"the resumed publication switches")
    assertEquals(f.published("b",claim.sessionId),staged)
    val published=f.chunks(staged)
    assertEquals(published,before.map(row => row.copy(searchVector=row.vector)))
    val later=applied(f.config)
    assertEquals((later.last,later.value("UNSERVED.cleared")),("UNSERVED.result|cleared","0"),later.all)
    assertEquals(f.chunks(staged),published)
    assertEquals(f.broken,Nil)
  }}
}

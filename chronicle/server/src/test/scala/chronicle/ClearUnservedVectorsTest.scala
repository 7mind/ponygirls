package chronicle

import chronicle.api.*
import java.nio.file.{Files,Path}
import java.util.UUID
import scala.concurrent.duration.*

/** The operator's script `scripts/clear-unserved-vectors.sql` (vector-retention spec E2.R10 to E2.R13, E2.R18): the
  * vectors of the pieces that search no longer serves, cleared on an archive that earlier releases wrote. The script
  * runs as the operator runs it, through psql.
  *
  * No earlier release can be run here, so what one leaves is made from this release's: publications by workers that
  * stop after their switch, and then the retirements of the release before migration 039, which deleted search rows
  * and left the vectors (VectorRetentionFixtures.retireAsBefore). What the script may clear is computed by the case
  * from the tables (VectorRetentionFixtures.clearable), and stated once more by the rows the case arranged. Each case
  * ends with the count of the chunks that break invariant I1: none.
  *
  * Of every part of the script's "clearable" a case holds a chunk whose answer that part decides: for the rule that no
  * source's published generation holds the chunk (E2.R18), the classes of VectorRetentionFixtures.ruled, in which
  * segments and published pointers cross sources. One part of the script's text decides no chunk: the restriction of
  * `holding` to the statement's generation in the statements of an apply (`WHERE m.origin = $1`,
  * `WHERE s.published = $1`), whose answer `h.origin = ch.generation` gives again; it spares a statement the segments
  * of the other generations. The cursor of a statement (`(ch.ordinal, ch.id) > …`) does decide a chunk: one that a
  * statement passed over while it was locked is not taken again by the later statements of the run, though its lock
  * is released meanwhile; the case of that name holds it.
  *
  * The order in which a transaction of an apply asks for its tables (ch_chunks first, by LOCK TABLE, E2.R12) is read
  * from pg_locks while the transaction waits behind another session.
  *
  * The bound of such a transaction (transaction_timeout, E2.R11). The script takes its 60 s from nowhere but its own
  * text, where they stand once, so no session can give it another value. The cases in which a transaction reaches its
  * bound, or a wait outlasts it, run the script with that one value read as 2 s (`withBound`: a copy of the file for
  * the time of the case, every other line the script's); no case waits 60 s. That the script as shipped sets 60 s is
  * a case of its own, which reads the setting where a statement's update runs. What the session's own setting is
  * during the waits and after an apply is read on the script as shipped: in a session that began with a bound of
  * 1 s (PGOPTIONS), and by a statement after the script in its session. */
final class ClearUnservedVectorsTest extends munit.FunSuite {
  import VectorRetentionFixtures.*
  override val munitTimeout=5.minutes
  /** The script is of rows of the form `piece`, and so is every case's database
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): its space is planted as a release
    * before the unit registered one. */
  private def archive(run: Archive => Unit): Unit = VectorRetentionFixtures.archive(SpaceForm.Piece)(run)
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
  /** What a case gives a session of psql beside the script's variables: the file it runs (the script, or `withBound`'s
    * copy), the options of the session (PGOPTIONS: what its role or its caller set before the script's first line), and
    * a statement after the script in the same session. */
  private final case class Session(file: Path=script,options: Option[String]=None,after: Option[String]=None)
  /** psql as the operator runs it, as the service's database role. */
  private def psql(config: Config,variables: (String,String)*): Ran = psqlIn(config,Session(),variables)
  private def psqlIn(config: Config,session: Session,variables: Seq[(String,String)]): Ran = {
    val executable=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGDATABASE"->OwnedDatabase.name(config))++
      session.options.map("PGOPTIONS"->_)
    val ran=CheckChild.run(List(executable,"-X","-q","-v","ON_ERROR_STOP=1")++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",session.file.toString)++session.after.toList.flatMap(List("-c",_)),
      sys.env,connection,childLimit)
    Ran(ran.exit,ran.out.linesIterator.toList,ran.err)
  }
  /** The bound of a transaction of the apply's loop as the script states it: once, a constant of the loop. */
  private val shippedBound="bound constant text := '60s';"
  /** The script with its bound read as `bound`, in a file of its own for the time of `run`; every other line is the
    * script's. */
  private def withBound[A](bound: String)(run: Path => A): A = {
    val text=Files.readString(script)
    assertEquals(text.split(java.util.regex.Pattern.quote(shippedBound),-1).length-1,1,"the script states the bound of a transaction once, as 60 s")
    val copy=Files.createTempFile("clear-unserved-vectors-",".sql")
    try { Files.writeString(copy,text.replace(shippedBound,s"bound constant text := '$bound';")); run(copy) } finally Files.delete(copy)
  }
  private def confirmed(config: Config): List[(String,String)] = List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config))
  /** A confirmed apply that reached its end. */
  private def applied(config: Config,variables: (String,String)*): Ran = {
    val ran=psql(config,(confirmed(config)++variables)*)
    assertEquals(ran.exit,0,ran.all); ran
  }
  private val counts=List("UNSERVED.chunks","UNSERVED.chunks.with_search_row","UNSERVED.chunks.staged","UNSERVED.chunks.cleared","UNSERVED.chunks.to_clear","UNSERVED.chunks.published_without_search_row",
    "UNSERVED.chunks.without_generation")
  /** Every row version of the chunks and of the search rows: equal before and after a run that wrote nothing. */
  private def versions(f: Archive): List[String] = f.versions
  private val thisDatabase="l.locktype='relation' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database())"
  /** The table locks of a backend in this database as pg_locks has them, indexes aside: (table, mode, granted). */
  private def tableLocks(observer: java.sql.Connection,pid: Int): List[(String,String,Boolean)] = Sql.rows(observer,
    s"SELECT c.relname,l.mode,l.granted FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=? AND c.relkind<>'i' AND $thisDatabase ORDER BY 1,2",pid)(r => (r.getString(1),r.getString(2),r.getBoolean(3)))
  /** The backends that wait for a lock on `table`, with the mode each asks for. */
  private def waiters(observer: java.sql.Connection,table: String): List[(Int,String)] = Sql.rows(observer,
    s"SELECT l.pid,l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE c.relname=? AND NOT l.granted AND $thisDatabase ORDER BY 1",table)(r => (r.getInt(1),r.getString(2)))
  /** `found`, asked again until it is there or the run has ended; the bound is the child's own, which only stops a hung one. */
  private def eventually[A](run: java.util.concurrent.Future[?])(found: => Option[A]): Option[A] = {
    val deadline=System.nanoTime()+childLimit.toNanos
    var result=found
    while(result.isEmpty && !run.isDone && System.nanoTime()<deadline) { Thread.sleep(5); result=found }
    result
  }
  private def ended(run: java.util.concurrent.Future[Ran]): Ran =
    try run.get(childLimit.toSeconds,java.util.concurrent.TimeUnit.SECONDS) catch { case failed: java.util.concurrent.ExecutionException => throw failed.getCause }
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
    val (_,_,staged)=f.stopped("b")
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
  test("E2.R11: the preflight changes nothing and its counts are the oracle's") { archive { f =>
    val k=kept(f)
    val before=versions(f)
    val ran=psql(f.config)
    assertEquals((ran.exit,ran.last),(0,"UNSERVED.result|preflight-complete"),ran.all)
    assertEquals((ran.value("UNSERVED.database"),ran.value("UNSERVED.role")),(OwnedDatabase.name(f.config),f.config.databaseUser))
    val rows=f.chunks; val pieces=f.db.transaction(publishedPieces)
    val oracle=List(rows.size,rows.count(_.searchVector.nonEmpty),f.chunks(k.staged).size,rows.count(_.vector.isEmpty),toClear(f,k).size,rows.count(row => pieces(row.id) && row.searchVector.isEmpty),
      rows.count(row => row.generation.isEmpty && row.vector.nonEmpty && row.searchVector.isEmpty))
    assertEquals(counts.map(ran.value),oracle.map(_.toString))
    assertEquals(oracle.drop(3),List(10,120,3,0),"what the case arranged")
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
    assertEquals((after.exit,counts.drop(3).map(after.value)),(0,List("130","0","3","0")),after.all)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R10, E2.R18: clearable is the rule of an erasure: of each part of it a class of chunks whose answer that part decides, with segments and published pointers that cross sources and a staged generation; the preflight's counts and the chunks that an apply clears are those that the invariant's helper computes from what the published generations hold") { archive { f =>
    val classes=ruled(f,served=false)
    val (_,_,staged)=f.stopped("b")
    def of(found: Ruled): List[Stored] = f.chunks(found.generation).filter(row => found.ordinals.contains(row.ordinal))
    val held=classes.filter(_.held).flatMap(of).map(_.id).toSet
    val expected=classes.filterNot(_.held).flatMap(of).map(_.id).toSet
    assertEquals((held.size,expected.size),(60,67))
    // What a view of each published generation reads, and each one's own chunks, say the same.
    assertEquals(f.db.transaction(publishedPieces),held)
    assertEquals(f.db.transaction(clearable).map(_.id).toSet,expected)
    val before=f.chunks
    // The three sources' first generations, which nothing publishes now, have their search rows: nine chunks.
    val preflight=psql(f.config)
    assertEquals((preflight.exit,counts.map(preflight.value)),(0,List(before.size,9,f.chunks(staged).size,0,67,60,0).map(_.toString)),preflight.all)
    val ran=applied(f.config)
    assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","67","0"),ran.all)
    assertEquals(f.chunks,before.map(row => if(expected(row.id)) row.unserved else row))
    classes.foreach(found => assert(of(found).forall(_.vector.nonEmpty==found.held),found.what))
    val after=psql(f.config)
    assertEquals((after.exit,counts.drop(3).map(after.value)),(0,List("67","0","60","0")),after.all)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R18: the first state of the review: chunks of a replaced generation, their search rows gone, that another source's published generation holds through an open piece segment are not counted as to clear, and are counted as held without a search row; an apply clears the generation's other chunks and none of them") { archive { f =>
    val replaced=replacedBefore(f)
    val other=f.first("a",steady(3)); drain(f.worker)
    val holder=f.published("a",other)
    assertEquals(f.db.transaction(c => Sql.one(c,"SELECT concat_ws('|',lineage,lineage_version) FROM ch_generations WHERE id=?",holder)(_.getString(1))),Some(s"$holder|0"))
    f.segment(holder,replaced,"piece",0,None,1,4)
    val before=f.chunks
    val held=f.chunks(replaced).filter(row => row.ordinal>=1 && row.ordinal<4).map(_.id).toSet
    assertEquals(held.size,3)
    assertEquals(f.db.transaction(clearable).map(_.id).toSet,f.chunks(replaced).map(_.id).toSet--held)
    val preflight=psql(f.config)
    assertEquals((preflight.exit,counts.drop(4).map(preflight.value)),(0,List("17","3","0")),preflight.all)
    val ran=applied(f.config)
    assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","17","0"),ran.all)
    assertEquals(f.chunks,before.map(row => if(row.generation.contains(replaced) && !held(row.id)) row.unserved else row))
    val after=psql(f.config)
    assertEquals((after.exit,counts.drop(4).map(after.value)),(0,List("0","3","0")),after.all)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11, E2.R18: a chunk without a generation is never cleared and never counted as to clear: the preflight counts those that have a vector and no search row in a line of their own, and an apply changes neither them nor that line") { archive { f =>
    val replaced=replacedBefore(f)
    // Chunks that no generation labels, by SQL (the column admits NULL, and no writer of the server leaves one): two
    // with a vector and no search row, one with a vector and a search row, one without a vector.
    val planted=f.db.transaction { c =>
      def chunk(vector: String): UUID = {
        val id=UUID.randomUUID()
        assertEquals(Sql.exec(c,s"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(?,NULL,jsonb_build_object('text','planted','summary','planted summary','tags',jsonb_build_array('planted')),to_tsvector('english','planted'),$vector,0)",id),1)
        id
      }
      val ids=List(chunk("'[1,0,0]'::vector"),chunk("'[1,0.5,0]'::vector"),chunk("'[1,0,0.5]'::vector"),chunk("NULL"))
      assertEquals(Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,g.id,g.session_id,g.revision,g.profile,ch.document,ch.embedding,0 FROM ch_chunks ch,ch_generations g WHERE ch.id=? AND g.id=?",ids(2),replaced),1)
      ids
    }
    val before=f.chunks
    assertEquals(before.filter(row => planted.contains(row.id)).map(row => (row.generation,row.vector.nonEmpty,row.searchVector.nonEmpty)).sortBy(found => (found._2,found._3)),
      List((None,false,false),(None,true,false),(None,true,false),(None,true,true)))
    assertEquals(f.db.transaction(clearable).map(_.id).toSet,f.chunks(replaced).map(_.id).toSet)
    val rows=versions(f).filter(line => planted.exists(id => line.contains(id.toString)))
    assertEquals(rows.size,5)
    val preflight=psql(f.config)
    // The published root's 20 search rows and the planted one; the planted chunk without a vector.
    assertEquals((preflight.exit,counts.map(preflight.value)),(0,List(before.size,21,0,1,20,0,2).map(_.toString)),preflight.all)
    val ran=applied(f.config)
    assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","20","0"),ran.all)
    assertEquals(f.chunks,before.map(row => if(row.generation.contains(replaced)) row.unserved else row))
    assertEquals(versions(f).filter(line => planted.exists(id => line.contains(id.toString))),rows)
    val after=psql(f.config)
    assertEquals((after.exit,counts.drop(3).map(after.value)),(0,List("21","0","0","2")),after.all)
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
  test("E2.R11: a chunk that a statement passed over while it was locked is not taken again by the later statements of the run, though its lock is released meanwhile: the run ends incomplete, and the next run clears the chunk") { archive { f =>
    val replaced=replacedBefore(f)
    val before=f.chunks(replaced)
    val first=before.head
    OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      assertEquals(Sql.one(holder,"SELECT 1 FROM ch_chunks WHERE id=? FOR UPDATE",first.id)(_.getInt(1)),Some(1))
      // Statements of eight chunks with a wait after each: the first passes over the generation's first chunk, which
      // is held, and takes the eight after it; the chunk is let go during the wait that follows.
      val (_,run)=UploadHooks.started("clear-unserved-vectors")(applied(f.config,"batch_rows"->"8","pause_seconds"->"2"))
      // Until the generation's first statement has committed; the bound is the child's own, which only stops a hung one.
      val deadline=System.nanoTime()+childLimit.toNanos
      while(f.chunks(replaced).count(_.vector.isEmpty)<8 && !run.isDone && System.nanoTime()<deadline) Thread.sleep(5)
      assertEquals((f.chunks(replaced).count(_.vector.isEmpty),f.chunks(replaced).head),(8,first),"the generation's first statement took the eight chunks after the held one")
      holder.rollback()
      val ran=try run.get(childLimit.toSeconds,java.util.concurrent.TimeUnit.SECONDS) catch { case failed: java.util.concurrent.ExecutionException => throw failed.getCause }
      assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.passed_over")),("UNSERVED.result|incomplete","19","1"),ran.all)
      assertEquals(ran.batches.filter(_._2==replaced).map(_._3),List(8,8,3))
    }
    assertEquals(f.chunks(replaced),before.map(row => if(row.id==first.id) row else row.unserved))
    val again=applied(f.config)
    assertEquals((again.last,again.value("UNSERVED.cleared"),again.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","1","0"),again.all)
    assertEquals(f.chunks(replaced),before.map(_.unserved))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R12: a statement's transaction asks for ch_chunks before any other table: while another session holds that table exclusively it waits and holds no table of the service, and when the other session commits it goes on and clears") { archive { f =>
    val replaced=replacedBefore(f)
    val before=f.chunks(replaced)
    OwnedDatabase.connected(f.config) { holder => OwnedDatabase.connected(f.config) { observer =>
      holder.setAutoCommit(false)
      Sql.exec(holder,"LOCK TABLE ch_chunks IN ACCESS EXCLUSIVE MODE")
      val (_,run)=UploadHooks.started("clear-unserved-vectors")(applied(f.config,"pause_seconds"->"0"))
      try {
        val (pid,mode)=eventually(run)(waiters(observer,"ch_chunks").headOption).getOrElse(fail("no transaction of the apply came to wait for ch_chunks"))
        // The transaction's own request (LOCK TABLE, in the mode of its update) and nothing else: not ch_sources,
        // ch_generations or ch_lineage_segments, which its statement reads first.
        assertEquals((mode,tableLocks(observer,pid)),("RowExclusiveLock",List(("ch_chunks","RowExclusiveLock",false))))
      } finally holder.commit()
      val ran=ended(run)
      assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","20","0"),ran.all)
    }}
    assertEquals(f.chunks(replaced),before.map(_.unserved))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R12: while another session holds ch_chunks exclusively for longer than the script's lock_timeout, an apply ends with that error at its first transaction's request for the table and has changed nothing") { archive { f =>
    val replaced=replacedBefore(f)
    val before=versions(f)
    OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      Sql.exec(holder,"LOCK TABLE ch_chunks IN ACCESS EXCLUSIVE MODE")
      // The table is held until the script has ended: its own lock_timeout (5 s) ends it.
      val ran=psql(f.config,(confirmed(f.config):+("pause_seconds"->"0"))*)
      holder.rollback()
      assertEquals(ran.exit,3,ran.all)
      assert(ran.err.contains("canceling statement due to lock timeout") && ran.err.contains("""SQL statement "LOCK TABLE ch_chunks IN ROW EXCLUSIVE MODE""""),ran.all)
      assertEquals((ran.lines.filter(_.startsWith("UNSERVED.result")),ran.batches),(Nil,Nil),ran.all)
    }
    assertEquals(versions(f),before)
    assertEquals(f.chunks(replaced).count(_.vector.isEmpty),0)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R12: a statement that has ch_chunks goes on beside a session that waits for the table exclusively, as a start does, and the count of what a generation has left asks for ch_chunks first as well: behind that session it waits and holds no table of the service") { archive { f =>
    val replaced=replacedBefore(f)
    val before=f.chunks(replaced)
    OwnedDatabase.connected(f.config) { sources => OwnedDatabase.connected(f.config) { exclusive => OwnedDatabase.connected(f.config) { observer =>
      sources.setAutoCommit(false); exclusive.setAutoCommit(false)
      Sql.exec(sources,"LOCK TABLE ch_sources IN ACCESS EXCLUSIVE MODE")
      val (_,run)=UploadHooks.started("clear-unserved-vectors")(applied(f.config,"pause_seconds"->"0"))
      try {
        // The first statement's transaction has ch_chunks and waits for ch_sources, the first table that `holding` reads.
        val (script,_)=eventually(run)(waiters(observer,"ch_sources").headOption).getOrElse(fail("no statement of the apply came to wait for ch_sources"))
        assertEquals(tableLocks(observer,script),List(("ch_chunks","RowExclusiveLock",true),("ch_sources","AccessShareLock",false)))
        // Another session asks for ch_chunks exclusively and waits behind that transaction.
        val (_,asked)=UploadHooks.started("exclusive")(Sql.exec(exclusive,"LOCK TABLE ch_chunks IN ACCESS EXCLUSIVE MODE"))
        assertEquals(eventually(run)(waiters(observer,"ch_chunks").headOption).map(_._2),Some("AccessExclusiveLock"))
        sources.commit()
        // The statement now asks for the lock of its rows' table (ROW SHARE on ch_chunks) while the other session
        // waits for that table; it is not held up, and commits. Then the other session has the table, and the count's
        // transaction waits behind it with its own request and nothing else.
        UploadHooks.outcome(asked)
        val mode=eventually(run)(waiters(observer,"ch_chunks").find(_._1==script).map(_._2)).getOrElse(fail("the count did not come to wait for ch_chunks"))
        assertEquals((mode,tableLocks(observer,script)),("AccessShareLock",List(("ch_chunks","AccessShareLock",false))))
      } finally { sources.rollback(); exclusive.commit() }
      val ran=ended(run)
      assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","20","0"),ran.all)
    }}}
    assertEquals(f.chunks(replaced),before.map(_.unserved))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: the script as shipped gives every statement of an apply a transaction with a bound of its own, a transaction_timeout of 60 s") { archive { f =>
    val k=kept(f)
    val before=f.chunks; val expected=toClear(f,k)
    // What a statement of the script cannot say of itself is read where its update runs: a statement trigger writes
    // down the bound of the transaction that fires it. The group's database outlives the case, so the case removes
    // the three objects it makes, and before it makes them what a case that died may have left.
    def remove(): Unit = f.db.transaction(c => List("DROP TRIGGER IF EXISTS unserved_bound_seen ON ch_chunks","DROP FUNCTION IF EXISTS unserved_bound_seen()","DROP TABLE IF EXISTS unserved_bound_seen").foreach(Sql.exec(c,_)))
    remove()
    try {
      f.db.transaction { c =>
        Sql.exec(c,"CREATE TABLE unserved_bound_seen(bound text NOT NULL)")
        Sql.exec(c,"CREATE FUNCTION unserved_bound_seen() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO unserved_bound_seen VALUES (current_setting('transaction_timeout')); RETURN NULL; END $$")
        Sql.exec(c,"CREATE TRIGGER unserved_bound_seen BEFORE UPDATE ON ch_chunks FOR EACH STATEMENT EXECUTE FUNCTION unserved_bound_seen()")
      }
      val ran=applied(f.config,"batch_rows"->"32","pause_seconds"->"0")
      assertEquals((ran.last,ran.value("UNSERVED.cleared")),("UNSERVED.result|cleared","120"),ran.all)
      assert(ran.batches.size>4,ran.all)
      assertEquals(f.db.transaction(c => Sql.rows(c,"SELECT bound FROM unserved_bound_seen")(_.getString(1))),List.fill(ran.batches.size)("1min"))
    } finally remove()
    assertEquals(f.chunks,before.map(row => if(expected(row.id)) row.unserved else row))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: the bound ends a statement's transaction that is held longer than it, by ending the session, and nothing of that transaction stays: with a bound of 2 s, a statement that has cleared its eight chunks and is held before its commit by another session's lock ends with the timeout's error, those chunks keep their vectors, the statement before it stays committed, and the run made again clears the rest") { archive { f =>
    val replaced=replacedBefore(f)
    val before=f.chunks(replaced)
    // What holds a statement after its update is a trigger of the case: at the end of a statement that updated chunks
    // it says how many of them the statement cleared, and then asks for a lock that another session of the case may
    // hold. The group's database outlives the case, so the case removes the two objects it makes, and before it makes
    // them what a case that died may have left.
    val lock=2026120511L
    def remove(): Unit = f.db.transaction(c => List("DROP TRIGGER IF EXISTS unserved_bound_held ON ch_chunks","DROP FUNCTION IF EXISTS unserved_bound_held()").foreach(Sql.exec(c,_)))
    remove()
    try {
      f.db.transaction { c =>
        Sql.exec(c,"CREATE FUNCTION unserved_bound_held() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE NOTICE 'HELD.cleared|%', (SELECT count(*) FROM changed WHERE embedding IS NULL); PERFORM pg_advisory_xact_lock_shared("+lock+"); RETURN NULL; END $$")
        Sql.exec(c,"CREATE TRIGGER unserved_bound_held AFTER UPDATE ON ch_chunks REFERENCING NEW TABLE AS changed FOR EACH STATEMENT EXECUTE FUNCTION unserved_bound_held()")
      }
      withBound("2s") { file => OwnedDatabase.connected(f.config) { holder =>
        holder.setAutoCommit(false)
        // Statements of eight chunks with a wait after each. The first clears eight and commits; during the wait that
        // follows, another session takes the lock that the trigger asks for. The second statement clears its eight
        // chunks and is held at its end, before its commit, until the bound of its transaction ends it.
        val (_,run)=UploadHooks.started("clear-unserved-vectors")(psqlIn(f.config,Session(file=file),confirmed(f.config)++List("batch_rows"->"8","pause_seconds"->"2","from_generation"->replaced.toString)))
        val deadline=System.nanoTime()+childLimit.toNanos
        while(f.chunks(replaced).count(_.vector.isEmpty)<8 && !run.isDone && System.nanoTime()<deadline) Thread.sleep(5)
        assertEquals(f.chunks(replaced).count(_.vector.isEmpty),8,"the generation's first statement cleared eight chunks")
        Sql.one(holder,"SELECT pg_advisory_xact_lock(?)",lock)(_ => ())
        val ran=try ended(run) finally holder.rollback()
        assertEquals(ran.exit,2,ran.all)
        assert(ran.err.contains("terminating connection due to transaction timeout") && ran.err.contains("PL/pgSQL function unserved_bound_held()"),ran.all)
        // Each statement's trigger saw eight chunks cleared; only the first statement committed and was announced.
        assertEquals(("""HELD\.cleared\|(\d+)""".r.findAllMatchIn(ran.err).map(_.group(1)).toList,ran.lines.filter(_.startsWith("UNSERVED.result")),ran.batches.map(_._3)),(List("8","8"),Nil,List(8)),ran.all)
      }}
      assertEquals(f.chunks(replaced),before.take(8).map(_.unserved)++before.drop(8))
    } finally remove()
    val again=applied(f.config)
    assertEquals((again.last,again.value("UNSERVED.cleared")),("UNSERVED.result|cleared","12"),again.all)
    assertEquals(f.chunks(replaced),before.map(_.unserved))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: the bound of a transaction counts from the statement that sets it, before the transaction's request for ch_chunks: with a bound of 2 s, a statement's transaction that waits for the table behind another session is ended by its bound, before the script's lock_timeout of 5 s, and has changed nothing; the statement before it stays committed") { archive { f =>
    val replaced=replacedBefore(f)
    val before=f.chunks(replaced)
    withBound("2s") { file => OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      // Statements of eight chunks with a wait after each. The first clears eight; during the wait that follows another
      // session takes the table. The second statement's transaction sets its bound and then asks for the table: the
      // wait for the table is inside the bound, which ends it before the script's lock_timeout of 5 s would.
      val (_,run)=UploadHooks.started("clear-unserved-vectors")(psqlIn(f.config,Session(file=file),confirmed(f.config)++List("batch_rows"->"8","pause_seconds"->"2","from_generation"->replaced.toString)))
      val deadline=System.nanoTime()+childLimit.toNanos
      while(f.chunks(replaced).count(_.vector.isEmpty)<8 && !run.isDone && System.nanoTime()<deadline) Thread.sleep(5)
      assertEquals(f.chunks(replaced).count(_.vector.isEmpty),8,"the generation's first statement cleared eight chunks")
      Sql.exec(holder,"LOCK TABLE ch_chunks IN ACCESS EXCLUSIVE MODE")
      val ran=try ended(run) finally holder.rollback()
      assertEquals(ran.exit,2,ran.all)
      assert(ran.err.contains("terminating connection due to transaction timeout") && ran.err.contains("""SQL statement "LOCK TABLE ch_chunks IN ROW EXCLUSIVE MODE""""),ran.all)
      assertEquals((ran.lines.filter(_.startsWith("UNSERVED.result")),ran.batches.map(_._3)),(Nil,List(8)),ran.all)
    }}
    assertEquals(f.chunks(replaced),before.take(8).map(_.unserved)++before.drop(8))
    val again=applied(f.config)
    assertEquals((again.last,again.value("UNSERVED.cleared")),("UNSERVED.result|cleared","12"),again.all)
    assertEquals(f.chunks(replaced),before.map(_.unserved))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: the transaction that counts what a generation has left has the same bound, set before its request for ch_chunks: with a bound of 2 s, a count that waits for the table behind another session is ended in the same way, and the statements before it stay committed") { archive { f =>
    val generations=List(replacedBefore(f),replacedBefore(f))
    val before=generations.flatMap(f.chunks)
    def cleared: Int = generations.map(f.chunks(_).count(_.vector.isEmpty)).sum
    withBound("2s") { file => OwnedDatabase.connected(f.config) { holder =>
      holder.setAutoCommit(false)
      // Statements of at most 30 chunks: each generation's 20 are one statement, and the script waits once it has
      // cleared 30, which is after the second generation's statement and before that generation's count. During that
      // wait another session takes the table; the count's transaction sets its bound and then asks for the table.
      val (_,run)=UploadHooks.started("clear-unserved-vectors")(psqlIn(f.config,Session(file=file),confirmed(f.config)++List("batch_rows"->"30","pause_seconds"->"2")))
      val deadline=System.nanoTime()+childLimit.toNanos
      while(cleared<40 && !run.isDone && System.nanoTime()<deadline) Thread.sleep(5)
      assertEquals(cleared,40,"both generations' statements cleared their chunks")
      Sql.exec(holder,"LOCK TABLE ch_chunks IN ACCESS EXCLUSIVE MODE")
      val ran=try ended(run) finally holder.rollback()
      assertEquals(ran.exit,2,ran.all)
      assert(ran.err.contains("terminating connection due to transaction timeout") && ran.err.contains("""SQL statement "LOCK TABLE ch_chunks IN ACCESS SHARE MODE""""),ran.all)
      assertEquals((ran.lines.filter(_.startsWith("UNSERVED.result")),ran.batches.filter(found => generations.contains(found._2)).map(_._3)),(Nil,List(20,20)),ran.all)
    }}
    assertEquals(generations.flatMap(f.chunks),before.map(_.unserved))
    val again=applied(f.config)
    assertEquals((again.last,again.value("UNSERVED.cleared"),again.value("UNSERVED.passed_over")),("UNSERVED.result|cleared","0","0"),again.all)
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: the bound ends with its transaction, so the waits between statements are not counted: with a bound of 2 s, one chunk a statement and a wait of 3 s after each, an apply goes on through its waits") { archive { f =>
    val replaced=replacedBefore(f)
    val before=f.chunks(replaced)
    val ran=withBound("2s") { file =>
      psqlIn(f.config,Session(file=file),confirmed(f.config)++List("batch_rows"->"1","pause_seconds"->"3","max_batches"->"2","from_generation"->replaced.toString))
    }
    assertEquals(ran.exit,0,ran.all)
    assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.waits"),ran.batches.map(_._3)),("UNSERVED.result|slice-complete","2","2",List(1,1)),ran.all)
    assertEquals(f.chunks(replaced),before.take(2).map(_.unserved)++before.drop(2))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: a bound that the session began with ends no wait of an apply, because the script gives its session none before its loop: in a session that began with a transaction_timeout of 1 s, an apply of the script as shipped, one chunk a statement and a wait of 2 s after each, goes on through its waits") { archive { f =>
    val replaced=replacedBefore(f)
    val before=f.chunks(replaced)
    val ran=psqlIn(f.config,Session(options=Some("-c transaction_timeout=1s")),confirmed(f.config)++List("batch_rows"->"1","pause_seconds"->"2","max_batches"->"2","from_generation"->replaced.toString))
    assertEquals(ran.exit,0,ran.all)
    assertEquals((ran.last,ran.value("UNSERVED.cleared"),ran.value("UNSERVED.waits"),ran.batches.map(_._3)),("UNSERVED.result|slice-complete","2","2",List(1,1)),ran.all)
    assertEquals(f.chunks(replaced),before.take(2).map(_.unserved)++before.drop(2))
    assertEquals(f.broken,Nil)
  }}
  test("E2.R11: the bound is of its transaction alone: after an apply of the script as shipped the session's own transaction_timeout is the 0 that the script gave it before its loop, not the 60 s of its statements") { archive { f =>
    val replaced=replacedBefore(f)
    val before=f.chunks(replaced)
    val ran=psqlIn(f.config,Session(after=Some("DO $$ BEGIN RAISE NOTICE 'AFTER.transaction_timeout|%', current_setting('transaction_timeout'); END $$")),confirmed(f.config)++List("batch_rows"->"8","pause_seconds"->"0"))
    assertEquals(ran.exit,0,ran.all)
    assertEquals((ran.last,ran.value("UNSERVED.cleared"),"""AFTER\.transaction_timeout\|(\S+)""".r.findFirstMatchIn(ran.err).map(_.group(1))),("UNSERVED.result|cleared","20",Some("0")),ran.all)
    assertEquals(f.chunks(replaced),before.map(_.unserved))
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
    val (claim,rows,staged)=f.stopped("b")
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

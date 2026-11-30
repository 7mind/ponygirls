package ponygirls.retrieval.postgres

import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.*
import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.sql.{Connection,DriverManager}
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Every table of the library's schema, read from the catalogue: a table added by a later migration is covered too. */
private[postgres] final case class SchemaSnapshot(rows: Map[String,Set[Json]],foreignKeys: List[SchemaSnapshot.ForeignKey]) {
  import SchemaSnapshot.*
  /** The rows derived from one source: its source row and, transitively, every row whose foreign key reaches a derived row. */
  def derived(namespace: String,id: String): Map[String,Set[Json]] = {
    val seed=rows.map((table,values) => table -> (if(table==SourcesTable) values.filter(r => field(r,"namespace")==Json.fromString(Jdbc.key(namespace)) && field(r,"id")==Json.fromString(Jdbc.key(id))) else Set.empty[Json]))
    Iterator.iterate(seed) { current =>
      foreignKeys.foldLeft(current) { (acc,fk) =>
        acc.updated(fk.child,acc(fk.child)++rows(fk.child).filter(row => acc(fk.parent).exists(parent => fk.columns.forall((c,p) => field(row,c)==field(parent,p)))))
      }
    }.sliding(2).collectFirst { case Seq(a,b) if a==b => a }.get
  }
  /** Rows of the namespace in which any column holds the encoded id, whether or not a foreign key declares the reference. */
  def mentioning(namespace: String,id: String): Map[String,Set[Json]] =
    rows.map((table,values) => table -> values.filter(r => field(r,"namespace")==Json.fromString(Jdbc.key(namespace)) && r.asObject.exists(_.values.exists(_==Json.fromString(Jdbc.key(id)))))).filter(_._2.nonEmpty)
}
private[postgres] object SchemaSnapshot {
  val SourcesTable = "pony_retrieval_sources"
  final case class ForeignKey(child: String,parent: String,columns: List[(String,String)])
  private def field(row: Json,name: String): Json = row.hcursor.downField(name).focus.getOrElse(Json.Null)
  /** Rows of the given namespaces in tables with a namespace column; every row of the others. */
  def read(c: Connection,namespaces: Set[String]): SchemaSnapshot = {
    val tables=Jdbc.rows(c,"""SELECT t.relname,EXISTS(SELECT 1 FROM pg_attribute a WHERE a.attrelid=t.oid AND a.attname='namespace' AND NOT a.attisdropped)
      FROM pg_class t JOIN pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname=current_schema() AND t.relkind='r' AND t.relname LIKE 'pony\_retrieval\_%'""")(r => (r.getString(1),r.getBoolean(2)))
    val keys=namespaces.toList.sorted.map(Jdbc.key)
    val rows=tables.map { (table,scoped) =>
      // Table names come from the catalogue, not from a caller.
      val where=if(scoped) s" WHERE namespace IN (${keys.map(_ => "?").mkString(",")})" else ""
      table -> Jdbc.rows(c,s"SELECT row_to_json(t)::text FROM $table t$where",(if(scoped) keys else Nil)*)(r => io.circe.parser.parse(r.getString(1)).toOption.get).toSet
    }.toMap
    val foreignKeys=Jdbc.rows(c,"""SELECT child.relname,parent.relname,
        array_to_string(array(SELECT a.attname FROM unnest(k.conkey) WITH ORDINALITY u(n,i) JOIN pg_attribute a ON a.attrelid=k.conrelid AND a.attnum=u.n ORDER BY u.i),','),
        array_to_string(array(SELECT a.attname FROM unnest(k.confkey) WITH ORDINALITY u(n,i) JOIN pg_attribute a ON a.attrelid=k.confrelid AND a.attnum=u.n ORDER BY u.i),',')
      FROM pg_constraint k JOIN pg_class child ON child.oid=k.conrelid JOIN pg_class parent ON parent.oid=k.confrelid JOIN pg_namespace n ON n.oid=child.relnamespace
      WHERE k.contype='f' AND n.nspname=current_schema() AND child.relname LIKE 'pony\_retrieval\_%'""")(r => ForeignKey(r.getString(1),r.getString(2),r.getString(3).split(',').toList.zip(r.getString(4).split(',').toList)))
    assert(rows.contains(SourcesTable) && foreignKeys.forall(fk => rows.contains(fk.child) && rows.contains(fk.parent)),"retrieval schema not found")
    SchemaSnapshot(rows,foreignKeys)
  }
}

/** Purge, stated against the port and run on both implementations. */
abstract class PurgeTest extends BackendSuite {
  import ControlledFixtures.*
  import IndexingChoice.*
  protected val policy: IndexingPolicy = IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
  /** The same history for the source that is purged, a source beside it and a source of the same id in another namespace,
    * in account-controlled indexes: a publication, a newer head with an accepted batch, superseded before publication
    * by a head that an opted-out owner parks. */
  protected final class History(db: IndexFixture) {
    private val owner=s"${db.namespace}/owner"
    private val elsewhere=db.beside(db.profile)
    val index: IndexUnderTest = db.open(db.profile,db.candidatesPerLeg,Some(policy))
    val other: IndexUnderTest = elsewhere.open(elsewhere.profile,elsewhere.candidatesPerLeg,Some(policy))
    private val subjects=List(index -> "purged",index -> "kept",other -> "purged")
    private def choice(value: IndexingChoice): Unit = db.backend.choose(policy,owner,value)
    private def projected(id: String,version: String,text: String): SourceProjection =
      source(id,text,Set("reader","writer")).copy(version=version,chunks=List(InputChunk("a",s"$text a",provenance),InputChunk("b",s"$text b",provenance)),owners=Set(owner))
    private def claimed(store: IndexUnderTest,id: String): WorkClaim = Iterator.continually(store.unit(_.claim(120,Instant.now()))).map(_.get).find(_.sourceId==id).get
    subjects.foreach { (store,id) =>
      store.put(projected(id,"version-1","alpha"))
      val first=claimed(store,id)
      store.unit { u => u.accept(first,0,List(vector,vector)); u.publish(first) }
      // A newer head with an accepted batch, superseded before publication.
      store.put(projected(id,"version-2","alpha newer"))
      val second=claimed(store,id)
      store.unit(_.accept(second,0,List(vector)))
    }
    // An opted-out owner parks the next head.
    choice(Disable)
    subjects.foreach((store,id) => store.put(projected(id,"version-3","alpha parked")))
    choice(Enable)
    /** What each index finds, mode by mode. */
    def found: List[(List[RetrievalHit],List[RetrievalHit])] = modes.map(mode => (index.search(query(mode)).hits,other.search(query(mode)).hits))
  }
  /** Nothing of the source is left for a query to see; an implementation with rows a case can read adds their absence. */
  protected def assertGone(f: IndexFixture,id: String): Unit = modes.foreach(mode => assert(!f.index.visible(query(mode),id),s"$mode $id"))

  test("Effectual-GoodCommunication: purge of a source with a publication, a superseded job and a parked head leaves the source beside it and its namesake in another namespace as they were") {
    val history=new History(fixture())
    val before=history.found
    before.foreach((here,there) => assertEquals((here.map(_.id).toSet,there.map(_.id)),(Set("kept","purged"),List("purged"))))
    history.index.purge("purged")
    val after=history.found
    assertEquals(after,before.map((here,there) => (here.filter(_.id=="kept"),there)))
    // Idempotent; a source that never existed is a no-op.
    history.index.purge("purged"); history.index.purge("never-projected")
    assertEquals(history.found,after)
    modes.foreach(mode => assert(!history.index.visible(query(mode),"purged")))
  }

  test("Effectual-GoodCommunication: a worker whose claimed source is purged during the model call is refused and re-creates nothing") {
    val f=fixture(); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("purged","alpha",Set("reader")).copy(chunks=List(InputChunk("a","alpha a",provenance),InputChunk("b","alpha b",provenance))))
    f.index.put(source("kept","alpha",Set("reader")))
    val embedder=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = f.index.store.unit(_.purge("purged")).as(text.map(_ => vector))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    // The first claim is the first source by id: "kept" < "purged". Process "kept" with an embedder that does not purge.
    val plain=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => vector))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    val clock=new ManualClock(Instant.parse("2030-01-01T00:00:00Z"))
    assertEquals(new IndexingWorker(f.index.store,plain,1,30,100.millis,clock.now,_ => IO.unit).once.unsafeRunSync(),true)
    val worker=new IndexingWorker(f.index.store,embedder,1,30,100.millis,clock.now,event => IO(events.add(event)).void)
    assertEquals(worker.once.attempt.unsafeRunSync().left.map(refusal),Left("stale-claim"))
    assertEquals(events.asScala.toList,List(IndexingEvent.AttemptFailed(f.namespace,"purged",1,None,"stale-claim")))
    assertGone(f,"purged")
    clock.advance(RetrievalUnit.RetryCap)
    assertEquals(worker.once.unsafeRunSync(),false)
    assertGone(f,"purged")
    modes.foreach(mode => assertEquals(f.index.search(query(mode)).hits.map(_.id),List("kept")))
  }

  test("Effectual-GoodCommunication: after a purge every call of a held claim is refused: accept, renew, publish, fail") {
    val f=fixture(); f.index.put(source("purged","alpha",Set("reader")))
    val claim=f.index.claim().get
    f.index.unit(_.accept(claim,0,List(vector)))
    f.index.purge("purged")
    assertEquals(intercept[RetrievalError](f.index.unit(_.accepted(claim,0,1))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](f.index.unit(_.accept(claim,0,List(vector)))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](f.index.unit(_.renew(claim,30))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](f.index.unit(_.publish(claim))).code,"stale-claim")
    assertEquals(f.index.unit(_.fail(claim,Instant.now())),None)
    assertEquals(f.index.claim(),None)
    assertGone(f,"purged")
  }
}
class MemoryPurgeTest extends PurgeTest with OnMemory
/** Beside the dual cases, what only PostgreSQL has: the rows of every table, read from the catalogue, and transactions
  * that wait for each other's locks. */
class PostgresPurgeTest extends PurgeTest with OnPostgres {
  import ControlledFixtures.*
  private def snapshot(namespaces: Set[String]): SchemaSnapshot = PostgresBackend.tx(c => SchemaSnapshot.read(c,namespaces))
  private def assertNoRows(namespace: String,id: String): Unit = {
    val after=snapshot(Set(namespace))
    assertEquals(after.derived(namespace,id).filter(_._2.nonEmpty),Map.empty[String,Set[Json]])
    assertEquals(after.mentioning(namespace,id),Map.empty[String,Set[Json]])
  }
  override protected def assertGone(f: IndexFixture,id: String): Unit = { super.assertGone(f,id); assertNoRows(f.namespace,id) }

  test("Effectual-GoodCommunication: purge deletes every row derived from the source in every table, and nothing of another source or namespace") {
    val history=new History(fixture())
    val namespaces=Set(history.index.namespace,history.other.namespace)
    val before=snapshot(namespaces)
    val derived=before.derived(history.index.namespace,"purged")
    // The history reaches every table that refers to a source, directly or through another table.
    val referring=Iterator.iterate(Set(SchemaSnapshot.SourcesTable))(known => known++before.foreignKeys.filter(fk => known(fk.parent)).map(_.child)).sliding(2).collectFirst { case Seq(a,b) if a==b => a }.get
    referring.foreach(table => assert(derived(table).nonEmpty,s"no row of the purged source in $table"))
    history.index.purge("purged")
    val after=snapshot(namespaces)
    assertEquals(after.rows,before.rows.map((table,rows) => table -> (rows--derived(table))))
    assertEquals(after.mentioning(history.index.namespace,"purged"),Map.empty[String,Set[Json]])
    // Idempotent; a source that never existed is a no-op.
    history.index.purge("purged"); history.index.purge("never-projected")
    assertEquals(snapshot(namespaces),after)
    modes.foreach { mode =>
      assertEquals(history.index.search(query(mode)).hits.map(_.id),List("kept")); assertEquals(history.other.search(query(mode)).hits.map(_.id),List("purged"))
    }
  }

  /** Runs `held` in an open transaction on one connection, starts `waiting` on another, observes that it waits for a
    * lock held by the first, then commits the first and returns the outcome of the second. */
  private def interleave[A,B](f: PgFixture)(held: Connection => A)(waiting: Connection => B): (A,Either[Throwable,B]) =
    Using.resource(DriverManager.getConnection(f.url,"postgres","")) { holder =>
      holder.setAutoCommit(false)
      val first=held(holder)
      val holderPid=Jdbc.one(holder,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val outcome=(for {
        pid <- Deferred[IO,Int]
        second <- IO.blocking(f.tx { c => pid.complete(Jdbc.one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get).unsafeRunSync(); waiting(c) }).attempt.start
        waiter <- pid.get
        _ <- waitBlocked(f,holderPid,waiter)
        _ <- IO.blocking(holder.commit())
        result <- second.joinWithNever
      } yield result).timeout(30.seconds).unsafeRunSync()
      (first,outcome)
    }
  /** Waits for an observed state, the second transaction blocked by the first one's lock; it retries no assertion. */
  private def waitBlocked(f: PgFixture,holder: Int,waiter: Int): IO[Unit] =
    IO.blocking(f.tx(c => Jdbc.one(c,"SELECT ?=ANY(pg_blocking_pids(?))",holder,waiter)(_.getBoolean(1)).contains(true)))
      .flatMap(blocked => if(blocked) IO.unit else IO.sleep(10.millis) *> waitBlocked(f,holder,waiter))

  test("Effectual-GoodCommunication: a put whose source row is purged after its insert found the row completes as a fresh projection") {
    val f=new PgFixture(Some(profile)); f.store.put(source("raced","alpha old",Set("reader")))
    val claim=f.tx(c => f.index.claim(c,30,Instant.now())).get
    val renewed=source("raced","alpha renewed",Set("reader")).copy(version="version-2")
    def pidOf(c: Connection): Int = Jdbc.one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
    // A worker renewing its lease holds the source row. Behind it the purge waits, and behind the purge the put's lock of
    // the row it found: when the holder commits, the purge deletes the row before the put can lock it.
    val (purged,put)=Using.resource(DriverManager.getConnection(f.url,"postgres","")) { holder =>
      holder.setAutoCommit(false)
      f.index.renew(holder,claim,30)
      (for {
        purgePid <- Deferred[IO,Int]
        purge <- IO.blocking(f.tx { c => purgePid.complete(pidOf(c)).unsafeRunSync(); f.index.purge(c,"raced") }).attempt.start
        purger <- purgePid.get
        _ <- waitBlocked(f,pidOf(holder),purger)
        putPid <- Deferred[IO,Int]
        put <- IO.blocking(f.tx { c => putPid.complete(pidOf(c)).unsafeRunSync(); f.index.put(c,renewed) }).attempt.start
        putter <- putPid.get
        _ <- waitBlocked(f,purger,putter)
        _ <- IO.blocking(holder.commit())
        purged <- purge.joinWithNever
        put <- put.joinWithNever
      } yield (purged,put)).timeout(30.seconds).unsafeRunSync()
    }
    assertEquals(purged,Right(()))
    assertEquals(put,Right(()))
    assertEquals(f.tx(c => Jdbc.one(c,"SELECT epoch,version FROM pony_retrieval_sources WHERE namespace=? AND id=?",Jdbc.key(f.index.namespace),Jdbc.key("raced"))(r => (r.getLong(1),Jdbc.unkey(r.getString(2))))),Some((1L,"version-2")))
    assertEquals(intercept[RetrievalError](f.tx(c => f.index.accept(c,claim,0,List(vector)))).code,"stale-claim")
    f.store.publishAll()
    modes.foreach(mode => assertEquals(f.store.search(query(mode)).hits.map(h => (h.id,h.version,h.chunk.text)),List(("raced","version-2","alpha renewed"))))
  }
  test("Effectual-GoodCommunication: a purge that waits for an uncommitted publication deletes what that publication commits") {
    val f=new PgFixture(Some(profile)); f.store.put(source("purged","alpha",Set("reader"))); f.store.put(source("kept","alpha",Set("reader")))
    val claim=f.tx(c => f.index.claim(c,30,Instant.now())).get
    assertEquals(claim.sourceId,"kept"); f.tx { c => f.index.accept(c,claim,0,List(vector)); f.index.publish(c,claim) }
    val held=f.tx(c => f.index.claim(c,30,Instant.now())).get
    f.tx(c => f.index.accept(c,held,0,List(vector)))
    val (generation,purged)=interleave(f)(c => f.index.publish(c,held))(c => f.index.purge(c,"purged"))
    assertEquals(purged,Right(()))
    assertEquals(f.tx(c => Jdbc.one(c,"SELECT count(*) FROM pony_retrieval_generations WHERE namespace=? AND id=?",Jdbc.key(f.index.namespace),generation)(_.getLong(1))),Some(0L))
    assertNoRows(f.index.namespace,"purged")
    modes.foreach(mode => assertEquals(f.store.search(query(mode)).hits.map(_.id),List("kept")))
  }

  test("Effectual-GoodCommunication: a publication that waits for an uncommitted purge is refused as stale and re-creates nothing") {
    val f=new PgFixture(Some(profile)); f.store.put(source("purged","alpha",Set("reader")))
    val claim=f.tx(c => f.index.claim(c,30,Instant.now())).get
    f.tx(c => f.index.accept(c,claim,0,List(vector)))
    val (_,published)=interleave(f)(c => f.index.purge(c,"purged"))(c => f.index.publish(c,claim))
    assertEquals(published.left.map { case e: RetrievalError => e.code; case other => other.toString },Left("stale-claim"))
    assertNoRows(f.index.namespace,"purged")
  }
}

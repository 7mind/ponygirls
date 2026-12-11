package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import scala.concurrent.duration.*

/** The erasure of the vectors of a space of the form `text` to which no reference is left
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R17 to SV.R20, SV.R29): the erasing unit
  * ([[TextVectorErasure]]) and the maintenance pass that runs it ([[PostgresMaintenance]]), on the suite's database,
  * by the server's own statements: its worker's batches, its purge, its pass, its loop.
  *
  * A vector that a reference names is never erased: by a unit beside a batch that has stored it and not yet referred
  * to it (N5), beside two batches (N19), of a publication that stopped (N13), of a text that another piece or
  * another owner has (N4, N18). What the two stores answer alike of the erasure is StorageMaintenanceContract's. */
final class TextVectorErasureTest extends munit.FunSuite {
  import VectorRetentionFixtures.*
  override val munitTimeout=3.minutes
  private def space(store: PostgresStore,config: Config): StoredVector.Text =
    store.db.transaction(StoredVector.of(_,EmbeddingSpaceDescriptor.from(config.embedding).id)) match {
      case Some(text: StoredVector.Text) => text
      case other => fail(s"the space of a configuration of the form text is $other")
    }
  private def text(run: (Archive,StoredVector.Text) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),SpaceForm.Text)(store => run(new Archive(store),space(store,store.config)))
  /** The queue, in the order in which its rows were added: space, owner, key. */
  private def queue(f: Archive): List[(String,String,String)] = f.db.transaction(c => Sql.rows(c,"SELECT space,owner,encode(text_key,'hex') FROM ch_text_erasures ORDER BY id")(r => (r.getString(1),r.getString(2),r.getString(3))))
  /** The vector rows of `space`: owner, key, and the transaction that wrote the row (a row written again has another). */
  private def vectors(f: Archive,space: StoredVector.Text): List[(String,String,String)] =
    f.db.transaction(c => Sql.rows(c,s"SELECT owner,encode(text_key,'hex'),xmin::text FROM ${space.vectors} ORDER BY 1,2")(r => (r.getString(1),r.getString(2),r.getString(3))))
  private def keys(f: Archive,space: StoredVector.Text,owner: String): Set[String] = vectors(f,space).collect { case (`owner`,key,_) => key }.toSet
  private def finding(ordinal: Int): String = StoredVector.key(s"finding number $ordinal")
  private def findings(ordinals: Range): Set[String] = ordinals.map(finding).toSet
  /** One unit for `owner` in `space`, as the pass runs it: a transaction of its own on the view of long background work. */
  private def unit(db: Database,space: StoredVector.Text,owner: String,bound: Int,wait: FiniteDuration): TextVectorErasure.Outcome =
    db.maintenance.transaction(TextVectorErasure.unit(_,space.space,owner,bound,wait))
  /** The pass's steps with the production bounds of the erasure, on the store's view of long background work. */
  private def maintenance(f: Archive): PostgresMaintenance = new PostgresMaintenance(f.db.maintenance,f.log.logger)
  private def erasures(f: Archive): List[String] = f.log.lines.filter(_.startsWith("text vectors erased"))
  private def search(f: Archive,owner: String,ordinal: Int): List[(UUID,Double)] =
    f.store.search.search(owner,SearchQuery("",SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),100,0),Some(embedding(s"finding number $ordinal"))).hits.map(hit => hit.session.id -> math.rint(hit.score*1e6)/1e6)

  /** While `body` runs, the insertion of a reference of `owner` into `space` waits for a lock that this fixture
    * holds, until `release` is called: a batch of that owner is then held between its vectors and its references
    * (SV.R6's statements 4 and 5), under the owner's lock, which it took before. `body` gets `release`; the lock is
    * released when it ends in any case, and the trigger goes. */
  private def holdingReferences[A](f: Archive,space: StoredVector.Text,owner: String)(body: (() => Unit) => A): A = {
    val gate=TextVectorErasureTest.gate
    f.db.transaction { c =>
      Sql.exec(c,"CREATE OR REPLACE FUNCTION text_vector_test_gate() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.owner=TG_ARGV[0] THEN PERFORM pg_advisory_xact_lock_shared(TG_ARGV[1]::bigint); END IF; RETURN NEW; END $$")
      Sql.exec(c,s"CREATE TRIGGER text_vector_test_gate BEFORE INSERT ON ${space.pieces} FOR EACH ROW EXECUTE FUNCTION text_vector_test_gate('$owner','$gate')"); ()
    }
    val (taken,released)=(new CountDownLatch(1),new CountDownLatch(1))
    // The holder's transaction sends a statement every second while it holds the gate: it is never idle for long.
    val holder=IO.blocking(f.db.transaction { c => Sql.exec(c,"SELECT pg_advisory_xact_lock(?)",gate); taken.countDown(); while(!released.await(1,TimeUnit.SECONDS)) Sql.exec(c,"SELECT 1"); () }).start.unsafeRunSync()
    assert(taken.await(30,TimeUnit.SECONDS),"the fixture's gate was not taken")
    def release(): Unit = { released.countDown(); holder.joinWithNever.unsafeRunTimed(30.seconds).getOrElse(fail("the fixture's gate was not released")) }
    // The body's own failure is the case's: it is raised before a failure of the gate's end.
    val outcome=scala.util.Try(body(() => release()))
    val ended=scala.util.Try(release())
    f.db.transaction { c => Sql.exec(c,s"DROP TRIGGER text_vector_test_gate ON ${space.pieces}"); Sql.exec(c,"DROP FUNCTION text_vector_test_gate()"); () }
    val result=outcome.get; ended.get; result
  }
  /** A pool beside the store's, for what a case reads of PostgreSQL's locks while it holds transactions of the
    * store's pool: a held batch and the fixture's gate keep that pool's admission. */
  private def watching(f: Archive): Database = f.store.under(f.config,SpaceForm.Text).db
  /** The transactions that wait at the fixture's gate ([[holdingReferences]]), read on `watch`. */
  private def heldAtGate(watch: Database): Int = watch.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND NOT granted AND classid=0 AND objid=? AND objsubid=1",TextVectorErasureTest.gate.toInt)(_.getInt(1)).get)
  /** The requests for the lock of `owner` in `space` as PostgreSQL has them: (mode, granted), in no order. */
  private def ownerLocks(watch: Database,space: StoredVector.Text,owner: String): List[(String,Boolean)] = watch.transaction { c =>
    Sql.rows(c,"""SELECT l.mode,l.granted FROM pg_locks l,(SELECT hashtextextended(?,0) AS key) k
      WHERE l.locktype='advisory' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND l.objsubid=1
        AND l.classid::bigint=((k.key>>32) & 4294967295) AND l.objid::bigint=(k.key & 4294967295)""",space.lock(owner))(r => (r.getString(1),r.getBoolean(2)))
  }
  /** Waits until `reached` (UploadHooks.patience). A unit of `running` that has ended meanwhile is the failure: its
    * own, where it failed. */
  private def eventually(clue: String,running: java.util.concurrent.Future[?]*)(reached: => Boolean): Unit = {
    val arrived=UploadHooks.await(reached || running.exists(_.isDone))
    running.filter(_.isDone).foreach { ended => UploadHooks.outcome(ended); fail(s"a unit ended before: $clue") }
    assert(arrived,clue)
  }
  /** `unit` on a thread of its own. */
  private def aside[A](name: String)(unit: => A): java.util.concurrent.Future[A] = UploadHooks.started(name)(unit)._2
  /** The end of a unit that was let go: its result, or its failure. */
  private def ended[A](task: java.util.concurrent.Future[A]): A =
    try task.get(60,TimeUnit.SECONDS) catch { case failed: java.util.concurrent.ExecutionException => throw failed.getCause }
  /** A session of `owner` whose pieces are the findings `ordinals`, published by the store's worker. */
  private def published(f: Archive,owner: String,ordinals: Range): UUID = { val session=f.first(owner,findingsOf(ordinals)); drain(f.worker); f.published(owner,session); session }
  /** One message a finding: each one piece, of the text `finding number <ordinal>`, of the one passage alpha. */
  private def findingsOf(ordinals: Range): List[Message] = ordinals.toList.zipWithIndex.map((ordinal,position) => message(if(position==0) "n0-alpha" else s"k$position-alpha",position,s"finding number $ordinal"))
  /** While `body` runs, a unit that takes the queue's row of `owner` and `key` fails at its end: a deferred trigger
    * of the fixture on the queue's deleted rows, which raises for that row alone. */
  private def failingAt(f: Archive,owner: String,key: String)(body: => Unit): Unit = {
    f.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION text_vector_test_refuse_row() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF OLD.owner=TG_ARGV[0] AND encode(OLD.text_key,'hex')=TG_ARGV[1] THEN RAISE EXCEPTION 'the fixture refuses the unit that takes this row'; END IF; RETURN NULL; END $$")
      Sql.exec(c,s"CREATE CONSTRAINT TRIGGER text_vector_test_refuse_row AFTER DELETE ON ch_text_erasures DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION text_vector_test_refuse_row('$owner','$key')"); ()
    }
    try body finally f.db.transaction { c => Sql.exec(c,"DROP TRIGGER text_vector_test_refuse_row ON ch_text_erasures"); Sql.exec(c,"DROP FUNCTION text_vector_test_refuse_row()"); () }
  }

  test("SV.R19, SV.R29: the production bounds of the erasure: a unit takes 1,000 queue rows and waits 5 seconds for its owner's lock, and never more than a quarter of its session's lock timeout") {
    assertEquals((TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait),(1000,5.seconds))
    text { (f,space) =>
      // The wait that a unit's session is given, read where the unit has set it: by the bound it was asked with, and by
      // the session's own lock timeout where a quarter of that is less. A session without a lock timeout has the bound.
      def waited(session: String,asked: FiniteDuration): String = f.db.maintenance.transaction { c =>
        Sql.exec(c,"SELECT set_config('lock_timeout',?,true)",session)
        assertEquals(TextVectorErasure.unit(c,space.space,"a",10,asked),TextVectorErasure.Taken(0,0,0))
        // The unit gives the session its own timeout back once it has the lock: its statement waits as any other.
        Sql.one(c,"SELECT current_setting('lock_timeout')")(_.getString(1)).get
      }
      assertEquals(List(waited("35s",5.seconds),waited("0",5.seconds),waited("2s",5.seconds)),List("35s","0","2s"))
      def bound(session: String,asked: FiniteDuration): String = f.db.transaction { c =>
        Sql.exec(c,"SELECT set_config('lock_timeout',?,true)",session)
        assertEquals(TextVectorErasure.awaiting(c,asked),session)
        Sql.one(c,"SELECT current_setting('lock_timeout')")(_.getString(1)).get
      }
      assertEquals(List(bound("35s",5.seconds),bound("0",5.seconds),bound("2s",5.seconds),bound("3ms",5.seconds),bound("35s",300.millis)),List("5s","5s","500ms","1ms","300ms"))
      // A12: the wait is also never more than half of the session's statement timeout, so that the lock timeout ends
      // the request of the lock before the statement timeout would. The fixtures' own sessions have a statement timeout
      // of 30 s, half of which is above every bound of the rows above; a session without one has no such bound. The
      // statement timeout itself is left as it is.
      assertEquals(f.db.transaction(c => Sql.one(c,"SELECT current_setting('statement_timeout')")(_.getString(1))),Some("30s"))
      def bounded(lock: String,statement: String,asked: FiniteDuration): String = f.db.transaction { c =>
        Sql.exec(c,"SELECT set_config('lock_timeout',?,true),set_config('statement_timeout',?,true)",lock,statement)
        assertEquals(TextVectorErasure.awaiting(c,asked),lock)
        Sql.one(c,"SELECT current_setting('lock_timeout')||' of '||current_setting('statement_timeout')")(_.getString(1)).get
      }
      assertEquals(List(bounded("35s","2s",5.seconds),bounded("0","500ms",5.seconds),bounded("35s","0",5.seconds),bounded("2s","0",5.seconds),bounded("35s","30s",5.seconds),bounded("35s","2s",300.millis)),
        List("1s of 2s","250ms of 500ms","5s of 0","500ms of 0","5s of 30s","300ms of 2s"))
    }
  }

  test("N4, SV.R19, E2: a vector to which a reference exists is not erased, by a unit whose queue names it: of a text in two sessions of one owner, one purged; nor one that a reference of another space of the form text alone would not keep; the queue is empty after the pass, and the keys whose vectors were gone are only taken off it") { text { (f,space) =>
    val one=published(f,"a",0 until 6)
    val two=published(f,"a",3 until 9)
    assertEquals(keys(f,space,"a"),findings(0 until 9))
    val before=vectors(f,space)
    f.store.purge(one)
    assertEquals((queue(f).map(_._3).toSet,vectors(f,space)),(findings(0 until 6),before),"the purge queues its references' keys and erases nothing")
    // A second space of the form text beside it, whose reference table holds nothing: a unit that read that table
    // for the configured space's keys would find no reference and erase the second session's vectors.
    f.store.register(IdentityCases.revised(f.config,"text-vector-erasure"))
    assertEquals(f.db.transaction(TextVectorInvariant.registered).size,2)
    assertEquals(unit(f.db,space,"a",1000,5.seconds),TextVectorErasure.Taken(6,3,3))
    assertEquals((keys(f,space,"a"),queue(f)),(findings(3 until 9),Nil))
    assertEquals(vectors(f,space),before.filter(row => findings(3 until 9)(row._2)),"the vectors that are kept were not written again")
    assertEquals(search(f,"a",4),List(two -> 1.0))
    // A queued key whose vector is gone is taken off the queue, and nothing else happens.
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_text_erasures(space,owner,text_key) VALUES(?,?,decode(?,'hex')),(?,?,decode(?,'hex'))",space.space,"a",finding(0),space.space,"a",finding(4)))
    assertEquals(unit(f.db,space,"a",1000,5.seconds),TextVectorErasure.Taken(2,0,1))
    assertEquals((keys(f,space,"a"),queue(f)),(findings(3 until 9),Nil))
    assertEquals(f.db.transaction(TextVectorInvariant.broken),Nil)
  }}

  test("N18, SV.R19, SV.R28: an owner's erasure reads and removes that owner's rows alone: of a text that two owners hold, the purged owner's vector goes and the other's stays; of two owners' queue rows a unit takes its owner's; a unit of 2,500 queued keys of one owner erases them in three units, by the pass, which logs one line") { text { (f,space) =>
    val mine=published(f,"a",0 until 5)
    val theirs=published(f,"b",0 until 5)
    f.store.purge(mine)
    f.store.purge(theirs)
    assertEquals(queue(f).map(row => (row._2,row._3)).toSet,Set("a","b").flatMap(owner => findings(0 until 5).map(owner -> _)))
    // A unit of owner a takes a's queue rows and a's vectors: b's are as they were.
    assertEquals(unit(f.db,space,"a",1000,5.seconds),TextVectorErasure.Taken(5,5,0))
    assertEquals((keys(f,space,"a"),keys(f,space,"b"),queue(f).map(_._2).distinct),(Set.empty[String],findings(0 until 5),List("b")))
    // b publishes two of the texts again before its unit: they stay, by b's first vector of them.
    val again=published(f,"b",3 until 5)
    val kept=findings(3 until 5)
    // b's five queue rows, in the order of their ids. Which text has which id is the order in which the purge's one
    // statement deleted the session's chunks, and that is its plan's: the order of the heap by one plan, of the chunks'
    // ids by another (ch_chunks_generation_identity). Nothing promises it; SV.R19 promises the order of the ids, so
    // the case reads them and holds the units to them.
    val waiting=queue(f)
    assertEquals((waiting.map(_._2).distinct,waiting.size,waiting.map(_._3).toSet),(List("b"),5,findings(0 until 5)))
    /** What a unit of b that takes the queue rows `rows` answers: a key's vector is erased, or kept because a reference names it. */
    def taking(rows: List[(String,String,String)]): TextVectorErasure.Taken = TextVectorErasure.Taken(rows.size,rows.count(row => !kept(row._3)),rows.count(row => kept(row._3)))
    val (lowest,rest)=waiting.splitAt(2)
    val bounded=unit(f.db,space,"b",2,5.seconds)
    assertEquals(bounded,taking(lowest),"a unit takes the queue's first rows of its owner, in the order of their ids, and no more than its bound")
    assertEquals((queue(f),keys(f,space,"b")),(rest,findings(0 until 5)--lowest.map(_._3).filterNot(kept)),"the rows of the two lowest ids are off the queue and no other; of their vectors those without a reference are gone, and no other")
    val last=unit(f.db,space,"b",1000,5.seconds)
    assertEquals(last,taking(rest))
    // The two units together, whichever rows the first took: all five rows, the three vectors without a reference
    // erased, the two of the texts published again kept.
    val both=List(bounded,last).collect { case TextVectorErasure.Taken(queued,erased,referred) => (queued,erased,referred) }
    assertEquals((both.map(_._1).sum,both.map(_._2).sum,both.map(_._3).sum),(5,3,2))
    assertEquals((keys(f,space,"b"),queue(f),search(f,"b",4)),(findings(3 until 5),Nil,List(again -> 1.0)))
    // 2,500 queued keys of one owner and a pass whose units take 1,000: three units, the last of 500; one line.
    // The vectors that the case plants, here and below, are [1,0,0]: a unit vector that a 2-byte float holds, which
    // the store's conversion leaves as it is (the specification's section 17, A14), cast as a statement is given one.
    f.db.transaction { c =>
      Sql.exec(c,s"INSERT INTO ${space.vectors}(owner,text_key,embedding) SELECT 'c',sha256(convert_to('planted '||i,'UTF8')),'[1,0,0]'::${space.parameter} FROM generate_series(1,2500) i")
      Sql.exec(c,"INSERT INTO ch_text_erasures(space,owner,text_key) SELECT ?,'c',sha256(convert_to('planted '||i,'UTF8')) FROM generate_series(1,2500) i",space.space)
    }
    val recorded=new RecordedStatements
    scala.util.Using.resource(Database.withFactory(f.config,IndexProfileCatalog.current(f.config),recorded)) { db =>
      new PostgresMaintenance(db.maintenance,f.log.logger).deletePurged.unsafeRunSync()
      assertEquals(recorded.taken().count(_.contains("DELETE FROM ch_text_erasures")),3,"three units")
    }
    assertEquals((keys(f,space,"c"),queue(f),keys(f,space,"b")),(Set.empty[String],Nil,findings(3 until 5)))
    assertEquals(erasures(f),List(s"text vectors erased space=${space.space} owners=1 erased=2500 referred=0 passedOver=0"))
    // A pass with nothing queued erases nothing and logs nothing.
    maintenance(f).deletePurged.unsafeRunSync(); maintenance(f).retire.unsafeRunSync()
    assertEquals(erasures(f).size,1)
    // Two owners' rows in the queue, the other owner's before its own: a unit takes its own owner's first rows, in
    // the order of their ids and no more than its bound, and takes no row and no vector of the other owner.
    f.db.transaction { c =>
      val each="(VALUES('x',2),('y',3)) AS o(owner,texts),generate_series(1,o.texts) i"
      Sql.exec(c,s"INSERT INTO ${space.vectors}(owner,text_key,embedding) SELECT o.owner,sha256(convert_to('planted '||o.owner||' '||i,'UTF8')),'[1,0,0]'::${space.parameter} FROM $each")
      Sql.exec(c,s"INSERT INTO ch_text_erasures(space,owner,text_key) SELECT ?,o.owner,sha256(convert_to('planted '||o.owner||' '||i,'UTF8')) FROM $each ORDER BY o.owner,i",space.space)
    }
    def planted(owner: String,ordinals: Range): List[String] = ordinals.toList.map(ordinal => StoredVector.key(s"planted $owner $ordinal"))
    assertEquals(queue(f).map(row => (row._2,row._3)),planted("x",1 to 2).map("x" -> _)++planted("y",1 to 3).map("y" -> _))
    assertEquals(unit(f.db,space,"y",2,5.seconds),TextVectorErasure.Taken(2,2,0))
    assertEquals((keys(f,space,"x"),keys(f,space,"y"),queue(f).map(row => (row._2,row._3))),(planted("x",1 to 2).toSet,planted("y",3 to 3).toSet,planted("x",1 to 2).map("x" -> _)++planted("y",3 to 3).map("y" -> _)))
    // The pass takes the rest, of both owners.
    maintenance(f).deletePurged.unsafeRunSync()
    assertEquals((keys(f,space,"x"),keys(f,space,"y"),queue(f)),(Set.empty[String],Set.empty[String],Nil))
    assertEquals(erasures(f).drop(1),List(s"text vectors erased space=${space.space} owners=2 erased=3 referred=0 passedOver=0"))
  }}

  test("N5, SV.R29: beside a batch that has stored its vectors and not yet its references, a unit of its owner gives up when its wait has run out and not before, having erased nothing and left the owner's keys queued; a pass counts the owner passed over and goes on; the batch commits; the next pass erases none of its vectors") { text { (f,space) =>
    val earlier=published(f,"a",0 until 4)
    val other=published(f,"b",0 until 4)
    f.store.purge(earlier); f.store.purge(other)
    val stored=vectors(f,space)
    val queued=queue(f)
    assertEquals(queued.size,8)
    // The owner publishes the texts again: the batch finds their vectors, to which no reference exists, and is held
    // before it writes its references.
    val session=f.first("a",findingsOf(0 until 6))
    val beside=f.store.under(f.config,SpaceForm.Text)
    val watch=watching(f)
    holdingReferences(f,space,"a") { release =>
      val batch=aside("erasure-n5-batch")(drain(f.worker))
      eventually("the batch holds its owner's lock, shared",batch)(ownerLocks(watch,space,"a")==List(("ShareLock",true)))
      eventually("the batch waits at its first reference",batch)(heldAtGate(watch)==1)
      // The unit, on the pool of a second process: its wait is 400 ms, and it ends then, not before and long before the
      // session's own lock timeout would end it.
      val wait=400.millis
      val started=System.nanoTime()
      assertEquals(unit(beside.db,space,"a",1000,wait),TextVectorErasure.PassedOver)
      val elapsed=(System.nanoTime()-started).nanos
      assert(elapsed>=wait && elapsed<f.config.databaseLimits.lockTimeout/2,s"the unit gave up after ${elapsed.toMillis} ms of a wait of ${wait.toMillis} ms (the session's lock timeout is ${f.config.databaseLimits.lockTimeout})")
      assertEquals((vectors(f,space).filter(row => stored.contains(row)),queue(f)),(stored,queued),"the unit changed nothing")
      // A pass with that wait: owner a is passed over, owner b's vectors are erased, and the pass's later steps run.
      val pass=new PostgresMaintenance(beside.db.maintenance,f.log.logger,PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,TextVectorErasure.vectorsPerStatement,wait)
      (pass.deletePurged *> pass.sweepUploads *> pass.tune *> pass.sweepStaged *> pass.retire).unsafeRunSync()
      // One line a call: `deletePurged` met both owners, `retire` the one that was left.
      assertEquals(erasures(f),List(s"text vectors erased space=${space.space} owners=2 erased=4 referred=0 passedOver=1",s"text vectors erased space=${space.space} owners=1 erased=0 referred=0 passedOver=1"))
      assertEquals((keys(f,space,"b"),queue(f).map(_._2).distinct),(Set.empty[String],List("a")))
      assertEquals(keys(f,space,"a"),findings(0 until 4),"the vectors that the batch found are there")
      release()
      ended(batch)
    }
    f.published("a",session)
    // The next pass, with the production wait: the owner's keys are taken off the queue, and every vector is kept.
    maintenance(f).deletePurged.unsafeRunSync()
    assertEquals((keys(f,space,"a"),queue(f)),(findings(0 until 6),Nil))
    assertEquals(vectors(f,space).filter(row => row._1=="a" && findings(0 until 4)(row._2)),stored.filter(_._1=="a"),"the vectors that the batch found are the rows they were")
    assertEquals(erasures(f).last,s"text vectors erased space=${space.space} owners=1 erased=0 referred=4 passedOver=0")
    assertEquals((search(f,"a",2),f.db.transaction(TextVectorInvariant.broken)),(List(session -> 1.0),Nil))
  }}

  test("N19, SV.R29: a batch held after its vectors, a unit that asks for the owner's lock behind it and a second batch of the owner that asks behind the unit wait in no cycle: released, all three commit, the unit before the second batch, and nothing fails") { text { (f,space) =>
    // Key A stored and not referred to: a purged session's.
    val earlier=published(f,"a",0 until 1)
    f.store.purge(earlier)
    val (first,second)=(f.first("a",findingsOf(0 until 2)),f.first("a",findingsOf(0 until 3)))
    val (two,three)=(f.store.under(f.config,SpaceForm.Text),f.store.under(f.config,SpaceForm.Text))
    val watch=watching(f)
    val outcome=holdingReferences(f,space,"a") { release =>
      // A unit beside the case asserts nothing itself: munit evaluates an assertion's condition under the suite's
      // monitor, and a condition that waits there would keep every other assertion of the case waiting.
      val batchOne=aside("erasure-n19-batch-1")(f.worker.once.unsafeRunSync())
      eventually("the first batch holds the owner's lock",batchOne)(ownerLocks(watch,space,"a")==List(("ShareLock",true)))
      eventually("the first batch waits at its first reference",batchOne)(heldAtGate(watch)==1)
      val erasing=aside("erasure-n19-unit")(unit(three.db,space,"a",1000,TextVectorErasure.vectorLockWait))
      eventually("the unit waits for the lock",batchOne,erasing)(ownerLocks(watch,space,"a").toSet==Set(("ShareLock",true),("ExclusiveLock",false)))
      val batchTwo=aside("erasure-n19-batch-2")(f.workerOver(two.postgres).once.unsafeRunSync())
      // PostgreSQL grants no shared request past a waiting exclusive one: the second batch waits behind the unit.
      eventually("the second batch waits behind the unit",batchOne,erasing,batchTwo)(ownerLocks(watch,space,"a").sortBy(_.toString)==List(("ExclusiveLock",false),("ShareLock",false),("ShareLock",true)))
      release()
      val erased=ended(erasing)
      assert(ended(batchOne) && ended(batchTwo),"each worker published a session")
      erased
    }
    // The unit ran after the first batch's commit, whose reference names A: it kept the vector and emptied the queue.
    assertEquals(outcome,TextVectorErasure.Taken(1,0,1))
    assertEquals((keys(f,space,"a"),queue(f)),(findings(0 until 3),Nil))
    assertEquals(List(first,second).map(session => f.db.transaction(c => Sql.one(c,"SELECT state FROM ch_jobs WHERE session_id=?",session)(_.getString(1)))),List(Some("Complete"),Some("Complete")))
    assertEquals(f.db.transaction(TextVectorInvariant.broken),Nil)
  }}

  test("N18, SV.R28, SV.R29: a unit of one owner beside a held batch of another owner is granted at once, and a batch of one owner commits beside another owner's open batch of the same texts within a lock timeout of 250 ms") { text { (f,space) =>
    val earlier=published(f,"a",0 until 3)
    f.store.purge(earlier)
    val held=f.first("b",findingsOf(0 until 3))
    val beside=f.store.under(f.config.copy(databaseLimits=f.config.databaseLimits.copy(lockTimeout=250.millis)),SpaceForm.Text)
    val watch=watching(f)
    holdingReferences(f,space,"b") { release =>
      val batch=aside("erasure-n18-batch")(drain(f.worker))
      eventually("owner b's batch holds b's lock",batch)(ownerLocks(watch,space,"b")==List(("ShareLock",true)))
      eventually("owner b's batch waits at its first reference",batch)(heldAtGate(watch)==1)
      // Owner a's unit: granted beside it, and it erases a's vectors of the texts that b's open batch has just inserted.
      assertEquals(unit(beside.db,space,"a",1000,60.millis),TextVectorErasure.Taken(3,3,0))
      // Owner a's batch of the same texts, under a lock timeout of 250 ms: it waits for nothing of b's.
      val mine=f.first("a",findingsOf(0 until 3))
      drain(f.workerOver(beside.postgres))
      assertEquals(f.db.transaction(c => Sql.one(c,"SELECT state FROM ch_jobs WHERE session_id=?",mine)(_.getString(1))),Some("Complete"))
      assertEquals(keys(f,space,"a"),findings(0 until 3))
      release()
      ended(batch)
    }
    f.published("b",held)
    assertEquals((keys(f,space,"b"),queue(f),f.db.transaction(TextVectorInvariant.broken)),(findings(0 until 3),Nil,Nil))
  }}

  test("N13, SV.R19: the erasure removes no vector of a publication that stopped between its pieces and its search rows, or between two batches of its pieces: the references of the pieces that are staged keep their vectors, the queue's rows of them are taken off, and the publication, resumed, is found by them") { text { (f,space) =>
    /** A session of owner a with the findings `ordinals`, claimed, with its publication's rows (one vector for every piece). */
    def claimed(ordinals: Range): (Claim,ProblemRows) = {
      f.archive.ingest("a",request(findingsOf(ordinals),None,0))
      val claim=ArchiveStateFixtures.claim(f.store,"a")
      (claim,ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim)))
    }
    def references: Int = f.db.transaction(c => Sql.one(c,s"SELECT count(*) FROM ${space.pieces}")(_.getInt(1)).get)
    def found(session: UUID): Unit = assertEquals(f.store.search.search("a",SearchQuery("",SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),100,0),Some(ProblemPublicationFixtures.vector)).hits.map(_.session.id),List(session))
    def pass(): Unit = { val steps=maintenance(f); (steps.pruneCandidates *> steps.deletePurged *> steps.sweepUploads *> steps.tune *> steps.sweepStaged *> steps.retire).unsafeRunSync() }
    // Between the pieces and the search rows. The texts were a purged session's: their keys are queued.
    val (earlier,rows)=claimed(0 until 8); assert(f.archive.publishProblems(earlier,rows))
    val pieces=references
    f.store.purge(earlier.sessionId)
    val before=vectors(f,space)
    assertEquals((queue(f).size,references),(pieces,0))
    val (stopped,again)=claimed(0 until 8)
    f.store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](f.archive.publishProblems(stopped,again))
    assertEquals((f.archive.session("a",stopped.sessionId).view.generationId,references),(None,pieces),"staged: every piece with its reference, and no publication")
    pass()
    assertEquals((vectors(f,space),queue(f)),(before,Nil),"every vector is the row it was")
    assertEquals(erasures(f),List(s"text vectors erased space=${space.space} owners=1 erased=0 referred=${before.size} passedOver=0"))
    assert(f.archive.publishProblems(stopped,again))
    found(stopped.sessionId)
    // Between two batches of the pieces: the first batch's pieces are staged with their references, the second's are
    // not written. The vectors that the first batch refers to stay; those of the texts that only the second batch
    // will have are no reference's, and go: the batch, resumed, stores them again.
    f.store.purge(stopped.sessionId); pass()
    assertEquals((vectors(f,space),queue(f)),(Nil,Nil))
    val many=PassageStorage.rowsPerBatch+100
    val (wide,wideRows)=claimed(0 until many); assert(f.archive.publishProblems(wide,wideRows))
    assertEquals(references,many,"a piece a finding")
    f.store.purge(wide.sessionId)
    val stored=vectors(f,space)
    val (halved,halvedRows)=claimed(0 until many)
    f.store.failing(StoreFault(StoreOperation.StagePieces(PassageStorage.rowsPerBatch),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](f.archive.publishProblems(halved,halvedRows))
    assertEquals(references,PassageStorage.rowsPerBatch,"the first batch is staged")
    val referred=f.db.transaction(c => Sql.rows(c,s"SELECT encode(text_key,'hex') FROM ${space.pieces}")(_.getString(1))).toSet
    pass()
    assertEquals((vectors(f,space),queue(f)),(stored.filter(row => referred(row._2)),Nil),"the vectors of the staged pieces are the rows they were, and no other is left")
    assert(f.archive.publishProblems(halved,halvedRows))
    found(halved.sessionId)
    assertEquals((keys(f,space,"a").size,references,f.db.transaction(TextVectorInvariant.broken)),(many,many,Nil))
  }}

  test("SV.R19: a unit is one transaction that fails as a whole: one made to fail after its deletions leaves the queue and the vectors as they were, and the pass's step fails with it; a unit on a connection of another isolation level is refused internal before it asks for its lock; a queue row of a space that is not of the form text fails the unit") { text { (f,space) =>
    val session=published(f,"a",0 until 5)
    f.store.purge(session)
    val (stored,queued)=(vectors(f,space),queue(f))
    // Made to fail after its deletions: a deferred trigger of the fixture on the queue's deleted rows.
    f.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION text_vector_test_refuse() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'the fixture refuses the unit at its end'; END $$")
      Sql.exec(c,"CREATE CONSTRAINT TRIGGER text_vector_test_refuse AFTER DELETE ON ch_text_erasures DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION text_vector_test_refuse()"); ()
    }
    val pass=maintenance(f)
    try {
      intercept[StorageFailure](unit(f.db,space,"a",1000,5.seconds))
      assertEquals((vectors(f,space),queue(f)),(stored,queued))
      // The pass's step fails with its unit, and nothing of the erasure's has changed (what the step does all the
      // same is the case of A18, below).
      intercept[StorageFailure](pass.deletePurged.unsafeRunSync())
      assertEquals((vectors(f,space),queue(f),erasures(f)),(stored,queued,Nil))
    } finally f.db.transaction { c => Sql.exec(c,"DROP TRIGGER text_vector_test_refuse ON ch_text_erasures"); Sql.exec(c,"DROP FUNCTION text_vector_test_refuse()"); () }
    // Another isolation level: refused before any statement, so no lock is asked for and nothing is read.
    val refused=intercept[DomainError](f.db.maintenance.transaction { c => c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); TextVectorErasure.unit(c,space.space,"a",1000,5.seconds) })
    assertEquals((refused.code,vectors(f,space),queue(f)),("internal",stored,queued))
    // A queue row that names a space which is not of the form text is an invariant violated, and nothing is erased.
    f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_text_erasures(space,owner,text_key) VALUES('no-such-space','a',decode(?,'hex'))",finding(0)))
    val unknown=intercept[DomainError](f.db.maintenance.transaction(TextVectorErasure.unit(_,"no-such-space","a",1000,5.seconds)))
    assertEquals((unknown.code,vectors(f,space)),("internal",stored))
    f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_text_erasures WHERE space='no-such-space'"))
    assertEquals((queue(f),f.db.transaction(TextVectorInvariant.broken)),(queued,Nil))
  }}

  test("SV.R19, SV.R29: a unit decides on what is committed when its statement runs, and never on a snapshot older than its lock: after a statement on its connection and a batch that then commits references to queued vectors, a unit on a connection of REPEATABLE READ is refused internal, and not by the foreign key that would fail it; on a connection of READ COMMITTED the same course keeps the vectors that the batch referred to, erases the others and commits") { text { (f,space) =>
    val session=published(f,"a",0 until 5)
    f.store.purge(session)
    val queued=queue(f)
    // A snapshot older than the lock would not see a reference that was committed before the lock was granted. The
    // fixture runs a statement on the unit's connection, and a batch then writes references to two of the queued
    // vectors and commits. On a connection of REPEATABLE READ the unit is refused, `internal`, and not by the foreign
    // key that would fail a unit which decided on that snapshot; on one of READ COMMITTED it decides on what is
    // committed when its statement runs, keeps the two vectors and commits.
    val beside=f.store.under(f.config,SpaceForm.Text)
    val again=f.first("a",findingsOf(0 until 2))
    val stale=intercept[DomainError](f.db.maintenance.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      assertEquals(Sql.one(c,s"SELECT count(*) FROM ${space.pieces}")(_.getInt(1)),Some(0))
      drain(f.workerOver(beside.postgres))
      TextVectorErasure.unit(c,space.space,"a",1000,5.seconds)
    })
    assertEquals((stale.code,keys(f,space,"a"),queue(f)),("internal",findings(0 until 5),queued))
    f.published("a",again)
    val later=f.first("a",findingsOf(2 until 3))
    val kept=f.db.maintenance.transaction { c =>
      assertEquals(Sql.one(c,s"SELECT count(*) FROM ${space.pieces}")(_.getInt(1)),Some(2))
      drain(f.workerOver(beside.postgres))
      TextVectorErasure.unit(c,space.space,"a",1000,5.seconds)
    }
    assertEquals(kept,TextVectorErasure.Taken(5,2,3))
    assertEquals((keys(f,space,"a"),queue(f),search(f,"a",1).headOption,search(f,"a",2).headOption),(findings(0 until 3),Nil,Some(again -> 1.0),Some(later -> 1.0)))
    assertEquals(f.db.transaction(TextVectorInvariant.broken),Nil)
  }}

  test("SV.R18, T5: two references of one text removed by two purges leave the key twice in the queue, and after a pass the owner's vector of the text is gone; a reference that goes while another piece keeps the text queues its key too, and the pass keeps the vector") { text { (f,space) =>
    val (one,two,three)=(published(f,"a",0 until 2),published(f,"a",0 until 2),published(f,"a",1 until 2))
    f.store.purge(one)
    assertEquals(queue(f).map(_._3).sorted,List(finding(0),finding(1)).sorted,"each deleted reference queues its key, while another reference to the key exists")
    maintenance(f).deletePurged.unsafeRunSync()
    assertEquals((keys(f,space,"a"),queue(f)),(findings(0 until 2),Nil))
    f.store.purge(two)
    maintenance(f).deletePurged.unsafeRunSync()
    assertEquals((keys(f,space,"a"),queue(f),search(f,"a",1)),(findings(1 until 2),Nil,List(three -> 1.0)))
  }}

  test("SV.R20: on the server's loop a vector whose last reference a purge removed is erased by the next pass and by nothing before it; a pass whose first step fails erases nothing and the next does; a pass whose tune fails has erased what a purge left; an owner passed over in one pass is erased in the next") { text { (f,space) =>
    val interval=11.seconds
    /** The store's steps, with `failing` raised by the step of that name while it is set. */
    final class Steps(wait: FiniteDuration) extends StorageMaintenance {
      @volatile var failing=Option.empty[String]
      /** Run when the pass's legacy retirement step has ended, within the pass. */
      @volatile var afterRetire: () => Unit = () => ()
      private val steps=new PostgresMaintenance(f.db.maintenance,f.log.logger,PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,TextVectorErasure.vectorsPerStatement,wait)
      private def step(name: String,work: IO[Unit]): IO[Unit] = IO(failing).flatMap(failed => if(failed.contains(name)) IO.raiseError(new RuntimeException(s"the fixture fails $name")) else work)
      def pruneCandidates: IO[Unit] = step("pruneCandidates",steps.pruneCandidates)
      def deletePurged: IO[Unit] = step("deletePurged",steps.deletePurged)
      def sweepUploads: IO[Unit] = step("sweepUploads",steps.sweepUploads)
      def tune: IO[Unit] = step("tune",steps.tune)
      def sweepStaged: IO[Unit] = step("sweepStaged",steps.sweepStaged)
      def retire: IO[Unit] = step("retire",steps.retire) *> IO.blocking(afterRetire())
      def collectIndex: IO[Unit] = step("collectIndex",steps.collectIndex)
    }
    val steps=new Steps(400.millis)
    val sleeps=Queue.unbounded[IO,(FiniteDuration,Deferred[IO,Unit])].unsafeRunSync()
    val (_,stop)=EpochMaintenance.resource(steps,f.log.logger,interval,duration => Deferred[IO,Unit].flatMap(gate => sleeps.offer(duration -> gate) *> gate.get)).allocated.unsafeRunSync()
    /** The loop asks for its next interval: the pass before it has ended. */
    def asked(): Deferred[IO,Unit] = { val (waited,gate)=sleeps.take.timeout(90.seconds).unsafeRunSync(); assertEquals(waited,interval); gate }
    try {
      var waiting=asked()
      /** One interval ends, the loop's pass runs, and it has ended when the loop asks for the next interval. */
      def pass(): Unit = { waiting.complete(()).unsafeRunSync(); waiting=asked() }
      /** A session of three findings, published and purged: three vectors of owner a that no reference names. */
      def left(): Unit = { f.store.purge(published(f,"a",0 until 3)); assertEquals((keys(f,space,"a"),queue(f).size),(findings(0 until 3),3)) }
      // A server started after the commit: nothing before its first interval has ended, the erasure in its first pass.
      left()
      pass()
      assertEquals((keys(f,space,"a"),queue(f)),(Set.empty[String],Nil),"the first pass")
      // A last reference removed while a pass is in a later step than its last erasure: that pass erases nothing of
      // it, and the next does.
      steps.afterRetire=() => { steps.afterRetire=() => (); left() }
      pass()
      assertEquals((keys(f,space,"a"),queue(f).size),(findings(0 until 3),3),"the pass during which the purge committed")
      pass()
      assertEquals((keys(f,space,"a"),queue(f)),(Set.empty[String],Nil),"the pass after it")
      // A pass whose first step fails erases nothing; the next does.
      left(); steps.failing=Some("pruneCandidates")
      pass()
      assertEquals((keys(f,space,"a"),queue(f).size),(findings(0 until 3),3),"a pass whose first step failed")
      steps.failing=None
      pass()
      assertEquals((keys(f,space,"a"),queue(f)),(Set.empty[String],Nil),"the pass after it")
      // A pass whose tune fails, a later step than the erasure's first place, has erased what a purge left.
      left(); steps.failing=Some("tune")
      pass()
      assertEquals((keys(f,space,"a"),queue(f)),(Set.empty[String],Nil),"a pass whose tune failed")
      steps.failing=None
      // An owner passed over in one pass, at both of its places, is erased in the next; the pass's later steps ran.
      left()
      val held=f.first("a",findingsOf(10 until 12))
      val lines=erasures(f).size
      val watch=watching(f)
      holdingReferences(f,space,"a") { release =>
        val other=f.store.under(f.config,SpaceForm.Text)
        val batch=aside("erasure-loop-batch")(drain(f.workerOver(other.postgres)))
        eventually("the batch holds its owner's lock",batch)(ownerLocks(watch,space,"a")==List(("ShareLock",true)))
        eventually("the batch waits at its first reference",batch)(heldAtGate(watch)==1)
        pass()
        assertEquals((keys(f,space,"a").intersect(findings(0 until 3)),queue(f).size),(findings(0 until 3),3),"passed over")
        assertEquals(erasures(f).drop(lines),List.fill(2)(s"text vectors erased space=${space.space} owners=1 erased=0 referred=0 passedOver=1"),"at both places of the pass, whose later steps ran")
        release()
        ended(batch)
      }
      f.published("a",held)
      pass()
      assertEquals((keys(f,space,"a"),queue(f)),(findings(10 until 12),Nil),"the pass after the batch")
    } finally stop.unsafeRunSync()
    assertEquals(f.db.transaction(TextVectorInvariant.broken),Nil)
  }}

  test("SV.R29, A12: a unit behind a batch that outlasts the session's statement timeout is passed over, and the call goes on with its next owner: under a statement timeout of 2 s, below the 5 s that a unit may wait, the unit waits half of it for its owner's lock and no less, changes nothing of its owner and leaves its rows queued; the call erases the next owner's vectors, logs the owner passed over and does not fail") { text { (f,space) =>
    val earlier=published(f,"a",0 until 4)
    val other=published(f,"b",0 until 4)
    f.store.purge(earlier); f.store.purge(other)
    val (stored,queued)=(vectors(f,space),queue(f))
    assertEquals(queued.map(_._2).distinct,List("a","b"))
    // Owner a publishes the texts again: its batch finds their vectors and is held before it writes its references,
    // under a's lock, shared, for as long as the case holds it.
    val session=f.first("a",findingsOf(0 until 6))
    val watch=watching(f)
    // The pass of a process whose sessions have a statement timeout of 2 s, by its configuration as a deployment
    // sets it, with the production bounds of the erasure: a unit may wait 5 s for its owner's lock.
    val short=f.config.copy(databaseLimits=f.config.databaseLimits.copy(statementTimeout=2.seconds))
    assert(short.databaseLimits.statementTimeout<TextVectorErasure.vectorLockWait)
    holdingReferences(f,space,"a") { release =>
      val batch=aside("erasure-a12-batch")(drain(f.worker))
      eventually("the batch holds its owner's lock, shared",batch)(ownerLocks(watch,space,"a")==List(("ShareLock",true)))
      eventually("the batch waits at its first reference",batch)(heldAtGate(watch)==1)
      scala.util.Using.resource(new Database(short,IndexProfileCatalog.current(short))) { db =>
        assertEquals(db.maintenance.transaction(c => Sql.one(c,"SELECT current_setting('statement_timeout')||' '||current_setting('lock_timeout')")(_.getString(1))),Some("2s 35s"))
        val pass=new PostgresMaintenance(db.maintenance,f.log.logger)
        val started=System.nanoTime()
        val call=scala.util.Try(pass.deletePurged.unsafeRunSync())
        val elapsed=(System.nanoTime()-started).nanos
        // The lock timeout ends the request of a's lock, as a pass-over, before the statement timeout would end it as
        // a cancellation, which fails the unit and with it the call: the call goes on with owner b.
        assertEquals((call.failed.toOption.map(_.toString),queue(f).map(_._2).distinct,keys(f,space,"b")),(None,List("a"),Set.empty[String]))
        assert(elapsed>=short.databaseLimits.statementTimeout/2,s"the call ended after ${elapsed.toMillis} ms: a unit under a statement timeout of ${short.databaseLimits.statementTimeout} waits half of it for its owner's lock before it is passed over")
        assertEquals(erasures(f),List(s"text vectors erased space=${space.space} owners=2 erased=4 referred=0 passedOver=1"))
        assertEquals((vectors(f,space),queue(f)),(stored.filter(_._1=="a"),queued.filter(_._2=="a")),"nothing of the owner passed over changed, and its rows are queued")
      }
      release()
      ended(batch)
    }
    f.published("a",session)
    // A later pass of the store's own process is granted the lock: a's keys are taken off the queue, its vectors kept.
    maintenance(f).deletePurged.unsafeRunSync()
    assertEquals((keys(f,space,"a"),queue(f),f.db.transaction(TextVectorInvariant.broken)),(findings(0 until 6),Nil,Nil))
  }}

  test("SV.R19: a call's line has what every committed unit did, also when a later unit of the same owner fails: of an owner with more queued keys than a unit takes, the first unit commits and the second is made to fail; the step fails, and its line counts that owner and what its first unit erased and kept; an owner whose first unit fails is not among the line's owners") { text { (f,space) =>
    // Owner a: five queued keys, two of them of texts that another session of a keeps. Owner b: three queued keys.
    val one=published(f,"a",0 until 5)
    published(f,"a",0 until 2)
    val other=published(f,"b",0 until 3)
    f.store.purge(one); f.store.purge(other)
    val rows=queue(f)
    val (mine,theirs)=(rows.filter(_._2=="a").map(_._3),rows.filter(_._2=="b").map(_._3))
    assertEquals((mine.toSet,mine.size,theirs.toSet,rows.map(_._2).distinct),(findings(0 until 5),5,findings(0 until 3),List("a","b")))
    val kept=findings(0 until 2)
    // A pass whose units take three queue rows: a small bound through the constructor.
    val bound=3
    val pass=new PostgresMaintenance(f.db.maintenance,f.log.logger,PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,bound,TextVectorErasure.vectorLockWait)
    /** The line of a call in which `owners` owners' committed units took the queue rows of the keys `taken`. */
    def line(owners: Int,taken: List[String]): String = s"text vectors erased space=${space.space} owners=$owners erased=${taken.count(key => !kept(key))} referred=${taken.count(kept)} passedOver=0"
    // Owner a's first unit takes its first three rows and commits; its second, which takes the fourth, fails.
    failingAt(f,"a",mine(bound)) {
      intercept[StorageFailure](pass.deletePurged.unsafeRunSync())
      assertEquals(erasures(f),List(line(1,mine.take(bound))),"the line of the call that failed has what the owner's committed unit did")
      assertEquals((keys(f,space,"a"),queue(f)),(findings(0 until 5)--mine.take(bound).filterNot(kept),rows.filterNot(row => row._2=="a" && mine.take(bound).contains(row._3))),"the first unit's work stays, and nothing else changed")
    }
    // The next call: owner a's unit takes its last two rows and commits; owner b's first unit fails, and b is not
    // among the line's owners.
    failingAt(f,"b",theirs.head) {
      intercept[StorageFailure](pass.deletePurged.unsafeRunSync())
      assertEquals(erasures(f).drop(1),List(line(1,mine.drop(bound))))
      assertEquals((keys(f,space,"a"),keys(f,space,"b"),queue(f).map(_._2).distinct),(kept,findings(0 until 3),List("b")))
    }
    // Without the fault the call takes the rest.
    pass.deletePurged.unsafeRunSync()
    assertEquals(erasures(f).drop(2),List(s"text vectors erased space=${space.space} owners=1 erased=3 referred=0 passedOver=0"))
    assertEquals((keys(f,space,"a"),keys(f,space,"b"),queue(f),f.db.transaction(TextVectorInvariant.broken)),(kept,Set.empty[String],Nil,Nil))
  }}

  test("SV.R19, A18: a pass whose erasure fails has deleted the rows of a purged session's epoch all the same, and its step fails with the erasure's failure") { text { (f,space) =>
    // A purged session of owner a. The keys of its references are queued for the erasure, and its source's epoch
    // with that epoch's rows is what the step deletes after the erasure.
    val session=published(f,"a",0 until 3)
    f.store.purge(session)
    val (stored,queued)=(vectors(f,space),queue(f))
    val epochs=f.db.transaction(c => Sql.rows(c,"SELECT id FROM ch_epochs WHERE session_id=? ORDER BY id",session)(r => r.getObject(1,classOf[UUID])))
    /** What is left of the purged session's stored content: its epochs, and their rows in the four tables of an epoch's rows. */
    def left: (Int,Int) = f.db.transaction { c =>
      val rows=for(epoch <- epochs; table <- List("ch_epoch_fragments","ch_epoch_records","ch_epoch_raw","ch_epoch_messages")) yield Sql.one(c,s"SELECT count(*) FROM $table WHERE epoch=?",epoch)(_.getInt(1)).get
      (Sql.one(c,"SELECT count(*) FROM ch_epochs WHERE session_id=?",session)(_.getInt(1)).get,rows.sum)
    }
    val before=left
    assert(queued.map(_._2).distinct==List("a") && before._1>0 && before._2>0,s"the purge left queued keys of its owner ($queued) and an epoch with rows ($before)")
    // The erasure's first unit, which takes the queue's first row, is made to fail.
    failingAt(f,"a",queued.head._3) {
      // The unit alone, with the pass's bounds: its failure, by which the step's is known (a failure of the store
      // has a class and the backend's code, and none of the backend's text). It changes nothing.
      val refused=intercept[StorageFailure](unit(f.db,space,"a",TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait))
      assertEquals((refused.failureClass,refused.state),(StorageFailureClass.Fault,Some("P0001")),"the fixture's refusal: an exception that its trigger raises")
      val failure=intercept[StorageFailure](maintenance(f).deletePurged.unsafeRunSync())
      assertEquals(failure,refused,"the step fails with the unit's failure")
      assertEquals((vectors(f,space),queue(f),erasures(f)),(stored,queued,Nil),"the unit that failed changed nothing")
      assertEquals(left,(0,0),"the purged session's epoch and its rows are gone")
    }
    // Without the fault, the next call erases the vectors that the purge left without a reference.
    maintenance(f).deletePurged.unsafeRunSync()
    assertEquals((keys(f,space,"a"),queue(f),f.db.transaction(TextVectorInvariant.broken)),(Set.empty[String],Nil,Nil))
  }}
}
object TextVectorErasureTest {
  /** The key of the advisory lock at which the suite's fixture holds a batch. */
  val gate: Long = 4242421L
}

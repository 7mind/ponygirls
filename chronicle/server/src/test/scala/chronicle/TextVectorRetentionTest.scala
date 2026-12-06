package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.util.Using

/** The retirement of search rows by the form of the retired generation's space
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R16, SV.R18): of the form `text` a unit deletes
  * the references of the chunks that it frees, each of which leaves its key in the queue; of the form `piece` it is
  * the unit of the release before the unit of the stored vectors (SV.R22, N7). On the suite's database, by the
  * worker's own retirement and by the maintenance's. */
final class TextVectorRetentionTest extends munit.FunSuite {
  import VectorRetentionFixtures.*
  private def space(store: PostgresStore,config: Config): StoredVector.Text =
    store.db.transaction(StoredVector.of(_,EmbeddingSpaceDescriptor.from(config.embedding).id)) match {
      case Some(text: StoredVector.Text) => text
      case other => fail(s"the space of a configuration of the form text is $other")
    }
  /** A store whose configured space is of the form `text`, with the workers of a case and the space. */
  private def text(run: (Archive,StoredVector.Text) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),SpaceForm.Text)(store => run(new Archive(store),space(store,store.config)))
  /** The chunks of `generation` by ordinal: its ordinal, whether it has a search row, and the key of its reference
    * in `space` (None: no reference). */
  private def pieces(f: Archive,space: StoredVector.Text,generation: UUID): List[(Int,Boolean,Option[String])] = f.db.transaction { c =>
    Sql.rows(c,s"SELECT ch.ordinal,EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id),encode(r.text_key,'hex') FROM ch_chunks ch LEFT JOIN ${space.pieces} r ON r.chunk=ch.id WHERE ch.generation=? ORDER BY ch.ordinal",generation)(r =>
      (r.getInt(1),r.getBoolean(2),Option(r.getString(3))))
  }
  /** The queue of the keys to erase, in the order in which they were added: space, owner, key. */
  private def queue(f: Archive): List[(String,String,String)] = f.db.transaction(c => Sql.rows(c,"SELECT space,owner,encode(text_key,'hex') FROM ch_text_erasures ORDER BY id")(r => (r.getString(1),r.getString(2),r.getString(3))))
  /** The rows that the queue was given while `body` ran, in the order in which they were added: space, owner, key;
    * whatever became of them since. The pass's `retire` erases after its retirements (SV.R19) and takes off the
    * queue what they left there, so what a retirement queued is read from a copy: a trigger of the fixture writes
    * each row of the queue, as it is inserted and in the transaction that inserts it, into a table of the fixture. */
  private def queuedDuring(f: Archive)(body: => Unit): List[(String,String,String)] = {
    f.db.transaction { c =>
      Sql.exec(c,"CREATE TABLE text_vector_test_queued(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,space text NOT NULL,owner text NOT NULL,text_key bytea NOT NULL)")
      Sql.exec(c,"CREATE FUNCTION text_vector_test_queued() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO text_vector_test_queued(space,owner,text_key) VALUES(NEW.space,NEW.owner,NEW.text_key); RETURN NULL; END $$")
      Sql.exec(c,"CREATE TRIGGER text_vector_test_queued AFTER INSERT ON ch_text_erasures FOR EACH ROW EXECUTE FUNCTION text_vector_test_queued()"); ()
    }
    try { body; f.db.transaction(c => Sql.rows(c,"SELECT space,owner,encode(text_key,'hex') FROM text_vector_test_queued ORDER BY id")(r => (r.getString(1),r.getString(2),r.getString(3)))) }
    finally f.db.transaction { c => Sql.exec(c,"DROP TRIGGER text_vector_test_queued ON ch_text_erasures"); Sql.exec(c,"DROP FUNCTION text_vector_test_queued()"); Sql.exec(c,"DROP TABLE text_vector_test_queued"); () }
  }
  private def vectors(f: Archive,space: StoredVector.Text): List[String] = f.db.transaction(c => Sql.rows(c,s"SELECT owner||' '||encode(text_key,'hex')||' '||embedding::text||' '||xmin::text FROM ${space.vectors} ORDER BY 1")(_.getString(1)))
  /** The keys of the texts that have a stored vector in `space`. */
  private def keys(f: Archive,space: StoredVector.Text): Set[String] = f.db.transaction(c => Sql.rows(c,s"SELECT encode(text_key,'hex') FROM ${space.vectors}")(_.getString(1))).toSet
  private def broken(f: Archive): List[String] = f.db.transaction(TextVectorInvariant.broken)
  private def finding(ordinal: Int): String = StoredVector.key(s"finding number $ordinal")

  test("N7: the retirements of a space of the form piece send the statements of the release before the unit: the unit of a superseded range and the unit of a replaced generation") { archive(SpaceForm.Piece) { f =>
    val recorded=new RecordedStatements
    Using.resource(Database.withFactory(f.config,IndexProfileCatalog.current(f.config),recorded)) { db =>
      val session=f.first("a",twoPassages(200,100)); drain(f.workerOver(new PostgresArchive(db,f.config)))
      f.revise("a",session,twoPassages(260,100)); drain(f.workerOver(new PostgresArchive(db,f.config)))
      val version=f.published("a",session)
      // A root replaces the lineage: every generation of it is retired.
      f.archive.retry("a",f.job(session)); drain(ModelFixtures.worker(new PostgresArchive(db,f.full),new Scripted,new Vectors,f.full,logstage.IzLogger()))
      assertNotEquals(f.published("a",session),version)
      val units=recorded.taken().map(PieceStatements.text).distinct.filter(_.contains("holding AS MATERIALIZED"))
      assertEquals(units.toSet,Set(PieceStatements.retireRange,PieceStatements.retireGeneration))
      assertEquals((f.queued,f.broken),(f.nothingQueued,Nil))
    }
  }}

  test("SV.R16, SV.R18: a root replaces a generation of a text space: the retirement deletes the search rows of the replaced generation's chunks and, in the same unit, their references, each of which leaves its key in the queue under the space and the owner; the published generation keeps its own, and no vector row is touched") { text { (f,space) =>
    val session=f.first("a",steady(20)); drain(f.worker)
    val replaced=f.published("a",session)
    val stored=vectors(f,space)
    val replacing=f.republish("a",session,f.rootSwitching)
    assertNotEquals(replacing,replaced)
    val all=(0 until 20).toList.map(ordinal => (ordinal,true,Some(finding(ordinal))))
    assertEquals((pieces(f,space,replaced),pieces(f,space,replacing),queue(f)),(all,all,Nil),"the switch changes no row of the generation that it replaces")
    val queued=queuedDuring(f)(f.retire())
    assertEquals(pieces(f,space,replaced),(0 until 20).toList.map(ordinal => (ordinal,false,None)))
    assertEquals(pieces(f,space,replacing),all)
    assertEquals(queued.sorted,(0 until 20).toList.map(ordinal => (space.space,"a",finding(ordinal))).sorted)
    // SV.R19: the pass erases after its retirements. Every key that they queued is one of the replacing generation's
    // references: the rows are taken off the queue, and no vector row is touched.
    assertEquals((queue(f),vectors(f,space)),(Nil,stored))
    assertEquals((f.queued,broken(f)),(f.nothingQueued,Nil))
  }}

  test("SV.R16: an append supersedes pieces of its parent in a text space: by the worker's own retirement they lose their search rows and their references, whose keys are queued; the parent's pieces that the new version holds keep both; a retirement that then names the parent keeps them too, and says so") { text { (f,space) =>
    val session=f.first("a",twoPassages(200,100)); drain(f.worker)
    val root=f.published("a",session)
    f.revise("a",session,twoPassages(260,100)); drain(f.worker)
    assertNotEquals(f.published("a",session),root)
    val parent=pieces(f,space,root)
    val (held,superseded)=parent.partition(_._2)
    assert(held.nonEmpty && superseded.nonEmpty && parent.size==200,parent.toString)
    assertEquals(held,held.map((ordinal,_,_) => (ordinal,true,Some(finding(ordinal)))))
    assertEquals(superseded,superseded.map((ordinal,_,_) => (ordinal,false,None)))
    assertEquals(queue(f).sorted,superseded.map((ordinal,_,_) => (space.space,"a",finding(ordinal))).sorted)
    assertEquals((f.queued,broken(f)),(f.nothingQueued,Nil))
    // E2.R18: the published version holds the parent's other pieces through its lineage's segments.
    f.db.transaction { c => Sql.exec(c,"INSERT INTO ch_generation_retirements(generation,payload) VALUES(?,false)",root); () }
    val stored=keys(f,space)
    // The retirement's unit deletes no reference and so queues nothing. SV.R19: the pass then decides the keys that
    // the worker's retirement left queued: a vector stays where a reference names it and goes where none does, and
    // the queue's rows are taken off.
    assertEquals((queuedDuring(f)(f.retire()),pieces(f,space,root)),(Nil,parent))
    assertEquals(f.warnings,List(leftQueued(root,held.size)))
    val referred=f.db.transaction(c => Sql.rows(c,s"SELECT DISTINCT encode(text_key,'hex') FROM ${space.pieces}")(_.getString(1))).toSet
    assert(referred.nonEmpty && referred.subsetOf(stored),s"${referred.size} keys are referred to, of ${stored.size} stored before the pass")
    assertEquals((queue(f),keys(f,space)),(Nil,referred))
    assertEquals(broken(f),Nil)
  }}

  for((earlier,later) <- List((SpaceForm.Text,SpaceForm.Piece),(SpaceForm.Piece,SpaceForm.Text)))
  test(s"SV.R16: a generation is retired by the form of its own space: one of a ${earlier.toString.toLowerCase} space while the configured space is of the form ${later.toString.toLowerCase}") {
    PostgresAdapter.database(Fixtures.config(),earlier) { store =>
      val f=new Archive(store)
      val session=f.first("a",steady(20)); drain(f.worker)
      val replaced=f.published("a",session)
      // The process of another embedding space, registered in the other form, embeds the session again.
      val next=IdentityCases.revised(store.config,"text-vector-retention")
      val g=new Archive(store.under(next,later))
      drain(g.switching)
      val replacing=g.published("a",session)
      assertNotEquals(replacing,replaced)
      def rows(generation: UUID): (Int,Int) = g.db.transaction(c => Sql.one(c,"SELECT count(*) FILTER (WHERE ch.embedding IS NOT NULL),count(*) FILTER (WHERE EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id)) FROM ch_chunks ch WHERE ch.generation=?",generation)(r => (r.getInt(1),r.getInt(2))).get)
      def references(config: Config,generation: UUID): List[Option[String]] = pieces(g,space(store,config),generation).map(_._3)
      val queued=queuedDuring(g)(g.retire())
      assertEquals(g.queued,g.nothingQueued)
      earlier match {
        case SpaceForm.Text =>
          // The replaced generation's references went, with their keys queued under its own space; the replacing one's vectors are in its rows.
          assertEquals((rows(replaced),references(store.config,replaced).flatten),((0,0),Nil))
          assertEquals((queued.size,queued.map(row => (row._1,row._2)).distinct),(20,List((space(store,store.config).space,"a"))))
          assertEquals(rows(replacing),(20,20))
          // SV.R19: the pass of a process whose configured space is of the form piece erases the vectors of the
          // space that the queue names, by that space's form: no reference of it is left, and its vectors go.
          assertEquals((queue(g),keys(g,space(store,store.config))),(Nil,Set.empty[String]))
        case SpaceForm.Piece =>
          // The replaced generation's vectors were cleared in its rows; the replacing one's are its references.
          assertEquals((rows(replaced),queued,queue(g)),((0,0),Nil,Nil))
          assertEquals((rows(replacing),references(next,replacing).flatten.size),((0,20),20))
      }
      assertEquals((g.broken,broken(g)),(Nil,Nil))
    }
  }

  test("N14, SV.R18: a reference that goes with its chunk leaves its key in the queue, by the server's own statements: a purge of the session, and the removal of an abandoned staged generation") { text { (f,space) =>
    val session=f.first("a",steady(6)); drain(f.worker)
    assertEquals((pieces(f,space,f.published("a",session)).count(_._3.nonEmpty),queue(f)),(6,Nil))
    f.store.purge(session)
    assertEquals(queue(f).sorted,(0 until 6).toList.map(ordinal => (space.space,"a",finding(ordinal))).sorted)
    // A publication stopped between its chunks and its search rows: staged pieces, which have references.
    f.archive.ingest("b",request(steady(4),None,0))
    val claim=ArchiveStateFixtures.claim(f.store,"b")
    f.store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](f.archive.publishProblems(claim,ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))))
    val staged=f.store.staged(claim.jobId).getOrElse(fail("the stopped publication staged nothing"))
    val written=pieces(f,space,staged)
    assert(written.size==4 && written.forall(row => !row._2 && row._3.nonEmpty),written.toString)
    assertEquals(broken(f),Nil)
    val before=queue(f)
    f.db.transaction(PassageStorage.abandon(_,staged))
    PassageStorage.deleteAbandoned(f.db.maintenance,staged)
    assertEquals(queue(f).drop(before.size).sorted,written.map(row => (space.space,"b",row._3.get)).sorted)
    assertEquals(broken(f),Nil)
  }}

  test("N14, SV.R18: an explicit rebuild's retirement deletes the chunks of the generation that the rebuild replaced, and each reference that goes with its chunk leaves its key in the queue under the space and the owner; the queue has no other row, the rebuilt generation keeps its pieces with their references, and no vector row is touched") { text { (f,space) =>
    val session=f.first("a",steady(6)); drain(f.worker)
    val replaced=f.published("a",session)
    val all=(0 until 6).toList.map(ordinal => (ordinal,true,Some(finding(ordinal))))
    val stored=vectors(f,space)
    assertEquals((pieces(f,space,replaced),queue(f)),(all,Nil))
    // The owner's rebuild: its job publishes a root, whose switch retires the generation that it replaces and queues
    // the retirement of that generation's rows. The worker stops after the switch.
    val plan=f.store.reindex.preview("a")
    assertEquals(f.store.reindex("a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true).queued,1L)
    drain(f.switching)
    val rebuilt=f.published("a",session)
    assertNotEquals(rebuilt,replaced)
    assertEquals(f.queued._1,List((replaced,true)),"the rebuild queued the retirement of the replaced generation's rows")
    assertEquals((pieces(f,space,replaced),pieces(f,space,rebuilt),queue(f)),(all,all,Nil),"the switch deletes nothing")
    // The maintenance's retirement runs the unit that deletes the chunks (PassageStorage.retireStep, payload).
    val queued=queuedDuring(f)(f.retire())
    assertEquals((f.chunks(replaced),pieces(f,space,rebuilt)),(Nil,all))
    assertEquals(f.db.transaction(c => Sql.one(c,s"SELECT count(*) FROM ${space.pieces}")(_.getInt(1))),Some(6),"the references of the deleted chunks went with them")
    assertEquals(queued.sorted,(0 until 6).toList.map(ordinal => (space.space,"a",finding(ordinal))).sorted)
    // SV.R19: the pass erases after its retirements; the rebuilt generation refers to every key, so the queue's rows
    // are taken off and no vector row is touched.
    assertEquals((queue(f),vectors(f,space)),(Nil,stored))
    assertEquals((f.queued,broken(f)),(f.nothingQueued,Nil))
  }}

  test("N14, SV.R18: a staged generation whose pieces are written again leaves the keys of the references that go with the deleted chunks in the queue, and the pieces written again have their references") { text { (f,space) =>
    f.archive.ingest("a",request(steady(4),None,0))
    val claim=ArchiveStateFixtures.claim(f.store,"a")
    val rows=ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))
    f.store.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    intercept[StorageFailure](f.archive.publishProblems(claim,rows))
    val staged=f.store.staged(claim.jobId).getOrElse(fail("the stopped publication staged nothing"))
    val written=pieces(f,space,staged)
    assert(written.size==4 && written.forall(_._3.nonEmpty) && queue(f).isEmpty,written.toString)
    // Phase W discarded embedding parts that the staged pieces may come from: the publication writes them again.
    f.db.transaction(PassageStorage.invalidatePieces(_,claim))
    assert(f.archive.publishProblems(claim,rows))
    assertEquals(f.published("a",claim.sessionId),staged)
    assertEquals(queue(f).sorted,written.map(row => (space.space,"a",row._3.get)).sorted)
    assertEquals(pieces(f,space,staged),written.map((ordinal,_,key) => (ordinal,true,key)))
    assertEquals(broken(f),Nil)
  }}

  test("SV.R18: two transactions that remove references of one text of one owner at once both commit, neither waiting for the other under a lock timeout of 250 ms; the queue has the key twice") { text { (f,space) =>
    // Two sessions of the owner with the one text: a vector row, two references.
    val sessions=List.fill(2) { val session=f.first("a",steady(1)); drain(f.worker); session }
    val chunks=sessions.map(session => f.chunks(f.published("a",session)).head.id)
    def removing(chunk: UUID)(meanwhile: => Unit): Unit = OwnedDatabase.connected(f.config) { c =>
      c.setAutoCommit(false)
      Sql.exec(c,"SET LOCAL lock_timeout='250ms'")
      assertEquals(Sql.exec(c,s"DELETE FROM ${space.pieces} WHERE chunk=?",chunk),1)
      meanwhile
      c.commit()
    }
    removing(chunks(0))(removing(chunks(1))(()))
    assertEquals(queue(f),List.fill(2)((space.space,"a",finding(0))))
    f.store.breaking()
  }}
}

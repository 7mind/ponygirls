package ponygirls.retrieval.postgres

import java.sql.Connection
import java.util.UUID
import java.util.concurrent.{CompletableFuture,ExecutionException,FutureTask,TimeUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{profile,provenance}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

final class ManifestAnnCollectionTest extends munit.FunSuite {
  import Jdbc.*
  import PostgresBackend.tx

  private val authority=ManifestAuthority("writer",None)
  private val description=ManifestDescription(Vector.empty,Set.empty,true,false,None)
  private val vectors=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private val owners=Set("owner")
  private val stepBudget=96
  private val waitBound=10.seconds
  private val busyPassBudget=3

  private type Input = (InputChunk,Option[List[Double]])
  private def piece(n: Int,embedded: Boolean): Input =
    InputChunk(s"id-$n","alpha",provenance) -> Option.when(embedded)(List(1.0,n.toDouble,0.0))
  private def content(pieces: Vector[Input]): StageProgress =
    pieces.foldLeft(StageProgress.Empty) { case (p,(chunk,embedding)) => StageProgress.append(p,chunk,embedding) }

  private final class Fixture {
    private val namespace=s"ann-collection-${UUID.randomUUID()}"
    def handle: PostgresRetrieval = PostgresRetrieval.manifest(namespace,Some(profile),CandidatePolicy.candidatesPerLeg,None)
    val index=handle
    val ns=key(namespace)
    tx(index.initialize)
    def in[A](c: Connection,usingIndex: PostgresRetrieval)(run: RetrievalUnit => A): A =
      PostgresRetrieval.joint(c,List(usingIndex))(j => run(j.view(usingIndex)))
    def unit[A](run: RetrievalUnit => A): A = tx(c => in(c,index)(run))
    def begin(id: String,version: String,pieces: Vector[Input],mode: ManifestMode,parent: Option[ManifestPin]): StageToken = unit { u =>
      val current=u.incarnation(id)
      val life=if(current.live) current else u.createIncarnation(id,current)(true)
      val expected=u.manifestHead(id)
      val d=u.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(version,expected,owners),version,description,0))
      u.beginStage(StageSpec(id,life,version,expected,authority,LexicalRule.id,mode,pieces.size,d,owners,None,parent,
        content(pieces).digest,None))(Some(authority))
    }
    def append(u: RetrievalUnit,t: StageToken,first: Int,pieces: Vector[Input]): StageProgress =
      u.stagePart(t,StagePart.Chunks(first,pieces.map(_._1),pieces.map(_._2)))(Some(authority))
    def install(t: StageToken,p: StageProgress): ManifestPin = {
      var page=unit(_.sealStage(t,p,0)(Some(authority)))
      while(!page.sealedVersion) {
        val next=unit(_.sealStage(t,p,page.checked)(Some(authority)))
        assert(next.checked>page.checked)
        page=next
      }
      unit(_.installStage(t)(Some(authority)))
    }
    // This unit starts from the schema-only commit. Link actual stored bits, also accepting links made by the later write path.
    def link(c: Connection,t: StageToken,first: Int): List[Long] = {
      ManifestAnn.writerGate(c,ns)
      val part=origin(c,t,first)
      val entry=ManifestAnn.EntryId
      exec(c,s"""INSERT INTO ${ManifestAnn.Entries}(namespace,profile,space,digest,embedding)
        SELECT namespace,?,?,sha256(vector_send(embedding)),embedding FROM pony_retrieval_mf_pieces
        WHERE namespace=? AND part=? AND embedding IS NOT NULL ON CONFLICT(namespace,profile,space,digest) DO NOTHING""",
        profile.id,profile.space.id,ns,part)
      exec(c,s"""UPDATE pony_retrieval_mf_pieces p SET $entry=e.id FROM ${ManifestAnn.Entries} e
        WHERE p.namespace=? AND p.part=? AND p.embedding IS NOT NULL AND e.namespace=p.namespace
          AND e.profile=? AND e.space=? AND e.digest=sha256(vector_send(p.embedding))
          AND vector_send(e.embedding)=vector_send(p.embedding) AND p.$entry IS DISTINCT FROM e.id""",
        ns,part,profile.id,profile.space.id)
      rows(c,s"SELECT $entry FROM pony_retrieval_mf_pieces WHERE namespace=? AND part=? AND $entry IS NOT NULL ORDER BY slot",
        ns,part)(_.getLong(1))
    }
    def appendLinked(t: StageToken,first: Int,pieces: Vector[Input]): List[Long] = tx { c =>
      in(c,index)(append(_,t,first,pieces))
      link(c,t,first)
    }
    def publish(id: String,leaves: Vector[Vector[Input]],embedded: Boolean): (StageToken,ManifestPin) = {
      val all=leaves.flatten
      val t=begin(id,"first",all,if(embedded) vectors else ManifestMode.WordsOnly,None)
      var first=0
      for(leaf <- leaves) {
        if(embedded) assertEquals(appendLinked(t,first,leaf).size,leaf.size)
        else unit(append(_,t,first,leaf))
        first+=leaf.size
      }
      t -> install(t,content(all))
    }
    def purge(t: StageToken): Unit = unit(_.purgeManifest(t.source,t.incarnation))
    def origin(c: Connection,t: StageToken,first: Int): String = one(c,
      "SELECT part FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=? AND first=?",ns,t.id,first)(_.getString(1)).get
    def origin(t: StageToken): String = tx(c => origin(c,t,0))
    def partExists(part: String): Boolean = tx(c => one(c,
      "SELECT 1 FROM pony_retrieval_mf_parts WHERE namespace=? AND part=?",ns,part)(_ => true).contains(true))
    def entries(c: Connection): Set[Long] = rows(c,s"SELECT id FROM ${ManifestAnn.Entries} WHERE namespace=?",ns)(_.getLong(1)).toSet
    def entries: Set[Long] = tx(c => entries(c))
    def backlog: CollectionBacklog = unit(_.collectionBacklog)
    def checkpoint: Long = unit(_.collectionCheckpoint)
    def step(cursor: Long): ManifestCollection = unit(_.collectManifest(cursor))
    def advance(): ManifestCollection = step(checkpoint)
    def drain(): (Long,Int) = {
      val start=checkpoint
      var last=ManifestCollection(start,true,0)
      var reclaimed=0
      for(_ <- 0 until stepBudget if last.progressed) {
        last=step(last.next)
        reclaimed+=last.reclaimedParts
      }
      assert(!last.progressed,"collection did not drain")
      (last.next-start,reclaimed)
    }
    def queueHead: Option[(Long,String)] = tx(c => one(c,
      "SELECT number,kind FROM pony_retrieval_mf_queue WHERE namespace=? ORDER BY number LIMIT 1",ns)(r => (r.getLong(1),r.getString(2))))
    def atCheck(): Long = {
      def headIsCheck: Boolean = queueHead.exists(_._2==ManifestAnn.CheckKind)
      for(_ <- 0 until stepBudget if !headIsCheck) assert(advance().progressed,"idle before any ANN check")
      assert(headIsCheck,"no ANN check reached the head of the queue")
      checkpoint
    }
  }

  test("purging one sharing source preserves the entry; purging the last sharing source reclaims it") {
    val f=new Fixture
    val leaf=Vector(piece(1,true))
    val (left,_)=f.publish("left",Vector(leaf),true)
    val (right,_)=f.publish("right",Vector(leaf),true)
    val shared=f.entries
    assertEquals(shared.size,1)
    val leftPart=f.origin(left); val rightPart=f.origin(right)
    f.purge(left); f.drain()
    assert(!f.partExists(leftPart)); assert(f.partExists(rightPart))
    assertEquals(f.entries,shared)
    f.purge(right); f.drain()
    assert(!f.partExists(rightPart))
    assertEquals(f.entries,Set.empty[Long])
  }

  test("a purge costs one extra advancing step per linked part, not per distinct entry") {
    val leafSizes=Vector(24,16)
    def run(embedded: Boolean): (Long,Int,Set[Long]) = {
      val f=new Fixture
      val leaves=Vector.tabulate(leafSizes.sum)(n => piece(n,embedded)).splitAt(leafSizes.head)
      val (t,_)=f.publish("source",Vector(leaves._1,leaves._2),embedded)
      assertEquals(f.entries.size,if(embedded) leafSizes.sum else 0)
      f.purge(t)
      val (steps,reclaimed)=f.drain()
      assertEquals(f.backlog,CollectionBacklog(0L,None,None))
      (steps,reclaimed,f.entries)
    }
    val baseline=run(false)
    val linked=run(true)
    assertEquals(linked,(baseline._1+leafSizes.size,baseline._2,Set.empty[Long]),s"unlinked baseline: $baseline")
  }

  test("a partial carried range pins the whole part; its last unlink checks entries outside that range too") {
    val f=new Fixture
    val pieces=Vector(piece(1,true),piece(2,true))
    val (parent,pin)=f.publish("source",Vector(pieces),true)
    val origin=f.origin(parent)
    val both=f.entries
    val child=f.begin("source","carried",pieces.tail,vectors,Some(pin))
    val progress=f.unit(_.stagePart(child,StagePart.Carried(0,1,1))(Some(authority)))
    f.install(child,progress)
    f.drain()
    assert(f.partExists(origin))
    assertEquals(f.entries,both)
    f.purge(child); f.drain()
    assert(!f.partExists(origin))
    assertEquals(f.entries,Set.empty[Long])
  }

  test("a newly staged reference survives a queued check; replay and restart do not consume other work") {
    val f=new Fixture
    val leaf=Vector(piece(1,true))
    val (old,_)=f.publish("old",Vector(leaf),true)
    val shared=f.entries
    f.purge(old)
    val cursor=f.atCheck()
    val staged=f.begin("staged","first",leaf,vectors,None)
    assertEquals(f.appendLinked(staged,0,leaf).toSet,shared)
    val taken=f.step(cursor)
    assertEquals(taken,ManifestCollection(cursor+1,true,0))
    val restarted=f.handle
    def afterRestart[A](run: RetrievalUnit => A): A = tx(c => f.in(c,restarted)(run))
    val savedCheckpoint=afterRestart(_.collectionCheckpoint)
    assertEquals(savedCheckpoint,taken.next)
    val nextWork=f.queueHead.getOrElse(fail("expected pending work after the ANN check"))._1
    val beforeReplay=f.backlog
    assertEquals(afterRestart(_.collectManifest(cursor)),taken)
    assertEquals(f.queueHead.map(_._1),Some(nextWork))
    assertEquals(afterRestart(_.collectionCheckpoint),savedCheckpoint)
    assertEquals(f.backlog,beforeReplay)
    assertEquals(f.entries,shared)
    f.drain()
    val idle=f.checkpoint
    assertEquals(afterRestart(_.collectManifest(idle)),ManifestCollection(idle,false,0))
    assertEquals(afterRestart(_.collectionCheckpoint),idle)
    f.purge(staged); f.drain()
    assertEquals(f.entries,Set.empty[Long])
  }

  test("a shared writer defers the check without blocking another source's unlink or refreshing backlog ages") {
    val f=new Fixture
    val (old,_)=f.publish("old",Vector(Vector(piece(1,true))),true)
    val (other,_)=f.publish("other",Vector(Vector(piece(2,false))),false)
    val unrelated=f.origin(other)
    val orphan=f.entries
    f.purge(old)
    val cursor=f.atCheck()
    f.purge(other)
    val before=f.backlog
    assert(before.oldest.nonEmpty && before.oldestPurge.nonEmpty)
    def whileBusy(at: Long): ManifestCollection = tx { c =>
      exec(c,"SELECT set_config('lock_timeout',?,true)",s"${waitBound.toMillis}ms")
      f.in(c,f.index)(_.collectManifest(at))
    }
    tx { c =>
      ManifestAnn.writerGate(c,f.ns)
      assertEquals(whileBusy(cursor),ManifestCollection(cursor+1,true,0))
      assertEquals(f.backlog,before)
      for(_ <- 0 until stepBudget if f.backlog.items>1) assert(whileBusy(f.checkpoint).progressed)
      assert(!f.partExists(unrelated))
      assertEquals(f.backlog,before.copy(items=1))
      assertEquals(f.entries,orphan)
      val start=f.checkpoint
      for(_ <- 0 until busyPassBudget) assert(whileBusy(f.checkpoint).progressed)
      assertEquals(f.checkpoint,start+busyPassBudget)
      assertEquals(f.backlog,before.copy(items=1))
    }
    assertEquals(f.drain(),1L -> 0)
    assertEquals(f.entries,Set.empty[Long])
  }

  private def pid(c: Connection): Int = one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  private def result[A](task: FutureTask[A]): A = try task.get(waitBound.toSeconds,TimeUnit.SECONDS)
    catch { case e: ExecutionException => throw e.getCause }

  test("a writer waits behind an exclusive check, then links the surviving entry and recreates the deleted one") {
    val f=new Fixture
    val pieces=Vector(piece(1,true),piece(2,true))
    val (old,_)=f.publish("old",Vector(pieces),true)
    val (keeper,_)=f.publish("keeper",Vector(pieces.take(1)),true)
    val survivor=tx(c => f.link(c,keeper,0)).head
    val removed=(f.entries-survivor).head
    val newcomer=f.begin("new","first",pieces,vectors,None)
    f.purge(old)
    val cursor=f.atCheck()
    val behind=new CompletableFuture[Int]()
    val writer=new FutureTask[List[Long]](() => tx { c =>
      exec(c,"SELECT set_config('statement_timeout',?,true)",s"${waitBound.toMillis}ms")
      behind.complete(pid(c))
      ManifestAnn.writerGate(c,f.ns)
      f.in(c,f.index)(f.append(_,newcomer,0,pieces))
      f.link(c,newcomer,0)
    })
    val thread=new Thread(writer,"manifest-ann-writer")
    thread.setDaemon(true)
    try {
      tx { c =>
        assertEquals(f.in(c,f.index)(_.collectManifest(cursor)),ManifestCollection(cursor+1,true,0))
        assertEquals(f.entries(c),Set(survivor))
        val ahead=pid(c)
        thread.start()
        val waiter=behind.get(waitBound.toSeconds,TimeUnit.SECONDS)
        val deadline=waitBound.fromNow
        def blocked: Boolean = one(c,"SELECT ?=ANY(pg_blocking_pids(?)) AND EXISTS (SELECT 1 FROM pg_locks WHERE pid=? AND locktype='advisory' AND NOT granted)",
          ahead,waiter,waiter)(_.getBoolean(1)).get
        var waiting=blocked
        while(!waiting && !writer.isDone && deadline.hasTimeLeft()) waiting=blocked
        if(!waiting && writer.isDone) result(writer)
        assert(waiting,"writer must wait on the open collector transaction's ANN gate")
      }
      val linked=result(writer)
      assertEquals(linked.head,survivor)
      assert(linked(1)!=removed)
      assertEquals(f.entries,linked.toSet)
    } finally writer.cancel(true)
  }
}

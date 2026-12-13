package ponygirls.retrieval.postgres

import java.sql.Connection
import java.util.UUID
import java.util.concurrent.{CompletableFuture,CountDownLatch,FutureTask,TimeUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.query
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.util.Try

final class ManifestNamespaceTest extends munit.FunSuite {
  import Jdbc.*
  import PostgresBackend.tx

  private val marker="pony_retrieval_lex_rules"
  private val patience=10.seconds
  private val source="uncreated"
  private val lexical=query(RetrievalMode.Lexical)

  private def manifest(): PostgresRetrieval = {
    val index=PostgresRetrieval.manifest(s"startup-${UUID.randomUUID()}",None,CandidatePolicy.candidatesPerLeg,None)
    tx(index.initialize)
    index
  }
  private def snapshot(namespaces: String*): SchemaSnapshot = tx(c => SchemaSnapshot.read(c,namespaces.toSet))
  private def bind(index: PostgresRetrieval): Unit = tx(c => ManifestNamespace.bind(c,index))

  test("startup binding is idempotent and creates only its namespace's marker") {
    val index=manifest(); val neighbor=manifest()
    val direct=new PostgresRetrieval(neighbor.namespace,None)
    val before=snapshot(index.namespace,neighbor.namespace)
    assertEquals(before.rows(marker).size,0)
    bind(index)
    val bound=snapshot(index.namespace,neighbor.namespace)
    assertEquals(bound.rows(marker).size,1)
    assertEquals(bound.rows-marker,before.rows-marker)
    assertEquals(snapshot(neighbor.namespace).rows(marker).size,0)
    bind(index)
    assertEquals(snapshot(index.namespace,neighbor.namespace),bound)
    tx { c =>
      assertEquals(index.reads(c).incarnation(source),Incarnation.Initial)
      assertEquals(index.reads(c).manifestRecords(None,1),Nil)
      assert(!direct.reads(c).visible(lexical,source))
    }
  }

  private def pid(c: Connection): Int = one(c,"SELECT pg_backend_pid()")(r => r.getInt(1)).get
  private def started[A](work: => A): FutureTask[A] = {
    val task=new FutureTask[A](() => work)
    val thread=new Thread(task,"manifest-namespace-start"); thread.setDaemon(true); thread.start()
    task
  }
  test("two concurrent starts bind one marker and both succeed") {
    val index=manifest(); val before=snapshot(index.namespace)
    val holder=new CompletableFuture[Int](); val waiter=new CompletableFuture[Int]()
    val release=new CountDownLatch(1)
    val first=started(tx { c =>
      ManifestNamespace.bind(c,index)
      holder.complete(pid(c))
      require(release.await(patience.toSeconds,TimeUnit.SECONDS),"first binder did not get its release")
    })
    val second=started {
      holder.get(patience.toSeconds,TimeUnit.SECONDS)
      tx { c => waiter.complete(pid(c)); ManifestNamespace.bind(c,index) }
    }
    val observed=try Try {
      val ahead=holder.get(patience.toSeconds,TimeUnit.SECONDS)
      val behind=waiter.get(patience.toSeconds,TimeUnit.SECONDS)
      tx { c =>
        val deadline=patience.fromNow
        def blocked: Boolean = one(c,"SELECT ?=ANY(pg_blocking_pids(?))",ahead,behind)(_.getBoolean(1)).contains(true)
        var waiting=blocked
        while(!waiting && !second.isDone && deadline.hasTimeLeft()) waiting=blocked
        assert(waiting,"the second start must reach the first's uncommitted marker")
      }
    } finally release.countDown()
    first.get(patience.toSeconds,TimeUnit.SECONDS)
    second.get(patience.toSeconds,TimeUnit.SECONDS)
    observed.get
    val after=snapshot(index.namespace)
    assertEquals(after.rows(marker).size,1)
    assertEquals(after.rows-marker,before.rows-marker)
  }

  test("a bound empty namespace refuses an incompatible layout or lexical rule without rewriting the marker") {
    val index=manifest(); val direct=new PostgresRetrieval(index.namespace,None)
    val fresh=snapshot(index.namespace)
    assertEquals(intercept[RetrievalError](bind(direct)).code,"config")
    assertEquals(snapshot(index.namespace),fresh)
    bind(index)
    assertEquals(intercept[RetrievalError](tx(c => direct.reads(c).visible(lexical,source))).code,"config")
    assert(PostgresBackend.replaceRuleDigest(index.namespace,LexicalRule.id.specSha256,"0"*64))
    val incompatible=snapshot(index.namespace)
    assertEquals(intercept[RetrievalError](bind(index)).code,"config")
    assertEquals(intercept[RetrievalError](tx(c => index.reads(c).manifestHead(source))).code,"config")
    assertEquals(snapshot(index.namespace),incompatible)
  }

  private def install(c: Connection,index: PostgresRetrieval,id: UUID): ManifestPin = PostgresRetrieval.joint(c,List(index)) { joint =>
    val u=joint.view(index); val authority=ManifestAuthority("seek-key-test",None); val version="v-"+id
    val piece=InputChunk.withSegments("chunk-"+id,"retained text",ChunkProvenance("text",None,None,None),Vector("word"))
    val progress=StageProgress.append(StageProgress.Empty,piece,None)
    val live=u.createIncarnation(id.toString,u.incarnation(id.toString))(true)
    val token=u.beginDescription(DescriptionSpec(id.toString,live,DescriptionTarget.Install(version,None,Set("owner")),
      "metadata-"+version,ManifestDescription(Vector.empty,Set("label"),true,false,None),0))
    val stage=u.beginStage(StageSpec(id.toString,live,version,None,authority,LexicalRule.id,ManifestMode.WordsOnly,progress.next,
      token,Set("owner"),Some("owner"),None,progress.digest,None))(Some(authority))
    u.stagePart(stage,StagePart.Chunks(0,Vector(piece),Vector(None)))(Some(authority))
    u.sealStage(stage,progress,0)(Some(authority))
    u.installStage(stage)(Some(authority))
  }

  test("manifestRecords refuses a stored seek key that disagrees with its source ID") {
    val index=manifest(); bind(index)
    val ids=List("2a000000-0000-0000-0000-000000000001","3a000000-0000-0000-0000-000000000001","4a000000-0000-0000-0000-000000000001")
    tx(c => ids.foreach(id => install(c,index,UUID.fromString(id))))
    assertEquals(tx(c => index.reads(c).manifestRecords(None,8).map(_.source)),ids)
    assertEquals(tx(c => index.reads(c).manifestRecords(Some(ids.head),8).map(_.source)),ids.tail)
    val ns=java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(index.namespace.getBytes("UTF-8"))
    def refused(after: Option[String],limit: Int): Unit = {
      val refusal=intercept[RetrievalError](tx(c => index.reads(c).manifestRecords(after,limit)))
      assertEquals((refusal.code,refusal.reason),("unavailable",Some(UnavailableReason.Incomplete)))
    }
    def rebind(from: String,to: String): Unit = assertEquals(tx(c => exec(c,
      "UPDATE pony_retrieval_mf_heads SET raw_source=convert_to(?,'UTF8') WHERE namespace=? AND raw_source=convert_to(?,'UTF8')",to,ns,from)),1)
    // A raw write moves the middle head's seek key before the first one; its id still reads as the middle one.
    rebind(ids(1),"!")
    refused(None,1); refused(None,8)
    // The same head moved behind the last one is refused by the page that reaches it, not skipped.
    rebind("!","zzzz")
    assertEquals(tx(c => index.reads(c).manifestRecords(None,1).map(_.source)),ids.take(1))
    refused(Some(ids(2)),1); refused(Some(ids.head),8)
  }

  test("manifestRecords refuses a head that shares its seek key with another head, whatever the page limit") {
    val index=manifest(); bind(index)
    val ids=List("2a000000-0000-0000-0000-000000000001","3a000000-0000-0000-0000-000000000001","4a000000-0000-0000-0000-000000000001")
    tx(c => ids.foreach(id => install(c,index,UUID.fromString(id))))
    val ns=java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(index.namespace.getBytes("UTF-8"))
    // The seek index is not unique: the middle head takes the first head's key, and its tuple follows the first one's.
    assertEquals(tx(c => exec(c,"UPDATE pony_retrieval_mf_heads SET raw_source=convert_to(?,'UTF8') WHERE namespace=? AND raw_source=convert_to(?,'UTF8')",
      ids.head,ns,ids(1))),1)
    def walk(after: Option[String],limit: Int): List[ManifestRecord] = tx { c =>
      Vector("enable_seqscan","enable_bitmapscan","enable_sort").foreach(setting => exec(c,s"SET LOCAL $setting=off"))
      index.reads(c).manifestRecords(after,limit)
    }
    for(limit <- List(1,2,8)) {
      val refusal=intercept[RetrievalError](walk(None,limit))
      assertEquals((refusal.code,refusal.reason),("unavailable",Some(UnavailableReason.Incomplete)))
    }
  }
}

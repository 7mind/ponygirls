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
}

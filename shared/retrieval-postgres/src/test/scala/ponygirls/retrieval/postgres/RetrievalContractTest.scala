package ponygirls.retrieval.postgres

import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import ponygirls.storage.StorageFailure
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.sql.{Connection,SQLException}
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

class MemoryRetrievalContractTest extends RetrievalContractTest with OnMemory {
  // The in-memory index ignores a query's id prefixes.
  protected def readsUnderIdPrefixes: Boolean = false
}
class PostgresRetrievalContractTest extends RetrievalContractTest with OnPostgres {
  /** The name of the case whose body is running: set on entering the body of every test and cleared on leaving it. */
  @volatile private var running = Option.empty[String]
  /** munit reads this inside a test's body, each time the body is called, so behind the transform below it is the
    * running case's own bound where this leg declares one ([[PostgresRetrievalContractTest.CaseBounds]]) and the
    * leg's for every other case. */
  override def munitTimeout: Duration =
    running.flatMap(PostgresRetrievalContractTest.CaseBounds.get).getOrElse(PostgresRetrievalContractTest.CaseBound)
  /** The transform is the last, so it is the outermost: the name is set before munit reads [[munitTimeout]]. */
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("the bound of the running case", test => test.withBody { () => running = Some(test.name); try test.body() finally running = None })
  // PostgreSQL ignores a query's id prefixes: the statement of a query is the same with them.
  protected def readsUnderIdPrefixes: Boolean = false
  // PostgreSQL only: rewrites the rows of the profile registry to the retired v1 form.
  test("BG: a publication under a retired v1 registry row is never served and is declared pending until the source is projected again and re-embedded") {
    import ControlledFixtures.*
    import Jdbc.*
    import io.circe.Json
    val fixture=new PgFixture(Some(profile)); val ns=key(fixture.index.namespace)
    fixture.store.put(source("preserved","alpha",Set("reader"))); fixture.store.publishAll()
    val legacyDescriptor=Json.arr((Vector(Json.fromString("embedding-space-v1"),Json.fromString("b"*64))++profile.space.json.asArray.get.tail)*)
    val legacySpace=RetrievalChecks.hash(legacyDescriptor.noSpaces)
    val legacyProfile=RetrievalChecks.hash(Json.arr(Json.fromString("retrieval-profile-v1"),Json.fromString(legacySpace),Json.fromString(profile.policy)).noSpaces)
    fixture.tx { c=>
      exec(c,"INSERT INTO pony_retrieval_profiles VALUES(?,?,?,?,?)",ns,legacyProfile,legacySpace,legacyDescriptor.noSpaces,bytes(profile.policy))
      exec(c,"UPDATE pony_retrieval_sources SET target_profile=? WHERE namespace=?",legacyProfile,ns)
      exec(c,"UPDATE pony_retrieval_jobs SET profile=? WHERE namespace=?",legacyProfile,ns)
      exec(c,"UPDATE pony_retrieval_generations SET profile=?,space=? WHERE namespace=?",legacyProfile,legacySpace,ns)
      exec(c,"UPDATE pony_retrieval_chunks SET profile=? WHERE namespace=?",legacyProfile,ns)
    }
    fixture.tx(fixture.index.initialize)
    val retired=fixture.store.search(query(RetrievalMode.Semantic)); assertEquals((retired.hits,retired.pending),(Nil,1L))
    assertEquals(fixture.store.search(query(RetrievalMode.Lexical)).hits.map(_.id),List("preserved"))
    assertEquals(fixture.tx(c=>fixture.index.claim(c,30,Instant.now())),None)
    // Haystack and Manure project every source again at start-up: the source moves to the configured profile.
    fixture.store.put(source("preserved","alpha",Set("reader"))); fixture.store.publishAll()
    assertEquals(fixture.store.search(query(RetrievalMode.Semantic)).hits.map(hit=>(hit.id,hit.profile)),List(("preserved",Some(profile.id))))
    assertEquals(fixture.tx(c=>one(c,"SELECT descriptor FROM pony_retrieval_profiles WHERE namespace=? AND id=?",ns,legacyProfile)(_.getString(1))),Some(legacyDescriptor.noSpaces))
  }

  // PostgreSQL only: what its indexes hold of an id within the port's bound. An id is kept as its key, the base64url
  // form of its bytes, in the primary key of the sources and in the keys of the tables that refer to a source; an
  // entry of such an index has 2 704 bytes, counted after PostgreSQL compressed a long value in it.
  test("PostgreSQL only: an id within the bound whose key does not compress is refused by the store itself and not as invalid: 2 100 bytes without a repetition make an entry of the primary index that PostgreSQL does not take (SQLSTATE 54000), a failure without a class, and nothing of that unit is kept; 1 900 such bytes are kept, and an id at the bound whose key repeats is kept in a few hundred bytes") {
    import ControlledFixtures.*
    import Jdbc.*
    val fixture=new PgFixture(Some(profile)); val ns=key(fixture.index.namespace)
    // Letters and digits from a generator with a fixed seed: their key holds no repetition for PostgreSQL's compression to use.
    val drawn=new java.util.Random(20261202L)
    val letters=(('a' to 'z')++('A' to 'Z')++('0' to '9')).mkString
    def mixed(bytes: Int): String = String.valueOf(Array.fill(bytes)(letters.charAt(drawn.nextInt(letters.length))))
    val (kept,tooWide,repeating)=(mixed(1900),mixed(2100),"a"*RetrievalChecks.MaxSourceIdBytes)
    List(kept,repeating).foreach(id => fixture.store.put(source(id,"alpha",Set("reader"))))
    fixture.store.publishAll()
    // The driver's exception as the suite's transactions pass it on; the services' JDBC runtime makes it a JdbcFailure
    // of the code database-unavailable with this SQLSTATE. Either way it is no refusal of the port and has no class
    // of the stores' common vocabulary: to a caller the outcome of the unit is unknown, and it was rolled back.
    val refused=intercept[SQLException](fixture.store.put(source(tooWide,"alpha",Set("reader"))))
    assertEquals(refused.getSQLState,"54000")
    assertEquals((StorageFailure.classOf(refused),fixture.store.store.failureCode(refused)),(None,None))
    modes.foreach { mode =>
      assertEquals(fixture.store.search(query(mode)).hits.map(_.id).toSet,Set(kept,repeating),mode)
      assertEquals(fixture.store.read(view => List(kept,repeating,tooWide).map(view.visible(query(mode),_))),List(true,true,false),mode)
    }
    assertEquals(fixture.store.read(_.outstanding(List(kept,repeating,tooWide).map(source(_,"alpha",Set("reader"))))),Outstanding(Set(tooWide),Set.empty))
    // The keys as the sources' rows hold them: the one that repeats, 10 923 letters, in a fortieth of its length; an
    // index compresses a value the same way, so its entry is far within the 2 704 bytes.
    def stored(id: String): Option[(Int,Int)] = fixture.tx(c => one(c,"SELECT octet_length(id),pg_column_size(id) FROM pony_retrieval_sources WHERE namespace=? AND id=?",ns,key(id))(r => (r.getInt(1),r.getInt(2))))
    val (letterCount,bytes)=stored(repeating).get
    assertEquals(letterCount,10923)
    assert(bytes<=letterCount/40,bytes)
    assertEquals(stored(kept).map(_._1),Some(2534))
  }

  /** `c` behind a proxy that counts the statements it is asked for. */
  private def counting(c: Connection,statements: AtomicInteger): Connection =
    java.lang.reflect.Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,arguments) => {
      if(Set("prepareStatement","prepareCall","createStatement")(method.getName)) statements.incrementAndGet()
      try method.invoke(c,Option(arguments).getOrElse(Array.empty[AnyRef])*)
      catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
    }).asInstanceOf[Connection]

  test("PostgreSQL only: a call that is refused for an id beyond the bound sends no statement, and outstanding sends none for such a source") {
    import ControlledFixtures.*
    val fixture=new PgFixture(Some(profile)); val index=fixture.index
    val controlled=new PostgresRetrieval(index.namespace,Some(profile),PostgresBackend.service,IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true))
    fixture.tx(controlled.initialize)
    fixture.store.put(source("held","alpha",Set("reader")))
    val claim=fixture.store.claim()(using Claiming.InUnit).get
    val hit=fixture.store.search(query(RetrievalMode.Lexical)).hits.head
    val id="a"*(RetrievalChecks.MaxSourceIdBytes+1)
    val (named,elsewhere)=(source(id,"alpha",Set("reader")),claim.copy(sourceId=id))
    val refused=List[(String,Connection => Any)](
      "put" -> (index.put(_,named)),"putAll" -> (index.putAll(_,List(named))),"remove" -> (index.remove(_,id)),"purge" -> (index.purge(_,id)),"purgeAll" -> (index.purgeAll(_,List(id))),
      "requireCurrent" -> (index.requireCurrent(_,elsewhere)),"renew" -> (index.renew(_,elsewhere,30)),"accepted" -> (index.accepted(_,elsewhere,0,1)),
      "accept" -> (index.accept(_,elsewhere,0,List(vector))),"publish" -> (index.publish(_,elsewhere)),"fail" -> (index.fail(_,elsewhere,Instant.now())),
      "backfillPublishedOwners" -> (controlled.backfillPublishedOwners(_,id)(_ => Set("owner"))))++
      modes.flatMap(mode => List[(String,Connection => Any)](s"visible $mode" -> (index.visible(_,query(mode),id)),s"visible for a hit $mode" -> (index.visible(_,query(mode),hit.copy(id=id)))))
    fixture.tx { c =>
      val sent=new AtomicInteger
      val counted=counting(c,sent)
      refused.foreach { (call,make) =>
        assertEquals(intercept[RetrievalError](make(counted)).code,"invalid",call)
        assertEquals(sent.get,0,call)
      }
      // Asked about, the source is named without a statement, in an account-controlled index too; and without account
      // control the attribution of a publication is no statement for any id.
      assertEquals(List(index,controlled).map(_.outstanding(counted,List(named))),List.fill(2)(Outstanding(Set(id),Set.empty)))
      index.backfillPublishedOwners(counted,id)(_ => Set("owner"))
      assertEquals(sent.get,0)
      // The counter counts: an id the index does not hold is two statements of remove (the namespace's Direct fence,
      // which every mutation takes first since the one-vector registration, then the removal), and two of outstanding
      // where the index is account-controlled (the source's row, and whether it has a publication to attribute).
      index.remove(counted,"absent")
      val removal=sent.get
      assertEquals(removal,2)
      assertEquals(controlled.outstanding(counted,List(source("absent","alpha",Set("reader")).copy(owners=Set("owner")))),Outstanding(Set("absent"),Set.empty))
      assertEquals(sent.get-removal,2)
    }
  }

  test("PostgreSQL only: the store's own claim is one transaction, that of a unit of work with a claim, and as many statements: where nothing is due, where a job is due, and for a lease outside its bounds; the worker's poll is that transaction") {
    import ControlledFixtures.*
    val fixture=new PgFixture(Some(profile)); val index=fixture.index
    val (transactions,statements)=(new AtomicInteger,new AtomicInteger)
    // The index as a store whose transactions are counted, with the statements each is asked for.
    val store=index.units(new RetrievalTransactions {
      def transaction[A](run: Connection => A): IO[A] = IO.blocking(fixture.tx { c => transactions.incrementAndGet(); run(counting(c,statements)) })
    })
    /** What `made` answered, in how many transactions and statements. */
    def counted[A](made: IO[A]): (Either[String,A],Int,Int) = {
      val before=(transactions.get,statements.get)
      val answered=made.attempt.unsafeRunSync().left.map(refusal)
      (answered,transactions.get-before._1,statements.get-before._2)
    }
    val t0=Instant.parse("2030-01-01T00:00:00Z")
    def inUnit(lease: Int): (Either[String,Option[String]],Int,Int) = counted(store.unit(_.claim(lease,t0)).map(_.map(_.sourceId)))
    def byCall(lease: Int): (Either[String,Option[String]],Int,Int) = counted(store.claim(lease,t0).map(_.map(_.sourceId)))
    val idle=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("nothing is claimed"))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    val worker=new IndexingWorker(store,idle,1,30,100.millis,IO.pure(t0),_ => IO.unit)
    // Nothing is due: one transaction with the one statement that looks for a due job and locks its source.
    val nothing=inUnit(30)
    assertEquals(nothing,(Right(None),1,1))
    assertEquals(byCall(30),nothing)
    assertEquals(counted(worker.once),(Right(false),1,1))
    // A lease outside its bounds: one transaction, which is rolled back before any statement.
    assertEquals(List(inUnit(0),byCall(0)),List.fill(2)((Left("invalid"),1,0)))
    // A job is due: the claim in a unit of the caller takes the first, the store's own claim the second, alike.
    List("a","b").foreach(id => fixture.store.put(source(id,"alpha",Set("reader"))))
    assertEquals(List(inUnit(0),byCall(0)),List.fill(2)((Left("invalid"),1,0)))
    val first=inUnit(30)
    assertEquals((first._1,first._2,first._3>1),(Right(Some("a")),1,true))
    assertEquals(byCall(30),(Right(Some("b")),1,first._3))
    assertEquals(byCall(30),nothing)
  }
}
object PostgresRetrievalContractTest {
  /** The bound of a case of [[PostgresRetrievalContractTest]], where munit's default is 30 s: of that class and of no
    * other. `MemoryRetrievalContractTest` and every other suite of this module keep the default. It is twice the worst
    * time observed, 57 s, rounded up, and was decided by the owner (decision Q319), not chosen to pass a run. It is a
    * ceiling, not a budget: alone, the slowest case took 17 to 21 s.
    *
    * That case is "Blackbox: caller-owned page limits above 100 preserve selection, offsets and count scope", which
    * sends 8,737 statements in 818 transactions on PostgreSQL:
    *
    * | Run | Seconds | 1-minute load |
    * |---|---|---|
    * | the whole suite, two earlier runs of 2026-12-01 | 13.9, 14.6 | 60 at the start of the `shared-jvm` lane for one, not recorded for the other |
    * | the case alone, durable cluster, three runs of 2026-12-02 | 17.5, 18.9, 21.3 | 71 to 99 |
    * | the case alone, non-durable cluster, three runs of 2026-12-02 | 16.7, 18.9, 19.8 | 71 to 94 |
    * | inside the `shared-jvm` lane, 2026-12-01 | 57 (cut at 30) | 61 rising to 91 |
    * | inside the `shared-jvm` Nix check, 2026-12-02 | 30.9 (cut at 30) | 62 at the start of `scripts/verify manure`, 44 at its end |
    * | inside the lane, 2026-12-02 | 34.4 (cut at 30) | 56 rising above 100 |
    *
    * "Cut at 30": the run failed by the default bound. The time is still the case's own, because munit does not
    * interrupt a case: it fails one that is running at the bound ("test timed out after 120 seconds" from here on) and
    * reports it when the case's body returns. */
  val CaseBound: FiniteDuration = 120.seconds
  /** The bound of the one case that has its own on this leg ([[ponygirls.retrieval.contract.RankingContract.BoundedLexical]]).
    * Owner decision Q616 (2026-12-12): "Extend the rule to this one case: its limit becomes 6 minutes (about three
    * times 130 s), stated beside it with the table above; every other PostgreSQL and in-memory case keeps its limit."
    * The case's time follows the load of the host; its code path did not change between these runs:
    *
    * | Where run, 2026-12-12 | 1-minute load | Seconds |
    * |---|---|---|
    * | the lane on the host | about 40 | 54 |
    * | the lane on the host | about 88 | 109 |
    * | inside the `shared-jvm` Nix check, first build of a full verification | 100 to 160 | 130.3 (failed at [[CaseBound]]) |
    * | the same check rebuilt once | 20 to 40 | passed (the time of a passing case is not printed) | */
  val BoundedLexicalBound: FiniteDuration = 6.minutes
  val CaseBounds: Map[String, FiniteDuration] = Map(RankingContract.BoundedLexical -> BoundedLexicalBound)
}

package ponygirls.retrieval.postgres

import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import java.sql.{Connection,DriverManager,SQLException}
import java.time.{Instant,OffsetDateTime}
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL through `PostgresManifestLedger`: the owned test database with the adapter's migrations and no index, a
  * connection and a transaction for each unit of work. */
private[postgres] object PostgresLedgerBackend extends LedgerBackend {
  def ledger(namespace: String): ManifestLedgerStore = {
    PostgresBackend.tx(PostgresRetrieval.migrate)
    new PostgresManifestLedger(namespace).units(new RetrievalTransactions {
      def transaction[A](run: Connection => A): IO[A] = IO.uncancelable(_ => IO.blocking(PostgresBackend.tx(run)))
    })
  }
}

/** Beside the contract, what only PostgreSQL has: the table and its rows, the adapter's migrations, transactions that
  * wait for each other, and rows that the ledger did not write. */
class PostgresManifestLedgerContractTest extends ManifestLedgerContractTest {
  import ControlledFixtures.{profile,query,refusal,source}
  import LedgerFixtures.*
  import ManifestSource.{Declared,Reported}
  protected def backend(): LedgerBackend = PostgresLedgerBackend
  private def tx[A](run: Connection => A): A = PostgresBackend.tx(run)
  private def connection(): Connection = DriverManager.getConnection(PostgresBackend.url,"postgres","")

  /** A ledger of a namespace of its own on the migrated test database, with its rows as the table holds them. */
  private final class PgLedger {
    val ledger=new PostgresManifestLedger("controlled-"+UUID.randomUUID().toString)
    tx(PostgresRetrieval.migrate)
    def adopt(manifest: EmbeddingManifest,source: ManifestSource,at: Instant): AdoptedManifest = tx(c => ledger.on(c).adopt(manifest,source,at))
    def insert(ordinal: Long,id: String,document: String,source: String,at: Instant): Unit =
      tx(c => { Jdbc.exec(c,"INSERT INTO pony_retrieval_manifests(namespace,ordinal,id,document,source,adopted_at) VALUES(?,?,?,?,?,?)",Jdbc.key(ledger.namespace),ordinal,id,document,source,at); () })
    def rows: List[(Long,String,String,String,Instant)] = tx(c => Jdbc.rows(c,"SELECT ordinal,id,document,source,adopted_at FROM pony_retrieval_manifests WHERE namespace=? ORDER BY ordinal",Jdbc.key(ledger.namespace)) { r =>
      (r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getObject(5,classOf[OffsetDateTime]).toInstant)
    })
  }
  /** A schema of its own, first on the search path of its transactions and dropped afterwards. */
  private final class Scoped(schema: String) {
    def tx[A](run: Connection => A): A = PostgresBackend.tx { c => Jdbc.exec(c,s"SET LOCAL search_path TO $schema,public"); run(c) }
    def tables: List[String] = tx(c => Jdbc.rows(c,"SELECT t.relname FROM pg_class t JOIN pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname=? AND t.relkind='r' ORDER BY t.relname",schema)(_.getString(1)))
    def migrations: List[(Int,String)] = tx(c => Jdbc.rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(r => (r.getInt(1),r.getString(2))))
  }
  private def inSchema[A](body: Scoped => A): A = {
    // The vector extension is in `public` before a schema comes first on a search path, and stays when that schema is dropped.
    tx(PostgresRetrieval.migrate)
    val schema="retrieval_ledger_"+UUID.randomUUID().toString.replace("-","")
    tx(c => Jdbc.exec(c,s"CREATE SCHEMA $schema"))
    try body(new Scoped(schema)) finally tx(c => Jdbc.exec(c,s"DROP SCHEMA $schema CASCADE"))
  }
  private val applied=List(1 -> Schema.v1,2 -> Schema.v2,3 -> Schema.v3,4 -> Schema.v4).map((version,ddl) => version -> RetrievalChecks.hash(ddl))

  test("ML: PostgreSQL keeps a row for each adoption: its place in their order from 1, the manifest's id, its document without spaces, its source and its time") {
    val f=new PgLedger; val declared=second.copy(details=None)
    tx { c => val ledger=f.ledger.on(c); ledger.adopt(first,Reported,start); ledger.adopt(declared,Declared,start.plusNanos(1999)) }
    assertEquals(f.rows,List((1L,first.id,first.json.noSpaces,"reported",start),(2L,declared.id,declared.json.noSpaces,"declared",start.plusNanos(1000))))
    f.adopt(first,Reported,start)
    assertEquals(f.rows.map(row => (row._1,row._2)),List(1L -> first.id,2L -> declared.id,3L -> first.id))
  }
  test("ML: a database that an earlier release initialized gets the ledger's table at its next start, by the migrations without an index or by an index's initialize; what it held stays, and a later start changes nothing") {
    val index=new PostgresRetrieval("controlled-earlier",Some(profile))
    val ledger=new PostgresManifestLedger(index.namespace)
    List[Connection => Unit](PostgresRetrieval.migrate,index.initialize).foreach { next =>
      inSchema { s =>
        s.tx { c =>
          // What the release before the ledger left: its three migrations applied and recorded, and a source.
          Jdbc.exec(c,"CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
          List(1 -> Schema.v1,2 -> Schema.v2,3 -> Schema.v3).foreach { (version,ddl) =>
            Using.resource(c.createStatement())(_.execute(ddl))
            Jdbc.exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",version,RetrievalChecks.hash(ddl))
          }
          index.put(c,source("one","alpha",Set("reader")))
        }
        assertEquals((s.migrations,s.tables.contains("pony_retrieval_manifests")),(applied.take(3),false))
        s.tx(next)
        assertEquals((s.migrations,s.tables.contains("pony_retrieval_manifests")),(applied,true))
        assertEquals(s.tx(c => ledger.on(c).current),None)
        val adopted=s.tx(c => ledger.on(c).adopt(first,Reported,start))
        s.tx(PostgresRetrieval.migrate); s.tx(index.initialize)
        assertEquals(s.migrations,applied)
        assertEquals(s.tx(c => ledger.on(c).history(ManifestLedger.MaxHistory)),List(adopted))
        assertEquals(s.tx(c => index.search(c,query(RetrievalMode.Lexical),None)).hits.map(_.id),List("one"))
      }
    }
  }
  test("ML: a start in one transaction of a database without the adapter's tables: the migrations, the ledger read and the adoption, then the index of the adopted manifest's profile; rolled back, nothing of it exists") {
    inSchema { s =>
      val ledger=new PostgresManifestLedger("controlled-start")
      def begin(c: Connection): (AdoptedManifest,PostgresRetrieval) = {
        PostgresRetrieval.migrate(c)
        val adopted=ledger.on(c).adopt(Adoption.decide(ledger.on(c).current,Right(first)).manifest,Reported,start)
        val index=new PostgresRetrieval(ledger.namespace,Some(RetrievalProfile(adopted.manifest.space,profile.policy)))
        index.initialize(c)
        index.put(c,source("one","alpha",Set("reader")))
        (adopted,index)
      }
      intercept[IllegalStateException](s.tx { c => begin(c); throw new IllegalStateException("controlled failure") })
      assertEquals(s.tables,Nil)
      val (adopted,index)=s.tx(begin)
      assertEquals(adopted,AdoptedManifest(first,Reported,start))
      assertEquals(s.migrations,applied)
      assertEquals(s.tx(c => index.claim(c,30,Instant.now())).map(claim => (claim.sourceId,claim.profile)),Some(("one",RetrievalProfile(first.space,profile.policy).id)))
      // The next start reads the adoption and keeps it.
      assertEquals(s.tx(begin)._1,adopted)
      assertEquals(s.tx(c => ledger.on(c).history(ManifestLedger.MaxHistory)),List(adopted))
    }
  }
  test("ML: the migrations without an index and every call of the ledger need the caller's transaction: a connection in autocommit is config") {
    val f=new PgLedger
    Using.resource(connection()) { c =>
      val ledger=f.ledger.on(c)
      List[() => Any](() => PostgresRetrieval.migrate(c),() => ledger.current,() => ledger.adopt(first,Reported,start),() => ledger.history(1))
        .foreach(call => assertEquals(refusal(intercept[RetrievalError](call())),"config"))
    }
    assertEquals(f.rows,Nil)
  }

  test("ML: the namespace is the index's: what an index refuses as its namespace, the ledger refuses as invalid") {
    List("","n"*129,"with\u0000nul").foreach { namespace =>
      assertEquals(refusal(intercept[RetrievalError](new PostgresRetrieval(namespace,None))),"invalid")
      assertEquals(refusal(intercept[RetrievalError](new PostgresManifestLedger(namespace))),"invalid")
    }
  }

  private def pidOf(c: Connection): Int = Jdbc.one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  /** Waits for an observed state, the second transaction blocked by a lock of the first; it retries no assertion. */
  private def waitBlocked(holder: Int,waiter: Int): IO[Unit] =
    IO.blocking(tx(c => Jdbc.one(c,"SELECT ?=ANY(pg_blocking_pids(?))",holder,waiter)(_.getBoolean(1)).contains(true)))
      .flatMap(blocked => if(blocked) IO.unit else IO.sleep(10.millis) *> waitBlocked(holder,waiter))
  /** Runs `held` in an open transaction on one connection, starts `waiting` in a transaction on another, observes that
    * it waits for a lock the first holds, then commits the first and returns what both answered. */
  private def interleave[A,B](held: Connection => A)(waiting: Connection => B): (A,B) = Using.resource(connection()) { holder =>
    holder.setAutoCommit(false)
    val answered=held(holder)
    val holderPid=pidOf(holder)
    val waited=(for {
      pid <- Deferred[IO,Int]
      running <- IO.blocking(tx { c => pid.complete(pidOf(c)).unsafeRunSync(); waiting(c) }).start
      waiter <- pid.get
      _ <- waitBlocked(holderPid,waiter)
      _ <- IO.blocking(holder.commit())
      answer <- running.joinWithNever
    } yield answer).timeout(30.seconds).unsafeRunSync()
    (answered,waited)
  }

  test("ML: of two transactions that adopt manifests of one id, the second waits for the first, answers its adoption and writes nothing; a transaction that reads waits for neither") {
    val f=new PgLedger
    val (one,answer)=interleave { c =>
      val adopted=f.ledger.on(c).adopt(first,Reported,start)
      // Not committed yet: another transaction reads the ledger as it was, at once.
      assertEquals(tx(reader => (f.ledger.on(reader).current,f.ledger.on(reader).history(1))),(None,Nil))
      adopted
    }(c => f.ledger.on(c).adopt(first.copy(details=None),Declared,start.plusSeconds(1)))
    assertEquals(answer,one)
    assertEquals(f.rows,List((1L,first.id,first.json.noSpaces,"reported",start)))
  }
  test("ML: of two transactions that adopt manifests of different ids, the second waits for the first and is the later adoption") {
    val f=new PgLedger; val before=f.adopt(revision(7),Reported,start)
    val (one,two)=interleave(c => f.ledger.on(c).adopt(first,Reported,start.plusSeconds(2)))(c => f.ledger.on(c).adopt(second,Reported,start.plusSeconds(1)))
    assertEquals(tx(c => f.ledger.on(c).history(ManifestLedger.MaxHistory)),List(two,one,before))
    assertEquals(f.rows.map(row => (row._1,row._2)),List(1L -> revision(7).id,2L -> first.id,3L -> second.id))
  }
  test("ML: two starts that apply the migrations before they read the ledger run one after the other: the second waits for the adapter's lock and reads what the first adopted") {
    val f=new PgLedger
    def begin(manifest: EmbeddingManifest,at: Instant)(c: Connection): (Option[AdoptedManifest],AdoptedManifest) = {
      PostgresRetrieval.migrate(c)
      val ledger=f.ledger.on(c); val saved=ledger.current
      (saved,ledger.adopt(Adoption.decide(saved,Right(manifest)).manifest,Reported,at))
    }
    val ((nothing,one),(saved,two))=interleave(begin(first,start))(begin(second,start.plusSeconds(1)))
    assertEquals((nothing,saved),(None,Some(one)))
    assertEquals(tx(c => f.ledger.on(c).history(ManifestLedger.MaxHistory)),List(two,one))
  }
  test("ML: under repeatable read and under serializable a transaction that adopts after another committed an adoption it does not read fails by the table's key, and nothing of it exists") {
    List(Connection.TRANSACTION_REPEATABLE_READ,Connection.TRANSACTION_SERIALIZABLE).foreach { isolation =>
      val f=new PgLedger
      Using.resource(connection()) { late =>
        late.setAutoCommit(false); late.setTransactionIsolation(isolation)
        // Its state is from here on that of this read.
        assertEquals(f.ledger.on(late).current,None)
        val one=f.adopt(first,Reported,start)
        val failure=intercept[SQLException](f.ledger.on(late).adopt(second,Reported,start.plusSeconds(1)))
        assertEquals(failure.getSQLState,UniqueViolation)
        late.rollback()
        assertEquals(tx(c => f.ledger.on(c).history(ManifestLedger.MaxHistory)),List(one))
      }
    }
  }
  test("ML: PostgreSQL keeps a time from 4713 BC to 294276 AD; an adoption at a time outside is invalid and nothing is written, and a manifest of the current adoption's id is answered whatever the time") {
    val f=new PgLedger
    val (earliest,latest)=(Instant.parse("-4712-01-01T00:00:00Z"),Instant.parse("+294276-12-31T23:59:59.999999Z"))
    val one=f.adopt(first,Reported,earliest); val two=f.adopt(second,Reported,latest.plusNanos(999))
    assertEquals((one.adoptedAt,two.adoptedAt),(earliest,latest))
    val outside=List(earliest.minusNanos(1),latest.plusNanos(1000),Instant.MIN,Instant.MAX)
    outside.foreach(at => assertEquals(refusal(intercept[RetrievalError](f.adopt(revision(3),Reported,at))),"invalid",at.toString))
    outside.foreach(at => assertEquals(f.adopt(second,Reported,at),two,at.toString))
    assertEquals(tx(c => f.ledger.on(c).history(ManifestLedger.MaxHistory)),List(two,one))
    assertEquals(f.rows.map(_._5),List(earliest,latest))
  }
  /** SQLSTATE `unique_violation`. */
  private val UniqueViolation = "23505"

  test("ML: a row that the ledger did not write fails every call that reads it; it is neither left out nor rewritten") {
    val valid=first.json.noSpaces; val unbounded=first.copy(space=first.space.copy(dimensions=3))
    val noManifest="retrieval invariant: a row of the manifest ledger holds no valid manifest"
    List[(String,String,String,String)](
      (first.id,"{","reported",noManifest),
      (first.id,"[]","reported",noManifest),
      (first.id,valid.replace(EmbeddingManifest.Format,"embedding-manifest-v0"),"reported",noManifest),
      (unbounded.id,unbounded.json.noSpaces,"reported",noManifest),
      (second.id,valid,"reported","retrieval invariant: a row of the manifest ledger names another id than its document's"),
      (first.id,valid,"Reported","retrieval invariant: a row of the manifest ledger names no known source")
    ).foreach { (id,document,source,message) =>
      val f=new PgLedger; f.adopt(revision(7),Reported,start)
      f.insert(2L,id,document,source,start.plusSeconds(1))
      val before=f.rows
      List[ManifestLedger => Any](_.current,_.adopt(revision(8),Reported,start.plusSeconds(2)),_.history(1),_.history(ManifestLedger.MaxHistory)).foreach { call =>
        assertEquals(intercept[IllegalStateException](tx(c => call(f.ledger.on(c)))).getMessage,message)
      }
      assertEquals(f.rows,before)
      // Behind a later adoption it fails the call that reaches it, and no other.
      f.insert(3L,second.id,second.json.noSpaces,"declared",start.plusSeconds(3))
      val last=AdoptedManifest(second,Declared,start.plusSeconds(3))
      assertEquals(tx(c => (f.ledger.on(c).current,f.ledger.on(c).history(1))),(Some(last),List(last)))
      assertEquals(intercept[IllegalStateException](tx(c => f.ledger.on(c).history(2))).getMessage,message)
      val next=f.adopt(revision(8),Reported,start.plusSeconds(4))
      assertEquals(tx(c => f.ledger.on(c).history(2)),List(next,last))
      assertEquals(f.rows.take(2),before)
    }
  }
}

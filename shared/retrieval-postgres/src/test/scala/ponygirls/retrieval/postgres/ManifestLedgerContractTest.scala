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

/** PostgreSQL through `PostgresManifestLedger` on the adapter's own table: the owned test database with the adapter's
  * migrations and no index, a connection and a transaction for each unit of work. */
private[postgres] object PostgresLedgerBackend extends LedgerBackend {
  def ledger(namespace: String): ManifestLedgerStore = {
    PostgresBackend.tx(PostgresRetrieval.migrate)
    new PostgresManifestLedger(PostgresManifestLedger.AdapterTable,namespace).units(new RetrievalTransactions {
      def transaction[A](run: Connection => A): IO[A] = IO.uncancelable(_ => IO.blocking(PostgresBackend.tx(run)))
    })
  }
}
/** PostgreSQL through `PostgresManifestLedger` on a table of the caller's own, as a service without the adapter's
  * tables keeps its ledger: a schema of its own in the owned test database, which holds one table, created by the
  * statement the ledger offers for its name, and nothing else. The transactions of its units resolve names in that
  * schema alone, so no table of the adapter is within their reach. */
private[postgres] final class OwnTableBackend extends LedgerBackend {
  val schema="ledger_own_"+UUID.randomUUID().toString.replace("-","")
  val table="ch_embedding_manifests"
  def tx[A](run: Connection => A): A = PostgresBackend.tx { c => Jdbc.exec(c,s"SET LOCAL search_path TO $schema"); run(c) }
  PostgresBackend.tx(c => Jdbc.exec(c,s"CREATE SCHEMA $schema"))
  tx(c => Jdbc.exec(c,PostgresManifestLedger.definition(table)))
  def ledger(namespace: String): ManifestLedgerStore = new PostgresManifestLedger(table,namespace).units(new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = IO.uncancelable(_ => IO.blocking(tx(run)))
  })
  def drop(): Unit = { PostgresBackend.tx(c => Jdbc.exec(c,s"DROP SCHEMA $schema CASCADE")); () }
}
/** The contract on a table of the caller's own, made from the offered definition, with no table of the adapter. */
class PostgresManifestLedgerOwnTableContractTest extends ManifestLedgerContractTest {
  private lazy val own=new OwnTableBackend
  protected def backend(): LedgerBackend = own
  override def afterAll(): Unit = try own.drop() finally super.afterAll()
  test("ML: the table of the offered definition is all that the ledger's units had: their schema holds it and no other table, and the adapter's is not within their reach") {
    assertEquals(own.tx(c => Jdbc.rows(c,"SELECT t.relname FROM pg_class t JOIN pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname=? AND t.relkind='r'",own.schema)(_.getString(1))),List(own.table))
    assertEquals(own.tx(c => Jdbc.one(c,"SELECT to_regclass(?) IS NULL",PostgresManifestLedger.AdapterTable)(_.getBoolean(1))),Some(true))
    assert(own.tx(c => Jdbc.one(c,s"SELECT count(*) FROM ${own.table}")(_.getLong(1))).exists(_>0L))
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

  private val Adapter=PostgresManifestLedger.AdapterTable
  /** A ledger of a namespace of its own on the adapter's table of the migrated test database, with its rows as the
    * table holds them. */
  private final class PgLedger {
    val ledger=new PostgresManifestLedger(Adapter,"controlled-"+UUID.randomUUID().toString)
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
  /** The SHA-256 of each migration's text, as the databases that applied it recorded it: the first three by every
    * release since 2026-11-25, the fourth by the release of the ledger, the fifth (the models' readings,
    * [[PostgresModelReadings]]) by this one. An edit of a migration's text, a space of it included, fails every such
    * database at its next start (`retrieval migration checksum mismatch`). */
  private val applied=List(
    1 -> "93840245f23954261d766b561c564cda4baa66237767c8408a9d9a425bb92b1a",
    2 -> "939f8647a306e192af5986c86d6a4e4f2f6efdc3645a5b03c153b1828f26d206",
    3 -> "4f7cd027aad26b6b11518a28e347afb20aefaff8ac6d3803a58382344e3f1383",
    4 -> "4a67d274c75d2825590c4cad6ead68b0910712e682540ec403ebd8c8d944b32b",
    5 -> "32ec4ad332a8649bf9ffeb5d538033d486bceb6d88d639cdf190c11d6601c052",
    6 -> "fc729f4f5f85a9e2bade9f080b073bf4f602f22b0c243bbe5d9304b44a0a0463",
    7 -> "c094cd9783b752b99f01fe13b5662252fb7e9abf47d7e6740d536d6986c1a02a",
    8 -> "4903ae1eeff9b07fb99c6cd56a0d91fac3f137daa404cfca79c2dedca089d12f",
    9 -> "64b8bbf49dc3021cf658b7b3ed8d71b09e6af84e6ffcefc1425f7785da05629b",
    10 -> "4e4e781aefc753fb54b31330346b6bbef8586c8a24ac502b2cd4d035bfc14c2a")

  test("ML: the text of each migration has the SHA-256 that databases recorded when they applied it, and the migrations are these ten in their order") {
    assertEquals(Schema.migrations.map((version,ddl) => version -> RetrievalChecks.hash(ddl)),applied)
    assertEquals(Schema.migrations.map(_._2),List(Schema.v1,Schema.v2,Schema.v3,Schema.v4,Schema.v5,Schema.v6,Schema.v7,Schema.v8,Schema.v9,Schema.v10))
  }

  test("ML: PostgreSQL keeps a row for each adoption: its place in their order from 1, the manifest's id, its document without spaces, its source and its time") {
    val f=new PgLedger; val declared=second.copy(details=None)
    tx { c => val ledger=f.ledger.on(c); ledger.adopt(first,Reported,start); ledger.adopt(declared,Declared,start.plusNanos(1999)) }
    assertEquals(f.rows,List((1L,first.id,first.json.noSpaces,"reported",start),(2L,declared.id,declared.json.noSpaces,"declared",start.plusNanos(1000))))
    f.adopt(first,Reported,start)
    assertEquals(f.rows.map(row => (row._1,row._2)),List(1L -> first.id,2L -> declared.id,3L -> first.id))
  }
  test("ML: a manifest of the current adoption's id writes nothing: the row keeps its system columns, and the transaction that asked is assigned no id, as one that adopts is") {
    val f=new PgLedger; val held=f.adopt(first,Reported,start)
    def system: List[(String,String)] = tx(c => Jdbc.rows(c,"SELECT xmin::text,ctid::text FROM pony_retrieval_manifests WHERE namespace=? ORDER BY ordinal",Jdbc.key(f.ledger.namespace))(r => (r.getString(1),r.getString(2))))
    // The answer of `adopt` in a transaction of its own, and whether that transaction wrote: PostgreSQL assigns a
    // transaction its id at its first write.
    def adopting(manifest: EmbeddingManifest,source: ManifestSource,at: Instant): (AdoptedManifest,Option[Boolean]) =
      tx(c => (f.ledger.on(c).adopt(manifest,source,at),Jdbc.one(c,"SELECT pg_current_xact_id_if_assigned() IS NOT NULL")(_.getBoolean(1))))
    val before=system
    assertEquals(before.size,1)
    List((first,Reported,start),(first.copy(details=None),Declared,start.plusSeconds(1)),(first.copy(details=Some(details.copy(runtime="another runtime"))),Reported,start.minusSeconds(1))).foreach { (manifest,source,at) =>
      assertEquals(adopting(manifest,source,at),(held,Some(false)))
      assertEquals(system,before)
    }
    assertEquals(adopting(second,Reported,start.plusSeconds(2)),(AdoptedManifest(second,Reported,start.plusSeconds(2)),Some(true)))
    assertEquals(system.take(1),before)
    assertEquals(f.rows.map(row => (row._1,row._2)),List(1L -> first.id,2L -> second.id))
  }
  test("ML: the ledger is never pruned: after more adoptions than a history may ask, of two manifests in turn, every one has its row, and a history is the newest of them") {
    val f=new PgLedger; val Adoptions=ManifestLedger.MaxHistory+3; val InTransaction=100
    def turn(n: Int): EmbeddingManifest = if(n%2==1) first else second
    val adopted=(1 to Adoptions).toList.grouped(InTransaction).flatMap(group => tx(c => group.map(n => f.ledger.on(c).adopt(turn(n),Reported,start.plusSeconds(n))))).toList
    assertEquals(adopted,(1 to Adoptions).toList.map(n => AdoptedManifest(turn(n),Reported,start.plusSeconds(n))))
    assertEquals(tx(c => Jdbc.one(c,"SELECT count(*),min(ordinal),max(ordinal) FROM pony_retrieval_manifests WHERE namespace=?",Jdbc.key(f.ledger.namespace))(r => (r.getLong(1),r.getLong(2),r.getLong(3)))),Some((Adoptions.toLong,1L,Adoptions.toLong)))
    assertEquals(f.rows.map(row => (row._1,row._2)),(1 to Adoptions).toList.map(n => n.toLong -> turn(n).id))
    assertEquals(tx(c => (f.ledger.on(c).current,f.ledger.on(c).history(ManifestLedger.MaxHistory))),(adopted.lastOption,adopted.reverse.take(ManifestLedger.MaxHistory)))
  }
  test("ML: a database that an earlier release initialized gets the ledger's table at its next start, by the migrations without an index or by an index's initialize; what it held stays, and a later start changes nothing") {
    val index=new PostgresRetrieval("controlled-earlier",Some(profile))
    val ledger=new PostgresManifestLedger(Adapter,index.namespace)
    val fresh=new PostgresRetrieval("no-legacy-rows",Some(profile))
    List[Connection => Unit](PostgresRetrieval.migrate,fresh.initialize).foreach { next =>
      inSchema { s =>
        s.tx { c =>
          // What the release before the ledger left: its three migrations applied, each recorded with the digest that
          // release computed (not with what this source gives), and a source.
          Jdbc.exec(c,"CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
          List(Schema.v1,Schema.v2,Schema.v3).zip(applied).foreach { case (ddl,(version,digest)) =>
            Using.resource(c.createStatement())(_.execute(ddl))
            Jdbc.exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",version,digest)
          }
          LegacyLexicalFixture.plant(c,index.namespace)
        }
        assertEquals((s.migrations,s.tables.contains("pony_retrieval_manifests")),(applied.take(3),false))
        s.tx(next)
        assertEquals((s.migrations,s.tables.contains("pony_retrieval_manifests")),(applied,true))
        assertEquals(s.tx(c => ledger.on(c).current),None)
        val adopted=s.tx(c => ledger.on(c).adopt(first,Reported,start))
        s.tx(PostgresRetrieval.migrate); s.tx(fresh.initialize)
        assertEquals(s.migrations,applied)
        assertEquals(s.tx(c => ledger.on(c).history(ManifestLedger.MaxHistory)),List(adopted))
        assertEquals(s.tx(c => LegacyLexicalFixture.body(c,index.namespace)),"alpha")
        assertEquals(intercept[RetrievalError](s.tx(index.initialize)).code,"config")
        assertEquals(intercept[RetrievalError](s.tx(c => index.search(c,query(RetrievalMode.Lexical),None))).code,"config")
      }
    }
  }
  test("ML: a start in one transaction of a database without the adapter's tables: the migrations, the ledger read and the adoption, then the index of the adopted manifest's profile; rolled back, nothing of it exists") {
    inSchema { s =>
      val ledger=new PostgresManifestLedger(Adapter,"controlled-start")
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
      assertEquals(refusal(intercept[RetrievalError](new PostgresManifestLedger(Adapter,namespace))),"invalid")
    }
  }

  test("ML: a table's name is a plain identifier, lower-case letters, digits and underscores, no digit first, at most 63 bytes, else config, for a ledger and for the definition alike; the definition for the adapter's table is the statement of its migration") {
    val refusedNames=List("","1table","Table","ch_Manifests","ch-manifests","ch.manifests","public.ch_manifests","ch manifests","ch_manifests;","\"ch_manifests\"","ch_manifests--","tabl\u00e9","t"*(PostgresManifestLedger.MaxTableBytes+1))
    refusedNames.foreach { name =>
      assertEquals(refusal(intercept[RetrievalError](new PostgresManifestLedger(name,"controlled"))),"config",name)
      assertEquals(refusal(intercept[RetrievalError](PostgresManifestLedger.definition(name))),"config",name)
    }
    List("t","_","_1","ch_embedding_manifests","t"*PostgresManifestLedger.MaxTableBytes).foreach { name =>
      assertEquals(new PostgresManifestLedger(name,"controlled").table,name)
      assert(PostgresManifestLedger.definition(name).startsWith(s"CREATE TABLE $name("),name)
    }
    assertEquals("\n"+PostgresManifestLedger.definition(Adapter)+"\n",Schema.v4)
    assertEquals(PostgresManifestLedger.definition("ch_embedding_manifests"),Schema.v4.trim.replace(Adapter,"ch_embedding_manifests"))
  }
  /** `objsubid` of an advisory lock of two keys in `pg_locks`. */
  private val TwoKeys = 2
  test("ML: ledgers of two tables, and of two namespaces of one table, keep adoptions of their own and do not wait for each other; a ledger's lock is the advisory lock of two keys that its table's name and its namespace give") {
    val other="controlled_manifests_"+UUID.randomUUID().toString.replace("-","")
    tx(PostgresRetrieval.migrate)
    tx(c => Jdbc.exec(c,PostgresManifestLedger.definition(other)))
    try {
      val namespace="controlled-"+UUID.randomUUID().toString
      val here=new PostgresManifestLedger(Adapter,namespace)
      val (there,beside)=(new PostgresManifestLedger(other,namespace),new PostgresManifestLedger(Adapter,namespace+"-beside"))
      def locks(c: Connection): List[(Long,Long,Int)] =
        Jdbc.rows(c,"SELECT classid::bigint,objid::bigint,objsubid FROM pg_locks WHERE locktype='advisory' AND pid=pg_backend_pid()")(r => (r.getLong(1),r.getLong(2),r.getInt(3)))
      // The second key as `pg_locks` shows it, without a sign.
      def lockOf(c: Connection,ledger: PostgresManifestLedger): (Long,Long,Int) =
        (PostgresManifestLedger.AdoptionLockClass.toLong,Jdbc.one(c,"SELECT hashtext(?)::bigint & 4294967295",ledger.table+":"+Jdbc.key(ledger.namespace))(_.getLong(1)).get,TwoKeys)
      def held(ledger: PostgresManifestLedger): List[AdoptedManifest] = tx(c => ledger.on(c).history(ManifestLedger.MaxHistory))
      Using.resource(connection()) { holder =>
        holder.setAutoCommit(false)
        val one=here.on(holder).adopt(first,Reported,start)
        assertEquals(locks(holder),List(lockOf(holder,here)))
        assertEquals(List(here,there,beside).map(lockOf(holder,_)).distinct.size,3)
        // That transaction is open and holds its lock: the other table and the other namespace are adopted in at once.
        val two=tx(c => there.on(c).adopt(second,Declared,start.plusSeconds(1)))
        val three=tx(c => beside.on(c).adopt(revision(3),Reported,start.plusSeconds(2)))
        assertEquals((held(here),held(there),held(beside)),(Nil,List(two),List(three)))
        holder.commit()
        assertEquals((held(here),held(there),held(beside)),(List(one),List(two),List(three)))
      }
      assertEquals(tx(c => Jdbc.rows(c,s"SELECT namespace,ordinal,id FROM $other")(r => (r.getString(1),r.getLong(2),r.getString(3)))),List((Jdbc.key(namespace),1L,second.id)))
    } finally tx(c => Jdbc.exec(c,s"DROP TABLE $other"))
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
  /** SQLSTATE `unique_violation`. */
  private val UniqueViolation = "23505"

  test("ML: a row that the ledger did not write fails every call that reads it; it is neither left out nor rewritten") {
    val valid=first.json.noSpaces; val unbounded=first.copy(space=first.space.copy(dimensions=3))
    val noManifest="retrieval invariant: a row of the manifest ledger holds no valid manifest"
    val otherText="retrieval invariant: a row of the manifest ledger holds a text that is not its manifest's document"
    List[(String,String,String,String)](
      (first.id,"{","reported",noManifest),
      (first.id,"[]","reported",noManifest),
      (first.id,valid.replace(EmbeddingManifest.Format,"embedding-manifest-v0"),"reported",noManifest),
      (first.id,valid+" "*EmbeddingManifest.MaxBytes,"reported",noManifest),
      // Texts that a reader of JSON takes for the manifest of the id, and that are not its document: a member stated
      // twice (the reader keeps the last), spaces, and details stated as null.
      (first.id,"{\"format\":\"not-an-embedding-manifest\","+valid.drop(1),"reported",otherText),
      (first.id,first.json.spaces2,"reported",otherText),
      (first.id,first.copy(details=None).json.noSpaces.dropRight(1)+",\"details\":null}","reported",otherText),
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

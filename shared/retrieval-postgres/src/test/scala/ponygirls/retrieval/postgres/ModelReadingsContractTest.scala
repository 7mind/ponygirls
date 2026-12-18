package ponygirls.retrieval.postgres

import cats.effect.{Deferred,IO,Resource}
import cats.effect.unsafe.IORuntime
import distage.{DIKey,ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import ponygirls.testkit.{BackendSpec,CatsFixture}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.sql.{Connection,DriverManager,PreparedStatement,SQLException}
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean,AtomicReference}
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL through `PostgresModelReadings`: a connection and a transaction of the owned test database for each
  * unit of work, an expiry of three minutes or hours a call, and rows that the port did not write put into the
  * tables as they are. */
private[postgres] abstract class PgReadingsBackend extends ReadingsBackend {
  def tables: PostgresModelReadings.Tables
  def tx[A](run: Connection => A): A
  val Part=3
  def readings(namespace: String): PostgresModelReadings = new PostgresModelReadings(tables,namespace,Part,Part)
  val transactions: RetrievalTransactions = new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = IO.uncancelable(_ => IO.blocking(tx(run)))
  }
  def store(namespace: String): ModelReadingsStore = readings(namespace).units(transactions)
  def expiryPart: Option[Int] = Some(Part)
  def plant(namespace: String,writer: String,minute: Long,row: PlantedRow): Boolean = {
    import ReadingsFixtures.{completed,waited}
    val (series,value,total,buckets)=row match {
      case PlantedRow.AnotherSeries => ("embedding/documents/unknown",1L,0L,"{}")
      case PlantedRow.NegativeNumber => (completed.name,-1L,0L,"{}")
      case PlantedRow.CountsOnCounter => (completed.name,1L,0L,"{1}")
      case PlantedRow.MoreCountsThanBounds => (waited.name,1L,5L,(Vector.fill(DurationBounds.counts)(0L):+1L).mkString("{",",","}"))
    }
    tx(c => Jdbc.exec(c,s"INSERT INTO ${tables.minutes}(namespace,minute,writer,series,value,total,buckets) VALUES(?,?,?,?,?,?,?::bigint[])",Jdbc.key(namespace),minute,writer,series,value,total,buckets))
    true
  }
  def plantIndex(namespace: String,adoption: AdoptionKey,minute: Long): Unit = {
    tx(c => Jdbc.exec(c,s"INSERT INTO ${tables.adoptions}(namespace,id,adopted_at,minute,sources,embedded,pending,failed) VALUES(?,?,?,?,1,-1,0,0)",Jdbc.key(namespace),adoption.manifestId,adoption.adoptedAt,minute))
    ()
  }
}
/** On the adapter's own tables: the owned test database with the adapter's migrations. */
private[postgres] object AdapterReadingsBackend extends PgReadingsBackend {
  val tables=PostgresModelReadings.AdapterTables
  def tx[A](run: Connection => A): A = PostgresBackend.tx(run)
  override def store(namespace: String): ModelReadingsStore = { tx(PostgresRetrieval.migrate); super.store(namespace) }
}
/** On tables of the caller's own, as a service without the adapter's tables keeps its readings: a schema of its own
  * in the owned test database, which holds the three tables of the offered definition and nothing else. The
  * transactions of its units resolve names in that schema alone. */
private[postgres] final class OwnReadingsBackend extends PgReadingsBackend {
  val schema="readings_own_"+UUID.randomUUID().toString.replace("-","")
  val tables=PostgresModelReadings.Tables("ch_model_minutes","ch_model_hours","ch_model_adoptions")
  def tx[A](run: Connection => A): A = PostgresBackend.tx { c => Jdbc.exec(c,s"SET LOCAL search_path TO $schema"); run(c) }
  PostgresBackend.tx(c => Jdbc.exec(c,s"CREATE SCHEMA $schema"))
  def createTables(): Unit = { tx(c => Using.resource(c.createStatement())(_.execute(PostgresModelReadings.definition(tables)))); () }
  def drop(): Unit = { PostgresBackend.tx(c => Jdbc.exec(c,s"DROP SCHEMA $schema CASCADE")); () }
}
private[postgres] object OwnReadingsBackend extends ModuleDef {
  make[Resource[IO,OwnReadingsBackend]].tagged(Repo.Prod).fromValue(
    Resource.make(IO.blocking(new OwnReadingsBackend))(own => IO.blocking(own.drop()))
      .evalTap(own => IO.blocking(own.createTables())))
  make[OwnReadingsBackend].tagged(Repo.Prod).fromResource { (schemas: Resource[IO,OwnReadingsBackend],cats: CatsFixture) =>
    cats.managed(schemas)
  }
}
private[postgres] trait OnAdapterReadings extends BackendSpec {
  protected def repo = Repo.Prod
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[PgReadingsBackend].tagged(Repo.Prod).fromValue(AdapterReadingsBackend)
      make[ReadingsSource].tagged(Repo.Prod).from((backend: PgReadingsBackend) => ReadingsSource(() => backend))
    })
  }
}
/** The contract on tables of the caller's own, made from the offered definition, with no table of the adapter. */
final class PostgresModelReadingsOwnTablesContractTest extends ModelReadingsContractTest {
  protected def repo = Repo.Prod
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(memoizationRoots=base.memoizationRoots + DIKey[OwnReadingsBackend],moduleOverrides=base.moduleOverrides ++ OwnReadingsBackend ++ new ModuleDef {
      make[ReadingsSource].tagged(Repo.Prod).from((own: OwnReadingsBackend) => ReadingsSource(() => own))
    })
  }
  "MR: the tables of the offered definition are all that the units had: their schema holds the three and no other table, and the adapter's are not within their reach" in {
    (source: ReadingsSource,own: OwnReadingsBackend,runtime: IORuntime,cats: CatsFixture) => cats.run(IO.interruptible {
      import ReadingsFixtures.*
      // Prove the contract's source writes to these tables independently of the suite's other namespaces.
      val f=open(source.open(),runtime)
      f.record(first,minute,count(1))
      assertEquals(own.tx(c => Jdbc.rows(c,"SELECT t.relname FROM pg_class t JOIN pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname=? AND t.relkind='r' ORDER BY t.relname",own.schema)(_.getString(1))),
        List("ch_model_adoptions","ch_model_hours","ch_model_minutes"))
      assertEquals(own.tx(c => Jdbc.one(c,"SELECT to_regclass(?) IS NULL",PostgresModelReadings.AdapterTables.minutes)(_.getBoolean(1))),Some(true))
      assert(own.tx(c => Jdbc.one(c,s"SELECT count(*) FROM ${own.tables.minutes}")(_.getLong(1))).exists(_>0L))
      assertEquals(own.tx(c => Jdbc.one(c,s"SELECT value FROM ${own.tables.minutes} WHERE namespace=? AND writer=? AND minute=? AND series=?",
        Jdbc.key(f.namespace),first,minute,completed.name)(_.getLong(1))),Some(1L))
    }.timeout(caseBound))
  }
}

/** Beside the contract, what only PostgreSQL has: the tables and their rows, the adapter's migration, the statement
  * timeout of a read, transactions that wait for each other, and rows of an hour that the store did not write. */
final class PostgresModelReadingsContractTest extends ModelReadingsContractTest with OnAdapterReadings {
  import ControlledFixtures.refusal
  import ReadingsFixtures.*
  import Aggregate.{Count,Covered,Level,Peak,Spread}
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(moduleOverrides=base.moduleOverrides ++ OwnReadingsBackend)
  }
  private def pgCase(name: String)(body: (PgReadingsBackend,IORuntime) ?=> Unit): Unit = name in {
    (backend: PgReadingsBackend,runtime: IORuntime,cats: CatsFixture) => cats.run(IO.interruptible(body(using backend,runtime)).timeout(caseBound))
  }
  private def ownCase(name: String)(body: IORuntime ?=> OwnReadingsBackend => Unit): Unit = name in {
    (schemas: Resource[IO,OwnReadingsBackend],runtime: IORuntime,cats: CatsFixture) =>
      val checked=schemas.use(own => IO.interruptible(body(using runtime)(own)))
      // Release masks cancellation. Observe a timeout that arrived during the drop before reporting success.
      cats.run((checked *> IO.cede).timeout(caseBound))
  }
  private def Adapter(using backend: PgReadingsBackend): PostgresModelReadings.Tables = backend.tables
  private def tx[A](run: Connection => A)(using backend: PgReadingsBackend): A = backend.tx(run)
  private def connection(): Connection = DriverManager.getConnection(PostgresBackend.url,"postgres","")
  private def refused[A](run: => A): String = refusal(intercept[RetrievalError](run))
  /** Readings of a namespace of its own on the adapter's tables of the migrated test database, with the store's own
    * bounds of an expiry. */
  private final class Pg(using PgReadingsBackend) {
    tx(PostgresRetrieval.migrate)
    val readings=new PostgresModelReadings(Adapter,"controlled-"+UUID.randomUUID().toString)
    val ns=Jdbc.key(readings.namespace)
    def unit[A](work: ModelReadings => A): A = tx(c => work(readings.on(c)))
    def minutes: List[(Long,String,String,Long,Long,String)] = tx(c => Jdbc.rows(c,s"SELECT minute,writer,series,value,total,buckets::text FROM ${Adapter.minutes} WHERE namespace=? ORDER BY minute,writer,series",ns)(r =>
      (r.getLong(1),r.getString(2),r.getString(3),r.getLong(4),r.getLong(5),r.getString(6))))
    def hours: List[(Long,String,Long,Long,Int,Long,String)] = tx(c => Jdbc.rows(c,s"SELECT hour,series,value,greatest,minutes,total,buckets::text FROM ${Adapter.hours} WHERE namespace=? ORDER BY hour,series",ns)(r =>
      (r.getLong(1),r.getString(2),r.getLong(3),r.getLong(4),r.getInt(5),r.getLong(6),r.getString(7))))
    def plantHour(at: Long,series: String,value: Long,greatest: Long,covered: Int,total: Long,buckets: String): Unit = {
      tx(c => Jdbc.exec(c,s"INSERT INTO ${Adapter.hours}(namespace,hour,series,value,greatest,minutes,total,buckets) VALUES(?,?,?,?,?,?,?,?::bigint[])",ns,at,series,value,greatest,covered,total,buckets)); ()
    }
  }
  /** A schema of its own, first on the search path of its transactions and dropped afterwards. */
  private final class Scoped(schema: String)(using backend: PgReadingsBackend) {
    def tx[A](run: Connection => A): A = backend.tx { c => Jdbc.exec(c,s"SET LOCAL search_path TO $schema,public"); run(c) }
    def tables: List[String] = tx(c => Jdbc.rows(c,"SELECT t.relname FROM pg_class t JOIN pg_namespace n ON n.oid=t.relnamespace WHERE n.nspname=? AND t.relkind='r' ORDER BY t.relname",schema)(_.getString(1)))
    def versions: List[Int] = tx(c => Jdbc.rows(c,"SELECT version FROM pony_retrieval_migrations ORDER BY version")(_.getInt(1)))
  }
  private def inSchema[A](body: Scoped => A)(using PgReadingsBackend): A = {
    // The vector extension is in `public` before a schema comes first on a search path, and stays when that schema is dropped.
    tx(PostgresRetrieval.migrate)
    val schema="retrieval_readings_"+UUID.randomUUID().toString.replace("-","")
    tx(c => Jdbc.exec(c,s"CREATE SCHEMA $schema"))
    try body(new Scoped(schema)) finally tx(c => Jdbc.exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

  pgCase("MR: the store's own values: an expiry forgets sixty minutes or twenty-four hours a call; a settling's lock is of a class of its own") {
    assertEquals((PostgresModelReadings.ExpiryMinutesACall,PostgresModelReadings.ExpiryHoursACall),(60,24))
    assert(PostgresModelReadings.SettleLockClass!=PostgresManifestLedger.AdoptionLockClass)
    assertEquals(Adapter,PostgresModelReadings.Tables("pony_retrieval_model_minutes","pony_retrieval_model_hours","pony_retrieval_model_adoptions"))
  }
  pgCase("MR: the names of the tables are three plain identifiers that differ, else config, for a store and for the definition alike; the definition for the adapter's tables is, letter for letter, the adapter's fifth migration") {
    def tables(minutes: String): PostgresModelReadings.Tables = PostgresModelReadings.Tables(minutes,"ch_model_hours","ch_model_adoptions")
    val refusedNames=List("","1table","Table","ch-minutes","ch.minutes","public.ch_minutes","ch minutes","ch_minutes;","\"ch_minutes\"","ch_minutes--","tabl\u00e9","t"*(PostgresManifestLedger.MaxTableBytes+1),"ch_model_hours")
    refusedNames.foreach { name =>
      assertEquals(refused(new PostgresModelReadings(tables(name),"controlled")),"config",name)
      assertEquals(refused(PostgresModelReadings.definition(tables(name))),"config",name)
    }
    List("t","_","_1","ch_model_minutes","t"*PostgresManifestLedger.MaxTableBytes).foreach { name =>
      assertEquals(new PostgresModelReadings(tables(name),"controlled").tables.minutes,name)
      assert(PostgresModelReadings.definition(tables(name)).startsWith(s"CREATE TABLE $name("),name)
    }
    List("","n"*129,"with\u0000nul").foreach(namespace => assertEquals(refused(new PostgresModelReadings(Adapter,namespace)),"invalid"))
    assertEquals("\n"+PostgresModelReadings.definition(Adapter)+"\n",Schema.v5)
    val own=PostgresModelReadings.Tables("ch_model_minutes","ch_model_hours","ch_model_adoptions")
    assertEquals(PostgresModelReadings.definition(own),Schema.v5.trim.replace("pony_retrieval_model_","ch_model_"))
  }
  pgCase("MR: a database that an earlier release initialized gets the three tables at its next start, by the migrations without an index or by an index's initialize; what it held stays, and a later start changes nothing") {
    import ControlledFixtures.{profile,query,source}
    val index=new PostgresRetrieval("controlled-earlier",Some(profile))
    val readings=new PostgresModelReadings(Adapter,index.namespace)
    val added=List(Adapter.adoptions,Adapter.hours,Adapter.minutes)
    val fresh=new PostgresRetrieval("no-legacy-rows",Some(profile))
    List[Connection => Unit](PostgresRetrieval.migrate,fresh.initialize).foreach { next =>
      inSchema { s =>
        s.tx { c =>
          // What the release before the readings left: its four migrations applied and recorded, and a source.
          Jdbc.exec(c,"CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
          Schema.migrations.take(4).foreach { (version,ddl) =>
            Using.resource(c.createStatement())(_.execute(ddl))
            Jdbc.exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",version,RetrievalChecks.hash(ddl))
          }
          LegacyLexicalFixture.plant(c,index.namespace)
        }
        assertEquals((s.versions,s.tables.filter(added.contains)),(List(1,2,3,4),Nil))
        s.tx(next)
        assertEquals((s.versions,s.tables.filter(added.contains)),(PostgresRetrieval.migrationVersions,added))
        s.tx(c => readings.on(c).record(first,minute,List(count(3))))
        s.tx(PostgresRetrieval.migrate); s.tx(fresh.initialize)
        assertEquals(s.versions,PostgresRetrieval.migrationVersions)
        assertEquals(s.tx(c => readings.on(c).read(minute,minute+1,1)),List(point(minute,completed,Count(3))))
        assertEquals(s.tx(c => LegacyLexicalFixture.body(c,index.namespace)),"alpha")
        assertEquals(intercept[RetrievalError](s.tx(index.initialize)).code,"config")
        assertEquals(intercept[RetrievalError](s.tx(c => index.search(c,query(RetrievalMode.Lexical),None))).code,"config")
      }
    }
  }
  pgCase("MR: every call needs the caller's transaction: a connection in autocommit is config, and nothing is stored") {
    val f=new Pg
    Using.resource(connection()) { c =>
      val readings=f.readings.on(c)
      List[() => Any](() => readings.record(first,minute,List(count(1))),() => readings.recordIndex(modelA,minute,state(1)),() => readings.read(minute,minute+1,1),
        () => readings.readHours(hour,hour+1,1),() => readings.lastIndex(List(modelA)),() => readings.settle(hour),() => readings.expireMinutes(minute),() => readings.expireHours(hour))
        .foreach(call => assertEquals(refused(call()),"config"))
    }
    assertEquals((f.minutes,f.hours),(Nil,Nil))
  }
  pgCase("MR: what the port refuses as invalid is refused before any statement: a store whose tables do not exist answers invalid, where a call that is valid fails by the database") {
    val absent=new PostgresModelReadings(PostgresModelReadings.Tables("controlled_absent_minutes","controlled_absent_hours","controlled_absent_adoptions"),"controlled")
    def on[A](work: ModelReadings => A): A = tx(c => work(absent.on(c)))
    List[ModelReadings => Any](_.record("short",minute,List(count(1))),_.record(first,minute,Nil),_.record(first,minute,List(Reading(completed,-1L,0L,Vector.empty))),
      _.recordIndex(AdoptionKey("a"*63,adoptedAt),minute,state(1)),_.recordIndex(modelA,minute,IndexState(-1,0,0,0)),_.read(minute,minute+3,2),_.readHours(hour+1,hour,1),
      _.lastIndex(List(modelA,modelA)),_.settle(ModelReadings.LastHour+1),_.expireMinutes(ModelReadings.FirstMinute-1),_.expireHours(ModelReadings.LastHour+2))
      .foreach(call => assertEquals(refused(on(call)),"invalid"))
    // A range of no point, and a read of no adoption, are answered without a statement.
    assertEquals((on(_.read(minute,minute,1)),on(_.readHours(hour,hour,1)),on(_.lastIndex(Nil))),(Nil,Nil,Nil))
    List[ModelReadings => Any](_.record(first,minute,List(count(1))),_.read(minute,minute+1,1),_.readHours(hour,hour+1,1),_.settle(hour),_.expireMinutes(minute),_.expireHours(hour),
      _.recordIndex(modelA,minute,state(1)),_.lastIndex(List(modelA))).foreach(call => assertEquals(intercept[SQLException](on(call)).getSQLState,UndefinedTable))
  }
  /** SQLSTATE `undefined_table`. */
  private val UndefinedTable = "42P01"

  pgCase("MR: PostgreSQL keeps a row for each minute, writer and series, and for each settled hour and series a row whose every number has a column of its own; a reading of the index under an adoption is one row") {
    val f=new Pg
    val histogram=Reading(waited,3L,7000L,Vector(1L,0L,2L))
    f.unit { readings =>
      readings.record(second,minute,List(count(5),Reading.of(inFlight,2),Reading.of(indexPending,40),Reading.of(recorded,60),histogram))
      readings.record(first,minute+1,List(count(7),Reading.of(inFlight,9),Reading.of(indexPending,30),Reading.of(recorded,45)))
      readings.recordIndex(modelA,minute+1,IndexState(50,40,7,3))
      readings.settle(hour)
    }
    assertEquals(f.minutes,List(
      (minute,second,completed.name,5L,0L,"{}"),(minute,second,inFlight.name,2L,0L,"{}"),(minute,second,waited.name,3L,7000L,"{1,0,2}"),(minute,second,indexPending.name,40L,0L,"{}"),(minute,second,recorded.name,60L,0L,"{}"),
      (minute+1,first,completed.name,7L,0L,"{}"),(minute+1,first,inFlight.name,9L,0L,"{}"),(minute+1,first,indexPending.name,30L,0L,"{}"),(minute+1,first,recorded.name,45L,0L,"{}")).sortBy(row => (row._1,row._2,row._3)))
    // A counter's sum, a gauge's greatest, the store's last reading beside its greatest, a histogram, the presence's seconds beside its minutes.
    assertEquals(f.hours,List(
      (hour,completed.name,12L,0L,0,0L,"{}"),(hour,inFlight.name,0L,9L,0,0L,"{}"),(hour,waited.name,3L,0L,0,7000L,"{1,0,2}"),(hour,indexPending.name,30L,40L,0,0L,"{}"),(hour,recorded.name,105L,0L,2,0L,"{}")).sortBy(_._2))
    assertEquals(tx(c => Jdbc.rows(c,s"SELECT id,adopted_at,minute,sources,embedded,pending,failed FROM ${Adapter.adoptions} WHERE namespace=?",f.ns)(r =>
      (r.getString(1),r.getObject(2,classOf[OffsetDateTime]).toInstant,r.getLong(3),r.getLong(4),r.getLong(5),r.getLong(6),r.getLong(7)))),List((modelA.manifestId,modelA.adoptedAt,minute+1,50L,40L,7L,3L)))
    assertEquals(f.unit(_.readHours(hour,hour+1,1)),List(point(hour,completed,Count(12)),point(hour,inFlight,Peak(9)),point(hour,waited,Spread(3,7000L,Vector(1,0,2))),point(hour,indexPending,Level(30,40)),point(hour,recorded,Covered(2,105))))
  }
  pgCase("MR: a row of an hour that the store did not write fails the read that meets it: another series, a number below zero, a number in a column its kind does not use, counts that do not add up, a greatest reading below the last; a read of a range without it succeeds") {
    val planted=List[(String,(String,Long,Long,Int,Long,String))](
      "another series" -> ("embedding/documents/unknown",1L,0L,0,0L,"{}"),
      "a counter below zero" -> (completed.name,-1L,0L,0,0L,"{}"),
      "a counter with a greatest" -> (completed.name,1L,1L,0,0L,"{}"),
      "a counter with minutes" -> (completed.name,1L,0L,1,0L,"{}"),
      "a counter with counts" -> (completed.name,1L,0L,0,0L,"{1}"),
      "a gauge of a process with a value" -> (inFlight.name,1L,1L,0,0L,"{}"),
      "a gauge of the store whose greatest is below its last" -> (indexPending.name,5L,4L,0,0L,"{}"),
      "a histogram whose counts do not add up" -> (waited.name,3L,0L,0,10L,"{1,1}"),
      "a histogram whose counts end with a zero" -> (waited.name,1L,0L,0,10L,"{1,0}"),
      "a histogram with more counts than bounds" -> (waited.name,1L,0L,0,10L,(Vector.fill(DurationBounds.counts)(0L):+1L).mkString("{",",","}")),
      "a histogram with a count that is null" -> (waited.name,1L,0L,0,10L,"{1,NULL}"),
      "the presence without a minute" -> (recorded.name,60L,0L,0,0L,"{}"),
      "the presence with more minutes than an hour" -> (recorded.name,60L,0L,ModelReadings.MinutesAnHour+1,0L,"{}"))
    planted.foreach { case (what,(series,value,greatest,covered,total,buckets)) =>
      val f=new Pg
      f.unit { readings => readings.record(first,minute,List(count(1))); readings.settle(hour) }
      f.plantHour(hour+1,series,value,greatest,covered,total,buckets)
      intercept[IllegalStateException](f.unit(_.readHours(hour,hour+2,1)))
      intercept[IllegalStateException](f.unit(_.readHours(hour,hour+2,2)))
      assertEquals(f.unit(_.readHours(hour,hour+1,1)),List(point(hour,completed,Count(1))),what)
    }
    // Numbers that add up beyond a Long are a fault too, not a number that came round.
    val f=new Pg
    f.plantHour(hour,completed.name,Long.MaxValue,0L,0,0L,"{}"); f.plantHour(hour+1,completed.name,Long.MaxValue,0L,0,0L,"{}")
    assertEquals(f.unit(_.readHours(hour,hour+2,1)),List(point(hour,completed,Count(Long.MaxValue)),point(hour+1,completed,Count(Long.MaxValue))))
    intercept[IllegalStateException](f.unit(_.readHours(hour,hour+2,2)))
  }
  pgCase("MR: with the store's own bounds an expiry of a hundred and fifty old minutes takes three calls, of sixty, sixty and thirty minutes, and one of fifty old hours three, of twenty-four, twenty-four and two; no call forgets more than its bound") {
    val f=new Pg
    val (oldMinutes,oldHours)=(150,50)
    f.unit { readings =>
      (0 to oldMinutes).foreach(n => readings.record(first,minute+n,List(count(1),Reading.of(recorded,60))))
      (0 to oldHours).foreach { n => readings.record(second,(hour+10+n)*ModelReadings.MinutesAnHour,List(count(1))); readings.settle(hour+10+n) }
    }
    def minutesLeft: Int = f.minutes.filter(row => row._2==first && row._1<minute+oldMinutes).map(_._1).distinct.size
    def hoursLeft: Int = f.hours.filter(_._1<hour+10+oldHours).map(_._1).distinct.size
    assertEquals(List.fill(3)((f.unit(_.expireMinutes(minute+oldMinutes)),minutesLeft)),List((true,90),(true,30),(false,0)))
    assertEquals(f.unit(_.read(minute+oldMinutes,minute+oldMinutes+1,1)),List(point(minute+oldMinutes,completed,Count(1)),point(minute+oldMinutes,recorded,Covered(1,60))))
    assertEquals(List.fill(3)((f.unit(_.expireHours(hour+10+oldHours)),hoursLeft)),List((true,26),(true,2),(false,0)))
    assertEquals(f.unit(_.readHours(hour+10+oldHours,hour+11+oldHours,1)),List(point(hour+10+oldHours,completed,Count(1))))
  }
  ownCase("MR: a unit that only reads tightens its transaction's statement timeout to its deadline and never loosens it, and a unit that writes leaves it alone; a deadline below a millisecond is config") { own =>
      val shown=new AtomicReference[String]("")
      def store(prepare: Connection => Unit): ModelReadingsStore = own.readings("controlled").units(new RetrievalTransactions {
        def transaction[A](run: Connection => A): IO[A] = IO.blocking(own.tx { c => prepare(c); val out=run(c); shown.set(Jdbc.one(c,"SHOW statement_timeout")(_.getString(1)).get); out })
      })
      def after(run: IO[Any]): String = { run.unsafeRunSync(); shown.get }
      assertEquals(after(store(_ => ()).read(1500.millis)(_.read(minute,minute+1,1))),"1500ms")
      assertEquals(after(store(c => { Jdbc.exec(c,"SET LOCAL statement_timeout=200"); () }).read(1500.millis)(_.read(minute,minute+1,1))),"200ms")
      assertEquals(after(store(c => { Jdbc.exec(c,"SET LOCAL statement_timeout=9000"); () }).read(1500.millis)(_.read(minute,minute+1,1))),"1500ms")
      assertEquals(after(store(_ => ()).unit(_.read(minute,minute+1,1))),"0")
      assertEquals(refused(store(_ => ()).read(999.micros)(_.read(minute,minute+1,1)).unsafeRunSync()),"config")
  }
  ownCase("MR: a read that waits for longer than its deadline is cancelled by the database when the deadline has passed and not before, and nothing of it is answered; once nothing holds it, the same read answers") { own =>
      val store=own.store("controlled")
      store.unit(_.record(first,minute,List(count(1)))).unsafeRunSync()
      val Deadline=300.millis
      Using.resource(connection()) { holder =>
        holder.setAutoCommit(false)
        // Another transaction holds the table: the read waits for it, and its statement's time runs. The database ends
        // that transaction by itself after a minute, so that a read which nothing cancels is answered and fails the
        // case, where it would wait for ever.
        Jdbc.exec(holder,s"SET LOCAL idle_in_transaction_session_timeout=$HolderBackstopMillis")
        Jdbc.exec(holder,s"LOCK TABLE ${own.schema}.${own.tables.minutes} IN ACCESS EXCLUSIVE MODE")
        val began=System.nanoTime()
        val failure=intercept[SQLException](store.read(Deadline)(_.read(minute,minute+1,1)).unsafeRunSync())
        val lasted=(System.nanoTime()-began).nanos
        assertEquals(failure.getSQLState,QueryCancelled)
        assert(lasted>=Deadline,lasted)
        holder.rollback()
      }
      assertEquals(store.read(Deadline)(_.read(minute,minute+1,1)).unsafeRunSync(),List(point(minute,completed,Count(1))))
  }
  /** SQLSTATE `query_canceled`: what PostgreSQL answers a statement that ran out of its statement timeout. */
  private val QueryCancelled = "57014"
  /** How long the transaction that holds the table may stay open: far beyond the deadline the case is about. */
  private val HolderBackstopMillis = 60000

  private def pidOf(c: Connection): Int = Jdbc.one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  /** Waits for an observed state, the second transaction blocked by a lock of the first; it retries no assertion. */
  private def waitBlocked(holder: Int,waiter: Int)(using PgReadingsBackend): IO[Unit] =
    IO.blocking(tx(c => Jdbc.one(c,"SELECT ?=ANY(pg_blocking_pids(?))",holder,waiter)(_.getBoolean(1)).contains(true)))
      .flatMap(blocked => if(blocked) IO.unit else IO.sleep(10.millis) *> waitBlocked(holder,waiter))
  pgCase("MR: of two transactions that settle one hour, the second waits for the first and writes nothing: the hour is what the first made of it, though the second saw a minute more") {
    val f=new Pg
    f.unit(_.record(first,minute,List(count(1))))
    Using.resource(connection()) { holder =>
      holder.setAutoCommit(false)
      f.readings.on(holder).settle(hour)
      // Recorded and committed while the first settling is open: the second settling could read it.
      f.unit(_.record(second,minute+1,List(count(10))))
      val holderPid=pidOf(holder)
      (for {
        pid <- Deferred[IO,Int]
        running <- IO.blocking(tx { c => pid.complete(pidOf(c)).unsafeRunSync(); f.readings.on(c).settle(hour) }).start
        waiter <- pid.get
        _ <- waitBlocked(holderPid,waiter)
        _ <- IO.blocking(holder.commit())
        _ <- running.joinWithNever
      } yield ()).timeout(30.seconds).unsafeRunSync()
    }
    assertEquals(f.hours,List((hour,completed.name,1L,0L,0,0L,"{}")))
    assertEquals(f.unit(_.read(minute,minute+2,2)),List(point(minute,completed,Count(11))))
  }
  /** `c`, but `between` runs once, when the first statement that brings a range together (the first with a
    * `GROUP BY`) has been read and closed: before whatever the store does next on the connection. Where a range
    * were read in more statements than one, the others would come after `between`. Nothing of the store knows of
    * it: the store is given a connection. */
  private def interrupted(c: Connection)(between: () => Unit): Connection = {
    val waiting=new AtomicBoolean(true)
    def passed(target: AnyRef,method: Method,arguments: Array[AnyRef]): AnyRef =
      try method.invoke(target,(if(arguments==null) Array.empty[AnyRef] else arguments)*) catch { case e: InvocationTargetException => throw e.getCause }
    Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,arguments) => passed(c,method,arguments) match {
      case statement: PreparedStatement if method.getName=="prepareStatement" && arguments.headOption.exists(_.toString.contains("GROUP BY")) && waiting.get =>
        Proxy.newProxyInstance(classOf[PreparedStatement].getClassLoader,Array[Class[?]](classOf[PreparedStatement]),(_,of,more) => {
          val answered=passed(statement,of,more)
          if(of.getName=="close" && waiting.compareAndSet(true,false)) between()
          answered
        })
      case other => other
    }).asInstanceOf[Connection]
  }
  pgCase("MR: a read answers one state of the store: a minute of another writer that is committed while a range is being read is in none of the answer's numbers, and a histogram's observations are its counts; the next read has it whole") {
    val f=new Pg
    f.unit(_.record(first,minute,List(spread(2,400))))
    val committed=new AtomicBoolean(false)
    val answered=tx { c =>
      f.readings.on(interrupted(c) { () => f.unit(_.record(second,minute,List(spread(2,600)))); committed.set(true) }).read(minute,minute+1,1)
    }
    assert(committed.get,"the other writer's minute was committed while the range was being read")
    assertEquals(answered,List(point(minute,waited,Spread(1,400,Vector(0,0,1)))))
    assertEquals(f.unit(_.read(minute,minute+1,1)),List(point(minute,waited,Spread(2,1000,Vector(0,0,2)))))
  }
  pgCase("MR: a settling stores of an hour what one state of its minutes held: a minute of another writer that is committed while the hour is being settled is in none of the hour's numbers, and the hours are read afterwards") {
    val f=new Pg
    f.unit(_.record(first,minute,List(spread(2,400))))
    val committed=new AtomicBoolean(false)
    tx { c => f.readings.on(interrupted(c) { () => f.unit(_.record(second,minute+1,List(spread(2,600)))); committed.set(true) }).settle(hour) }
    assert(committed.get,"the other writer's minute was committed while the hour was being settled")
    assertEquals(f.unit(_.readHours(hour,hour+1,1)),List(point(hour,waited,Spread(1,400,Vector(0,0,1)))))
    assertEquals(f.hours,List((hour,waited.name,1L,0L,0,400L,"{0,0,1}")))
  }
  pgCase("MR: a record whose minute another transaction of the writer stored in between is a conflict by the table's key, and leaves nothing of its own") {
    val f=new Pg
    Using.resource(connection()) { holder =>
      holder.setAutoCommit(false)
      f.readings.on(holder).record(first,minute,List(count(1)))
      val holderPid=pidOf(holder)
      val outcome=(for {
        pid <- Deferred[IO,Int]
        // It finds no row of the writer's minute (the first is not committed), and waits at the key of the row it inserts.
        running <- IO.blocking(tx { c => pid.complete(pidOf(c)).unsafeRunSync(); f.readings.on(c).record(first,minute,List(Reading.of(texts,9),count(2))) }).attempt.start
        waiter <- pid.get
        _ <- waitBlocked(holderPid,waiter)
        _ <- IO.blocking(holder.commit())
        answer <- running.joinWithNever
      } yield answer).timeout(30.seconds).unsafeRunSync()
      assertEquals(outcome.left.toOption.map { case error: RetrievalError => refusal(error); case other => throw other },Some("conflict"))
    }
    assertEquals(f.minutes,List((minute,first,completed.name,1L,0L,"{}")))
  }
}

/** The models' answer over the PostgreSQL readings on the adapter's tables: the same answers, the example answers
  * among them, as over the in-memory readings. */
final class PostgresModelsPlaneContract extends ModelsPlaneContract with OnAdapterReadings

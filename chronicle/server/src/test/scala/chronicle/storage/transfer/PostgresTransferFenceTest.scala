package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.transfer.Manifest.*
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.sql.{Connection, DriverManager, SQLException}
import java.util.{Properties, UUID}
import java.util.concurrent.{CountDownLatch, FutureTask, TimeUnit}
import ponygirls.runtime.{JdbcConnectionFactory, StartFailure}
import scala.util.Using

private[transfer] object PostgresTransferFenceFixture {
  def uuid(): UUID = UUID.randomUUID()
  def quote(s: String): String = "\"" + s.replace("\"","\"\"") + "\""
  def digest(s: String): Digest = Digest.hash(s.getBytes(java.nio.charset.StandardCharsets.UTF_8).toVector)
  val stored = PostgresTransferFence.Bindings(Placement.Store,digest("deployment"),digest("account key"),digest("adoption"),digest("policy"))
  def request(placement: Placement = Placement.Store): FreezeRequest = FreezeRequest(FreezeId(uuid()),TargetId(uuid(),"synthetic",Backend.MongoDB),placement)
  def proof(r: Reservation): Verified = Verified(r,NativeHead(r.target,8,Vector(1.toByte)),NativeHead(r.target,9,Vector(2.toByte)))
  def negative(c: Cancelling): Disabled = Disabled(c.frozen.request.id,c.frozen.request.successor,uuid())
  def current(db: Database, bindings: PostgresTransferFence.Bindings = stored): PostgresTransferFence = new PostgresTransferFence(db,bindings)

  final class Fixture(val config: Config, val schema: String, val outside: String, val db: Database) {
    def connection(): Connection = DriverManager.getConnection(config.jdbcUrl,config.databaseUser,PgFixtures.databasePassword)
    def reopened[A](f: PostgresTransferFence => A): A = Using.resource(new Database(config,IndexProfileCatalog.current(config)))(d => f(current(d)))
  }
  /** Separate disposable schemas and an ordinary login in a new database of the marker-validated cluster.
    * Other suites already have an archive in public. The base candidate-index migration can resolve an
    * unqualified DROP into that archive, so this fixture only puts extensions in its own public schema.
    */
  def owned[A](run: Fixture => A): A = {
    PostgresAdapter.required()
    val initial = PgFixtures.config()
    val suffix = uuid().toString.replace("-","")
    val role = s"fence_$suffix"
    val database = s"fence_db_$suffix"
    val schema = s"fence_$suffix"
    val outside = s"Behind $suffix"
    val jdbcUrl = initial.jdbcUrl.take(initial.jdbcUrl.lastIndexOf('/')+1) + database
    def asAdmin[A](url: String)(run: Connection => A): A = Using.resource(DriverManager.getConnection(url,initial.databaseUser,PgFixtures.databasePassword))(run)
    def admin[A](run: Connection => A): A = asAdmin(initial.jdbcUrl)(run)
    admin(c => Sql.exec(c,s"CREATE ROLE $role LOGIN PASSWORD '${PgFixtures.databasePassword}'"))
    try {
      admin(c => Sql.exec(c,s"CREATE DATABASE $database TEMPLATE template0"))
      try {
        asAdmin(jdbcUrl) { c =>
          Sql.exec(c,"CREATE EXTENSION vector")
          Sql.exec(c,"CREATE EXTENSION pg_trgm")
          Sql.exec(c,s"CREATE SCHEMA ${quote(schema)} AUTHORIZATION $role")
          Sql.exec(c,s"CREATE SCHEMA ${quote(outside)} AUTHORIZATION $role")
          Sql.exec(c,s"ALTER ROLE $role IN DATABASE $database SET search_path TO ${quote(schema)},${quote(outside)},public")
          Sql.exec(c,s"ALTER ROLE $role IN DATABASE $database SET statement_timeout TO '1000ms'")
          Sql.exec(c,s"ALTER ROLE $role IN DATABASE $database SET lock_timeout TO '250ms'")
        }
        val config = initial.copy(jdbcUrl=jdbcUrl,databaseUser=role,listenPort=ModelsMountCases.freePort())
        Using.resource(new Database(config,IndexProfileCatalog.current(config)))(db => run(new Fixture(config,schema,outside,db)))
      } finally admin(c => Sql.exec(c,s"DROP DATABASE $database"))
    } finally admin(c => Sql.exec(c,s"DROP ROLE $role"))
  }
  def code(lines: List[String]): Option[String] = lines.iterator.flatMap(_.split(" ").iterator).find(_.startsWith("code=")).map(_.stripPrefix("code="))
}

final class PostgresTransferFenceTest extends munit.FunSuite {
  import PostgresTransferFenceFixture.*

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def refusal(code: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code,code)
  private def guarded(f: PostgresTransferFenceFixture.Fixture, sql: String): Unit = Using.resource(f.connection()) { c =>
    assertEquals(intercept[SQLException](Sql.exec(c,sql)).getSQLState,PostgresTransferFence.GuardState,sql)
  }

  test("an older layout ignores a marked archive behind it on the search path and starts upgrades without replacing application rows") {
    owned { f =>
      f.db.transaction { c =>
        Sql.exec(c,s"CREATE TABLE ${quote(f.outside)}.ch_schema_migrations(version integer PRIMARY KEY)")
        Sql.exec(c,s"INSERT INTO ${quote(f.outside)}.ch_schema_migrations VALUES (?)",PostgresTransferFence.Marker)
        Sql.exec(c,"CREATE TABLE ch_schema_migrations(version integer PRIMARY KEY)")
        Sql.exec(c,"CREATE TABLE survivor(value int)")
        Sql.exec(c,"INSERT INTO survivor VALUES (42)")
      }
      Using.resource(f.connection())(PostgresTransferFence.admit(_,f.config.databaseLimits))
      f.db.initialize()
      val active = run(current(f.db).standing)
      f.db.initialize()
      f.reopened(fence => assertEquals(run(fence.standing),active))
      assertEquals(f.db.transaction(c => Sql.one(c,"SELECT value FROM survivor")(_.getInt(1))),Some(42))
    }
  }

  test("freeze excludes all four statement verbs, including zero-row and stale-snapshot writes, without touching another schema") {
    owned { f =>
      f.db.initialize()
      val sentinel = quote("unexpected \"heap")
      val other = s"${quote(f.outside)}.$sentinel"
      f.db.transaction { c =>
        Sql.exec(c,s"CREATE TABLE $sentinel (value int)")
        Sql.exec(c,s"CREATE TABLE $other (value int)")
        Sql.exec(c,s"INSERT INTO $sentinel VALUES (7)")
      }
      val vectors = f.db.transaction(c => StoredVector.of(c,EmbeddingSpaceDescriptor.from(f.config.embedding).id).get.asInstanceOf[StoredVector.Text].vectors)
      val asked = request()
      val frozen = Using.resource(f.connection()) { stale =>
        stale.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
        stale.setAutoCommit(false)
        // Force a pre-freeze snapshot without taking a lock on a content table.
        Sql.exec(stale,"SELECT count(*) FROM pg_catalog.pg_class")
        val found = run(current(f.db).freeze(asked))
        assertEquals(intercept[SQLException](Sql.exec(stale,s"UPDATE $sentinel SET value=9 WHERE false")).getSQLState,PostgresTransferFence.GuardState)
        stale.rollback()
        found
      }
      f.reopened { fence =>
        assertEquals(run(fence.standing),SourceStanding.Frozen(frozen))
        assertEquals(run(fence.freeze(asked)),frozen)
        refusal(Refusal.SourceChanged)(fence.freeze(asked.copy(successor=asked.successor.copy(instance=uuid()))))
      }
      List(s"INSERT INTO $sentinel VALUES (9)",s"UPDATE $sentinel SET value=9",s"DELETE FROM $sentinel WHERE false",s"TRUNCATE $sentinel",
        "DELETE FROM ponygirls_account_users WHERE false","DELETE FROM pony_retrieval_mf_heads WHERE false",
        s"DELETE FROM ${quote(vectors)} WHERE false","DELETE FROM ch_model_minutes WHERE false",
        "DELETE FROM ch_schema_migrations WHERE false","DELETE FROM ch_pieces_preparation WHERE false").foreach(guarded(f,_))
      f.db.transaction { c =>
        Sql.exec(c,s"INSERT INTO $other VALUES (10)")
        assertEquals(Sql.one(c,s"SELECT value FROM $sentinel")(_.getInt(1)),Some(7))
        assertEquals(Sql.one(c,s"SELECT value FROM $other")(_.getInt(1)),Some(10))
      }
    }
  }

  test("a real in-flight transaction makes freeze roll back; a later freeze includes the committed write") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val active = run(fence.standing)
      val asked = request()
      f.db.transaction(c => Sql.exec(c,"CREATE TABLE zz_busy(value int)"))
      Using.resource(f.connection()) { writer =>
        writer.setAutoCommit(false)
        Sql.exec(writer,"INSERT INTO zz_busy VALUES (29)")
        refusal(Refusal.SourceBusy)(fence.freeze(asked))
        assertEquals(run(fence.standing),active)
        // The would-be first locks and triggers belong to the same rolled-back freeze.
        f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false"))
        writer.commit()
      }
      run(fence.freeze(asked))
      assertEquals(f.db.transaction(c => Sql.one(c,"SELECT value FROM zz_busy")(_.getInt(1))),Some(29))
      guarded(f,"DELETE FROM zz_busy")
    }
  }

  test("a freeze accepts retained historical markers but refuses an unknown maximum") {
    owned { f =>
      f.db.initialize()
      val (_,maximum,required) = PostgresLifecycle.searchFillSchema
      // An upgraded store can retain a marker outside the required set, as in ArchiveProjectionTest's legacy index upgrade.
      val historical = (required.min until maximum).iterator.find(v => !required(v)).get
      val newer = maximum + 1
      val fence = current(f.db)
      val asked = request()
      val active = run(fence.standing)
      f.db.transaction { c =>
        Sql.exec(c,"INSERT INTO ch_schema_migrations(version) VALUES (?)",historical)
        Sql.exec(c,"INSERT INTO ch_schema_migrations(version) VALUES (?)",newer)
      }
      refusal(Refusal.SourceLayout)(fence.freeze(asked))
      assertEquals(run(fence.standing),active)
      f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=?",newer))
      val frozen = run(fence.freeze(asked))
      assertEquals(run(fence.standing),SourceStanding.Frozen(frozen))
      assertEquals(f.db.transaction(c => Sql.one(c,"SELECT version FROM ch_schema_migrations WHERE version=?",historical)(_.getInt(1))),Some(historical))
    }
  }

  test("a freeze refuses incomplete layout, a running job, and an open upload without leaving any guard") {
    owned { f =>
      import UploadFixtures.{declaration,header,pi,source}
      f.db.initialize()
      val fence = current(f.db)
      val asked = request()
      val active = run(fence.standing)
      val required = PostgresLifecycle.searchFillSchema._3.filterNot(_ == PostgresTransferFence.Marker).max
      f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=?",required))
      refusal(Refusal.SourceLayout)(fence.freeze(asked))
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      archive.ingest("a",PgFixtures.snapshot())
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET state='Running'"))
      refusal(Refusal.LiveWork)(fence.freeze(asked))
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET state='Queued'"))
      val uploads = new PostgresUploads(f.db,f.config,UploadPolicy.production)
      val open = uploads.open("a",declaration(source(),0,header(3)++pi("u1","s","user","synthetic",1),None))
      refusal(Refusal.LiveWork)(fence.freeze(asked))
      assertEquals(run(fence.standing),active)
      uploads.abort("a",open.uploadId)
      run(fence.freeze(asked))
      guarded(f,"DELETE FROM ch_uploads WHERE false")
    }
  }

  test("late guard installation failure rolls back guards already created in the transaction") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val active = run(fence.standing)
      val asked = request()
      f.db.transaction { c =>
        Sql.exec(c,"CREATE TABLE zz_conflict(value int)")
        Sql.exec(c,"CREATE FUNCTION zz_noop() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$")
        Sql.exec(c,"CREATE TRIGGER ch_transfer_frozen BEFORE UPDATE ON zz_conflict FOR EACH STATEMENT EXECUTE FUNCTION zz_noop()")
      }
      assertEquals(intercept[StorageFailure](run(fence.freeze(asked))).state,Some("42710"))
      assertEquals(run(fence.standing),active)
      f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false"))
      f.db.transaction(c => Sql.exec(c,"DROP TRIGGER ch_transfer_frozen ON zz_conflict"))
      run(fence.freeze(asked))
      guarded(f,"DELETE FROM zz_conflict WHERE false")
    }
  }

  test("cancellation and its exact retry need the matching disable and, for files, the matching root receipt") {
    owned { f =>
      f.db.initialize()
      val active = run(current(f.db).standing).asInstanceOf[SourceStanding.Active]
      val binding = RootBinding(FileLayout.Version,active.archive,uuid(),11,13)
      val foreign = Placement.Files(binding.copy(archive=uuid()))
      val wrongArchive = current(f.db,stored.copy(placement=foreign))
      refusal(Refusal.Placement)(wrongArchive.freeze(request(foreign)))
      assertEquals(run(wrongArchive.standing),active)
      f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_hours WHERE false"))
      val placement = Placement.Files(binding)
      val bindings = stored.copy(placement=placement)
      val fence = current(f.db,bindings)
      val first = request(placement)
      val frozen = run(fence.freeze(first))
      val c = run(fence.beginCancel(first.id))
      val d = negative(c)
      val reclaim = RootReclaim(binding,c,d,uuid())
      Using.resource(new Database(f.config,IndexProfileCatalog.current(f.config))) { db =>
        val reopened = current(db,bindings)
        assertEquals(run(reopened.standing),SourceStanding.Cancelling(c))
        assertEquals(run(reopened.beginCancel(first.id)),c)
        refusal(Refusal.Disabled)(reopened.thaw(c,d.copy(id=FreezeId(uuid())),Some(reclaim)))
        refusal(Refusal.Disabled)(reopened.thaw(c,d.copy(target=d.target.copy(instance=uuid())),Some(reclaim)))
        refusal(Refusal.RootAuthority)(reopened.thaw(c,d,None))
        refusal(Refusal.RootAuthority)(reopened.thaw(c,d,Some(reclaim.copy(root=binding.copy(inode=14)))))
        refusal(Refusal.RootAuthority)(reopened.thaw(c,d,Some(reclaim.copy(disabled=d.copy(transition=uuid())))))
        val wrongC = c.copy(transition=uuid())
        refusal(Refusal.SourceChanged)(reopened.thaw(wrongC,d,Some(reclaim.copy(cancelling=wrongC))))
        val r = Reservation(frozen,digest("root"))
        refusal(Refusal.WrongRetirement)(reopened.retire(r,proof(r)))
        guarded(f,"DELETE FROM ch_model_hours WHERE false")
        assertEquals(run(reopened.thaw(c,d,Some(reclaim))),active)
      }
      assertEquals(run(fence.thaw(c,d,Some(reclaim))),active)
      refusal(Refusal.SourceChanged)(fence.thaw(c,d,Some(reclaim.copy(transition=uuid()))))
      f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_hours WHERE false"))
      refusal(Refusal.SourceChanged)(fence.freeze(first))
      run(fence.freeze(request(placement)))
      refusal(Refusal.SourceChanged)(fence.thaw(c,d,Some(reclaim)))
      guarded(f,"DELETE FROM ch_model_hours WHERE false")
    }
  }

  test("retirement is a durable exact CAS, and cannot be cancelled even after reopening") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val r = Reservation(frozen,digest("root"))
      val v = proof(r)
      refusal(Refusal.WrongRetirement)(fence.retire(r,v.copy(reservation=r.copy(root=digest("other root")))))
      refusal(Refusal.WrongRetirement)(fence.retire(r,v.copy(verifiedHead=v.verifiedHead.copy(target=request().successor))))
      refusal(Refusal.WrongRetirement)(fence.retire(r,v.copy(verifiedHead=v.readHead)))
      val retired = run(fence.retire(r,v))
      f.reopened { reopened =>
        assertEquals(run(reopened.standing),SourceStanding.Retired(retired))
        assertEquals(run(reopened.retire(r,v)),retired)
        refusal(Refusal.WrongRetirement)(reopened.retire(r,v.copy(verifiedHead=v.verifiedHead.copy(generation=10))))
        val other = r.copy(root=digest("other root"))
        refusal(Refusal.WrongRetirement)(reopened.retire(other,proof(other)))
        refusal(Refusal.SourceChanged)(reopened.beginCancel(r.id))
        refusal(Refusal.SourceChanged)(reopened.freeze(frozen.request))
      }
      guarded(f,"UPDATE ch_schema_migrations SET version=version WHERE false")
    }
  }

  private def beside[A](work: => A): FutureTask[A] = {
    val task = new FutureTask[A](() => work)
    Thread.ofPlatform().daemon().start(task)
    task
  }
  private def await(gate: CountDownLatch): Unit = assert(gate.await(10,TimeUnit.SECONDS),"the second session did not reach its stop")

  test("cancel and retire contend on the source decision; only a winning cancel can thaw") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val active = run(fence.standing)
      val r = Reservation(run(fence.freeze(request())),digest("root"))
      val verified = proof(r)
      val tested = new java.util.concurrent.atomic.AtomicBoolean(false)
      val beforeCancelCommit = new JdbcConnectionFactory {
        def open(url: String, properties: Properties): Connection = {
          val c = DriverManager.getConnection(url,properties)
          Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,method,args) => {
            // Cancel has written its CAS, but at this stop its real transaction still holds the locks.
            // The contender uses the fixture's independent pool, never the connection paused here.
            if (method.getName == "commit") {
              refusal(Refusal.SourceBusy)(fence.retire(r,verified))
              tested.set(true)
            }
            try method.invoke(c,Option(args).getOrElse(Array.empty[Object])*) catch { case e: InvocationTargetException => throw e.getCause }
          }).asInstanceOf[Connection]
        }
      }
      val catalog = IndexProfileCatalog.current(f.config)
      val c = Using.resource(Database.withFactory(f.config,catalog,beforeCancelCommit))(db => run(current(db).beginCancel(r.id)))
      assert(tested.get())
      refusal(Refusal.WrongRetirement)(fence.retire(r,verified))
      assertEquals(run(fence.thaw(c,negative(c),None)),active)
      f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE false"))
    }
  }

  test("both serve modes and every current command refuse before adoption or a reported provider on all fenced standings") {
    owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_embedding_manifests SET document='not a manifest'"))
      run(ProviderStub.resource.use { stub => IO.blocking {
        val config = stub.configure(f.config)
        val models = List(IdentityCases.declared(config),IdentityCases.reported(config,stub.manifestUrl))
        def refused(): Unit = models.foreach { embedding =>
          IdentityCases.written(IdentityCases.json(config,embedding)) { path =>
            List("serve","serve-standby","migrate","reseed-claim-order","search-fill","search-verify","count-embedding-change").foreach { mode =>
              val (exit,_,err) = IdentityCases.command(mode,path)
              assertEquals((exit,code(err)),(1,Some("transfer-source-fenced")),mode)
            }
          }
        }
        val frozen = run(fence.freeze(request()))
        refused()
        val c = run(fence.beginCancel(frozen.request.id))
        refused()
        run(fence.thaw(c,negative(c),None))
        val r = Reservation(run(fence.freeze(request())),digest("root"))
        run(fence.retire(r,proof(r)))
        refused()
        assertEquals((stub.manifestCalls.get,stub.chatCalls.get,stub.embeddingCalls.get),(0,0,0))
      }})
    }
  }

  test("admission does not change the saved adoption's repeatable-read snapshot") {
    owned { f =>
      f.db.initialize()
      val before = f.db.transaction(EmbeddingLedger.saved)
      Using.resource(f.connection())(c => Sql.exec(c,"ALTER ROLE current_user SET default_transaction_isolation TO 'repeatable read'"))
      Using.resource(f.connection()) { read =>
        PostgresTransferFence.admit(read,f.config.databaseLimits)
        // Stop the saved read after its catalog query established the snapshot, and commit on a second session.
        val between = Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,method,args) => {
          val arguments = Option(args).getOrElse(Array.empty[Object])
          if (method.getName == "prepareStatement" && arguments.headOption.exists(_.toString.contains("FROM ch_embedding_manifests")))
            f.db.transaction(c => Sql.exec(c,"""INSERT INTO ch_embedding_manifests(namespace,ordinal,id,document,source,adopted_at)
              SELECT namespace,ordinal+1,id,document,source,adopted_at+interval '1 second' FROM ch_embedding_manifests ORDER BY ordinal DESC LIMIT 1"""))
          try method.invoke(read,arguments*) catch { case e: InvocationTargetException => throw e.getCause }
        }).asInstanceOf[Connection]
        assertEquals(EmbeddingLedger.saved(between,f.config.databaseLimits),before)
      }
      assertNotEquals(f.db.transaction(EmbeddingLedger.saved),before)
    }
  }

  test("a marked archive whose control row is malformed or missing never passes admission") {
    owned { f =>
      f.db.initialize()
      def read(): Unit = Using.resource(f.connection())(PostgresTransferFence.admit(_,f.config.databaseLimits))
      f.db.transaction(c => Sql.exec(c,"REVOKE SELECT ON ch_transfer_control FROM current_user"))
      assertEquals(intercept[StorageFailure](read()).state,Some("42501"))
      f.db.transaction(c => Sql.exec(c,"GRANT SELECT ON ch_transfer_control TO current_user"))
      f.db.transaction(c => Sql.exec(c,"UPDATE ch_transfer_control SET phase='Frozen',witness='{}'"))
      assertEquals(intercept[DomainError](read()).code,"transfer-source-layout")
      f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_transfer_control"))
      assertEquals(intercept[DomainError](read()).code,"transfer-source-layout")
      f.db.transaction(c => Sql.exec(c,"DROP TABLE ch_transfer_control"))
      assertEquals(intercept[DomainError](read()).code,"transfer-source-layout")
    }
  }

  test("a start stopped before its middle backfill is guard-refused if freeze commits between phases") {
    owned { f =>
      f.db.initialize()
      val legacy = uuid()
      val snapshot = PgFixtures.snapshot()
      f.db.transaction { c =>
        Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(?,'a',?,1)",legacy,legacy.toString)
        Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) VALUES(?,1,?::jsonb)",legacy,
          chronicle.Wire.encode(chronicle.api.IngestRequest.codecJson,snapshot).noSpaces)
      }
      def projection = f.db.transaction { c =>
        List("ch_messages","ch_archive_fragments","ch_revision_info").map { table =>
          Sql.rows(c,s"SELECT to_jsonb(p)::text FROM $table p WHERE session_id=? ORDER BY 1",legacy)(_.getString(1))
        }
      }
      val before = projection
      val stopping = new CountDownLatch(1)
      val resume = new CountDownLatch(1)
      val factory = new JdbcConnectionFactory {
        def open(url: String, properties: Properties): Connection = {
          val c = DriverManager.getConnection(url,properties)
          Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,method,args) => {
            val arguments = Option(args).getOrElse(Array.empty[Object])
            if (method.getName == "prepareStatement" && arguments.headOption.exists(_.toString.startsWith("SELECT count(*) FROM ch_revisions r LEFT JOIN"))) {
              stopping.countDown()
              await(resume)
            }
            try method.invoke(c,arguments*) catch { case e: InvocationTargetException => throw e.getCause }
          }).asInstanceOf[Connection]
        }
      }
      val config = f.config
      val catalog = IndexProfileCatalog.current(config)
      Using.resource(Database.withFactory(config,catalog,factory)) { db =>
        val identity = EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved))
        val lifecycle = new PostgresLifecycle(db,config,identity,_ => ())
        val start = beside(run(Main.start(lifecycle,ArchiveDeclaration.of(config,catalog),_ => (),StoreUnits.Repeats.production).attempt))
        val fence = current(f.db)
        val frozen = try { await(stopping); run(fence.freeze(request())) } finally resume.countDown()
        val error = start.get(10,TimeUnit.SECONDS).swap.toOption.get
        val (stage,_,cause) = StartFailure.unstage(error)
        assertEquals(stage,"migrate")
        assertEquals(cause.asInstanceOf[StorageFailure].state,Some(PostgresTransferFence.GuardState))
        assertEquals(code(List(Main.failureLine(error))),Some(s"jdbc-${PostgresTransferFence.GuardState}"))
        assertEquals(run(fence.standing),SourceStanding.Frozen(frozen))
        assertEquals(projection,before)
        val cancelling = run(fence.beginCancel(frozen.request.id))
        run(fence.thaw(cancelling,negative(cancelling),None))
        f.db.initialize()
        assert(projection.forall(_.nonEmpty),"the unfenced backfill writes the missing message, fragment and revision projections")
      }
    }
  }
}

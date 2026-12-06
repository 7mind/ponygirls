package chronicle

import chronicle.api.*
import java.nio.file.{Files,Path}
import java.sql.{Connection,SQLException}
import java.util.UUID
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import scala.concurrent.{Await,Future}
import scala.concurrent.duration.*

/** Migration 034 and its way back (slice C2a of the credential store's move onto the shared account library;
  * docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.1 to 4.4, 6.1 and 6.7): the browser sessions
  * move from `ch_sessions` into the library's `ponygirls_account_sessions`, a view is left under the old name, three
  * triggers of Chronicle's keep the security epoch, and `scripts/down-034-shared-sessions.sql` takes it all back.
  *
  * Each case has a database of its own in the runner's cluster (OwnedDatabase). No earlier release can be run here, so
  * the database of one is made from this release's: its start, and then that release's table of sessions put under
  * the name, with that release's own statements (`earlierSessions`, the lines of its migrations that this release no
  * longer has), and what it never writes taken away. Sessions of that release are rows planted in its table: the hash
  * of a secret in the form the server makes. Nothing of a row's secret, digest or credential is printed by a case. */
final class SharedSessionsMigrationTest extends munit.FunSuite {
  import OwnedDatabase.{connected,service}
  override val munitTimeout=scala.concurrent.duration.Duration(120,"s")
  private val script=Path.of("scripts","down-034-shared-sessions.sql")
  /** The statements of the release before migration 034 that make `ch_sessions` and its triggers, each as that release's
    * migration files have it (at 3785928dd: 001.sql:3; 009_transient_security_epoch.sql:26-32 and the sessions' entry
    * of its TRUNCATE loop; 020_persistent_sessions.sql:1 and :7-19, which replaces the update trigger of 009 and 014). */
  private val earlierTable="CREATE TABLE IF NOT EXISTS ch_sessions(hash text PRIMARY KEY, owner text NOT NULL REFERENCES ch_users(id), expires timestamptz NOT NULL)"
  private val earlierDeleteTrigger=List("DROP TRIGGER IF EXISTS ch_security_sessions ON ch_sessions",
    "CREATE TRIGGER ch_security_sessions AFTER DELETE ON ch_sessions FOR EACH ROW EXECUTE FUNCTION ch_advance_security_epoch()")
  private val earlierTruncateTrigger=List("DROP TRIGGER IF EXISTS ch_security_truncate ON ch_sessions",
    "CREATE TRIGGER ch_security_truncate AFTER TRUNCATE ON ch_sessions FOR EACH STATEMENT EXECUTE FUNCTION ch_advance_security_epoch()")
  private val earlierNullableEnd="ALTER TABLE ch_sessions ALTER COLUMN expires DROP NOT NULL"
  private val earlierUpdateTrigger=List("DROP TRIGGER IF EXISTS ch_security_session_update ON ch_sessions",
    """CREATE TRIGGER ch_security_session_update AFTER UPDATE ON ch_sessions
FOR EACH ROW WHEN (
  OLD IS DISTINCT FROM NEW AND (
    OLD.hash IS DISTINCT FROM NEW.hash OR
    OLD.owner IS DISTINCT FROM NEW.owner OR
    (OLD.expires IS NULL AND NEW.expires IS NOT NULL) OR
    (OLD.expires IS NOT NULL AND (
      OLD.expires<=clock_timestamp() OR
      (NEW.expires IS NOT NULL AND NEW.expires<OLD.expires)
    ))
  )
) EXECUTE FUNCTION ch_advance_security_epoch()""")
  private val earlierSessions: List[String] = (earlierTable::earlierDeleteTrigger)++earlierTruncateTrigger++(earlierNullableEnd::earlierUpdateTrigger)
  /** The statements of that release's server that read and write a session (Auth.scala at 3785928dd: the lookup of a
    * cookie, :208; the configured sign-in's insert, :161; a start's deletion, PostgresLifecycle.scala:105). */
  private val earlierLookup="SELECT u.id,u.login FROM ch_sessions s JOIN ch_users u ON u.id=s.owner WHERE s.hash=? AND (s.expires IS NULL OR s.expires>clock_timestamp()) AND u.enabled"
  private val earlierInsert="INSERT INTO ch_sessions(hash,owner) VALUES(?,?)"
  private val earlierStartDeletion="DELETE FROM ch_sessions WHERE owner IN(SELECT id FROM ch_users WHERE NOT enabled) OR expires <= clock_timestamp()"
  private val view="moved to ponygirls_account_sessions by migration 034; before an older release starts, run chronicle/scripts/down-034-shared-sessions.sql"
  private val triggers=List("ch_security_session_update","ch_security_sessions","ch_security_truncate")

  private def exec(c: Connection,statements: String*): Unit = statements.foreach(sql => scala.util.Using.resource(c.createStatement())(_.execute(sql)))
  /** The database as the release before migration 034 leaves it: its table of sessions with its triggers under the
    * name, no ledger row 34, and the library's tables as that release makes them and never writes them (empty, without
    * Chronicle's triggers). `layout`: the statements that make the table. */
  private def earlier(db: Database,layout: List[String]=earlierSessions): Unit = db.transaction { c =>
    exec(c,"DROP VIEW ch_sessions")
    exec(c,layout*)
    exec(c,"DELETE FROM ch_schema_migrations WHERE version=34","DELETE FROM ponygirls_account_sessions","DELETE FROM ponygirls_account_users")
    exec(c,triggers.map(name => s"DROP TRIGGER $name ON ponygirls_account_sessions")*)
  }
  /** A database of the case's own that this release started and that was then made the earlier release's. */
  private def left(run: (Config,Database) => Unit): Unit = OwnedDatabase.created("shared_sessions")(config => service(config) { db => db.initialize(); earlier(db); run(config,db) })
  /** A session of the earlier release: a row of its table for a secret in the server's form. The secret. */
  private def planted(c: Connection,owner: String,expires: String="NULL"): String = {
    val secret=Wire.secret()
    Sql.exec(c,s"INSERT INTO ch_sessions(hash,owner,expires) VALUES(?,?,$expires)",Wire.hash(secret),owner)
    secret
  }
  /** Migration 034 alone on `c`, as the start's first phase runs it (PostgresLifecycle.migrate): the file's text, one
    * statement of the connection. */
  private def migrate(c: Connection): Unit = {
    val stream=getClass.getResourceAsStream("/034_shared_sessions.sql")
    Check(stream!=null,"test","missing migration resource")
    exec(c,scala.util.Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString))
  }
  private def refused(auth: Auth,secret: String): Boolean = try { auth.browser(secret); false } catch { case d: DomainError => d.code=="unauthorized" }
  /** What is under the name `ch_sessions`: its kind in the catalog, and for a view the text of its one row. */
  private def under(c: Connection): (Option[String],Option[String]) = {
    val kind=kindUnder(c)
    (kind,if(kind.contains("v")) Sql.one(c,"SELECT moved FROM ch_sessions")(_.getString(1)) else None)
  }
  /** The kind alone: also of a view that has no column `moved`. */
  private def kindUnder(c: Connection): Option[String] =
    Sql.one(c,"SELECT c.relkind::text FROM pg_class c WHERE c.relname='ch_sessions' AND c.relnamespace=current_schema()::regnamespace")(_.getString(1))
  private def ledger(c: Connection): Boolean = Sql.one(c,"SELECT 1 FROM ch_schema_migrations WHERE version=34")(_ => true).nonEmpty
  /** The triggers of a table by name, each with its id in the catalog: a trigger made again has another. */
  private def triggersOf(c: Connection,table: String): List[(String,Long)] =
    Sql.rows(c,"SELECT t.tgname::text,t.oid::bigint FROM pg_trigger t JOIN pg_class r ON r.oid=t.tgrelid WHERE r.relname=? AND r.relnamespace=current_schema()::regnamespace AND NOT t.tgisinternal ORDER BY 1",table)(r => (r.getString(1),r.getLong(2)))
  /** The sessions the library holds, without their secrets' digests: owner, whether the session has an end, and whether
    * its password identity is the SHA-256 of `credential` as the library computes one (Secrets.digest). */
  private def held(c: Connection,credential: String => String): List[(String,Boolean,Boolean)] =
    Sql.rows(c,"SELECT owner,expires_at IS NOT NULL,password_identity,id FROM ponygirls_account_sessions ORDER BY owner,expires_at NULLS FIRST")(r =>
      (r.getString(1),r.getBoolean(2),r.getString(3)==Wire.hash(credential(r.getString(1))) && r.getString(4).matches("session-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
  private def epoch(db: Database): Long = db.transaction(SecurityEpoch.current)
  private def raised(c: Connection,sql: String,args: Sql.Param*): Option[String] = {
    val savepoint=c.setSavepoint()
    try { Sql.rows(c,sql,args*)(_ => ()); c.releaseSavepoint(savepoint); None }
    catch { case failure: SQLException => c.rollback(savepoint); Some(failure.getSQLState) }
  }
  private def raisedUpdate(c: Connection,sql: String,args: Sql.Param*): Option[String] = {
    val savepoint=c.setSavepoint()
    try { Sql.exec(c,sql,args*); c.releaseSavepoint(savepoint); None }
    catch { case failure: SQLException => c.rollback(savepoint); Some(failure.getSQLState) }
  }
  /** The fixture's configuration with a password hash file of its own for `user`, holding the hash of `password`. */
  private def withHash(config: Config,user: String,password: String): (Config,Path) = {
    val file=Files.createTempFile("chronicle-shared-sessions-",".hash"); Files.writeString(file,Password.hash(password.toCharArray))
    (config.copy(users=config.users.map(u => if(u.id==user) u.copy(passwordHashFile=file.toString) else u)),file)
  }
  private def credentialOf(config: Config)(user: String): String = Config.credential(config.users.find(_.id==user).get.passwordHashFile)

  // ---- the way back, as the operator runs it ----
  private def down(config: Config,variables: (String,String)*): (Int,List[String]) = downAs(config,Map.empty,variables*)
  /** `environment`: what the caller's session has beside its connection, as PGOPTIONS gives it a default. */
  private def downAs(config: Config,environment: Map[String,String],variables: (String,String)*): (Int,List[String]) = {
    val ran=child(script,config,environment,variables*)
    (ran.exit,ran.out.linesIterator.toList)
  }
  /** The process of a script itself: its exit and its lines, and what it wrote to its error stream. */
  private def child(file: Path,config: Config,environment: Map[String,String],variables: (String,String)*): CheckChild.Result = {
    Check(Files.isRegularFile(file),"test",s"missing script $file")
    val psql=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGDATABASE"->OwnedDatabase.name(config))
    CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1")++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",file.toString),sys.env,connection++environment,CheckChild.limit)
  }
  /** The SQLSTATE of each error on a process's error stream, for a run with `VERBOSITY=sqlstate`: psql then prints an
    * error as its severity and its SQLSTATE. */
  private def states(ran: CheckChild.Result): List[String] = ran.err.linesIterator.collect { case line if line.contains("ERROR:") => line.drop(line.indexOf("ERROR:")+6).trim }.toList
  /** How many sessions of the database wait for a lock that its session `pid` holds. */
  private def waitingFor(db: Database,pid: Int): Int = db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid))",pid)(_.getInt(1)).get)
  /** The way back, started with `variables` (a dry run or an apply) and made to wait for its first lock. A barrier in
    * PostgreSQL, no timing: a holder has the view under the name shared, the script's first check passes beside it
    * and its transaction waits behind that lock; only then does the holder do `during` and commit. `released` is given
    * the running script after that commit, before its end is awaited. With `keeps` the holder does not commit: it
    * has the view until the script has ended. */
  private def behindItsLock(config: Config,db: Database,variables: List[(String,String)],environment: Map[String,String]=Map.empty,released: Future[CheckChild.Result] => Unit = _ => (),keeps: Boolean=false)(during: Connection => Unit): CheckChild.Result = {
    val holder=java.sql.DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Config.credential(config.databasePasswordFile))
    try {
      holder.setAutoCommit(false)
      exec(holder,"LOCK TABLE ch_sessions IN ACCESS SHARE MODE")
      val pid=Sql.one(holder,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val running=Future(child(script,config,environment,variables*))(scala.concurrent.ExecutionContext.global)
      McpTestFixtures.await(IO.blocking(waitingFor(db,pid)))(_>=1).unsafeRunSync()
      during(holder)
      if(!keeps) holder.commit()
      released(running)
      Await.result(running,30.seconds)
    } finally { try holder.rollback() finally holder.close() }
  }
  /** Whether the session of this id waits for a lock (how many locks it waits for). */
  private val waits="SELECT count(*) FROM pg_locks WHERE pid=? AND NOT granted"
  /** A connection of a case's own, outside the service's pool, in a transaction; and its session's id. */
  private def barrier(config: Config): (Connection,Int) = {
    val c=java.sql.DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Config.credential(config.databasePasswordFile))
    c.setAutoCommit(false)
    val pid=Sql.one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
    c.commit()
    (c,pid)
  }
  /** Each barrier's transaction ended and its connection closed, whatever the one before it raised. */
  private def let(barriers: Connection*): Unit = barriers.toList match {
    case Nil => ()
    case barrier::rest => try { try barrier.rollback() finally barrier.close() } finally let(rest*)
  }
  private def printed(lines: List[String]): Map[String,String] = lines.map(_.split('|')).collect { case Array(key,value) => key->value }.toMap
  private def downApplied(config: Config): Map[String,String] = {
    val (preflightExit,preflight)=down(config)
    assertEquals((preflightExit,preflight.last),(0,"DOWN034.result|preflight-complete"),preflight.mkString("\n"))
    val (appliedExit,applied)=down(config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config),"expect_plan"->printed(preflight)("DOWN034.plan"))
    assertEquals((appliedExit,applied.last),(0,"DOWN034.result|applied"),applied.mkString("\n"))
    printed(applied)
  }

  test("the move carries the earlier release's sessions: a live one with and without an end keeps its cookie and its end; one past its end, one of an owner whose row is disabled and a row whose hash is no digest are not carried; the table is gone, the view with its text is under the name, the ledger has row 34 and the three triggers are on the library's table") { left { (config,db) =>
    val (plain,ending,ended,disabled)=db.transaction { c =>
      // c's row is disabled by other means than a declaration: the start below declares c enabled, as before.
      Sql.exec(c,"UPDATE ch_users SET enabled=false WHERE id='c'")
      Sql.exec(c,"INSERT INTO ch_sessions(hash,owner) VALUES('not-a-digest','a')")
      Sql.exec(c,"INSERT INTO ch_sessions(hash,owner) VALUES(?,'a')",Wire.hash(Wire.secret()).toUpperCase)
      (planted(c,"a"),planted(c,"b","clock_timestamp()+interval '1 hour'"),planted(c,"b","clock_timestamp()-interval '1 second'"),planted(c,"c"))
    }
    // The end of the session that has one, as the earlier release's row holds it: an instant, to the microsecond.
    val end=db.transaction(c => Sql.one(c,"SELECT expires FROM ch_sessions WHERE hash=?",Wire.hash(ending))(_.getObject(1,classOf[java.time.OffsetDateTime]).toInstant))
    assert(end.exists(_.isAfter(java.time.Instant.now())))
    // The move alone, as the start's first phase runs it, before any installation: what it carries is its own doing.
    val before=epoch(db)
    db.transaction { c =>
      migrate(c)
      assertEquals((under(c),ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1)),((Some("v"),Some(view)),true,triggers))
      assertEquals(held(c,credentialOf(config)),List(("a",false,true),("b",true,true)),"two sessions, each under its owner's stored credential, with an id of the library's form")
      assertEquals(Sql.rows(c,"SELECT s.digest=? OR s.digest=? FROM ponygirls_account_sessions s",Wire.hash(plain),Wire.hash(ending))(_.getBoolean(1)),List(true,true),"the digests are the rows' hashes")
      assertEquals(Sql.one(c,"SELECT expires_at FROM ponygirls_account_sessions WHERE digest=?",Wire.hash(ending))(_.getObject(1,classOf[java.time.OffsetDateTime]).toInstant),end,"the carried end is the row's end, the same instant")
    }
    assertEquals(epoch(db),before,"the move copies and drops: no session's trigger fires")
    db.initialize()
    val auth=new Auth(db,config)
    assertEquals(db.transaction(c => (under(c),ledger(c),held(c,credentialOf(config)))),((Some("v"),Some(view)),true,List(("a",false,true),("b",true,true))))
    assertEquals((auth.browser(plain).user.id,auth.browser(ending).user.id),("a","b"))
    assert(refused(auth,ended) && refused(auth,disabled),"a session past its end and one of a disabled owner are gone, also with the owner enabled again")
    // The carried end is the row's end: once it passes, the session is refused.
    db.transaction(c => Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()-interval '1 second' WHERE owner='b'"))
    assert(refused(auth,ending))
  }}

  // The bound of 4.5: the move's lock on the earlier release's table is taken under the pool's lock timeout, and a
  // start that cannot take it fails in its first phase, which leaves nothing. The start's own path runs, on a pool whose
  // configuration gives it a short lock timeout (the production value, 35 s, is pinned by ChronicleJdbcRuntimeTest);
  // the case asserts the kind of the failure and no duration.
  test("a start whose move cannot take the earlier release's table within the pool's lock timeout fails by that timeout and leaves everything as it was: the table with its row and its triggers, no view, no ledger row 34, the library's table empty and without Chronicle's triggers; when the table is free again a start completes the move") { left { (config,db) =>
    val secret=db.transaction(planted(_,"a"))
    def state()=db.transaction(c => (kindUnder(c),ledger(c),Sql.one(c,"SELECT count(*) FROM ch_sessions")(_.getInt(1)),triggersOf(c,"ch_sessions").map(_._1),
      Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)),triggersOf(c,"ponygirls_account_sessions").map(_._1)))
    val before=state()
    assertEquals(before,(Some("r"),false,Some(1),triggers,Some(0),Nil))
    // Another connection uses the table, as a serving earlier release would: a lock that the move's own waits for.
    val holder=java.sql.DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Config.credential(config.databasePasswordFile))
    try {
      holder.setAutoCommit(false)
      exec(holder,"LOCK TABLE ch_sessions IN ACCESS SHARE MODE")
      val bounded=config.copy(databaseLimits=config.databaseLimits.copy(lockTimeout=300.millis))
      val failure=service(bounded)(starting => intercept[StorageFailure](starting.initialize()))
      assertEquals((failure.failureClass,failure.state),(StorageFailureClass.LockTimeout,Some("55P03")))
      assertEquals(state(),before)
    } finally { try holder.rollback() finally holder.close() }
    db.initialize()
    assertEquals(db.transaction(c => (under(c),ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1),Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)))),
      ((Some("v"),Some(view)),true,triggers,Some(1)))
    assertEquals(new Auth(db,config).browser(secret).user.id,"a")
  }}

  test("the identity the move writes is the library's digest of the stored credential: PostgreSQL's SHA-256 of a text in UTF-8 is Secrets.digest of it, for a password hash and for a text beyond ASCII") { left { (config,db) =>
    db.transaction { c =>
      List(credentialOf(config)("a"),"pbkdf2-sha256$600000$salt$hash","Passwort-ä-ö-ü-ß","日本語 🙂","").foreach { text =>
        assertEquals(Sql.one(c,"SELECT encode(sha256(convert_to(?,'UTF8')),'hex')",text)(_.getString(1)),Some(ponygirls.auth.Secrets.digest(text)))
      }
    }
  }}

  test("a repeated start changes nothing of the move: the same sessions under the same ids, the view, the ledger row, the triggers as they were made (none made again), and a session carried once works after every start") { left { (config,db) =>
    val secret=db.transaction(planted(_,"a"))
    db.initialize()
    def state()=db.transaction(c => (Sql.rows(c,"SELECT id,owner,expires_at IS NULL FROM ponygirls_account_sessions ORDER BY id")(r => (r.getString(1),r.getString(2),r.getBoolean(3))),
      under(c),ledger(c),triggersOf(c,"ponygirls_account_sessions"),Sql.rows(c,"SELECT id,enabled FROM ponygirls_account_users ORDER BY id")(r => (r.getString(1),r.getBoolean(2)))))
    val first=state()
    assertEquals((first._1.map(_._2),first._2._1,first._3,first._4.map(_._1),first._5),(List("a"),Some("v"),true,triggers,List(("a",true),("b",true),("c",true))))
    val auth=new Auth(db,config)
    assertEquals(auth.browser(secret).user.id,"a")
    (1 to 2).foreach { _ => db.initialize(); assertEquals(state(),first); assertEquals(auth.browser(secret).user.id,"a") }
  }}

  test("a database of the layout before migration 020, where every session has an end: a session is carried with its end and is valid until it, one past its end is not carried") { OwnedDatabase.created("shared_sessions") { config => service(config) { db =>
    db.initialize()
    // That layout: the end is NOT NULL (001.sql), the triggers are those of 009; 020 has not run.
    earlier(db,(earlierTable::earlierDeleteTrigger)++earlierTruncateTrigger++List("DROP TRIGGER IF EXISTS ch_security_session_update ON ch_sessions",
      "CREATE TRIGGER ch_security_session_update AFTER UPDATE ON ch_sessions FOR EACH ROW WHEN (OLD IS DISTINCT FROM NEW) EXECUTE FUNCTION ch_advance_security_epoch()"))
    val (live,expired)=db.transaction { c =>
      Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=20")
      assertEquals(Sql.one(c,"SELECT is_nullable FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='ch_sessions' AND column_name='expires'")(_.getString(1)),Some("NO"))
      (planted(c,"a","clock_timestamp()+interval '1 hour'"),planted(c,"a","clock_timestamp()-interval '1 second'"))
    }
    db.transaction { c => migrate(c); assertEquals((under(c)._1,held(c,credentialOf(config))),(Some("v"),List(("a",true,true))),"the move alone: the deadline is kept, not converted, and the session past its end is not carried") }
    db.initialize()
    val auth=new Auth(db,config)
    assertEquals(db.transaction(c => (under(c)._1,held(c,credentialOf(config)))),(Some("v"),List(("a",true,true))))
    assertEquals(auth.browser(live).user.id,"a")
    assert(refused(auth,expired))
    db.transaction(c => Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()-interval '1 second'"))
    assert(refused(auth,live))
    db.initialize()
    assertEquals(db.transaction(c => Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1))),Some(0),"a start deletes the session past its end")
  }}}

  test("a session is bound to the password it was made with through the move: a password hash changed before the migrating start ends the user's session, which stays ended when the old hash is back; another user's session is carried") { OwnedDatabase.created("shared_sessions") { base =>
    val (config,hashFile)=withHash(base,"c","synthetic")
    val before=Files.readString(hashFile)
    val (changed,kept)=service(config) { db =>
      db.initialize(); earlier(db)
      db.transaction(c => (planted(c,"c"),planted(c,"a")))
    }
    // The hash file changes while the earlier release's database stands; this release's first start finds it changed.
    Files.writeString(hashFile,Password.hash("another synthetic".toCharArray))
    service(config) { db =>
      db.initialize()
      val auth=new Auth(db,config)
      assert(refused(auth,changed),"the session made under the old password is gone after the migrating start")
      assertEquals(auth.browser(kept).user.id,"a")
      assertEquals(db.transaction(c => Sql.rows(c,"SELECT owner FROM ponygirls_account_sessions")(_.getString(1))),List("a"))
    }
    Files.writeString(hashFile,before)
    service(config) { db =>
      db.initialize()
      val auth=new Auth(db,config)
      assert(refused(auth,changed),"still gone with the old hash back")
      assertEquals(auth.browser(kept).user.id,"a")
    }
  }}

  test("the earlier release cannot use a moved database: its CREATE TABLE IF NOT EXISTS is skipped and leaves the view, its trigger statements and its ALTER of the end raise, and its session lookup, its sign-in's insert and its start's deletion raise instead of answering as for no session") { left { (config,db) =>
    val secret=db.transaction(planted(_,"a"))
    db.initialize()
    connected(config) { c =>
      c.setAutoCommit(false)
      // 001.sql: a relation of that name exists, so nothing is made and nothing raised.
      exec(c,earlierTable)
      assertEquals(under(c),(Some("v"),Some(view)))
      // 009 and 020: `ch_sessions` is a view; it takes no row trigger and no column change. (PostgreSQL: wrong_object_type.)
      assertEquals(raisedUpdate(c,earlierDeleteTrigger(0)),None,"dropping a trigger that a view does not have is no error")
      assertEquals(List(earlierDeleteTrigger(1),earlierUpdateTrigger(1),earlierNullableEnd).map(raisedUpdate(c,_)),List.fill(3)(Some("42809")))
      // The server's statements: the columns they name do not exist (undefined_column), a view of a constant takes no row.
      assertEquals(raised(c,earlierLookup,Wire.hash(secret)),Some("42703"),"the lookup raises; it does not answer an empty result")
      assertEquals(raisedUpdate(c,earlierInsert,Wire.hash(Wire.secret()),"a"),Some("42703"))
      assertEquals(raisedUpdate(c,earlierStartDeletion),Some("42703"))
      c.rollback()
    }
    // The line that release's start ends with: its first phase fails at the trigger statement, in its stage `migrate`,
    // and leaves nothing. (The code and the class are the runtime's for a statement the database refused.)
    val failure=intercept[Throwable](db.transaction(c => exec(c,earlierDeleteTrigger(1))))
    assertEquals(Main.failureLine(ponygirls.runtime.StartFailure.StageFailure("migrate",None,failure)),"chronicle failure stage=migrate code=jdbc-42809 error=JdbcFailure message=\"database-unavailable\"")
    // And the session itself is where this release reads it.
    assertEquals(new Auth(db,config).browser(secret).user.id,"a")
  }}

  test("the earlier release's table there again although the ledger has row 34: the next start ends every session the library held, whatever the user's state came back to, and carries the session made in between") { OwnedDatabase.created("shared_sessions") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    // What a start of this declaration advances the security epoch by when it ends no session.
    val quiet={ val at=epoch(db); db.initialize(); epoch(db)-at }
    // Sessions of this release, before the earlier one served: one of b, one of c.
    val ofB=Fixtures.signIn(auth,LoginRequest("b","synthetic"))._2; val ofC=Fixtures.signIn(auth,LoginRequest("c","synthetic"))._2
    assertEquals((auth.browser(ofB).user.id,auth.browser(ofC).user.id),("b","c"))
    // The view removed by hand and the earlier release serving: its table is there, the ledger row and the library's
    // sessions stay. Whatever that release revoked meanwhile (b disabled and enabled again, c's password hash changed
    // and restored) did not reach the library's rows and left both users standing as they stood: nothing in the
    // database tells this start that those sessions ended.
    val between=db.transaction { c =>
      exec(c,"DROP VIEW ch_sessions"); exec(c,earlierSessions*)
      assert(ledger(c))
      planted(c,"a")
    }
    val before=epoch(db)
    db.initialize()
    assert(refused(auth,ofB) && refused(auth,ofC),"every cookie from before is refused")
    assertEquals(auth.browser(between).user.id,"a")
    assertEquals(db.transaction(c => (under(c),ledger(c),Sql.rows(c,"SELECT owner FROM ponygirls_account_sessions")(_.getString(1)))),((Some("v"),Some(view)),true,List("a")))
    assertEquals(epoch(db)-before,quiet+2,"each of the two ended sessions advanced the security epoch through its trigger")
  }}}

  test("Chronicle's triggers on the library's table: a deletion, a changed digest, owner or password identity, an end that is set, moved earlier or changed after it passed, and a TRUNCATE advance the security epoch in the statement's transaction; an insert, an end moved later or removed before it passed, and an update that changes nothing do not") { OwnedDatabase.created("shared_sessions") { config => service(config) { db =>
    db.initialize()
    db.transaction { c =>
      def advanced(what: String,by: Long)(sql: String,args: Sql.Param*): Unit = {
        val before=SecurityEpoch.current(c); Sql.exec(c,sql,args*); assertEquals(SecurityEpoch.current(c)-before,by,what)
      }
      val digest=Wire.hash(Wire.secret())
      val before=SecurityEpoch.current(c); Fixtures.plantSession(c,"a",digest); assertEquals(SecurityEpoch.current(c),before,"an insert")
      advanced("an update that changes nothing",0)("UPDATE ponygirls_account_sessions SET owner=owner WHERE digest=?",digest)
      advanced("an end set",1)("UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()+interval '2 hours' WHERE digest=?",digest)
      advanced("an end moved later",0)("UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()+interval '3 hours' WHERE digest=?",digest)
      advanced("an end moved earlier",1)("UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()+interval '1 hour' WHERE digest=?",digest)
      advanced("an end removed before it passed",0)("UPDATE ponygirls_account_sessions SET expires_at=NULL WHERE digest=?",digest)
      advanced("an end set in the past",1)("UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()-interval '1 second' WHERE digest=?",digest)
      advanced("an end changed after it passed",1)("UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()+interval '1 day' WHERE digest=?",digest)
      // The end is in the future again. It is put into the past by the row alone (moved earlier: one advance), and
      // only then removed: an end removed after it passed, which is a change after it passed.
      advanced("an end moved into the past",1)("UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()-interval '1 second' WHERE digest=?",digest)
      advanced("an end removed after it passed",1)("UPDATE ponygirls_account_sessions SET expires_at=NULL WHERE digest=?",digest)
      advanced("a changed owner",1)("UPDATE ponygirls_account_sessions SET owner='b' WHERE digest=?",digest)
      advanced("a changed password identity",1)("UPDATE ponygirls_account_sessions SET password_identity=? WHERE digest=?",Wire.hash("another"),digest)
      val other=Wire.hash(Wire.secret())
      advanced("a changed digest",1)("UPDATE ponygirls_account_sessions SET digest=? WHERE digest=?",other,digest)
      Fixtures.plantSession(c,"a",Wire.hash(Wire.secret()))
      advanced("a deletion of two rows",2)("DELETE FROM ponygirls_account_sessions")
      advanced("a deletion of none",0)("DELETE FROM ponygirls_account_sessions")
      Fixtures.plantSession(c,"a",Wire.hash(Wire.secret()))
      advanced("a TRUNCATE",1)("TRUNCATE ponygirls_account_sessions")
    }
  }}}

  test("down-034 takes the move back: it copies back every session of an enabled owner whose password identity is the owner's, each with its exact end, one past its end included, and none that the library holds dead; it leaves the earlier release's table with its triggers, the library's table empty and without Chronicle's triggers, and no ledger row; the earlier release's statements work on it, its lookup refuses the session past its end, and a start of this release moves again") { OwnedDatabase.created("shared_sessions") { base =>
    val (config,hashFile)=withHash(base,"c","synthetic")
    service(config) { db =>
      db.initialize()
      val auth=new Auth(db,config)
      val plain=Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2
      val ending=Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2
      val ended=Fixtures.signIn(auth,LoginRequest("b","synthetic"))._2
      val ofDisabled=Fixtures.signIn(auth,LoginRequest("b","synthetic"))._2
      val ofChanged=Fixtures.signIn(auth,LoginRequest("c","synthetic"))._2
      db.transaction { c =>
        Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()+interval '1 hour' WHERE digest=?",Wire.hash(ending))
        Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()-interval '1 second' WHERE digest=?",Wire.hash(ended))
        // A session the library holds dead by its identity: c's stored credential is another now (as after a changed
        // hash file whose start has not run), and one of an owner whom the projection has disabled: d, an owner of
        // its own for it.
        Sql.exec(c,"UPDATE ch_users SET credential=? WHERE id='c'",Password.hash("another synthetic".toCharArray))
        Sql.exec(c,"INSERT INTO ch_users(id,login,enabled,credential) SELECT 'd','d',false,credential FROM ch_users WHERE id='b'")
        Sql.exec(c,"UPDATE ponygirls_account_sessions SET owner='d' WHERE digest=?",Wire.hash(ofDisabled))
      }
      val moved=db.transaction(c => (under(c),ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1)))
      assertEquals(moved,((Some("v"),Some(view)),true,triggers))
      // The sessions by a name each, so that no assertion below can print a digest; and the two ends as the library
      // holds them, to the microsecond.
      val named=Map(Wire.hash(plain)->"plain",Wire.hash(ending)->"ending",Wire.hash(ended)->"ended",Wire.hash(ofDisabled)->"of a disabled owner",Wire.hash(ofChanged)->"of another identity")
      val ends=db.transaction(c => Sql.rows(c,"SELECT digest,expires_at::text FROM ponygirls_account_sessions WHERE expires_at IS NOT NULL")(r => named(r.getString(1)) -> r.getString(2))).toMap
      assertEquals(ends.keySet,Set("ending","ended"))
      // The preflight: counts, a plan, no change; it prints no row, owner or digest. The session past its end is among
      // the three it will copy back: its owner is enabled and its identity is its owner's.
      val (preflightExit,preflight)=down(config)
      assertEquals((preflightExit,printed(preflight)-"DOWN034.plan"),(0,Map("DOWN034.database"->OwnedDatabase.name(config),"DOWN034.sessions.held"->"5","DOWN034.sessions.copied_back"->"3",
        "DOWN034.sessions.not_copied.disabled_owner"->"1","DOWN034.sessions.not_copied.identity_not_the_owners"->"1",
        "DOWN034.triggers"->"3","DOWN034.ledger"->"1","DOWN034.result"->"preflight-complete")),preflight.mkString("\n"))
      assertEquals(("[0-9a-f]{64}".r.findFirstIn(preflight.mkString("\n")).map(_ => "a digest"),"session-".r.findFirstIn(preflight.mkString("\n")).map(_ => "an id")),(None,None))
      // An apply without the preflight's plan is refused before any change; a dry run changes nothing.
      val (refusedExit,refusedLines)=down(config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config),"expect_plan"->"0")
      assertEquals((refusedExit,refusedLines.contains("DOWN034.result|refused-unconfirmed")),(3,true),refusedLines.mkString("\n"))
      val (unknownExit,unknown)=down(config,"mode"->"sideways")
      assertEquals((unknownExit,unknown),(3,List("DOWN034.result|refused-unknown-mode")))
      val (dryExit,dry)=down(config,"mode"->"dry-run")
      assertEquals((dryExit,dry.last,db.transaction(c => (under(c),ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1))),db.transaction(c => Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)))),
        (0,"DOWN034.result|dry-run-complete",moved,Some(5)))
      val before=epoch(db)
      val applied=downApplied(config)
      assertEquals(applied("DOWN034.sessions.copied_back"),"3")
      // What it leaves: the earlier release's table, with the three sessions, each end as it was, and its three triggers.
      db.transaction { c =>
        assertEquals((under(c)._1,ledger(c),triggersOf(c,"ponygirls_account_sessions"),triggersOf(c,"ch_sessions").map(_._1)),(Some("r"),false,Nil,triggers))
        assertEquals(Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)),Some(0))
        assertEquals(Sql.rows(c,"SELECT hash,owner,expires::text FROM ch_sessions")(r => (named(r.getString(1)),r.getString(2),Option(r.getString(3)))).sortBy(_._1),
          List(("ended","b",ends.get("ended")),("ending","a",ends.get("ending")),("plain","a",None)))
        assertEquals(Sql.rows(c,"SELECT column_name||' '||data_type||' '||is_nullable FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='ch_sessions' ORDER BY ordinal_position")(_.getString(1)),
          List("hash text NO","owner text NO","expires timestamp with time zone YES"))
        assertEquals(Sql.rows(c,"SELECT pg_get_constraintdef(k.oid) FROM pg_constraint k WHERE k.conrelid='ch_sessions'::regclass AND k.contype IN('p','f') ORDER BY 1")(_.getString(1)),List("FOREIGN KEY (owner) REFERENCES ch_users(id)","PRIMARY KEY (hash)"))
        // The earlier release's statements run on it: its migrations' own, its lookup of a copied session, its insert.
        exec(c,earlierSessions*)
        assertEquals(Sql.rows(c,earlierLookup,Wire.hash(plain))(_.getString(1)),List("a"))
        assertEquals(Sql.rows(c,earlierLookup,Wire.hash(ending))(_.getString(1)),List("a"))
        assertEquals(Sql.rows(c,earlierLookup,Wire.hash(ended))(_.getString(1)),Nil,"the session past its end is there with its end, and the earlier release refuses it by that end")
        assertEquals(Sql.rows(c,earlierLookup,Wire.hash(ofChanged))(_.getString(1)),Nil,"a session the library held dead is not taken for valid")
        assertEquals(Sql.rows(c,earlierLookup,Wire.hash(ofDisabled))(_.getString(1)),Nil)
      }
      assertEquals(epoch(db),before+5,"every session left the shared table through its trigger")
      assertEquals(down(config)._2.last,"DOWN034.result|absent")
      // The earlier release serves: a session of its own making. Then this release again: both survive the move.
      val between=db.transaction { c => Sql.exec(c,"UPDATE ch_users SET credential=(SELECT credential FROM ch_users WHERE id='b') WHERE id='c'"); planted(c,"b") }
      db.initialize()
      assertEquals(db.transaction(c => (under(c),ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1))),moved)
      assertEquals((auth.browser(plain).user.id,auth.browser(ending).user.id,auth.browser(between).user.id),("a","a","b"))
      assert(List(ended,ofDisabled,ofChanged).forall(refused(auth,_)))
      assertEquals(db.transaction(c => Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1))),Some(3))
    }
  }}

  test("down-034 on a database whose sessions have not moved, or on which the earlier release's table stands: DOWN034.result|absent, exit 0, nothing changed; without the library's table under a view of that name it is refused") { left { (config,db) =>
    val secret=db.transaction(planted(_,"a"))
    def state()=db.transaction(c => (under(c)._1,ledger(c),Sql.one(c,"SELECT count(*) FROM ch_sessions")(_.getInt(1)),triggersOf(c,"ch_sessions")))
    val before=state()
    List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config),"expect_plan"->"0")).foreach { variables =>
      val (exit,lines)=down(config,variables*)
      assertEquals((exit,lines),(0,List(s"DOWN034.database|${OwnedDatabase.name(config)}","DOWN034.result|absent")),variables.toString)
      assertEquals(state(),before)
    }
    assert(secret.nonEmpty)
    // A view under the name in a database that has not the library's table: not what migration 034 left.
    db.transaction { c => exec(c,"DROP TABLE ch_sessions","CREATE VIEW ch_sessions AS SELECT 'x'::text AS moved","DROP TABLE ponygirls_account_sessions") }
    val (exit,lines)=down(config)
    assertEquals((exit,lines.takeRight(2)),(3,List("DOWN034.missing|public.ponygirls_account_sessions","DOWN034.result|refused-missing-objects")),lines.mkString("\n"))
  }}

  test("down-034 takes back only the view that migration 034 left, which it knows from the catalog and without running a view's query: another view under the name, with every table of the move there, is refused in every mode with exit 3 before a plan is offered, and nothing changes: a view of other columns, one with the column and another text, one with the text and a second column, one that gives the migration's text from another query, and one whose query advances a sequence, which stays where it was; a view put there between the preflight and the apply's lock is refused inside the apply's transaction and stays, its query not run, with the sessions, the triggers and the ledger row") { OwnedDatabase.created("shared_sessions") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    assert(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2.nonEmpty)
    val database=OwnedDatabase.name(config)
    // A sequence that a view's query advances when the view is evaluated: an advance survives any rollback, so the
    // sequence shows whether the script ran the query of a view it then refused.
    db.transaction(c => exec(c,"CREATE SEQUENCE shared_sessions_evaluated"))
    val evaluating="CREATE VIEW ch_sessions AS SELECT nextval('shared_sessions_evaluated')::text AS moved"
    /** What the script must leave alone: what is under the name with its columns, the ledger row, Chronicle's triggers on
      * the library's table and its sessions, and that no table of the earlier release is there; and whether the
      * sequence was ever advanced. */
    def state()=db.transaction(c => (kindUnder(c),Sql.rows(c,"SELECT a.attname::text FROM pg_attribute a WHERE a.attrelid='ch_sessions'::regclass AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum")(_.getString(1)),
      ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1),Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)),
      Sql.one(c,"SELECT is_called FROM shared_sessions_evaluated")(_.getBoolean(1))))
    assertEquals(state(),(Some("v"),List("moved"),true,triggers,Some(1),Some(false)))
    assertEquals(down(config)._2.last,"DOWN034.result|preflight-complete")
    val modes=List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"0"))
    List("CREATE VIEW ch_sessions AS SELECT 'x'::text AS other" -> List("other"),
      "CREATE VIEW ch_sessions AS SELECT 'x'::text AS moved" -> List("moved"),
      s"CREATE VIEW ch_sessions AS SELECT '$view'::text AS moved, 1 AS more" -> List("moved","more"),
      evaluating -> List("moved"),
      // The migration's text as the row, from a query that is not the migration's: the definition decides, not the row.
      s"CREATE VIEW ch_sessions AS SELECT format('%s','$view') AS moved" -> List("moved")).foreach { (another,columns) =>
      db.transaction(c => exec(c,"DROP VIEW ch_sessions",another))
      assertEquals(state(),(Some("v"),columns,true,triggers,Some(1),Some(false)))
      modes.foreach { variables =>
        val (exit,lines)=down(config,variables*)
        assertEquals((exit,lines),(3,List(s"DOWN034.database|$database","DOWN034.result|refused-another-view")),s"$another $variables")
        assertEquals(state(),(Some("v"),columns,true,triggers,Some(1),Some(false)),s"$another $variables: nothing changed, and the view's query was not run")
      }
    }
    // The view of 034 again, as its migration leaves it; its preflight offers a plan.
    db.transaction { c => exec(c,"DROP VIEW ch_sessions"); migrate(c) }
    val (preflightExit,preflight)=down(config)
    assertEquals((preflightExit,preflight.last,db.transaction(under)),(0,"DOWN034.result|preflight-complete",(Some("v"),Some(view))),preflight.mkString("\n"))
    // Between that preflight and the apply's lock another view is put under the name. A barrier in PostgreSQL, no
    // timing: this connection holds the view shared, the apply's own first check passes beside it, its transaction
    // waits for the view behind this lock, and only then is the view replaced here and the lock released.
    val holder=java.sql.DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Config.credential(config.databasePasswordFile))
    try {
      holder.setAutoCommit(false)
      exec(holder,"LOCK TABLE ch_sessions IN ACCESS SHARE MODE")
      val pid=Sql.one(holder,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val applying=Future(down(config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN034.plan")))(scala.concurrent.ExecutionContext.global)
      McpTestFixtures.await(IO.blocking(db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid))",pid)(_.getInt(1)).get)))(_>=1).unsafeRunSync()
      exec(holder,"DROP VIEW ch_sessions",evaluating)
      holder.commit()
      val (exit,lines)=Await.result(applying,30.seconds)
      assertEquals((exit,lines.last),(3,"DOWN034.result|refused-another-view"),lines.mkString("\n"))
      assertEquals(state(),(Some("v"),List("moved"),true,triggers,Some(1),Some(false)),"refused inside the transaction, and the view's query was not run there either")
    } finally { try holder.rollback() finally holder.close() }
  }}}

  // What is under the name decides before anything else, by its kind in the catalog: nothing or a table is the state
  // before the move, a view is identified (the case above), and every other relation is refused, as
  // down-035-shared-tokens.sql refuses one. Nothing is read from it: the script asks pg_class alone. Put there while
  // the apply or the dry run waits for its lock, such a relation meets the same refusal with the same two lines: one
  // that LOCK TABLE takes (a partitioned table) from the check inside the transaction, one that it does not take
  // (each of the six other kinds) from the lock statement, whose SQLSTATE 42809 the script catches, and no other. The
  // kind in the line is then the one that LOCK TABLE refused, which the script takes from that error's detail and not
  // from the name: the refused relation is not held, and the name can hold another thing a statement later. Each of
  // PostgreSQL's six texts is met here, so a server that words one otherwise fails this case (the script would print
  // `?` for it). Without its lock the script goes no further, whatever the name holds afterwards. A name that holds
  // nothing when the lock is taken, and a lock that is not granted, are PostgreSQL's own errors, 42P01 and 55P03, and
  // no refusal of the script's. Either way nothing has changed.
  test("down-034 refuses, in every mode and before a plan, a relation under the name that is neither a table nor a view, here a materialized view: DOWN034.relation|m, DOWN034.result|refused-another-relation, exit 3, and nothing changes; one put there while the apply or the dry run waits for its lock (a partitioned table, a materialized view, a sequence, a composite type, a foreign table, an index, a partitioned index) is refused with the same lines and named by its kind, whether LOCK TABLE takes it or refuses it, and stays refused, under the kind that was refused, when the view of 034 is under the name again as soon as another session can know of the refusal; a name that holds nothing by then, and a lock that is not granted within the script's 5 s, end the script with PostgreSQL's own error; the lock that is taken is held by the script's transaction at its next statement") { OwnedDatabase.created("shared_sessions") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    assert(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2.nonEmpty)
    val database=OwnedDatabase.name(config)
    db.transaction(c => exec(c,"DROP VIEW ch_sessions","CREATE MATERIALIZED VIEW ch_sessions AS SELECT 'x'::text AS moved"))
    def state()=db.transaction(c => (kindUnder(c),ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1),Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1))))
    val before=state()
    assertEquals(before,(Some("m"),true,triggers,Some(1)))
    List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"0")).foreach { variables =>
      val (exit,lines)=down(config,variables*)
      assertEquals((exit,lines),(3,List(s"DOWN034.database|$database","DOWN034.relation|m","DOWN034.result|refused-another-relation")),variables.toString)
      assertEquals(state(),before,s"$variables: nothing changed")
    }
    /** Whatever is under the name is dropped. */
    def clear(c: Connection): Unit = kindUnder(c).foreach(kind => exec(c,kind match { case "v" => "DROP VIEW ch_sessions"; case "m" => "DROP MATERIALIZED VIEW ch_sessions"; case "S" => "DROP SEQUENCE ch_sessions"
      case "c" => "DROP TYPE ch_sessions"; case "i"|"I" => "DROP INDEX ch_sessions"; case "f" => "DROP FOREIGN TABLE ch_sessions"; case _ => "DROP TABLE ch_sessions" }))
    // What a foreign table and a partitioned index stand on: a wrapper without a handler and its server, a partitioned table.
    db.transaction(c => exec(c,"CREATE FOREIGN DATA WRAPPER shared_sessions_wrapper","CREATE SERVER shared_sessions_server FOREIGN DATA WRAPPER shared_sessions_wrapper","CREATE TABLE shared_sessions_partitioned(x int) PARTITION BY LIST (x)"))
    val materialized="CREATE MATERIALIZED VIEW ch_sessions AS SELECT 'x'::text AS moved"
    val partitioned="CREATE TABLE ch_sessions(moved text) PARTITION BY LIST (moved)"
    /** The kinds that LOCK TABLE refuses (the experiment of round 5: SQLSTATE 42809 for each, and for no other). */
    val refusedByTheLock=List("m"->materialized,"S"->"CREATE SEQUENCE ch_sessions","c"->"CREATE TYPE ch_sessions AS (moved text)","f"->"CREATE FOREIGN TABLE ch_sessions(moved text) SERVER shared_sessions_server",
      "i"->"CREATE INDEX ch_sessions ON ch_users(login)","I"->"CREATE INDEX ch_sessions ON shared_sessions_partitioned(x)")
    /** The view of 034 again and its preflight; then the apply with that preflight's plan, or the dry run, which waits
      * for its lock while the holder does `during` (`behindItsLock`). The script's exit, its lines, and the SQLSTATE
      * of each error that it ended with. */
    def waiting(dryRun: Boolean,released: Future[CheckChild.Result] => Unit = _ => (),keeps: Boolean=false,echo: Boolean=false)(during: Connection => Unit): (Int,List[String],List[String]) = {
      db.transaction { c => clear(c); migrate(c) }
      val (preflightExit,preflight)=down(config)
      assertEquals((preflightExit,preflight.last,db.transaction(under)),(0,"DOWN034.result|preflight-complete",(Some("v"),Some(view))),preflight.mkString("\n"))
      val variables=if(dryRun) List("mode"->"dry-run") else List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN034.plan"))
      val ran=behindItsLock(config,db,(if(echo) List("ECHO"->"queries") else Nil)++(("VERBOSITY"->"sqlstate")::variables),released=released,keeps=keeps)(during)
      (ran.exit,ran.out.linesIterator.toList,states(ran))
    }
    /** The refusal of a relation of `kind`: its two lines and no other, so that no plan was offered, and the script's
      * own error (P0001), not one of PostgreSQL's. */
    def refused(kind: String)=(3,List(s"DOWN034.database|$database",s"DOWN034.relation|$kind","DOWN034.result|refused-another-relation"),List("P0001"))
    List(false,true).foreach { dryRun =>
      // Put under the name behind the lock: a relation that LOCK TABLE takes, and each kind that it refuses.
      (("p"->partitioned)::refusedByTheLock).foreach { (kind,make) =>
        assertEquals((waiting(dryRun)(holder => exec(holder,"DROP VIEW ch_sessions",make)),state()),(refused(kind),before.copy(_1=Some(kind))),s"$make, dry run $dryRun")
      }
      // Without its lock the script goes no further. Its lines alone do not show that: the check that follows the
      // lock would refuse the same relation with the same two lines. So the statements are read (with ECHO=queries
      // psql prints each as it sends it): after the refused lock the script sends the read of its record, ROLLBACK
      // and its refusal, and nothing that reads the catalog or asks for a lock.
      val sent=waiting(dryRun,echo=true)(holder => exec(holder,"DROP VIEW ch_sessions",materialized))._2.filter(_.nonEmpty)
      val afterItsLock=sent.drop(sent.indexOf("END $$;")+1)
      assertEquals((sent.contains("END $$;"),afterItsLock.filterNot(_.startsWith("DOWN034.")).map(_.takeWhile(_!=' ').stripSuffix(";")),afterItsLock.filter(line => line.contains("pg_class") || line.contains("LOCK TABLE")),afterItsLock.filter(_.startsWith("DOWN034."))),
        (true,List("SELECT","ROLLBACK","DO"),Nil,List("DOWN034.relation|m","DOWN034.result|refused-another-relation")),s"what the script sends after its refused lock, dry run $dryRun")
      // The view dropped behind the lock and nothing put there: PostgreSQL's own error, and no refusal of the script's.
      assertEquals((waiting(dryRun)(holder => exec(holder,"DROP VIEW ch_sessions")),state()),((3,List(s"DOWN034.database|$database"),List("42P01")),before.copy(_1=None)),s"nothing under the name, dry run $dryRun")
      // The refusal stands, under the kind that was refused, whatever the name holds afterwards: without its lock the
      // script goes no further. The name is changed back at the earliest instant at which another session can know
      // that the lock was refused. A witness asks for the view shared while the script waits for it: its request
      // queues behind the script's and is answered only when the script's refused attempt has let the old view's
      // lock go (answered 42809 itself: the name holds the materialized view). Then the view of 034 is put back. A
      // writer holds ch_users, the table that a script which went on would ask for next, and wait: it ends once the
      // script has ended or waits there. A script that had gone on would now find the view of 034 and take the move
      // back. (No barrier can stand between the lock's answer and the script's record of the kind, one statement of
      // one session without a wait: that the record does not come from the name is the script's construction, which
      // no case can fail.)
      val (writer,writerPid)=barrier(config); val (witness,witnessPid)=barrier(config)
      try {
        exec(writer,"LOCK TABLE ch_users IN ROW EXCLUSIVE MODE")
        var witnessed=Future.successful(Option.empty[String])
        val ran=waiting(dryRun,released = running => {
          assertEquals(Await.result(witnessed,30.seconds),Some("42809"),"the witness's own request for the name")
          db.transaction { c => clear(c); migrate(c) }
          McpTestFixtures.await(IO.blocking(running.isCompleted || waitingFor(db,writerPid)>=1))(identity).unsafeRunSync()
          writer.commit()
        })(holder => {
          witnessed=Future(try { exec(witness,"LOCK TABLE ch_sessions IN ACCESS SHARE MODE"); None } catch { case failure: SQLException => Some(failure.getSQLState) })(scala.concurrent.ExecutionContext.global)
          McpTestFixtures.await(IO.blocking(db.transaction(c => Sql.one(c,waits,witnessPid)(_.getInt(1)).get)))(_>=1).unsafeRunSync()
          exec(holder,"DROP VIEW ch_sessions",materialized)
        })
        assertEquals((ran,db.transaction(under),state()),(refused("m"),(Some("v"),Some(view)),before.copy(_1=Some("v"))),s"the view of 034 under the name again after the refused lock, dry run $dryRun")
      } finally let(writer,witness)
    }
    // The lock not granted: the holder keeps the view until the apply has ended. PostgreSQL's own error, 55P03, and no
    // refusal of the script's; nothing has changed. This part waits 5 s of real time: the time is the script's own
    // lock_timeout, which the script sets for itself and takes from no caller, so the case cannot give it a shorter one.
    assertEquals((waiting(dryRun=false,keeps=true)(_ => ()),db.transaction(under),state()),((3,List(s"DOWN034.database|$database"),List("55P03")),(Some("v"),Some(view)),before.copy(_1=Some("v"))),"the lock not granted")
    // The lock that the block takes is held by the script's transaction after the block, at its next statement. A
    // writer holds ch_users: the dry run takes its first lock and is seen waiting for its second, and the locks of
    // its session on the two relations are then the view exclusively, granted, and ch_users shared, waited for.
    db.transaction { c => clear(c); migrate(c) }
    val (writer,writerPid)=barrier(config)
    try {
      exec(writer,"LOCK TABLE ch_users IN ROW EXCLUSIVE MODE")
      val running=Future(child(script,config,Map.empty,"mode"->"dry-run"))(scala.concurrent.ExecutionContext.global)
      McpTestFixtures.await(IO.blocking(waitingFor(db,writerPid)))(_>=1).unsafeRunSync()
      assertEquals(db.transaction(c => Sql.rows(c,"SELECT r.relname::text,l.mode,l.granted FROM pg_locks l JOIN pg_class r ON r.oid=l.relation JOIN pg_stat_activity a ON a.pid=l.pid WHERE ?=ANY(pg_blocking_pids(a.pid)) AND l.locktype='relation' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND r.relname IN('ch_sessions','ch_users') ORDER BY 1,2",writerPid)(r =>
        (r.getString(1),r.getString(2),r.getBoolean(3)))),List(("ch_sessions","AccessExclusiveLock",true),("ch_users","ShareLock",false)),"the locks of the script's session while it waits for ch_users")
      writer.commit()
      val ran=Await.result(running,30.seconds)
      assertEquals((ran.exit,ran.out.linesIterator.toList.last,db.transaction(under),state()),(0,"DOWN034.result|dry-run-complete",(Some("v"),Some(view)),before.copy(_1=Some("v"))))
    } finally let(writer)
  }}}

  // A table under the name is the state before the move, and the script answers it so wherever it finds it: at its
  // first check, and again once it has its lock. Found only there, the table was put under the name while the script
  // waited for that lock: here the view is dropped and the earlier release's table made, by one transaction. The
  // lock that the script is given is then on that table, there is no move to take back, and it says `absent` and
  // exits 0 as its first check would have, where it refused before with the text of a view that is not the
  // migration's. Shown by that replacement behind the lock (the barrier of the cases above). Two runs of the script
  // do not show it: the second of two runs waits at its first check, and ends there (the case's second part).
  test("down-034 answers a table that it finds under the name once it has its lock as it answers one at its first check: where the view is dropped and the earlier release's table is put under the name while the apply or the dry run waits for its lock, DOWN034.result|absent, exit 0, no other line and no error, and nothing changes; a run of any mode that is started while an apply holds the name waits at its first check instead and, when that apply has taken the move back, ends with PostgreSQL's own error (XX000), exit 3, the database's line alone, and has changed nothing") { OwnedDatabase.created("shared_sessions") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    assert(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2.nonEmpty)
    val database=OwnedDatabase.name(config)
    def apply(preflight: List[String])=List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN034.plan"))
    /** The preflight of a database that migration 034 left: its lines. */
    def preflight(): List[String] = {
      val (exit,lines)=down(config)
      assertEquals((exit,lines.last,db.transaction(under)),(0,"DOWN034.result|preflight-complete",(Some("v"),Some(view))),lines.mkString("\n"))
      lines
    }
    /** What is under the name, the ledger row, Chronicle's triggers on the library's table, and how many sessions it holds. */
    def state()=db.transaction(c => (kindUnder(c),ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1),Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1))))
    // The script gives this answer as soon as it has its first lock, before it asks for either of its two other
    // locks, which a table under the name does not need: a reader of the library's table, a session of its own that
    // has that table shared from before the script starts until the script has ended, does not keep the answer back
    // (the script's third lock would wait for the reader, and end with 55P03 after the script's 5 s).
    List(false,true).foreach { dryRun =>
      val plan=preflight()
      val (reader,_)=barrier(config)
      val ran=try {
        exec(reader,"LOCK TABLE ponygirls_account_sessions IN ACCESS SHARE MODE")
        behindItsLock(config,db,("VERBOSITY"->"sqlstate")::(if(dryRun) List("mode"->"dry-run") else apply(plan)))(holder => exec(holder,("DROP VIEW ch_sessions"::earlierSessions)*))
      } finally let(reader)
      assertEquals(((ran.exit,ran.out.linesIterator.toList,states(ran)),state()),((0,List(s"DOWN034.database|$database","DOWN034.result|absent"),Nil),(Some("r"),true,triggers,Some(1))),s"a table under the name behind the lock, the library's table held by a reader, dry run $dryRun")
      // The table is empty and the session is in the library's table still: the migration's view again.
      db.transaction { c => exec(c,"DROP TABLE ch_sessions"); migrate(c) }
    }
    // A run that is started while another run holds the name does not come to its lock. A writer holds ch_users: an
    // apply takes the name and waits there, inside its transaction that changes. A second run, of each mode, is then
    // seen waiting for the first: at its first check, whose comparison of the view's definition asks for the view
    // shared. The writer ends, the first takes the move back, and the view that the second waited for is gone:
    // PostgreSQL's own error (XX000, could not open relation), exit 3, the database's line alone, and nothing changed
    // by the second. Barriers only: the second waits, under its lock_timeout, until the first has committed.
    List("preflight","dry run","apply").foreach { mode =>
      val plan=preflight()
      val variables=mode match { case "preflight" => Nil; case "dry run" => List("mode"->"dry-run"); case _ => apply(plan) }
      val (writer,writerPid)=barrier(config)
      try {
        exec(writer,"LOCK TABLE ch_users IN ROW EXCLUSIVE MODE")
        val first=Future(child(script,config,Map.empty,apply(plan)*))(scala.concurrent.ExecutionContext.global)
        McpTestFixtures.await(IO.blocking(waitingFor(db,writerPid)))(_>=1).unsafeRunSync()
        val firstPid=db.transaction(c => Sql.one(c,"SELECT pid FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid))",writerPid)(_.getInt(1)).get)
        val second=Future(child(script,config,Map.empty,(("VERBOSITY"->"sqlstate")::variables)*))(scala.concurrent.ExecutionContext.global)
        McpTestFixtures.await(IO.blocking(waitingFor(db,firstPid)))(_>=1).unsafeRunSync()
        // Where the second waits: for the view, shared (its own lock statement would ask for it exclusively).
        assertEquals(db.transaction(c => Sql.rows(c,"SELECT r.relname::text,l.mode,l.granted FROM pg_locks l JOIN pg_class r ON r.oid=l.relation JOIN pg_stat_activity a ON a.pid=l.pid WHERE ?=ANY(pg_blocking_pids(a.pid)) AND l.locktype='relation' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND r.relname='ch_sessions'",firstPid)(r =>
          (r.getString(1),r.getString(2),r.getBoolean(3)))),List(("ch_sessions","AccessShareLock",false)),s"$mode: what the second run waits for")
        writer.commit()
        val (one,two)=(Await.result(first,30.seconds),Await.result(second,30.seconds))
        assertEquals(((one.exit,one.out.linesIterator.toList.last),(two.exit,two.out.linesIterator.toList,states(two))),((0,"DOWN034.result|applied"),(3,List(s"DOWN034.database|$database"),List("XX000"))),mode)
        assertEquals((state(),db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_sessions")(_.getInt(1)))),((Some("r"),false,Nil,Some(0)),Some(1)),s"$mode: what the first apply left, and nothing else")
      } finally let(writer)
      // Moved again for the next mode: migration 034 on the table that the first apply made.
      db.transaction(migrate)
    }
  }}}

  // The transaction that changes is at READ COMMITTED whatever isolation level its caller's session has by default: the
  // script states the level. Its first lock statement stands in a block, and a block takes a snapshot where LOCK TABLE
  // alone takes none: at REPEATABLE READ or SERIALIZABLE that would be the transaction's one snapshot, taken before
  // the lock is granted, and the checks and the counts would read the state from before the wait. Shown twice. By a
  // sign-in while the script waits for its lock: the apply finds another plan than its preflight's and refuses, and
  // the dry run counts the new session. And by the level itself, read inside the transaction: a trigger of this
  // case's on the library's table, which the script's DELETE FROM that table fires once, for the statement, says the
  // level of the transaction it runs in as a NOTICE on the script's error stream; a transaction of the same caller
  // that states no level (the control) is at the caller's default.
  test("down-034's transaction that changes is at READ COMMITTED whatever isolation level its caller's session has by default (read committed, repeatable read, serializable), and reads, once it has its lock, what was committed while it waited for it: a session made behind the lock makes the apply refuse (DOWN034.result|refused-unconfirmed, exit 3, nothing changed) and is counted by the dry run; an apply by a caller whose default is serializable takes the move back") { OwnedDatabase.created("shared_sessions") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    def signIn(): Unit = assert(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2.nonEmpty)
    signIn()
    val database=OwnedDatabase.name(config)
    val said="shared_sessions_level="
    db.transaction(c => exec(c,s"CREATE FUNCTION shared_sessions_level() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN RAISE NOTICE '$said%', current_setting('transaction_isolation'); RETURN NULL; END $$$$",
      "CREATE TRIGGER shared_sessions_level BEFORE DELETE ON ponygirls_account_sessions FOR EACH STATEMENT EXECUTE FUNCTION shared_sessions_level()"))
    /** The levels that the trigger said during a run, one for each DELETE FROM the library's table. */
    def levels(ran: CheckChild.Result): List[String] = ran.err.linesIterator.collect { case line if line.contains(said) => line.drop(line.indexOf(said)+said.length).trim }.toList
    /** What the caller's session has by default, as PGOPTIONS gives it (a space in a value is written `\ `). */
    def caller(level: Option[String]): Map[String,String] = level.map(value => Map("PGOPTIONS"->s"-c default_transaction_isolation=${value.replace(" ","\\ ")}")).getOrElse(Map.empty)
    def apply(preflight: List[String])=List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN034.plan"))
    /** What is under the name, the ledger row, Chronicle's triggers on the library's table, and how many sessions it holds. */
    def state()=db.transaction(c => (under(c),ledger(c),triggersOf(c,"ponygirls_account_sessions").map(_._1).filter(triggers.contains),Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)).get))
    val unstated=Files.createTempFile("chronicle-shared-sessions-level-",".sql")
    try {
      Files.writeString(unstated,"BEGIN;\nDELETE FROM public.ponygirls_account_sessions WHERE false;\nROLLBACK;\n")
      for(level <- List(None,Some("repeatable read"),Some("serializable")); dryRun <- List(false,true)) {
        val what=s"a sign-in behind the lock: ${level.getOrElse("read committed")}, ${if(dryRun) "dry run" else "apply"}"
        assertEquals(levels(child(unstated,config,caller(level))),List(level.getOrElse("read committed")),s"$what: the control, a transaction of this caller that states no level")
        val (preflightExit,preflight)=downAs(config,caller(level))
        val before=state()
        assertEquals((preflightExit,preflight.last,printed(preflight)("DOWN034.sessions.held"),before._1,before._2,before._3),(0,"DOWN034.result|preflight-complete",before._4.toString,(Some("v"),Some(view)),true,triggers),preflight.mkString("\n"))
        val ran=behindItsLock(config,db,if(dryRun) List("mode"->"dry-run") else apply(preflight),caller(level))(_ => signIn())
        val lines=ran.out.linesIterator.toList
        // The dry run reaches its DELETE, at READ COMMITTED; the refused apply does not reach it.
        assertEquals((ran.exit,lines.last,printed(lines)("DOWN034.sessions.held"),levels(ran)),
          if(dryRun) (0,"DOWN034.result|dry-run-complete",(before._4+1).toString,List("read committed")) else (3,"DOWN034.result|refused-unconfirmed",(before._4+1).toString,Nil),s"$what\n${lines.mkString("\n")}")
        assertEquals(state(),before.copy(_4=before._4+1),s"$what: nothing changed but the new session")
      }
      // Nothing is committed meanwhile: the apply of a caller whose default is serializable, at READ COMMITTED as well.
      val serializable=caller(Some("serializable"))
      val (preflightExit,preflight)=downAs(config,serializable)
      assertEquals((preflightExit,preflight.last,state()._4),(0,"DOWN034.result|preflight-complete",7),preflight.mkString("\n"))
      val ran=child(script,config,serializable,apply(preflight)*)
      val lines=ran.out.linesIterator.toList
      assertEquals((ran.exit,lines.last,printed(lines)("DOWN034.sessions.copied_back"),levels(ran)),(0,"DOWN034.result|applied","7",List("read committed")),lines.mkString("\n"))
      assertEquals(db.transaction(c => (kindUnder(c),ledger(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)),Sql.one(c,"SELECT count(*) FROM ch_sessions")(_.getInt(1)))),(Some("r"),false,Some(0),Some(7)))
    } finally Files.delete(unstated)
  }}}
}

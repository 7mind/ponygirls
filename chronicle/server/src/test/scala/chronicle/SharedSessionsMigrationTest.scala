package chronicle

import chronicle.api.*
import java.nio.file.{Files,Path}
import java.sql.{Connection,SQLException}
import java.util.UUID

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
    val kind=Sql.one(c,"SELECT c.relkind::text FROM pg_class c WHERE c.relname='ch_sessions' AND c.relnamespace=current_schema()::regnamespace")(_.getString(1))
    (kind,if(kind.contains("v")) Sql.one(c,"SELECT moved FROM ch_sessions")(_.getString(1)) else None)
  }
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
  private def down(config: Config,variables: (String,String)*): (Int,List[String]) = {
    Check(Files.isRegularFile(script),"test",s"missing script $script")
    val psql=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGDATABASE"->OwnedDatabase.name(config))
    val ran=CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1")++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",script.toString),sys.env,connection,CheckChild.limit)
    (ran.exit,ran.out.linesIterator.toList)
  }
  private def printed(lines: List[String]): Map[String,String] = lines.map(_.split('|')).collect { case Array(key,value) => key->value }.toMap
  private def downApplied(config: Config): Map[String,String] = {
    val (preflightExit,preflight)=down(config)
    assertEquals((preflightExit,preflight.last),(0,"DOWN034.result|preflight-complete"),preflight.mkString("\n"))
    val (appliedExit,applied)=down(config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config),"expect_plan"->printed(preflight)("DOWN034.plan"))
    assertEquals((appliedExit,applied.last),(0,"DOWN034.result|applied"),applied.mkString("\n"))
    printed(applied)
  }

  test("down-034 takes the move back: it copies back the sessions that are valid by the rows alone, each with its end, and none that the library holds dead; it leaves the earlier release's table with its triggers, the library's table empty and without Chronicle's triggers, and no ledger row; the earlier release's statements work on it, and a start of this release moves again") { OwnedDatabase.created("shared_sessions") { base =>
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
      // The preflight: counts, a plan, no change; it prints no row, owner or digest.
      val (preflightExit,preflight)=down(config)
      assertEquals((preflightExit,printed(preflight)-"DOWN034.plan"),(0,Map("DOWN034.database"->OwnedDatabase.name(config),"DOWN034.sessions.held"->"5","DOWN034.sessions.copied_back"->"2",
        "DOWN034.sessions.not_copied.disabled_owner"->"1","DOWN034.sessions.not_copied.identity_not_the_owners"->"1","DOWN034.sessions.not_copied.past_their_end"->"1",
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
      assertEquals(applied("DOWN034.sessions.copied_back"),"2")
      // What it leaves: the earlier release's table, with the two sessions and their ends, and its three triggers.
      db.transaction { c =>
        assertEquals((under(c)._1,ledger(c),triggersOf(c,"ponygirls_account_sessions"),triggersOf(c,"ch_sessions").map(_._1)),(Some("r"),false,Nil,triggers))
        assertEquals(Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)),Some(0))
        assertEquals(Sql.rows(c,"SELECT owner,expires IS NOT NULL,hash=? OR hash=? FROM ch_sessions ORDER BY expires NULLS FIRST",Wire.hash(plain),Wire.hash(ending))(r => (r.getString(1),r.getBoolean(2),r.getBoolean(3))),
          List(("a",false,true),("a",true,true)))
        assertEquals(Sql.rows(c,"SELECT column_name||' '||data_type||' '||is_nullable FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='ch_sessions' ORDER BY ordinal_position")(_.getString(1)),
          List("hash text NO","owner text NO","expires timestamp with time zone YES"))
        assertEquals(Sql.rows(c,"SELECT pg_get_constraintdef(k.oid) FROM pg_constraint k WHERE k.conrelid='ch_sessions'::regclass AND k.contype IN('p','f') ORDER BY 1")(_.getString(1)),List("FOREIGN KEY (owner) REFERENCES ch_users(id)","PRIMARY KEY (hash)"))
        // The earlier release's statements run on it: its migrations' own, its lookup of a copied session, its insert.
        exec(c,earlierSessions*)
        assertEquals(Sql.rows(c,earlierLookup,Wire.hash(plain))(_.getString(1)),List("a"))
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
}

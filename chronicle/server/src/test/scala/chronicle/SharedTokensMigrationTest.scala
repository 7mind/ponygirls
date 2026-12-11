package chronicle

import chronicle.api.*
import java.nio.file.{Files,Path}
import java.sql.{Connection,SQLException}
import java.util.UUID
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import scala.concurrent.{Await,Future}
import scala.concurrent.duration.*

/** Migration 035 and its way back (slice C2b of the credential store's move onto the shared account library;
  * docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.1 to 4.4, 6.4, 6.5 and 6.7): the tokens, issued
  * and configured, move from `ch_tokens` into the library's `ponygirls_account_tokens`, a view is left under the old
  * name, a row that cannot be carried refuses the start, and `scripts/down-035-shared-tokens.sql` takes it all back.
  *
  * Each case has a database of its own in the runner's cluster (OwnedDatabase). No earlier release can be run here, so
  * the database of one is made from this release's: its start, and then that release's table of tokens put under the
  * name, with that release's own statements (`earlierTokens`, the lines of its migrations that this release no longer
  * has or runs only on a table), and what it never writes taken away. Tokens of that release are rows planted in its
  * table as its server writes them: the hash of a secret, and `info`, the server's own encoding of a TokenInfo. Rows
  * that no server writes are planted with their `info` as text. Nothing of a row's secret or digest is printed by a
  * case: where rows are compared, each digest is named first. */
final class SharedTokensMigrationTest extends munit.FunSuite {
  import OwnedDatabase.{connected,service}
  override val munitTimeout=scala.concurrent.duration.Duration(120,"s")
  private val script=Path.of("scripts","down-035-shared-tokens.sql")
  private val sessionsScript=Path.of("scripts","down-034-shared-sessions.sql")
  private val check=Path.of("scripts","check-shared-credentials.sql")
  /** The statements of the release before migration 035 that make `ch_tokens`, each as that release's migration files
    * have it (at ec308e26c: 001.sql:3; 005_static_tokens.sql:1; 030_operate_jobs.sql:5). */
  private val earlierTable="CREATE TABLE IF NOT EXISTS ch_tokens(id uuid PRIMARY KEY, owner text NOT NULL REFERENCES ch_users(id), hash text UNIQUE NOT NULL, info jsonb NOT NULL, revoked boolean NOT NULL DEFAULT false)"
  private val earlierConfigured="ALTER TABLE ch_tokens ADD COLUMN IF NOT EXISTS static_config boolean NOT NULL DEFAULT false"
  private val earlierJobs="ALTER TABLE ch_tokens ADD COLUMN IF NOT EXISTS operate_jobs boolean NOT NULL DEFAULT false"
  private val earlierTokens: List[String] = List(earlierTable,earlierConfigured,earlierJobs)
  /** The statements of that release's server that read and write a token (at ec308e26c, Auth.scala: the bearer's lookup,
    * :299; the list, :319; the mint's insert, :356; a revocation, :363; the job operations' check, :453;
    * StaticTokens.scala: the reconciliation's lock, :33, and its read of the configured ids, :45). */
  private val earlierLookup="SELECT u.id,u.login,t.info,t.id,t.operate_jobs FROM ch_tokens t JOIN ch_users u ON u.id=t.owner WHERE t.hash=? AND NOT t.revoked AND u.enabled"
  private val earlierList="SELECT info,revoked,static_config,operate_jobs FROM ch_tokens WHERE owner=? ORDER BY revoked,static_config DESC,id LIMIT 100"
  private val earlierInsert="INSERT INTO ch_tokens(id,owner,hash,info,operate_jobs) VALUES(?,?,?,?::jsonb,?)"
  private val earlierRevocation="UPDATE ch_tokens SET revoked=true WHERE id=? AND owner=?"
  private val earlierJobCheck="SELECT t.id FROM ch_tokens t JOIN ch_users u ON u.id=t.owner WHERE t.hash=? AND t.owner=? AND NOT t.revoked AND t.operate_jobs AND u.enabled FOR SHARE OF t,u"
  private val earlierReconciliationLock="LOCK TABLE ch_tokens IN SHARE ROW EXCLUSIVE MODE"
  private val earlierConfiguredIds="SELECT id FROM ch_tokens WHERE static_config"
  private val view="moved to ponygirls_account_tokens by migration 035; before an older release starts, run chronicle/scripts/down-035-shared-tokens.sql"
  /** The release before migration 034, for the cases in which both moves run in one phase: its table of sessions with
    * its triggers (at 3785928dd: 001.sql:3 with the end nullable, 020; the triggers of 009 and 020), its lookup of a
    * cookie (Auth.scala:208), and Chronicle's triggers on the library's table, which that release does not have. */
  private val earlierSessions=List("CREATE TABLE IF NOT EXISTS ch_sessions(hash text PRIMARY KEY, owner text NOT NULL REFERENCES ch_users(id), expires timestamptz)",
    "CREATE TRIGGER ch_security_sessions AFTER DELETE ON ch_sessions FOR EACH ROW EXECUTE FUNCTION ch_advance_security_epoch()",
    "CREATE TRIGGER ch_security_truncate AFTER TRUNCATE ON ch_sessions FOR EACH STATEMENT EXECUTE FUNCTION ch_advance_security_epoch()",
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
  private val earlierSessionLookup="SELECT u.id,u.login FROM ch_sessions s JOIN ch_users u ON u.id=s.owner WHERE s.hash=? AND (s.expires IS NULL OR s.expires>clock_timestamp()) AND u.enabled"
  private val sessionTriggers=List("ch_security_session_update","ch_security_sessions","ch_security_truncate")
  private val uuid="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"

  private def exec(c: Connection,statements: String*): Unit = statements.foreach(sql => scala.util.Using.resource(c.createStatement())(_.execute(sql)))
  /** The database as the release before migration 035 leaves it: its table of tokens under the name, no ledger row 35,
    * and the library's token table as that release makes it and never writes it (empty). `layout`: the statements
    * that make the table. */
  private def earlier(db: Database,layout: List[String]=earlierTokens): Unit = db.transaction { c =>
    exec(c,"DROP VIEW ch_tokens")
    exec(c,layout*)
    exec(c,"DELETE FROM ch_schema_migrations WHERE version=35","DELETE FROM ponygirls_account_tokens")
  }
  /** The same database made the one of the release before migration 034 as well: its table of sessions with its
    * triggers, no ledger row 34, the library's sessions and fingerprints gone and Chronicle's triggers on its table. */
  private def beforeSessions(db: Database): Unit = db.transaction { c =>
    exec(c,"DROP VIEW ch_sessions")
    exec(c,earlierSessions*)
    exec(c,"DELETE FROM ch_schema_migrations WHERE version=34","DELETE FROM ponygirls_account_sessions","DELETE FROM ponygirls_account_users")
    exec(c,sessionTriggers.map(name => s"DROP TRIGGER $name ON ponygirls_account_sessions")*)
  }
  /** A database of the case's own that this release started and that was then made the earlier release's. */
  private def left(run: (Config,Database) => Unit): Unit = OwnedDatabase.created("shared_tokens")(config => service(config) { db => db.initialize(); earlier(db); run(config,db) })
  /** A token of the earlier release: its id and its secret. */
  private final case class Planted(id: UUID,secret: String)
  /** `info` as the earlier release's server writes it: its encoding of a TokenInfo, whose `revoked` is false in every
    * row (the column holds the fact). */
  private def info(id: UUID,name: String,scopes: List[Scope],created: String): String = Wire.encode(TokenInfo.codecJson,TokenInfo(id,name,scopes,created,false)).noSpaces
  /** A token of the earlier release: a row of its table as its server writes one, for a secret in the server's form. */
  private def planted(c: Connection,owner: String,name: String="planted",scopes: List[Scope]=List(Scope.Read),jobs: Boolean=false,configured: Boolean=false,revoked: Boolean=false,
      created: String="2026-12-01T10:00:00Z",id: UUID=UUID.randomUUID(),secret: String=Wire.secret()): Planted = {
    Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info,revoked,static_config,operate_jobs) VALUES(?,?,?,?::jsonb,?,?,?)",id,owner,Wire.hash(secret),info(id,name,scopes,created),revoked,configured,jobs)
    Planted(id,secret)
  }
  /** A row that no server writes: its `info` as text (`%s` in it stands for the row's id), its hash and the right. */
  private def written(c: Connection,json: String,hash: String=Wire.hash(Wire.secret()),jobs: Boolean=false): UUID = {
    val id=UUID.randomUUID()
    Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info,operate_jobs) VALUES(?,'a',?,?::jsonb,?)",id,hash,json.replace("%s",id.toString),jobs)
    id
  }
  /** Hexadecimal text in upper case, with the letter A in the place of its first digit: a text of digits alone is the
    * same text in either case, and a random one can be such a text. */
  private def upper(hexadecimal: String): String = "A"+hexadecimal.drop(1).toUpperCase
  /** `info` as text, each of the three values as its JSON text; an empty one is left out. */
  private def text(name: String="\"planted\"",scopes: String="[\"Read\"]",created: String="\"2026-12-01T10:00:00Z\""): String =
    List(Some("\"id\":\"%s\""),Option.when(name.nonEmpty)("\"name\":"+name),Option.when(scopes.nonEmpty)("\"scopes\":"+scopes),Option.when(created.nonEmpty)("\"createdAt\":"+created),
      Some("\"revoked\":false")).flatten.mkString("{",",","}")
  /** Migration 035 alone on `c`, as the start's first phase runs it (PostgresLifecycle.migrate): the file's text, one
    * statement of the connection. */
  private def migrate(c: Connection): Unit = {
    val stream=getClass.getResourceAsStream("/035_shared_tokens.sql")
    Check(stream!=null,"test","missing migration resource")
    exec(c,scala.util.Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString))
  }
  /** What is under the name `ch_tokens`: its kind in the catalog, and for a view the text of its one row. */
  private def under(c: Connection): (Option[String],Option[String]) = {
    val kind=kindUnder(c)
    (kind,if(kind.contains("v")) Sql.one(c,"SELECT moved FROM ch_tokens")(_.getString(1)) else None)
  }
  /** The kind alone: also of a view that has no column `moved`. */
  private def kindUnder(c: Connection,name: String="ch_tokens"): Option[String] =
    Sql.one(c,"SELECT c.relkind::text FROM pg_class c WHERE c.relname=? AND c.relnamespace=current_schema()::regnamespace",name)(_.getString(1))
  private def ledger(c: Connection,version: Int=35): Boolean = Sql.one(c,"SELECT 1 FROM ch_schema_migrations WHERE version=?",version)(_ => true).nonEmpty
  private def triggersOf(c: Connection,table: String): List[String] =
    Sql.rows(c,"SELECT t.tgname::text FROM pg_trigger t JOIN pg_class r ON r.oid=t.tgrelid WHERE r.relname=? AND r.relnamespace=current_schema()::regnamespace AND NOT t.tgisinternal ORDER BY 1",table)(_.getString(1))
  /** A token as the library holds it, without its digest: its id, owner, name, scopes in their order, time of creation
    * (in UTC, to the microsecond), and whether it is revoked and managed by configuration. */
  private final case class Held(id: String,owner: String,name: String,scopes: List[String],created: String,revoked: Boolean,managed: Boolean)
  private def held(c: Connection): List[Held] =
    Sql.rows(c,"SELECT id,owner,name,array_to_string(scopes,' '),to_char(created_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"'),revoked,managed FROM ponygirls_account_tokens ORDER BY name,id")(r =>
      Held(r.getString(1),r.getString(2),r.getString(3),r.getString(4).split(' ').toList,r.getString(5),r.getBoolean(6),r.getBoolean(7)))
  /** Whether the library holds the token `id` under the digest of `secret`. */
  private def digested(c: Connection,id: UUID,secret: String): Boolean =
    Sql.one(c,"SELECT 1 FROM ponygirls_account_tokens WHERE id=? AND digest=?",id.toString,Wire.hash(secret))(_ => true).nonEmpty
  /** The earlier release's table as a case must find it again: how many rows, and a digest over all of them. */
  private def tableState(c: Connection): (Option[Int],Option[String]) =
    (Sql.one(c,"SELECT count(*) FROM ch_tokens")(_.getInt(1)),Sql.one(c,"SELECT coalesce(md5(string_agg(t::text,',' ORDER BY t.id)),'') FROM ch_tokens t")(_.getString(1)))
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
  /** A configured token of `owner` with a token file of its own: its configuration and its secret. */
  private def configured(owner: String,name: String,scopes: List[Scope],jobs: Boolean=false,secret: String=Wire.secret()): (StaticTokenConfig,String) = {
    val file=Files.createTempFile("chronicle-shared-tokens-",".secret")
    Files.setPosixFilePermissions(file,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")); Files.writeString(file,secret)
    (StaticTokenConfig(UUID.randomUUID(),owner,name,scopes,file.toString,jobs),secret)
  }
  private def session(auth: Auth,user: String): Identity = auth.browser(Fixtures.signIn(auth,LoginRequest(user,"synthetic"))._2)
  private def mint(auth: Auth,owner: Identity,name: String,scopes: List[Scope]=List(Scope.Read)): TokenResult =
    auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.MintToken(name,scopes))).asInstanceOf[Result.Token].result
  /** What a secret authenticates as: the owner, the token's id, its typed scopes and the job-operation right; or the
    * refusal's code. */
  private def bearer(auth: Auth,secret: String): Either[String,(String,Option[UUID],List[Scope],Boolean)] =
    try { val identity=auth.bearer(secret); Right((identity.user.id,identity.token.map(_.id),identity.user.scopes,identity.token.exists(_.operateJobs))) } catch { case refusal: DomainError => Left(refusal.code) }
  /** A token as its owner's list shows it. */
  private final case class Listed(id: UUID,name: String,scopes: List[Scope],created: String,revoked: Boolean,source: TokenSource)
  private def listed(auth: Auth,owner: Identity): Set[Listed] =
    auth.tokens(owner).tokens.map(token => Listed(token.info.id,token.info.name,token.info.scopes,token.info.createdAt,token.info.revoked,token.source)).toSet
  /** The start's refusal of a token row that cannot be carried, for `rows` such rows: the text of the design's 4.2. */
  private def refusal(rows: Int): DomainError = DomainError("migration-required",
    s"ch_tokens holds $rows tokens that cannot be moved to the shared account tables; list them with chronicle/scripts/check-shared-credentials.sql (mode=list), remove them by id with the server stopped, then start again")

  // ---- the scripts, as the operator runs them ----
  private def psql(file: Path,config: Config,variables: (String,String)*): (Int,List[String]) = psqlAs(file,config,Map.empty,variables*)
  /** `environment`: what the caller's session has beside its connection, as PGOPTIONS gives it a search path. */
  private def psqlAs(file: Path,config: Config,environment: Map[String,String],variables: (String,String)*): (Int,List[String]) = {
    val ran=child(file,config,environment,variables*)
    (ran.exit,ran.out.linesIterator.toList)
  }
  /** The script's process itself: its exit and its lines, and what it wrote to its error stream. */
  private def child(file: Path,config: Config,environment: Map[String,String],variables: (String,String)*): CheckChild.Result = {
    Check(Files.isRegularFile(file),"test",s"missing script $file")
    val psql=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGDATABASE"->OwnedDatabase.name(config))
    CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1")++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",file.toString),sys.env,connection++environment,CheckChild.limit)
  }
  private def down(config: Config,variables: (String,String)*): (Int,List[String]) = psql(script,config,variables*)
  /** The SQLSTATE of each error on a process's error stream, for a run with `VERBOSITY=sqlstate`: psql then prints an
    * error as its severity and its SQLSTATE. */
  private def states(ran: CheckChild.Result): List[String] = ran.err.linesIterator.collect { case line if line.contains("ERROR:") => line.drop(line.indexOf("ERROR:")+6).trim }.toList
  /** How many sessions wait for a lock that the session `pid` holds. */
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
      exec(holder,"LOCK TABLE ch_tokens IN ACCESS SHARE MODE")
      val pid=Sql.one(holder,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val running=Future(child(script,config,environment,variables*))(scala.concurrent.ExecutionContext.global)
      McpTestFixtures.await(IO.blocking(waitingFor(db,pid)))(_>=1).unsafeRunSync()
      during(holder)
      if(!keeps) holder.commit()
      released(running)
      Await.result(running,30.seconds)
    } finally { try holder.rollback() finally holder.close() }
  }
  /** The statement of the way back's header that names the rows of tokens.refused.row_not_carriable, as the header has
    * it: the predicate said of the library's columns. */
  private lazy val naming: String = {
    val lines=Files.readString(script).linesIterator.toList
    val from=lines.indexWhere(_.startsWith("--   SELECT t.id FROM public.ponygirls_account_tokens t WHERE t.name = ''"))
    val until=lines.indexWhere(_.endsWith("ELSE true END;"),from)
    Check(from>=0 && until>=from,"test","the header's statement was not found")
    lines.slice(from,until+1).map(_.stripPrefix("--")).mkString(" ").trim.stripSuffix(";")
  }
  private def printed(lines: List[String]): Map[String,String] = lines.map(_.split('|')).collect { case Array(key,value) => key->value }.toMap
  /** The preflight and then the apply with the preflight's plan, of the script `file` whose lines begin with `prefix`. */
  private def applied(file: Path,prefix: String,config: Config): Map[String,String] = {
    val (preflightExit,preflight)=psql(file,config)
    assertEquals((preflightExit,preflight.last),(0,s"$prefix.result|preflight-complete"),preflight.mkString("\n"))
    val (appliedExit,lines)=psql(file,config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config),"expect_plan"->printed(preflight)(s"$prefix.plan"))
    assertEquals((appliedExit,lines.last),(0,s"$prefix.result|applied"),lines.mkString("\n"))
    printed(lines)
  }
  /** The check script's count of the token rows that cannot be carried, and the ids its `mode=list` names. */
  private def notCarriable(config: Config): (String,List[String]) = {
    val (exit,lines)=psql(check,config,"mode"->"list")
    assertEquals(exit,0,lines.mkString("\n"))
    (printed(lines.filterNot(_.startsWith("CSC.list.")))("CSC.tokens.not_carriable"),lines.collect { case line if line.startsWith("CSC.list.token|") => line.stripPrefix("CSC.list.token|") })
  }

  test("the move carries the earlier release's tokens, issued and configured, active and revoked, of an enabled and of a disabled owner: each keeps its id, its secret, its name, its scopes in their order with the job-operation right as the scope OperateJobs after them, and whether it is revoked; its time of creation is cut to the microsecond; the table is gone, the view with its text is under the name, the ledger has row 35, the library's table has no trigger and the security epoch stands") { OwnedDatabase.created("shared_tokens") { base =>
    val (reader,readerSecret)=configured("b","configured reader",List(Scope.Ingest))
    val (operator,operatorSecret)=configured("b","configured operator",List(Scope.Read),jobs=true)
    // The declaration of the migrating start: the two configured tokens, and c disabled.
    val config=base.copy(staticTokens=List(reader,operator),users=base.users.map(user => if(user.id=="c") user.copy(enabled=false) else user)); config.validate()
    service(base) { db =>
      db.initialize(); earlier(db)
      val (plain,revoked,jobs,ofDisabled,odd,foreign)=db.transaction { c =>
        // The two configured tokens as that release's reconciliation wrote them, at some earlier start.
        planted(c,"b",name="configured reader",scopes=List(Scope.Ingest),configured=true,created="2026-11-01T09:00:00.123456Z",id=reader.id,secret=readerSecret)
        planted(c,"b",name="configured operator",scopes=List(Scope.Read),jobs=true,configured=true,created="2026-11-01T09:00:00.5Z",id=operator.id,secret=operatorSecret)
        (planted(c,"a",name="plain",scopes=List(Scope.Read,Scope.Raw),created="2026-12-01T10:00:00.123456999Z"),
          planted(c,"a",name="revoked",scopes=List(Scope.Ingest),revoked=true),
          planted(c,"a",name="jobs",scopes=List(Scope.Raw,Scope.Read),jobs=true,created="2026-12-01T10:00:00.120Z"),
          planted(c,"c",name="of a disabled owner"),
          // Rows that the server does not write and that can be carried: a name with a control character, and an
          // `info` that names another id than its row (the row's id is the token's).
          planted(c,"a",name="tab\there"),
          { val other=UUID.randomUUID(); val secret=Wire.secret(); val id=UUID.randomUUID()
            Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info) VALUES(?,'a',?,?::jsonb)",id,Wire.hash(secret),info(other,"another id in info",List(Scope.Read),"2026-12-01T10:00:00Z")); Planted(id,secret) })
      }
      // What the earlier release answers for each secret, by its own lookup: the owner, the row's id and the right.
      val before=db.transaction(c => List(plain,revoked,jobs,ofDisabled,odd,foreign,Planted(reader.id,readerSecret),Planted(operator.id,operatorSecret)).map(token =>
        Sql.one(c,earlierLookup,Wire.hash(token.secret))(r => (r.getString(1),r.getObject(4,classOf[UUID]),r.getBoolean(5)))))
      assertEquals(before,List(Some(("a",plain.id,false)),None,Some(("a",jobs.id,true)),Some(("c",ofDisabled.id,false)),Some(("a",odd.id,false)),Some(("a",foreign.id,false)),Some(("b",reader.id,false)),Some(("b",operator.id,true))))
      // The move alone, as the start's first phase runs it, before any installation: what it carries is its own doing.
      val epochBefore=epoch(db)
      db.transaction { c =>
        migrate(c)
        assertEquals((under(c),ledger(c),triggersOf(c,"ponygirls_account_tokens")),((Some("v"),Some(view)),true,Nil))
        assertEquals(held(c),List(
          Held(foreign.id.toString,"a","another id in info",List("Read"),"2026-12-01T10:00:00.000000Z",false,false),
          Held(operator.id.toString,"b","configured operator",List("Read","OperateJobs"),"2026-11-01T09:00:00.500000Z",false,true),
          Held(reader.id.toString,"b","configured reader",List("Ingest"),"2026-11-01T09:00:00.123456Z",false,true),
          Held(jobs.id.toString,"a","jobs",List("Raw","Read","OperateJobs"),"2026-12-01T10:00:00.120000Z",false,false),
          Held(ofDisabled.id.toString,"c","of a disabled owner",List("Read"),"2026-12-01T10:00:00.000000Z",false,false),
          Held(plain.id.toString,"a","plain",List("Read","Raw"),"2026-12-01T10:00:00.123456Z",false,false),
          Held(revoked.id.toString,"a","revoked",List("Ingest"),"2026-12-01T10:00:00.000000Z",true,false),
          Held(odd.id.toString,"a","tab\there",List("Read"),"2026-12-01T10:00:00.000000Z",false,false)),"each row carried, the time of plain cut and not rounded")
        assert(List(plain,revoked,jobs,ofDisabled,odd,foreign,Planted(reader.id,readerSecret),Planted(operator.id,operatorSecret)).forall(token => digested(c,token.id,token.secret)),"the digests are the rows' hashes")
      }
      assertEquals(epoch(db),epochBefore,"the move writes no session and no user: the security epoch stands")
      // This release's start on that database, with its declaration.
      service(config)(_.initialize())
      val auth=new Auth(db,config)
      assertEquals(db.transaction(c => (under(c),ledger(c),triggersOf(c,"ponygirls_account_tokens"),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1)))),((Some("v"),Some(view)),true,Nil,Some(8)))
      assertEquals(List(plain,revoked,jobs,ofDisabled,odd,foreign).map(token => bearer(auth,token.secret)),List(
        Right(("a",Some(plain.id),List(Scope.Read,Scope.Raw),false)),Left("unauthorized"),Right(("a",Some(jobs.id),List(Scope.Raw,Scope.Read),true)),
        Left("unauthorized"),Right(("a",Some(odd.id),List(Scope.Read),false)),Right(("a",Some(foreign.id),List(Scope.Read),false))),"as each was: the revoked one and the disabled owner's are refused")
      assertEquals(List(readerSecret,operatorSecret).map(bearer(auth,_)),List(Right(("b",Some(reader.id),List(Scope.Ingest),false)),Right(("b",Some(operator.id),List(Scope.Read),true))))
      // The lists: each token with the time of creation its row had, in the text the server prints for it; a
      // configured token keeps its time through the move and the installation that follows it.
      assertEquals(listed(auth,session(auth,"a")),Set(
        Listed(plain.id,"plain",List(Scope.Read,Scope.Raw),"2026-12-01T10:00:00.123456Z",false,TokenSource.Issued),
        Listed(revoked.id,"revoked",List(Scope.Ingest),"2026-12-01T10:00:00Z",true,TokenSource.Issued),
        Listed(jobs.id,"jobs",List(Scope.Raw,Scope.Read),"2026-12-01T10:00:00.120Z",false,TokenSource.Issued),
        Listed(odd.id,"tab\there",List(Scope.Read),"2026-12-01T10:00:00Z",false,TokenSource.Issued),
        Listed(foreign.id,"another id in info",List(Scope.Read),"2026-12-01T10:00:00Z",false,TokenSource.Issued)))
      val ofB=session(auth,"b")
      assertEquals(listed(auth,ofB),Set(
        Listed(reader.id,"configured reader",List(Scope.Ingest),"2026-11-01T09:00:00.123456Z",false,TokenSource.StaticConfig),
        Listed(operator.id,"configured operator",List(Scope.Read),"2026-11-01T09:00:00.500Z",false,TokenSource.StaticConfig)))
      // The account plane names the right, after the typed scopes, to a request that opted into every account scope.
      assertEquals(auth.account(ofB,true)._2.map(token => token.name -> token.scopes).toMap,Map("configured reader"->Vector("Ingest"),"configured operator"->Vector("Read","OperateJobs")))
      assertEquals(auth.account(session(auth,"a"),true)._2.find(_.name=="jobs").map(_.scopes),Some(Vector("Raw","Read","OperateJobs")))
      // The disabled owner's token was kept: with the owner declared enabled it works again, as it was.
      service(config.copy(users=base.users))(_.initialize())
      assertEquals(bearer(new Auth(db,config.copy(users=base.users)),ofDisabled.secret),Right(("c",Some(ofDisabled.id),List(Scope.Read),false)))
    }
  }}

  // Step 2 of the design's 4.2, with the classes of rows that scripts/check-shared-credentials.sql counts as not
  // carriable (SharedCredentialsCheckTest plants the same): the migration's predicate is the script's, so for every
  // class the start refuses exactly the rows that the script counts and lists, and the operator's remedy, the removal
  // of the listed rows by id, lets the start through.
  test("a token row that cannot be carried refuses the start before anything is written, for each class of such a row, the text OperateJobs among the scopes with the right and without it: migration-required with the number of rows and the remedy; the table, its rows and the library's table are as before; the check script counts and lists exactly those rows, and once they are removed by id the start moves the others") { left { (config,db) =>
    val scopes16=(1 to 16).map(n => f"s$n%02d").toList
    def list(scopes: List[String]): String = scopes.map(scope => "\""+scope+"\"").mkString("[",",","]")
    val good=db.transaction(planted(_,"a",name="carried"))
    val classes: List[(String,Connection => UUID)] = List(
      "no name" -> (written(_,text(name=""))), "a null name" -> (written(_,text(name="null"))), "an empty name" -> (written(_,text(name="\"\""))), "a name that is a number" -> (written(_,text(name="7"))),
      "no scopes" -> (written(_,text(scopes=""))), "scopes that are no array" -> (written(_,text(scopes="\"Read\""))), "no scope" -> (written(_,text(scopes="[]"))),
      "a scope twice" -> (written(_,text(scopes=list(List("Read","Read"))))), "a scope that is no text" -> (written(_,text(scopes="[\"Read\",1]"))), "an empty scope" -> (written(_,text(scopes=list(List("Read",""))))),
      "17 scopes" -> (written(_,text(scopes=list(scopes16:+"s17")))), "16 scopes and the right" -> (written(_,text(scopes=list(scopes16)),jobs=true)),
      "a scope with a control character" -> (written(_,text(scopes="[\"Read\",\"ta\\tb\"]"))), "no scope, with the right" -> (written(_,text(scopes="[]"),jobs=true)),
      "the text OperateJobs with the right" -> (written(_,text(scopes=list(List("Read","OperateJobs"))),jobs=true)),
      "the text OperateJobs without the right" -> (written(_,text(scopes=list(List("Read","OperateJobs"))))),
      "no time of creation" -> (written(_,text(created=""))), "a time that has not the form" -> (written(_,text(created="\"yesterday\""))), "the form, and no time" -> (written(_,text(created="\"2026-13-45T25:61:61Z\""))),
      "a time with an offset" -> (written(_,text(created="\"2026-12-01T10:00:00+01:00\""))), "a time that is a number" -> (written(_,text(created="20261201"))),
      "ten decimals of a second" -> (written(_,text(created="\"2026-12-01T10:00:00.1234567890Z\""))),
      // Hour 24 and second 60 name the first instant of the next day or minute for PostgreSQL, and such a row is carried
      // (the case of the years, below); a second 60 with a fraction names no time.
      "second 60 with a fraction" -> (written(_,text(created="\"9999-12-31T23:59:60.5Z\""))),
      "a hash that is no digest" -> (written(_,text(),hash="not-a-digest")), "a hash in upper case" -> (written(_,text(),hash=upper(Wire.hash(Wire.secret())))),
      "an info without any of them" -> (written(_,"{}",hash="also-not-a-digest")), "an info that is an array" -> (written(_,"[]")))
    def state()=db.transaction(c => (kindUnder(c),ledger(c),tableState(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1))))
    classes.foreach { (what,plant) =>
      val id=db.transaction(plant)
      val before=state()
      assertEquals((before._1,before._2,before._3._1,before._4),(Some("r"),false,Some(2),Some(0)),what)
      assertEquals(intercept[DomainError](db.initialize()),refusal(1),what)
      assertEquals(state(),before,s"$what: nothing was written")
      assertEquals(notCarriable(config),("1",List(id.toString)),s"$what: the check script counts and names the same row")
      assertEquals(db.transaction(c => Sql.exec(c,"DELETE FROM ch_tokens WHERE id=?",id)),1)
    }
    // All of them at once, beside rows of every kind that the script calls carriable though no server writes them.
    val refused=db.transaction(c => classes.map((_,plant) => plant(c)))
    val carriable=db.transaction { c => List(written(c,text(scopes=list(List("Read","Custom")))),written(c,text(scopes=list(scopes16))),written(c,text(scopes=list(scopes16.take(15))),jobs=true),
      written(c,text(name="\""+"n"*200+"\"")),written(c,text(created="\"2026-12-01T10:00:00.123456789Z\""))) }
    val before=state()
    val refusedStart=intercept[DomainError](db.initialize())
    assertEquals(refusedStart,refusal(classes.size))
    assertEquals(state(),before)
    // The line such a start ends with, in its stage `migrate`: the count and the remedy, and nothing of a row.
    assertEquals(Main.failureLine(ponygirls.runtime.StartFailure.StageFailure("migrate",None,refusedStart)),
      s"chronicle failure stage=migrate code=migration-required error=DomainError message=\"ch_tokens holds ${classes.size} tokens that cannot be moved to the shared account tables; list them with chronicle/scripts/check-shared-credentials.sql (mode=list), remove them by id with the server stopped, then start again\"")
    val (counted,named)=notCarriable(config)
    assertEquals((counted,named),(classes.size.toString,refused.map(_.toString).sorted),"the script's rows are the migration's")
    // The operator's remedy: the listed rows, by id, with the server stopped.
    db.transaction(c => named.foreach(id => assertEquals(Sql.exec(c,"DELETE FROM ch_tokens WHERE id=?",UUID.fromString(id)),1)))
    assertEquals(notCarriable(config),("0",Nil))
    db.initialize()
    assertEquals(db.transaction(c => (under(c),ledger(c),Sql.rows(c,"SELECT id FROM ponygirls_account_tokens ORDER BY id")(_.getString(1)))),((Some("v"),Some(view)),true,(good.id::carriable).map(_.toString).sorted))
    assertEquals(bearer(new Auth(db,config),good.secret),Right(("a",Some(good.id),List(Scope.Read),false)))
  }}

  // The bound of 4.5: the first phase takes the earlier release's table under the pool's lock timeout, and a start that
  // cannot take it fails in that phase, which leaves nothing. The statement that waits here is the guarded ALTER TABLE
  // of 005, which asks for the same lock earlier in the phase than migration 035's own LOCK TABLE: the case covers the
  // phase's bound and not that statement, without which the phase holds the same lock. The start's own path runs, on a
  // pool whose configuration gives it a short lock timeout (the production value, 35 s, is pinned by
  // ChronicleJdbcRuntimeTest); the case asserts the kind of the failure and no duration.
  test("a start that cannot take the earlier release's table within the pool's lock timeout fails by that timeout and leaves everything as it was: the table with its row, no view, no ledger row 35, the library's table empty; when the table is free again a start completes the move") { left { (config,db) =>
    val token=db.transaction(planted(_,"a"))
    def state()=db.transaction(c => (kindUnder(c),ledger(c),tableState(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1))))
    val before=state()
    assertEquals((before._1,before._2,before._3._1,before._4),(Some("r"),false,Some(1),Some(0)))
    // Another connection uses the table, as a serving earlier release would: a lock that the start waits for.
    val holder=java.sql.DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Config.credential(config.databasePasswordFile))
    try {
      holder.setAutoCommit(false)
      exec(holder,"LOCK TABLE ch_tokens IN ACCESS SHARE MODE")
      val bounded=config.copy(databaseLimits=config.databaseLimits.copy(lockTimeout=300.millis))
      val failure=service(bounded)(starting => intercept[StorageFailure](starting.initialize()))
      assertEquals((failure.failureClass,failure.state),(StorageFailureClass.LockTimeout,Some("55P03")))
      assertEquals(state(),before)
    } finally { try holder.rollback() finally holder.close() }
    db.initialize()
    assertEquals(db.transaction(c => (under(c),ledger(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1)))),((Some("v"),Some(view)),true,Some(1)))
    assertEquals(bearer(new Auth(db,config),token.secret),Right(("a",Some(token.id),List(Scope.Read),false)))
  }}

  test("a repeated start changes nothing of the move: the same tokens under the same ids with the same times of creation, the view, the ledger row, no trigger; a token carried once works after every start, and so does a configured one, whose row no later start writes again") { OwnedDatabase.created("shared_tokens") { base =>
    val (reader,readerSecret)=configured("b","configured",List(Scope.Ingest))
    val config=base.copy(staticTokens=List(reader)); config.validate()
    service(config) { db =>
      db.initialize(); earlier(db)
      val token=db.transaction { c => planted(c,"b",name="configured",scopes=List(Scope.Ingest),configured=true,created="2026-11-01T09:00:00Z",id=reader.id,secret=readerSecret); planted(c,"a") }
      db.initialize()
      // `xmin` of a row names the transaction that wrote it last: a row written again has another.
      def state()=db.transaction(c => (held(c),Sql.rows(c,"SELECT xmin::text FROM ponygirls_account_tokens ORDER BY id")(_.getString(1)),under(c),ledger(c),triggersOf(c,"ponygirls_account_tokens")))
      val first=state()
      assertEquals((first._1.map(row => (row.id,row.created,row.managed)),first._3,first._4,first._5),
        (List((reader.id.toString,"2026-11-01T09:00:00.000000Z",true),(token.id.toString,"2026-12-01T10:00:00.000000Z",false)),(Some("v"),Some(view)),true,Nil))
      val auth=new Auth(db,config)
      (1 to 2).foreach { _ =>
        db.initialize()
        assertEquals(state(),first)
        assertEquals((bearer(auth,token.secret),bearer(auth,readerSecret)),(Right(("a",Some(token.id),List(Scope.Read),false)),Right(("b",Some(reader.id),List(Scope.Ingest),false))))
      }
    }
  }}

  // The statements of 005 and 030 that give `ch_tokens` its two later columns run in this release while the name is a
  // table: a database that an older release left gets the columns the move reads, in the same phase, before the move.
  test("a database of a layout before migration 005, and one before migration 030: the start gives the table the columns it lacks and moves its rows, none of them managed by configuration before 005, none with the job-operation right before 030; a configured token of the layout before 030 is carried as managed") { OwnedDatabase.created("shared_tokens") { base =>
    val (reader,readerSecret)=configured("b","configured",List(Scope.Ingest))
    val config=base.copy(staticTokens=List(reader)); config.validate()
    def columns(c: Connection): List[String] = Sql.rows(c,"SELECT column_name::text FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='ch_tokens' ORDER BY ordinal_position")(_.getString(1))
    def issued(c: Connection,name: String): Planted = { val id=UUID.randomUUID(); val secret=Wire.secret()
      Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info) VALUES(?,'a',?,?::jsonb)",id,Wire.hash(secret),info(id,name,List(Scope.Read,Scope.Raw),"2026-10-01T08:00:00Z")); Planted(id,secret) }
    // Before 005: the table of 001.sql alone. That release has no configured tokens: the declaration has none.
    service(base) { db =>
      db.initialize(); earlier(db,List(earlierTable))
      val token=db.transaction { c => assertEquals(columns(c),List("id","owner","hash","info","revoked")); issued(c,"before 005") }
      db.initialize()
      assertEquals(db.transaction(c => (under(c)._1,held(c))),(Some("v"),List(Held(token.id.toString,"a","before 005",List("Read","Raw"),"2026-10-01T08:00:00.000000Z",false,false))))
      assertEquals(bearer(new Auth(db,base),token.secret),Right(("a",Some(token.id),List(Scope.Read,Scope.Raw),false)))
      // Before 030: the table with the column of 005, a configured token in it.
      earlier(db,List(earlierTable,earlierConfigured))
      val later=db.transaction { c =>
        assertEquals(columns(c),List("id","owner","hash","info","revoked","static_config"))
        Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info,static_config) VALUES(?,'b',?,?::jsonb,true)",reader.id,Wire.hash(readerSecret),info(reader.id,"configured",List(Scope.Ingest),"2026-10-02T08:00:00Z"))
        issued(c,"before 030")
      }
      service(config)(_.initialize())
      assertEquals(db.transaction(c => (under(c)._1,held(c))),(Some("v"),List(Held(later.id.toString,"a","before 030",List("Read","Raw"),"2026-10-01T08:00:00.000000Z",false,false),
        Held(reader.id.toString,"b","configured",List("Ingest"),"2026-10-02T08:00:00.000000Z",false,true))))
      val auth=new Auth(db,config)
      assertEquals((bearer(auth,later.secret),bearer(auth,readerSecret)),(Right(("a",Some(later.id),List(Scope.Read,Scope.Raw),false)),Right(("b",Some(reader.id),List(Scope.Ingest),false))))
    }
  }}

  test("the earlier release cannot use a moved database: its CREATE TABLE IF NOT EXISTS is skipped and leaves the view, its column statements of 005 and 030 raise, and its bearer lookup, its list, its mint's insert, a revocation, the job operations' check and its reconciliation's read raise instead of answering as for no token") { left { (config,db) =>
    val token=db.transaction(planted(_,"a",jobs=true))
    db.initialize()
    connected(config) { c =>
      c.setAutoCommit(false)
      // 001.sql: a relation of that name exists, so nothing is made and nothing raised.
      exec(c,earlierTable)
      assertEquals(under(c),(Some("v"),Some(view)))
      // 005 and 030: `ch_tokens` is a view; it takes no column. (PostgreSQL: wrong_object_type.)
      assertEquals(List(earlierConfigured,earlierJobs).map(raisedUpdate(c,_)),List.fill(2)(Some("42809")))
      // The server's statements: the columns they name do not exist (undefined_column), a view of a constant takes no row.
      assertEquals(raised(c,earlierLookup,Wire.hash(token.secret)),Some("42703"),"the lookup raises; it does not answer an empty result")
      assertEquals(raised(c,earlierList,"a"),Some("42703"))
      assertEquals(raisedUpdate(c,earlierInsert,UUID.randomUUID(),"a",Wire.hash(Wire.secret()),info(UUID.randomUUID(),"minted",List(Scope.Read),"2026-12-01T10:00:00Z"),false),Some("42703"))
      assertEquals(raisedUpdate(c,earlierRevocation,token.id,"a"),Some("42703"))
      assertEquals(raised(c,earlierJobCheck,Wire.hash(token.secret),"a"),Some("42703"))
      // The reconciliation takes its lock on the view, which holds no table, and then fails at its first read.
      assertEquals((raisedUpdate(c,earlierReconciliationLock),raised(c,earlierConfiguredIds)),(None,Some("42703")))
      c.rollback()
    }
    // The line that release's start ends with: its first phase fails at the column statement of 005, in its stage
    // `migrate`, and leaves nothing. (The code and the class are the runtime's for a statement the database refused.)
    val failure=intercept[Throwable](db.transaction(c => exec(c,earlierConfigured)))
    assertEquals(Main.failureLine(ponygirls.runtime.StartFailure.StageFailure("migrate",None,failure)),"chronicle failure stage=migrate code=jdbc-42809 error=JdbcFailure message=\"database-unavailable\"")
    // And the token itself is where this release reads it.
    assertEquals(bearer(new Auth(db,config),token.secret),Right(("a",Some(token.id),List(Scope.Read),true)))
  }}

  test("the earlier release's table there again although the ledger has row 35: the next start ends no token, carries the token made in between, and keeps the library's row of a configured token that the earlier release wrote again, with the time of creation it had") { OwnedDatabase.created("shared_tokens") { base =>
    val (reader,readerSecret)=configured("b","configured",List(Scope.Ingest))
    val config=base.copy(staticTokens=List(reader)); config.validate()
    service(config) { db =>
      db.initialize()
      val auth=new Auth(db,config)
      val owner=session(auth,"a")
      val kept=mint(auth,owner,"from before"); val revoked=mint(auth,owner,"revoked before")
      auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(revoked.token.id)))
      val created=db.transaction(c => Sql.one(c,"SELECT created_at::text FROM ponygirls_account_tokens WHERE id=?",reader.id.toString)(_.getString(1)))
      // The view removed by hand and the earlier release serving: its table is there, the ledger row and the library's
      // tokens stay. That release found no token in its empty table: it wrote the configured token again, under its id
      // and with a time of creation of its own, and minted one.
      val between=db.transaction { c =>
        exec(c,"DROP VIEW ch_tokens"); exec(c,earlierTokens*)
        assert(ledger(c))
        planted(c,"b",name="configured",scopes=List(Scope.Ingest),configured=true,created="2030-01-01T00:00:00Z",id=reader.id,secret=readerSecret)
        planted(c,"a",name="made in between")
      }
      val epochBefore=epoch(db); db.initialize(); val quiet=epoch(db)-epochBefore
      assertEquals(db.transaction(c => (under(c),ledger(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1)))),((Some("v"),Some(view)),true,Some(4)))
      assertEquals(List(kept.secret.get,revoked.secret.get,between.secret,readerSecret).map(bearer(auth,_)),List(Right(("a",Some(kept.token.id),List(Scope.Read),false)),Left("unauthorized"),
        Right(("a",Some(between.id),List(Scope.Read),false)),Right(("b",Some(reader.id),List(Scope.Ingest),false))),"nothing is ended and nothing revoked comes back")
      assertEquals(db.transaction(c => Sql.one(c,"SELECT created_at::text FROM ponygirls_account_tokens WHERE id=?",reader.id.toString)(_.getString(1))),created,"the library's row of the configured token, not the earlier release's")
      // What a start of this declaration advances the security epoch by: the same with nothing to move.
      val again=epoch(db); db.initialize()
      assertEquals(epoch(db)-again,quiet,"the move of tokens advances no epoch")
    }
  }}

  // The copy's ON CONFLICT DO NOTHING: only in the state above can the library's table hold a row under an id or a
  // digest of the earlier release's table. The library's row stays as it is, the other is not carried, nothing raises.
  test("a row whose id, or whose hash, the library's table holds already is not carried and leaves the library's row as it is; the rows beside it are carried") { left { (config,db) =>
    val (sameId,sameHash,other)=db.transaction(c => (planted(c,"a",name="the earlier release's, under a held id"),planted(c,"a",name="the earlier release's, under a held digest"),planted(c,"a",name="beside them")))
    val (libraryDigest,libraryId)=(Wire.hash(Wire.secret()),UUID.randomUUID())
    db.transaction { c =>
      Fixtures.plantToken(c,TokenInfo(sameId.id,"the library's, under that id",List(Scope.Ingest),"2026-01-01T00:00:00Z",true),"b",libraryDigest)
      Fixtures.plantToken(c,TokenInfo(libraryId,"the library's, under that digest",List(Scope.Ingest),"2026-01-01T00:00:00Z",false),"b",Wire.hash(sameHash.secret))
    }
    db.transaction { c =>
      migrate(c)
      assertEquals(under(c)._1,Some("v"))
      assertEquals(held(c),List(Held(other.id.toString,"a","beside them",List("Read"),"2026-12-01T10:00:00.000000Z",false,false),
        Held(libraryId.toString,"b","the library's, under that digest",List("Ingest"),"2026-01-01T00:00:00.000000Z",false,false),
        Held(sameId.id.toString,"b","the library's, under that id",List("Ingest"),"2026-01-01T00:00:00.000000Z",true,false)))
      assertEquals(Sql.one(c,"SELECT digest=? FROM ponygirls_account_tokens WHERE id=?",libraryDigest,sameId.id.toString)(_.getBoolean(1)),Some(true),"the library's digest under that id")
    }
  }}

  // The ledger. The files whose statements for `ch_tokens` this move changed, 001, 005 and 030, never wrote a ledger
  // row; those whose statements for `ch_sessions` the sessions' move changed, 009, 014 and 020, keep theirs. Pin the
  // historical prefix, and compare the entire current ledger on a fresh and upgraded database.
  test("the ledger after a start: every migration's row as before the moves, with 34 and 35; the same on a new database and on one whose sessions and tokens the two moves carried") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    def versions()=db.transaction(c => Sql.rows(c,"SELECT version FROM ch_schema_migrations ORDER BY version")(_.getInt(1)))
    db.initialize()
    val fresh=versions()
    val historical=List(2,3,6,8,9,14,17,20,21,22,24,25,26,27,28,29,31,32,33,34,35,36,37,38,39,40,41,42,43,44)
    assertEquals(fresh.take(historical.size),historical)
    earlier(db); beforeSessions(db)
    assertEquals(versions(),fresh.filterNot(Set(34,35)))
    db.initialize()
    assertEquals(versions(),fresh)
  }}}

  // A step of the first phase that follows the two moves fails: the phase is one transaction, so the moves are undone
  // with it. The step is the write of the users' projection inside the library's installation, after the tokens'
  // refusals and the owners' exclusion: the declaration gives b the login that a, no longer declared, holds, which the
  // store itself refuses (ArchiveLifecycle: a StorageFailure of the class Fault) once the installation has written users.
  test("a first phase that fails after the move leaves everything as it was, on a database of the release before 035 and on one of the release before 034, where both moves run in that phase: the earlier tables with their rows and triggers, no view, no ledger row, the library's tables without a row and without Chronicle's triggers, the users as they were; the next start with a declaration that is taken completes both moves") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    val refused=config.copy(users=config.users.filterNot(_.id=="a").map(user => if(user.id=="b") user.copy(login="a") else user))
    def state()=db.transaction(c => (List("ch_sessions","ch_tokens").map(kindUnder(c,_)),List(34,35).map(ledger(c,_)),tableState(c),
      List("ponygirls_account_sessions","ponygirls_account_tokens","ponygirls_account_users").map(table => Sql.one(c,s"SELECT count(*) FROM $table")(_.getInt(1))),
      triggersOf(c,"ponygirls_account_sessions"),Sql.rows(c,"SELECT id||' '||login||' '||enabled FROM ch_users ORDER BY id")(_.getString(1)),SecurityEpoch.current(c)))
    def failing(): StorageFailure = service(refused)(starting => intercept[StorageFailure](starting.initialize()))
    // The release before 035: the sessions have moved, the tokens are in its table.
    db.initialize(); earlier(db)
    val first=db.transaction(planted(_,"a",jobs=true))
    val before=state()
    assertEquals((before._1,before._2,before._3._1,before._4),(List(Some("v"),Some("r")),List(true,false),Some(1),List(Some(0),Some(0),Some(3))))
    assertEquals((failing().failureClass,state()),(StorageFailureClass.Fault,before))
    db.initialize()
    val auth=new Auth(db,config)
    assertEquals((db.transaction(c => (under(c),ledger(c))),bearer(auth,first.secret)),(((Some("v"),Some(view)),true),Right(("a",Some(first.id),List(Scope.Read),true))))
    // The release before 034: its tables of sessions and of tokens, a session and a token in them.
    earlier(db); beforeSessions(db)
    val cookie=Wire.secret()
    val second=db.transaction { c => Sql.exec(c,"INSERT INTO ch_sessions(hash,owner) VALUES(?,'a')",Wire.hash(cookie)); assertEquals(triggersOf(c,"ch_sessions"),sessionTriggers); planted(c,"a",name="of the release before 034") }
    val sessions=() => db.transaction(c => (Sql.one(c,"SELECT count(*) FROM ch_sessions WHERE hash=?",Wire.hash(cookie))(_.getInt(1)),triggersOf(c,"ch_sessions")))
    val earlierState=(state(),sessions())
    assertEquals((earlierState._1._1,earlierState._1._2,earlierState._1._3._1,earlierState._1._4,earlierState._1._5,earlierState._2),
      (List(Some("r"),Some("r")),List(false,false),Some(1),List(Some(0),Some(0),Some(0)),Nil,(Some(1),sessionTriggers)))
    assertEquals(failing().failureClass,StorageFailureClass.Fault)
    assertEquals((state(),sessions()),earlierState,"both moves are undone with the phase")
    db.initialize()
    assertEquals(db.transaction(c => (List("ch_sessions","ch_tokens").map(kindUnder(c,_)),List(34,35).map(ledger(c,_)),triggersOf(c,"ponygirls_account_sessions"))),(List(Some("v"),Some("v")),List(true,true),sessionTriggers))
    assertEquals((auth.browser(cookie).user.id,bearer(auth,second.secret)),("a",Right(("a",Some(second.id),List(Scope.Read),false))))
  }}}

  test("down-035 takes the move back: it copies back every token, issued and configured, active and revoked, of an enabled owner and of a disabled one, each with its id, its hash, its name, its scopes without the right's text, the right and the configured mark in their columns, and its time of creation in the text the server prints; it leaves the earlier release's table, the library's table empty and no ledger row; the earlier release's statements work on it and answer for each token as this release did, and a start of this release moves again") { OwnedDatabase.created("shared_tokens") { base =>
    val (reader,readerSecret)=configured("b","configured",List(Scope.Read),jobs=true)
    val config=base.copy(staticTokens=List(reader)); config.validate()
    service(config) { db =>
      db.initialize()
      val auth=new Auth(db,config)
      val owner=session(auth,"a")
      val plain=mint(auth,owner,"plain",List(Scope.Read,Scope.Raw)); val thousandths=mint(auth,owner,"thousandths"); val whole=mint(auth,owner,"whole",List(Scope.Ingest))
      val revoked=mint(auth,owner,"revoked")
      auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(revoked.token.id)))
      val operator=auth.issueAccountToken(owner,"operator",Vector("Read","OperateJobs"),Vector(ponygirls.auth.AccountJson.actor("a")),true)
      val ofDisabled=mint(auth,session(auth,"c"),"of a disabled owner")
      db.transaction { c =>
        // Times of creation of each form the server prints: without decimals, with three, with six (the mint's own).
        Sql.exec(c,"UPDATE ponygirls_account_tokens SET created_at='2026-12-01T10:00:00Z' WHERE id=?",whole.token.id.toString)
        Sql.exec(c,"UPDATE ponygirls_account_tokens SET created_at='2026-12-01T10:00:00.120Z' WHERE id=?",thousandths.token.id.toString)
        Sql.exec(c,"UPDATE ponygirls_account_tokens SET created_at='2026-12-01T10:00:00.123456Z' WHERE id=?",plain.token.id.toString)
        // c's row disabled by other means than a declaration: its token is kept, and refused.
        Sql.exec(c,"UPDATE ch_users SET enabled=false WHERE id='c'")
      }
      val secrets=Map("plain"->plain.secret.get,"thousandths"->thousandths.secret.get,"whole"->whole.secret.get,"revoked"->revoked.secret.get,"operator"->operator.secret,"of a disabled owner"->ofDisabled.secret.get,"configured"->readerSecret)
      val named=secrets.map((name,secret) => Wire.hash(secret) -> name)
      val moved=db.transaction(c => (under(c),ledger(c)))
      assertEquals(moved,((Some("v"),Some(view)),true))
      // What this release answers and lists before the way back.
      val answered=secrets.view.mapValues(bearer(auth,_)).toMap
      assertEquals(answered.collect { case (name,Left(code)) => name -> code },Map("revoked"->"unauthorized","of a disabled owner"->"unauthorized"))
      val listedOfA=listed(auth,owner); val listedOfB=listed(auth,session(auth,"b"))
      assertEquals(listedOfA.map(token => token.name -> token.created).toMap--List("revoked","operator"),Map("plain"->"2026-12-01T10:00:00.123456Z","thousandths"->"2026-12-01T10:00:00.120Z","whole"->"2026-12-01T10:00:00Z"))
      // The preflight: counts, a plan, no change; it prints no id, owner, name or digest.
      val (preflightExit,preflight)=down(config)
      assertEquals((preflightExit,printed(preflight)-"DOWN035.plan"),(0,Map("DOWN035.database"->OwnedDatabase.name(config),"DOWN035.tokens.held"->"7","DOWN035.tokens.refused.id_no_uuid"->"0",
        "DOWN035.tokens.refused.owner_without_user"->"0","DOWN035.tokens.refused.created_before_year_1"->"0","DOWN035.tokens.refused.created_after_year_9999"->"0","DOWN035.tokens.refused.row_not_carriable"->"0",
        "DOWN035.tokens.copied_back"->"7","DOWN035.ledger"->"1","DOWN035.result"->"preflight-complete")),preflight.mkString("\n"))
      val text=preflight.mkString("\n")
      assertEquals(("[0-9a-f]{64}".r.findFirstIn(text).map(_ => "a digest"),uuid.r.findFirstIn(text).map(_ => "an id"),List("plain","operator","configured").filter(name => text.linesIterator.exists(_.endsWith("|"+name)))),(None,None,Nil))
      // An apply without the preflight's plan is refused before any change; a dry run changes nothing.
      val (refusedExit,refusedLines)=down(config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config),"expect_plan"->"0")
      assertEquals((refusedExit,refusedLines.contains("DOWN035.result|refused-unconfirmed")),(3,true),refusedLines.mkString("\n"))
      val (unknownExit,unknown)=down(config,"mode"->"sideways")
      assertEquals((unknownExit,unknown),(3,List("DOWN035.result|refused-unknown-mode")))
      val (dryExit,dry)=down(config,"mode"->"dry-run")
      assertEquals((dryExit,dry.last,db.transaction(c => (under(c),ledger(c))),db.transaction(c => Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1)))),(0,"DOWN035.result|dry-run-complete",moved,Some(7)))
      val epochBefore=epoch(db)
      assertEquals(applied(script,"DOWN035",config)("DOWN035.tokens.copied_back"),"7")
      assertEquals(epoch(db),epochBefore,"no token's way back advances the security epoch")
      // What it leaves: the earlier release's table with the seven tokens, the library's table empty, no ledger row.
      db.transaction { c =>
        assertEquals((under(c)._1,ledger(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1))),(Some("r"),false,Some(0)))
        assertEquals(Sql.rows(c,"SELECT column_name||' '||data_type||' '||is_nullable||' '||coalesce(column_default,'-') FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='ch_tokens' ORDER BY ordinal_position")(_.getString(1)),
          List("id uuid NO -","owner text NO -","hash text NO -","info jsonb NO -","revoked boolean NO false","static_config boolean NO false","operate_jobs boolean NO false"))
        assertEquals(Sql.rows(c,"SELECT k.conname||' '||pg_get_constraintdef(k.oid) FROM pg_constraint k WHERE k.conrelid='ch_tokens'::regclass AND k.contype IN('p','f','u') ORDER BY 1")(_.getString(1)),
          List("ch_tokens_hash_key UNIQUE (hash)","ch_tokens_owner_fkey FOREIGN KEY (owner) REFERENCES ch_users(id)","ch_tokens_pkey PRIMARY KEY (id)"))
        // Each row: its columns, and `info` as the earlier release's typed decode reads it. The time of creation is
        // the text that this release listed.
        val rows=Sql.rows(c,"SELECT hash,id,owner,info,revoked,static_config,operate_jobs FROM ch_tokens")(r =>
          named(r.getString(1)) -> (r.getObject(2,classOf[UUID]),r.getString(3),Wire.decode(TokenInfo.codecJson,Sql.json(r,"info")),r.getBoolean(5),r.getBoolean(6),r.getBoolean(7))).toMap
        def row(token: TokenInfo,owner: String,scopes: List[Scope],created: String,revoked: Boolean=false,configured: Boolean=false,jobs: Boolean=false) =
          (token.id,owner,TokenInfo(token.id,token.name,scopes,created,false),revoked,configured,jobs)
        val times=(listedOfA++listedOfB).map(token => token.id -> token.created).toMap
        val disabledAt=Sql.one(c,"SELECT info->>'createdAt' FROM ch_tokens WHERE id=?",ofDisabled.token.id)(_.getString(1)).get
        assertEquals(rows,Map(
          "plain"->row(plain.token,"a",List(Scope.Read,Scope.Raw),"2026-12-01T10:00:00.123456Z"),"thousandths"->row(thousandths.token,"a",List(Scope.Read),"2026-12-01T10:00:00.120Z"),
          "whole"->row(whole.token,"a",List(Scope.Ingest),"2026-12-01T10:00:00Z"),"revoked"->row(revoked.token,"a",List(Scope.Read),times(revoked.token.id),revoked=true),
          "operator"->(UUID.fromString(operator.token.id),"a",TokenInfo(UUID.fromString(operator.token.id),"operator",List(Scope.Read),times(UUID.fromString(operator.token.id)),false),false,false,true),
          "of a disabled owner"->row(ofDisabled.token,"c",List(Scope.Read),disabledAt),
          "configured"->(reader.id,"b",TokenInfo(reader.id,"configured",List(Scope.Read),times(reader.id),false),false,true,true)))
        assertEquals(disabledAt,ofDisabled.token.createdAt,"the time the mint answered")
        // The earlier release's statements run on it: its migrations' own, and its lookup, which answers for each
        // secret what this release answered: the owner, the token's id and the right.
        exec(c,earlierTokens*)
        val lookedUp=secrets.view.mapValues(secret => Sql.one(c,earlierLookup,Wire.hash(secret))(r => (r.getString(1),r.getObject(4,classOf[UUID]),Wire.decode(TokenInfo.codecJson,Sql.json(r,"info")).scopes,r.getBoolean(5)))).toMap
        assertEquals(lookedUp,answered.view.mapValues(_.toOption.map((user,id,scopes,jobs) => (user,id.get,scopes,jobs))).toMap)
        assertEquals(Sql.rows(c,earlierConfiguredIds)(_.getObject(1,classOf[UUID])),List(reader.id))
      }
      assertEquals(down(config)._2.last,"DOWN035.result|absent")
      // The earlier release serves: it revokes one token and mints one. Then this release again: both moves hold.
      val between=db.transaction { c => assertEquals(Sql.exec(c,earlierRevocation,whole.token.id,"a"),1); Sql.exec(c,"UPDATE ch_users SET enabled=true WHERE id='c'"); planted(c,"a",name="made in between") }
      db.initialize()
      assertEquals(db.transaction(c => (under(c),ledger(c))),moved)
      assertEquals(secrets.view.mapValues(bearer(auth,_)).toMap,answered+("whole"->Left("unauthorized"))+("of a disabled owner"->Right(("c",Some(ofDisabled.token.id),List(Scope.Read),false))))
      assertEquals(bearer(auth,between.secret),Right(("a",Some(between.id),List(Scope.Read),false)))
      assertEquals(listed(auth,session(auth,"a")),listedOfA.map(token => if(token.name=="whole") token.copy(revoked=true) else token)+Listed(between.id,"made in between",List(Scope.Read),"2026-12-01T10:00:00Z",false,TokenSource.Issued),
        "each token is listed as before the way back, with the same time")
      assertEquals(listed(auth,session(auth,"b")),listedOfB)
    }
  }}

  test("down-035 and then down-034 take both moves back, and a start of this release moves both again: the database of the release before 034 has that release's tables of sessions and of tokens, a session and a token from before answer its lookups, and after the start both work as before") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val cookie=Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2
    val token=mint(auth,auth.browser(cookie),"through both")
    assertEquals(applied(script,"DOWN035",config)("DOWN035.tokens.copied_back"),"1")
    assertEquals(applied(sessionsScript,"DOWN034",config)("DOWN034.sessions.copied_back"),"1")
    db.transaction { c =>
      assertEquals((List("ch_sessions","ch_tokens").map(kindUnder(c,_)),List(34,35).map(ledger(c,_)),triggersOf(c,"ch_sessions"),triggersOf(c,"ponygirls_account_sessions")),(List(Some("r"),Some("r")),List(false,false),sessionTriggers,Nil))
      assertEquals(List("ponygirls_account_sessions","ponygirls_account_tokens").map(table => Sql.one(c,s"SELECT count(*) FROM $table")(_.getInt(1))),List(Some(0),Some(0)))
      assertEquals((Sql.rows(c,earlierSessionLookup,Wire.hash(cookie))(_.getString(1)),Sql.rows(c,earlierLookup,Wire.hash(token.secret.get))(_.getObject(4,classOf[UUID]))),(List("a"),List(token.token.id)))
    }
    db.initialize()
    assertEquals(db.transaction(c => (List("ch_sessions","ch_tokens").map(kindUnder(c,_)),List(34,35).map(ledger(c,_)))),(List(Some("v"),Some("v")),List(true,true)))
    assertEquals((auth.browser(cookie).user.id,bearer(auth,token.secret.get),listed(auth,auth.browser(cookie)).map(_.created)),("a",Right(("a",Some(token.token.id),List(Scope.Read),false)),Set(token.token.createdAt)))
  }}}

  test("down-035 refuses, before any change and in every mode, a held token whose id is no UUID in its canonical text and one whose owner has no user row: DOWN035.result|refused-tokens with the two counts, exit 3, and the view, the ledger row and every token are as they were; without them it offers its plan") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val token=mint(auth,session(auth,"a"),"kept")
    val database=OwnedDatabase.name(config)
    def state()=db.transaction(c => (under(c),ledger(c),held(c)))
    def plant(id: String,owner: String): Unit = db.transaction { c =>
      Sql.exec(c,"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,?,?,'written by hand',now(),'{Read}')",id,owner,Wire.hash(Wire.secret())); () }
    val modes=List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"0"))
    // The library's standard id; a UUID in upper case; a UUID without its hyphens; and an owner that has no row. Two
    // of the rows are refused for their id, one for both, one for its owner.
    List((List(s"issued-${UUID.randomUUID()}"->"a"),"1","0"),(List(upper(UUID.randomUUID().toString)->"a",UUID.randomUUID().toString.replace("-","")->"nobody"),"2","1"),(List(UUID.randomUUID().toString->"nobody"),"0","1")).foreach { (rows,ids,owners) =>
      rows.foreach(plant)
      val before=state()
      modes.foreach { variables =>
        val (exit,lines)=down(config,variables*)
        assertEquals((exit,lines),(3,List(s"DOWN035.database|$database",s"DOWN035.tokens.held|${1+rows.size}",s"DOWN035.tokens.refused.id_no_uuid|$ids",s"DOWN035.tokens.refused.owner_without_user|$owners",
          "DOWN035.tokens.refused.created_before_year_1|0","DOWN035.tokens.refused.created_after_year_9999|0","DOWN035.tokens.refused.row_not_carriable|0","DOWN035.result|refused-tokens")),s"$rows $variables")
        assertEquals(state(),before,s"$rows $variables: nothing changed")
      }
      db.transaction(c => rows.foreach((id,_) => assertEquals(Sql.exec(c,"DELETE FROM ponygirls_account_tokens WHERE id=?",id),1)))
    }
    val (exit,lines)=down(config)
    assertEquals((exit,lines.last,printed(lines)("DOWN035.tokens.copied_back")),(0,"DOWN035.result|preflight-complete","1"),lines.mkString("\n"))
    assertEquals(bearer(auth,token.secret.get).map(_._2),Right(Some(token.token.id)))
  }}}

  test("down-035 on a database whose tokens have not moved, or on which the earlier release's table stands: DOWN035.result|absent, exit 0, nothing changed; without the library's table under a view of that name it is refused") { left { (config,db) =>
    val token=db.transaction(planted(_,"a"))
    def state()=db.transaction(c => (under(c)._1,ledger(c),tableState(c)))
    val before=state()
    List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config),"expect_plan"->"0")).foreach { variables =>
      val (exit,lines)=down(config,variables*)
      assertEquals((exit,lines),(0,List(s"DOWN035.database|${OwnedDatabase.name(config)}","DOWN035.result|absent")),variables.toString)
      assertEquals(state(),before)
    }
    assert(token.secret.nonEmpty)
    // A view under the name in a database that has not the library's table: not what migration 035 left.
    db.transaction { c => exec(c,"DROP TABLE ch_tokens","CREATE VIEW ch_tokens AS SELECT 'x'::text AS moved","DROP TABLE ponygirls_account_tokens") }
    val (exit,lines)=down(config)
    assertEquals((exit,lines.takeRight(2)),(3,List("DOWN035.missing|public.ponygirls_account_tokens","DOWN035.result|refused-missing-objects")),lines.mkString("\n"))
  }}

  test("down-035 takes back only the view that migration 035 left, which it knows from the catalog and without running a view's query: another view under the name, with every table of the move there, is refused in every mode with exit 3 before a plan is offered, and nothing changes: a view of other columns, one with the column and another text, one with the text and a second column, one that gives the migration's text from another query, the view that migration 034 leaves under its own name, and one whose query advances a sequence, which stays where it was; a view put there between the preflight and the apply's lock is refused inside the apply's transaction and stays, its query not run, with the tokens and the ledger row") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    assert(mint(auth,session(auth,"a"),"kept").secret.nonEmpty)
    val database=OwnedDatabase.name(config)
    // A sequence that a view's query advances when the view is evaluated: an advance survives any rollback, so the
    // sequence shows whether the script ran the query of a view it then refused.
    db.transaction(c => exec(c,"CREATE SEQUENCE shared_tokens_evaluated"))
    val evaluating="CREATE VIEW ch_tokens AS SELECT nextval('shared_tokens_evaluated')::text AS moved"
    /** What the script must leave alone: what is under the name with its columns, the ledger row, the library's token,
      * and that no table of the earlier release is there; and whether the sequence was ever advanced. */
    def state()=db.transaction(c => (kindUnder(c),Sql.rows(c,"SELECT a.attname::text FROM pg_attribute a WHERE a.attrelid='ch_tokens'::regclass AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum")(_.getString(1)),
      ledger(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1)),Sql.one(c,"SELECT is_called FROM shared_tokens_evaluated")(_.getBoolean(1))))
    assertEquals(state(),(Some("v"),List("moved"),true,Some(1),Some(false)))
    assertEquals(down(config)._2.last,"DOWN035.result|preflight-complete")
    val modes=List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"0"))
    val sessionsView="moved to ponygirls_account_sessions by migration 034; before an older release starts, run chronicle/scripts/down-034-shared-sessions.sql"
    List("CREATE VIEW ch_tokens AS SELECT 'x'::text AS other" -> List("other"),
      "CREATE VIEW ch_tokens AS SELECT 'x'::text AS moved" -> List("moved"),
      s"CREATE VIEW ch_tokens AS SELECT '$view'::text AS moved, 1 AS more" -> List("moved","more"),
      evaluating -> List("moved"),
      // The sessions' view under the tokens' name: of the same shape, with another text.
      s"CREATE VIEW ch_tokens AS SELECT '$sessionsView'::text AS moved" -> List("moved"),
      // The migration's text as the row, from a query that is not the migration's: the definition decides, not the row.
      s"CREATE VIEW ch_tokens AS SELECT format('%s','$view') AS moved" -> List("moved")).foreach { (another,columns) =>
      db.transaction(c => exec(c,"DROP VIEW ch_tokens",another))
      assertEquals(state(),(Some("v"),columns,true,Some(1),Some(false)))
      modes.foreach { variables =>
        val (exit,lines)=down(config,variables*)
        assertEquals((exit,lines),(3,List(s"DOWN035.database|$database","DOWN035.result|refused-another-view")),s"$another $variables")
        assertEquals(state(),(Some("v"),columns,true,Some(1),Some(false)),s"$another $variables: nothing changed, and the view's query was not run")
      }
    }
    // The view of 035 again, as its migration leaves it; its preflight offers a plan.
    db.transaction { c => exec(c,"DROP VIEW ch_tokens"); migrate(c) }
    val (preflightExit,preflight)=down(config)
    assertEquals((preflightExit,preflight.last,db.transaction(under)),(0,"DOWN035.result|preflight-complete",(Some("v"),Some(view))),preflight.mkString("\n"))
    // Between that preflight and the apply's lock another view is put under the name. A barrier in PostgreSQL, no
    // timing: this connection holds the view shared, the apply's own first check passes beside it, its transaction
    // waits for the view behind this lock, and only then is the view replaced here and the lock released.
    val holder=java.sql.DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Config.credential(config.databasePasswordFile))
    try {
      holder.setAutoCommit(false)
      exec(holder,"LOCK TABLE ch_tokens IN ACCESS SHARE MODE")
      val pid=Sql.one(holder,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val applying=Future(down(config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN035.plan")))(scala.concurrent.ExecutionContext.global)
      McpTestFixtures.await(IO.blocking(db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid))",pid)(_.getInt(1)).get)))(_>=1).unsafeRunSync()
      exec(holder,"DROP VIEW ch_tokens",evaluating)
      holder.commit()
      val (exit,lines)=Await.result(applying,30.seconds)
      assertEquals((exit,lines.last),(3,"DOWN035.result|refused-another-view"),lines.mkString("\n"))
      assertEquals(state(),(Some("v"),List("moved"),true,Some(1),Some(false)),"refused inside the transaction, and the view's query was not run there either")
    } finally { try holder.rollback() finally holder.close() }
  }}}

  // What is under the name decides before anything else, by its kind in the catalog: nothing or a table is the state
  // before the move, a view is identified (the case above), and every other relation is refused. Nothing is read from
  // it: the script asks pg_class alone. Put there while the apply or the dry run waits for its lock, such a relation
  // meets the same refusal with the same two lines: one that LOCK TABLE takes (a partitioned table) from the check
  // inside the transaction, one that it does not take (each of the six other kinds) from the lock statement, whose
  // SQLSTATE 42809 the script catches, and no other. The kind in the line is then the one that LOCK TABLE refused,
  // which the script takes from that error's detail and not from the name: the refused relation is not held, and the
  // name can hold another thing a statement later. Each of PostgreSQL's six texts is met here, so a server that
  // words one otherwise fails this case (the script would print `?` for it). Without its lock the script goes no
  // further, whatever the name holds afterwards. A name that holds nothing when the lock is taken, and a lock that is
  // not granted, are PostgreSQL's own errors, 42P01 and 55P03, and no refusal of the script's. Either way nothing has
  // changed.
  test("down-035 refuses, in every mode and before a plan, a relation under the name that is neither a table nor a view: a partitioned table, a materialized view, a sequence, a composite type, a foreign table, an index and a partitioned index, each named by its kind in DOWN035.relation, with DOWN035.result|refused-another-relation and exit 3, and nothing changes; one put there while the apply or the dry run waits for its lock is refused with the same lines, whether LOCK TABLE takes it or refuses it, and stays refused, under the kind that was refused, when the view of 035 is under the name again as soon as another session can know of the refusal; a name that holds nothing by then, and a lock that is not granted within the script's 5 s, end the script with PostgreSQL's own error; the lock that is taken is held by the script's transaction at its next statement") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    assert(mint(auth,session(auth,"a"),"kept").secret.nonEmpty)
    val database=OwnedDatabase.name(config)
    def state()=db.transaction(c => (kindUnder(c),ledger(c),held(c)))
    val tokens=state()._3
    assertEquals(tokens.map(_.name),List("kept"))
    /** Whatever is under the name is dropped. */
    def clear(c: Connection): Unit = kindUnder(c).foreach(kind => exec(c,kind match { case "v" => "DROP VIEW ch_tokens"; case "m" => "DROP MATERIALIZED VIEW ch_tokens"; case "S" => "DROP SEQUENCE ch_tokens"
      case "c" => "DROP TYPE ch_tokens"; case "i"|"I" => "DROP INDEX ch_tokens"; case "f" => "DROP FOREIGN TABLE ch_tokens"; case _ => "DROP TABLE ch_tokens" }))
    val modes=List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"0"))
    // What a foreign table and a partitioned index stand on: a wrapper without a handler and its server, a partitioned table.
    db.transaction(c => exec(c,"CREATE FOREIGN DATA WRAPPER shared_tokens_wrapper","CREATE SERVER shared_tokens_server FOREIGN DATA WRAPPER shared_tokens_wrapper","CREATE TABLE shared_tokens_partitioned(x int) PARTITION BY LIST (x)"))
    val materialized="CREATE MATERIALIZED VIEW ch_tokens AS SELECT 'x'::text AS moved"
    val partitioned="CREATE TABLE ch_tokens(moved text) PARTITION BY LIST (moved)"
    /** The kinds that LOCK TABLE refuses (the experiment of round 5: SQLSTATE 42809 for each, and for no other). */
    val refusedByTheLock=List("m"->materialized,"S"->"CREATE SEQUENCE ch_tokens","c"->"CREATE TYPE ch_tokens AS (moved text)","f"->"CREATE FOREIGN TABLE ch_tokens(moved text) SERVER shared_tokens_server",
      "i"->"CREATE INDEX ch_tokens ON ch_users(login)","I"->"CREATE INDEX ch_tokens ON shared_tokens_partitioned(x)")
    (("p"->partitioned)::refusedByTheLock).foreach { (kind,make) =>
      db.transaction { c => clear(c); exec(c,make) }
      assertEquals(state(),(Some(kind),true,tokens))
      modes.foreach { variables =>
        val (exit,lines)=down(config,variables*)
        assertEquals((exit,lines),(3,List(s"DOWN035.database|$database",s"DOWN035.relation|$kind","DOWN035.result|refused-another-relation")),s"$make $variables")
        assertEquals(state(),(Some(kind),true,tokens),s"$make $variables: nothing changed")
      }
    }
    /** The view of 035 again and its preflight; then the apply with that preflight's plan, or the dry run, which waits
      * for its lock while the holder does `during` (`behindItsLock`). The script's exit, its lines, and the SQLSTATE
      * of each error that it ended with. */
    def waiting(dryRun: Boolean,released: Future[CheckChild.Result] => Unit = _ => (),keeps: Boolean=false,echo: Boolean=false)(during: Connection => Unit): (Int,List[String],List[String]) = {
      db.transaction { c => clear(c); migrate(c) }
      val (preflightExit,preflight)=down(config)
      assertEquals((preflightExit,preflight.last,db.transaction(under)),(0,"DOWN035.result|preflight-complete",(Some("v"),Some(view))),preflight.mkString("\n"))
      val variables=if(dryRun) List("mode"->"dry-run") else List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN035.plan"))
      val ran=behindItsLock(config,db,(if(echo) List("ECHO"->"queries") else Nil)++(("VERBOSITY"->"sqlstate")::variables),released=released,keeps=keeps)(during)
      (ran.exit,ran.out.linesIterator.toList,states(ran))
    }
    /** The refusal of a relation of `kind`: its two lines and no other, so that no plan was offered, and the script's
      * own error (P0001), not one of PostgreSQL's. */
    def refused(kind: String)=(3,List(s"DOWN035.database|$database",s"DOWN035.relation|$kind","DOWN035.result|refused-another-relation"),List("P0001"))
    List(false,true).foreach { dryRun =>
      // Put under the name behind the lock: a relation that LOCK TABLE takes, and each kind that it refuses.
      (("p"->partitioned)::refusedByTheLock).foreach { (kind,make) =>
        assertEquals((waiting(dryRun)(holder => exec(holder,"DROP VIEW ch_tokens",make)),state()),(refused(kind),(Some(kind),true,tokens)),s"$make, dry run $dryRun")
      }
      // Without its lock the script goes no further. Its lines alone do not show that: the check that follows the
      // lock would refuse the same relation with the same two lines. So the statements are read (with ECHO=queries
      // psql prints each as it sends it): after the refused lock the script sends the read of its record, ROLLBACK
      // and its refusal, and nothing that reads the catalog or asks for a lock.
      val sent=waiting(dryRun,echo=true)(holder => exec(holder,"DROP VIEW ch_tokens",materialized))._2.filter(_.nonEmpty)
      val afterItsLock=sent.drop(sent.indexOf("END $$;")+1)
      assertEquals((sent.contains("END $$;"),afterItsLock.filterNot(_.startsWith("DOWN035.")).map(_.takeWhile(_!=' ').stripSuffix(";")),afterItsLock.filter(line => line.contains("pg_class") || line.contains("LOCK TABLE")),afterItsLock.filter(_.startsWith("DOWN035."))),
        (true,List("SELECT","ROLLBACK","DO"),Nil,List("DOWN035.relation|m","DOWN035.result|refused-another-relation")),s"what the script sends after its refused lock, dry run $dryRun")
      // The view dropped behind the lock and nothing put there: PostgreSQL's own error, and no refusal of the script's.
      assertEquals((waiting(dryRun)(holder => exec(holder,"DROP VIEW ch_tokens")),state()),((3,List(s"DOWN035.database|$database"),List("42P01")),(None,true,tokens)),s"nothing under the name, dry run $dryRun")
      // The refusal stands, under the kind that was refused, whatever the name holds afterwards: without its lock the
      // script goes no further. The name is changed back at the earliest instant at which another session can know
      // that the lock was refused. A witness asks for the view shared while the script waits for it: its request
      // queues behind the script's and is answered only when the script's refused attempt has let the old view's
      // lock go (answered 42809 itself: the name holds the materialized view). Then the view of 035 is put back. A
      // writer holds ch_users, the table that a script which went on would ask for next, and wait: it ends once the
      // script has ended or waits there. A script that had gone on would now find the view of 035 and take the move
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
          witnessed=Future(try { exec(witness,"LOCK TABLE ch_tokens IN ACCESS SHARE MODE"); None } catch { case failure: SQLException => Some(failure.getSQLState) })(scala.concurrent.ExecutionContext.global)
          McpTestFixtures.await(IO.blocking(db.transaction(c => Sql.one(c,waits,witnessPid)(_.getInt(1)).get)))(_>=1).unsafeRunSync()
          exec(holder,"DROP VIEW ch_tokens",materialized)
        })
        assertEquals((ran,db.transaction(under),state()),(refused("m"),(Some("v"),Some(view)),(Some("v"),true,tokens)),s"the view of 035 under the name again after the refused lock, dry run $dryRun")
      } finally let(writer,witness)
    }
    // The lock not granted: the holder keeps the view until the apply has ended. PostgreSQL's own error, 55P03, and no
    // refusal of the script's; nothing has changed. This part waits 5 s of real time: the time is the script's own
    // lock_timeout, which the script sets for itself and takes from no caller, so the case cannot give it a shorter one.
    assertEquals((waiting(dryRun=false,keeps=true)(_ => ()),db.transaction(under),state()),((3,List(s"DOWN035.database|$database"),List("55P03")),(Some("v"),Some(view)),(Some("v"),true,tokens)),"the lock not granted")
    // The lock that the block takes is held by the script's transaction after the block, at its next statement. A
    // writer holds ch_users: the dry run takes its first lock and is seen waiting for its second, and the locks of
    // its session on the two relations are then the view exclusively, granted, and ch_users shared, waited for.
    db.transaction { c => clear(c); migrate(c) }
    val (writer,writerPid)=barrier(config)
    try {
      exec(writer,"LOCK TABLE ch_users IN ROW EXCLUSIVE MODE")
      val running=Future(child(script,config,Map.empty,"mode"->"dry-run"))(scala.concurrent.ExecutionContext.global)
      McpTestFixtures.await(IO.blocking(waitingFor(db,writerPid)))(_>=1).unsafeRunSync()
      assertEquals(db.transaction(c => Sql.rows(c,"SELECT r.relname::text,l.mode,l.granted FROM pg_locks l JOIN pg_class r ON r.oid=l.relation JOIN pg_stat_activity a ON a.pid=l.pid WHERE ?=ANY(pg_blocking_pids(a.pid)) AND l.locktype='relation' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND r.relname IN('ch_tokens','ch_users') ORDER BY 1,2",writerPid)(r =>
        (r.getString(1),r.getString(2),r.getBoolean(3)))),List(("ch_tokens","AccessExclusiveLock",true),("ch_users","ShareLock",false)),"the locks of the script's session while it waits for ch_users")
      writer.commit()
      val ran=Await.result(running,30.seconds)
      assertEquals((ran.exit,ran.out.linesIterator.toList.last,db.transaction(under),state()),(0,"DOWN035.result|dry-run-complete",(Some("v"),Some(view)),(Some("v"),true,tokens)))
    } finally let(writer)
  }}}

  // A table under the name is the state before the move, and the script answers it so wherever it finds it: at its
  // first check, and again once it has its lock. Found only there, the table was put under the name while the script
  // waited for that lock: here the view is dropped and the earlier release's table made, by one transaction. The
  // lock that the script is given is then on that table, there is no move to take back, and it says `absent` and
  // exits 0 as its first check would have, where it refused before with the text of a view that is not the
  // migration's. Shown by that replacement behind the lock (the barrier of the cases above). Two runs of the script
  // do not show it: the second of two runs waits at its first check, and ends there (the case's second part).
  test("down-035 answers a table that it finds under the name once it has its lock as it answers one at its first check: where the view is dropped and the earlier release's table is put under the name while the apply or the dry run waits for its lock, DOWN035.result|absent, exit 0, no other line and no error, and nothing changes; a run of any mode that is started while an apply holds the name waits at its first check instead and, when that apply has taken the move back, ends with PostgreSQL's own error (XX000), exit 3, the database's line alone, and has changed nothing") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    assert(mint(auth,session(auth,"a"),"kept").secret.nonEmpty)
    val database=OwnedDatabase.name(config)
    def apply(preflight: List[String])=List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN035.plan"))
    /** The preflight of a database that migration 035 left: its lines. */
    def preflight(): List[String] = {
      val (exit,lines)=down(config)
      assertEquals((exit,lines.last,db.transaction(under)),(0,"DOWN035.result|preflight-complete",(Some("v"),Some(view))),lines.mkString("\n"))
      lines
    }
    /** What is under the name, the ledger row, and the names of the library's tokens. */
    def state()=db.transaction(c => (kindUnder(c),ledger(c),held(c).map(_.name)))
    // The script gives this answer as soon as it has its first lock, before it asks for either of its two other
    // locks, which a table under the name does not need: a reader of the library's table, a session of its own that
    // has that table shared from before the script starts until the script has ended, does not keep the answer back
    // (the script's third lock would wait for the reader, and end with 55P03 after the script's 5 s).
    List(false,true).foreach { dryRun =>
      val plan=preflight()
      val (reader,_)=barrier(config)
      val ran=try {
        exec(reader,"LOCK TABLE ponygirls_account_tokens IN ACCESS SHARE MODE")
        behindItsLock(config,db,("VERBOSITY"->"sqlstate")::(if(dryRun) List("mode"->"dry-run") else apply(plan)))(holder => exec(holder,("DROP VIEW ch_tokens"::earlierTokens)*))
      } finally let(reader)
      assertEquals(((ran.exit,ran.out.linesIterator.toList,states(ran)),state()),((0,List(s"DOWN035.database|$database","DOWN035.result|absent"),Nil),(Some("r"),true,List("kept"))),s"a table under the name behind the lock, the library's table held by a reader, dry run $dryRun")
      // The table is empty and the tokens are in the library's table still: the migration's view again.
      db.transaction { c => exec(c,"DROP TABLE ch_tokens"); migrate(c) }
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
        assertEquals(db.transaction(c => Sql.rows(c,"SELECT r.relname::text,l.mode,l.granted FROM pg_locks l JOIN pg_class r ON r.oid=l.relation JOIN pg_stat_activity a ON a.pid=l.pid WHERE ?=ANY(pg_blocking_pids(a.pid)) AND l.locktype='relation' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND r.relname='ch_tokens'",firstPid)(r =>
          (r.getString(1),r.getString(2),r.getBoolean(3)))),List(("ch_tokens","AccessShareLock",false)),s"$mode: what the second run waits for")
        writer.commit()
        val (one,two)=(Await.result(first,30.seconds),Await.result(second,30.seconds))
        assertEquals(((one.exit,one.out.linesIterator.toList.last),(two.exit,two.out.linesIterator.toList,states(two))),((0,"DOWN035.result|applied"),(3,List(s"DOWN035.database|$database"),List("XX000"))),mode)
        assertEquals(db.transaction(c => (kindUnder(c),ledger(c),held(c).map(_.name),Sql.rows(c,"SELECT info->>'name' FROM ch_tokens ORDER BY 1")(_.getString(1)))),(Some("r"),false,Nil,List("kept")),s"$mode: what the first apply left, and nothing else")
      } finally let(writer)
      // Moved again for the next mode: migration 035 on the table that the first apply made.
      db.transaction(migrate)
    }
  }}}

  // What a preflight finds under the name at its snapshot it answers as its first check answers it. A preflight takes
  // no lock that could hold the name. Between its first check and its transaction it makes its view of the rows,
  // which reads the library's table: a holder that has that table exclusively keeps the preflight there, puts
  // another thing under the name and lets go, and the preflight's snapshot is taken behind that change.
  test("down-035's preflight answers what it finds under the name at its snapshot as its first check answers it, where the view was replaced between that check and the snapshot: an ordinary table, and nothing, DOWN035.result|absent and exit 0; a partitioned table, the two lines of refused-another-relation and exit 3; a view that is not the migration's, DOWN035.result|refused-another-view and exit 3; no plan is offered and nothing else changes") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    assert(mint(auth,session(auth,"a"),"kept").secret.nonEmpty)
    val database=OwnedDatabase.name(config)
    def clear(c: Connection): Unit = kindUnder(c).foreach(kind => exec(c,if(kind=="v") "DROP VIEW ch_tokens" else "DROP TABLE ch_tokens"))
    /** What is under the name, the ledger row, and the names of the library's tokens. */
    def state()=db.transaction(c => (kindUnder(c),ledger(c),held(c).map(_.name)))
    val absent=(0,List(s"DOWN035.database|$database","DOWN035.result|absent"),List.empty[String])
    List[(Option[String],List[String],(Int,List[String],List[String]))](
      (Some("r"),earlierTokens,absent),
      (None,Nil,absent),
      (Some("p"),List("CREATE TABLE ch_tokens(moved text) PARTITION BY LIST (moved)"),(3,List(s"DOWN035.database|$database","DOWN035.relation|p","DOWN035.result|refused-another-relation"),List("P0001"))),
      (Some("v"),List("CREATE VIEW ch_tokens AS SELECT 'x'::text AS moved"),(3,List(s"DOWN035.database|$database","DOWN035.result|refused-another-view"),List("P0001")))).foreach { (kind,replacement,answer) =>
      db.transaction { c => clear(c); migrate(c) }
      assertEquals(db.transaction(under),(Some("v"),Some(view)))
      val (holder,holderPid)=barrier(config)
      try {
        exec(holder,"LOCK TABLE ponygirls_account_tokens IN ACCESS EXCLUSIVE MODE")
        val running=Future(child(script,config,Map.empty,"VERBOSITY"->"sqlstate"))(scala.concurrent.ExecutionContext.global)
        McpTestFixtures.await(IO.blocking(waitingFor(db,holderPid)))(_>=1).unsafeRunSync()
        exec(holder,("DROP VIEW ch_tokens"::replacement)*)
        holder.commit()
        val ran=Await.result(running,30.seconds)
        assertEquals(((ran.exit,ran.out.linesIterator.toList,states(ran)),state()),(answer,(kind,true,List("kept"))),s"$kind under the name at the preflight's snapshot")
      } finally let(holder)
    }
  }}}

  // The rows that the way back judges, copies and deletes are those of the table that its third lock holds: its view
  // of the rows is made inside the transaction that changes, after the locks. A view keeps the table it was made on,
  // whatever name that table has later: made before the locks, it would read the earlier table where another
  // transaction renamed the library's table and put a second one under its name while the script waited, and the lock
  // and the DELETE, which go by the name, would be on the second: its tokens would be deleted and never copied, under
  // a plan that the earlier table's tokens still match. Shown by that replacement behind the lock (the barrier of the
  // cases above), twice: under the apply with the plan of the earlier table, then under the dry run.
  test("down-035 judges, copies and deletes the rows of the table that its third lock holds: where the library's table is renamed and a table of other tokens is put under its name while the apply or the dry run waits for its lock, the script counts the tokens of the table under the name; the apply with the earlier plan is refused (DOWN035.result|refused-unconfirmed, exit 3) and no table loses a row; with a plan made then, the apply copies back the tokens of the table under the name and empties that table alone") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    assert(mint(auth,session(auth,"a"),"of the first table").secret.nonEmpty)
    val database=OwnedDatabase.name(config)
    def apply(preflight: List[String])=List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN035.plan"))
    def names(c: Connection,table: String): List[String] = Sql.rows(c,s"SELECT name FROM $table ORDER BY 1")(_.getString(1))
    /** The maintenance: the table under the library's name renamed to `kept`, and a table of the same form under the
      * name, with `tokens`. */
    def replace(kept: String,tokens: List[String])(c: Connection): Unit = {
      exec(c,s"ALTER TABLE ponygirls_account_tokens RENAME TO $kept",s"CREATE TABLE ponygirls_account_tokens(LIKE $kept INCLUDING ALL)")
      tokens.foreach(name => Sql.exec(c,"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,'a',?,?,now(),'{Read}')",UUID.randomUUID().toString,Wire.hash(Wire.secret()),name))
    }
    /** What is under the name ch_tokens, the ledger row, and the tokens of each table by its name. */
    def state(tables: String*)=db.transaction(c => (under(c),ledger(c),tables.toList.map(names(c,_))))
    val (preflightExit,preflight)=down(config)
    assertEquals((preflightExit,preflight.last,printed(preflight)("DOWN035.tokens.held"),state("ponygirls_account_tokens")),(0,"DOWN035.result|preflight-complete","1",((Some("v"),Some(view)),true,List(List("of the first table")))),preflight.mkString("\n"))
    // The apply with the plan of the first table, the table replaced behind its lock: another plan now, nothing changed.
    val second=List("of the second table, one","of the second table, two")
    val refusedApply=behindItsLock(config,db,apply(preflight))(replace("shared_tokens_first",second))
    val refusedLines=refusedApply.out.linesIterator.toList
    assertEquals((refusedApply.exit,refusedLines.last,printed(refusedLines)("DOWN035.tokens.held"),state("ponygirls_account_tokens","shared_tokens_first")),
      (3,"DOWN035.result|refused-unconfirmed","2",((Some("v"),Some(view)),true,List(second,List("of the first table")))),refusedLines.mkString("\n"))
    // The dry run, the table replaced once more behind its lock: it counts the third table's token, nothing changed.
    val third=List("of the third table")
    val dryRun=behindItsLock(config,db,List("mode"->"dry-run"))(replace("shared_tokens_second",third))
    val dryRunLines=dryRun.out.linesIterator.toList
    val replaced=((Some("v"),Some(view)),true,List(third,second,List("of the first table")))
    assertEquals((dryRun.exit,dryRunLines.last,printed(dryRunLines)("DOWN035.tokens.held"),printed(dryRunLines)("DOWN035.tokens.copied_back"),state("ponygirls_account_tokens","shared_tokens_second","shared_tokens_first")),
      (0,"DOWN035.result|dry-run-complete","1","1",replaced),dryRunLines.mkString("\n"))
    // A plan made now is of the table under the name: the apply copies its token back and empties it alone.
    val copied=applied(script,"DOWN035",config)
    assertEquals((copied("DOWN035.tokens.held"),copied("DOWN035.tokens.copied_back")),("1","1"))
    assertEquals(db.transaction(c => (kindUnder(c),ledger(c),Sql.rows(c,"SELECT info->>'name' FROM ch_tokens ORDER BY 1")(_.getString(1)),List("ponygirls_account_tokens","shared_tokens_second","shared_tokens_first").map(names(c,_)))),
      (Some("r"),false,third,List(Nil,second,List("of the first table"))))
  }}}

  // The transaction that changes is at READ COMMITTED whatever isolation level its caller's session has by default: the
  // script states the level. Its first lock statement stands in a block, and a block takes a snapshot where LOCK TABLE
  // alone takes none: at REPEATABLE READ or SERIALIZABLE that would be the transaction's one snapshot, taken before
  // the lock is granted, and the checks and the counts would read the state from before the wait. Shown twice. By a
  // token that is minted while the script waits for its lock: the apply finds another plan than its preflight's and
  // refuses, and the dry run counts the token. And by the level itself, read inside the transaction: a trigger of this
  // case's on the library's table, which the script's DELETE FROM that table fires once, for the statement, says the
  // level of the transaction it runs in as a NOTICE on the script's error stream; a transaction of the same caller
  // that states no level (the control) is at the caller's default.
  test("down-035's transaction that changes is at READ COMMITTED whatever isolation level its caller's session has by default (read committed, repeatable read, serializable), and reads, once it has its lock, what was committed while it waited for it: a token minted behind the lock makes the apply refuse (DOWN035.result|refused-unconfirmed, exit 3, nothing changed) and is counted by the dry run; an apply by a caller whose default is serializable takes the move back") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val owner=session(auth,"a")
    assert(mint(auth,owner,"kept").secret.nonEmpty)
    val database=OwnedDatabase.name(config)
    val said="shared_tokens_level="
    db.transaction(c => exec(c,s"CREATE FUNCTION shared_tokens_level() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN RAISE NOTICE '$said%', current_setting('transaction_isolation'); RETURN NULL; END $$$$",
      "CREATE TRIGGER shared_tokens_level BEFORE DELETE ON ponygirls_account_tokens FOR EACH STATEMENT EXECUTE FUNCTION shared_tokens_level()"))
    /** The levels that the trigger said during a run, one for each DELETE FROM the library's table. */
    def levels(ran: CheckChild.Result): List[String] = ran.err.linesIterator.collect { case line if line.contains(said) => line.drop(line.indexOf(said)+said.length).trim }.toList
    /** What the caller's session has by default, as PGOPTIONS gives it (a space in a value is written `\ `). */
    def caller(level: Option[String]): Map[String,String] = level.map(value => Map("PGOPTIONS"->s"-c default_transaction_isolation=${value.replace(" ","\\ ")}")).getOrElse(Map.empty)
    def apply(preflight: List[String])=List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->printed(preflight)("DOWN035.plan"))
    def state()=db.transaction(c => (under(c),ledger(c),held(c).map(_.name).sorted))
    val unstated=Files.createTempFile("chronicle-shared-tokens-level-",".sql")
    try {
      Files.writeString(unstated,"BEGIN;\nDELETE FROM public.ponygirls_account_tokens WHERE false;\nROLLBACK;\n")
      for(level <- List(None,Some("repeatable read"),Some("serializable")); dryRun <- List(false,true)) {
        val what=s"minted behind the lock: ${level.getOrElse("read committed")}, ${if(dryRun) "dry run" else "apply"}"
        assertEquals(levels(child(unstated,config,caller(level))),List(level.getOrElse("read committed")),s"$what: the control, a transaction of this caller that states no level")
        val (preflightExit,preflight)=psqlAs(script,config,caller(level))
        val before=state()
        assertEquals((preflightExit,preflight.last,printed(preflight)("DOWN035.tokens.held"),before._1,before._2),(0,"DOWN035.result|preflight-complete",before._3.size.toString,(Some("v"),Some(view)),true),preflight.mkString("\n"))
        val ran=behindItsLock(config,db,if(dryRun) List("mode"->"dry-run") else apply(preflight),caller(level))(_ => assert(mint(auth,owner,what).secret.nonEmpty))
        val lines=ran.out.linesIterator.toList
        // The dry run reaches its DELETE, at READ COMMITTED; the refused apply does not reach it.
        assertEquals((ran.exit,lines.last,printed(lines)("DOWN035.tokens.held"),levels(ran)),
          if(dryRun) (0,"DOWN035.result|dry-run-complete",(before._3.size+1).toString,List("read committed")) else (3,"DOWN035.result|refused-unconfirmed",(before._3.size+1).toString,Nil),s"$what\n${lines.mkString("\n")}")
        assertEquals(state(),(before._1,before._2,(what::before._3).sorted),s"$what: nothing changed but the minted token")
      }
      // Nothing is committed meanwhile: the apply of a caller whose default is serializable, at READ COMMITTED as well.
      val serializable=caller(Some("serializable"))
      val (preflightExit,preflight)=psqlAs(script,config,serializable)
      val names=state()._3
      assertEquals((preflightExit,preflight.last,names.size),(0,"DOWN035.result|preflight-complete",7),preflight.mkString("\n"))
      val ran=child(script,config,serializable,apply(preflight)*)
      val lines=ran.out.linesIterator.toList
      assertEquals((ran.exit,lines.last,printed(lines)("DOWN035.tokens.copied_back"),levels(ran)),(0,"DOWN035.result|applied","7",List("read committed")),lines.mkString("\n"))
      assertEquals(db.transaction(c => (kindUnder(c),ledger(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1)),Sql.rows(c,"SELECT info->>'name' FROM ch_tokens ORDER BY 1")(_.getString(1)))),(Some("r"),false,Some(0),names))
    } finally Files.delete(unstated)
  }}}

  // A time of creation outside the years 0001 to 9999 of UTC. The move itself can make one: PostgreSQL reads hour 24 and
  // second 60 of a day's end as the first instant of the next day or minute, so a hand-written row of the earlier table
  // at the end of year 9999 passes step 2 (the check script's predicate, which stays as it is) and is carried as the
  // first instant of year 10000. The earlier table could hold any text for it, but step 2 takes a year of four digits
  // only, so a later start could not move such a row again: the way back refuses it, and what it does return a later
  // start moves again. Before year 1 the text has no year that names the instant at all.
  test("down-035 refuses, before any change and in every mode, a token whose time of creation lies outside the years 0001 to 9999 of UTC: the two that the move carried from hour 24 and from second 60 of 9999-12-31, one written a microsecond before year 1, and the two times that are not finite; DOWN035.result|refused-tokens with the two counts, exit 3, the view, the ledger row and every token as they were; after the operator's correction (the first or the last instant of those years, or the token's removal) the way back applies, prints each time with a year of four digits, and a later start moves the tokens again with the same instants; this release lists each time, the two sides of 15 October 1582 among them, with the text that the earlier release's row has, before the way back and after the next start") { left { (config,db) =>
    val database=OwnedDatabase.name(config)
    val modes=List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"0"))
    def instant(c: Connection,id: String): Option[String] = Sql.one(c,"SELECT to_char(created_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"') FROM ponygirls_account_tokens WHERE id=?",id)(_.getString(1))
    // Forward. Both texts have the form and are times for PostgreSQL: step 2 takes them, as the check script does.
    val (hour24,second60,plain)=db.transaction(c => (planted(c,"a",name="hour 24",created="9999-12-31T24:00:00Z"),planted(c,"a",name="second 60",created="9999-12-31T23:59:60Z"),planted(c,"a",name="plain")))
    assertEquals(notCarriable(config),("0",Nil))
    db.initialize()
    db.transaction { c =>
      assertEquals((under(c)._1,List(hour24,second60).map(token => instant(c,token.id.toString))),(Some("v"),List.fill(2)(Some("10000-01-01T00:00:00.000000Z"))))
      assertEquals(Sql.rows(c,"SELECT name FROM ponygirls_account_tokens WHERE created_at=make_timestamptz(10000,1,1,0,0,0,'UTC') AND extract(epoch FROM created_at)=253402300800 ORDER BY name")(_.getString(1)),List("hour 24","second 60"))
    }
    // The other end, and the times that are not finite: rows of the library's table that only a hand writes.
    def byHand(time: String): String = { val id=UUID.randomUUID().toString
      db.transaction { c => Sql.exec(c,s"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,'a',?,'written by hand',$time,'{Read}')",id,Wire.hash(Wire.secret())); () }
      id }
    val early=byHand("make_timestamptz(1,1,1,0,0,0,'UTC') - interval '1 microsecond'"); val never=byHand("'-infinity'"); val always=byHand("'infinity'")
    def state()=db.transaction(c => (under(c),ledger(c),held(c)))
    val before=state()
    assertEquals((before._1,before._2,before._3.size),((Some("v"),Some(view)),true,6))
    modes.foreach { variables =>
      val (exit,lines)=down(config,variables*)
      assertEquals((exit,lines),(3,List(s"DOWN035.database|$database","DOWN035.tokens.held|6","DOWN035.tokens.refused.id_no_uuid|0","DOWN035.tokens.refused.owner_without_user|0",
        // The four whose written time has not step 2's form are counted under that key as well: the two of year 10000
        // and the two that are not finite. The one before year 1 is not: its text has the form, and names another instant.
        "DOWN035.tokens.refused.created_before_year_1|2","DOWN035.tokens.refused.created_after_year_9999|3","DOWN035.tokens.refused.row_not_carriable|4","DOWN035.result|refused-tokens")),variables.toString)
      assertEquals(state(),before,s"$variables: nothing changed")
    }
    // What an operator does with such a row: a time within the years, or the token's removal. The times given here are
    // the last and the first instant of those years.
    db.transaction { c =>
      assertEquals(Sql.exec(c,"UPDATE ponygirls_account_tokens SET created_at='9999-12-31T23:59:59.999999Z' WHERE id=?",hour24.id.toString),1)
      List(second60.id.toString,never,always).foreach(id => assertEquals(Sql.exec(c,"DELETE FROM ponygirls_account_tokens WHERE id=?",id),1))
    }
    // The one that is left, a microsecond before year 1, is refused for its year alone: its text as written has step 2's
    // form and would name another instant, so nothing but the year's count stands between it and a silent change.
    val (earlyExit,earlyLines)=down(config)
    assertEquals((earlyExit,earlyLines),(3,List(s"DOWN035.database|$database","DOWN035.tokens.held|3","DOWN035.tokens.refused.id_no_uuid|0","DOWN035.tokens.refused.owner_without_user|0",
      "DOWN035.tokens.refused.created_before_year_1|1","DOWN035.tokens.refused.created_after_year_9999|0","DOWN035.tokens.refused.row_not_carriable|0","DOWN035.result|refused-tokens")))
    db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ponygirls_account_tokens SET created_at='0001-01-01T00:00:00Z' WHERE id=?",early),1))
    // Two more times by hand, where the calendars part: the last instant before 15 October 1582, and its first.
    val before1582=byHand("'1582-10-14T23:59:59.999999Z'"); val from1582=byHand("'1582-10-15T00:00:00Z'")
    val kept=List(early,before1582,from1582,plain.id.toString,hour24.id.toString)
    val instants=List(Some("0001-01-01T00:00:00.000000Z"),Some("1582-10-14T23:59:59.999999Z"),Some("1582-10-15T00:00:00.000000Z"),Some("2026-12-01T10:00:00.000000Z"),Some("9999-12-31T23:59:59.999999Z"))
    // Each time as the server prints it: this release lists it so before the way back, the earlier release's row has
    // it so, and this release lists it so again after the next start (owner decision Q363: the library reads the stored
    // instant; before that, a time before 15 October 1582 was listed with another date).
    val texts=List("0001-01-01T00:00:00Z","1582-10-14T23:59:59.999999Z","1582-10-15T00:00:00Z","2026-12-01T10:00:00Z","9999-12-31T23:59:59.999999Z")
    val auth=new Auth(db,config)
    def listedTimes(): List[Option[String]] = { val all=listed(auth,session(auth,"a")).map(token => token.id.toString -> token.created).toMap; kept.map(all.get) }
    assertEquals(db.transaction(c => kept.map(instant(c,_))),instants)
    assertEquals(listedTimes(),texts.map(Some(_)),"listed by this release before the way back")
    val back=applied(script,"DOWN035",config)
    assertEquals((back("DOWN035.tokens.copied_back"),back("DOWN035.tokens.refused.created_before_year_1"),back("DOWN035.tokens.refused.created_after_year_9999")),("5","0","0"))
    db.transaction { c =>
      assertEquals((under(c)._1,ledger(c)),(Some("r"),false))
      // Each time as the earlier release's row has it, and as that release's typed decode of `info` reads it.
      assertEquals(kept.map(id => Sql.one(c,"SELECT info->>'createdAt' FROM ch_tokens WHERE id=?::uuid",id)(_.getString(1))),texts.map(Some(_)))
      assertEquals(kept.map(id => Sql.one(c,"SELECT info FROM ch_tokens WHERE id=?::uuid",id)(r => Wire.decode(TokenInfo.codecJson,Sql.json(r,"info")).createdAt)),texts.map(Some(_)))
    }
    assertEquals(notCarriable(config),("0",Nil))
    // A later start moves them again: the same instants.
    db.initialize()
    assertEquals(db.transaction(c => (under(c)._1,ledger(c),kept.map(instant(c,_)))),(Some("v"),true,instants))
    assertEquals(listedTimes(),texts.map(Some(_)),"listed by this release after the next start")
    assertEquals(bearer(auth,hour24.secret),Right(("a",Some(hour24.id),List(Scope.Read),false)))
  }}

  // The script addresses the schema public, whatever search path its caller has.
  test("down-035 changes the schema public alone: run by a caller whose search path names a schema of its own first, which holds relations of the same names in the state the script takes back (the view of 035, its ledger row, a user and a token), it takes the move back in public and leaves that schema's relations as they were") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val token=mint(auth,session(auth,"a"),"in public")
    // The caller's own schema. Its view is made by the migration's own text, run with that schema first in the path.
    db.transaction { c =>
      exec(c,"CREATE SCHEMA own","SET LOCAL search_path=own,public","CREATE TABLE own.ch_schema_migrations(version integer PRIMARY KEY)","CREATE TABLE own.ch_users(id text PRIMARY KEY)","INSERT INTO own.ch_users VALUES('a')",
        "CREATE TABLE own.ponygirls_account_tokens(LIKE public.ponygirls_account_tokens INCLUDING ALL)")
      Sql.exec(c,"INSERT INTO own.ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,'a',?,'in the own schema',now(),'{Read}')",UUID.randomUUID().toString,Wire.hash(Wire.secret()))
      migrate(c)
    }
    def own()=db.transaction(c => (Sql.one(c,"SELECT c.relkind::text FROM pg_class c WHERE c.relname='ch_tokens' AND c.relnamespace='own'::regnamespace")(_.getString(1)),Sql.one(c,"SELECT moved FROM own.ch_tokens")(_.getString(1)),
      Sql.rows(c,"SELECT version FROM own.ch_schema_migrations")(_.getInt(1)),Sql.rows(c,"SELECT name FROM own.ponygirls_account_tokens")(_.getString(1))))
    val ownBefore=own()
    assertEquals(ownBefore,(Some("v"),Some(view),List(35),List("in the own schema")))
    assertEquals(db.transaction(c => (under(c),ledger(c),held(c).map(_.name))),((Some("v"),Some(view)),true,List("in public")))
    val caller=Map("PGOPTIONS"->"-c search_path=own,public")
    val (preflightExit,preflight)=psqlAs(script,config,caller)
    assertEquals((preflightExit,preflight.last,printed(preflight)("DOWN035.tokens.held")),(0,"DOWN035.result|preflight-complete","1"),preflight.mkString("\n"))
    val (exit,lines)=psqlAs(script,config,caller,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->OwnedDatabase.name(config),"expect_plan"->printed(preflight)("DOWN035.plan"))
    assertEquals((exit,lines.last),(0,"DOWN035.result|applied"),lines.mkString("\n"))
    // public: the earlier release's table with the token, no ledger row, the library's table empty.
    assertEquals(db.transaction(c => (kindUnder(c),ledger(c),Sql.one(c,"SELECT count(*) FROM public.ponygirls_account_tokens")(_.getInt(1)),Sql.rows(c,"SELECT id FROM public.ch_tokens")(_.getObject(1,classOf[UUID])))),
      (Some("r"),false,Some(0),List(token.token.id)))
    assertEquals(own(),ownBefore,"the caller's own schema is as it was")
  }}}

  // The other bound of 4.5: the move's statement runs under the pool's statement timeout. The start's own path runs, on
  // a pool whose configuration gives it a short one, as the lock's case gives it a short lock timeout (the production
  // value is pinned by ChronicleJdbcRuntimeTest); the case asserts the kind of the failure and no duration. What the
  // move's copy waits for is a lock on the library's token table that no other statement of this start needs: the
  // initialiser's index statement takes that table shared, which the holder's shared lock admits, and with no configured
  // token the installation writes none. So with the same lock held and the same bound a start on the moved database
  // completes: the timeout ran out inside the move.
  test("a start whose move cannot finish within the pool's statement timeout fails by that timeout and leaves everything as it was: the table with its row, no view, no ledger row 35, the library's table empty; when the move can write, a start completes it, and with the same lock held a start on the moved database completes") { left { (config,db) =>
    val token=db.transaction(planted(_,"a"))
    def state()=db.transaction(c => (kindUnder(c),ledger(c),tableState(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1))))
    val before=state()
    assertEquals((before._1,before._2,before._3._1,before._4),(Some("r"),false,Some(1),Some(0)))
    val bounded=config.copy(databaseLimits=config.databaseLimits.copy(statementTimeout=2.seconds))
    /** While another connection holds the library's token table shared: readers and another shared lock pass, a write
      * waits. */
    def holding[A](run: => A): A = {
      val holder=java.sql.DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Config.credential(config.databasePasswordFile))
      try { holder.setAutoCommit(false); exec(holder,"LOCK TABLE ponygirls_account_tokens IN SHARE MODE"); run } finally { try holder.rollback() finally holder.close() }
    }
    holding {
      val failure=service(bounded)(starting => intercept[StorageFailure](starting.initialize()))
      assertEquals((failure.failureClass,failure.state),(StorageFailureClass.DeadlineExceeded,Some("57014")))
      assertEquals(state(),before)
    }
    db.initialize()
    assertEquals(db.transaction(c => (under(c),ledger(c),Sql.one(c,"SELECT count(*) FROM ponygirls_account_tokens")(_.getInt(1)))),((Some("v"),Some(view)),true,Some(1)))
    holding(service(bounded)(_.initialize()))
    assertEquals(bearer(new Auth(db,config),token.secret),Right(("a",Some(token.id),List(Scope.Read),false)))
  }}

  /** The start lock (PostgresLifecycle: pg_advisory_xact_lock(71393721)) as the catalog shows one that is waited for. */
  private val startLockWaitedFor="SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND NOT granted AND classid=0 AND objid=71393721 AND database=(SELECT oid FROM pg_database WHERE datname=current_database())"
  /** How many sessions wait for a lock that the session of this id holds. */
  private val waitedForBy="SELECT count(*) FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid))"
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
  /** What two starts must leave on a database of the release before 034 that held `token` and one session: both views,
    * the ledger's rows 34 and 35, the session and the token in the library's tables once. */
  private def movedOnce(db: Database,token: Planted): Unit = db.transaction { c =>
    assertEquals((List("ch_sessions","ch_tokens").map(kindUnder(c,_)),Sql.rows(c,"SELECT version FROM ch_schema_migrations WHERE version IN(34,35) ORDER BY version")(_.getInt(1))),(List(Some("v"),Some("v")),List(34,35)))
    assertEquals((Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions")(_.getInt(1)),held(c).map(row => (row.id,row.name))),(Some(1),List((token.id.toString,"of the release before 034"))))
  }

  // Two starts at once. The start lock lets one run its first phase while the other waits, and the second then finds
  // both moves done. Barriers in PostgreSQL, no timing: another connection holds the earlier table of tokens shared, so
  // the first start waits inside its first phase, at the guarded statement of 005, and holds the start lock; the second
  // start is then seen in the catalog waiting for that lock; only then is the barrier released.
  // The start lock orders the first phases and nothing after them. A start's backfill follows its first phase and
  // begins with one read of ch_revisions and ch_revision_info; where that read of the first start falls between the
  // second start's migrations 006 and 009, PostgreSQL ends one of the two starts (the case below). So this case
  // orders that read as well, by a second barrier and no timing. A gate asks for ch_chunks shared while the first
  // start is held, which has had that table exclusively since 001: the gate has it from the end of that start's first
  // phase. The second start then takes the start lock and waits for the gate at 001, where it asks for ch_chunks
  // exclusively and holds nothing that the backfill reads. The first start makes its backfill beside it and is seen
  // waiting for the start lock, at its last phase; only then is the gate opened, and the second start's first phase
  // runs while the first start holds no table.
  test("two starts at once on a database of the release before 034: the second waits for the start lock while the first is inside its first phase, and is then held at the first table it takes exclusively until the first has made its backfill; both end well, the session and the token are in the library's tables once, the ledger has its rows 34 and 35, both views are there, and both credentials work") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize(); earlier(db); beforeSessions(db)
    val cookie=Wire.secret()
    val token=db.transaction { c => Sql.exec(c,"INSERT INTO ch_sessions(hash,owner) VALUES(?,'a')",Wire.hash(cookie)); planted(c,"a",name="of the release before 034") }
    assertEquals(db.transaction(c => (List("ch_sessions","ch_tokens").map(kindUnder(c,_)),List(34,35).map(ledger(c,_)),List("ponygirls_account_sessions","ponygirls_account_tokens").map(table => Sql.one(c,s"SELECT count(*) FROM $table")(_.getInt(1))))),
      (List(Some("r"),Some("r")),List(false,false),List(Some(0),Some(0))))
    def seen(sql: String,args: Sql.Param*): Unit = { McpTestFixtures.await(IO.blocking(db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)))(_>=1).unsafeRunSync(); () }
    val (holder,holderPid)=barrier(config); val (gate,gatePid)=barrier(config)
    val (first,second)=try {
      exec(holder,"LOCK TABLE ch_tokens IN ACCESS SHARE MODE")
      val first=Future(service(config)(_.initialize()))(scala.concurrent.ExecutionContext.global)
      seen(waitedForBy,holderPid)
      val gated=Future(exec(gate,"LOCK TABLE ch_chunks IN ACCESS SHARE MODE"))(scala.concurrent.ExecutionContext.global)
      seen(waits,gatePid)
      val second=Future(service(config)(_.initialize()))(scala.concurrent.ExecutionContext.global)
      seen(startLockWaitedFor)
      holder.rollback()
      // The gate has its table: the first start's first phase has ended. The second start waits for the gate: it has
      // the start lock. The start lock is waited for again: by the first start, whose backfill is made.
      Await.result(gated,60.seconds)
      seen(waitedForBy,gatePid)
      seen(startLockWaitedFor)
      gate.rollback()
      (first,second)
    } finally let(holder,gate)
    Await.result(first,60.seconds); Await.result(second,60.seconds)
    movedOnce(db,token)
    val auth=new Auth(db,config)
    assertEquals((auth.browser(cookie).user.id,bearer(auth,token.secret)),("a",Right(("a",Some(token.id),List(Scope.Read),false))))
  }}}

  // Two starts at once in the schedule in which they do not both end well, pinned as the service has it today; the
  // slice on a start beside another process changes it. A start's backfill is not under the start lock (PostgresLifecycle:
  // "nothing but the table locks of their statements orders a batch and another process's first phase") and begins
  // with one read of ch_revisions joined to ch_revision_info (ArchiveProjection.backfill), which takes ch_revisions
  // shared and then ch_revision_info. Every start's first phase takes ch_revision_info exclusively at migration 006
  // and ch_revisions exclusively at 009. Where the first start's read falls between the second's 006 and 009, each
  // holds what the other waits for, and PostgreSQL ends one of them after its deadlock timeout (docs/operations.md
  // says of a start beside a serving process that PostgreSQL ends a request, or the start, where each holds what the
  // other waits for, and says it of another start). The window is made certain by barriers in PostgreSQL, no timing.
  // The first start is held inside its first phase at the library initialiser's index statement (`park` has the
  // shared session table exclusively), where it has ch_generations and ch_revisions exclusively. Behind it queue
  // `gate`, which asks for ch_generations shared, and `hold`, which asks for ch_revisions exclusively; the second
  // start waits for the start lock. The first start is let go: its first phase ends, `gate` and `hold` have their
  // tables, the second start runs its migrations up to 008, where it waits for `gate` at ch_generations with
  // ch_revision_info since 006, and the first start's read waits for `hold` at ch_revisions. `hold` lets go: the read
  // has ch_revisions and waits for ch_revision_info. `gate` lets go: the second start reaches 009.
  // Which of the two PostgreSQL ends is its deadlock check's choice and not this schedule's: the start in whose
  // session the check first finds the circle, a second (deadlock_timeout) after that session began to wait. That is
  // the first start if the second has reached 009 by then, and the second otherwise: of 30 runs of this case on the
  // test host, the first 29 times and the second once. Either way the moves are made once: an ended first start had
  // committed its first phase, an ended second start leaves nothing of its own.
  test("two starts at once where the first's backfill read falls between the second's migrations 006 and 009: each holds what the other waits for and PostgreSQL ends exactly one of them (40P01), which fails with the start's line of the stage migrate, code jdbc-40P01; the other ends well, the session and the token are in the library's tables once, the ledger has its rows 34 and 35 and both views are there; the ended start, made again, ends well, and both credentials work") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize(); earlier(db); beforeSessions(db)
    val cookie=Wire.secret()
    val token=db.transaction { c => Sql.exec(c,"INSERT INTO ch_sessions(hash,owner) VALUES(?,'a')",Wire.hash(cookie)); planted(c,"a",name="of the release before 034") }
    def seen(sql: String,args: Sql.Param*): Unit = { McpTestFixtures.await(IO.blocking(db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)))(_>=1).unsafeRunSync(); () }
    /** A start: how it ended, well or with the failure of the store that ended it. */
    def start(): Option[StorageFailure] = try { service(config)(_.initialize()); None } catch { case failure: StorageFailure => Some(failure) }
    val (park,parkPid)=barrier(config); val (gate,gatePid)=barrier(config); val (hold,holdPid)=barrier(config)
    val ends=try {
      exec(park,"LOCK TABLE ponygirls_account_sessions IN ACCESS EXCLUSIVE MODE")
      val first=Future(start())(scala.concurrent.ExecutionContext.global)
      seen(waitedForBy,parkPid)
      val gated=Future(exec(gate,"LOCK TABLE ch_generations IN ACCESS SHARE MODE"))(scala.concurrent.ExecutionContext.global)
      seen(waits,gatePid)
      val held=Future(exec(hold,"LOCK TABLE ch_revisions IN ACCESS EXCLUSIVE MODE"))(scala.concurrent.ExecutionContext.global)
      seen(waits,holdPid)
      val second=Future(start())(scala.concurrent.ExecutionContext.global)
      seen(startLockWaitedFor)
      park.rollback()
      Await.result(gated,60.seconds); Await.result(held,60.seconds)
      // The second start waits for the gate at 008; the first start's read waits for the hold at ch_revisions.
      seen(waitedForBy,gatePid); seen(waitedForBy,holdPid)
      hold.rollback()
      // The read has ch_revisions and waits for ch_revision_info, which the second start has had since 006.
      seen("SELECT count(*) FROM pg_locks l JOIN pg_class r ON r.oid=l.relation WHERE r.relname='ch_revision_info' AND r.relnamespace=current_schema()::regnamespace AND NOT l.granted")
      gate.rollback()
      List(Await.result(first,60.seconds),Await.result(second,60.seconds))
    } finally let(park,gate,hold)
    // Exactly one of the two is ended, by PostgreSQL's deadlock check; its line is the one a start's process ends with.
    val ended=ends.flatten
    assertEquals(ended.map(failure => (failure.failureClass,failure.state)),List((StorageFailureClass.Fault,Some("40P01"))),s"the first start, then the second: ${ends.map(_.fold("ended well")(failure => s"${failure.failureClass} ${failure.state}"))}")
    assertEquals(Main.failureLine(ponygirls.runtime.StartFailure.StageFailure("migrate",None,ended.head)),"chronicle failure stage=migrate code=jdbc-40P01 error=JdbcFailure message=\"database-unavailable\"")
    movedOnce(db,token)
    // The ended start, made again.
    service(config)(_.initialize())
    movedOnce(db,token)
    val auth=new Auth(db,config)
    assertEquals((auth.browser(cookie).user.id,bearer(auth,token.secret)),("a",Right(("a",Some(token.id),List(Scope.Read),false))))
  }}}

  // Row 22 of the design's section 3: of an owner's revoked issued tokens the library keeps the 100 newest. It removes
  // the older ones when that owner revokes a token, and when an installation writes a changed declaration, then for
  // every declared owner. The move itself removes none; a start that installs every user's fingerprint, as the first
  // start of this release does on a database of the release before 034, is such an installation.
  test("an owner's revoked tokens beyond the 100 newest: the migrating start of a database of the release before 035 carries all of them and a start that changes nothing keeps them; they go at the owner's next revocation, and at a start whose declaration changes a user for every declared owner, the 100 newest staying; the migrating start of a database of the release before 034 removes them itself") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    val all=(1 to 130).map(n => f"revoked $n%03d").toList
    def revoked(owner: String): List[String] = db.transaction(c => Sql.rows(c,"SELECT name FROM ponygirls_account_tokens WHERE owner=? AND revoked ORDER BY name",owner)(_.getString(1)))
    def plant(owner: String): Unit = db.transaction { c => (1 to 130).foreach(n => planted(c,owner,name=f"revoked $n%03d",revoked=true,created=f"2026-11-01T10:00:00.$n%03dZ")); () }
    // The release before 035: its sessions have moved, and every user's fingerprint is installed.
    db.initialize(); earlier(db); plant("a"); plant("c")
    db.initialize()
    assertEquals((revoked("a"),revoked("c")),(all,all),"the move carries every revoked token")
    db.initialize()
    assertEquals((revoked("a"),revoked("c")),(all,all),"a start that changes nothing removes none")
    // a revokes one more token: a's revoked tokens beyond the 100 newest go, c's stay.
    val auth=new Auth(db,config)
    val owner=session(auth,"a")
    val fresh=mint(auth,owner,"revoked 131")
    auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(fresh.token.id)))
    assertEquals((revoked("a"),revoked("c")),(all.drop(31):+"revoked 131",all))
    // A start whose declaration changes a user, here b: every declared owner's.
    service(config.copy(users=config.users.map(user => if(user.id=="b") user.copy(enabled=false) else user)))(_.initialize())
    assertEquals((revoked("a"),revoked("c")),(all.drop(31):+"revoked 131",all.drop(30)))
    // The release before 034: no fingerprint is installed, so the migrating start installs every user's.
    earlier(db); beforeSessions(db); plant("b")
    db.initialize()
    assertEquals(revoked("b"),all.drop(30))
  }}}

  // The check script, which the refusal of step 2 names, judges every layout whose start this release migrates: a token
  // table without the column of 030, or without those of 005 and 030, is read with the value those migrations give an
  // existing row. So the operator's sequence holds on such a database as the refusal's text gives it: the script
  // before the upgrade, the refused start (whose phase takes the added columns back), the script again, the listed
  // row's removal, the start. The row with 16 scopes is carried only because no row of such a layout has the right.
  // The receipts' table of such a layout lacks the column that names a token, which is migration 030's as well, and
  // its sessions are in the earlier table: both moves run in the start that is taken.
  test("on a database of a layout before migration 030, and of one before 005, the check script counts and lists the row that cannot be carried, before the upgrade and after the start that is refused for it, and changes nothing; after that row's removal by its id the start moves the rest") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    List(List(earlierTable,earlierConfigured),List(earlierTable)).foreach { layout =>
      db.initialize(); earlier(db,layout); beforeSessions(db)
      db.transaction(c => exec(c,"ALTER TABLE ch_mutations DROP COLUMN token"))
      def columns()=db.transaction(c => List("ch_tokens","ch_mutations").map(table => Sql.rows(c,"SELECT column_name::text FROM information_schema.columns WHERE table_schema=current_schema() AND table_name=? ORDER BY ordinal_position",table)(_.getString(1))))
      val layoutColumns=columns()
      assertEquals(layoutColumns,List(List("id","owner","hash","info","revoked")++Option.when(layout.size==2)("static_config"),List("owner","request_id","digest","result")))
      val (kept,nameless)=db.transaction { c =>
        val id=UUID.randomUUID(); val secret=Wire.secret()
        Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info) VALUES(?,'a',?,?::jsonb)",id,Wire.hash(secret),info(id,"kept",List(Scope.Read),"2026-10-01T08:00:00Z"))
        val nameless=UUID.randomUUID()
        Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info) VALUES(?,'a',?,?::jsonb)",nameless,Wire.hash(Wire.secret()),text(name="\"\"").replace("%s",nameless.toString))
        val sixteen=UUID.randomUUID()
        Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info) VALUES(?,'a',?,?::jsonb)",sixteen,Wire.hash(Wire.secret()),text(name="\"sixteen\"",scopes=(1 to 16).map(n => f"\"s$n%02d\"").mkString("[",",","]")).replace("%s",sixteen.toString))
        (Planted(id,secret),nameless)
      }
      val rows=db.transaction(tableState)
      // Before the upgrade: the count, and with mode=list the row's id; the default mode prints no id.
      assertEquals(notCarriable(config),("1",List(nameless.toString)))
      val (countExit,counted)=psql(check,config)
      assertEquals((countExit,printed(counted)("CSC.tokens.not_carriable"),printed(counted)("CSC.receipts.naming_a_token"),counted.last,counted.exists(_.startsWith("CSC.list."))),(0,"1","0","CSC.result|complete",false),counted.mkString("\n"))
      // The start is refused with the text as it is, and its phase leaves the table as it was: the same columns and rows.
      assertEquals(intercept[DomainError](db.initialize()),refusal(1))
      assertEquals((columns(),db.transaction(tableState)),(layoutColumns,rows))
      // The remedy the refusal names, where it names it.
      assertEquals(notCarriable(config),("1",List(nameless.toString)))
      assertEquals((columns(),db.transaction(tableState)),(layoutColumns,rows),"the script changes nothing")
      db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ch_tokens WHERE id=?",nameless),1))
      assertEquals(notCarriable(config),("0",Nil))
      db.initialize()
      assertEquals((db.transaction(c => (under(c)._1,held(c).map(row => (row.name,row.scopes.size)))),bearer(new Auth(db,config),kept.secret)),((Some("v"),List(("kept",1),("sixteen",16))),Right(("a",Some(kept.id),List(Scope.Read),false))))
    }
  }}}

  // The general rule of the way back: it forms the rows it is about to write and refuses every token whose row, so
  // written, step 2 of migration 035 would refuse, so that a later start moves whatever it returns. No server writes
  // such a row of the library's table (a mint and a declaration take a name that is not empty and Chronicle's own
  // scopes, Read beside the right); a hand can. The first row is the right as the single scope, which is written as no
  // scope with the right in its column. The header's statement, which says the predicate of the library's columns, is
  // run beside the script. A digest that is no 64 lower-case hexadecimal digits has no form in the library's table.
  test("down-035 refuses, before any change and in every mode, a token whose row as it would write it step 2 of 035 refuses: the right as the single scope, no scope, 17 scopes, 16 beside the right, an empty scope, a scope with a control character, a scope twice, a scope that is NULL, scopes of two dimensions, an empty name; DOWN035.tokens.refused.row_not_carriable counts it, DOWN035.result|refused-tokens, exit 3, nothing changes and the header's statement names the row; the longest lists that step 2 admits and a row with the right twice are taken back and moved again") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val kept=mint(auth,session(auth,"a"),"kept")
    val database=OwnedDatabase.name(config)
    val modes=List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"0"))
    def state()=db.transaction(c => (under(c),ledger(c),Sql.rows(c,"SELECT id||' '||name||' '||scopes::text||' '||revoked||' '||managed FROM ponygirls_account_tokens ORDER BY id")(_.getString(1))))
    def named(): List[String] = db.transaction(c => Sql.rows(c,naming)(_.getString(1)))
    def byHand(name: String,scopes: String): String = { val id=UUID.randomUUID().toString
      db.transaction { c => Sql.exec(c,s"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,'a',?,$name,now(),$scopes)",id,Wire.hash(Wire.secret())); () }
      id }
    val sixteen=(1 to 16).map(n => f"s$n%02d").toList
    def list(scopes: List[String]): String = scopes.mkString("'{",",","}'")
    assertEquals(named(),Nil)
    List("the right as the single scope" -> ("'by hand'","'{OperateJobs}'"),"no scope" -> ("'by hand'","'{}'"),"17 scopes" -> ("'by hand'",list(sixteen:+"s17")),"16 scopes beside the right" -> ("'by hand'",list(sixteen:+"OperateJobs")),
      "an empty scope" -> ("'by hand'","'{Read,\"\"}'"),"a scope with a control character" -> ("'by hand'","ARRAY['Read',E'ta\\tb']"),"a scope twice" -> ("'by hand'","'{Read,Read}'"),
      "a scope that is NULL" -> ("'by hand'","ARRAY['Read',NULL]"),"scopes of two dimensions" -> ("'by hand'","ARRAY[['Read'],['Raw']]"),"an empty name" -> ("''","'{Read}'")).foreach { case (what,(name,scopes)) =>
      val id=byHand(name,scopes)
      val before=state()
      modes.foreach { variables =>
        val (exit,lines)=down(config,variables*)
        assertEquals((exit,lines),(3,List(s"DOWN035.database|$database","DOWN035.tokens.held|2","DOWN035.tokens.refused.id_no_uuid|0","DOWN035.tokens.refused.owner_without_user|0",
          "DOWN035.tokens.refused.created_before_year_1|0","DOWN035.tokens.refused.created_after_year_9999|0","DOWN035.tokens.refused.row_not_carriable|1","DOWN035.result|refused-tokens")),s"$what $variables")
        assertEquals(state(),before,s"$what $variables: nothing changed")
      }
      assertEquals(named(),List(id),what)
      db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ponygirls_account_tokens WHERE id=?",id),1))
    }
    assertEquals(db.transaction(c => raisedUpdate(c,"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,'a','not-a-digest','by hand',now(),'{Read}')",UUID.randomUUID().toString)),Some("23514"))
    // What step 2 admits is taken back and moved again: 16 scopes, 15 beside the right, and a row that holds the right's
    // text twice, which is written, and so moved again, with the right once.
    byHand("'sixteen'",list(sixteen)); byHand("'fifteen and the right'",list(sixteen.take(15):+"OperateJobs")); byHand("'the right twice'","'{Read,OperateJobs,OperateJobs}'")
    assertEquals(named(),Nil)
    val back=applied(script,"DOWN035",config)
    assertEquals((back("DOWN035.tokens.copied_back"),back("DOWN035.tokens.refused.row_not_carriable")),("4","0"))
    assertEquals(db.transaction(c => Sql.rows(c,"SELECT (info->>'name')||': '||jsonb_array_length(info->'scopes')||' scopes, the right '||operate_jobs FROM ch_tokens ORDER BY 1")(_.getString(1))),
      List("fifteen and the right: 15 scopes, the right true","kept: 1 scopes, the right false","sixteen: 16 scopes, the right false","the right twice: 1 scopes, the right true"))
    assertEquals(notCarriable(config),("0",Nil))
    db.initialize()
    assertEquals(db.transaction(c => (under(c)._1,Sql.rows(c,"SELECT name||': '||cardinality(scopes)||' scopes, the last '||scopes[cardinality(scopes)] FROM ponygirls_account_tokens ORDER BY 1")(_.getString(1)))),
      (Some("v"),List("fifteen and the right: 16 scopes, the last OperateJobs","kept: 1 scopes, the last Read","sixteen: 16 scopes, the last s16","the right twice: 2 scopes, the last OperateJobs")))
    assertEquals(bearer(auth,kept.secret.get).map(_._2),Right(Some(kept.token.id)))
  }}}

  // A time before year 1 is written without its era. Its text has step 2's form and names another instant, so that
  // only the year's count refuses it, but for one day: 29 February of a leap year before year 1 is written as a day that
  // the year of that number does not have. Such a token is counted under both keys, and the header's statement names
  // it. Within the years 0001 to 9999 the text names the instant that PostgreSQL holds, a leap day's too.
  test("down-035 counts a token of 29 February of 1 BC under tokens.refused.created_before_year_1 and under tokens.refused.row_not_carriable, since its time as written names no time, and the header's statement names it; a leap day within the years is taken back and moved again with the same instant") { OwnedDatabase.created("shared_tokens") { config => service(config) { db =>
    db.initialize()
    val database=OwnedDatabase.name(config)
    def byHand(time: String): String = { val id=UUID.randomUUID().toString
      db.transaction { c => Sql.exec(c,s"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,'a',?,'by hand',$time,'{Read}')",id,Wire.hash(Wire.secret())); () }
      id }
    def written(id: String): Option[String] = db.transaction(c => Sql.one(c,"SELECT w.text||' '||pg_input_is_valid(w.text,'timestamptz') FROM (SELECT to_char(created_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS text FROM ponygirls_account_tokens WHERE id=?) w",id)(_.getString(1)))
    val leap=byHand("'0001-02-29 00:00:00+00 BC'"); val inside=byHand("'0004-02-29T00:00:00Z'")
    assertEquals((written(leap),written(inside)),(Some("0001-02-29T00:00:00Z false"),Some("0004-02-29T00:00:00Z true")))
    def state()=db.transaction(c => (under(c),ledger(c),held(c).map(row => (row.id,row.created))))
    val before=state()
    List(Nil,List("mode"->"dry-run"),List("mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"0")).foreach { variables =>
      val (exit,lines)=down(config,variables*)
      assertEquals((exit,lines),(3,List(s"DOWN035.database|$database","DOWN035.tokens.held|2","DOWN035.tokens.refused.id_no_uuid|0","DOWN035.tokens.refused.owner_without_user|0",
        "DOWN035.tokens.refused.created_before_year_1|1","DOWN035.tokens.refused.created_after_year_9999|0","DOWN035.tokens.refused.row_not_carriable|1","DOWN035.result|refused-tokens")),variables.toString)
      assertEquals(state(),before,s"$variables: nothing changed")
    }
    assertEquals(db.transaction(c => Sql.rows(c,naming)(_.getString(1))),List(leap))
    db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ponygirls_account_tokens WHERE id=?",leap),1))
    assertEquals(db.transaction(c => Sql.rows(c,naming)(_.getString(1))),Nil)
    assertEquals(applied(script,"DOWN035",config)("DOWN035.tokens.copied_back"),"1")
    assertEquals(db.transaction(c => Sql.one(c,"SELECT info->>'createdAt' FROM ch_tokens WHERE id=?::uuid",inside)(_.getString(1))),Some("0004-02-29T00:00:00Z"))
    db.initialize()
    assertEquals(db.transaction(c => Sql.one(c,"SELECT (created_at=timestamptz '0004-02-29T00:00:00Z')::text FROM ponygirls_account_tokens WHERE id=?",inside)(_.getString(1))),Some("true"))
  }}}

  // Step 2's predicate is one text in three places: the migration, the check script that an operator runs before the
  // upgrade, and the way back, which applies it to the rows it would write. So no row passes one and fails another.
  test("the predicate of step 2 is one text in migration 035, in the check script and in down-035: the five expressions that judge a row, compared with their white space folded") {
    def expressions(text: String): String = {
      val last="ELSE false END AS right_text"
      val from=text.indexOf("coalesce(jsonb_typeof(t.info->'name')"); val until=text.indexOf(last,from)
      Check(from>=0 && until>from,"test","the predicate was not found")
      text.substring(from,until+last.length).replaceAll("\\s+"," ")
    }
    val stream=getClass.getResourceAsStream("/035_shared_tokens.sql")
    Check(stream!=null,"test","missing migration resource")
    val migration=expressions(scala.util.Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString))
    assert(List("AS name_ok","AS scopes_ok","AS created_ok","AS hash_ok","AS right_text").forall(migration.contains),migration)
    assertEquals(expressions(Files.readString(check)),migration,"the check script")
    assertEquals(expressions(Files.readString(script)),migration,"the way back")
  }
}

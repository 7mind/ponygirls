package chronicle

import chronicle.api.*
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.{Callable,Executors,TimeUnit}
import ponygirls.auth.AccountSql

/** The tables of the shared account library in Chronicle's database (slice C1 of the credential store's move, and
  * since the sessions moved onto them, slice C2a; docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.1,
  * 4.3 and 4.5). A start's first phase creates them as the library defines them, on a new database and on one that an
  * earlier release left, with Chronicle's three triggers on the sessions' table and nothing else of its own, and
  * writes the fingerprints of the declared users; a later start with the same declaration writes nothing of them and
  * makes none again; they come and go with the phase, whose unit they are part of, behind the start lock. The browser
  * sessions are rows of them (the move itself: SharedSessionsMigrationTest), and since migration 035 the tokens are
  * (SharedTokensMigrationTest).
  *
  * Each case has a database of its own in the runner's cluster (OwnedDatabase): a new database is the subject. The
  * definition the tables are compared with is not written out: it is what AccountSql.initialize makes
  * in a database that has nothing else, so a change of the library's layout is not a change of these cases. */
final class SharedAccountTablesTest extends munit.FunSuite {
  import OwnedDatabase.{connected,service}
  private val tables=List("ponygirls_account_schema","ponygirls_account_sessions","ponygirls_account_tokens","ponygirls_account_users")
  /** Which relations are the shared account tables: the four of `tables`, by name. Their common prefix selected
    * exactly them until provider sign-in; `ponygirls_account_identities` has the prefix too and is a table of the
    * imperative accounts (ImperativeAccountSql.initialize makes it, AccountSql.initialize does not), one of the
    * service's other tables here as `ponygirls_imperative_users` is. */
  private val named=tables.map(table => s"'$table'").mkString("c.relname IN(",",",")")
  /** The key of the start lock (PostgresLifecycle.start). */
  private val startLock=71393721L
  private def created[A](run: Config => A): A = OwnedDatabase.created("shared_accounts")(run)
  /** What the catalog says of the shared account tables: every column, constraint and index by its definition, and the
    * rows of the account schema's ledger. */
  private def defined(c: Connection): List[String] = {
    val shared=s"c.relnamespace=current_schema()::regnamespace AND c.relkind='r' AND $named"
    Sql.rows(c,s"""SELECT c.relname||' column '||a.attnum||' '||a.attname||' '||format_type(a.atttypid,a.atttypmod)||CASE WHEN a.attnotnull THEN ' NOT NULL' ELSE '' END
        ||coalesce(' DEFAULT '||pg_get_expr(d.adbin,d.adrelid),'')
      FROM pg_class c JOIN pg_attribute a ON a.attrelid=c.oid AND a.attnum>0 AND NOT a.attisdropped LEFT JOIN pg_attrdef d ON d.adrelid=c.oid AND d.adnum=a.attnum WHERE $shared
      UNION ALL SELECT c.relname||' constraint '||k.conname||' '||pg_get_constraintdef(k.oid) FROM pg_class c JOIN pg_constraint k ON k.conrelid=c.oid WHERE $shared
      UNION ALL SELECT c.relname||' index '||pg_get_indexdef(i.indexrelid) FROM pg_class c JOIN pg_index i ON i.indrelid=c.oid WHERE $shared
      UNION ALL SELECT c.relname||' trigger '||pg_get_triggerdef(t.oid) FROM pg_class c JOIN pg_trigger t ON t.tgrelid=c.oid AND NOT t.tgisinternal WHERE $shared
      ORDER BY 1""")(_.getString(1))++
      Sql.rows(c,"SELECT version FROM ponygirls_account_schema ORDER BY version")(row => s"ponygirls_account_schema version ${row.getInt(1)}")
  }
  /** The shared tables that exist, each with what identifies its storage (a table made again or written again has another). */
  private def stored(c: Connection): List[(String,Long,Long)] =
    Sql.rows(c,s"SELECT c.relname,c.oid::bigint,pg_relation_filenode(c.oid)::bigint FROM pg_class c WHERE c.relnamespace=current_schema()::regnamespace AND c.relkind='r' AND $named ORDER BY 1")(r => (r.getString(1),r.getLong(2),r.getLong(3)))
  private def counts(c: Connection): Map[String,Int] =
    tables.filterNot(_=="ponygirls_account_schema").map(table => table -> Sql.one(c,s"SELECT count(*) FROM $table")(_.getInt(1)).get).toMap
  private val empty=Map("ponygirls_account_sessions"->0,"ponygirls_account_tokens"->0,"ponygirls_account_users"->0)
  /** What a start leaves in them for the fixture's three declared users: their fingerprints. */
  private val installed=empty+("ponygirls_account_users"->3)
  /** Every other table of the service, each with its identity: a start that leaves them makes none again. */
  private def others(c: Connection): List[(String,Long)] =
    Sql.rows(c,s"SELECT c.relname,c.oid::bigint FROM pg_class c WHERE c.relnamespace=current_schema()::regnamespace AND c.relkind='r' AND NOT $named ORDER BY 1")(r => (r.getString(1),r.getLong(2)))
  /** The library's definition: what its initialiser makes in a database that has nothing else. */
  private lazy val library: List[String] = created { config => connected(config) { c =>
    c.setAutoCommit(false); AccountSql.initialize(c); c.commit()
    assertEquals(stored(c).map(_._1),tables)
    defined(c)
  }}
  private def code(body: => Any): String = intercept[DomainError](body).code

  test("a new database: the first start makes the shared account tables as the library defines them, with Chronicle's three triggers on the sessions' table and none on the tokens', and writes the fingerprints of the declared users; a second start makes and writes none of them; a mint's token is a row of the tokens' table, which a start keeps and a revocation keeps, revoked; the sessions that the sign-ins made there are ended by the sign-outs") { created { config => service(config) { db =>
    connected(config)(c => assertEquals(stored(c),Nil,"a new database has none of them"))
    db.initialize()
    val first=db.transaction(c => (defined(c),stored(c),counts(c)))
    assertEquals(first._1.filterNot(_.contains(" trigger ")),library)
    assertEquals(first._1.collect { case line if line.contains(" trigger ") => line.split(' ').take(5).mkString(" ") },
      List("ch_security_session_update","ch_security_sessions","ch_security_truncate").map(name => s"ponygirls_account_sessions trigger CREATE TRIGGER $name"),"migration 034's triggers, and no other")
    assertEquals(first._2.map(_._1),tables)
    assertEquals(first._3,installed)
    db.initialize()
    assertEquals(db.transaction(c => (defined(c),stored(c),counts(c))),first,"after a second start")
    // The account operations, with a start among them: the sessions are rows of the shared table while they last, and
    // since the tokens moved (migration 035) a minted token is a row of the tokens' table, which no start and no
    // revocation removes. (Until that move this case pinned that table empty through all of it.)
    val auth=new Auth(db,config)
    val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic")); val session=auth.browser(cookie)
    val (_,other)=Fixtures.admitted(auth.accountLogin(_,"b","synthetic"))
    val minted=auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("synthetic",List(Scope.Read)))).asInstanceOf[Result.Token].result
    assertEquals(auth.bearer(minted.secret.get).user.id,"a")
    auth.refreshBrowser(cookie)
    db.initialize()
    assertEquals(db.transaction(counts),installed+("ponygirls_account_sessions"->2)+("ponygirls_account_tokens"->1),"the two sessions and the token, kept by a start")
    assertEquals(auth.bearer(minted.secret.get).token.map(_.id),Some(minted.token.id))
    auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(minted.token.id)))
    auth.logout(session); auth.accountLogout(auth.browser(other),Vector(ponygirls.auth.AccountJson.actor("b")))
    assertEquals(db.transaction(c => (defined(c),stored(c),counts(c))),(first._1,first._2,installed+("ponygirls_account_tokens"->1)),"after the account operations: the tables as they were made, the sessions ended, the token's row there")
    assertEquals(db.transaction(c => Sql.rows(c,"SELECT id||' '||owner||' '||revoked FROM ponygirls_account_tokens")(_.getString(1))),List(s"${minted.token.id} a true"))
  }}}

  test("a database that an earlier release left, with a session and a token of its own and without the shared tables: a start makes them, moves the session and the token into them, makes no other table again, and the session and the token are as they were") { created { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic"))
    val minted=auth.mutate(auth.browser(cookie),ClientEnvelope(UUID.randomUUID(),Operation.MintToken("synthetic",List(Scope.Read)))).asInstanceOf[Result.Token].result
    def credentials: (String,Option[UUID],List[TokenInfo]) = (auth.browser(cookie).user.id,auth.bearer(minted.secret.get).token.map(_.id),auth.tokens(auth.browser(cookie)).tokens.map(_.info))
    val held=credentials
    assertEquals((held._1,held._2,held._3.map(_.id)),("a",Some(minted.token.id),List(minted.token.id)))
    // What the release before the shared tables leaves: its own tables of sessions and of tokens under their names,
    // holding the session and the token (the token's row as that release's server writes one: its `info` with the
    // time of creation in the text this release listed), and none of the library's tables (no such release can be
    // run here: the state is put in place of this one's). Until the tokens moved (migration 035) this release had the
    // table of tokens itself, and this case moved the session alone.
    db.transaction { c =>
      Sql.exec(c,"DROP VIEW ch_sessions")
      Sql.exec(c,"CREATE TABLE ch_sessions(hash text PRIMARY KEY, owner text NOT NULL REFERENCES ch_users(id), expires timestamptz)")
      Sql.exec(c,"INSERT INTO ch_sessions(hash,owner) SELECT digest,owner FROM ponygirls_account_sessions")
      Sql.exec(c,"DROP VIEW ch_tokens")
      Sql.exec(c,"CREATE TABLE ch_tokens(id uuid PRIMARY KEY, owner text NOT NULL REFERENCES ch_users(id), hash text UNIQUE NOT NULL, info jsonb NOT NULL, revoked boolean NOT NULL DEFAULT false, static_config boolean NOT NULL DEFAULT false, operate_jobs boolean NOT NULL DEFAULT false)")
      assertEquals(Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info) SELECT id::uuid,owner,digest,?::jsonb FROM ponygirls_account_tokens",Wire.encode(TokenInfo.codecJson,held._3.head).noSpaces),1)
      Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version IN(34,35)")
      Sql.exec(c,s"DROP TABLE ${tables.mkString(",")}"); ()
    }
    val before=db.transaction(c => (stored(c),others(c)))
    assertEquals(before._1,Nil)
    assert(before._2.exists(_._1=="ch_sessions") && before._2.exists(_._1=="ch_tokens") && before._2.exists(_._1=="ponygirls_imperative_users"),before._2.map(_._1).toString)
    db.initialize()
    val after=db.transaction(c => (defined(c).filterNot(_.contains(" trigger ")),stored(c).map(_._1),counts(c),others(c)))
    assertEquals((after._1,after._2,after._3),(library,tables,installed+("ponygirls_account_sessions"->1)+("ponygirls_account_tokens"->1)))
    assertEquals(after._4,before._2.filterNot(table => table._1=="ch_sessions" || table._1=="ch_tokens"),"the other tables, each the one it was; the sessions' and the tokens' own tables are gone")
    assertEquals(credentials,held)
  }}}

  test("a token row that the shared tables hold is read: it authenticates as its row says, is listed to its owner and is kept by a start as it is; a session row there that no sign-in made authenticates nothing, and a start removes it") { created { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val (cookie,bearer)=(Wire.secret(),Wire.secret())
    val token=UUID.randomUUID().toString
    def held(c: Connection): List[String] = Sql.rows(c,"""SELECT 'session '||id||' '||owner FROM ponygirls_account_sessions
      UNION ALL SELECT 'token '||id||' '||owner||' '||name||' '||revoked FROM ponygirls_account_tokens ORDER BY 1""")(_.getString(1))
    db.transaction { c =>
      // A session under a password identity that is not its owner's: what the library holds dead.
      Sql.exec(c,"INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity) VALUES('session-synthetic','a',?,?)",Wire.hash(cookie),Wire.hash("synthetic identity"))
      // A token as a mint leaves one, with a scope of Chronicle's. Since the tokens moved (migration 035) the tokens are
      // read from this table: until then this case pinned that such a row authenticated nothing and was listed to
      // nobody. (A row whose scopes are none of Chronicle's, as the library's default `api`: AccountHttpCharacterisationTest.)
      Sql.exec(c,"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,'a',?,'synthetic','2026-12-01T10:00:00Z','{Read}')",token,Wire.hash(bearer)); ()
    }
    val before=db.transaction(c => (held(c),stored(c)))
    assertEquals(before._1,List("session session-synthetic a",s"token $token a synthetic false"))
    def authenticated: Either[String,(String,Option[UUID],List[Scope])] = try { val identity=auth.bearer(bearer); Right((identity.user.id,identity.token.map(_.id),identity.user.scopes)) } catch { case refusal: DomainError => Left(refusal.code) }
    assertEquals((code(auth.browser(cookie)),authenticated),("unauthorized",Right(("a",Some(UUID.fromString(token)),List(Scope.Read)))))
    db.initialize()
    assertEquals(db.transaction(c => (held(c),stored(c),defined(c).filterNot(_.contains(" trigger ")))),(List(s"token $token a synthetic false"),before._2,library))
    assertEquals((code(auth.browser(cookie)),authenticated),("unauthorized",Right(("a",Some(UUID.fromString(token)),List(Scope.Read)))))
    assertEquals(auth.tokens(auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)).tokens,List(ListedToken(TokenInfo(UUID.fromString(token),"synthetic",List(Scope.Read),"2026-12-01T10:00:00Z",false),TokenSource.Issued)))
  }}}

  test("a start that is refused after its first phase made the shared tables leaves none of them, nor anything else; the next start that is not refused makes them") { created { config =>
    // The token step, which follows the account tables in the phase, refuses the declaration: a configured token whose
    // file cannot be read (ArchiveLifecycle, the first phase). Until the declared directory's rule, this case took its
    // refusal from two declared users with one login, which the store refused in the users step; such a declaration
    // is now refused before the tables are made (DeclaredDirectoryRule).
    val refused=config.copy(staticTokens=List(StaticTokenConfig(UUID.randomUUID(),"a","synthetic",List(Scope.Read),java.nio.file.Files.createTempDirectory("chronicle-test-").resolve("absent").toString)))
    service(refused) { db =>
      assertEquals(intercept[DomainError](db.initialize()).code,"config")
    }
    connected(config) { c =>
      assertEquals(stored(c),Nil)
      assertEquals(Sql.one(c,"SELECT count(*) FROM pg_class c WHERE c.relnamespace=current_schema()::regnamespace AND c.relkind='r'")(_.getInt(1)),Some(0),"no table of the refused start is left")
    }
    service(config) { db =>
      db.initialize()
      assertEquals(db.transaction(c => (defined(c).filterNot(_.contains(" trigger ")),stored(c).map(_._1),counts(c))),(library,tables,installed))
    }
  }}

  test("the shared tables are made behind the start lock: a start that waits for it holds no other advisory lock and has made no table, and makes them once the lock is released") { created { config => service(config) { db =>
    val pool=Executors.newSingleThreadExecutor()
    try connected(config) { holder =>
      holder.setAutoCommit(false)
      Sql.exec(holder,"SELECT pg_advisory_xact_lock(?)",startLock)
      val holderPid=Sql.one(holder,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val start=pool.submit(new Callable[Unit] { def call(): Unit = db.initialize() })
      try {
        // The start's backend, once it waits for a lock that the holder's transaction has.
        val waiting=connected(config) { observer =>
          val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20)
          Iterator.continually {
            val found=Sql.one(observer,"SELECT pid FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid))",holderPid)(_.getInt(1))
            if(found.isEmpty) { assert(System.nanoTime()<deadline && !start.isDone,"the start did not come to wait for the start lock"); Thread.sleep(5) }
            found
          }.collectFirst { case Some(pid) => pid }.get
        }
        connected(config) { observer =>
          // It waits for the start lock and for nothing else, and holds no advisory lock: the library's initialiser,
          // whose first statement takes one (AccountSql.initialize), has not begun.
          assertEquals(Sql.rows(observer,"SELECT locktype||' '||((classid::bigint<<32)|objid::bigint)||' '||granted FROM pg_locks WHERE pid=? AND (locktype='advisory' OR NOT granted) ORDER BY 1",waiting)(_.getString(1)),
            List(s"advisory $startLock false"))
          assertEquals(stored(observer),Nil)
        }
        holder.commit()
        start.get(60,TimeUnit.SECONDS)
      } finally holder.rollback()
      assertEquals(db.transaction(c => (defined(c).filterNot(_.contains(" trigger ")),stored(c).map(_._1),counts(c))),(library,tables,installed))
    } finally { pool.shutdownNow(); assert(pool.awaitTermination(30,TimeUnit.SECONDS),"the start's thread did not end") }
  }}}
}

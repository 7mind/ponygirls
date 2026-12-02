package chronicle

import chronicle.api.*
import java.sql.{Connection,DriverManager}
import java.util.{Properties,UUID}
import java.util.concurrent.{Callable,Executors,TimeUnit}
import ponygirls.auth.AccountSql
import scala.util.Using

/** The tables of the shared account library in Chronicle's database, before anything of Chronicle uses them (slice C1 of
  * the credential store's move; docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.1 step 2, 4.3 and
  * 4.5). A start's first phase creates them as the library defines them, empty, on a new database and on one that an
  * earlier release left; a later start changes nothing of them and keeps what they hold; they come and go with the
  * phase, whose unit they are part of, behind the start lock; and until the move no credential is read from them and
  * no account operation writes them.
  *
  * Each case has a database of its own in the runner's cluster, made here and dropped afterwards: a new database is
  * the subject. The definition the tables are compared with is not written out: it is what AccountSql.initialize makes
  * in a database that has nothing else, so a change of the library's layout is not a change of these cases. */
final class SharedAccountTablesTest extends munit.FunSuite {
  private val original=Fixtures.config()
  private val maintenance=original.jdbcUrl.drop(original.jdbcUrl.lastIndexOf('/')+1)
  private val tables=List("ponygirls_account_schema","ponygirls_account_sessions","ponygirls_account_tokens","ponygirls_account_users")
  /** The key of the start lock (PostgresLifecycle.start). */
  private val startLock=71393721L
  private def url(database: String): String = original.jdbcUrl.take(original.jdbcUrl.lastIndexOf('/')+1)+database
  private def name(config: Config): String = config.jdbcUrl.drop(config.jdbcUrl.lastIndexOf('/')+1)
  /** A connection of the fixture's superuser that is no part of the service's pool. */
  private def connected[A](database: String)(run: Connection => A): A = {
    val properties=new Properties; properties.setProperty("user",original.databaseUser); properties.setProperty("password",Fixtures.databasePassword)
    Using.resource(DriverManager.getConnection(url(database),properties))(run)
  }
  private def admin(database: String,statements: String*): Unit =
    connected(database)(c => statements.foreach(sql => Using.resource(c.createStatement())(_.execute(sql))))
  /** A new database with the extensions the service needs, for one case. */
  private def created[A](run: Config => A): A = {
    PostgresAdapter.required()
    val database="shared_accounts_"+UUID.randomUUID().toString.replace("-","")
    admin(maintenance,s"CREATE DATABASE $database")
    try { admin(database,"CREATE EXTENSION vector","CREATE EXTENSION pg_trgm"); run(original.copy(jdbcUrl=url(database))) }
    finally admin(maintenance,s"DROP DATABASE $database WITH (FORCE)")
  }
  private def service[A](config: Config)(run: Database => A): A = Using.resource(new Database(config,IndexProfileCatalog.current(config)))(run)
  /** What the catalog says of the shared account tables: every column, constraint and index by its definition, and the
    * rows of the account schema's ledger. */
  private def defined(c: Connection): List[String] = {
    val shared="c.relnamespace=current_schema()::regnamespace AND c.relkind='r' AND c.relname LIKE 'ponygirls\\_account\\_%'"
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
    Sql.rows(c,"SELECT c.relname,c.oid::bigint,pg_relation_filenode(c.oid)::bigint FROM pg_class c WHERE c.relnamespace=current_schema()::regnamespace AND c.relkind='r' AND c.relname LIKE 'ponygirls\\_account\\_%' ORDER BY 1")(r => (r.getString(1),r.getLong(2),r.getLong(3)))
  private def counts(c: Connection): Map[String,Int] =
    tables.filterNot(_=="ponygirls_account_schema").map(table => table -> Sql.one(c,s"SELECT count(*) FROM $table")(_.getInt(1)).get).toMap
  private val empty=Map("ponygirls_account_sessions"->0,"ponygirls_account_tokens"->0,"ponygirls_account_users"->0)
  /** Every other table of the service, each with its identity: a start that leaves them makes none again. */
  private def others(c: Connection): List[(String,Long)] =
    Sql.rows(c,"SELECT c.relname,c.oid::bigint FROM pg_class c WHERE c.relnamespace=current_schema()::regnamespace AND c.relkind='r' AND c.relname NOT LIKE 'ponygirls\\_account\\_%' ORDER BY 1")(r => (r.getString(1),r.getLong(2)))
  /** The library's definition: what its initialiser makes in a database that has nothing else. */
  private lazy val library: List[String] = created { config => connected(name(config)) { c =>
    c.setAutoCommit(false); AccountSql.initialize(c); c.commit()
    assertEquals(stored(c).map(_._1),tables)
    defined(c)
  }}
  private def code(body: => Any): String = intercept[DomainError](body).code

  test("a new database: the first start makes the shared account tables as the library defines them, empty; a second start makes and writes none of them; and sign-ins, a mint, a revocation, sign-outs and starts leave them empty") { created { config => service(config) { db =>
    connected(name(config))(c => assertEquals(stored(c),Nil,"a new database has none of them"))
    db.initialize()
    val first=db.transaction(c => (defined(c),stored(c),counts(c)))
    assertEquals(first._1,library)
    assertEquals(first._2.map(_._1),tables)
    assertEquals(first._3,empty)
    db.initialize()
    assertEquals(db.transaction(c => (defined(c),stored(c),counts(c))),first,"after a second start")
    // The account operations of today's credential store, with a start among them: none writes a row there.
    val auth=new Auth(db,config)
    val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic")); val session=auth.browser(cookie)
    val (_,other)=Fixtures.admitted(auth.accountLogin(_,"b","synthetic"))
    val minted=auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("synthetic",List(Scope.Read)))).asInstanceOf[Result.Token].result
    assertEquals(auth.bearer(minted.secret.get).user.id,"a")
    auth.refreshBrowser(cookie)
    db.initialize()
    auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(minted.token.id)))
    auth.logout(session); auth.accountLogout(auth.browser(other),Vector(ponygirls.auth.AccountJson.actor("b")))
    assertEquals(db.transaction(c => (defined(c),stored(c),counts(c))),first,"after the account operations")
  }}}

  test("a database that an earlier release left, with a session and a token of its own and without the shared tables: a start makes them, empty, makes no other table again, and the session and the token are as they were") { created { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic"))
    val minted=auth.mutate(auth.browser(cookie),ClientEnvelope(UUID.randomUUID(),Operation.MintToken("synthetic",List(Scope.Read)))).asInstanceOf[Result.Token].result
    // The start of the release before this one is this start without the library's initialiser: what it leaves is this.
    db.transaction { c => Sql.exec(c,s"DROP TABLE ${tables.mkString(",")}"); () }
    val before=db.transaction(c => (stored(c),others(c)))
    assertEquals(before._1,Nil)
    assert(before._2.exists(_._1=="ch_sessions") && before._2.exists(_._1=="ch_tokens") && before._2.exists(_._1=="ponygirls_imperative_users"),before._2.map(_._1).toString)
    def credentials: (String,Option[UUID],List[TokenInfo]) = (auth.browser(cookie).user.id,auth.bearer(minted.secret.get).token.map(_.id),auth.tokens(auth.browser(cookie)).tokens.map(_.info))
    val held=credentials
    assertEquals((held._1,held._2,held._3.map(_.id)),("a",Some(minted.token.id),List(minted.token.id)))
    db.initialize()
    val after=db.transaction(c => (defined(c),stored(c).map(_._1),counts(c),others(c)))
    assertEquals((after._1,after._2,after._3),(library,tables,empty))
    assertEquals(after._4,before._2,"the other tables, each the one it was")
    assertEquals(credentials,held)
  }}}

  test("rows that the shared tables hold are kept by a start as they are, and authenticate nothing: no credential is read from them before the move") { created { config => service(config) { db =>
    db.initialize()
    val auth=new Auth(db,config)
    val (cookie,bearer)=(Wire.secret(),Wire.secret())
    val token=UUID.randomUUID().toString
    def held(c: Connection): List[String] = Sql.rows(c,"""SELECT 'user '||id||' '||enabled FROM ponygirls_account_users UNION ALL SELECT 'session '||id||' '||owner FROM ponygirls_account_sessions
      UNION ALL SELECT 'token '||id||' '||owner||' '||name||' '||revoked FROM ponygirls_account_tokens ORDER BY 1""")(_.getString(1))
    db.transaction { c =>
      Sql.exec(c,"INSERT INTO ponygirls_account_users(id,identity,enabled) VALUES('a',?,true)",Wire.hash("synthetic identity"))
      Sql.exec(c,"INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity) VALUES('session-synthetic','a',?,?)",Wire.hash(cookie),Wire.hash("synthetic identity"))
      Sql.exec(c,"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at) VALUES(?,'a',?,'synthetic',now())",token,Wire.hash(bearer)); ()
    }
    val before=db.transaction(c => (held(c),stored(c)))
    assertEquals(before._1,List("session session-synthetic a",s"token $token a synthetic false","user a true"))
    db.initialize()
    assertEquals(db.transaction(c => (held(c),stored(c),defined(c))),(before._1,before._2,library))
    assertEquals((code(auth.browser(cookie)),code(auth.bearer(bearer))),("unauthorized","unauthorized"))
    assertEquals(auth.tokens(auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)).tokens,Nil)
  }}}

  test("a start that is refused after its first phase made the shared tables leaves none of them, nor anything else; the next start that is not refused makes them") { created { config =>
    // The users step, which follows the account tables in the phase, is refused by the store itself: c is declared with
    // the login that a, written before it, holds (ArchiveLifecycle, the first phase).
    val refused=config.copy(users=config.users.map(user => if(user.id=="c") user.copy(login="a") else user))
    service(refused) { db =>
      assertEquals(intercept[StorageFailure](db.initialize()).failureClass,StorageFailureClass.Fault)
    }
    connected(name(config)) { c =>
      assertEquals(stored(c),Nil)
      assertEquals(Sql.one(c,"SELECT count(*) FROM pg_class c WHERE c.relnamespace=current_schema()::regnamespace AND c.relkind='r'")(_.getInt(1)),Some(0),"no table of the refused start is left")
    }
    service(config) { db =>
      db.initialize()
      assertEquals(db.transaction(c => (defined(c),stored(c).map(_._1),counts(c))),(library,tables,empty))
    }
  }}

  test("the shared tables are made behind the start lock: a start that waits for it holds no other advisory lock and has made no table, and makes them once the lock is released") { created { config => service(config) { db =>
    val pool=Executors.newSingleThreadExecutor()
    try connected(name(config)) { holder =>
      holder.setAutoCommit(false)
      Sql.exec(holder,"SELECT pg_advisory_xact_lock(?)",startLock)
      val holderPid=Sql.one(holder,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val start=pool.submit(new Callable[Unit] { def call(): Unit = db.initialize() })
      try {
        // The start's backend, once it waits for a lock that the holder's transaction has.
        val waiting=connected(name(config)) { observer =>
          val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20)
          Iterator.continually {
            val found=Sql.one(observer,"SELECT pid FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid))",holderPid)(_.getInt(1))
            if(found.isEmpty) { assert(System.nanoTime()<deadline && !start.isDone,"the start did not come to wait for the start lock"); Thread.sleep(5) }
            found
          }.collectFirst { case Some(pid) => pid }.get
        }
        connected(name(config)) { observer =>
          // It waits for the start lock and for nothing else, and holds no advisory lock: the library's initialiser,
          // whose first statement takes one (AccountSql.initialize), has not begun.
          assertEquals(Sql.rows(observer,"SELECT locktype||' '||((classid::bigint<<32)|objid::bigint)||' '||granted FROM pg_locks WHERE pid=? AND (locktype='advisory' OR NOT granted) ORDER BY 1",waiting)(_.getString(1)),
            List(s"advisory $startLock false"))
          assertEquals(stored(observer),Nil)
        }
        holder.commit()
        start.get(60,TimeUnit.SECONDS)
      } finally holder.rollback()
      assertEquals(db.transaction(c => (defined(c),stored(c).map(_._1),counts(c))),(library,tables,empty))
    } finally { pool.shutdownNow(); assert(pool.awaitTermination(30,TimeUnit.SECONDS),"the start's thread did not end") }
  }}}
}

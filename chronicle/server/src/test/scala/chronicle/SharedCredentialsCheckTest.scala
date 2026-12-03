package chronicle

import chronicle.api.*
import java.nio.file.{Files,Path}
import java.sql.Connection
import java.util.UUID

/** The operator's count of what the move of the credential store onto the shared account library will find,
  * scripts/check-shared-credentials.sql (slice C1; docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md,
  * 4.6 with the amendments A1 and A3), run exactly as the operator runs it (psql -f), in both of its modes, against a
  * database of the case's own (OwnedDatabase): without credentials, and with rows of every kind it counts, planted
  * with plain SQL, since most of them no release writes. Every expected count is derived from the planted rows, each
  * of which says what it is.
  *
  * Three states. `earlier`: the database as the release before migration 034 leaves it, on which the script counts the
  * sessions of `ch_sessions` and the tokens of `ch_tokens`; no such release can be run here, so this release starts
  * the database and the case puts that release's tables in the place of the views and empties what that release never
  * writes. `between`: the database as the release before migration 035 leaves it, the sessions moved (the view under
  * their name), the tokens in that release's `ch_tokens` (`beforeTokens`, the tokens' half of both). `started`: the
  * database as this release's start leaves it, both moved: the script has nothing left to count there and refuses. */
final class SharedCredentialsCheckTest extends munit.FunSuite {
  import OwnedDatabase.{connected,service}
  private val check=Path.of("scripts","check-shared-credentials.sql")
  private val uuid="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
  private final case class Checked(exit: Int,lines: List[String],err: String) {
    def keys: List[String] = lines.map(_.takeWhile(_!='|'))
    def counters: Map[String,String] = lines.filterNot(_.startsWith("CSC.list.")).map { line => val separator=line.indexOf('|'); line.take(separator) -> line.drop(separator+1) }.toMap
    def listed: List[String] = lines.collect { case line if line.startsWith("CSC.list.token|") => line.stripPrefix("CSC.list.token|") }
  }
  /** The script as the operator runs it, with a search path that does not reach the service's tables. */
  private def checked(config: Config,mode: Option[String]=None,options: String="-c search_path=csc_nowhere"): Checked = {
    Check(Files.isRegularFile(check),"test",s"missing check $check")
    val psql=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,
      "PGDATABASE"->OwnedDatabase.name(config),"PGOPTIONS"->options)
    val ran=CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1")++mode.toList.flatMap(value => List("-v",s"mode=$value"))++List("-f",check.toString),sys.env,connection,CheckChild.limit)
    Checked(ran.exit,ran.out.linesIterator.toList,ran.err)
  }
  /** A database of the case's own, started by this release. */
  private def started(run: (Config,Database) => Unit): Unit = OwnedDatabase.created("shared_credentials")(config => service(config) { db => db.initialize(); run(config,db) })
  /** The tokens' half of an earlier release's state, on a database that this release started: that release's table of
    * tokens under the name (001.sql with the columns of 005 and 030) in place of the view that migration 035 leaves,
    * no ledger row 35, and the shared token table empty, as that release makes it and never writes it. A token that
    * this release's server wrote meanwhile becomes that release's row, as its server writes one: `info` with the id,
    * the name, the typed scopes, the time of creation and `revoked` false; the job-operation right and the mark of a
    * configured token in their columns. */
  private def beforeTokens(db: Database): Unit = db.transaction { c =>
    Sql.exec(c,"DROP VIEW ch_tokens")
    Sql.exec(c,"CREATE TABLE ch_tokens(id uuid PRIMARY KEY, owner text NOT NULL REFERENCES ch_users(id), hash text UNIQUE NOT NULL, info jsonb NOT NULL, revoked boolean NOT NULL DEFAULT false, static_config boolean NOT NULL DEFAULT false, operate_jobs boolean NOT NULL DEFAULT false)")
    Sql.exec(c,"""INSERT INTO ch_tokens(id,owner,hash,info,revoked,static_config,operate_jobs)
      SELECT id::uuid,owner,digest,jsonb_build_object('id',id,'name',name,'scopes',to_jsonb(array_remove(scopes,'OperateJobs')),
        'createdAt',to_char(created_at AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),'revoked',false),revoked,managed,'OperateJobs'=ANY(scopes)
      FROM ponygirls_account_tokens""")
    Sql.exec(c,"DELETE FROM ponygirls_account_tokens")
    Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=35"); ()
  }
  /** A database of the case's own as the release before migration 035 leaves it: the sessions moved, the tokens in
    * its table. */
  private def between(run: (Config,Database) => Unit): Unit = started { (config,db) => beforeTokens(db); run(config,db) }
  /** A database of the case's own as the release before migration 034 leaves it: its table of sessions under the name
    * (001.sql with the end nullable, 020), no ledger row 34, its table of tokens (`beforeTokens`), and the shared
    * account tables empty, as that release makes them and never writes them. */
  private def earlier(run: (Config,Database) => Unit): Unit = started { (config,db) =>
    db.transaction { c =>
      Sql.exec(c,"DROP VIEW ch_sessions")
      Sql.exec(c,"CREATE TABLE ch_sessions(hash text PRIMARY KEY, owner text NOT NULL REFERENCES ch_users(id), expires timestamptz)")
      Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=34")
      Sql.exec(c,"DELETE FROM ponygirls_account_users"); ()
    }
    beforeTokens(db)
    run(config,db)
  }
  private val counts=List("CSC.sessions.total","CSC.sessions.owners","CSC.sessions.with_an_end","CSC.sessions.not_carried","CSC.sessions.past_their_end","CSC.sessions.of_disabled_owners",
    "CSC.sessions.hash_not_sha256","CSC.tokens.total","CSC.tokens.issued_active","CSC.tokens.issued_revoked","CSC.tokens.configured","CSC.tokens.with_job_operations","CSC.tokens.of_disabled_owners",
    "CSC.tokens.not_carriable","CSC.tokens.not_carriable.name","CSC.tokens.not_carriable.scopes","CSC.tokens.not_carriable.created_at","CSC.tokens.not_carriable.hash","CSC.tokens.not_carriable.operate_jobs_text","CSC.tokens.info_id_differs",
    "CSC.tokens.name_control_char","CSC.tokens.most_active_of_one_owner","CSC.tokens.most_revoked_of_one_owner","CSC.tokens.scope.Ingest","CSC.tokens.scope.Read","CSC.tokens.scope.Raw",
    "CSC.tokens.scope.other","CSC.receipts.naming_a_token","CSC.users.total","CSC.users.enabled","CSC.users.id_empty","CSC.users.id_over_128","CSC.users.login_empty","CSC.users.outside_library_rule",
    "CSC.users.credential_not_pbkdf2","CSC.shared.tables_present")
  private val shared=List("CSC.shared.users","CSC.shared.sessions","CSC.shared.tokens")
  private def keys(sharedRows: Boolean): List[String] = ("CSC.database"::counts)++(if(sharedRows) shared else Nil):+"CSC.result"
  private def numbers(ran: Checked): Map[String,String] = ran.counters--List("CSC.database","CSC.result")
  /** The digest of a secret that nobody has. */
  private def digest(): String = Wire.hash(Wire.secret())
  /** A token row of `a` written by hand, for the cases beside the planted one: its `info` as the server writes it but for
    * the name and the scopes, each given as its JSON text. */
  private def plant(c: Connection,scopes: String="[\"Read\"]",jobs: Boolean=false,name: String="\"planted\"",hash: String=digest()): UUID = {
    val id=UUID.randomUUID()
    Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info,operate_jobs) VALUES(?,'a',?,?::jsonb,?)",id,hash,
      "{\"id\":\""+id+"\",\"name\":"+name+",\"scopes\":"+scopes+",\"createdAt\":\"2026-12-01T10:00:00Z\",\"revoked\":false}",jobs)
    id
  }

  test("a started database without credentials: every count of sessions, tokens and receipts is 0, the users are the three declared, the shared tables are there and empty; the last line is CSC.result|complete, exit 0; without the shared tables their rows are not printed") { earlier { (config,db) =>
    val ran=checked(config)
    assertEquals((ran.exit,ran.keys,ran.lines.last),(0,keys(sharedRows=true),"CSC.result|complete"),ran.err)
    val expected=(counts++shared).map(_ -> "0").toMap++Map("CSC.users.total"->"3","CSC.users.enabled"->"3","CSC.shared.tables_present"->"3")
    assertEquals(numbers(ran),expected)
    assertEquals(ran.counters("CSC.database"),OwnedDatabase.name(config))
    // The same counts in the list mode and under the mode's own name, and nothing listed.
    List(Some("list"),Some("count")).foreach { mode => val again=checked(config,mode); assertEquals((again.exit,again.lines),(0,ran.lines),again.err) }
    // A database that only earlier releases started has none of the shared tables.
    db.transaction { c => Sql.exec(c,"DROP TABLE ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens"); () }
    val earlier=checked(config)
    assertEquals((earlier.exit,earlier.keys,earlier.lines.last),(0,keys(sharedRows=false),"CSC.result|complete"),earlier.err)
    assertEquals(numbers(earlier),expected--shared+("CSC.shared.tables_present"->"0"))
  }}

  test("planted rows of every kind are counted, each once under each count it belongs to; the default run prints nothing but counts; mode=list prints, beside the same counts, exactly the ids of the token rows that cannot be carried and nothing else of a row") { earlier { (config,db) =>
    val astral=new String(Character.toChars(0x1F600))
    val (past,future)=("clock_timestamp()-interval '1 hour'","clock_timestamp()+interval '1 hour'")
    val scopes16=(1 to 16).map(n => f"s$n%02d").toList
    def list(scopes: List[String]): String = scopes.map(scope => "\""+scope+"\"").mkString("[",",","]")
    val notCarriable=List.newBuilder[UUID]
    db.transaction { c =>
      // ---- users, beside the three declared ones (enabled, with a password hash): 13 rows, 2 of them enabled ----
      def user(id: String,login: String,enabled: Boolean=false,credential: String="x"): Unit = { Sql.exec(c,"INSERT INTO ch_users(id,login,enabled,credential) VALUES(?,?,?,?)",id,login,enabled,credential); () }
      user("","empty-id")                                          // id_empty
      user("x"*129,"long-id")                                      // id_over_128
      user("y"*127+astral,"astral-id")                             // id_over_128: 128 characters, 129 UTF-16 code units
      user("z"*128,"boundary-id")                                  // none: 128
      user("empty-login","")                                       // login_empty
      user("long-login","l"*129)                                   // outside_library_rule
      user("astral-login","m"*127+astral)                          // outside_library_rule: 129 UTF-16 code units
      user("boundary-login","n"*128)                               // none: 128
      user("tab-login","tab\tlogin")                               // outside_library_rule: U+0009
      user("c1-login","next\u0085line")                            // outside_library_rule: U+0085, a control character that is no ASCII
      user("del-login","del\u007Flogin")                           // outside_library_rule: U+007F
      user("plain-credential","plain-credential",enabled=true,credential="not a password hash")                           // credential_not_pbkdf2
      user("long-credential","long-credential",enabled=true,credential="pbkdf2-sha256$600000$"+"A"*250+"$"+"A"*44)        // credential_not_pbkdf2: over 256 characters
      // ---- sessions: 7 rows of 5 owners ----
      def session(owner: String,hash: String=digest(),expires: String="NULL"): Unit = { Sql.exec(c,s"INSERT INTO ch_sessions(hash,owner,expires) VALUES(?,?,$expires)",hash,owner); () }
      session("a")                                                 // carried
      session("a",expires=future)                                  // carried; with_an_end
      session("b",expires=past)                                    // with_an_end, past_their_end
      session("empty-login")                                       // of_disabled_owners
      session("c",hash="not-a-digest")                             // hash_not_sha256
      session("long-login",expires=past)                           // with_an_end, past_their_end and of_disabled_owners: not carried, once
      session("c",hash=digest().toUpperCase)                       // hash_not_sha256: upper case
      // ---- tokens: 12 that can be carried, 25 that cannot ----
      /** A token's `info` as the server writes it, each of the three values as its JSON text; an empty one is left out. */
      def info(id: UUID,name: String="\"planted\"",scopes: String="[\"Read\"]",created: String="\"2026-12-01T10:00:00Z\""): String =
        List(Some("\"id\":\""+id+"\""),Option.when(name.nonEmpty)("\"name\":"+name),Option.when(scopes.nonEmpty)("\"scopes\":"+scopes),Option.when(created.nonEmpty)("\"createdAt\":"+created),
          Some("\"revoked\":false")).flatten.mkString("{",",","}")
      def token(carried: Boolean,json: UUID => String=info(_),owner: String="a",hash: String=digest(),revoked: Boolean=false,configured: Boolean=false,jobs: Boolean=false): UUID = {
        val id=UUID.randomUUID()
        Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info,revoked,static_config,operate_jobs) VALUES(?,?,?,?::jsonb,?,?,?)",id,owner,hash,json(id),revoked,configured,jobs)
        if(!carried) notCarriable+=id
        id
      }
      token(true,info(_,scopes=list(List("Read","Raw")),created="\"2026-12-01T10:00:00.123456789Z\""))  // nine decimals
      token(true,info(_,scopes=list(List("Ingest"))),revoked=true)                                          // issued_revoked
      token(true,info(_,scopes=list(List("Ingest")),created="\"2026-12-01T10:00:00.123Z\""),owner="b",configured=true)   // configured
      token(true,jobs=true)                                                                                 // with_job_operations
      token(true,owner="empty-login")                                                                       // of_disabled_owners
      token(true,info(_,name="\"tab\\there\""))                                                             // name_control_char: carried as it is
      token(true,_ => info(UUID.randomUUID()))                                                              // info_id_differs
      token(true,info(_,scopes=list(List("Read","Custom"))))                                                // a scope that is no typed one
      token(true,info(_,scopes=list(scopes16)))                                                             // 16 scopes
      token(true,info(_,scopes=list(scopes16.take(15))),jobs=true)                                          // 15 scopes and the right
      token(true,owner="b",revoked=true,configured=true)                                                    // configured, whatever its row says of revocation
      token(true,info(_,name="\""+"n"*200+"\""))                                                            // a name of 200 characters: carried as it is
      token(false,info(_,name=""))                                                                          // .name: none
      token(false,info(_,name="null"))                                                                      // .name: null
      token(false,info(_,name="\"\""))                                                                      // .name: empty
      token(false,info(_,name="7"))                                                                         // .name: a number
      token(false,info(_,scopes=""))                                                                        // .scopes: none
      token(false,info(_,scopes="\"Read\""))                                                                // .scopes: no array
      token(false,info(_,scopes="[]"))                                                                      // .scopes: empty
      token(false,info(_,scopes=list(List("Read","Read"))))                                                 // .scopes: not distinct
      token(false,info(_,scopes="[\"Read\",1]"))                                                            // .scopes: an element that is no text
      token(false,info(_,scopes=list(List("Read",""))))                                                     // .scopes: an empty text
      token(false,info(_,scopes=list(scopes16:+"s17")))                                                     // .scopes: 17
      token(false,info(_,scopes=list(scopes16)),jobs=true)                                                  // .scopes: 16 and the right
      token(false,info(_,scopes=list(List("Read","OperateJobs"))),jobs=true)                                // .scopes: the right's scope twice once it is carried
      token(false,info(_,scopes="[\"Read\",\"ta\\tb\"]"))                                                   // .scopes: a control character
      token(false,info(_,scopes="[]"),jobs=true)                                                            // .scopes: empty, with the right
      token(false,info(_,created=""))                                                                       // .created_at: none
      token(false,info(_,created="\"yesterday\""))                                                          // .created_at: not the form
      token(false,info(_,created="\"2026-13-45T25:61:61Z\""))                                               // .created_at: the form, and no time
      token(false,info(_,created="\"2026-12-01T10:00:00+01:00\""))                                          // .created_at: an offset
      token(false,info(_,created="20261201"))                                                               // .created_at: a number
      token(false,info(_,created="\"2026-12-01T10:00:00.1234567890Z\""))                                    // .created_at: ten decimals
      token(false,hash="not-a-digest")                                                                      // .hash
      token(false,hash=digest().toUpperCase)                                                                // .hash: upper case
      token(false,_ => "{}",hash="also-not-a-digest")                                                       // .name, .scopes, .created_at, .hash; info_id_differs
      token(false,_ => "[]")                                                                                // .name, .scopes, .created_at; info_id_differs
      // ---- receipts: two that name a token (one of them a token that is gone), one that names none ----
      List(Some(UUID.randomUUID()),Some(UUID.randomUUID()),None).foreach {
        case Some(actor) => Sql.exec(c,"INSERT INTO ch_mutations(owner,request_id,digest,result,token) VALUES('a',?,'synthetic','{}'::jsonb,?)",UUID.randomUUID(),actor)
        case None => Sql.exec(c,"INSERT INTO ch_mutations(owner,request_id,digest,result) VALUES('a',?,'synthetic','{}'::jsonb)",UUID.randomUUID())
      }
      // ---- the shared tables: 1 user, 2 sessions, 3 tokens ----
      Sql.exec(c,"INSERT INTO ponygirls_account_users(id,identity,enabled) VALUES('a',?,true)",digest())
      (1 to 2).foreach(n => Sql.exec(c,"INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity) VALUES(?,'a',?,?)",s"session-$n",digest(),digest()))
      (1 to 3).foreach(n => Sql.exec(c,"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at) VALUES(?,'a',?,'synthetic',now())",s"token-$n",digest()))
      ()
    }
    val refused=notCarriable.result()
    assertEquals(refused.size,25)
    val expected=Map(
      "CSC.sessions.total"->"7","CSC.sessions.owners"->"5","CSC.sessions.with_an_end"->"3","CSC.sessions.not_carried"->"5",
      "CSC.sessions.past_their_end"->"2","CSC.sessions.of_disabled_owners"->"2","CSC.sessions.hash_not_sha256"->"2",
      "CSC.tokens.total"->"37","CSC.tokens.issued_active"->"34","CSC.tokens.issued_revoked"->"1","CSC.tokens.configured"->"2",
      "CSC.tokens.with_job_operations"->"5","CSC.tokens.of_disabled_owners"->"1",
      "CSC.tokens.not_carriable"->"25","CSC.tokens.not_carriable.name"->"6","CSC.tokens.not_carriable.scopes"->"13",
      "CSC.tokens.not_carriable.created_at"->"8","CSC.tokens.not_carriable.hash"->"3",
      "CSC.tokens.not_carriable.operate_jobs_text"->"1",                 // the row with the right's scope and the right
      "CSC.tokens.info_id_differs"->"3","CSC.tokens.name_control_char"->"1",
      // a: every token but the three of b and of the disabled owner, less its revoked one. Revoked: one of a, one of b.
      "CSC.tokens.most_active_of_one_owner"->"33","CSC.tokens.most_revoked_of_one_owner"->"1",
      // Read: 8 of the carried rows' lists, 18 of the others'. other: Custom, 16+15 of the carried; "", 17+16, OperateJobs, the one with a tab.
      "CSC.tokens.scope.Ingest"->"2","CSC.tokens.scope.Read"->"26","CSC.tokens.scope.Raw"->"1","CSC.tokens.scope.other"->"68",
      "CSC.receipts.naming_a_token"->"2",
      "CSC.users.total"->"16","CSC.users.enabled"->"5","CSC.users.id_empty"->"1","CSC.users.id_over_128"->"2","CSC.users.login_empty"->"1",
      "CSC.users.outside_library_rule"->"5","CSC.users.credential_not_pbkdf2"->"2",
      "CSC.shared.tables_present"->"3","CSC.shared.users"->"1","CSC.shared.sessions"->"2","CSC.shared.tokens"->"3")
    val ran=checked(config)
    assertEquals((ran.exit,ran.keys,ran.lines.last),(0,keys(sharedRows=true),"CSC.result|complete"),ran.err)
    assertEquals(numbers(ran),expected)
    // Counts only: no id of a token, and no login, owner, name, hash or stored text of a planted row.
    def rowTexts(printed: String): List[String] = List("empty-login","long-login","tab-login","plain-credential","planted","Custom","not-a-digest","yesterday","synthetic","session-1","token-1").filter(printed.contains)
    val printed=ran.lines.mkString("\n")
    assertEquals((uuid.r.findFirstIn(printed),"[0-9a-fA-F]{64}".r.findFirstIn(printed).map(_ => "a digest"),rowTexts(printed)),(None,None,Nil))
    assertEquals(ran.lines.filterNot(_.startsWith("CSC.database|")).map(_.dropWhile(_!='|').drop(1)).filterNot(value => value.matches("[0-9]+") || value=="complete"),Nil)
    // The same counts whatever the session's search path.
    assertEquals(checked(config,options="-c search_path=public").lines,ran.lines)
    // mode=list: the same lines, and between the counts and the result one line for each row that cannot be carried,
    // by its id (ch_tokens.id is a uuid: its canonical text), in the order of the ids, and nothing else of a row.
    val listed=checked(config,Some("list"))
    assertEquals(listed.exit,0,listed.err)
    assertEquals(listed.lines.filterNot(_.startsWith("CSC.list.")),ran.lines)
    assertEquals(listed.lines.dropWhile(!_.startsWith("CSC.list.")).takeWhile(_.startsWith("CSC.list.")).size,25,"the listed rows are one block")
    assertEquals(listed.lines.takeWhile(!_.startsWith("CSC.list.")).size,ran.lines.size-1,"the list follows every count and precedes the result")
    assertEquals(listed.listed,refused.map(_.toString).sorted)
    assert(listed.listed.forall(_.matches(uuid)),"each listed id is a UUID in its canonical text")
    val listedText=listed.lines.mkString("\n")
    assertEquals(("[0-9a-fA-F]{64}".r.findFirstIn(listedText).map(_ => "a digest"),rowTexts(listedText)),(None,Nil))
    assertEquals(numbers(listed)("CSC.tokens.not_carriable"),listed.listed.size.toString)
  }}

  // The header's and the operations text's "no row that the server wrote is one", held by the server's own writes: the
  // remedy for a counted row is its removal, so a change of what the server writes into a token's row must fail here
  // before the script names working tokens. Every kind the product writes: a sign-in's session; a token issued through
  // the mutation plane (Auth.mintToken), one of them revoked; one issued with the job-operation right through the
  // account plane (Auth.issueAccountToken); two configured ones written by a start (StaticTokens.reconcile), one with
  // the right. Since migration 034 a sign-in's session is no row of `ch_sessions` to carry: this release writes it into
  // the shared table, where the script counts it (`shared.sessions`) beside the line that says the sessions have moved.
  // Since migration 035 the server writes its tokens into the shared table too: what it wrote is put into the earlier
  // release's table as that release's server writes those tokens (`beforeTokens`), and counted there.
  test("the rows that the server writes can all be carried: an issued token, a revoked one, one issued with the job-operation right through the account plane and two configured ones are counted, none under tokens.not_carriable or a part of it, and mode=list names none; a sign-in's session is a row of the shared table") {
    OwnedDatabase.created("shared_credentials") { base =>
      def configured(name: String,scopes: List[Scope],jobs: Boolean): StaticTokenConfig = {
        val file=Files.createTempFile("chronicle-shared-credentials-",".secret")
        Files.setPosixFilePermissions(file,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")); Files.writeString(file,Wire.secret())
        StaticTokenConfig(UUID.randomUUID(),"b",name,scopes,file.toString,jobs)
      }
      val config=base.copy(staticTokens=List(configured("configured",List(Scope.Ingest),false),configured("configured operator",List(Scope.Read),true)))
      config.validate()
      service(config) { db =>
        db.initialize()
        val auth=new Auth(db,config)
        val session=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
        auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("issued",List(Scope.Read,Scope.Raw))))
        val revoked=auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("revoked",List(Scope.Ingest)))).asInstanceOf[Result.Token].result
        auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(revoked.token.id)))
        auth.issueAccountToken(session,"operator",Vector("Read","OperateJobs"),Vector(ponygirls.auth.AccountJson.actor("a")),true)
        beforeTokens(db)
        val ran=checked(config)
        val tokenCounts=counts.filterNot(_.startsWith("CSC.sessions."))
        assertEquals((ran.exit,ran.keys,ran.lines.last),(0,("CSC.database"::"CSC.sessions.moved"::tokenCounts)++shared:+"CSC.result","CSC.result|complete"),ran.err)
        // a: one session, in the shared table; issued (Read, Raw), revoked (Ingest), operator (Read, the right). b:
        // configured (Ingest), configured operator (Read, the right). The shared users are the fingerprints of the three
        // declared users. Every other count, tokens.not_carriable and its parts among them, is 0.
        assertEquals(numbers(ran),(tokenCounts++shared).map(_ -> "0").toMap++Map("CSC.sessions.moved"->"1","CSC.shared.users"->"3","CSC.shared.sessions"->"1",
          "CSC.tokens.total"->"5","CSC.tokens.issued_active"->"2","CSC.tokens.issued_revoked"->"1","CSC.tokens.configured"->"2","CSC.tokens.with_job_operations"->"2",
          "CSC.tokens.most_active_of_one_owner"->"2","CSC.tokens.most_revoked_of_one_owner"->"1",
          "CSC.tokens.scope.Ingest"->"2","CSC.tokens.scope.Read"->"3","CSC.tokens.scope.Raw"->"1",
          "CSC.users.total"->"3","CSC.users.enabled"->"3","CSC.shared.tables_present"->"3"))
        val listed=checked(config,Some("list"))
        assertEquals((listed.exit,listed.lines),(0,ran.lines),listed.err)
      }
    }
  }

  // Only a hand-written row holds the text: the server keeps the right in the column `operate_jobs`, its typed decode of
  // a token's scopes knows no such value, and a job operation asks the column. The shared tables keep the right as that
  // text among the scopes, so a copy of the stored list would give the row without the column a right it does not have.
  // Until the move's design says what its copy does with such a row, the check does not call it carriable.
  test("the text OperateJobs among a row's scopes: the row cannot be carried, with the right or without it, under a part of its own, and mode=list names it; the right beside typed scopes alone is carried") { earlier { (config,db) =>
    val (without,withRight,carried)=db.transaction { c => (plant(c,"[\"Read\",\"OperateJobs\"]"),plant(c,"[\"Read\",\"OperateJobs\"]",jobs=true),plant(c,jobs=true)) }
    val ran=checked(config,Some("list"))
    assertEquals(ran.exit,0,ran.err)
    assertEquals(ran.listed,List(without,withRight).map(_.toString).sorted)
    assert(!ran.listed.contains(carried.toString))
    // Three tokens of a, each with Read; two hold the text. With the right the carried list would hold it twice: that
    // row is under the scopes' part too; the one without the right is under the text's part alone.
    assertEquals(numbers(ran),(counts++shared).map(_ -> "0").toMap++Map("CSC.tokens.total"->"3","CSC.tokens.issued_active"->"3","CSC.tokens.with_job_operations"->"2",
      "CSC.tokens.not_carriable"->"2","CSC.tokens.not_carriable.scopes"->"1","CSC.tokens.not_carriable.operate_jobs_text"->"2",
      "CSC.tokens.most_active_of_one_owner"->"3","CSC.tokens.scope.Read"->"3","CSC.tokens.scope.other"->"2",
      "CSC.users.total"->"3","CSC.users.enabled"->"3","CSC.shared.tables_present"->"3"))
  }}

  test("a mode that is neither count nor list is refused, and nothing is counted: CSC.result|refused-unknown-mode, exit 3") { started { (config,_) =>
    List("ids","LIST","").foreach { mode =>
      val ran=checked(config,Some(mode))
      assertEquals((ran.exit,ran.lines),(3,List("CSC.result|refused-unknown-mode")),s"mode=$mode: ${ran.err}")
      assert(ran.err.contains("mode is count (the default) or list"),ran.err)
    }
  }}

  // After the release that moves the sessions and before the one that moves the tokens, against the state that
  // migration 034 itself leaves: the earlier release's table holds two live sessions and one past its end, this
  // release starts on it, and the script is run on what that start left (the view under the name, the carried
  // sessions in the shared table, the fingerprints of the declared users, the ledger row).
  test("sessions moved, tokens not: the view that the session move leaves under ch_sessions is no refusal; CSC.sessions.moved|1 stands for the seven session counts, and the tokens, receipts, users and shared tables are counted, and the rows that cannot be carried listed, as before the move") { earlier { (config,db) =>
    db.transaction { c =>
      List.fill(2)(Sql.exec(c,"INSERT INTO ch_sessions(hash,owner) VALUES(?,'a')",digest()))
      Sql.exec(c,"INSERT INTO ch_sessions(hash,owner,expires) VALUES(?,'b',clock_timestamp()-interval '1 hour')",digest()); ()
    }
    db.initialize()
    assertEquals(db.transaction(c => (Sql.one(c,"SELECT c.relkind::text FROM pg_class c WHERE c.oid=to_regclass('public.ch_sessions')")(_.getString(1)),
      Sql.one(c,"SELECT count(*) FROM ch_schema_migrations WHERE version=34")(_.getInt(1)))),(Some("v"),Some(1)),"the state is the one migration 034 leaves")
    // That start moved the tokens too (migration 035), and would have refused the rows below: the release in question
    // has them in its own table, which is put back under the name here, after the start, with its three tokens.
    beforeTokens(db)
    val (carried,refused)=db.transaction(c => (plant(c),List(plant(c,name="null"),plant(c,hash="not-a-digest"))))
    val ran=checked(config)
    val tokenCounts=counts.filterNot(_.startsWith("CSC.sessions."))
    assertEquals((ran.exit,ran.keys,ran.lines.last),(0,("CSC.database"::"CSC.sessions.moved"::tokenCounts)++shared:+"CSC.result","CSC.result|complete"),ran.err)
    // Three tokens of a, all issued and active, each with the scope Read; two cannot be carried (a null name, a hash that
    // is no digest). The two live sessions are the shared table's rows; the one past its end was not carried. The
    // shared users are the fingerprints of the three declared users, which the start's installation wrote.
    assertEquals(numbers(ran),(tokenCounts++shared).map(_ -> "0").toMap++Map("CSC.sessions.moved"->"1",
      "CSC.tokens.total"->"3","CSC.tokens.issued_active"->"3","CSC.tokens.not_carriable"->"2","CSC.tokens.not_carriable.name"->"1","CSC.tokens.not_carriable.hash"->"1",
      "CSC.tokens.most_active_of_one_owner"->"3","CSC.tokens.scope.Read"->"3","CSC.users.total"->"3","CSC.users.enabled"->"3",
      "CSC.shared.tables_present"->"3","CSC.shared.users"->"3","CSC.shared.sessions"->"2"))
    assertEquals(uuid.r.findFirstIn(ran.lines.mkString("\n")),None)
    val listed=checked(config,Some("list"))
    assertEquals((listed.exit,listed.lines.filterNot(_.startsWith("CSC.list.")),listed.listed),(0,ran.lines,refused.map(_.toString).sorted),listed.err)
    assert(!listed.listed.contains(carried.toString))
  }}

  test("a database in which the tables do not resolve is refused, and nothing is counted: without the service's tables, with a view under the sessions' name that is not the one their move leaves, with a token id that is no uuid column; CSC.result|refused-missing-objects, exit 3") {
    PostgresAdapter.required()
    def refusal(config: Config,missing: String): Unit = List(None,Some("list")).foreach { mode =>
      val ran=checked(config,mode)
      assertEquals((ran.exit,ran.lines),(3,List(s"CSC.missing|$missing","CSC.result|refused-missing-objects")),ran.err)
      assert(ran.err.contains("expected tables or columns do not resolve"),ran.err)
    }
    val base=Fixtures.config()
    refusal(base.copy(jdbcUrl=base.jdbcUrl.take(base.jdbcUrl.lastIndexOf('/')+1)+"postgres"),"public.ch_mutations,public.ch_sessions,public.ch_tokens,public.ch_users")
    between { (config,db) =>
      // Neither the sessions' table nor the view that their move leaves under its name (the case above), but another
      // view; and a token's id is a uuid column, so an id that is no UUID cannot be listed: a table of another layout is
      // refused.
      db.transaction { c =>
        Sql.exec(c,"DROP VIEW ch_sessions")
        Sql.exec(c,"CREATE VIEW ch_sessions AS SELECT 'moved'::text AS other")
        Sql.exec(c,"ALTER TABLE ch_tokens ALTER COLUMN id TYPE text"); ()
      }
      refusal(config,"public.ch_sessions,public.ch_tokens.id")
    }
  }

  // The sessions have moved (the view is the one migration 034 left, by this release's start) and the tokens do not
  // resolve: the run is refused for the tokens alone, in both modes, and counts nothing. A script that skipped the
  // whole resolution once the sessions have moved would count here. The view under the tokens' name is the one that
  // migration 035 itself leaves, by this release's start: after both moves the script has nothing left to count.
  test("sessions moved and the tokens do not resolve: a token id of another type, and the view that their move leaves under the tokens' name, are refused with the tokens named alone; CSC.result|refused-missing-objects, exit 3, in both modes") {
    def refusal(config: Config,missing: String): Unit = List(None,Some("list")).foreach { mode =>
      val ran=checked(config,mode)
      assertEquals((ran.exit,ran.lines),(3,List(s"CSC.missing|$missing","CSC.result|refused-missing-objects")),s"mode=$mode: ${ran.err}")
      assert(ran.err.contains("expected tables or columns do not resolve"),ran.err)
    }
    def moved(db: Database): Unit = assertEquals(db.transaction(c => Sql.one(c,"SELECT a.attname::text FROM pg_class c JOIN pg_attribute a ON a.attrelid=c.oid AND a.attnum>0 WHERE c.oid=to_regclass('public.ch_sessions') AND c.relkind='v'")(_.getString(1))),Some("moved"))
    between { (config,db) =>
      moved(db)
      assertEquals(checked(config).lines.last,"CSC.result|complete","before the tokens are changed the run completes")
      db.transaction { c => Sql.exec(c,"ALTER TABLE ch_tokens ALTER COLUMN id TYPE text"); () }
      refusal(config,"public.ch_tokens.id")
    }
    started { (config,db) =>
      moved(db)
      assertEquals(db.transaction(c => (Sql.one(c,"SELECT c.relkind::text FROM pg_class c WHERE c.oid=to_regclass('public.ch_tokens')")(_.getString(1)),Sql.one(c,"SELECT moved FROM ch_tokens")(_.getString(1)),
        Sql.one(c,"SELECT count(*) FROM ch_schema_migrations WHERE version=35")(_.getInt(1)))),
        (Some("v"),Some("moved to ponygirls_account_tokens by migration 035; before an older release starts, run chronicle/scripts/down-035-shared-tokens.sql"),Some(1)),"the state is the one migration 035 leaves")
      refusal(config,"public.ch_tokens")
    }
  }
}

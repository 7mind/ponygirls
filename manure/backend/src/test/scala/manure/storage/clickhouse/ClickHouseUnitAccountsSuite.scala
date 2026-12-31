package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.time.{Clock,Instant,ZoneOffset}
import java.util.concurrent.atomic.AtomicBoolean
import manure.*
import manure.storage.RootLeaseKind
import ponygirls.auth.{AccountOutcome,FastPasswordHasher,NewCredentials,PasswordDerivations,PasswordHasher,Secrets,Totp}
import ponygirls.clickhouse.{ClickHouseEngine,Columns,Engines,RecordingWire,Row}

/** The accounts of a unit of work of Manure's storage on ClickHouse ([[ClickHouseUnits]]: `WritingUnit.accounts`,
  * `ReadingUnit.accounts`), and the creator check ([[CreatorCheck]]): Manure's account port over the account
  * library's rows of the unit's view, the fence before the accounts of a unit that may write, and the creators of
  * the artifacts as the imperative accounts' identity history. The account rules themselves are the library's and
  * are held by its contract on its ClickHouse storage; the contract of Manure's accounts joins the leg with the rest
  * of `Metadata`. Each case has a database and a payload root of its own, a storage that a start through its start-up
  * port has bound, and a clock that stands still. None is decided by time.
  */
final class ClickHouseUnitAccountsSuite extends munit.FunSuite:
  import ManureKinds.Listed
  private val changed = StoreRefusal(StoreRefusal.Reason.RootBindingChanged)
  private val now = Instant.parse("2030-01-02T03:04:05Z")
  private val clock = Clock.fixed(now,ZoneOffset.UTC)
  private val volume = RootVolumeWitness(RootVolume("storage.example.test","computedisk-original"),"pod","claim","volume",Path.of("/data"))
  private def plan(database: RootMigrationDatabase,legacy: PhysicalRootBinding): RootMigrationPlan =
    RootMigrationPlan(database,Path.of("/payload"),None,legacy,legacy,volume,None,None,Vector.tabulate(RootMarker.Bytes)(_.toByte),"evidence of the suite")
  private def failed[A](call: IO[A]): IO[Throwable] = call.attempt.map(_.fold(identity,_ => fail("the call succeeded")))

  /** A process that serves on a store of its own, started: the deployment with its tokens, the engine's statements as
    * they were sent, and the storage. */
  private final case class Serving(deployment: Deployment,files: RootDirectories,store: ClickHouseDeployment,wire: RecordingWire,storage: ClickHouseStorage):
    def config: Config = deployment.config
    def units: ClickHouseUnits = storage.units
  private val serving: Resource[IO,Serving] = for
    owned <- ClickHouseLeg.owned
    files <- RootDirectories.resource(owned._1.config,true,RootLeaseKind.Shared)
    wire = new RecordingWire(owned._2.database.wire())
    engine <- Engines.over(owned._2.database,Engines.Units,wire)
    storage = new ClickHouseStorage(engine,files.lease,owned._1.config,clock)
    _ <- Resource.eval(storage.binding.migrate() *> storage.binding.initialize(_.adopt(RootBinding.physical(files.payload))))
  yield Serving(owned._1,files,owned._2,wire,storage)
  /** What `unit` answers, and how many statements the engine sent for it. */
  private def sent[A](s: Serving)(unit: IO[A]): IO[(A,Int)] = IO(s.wire.requests.size).flatMap(before => unit.map(answer => (answer,s.wire.requests.size - before)))
  /** Another engine begins a root-identity migration on the store: the receipt, `pending`. */
  private def begin(s: Serving): IO[Unit] = ClickHouseLeg.engine(s.store.database).use { engine =>
    new ClickHouseRootMigration(engine,s.store.database.endpoint).exclusive(unit => unit.begin(plan(unit.view.database,RootBinding.physical(s.files.payload))))
  }
  /** The kinds of the rows of each unit that committed, oldest first. */
  private def blocks(s: Serving): Vector[Vector[String]] =
    s.store.database.rows("SELECT seq, kind FROM control WHERE kind != 'commit' ORDER BY seq, kind").groupBy(_.whole("seq")).toVector.sortBy(_._1).map(_._2.map(_.text("kind")).distinct)
  /** The bring-up of the accounts and the installation of the declared directory, as `Accounts.initialize` makes them. */
  private def install(s: Serving,auth: Auth): IO[Unit] = s.units.transaction { unit => unit.accounts.initialize(); auth.install(unit.accounts) }
  /** The owner of the fixture's configuration, whose id holds U+0000 and a letter outside ASCII. */
  private val Owner = "owner\u0000馬"

  /** The row of an artifact in `manure.listed` as the design's 3.2 has it: `a1` is name, visibility, state, kind,
    * creator, hostname or empty, project path or empty, reserved bytes, then the tags. */
  private def listed(id: String,creator: String,name: String,hostname: String,tags: Vector[String]): Row =
    Row(Listed,id,"",Columns("2030-01-01T00:00:00Z","",0L,0L,0L,Vector(name,"internal","complete","directory",creator,hostname,"","0") ++ tags,Vector.empty))
  private def listed(id: String,creator: String): Row = listed(id,creator,"a name","",Vector.empty)

  test("the accounts of a unit are Manure's account port over the account rows of the unit's view: before the declared directory is installed a unit that only reads refuses to judge a credential and writes nothing; the bring-up and the installation are one unit that may write, as Accounts.initialize makes them, and find the layout recorded; then a unit that only reads judges the owner's token, a declared sign-in is decided by the unit that holds its derivation, and a token issued to that session is stamped by the storage's clock and judged by a later unit") {
    serving.use { s =>
      val auth = new Auth(s.config.users)
      val derivations = new PasswordDerivations(PasswordHasher.Pbkdf2)
      for
        early <- failed(s.units.read(unit => auth.bearer(unit.accounts,s.deployment.ownerToken)))
        log <- IO.blocking(blocks(s))
        _ <- install(s,auth)
        installed <- IO.blocking(blocks(s).drop(log.size))
        owner <- s.units.read(unit => auth.bearer(unit.accounts,s.deployment.ownerToken))
        stranger <- s.units.read(unit => auth.bearer(unit.accounts,SecretCodec.token()))
        // As `Accounts.login`: the unit that holds no derivation names the hash and ends; the next one decides.
        login <- derivations.deriving { derived => s.units.transaction { unit =>
          val users = if derived.isEmpty then auth.named(unit.accounts) else auth.current(unit.accounts)
          unit.accounts.loginReplacing(users,"owner","fixture-password",derived,None)
        }}
        browser <- s.units.read(unit => auth.browser(unit.accounts,login.session.secret))
        issued <- s.units.transaction(unit => unit.accounts.issue(auth.current(unit.accounts),login.session.credential,"a token of the case"))
        bearer <- s.units.read(unit => (auth.bearer(unit.accounts,issued.secret),unit.accounts.tokens(Owner).map(token => (token.name,token.createdAt))))
      yield
        assert(early.isInstanceOf[DirectoryChanged],early)
        assertEquals(installed.size,1,"the bring-up and the installation are one unit")
        assert(installed.head.nonEmpty && installed.head.forall(kind => kind.startsWith("account.") && kind != "account.layout"),installed)
        assertEquals((owner.map(identity => (identity.userId,identity.userType,identity.tokenId)),stranger),(Option((Owner,"human","primary")),None))
        assertEquals(browser.map(identity => (identity.userId,identity.tokenId)),Option((Owner,login.session.credential.tokenId)))
        assertEquals(bearer._1.map(identity => (identity.userId,identity.tokenId)),Option((Owner,issued.token.id)))
        assertEquals(bearer._2,Vector(("a token of the case",Option(now.toString))),"the token is not stamped by the storage's clock")
    }.unsafeRunSync()
  }

  test("to ask a unit that may write for its accounts is a use of the unit: the fence's two rows are read first, by a statement of their own; once a root-identity migration began such a unit is handed no accounts and fails root-binding-changed, its work goes no further and nothing is written; a unit that only reads still judges a credential") {
    serving.use { s =>
      val auth = new Auth(s.config.users)
      val went = new AtomicBoolean(false)
      for
        _ <- install(s,auth)
        handed <- sent(s)(s.units.transaction { unit => unit.accounts; "the unit was handed its accounts" })
        _ <- begin(s)
        // The first unit after another engine's commit reads what that engine added to the chain.
        _ <- failed(s.units.transaction(_.rows.get(Listed,"none")))
        log <- IO.blocking(blocks(s))
        refused <- sent(s)(failed(s.units.transaction { unit => unit.accounts.reconcile(auth.accountUsers); went.set(true) }))
        reading <- s.units.read(unit => auth.bearer(unit.accounts,s.deployment.ownerToken))
        after <- IO.blocking(blocks(s))
      yield
        assertEquals(handed,("the unit was handed its accounts",2),"the opening read and the fence's two rows")
        assertEquals((refused,went.get),((changed: Throwable,2),false),"the opening read and the fence's two rows, and no statement of the accounts")
        assertEquals((reading.map(_.userId),after),(Option(Owner),log))
    }.unsafeRunSync()
  }

  test("the creator check is one statement over manure.listed at the unit's state: it finds a name that a row records as its creator, byte for byte, U+0000 included; no name that a row holds elsewhere, no part of a creator's name, no creator of a row that was removed or written again under another, and no empty name in a row without a creator; in a unit that may write it sees the unit's own rows; and a name that UTF-8 cannot encode fails by the encoding before anything is sent") {
    serving.use { s =>
      def asked(names: Vector[String]): IO[Vector[(String,Boolean)]] = s.units.read(unit => names.map(name => name -> CreatorCheck.created(unit.rows,name)))
      for
        _ <- s.store.own.write { view =>
          view.put(listed("01","alice","bob","carol",Vector("dave")))
          view.put(listed("02",Owner))
          view.put(listed("03","erin"))
          view.put(listed("04","grace"))
          // A row of the kind that is not an artifact's: no creator, nor any element at its place.
          view.put(Row(Listed,"05","",Columns.empty.copy(a1 = Vector("heidi"))))
        }
        _ <- s.store.own.write { view => view.put(listed("03","frank")); view.delete(Listed,"04") }
        found <- asked(Vector("alice",Owner,"frank"))
        absent <- asked(Vector("alic","alice ","Alice","bob","carol","dave","internal","owner","owner\u0000","erin","grace","heidi",""))
        one <- sent(s)(s.units.read(unit => CreatorCheck.created(unit.rows,"alice")))
        writing <- s.units.transaction { unit =>
          val before = CreatorCheck.created(unit.rows,"ivan")
          unit.rows.put(listed("06","ivan"))
          unit.rows.delete(Listed,"01")
          (before,CreatorCheck.created(unit.rows,"ivan"),CreatorCheck.created(unit.rows,"alice"))
        }
        unencodable <- sent(s)(failed(s.units.read(unit => CreatorCheck.created(unit.rows,"\ud800"))))
      yield
        assertEquals(found.filterNot(_._2),Vector.empty,"a creator was not found")
        assertEquals(absent.filter(_._2),Vector.empty,"a name that created nothing was found")
        assertEquals(one,(true,3),"the opening read, the statement, and the floor's statement that the engine sends after a statement of an adapter's own")
        assertEquals(writing,(false,true,false))
        assert(unencodable._1.isInstanceOf[java.nio.charset.CharacterCodingException],unencodable._1)
        assertEquals(unencodable._2,1,"the opening read alone")
    }.unsafeRunSync()
  }

  /** The row of an edit as the storage writes it. Its change holds `held`, and the word of the author's member. */
  private def edit(artifact: String,revision: Long,author: Option[String],held: String): Row =
    import MetadataRows.given
    MetadataRows.encode(ManureKinds.Edit,MetadataRows.editKey(artifact,revision),
      Edit(artifact,revision,1d,author,ValueChange(Vector(ValueEntry("author","\"" + held + "\"")),Vector(held))))

  test("the author check is one statement over manure.edit at the unit's state: it finds a name that an edit records as its author, byte for byte, U+0000 included; no name that an edit holds elsewhere, no part of an author's name, no author of an edit that was removed, and no empty name in an edit without an author; it sees what the unit itself wrote; a name that UTF-8 cannot encode is refused before a statement is sent") {
    serving.use { s =>
      def asked(names: Vector[String]): IO[Vector[(String,Boolean)]] = s.units.read(unit => names.map(name => name -> AuthorCheck.wrote(unit.rows,name)))
      for
        _ <- s.store.own.write { view =>
          view.put(edit("01",1L,Some("alice"),"bob"))
          view.put(edit("01",2L,Some(Owner),"carol"))
          view.put(edit("02",1L,None,"dave"))
          view.put(edit("02",2L,Some("grace"),"erin"))
        }
        _ <- s.store.own.write(_.delete(ManureKinds.Edit,MetadataRows.editKey("02",2L)))
        found <- asked(Vector("alice",Owner))
        absent <- asked(Vector("alic","alice ","Alice","bob","carol","dave","erin","grace","owner","owner\u0000","author","null","01",""))
        one <- sent(s)(s.units.read(unit => AuthorCheck.wrote(unit.rows,"alice")))
        writing <- s.units.transaction { unit =>
          val before = AuthorCheck.wrote(unit.rows,"ivan")
          unit.rows.put(edit("03",1L,Some("ivan"),"judy"))
          unit.rows.delete(ManureKinds.Edit,MetadataRows.editKey("01",1L))
          (before,AuthorCheck.wrote(unit.rows,"ivan"),AuthorCheck.wrote(unit.rows,"alice"))
        }
        unencodable <- sent(s)(failed(s.units.read(unit => AuthorCheck.wrote(unit.rows,"\ud800"))))
      yield
        assertEquals(found.filterNot(_._2),Vector.empty,"an author was not found")
        assertEquals(absent.filter(_._2),Vector.empty,"a name that wrote no edit was found")
        assertEquals(one,(true,3),"the opening read, the statement, and the floor's statement that the engine sends after a statement of an adapter's own")
        assertEquals(writing,(false,true,false))
        assert(unencodable._1.isInstanceOf[java.nio.charset.CharacterCodingException],unencodable._1)
        assertEquals(unencodable._2,1,"the opening read alone")
    }.unsafeRunSync()
  }

  test("the imperative accounts of a unit count the creators of the artifacts into their identity history: a signup under a name that a row of manure.listed records as its creator is refused as a name that is not available, in the unit that reads the row, and a signup under another name is taken") {
    serving.use { s =>
      val key = Files.writeString(s.config.dataDir.resolveSibling("accounts.key"),Secrets.generate())
      val auth = new Auth(s.config.users,Some(AccountsConfig(true,Some(key),AccountSignupConfig(true,false,100),AccountsConfig.defaultEnrollment,"Manure (fixture)",Vector.empty)))
      val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
      val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(now))
      def signup(name: String): IO[String] = new PasswordDerivations(FastPasswordHasher).deriving { derived => s.units.transaction { unit =>
        unit.accounts.imperative(auth.imperative,auth.declared,derived,clock).signup(name,s"$name@example.test",NewCredentials("synthetic account password",secret,code,false),None) match
          case AccountOutcome.Rejected(reason,_) => "rejected: " + reason.code
          case AccountOutcome.Completed(_) => "taken"
      }}
      for
        _ <- install(s,auth)
        _ <- s.store.own.write(_.put(listed("01","carol")))
        outcomes <- Vector("carol","dave").traverse(signup)
      yield assertEquals(outcomes,Vector("rejected: username-unavailable","taken"))
    }.unsafeRunSync()
  }

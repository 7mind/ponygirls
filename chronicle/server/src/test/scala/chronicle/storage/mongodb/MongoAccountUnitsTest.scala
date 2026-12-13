package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import ponygirls.auth.AccountFailure

final class MongoAccountUnitsTest extends munit.FunSuite {
  test("run authorization judges the installed browser session and its projection in one archive snapshot") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    storage.start(declaration, _ => ())
    val directory = DeclaredUsers.directoryOf(declaration.users)
    val session = Auth.derivations.blocking { derived =>
      storage.accounts.write(_.accounts.loginReplacing(directory.users, "a", "synthetic", derived, None)).session
    }
    val credentials = new Credentials(storage.accounts, config, storage.accountClock)
    val identity = credentials.browser(session.secret)
    val captured = storage.capture(identity).unsafeRunSync()
    assertEquals(storage.verify(captured).unsafeRunSync(), identity)
    credentials.logout(identity)
    assertEquals(storage.security(), captured.revision + 1L)
    assertEquals(intercept[DomainError](storage.verify(captured).unsafeRunSync()).code, "unauthorized")
  }}

  test("projection activation that collides with a login aborts the transaction and its already-borrowed account view") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val before = storage.security()
    val failure = intercept[StorageFailure] {
      storage.accounts.write { unit =>
        val password = unit.taken("b").getOrElse(fail("projection missing"))
        assert(unit.updated("b", password, false))
        val borrowed = unit.accounts
        assertEquals(intercept[AccountFailure](unit.activated("new-owner", "a", password)).code, "username-unavailable")
        assert(scala.util.Try(borrowed.tokens("a")).isFailure)
      }
    }
    assertEquals(failure.failureClass, StorageFailureClass.Fault)
    assert(storage.accounts.read(_.enabled("b")))
    assertEquals(storage.security(), before)
  }}

  test("sharing is not transitive and indexed visibility follows the source owner, not the reader") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val source = storage.ingest("b", Fixtures.snapshot()).sessionId
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("b"), 300).getOrElse(fail("no owner job"))
    assert(storage.publish(claim, Nil))
    val published = storage.session("b", source).view
    assert(published.generationId.nonEmpty)
    def share(group: String, users: List[String]): Unit = storage.writing { view =>
      users.foreach { user =>
        import ponygirls.mongodb.Doc
        view.admit(1, Sharing.members.entries)
        Sharing.members.in(view).insert(Doc("_id" -> Doc.text(s"$group/$user"), "group" -> Doc.text(group), "user" -> Doc.text(user)))
      }
    }
    def choose(owner: String, choice: ponygirls.auth.IndexingChoice): Unit = storage.accounts.write { unit =>
      unit.accounts.indexing(ponygirls.auth.IndexingService.Chronicle, config.indexingPolicy).setChoice(owner, choice)
      ()
    }
    share("first", List("a", "b"))
    share("another", List("a", "c"))
    def hidden(reader: String): Unit = assertEquals(intercept[DomainError](storage.session(reader, source)).code, "not-found")
    hidden("c")
    choose("a", ponygirls.auth.IndexingChoice.Disable)
    assertEquals(storage.session("a", source).view, published)
    choose("b", ponygirls.auth.IndexingChoice.Disable)
    assertEquals(storage.session("a", source).view.generationId, None)
    storage.writing(Users.enable(_, "b", false))
    hidden("a")
  }}

  test("changing an owner's effective indexing advances both archive epochs, atomically with the preference") { MongoFixture { fixture =>
    import ponygirls.auth.{IndexingChoice, IndexingService}
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val before = (storage.security(), storage.indexing())
    def epochs = (storage.security(), storage.indexing())
    def change(choice: IndexingChoice): Unit = storage.accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice("a", choice)
      ()
    }
    change(IndexingChoice.Disable)
    val disabled = (before._1 + 1L, before._2 + 1L)
    assertEquals(epochs, disabled)
    change(IndexingChoice.Disable)
    assertEquals(epochs, disabled)
    final class Abandoned extends RuntimeException
    intercept[Abandoned] {
      storage.accounts.write { unit =>
        unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setOverride("a", IndexingChoice.Enable)
        throw new Abandoned
      }
    }
    assertEquals(epochs, disabled)
    assertEquals(storage.reading(storage.ownerIndexing(_, "a", None)), Indexing(false, 1L))

    val limits = ponygirls.mongodb.ServerSuite.Limits.copy(unitDocuments = 2)
    val bounded = fixture.storage(fixture.db.store(limits), config, Limits.production.copy(unit = UnitBounds(2, Limits.production.unit.indexEntries)), UnitSeam.none)
    val refused = intercept[ponygirls.storage.StorageFailure] {
      bounded.accounts.write { unit =>
        val problem = intercept[ponygirls.storage.StorageFailure] {
          unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice("a", IndexingChoice.Enable)
        }
        assertEquals(problem.failureClass, ponygirls.storage.StorageFailureClass.UnitTooLarge)
      }
    }
    assertEquals(refused.failureClass, ponygirls.storage.StorageFailureClass.UnitTooLarge)
    assertEquals(epochs, disabled)
    assertEquals(storage.reading(storage.ownerIndexing(_, "a", None)), Indexing(false, 1L))
  }}

  private def signedIn(storage: MongoStorage, directory: ponygirls.auth.DeclaredDirectory): ponygirls.auth.AccountSession =
    Auth.derivations.blocking { derived => storage.accounts.write(_.accounts.loginReplacing(directory.users, "a", "synthetic", derived, None)).session }

  List("projection change", "session removal").foreach { operation =>
    test(s"a caught security epoch admission failure cannot commit a $operation") { MongoFixture { fixture =>
      val config = Fixtures.config()
      val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
      val storage = fixture.storage(config)
      storage.start(declaration, _ => ())
      val directory = DeclaredUsers.directoryOf(declaration.users)
      val session = signedIn(storage, directory)
      val credentials = new Credentials(storage.accounts, config, storage.accountClock)
      val identity = credentials.browser(session.secret)
      val stamp = storage.capture(identity).unsafeRunSync()
      val bound = UnitBounds(1, Limits.production.unit.indexEntries)
      val bounded = fixture.storage(fixture.db.store(ponygirls.mongodb.ServerSuite.Limits.copy(unitDocuments = bound.documents)), config,
        Limits.production.copy(unit = bound), UnitSeam.none)
      def mustRollBack(work: AccountUnit => Unit): Unit = {
        var caught = false
        val result = scala.util.Try(bounded.accounts.write { unit =>
          try work(unit) catch { case error if StorageFailure.classOf(error).contains(StorageFailureClass.UnitTooLarge) => caught = true }
        })
        assert(caught)
        assertEquals(storage.verify(stamp).unsafeRunSync(), identity)
        assertEquals(credentials.browser(session.secret), identity)
        assert(storage.accounts.read(_.enabled("b")))
        assertEquals(result.failed.toOption.flatMap(StorageFailure.classOf), Some(StorageFailureClass.UnitTooLarge))
      }
      if (operation == "projection change") mustRollBack(unit => { unit.updated("b", unit.credential("b").get, false); () })
      else mustRollBack(unit => unit.accounts.endSession(directory.users, session.credential))
    }}
  }

  test("a read-only credential pin conflicts if another store commits a sign-out before the pin's unit returns") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    val (first, second) = (fixture.storage(config), fixture.storage(config))
    first.start(declaration, _ => ())
    val directory = DeclaredUsers.directoryOf(declaration.users)
    val session = signedIn(first, directory)
    val denied = scala.util.Try(first.accounts.write { unit =>
      assert(unit.accounts.pin(directory.users, session.credential))
      second.accounts.write(_.accounts.endSession(directory.users, session.credential))
    })
    assertEquals(denied.failed.toOption.flatMap(StorageFailure.classOf), Some(StorageFailureClass.ConflictWithWriter))
    assertEquals(first.accounts.read(_.accounts.browser(directory.users, session.secret)), None)
  }}

  test("account units enforce Chronicle's document bound in addition to the runtime's bound") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    val storage = fixture.storage(config)
    storage.start(declaration, _ => ())
    val credential = storage.accounts.read(_.credential("a")).get
    val bounded = fixture.storage(fixture.store(), config, Limits.production.copy(unit = UnitBounds(1, Limits.production.unit.indexEntries)), UnitSeam.none)
    val refused = intercept[StorageFailure](bounded.accounts.write(_.activated("ivy", "ivy", credential)))
    assertEquals(refused.failureClass, StorageFailureClass.UnitTooLarge)
    assert(!storage.accounts.read(_.enabled("ivy")))
    val cumulative = fixture.storage(fixture.store(), config, Limits.production.copy(unit = UnitBounds(3, Limits.production.unit.indexEntries)), UnitSeam.none)
    val tooLarge = intercept[StorageFailure] {
      cumulative.accounts.write { unit =>
        unit.activated("ivy", "ivy", credential)
        unit.activated("sue", "sue", credential)
      }
    }
    assertEquals(tooLarge.failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(storage.accounts.read(unit => (unit.enabled("ivy"), unit.enabled("sue"))), (false, false))
  }}

  test("start reports an imperative login collision as configuration, before checking projection logins") { MongoFixture { fixture =>
    import ponygirls.auth.*
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    val base = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    storage.start(base, _ => ())
    val directory = DeclaredUsers.directoryOf(base.users)
    val key = java.nio.file.Files.createTempFile("mongo-chronicle-test-key-", ".txt")
    try {
      java.nio.file.Files.writeString(key, Secrets.generate())
      val settings = ImperativeSettings("chronicle", true, false, true, 100, java.time.Duration.ofHours(24), "Chronicle", Set.empty, TotpVault.load(key, "chronicle"))
      val clock = java.time.Clock.fixed(storage.accountClock.instant(), java.time.ZoneOffset.UTC)
      val totp = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
      val credentials = NewCredentials("synthetic-ivy-password", totp, Totp.code(Totp.decodeSecret(totp).get, Totp.stepAt(clock.instant())), false)
      Auth.derivations.blocking { derived => storage.accounts.write { unit =>
        val rows = unit.accounts
        val sessions = rows.sessions(() => rows.directory(Some(settings), directory))
        val core = rows.imperativeOver(Some(settings), directory, sessions, sessions, derived, clock)
        val signed = core.signup("ivy", "ivy@example.test", credentials, None)
        signed match {
          case AccountOutcome.Completed(SignupResult.Active(signedIn)) => unit.activated("ivy", "ivy", signedIn.user.passwordHash.get)
          case _ => fail("imperative signup failed")
        }
        signed
      }}
      assertEquals(storage.activeImperativeAccounts(), 1)
      val collision = new ArchiveDeclaration {
        def profiles: IndexProfileCatalog = base.profiles
        def accountsEnabled: Boolean = true
        def tokens: List[ConfiguredToken] = base.tokens
        def users: List[DeclaredUser] = base.users :+ base.users.head.copy(id = "other", login = "ivy")
      }
      val refusal = intercept[DomainError](storage.start(collision, _ => ()))
      assertEquals((refusal.code, refusal.detail), ("config", PostgresLifecycle.installationRefused))
      assertEquals(storage.accounts.read(_.login("ivy")), Some("ivy"))
    } finally java.nio.file.Files.delete(key)
  }}
}

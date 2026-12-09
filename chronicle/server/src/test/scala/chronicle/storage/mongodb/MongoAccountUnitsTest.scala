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
}

package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{AccountFailure, IndexingChoice, IndexingService}
import ponygirls.clickhouse.{Columns, Row, UnitLimits}

final class ClickHouseAccountUnitsTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
  private def start(storage: ClickHouseStorage): Unit = storage.start(declaration, _ => ())
  private def directory = DeclaredUsers.directoryOf(declaration.users).users
  private def signedIn(storage: ClickHouseStorage) = Auth.derivations.blocking { derived =>
    storage.accounts.write(_.accounts.loginReplacing(directory, "a", "synthetic", derived, None)).session
  }

  test("run authority uses the installed session and archive security epoch, and refuses the session after sign-out") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(fixture.engine(), config)
    start(storage)
    val credentials = new Credentials(storage.accounts, config, Clock.systemUTC())
    val identity = credentials.browser(signedIn(storage).secret)
    val auth = new ClickHouseRunAuthorization(storage, credentials.current)
    val stamp = auth.capture(identity).unsafeRunSync()
    assertEquals(auth.verify(stamp).unsafeRunSync(), identity)
    credentials.logout(identity)
    assertEquals(storage.security(), stamp.revision + 1L)
    assertEquals(intercept[DomainError](auth.verify(stamp).unsafeRunSync()).code, "unauthorized")
  }}

  test("run authority fails closed for expiring sessions until there is a checked clock inside the read") { ClickHouseFixture { fixture =>
    import io.circe.Json
    import java.time.{Duration, Instant}
    import ponygirls.auth.Secrets
    import ponygirls.auth.clickhouse.AccountKinds
    val storage = fixture.storage(fixture.engine(), config)
    start(storage)
    val session = signedIn(storage)
    val digest = session.credential.digest
    def expires(at: Instant): Unit = storage.writing { view =>
      val body = view.get(AccountKinds.Session, digest).get
      val owner = view.get(AccountKinds.SessionOwner, s"${Secrets.digest("a")}/$digest").get
      val updated = Wire.parse(body.body).mapObject(_.add("expires", Json.fromString(at.toString))).noSpaces
      view.put(body.copy(body = updated))
      view.put(owner.copy(body = updated))
    }
    val credentials = new Credentials(storage.accounts, config, Clock.systemUTC())
    val auth = new ClickHouseRunAuthorization(storage, credentials.current)
    val identity = credentials.browser(session.secret)
    val stamp = auth.capture(identity).unsafeRunSync()
    expires(Instant.ofEpochMilli(storage.reading(_.stamp)).plus(Duration.ofDays(1)))
    assertEquals(intercept[DomainError](auth.capture(identity).unsafeRunSync()).code, "unavailable")
    assertEquals(intercept[DomainError](auth.verify(stamp).unsafeRunSync()).code, "unavailable")
    expires(Instant.EPOCH)
    assertEquals(storage.security(), stamp.revision)
    assertEquals(intercept[DomainError](auth.verify(stamp).unsafeRunSync()).code, "unavailable")
  }}

  test("an activation refused on a retained login rolls back earlier effects and poisons a borrowed account view") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(fixture.engine(), config)
    start(storage)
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

  test("a caught failure of a required security epoch write leaves the projection and session unchanged") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(fixture.engine(), config)
    start(storage)
    val session = signedIn(storage)
    storage.writing(_.put(EpochRow.row(ChronicleKinds.SecurityKey, Long.MaxValue)))
    intercept[ArithmeticException] {
      storage.accounts.write(unit => intercept[ArithmeticException](unit.updated("b", unit.credential("b").get, false)))
    }
    intercept[ArithmeticException] {
      storage.accounts.write(unit => intercept[ArithmeticException](unit.accounts.endSession(directory, session.credential)))
    }
    assert(storage.accounts.read(_.enabled("b")))
    assert(storage.accounts.read(_.accounts.browser(directory, session.secret)).nonEmpty)
  }}

  test("a successful pin alone conflicts with a competing session removal") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(fixture.engine(), config)
    val other = fixture.storage(fixture.engine(), config)
    start(storage)
    val session = signedIn(storage)
    val lost = scala.util.Try(storage.accounts.write { unit =>
      assert(unit.accounts.pin(directory, session.credential))
      other.accounts.write(_.accounts.endSession(directory, session.credential))
    })
    assertEquals(lost.failed.toOption.flatMap(StorageFailure.classOf), Some(StorageFailureClass.ConflictWithWriter))
    assertEquals(storage.accounts.read(_.accounts.browser(directory, session.secret)), None)
  }}

  test("the commit bound counts the shared account library and the archive projection together") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(fixture.engine(), config)
    start(storage)
    val bounded = fixture.storage(fixture.engine(UnitLimits.production.copy(rows = 6)), config)
    val refused = scala.util.Try(Auth.derivations.blocking { derived => bounded.accounts.write { unit =>
      unit.accounts.loginReplacing(directory, "a", "synthetic", derived, None)
      unit.activated("new-owner", "new-owner", unit.credential("a").get)
    }})
    assertEquals(refused.failed.toOption.flatMap(StorageFailure.classOf), Some(StorageFailureClass.UnitTooLarge))
    assert(!storage.accounts.read(_.enabled("new-owner")))
  }}

  test("sharing is not transitive, and the source owner's choice governs shared indexed views and search") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(fixture.engine(), config)
    start(storage)
    val original = Fixtures.snapshot()
    val source = storage.ingest("b", original).sessionId
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("b"), 300).getOrElse(fail("no owner job"))
    assert(storage.publish(claim, Nil))
    val published = storage.session("b", source).view
    assert(published.generationId.nonEmpty)
    def share(users: String*): Unit = storage.writing { view =>
      val group = UUID.randomUUID()
      users.foreach { user =>
        import ChronicleKinds.{Member, MemberOf}
        view.put(Row(Member.name, Member.key(group, user), "", Columns.empty))
        view.put(Row(MemberOf.name, MemberOf.key(user, group), "", Columns.empty))
      }
    }
    def choose(owner: String): Unit = storage.accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice(owner, IndexingChoice.Disable)
      ()
    }
    share("a", "b")
    share("a", "c")
    def hidden(reader: String): Unit = assertEquals(intercept[DomainError](storage.session(reader, source)).code, "not-found")
    hidden("c")
    choose("a")
    assertEquals(storage.session("a", source).view, published)
    assertEquals(storage.statuses("a", 0, 10, ReadBudget.unrestricted).total, 1)
    val filter = chronicle.api.SearchFilter(None, None, None, None, Nil)
    assertEquals(storage.facets("a", filter).projects.map(_.value), List("project"))
    val scope = SessionScope(Nil, List(original.source.producerSessionId))
    assertEquals(storage.facets("a", filter, scope, ReadBudget.unrestricted).projects.map(_.value), List("project"))
    val own = storage.ingest("a", original).sessionId
    assertEquals(storage.facets("a", filter, scope, ReadBudget.unrestricted).projects, Nil)
    val another = Fixtures.snapshot()
    storage.ingest("c", another)
    storage.writing(_.put(TargetRow.row("c" -> OwnerTarget("unregistered", 0L))))
    val query = chronicle.api.SearchQuery("", chronicle.api.SearchMode.Semantic, filter, 10, 0)
    assertEquals(intercept[DomainError](storage.search("a", query, SessionScope(List(own), Nil), Some(List(1.0, 0.0, 0.0)), ReadBudget.unrestricted)).code, "unavailable")
    choose("b")
    assertEquals(storage.session("a", source).view.generationId, None)
    assertEquals(storage.facets("a", filter).projects, Nil)
    storage.writing(Users.enable(_, "b", false))
    hidden("a")
  }}

  test("semantic and hybrid shared search accept a retained publication in the registered embedding space") { ClickHouseFixture { fixture =>
    import chronicle.api.*
    val storage = fixture.storage(fixture.engine(), config)
    start(storage)
    val original = Fixtures.snapshot()
    val source = storage.ingest("b", original).sessionId
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("b"), 300).get
    val vector = List(1.0, 0.0, 0.0)
    val chunk = Fragments.split(claim.messages.decoded).head.copy(sessionId = source)
    assert(storage.publish(claim, List(IndexedChunk(chunk, vector))))
    val group = UUID.randomUUID()
    val invite = UUID.randomUUID()
    storage.mutations.mutate("b") { unit => unit.created(group, "shared"); unit.invited(invite, group, "a") }
    storage.mutations.mutate("a")(_.accepted(invite, group))
    storage.accounts.write(_.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice("a", IndexingChoice.Disable))

    val rotated = config.copy(annotation = config.annotation.copy(revision = "synthetic-rotation"))
    assertNotEquals(rotated.profile, config.profile)
    val next = fixture.storage(fixture.engine(), rotated)
    next.start(ArchiveDeclaration.of(rotated, IndexProfileCatalog.current(rotated)), _ => ())
    assert(!next.knownProfiles(config.profile))
    val query = SearchQuery("", SearchMode.Semantic, SearchFilter(None, None, None, None, Nil), 10, 0)
    val named = SessionScope(List(source), Nil)
    def search(mode: SearchMode, scope: SessionScope) = next.search("a", query.copy(mode = mode), scope, Some(vector), ReadBudget.unrestricted)
    for (mode <- List(SearchMode.Semantic, SearchMode.Hybrid); scope <- List(SessionScope.none, named)) {
      val result = search(mode, scope)
      assertEquals(result.total, 1)
      assertEquals(result.hits.map(_.session.id), List(source))
    }

    val pub = ChronicleKinds.Pub
    val key = pub.key("b", source)
    val published = next.reading(_.get(pub.name, key)).get
    next.writing(_.put(published.copy(columns = published.columns.copy(s2 = "unregistered-publication"))))
    assertEquals(intercept[DomainError](search(SearchMode.Semantic, named)).code, "unavailable")
    next.writing(_.put(published))

    val otherGroup = UUID.randomUUID()
    val otherInvite = UUID.randomUUID()
    next.mutations.mutate("c") { unit => unit.created(otherGroup, "shared unpublished"); unit.invited(otherInvite, otherGroup, "a") }
    next.mutations.mutate("a")(_.accepted(otherInvite, otherGroup))
    storage.ingest("c", Fixtures.snapshot())
    next.writing(_.put(TargetRow.row("c" -> OwnerTarget("unregistered-target", 0L))))
    assertEquals(intercept[DomainError](search(SearchMode.Semantic, named)).code, "unavailable")
  }}

}

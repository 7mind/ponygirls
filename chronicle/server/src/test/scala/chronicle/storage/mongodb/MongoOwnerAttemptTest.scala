package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, DomainError, Fixtures, IndexProfileCatalog, Receipted}
import chronicle.api.{Failure, Result}
import java.util.UUID

final class MongoOwnerAttemptTest extends munit.FunSuite {
  test("a refused outer step restores memberships, invitations and the security epoch even after a successful inner step") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val group = UUID.randomUUID()
    val invitation = UUID.randomUUID()
    val request = UUID.randomUUID()
    val refusal = DomainError("conflict", "refuse the outer step")
    val result = Result.Error(Failure(refusal.code, "refuse the outer step"))
    val before = storage.security()
    val recorded = storage.mutations.mutate("a") { unit =>
      unit.created(group, "readers")
      unit.invited(invitation, group, "b")
      unit.receipted(request, "a digest", None) {
        unit.attempt[Result] {
          unit.attempt(unit.deleted(group)) { case _: DomainError => fail("the inner step must succeed") }
          assert(!unit.owns(group))
          throw refusal
        } { case `refusal` => result }
      }
    }
    assertEquals(recorded, Receipted(result, false, None))
    assertEquals(storage.mutations.receipt("a", request), result)
    assertEquals(storage.mutations.groups("a").groups.map(_.id), List(group))
    assertEquals(storage.mutations.groups("b").invitations.map(_.id), List(invitation))
    assertEquals(storage.security(), before + 1)
  }}

  test("group deletion revokes sharing and all invitations before bounded removal of its history") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val original = fixture.storage(config)
    original.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val bounds = Limits.production.copy(unit = UnitBounds(6, Limits.production.unit.indexEntries), publications = PublicationLimits.production.copy(maintenanceRows = 2))
    val group = UUID.randomUUID()
    val session = original.ingest("a", Fixtures.snapshot()).sessionId
    original.mutations.mutate("a")(_.created(group, "readers"))
    val history = Vector.fill(8)(UUID.randomUUID())
    history.foreach { id =>
      original.mutations.mutate("a")(_.invited(id, group, "b"))
      original.mutations.mutate("b")(_.accepted(id, group))
    }
    val open = UUID.randomUUID()
    original.mutations.mutate("a")(_.invited(open, group, "b"))
    assertEquals(original.session("b", session).ownerId, "a")
    val bounded = fixture.storage(fixture.store(), config, bounds, UnitSeam.none)
    bounded.mutations.mutate("a")(unit => unit.attempt(unit.deleted(group)) { case error: DomainError => fail(error.code) })
    assertEquals(intercept[DomainError](bounded.session("b", session)).code, "not-found")
    assertEquals(bounded.mutations.groups("b").invitations, Nil)
    assertEquals(bounded.mutations.mutate("b")(_.invitation(open)), None)
    assert(fixture.db.rows(Sharing.invites.name).nonEmpty)
    bounded.maintenance.deletePurged.unsafeRunSync()
    assertEquals(fixture.db.rows(Sharing.invites.name).size, 0)
    assertEquals(fixture.db.rows(Sharing.deletedGroups.name).size, 0)
  }}

}

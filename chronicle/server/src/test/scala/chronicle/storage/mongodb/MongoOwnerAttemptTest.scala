package chronicle.storage.mongodb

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
}

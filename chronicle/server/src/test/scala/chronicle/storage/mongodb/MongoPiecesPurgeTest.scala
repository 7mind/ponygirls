package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.Incarnation

final class MongoPiecesPurgeTest extends munit.FunSuite {
  import PiecesPreparationContract.{Owner, request, rows}
  private val east = List(1.0, 0.0, 0.0)

  for (installed <- List(false, true)) test(s"purge rollback and receipt replay for installed=$installed") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val f = new MongoPiecesFixture.Case(fixture, config, IndexProfileCatalog.current(config))
    val id = f.archive.ingest(Owner, request(1, None, 0)).sessionId
    val key = id.toString
    if (installed) {
      val claim = f.archive.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get
      assert(f.archive.publishProblems(claim, rows(claim, 0, east)))
    } else f.verifyWrite { (pieces, heads) =>
      pieces.createIncarnation(key, pieces.incarnation(key))(true)
      heads.purgeManifest(key, heads.incarnation(key))
      heads.createIncarnation(key, heads.incarnation(key))(true)
      ()
    }
    def readback = f.readIndex((pieces, heads) => PiecesSwitch.point(pieces, key) -> PiecesSwitch.point(heads, key))
    val before = readback
    assert(before._1.life.live && before._2.life.live)
    assertEquals((before._1.head.isDefined, before._2.head.isDefined), (installed, installed))
    val auth = f.transitionAuth
    val (_, who) = AccountFixtures.session(auth, Owner)
    val requestId = UUID.randomUUID()
    val operation = ClientEnvelope(requestId, Operation.Purge(id))

    val cancelled = DomainError("test", "cancel purge intent")
    f.archive.mutations.mutate(Owner) { owner =>
      owner.attempt[Unit] { assert(owner.purge(id)); throw cancelled } { case e if e eq cancelled => () }
    }
    assertEquals(readback, before)
    assertEquals(f.archive.session(Owner, id).id, id)

    val rollback = new IllegalStateException("first detach was written")
    intercept[IllegalStateException] {
      f.observeTransitionWrites((namespace, op) => if (namespace == SessionProjection.piecesNamespace && op == "purgeManifest") throw rollback) {
        auth.mutate(who, operation)
      }
    }
    assertEquals(readback, before)
    assertEquals(f.archive.session(Owner, id).id, id)
    assertEquals(intercept[DomainError](f.archive.mutations.receipt(Owner, requestId)).code, "not-found")

    val reply = auth.mutate(who, operation)
    val after = readback
    assertEquals(after, PiecesSwitch.IndexPoint(Incarnation(before._1.life.epoch + 1L, false), None) ->
      PiecesSwitch.IndexPoint(Incarnation(before._2.life.epoch + 1L, false), None))
    assertEquals(intercept[DomainError](f.archive.session(Owner, id)).code, "not-found")
    f.observeTransitionWrites((_, op) => fail(s"receipt replay invoked $op")) {
      assertEquals(auth.mutate(who, operation), reply)
    }
    assertEquals(readback, after)
  }}
}

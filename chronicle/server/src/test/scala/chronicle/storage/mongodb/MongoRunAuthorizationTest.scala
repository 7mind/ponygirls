package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.LoginRequest
import java.util.UUID

final class MongoRunAuthorizationTest extends RunAuthorizationContract {
  def withFixture(f: RunAuthorizationFixture => IO[Unit]): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val store = new MongoContractStore(config, fixture)
    store.lifecycle.start(store.declaration(config), _ => ())
    val auth = store.auth(config)
    val original = Fixtures.snapshot()
    val source = store.archive.ingest("a", original)
    assert(store.archive.publish(store.archive.claim(store.catalog.knownProfiles, ClaimScope.Owner("a"), 300).get, Nil))
    store.share("a", "b")
    val reader = auth.browser(Fixtures.signIn(auth, LoginRequest("b", "synthetic"))._2)
    assertEquals(store.archive.session("b", source.sessionId).ownerId, "a")
    f(new RunAuthorizationFixture {
      def authorization: RunAuthorization = store.authorization
      def identity: Identity = reader
      def revokeSession(): IO[Unit] = IO.blocking(auth.logout(reader))
      def revokeSharing(): IO[Unit] = IO.blocking(store.revokeSharing("a", "b"))
      def restoreSharing(): IO[Unit] = IO.blocking(store.share("a", "b"))
      def truncateSharing(): IO[Unit] = IO.blocking(store.revokeAllSharing())
      def disableReader(): IO[Unit] = IO.blocking(store.disable("b"))
      def purgeSource(): IO[Unit] = IO.blocking(store.purge(source.sessionId))
      def updateSource(): IO[Unit] = IO.blocking {
        store.archive.ingest("a", original.copy(requestId = UUID.randomUUID(), expectedRevision = 1, metadata = original.metadata.copy(title = "new synthetic head")))
        ()
      }
    }).unsafeRunSync()
  }
}

package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.LoginRequest
import java.util.UUID

final class CredentialsClickHouseTest extends CredentialsContract(ClickHouseAdapter)
final class OwnerMutationsClickHouseTest extends OwnerMutationsContract(ClickHouseAdapter)
final class IndexingReadPolicyClickHouseTest extends IndexingReadPolicyContract(ClickHouseAdapter)
final class OwnerProfilesClickHouseTest extends OwnerProfileContract(ClickHouseAdapter)
final class OwnerOperationBoundClickHouseTest extends OwnerOperationBoundContract(ClickHouseAdapter)
final class RebuildRetirementClickHouseTest extends RebuildRetirementContract(ClickHouseAdapter)

final class ClickHouseRunAuthorizationTest extends RunAuthorizationContract {
  def withFixture(f: RunAuthorizationFixture => IO[Unit]): Unit = ClickHouseAdapter.withStore(Fixtures.config()) { store =>
    val auth = store.auth(store.config)
    val original = Fixtures.snapshot()
    val source = store.archive.ingest("a", original)
    assert(store.archive.publish(store.archive.claim(store.catalog.knownProfiles, ClaimScope.Owner("a"), 300).get, Nil))
    store.share("a", "b")
    val runs = store.storage.authorization(auth)
    val reader = auth.browser(Fixtures.signIn(auth, LoginRequest("b", "synthetic"))._2)
    assertEquals(store.archive.session("b", source.sessionId).ownerId, "a")
    f(new RunAuthorizationFixture {
      def authorization: RunAuthorization = runs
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

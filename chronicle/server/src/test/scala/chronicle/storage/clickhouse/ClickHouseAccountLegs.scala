package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.*
import chronicle.api.LoginRequest
import java.util.UUID

final class CredentialsClickHouseTest extends CredentialsContract(ClickHouseAdapter)
final class OwnerMutationsClickHouseTest extends OwnerMutationsContract(ClickHouseAdapter)
final class ProviderSignInClickHouseTest extends ProviderSignInContract(ClickHouseAdapter)
final class IndexingReadPolicyClickHouseTest extends IndexingReadPolicyContract(ClickHouseAdapter)
final class OwnerProfilesClickHouseTest extends OwnerProfileContract(ClickHouseAdapter)
final class OwnerOperationBoundClickHouseTest extends OwnerOperationBoundContract(ClickHouseAdapter)
final class RebuildRetirementClickHouseTest extends RebuildRetirementContract(ClickHouseAdapter)

final class ClickHouseRunAuthorizationTest extends RunAuthorizationContract(ponygirls.storage.Store.ClickHouse)

private[chronicle] final class ClickHouseAuthorizationCases extends RunAuthorizationCases with org.scalatest.Assertions {
  def run(f: RunAuthorizationFixture => IO[Unit]): Unit = ClickHouseSelectedFixture.withRunning(Fixtures.config()) { running =>
    val (store, auth, archive, runs) = running.root.authorizationFixture
    val original = Fixtures.snapshot()
    val source = archive.ingest("a", original)
    assert(running.root.publishEmpty("a"))
    store.share("a", "b")
    val reader = auth.browser(Fixtures.signIn(auth, LoginRequest("b", "synthetic"))._2)
    assertResult("a")(running.root.reads.session("b", source.sessionId).ownerId)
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
        archive.ingest("a", original.copy(requestId = UUID.randomUUID(), expectedRevision = 1, metadata = original.metadata.copy(title = "new synthetic head")))
        ()
      }
    })
  }
}

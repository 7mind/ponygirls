package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.*
import chronicle.api.LoginRequest
import java.util.UUID

final class MongoRunAuthorizationTest extends RunAuthorizationContract(ponygirls.storage.Store.Mongo)

private[chronicle] final class MongoAuthorizationCases extends RunAuthorizationCases with org.scalatest.Assertions {
  def run(f: RunAuthorizationFixture => IO[Unit]): Unit = MongoSelectedFixture.prepared(Fixtures.config().copy(listenPort = 0)) { ports => IO.blocking {
    import ports.{archive, auth, reads}
    val storage = ports.selected.storage
    def share(on: Boolean): Unit = MongoAccountHooks.sharing(storage, "a", "b", on)
    val original = Fixtures.snapshot()
    val source = archive.ingest("a", original)
    assert(archive.publish(archive.claim(archive.knownProfiles, ClaimScope.Owner("a"), 300).get, Nil))
    share(true)
    val reader = auth.browser(Fixtures.signIn(auth, LoginRequest("b", "synthetic"))._2)
    assertResult("a")(reads.session("b", source.sessionId).ownerId)
    new RunAuthorizationFixture {
      def authorization: RunAuthorization = ports.authorization
      def identity: Identity = reader
      def revokeSession(): IO[Unit] = IO.blocking(auth.logout(reader))
      def revokeSharing(): IO[Unit] = IO.blocking(share(false))
      def restoreSharing(): IO[Unit] = IO.blocking(share(true))
      def truncateSharing(): IO[Unit] = IO.blocking(storage.writing { unit =>
        Epochs.secure(unit, Math.toIntExact(Sharing.members.in(unit).deleteAll(ponygirls.mongodb.Doc())))
      })
      def disableReader(): IO[Unit] = IO.blocking(storage.writing(Users.enable(_, "b", false)))
      def purgeSource(): IO[Unit] = IO.blocking(MongoAccountHooks.purge(storage, source.sessionId))
      def updateSource(): IO[Unit] = IO.blocking {
        archive.ingest("a", original.copy(requestId = UUID.randomUUID(), expectedRevision = 1, metadata = original.metadata.copy(title = "new synthetic head")))
        ()
      }
    }
  }.flatMap(f) }
}

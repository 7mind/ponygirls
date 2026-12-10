package chronicle.storage.memory

import chronicle.*

import cats.effect.IO
import chronicle.api.Scope

/** The run authority of the in-memory archive ([[RunAuthorization]]), for a process whose `Auth` is `auth`: an `Auth`
  * over the archive's account units ([[MemoryAccountUnits]]), whose re-check is a unit of those units that only
  * reads (Auth.currentBrowser). `lock` is the archive's one lock, under which every unit and every hook of the
  * archive runs; `epochs` are the archive's epochs, or a view of them through which a case observes the reading
  * (MemoryStore.authorization).
  *
  * How the port's guarantees are kept here. A capture takes the archive's lock, makes the re-check, reads the
  * security epoch once the re-check's unit has ended, and gives the lock back only then. The snapshot is the
  * archive's state under that lock: nothing of another thread, neither a unit nor a hook, takes effect between the
  * re-check's reads and the reading of the epoch, so the rows by which the session is judged and the epoch are
  * read by one snapshot, and a change shows in both or in neither: nothing removes a row of this store beside its
  * lock. (The lock is the one the re-check's unit takes itself: the thread that holds it takes it again.) The lock
  * does not hold the archive's clock, which a case moves from any thread: whether a session that has an end has
  * reached it is judged at the moment the re-check reads that clock, as the port says. (No port of this store sets
  * a session's end, so no session that it keeps has one.) And a capture prevents nothing, which is all the port
  * promises: that other units wait while a capture holds the lock is this store's own and promised by nobody, and
  * once it has answered nothing holds what it read. A verification is a capture of the authority's identity and
  * then the comparison of the epochs, as PostgreSQL's is: the session is judged first, whatever the epoch.
  *
  * A capture begins one unit and none inside another ([[AccountUnits]], ''No unit inside a unit''): the epoch is read
  * after the unit, by no unit's work, and no view of the unit is kept. */
private[chronicle] final class MemoryRunAuthorization(lock: MemoryArchive,auth: Auth,epochs: AccessEpochs) extends RunAuthorization {
  def capture(identity: Identity): IO[RunAuthority] = IO.blocking {
    identity.requireBrowser()
    identity.requireScope(Scope.Read)
    lock.locked {
      val current=auth.currentBrowser(identity)
      RunAuthority(current,epochs.security())
    }
  }
  def verify(authority: RunAuthority): IO[Identity] = capture(authority.identity).map { current =>
    Check(current.revision==authority.revision,"authorization-changed","access changed; run data is no longer available")
    current.identity
  }
}

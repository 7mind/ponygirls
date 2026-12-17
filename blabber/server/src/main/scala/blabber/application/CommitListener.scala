package blabber.application

import izumi.functional.bio.{Applicative2, F}

/** Told after a commit that changed a room (a message, the roster, the topic, an archive): the room and a head the
  * room had no later than that commit. It is the head after the commit where the commit's unit held the room's
  * exclusion or named its participant first; the end of a person's report (`ChatService.withdrawn`) does neither, so
  * its head may be older than one told before. A listener therefore keeps the highest head it was told. Called once
  * per such commit, after the commit and after the room's waiting pulls were signalled, and never for a transaction
  * that may not have committed. Like the room signals it is an optimisation: a reader that
  * misses a call catches up from the store. `committed` must not fail; a failure reaches the caller of the operation,
  * whose change is committed. The live hints plug in here. */
trait CommitListener[F[+_, +_]] {
  def committed(room: String, head: Int): F[Nothing, Unit]
}
object CommitListener {
  def none[F[+_, +_]: Applicative2]: CommitListener[F] = (_, _) => F.unit
}

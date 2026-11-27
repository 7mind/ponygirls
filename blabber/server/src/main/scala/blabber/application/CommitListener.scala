package blabber.application

import cats.effect.IO

/** Told after a commit that changed a room (a message, the roster, the topic, an archive): the room and its head after
  * that commit. Called once per such commit, after the commit and after the room's waiting pulls were signalled, and
  * never for a transaction that may not have committed. Like the room signals it is an optimisation: a reader that
  * misses a call catches up from the store. `committed` must not fail; a failure reaches the caller of the operation,
  * whose change is committed. The live hints plug in here. */
trait CommitListener {
  def committed(room: String, head: Int): IO[Unit]
}
object CommitListener {
  val none: CommitListener = (_, _) => IO.unit
}

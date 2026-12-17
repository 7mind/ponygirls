package blabber.application

import blabber.domain.Caller

/** The port through which the live socket reports that a visible tab of a person shows a room (design 5.1, ruling R31).
  * It is the only way a person is seen: `join`, `say` and `read-mark` are not, so a person without a live socket is
  * `Away`. The caller must hold a browser session (`forbidden` otherwise); a report for a room in which the caller's
  * account has no person changes nothing and is not refused. */
trait PersonPresence[F[+_, +_]] {
  /** A live tab of the caller's person shows `room` now: the person is `Online` there and seen now. */
  def shows(caller: Caller, room: String): F[ChatFailure, Unit]
  /** No live tab of the caller's person reports `room` any more: the person is `Away` there from now on; its last sight
    * is kept. The live socket calls it when the last of the account's reports for the room ends. */
  def withdrawn(caller: Caller, room: String): F[ChatFailure, Unit]
}

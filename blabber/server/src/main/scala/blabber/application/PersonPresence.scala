package blabber.application

import blabber.domain.Caller
import cats.effect.IO

/** The port through which the live socket reports that a visible tab of a person shows a room (design 5.1). It is the
  * only way a person is seen: `join`, `say` and `read-mark` are not, so a person without a live socket is `Away`. The
  * caller must hold a browser session (`forbidden` otherwise); a report for a room in which the caller's account has no
  * active person changes nothing and is not refused. */
trait PersonPresence {
  def shows(caller: Caller, room: String): IO[Unit]
}

package manure

import cats.effect.IO
import ponygirls.storage.StorageFailure

/** What becomes of a failure in a later part of an operation that stands whatever is left of it: a sign-out, a
  * token's revocation, a sign-in that replaced a session, a rotation ([[MetadataTxn.delete]], "In parts"). The unit
  * that ended the credential or stored the password has kept its work; the units after it only remove grants that
  * nothing honours any more.
  *
  * A failure of the store itself there is discarded, and one line says so: the operation and the failure's code,
  * and nothing of a credential, a secret or a digest. The asking ends, the operation's answer is that of its first
  * unit, and what is left leaves with the grants' sweep. Anything else is no failure of the store and is raised, as a
  * defect should be.
  *
  * `own` gives the code of a failure of the store itself and nothing for any other error; `write` takes the line.
  * The wiring makes it for the store it selected (`StorageWiring.laterParts`). A store that removes everything in one
  * unit, as PostgreSQL does, has no later part: no line can appear there.
  */
final class LaterParts(own: Throwable => Option[String],write: String => Unit):
  /** After a later part of `operation` failed with `error`. */
  def failed(operation: String,error: Throwable): IO[Unit] = own(error) match
    case Some(code) => IO(write(LaterParts.line(operation,code)))
    case None => IO.raiseError(error)
object LaterParts:
  def line(operation: String,code: String): String = s"manure warning operation=$operation later-part=failed code=$code"
  /** For the store's classified failures alone, written to standard error: what a service is given where no wiring
    * names its store's own failure type. */
  val classified: LaterParts = new LaterParts(StorageFailure.code,line => System.err.println(line))

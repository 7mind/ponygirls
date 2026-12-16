package ponygirls.retrieval.postgres

import ponygirls.retrieval.RetrievalError

/** Cause of a Direct index's configuration refusal. The remedy is safe to report at service start. */
final class MissingTemporaryPrivilege private[postgres]() extends RuntimeException(MissingTemporaryPrivilege.remedy) {
  val privilege: String = MissingTemporaryPrivilege.privilege
}

object MissingTemporaryPrivilege {
  val privilege = "TEMPORARY"
  private val remedy = s"Grant $privilege on the database to the service role."

  def unapply(error: RetrievalError): Option[MissingTemporaryPrivilege] = error.getCause match {
    case missing: MissingTemporaryPrivilege => Some(missing)
    case _ => None
  }
}

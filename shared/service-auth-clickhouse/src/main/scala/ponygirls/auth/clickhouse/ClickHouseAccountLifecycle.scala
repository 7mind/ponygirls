package ponygirls.auth.clickhouse

import ponygirls.auth.AccountStatus
import ponygirls.clickhouse.ReadView

/** Account metadata needed by a service's startup, within the caller's snapshot. */
object ClickHouseAccountLifecycle {
  def imperativeAccountsSealedByAnotherKey(view: ReadView, keyId: String): Int =
    new ImperativeRows(new UnitRows(view, None)).users.count(_.totp.keyId != keyId)

  final case class ActiveProjection(id: String, passwordHash: String) {
    override def toString: String = "ActiveProjection(redacted)"
  }

  def activeProjections(view: ReadView): Vector[ActiveProjection] =
    new ImperativeRows(new UnitRows(view, None)).users.collect {
      case row if row.status == AccountStatus.Active => ActiveProjection(row.id, row.passwordHash)
    }
}

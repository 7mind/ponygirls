package ponygirls.auth.mongodb

import com.mongodb.client.model.{Filters, Projections, Sorts}
import ponygirls.auth.AccountStatus
import ponygirls.mongodb.{Query, ReadUnit, Stored}

/** Account metadata needed by a service's startup, within its own snapshot. */
object MongoAccountLifecycle {
  import MongoAccounts.ImperativeUsers

  def imperativeAccountsSealedByAnotherKey(view: ReadUnit, keyId: String): Int =
    Math.toIntExact(view.in(ImperativeUsers).count(Filters.ne("totp.keyId", keyId), None))

  final case class ActiveProjection(id: String, passwordHash: String) {
    override def toString: String = "ActiveProjection(redacted)"
  }

  def activeProjections(view: ReadUnit): Vector[ActiveProjection] =
    view.in(ImperativeUsers).all(Query(Filters.eq("status", AccountStatus.Active.text))
      .projected(Projections.include("passwordHash")).sorted(Sorts.ascending("_id"))).map { doc =>
      val row = Stored(ImperativeUsers, doc)
      ActiveProjection(row.id, row.text("passwordHash"))
    }
}

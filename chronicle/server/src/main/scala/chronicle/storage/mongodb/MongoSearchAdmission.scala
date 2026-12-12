package chronicle.storage.mongodb

import chronicle.AccountAdmission
import ponygirls.mongodb.WriteUnit

private[mongodb] final class MongoSearchAdmission(storage: StorageUnits, search: MongoSearchUnits) {
  import MongoSearchAdmission.Effects
  import MongoSearchUnits.Switches

  /** Standalone account/owner writers finish their legacy work (including attempts and receipt) before sending facts. */
  def writing[A](work: (WriteUnit, Effects) => A): A = AccountAdmission.boundary {
    storage.writing { unit =>
      val pending = new MongoPiecesPurge
      val answer = work(unit, Effects.Deferred(pending))
      pending.flush(unit, search)
      answer
    }
  }

  /** Startup owns the transaction: reconcile the actual directory and every membership after installing it. */
  def installing[A](unit: WriteUnit)(install: => A): A = search.jointOn(unit, Switches.Facts) { (_, pieces, heads) =>
    val answer = install
    val enabled = Users.all(unit).iterator.filter(_.enabled).map(_.id).toSet
    val edges = Sharing.membershipIdentities(unit, None, None).iterator.map(_._2).toSet
    AccountAdmission.reconcile(enabled, edges, pieces, heads)
    answer
  }
}

private[mongodb] object MongoSearchAdmission {
  enum Effects {
    case Absent
    case Joined(add: AccountAdmission.Fact => Unit)
    case Deferred(facts: MongoPiecesPurge)

    def attached: Boolean = this != Absent
    def enlist(fact: AccountAdmission.Fact): Unit = this match {
      case Absent => ()
      case Joined(add) => add(fact)
      case Deferred(facts) => facts.add(fact)
    }
    def purge(source: java.util.UUID): Unit = this match {
      case Absent => ()
      case Deferred(pending) => pending.purge(source)
      case Joined(_) => throw chronicle.DomainError("internal", "purge requires a deferred owner transaction")
    }
    def attempt[A](unit: WriteUnit)(step: => A)(refusal: PartialFunction[Throwable, A]): A = this match {
      case Deferred(facts) =>
        val mark = facts.checkpoint
        unit.attempt(step)(new PartialFunction[Throwable, A] {
          def isDefinedAt(error: Throwable): Boolean = refusal.isDefinedAt(error)
          def apply(error: Throwable): A = { facts.rollback(mark); refusal(error) }
        })
      case _ => unit.attempt(step)(refusal)
    }
  }
}

package chronicle

import java.util.UUID
import ponygirls.retrieval.{RetrievalError,RetrievalUnit}

/** Admission changes are facts, not source rewrites. A serving unit queues them until it is done with its
  * legacy locks, savepoints and receipt. The queue belongs to that unit and is flushed inside its joint scope. */
private[chronicle] object AccountAdmission {
  enum Fact {
    case Enabled(account: String, enabled: Boolean)
    case Membership(account: String, group: UUID, member: Boolean)

    def write(unit: RetrievalUnit): Unit = this match {
      case Enabled(account, enabled) => unit.setAdmissionEnabled(account,enabled)
      case Membership(account, group, member) => unit.setAdmissionMembership(account,group.toString,member)
    }
  }

  final class Pending {
    private var facts=Vector.empty[Fact]
    def add(fact: Fact): Unit = facts :+= fact
    def checkpoint: Int = facts.size
    def rollback(checkpoint: Int): Unit = facts=facts.take(checkpoint)
    def flush(views: => (RetrievalUnit,RetrievalUnit)): Unit = if(facts.nonEmpty) {
      val (pieces,heads)=views
      facts.foreach { fact => fact.write(pieces); fact.write(heads) }
    }
  }

  def boundary[A](work: => A): A = try work catch {
    case error: RetrievalError =>
      val kind=if(error.code=="unavailable") StorageFailureClass.Unavailable else StorageFailureClass.Fault
      throw StorageFailure(kind,None,error)
  }
}

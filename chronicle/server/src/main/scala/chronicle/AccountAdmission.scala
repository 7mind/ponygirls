package chronicle

import java.util.UUID
import ponygirls.retrieval.{AdmissionEdge,AdmissionPage,RetrievalError,RetrievalUnit}
import scala.annotation.tailrec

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

  private def readFacts[A](fetch: (Option[A],Int) => AdmissionPage[A]): Set[A] = {
    val facts=Set.newBuilder[A]
    @tailrec def read(after: Option[A]): Unit = {
      val page=fetch(after,AdmissionPage.MaxLimit)
      facts++=page.rows
      page.next match {
        case Some(cursor) => read(Some(cursor))
        case None => ()
      }
    }
    read(None)
    facts.result()
  }

  final case class Difference[A](missing: Set[A],extra: Set[A])
  def difference[A](wanted: Set[A],held: Set[A]): Difference[A] = Difference(wanted -- held,held -- wanted)

  /** The caller excludes serving admission writers until its first start unit commits. Unknown and disabled
    * accounts are both represented by absence; edges are independent of enablement. */
  def reconcile(enabled: Set[String],edges: Set[AdmissionEdge],pieces: RetrievalUnit,heads: RetrievalUnit): Unit = {
    def reconcileNamespace(unit: RetrievalUnit): Unit = {
      val heldEnabled=readFacts(unit.admissionAccounts)
      val heldEdges=readFacts(unit.admissionMemberships)
      val accounts=difference(enabled,heldEnabled)
      val memberships=difference(edges,heldEdges)
      accounts.extra.foreach(unit.setAdmissionEnabled(_,false))
      accounts.missing.foreach(unit.setAdmissionEnabled(_,true))
      memberships.extra.foreach(edge => unit.setAdmissionMembership(edge.account,edge.group,false))
      memberships.missing.foreach(edge => unit.setAdmissionMembership(edge.account,edge.group,true))
    }
    reconcileNamespace(pieces)
    reconcileNamespace(heads)
  }

  def boundary[A](work: => A): A = try work catch {
    case error: RetrievalError =>
      val kind=if(error.code=="unavailable") StorageFailureClass.Unavailable else StorageFailureClass.Fault
      throw StorageFailure(kind,None,error)
  }
}

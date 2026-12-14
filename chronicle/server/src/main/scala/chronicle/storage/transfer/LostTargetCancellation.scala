package chronicle.storage.transfer

import Manifest.*

/** The explicit declaration that the reserved target of a frozen source is lost: `cancel UUID --target-is-lost H`.
  *
  * It is a decision of PostgreSQL alone. One transaction of the fence thaws exactly one freeze and records a tagged
  * receipt under that freeze's ID (`PostgresTransferFence.declareLost`); the target is never opened, inspected or
  * probed on that call. It restores PostgreSQL and establishes nothing about the target: the target is neither
  * disabled nor erased, and the freeze's ID is consumed. Nothing here is a reverse transfer or a retirement. */
private[chronicle] object LostTargetCancellation {
  private val Domain = "chronicle-transfer-confirm-target-lost-v1"
  private def lowerHex(c: Char): Boolean = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')

  /** The value the operator copies from the hint of an ordinary cancel that failed at the target. It names ONE freeze
    * (its whole header, the saved successor included) and is derived in its own domain, never from the digest of an
    * export snapshot that a cursor carries. It is neither a password nor evidence of an outage. */
  final class Confirmation private (val digest: Digest) {
    def hex: String = digest.hex
    override def equals(other: Any): Boolean = other match {
      case c: Confirmation => c.digest == digest
      case _ => false
    }
    override def hashCode: Int = digest.hashCode
    override def toString: String = "Confirmation(<redacted>)"
  }
  object Confirmation {
    def of(frozen: Frozen): Confirmation =
      new Confirmation(Manifest.frameDigest(Domain, ExportWitness.Source(frozen).snapshot.bytes))
    /** Exactly 64 lowercase hexadecimal digits. */
    def parse(text: String): Option[Confirmation] =
      Option.when(text.length == 64 && text.forall(lowerHex))(new Confirmation(Digest.parse(text)))
  }

  /** What the fence stores under the freeze's ID when it thaws without the target: the whole Frozen, the
    * cancellation that had already begun (if one had) and the root reclaim it had recorded (if it had), the placement
    * checked against the bindings, and the decision's own fresh ID. No Disabled is fabricated: the target was
    * never asked. The tag `lost` keeps this variant disjoint from the ordinary receipt. */
  final case class Decision(frozen: Frozen, prior: Option[Cancelling], reclaim: Option[RootReclaim],
    placement: Placement, transition: java.util.UUID) {
    /** The relationships the stored form must keep; the key and the control row's archive are the reader's. */
    def consistent: Boolean = placement == frozen.header.placement && prior.forall(_.frozen == frozen) && (placement match {
      case Placement.Files(root) => root.archive == frozen.header.archive
      case Placement.Store => true
    }) && reclaim.forall { q =>
      prior.contains(q.cancelling) && placement == Placement.Files(q.root) &&
        q.disabled.id == frozen.request.id && q.disabled.target == frozen.request.successor
    }
    def confirmation: Confirmation = Confirmation.of(frozen)
    override def toString: String = "Decision(<redacted>)"
  }

  /** The keyed closed row of a freeze, as one of the two receipts it can hold. */
  enum Closed {
    case Ordinary(evidence: ClosedCancellation)
    case Lost(decision: Decision)
  }

  /** What the flagged call establishes once PostgreSQL certified the decision; the cleanup of the preparation scratch
    * follows it and may fail without undoing it. */
  enum Outcome {
    case Declared(decision: Decision)
    /** The decision is certified from PostgreSQL, but the call that made it did not answer cleanly (a lost reply, or the
      * release of the root lease after the commit): told as unknown, followed by the answer of a replay. */
    case DeclaredAfterUnknown(decision: Decision)
    case CleanupIncomplete(decision: Decision, failure: StoreMigration.CleanupFailure)
  }

  /** The command-private code of an ordinary cancel on a freeze that was declared lost: not a member of the neutral
    * `Refusal`. */
  val DeclaredLostCode = "TargetDeclaredLost"

  /** An ordinary cancel found the freeze declared lost before it opened anything. */
  final case class DeclaredLost(decision: Decision) extends RuntimeException("the target of this freeze was declared lost")

  /** The reserved target could not be acquired or first observed. It carries only the sanitized failure and the
    * exact checked freeze; whether a declaration is offered is decided afterwards from PostgreSQL. */
  final case class TargetUnobserved(failure: TransferFailure, frozen: Frozen)
      extends RuntimeException("the reserved target could not be acquired or observed")
}

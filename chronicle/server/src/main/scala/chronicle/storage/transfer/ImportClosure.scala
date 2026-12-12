package chronicle.storage.transfer

import Manifest.*

/** Logical evidence shared by importers. No stage addresses, product aliases or native commit tokens. */
private[chronicle] object ImportClosure {
  /** The fixed block grid starts at zero. Its last window is exactly the remainder of ref.length. */
  final case class BlockObligation(binding: Digest, parent: Key, field: ValueField, form: ValueForm, ref: ValueRef)
  /** Nonterminal checkpoints are on the contract grid: SHA chaining words and count, never a payload tail. */
  final case class BlockProgress(obligation: BlockObligation, offset: Long, sha: Bytes)
  enum BlockResult {
    case Continue(position: BlockProgress)
    case Complete(obligation: BlockObligation)
  }
  /** Exact keys and each of the four alternate identities in Manifest.Link are indexed point probes.
    * Only an actual staged record can discharge one (not a prospective product or a declared key alone). */
  final case class ClosureProbe(binding: Digest, from: Key, target: Link)
  /** Heads of independently ordered obligation and observation streams. None is exhaustion, not a skipped key. */
  final case class CoverageStep(kind: Kind, previous: Option[Key], expected: Option[Key], actual: Option[Key])

  /** The control owns 57. StagedGeneration belongs to the publication importer despite its wire family. */
  enum FamilyOrder { case Authority, Registry, Archive, Work, Publication, Search }
}

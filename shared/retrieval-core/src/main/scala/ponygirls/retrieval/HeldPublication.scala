package ponygirls.retrieval

import ponygirls.retrieval.lexical.RuleId

/** Exact named held state, not the current handle's serving profile or an authorization credential.
  * `pin` is the immutable publication identity; `contentDigest` covers actual logical content and tie ordinals. */
final case class HeldPublication(namespace: String,source: String,incarnation: Incarnation,pin: ManifestPin,
  owners: Set[String],admissionOwner: Option[String],rule: RuleId,vectors: ManifestMode.Vectors,
  chunkCount: Int,contentDigest: String)

/** Maps a named held publication to an exact target attempt (including the target namespace in its description
  * token). `checkpoint` names the pinned source snapshot or sealed export under its live transfer fence. */
final case class RestoreSpec(target: StageSpec,held: HeldPublication,checkpoint: String)

/** A store-issued restore attempt, never accepted by the ordinary T4 append, seal or install. The underlying
  * stage identity is usable for status, abandonment and reconciliation, not as permission to import. */
final case class RestoreToken(stage: StageToken)

/** The service's read-only verifier, evaluated inside the caller's guarded unit, never from a saved Boolean.
  * It must authorize this use and verify authoritative held lineage and exact attribution, or validate the
  * named sealed export under its still-live fence. No re-entry with writes or irreversible effects.
  * A false answer or nonfatal exception refuses. The port cannot make the caller honest. */
trait HeldProof {
  def verify(access: HeldAccess): Boolean
}
enum HeldAccess {
  case Export(held: HeldPublication)
  case Import(spec: RestoreSpec)

  private[retrieval] def requireProof(proof: HeldProof): Unit = {
    val verified=try proof.verify(this) catch { case scala.util.control.NonFatal(_) => false }
    RetrievalChecks(verified,"stale-claim","held publication proof is not current")
  }
}

/** One bounded restore leaf: exact already-stored components, with tie ordinals independent of dense slots. */
final case class RestorePiece(chunk: InputChunk,legacyOrdinal: Option[Int],components: Option[List[Double]])
enum RestorePart {
  case Chunks(first: Int,pieces: Vector[RestorePiece])
  /** Same pinned-parent slice as T4, preserving the parent's tie ordinals even when clipped or shifted. */
  case Carried(first: Int,count: Int,parentFirst: Int)
}

/** Exact-vector page, including a verified header for a zero-piece vector publication. */
final case class PublishedVectors(held: HeldPublication,pieces: Vector[PublishedVector])
final case class PublishedVector(slot: Int,chunkId: String,legacyOrdinal: Option[Int],components: List[Double])

object HeldProgress {
  /** Digest the already-stored logical piece, including absence of a legacy tie ordinal. T4's dense default
    * has the original T4 digest. The slot is implicit in the ordered chain, not in the physical address. */
  def append(previous: StageProgress,piece: RestorePiece): StageProgress =
    StageProgress.combine(previous,pieceDigest(previous.next,piece))

  private[retrieval] def pieceDigest(slot: Int,piece: RestorePiece): String = {
    val digest=StageProgress.pieceDigest(piece.chunk,piece.components)
    if(piece.legacyOrdinal.contains(slot)) digest
    else RetrievalChecks.hash("retrieval-held-ordinal-v1:"+piece.legacyOrdinal.fold("absent")(_.toString)+":"+digest)
  }
}

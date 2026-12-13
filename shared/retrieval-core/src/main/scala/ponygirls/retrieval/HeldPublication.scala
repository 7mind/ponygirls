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

/** Dense is T4's positional default. Legacy is an explicit old tie key, possibly absent; carrying it never
  * changes its value or its digest, even when it happened to equal the old slot. */
enum HeldOrdinal {
  case Dense
  case Legacy(value: Option[Int])

  def at(slot: Int): Option[Int] = this match {
    case Dense => Some(slot)
    case Legacy(value) => value
  }
}

/** One bounded restore leaf: exact already-stored components, with tie ordinals independent of dense slots. */
final case class RestorePiece(chunk: InputChunk,ordinal: HeldOrdinal,components: Option[List[Double]])
enum RestorePart {
  case Chunks(first: Int,pieces: Vector[RestorePiece])
  /** Same pinned-parent slice as T4, preserving explicit legacy ordinals even when clipped or shifted. */
  case Carried(first: Int,count: Int,parentFirst: Int)
}

/** Exact-vector page, including a verified header for a zero-piece vector publication. */
final case class PublishedVectors(held: HeldPublication,pieces: Vector[PublishedVector])
final case class PublishedVector(slot: Int,chunkId: String,ordinal: HeldOrdinal,components: List[Double]) {
  def legacyOrdinal: Option[Int] = ordinal.at(slot)
}

object HeldProgress {
  /** Digest the already-stored logical piece, including absence of an explicit legacy tie ordinal.
    * Dense has the original T4 digest. Neither the slot nor the origin address is in a piece digest. */
  def append(previous: StageProgress,piece: RestorePiece): StageProgress =
    StageProgress.combine(previous,pieceDigest(piece))

  private[retrieval] def pieceDigest(piece: RestorePiece): String = {
    val digest=StageProgress.pieceDigest(piece.chunk,piece.components)
    piece.ordinal match {
      case HeldOrdinal.Dense => digest
      case HeldOrdinal.Legacy(value) => RetrievalChecks.hash("retrieval-held-ordinal-v1:"+value.fold("absent")(_.toString)+":"+digest)
    }
  }
}

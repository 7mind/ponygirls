package ponygirls.retrieval

import java.time.Instant
import io.circe.Json
import ponygirls.retrieval.lexical.RuleId

/** The stored layout of a namespace; changing layouts requires a rebuild. See T4.md. */
enum RetrievalLayout { case Direct, Manifest }

/** A fence for explicit creation and detached purge. Never-seen sources have [[Incarnation.Initial]]. */
final case class Incarnation(epoch: Long,live: Boolean)
object Incarnation {
  val Initial: Incarnation = Incarnation(0L,false)
}

/** The version and opaque identity of one installation (not an admission grant). */
final case class ManifestPin(version: String,id: String)
/** Also pins the metadata; a same-version describe changes only `metadataRevision`. */
final case class ManifestHead(pin: ManifestPin,metadataRevision: String)

/** The caller's live authority, read under the same guard as the mutation, not at staging time alone.
  * Bind `build` to the authorized writer/target and `claim` to a unique run/fence if this build is leased.
  * The caller supplies None if authority was lost, including expiry, retirement or tombstone. */
final case class ManifestAuthority(build: String,claim: Option[String])

/** Physical component form. Float16 accepts exactly widened half components; no renormalization. */
enum ManifestVectorForm { case Float32, Float16 }

enum ManifestMode {
  case WordsOnly
  case Vectors(profile: RetrievalProfile,form: ManifestVectorForm)
}

/** Whole T2 metadata, to be prepared before the switch. Indexing and admission ownership cannot be described. */
final case class ManifestDescription(attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds])

/** Bind a stage to an exact namespace, incarnation, expected head and metadata, authority, rule and vector form.
  * `contentDigest` is the declared StageProgress digest over the entire immutable logical version. To replace a
  * failed attempt, name its exact token in `replaces`; the same specification recovers the new token on replay.
  * `parent` is optional and is only used by the carried-range extension. */
final case class StageSpec(source: String,incarnation: Incarnation,version: String,expected: Option[ManifestHead],
  authority: ManifestAuthority,rule: RuleId,mode: ManifestMode,chunkCount: Int,description: DescriptionToken,
  owners: Set[String],admissionOwner: Option[String],parent: Option[ManifestPin],contentDigest: String,replaces: Option[StageToken])

/** Selects the guard and consumer of the same prepared metadata representation. */
enum DescriptionTarget {
  case Refresh(expected: ManifestHead)
  case Install(version: String,expected: Option[ManifestHead],owners: Set[String])
}

/** A bounded metadata header. `header.attributes` must be empty; append canonical pair pages. */
final case class DescriptionSpec(source: String,incarnation: Incarnation,target: DescriptionTarget,request: String,
  header: ManifestDescription,pairCount: Int)
/** Request identity and target guard for one independently prepared metadata root. */
final case class DescriptionToken(namespace: String,source: String,incarnation: Incarnation,request: String)

/** Store-issued stage identity. Use the same specification to recover a begin whose outcome is unknown. */
final case class StageToken(namespace: String,source: String,incarnation: Incarnation,version: String,id: String)

enum StagePart {
  /** Identity slice of a new immutable origin. Missing vectors may be staged but cannot seal as Vectors. */
  case Chunks(first: Int,chunks: Vector[InputChunk],vectors: Vector[Option[List[Double]]])
  /** Translate a slice of the stage's pinned parent: `first+j` maps to `parentFirst+j`. */
  case Carried(first: Int,count: Int,parentFirst: Int)
}

/** End of the dense prefix and its digest, as returned by the append. Confirm it before freezing. */
final case class StageProgress(next: Int,digest: String)
object StageProgress {
  val Empty: StageProgress = StageProgress(0,RetrievalChecks.hash("retrieval-manifest-v1"))
  /** Digest chain over logical order, independent of leaf boundaries and origin addresses. The vectors passed
    * here are the actual stored components, not the offered values. */
  def append(previous: StageProgress,chunk: InputChunk,vector: Option[List[Double]]): StageProgress =
    combine(previous,pieceDigest(chunk,vector))
  /** Combine the independent actual digests returned by maintenance readback. */
  def combine(previous: StageProgress,pieceDigest: String): StageProgress =
    StageProgress(previous.next+1,RetrievalChecks.hash(previous.digest+pieceDigest))
  def pieceDigest(chunk: InputChunk,vector: Option[List[Double]]): String = {
    def int(n: Option[Int]): Json = n.fold(Json.Null)(Json.fromInt)
    val p=chunk.provenance
    val piece=Json.arr(Json.fromString(chunk.id),Json.fromString(chunk.text),Json.fromString(p.field),
      p.pointer.fold(Json.Null)(Json.fromString),int(p.start),int(p.end),Json.fromString(chunk.segmentsDigest),
      vector.fold(Json.Null)(v => Json.arr(v.map(x => Json.fromInt(java.lang.Float.floatToRawIntBits(x.toFloat)))*)))
    RetrievalChecks.hash(piece.noSpaces)
  }
}
/** Persisted verification cursor. Pass zero to start; pass `checked` to continue. */
final case class SealProgress(checked: Int,sealedVersion: Boolean)

/** Restart information for a stage that still belongs to the live incarnation. */
final case class StageStatus(appended: StageProgress,verification: Option[SealProgress],installed: Option[ManifestPin])

/** One namespace-wide maintenance step. Cursor zero starts; replay of the most recent request returns its result.
  * Non-idle progress may just retire a header or release a reference rather than erase payload. */
final case class ManifestCollection(next: Long,progressed: Boolean,reclaimedParts: Int)

/** Unfinished queued retirements in the store's own units of work, the oldest origin time overall and the oldest from a purge.
  * An origin is the store's time at first enqueue; work queued again or derived from it inherits the time and purge
  * mark. A retirement already queued before a purge of its source keeps its own origin and is not marked as purge. */
final case class CollectionBacklog(items: Long,oldest: Option[Instant],oldestPurge: Option[Instant])

/** The actual stored head, including heads outside read admission. No receipt is used to infer it. */
final case class ManifestRecord(source: String,incarnation: Incarnation,head: ManifestHead,mode: ManifestMode,
  description: ManifestDescription,owners: Set[String],admissionOwner: Option[String],chunkCount: Int,digest: String)

/** A bounded maintenance sample, not the later stored-vector export API. */
final case class ManifestPiece(ordinal: Int,chunkId: String,digest: String,hasVector: Boolean)

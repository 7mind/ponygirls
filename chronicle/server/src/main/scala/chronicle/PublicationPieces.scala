package chronicle

import chronicle.api.Chunk
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.retrieval.ManifestVectorForm

/** Read only, over the caller's connection or under the archive's lock, including in a joined SearchUnits callback.
  * Do not retain the reader beyond that scope. A plan may travel between scopes: pass the same plan to every page
  * and discard all results on `stale-publication`. Within a stable snapshot pages refer to that snapshot, not to
  * subsequent commits. Before installing anything derived from a plan, recheck it in the switch's unit under the
  * publication authority (source, job and staged state, or the memory lock); the reader does not acquire that authority.
  * A candidate is readable after P3 and before its switch; Published names the source's currently published generation,
  * not a historical content view (legacy vectors and lineage tag counts need not survive supersession).
  */
private[chronicle] trait PublicationPieces {
  import PublicationPieces.*
  def plan(target: Target): Plan
  def vectorForm(plan: Plan): ManifestVectorForm
  def recheck(plan: Plan): Unit
  /** The window [first, first+limit) of logical slots, clipped at count. Fresh skips inherited slots inside the
    * window, so even an empty Fresh page advances by the slot width, not by the number of pieces returned. */
  def pieces(plan: Plan,first: Int,limit: Int,selection: Selection): Vector[Piece]
  /** Advance across up to `limit` distinct tag keys in Unicode scalar order, strictly after `after` (None starts at the
    * beginning), and return only the surviving generated tags. An incremental candidate also examines parent tags
    * it removes. Use `page.next`, not the last returned tag, to continue: even an empty page can have a continuation.
    * Only `next=None` means end-of-stream. Both stores use this page shape. */
  def tags(plan: Plan,after: Option[String],limit: Int): TagPage
  /** Active intervals of a published lineage, by upper bound. None denotes already-validated flat storage. */
  def fillSegments(plan: Plan,after: Option[Long],limit: Int): Option[Vector[FillSegment]] = None
  /** Exact facts (not estimates), computed in bounded pages without retaining the pieces. */
  def facts(plan: Plan): Facts
}

private[chronicle] object PublicationPieces {
  enum Target(val session: UUID) {
    case Candidate(claim: Claim) extends Target(claim.sessionId)
    case Published(source: UUID,generation: UUID) extends Target(source)
    /** Seek logical slots only. Do not materialize the published lineage's origin ranges. */
    case Fill(source: UUID,generation: UUID) extends Target(source)
    /** Read logical slots for verification even if density is not yet established. */
    case Verify(source: UUID,generation: UUID) extends Target(source)
  }
  def candidate(claim: Claim): Target.Candidate = Target.Candidate(claim)
  final case class Identity(generation: UUID,revision: Int,lineage: Option[SessionProjection.LineagePin])
  /** Inherited means the SAME slots of the immediate parent. `PublicationRules.ownRanges`, PostgreSQL's
    * `switchIncremental` and memory's `version` replace fixed intervals; `ProblemRows` resumes the tail at the cut.
    * Insertions can shift subsequent fresh pieces, never an inherited interval. */
  final case class Range(first: Int,count: Int,kind: RangeKind) {
    def end: Int = first+count
  }
  enum RangeKind { case Fresh, Inherited }
  enum Selection { case Fresh, Whole }
  /** Candidate tuple identity and legacy pointer, for durable attempt binding (not index CAS). */
  final case class Basis(pointer: Option[UUID],staged: Option[String])
  def vectorForm(stored: StoredVector): ManifestVectorForm = stored match {
    case StoredVector.Piece => ManifestVectorForm.Float32
    case _: StoredVector.Text => ManifestVectorForm.Float16
  }
  /** Adapter-specific state identity; meaningful only to the same store. */
  trait State
  final case class Plan(target: Target,publication: Identity,parent: Option[Identity],count: Int,ranges: Vector[Range],basis: Basis,private[chronicle] val state: State)

  enum VectorBits {
    case Absent
    case Piece(bits: Vector[Int])
    case Text(bits: Vector[Short])
    def widened: Iterator[Float] = this match {
      case Absent => Iterator.empty
      case VectorBits.Piece(bits) => bits.iterator.map(java.lang.Float.intBitsToFloat)
      case Text(bits) => bits.iterator.map(java.lang.Float.float16ToFloat)
    }
    def bytes: Long = this match {
      case Absent => 0L
      case VectorBits.Piece(bits) => 4L*bits.size
      case Text(bits) => 2L*bits.size
    }
  }
  private val pieceEnvelopeBytes=4+16+4+1+1
  private val presentRankingBytes=4
  final case class Piece(slot: Int,id: UUID,value: SessionProjection.Piece,vector: VectorBits) {
    /** UTF-8 compact Chunk JSON (includes the piece id) plus raw vector bytes and the slot/pin envelope:
      * slot (4), origin (16), storage ordinal (4), ranking presence (1), ranking ordinal if present (4), form (1).
      * This is independent of database row overhead and is not an estimate of a retrieval adapter's encoding. */
    def encodedBytes: Long = Wire.encode(Chunk.codecJson,value.chunk).noSpaces.getBytes(UTF_8).length.toLong + vector.bytes +
      pieceEnvelopeBytes + value.pin.rankingOrdinal.fold(0)(_ => presentRankingBytes)
  }
  final case class FillSegment(from: Long,until: Option[Long])
  final case class TagPage(tags: Vector[String],next: Option[String])
  final case class Facts(largestPieceBytes: Long,absent: Int,nonFinite: Int,zero: Int)

  final class NotDense extends RuntimeException(null,null,false,false)

  def stale(): Nothing = throw DomainError("stale-publication","the named publication state is no longer available")
  def current[A](value: Option[A]): A = value.getOrElse(stale())
  def until(first: Int,limit: Int,count: Int): Int = {
    Check(first>=0 && limit>0,"invalid","a publication page needs a nonnegative slot and a positive limit")
    math.min(first.toLong+limit,count.toLong).toInt
  }
  def tagLimit(limit: Int): Unit = Check(limit>0,"invalid","a publication tag page needs a positive limit")
  def tagPage(keys: Vector[(String,Boolean)],limit: Int): TagPage = {
    val (examined,remaining)=keys.splitAt(limit)
    TagPage(examined.collect { case (tag,true) => tag },Option.when(remaining.nonEmpty)(examined.last._1))
  }

  /** The complement of the switch's own piece intervals, clipped to the logical count. */
  def cover(count: Int,own: Iterator[(Long,Long)]): Vector[Range] = {
    val out=Vector.newBuilder[Range]
    var next=0
    own.foreach { (lo,hi) =>
      val from=math.min(lo,count.toLong).toInt
      val until=math.min(hi,count.toLong).toInt
      Check(from>=next && until>=from,"internal","invalid own publication ranges")
      if(from<until) {
        if(next<from) out+=Range(next,from-next,RangeKind.Inherited)
        out+=Range(from,until-from,RangeKind.Fresh)
        next=until
      }
    }
    if(next<count) out+=Range(next,count-next,RangeKind.Inherited)
    out.result()
  }
  def stagedOwn(cut: ProblemRows.Cut,written: List[(Long,Long)]): Iterator[(Long,Long)] =
    PublicationRules.ownRanges(cut,written).iterator.collectFirst { case (GenerationRows.Kind.Piece,ranges) => ranges }.get.iterator.map((lo,hi) => (lo._2,hi._2))
  def validateRanges(ranges: Vector[Range],parentCount: Int): Unit =
    Check(ranges.forall(r => r.kind==RangeKind.Fresh || r.end<=parentCount),"internal","a publication inherits beyond its parent")

  def windows(plan: Plan,from: Int,until: Int,selection: Selection): Iterator[Range] = {
    // Binary search even for a publication with many rewritten windows.
    var lo=0; var hi=plan.ranges.size
    while(lo<hi) { val at=lo+(hi-lo)/2; if(plan.ranges(at).end<=from) lo=at+1 else hi=at }
    Iterator.range(lo,plan.ranges.size).map(plan.ranges).takeWhile(_.first<until)
      .filter(range => selection==Selection.Whole || range.kind==RangeKind.Fresh)
      .map(range => Range(range.first.max(from),range.end.min(until)-range.first.max(from),range.kind)).filter(_.count>0)
  }
  def piece(slot: Int,origin: UUID,storage: Int,ranking: Option[Int],chunk: Chunk,vector: VectorBits): Piece =
    Piece(slot,chunk.id,SessionProjection.Piece(SessionProjection.PiecePin(SessionProjection.PieceLocation(origin,storage),ranking),chunk),vector)

  private val factsPage=64
  def measure(pieces: PublicationPieces,plan: Plan): Facts = {
    pieces.recheck(plan)
    measure(Iterator.iterate(0L)(_+factsPage).takeWhile(_<plan.count)
      .flatMap(first => pieces.pieces(plan,first.toInt,factsPage,Selection.Whole)))
  }
  def measure(rows: Iterator[Piece]): Facts = rows.foldLeft(Facts(0,0,0,0)) { (result,piece) =>
    val largest=result.largestPieceBytes.max(piece.encodedBytes)
    piece.vector match {
      case VectorBits.Absent => result.copy(largestPieceBytes=largest,absent=result.absent+1)
      case vector =>
        var finite=true; var zero=true
        vector.widened.foreach { value => finite &= java.lang.Float.isFinite(value); zero &= value==0.0f }
        result.copy(largestPieceBytes=largest,nonFinite=result.nonFinite+(if(finite) 0 else 1),zero=result.zero+(if(zero) 1 else 0))
    }
  }
}

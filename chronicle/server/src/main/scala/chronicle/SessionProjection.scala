package chronicle

import chronicle.api.{Chunk, ContentView, Metadata, SearchFilter, SessionInfo}
import java.time.Instant
import java.util.{HexFormat, IdentityHashMap, UUID}
import ponygirls.retrieval.{AttributeFilter, AttributeKey, AttributeValue, ChunkProvenance, InputChunk, InstantAttribute, ProjectionAttribute, SourceAdmission, SourceIds, SourceProjection}

/** Pure preparation from one authoritative snapshot. Installation, hydration and live policy/guard reads are the caller's.
  *
  * Key table (`p.*` only on pieces; `h.*` on both namespaces):
  *   - `p.project`, `p.branch`, `p.tag`: exact raw publication spellings. Tags are the published revision's metadata
  *     tags and the named generation's generated tags, distinct as stored.
  *   - `p.started`: that revision's start, signed microseconds XOR Long.MinValue as 16 lowercase hex digits.
  *   - `h.project`, `h.branch`, `h.tag`, `h.producer`, `h.model`, `h.format`: TextFold comparison values. Tags are
  *     the live head's metadata tags and (only with live consent) the named publication's generated tags, distinct
  *     after folding. Format folds the source format's enum name.
  *   - `h.owner`, `h.yolo-profile`: exact account id and recorded profile name.
  *   - `h.agent`, `h.status`: exact AgentKind and effective ArchiveStatus enum names, including Unscheduled.
  *   - `h.time`: the head's last timestamp, sign-flipped seconds as 16 hex digits followed by nine decimal nanos.
  * Missing optional values emit no pair. The two tag families deliberately differ: folding `p.tag` would change
  * both exact MCP filters and the catalogue's buckets.
  */
private[chronicle] object SessionProjection {
  val piecesNamespace = "chronicle-pieces"
  val headsNamespace = "chronicle-heads"

  final class TextKey(val key: AttributeKey,comparison: String => String) {
    def pair(text: String): ProjectionAttribute = ProjectionAttribute(key,AttributeValue(comparison(text)))
    def equal(text: String): AttributeFilter.Equal = AttributeFilter.Equal(key,AttributeValue(comparison(text)))
  }
  object Keys {
    private def raw(name: String): TextKey = new TextKey(AttributeKey.parse(name),identity)
    private def folded(name: String): TextKey = new TextKey(AttributeKey.parse(name),TextFold.fold)
    val publishedProject = raw("p.project")
    val publishedBranch = raw("p.branch")
    val publishedTag = raw("p.tag")
    val started = AttributeKey.parse("p.started")
    val project = folded("h.project")
    val branch = folded("h.branch")
    val tag = folded("h.tag")
    val producer = folded("h.producer")
    val model = folded("h.model")
    val format = folded("h.format")
    val owner = raw("h.owner")
    val yoloProfile = raw("h.yolo-profile")
    val agent = raw("h.agent")
    val status = raw("h.status")
    val time = AttributeKey.parse("h.time")
  }

  final case class Head(info: SessionInfo,lastTimestamp: Option[Instant],status: ArchiveStatus,indexingAllowed: Boolean,tombstoned: Boolean)
  final case class LineagePin(id: UUID,version: Int)
  /** Metadata is from `revision`, not from the source head or an origin of a carried piece. */
  final case class Publication(generation: UUID,revision: Int,lineage: Option[LineagePin],metadata: Metadata,generatedTags: List[String])
  final case class PieceLocation(origin: UUID,storageOrdinal: Int)
  final case class PiecePin(location: PieceLocation,rankingOrdinal: Option[Int]) {
    /** Within a session at equal score: known search ordinals first, then UUID text. A legacy NULL is not a slot. */
    def tieKey(chunkId: String): (Boolean,Option[Int],String) = (rankingOrdinal.isEmpty,rankingOrdinal,chunkId)
  }
  final case class Piece(pin: PiecePin,chunk: Chunk)
  /** `held` is the named generation's membership, resolved by the caller, including all carried pieces. */
  final case class Installed(publication: Publication,held: Vector[Piece])
  /** `pins` aligns with the port's dense chunk slots in storage order, not ranking order.
    * The view pins the named publication, never an origin's view.
    */
  final case class Pieces(source: SourceProjection,view: ContentView,lineage: Option[LineagePin],pins: Vector[PiecePin])
  final case class Projected(heads: SourceProjection,pieces: Option[Pieces])

  private val pieceProvenance = ChunkProvenance("piece",None,None,None)
  private val headProvenance = ChunkProvenance("metadata",None,None,None)

  def pieceChunk(chunk: Chunk): InputChunk =
    InputChunk.withSegments(chunk.id.toString,chunk.text,pieceProvenance,Vector(chunk.text,chunk.summary,chunk.tags.mkString(" ")))

  /** A tombstone supplies neither shape; the caller must remove any installed projections. Live head rows are kept
    * even with indexing off: the port uses `owners` for consent-gated membership, not for field-only admission.
    */
  def project(head: Head,installed: Option[Installed]): Option[Projected] = Option.unless(head.tombstoned) {
    val info=head.info
    val fields=headAttributes(head,installed.map(_.publication))
    def source(version: String,chunks: List[InputChunk],attributes: Vector[ProjectionAttribute]): SourceProjection =
      SourceProjection(info.id.toString,version,chunks,attributes,Set.empty,eligible=true,archived=false,expiresAt=None,
        owners=Set(info.ownerId),admissionOwner=Some(info.ownerId))
    val headChunks=ArchiveProjection.metadataValues(info.metadata,info.source).zipWithIndex.map { (value,ordinal) =>
      InputChunk.withSegments(ordinal.toString,"",headProvenance,Vector(value))
    }
    val pieces=installed.map { case Installed(publication,held) =>
      Check(held.forall(p => p.chunk.sessionId==info.id && p.pin.location.storageOrdinal>=0) && held.map(_.chunk.id).distinct.size==held.size,
        "internal","invalid pieces of named publication")
      val ordered=held.sortBy(p => (p.pin.location.storageOrdinal,p.chunk.id.toString))
      val projection=source(publication.generation.toString,ordered.iterator.map(p => pieceChunk(p.chunk)).toList,publishedAttributes(publication)++fields)
      Pieces(projection,ContentView(publication.revision,Some(publication.generation)),publication.lineage,ordered.map(_.pin))
    }
    Projected(source(info.revision.toString,headChunks,fields),pieces)
  }

  def publishedAttributes(publication: Publication): Vector[ProjectionAttribute] = {
    val metadata=publication.metadata
    metadata.project.toVector.map(Keys.publishedProject.pair) ++ metadata.gitBranch.map(Keys.publishedBranch.pair) ++
      metadata.startedAt.flatMap(startedValue).map(ProjectionAttribute(Keys.started,_)) ++
      (metadata.tags.iterator++publication.generatedTags).map(Keys.publishedTag.pair).toVector.distinct
  }

  def headAttributes(head: Head,publication: Option[Publication]): Vector[ProjectionAttribute] = {
    val info=head.info
    val metadata=info.metadata
    val generated=if(head.indexingAllowed) publication.toList.flatMap(_.generatedTags) else Nil
    Vector(Keys.owner.pair(info.ownerId),Keys.producer.pair(metadata.producer),Keys.format.pair(info.source.format.toString),
      Keys.agent.pair(AgentKind.classify(info.source).toString),Keys.status.pair(head.status.toString)) ++
      metadata.project.map(Keys.project.pair) ++ metadata.gitBranch.map(Keys.branch.pair) ++ metadata.model.map(Keys.model.pair) ++
      RecordedYoloProfile.fromRootId(info.source.discoveryRootId).map(Keys.yoloProfile.pair) ++
      head.lastTimestamp.map(time => ProjectionAttribute(Keys.time,InstantAttribute.value(time))) ++
      (metadata.tags.iterator++generated).map(Keys.tag.pair).toVector.distinct
  }

  private def startedValue(text: String): Option[AttributeValue] =
    SearchPolicy.microsecond(text).map(micros => AttributeValue(HexFormat.of().toHexDigits(micros ^ Long.MinValue)))

  /** Call at the door's existing filter-validation step, not before its semantic/facet guards. */
  def publishedFilters(filter: SearchFilter): Vector[AttributeFilter] = {
    SearchPolicy.validate(filter)
    def bound(text: String): AttributeValue = startedValue(text).getOrElse(throw DomainError("internal","unplaced validated search bound"))
    val time=Option.when(filter.after.nonEmpty || filter.before.nonEmpty)(
      AttributeFilter.Range(Keys.started,filter.after.map(bound),filter.before.map(bound)))
    filter.tags.iterator.map(Keys.publishedTag.equal).toVector ++ filter.project.map(Keys.publishedProject.equal) ++
      filter.gitBranch.map(Keys.publishedBranch.equal) ++ time
  }

  def headPredicate(predicate: ArchivePredicate): AttributeFilter.Leaf = predicate match {
    case ArchivePredicate.User(value) => Keys.owner.equal(value)
    case ArchivePredicate.Tag(value) => Keys.tag.equal(value)
    case ArchivePredicate.Project(value) => Keys.project.equal(value)
    case ArchivePredicate.Branch(value) => Keys.branch.equal(value)
    case ArchivePredicate.Producer(value) => Keys.producer.equal(value)
    case ArchivePredicate.Model(value) => Keys.model.equal(value)
    case ArchivePredicate.Format(value) => Keys.format.equal(value.toString)
    case ArchivePredicate.YoloProfile(value) => Keys.yoloProfile.equal(value)
    case ArchivePredicate.Agent(value) => Keys.agent.equal(value.toString)
    case ArchivePredicate.Status(value) => Keys.status.equal(value.toString)
    case ArchivePredicate.After(value) => AttributeFilter.Range(Keys.time,Some(InstantAttribute.value(value)),None)
    case ArchivePredicate.Before(value) => InstantAttribute.before(Keys.time,value)
  }

  /** Translate field-only formulas together: a copied routed occurrence shares its output node even across roots,
    * while separately typed equal occurrences stay separate. None is True (no restriction for that root).
    */
  def headFilters(expressions: Vector[ArchiveExpression]): Vector[Option[AttributeFilter.Routed]] = {
    import ArchiveExpression.{And, Field, Not, Or, Text, True}
    val seen=new IdentityHashMap[ArchiveExpression,Option[AttributeFilter]]()
    val never=InstantAttribute.before(Keys.time,Instant.MIN)
    def compile(node: ArchiveExpression): Option[AttributeFilter] = {
      val cached=seen.get(node)
      if(cached!=null) cached
      else {
        val result=node match {
          case True => None
          case Text(_) => throw DomainError("internal","text in archive field filter")
          case Field(predicate) => Some(headPredicate(predicate))
          case Not(inner) => Some(compile(inner).fold[AttributeFilter](never)(AttributeFilter.Not.apply))
          case And(left,right) => (compile(left),compile(right)) match {
            case (Some(a),Some(b)) => Some(AttributeFilter.And(a,b))
            case (a,b) => a.orElse(b)
          }
          case Or(left,right) => (compile(left),compile(right)) match {
            case (Some(a),Some(b)) => Some(AttributeFilter.Or(a,b))
            case _ => None
          }
        }
        seen.put(node,result)
        result
      }
    }
    expressions.map(expression => compile(expression).map(AttributeFilter.Routed.apply))
  }

  /** The caller resolves readable ids and applies SessionScopePolicy.named per producer name before calling this.
    * Neither result is permission to skip earlier reader or corpus guards.
    */
  def among(request: SessionScope,resolved: Set[UUID]): Option[SourceIds] = {
    SessionScopePolicy.validate(request)
    Option.unless(request.isEmpty) {
      SessionScopePolicy.bounded(resolved.size)
      SourceIds.of(resolved.map(_.toString))
    }
  }

  /** The adapters decide same owner/common group and owner enablement from the admission relation, never labels.
    * None means no index query: an empty lexical corpus or unauthorized semantic/hybrid at the door.
    */
  def readerAdmission(reader: String,enabled: Boolean): Option[SourceAdmission.Reader] =
    Option.when(enabled)(SourceAdmission.Reader(reader))
}

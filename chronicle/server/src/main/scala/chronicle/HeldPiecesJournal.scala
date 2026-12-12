package chronicle

import java.util.UUID

/** One payload-free checkpoint per source, independent of ordinary preparation attempts and receipts.
  * The attempt is freshly allocated even when a replacement has the same bytes; sequence is a CAS fence,
  * not a piece count. A step commits its seek and rolling commitments together or neither. */
private[chronicle] object HeldPiecesJournal {
  enum Phase { case Intervals, Content, Attributes, Seal }
  final case class Cursor(session: UUID,attempt: UUID,sequence: Long,phase: Phase)
}

/** Execution port inside a single store unit. No payload travels with a checkpoint. The tag locator is a
  * physical row address plus a hash (PG) or an ordered-map rank (memory), never the tag text. */
private[chronicle] object HeldPiecesWork {
  import HeldPiecesProof.*
  import HeldPiecesJournal.*
  import ponygirls.retrieval.*
  import io.circe.Json
  enum Subject {
    case Absent, SameSpace
    case Bad(generation: UUID,reason: Reason)
    case Ready(binding: Binding,fixed: Vector[ProjectionAttribute],layout: String)
  }
  final case class Row(cursor: Cursor,generation: UUID,basis: String,interval: Long,content: StageProgress,
    pairs: Pairs,tag: String,fixed: Int,done: Boolean,omission: Option[Reason])
  trait View {
    def subject(): Subject
    def checkpoint(): Option[Row]
    def erase(): Unit
    def save(row: Row): Unit
    def intervals(b: Binding,after: Long,limit: Int): Option[Long]
    def pieces(b: Binding,first: Int,limit: Int): Vector[RestorePiece]
    def tags(b: Binding,locator: String,limit: Int): Vector[(ProjectionAttribute,String)]
    def afterTag(b: Binding,after: Option[String],limit: Int): Vector[ProjectionAttribute]
  }
  /** Keep even an internal store borrow from using a recycled JDBC connection or an unlocked archive. */
  def scoped[A](view: View,writing: Boolean)(work: View => A): A = {
    val owner=Thread.currentThread(); var open=true
    def checked[T](f: => T): T = {
      if(!open || Thread.currentThread()!=owner) throw new IllegalStateException("expired proof transaction")
      f
    }
    try work(new View {
      def subject()=checked(view.subject())
      def checkpoint()=checked(view.checkpoint())
      def erase()=checked { require(writing); view.erase() }
      def save(row: Row)=checked { require(writing); view.save(row) }
      def intervals(b: Binding,after: Long,limit: Int)=checked(view.intervals(b,after,limit))
      def pieces(b: Binding,first: Int,limit: Int)=checked(view.pieces(b,first,limit))
      def tags(b: Binding,locator: String,limit: Int)=checked(view.tags(b,locator,limit))
      def afterTag(b: Binding,after: Option[String],limit: Int)=checked(view.afterTag(b,after,limit))
    }) finally open=false
  }
  trait Store {
    def unit[A](session: UUID,writing: Boolean)(work: View => A): A
  }
  final class Invalid(val reason: Reason) extends RuntimeException(null,null,false,false)
  def requireFact(ok: Boolean,reason: Reason): Unit = if(!ok) throw new Invalid(reason)
  def profile(name: String,space: String,descriptor: Json,policy: String,annotation: Json): IndexProfile = {
    val verified=try EmbeddingSpace.verified(space,descriptor) catch { case _: RetrievalError => throw new Invalid(Reason.Profile) }
    val registered=IndexProfileCatalog.contextAware(verified,annotation)
    requireFact(registered.profile==name && policy==registered.policy.toString,Reason.Profile)
    registered
  }
  def piece(b: Binding,chunk: api.Chunk,id: UUID,ordinal: Option[Int],bits: PublicationPieces.VectorBits): RestorePiece = {
    requireFact(chunk.sessionId==b.source.session && chunk.id==id,Reason.Identity)
    val values=bits.widened.map(_.toDouble).toList
    requireFact(values.size==b.profile.embedding.dimensions && values.forall(_.isFinite) && values.exists(_!=0),Reason.Vector)
    RestorePiece(SessionProjection.pieceChunk(chunk),HeldOrdinal.Legacy(ordinal),Some(values))
  }
  def fixed(source: Source,metadata: api.Metadata): Vector[ProjectionAttribute] =
    SessionProjection.publishedAttributes(SessionProjection.Publication(source.generation,source.revision,source.lineage,metadata,Nil)).distinct.sorted(using ProjectionAttribute.ordering)
  val EmptyPairs=Pairs(0,Wire.hash("chronicle-held-pairs-v1"))
  private def hash(parts: String*): String = Wire.hash(Json.arr(parts.map(Json.fromString) *).noSpaces)
  def pairFold(p: Pairs,a: ProjectionAttribute): Pairs = Pairs(Math.incrementExact(p.count),hash(p.digest,a.key.value,a.value.value))
  def fingerprint(b: Binding,fixed: Vector[ProjectionAttribute]): String = {
    val s=b.source; val f=b.fence
    hash(s.session.toString,s.firstRevision.toString,s.owner,s.generation.toString,s.revision.toString,s.revisionBinding.toString,
      s.lineage.toString,b.profile.profile,SearchUnits.profile(b.profile).id,b.form.toString,b.rule.name,b.rule.revision.toString,b.rule.specSha256,b.count.toString,f.enabled.toString,
      f.target.map(_.profile).getOrElse(""),f.target.map(_.epoch).toString,f.consent.toString,f.deployment,f.incarnation.toString,
      f.expected.fold("")(_.pin.version),f.expected.fold("")(_.pin.id),f.expected.fold("")(_.metadataRevision),fixed.foldLeft(EmptyPairs)(pairFold).digest)
  }
  def seal(b: Binding,r: Row): Seal = {
    requireFact(r.done && r.cursor.phase==Phase.Seal && r.omission.isEmpty && r.content.next==b.count,Reason.Coverage)
    val s=b.source; val target=s.session.toString
    // A lifetime is the session and its immutable birth binding in the legacy namespace. It has only one
    // live epoch: a recreation has another source key. The target's epoch never authenticates the legacy side.
    val mode: ManifestMode.Vectors=ManifestMode.Vectors(SearchUnits.profile(b.profile),b.form)
    val version=s"${s.generation}.${r.content.digest}"
    val owners=Set(s.owner); val admission=Some(s.owner)
    val held=HeldPublication("chronicle-legacy-publications",s"$target/${s.firstRevision}",Incarnation(0L,true),
      ManifestPin(s.generation.toString,hash(s.generation.toString,s.revisionBinding.toString,s.lineage.toString,b.profile.profile)),owners,admission,b.rule,mode,b.count,r.content.digest)
    val check=r.cursor.attempt.toString
    val life=b.fence.incarnation.copy(live=true)
    val description=DescriptionToken(SessionProjection.piecesNamespace,target,life,s"held/$check/${r.pairs.digest}")
    val spec=StageSpec(target,life,version,b.fence.expected,ManifestAuthority(s"held/$check",None),b.rule,mode,b.count,
      description,owners,admission,None,r.content.digest,None)
    Seal(r.cursor.attempt,b,r.pairs,RestoreSpec(spec,held,check))
  }
}

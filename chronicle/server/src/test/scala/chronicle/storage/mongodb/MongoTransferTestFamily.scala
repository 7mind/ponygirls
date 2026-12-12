package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{IndexProfileCatalog, Wire}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import com.mongodb.client.model.Filters
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.EmbeddingSpace

/** Test-only, one registered space and its context-aware profiles. The product materializer is the
  * real Registry.registering, and exports read the product documents, never a copy of the input frame. */
private[mongodb] final class MongoTransferTestFamily(runBounds: Bounds) extends MongoTransferKindSeam {
  import MongoTransferKindSeam.*
  val family = FamilyOrder.Registry
  val kinds = Set(Kind.Profile,Kind.Space)
  val collections = Vector(Registry.spaces,Registry.profiles)
  private def bad(k: Kind): Nothing = throw TransferFailure(Refusal.InvalidRecord,Some(k))
  private def representation(v: Value): BsonDocument = v match {
    case Value.SemanticJson(json) => Doc("text" -> Doc.text(json.noSpaces))
    case Value.Blocked(ValueForm.SemanticJson,r) => Doc("n" -> Doc.long(r.length),"hash" -> Doc.bytes(r.sha256.bytes.toArray))
    case _ => throw TransferFailure(Refusal.InvalidBytes)
  }
  def stage(row: Record): NativeRow = row match {
    case s: Record.Space => NativeRow(Doc("id" -> Doc.text(s.id),"width" -> Doc.int(s.width),"desc" -> representation(s.descriptor)), Vector("space" -> s.id))
    case p: Record.Profile => NativeRow(Doc("id" -> Doc.text(p.id),"space" -> Doc.text(p.space),"policy" -> Doc.text(p.policy),"desc" -> representation(p.descriptor)),
      Vector("descriptor" -> (p.space + ":" + (p.descriptor match {
        case Value.SemanticJson(j) => Digest.hash(canonicalJson(j)).hex
        case Value.Blocked(_, ref) => ref.sha256.hex
        case _ => bad(p.kind)
      }))))
    case _ => bad(row.kind)
  }
  def restore(kind: Kind, native: BsonDocument): Record = {
    val in = Stored("test-stage",native); val d = in.nested("desc")
    val v = if (d.document.containsKey("n")) Value.Blocked(ValueForm.SemanticJson,ValueRef(d.long("n"),Digest(d.bytes("hash").toVector)))
      else Value.SemanticJson(Wire.parse(d.text("text")))
    kind match {
      case Kind.Space => Record.Space(in.text("id"),in.int("width"),v)
      case Kind.Profile => Record.Profile(in.text("id"),in.text("space"),in.text("policy"),v)
      case _ => bad(kind)
    }
  }
  private def admitDatum(row: Record, ref: ValueRef, bounds: Bounds): Unit = MongoTransferStage.limited(ref.length <= bounds.bytes / 3,key(row))
  def cost(row: Record, source: FrozenRecord): IO[Cost] = IO {
    val size = MongoTransferStage.size(stage(row).document) + values(row).collect { case (_,Value.Blocked(_,ref)) => admitDatum(row,ref,runBounds); ref.length }.sum + 256L
    Cost(1L,1L,size,size)
  }
  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    row match {
      case s: Record.Space =>
        val desc = s.descriptor.asInstanceOf[Value.SemanticJson].json
        if (EmbeddingSpace.verified(s.id,desc).dimensions != s.width) bad(s.kind)
      case p: Record.Profile =>
        val stored = stage.get(Link.Exact(Key(Kind.Space,Vector(Part.Text(p.space))))).get.asInstanceOf[Record.Space]
        val space = EmbeddingSpace.verified(p.space,stored.descriptor.asInstanceOf[Value.SemanticJson].json)
        val j = resolved(p,stage); val actual = IndexProfileCatalog.contextAware(space,j)
        if (actual.profile != p.id || actual.policy.toString != p.policy) bad(p.kind)
      case _ => bad(row.kind)
    }
    None
  }
  /** This fixture models a deployment with one required embedding space for a laid-out archive. The
    * requirement comes from the authority singleton and declaration, not from an observed registry row. */
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    val expected = stage.get(Link.Exact(key(Record.Epochs(0,0)))).map { _ =>
      val space = chronicle.EmbeddingSpaceDescriptor.from(chronicle.Fixtures.config().embedding)
      Key(Kind.Space,Vector(Part.Text(space.id)))
    }
    // The declaration contributes exactly one expected child. Resume strictly after the matched
    // child to prove exhaustion of BOTH streams, even if a different space sorts later.
    val previous = position.map(token => Key(Kind.Space,Vector(Part.Text(new String(token.toArray,UTF_8)))))
    val actual = stage.next(Kind.Space,Vector.empty,previous).map(key)
    cover(CoverageStep(Kind.Space,previous,expected.filter(_ => previous.isEmpty),actual)).map(k => utf8(k.parts.head.asInstanceOf[Part.Text].value))
  }
  private def resolved(p: Record.Profile, view: StageView): Json = p.descriptor match {
    case Value.SemanticJson(j) => j
    case Value.Blocked(_,ref) =>
      admitDatum(p,ref,view.bounds)
      val bytes = MongoTransferBlocks.windows(obligations(view.binding,p).head,view).flatten.toArray
      Wire.parse(new String(bytes,UTF_8))
    case _ => bad(p.kind)
  }
  def promote(unit: WriteUnit, view: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val (profile, dest) = row match {
      case s: Record.Space =>
        val space = EmbeddingSpace.verified(s.id,s.descriptor.asInstanceOf[Value.SemanticJson].json)
        IndexProfileCatalog.contextAware(space,Json.Null) -> Registry.spaces
      case p: Record.Profile =>
        val spaceDoc = Registry.spaces.in(unit).get(p.space).get
        val space = EmbeddingSpace.verified(p.space,Wire.parse(Stored(Registry.spaces.name,spaceDoc).text("descriptor")))
        val json = resolved(p,view)
        val profile = IndexProfileCatalog.contextAware(space,json)
        if (profile.profile != p.id || profile.policy.toString != p.policy) bad(p.kind)
        profile -> Registry.profiles
      case _ => bad(row.kind)
    }
    Registry.registering(unit,List(profile)).filter(_._1 == dest).foreach((c,d) => c.in(unit).insert(d))
    Promotion(None,Vector.empty)
  }
  private def value(json: Json): Value = {
    val bytes = canonicalJson(json)
    if (bytes.size <= BlockBytes) Value.SemanticJson(json) else Value.Blocked(ValueForm.SemanticJson,ValueRef(bytes.size,Digest.hash(bytes)))
  }
  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    val c = if (kind == Kind.Space) Registry.spaces else Registry.profiles
    val q = after.fold(Query.all) { cursor => cursor.position match {
      case CursorPosition.Keyset(Key(_,Vector(Part.Text(id)))) => Query(Filters.gt("_id",id))
      case _ => bad(kind)
    } }
    val rows = c.in(unit).first(q.sorted(StoredKeys.ascending)).toVector.map { doc =>
      val in = Stored(c.name,doc); val json = Wire.parse(in.text("descriptor"))
      if (kind == Kind.Space) Record.Space(in.id,EmbeddingSpace.verified(in.id,json).dimensions,value(json))
      else { val p = Registry.get(unit,in.id).get; Record.Profile(p.profile,p.space,p.policy,value(p.descriptor)) }
    }
    Page(rows,rows.lastOption.map(r => Cursor(kind,at.snapshot,CursorPosition.Keyset(key(r)))))
  }
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = {
    val id = o.parent.parts.head.asInstanceOf[Part.Text].value
    val json = Registry.get(unit,id).get.descriptor
    canonicalJson(json).slice(offset.toInt,(offset + BlockBytes).toInt)
  }
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds) = None
}

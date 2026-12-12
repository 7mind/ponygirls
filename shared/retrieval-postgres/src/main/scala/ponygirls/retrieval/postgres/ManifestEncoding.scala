package ponygirls.retrieval.postgres

import io.circe.Json
import io.circe.parser.parse
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.ResultSet
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.RuleId

private[postgres] object ManifestEncoding {
  import Jdbc.*

  val PageRows = 1024
  val CarryRows = 16*PageRows
  val CarryLeaves = 128
  val PageBytes = 8*1024*1024L
  val HeaderBytes = 256*1024L
  val ChunkIdBytes = 1024
  val RowFramingBytes = 128L
  val MaxOwners = 256

  def check(ok: Boolean,code: String,message: String): Unit = RetrievalChecks(ok,code,message)
  def capacity(ok: Boolean): Unit = if(!ok) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
  def incomplete: Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)
  def stale: Nothing = throw RetrievalError("stale-claim","manifest fence is no longer current")
  def conflict: Nothing = throw RetrievalError("conflict","manifest expectation changed")
  def unsealed(): Nothing = throw RetrievalError("incomplete-generation","manifest coverage, digest or vectors are incomplete")
  def opaque(value: String): Unit = {
    check(value.nonEmpty,"invalid","empty manifest identity"); RetrievalChecks.encodable(value)
  }
  def source(value: String): String = { SourceAdmission.checkKey(value); key(value) }
  def validFence(fence: Incarnation,live: Boolean): Unit =
    check(fence.epoch>=0 && fence.live==live,"invalid","invalid manifest incarnation fence")
  // Generated IDs are nonempty PostgreSQL text. NUL is legal on the port but cannot name one.
  def lookupId(value: String): String = if(value.contains('\u0000')) "" else value
  def partId(token: String,first: Int): String = UUID.nameUUIDFromBytes(bytes(s"$token:$first")).toString
  def validatePin(value: ManifestPin): Unit = { opaque(value.version); opaque(value.id) }
  def validateHead(value: ManifestHead): Unit = { validatePin(value.pin); opaque(value.metadataRevision) }
  def validateOwners(value: Set[String]): Unit = { value.foreach(SourceAdmission.checkKey); capacity(value.size<=MaxOwners) }
  def validateDescription(value: ManifestDescription): ManifestDescription = {
    value.audience.foreach(RetrievalChecks.encodable); value.expiresAt.foreach(EpochSeconds.check)
    value.copy(attributes=ProjectionAttribute.canonical(value.attributes))
  }

  private def str(s: String): Json = Json.fromString(s)
  private def int(n: Int): Json = Json.fromInt(n)
  private def bool(v: Boolean): Json = Json.fromBoolean(v)
  private def opt[A](a: Option[A])(f: A => Json): Json = a.fold(Json.Null)(f)
  private def strings(values: Set[String]): Json = Json.arr(values.toVector.sorted.map(str)*)
  private def string(value: Json): String = value.asString.get
  private def set(value: Json): Set[String] = array(value).map(string).toSet
  private def array(value: Json): Vector[Json] = value.asArray.get
  private def number(value: Json): Int = value.asNumber.flatMap(_.toInt).get
  private def flag(value: Json): Boolean = value.asBoolean.get
  private def some[A](value: Json)(f: Json => A): Option[A] = Option.unless(value.isNull)(f(value))
  private def fence(i: Incarnation): Json = Json.fromLong(i.epoch)
  private def life(j: Json): Incarnation = Incarnation(j.asNumber.flatMap(_.toLong).get,true)
  private def pin(p: ManifestPin): Json = Json.arr(str(p.version),str(p.id))
  private def head(h: ManifestHead): Json = Json.arr(pin(h.pin),str(h.metadataRevision))
  private def readPin(value: Json): ManifestPin = { val p=array(value); ManifestPin(string(p(0)),string(p(1))) }
  private def readHead(value: Json): ManifestHead = {
    val a=array(value); ManifestHead(readPin(a(0)),string(a(1)))
  }
  private def root(t: DescriptionToken): Json = Json.arr(str(t.namespace),str(t.source),fence(t.incarnation),str(t.request))
  private def rootToken(j: Json): DescriptionToken = {
    val a=array(j); DescriptionToken(string(a(0)),string(a(1)),life(a(2)),string(a(3)))
  }
  private def token(t: StageToken): Json = Json.arr(str(t.namespace),str(t.source),fence(t.incarnation),str(t.version),str(t.id))
  private def stageToken(j: Json): StageToken = {
    val a=array(j); StageToken(string(a(0)),string(a(1)),life(a(2)),string(a(3)),string(a(4)))
  }
  private def mode(m: ManifestMode): Json = m match {
    case ManifestMode.WordsOnly => Json.Null
    case ManifestMode.Vectors(p,f) => Json.arr(p.space.json,str(p.policy),str(f.toString))
  }
  private def readMode(m: Json): ManifestMode = if(m.isNull) ManifestMode.WordsOnly else {
    val a=array(m); val s=EmbeddingSpace.verified(RetrievalChecks.hash(a(0).noSpaces),a(0))
    ManifestMode.Vectors(RetrievalProfile(s,string(a(1))),ManifestVectorForm.valueOf(string(a(2))))
  }
  def binding(s: StageSpec): Json = Json.arr(str(s.version),str(s.rule.name),int(s.rule.revision),str(s.rule.specSha256),
    mode(s.mode),int(s.chunkCount),str(s.contentDigest),strings(s.owners),opt(s.admissionOwner)(str))
  def stage(s: StageSpec): Json = Json.arr((Vector(binding(s),str(s.source),fence(s.incarnation),opt(s.expected)(head),
    str(s.authority.build),opt(s.authority.claim)(str),root(s.description),opt(s.replaces)(token))++s.parent.map(pin))*)
  def readStage(data: Array[Byte]): StageSpec = {
    val a=array(json(data)); val b=array(a(0))
    StageSpec(string(a(1)),life(a(2)),string(b(0)),some(a(3))(readHead),ManifestAuthority(string(a(4)),some(a(5))(string)),
      RuleId(string(b(1)),number(b(2)),string(b(3))),readMode(b(4)),number(b(5)),rootToken(a(6)),set(b(7)),some(b(8))(string),
      a.lift(8).map(readPin),string(b(6)),some(a(7))(stageToken))
  }
  def held(h: HeldPublication): Json = Json.arr(str(h.namespace),str(h.source),fence(h.incarnation),pin(h.pin),strings(h.owners),
    opt(h.admissionOwner)(str),str(h.rule.name),int(h.rule.revision),str(h.rule.specSha256),mode(h.vectors),int(h.chunkCount),str(h.contentDigest))
  def restoreBinding(s: RestoreSpec): Json = Json.arr(held(s.held),str(s.checkpoint))
  def readRestore(data: Array[Byte],target: StageSpec): RestoreSpec = {
    val a=array(json(data)); val h=array(a(0))
    val vectors=readMode(h(9)) match {
      case v: ManifestMode.Vectors => v
      case _ => throw new IllegalStateException("missing stored held vector binding")
    }
    RestoreSpec(target,HeldPublication(string(h(0)),string(h(1)),life(h(2)),readPin(h(3)),set(h(4)),some(h(5))(string),
      RuleId(string(h(6)),number(h(7)),string(h(8))),vectors,number(h(10)),string(h(11))),string(a(1)))
  }
  def storedMode(s: StageSpec,restore: Option[RestoreSpec]): ManifestMode = restore.fold(s.mode)(_.held.vectors)
  def description(s: DescriptionSpec): Json = {
    val target=s.target match {
      case DescriptionTarget.Refresh(h) => Json.arr(head(h))
      case DescriptionTarget.Install(v,h,owners) => Json.arr(str(v),opt(h)(head),strings(owners))
    }
    val h=s.header
    Json.arr(str(s.source),fence(s.incarnation),target,str(s.request),strings(h.audience),bool(h.eligible),bool(h.archived),
      opt(h.expiresAt)(x => Json.fromBigDecimal(x.value)),int(s.pairCount))
  }
  def readDescription(data: Array[Byte]): DescriptionSpec = {
    val a=array(json(data)); val t=array(a(2)); val target=if(t.size==1) DescriptionTarget.Refresh(readHead(t(0)))
      else DescriptionTarget.Install(string(t(0)),some(t(1))(readHead),set(t(2)))
    DescriptionSpec(string(a(0)),life(a(1)),target,string(a(3)),ManifestDescription(Vector.empty,set(a(4)),flag(a(5)),flag(a(6)),
      some(a(7))(x => EpochSeconds(x.asNumber.flatMap(_.toBigDecimal).get))),number(a(8)))
  }
  private def json(data: Array[Byte]): Json = parse(UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString)
    .fold(_ => throw new IllegalStateException("invalid stored manifest encoding"),identity)
  def encode(j: Json): Array[Byte] = bytes(j.noSpaces)
  def header(j: Json): Array[Byte] = { val data=encode(j); capacity(data.length<=HeaderBytes); data }
  def audience(value: Set[String]): String = value.iterator.map(s => if(s.isEmpty) "~" else key(s)).toList.sorted.mkString(",")
  def expiry(value: Option[EpochSeconds]): String = value.fold("")(_.value.bigDecimal.toPlainString)
  def offered(v: Option[List[Double]]): Array[Byte] = {
    val b=ByteBuffer.allocate(v.fold(0)(_.size*java.lang.Double.BYTES))
    v.foreach(_.foreach(x => b.putLong(java.lang.Double.doubleToRawLongBits(x))))
    b.array()
  }
  def vector(mode: ManifestMode,value: List[Double]): List[Double] = mode match {
    case ManifestMode.WordsOnly => throw RetrievalError("invalid","words-only parts cannot contain vectors")
    case ManifestMode.Vectors(p,f) =>
      ponygirls.retrieval.Vectors.validate(value,p.space.dimensions)
      val rounded=value.map(_.toFloat.toDouble)
      check(f==ManifestVectorForm.Float32 || value.forall(x => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble==x),
        "invalid","manifest half components must be exact widened half values")
      rounded
  }
  // pgvector's binary send format is int16 dimensions, int16 reserved, then IEEE binary32 in network order.
  val VectorFramingBytes = 2*java.lang.Short.BYTES
  def readVector(r: ResultSet): Option[List[Double]] = Option(r.getBytes("embedding")).map { encoded =>
    val b=ByteBuffer.wrap(encoded)
    if(encoded.length<VectorFramingBytes) incomplete
    val n=b.getShort().toInt
    if(b.getShort()!=0 || n<=0 || encoded.length!=VectorFramingBytes+n*java.lang.Float.BYTES) incomplete
    List.fill(n)(b.getFloat().toDouble)
  }
  def ordinal(r: ResultSet): HeldOrdinal = if(r.getBoolean("legacy_tie"))
    HeldOrdinal.Legacy(Option(r.getObject("tie_ordinal",classOf[java.lang.Integer])).map(_.intValue()))
  else HeldOrdinal.Dense
  /** String compares UTF-16 code units: supplementary characters sort before BMP U+E000..U+FFFF.
    * In valid UTF-8 only those BMP characters start with EE/EF. Move those two lead bytes above F4, preserving
    * their internal order and every other byte. Hex separators make the substitutions byte-aligned, even for NUL IDs. */
  def chunkTieKey(encoded: String): String = {
    val raw=s"decode(translate($encoded,'-_','+/')||repeat('=',(4-length($encoded)%4)%4),'base64')"
    val aligned=s"regexp_replace(encode($raw,'hex'),'(.{2})',E':\\\\1','g')"
    val shifted=s"translate(replace(replace($aligned,':ee',':f5'),':ef',':f6'),':','')"
    s"CASE WHEN position(decode('ee','hex') IN $raw)>0 OR position(decode('ef','hex') IN $raw)>0 THEN decode($shifted,'hex') ELSE $raw END"
  }
  def provenance(value: ChunkProvenance): Array[Byte] = encode(Json.arr(str(value.field),opt(value.pointer)(str),opt(value.start)(int),opt(value.end)(int)))
  def chunk(r: ResultSet): InputChunk = {
    val p=array(json(r.getBytes("provenance")))
    InputChunk.withSegments(unkey(r.getString("chunk_id")),UTF_8.newDecoder().decode(ByteBuffer.wrap(r.getBytes("body"))).toString,
      ChunkProvenance(string(p(0)),some(p(1))(string),some(p(2))(number),some(p(3))(number)),LexicalColumns.readSegments(r.getBytes("segments")))
  }
  def rowBytes(value: Value): Long = value match {
    case b: Array[Byte] => b.length.toLong
    case s: String => bytes(s).length.toLong
    case BytesArray(a) => a.iterator.map(_.length.toLong+4).sum
    case Ints(a) => a.size.toLong*4
    case Longs(a) => a.size.toLong*8
    case VectorText(v) => v.length.toLong
    case _ => 32L
  }
  def pairRowBytes(value: ProjectionAttribute): Long = RowFramingBytes+value.key.value.length+bytes(value.value.value).length
  def pair(r: ResultSet): ProjectionAttribute = ProjectionAttribute(AttributeKey.parse(r.getString("key")),
    AttributeValue(UTF_8.newDecoder().decode(ByteBuffer.wrap(r.getBytes("value"))).toString))
}

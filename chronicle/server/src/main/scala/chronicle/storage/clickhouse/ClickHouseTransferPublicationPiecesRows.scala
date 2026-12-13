package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ReadBudget, Wire}
import chronicle.api.Chunk
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.{Decoder, Encoder, Json}
import java.util.UUID
import ponygirls.clickhouse.{StagedRow, StagedValue}

private[clickhouse] object ClickHouseTransferPublicationPiecesRows {
  import ClickHouseTransferArchiveValues.{canonicalSize, check, checked, refuse}
  import ClickHouseTransferKindSeam.{FrozenRecord, NativeRow, StageView}
  import ClickHouseTransferRegistryBlocks.{syntax, text as utf8Text}

  val kinds = Set(Logical.Piece, Logical.PieceLink)
  private val PayloadBytes = 2L * BlockBytes
  def linkKey(p: Record.Piece): Key = Key(Logical.PieceLink, Vector(Part.Id(p.id.origin), Part.Id(p.id.id)))

  private def bits(k: Key, vector: VectorBits): Vector[Float] = vector match {
    case VectorBits.Absent => Vector.empty
    case VectorBits.Present(width, words) =>
      check(k, width == words.size && width > 0 && width <= ponygirls.retrieval.Vectors.maxDimensions)
      val floats = words.map(java.lang.Float.intBitsToFloat)
      check(k, floats.forall(java.lang.Float.isFinite), Refusal.InvalidBytes)
      floats
  }
  def vector(p: Record.Piece): Option[StagedRow] = Option.when(p.vector != VectorBits.Absent) {
    StagedRow(p.id.ordinal.toLong, List(StagedValue.Vector(bits(key(p), p.vector))))
  }
  def weight(p: Record.Piece): Long = p.payload match {
    case Value.SemanticJson(j) => canonicalSize(key(p), j, BlockBytes)
    case Value.Blocked(ValueForm.SemanticJson, ref) =>
      check(key(p), ref.length > BlockBytes, Refusal.InvalidBytes)
      check(key(p), ref.length <= PayloadBytes, Refusal.Limit)
      ref.length
    case _ => refuse(key(p), Refusal.InvalidBytes)
  }
  private def encodeBits(v: VectorBits): Json = v match {
    case VectorBits.Absent => Json.Null
    case VectorBits.Present(_, words) => Encoder[Vector[Int]].apply(words)
  }
  private def posting(e: PostingEvidence): Json = Json.arr(Json.fromString(e.owner), Encoder[UUID].apply(e.session),
    Json.fromLong(e.terms), Json.fromLong(e.occurrences), Json.fromString(e.digest.hex))
  def stage(row: Record): NativeRow = {
    val k = key(row)
    def uid(id: UUID): Json = Encoder[UUID].apply(id)
    val doc = row match {
      case p: Record.Piece =>
        weight(p); bits(k, p.vector)
        val v = p.payload match {
          case Value.SemanticJson(j) => Json.arr(j)
          case Value.Blocked(_, ref) => Json.arr(Json.fromLong(ref.length), Json.fromString(ref.sha256.hex))
          case _ => refuse(k, Refusal.InvalidBytes)
        }
        val l = p.legacySearch.fold(Json.Null) { old =>
          check(k, old.postings.origin == IndexSubject.Publication(p.id.origin) && old.postings.chunk == p.id.id.toString, Refusal.InvalidPosting)
          bits(k, old.vector)
          Json.arr(Encoder[Option[Int]].apply(old.rank), encodeBits(old.vector), posting(old.postings))
        }
        Json.arr(uid(p.id.origin), Json.fromInt(p.id.ordinal), uid(p.id.id), v, encodeBits(p.vector), l)
      case l: Record.PieceLink =>
        check(k, l.position >= 0 && l.passageOrdinal >= 0, Refusal.InvalidDensity)
        Json.arr(uid(l.origin), uid(l.id), Json.fromInt(l.position), Json.fromInt(l.passageOrdinal))
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    NativeRow(doc, Vector.empty)
  }

  def restore(kind: Logical, native: Json): Record = {
    val empty = Key(kind, Vector.empty)
    def get[A: Decoder](j: Json): A = j.as[A].getOrElse(refuse(empty, Refusal.InvalidRecord))
    def arr(j: Json): Vector[Json] = j.asArray.getOrElse(refuse(empty, Refusal.InvalidRecord))
    def decodeBits(j: Json): VectorBits = if (j.isNull) VectorBits.Absent else {
      val words = get[Vector[Int]](j)
      VectorBits.Present(words.size, words)
    }
    val row = (kind, arr(native)) match {
      case (Logical.Piece, Vector(o, n, p, v, b, l)) =>
        val id = PieceId(get[UUID](o), get[Int](n), get[UUID](p))
        val value = arr(v) match {
          case Vector(j) => Value.SemanticJson(j)
          case Vector(n, h) => Value.Blocked(ValueForm.SemanticJson, ValueRef(get[Long](n), checked(empty, Refusal.InvalidBytes)(Digest.parse(get[String](h)))))
          case _ => refuse(empty, Refusal.InvalidBytes)
        }
        val legacy = Option.when(!l.isNull) {
          arr(l) match {
            case Vector(rank, vector, evidence) => arr(evidence) match {
              case Vector(owner, session, terms, count, hash) => LegacySearch(get[Option[Int]](rank), decodeBits(vector),
                PostingEvidence(get[String](owner), get[UUID](session), IndexSubject.Publication(id.origin), id.id.toString,
                  get[Long](terms), get[Long](count), checked(empty, Refusal.InvalidPosting)(Digest.parse(get[String](hash)))))
              case _ => refuse(empty, Refusal.InvalidPosting)
            }
            case _ => refuse(empty, Refusal.InvalidPosting)
          }
        }
        Record.Piece(id, value, decodeBits(b), legacy)
      case (Logical.PieceLink, Vector(o, p, n, passage)) => Record.PieceLink(get[UUID](o), get[UUID](p), get[Int](n), get[Int](passage))
      case _ => refuse(empty, Refusal.InvalidRecord)
    }
    check(key(row), stage(row).document == native, Refusal.InvalidBytes)
    row
  }

  private final class Payload(p: Record.Piece, ref: ValueRef) {
    val keyOf = key(p)
    private val hash = new ByteCheck(ref)
    private val out = new Array[Byte](ref.length.toInt)
    def add(block: Record.ValueBlock): Unit = {
      check(keyOf, (block.parent, block.field, block.offset) == ((keyOf, ValueField.Payload, hash.offset)), Refusal.InvalidBytes)
      checked(keyOf, Refusal.InvalidBytes)(hash.block(block.offset, block.bytes))
      block.bytes.copyToArray(out, block.offset.toInt)
    }
    def value: Json = {
      checked(keyOf, Refusal.InvalidBytes)(hash.finish())
      val j = parse(keyOf, utf8Text(out.toVector, keyOf))
      canonicalSize(keyOf, j, PayloadBytes)
      check(keyOf, canonicalJson(j) == out.toVector, Refusal.InvalidBytes)
      j
    }
  }
  private def parse(k: Key, raw: String): Json = {
    syntax(raw, k)
    io.circe.parser.parse(raw).getOrElse(refuse(k, Refusal.InvalidBytes))
  }
  def frozen(p: Record.Piece, in: FrozenRecord): IO[Json] = IO.defer {
    weight(p)
    p.payload match {
      case Value.SemanticJson(j) => IO.pure(j)
      case Value.Blocked(_, ref) =>
        val payload = new Payload(p, ref)
        (0L until ref.length by BlockBytes.toLong).iterator.toVector.traverse_(o => in.block(ValueField.Payload, o).map(payload.add)).map(_ => payload.value)
      case _ => refuse(key(p), Refusal.InvalidBytes)
    }
  }
  def staged(p: Record.Piece, in: StageView): Json = {
    weight(p)
    p.payload match {
      case Value.SemanticJson(j) => j
      case Value.Blocked(_, ref) =>
        val payload = new Payload(p, ref)
        (0L until ref.length by BlockBytes.toLong).foreach(o => payload.add(in.block(key(p), ValueField.Payload, o)))
        payload.value
      case _ => refuse(key(p), Refusal.InvalidBytes)
    }
  }

  def chunk(k: Key, id: UUID, session: UUID, json: Json): Chunk = {
    val c = checked(k, Refusal.InvalidBytes)(Wire.decode(Chunk.codecJson, json))
    check(k, c.id == id && c.sessionId == session && c.spans.size == 1, Refusal.MissingLink)
    check(k, canonicalJson(Wire.encode(Chunk.codecJson, c)) == canonicalJson(json), Refusal.InvalidBytes)
    c
  }
  def insertion(ordinal: Int, json: Json, c: Chunk, passage: Int, message: Int): StagedRow = {
    def t(s: String) = StagedValue.Text(s)
    StagedRow(ordinal, List(t(json.noSpaces), t(Generations.words(c)), t(ReadBudget.bytes(Json.obj("value" -> json)).toString), t(s"$passage $message")))
  }
  def evidence(k: Key, id: PieceId, owner: String, session: UUID, native: String): PostingEvidence = {
    val terms = if (native.isEmpty) Vector.empty else native.split(" ", -1).toVector
    check(k, terms.forall(_.nonEmpty), Refusal.InvalidPosting)
    val counts = terms.groupMapReduce(identity)(_ => 1L)(_ + _).iterator.map(CountedWord.apply).toVector
    PostingEvidence.fromWords(owner, session, IndexSubject.Publication(id.origin), id.id.toString, counts)
  }

  final case class Product(piece: Record.Piece, link: Record.PieceLink, message: Int, chunk: Chunk, windows: Bytes)
  def product(k: Key, origin: UUID, session: UUID, owner: String, ordinal: Int, raw: String, words: String, cost: String,
    link: String, vector: VectorBits): Product = {
    val json = parse(k, raw)
    canonicalSize(k, json, PayloadBytes)
    val id = json.hcursor.get[UUID]("id").getOrElse(refuse(k, Refusal.InvalidBytes))
    val pkey = key(Record.Piece(PieceId(origin, ordinal, id), Value.SemanticJson(json), VectorBits.Absent, None))
    val c = chunk(pkey, id, session, json)
    check(pkey, ReadBudget.bytes(Json.obj("value" -> json)).toString == cost, Refusal.InvalidBytes)
    val (passage, message) = link.split(" ", -1).toList match {
      case p :: m :: Nil => (p.toIntOption.getOrElse(refuse(pkey, Refusal.MissingLink)), m.toIntOption.getOrElse(refuse(pkey, Refusal.MissingLink)))
      case _ => refuse(pkey, Refusal.MissingLink)
    }
    check(pkey, passage >= 0 && message >= 0 && link == s"$passage $message", Refusal.MissingLink)
    val bytes = canonicalJson(json)
    val blocked = bytes.size > BlockBytes
    val value = if (blocked) Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes))) else Value.SemanticJson(json)
    val identity = PieceId(origin, ordinal, id)
    val legacy = Option.when(vector != VectorBits.Absent)(LegacySearch(Some(ordinal), vector, evidence(pkey, identity, owner, session, words)))
    Product(Record.Piece(identity, value, vector, legacy), Record.PieceLink(origin, id, ordinal, passage), message, c,
      if (blocked) bytes else Vector.empty)
  }
}

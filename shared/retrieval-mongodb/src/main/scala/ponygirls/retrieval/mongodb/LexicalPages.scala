package ponygirls.retrieval.mongodb

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import org.bson.BsonBinary
import ponygirls.mongodb.{MongoFailure, Stored}
import ponygirls.retrieval.lexical.{LexDoc, LexicalRule, Position, Posting, Term}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** A length-delimited UTF-8 dictionary with unsigned variable-length integers. Within a stream, store segment
  * deltas and (within each segment) ordinal deltas; identical streams need only one position list. */
private[mongodb] object LexicalPages {
  val Analysis = "analysis"
  val Segments = "segments"
  val KeysField = "keys"
  private val SameStream = 0
  private val SeparateStream = 1
  private val Continuation = 0x80
  private val LowBits = Continuation - 1
  private val Shift = 7
  private val MaxShift = 56

  private final class Writer(bound: Int) {
    private val out = new ByteArrayOutputStream()
    private def reserve(n: Int): Unit =
      if (n > bound - out.size()) throw StorageFailure(StorageFailureClass.UnitTooLarge, None)
    def natural(n: Long): Unit = {
      var left = n
      while (left > LowBits) { reserve(1); out.write(((left & LowBits) | Continuation).toInt); left >>>= Shift }
      reserve(1); out.write(left.toInt)
    }
    def text(s: String): Unit = {
      val bytes = s.getBytes(UTF_8)
      natural(bytes.length); reserve(bytes.length); out.writeBytes(bytes)
    }
    def positions(values: Vector[Position]): Unit = {
      natural(values.size)
      var (segment, ordinal) = (0, 0)
      values.foreach { value =>
        natural(value.segment - segment)
        natural(if (value.segment == segment) value.ordinal - ordinal else value.ordinal)
        segment = value.segment; ordinal = value.ordinal
      }
    }
    def bytes: Array[Byte] = out.toByteArray
  }
  private final class Reader(parts: Iterator[Array[Byte]], name: String) {
    private val bytes = parts.flatMap(_.iterator)
    private def bad = MongoFailure.stored(MongoRetrieval.Chunks, name)
    private def byte(): Int = if (bytes.hasNext) bytes.next() & 0xff else throw bad
    def wide(): Long = {
      var (n, shift, next) = (0L, 0, byte())
      while (shift < MaxShift && (next & Continuation) != 0) {
        n |= (next & LowBits).toLong << shift; shift += Shift; next = byte()
      }
      if ((next & Continuation) != 0) throw bad
      n | (next.toLong << shift)
    }
    def natural(): Int = Math.toIntExact(wide())
    def text(): String = {
      val count = natural()
      val data = bytes.take(count).toArray
      if (data.length != count) throw bad
      UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString
    }
    def many[A](read: => A): Vector[A] = {
      val count = natural()
      val result = Vector.newBuilder[A]
      var i = 0
      while (i < count && bytes.hasNext) { result += read; i += 1 }
      if (i != count) throw bad
      result.result()
    }
    def positions(): Vector[Position] = {
      var (segment, ordinal) = (0, 0)
      many {
        val delta = natural()
        segment = Math.addExact(segment, delta)
        val next = natural()
        ordinal = if (delta == 0) Math.addExact(ordinal, next) else next
        Position(segment, ordinal)
      }
    }
    def done(): Unit = if (bytes.hasNext) throw bad
  }

  def analysis(doc: LexDoc, bound: Int): Array[Byte] = {
    val out = new Writer(bound)
    out.natural(doc.postings.size)
    doc.postings.foreach { p =>
      out.text(p.term.text)
      out.natural(p.frequency)
      out.positions(p.plain)
      val same = p.parts == p.plain
      out.natural(if (same) SameStream else SeparateStream)
      if (!same) out.positions(p.parts)
    }
    out.bytes
  }

  def segments(values: Vector[String], bound: Int): Array[Byte] = {
    val out = new Writer(bound)
    out.natural(values.size); values.foreach(out.text)
    out.bytes
  }

  def slices(pieces: Iterator[Stored], name: String): Iterator[Array[Byte]] = pieces.flatMap { piece =>
    Option(piece.document.get(name)).map {
      case value: BsonBinary if value.getType == 0 => value.getData
      case _ => throw MongoFailure.stored(piece.collection, name)
    }
  }
  private def read[A](parts: Iterator[Array[Byte]], name: String)(decode: Reader => A): A = {
    try {
      val in = new Reader(parts, name)
      val decoded = decode(in)
      in.done()
      decoded
    } catch {
      case _: IllegalArgumentException | _: ArithmeticException | _: java.nio.charset.CharacterCodingException =>
        throw MongoFailure.stored(MongoRetrieval.Chunks, name)
    }
  }
  def analysis(parts: Iterator[Array[Byte]]): LexDoc = read(parts, Analysis) { in =>
    LexDoc(LexicalRule.id, in.many {
      val (term, frequency, plain) = (Term(in.text()), in.wide(), in.positions())
      val split = in.natural()
      val other = split match {
        case SameStream => plain
        case SeparateStream => in.positions()
        case _ => throw MongoFailure.stored(MongoRetrieval.Chunks, Analysis)
      }
      Posting(term, frequency, plain, other)
    })
  }
  def segments(parts: Iterator[Array[Byte]]): Vector[String] = read(parts, Segments)(in => in.many(in.text()))
}

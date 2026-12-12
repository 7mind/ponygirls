package ponygirls.retrieval.clickhouse

import java.nio.{ByteBuffer, ByteOrder}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import ponygirls.clickhouse.{StagedRow, StagedValue}

/** The pinned server's RowBinary tuple: little-endian fixed width numbers; a VarUInt byte length for
  * each string and a VarUInt element count for each array. Base64url needs no escaping in JSONEachRow. */
private[clickhouse] object ChunkWire {
  private def prefix(n: Long): Long = if (n < 128) 1L else 1L + prefix(n >>> 7)
  private def string(value: String): Long = {
    val bytes = value.getBytes(UTF_8).length.toLong
    prefix(bytes) + bytes
  }
  private def width(value: StagedValue): Long = value match {
    case StagedValue.Text(s) => string(s)
    case StagedValue.Texts(ss) => prefix(ss.size) + ss.iterator.map(string).sum
    case StagedValue.Wholes(ns) => prefix(ns.size) + ns.size.toLong * java.lang.Long.BYTES
    case _ => throw Bodies.unreadable(Names.Chunks.name)
  }
  /** Persisted read widths. Search adds the dynamic source/publication names and ranking columns;
    * a staged read adds nothing (the third size includes this three-element column itself). */
  def widths(raw: List[StagedValue], analysis: List[StagedValue], keys: StagedValue.Texts): StagedValue.Wholes = {
    val input = raw.iterator.map(width).sum
    val lexical = input + analysis.iterator.map(width).sum
    val emptyAnalysisBytes = 3L // three empty lengths: rule, terms, posting_data
    val sizesBytes = 1L + 3L * java.lang.Long.BYTES
    StagedValue.Wholes(Vector(input + emptyAnalysisBytes, lexical, lexical + width(keys) + sizesBytes))
  }
  def bytes(encoded: String): Array[Byte] = Base64.getUrlDecoder.decode(encoded)

  final class Reader(bytes: Array[Byte]) {
    private val in = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private def count(): Int = {
      @scala.annotation.tailrec
      def read(n: Long, shift: Int): Int = {
        require(shift < Integer.SIZE, "invalid stored length")
        val b = in.get() & 255
        val next = n | ((b & 127).toLong << shift)
        if (b < 128) Math.toIntExact(next) else read(next, shift + 7)
      }
      read(0L, 0)
    }
    def text(): String = {
      val length = count()
      val start = in.position()
      in.position(Math.addExact(start, length))
      new String(bytes, start, length, UTF_8)
    }
    def texts(): Vector[String] = { val n = count(); require(n <= in.remaining()); Vector.fill(n)(text()) }
    def wholes(): Vector[Long] = { val n = count(); require(n <= in.remaining() / java.lang.Long.BYTES); Vector.fill(n)(in.getLong()) }
    def ordinal(): Int = in.getInt()
    def whole(): Long = in.getLong()
    def distance(): Double = in.getDouble()
    def nearest(): Boolean = in.get() != 0
    def end(): Unit = require(!in.hasRemaining, "unexpected trailing chunk bytes")
    def staged(ordinal: Long): StagedRow = {
      val values = List(StagedValue.Text(text()), StagedValue.Text(text()), StagedValue.Text(text()), StagedValue.Texts(texts()),
        StagedValue.Text(text()), StagedValue.Texts(texts()), StagedValue.Wholes(wholes()), StagedValue.Texts(texts()), StagedValue.Wholes(wholes()))
      end(); StagedRow(ordinal, values)
    }
  }
}

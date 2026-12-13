package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresTransferFrozenBudget.*
import PostgresTransferRenderSeam.*
import PostgresFrozenTransferRead.Query
import io.circe.{Json, Printer}
import java.nio.{ByteBuffer, CharBuffer}
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import scala.util.control.NonFatal

private[chronicle] object PostgresTransferDatumRenderer extends Renderer {
  // Binary JSONB, not a containing snapshot. Each numeric path match is bounded by the binary input;
  // the traversal does not allocate the decimal representation, and traverses at most Depth+1 levels.
  private[chronicle] val NativeCap = 2L * BlockBytes
  private val CompressedStoredCap = 2L * BlockBytes
  private val NativeIntegerDigits = 131072L // PostgreSQL numeric's integral display range
  private val SmallIntegerDigits = 128L
  private val MaxNativeText = 16L * BlockBytes
  private val NativeFixed = 32L
  private val NativeWalkFactor = 256L
  private val NativeWalkCap = 512L * BlockBytes

  def admit(s: PostgresTransferFence.ReadSession, kind: Kind, datum: Query): Admitted = {
    def one[A](sql: String)(decode: java.sql.ResultSet => A): A = {
      val query = s"WITH datum(value) AS MATERIALIZED (${datum.sql}) $sql"
      val rows = try Sql.rows(s.connection,query,datum.args*)(decode) catch {
        case e: java.sql.SQLException =>
          val code = e.getSQLState match {
            case "55P03" | "57014" | "40P01" | "25P04" => Refusal.SourceBusy
            case "54001" => Refusal.Limit
            case _ => Refusal.SourceLayout
          }
          throw TransferFailure(code,Some(kind))
      }
      require(rows.size == 1,Refusal.SourceChanged,kind)
      rows.head
    }
    val (stored,compression,utf8) = one("""SELECT pg_catalog.pg_column_size(value)::bigint,
      pg_catalog.pg_column_compression(value),pg_catalog.current_setting('server_encoding')='UTF8' FROM datum""")(r =>
      (r.getLong(1),Option(r.getString(2)),r.getBoolean(3)))
    require(utf8,Refusal.SourceLayout,kind)
    require(stored > 0,Refusal.InvalidRecord,kind)
    val expanded = compression match {
      case None => add(kind,stored,java.lang.Integer.BYTES.toLong)
      case Some("lz4" | "pglz") =>
        require(stored <= CompressedStoredCap,Refusal.Limit,kind)
        // The frozen row cannot change between statements. The CTE still holds the original datum;
        // an empty path detoasts it inside the size probe, without formatting it or copying the
        // expanded value into a tuplestore. This size already includes the full varlena header.
        // PostgreSQL 18 serializes a jsonb value only through convertToJsonb, which refuses any
        // container (a nested one is part of its root) above 2^28-1 bytes (JENTRY_OFFLENMASK): no jsonb
        // datum, so no expansion here, exceeds 2^28+3 bytes. The empty path returns the detoasted container
        // as it is, and rebuilds a raw scalar once (measured at the maximum: 2x resident, 3x address space).
        one("SELECT pg_catalog.pg_column_size(value OPERATOR(pg_catalog.#>) '{}'::pg_catalog.text[])::bigint FROM datum")(_.getLong(1))
      case _ => throw TransferFailure(Refusal.Limit,Some(kind))
    }
    require(expanded > 0,Refusal.InvalidRecord,kind)
    require(expanded <= NativeCap,Refusal.Limit,kind)
    // Fixed-depth wildcard walks, not lax unwrapping or cross products. Per JEntry, reserve backend
    // iterators and value/list cells as well as binary copies of possible numeric matches and casts.
    require(multiply(kind,expanded,NativeWalkFactor) <= NativeWalkCap,Refusal.Limit,kind)
    // jsonb has at least one four-byte JEntry per non-root value or member name. Six bytes per binary
    // byte cover their punctuation, whitespace, and escaping of every single UTF-8 byte; numerics are
    // the exception (weight/scale repeat digits absent from the stored datum). Inspect only binary
    // numbers, without numeric_out, to charge those display bytes before asking for JSON text.
    val depth = MaxDepth+1
    val deeper = s"strict $$.**{$depth}"
    val numbers = s"strict $$.**{0 to $MaxDepth} ? (@.type() == \"number\")"
    val decimalBound = one(s"""SELECT CASE WHEN pg_catalog.jsonb_path_exists(value,'$deeper') THEN NULL ELSE
      (SELECT coalesce(sum(CASE WHEN pg_catalog.abs(n::numeric) < '1e$SmallIntegerDigits'::numeric
        THEN $SmallIntegerDigits ELSE $NativeIntegerDigits END + pg_catalog.scale(n::numeric) + 2),0)::bigint
      FROM pg_catalog.jsonb_path_query(value,'$numbers') AS matched(n)) END FROM datum""") { r =>
      val n = r.getLong(1); require(!r.wasNull(),Refusal.Limit,kind); n
    }
    val limit = add(kind,add(kind,multiply(kind,expanded,MaxEscape),decimalBound),NativeFixed)
    require(limit <= MaxNativeText,Refusal.Limit,kind)
    reserve(kind,multiply(kind,limit,InputFactor))
    new Admitted {
      val nativeCharge = NativeCharge(stored,expanded,limit)
      private def input(): String = one("SELECT value::text FROM datum")(_.getString(1))
      def prove(): Proof = render(kind,input(),None)._1
      def window(expected: ValueRef, offset: Long): Bytes = {
        checkWindow(kind,expected,offset)
        render(kind,input(),Some(expected -> offset))._2
      }
    }
  }

  /** Local renderer inputs are already present, e.g. a renderer test value. Charge before parsing or rendering them. */
  private[chronicle] def proof(kind: Kind,text: String): Proof = render(kind,text,None)._1
  private[chronicle] def window(kind: Kind,text: String,expected: ValueRef,offset: Long): Bytes = {
    checkWindow(kind,expected,offset)
    render(kind,text,Some(expected -> offset))._2
  }
  private def checkWindow(kind: Kind,ref: ValueRef,offset: Long): Unit =
    require(ref.length > BlockBytes && offset >= 0 && offset < ref.length && offset % BlockBytes == 0,Refusal.InvalidBytes,kind)

  private val Quoted = Printer.noSpaces.copy(escapeNonAscii = false)
  private def render(kind: Kind,text: String,requested: Option[(ValueRef,Long)]): (Proof,Bytes) = {
    require(text != null,Refusal.InvalidRecord,kind)
    val proof = preflight(kind,text,requested.nonEmpty)
    val json = io.circe.parser.parse(text).fold(_ => throw TransferFailure(Refusal.InvalidRecord,Some(kind)),identity)
    val emitted = new Sink(kind,proof.output,requested)
    def string(s: String): Unit = {
      val bytes = try UTF_8.newEncoder().encode(CharBuffer.wrap(Quoted.print(Json.fromString(s))))
      catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidRecord,Some(kind)) }
      emitted.put(bytes)
    }
    def loop(j: Json): Unit = j.fold(
      emitted.ascii("null"),
      b => emitted.ascii(if (b) "true" else "false"),
      n => {
        val d = n.toBigDecimal.getOrElse(throw TransferFailure(Refusal.InvalidRecord,Some(kind)))
        emitted.ascii(if (d.signum == 0) "0" else d.bigDecimal.stripTrailingZeros.toPlainString)
      },
      string,
      arr => {
        emitted.one('[')
        var first = true
        arr.foreach { v => if (!first) emitted.one(','); first = false; loop(v) }
        emitted.one(']')
      },
      obj => {
        emitted.one('{')
        var first = true
        // For well-formed Unicode scalar strings this is precisely unsigned UTF-8 order, without
        // allocating encodings in each comparison. The strict encoder refuses invalid surrogates.
        obj.toVector.sortBy(_._1)(using TextOrder.codePoints).foreach { (k,v) =>
          if (!first) emitted.one(','); first = false; string(k); emitted.one(':'); loop(v)
        }
        emitted.one('}')
      })
    loop(json)
    val ref = emitted.finish()
    if (requested.isEmpty && ref.length > BlockBytes) reserveWindow(kind,proof.heap)
    Proof(json,ref) -> emitted.result
  }

  private final class Sink(kind: Kind, upper: Long, requested: Option[(ValueRef,Long)]) {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val start = requested.fold(0L)(_._2)
    private val size = requested.fold(0)((r,o) => math.min(BlockBytes.toLong,r.length-o).toInt)
    private val bytes = new Array[Byte](size)
    private var end = 0L
    private def count(n: Int): Unit = {
      require(n >= 0 && n <= upper-end,Refusal.Limit,kind)
      require(requested.forall((r,_) => n <= r.length-end),Refusal.InvalidBytes,kind)
    }
    def one(c: Char): Unit = {
      count(1)
      val b = c.toByte
      digest.update(b)
      if (end >= start && end-start < size) bytes((end-start).toInt) = b
      end += 1
    }
    def ascii(text: String): Unit = { var i = 0; while (i < text.length) { one(text.charAt(i)); i += 1 } }
    def put(buffer: ByteBuffer): Unit = {
      val n = buffer.remaining()
      count(n)
      val low = math.max(end,start); val high = math.min(end+n,start+size)
      if (low < high) buffer.get(buffer.position()+(low-end).toInt,bytes,(low-start).toInt,(high-low).toInt)
      digest.update(buffer); end += n
    }
    def finish(): ValueRef = {
      val ref = ValueRef(end,Digest(digest.digest().toVector))
      require(requested.forall(_._1 == ref),Refusal.InvalidBytes,kind)
      ref
    }
    def result: Bytes = bytes.toVector
  }
}

/** Each factor reserves total allocated bytes for the phase, not just live bytes, within one checked read.
  * Input: 12 per UTF-8 byte/code unit for JDBC's packet and field copies plus UTF-16 and the parser's
  * token text, unescape buffer and copies. Structure: 2 KiB per lexical token (including keys) for Jawn
  * and Circe containers, tuples, boxed values, builders, sorting scratch; no comparator encodings.
  * Output: 12 per maximum canonical byte for decimal/string, buffer growth and the UTF-8 encoder.
  * A separate 16 bytes/window byte covers the output array and the boxed-reference Vector used by v1.
  * The offline caller serializes units; take no more than a quarter of the JVM maximum as well as a
  * fixed cap. This is a conservative work charge, not the measured heap high-water mark. */
private[chronicle] object PostgresTransferFrozenBudget {
  val MaxDepth = 64
  val MaxEscape = 6L
  val InputFactor = 12L
  private val OutputFactor = 12L
  private val StructuralFactor = 2048L
  private val WindowFactor = 16L
  private val Setup = BlockBytes.toLong
  private val HeapCap = 256L * BlockBytes
  private val OutputCap = 16L * BlockBytes
  private val NumberLexeme = 8192
  private val DecimalFactor = 64L
  private val SpaceVerifyFactor = 8L
  private val Base = 10L
  private val Hex = 16
  def require(ok: Boolean, code: Refusal, kind: Kind): Unit = if (!ok) throw TransferFailure(code,Some(kind))
  def add(kind: Kind,a: Long,b: Long): Long = try Math.addExact(a,b) catch { case _: ArithmeticException => throw TransferFailure(Refusal.Limit,Some(kind)) }
  def multiply(kind: Kind,a: Long,b: Long): Long = try Math.multiplyExact(a,b) catch { case _: ArithmeticException => throw TransferFailure(Refusal.Limit,Some(kind)) }
  def reserve(kind: Kind,n: Long): Unit = require(n >= 0 && n <= math.min(HeapCap,Runtime.getRuntime.maxMemory()/4),Refusal.Limit,kind)

  final case class LexicalCharge(output: Long, heap: Long)
  def reserveWindow(kind: Kind,heap: Long): Unit = reserve(kind,add(kind,heap,WindowFactor*BlockBytes))

  /** An allocation-free lexical pass. Circe remains the grammar/parser after it has a charge. */
  def preflight(kind: Kind,text: String,window: Boolean): LexicalCharge = {
    val input = multiply(kind,text.length.toLong,InputFactor)
    val spaceVerify = if (kind == Kind.Space) multiply(kind,text.length.toLong,SpaceVerifyFactor) else 0L
    val fixed = add(kind,add(kind,input,spaceVerify),Setup)
    def admit(heap: Long): Unit = if (window) reserveWindow(kind,heap) else reserve(kind,heap)
    admit(fixed)
    var i = 0; var tokens = 0L; var depth = 0; var output = 0L; var decimal = 0L
    def digit(c: Char): Boolean = c >= '0' && c <= '9'
    def heap: Long = {
      val growing = add(kind,multiply(kind,tokens,StructuralFactor),multiply(kind,output,OutputFactor))
      add(kind,fixed,add(kind,growing,decimal))
    }
    def room(n: Long): Unit = {
      output = add(kind,output,n)
      require(output <= OutputCap,Refusal.Limit,kind)
      admit(heap)
    }
    def byteCost(c: Char): Long = if (c >= ' ' && c < 127 && c != '"' && c != '\\' && c != '/') 1L else MaxEscape
    def string(): Unit = {
      val n = text.length; var charged = 2L; var done = false
      i += 1
      while (i < n && !done) {
        val c = text.charAt(i); i += 1
        c match {
          case '"' => done = true
          case '\\' =>
            require(i < n,Refusal.InvalidRecord,kind)
            if (text.charAt(i) == 'u') {
              require(n-i >= 5,Refusal.InvalidRecord,kind)
              var units = 0; var value = 0
              while (units < 4) {
                val d = Character.digit(text.charAt(i+1+units),Hex)
                require(d >= 0,Refusal.InvalidRecord,kind)
                value = value * Hex + d; units += 1
              }
              charged += byteCost(value.toChar); i += 5
            } else { charged += MaxEscape; i += 1 }
          case _ => charged += byteCost(c)
        }
      }
      require(done,Refusal.InvalidRecord,kind)
      room(charged)
    }
    def digits(): Int = {
      val first = i
      while (i < text.length && digit(text.charAt(i))) i += 1
      i-first
    }
    def number(): Unit = {
      val first = i
      if (text.charAt(i) == '-') i += 1
      val whole = digits()
      require(whole > 0,Refusal.InvalidRecord,kind)
      var fractional = 0
      if (i < text.length && text.charAt(i) == '.') { i += 1; fractional = digits(); require(fractional > 0,Refusal.InvalidRecord,kind) }
      var exponent = 0L
      if (i < text.length && (text.charAt(i) == 'e' || text.charAt(i) == 'E')) {
        i += 1
        val negative = i < text.length && text.charAt(i) == '-'
        if (negative || (i < text.length && text.charAt(i) == '+')) i += 1
        val start = i
        while (i < text.length && digit(text.charAt(i))) {
          exponent = exponent*Base + (text.charAt(i)-'0'); i += 1
          require(exponent <= OutputCap,Refusal.Limit,kind)
        }
        require(i > start,Refusal.InvalidRecord,kind)
        if (negative) exponent = -exponent
      }
      require(i-first <= NumberLexeme,Refusal.Limit,kind)
      val precision = whole.toLong+fractional
      // BigDecimal input conversion and trailing-zero removal can repeatedly copy the coefficient.
      decimal = add(kind,decimal,multiply(kind,multiply(kind,precision,precision),DecimalFactor))
      room(math.max(1L,whole+exponent) + math.max(0L,fractional-exponent) + 2L)
    }
    while (i < text.length) {
      text.charAt(i) match {
        case ' ' | '\t' | '\r' | '\n' => i += 1
        case c =>
          tokens += 1
          c match {
            case '{' | '[' => depth += 1; require(depth <= MaxDepth,Refusal.Limit,kind); i += 1; room(1)
            case '}' | ']' => depth -= 1; require(depth >= 0,Refusal.InvalidRecord,kind); i += 1; room(1)
            case ':' | ',' => i += 1; room(1)
            case '"' => string()
            case '-' => number()
            case d if digit(d) => number()
            case 't' | 'f' | 'n' =>
              val n = if (c == 'f') 5 else 4
              require(n <= text.length-i,Refusal.InvalidRecord,kind)
              i += n; room(n)
            case _ => throw TransferFailure(Refusal.InvalidRecord,Some(kind))
          }
      }
    }
    require(depth == 0 && tokens > 0,Refusal.InvalidRecord,kind)
    LexicalCharge(output,heap)
  }
}

package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{ReadView, Record, RequestLimits, SnapshotQuery}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.TermPlan
import scala.concurrent.duration.*

private[clickhouse] final case class RankReadLimits(answerBytes: Long, operandBytes: Long) {
  private val FramingBytes = 256L
  require(answerBytes > FramingBytes, "reference answer bound must admit framing")
  require(operandBytes > 0L && operandBytes <= RequestLimits.server.lineBytes, "invalid rank operand bound")
  val frameBytes: Long = answerBytes - FramingBytes
}
private[clickhouse] object RankReadLimits {
  val production: RankReadLimits = RankReadLimits(RetrievalStatements.SearchBytes, RequestLimits.server.lineBytes.toLong)
}

private[clickhouse] final class RankRead(view: ReadView, deadline: ReadDeadline, limits: RankReadLimits) {
  val frameBytes: Long = limits.frameBytes
  private val time = deadline.start()
  def run[A](body: => A): A = time.run(body)
  def bounded[A](body: => A): A = run(RankRead.capacity(body))
  def check(): Unit = time.check()
  def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = bounded(selectWithin(query)(decode))
  def selectWithin[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = time.run {
    time.remainingNanos match {
      case None => view.select(query)(decode)
      case Some(nanos) =>
        time.check()
        val wait = ((nanos.min(1.hour.toNanos) - 1L) / 1.milli.toNanos + 1L).millis
        try view.select(query.copy(within = Some(wait)))(decode)
        catch {
          case error: IllegalArgumentException if Option(error.getMessage).exists(_.startsWith("requirement failed: a statement's own bound is at most the engine's bound")) =>
            time.check()
            view.select(query)(decode)
        }
    }
  }
  def frameWithin(query: SnapshotQuery): RankRead.Frame = selectWithin(query) { row =>
    val payload = row.texts("payload")
    val available = row.whole("available")
    if (available > 0L && payload.isEmpty) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
    RankRead.Frame(row.whole("total"), row.whole("leg"), row.whole("expected"), row.whole("stored"), row.whole("next"), payload, available > payload.size)
  } match {
    case Vector(frame) => frame
    case _ => throw Bodies.unreadable("retrieval reference frame")
  }
}
private[clickhouse] object RankRead {
  final case class Frame(total: Long, leg: Long, expected: Long, stored: Long, next: Long, payload: Vector[String], more: Boolean)
  def requestBound(error: Throwable): Boolean = error match {
    case error: IllegalArgumentException => ScopeParameters.exceedsRequestBound(error)
    case error: RetrievalError => error.code == "unavailable" && error.detail == ScopeParameters.RequestBound
    case _ => false
  }
  def capacity[A](work: => A): A = try work catch {
    case error if requestBound(error) => throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
  }
  def position(payload: String): Long = {
    val in = new ChunkWire.Reader(ChunkWire.bytes(payload))
    val pos = in.whole()
    in.end()
    pos
  }
  def rankRef(payload: String): RankedRef = {
    val in = new ChunkWire.Reader(ChunkWire.bytes(payload))
    val (source, version, pin, ordinal, id) = (Names.text(in.text()), in.text(), in.text(), in.ordinal(), in.text())
    val (matched, points, embedded, distance, score, place) = (in.nearest(), in.whole(), in.nearest(), in.distance(), in.distance(), in.ordinal())
    in.end()
    RankedRef(source, version, Option.when(pin.nonEmpty)(pin), ordinal, id, matched, points, Option.when(embedded)(distance), score, place)
  }
  def memberRef(payload: String, clause: Int): MemberRef = {
    val in = new ChunkWire.Reader(ChunkWire.bytes(payload))
    val (source, version, pin, ordinal, id) = (Names.text(in.text()), in.text(), in.text(), in.ordinal(), in.text())
    in.end()
    MemberRef(source, version, Option.when(pin.nonEmpty)(pin), Vector(MemberMatch(clause, ordinal, id)))
  }
}

/** Ordered results of one clause, with a measured frame resident in each underlying scan. */
private[clickhouse] object MemberFeed {
  def apply(sql: RankSql, clause: MemberClause, ordinal: Int, heads: Boolean, order: SourceOrder, read: RankRead): BufferedIterator[(String, MemberRef)] = {
    def feed(plan: Option[TermPlan], exclusions: Vector[TermPlan], select: MemberSelection): BufferedIterator[(String, MemberRef)] = {
      val program = RankWords.compile(plan.map(_.plan), exclusions, score = false)
      val iterator = new MemberScan(sql, program, ordinal, select, order, read).buffered
      iterator.hasNext // admit the first frame; only an unsent statement may be split
      iterator
    }
    val plan = Some(clause.plan)
    val excluded = clause.excluded.filter(_.plan.effective).distinctBy(_.plan.predicate)
    try feed(plan, excluded, MemberSelection.Members)
    catch {
      case error if excluded.nonEmpty && RankRead.requestBound(error) =>
        def split(batch: Vector[TermPlan]): Vector[BufferedIterator[(String, MemberRef)]] =
          try Vector(feed(None, batch, MemberSelection.Vetoes))
          catch {
            case refused if batch.size > 1 && RankRead.requestBound(refused) =>
              val (first, rest) = batch.splitAt(batch.size / 2)
              split(first) ++ split(rest)
          }
        val vetoes = split(excluded)
        val matches = feed(plan, Vector.empty, MemberSelection.Matches)
        def piece(value: (String, MemberRef)): (String, Int) = (value._1, if (heads) 0 else value._2.matches.head.ordinal)
        val comparator = summon[Ordering[(String, Int)]]
        var emitted = Option.empty[String]
        // A veto stream may cover a whole head or just matching installed pieces. No tested chunk is
        // returned as a witness until all veto streams have passed it, in the same source/piece order.
        matches.filter { candidate =>
          read.check()
          if (emitted.contains(candidate._1)) false
          else {
            val key = piece(candidate)
            val veto = vetoes.exists { stream =>
              while (stream.hasNext && comparator.lt(piece(stream.head), key)) { read.check(); stream.next() }
              stream.hasNext && piece(stream.head) == key
            }
            if (!veto) emitted = Some(candidate._1)
            !veto
          }
        }.buffered
    }
  }
}

private[clickhouse] final class MemberScan(sql: RankSql, program: RankWords.Program, clause: Int, select: MemberSelection,
  order: SourceOrder, read: RankRead) extends Iterator[(String, MemberRef)] {
  private var page = Iterator.empty[(String, MemberRef)]
  private var more = true
  private var after = ""
  private var afterOrdinal = -1
  def hasNext: Boolean = {
    if (!page.hasNext && more) {
      val frame = read.frameWithin(sql.members(program, after, afterOrdinal, read.frameBytes, select))
      more = frame.more
      page = frame.payload.iterator.map { payload =>
        val ref = RankRead.memberRef(payload, clause)
        after = if (order == SourceOrder.Encoded) Names.base64(ref.source) else ref.source
        afterOrdinal = ref.matches.head.ordinal
        order.key(ref.source) -> ref
      }
    }
    page.hasNext
  }
  def next(): (String, MemberRef) = {
    if (!hasNext) throw new NoSuchElementException("no retrieval member")
    page.next()
  }
}

package chronicle.storage.clickhouse

import chronicle.{AccountAdmission, StorageFailure, StorageFailureClass}
import ponygirls.auth.clickhouse.AccountKinds
import ponygirls.clickhouse.{ClickHouseFailure, Columns, KeyRange, Parameter, ReadLimits, Record, Row, SnapshotQuery, SnapshotTable, WriteView}
import ponygirls.retrieval.{AdmissionEdge, RetrievalUnit}
import scala.collection.immutable.TreeMap

private[clickhouse] object ClickHouseSearchAdmission {
  import AccountAdmission.{Fact, Pending}
  import ChronicleKinds.{Member, User}

  enum Effects {
    case Off
    case Deferred(pending: Pending)
    case Joined(pieces: RetrievalUnit, heads: RetrievalUnit)

    def add(fact: Fact): Unit = this match {
      case Off => ()
      case Deferred(pending) => pending.add(fact)
      case Joined(pieces, heads) => fact.write(pieces); fact.write(heads)
    }
    def checkpoint: Int = this match {
      case Deferred(pending) => pending.checkpoint
      case _ => 0
    }
    def rollback(mark: Int): Unit = this match {
      case Deferred(pending) => pending.rollback(mark)
      case _ => ()
    }
  }

  enum Batch {
    case Changes(pending: Pending)
    case Reconcile(enabled: Set[String], edges: Set[AdmissionEdge])

    def write(pieces: RetrievalUnit, heads: RetrievalUnit): Unit = this match {
      case Changes(pending) => pending.flush(pieces -> heads)
      case Reconcile(enabled, edges) => AccountAdmission.reconcile(enabled, edges, pieces, heads)
    }
  }

  // Two native source prefixes, four Manifest prefixes, and the shared installer's token-owner range.
  // Each native statement prices its whole input prefix/versions and the granules touching it, not just its answer.
  val PrefixRows = 3000
  private val PrefixStatements = 7
  private val ScanRows = 65536L
  private val MiB = 1024L * 1024
  private val ScanBytes = 32 * MiB
  private val ScanMemory = 64 * MiB
  private val ReplyBytes = 16 * MiB
  private val FramingBytes = 512
  private val ReadLimitCodes = Set(158, 241, 307)
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$ScanMemory, read_overflow_mode='throw'"

  private def tooLarge(origin: Throwable): Nothing = throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("admission-preflight"), origin)
  private def room(ok: Boolean, reason: => String): Unit = if (!ok) tooLarge(new IllegalStateException(reason))

  def installing[A](raw: WriteView, search: Option[ClickHouseSearchUnits], declared: Int)(install: WriteView => A): A = search match {
    case None => install(raw)
    case Some(index) => AccountAdmission.boundary {
      room(declared <= PrefixRows, "too many declared accounts in an admission install")
      val census = new Census(raw)
      val accounts = new CompleteRanges(raw, census, range => Option.when(range.kind == User.name || range.kind == AccountKinds.TokenOwner)(""), admissionOnly = false)
      // Bound the old directory before project merges it with the declaration. Its real puts feed this same view.
      val _ = accounts.complete(User.name, "")
      val answer = install(accounts)
      index.initialize(raw)
      val users = accounts.complete(User.name, "")
      room(users.size <= PrefixRows, "too many retained accounts in an admission install")
      val enabled = users.valuesIterator.map(UserRow.value).filter(_.enabled).map(_.id).toSet
      val edges = census.read(Member.name, "").iterator.map { row =>
        val parts = Stored.parts(Member, row.key)
        AdmissionEdge(Stored.text(Member, parts(1)), Stored.id(Member, parts(0)).toString)
      }.toSet
      // Use exactly the library's namespace prefixes and row codecs. A complete prefix answers its point setters
      // (including absence); without that proof each setter would incur an independent engine point read.
      val facts = new CompleteRanges(raw, census, range => Some(range.prefix), admissionOnly = true)
      index.admissionOn(facts, Batch.Reconcile(enabled, edges))
      answer
    }
  }

  private final class Census(raw: WriteView) {
    private var statements = 0
    private var reply = ReplyBytes
    private val fields = "key, body, s1, s2, n1, n2, t1, a1, a2"
    private val weight = s"$FramingBytes + ${ReadLimits.AnswerShare} * (length(key) + length(body) + length(s1) + length(s2) + " +
      "arraySum(arrayMap(x -> length(x) + 4, a1)) + arraySum(arrayMap(x -> length(x) + 4, a2)))"

    def read(kind: String, prefix: String): Vector[Row] = {
      room(statements < PrefixStatements, "too many admission preflight statements")
      statements += 1
      val budget = reply.min(raw.maxAnswerBytes)
      room(budget >= FramingBytes, "no answer room for an admission prefix probe")
      // A +1 probe never supplies a partial prefix. On overflow the real SELECT returns one compact refusal row.
      val query = SnapshotQuery(s"""SELECT /* start admission census */ toUInt8(ok) AS admitted, cost,
        if(ok,key,'') AS row_key, if(ok,body,'') AS row_body, if(ok,s1,'') AS text1, if(ok,s2,'') AS text2,
        n1, n2, t1, if(ok,a1,[]) AS arr1, if(ok,a2,[]) AS arr2
        FROM (SELECT *, count() OVER () <= $PrefixRows AND sum(cost) OVER () <= {budget:UInt64} AS ok,
          row_number() OVER () AS place
          FROM (SELECT $fields, $weight AS cost FROM admission_rows LIMIT ${PrefixRows + 1}))
        WHERE ok OR place = 1 ORDER BY row_key$Settings""",
        List(SnapshotTable("admission_rows", kind, prefix)), List("budget" -> Parameter.Whole(budget)))
      try raw.select(query) { row =>
        room(row.whole("admitted") == 1L, s"admission prefix exceeds a row or byte bound ($kind)")
        reply -= row.whole("cost")
        Row(kind, row.text("row_key"), row.text("row_body"), Columns(row.text("text1"), row.text("text2"), row.whole("n1"),
          row.whole("n2"), row.whole("t1"), row.texts("arr1"), row.texts("arr2")))
      } catch { case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes) => tooLarge(e) }
    }
  }

  /** A census is a read of the writer's actual snapshot and overlay, not a separate source of authority. */
  private final class CompleteRanges(raw: WriteView, census: Census, root: KeyRange => Option[String], admissionOnly: Boolean) extends WriteView {
    export raw.{get as _, put as _, delete as _, range as _, attempt as _, select as _, *}
    private var loaded = Map.empty[(String, String), TreeMap[String, Row]]
    private val order = Claims.textOrder

    def complete(kind: String, prefix: String): TreeMap[String, Row] = {
      val address = kind -> prefix
      loaded.getOrElse(address, {
        val rows = TreeMap.from(census.read(kind, prefix).map(row => row.key -> row))(using order)
        loaded = loaded.updated(address, rows)
        rows
      })
    }
    def range(range: KeyRange): Vector[Row] = root(range) match {
      case None => raw.range(range)
      case Some(prefix) =>
        val rows = complete(range.kind, prefix)
        val stream = if (range.reverse) rows.valuesIterator.toVector.reverseIterator else
          rows.iteratorFrom(range.beyond.fold(range.prefix)(bound => order.max(range.prefix, bound))).map(_._2)
        stream.dropWhile(row => !row.key.startsWith(range.prefix)).takeWhile(_.key.startsWith(range.prefix)).filter(row =>
          range.beyond.forall(bound => if (range.reverse) order.lt(row.key, bound) else order.gt(row.key, bound))).take(range.limit).toVector
    }
    def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = {
      // A compact per-row fallback would not prove the prefix and would bypass its physical/statement charge.
      room(!admissionOnly, "the engine answer budget is too small to page a Manifest admission prefix")
      raw.select(query)(decode)
    }
    def get(kind: String, key: String): Option[Row] = loaded.iterator.collectFirst {
      case ((`kind`, prefix), rows) if key.startsWith(prefix) => rows.get(key)
    }.getOrElse(raw.get(kind, key))
    private def changed(kind: String, key: String)(update: TreeMap[String, Row] => TreeMap[String, Row]): Unit = {
      loaded = loaded.map { case (address @ (table, prefix), rows) =>
        address -> (if (table == kind && key.startsWith(prefix)) update(rows) else rows)
      }
    }
    def put(row: Row): Unit = { raw.put(row); changed(row.kind, row.key)(_.updated(row.key, row)) }
    def delete(kind: String, key: String): Unit = { raw.delete(kind, key); changed(kind, key)(_.removed(key)) }
    def attempt[A](work: => A): A = {
      val before = loaded
      var kept = false
      try {
        val result = raw.attempt(work)
        kept = true
        result
      } finally if (!kept) loaded = before
    }
  }
}

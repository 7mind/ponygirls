package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, SearchPolicy, SessionProjection}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, EngineConfig, KeyRange, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}
import ponygirls.retrieval.{AdmissionEdge, AdmissionPage, RetrievalChecks, RetrievalError, RetrievalLayout}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import scala.collection.mutable

/** Dark until the joined directory writer and start maintain both admission projections. */
private[clickhouse] final class ClickHouseTransferSearchAdmission(declaration: ArchiveDeclaration, config: EngineConfig, runBounds: Bounds)
    extends ClickHouseTransfer.FrozenAdmission {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferSearchAdmission.*

  val family = FamilyOrder.Search
  val kinds = Set(Logical.AdmissionAccount, Logical.AdmissionMember)
  val tables = Vector.empty[ponygirls.clickhouse.StagedTable]
  val groups = kinds.map(_ -> GroupLimit(1, CensusRows, byteRoom(config.maxAnswerBytes))).toMap

  def stage(row: Record): NativeRow = {
    admissible(row)
    val (ns, account, group) = fields(row)
    val fieldsJson = Vector("namespace" -> Json.fromString(ns), "account" -> Json.fromString(account)) ++
      group.map(g => "group" -> Json.fromString(g))
    val native = projection(row)
    NativeRow(Json.obj(fieldsJson*), Vector(NativeIdentity(native.kind, native.key)))
  }
  def restore(kind: Logical, native: Json): Record = {
    def text(field: String): String = native.hcursor.get[String](field).getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(kind)))
    val fact = record(kind, text("namespace"), text("account"), Option.when(kind == Logical.AdmissionMember)(text("group")))
    admissible(fact)
    requireAt(key(fact), stage(fact).document == native, Refusal.InvalidRecord)
    fact
  }

  // Price the adapter's actual put, not a second copy of its codec. This view has no server authority.
  private def projection(fact: Record): Row = {
    val projected = new ClickHouseTransferAuthority.Scratch(config.units, config.maxAnswerBytes, Vector.empty)
    try install(projected, fact) catch {
      case _: RetrievalError => refuse(key(fact), Refusal.UnrepresentableStaging)
    }
    projected.values match {
      case Vector(row) =>
        val k = key(fact)
        val (ns, _, group) = fields(fact)
        val a = row.columns.s1; val g = row.columns.s2
        val address = nativePrefix(ns) + a + group.fold("")(_ => s"/$g")
        val inverse = try record(fact.kind, ns, decode64(a), group.map(_ => decode64(g))) catch {
          case _: IllegalArgumentException => refuse(k, Refusal.UnrepresentableStaging)
        }
        requireAt(k, row.key == address && inverse == fact, Refusal.UnrepresentableStaging)
        row
      case _ => refuse(key(fact), Refusal.UnrepresentableStaging)
    }
  }
  private def install(view: WriteView, fact: Record): Unit = {
    val (ns, account, group) = fields(fact)
    val index = retrieval(ns).on(view)
    group.fold(index.setAdmissionEnabled(account, true))(index.setAdmissionMembership(account, _, true))
  }
  private def price(fact: Record, row: Row): Cost = {
    // Coverage carries a directory key (member UUID plus account, or user ID), not a native seek.
    val pos = parentsCursor(parent(fact)).size
    Cost(1L, Measure.of(row), RawFiles.maxControlLine(row), 0L, 0L, Vector.empty, pos, Set.empty, 0)
  }
  def cost(row: Record, source: FrozenRecord): IO[Cost] = IO {
    admissible(row)
    price(row, projection(row))
  }

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO {
    kinds.foreach(k => new Population(config.maxAnswerBytes).allow(prefix(k, Namespaces.head), 0L, 0L))
    new ClickHouseTransfer.FrozenPlan {
      private val populations = mutable.Map.empty[(Logical, String), Population]
      private val observed = mutable.LinkedHashMap.empty[Key, Long]
      private val authority = new ClickHouseTransferAuthority(ClickHouseTransferAuthority.deployment(declaration), config, runBounds)
      private def stageBytes(row: Record, seam: ClickHouseTransferKindSeam): Long =
        ClickHouseTransferStage.prepare(row, source.witness.snapshot, _ => seam).frameBytes
      def cost(fact: Record, input: FrozenRecord): IO[Cost] = IO {
        admissible(fact)
        val k = key(fact)
        val ns = fields(fact)._1
        val address = (fact.kind, ns)
        val native = projection(fact)
        populations.getOrElseUpdate(address, new Population(config.maxAnswerBytes)).add(k, Measure.of(native))
        requireAt(k, !observed.contains(k), Refusal.Duplicate)
        observed.update(k, stageBytes(fact, ClickHouseTransferSearchAdmission.this))
        price(fact, native)
      }
      override def finish: IO[Unit] = {
        val directory = Map(Logical.User -> new Population(config.maxAnswerBytes), Logical.Member -> new Population(config.maxAnswerBytes))
        def visit(kind: Logical, after: Option[Cursor]): IO[Unit] = IO.defer {
          source.page(kind, after).flatMap { page =>
            page.check(kind, after, source.witness.snapshot, runBounds)
            page.records.foreach { row =>
              val required = expected(row)
              val factBytes = required.iterator.map { fact =>
                admissible(fact)
                val k = key(fact)
                observed.remove(k).getOrElse(refuse(k, Refusal.MissingLink))
              }.sum
              required.headOption.foreach { fact =>
                val k = key(fact)
                val (_, address) = ClickHouseTransferAuthority.orderedKey(key(row))
                directory(kind).add(k, Measure.HeaderBytes + utf8(address).size)
                // The staged converse restores this parent and both facts; the forward proof reads only one fact.
                requireAt(k, stageBytes(row, authority) + factBytes <= runBounds.bytes, Refusal.Limit)
              }
            }
            page.next.fold(IO.unit)(next => visit(kind, Some(next)))
          }
        }
        visit(Logical.User, None) *> visit(Logical.Member, None) *> IO {
          observed.keysIterator.nextOption().foreach(refuse(_, Refusal.MissingLink))
        }
      }
    }
  }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    val k = key(row)
    requireAt(k, position.isEmpty, Refusal.InvalidCursor)
    admissible(row)
    val found = stage.get(Link.Exact(parent(row)))
    val linked = row.kind match {
      case Logical.AdmissionAccount => found.exists { case u: Record.User => u.enabled; case _ => false }
      case Logical.AdmissionMember => found.exists(_.isInstanceOf[Record.Member])
      case _ => false
    }
    requireAt(k, linked, Refusal.MissingLink)
    None
  }
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    val last = position.map(readParent)
    def step(kind: Logical, after: Option[Key]): Option[Bytes] = stage.next(kind, Vector.empty, after) match {
      case Some(row) =>
        val k = key(row)
        requireAt(k, k.kind == kind && after.forall(keyOrder.lt(_, k)), Refusal.InvalidCursor)
        expected(row).foreach { fact =>
          admissible(fact)
          requireAt(key(fact), stage.get(Link.Exact(key(fact))).contains(fact), Refusal.MissingLink)
        }
        Some(parentsCursor(k))
      case None if kind == Logical.User => step(Logical.Member, None)
      case None => None
    }
    step(last.fold(Logical.User)(_.kind), last)
  }
  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    requireAt(key(row), position.isEmpty, Refusal.InvalidCursor)
    admissible(row)
    Promotion(Vector.empty, (write, _) => install(write, row), None, Vector.empty)
  }

  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    fixed(unit, at)
    val last = after.map { c =>
      c.check(kind, at.snapshot)
      c.position match {
        case CursorPosition.Keyset(k) => k
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
      }
    }
    val rest = census(unit, kind).dropWhile((k, _) => last.exists(keyOrder.gteq(_, k)))
    var room = bounds.bytes
    val taken = rest.iterator.take(bounds.records).takeWhile { (k, row) =>
      val bytes = encode(row).size.toLong
      requireAt(k, room != bounds.bytes || bytes <= room, Refusal.Limit)
      room -= bytes
      room >= 0L
    }.toVector
    Page(taken.map(_._2), Option.when(taken.size < rest.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(taken.last._1))))
  }

  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    fixed(unit, at)
    val kind = after match {
      case None => Logical.AdmissionAccount
      case Some(NextMembers) => Logical.AdmissionMember
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
    val focus = prefix(kind, Namespaces.head)
    val nativeTable = SnapshotTable("facts", nativeKind(kind, Namespaces.head), "")
    val outside = bounded(unit, focus, SnapshotQuery(
      "SELECT countIf(NOT (startsWith(key, {heads:String}) OR startsWith(key, {pieces:String}))) AS n FROM facts",
      List(nativeTable), List("heads" -> Parameter.Text(nativePrefix(SessionProjection.headsNamespace)),
        "pieces" -> Parameter.Text(nativePrefix(SessionProjection.piecesNamespace)))))(_.whole("n")).head
    requireAt(focus, outside == 0L, Refusal.InvalidRecord)
    val remaining = mutable.LinkedHashSet.from(census(unit, kind).map(_._1))
    val directory = if (kind == Logical.AdmissionAccount) ChronicleKinds.User else ChronicleKinds.Member
    val where = if (kind == Logical.AdmissionAccount) " WHERE JSONExtractBool(body, 'enabled')" else ""
    val table = SnapshotTable("directory", directory.name, "")
    val weight = s"length(key) + ${Measure.HeaderBytes}"
    val (n, bytes) = bounded(unit, focus, SnapshotQuery(s"SELECT count() AS n, sum($weight) AS bytes FROM directory$where", List(table), Nil)) { r =>
      r.whole("n") -> r.whole("bytes")
    }.head
    requireAt(focus, n <= CensusRows && bytes <= byteRoom(unit.maxAnswerBytes), Refusal.Limit)
    val keys = bounded(unit, focus, SnapshotQuery(s"SELECT key FROM directory$where ORDER BY key LIMIT ${n + 1L}", List(table), Nil))(_.text("key"))
    requireAt(focus, keys.size == n, Refusal.InvalidRecord)
    var missing = Option.empty[Key]
    keys.foreach { address =>
      val required = checked(focus) {
        if (kind == Logical.AdmissionAccount) {
          val user = Stored.text(directory, address)
          requireAt(focus, directory.key(user) == address, Refusal.InvalidRecord)
          accountFacts(user)
        } else {
          val Vector(g, a) = (Stored.parts(directory, address): @unchecked)
          val group = Stored.id(directory, g); val account = Stored.text(directory, a)
          requireAt(focus, directory.key(group, account) == address, Refusal.InvalidRecord)
          memberFacts(account, group)
        }
      }
      required.map(key).foreach { k =>
        if (!remaining.remove(k) && missing.isEmpty) missing = Some(k)
      }
    }
    remaining.headOption.orElse(missing).foreach(refuse(_, Refusal.MissingLink))
    Option.when(kind == Logical.AdmissionAccount)(NextMembers)
  }

  private def nativeKind(kind: Logical, ns: String): String =
    projection(record(kind, ns, "a", Option.when(kind == Logical.AdmissionMember)(SizedGroup))).kind

  /** The other ordering is not a wire cursor. Exhaust the bounded native census before sorting or paging it. */
  private def census(view: ReadView, kind: Logical): Vector[(Key, Record)] = Namespaces.flatMap { ns =>
    val focus = prefix(kind, ns)
    val stem = nativePrefix(ns)
    val native = nativeKind(kind, ns)
    val table = SnapshotTable("facts", native, stem)
    val weight = s"${Measure.deletion(native, "")} + length(key) + length(s1) + length(s2)"
    val invalid = "body != '' OR n1 != 0 OR n2 != 0 OR t1 != 0 OR notEmpty(a1) OR notEmpty(a2)"
    val (n, bytes, bad) = bounded(view, focus, SnapshotQuery(
      s"SELECT count() AS n, sum($weight) AS bytes, countIf($invalid) AS bad FROM facts", List(table), Nil)) { r =>
      (r.whole("n"), r.whole("bytes"), r.whole("bad"))
    }.head
    val population = new Population(view.maxAnswerBytes)
    population.allow(focus, n, bytes)
    requireAt(focus, bad == 0L, Refusal.InvalidRecord)

    // Keep AdmissionRead's seek/continuation and decoding; bound its physical statement as well as
    // its answer. The prefix (not LIMIT) determines the snapshot work, including older versions and granules.
    val reads = retrieval(ns).reads(new ReadView {
      export view.{head, stamp, maxAnswerBytes, get, getAll, staged}
      def select[A](q: SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] =
        refuse(focus, Refusal.Limit) // the compact answer has no physical key to audit
      def range(r: KeyRange): Vector[Row] = {
        requireAt(focus, r.kind == native && r.prefix == stem && !r.reverse, Refusal.InvalidRecord)
        val where = r.beyond.fold("")(_ => " WHERE key > {after:String}")
        bounded(view, focus, SnapshotQuery(s"SELECT key, s1, s2 FROM facts$where ORDER BY key LIMIT ${r.limit}",
          List(table), r.beyond.toList.map("after" -> Parameter.Text(_)))) { r =>
          val account = r.text("s1"); val group = r.text("s2")
          val fact = checked(focus)(record(kind, ns, decode64(account), Option.when(kind == Logical.AdmissionMember)(decode64(group))))
          admissible(fact)
          val actual = Row(native, r.text("key"), "", Columns.empty.copy(s1 = account, s2 = group))
          requireAt(key(fact), projection(fact) == actual, Refusal.InvalidRecord)
          actual
        }
      }
    })
    // An admitted census always fits several maximum-width native rows. Otherwise AdmissionRead may
    // use its compact codec, whose reply omits the physical address we need to audit.
    requireAt(focus, view.maxAnswerBytes >= AuditAnswerBytes, Refusal.Limit)
    def walk[A](page: Option[A] => AdmissionPage[A], make: A => Record): Vector[(Key, Record)] = {
      val out = Vector.newBuilder[(Key, Record)]
      var after = Option.empty[A]
      var past = Option.empty[String]
      var more = true
      while (more) {
        val found = checked(focus)(page(after))
        found.rows.foreach { value =>
          val fact = make(value)
          val k = key(fact)
          val native = projection(fact)
          past.foreach { last =>
            requireAt(k, last != native.key, Refusal.Duplicate)
            requireAt(k, textOrder.lt(last, native.key), Refusal.InvalidCursor)
          }
          population.add(k, Measure.of(native))
          out += k -> fact
          past = Some(native.key)
        }
        requireAt(focus, found.next.forall(next => found.rows.lastOption.contains(next) && !after.contains(next)), Refusal.InvalidCursor)
        after = found.next
        more = after.nonEmpty
      }
      requireAt(focus, population.matches(n, bytes), Refusal.InvalidRecord)
      out.result()
    }
    if (kind == Logical.AdmissionAccount) walk[String](reads.admissionAccounts(_, NativePageRows), Record.AdmissionAccount(ns, _))
    else walk[AdmissionEdge](reads.admissionMemberships(_, NativePageRows), e => Record.AdmissionMember(ns, e.account, e.group))
  }.sortBy(_._1)(using keyOrder)

  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    refuse(obligation.parent, Refusal.UnrepresentableStaging)
}

private[clickhouse] object ClickHouseTransferSearchAdmission {
  private val Namespaces = Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace).sorted(using textOrder)
  val CensusRows = 4
  private val NativePageRows = 2
  private val CensusBytes = 32L * 1024
  private val WorkCopies = 8L // native answer, decoded ids, logical keys/frames and sorted census
  private val ScanRows = 131072L
  private val ScanBytes = 128L * 1024 * 1024
  private val ScanMemory = 128L * 1024 * 1024
  private val ScanLimitCodes = Set(158, 241, 307)
  // Conservative bound for two rows with both bounded encoded components in key and columns.
  private val AuditAnswerBytes = 2L * (Measure.HeaderBytes + Namespaces.map(_.length).max + 8L * RetrievalChecks.MaxSourceIdBytes)
  private val SizedGroup = new UUID(0L, 0L).toString
  private val NextMembers = utf8("admission-members")
  private val settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, max_memory_usage=$ScanMemory, read_overflow_mode='throw'"

  private def byteRoom(answer: Long): Long = CensusBytes.min(answer / WorkCopies)
  private final class Population(answer: Long) {
    private var rows = 0L
    private var bytes = 0L
    def allow(k: Key, n: Long, size: Long): Unit =
      requireAt(k, answer >= AuditAnswerBytes && n <= CensusRows && size <= byteRoom(answer), Refusal.Limit)
    def add(k: Key, size: Long): Unit = {
      allow(k, rows + 1, bytes + size)
      rows += 1; bytes += size
    }
    def matches(n: Long, size: Long): Boolean = rows == n && bytes == size
  }
  private def bounded[A](view: ReadView, k: Key, query: SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] =
    try view.select(query.copy(text = query.text + settings))(decode)
    catch {
      case _: AnswerTooLarge => refuse(k, Refusal.Limit)
      case e: ClickHouseFailure if e.exception.exists(ScanLimitCodes) => refuse(k, Refusal.Limit)
    }
  private def fixed(view: ReadView, at: ExportWitness.Target): Unit =
    if (view.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
  private def refuse(k: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  private def requireAt(k: Key, ok: Boolean, code: Refusal): Unit = if (!ok) refuse(k, code)
  private def checked[A](k: Key)(work: => A): A = try work catch {
    case _: IllegalArgumentException | _: RetrievalError | _: chronicle.StorageFailure => refuse(k, Refusal.InvalidRecord)
  }
  private def prefix(kind: Logical, ns: String): Key = Key(kind, Vector(Part.Text(ns)))
  private def nativePrefix(ns: String): String = Base64.getUrlEncoder.withoutPadding().encodeToString(ns.getBytes(UTF_8)) + "/"
  private def decode64(s: String): String = new String(Base64.getUrlDecoder.decode(s), UTF_8)
  private def retrieval(ns: String): ClickHouseRetrieval =
    new ClickHouseRetrieval(ns, None, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
  // Raw logical text after a kind tag and (for members) the two UUID longs. This stays within
  // the seam's generic position allowance even for a long disabled User with no priced fact.
  private def parentsCursor(last: Key): Bytes = last.parts match {
    case Vector(Part.Text(account)) if last.kind == Logical.User => last.kind.id.toByte +: utf8(account)
    case Vector(Part.Id(group), Part.Text(account)) if last.kind == Logical.Member =>
      val head = ByteBuffer.allocate(1 + 2 * java.lang.Long.BYTES).put(last.kind.id.toByte)
        .putLong(group.getMostSignificantBits).putLong(group.getLeastSignificantBits)
      head.array().toVector ++ utf8(account)
    case _ => refuse(last, Refusal.InvalidCursor)
  }
  private def readParent(bytes: Bytes): Key = {
    val in = ByteBuffer.wrap(bytes.toArray)
    val last = if (!in.hasRemaining) throw TransferFailure(Refusal.InvalidCursor) else in.get().toInt match {
      case id if id == Logical.User.id =>
        Key(Logical.User, Vector(Part.Text(UTF_8.decode(in).toString)))
      case id if id == Logical.Member.id && in.remaining() >= 2 * java.lang.Long.BYTES =>
        val group = new UUID(in.getLong(), in.getLong())
        key(Record.Member(group, UTF_8.decode(in).toString))
      case _ => throw TransferFailure(Refusal.InvalidCursor)
    }
    requireAt(last, parentsCursor(last) == bytes, Refusal.InvalidCursor)
    last
  }
  private def record(kind: Logical, ns: String, account: String, group: Option[String]): Record = (kind, group) match {
    case (Logical.AdmissionAccount, None) => Record.AdmissionAccount(ns, account)
    case (Logical.AdmissionMember, Some(g)) => Record.AdmissionMember(ns, account, g)
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }
  private def fields(fact: Record): (String, String, Option[String]) = fact match {
    case r: Record.AdmissionAccount => (r.namespace, r.account, None)
    case r: Record.AdmissionMember => (r.namespace, r.account, Some(r.group))
    case _ => throw TransferFailure(Refusal.UnrepresentableStaging, Some(fact.kind))
  }
  private def admissible(fact: Record): Unit = {
    val (ns, account, group) = fields(fact)
    // Do not feed a malformed surrogate to the UTF-8 transfer encoder to locate the refusal.
    val encoder = UTF_8.newEncoder()
    val scope = if (encoder.canEncode(ns)) prefix(fact.kind, ns) else Key(fact.kind, Vector.empty)
    requireAt(scope, Namespaces.contains(ns) && account.nonEmpty && RetrievalChecks.idWithinBound(account) && encoder.canEncode(account), Refusal.InvalidRecord)
    val canonical = checked(scope)(group.forall(g => UUID.fromString(g).toString == g))
    requireAt(scope, canonical, Refusal.InvalidRecord)
  }
  private def accountFacts(id: String): Vector[Record] = Namespaces.map(Record.AdmissionAccount(_, id))
  private def memberFacts(id: String, group: UUID): Vector[Record] = Namespaces.map(Record.AdmissionMember(_, id, group.toString))
  private def expected(row: Record): Vector[Record] = row match {
    case r: Record.User if r.enabled => accountFacts(r.id)
    case _: Record.User => Vector.empty
    case r: Record.Member => memberFacts(r.user, r.group)
    case _ => refuse(key(row), Refusal.InvalidRecord)
  }
  private def parent(row: Record): Key = row match {
    case r: Record.AdmissionAccount => Key(Logical.User, Vector(Part.Text(r.account)))
    case r: Record.AdmissionMember => key(Record.Member(UUID.fromString(r.group), r.account))
    case _ => refuse(key(row), Refusal.InvalidRecord)
  }
}

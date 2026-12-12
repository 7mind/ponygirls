package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{EmbeddingLedger, EmbeddingSpaceDescriptor, IndexProfile, OwnerTarget, StorageFailure}
import chronicle.storage.transfer.{ExportWitness, Refusal, TransferFailure}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{ClickHouseFailure, Columns, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, StagedTable, UnitLimits}
import ponygirls.retrieval.{EmbeddingManifest, EmbeddingSpace, ManifestLedger, ManifestSource, RetrievalError, Vectors}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestHistory, ClickHouseManifestLedger}

/** Product-only inverse of kinds 13–16. Control supplies a view already checked at the exact witnessed native
  * head (including its commit token); this file never opens a unit, promotes a row or installs an index. */
private[clickhouse] object ClickHouseTransferRegistry {
  import ClickHouseTransferRegistryBlocks as Blocks
  import ClickHouseTransferKindSeam.{Cost, FrozenRecord, NativeIdentity}

  private val adoptionNamespace = EmbeddingLedger.namespace
  val kinds: Set[Logical] = Set(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget)
  private val order = Vector(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget)
  val CensusRows = 512
  val CensusKeyBytes = BlockBytes.toLong
  val CensusNativeBytes = 8L * BlockBytes
  private val PhysicalRows = 65536
  private val PhysicalBytes = 32L * BlockBytes
  private val MemoryBytes = 96L * BlockBytes
  private val ReadLimitCodes = Set(158, 241, 307) // TOO_MANY_ROWS, MEMORY_LIMIT_EXCEEDED, TOO_MANY_BYTES
  private val PageCandidates = 16
  private val PageNativeBytes = 4L * BlockBytes
  private val PageValueBytes = 4L * BlockBytes
  private val Micros = 1000

  private def check(ok: Boolean, code: Refusal, kind: Logical, k: Option[Key]): Unit =
    if (!ok) throw TransferFailure(code, Some(kind), k.map(rangeOf))
  def requireKey(ok: Boolean, code: Refusal, k: Key): Unit = check(ok, code, k.kind, Some(k))
  private def textKey(kind: Logical, id: String): Key = Key(kind, Vector(Part.Text(id)))
  def rangeError(code: Refusal, k: Key): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  private def native(kind: Logical): Kind = kind match {
    case Logical.Space => SpaceRow.kind
    case Logical.Profile => ProfileRow.kind
    case Logical.OwnerTarget => TargetRow.kind
    case Logical.User => UserRow.kind
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }
  private def name(k: Key, code: Refusal): String = k.parts match {
    case Vector(Part.Text(id)) if Keys.fits(id) && !id.contains('\u0000') => utf8(id); id
    case _ => rangeError(code, k)
  }
  def address(k: Key): NativeIdentity = if (k.kind == Logical.Adoption) {
    NativeIdentity(ClickHouseManifestLedger.Kind, ClickHouseManifestHistory.nativeKey(adoptionNamespace, place(k)))
  } else NativeIdentity(native(k.kind).name, native(k.kind).key(name(k, Refusal.Limit)))

  private def atHead(view: ReadView, at: ExportWitness.Target): Unit = {
    // This is a cheap extra check, not a substitute for the control's native witness check.
    if (view.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
  }

  final case class AdoptionTail(place: Long, id: String)
  final case class AdoptionInput(manifest: EmbeddingManifest, source: ManifestSource, at: java.time.Instant) {
    override def toString: String = "AdoptionInput(<redacted>)"
  }

  /** A frozen census carries the previous tail across every page; so must the caller of the product writer.
    * Pass None only at the start. In particular, adopt's already-current answer is not a successful write. */
  def nextAdoption(previous: Option[AdoptionTail], r: Record.Adoption): AdoptionTail = {
    val k = key(r)
    requireKey(r.namespace == adoptionNamespace, Refusal.InvalidRecord, k)
    val prior = previous.fold(0L)(_.place)
    requireKey(prior >= 0L && prior < Long.MaxValue && r.position == prior + 1 && r.position < Long.MaxValue, Refusal.InvalidDensity, k)
    requireKey(previous.forall(_.id != r.id), Refusal.InvalidDensity, k)
    requireKey(r.position <= CensusRows, Refusal.Limit, k)
    AdoptionTail(r.position, r.id)
  }
  def adoption(r: Record.Adoption): AdoptionInput = {
    val k = key(r)
    requireKey(r.namespace == adoptionNamespace && r.position > 0 && !r.adoptedAt.isBefore(ManifestLedger.FirstTime) &&
      !r.adoptedAt.isAfter(ManifestLedger.LastTime) && r.adoptedAt.getNano % Micros == 0, Refusal.InvalidRecord, k)
    val bytes = r.document match {
      case Value.Opaque(bytes) => requireKey(bytes.size <= EmbeddingManifest.MaxBytes, Refusal.Limit, k); bytes
      case _ => rangeError(Refusal.InvalidBytes, k)
    }
    val document = Blocks.text(bytes, k)
    val manifest = try EmbeddingManifest.parse(document) catch { case _: RetrievalError => rangeError(Refusal.InvalidRecord, k) }
    requireKey(document == manifest.json.noSpaces && manifest.id == r.id, Refusal.InvalidRecord, k)
    AdoptionInput(manifest, if (r.reported) ManifestSource.Reported else ManifestSource.Declared, r.adoptedAt)
  }

  /** Start at zero for each kind and carry across all frozen pages, including User for reverse owner coverage.
    * Charge actual product weights returned by `cost` (the authority codec prices User). Bounding singletons alone
    * cannot admit a complete locator census. */
  final case class Census private[ClickHouseTransferRegistry] (kind: Logical, keyBudget: Long, rows: Int, keyBytes: Long, nativeBytes: Long) {
    def add(k: Key, weight: Long): Census = {
      val bytes = utf8(address(k).key).size
      requireKey(k.kind == kind, Refusal.InvalidRecord, k)
      requireKey(rows < CensusRows && bytes <= keyBudget - keyBytes && weight > 0L && weight <= CensusNativeBytes - nativeBytes, Refusal.Limit, k)
      copy(rows = rows + 1, keyBytes = keyBytes + bytes, nativeBytes = nativeBytes + weight)
    }
  }
  /** Preflight starts this for each family even when its stream is empty, with the target's configured answer cap.
    * User is included because owner coverage independently reads its locator census. */
  def startCensus(kind: Logical, answerBytes: Long): Census = startCensus(kind, answerBytes, None)
  private def startCensus(kind: Logical, answerBytes: Long, focus: Option[Key]): Census = {
    val answer = ReadLimits.of(answerBytes).answerBytes
    val envelope = if (kind == Logical.Adoption) 0L else (CensusRows + 1) * Measure.HeaderBytes
    check(answer >= envelope, Refusal.Limit, kind, focus)
    Census(kind, CensusKeyBytes.min(answer - envelope), 0, 0L, 0L)
  }

  def space(r: Record.Space, descriptor: Json): EmbeddingSpaceDescriptor = {
    val k = key(r)
    name(k, Refusal.Limit)
    val embedding = try EmbeddingSpace.verified(r.id, descriptor) catch { case _: RetrievalError => rangeError(Refusal.InvalidRecord, k) }
    requireKey(embedding.dimensions == r.width && embedding.id == r.id, Refusal.InvalidRecord, k)
    embedding
  }
  def profile(r: Record.Profile, descriptor: Json): StoredProfile = {
    val k = key(r)
    name(k, Refusal.Limit)
    requireKey(Keys.fits(r.space) && !r.space.contains('\u0000') && r.policy.length <= Blocks.BodyBytes && Measure.json(r.policy) <= Blocks.BodyBytes, Refusal.Limit, k)
    requireKey(java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(r.space) &&
      java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(r.policy), Refusal.InvalidRecord, k)
    StoredProfile(r.id, r.space, r.policy, descriptor)
  }
  def ownerTarget(r: Record.OwnerTarget): (String, OwnerTarget) = {
    val k = key(r)
    name(k, Refusal.Limit)
    requireKey(Keys.fits(r.profile) && !r.profile.contains('\u0000'), Refusal.Limit, k)
    requireKey(r.epoch >= 0 && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(r.profile), Refusal.InvalidRecord, k)
    r.owner -> OwnerTarget(r.profile, r.epoch)
  }

  /** The source-closure pass supplies the actual typed records, not just a claim that the key exists. */
  def checkLinks(row: Record, resolve: Key => Option[Record]): Unit = links(row).foreach {
    case Link.Exact(required) => requireKey(resolve(required).exists(key(_) == required), Refusal.MissingLink, key(row))
    case _ => rangeError(Refusal.InvalidRecord, key(row))
  }

  def checkOwnerCoverage(user: Key, hasTarget: Key => Boolean): Unit = {
    val target = Key(Logical.OwnerTarget, user.parts)
    requireKey(user.kind == Logical.User && hasTarget(target), Refusal.MissingLink, target)
  }

  /** Retained registrations need not be executable. Only a collision with a supplied declaration is checked. */
  def checkDeclaration(row: Record, descriptor: Json, declared: Seq[IndexProfile]): Unit = row match {
    case s: Record.Space => declared.filter(_.embedding.id == s.id).foreach { p =>
      requireKey(p.embedding.json == descriptor, Refusal.Deployment, key(s))
    }
    case r: Record.Profile => declared.filter(_.profile == r.id).foreach { p =>
      requireKey(p.embedding.id == r.space && p.policy.toString == r.policy && p.descriptor == descriptor, Refusal.Deployment, key(r))
    }
    case _ => ()
  }

  /** The inventories and DDL must share this exact allowlist. Retained descriptors have passed `space`; neither a
    * profile label nor a matching physical table-name prefix can authorize a different width. */
  def requiredVectorTables(retained: Seq[EmbeddingSpaceDescriptor], declared: Seq[IndexProfile]): List[StagedTable] = {
    val widths = retained.map(_.dimensions) ++ declared.map(_.embedding.dimensions)
    widths.foreach(Vectors.dimensions)
    ChronicleTables.all(widths)
  }

  /** One product version. The control adds its own header, deletions, progress and receipt and tests the combined
    * unit. This prices the actual read/row and canonical materialization before admitting it, including a blocked
    * descriptor (which must be assembled whole for the product codec). No stages are created by these four kinds. */
  def cost(r: Record, frozen: FrozenRecord, declared: Seq[IndexProfile], units: UnitLimits, answerBytes: Long): IO[Cost] =
    measure(r, frozen, declared, units, answerBytes).map(_._1)

  def measure(r: Record, frozen: FrozenRecord, declared: Seq[IndexProfile], units: UnitLimits,
    answerBytes: Long): IO[(Cost, Option[EmbeddingSpaceDescriptor])] = IO.defer {
    val k = key(r)
    val census = startCensus(r.kind, answerBytes, Some(k))
    val answer = ReadLimits.of(answerBytes).answerBytes
    // Reserve capacity for the whole canonical wire value and known product framing before opening any windows.
    // Exact row/JSON prices (which can grow on re-encoding) are still checked after the value is proved.
    def descriptorLimit(frame: Row, placeholder: Long): Long = {
      val native = Measure.of(frame) - placeholder
      val line = RawFiles.maxControlLine(frame) - placeholder
      (units.bytes - Measure.HeaderBytes - native).min(units.rowJson.toLong - line)
        .min(answer - native).min(PageNativeBytes - native).min(Blocks.BodyBytes.toLong)
    }
    def descriptor(frame: => Row, placeholder: Long): IO[(Json, Bytes)] = {
      val limit = values(r).head._2 match {
        case _: Value.Blocked => descriptorLimit(frame, placeholder)
        case _ => Blocks.ValueBytes.toLong
      }
      Blocks.descriptor(r, frozen, limit)
    }
    def priced(row: Row, canonicalBytes: Long): Cost = {
      val measure = Measure.of(row)
      val line = RawFiles.maxControlLine(row)
      Blocks.syntax(row.body, k)
      requireKey(canonicalBytes <= Blocks.ValueBytes && utf8(row.body).size <= Blocks.BodyBytes && measure <= PageNativeBytes &&
        measure <= answer && line <= units.rowJson &&
        units.rows >= 2 && measure <= units.bytes - Measure.HeaderBytes, Refusal.Limit, k)
      census.add(k, measure)
      Cost(1L, measure, line, 0L, 0L, Vector.empty, 0, Set.empty, additionalConsumed = 0)
    }
    r match {
      case a: Record.Adoption => IO {
        val input = adoption(a)
        // Price existing ledger columns, never use this projection to put or predict an adoption.
        val micros = java.time.temporal.ChronoUnit.MICROS.between(java.time.Instant.EPOCH, input.at)
        val row = Row(ClickHouseManifestLedger.Kind, ClickHouseManifestHistory.nativeKey(a.namespace, a.position), input.manifest.json.noSpaces,
          Columns.empty.copy(s1 = a.id, s2 = if (a.reported) "reported" else "declared", t1 = micros))
        priced(row, 0L) -> None
      }
      case s: Record.Space => descriptor(Row(SpaceRow.kind.name, SpaceRow.kind.key(name(k, Refusal.Limit)), "", Columns.empty), 0L).map { (descriptor, bytes) =>
        val canonical = io.circe.parser.parse(Blocks.text(bytes, k)).getOrElse(rangeError(Refusal.InvalidRecord, k))
        val value = space(s, canonical)
        checkDeclaration(s, descriptor, declared)
        priced(SpaceRow.row(value), bytes.size.toLong) -> Some(value)
      }
      case p: Record.Profile => descriptor(ProfileRow.row(profile(p, Json.Null)), Json.Null.noSpaces.length.toLong).map { (descriptor, bytes) =>
        checkDeclaration(p, descriptor, declared)
        priced(ProfileRow.row(profile(p, descriptor)), bytes.size.toLong) -> None
      }
      case t: Record.OwnerTarget => IO(priced(TargetRow.row(ownerTarget(t)), 0L) -> None)
      case _ => IO.raiseError(TransferFailure(Refusal.InvalidRecord, Some(r.kind)))
    }
  }

  private final case class Locator(logical: Key, nativeKey: String, weight: Long, bodyBytes: Long)
  private def bounded[A](view: ReadView, kind: Logical, sql: String, prefix: String, params: List[(String, Parameter)], at: Option[Key])
    (decode: ponygirls.clickhouse.Record => A): Vector[A] = {
    val settings = s" SETTINGS max_threads=1, max_rows_to_read=$PhysicalRows, max_bytes_to_read=$PhysicalBytes, max_memory_usage=$MemoryBytes, read_overflow_mode='throw'"
    val name = if (kind == Logical.Adoption) ClickHouseManifestLedger.Kind else native(kind).name
    try view.select(SnapshotQuery(sql + settings, List(SnapshotTable("registry", name, prefix)), params))(decode)
    catch { case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes.contains) =>
      throw TransferFailure(Refusal.Limit, Some(kind), at.map(rangeOf))
    }
  }
  private def weight(kind: Logical): String =
    s"${Measure.HeaderBytes + native(kind).name.length} + length(key) + length(body) + length(s1) + length(s2)"

  private def locator(kind: Logical, held: String, cost: Long, bodyBytes: Long): Locator = {
    val id = try Keys.textOf(held) catch { case _: IllegalArgumentException => throw TransferFailure(Refusal.InvalidRecord, Some(kind)) }
    val k = textKey(kind, id)
    requireKey(native(kind).key(name(k, Refusal.Limit)) == held, Refusal.InvalidRecord, k)
    Locator(k, held, cost, bodyBytes)
  }

  /** `%` and `/` make product order differ from unsigned UTF-8 order. Work at late and empty pages is charged
    * identically: the narrowest complete native prefix here is the kind. The server may read that whole prefix and
    * surrounding index granules even with a small returned limit. Suppress keys server-side if their aggregate
    * answer would exceed the budget. No body is returned here. */
  private def census(view: ReadView, kind: Logical): Vector[Locator] = {
    val plan = startCensus(kind, view.maxAnswerBytes)
    val budget = plan.keyBudget
    val sql = s"SELECT if(sum(key_bytes) OVER () <= $budget, key, '') AS native_key, key_bytes, weight, body_bytes, arrays FROM " +
      s"(SELECT key, length(key) AS key_bytes, ${weight(kind)} AS weight, length(body) AS body_bytes, length(a1) + length(a2) AS arrays FROM registry ORDER BY key LIMIT ${CensusRows + 1})"
    val rows = bounded(view, kind, sql, "", Nil, None)(r => (r.text("native_key"), r.whole("key_bytes"), r.whole("weight"), r.whole("body_bytes"), r.whole("arrays")))
    check(rows.size <= CensusRows && rows.forall(_._2 <= budget) && rows.iterator.map(_._2).sum <= budget, Refusal.Limit, kind, None)
    val locators = rows.map { (key, _, bytes, bodyBytes, arrays) =>
      val found = locator(kind, key, bytes, bodyBytes)
      requireKey(arrays == 0, Refusal.InvalidRecord, found.logical)
      found
    }.sortBy(_.logical)(using keyOrder)
    locators.foldLeft(plan)((c, l) => c.add(l.logical, l.weight))
    locators
  }

  private def lookup(view: ReadView, k: Key): Locator = {
    val id = native(k.kind).key(name(k, Refusal.InvalidRecord))
    bounded(view, k.kind, s"SELECT ${weight(k.kind)} AS weight, length(body) AS body_bytes, length(a1) + length(a2) AS arrays FROM registry WHERE key = {held:String} LIMIT 2",
      id, List("held" -> Parameter.Text(id)), Some(k))(r => (r.whole("weight"), r.whole("body_bytes"), r.whole("arrays"))) match {
      case Vector((weight, bodyBytes, arrays)) => requireKey(arrays == 0, Refusal.InvalidRecord, k); Locator(k, id, weight, bodyBytes)
      case Vector() => rangeError(Refusal.MissingLink, k)
      case _ => rangeError(Refusal.Duplicate, k)
    }
  }

  private final case class Product(record: Record, descriptorBytes: Option[Bytes])
  private def product(view: ReadView, l: Locator, work: Blocks.Materialization, framed: Boolean): Option[Product] = {
    val k = l.logical
    val answer = ReadLimits.of(view.maxAnswerBytes).answerBytes
    requireKey(l.weight <= answer && l.weight <= PageNativeBytes && l.bodyBytes <= Blocks.BodyBytes, Refusal.Limit, k)
    val rows = bounded(view, k.kind, "SELECT key, body, s1, s2, n1, n2, t1 FROM registry WHERE key = {held:String} LIMIT 2",
      l.nativeKey, List("held" -> Parameter.Text(l.nativeKey)), Some(k)) { r =>
      Row(native(k.kind).name, r.text("key"), r.text("body"), Columns.empty.copy(s1 = r.text("s1"), s2 = r.text("s2"),
        n1 = r.whole("n1"), n2 = r.whole("n2"), t1 = r.whole("t1")))
    }
    val row = rows match {
      case Vector(row) if row.key == l.nativeKey && Measure.of(row) == l.weight => row
      case _ => rangeError(Refusal.TargetChanged, k)
    }
    Blocks.syntax(row.body, k)
    try k.kind match {
      case Logical.Space =>
        val json = io.circe.parser.parse(row.body).getOrElse(rangeError(Refusal.InvalidRecord, k))
        work.canonical(json, k, framed).map { bytes =>
          val space = SpaceRow.checked(row)
          Product(Record.Space(space.id, space.dimensions, Blocks.value(json, bytes)), Some(bytes))
        }
      case Logical.Profile =>
        val profile = ProfileRow.checked(row)
        work.canonical(profile.descriptor, k, framed).map(bytes =>
          Product(Record.Profile(profile.profile, profile.space, profile.policy, Blocks.value(profile.descriptor, bytes)), Some(bytes)))
      case Logical.OwnerTarget =>
        val (owner, target) = TargetRow.checked(row)
        Some(Product(Record.OwnerTarget(owner, target.profile, target.epoch), None))
      case _ => rangeError(Refusal.InvalidRecord, k)
    } catch { case _: StorageFailure => rangeError(Refusal.InvalidRecord, k) }
  }

  private def position(kind: Logical, witness: ExportWitness.Target, after: Option[Cursor]): Option[Key] = after.map { cur =>
    cur.check(kind, witness.snapshot)
    cur.position match {
      case CursorPosition.Keyset(last) => last
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    }
  }
  private def place(k: Key): Long = k.parts match {
    case Vector(Part.Text(ns), Part.Num(n)) if ns == adoptionNamespace && n > 0L => n
    case _ => rangeError(Refusal.InvalidCursor, k)
  }
  def readAdoption[A](work: => A): A =
    try work
    catch {
      case _: ClickHouseManifestHistory.Limit => throw TransferFailure(Refusal.Limit, Some(Logical.Adoption), Some(rangeOf(textKey(Logical.Adoption, adoptionNamespace))))
      case _: ClickHouseManifestHistory.InvalidDensity => throw TransferFailure(Refusal.InvalidDensity, Some(Logical.Adoption), Some(rangeOf(textKey(Logical.Adoption, adoptionNamespace))))
      case _: ClickHouseManifestHistory.InvalidRow => throw TransferFailure(Refusal.InvalidRecord, Some(Logical.Adoption), Some(rangeOf(textKey(Logical.Adoption, adoptionNamespace))))
    }

  private def adoptions(view: ReadView, last: Option[Key], count: Int): (Vector[Record], Boolean) = {
    val after = last.map(place)
    val before = after.map { p =>
      val r = readAdoption(ClickHouseManifestHistory.get(view, adoptionNamespace, p, PageNativeBytes))
        .getOrElse(rangeError(Refusal.InvalidCursor, last.get))
      AdoptionTail(p, r.adoption.manifest.id)
    }
    val got = readAdoption(ClickHouseManifestHistory.seek(view, adoptionNamespace, after, count, PageNativeBytes))
    var prior = before
    val rows = got.rows.map { r =>
      val record: Record.Adoption = Record.Adoption(adoptionNamespace, r.place, r.adoption.manifest.id, Value.Opaque(utf8(r.document)),
        r.adoption.source == ManifestSource.Reported, r.adoption.adoptedAt)
      prior = Some(nextAdoption(prior, record))
      adoption(record)
      record
    }
    rows -> got.more
  }

  def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page =
    readPage(view, at, kind, after, bounds).page

  /** Canonical descriptor work: every rendering of an inline descriptor on the way to the checked page (the first,
    * the frame size's and the contract page check's), including a rendered candidate not emitted. */
  final case class PageRead(page: Page, expandedBytes: Long)
  def readPage(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): PageRead = {
    atHead(view, at)
    check(kinds(kind), Refusal.InvalidRecord, kind, None)
    val last = position(kind, at, after)
    val cap = bounds.records.min(PageCandidates)
    val work = new Blocks.Materialization(PageValueBytes)
    val selected: (Iterator[(Key, () => Option[Product])], Int, Boolean) = if (kind == Logical.Adoption) {
      val (rows, rest) = adoptions(view, last, cap)
      (rows.iterator.map(r => key(r) -> (() => Some(Product(r, None)))), rows.size, rest)
    } else {
      last.foreach(name(_, Refusal.InvalidCursor))
      val keys = census(view, kind)
      last.foreach(k => requireKey(keys.exists(_.logical == k), Refusal.InvalidCursor, k))
      val afterLast = keys.dropWhile(l => last.exists(!keyOrder.lt(_, l.logical)))
      var budget = PageNativeBytes
      val admitted = afterLast.take(cap).takeWhile { l =>
        val fits = l.weight <= budget
        if (fits) budget -= l.weight
        fits
      }
      if (admitted.isEmpty) afterLast.headOption.foreach(l => rangeError(Refusal.Limit, l.logical))
      (admitted.iterator.map(l => l.logical -> (() => product(view, l, work, framed = true))), admitted.size, admitted.size < afterLast.size)
    }
    val (candidates, total, more) = selected
    val records = Vector.newBuilder[Record]
    var framed = 0L
    var emitted = 0
    var full = false
    while (!full && candidates.hasNext) {
      val (focus, load) = candidates.next()
      load() match {
        case Some(item) =>
          val frame = encode(item.record).size.toLong
          if (frame > bounds.bytes - framed) {
            requireKey(emitted > 0, Refusal.Limit, focus); full = true
          } else {
            records += item.record; emitted += 1; framed += frame
          }
        case None =>
          requireKey(emitted > 0, Refusal.Limit, focus); full = true
      }
    }
    val rows = records.result()
    val next = Option.when(more || emitted < total)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(rows.last))))
    val result = Page(rows, next)
    result.check(kind, after, at.snapshot, bounds)
    PageRead(result, work.written)
  }

  def productBlock(view: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = {
    atHead(view, at)
    val k = o.parent
    requireKey(o.binding == at.reservation.binding && (k.kind == Logical.Space || k.kind == Logical.Profile) &&
      o.field == ValueField.Descriptor && o.form == ValueForm.SemanticJson && o.ref.length > BlockBytes &&
      offset >= 0 && offset < o.ref.length && offset % BlockBytes == 0, Refusal.InvalidBytes, k)
    requireKey(o.ref.length <= Blocks.ValueBytes, Refusal.Limit, k)
    val item = product(view, lookup(view, k), new Blocks.Materialization(Blocks.ValueBytes), framed = false)
      .getOrElse(rangeError(Refusal.Limit, k))
    requireKey(key(item.record) == k, Refusal.InvalidBytes, k)
    Blocks.window(o, offset, item.descriptorBytes.getOrElse(rangeError(Refusal.InvalidBytes, k)))
  }

  /** The normal seek has only the ledger namespace prefix; this census has the whole kind as its prefix.
    * It reads just keys, never documents. Beyond the admitted count or physical scan bound, refuse rather than
    * sampling the expected namespace. The namespace seek validates each key and the full rows independently. */
  private def auditLedger(view: ReadView): Unit = {
    val key = Key(Logical.Adoption, Vector(Part.Text(adoptionNamespace), Part.Num(1L)))
    val first = address(key).key
    val prefix = first.take(first.lastIndexOf('/') + 1)
    val sql = "SELECT count() AS total, countIf(NOT startsWith(key, {ns:String})) AS outside " +
      s"FROM (SELECT key FROM registry LIMIT ${CensusRows + 1})"
    bounded(view, Logical.Adoption, sql, "", List("ns" -> Parameter.Text(prefix)), Some(key))(r =>
      (r.whole("total"), r.whole("outside"))) match {
      case Vector((total, outside)) =>
        requireKey(total <= CensusRows, Refusal.Limit, key)
        requireKey(outside == 0L, Refusal.InvalidRecord, key)
      case _ => rangeError(Refusal.InvalidRecord, key)
    }
  }

  /** Continuation is the last checked canonical key bound to this witness. Reverse directory coverage is checked
    * even on an empty target family (an ordinary start otherwise invents missing targets). Extra registry values
    * get enumerated, not filtered by deployment, and are caught by the control's seal comparison. */
  def checkProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    atHead(view, at)
    def start(kind: Logical): String = s"next:${kind.id}:${at.snapshot.hex}"
    val (kind, previous) = after match {
      case None => order.head -> None
      case Some(bytes) =>
        if (bytes.size > CensusKeyBytes) throw TransferFailure(Refusal.InvalidCursor)
        val text = new String(bytes.toArray, java.nio.charset.StandardCharsets.US_ASCII)
        if (text.startsWith("next:")) {
          order.tail.find(start(_) == text).getOrElse(throw TransferFailure(Refusal.InvalidCursor)) -> None
        } else {
          val cursor = decodeCursor(text)
          check(kinds(cursor.kind), Refusal.InvalidCursor, cursor.kind, None)
          cursor.kind -> Some(cursor)
        }
    }
    if (after.isEmpty) auditLedger(view)
    val p = page(view, at, kind, previous, bounds)
    def membership(k: Logical): Set[Key] = census(view, k).iterator.map(_.logical).toSet
    val required = if (kind == Logical.Profile && p.records.nonEmpty) membership(Logical.Space)
    else if (kind == Logical.OwnerTarget && p.records.nonEmpty) membership(Logical.User) ++ membership(Logical.Profile)
    else Set.empty[Key]
    p.records.foreach { r => links(r).foreach {
      case Link.Exact(k) => requireKey(required(k), Refusal.MissingLink, key(r))
      case _ => rangeError(Refusal.InvalidRecord, key(r))
    }}
    if (kind == order.last && p.next.isEmpty) {
      val targets = membership(Logical.OwnerTarget)
      membership(Logical.User).foreach(checkOwnerCoverage(_, targets))
      None
    } else {
      // A family boundary has no prior key. Use a typed marker, not a forged before-first cursor.
      val next = p.next.map(encodeCursor).getOrElse(start(order(order.indexOf(kind) + 1)))
      Some(utf8(next))
    }
  }
}

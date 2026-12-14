package chronicle.storage.clickhouse

import cats.{Defer, Monad}
import cats.effect.IO
import cats.syntax.all.*
import chronicle.{DomainError, JsonUtf8Size, ProblemRows, StorageFailure}
import chronicle.storage.transfer.{Manifest as M, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{Row, UnitLimits}
import ponygirls.retrieval.ManifestVectorForm

private[clickhouse] object ClickHouseTransferPublicationCoreValues {
  import ClickHouseTransferRegistryBlocks as Blocks
  import ClickHouseTransferKindSeam.{Cost, FrozenRecord}

  def need(ok: Boolean, k: Key, reason: Refusal): Unit = if (!ok) throw TransferFailure(reason, Some(k.kind), Some(rangeOf(k)))
  def local[A](k: Key)(body: => A): A = try body catch {
    case e: TransferFailure if e.range.isEmpty => throw TransferFailure(e.code, Some(k.kind), Some(rangeOf(k)))
    case _: DomainError | _: IllegalArgumentException | _: ArithmeticException => throw TransferFailure(Refusal.InvalidRecord, Some(k.kind), Some(rangeOf(k)))
    case e: StorageFailure if e.state.contains("stored-row") => throw TransferFailure(Refusal.InvalidRecord, Some(k.kind), Some(rangeOf(k)))
  }
  def generationKey(source: UUID, id: UUID): Key = Key(Logical.Generation, Vector(Part.Id(source), Part.Id(id)))
  def effectivePlacement(placement: Placement): Unit = if (placement != Placement.Store) throw TransferFailure(Refusal.Placement, Some(Logical.FileExtent), Some(0))
  /** The Files entrances' gate: a directory reservation, served only by the parents built for exactly it. */
  def filesPlacement(placement: Placement, parents: ClickHouseTransferArchiveParents): Unit =
    ClickHouseTransferUploadsChecks.filesScope(placement, parents, Some(Logical.FileExtent), Some(0))
  def admitStage(row: Record.StagedGeneration): Nothing = throw TransferFailure(Refusal.UnrepresentableStaging, Some(row.kind), Some(rangeOf(key(row))))

  // Compact product JSON, canonical wire JSON, and extra bytes when compact JSON is itself a
  // quoted control-line string. None of these measures requires materializing a JSON document.
  final case class Size(compact: Long, plain: Long, escapes: Long) {
    def +(that: Size): Size = Size(compact + that.compact, plain + that.plain, escapes + that.escapes)
  }
  private val Null = Size(4, 4, 0)
  private def fixed(n: Long) = Size(n, n, 0)
  private def string(s: String, k: Key): Size = {
    need(s.length <= Blocks.BodyBytes, k, Refusal.Limit)
    val bytes = local(k)(JsonUtf8Size.string(s))
    val escapes = s.iterator.foldLeft(2L) { (n, c) => n + (c match {
      case '"' | '\\' => 2
      case control if Character.isISOControl(control) => 1
      case _ => 0
    }) }
    Size(bytes, bytes, escapes)
  }
  def shape(json: Json, k: Key): Size = {
    var nodes = 0
    def loop(j: Json, depth: Int): Size = {
      nodes += 1
      need(nodes <= 262144 && depth <= 64, k, Refusal.Limit)
      val s = j.fold(Null, b => fixed(if (b) 4 else 5), number => {
        val raw = number.toString.length
        need(raw <= 256, k, Refusal.Limit)
        val n = number.toBigDecimal.getOrElse(throw TransferFailure(Refusal.Limit, Some(k.kind), Some(rangeOf(k)))).bigDecimal.stripTrailingZeros
        val scale = n.scale.toLong; val digits = n.precision.toLong
        val length = if (n.signum == 0) 1L else (if (scale <= 0) digits - scale else if (scale >= digits) scale + 2 else digits + 1) + (if (n.signum < 0) 1 else 0)
        Size(raw, length, 0)
      }, string(_, k), xs => xs.foldLeft(fixed(2L + (xs.size - 1).max(0)))((n, v) => n + loop(v, depth + 1)),
        xs => xs.toIterable.foldLeft(fixed(2L + xs.size + (xs.size - 1).max(0))) { case (n, (field, v)) => n + string(field, k) + loop(v, depth + 1) })
      need(s.compact <= Blocks.ValueBytes && s.plain <= Blocks.ValueBytes, k, Refusal.Limit)
      s
    }
    loop(json, 0)
  }
  def window(json: Json, session: UUID, id: UUID): Int = local(generationKey(session, id))(ProblemRows.Cut.decode(json, session, id).window)

  final case class Charge(versions: Int, bytes: Long, largestRow: Long, largestLine: Long) {
    def fits(limits: UnitLimits, nativeRowBytes: Long, key: Key): Unit = need(versions < limits.rows && bytes <= limits.bytes - Measure.HeaderBytes &&
      largestRow <= nativeRowBytes && largestLine <= limits.rowJson, key, Refusal.Limit)
    def seam = Cost(versions, bytes, largestLine, 0, 0, Vector.empty, 0, Set.empty, 0)
  }
  def versionRow(g: StoredGeneration): Option[Row] = g.version.map(v => LVerRow.row(StoredVersion(g.lineage, v, g.id, g.publishingRun, g.publishingJob)))
  def cost(g: StoredGeneration, cut: Option[Size], ver: Option[Row], k: Key): Charge = {
    val p = string(g.profile,k); val f = g.formatLabel.map(string(_, k)); val c = cut.getOrElse(Null)
    val small = GenRow.row(g.copy(profile = "", format = g.formatLabel.map(_ => "").orNull, cut = None))
    val extra = p.compact - 2 + f.fold(0L)(_.compact - 2) + c.compact - Null.compact
    val nested = p.escapes - 2 + f.fold(0L)(_.escapes - 2) + c.escapes
    val one = Measure.of(small) + extra; val two = ver.fold(0L)(Measure.of)
    Charge(ver.fold(1)(_ => 2), one + two, one.max(two), (RawFiles.maxControlLine(small) + extra + nested).max(ver.fold(0L)(RawFiles.maxControlLine)))
  }
  private def utf8Size(s: String): Long = {
    var bytes = 0L; var i = 0
    while (i < s.length) { val c = s.codePointAt(i); bytes += (if (c < 128) 1 else if (c < 2048) 2 else if (c < 65536) 3 else 4); i += Character.charCount(c) }
    bytes
  }
  def frame(r: Record.Generation, plain: Option[Long]): Long = {
    val small = r.copy(profile = "", format = r.format.map(_ => ""), lineage = r.lineage.map(_.copy(cut = None)))
    encode(small).size + utf8Size(r.profile) + r.format.fold(0L)(utf8Size) + plain.fold(0L)(n => if (n <= BlockBytes) 5L + n else 42L)
  }

  final case class FlatPieces private[ClickHouseTransferPublicationCoreValues] (id: GenerationId, count: Int)
  /** B's frozen census: every piece must have its exact, independently resolved link. The ordered
    * census of links in reverse proves there were no extra identities. No payload is held. */
  def flatPieces(r: Record.Generation, pieces: Iterator[(PieceId, Option[Record.PieceLink])], links: Iterator[Record.PieceLink], maxPieces: Int): FlatPieces = {
    val k = key(r); need(r.lineage.isEmpty, k, Refusal.InvalidRecord)
    val expected = scala.collection.mutable.Map.empty[UUID,(Int,Int)]
    var n = 0
    pieces.foreach { (p, l) =>
      need(n < maxPieces, k, Refusal.Limit)
      need(p.ordinal == n && p.origin == r.id.id, k, Refusal.InvalidDensity)
      need(l.exists(v => v.origin == p.origin && v.id == p.id && v.position == n && v.passageOrdinal >= 0 && v.passageOrdinal < r.passageCount), k, Refusal.MissingLink)
      need(expected.put(p.id,(n,l.get.passageOrdinal)).isEmpty,k,Refusal.Duplicate)
      n += 1
    }
    var count = 0; var previous = Option.empty[Key]
    links.foreach { l => val at = key(l); need(l.origin == r.id.id && previous.forall(keyOrder.lt(_, at)), k, Refusal.Duplicate)
      need(count < n && expected.remove(l.id).contains(l.position -> l.passageOrdinal), k, Refusal.InvalidDensity); previous = Some(at); count += 1 }
    need(n == count, k, Refusal.InvalidDensity); FlatPieces(r.id, n)
  }
  // Reserve the inline cut's canonical bytes for materialization, frame sizing and page validation.
  // A blocked cut needs one rendering; its frame carries only the reference.
  def cutRenderBytes(plain: Option[Long], framed: Boolean): Long =
    plain.fold(0L)(n => if (framed && n <= BlockBytes) 3L * n else n)

  /** `rows` are what is written, `charged` what is priced: the same rows, but for the form (`admit` names both). */
  final class Admitted private[ClickHouseTransferPublicationCoreValues] (val generation: StoredGeneration, val rows: Vector[Row], val charged: Vector[Row],
    val charge: Charge, val pageRenderBytes: Long)
  /** PostgreSQL's 18 carries the pointer, but the independent Heads arm of 41's
    * PostgresFrozenTransferPublicationOrder.generationCensus refuses a retired target.
    * The live root-switch contract is deliberately different from frozen admission. */
  def frozenHead(id: GenerationId, retired: Boolean): Unit =
    need(!retired, generationKey(id.session,id.id), Refusal.ManifestMismatch)

  def requireLiveSource(k: Key, revision: Int, source: Option[(Int, Boolean)]): Unit =
    need(source.exists((head, tombstone) => !tombstone && revision <= head), k, Refusal.MissingLink)

  def publishedPointer(source: Record.Source, selected: Option[Admitted]): Option[PublishedGeneration] = {
    val k = key(source); need(source.published == selected.map(_.generation.id), k, Refusal.MissingLink)
    selected.map(_.generation).map { g => need(g.source == source.session && !source.tombstone && g.revision <= source.revision, k, Refusal.InvalidRecord)
      frozenHead(GenerationId(g.source,g.id),g.retired); g.pointer }
  }

  /** A blocked value's length does not price the escaping in its native row. Count escapes while
    * checking the fixed grid and digest, before allocating it; check the same binding on replay. */
  private def blocks[F[_]: Monad: Defer](fetch: Long => F[Record.ValueBlock], k: Key, ref: ValueRef)(visit: (Int, Bytes) => Unit): F[Unit] = Defer[F].defer {
    val hash = new ByteCheck(ref)
    def next: F[Unit] = Defer[F].defer {
      if (hash.offset == ref.length) local(k)(hash.finish()).pure[F]
      else { val offset = hash.offset; fetch(offset).map { b =>
        need(b.parent == k && b.field == ValueField.Cut && b.offset == offset, k, Refusal.InvalidBytes)
        local(k)(hash.block(offset, b.bytes)); visit(offset.toInt, b.bytes)
      }.flatMap(_ => next) }
    }; next
  }

  def admitGeneration(r: Record.Generation, source: FrozenRecord, job: Option[Record.Job], flat: Option[FlatPieces],
    units: UnitLimits, nativeRowBytes: Long, bounds: Bounds): IO[Admitted] = IO.defer {
    effectivePlacement(source.source.witness.header.placement)
    val k = key(r)
    need(job.forall(j => j.profile == r.profile && j.revision == RevisionId(r.id.session, r.revision)), k, Refusal.MissingLink)
    // This entrance writes what it prices: the native form, with no mark (the importer is `admit`'s other caller).
    admit[IO](r, r.run.flatMap(_ => job.map(_.job)), flat, units, nativeRowBytes, bounds, Native, Native)(source.block(ValueField.Cut, _))
  }

  private val Native = ManifestVectorForm.Float32
  /** The frozen and restored steps price and install the very same product codec. `form` is the form of the pieces projection
    * that the row is written in ([[StoredGeneration.pieceForm]]); `charged` is the form that it is PRICED in. The importer
    * prices every generation in the larger one ([[ClickHouseTransferGenerationVectorForm.Priced]]), whatever it writes, so that
    * the census and the writer charge one amount and a marked row fits where it was priced. */
  def admit[F[_]: Monad: Defer](r: Record.Generation, job: Option[UUID], flat: Option[FlatPieces], units: UnitLimits,
    nativeRowBytes: Long, bounds: Bounds, form: ManifestVectorForm, charged: ManifestVectorForm)(fetch: Long => F[Record.ValueBlock]): F[Admitted] = Defer[F].defer {
    val k = key(r); val l = r.lineage
    need(r.revision > 0 && r.passageCount >= 0 && l.forall(v => v.pieces >= 0 && v.version >= 0), k, Refusal.InvalidRecord)
    need(r.passageCount.isValidInt && l.forall(_.pieces.isValidInt) && Keys.fits(r.profile), k, Refusal.Limit)
    need(l.forall(v => if (v.version == 0) v.id == r.id.id && v.parent.isEmpty else v.id != r.id.id && v.parent.exists(_ != r.id.id)), k, Refusal.InvalidRecord)
    need(job.isEmpty || r.run.nonEmpty, k, Refusal.MissingLink)
    need(flat.map(_.id) == Option.when(l.isEmpty && !r.retired)(r.id), k, Refusal.InvalidDensity)
    val g = StoredGeneration(r.id.session, r.id.id, r.revision, r.profile, r.format.orNull, l.fold(r.id.id)(_.id), l.map(_.version), r.run, job, l.flatMap(_.parent),
      r.passageCount.toInt, l.fold(flat.fold(0)(_.count))(_.pieces.toInt), None, r.retired, true, None, None, pieceForm = form)
    val ver = versionRow(g).filterNot(_ => r.retired)
    def price(s: Option[Size]): Charge = {
      val c = cost(g.withPieceForm(charged), s, ver, k); c.fits(units, nativeRowBytes, k)
      need(frame(r, s.map(_.plain)) <= bounds.bytes, k, Refusal.Limit); c
    }
    def admitted(j: Option[Json], c: Charge, plain: Option[Long]): Admitted = {
      need(j.map(window(_,g.source,g.id)) == l.flatMap(_.lastWindow), k, Refusal.InvalidRecord)
      val value = g.copy(cut = j)
      val gen = GenRow.row(value)
      val priced = GenRow.row(value.withPieceForm(charged))
      checkSyntax(gen.body, k); checkSyntax(priced.body, k)
      val rows = gen +: ver.toVector
      val larger = priced +: ver.toVector
      need(larger.map(Measure.of).sum == c.bytes && larger.map(RawFiles.maxControlLine).max == c.largestLine, k, Refusal.Limit)
      new Admitted(value, rows, larger, c, cutRenderBytes(plain, framed = true))
    }
    l.flatMap(_.cut) match {
      case None => admitted(None, price(None), None).pure[F]
      case Some(Value.SemanticJson(j)) =>
        val s = shape(j,k); need(s.plain <= BlockBytes,k,Refusal.InvalidBytes); admitted(Some(j), price(Some(s)), Some(s.plain)).pure[F]
      case Some(Value.Blocked(ValueForm.SemanticJson, ref)) =>
        need(ref.length > BlockBytes, k, Refusal.InvalidBytes); need(ref.length <= Blocks.ValueBytes, k, Refusal.Limit)
        price(Some(Size(ref.length, ref.length, 0)))
        var escapes = 0L
        blocks(fetch,k,ref)((_, bytes) => bytes.foreach(b => if (b == 34 || b == 92) escapes += 1)).flatMap { _ =>
          val c = price(Some(Size(ref.length, ref.length, escapes))); val buffer = new Array[Byte](ref.length.toInt)
          blocks(fetch,k,ref)((off, bytes) => bytes.copyToArray(buffer,off)).map { _ =>
            val bytes = buffer.toVector; val text = Blocks.text(bytes,k); checkSyntax(text,k)
            val j = io.circe.parser.parse(text).getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(k.kind),Some(rangeOf(k))))
            val measured = shape(j,k); need(measured.plain == ref.length && canonicalJson(j) == bytes,k,Refusal.InvalidBytes)
            admitted(Some(j), if (measured == Size(ref.length,ref.length,escapes)) c else price(Some(measured)), Some(measured.plain))
          }
        }
      case _ => throw TransferFailure(Refusal.InvalidBytes, Some(k.kind), Some(rangeOf(k)))
    }
  }
  /** Bound parsing separately from the rendering of a parsed tree. Long arrays in a lineage cut
    * are legal; count separators and nesting before constructing them. */
  def checkSyntax(text: String, k: Key): Unit = {
    need(text.length <= Blocks.BodyBytes,k,Refusal.Limit)
    var quoted = false; var escaped = false; var depth = 0; var nodes = 1; var token = 0
    text.foreach { c =>
      if (quoted) { if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false }
      else c match {
        case '"' => quoted = true; token = 0
        case '[' | '{' => depth += 1; nodes += 1; token = 0
        case ']' | '}' => depth -= 1; token = 0
        case ',' | ':' => nodes += 1; token = 0
        case ' ' | '\n' | '\r' | '\t' => token = 0
        case _ => token += 1
      }
      need(depth <= 66 && nodes <= 262272 && token <= 256,k,Refusal.Limit)
    }
  }
}

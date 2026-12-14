package ponygirls.retrieval.clickhouse

import io.circe.Json
import io.circe.syntax.*
import java.util.UUID
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.util.control.NonFatal

private[clickhouse] class ManifestState(index: ClickHouseRetrieval, view: ReadView) {
  import ManifestRows.*
  import ManifestWire.*
  import ManifestWire.given

  protected val ns = index.statements.prefix
  protected def key(id: String): String = ns + Names.base64(id)
  protected def subject(id: String, life: Incarnation): String = s"${key(id)}/${number(life.epoch)}/"
  protected def stageKey(t: StageToken): String = subject(t.source, t.incarnation) + indexed(t.id)
  protected def descriptionKey(t: DescriptionToken): String = subject(t.source, t.incarnation) + indexed(t.request)
  /** The key of a logical version's row, from the coordinates a reader has after a restart. */
  protected def versionKey(source: String, life: Incarnation, version: String): String = subject(source, life) + indexed(version)
  protected def rangeKey(t: StageToken, first: Int): String = s"${stageKey(t)}/${digit(first)}"
  protected def idPrefix(t: StageToken): String = stageKey(t) + "/"
  protected def idKey(t: StageToken, id: String): String = idPrefix(t) + indexed(id)
  protected def id(): String = UUID.randomUUID().toString
  protected def check(ok: Boolean, code: String, message: String): Unit = RetrievalChecks(ok, code, message)
  protected def stale(ok: Boolean): Unit = check(ok, "stale-claim", "manifest fence is no longer current")
  protected def enough(ok: Boolean): Unit = check(ok, "incomplete-generation", "manifest preparation is incomplete or differs")
  protected def cas(ok: Boolean): Unit = check(ok, "conflict", "manifest expectation changed")
  protected def token(t: StageToken): Unit = {
    check(t.namespace == index.namespace && t.incarnation.live && t.incarnation.epoch >= 0L, "invalid", "invalid manifest stage token")
    SourceAdmission.checkKey(t.source); identity(t.version); identity(t.id)
  }
  protected def token(t: DescriptionToken): Unit = {
    check(t.namespace == index.namespace && t.incarnation.live && t.incarnation.epoch >= 0L, "invalid", "invalid manifest description token")
    SourceAdmission.checkKey(t.source); identity(t.request)
  }
  def fence(source: String): Incarnation = {
    SourceAdmission.checkKey(source)
    view.get(Life, key(source)).fold(Incarnation.Initial)(r => Incarnation(r.columns.n1, r.columns.n2 == 1L))
  }
  protected def live(source: String, expected: Incarnation): Unit = stale(expected.live && fence(source) == expected)
  def installed(source: String): Option[Row] = { SourceAdmission.checkKey(source); view.get(Head, key(source)) }
  def current(source: String): Option[ManifestHead] = installed(source).map(get[ManifestHead](_, "head"))
  protected def progress(stage: Row): StageProgress = get[StageProgress](stage, "appended")
  protected def isRetired(row: Row): Boolean = row.columns.n1 == 1L
  protected def stage(t: StageToken): Row = {
    token(t); live(t.source, t.incarnation)
    view.get(Stage, stageKey(t)).filter(r => !isRetired(r) && get[StageToken](r, "token") == t)
      .getOrElse(throw RetrievalError("stale-claim", "manifest stage is retired or missing"))
  }
  def status(t: StageToken): StageStatus = {
    val held = stage(t)
    StageStatus(progress(held), get[Option[StageProgress]](held, "checked").map(p => SealProgress(p.next, get[Boolean](held, "sealed"))),
      current(t.source).map(_.pin).filter(p => p == ManifestPin(t.version, t.id)))
  }
  def checkpoint: Long = view.get(Checkpoint, ns).fold(0L)(_.columns.n1)
  def backlog: CollectionBacklog = {
    val sql = s"""SELECT count() AS items,
      countIf(n2 NOT IN (${QueueOrigin.Ordinary}, ${QueueOrigin.Purge}) OR t1 < 0 OR t1 % ${QueueOrigin.MicrosPerMillis} != 0) AS invalid,
      isNotNull(minOrNull(t1)) AS has_oldest, coalesce(minOrNull(t1), 0) AS oldest,
      isNotNull(minOrNullIf(t1, n2 = ${QueueOrigin.Purge})) AS has_purge,
      coalesce(minOrNullIf(t1, n2 = ${QueueOrigin.Purge}), 0) AS oldest_purge
      FROM work"""
    val answer = view.select(SnapshotQuery(sql, List(SnapshotTable("work", Queue, ns)), Nil)) { record =>
      val count = record.whole("items")
      def origin(present: String, time: String): Option[java.time.Instant] = record.whole(present) match {
        case 0L => None
        case 1L => Some(QueueOrigin.instant(record.whole(time)))
        case _ => throw Bodies.unreadable(Queue)
      }
      if (count < 0L || record.whole("invalid") != 0L) throw Bodies.unreadable(Queue)
      val oldest = origin("has_oldest", "oldest")
      val oldestPurge = origin("has_purge", "oldest_purge")
      if ((count > 0L) != oldest.nonEmpty || (count == 0L && oldestPurge.nonEmpty)) throw Bodies.unreadable(Queue)
      CollectionBacklog(count, oldest, oldestPurge)
    }
    answer match {
      case Vector(backlog) => backlog
      case _ => throw Bodies.unreadable(Queue)
    }
  }

  protected def preference(owners: Set[String], epochBudget: Option[Long]): (Map[String, Long], Boolean) = bounded {
    index.preferences match {
      case None => (Map.empty, true)
      case Some(wiring) =>
        def entryBytes(owner: String, epoch: Long): Long =
          escaped(Json.obj(owner -> epoch.asJson).noSpaces).toLong - 4L // outer quotes and object braces
        epochBudget.foreach { budget =>
          val least = owners.iterator.map(owner => entryBytes(owner, 0L)).sum + math.max(0, owners.size - 1)
          requireRoom(least <= budget)
        }
        val byKey = owners.iterator.map(owner => wiring.key(owner) -> owner).toMap
        require(byKey.size == owners.size && byKey.keys.forall(_.matches(Names.Plain)), "invalid preference key wiring")
        val epochs = Map.newBuilder[String, Long]
        var all = owners.nonEmpty
        var left = epochBudget
        var separator = 0L
        byKey.keysIterator.grouped(IdBatch).foreach { keys =>
          val wanted = keys.map(wiring.prefix + _)
          val args = new ScopeParameters("manifest_prefs")
          val refs = wanted.map(args.literal).mkString("[", ",", "]")
          val sql = s"SELECT key, toInt64(${wiring.epoch}) AS policy_epoch, toInt64(coalesce(${wiring.enabled}, ${if (wiring.defaultEnabled) 1 else 0})) AS allowed FROM policy WHERE has($refs, key)"
          val seen = view.select(SnapshotQuery(sql, List(SnapshotTable("policy", wiring.kind, wiring.prefix)), args.result()))(r =>
            r.text("key").substring(wiring.prefix.length) -> (r.whole("policy_epoch"), r.whole("allowed") == 1L)).toMap
          keys.foreach { key =>
            val owner = byKey(key)
            val (epoch, allowed) = seen.getOrElse(key, (0L, wiring.defaultEnabled))
            left = left.map { budget =>
              val remaining = budget - separator - entryBytes(owner, epoch)
              requireRoom(remaining >= 0L)
              remaining
            }
            separator = 1L
            epochs += owner -> epoch
            all = all && allowed
          }
        }
        (epochs.result(), all)
    }
  }

  protected def restoreSpec(row: Row, target: StageSpec): Option[RestoreSpec] =
    get[Option[HeldPublication]](row, "held").map(held => RestoreSpec(target, held, get[String](row, "exportCheckpoint")))
  protected def payloadMode(row: Row, mode: ManifestMode): ManifestMode =
    get[Option[HeldPublication]](row, "held").fold(mode)(_.vectors)
  protected def vectorTable(range: Row, binding: ManifestMode.Vectors): StagedTable =
    if (get[Option[Boolean]](range, "heldVectors").contains(true)) Names.HeldVectors
    else Names.manifestVectors(binding.profile.space.dimensions)
  private def ordinals(range: Row, report: () => Nothing): Int => HeldOrdinal = {
    get[Option[Vector[Long]]](range, "ordinals") match {
      case None => _ => HeldOrdinal.Dense
      case Some(codes) =>
        if (codes.size != range.columns.n2 || codes.exists(n => n < DenseOrdinal || n > UnknownOrdinal)) report()
        slot => codes(slot - range.columns.n1.toInt) match {
          case DenseOrdinal => HeldOrdinal.Dense
          case UnknownOrdinal => HeldOrdinal.Legacy(None)
          case n => HeldOrdinal.Legacy(Some(n.toInt))
        }
    }
  }
  protected def ordinalFields(values: Vector[HeldOrdinal]): Vector[(String, Json)] =
    Option.when(values.exists(_ != HeldOrdinal.Dense))("ordinals" -> values.map(ordinalCode).asJson).toVector
  private def components(bits: Vector[Long], report: () => Nothing): List[Double] = {
    if (bits.exists(n => n < 0L || n > 0xffffffffL)) report()
    bits.iterator.map(n => java.lang.Float.intBitsToFloat(n.toInt).toDouble).toList
  }
  protected final case class Piece(chunk: InputChunk, vector: Option[List[Double]], ordinal: HeldOrdinal) {
    def digest: String = HeldProgress.pieceDigest(RestorePiece(chunk, ordinal, vector))
  }
  private def stagedFrame[A](range: Row, table: StagedTable, origin: String, stage: String, vector: Boolean,
    offset: Long, count: Int, report: () => Nothing)(decode: (Long, ChunkWire.Reader) => A): Vector[A] = {
    val budget = view.maxAnswerBytes - HeldReplyFraming
    requireRoom(budget >= 0L)
    val query = ManifestSql.stagedFrame(table, index.namespaceKey, origin, range.key, stage, vector, offset, count, budget)
    view.select(query)(r => (r.whole("measured"), r.texts("payload"))) match {
      case Vector((measured, payload)) =>
        requireRoom(measured <= budget)
        if (payload.size != count) report()
        payload.zipWithIndex.map { (raw, i) =>
          val in = new ChunkWire.Reader(ChunkWire.bytes(raw))
          val ordinal = Integer.toUnsignedLong(in.ordinal())
          if (ordinal != offset + i) report()
          decode(ordinal, in)
        }
      case _ => report()
    }
  }

  protected def pieces(range: Row, first: Int, count: Int, mode: ManifestMode, packedRead: Boolean, report: () => Nothing): Vector[Piece] = {
    val c = range.columns
    val offset = get[Int](range, "partFirst") + first - c.n1.toInt
    val origin = get[String](range, "originSource")
    val chunks = if (packedRead) stagedFrame(range, Names.ManifestChunks, origin, c.s1, vector = false, offset.toLong, count, report) { (slot, in) =>
      in.staged(slot)
    } else view.staged(Names.ManifestChunks, index.namespaceKey, origin, c.s1, offset.toLong, count)
    val vectors = if (c.s2.isEmpty) Map.empty[Long, List[Double]] else {
      val binding = mode match { case v: ManifestMode.Vectors => v; case _ => report() }
      val table = vectorTable(range, binding)
      val found = if (packedRead) stagedFrame(range, table, origin, c.s2, vector = true, offset.toLong, count, report) { (slot, in) =>
        val vector = components(in.wholes(), report)
        in.end()
        slot -> vector
      } else view.staged(table, index.namespaceKey, origin, c.s2, offset.toLong, count).map {
        case StagedRow(slot, List(StagedValue.Wholes(bits))) => slot -> components(bits, report)
        case _ => report()
      }
      found.toMap
    }
    if (chunks.size != count) report()
    val ordinal = ordinals(range, report)
    chunks.zipWithIndex.map {
      case (StagedRow(i, List(StagedValue.Text(chunkId), StagedValue.Text(body), StagedValue.Text(provenance), StagedValue.Texts(segments),
          StagedValue.Text(rule), StagedValue.Texts(terms), StagedValue.Wholes(postings), StagedValue.Texts(termKeys), StagedValue.Wholes(sizes))), at)
          if i == offset.toLong + at =>
        val chunk = try ChunkRows.chunk(chunkId, body, provenance, segments) catch { case NonFatal(_) => report() }
        if (ChunkRows.values(chunk) != List(StagedValue.Text(chunkId), StagedValue.Text(body), StagedValue.Text(provenance), StagedValue.Texts(segments),
          StagedValue.Text(rule), StagedValue.Texts(terms), StagedValue.Wholes(postings), StagedValue.Texts(termKeys), StagedValue.Wholes(sizes))) report()
        val vector = vectors.get(i)
        if (!validVector(mode, vector)) report()
        Piece(chunk, vector, ordinal(first + at))
      case _ => report()
    }
  }
  protected def validVector(mode: ManifestMode, vector: Option[List[Double]]): Boolean = mode match {
    case ManifestMode.WordsOnly => vector.isEmpty
    case ManifestMode.Vectors(profile, form) => vector.exists(v => v.size == profile.space.dimensions && v.forall(_.isFinite) &&
      v.exists(_ != 0d) && (form == ManifestVectorForm.Float32 || v.forall(exactHalf)))
  }
  protected def exactHalf(x: Double): Boolean = java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble == x
  protected def metadata(held: Row): ManifestDescription = get[ManifestDescription](held, "metadata")
  protected def pairPages(root: String, count: Int, keep: Row => Unit = _ => ()): Vector[ProjectionAttribute] = {
    val pairs = Vector.newBuilder[ProjectionAttribute]
    var next = 0
    while (next < count) {
      val page = view.get(PairPage, root + "/" + digit(next)).getOrElse(incomplete())
      keep(page)
      val values = get[Vector[ProjectionAttribute]](page, "pairs")
      if (values.isEmpty || page.columns.n1 != next || values.size.toLong + next > count) incomplete()
      pairs ++= values
      next += values.size
    }
    pairs.result()
  }
  private def record(held: Row, keep: Row => Unit): ManifestRecord = ManifestRecord(get[String](held, "source"), get[Incarnation](held, "incarnation"),
    get[ManifestHead](held, "head"), get[ManifestMode](held, "mode"), metadata(held).copy(attributes = pairPages(held.columns.s1, get[Int](held, "pairCount"), keep)),
    get[Set[String]](held, "owners"), get[Option[String]](held, "admissionOwner"), get[Int](held, "count"), get[String](held, "digest"))
  def records(after: Option[String], limit: Int): List[ManifestRecord] = {
    after.foreach(SourceAdmission.checkKey)
    check(limit >= 1, "invalid", "invalid manifest record limit"); requireRoom(limit <= ReadPage)
    // ClickHouse can evaluate a key predicate before the snapshot CTE's kind and prefix filters.
    val encoded = "substring(key, {skip:UInt64})"
    val decoded = s"tryBase64URLDecode($encoded)"
    // The statement decides by the KEY alone, with total functions, what its bytes refuse: empty or undecodable, too wide, not UTF-8,
    // not canonical. Such a head has no position and every page returns it. The body is never read here: the rows below validate it.
    val malformed = s"($decoded = '' OR length($decoded) > ${RetrievalChecks.MaxSourceIdBytes} OR NOT isValidUTF8($decoded) OR " +
      s"replaceAll(base64URLEncode($decoded), '=', '') != $encoded)"
    val filter = after.fold("")(_ => s"WHERE $malformed OR $decoded > {after:String}")
    val params = List("skip" -> Parameter.Whole(bytes(ns).toLong + 1L), "limit" -> Parameter.Whole(limit.toLong)) ++ after.toList.map("after" -> Parameter.Text(_))
    // Do not turn a malformed key in this namespace into an invisible row below the seek.
    val sql = s"SELECT $encoded AS id FROM heads $filter ORDER BY $malformed DESC, $decoded LIMIT {limit:UInt64}"
    var bytesLeft = RecordBytes
    def keep(row: Row): Unit = {
      bytesLeft -= charge(row)
      requireRoom(bytesLeft >= 0L)
    }
    view.select(SnapshotQuery(sql, List(SnapshotTable("heads", Head, ns)), params))(_.text("id")).map { s =>
      val source = try Names.text(s) catch { case _: IllegalArgumentException => incomplete() }
      if (!RetrievalChecks.nonemptyKey(source) || Names.base64(source) != s) incomplete()
      val held = view.get(Head, ns + s).getOrElse(incomplete())
      keep(held)
      val found = record(held, keep)
      if (found.source != source) incomplete()
      found
    }.toList
  }
  protected def rangeAt(t: StageToken, ordinal: Int): Row =
    view.range(KeyRange(Range, idPrefix(t), Some(rangeKey(t, ordinal + 1)), 1, reverse = true)).headOption.getOrElse(incomplete())

  /** A flat range is a registration in its own right. The engine's stage floors protect older snapshots. */
  private[clickhouse] def originNamed(source: String, incarnation: Incarnation, stage: String, excluding: String): Boolean = {
    val query = SnapshotQuery("SELECT 1 AS named FROM edges WHERE s1 = {origin:String} AND key != {excluded:String} LIMIT 1",
      List(SnapshotTable("edges", Range, subject(source, incarnation))),
      List("origin" -> Parameter.Text(stage), "excluded" -> Parameter.Text(excluding)))
    view.select(query)(_.whole("named")).nonEmpty
  }

  private def checkInstalledPieces(held: Row, first: Int, count: Int)(accept: (Int, Piece) => Boolean): Boolean = {
    val t = get[StageToken](held, "token")
    val active = get[ManifestMode](held, "mode")
    val mode = if (get[Option[Boolean]](held, "restored").contains(true)) {
      val tRow = view.get(Stage, stageKey(t)).filterNot(isRetired).getOrElse(incomplete())
      payloadMode(tRow, active)
    } else active
    var next = first
    while (next < first + count) {
      val range = rangeAt(t, next)
      val start = range.columns.n1.toInt
      val n = math.min(first + count - next, range.columns.n2.toInt - (next - start))
      if (start > next || n <= 0) incomplete()
      if (!pieces(range, next, n, mode, packedRead = false, () => incomplete()).iterator.zipWithIndex.forall((piece, i) => accept(next + i, piece))) return false
      next += n
    }
    true
  }
  def sample(source: String, named: ManifestPin, first: Int, count: Int): Vector[ManifestPiece] = {
    pin(named)
    check(first >= 0 && count > 0, "invalid", "invalid manifest sample range"); requireRoom(count <= ReadPage)
    val held = installed(source).filter(get[ManifestHead](_, "head").pin == named)
      .getOrElse(throw RetrievalError("conflict", "manifest pin is not current"))
    check(first.toLong + count <= get[Int](held, "count"), "invalid", "manifest sample is outside the current version")
    val measured = Vector.newBuilder[ManifestPiece]
    checkInstalledPieces(held, first, count) { (ordinal, piece) =>
      measured += ManifestPiece(ordinal, piece.chunk.id, piece.digest, piece.vector.nonEmpty)
      true
    }
    measured.result()
  }
  /** Export lookups use snapshot statements rather than untimed get/range, including for caller overlays. */
  private def heldLookup(read: RankRead, kind: String, prefix: String, key: String, reverse: Boolean, budget: Long): Option[Row] = {
    read.select(ManifestSql.heldLookup(kind, prefix, key, reverse, budget)) { row =>
      requireRoom(row.whole("clipped") == 0L)
      val in = new ChunkWire.Reader(ChunkWire.bytes(row.text("payload")))
      val result = Row(kind, in.text(), in.text(), Columns.empty.copy(s1 = in.text(), s2 = in.text(), n1 = in.whole(), n2 = in.whole()))
      in.end()
      result
    } match {
      case Vector() => None
      case Vector(row) => Some(row)
      case _ => incomplete()
    }
  }

  def published(source: String, named: ManifestPin, first: Int, count: Int, read: RankRead, proof: HeldProof, budget: Long): PublishedVectors = {
    SourceAdmission.checkKey(source); pin(named)
    check(first >= 0 && (count > 0 || (first == 0 && count == 0)), "invalid", "invalid held vector range")
    requireRoom(count <= PublishedVectorPieces)
    def point(kind: String, at: String): Option[Row] = heldLookup(read, kind, at, at, reverse = false, budget)
    val current = point(Head, key(source)).filter(get[ManifestHead](_, "head").pin == named)
      .getOrElse(throw RetrievalError("conflict", "held publication pin is not current"))
    val life = get[Incarnation](current, "incarnation")
    val owners = get[Set[String]](current, "owners")
    val owner = get[Option[String]](current, "admissionOwner")
    cas(life.live && point(Life, key(source)).exists(r => r.columns.n1 == life.epoch && r.columns.n2 == 1L) &&
      owners.nonEmpty && get[String](current, "source") == source)
    val countHeld = get[Int](current, "count")
    val digest = get[String](current, "digest")
    val t = StageToken(index.namespace, source, life, named.version, named.id)
    val prepared = point(Stage, stageKey(t)).filterNot(isRetired).getOrElse(incomplete())
    val spec = get[StageSpec](prepared, "spec")
    if (get[String](current, "id") != named.id || get[StageToken](current, "token") != t || get[StageToken](prepared, "token") != t || spec.source != source ||
      spec.incarnation != life || spec.version != named.version || spec.owners != owners || spec.admissionOwner != owner ||
      spec.mode != get[ManifestMode](current, "mode") || spec.chunkCount != countHeld || spec.contentDigest != digest ||
      !get[Boolean](prepared, "sealed") || !get[Option[StageProgress]](prepared, "checked").contains(StageProgress(countHeld, digest))) incomplete()
    val binding = payloadMode(prepared, spec.mode) match {
      case v: ManifestMode.Vectors => v
      case _ => throw RetrievalError("conflict", "named publication does not hold vectors")
    }
    check(first.toLong + count <= countHeld && (count > 0 || countHeld == 0), "invalid", "held vector range outside publication")
    val held = HeldPublication(index.namespace, source, life, named, owners, owner, spec.rule, binding, countHeld, digest)
    read.run(HeldAccess.Export(held).requireProof(proof))
    val dimensions = binding.profile.space.dimensions
    requireRoom(count.toLong * heldPieceCharge(dimensions, 0) <= budget)
    final case class Slice(range: Row, first: Int, offset: Long, size: Int) {
      def query(bytes: Long, measureOnly: Boolean): SnapshotQuery = ManifestSql.heldPage(vectorTable(range, binding).name,
        index.namespaceKey, get[String](range, "originSource"), range.columns.s1, range.columns.s2, range.key, offset, size, bytes, measureOnly)
    }
    val end = first + count
    val ranges = Vector.newBuilder[Slice]
    var next = first
    while (next < end) {
      val range = heldLookup(read, Range, idPrefix(t), rangeKey(t, next + 1), reverse = true, budget).getOrElse(incomplete())
      val start = range.columns.n1
      val available = range.columns.n2
      val offset = get[Int](range, "partFirst").toLong + next - start
      val size = math.min(end - next, start + available - next).toInt
      if (start > next || size <= 0 || available > PartPieces || offset < 0 || offset + size > PartPieces ||
        range.columns.s1.isEmpty || range.columns.s2.isEmpty || get[String](range, "root") != t.id) incomplete()
      ranges += Slice(range, next, offset, size)
      next += size
    }
    val slices = ranges.result()
    // If even maximal IDs fit, use the header's upper bound. Otherwise meter actual IDs and bits with
    // scalar replies for the whole page before any payload exchange. Each payload query checks again.
    if (count.toLong * heldPieceCharge(dimensions, IdentityBytes) > budget) {
      var left = budget
      slices.foreach { slice =>
        read.select(slice.query(left, measureOnly = true))(_.whole("measured")) match {
          case Vector(measured) => requireRoom(measured <= left); left -= measured
          case _ => incomplete()
        }
      }
    }
    var left = budget
    val result = Vector.newBuilder[PublishedVector]
    slices.foreach { slice =>
      val ordinal = ordinals(slice.range, () => incomplete())
      read.select(slice.query(left, measureOnly = false))(row => (row.whole("measured"), row.texts("payload"))) match {
        case Vector((measured, payload)) =>
          requireRoom(measured <= left)
          left -= measured
          if (payload.size != slice.size) incomplete()
          payload.zipWithIndex.foreach { (raw, i) =>
            read.check()
            val in = new ChunkWire.Reader(ChunkWire.bytes(raw))
            val slot = in.ordinal()
            val id = in.text()
            val v = components(in.wholes(), () => incomplete())
            in.end()
            if (slot != slice.offset + i || id.isEmpty || !validVector(binding, Some(v))) incomplete()
            val logical = slice.first + i
            result += PublishedVector(logical, id, ordinal(logical), v)
          }
        case _ => incomplete()
      }
    }
    val page = result.result()
    if (page.size != count) incomplete()
    PublishedVectors(held, page)
  }

  def matches(held: Row, hit: RetrievalHit): Boolean = {
    val head = get[ManifestHead](held, "head")
    head.pin == ManifestPin(hit.version, hit.generation) && bytes(hit.chunk.id) <= IdentityBytes &&
      view.get(PieceId, idKey(get[StageToken](held, "token"), hit.chunk.id)).exists(r => get[String](r, "chunk") == ChunkRows.digest(List(hit.chunk)))
  }
  def differs(p: SourceProjection): Boolean = {
    SourceAdmission.checkKey(p.id); identity(p.version); p.owners.foreach(SourceAdmission.checkKey); p.admissionOwner.foreach(SourceAdmission.checkKey)
    val d = description(ManifestDescription(p.attributes, p.audience, p.eligible, p.archived, p.expiresAt))
    !installed(p.id).exists { held =>
      val mode = get[ManifestMode](held, "mode")
      get[ManifestHead](held, "head").pin.version == p.version && get[Set[String]](held, "owners") == p.owners &&
        get[Option[String]](held, "admissionOwner") == p.admissionOwner && get[Int](held, "count") == p.chunks.size &&
        (mode match { case ManifestMode.Vectors(profile, _) => index.profile.contains(profile); case _ => true }) &&
        metadata(held) == d.copy(attributes = Vector.empty) && pairPages(held.columns.s1, get[Int](held, "pairCount")) == d.attributes &&
        {
          val offered = p.chunks.iterator
          checkInstalledPieces(held, 0, p.chunks.size)((_, piece) => offered.next() == piece.chunk)
        }
    }
  }
}

private[clickhouse] class ManifestAppendCodec(index: ClickHouseRetrieval, view: ReadView, unitLimits: => UnitLimits)
    extends ManifestState(index, view) {
  import ManifestRows.*
  import ManifestWire.*
  import ManifestWire.given
  import StagedManifest.*

  protected def change(row: Row, fields: (String, Json)*): Row = row.copy(body = Bodies.parse(row).deepMerge(Json.obj(fields*)).noSpaces)
  protected def parentToken(s: StageSpec, p: ManifestPin): StageToken = StageToken(index.namespace, s.source, s.incarnation, p.version, p.id)
  protected def executable(s: StageSpec, restoring: Boolean): Unit = {
    check(s.rule == LexicalRule.id, "config", "manifest lexical rule is not executable")
    s.mode match {
      case ManifestMode.Vectors(p, _) if !restoring => check(index.profile.contains(p), "config", "manifest vector profile is not executable")
      case _ => ()
    }
  }
  protected def authorize(s: RestoreSpec, proof: HeldProof): Unit = HeldAccess.Import(s).requireProof(proof)
  protected def entrance(held: Row, restoring: Boolean): Unit =
    check(get[Option[HeldPublication]](held, "held").nonEmpty == restoring, "conflict", "wrong entrance for manifest attempt")
  protected def guarded(t: StageToken, observed: => Option[ManifestAuthority], proof: Option[HeldProof]): (Row, StageSpec, Boolean) = {
    val held = stage(t)
    val spec = get[StageSpec](held, "spec")
    entrance(held, proof.nonEmpty)
    executable(spec, proof.nonEmpty)
    stale(observed.contains(spec.authority))
    val (epochs, allowed) = preference(spec.owners, None)
    stale(epochs == get[Map[String, Long]](held, "policy"))
    proof.foreach(authorize(restoreSpec(held, spec).get, _))
    (held, spec, allowed)
  }

  private def vectorValue(v: Option[List[Double]], mode: ManifestMode, exact: Boolean): Option[List[Double]] = v.map { values =>
    mode match {
      case ManifestMode.WordsOnly => throw RetrievalError("invalid", "words-only manifest cannot contain vectors")
      case ManifestMode.Vectors(p, form) =>
        Vectors.validate(values, p.space.dimensions)
        if (form == ManifestVectorForm.Float16) check(values.forall(exactHalf), "invalid", "components must be exact widened half values")
        if (exact) {
          check(values.forall(x => x == x.toFloat.toDouble), "invalid", "components must be exact widened binary32 values")
          values
        } else values.map(_.toFloat.toDouble)
    }
  }
  private def pieceInput(c: InputChunk): Unit = {
    identity(c.id); indexed(c.id)
    (Iterator(c.text, c.provenance.field) ++ c.provenance.pointer ++ c.segments).foreach(RetrievalChecks.encodable)
  }
  private def bits(x: Double): Long = java.lang.Integer.toUnsignedLong(java.lang.Float.floatToRawIntBits(x.toFloat))
  private def offer(chunk: InputChunk, vector: Option[List[Double]], ordinal: HeldOrdinal): String = {
    val rawBits = vector.fold(Json.Null)(v => v.map(x => java.lang.Double.doubleToRawLongBits(x)).asJson)
    val fields = Vector(ChunkRows.digest(List(chunk)).asJson, rawBits)
    RetrievalChecks.hash(Json.arr((fields ++ Option.when(ordinal != HeldOrdinal.Dense)(ordinalCode(ordinal).asJson))*).noSpaces)
  }
  protected def admit(writes: Vector[Row]): Unit = {
    val limits = unitLimits
    requireRoom(writes.size + 1 <= limits.rows && writes.forall(r => charge(r) <= math.min(ControlBytes, limits.rowJson.toLong)) &&
      writes.iterator.map(blockCharge).sum + BlockRowOverhead <= limits.bytes)
  }
  def prepareAppend(append: Append, observed: => Option[ManifestAuthority]): Prepared = append match {
    case Append.Ordinary(t, part) =>
      val (held, s, _) = guarded(t, observed, None)
      part match {
        case StagePart.Carried(first, count, parentFirst) => carry(t, held, s, first, count, parentFirst, restoring = false)
        case StagePart.Chunks(first, chunks, offered) =>
          check(chunks.size == offered.size, "invalid", "missing manifest vector options")
          requireRoom(chunks.size <= PartPieces)
          appendChunks(t, held, s, first, chunks.zip(offered).map((chunk, v) => RestorePiece(chunk, HeldOrdinal.Dense, v)), restoring = false)
      }
    case Append.Restore(token, part, proof) =>
      val t = token.stage
      val (held, s, _) = guarded(t, observed, Some(proof))
      part match {
        case RestorePart.Carried(first, count, parentFirst) => carry(t, held, s, first, count, parentFirst, restoring = true)
        case RestorePart.Chunks(first, pieces) => appendChunks(t, held, s, first, pieces, restoring = true)
      }
  }
  private def replay(range: Row, offered: String): Prepared =
    Prepared(range.key, offered, get[StageProgress](range, "progress"), Vector.empty, Vector.empty)
  private def appendChunks(t: StageToken, held: Row, s: StageSpec, first: Int, supplied: Vector[RestorePiece], restoring: Boolean): Prepared = {
    stale(!current(t.source).exists(_.pin.id == t.id))
    check(first >= 0 && supplied.nonEmpty && first.toLong + supplied.size <= s.chunkCount, "invalid", "invalid manifest part extent")
    requireRoom(supplied.size <= PartPieces)
    val raw = supplied.iterator.flatMap { p =>
      val c = p.chunk
      Iterator(c.id, c.text, c.provenance.field) ++ c.provenance.pointer ++ c.segments
    }
    requireRoom(raw.map(_.length.toLong).sum <= PageBytes) // lower bound before analyzing or escaping the part
    val mode = payloadMode(held, s.mode)
    supplied.foreach(p => pieceInput(p.chunk))
    if (restoring) {
      val dims = mode match { case ManifestMode.Vectors(p, _) => p.space.dimensions; case _ => throw Bodies.unreadable(held) }
      supplied.foreach(p => check(p.components.forall(_.sizeCompare(dims) == 0), "invalid", "invalid vector dimension"))
    }
    val hash = RetrievalChecks.hash(supplied.map(p => offer(p.chunk, p.components, p.ordinal)).mkString)
    val rk = rangeKey(t, first)
    view.get(Range, rk) match {
      case Some(r) => cas(get[String](r, "offered") == hash); replay(r, hash)
      case None =>
        cas(get[Option[StageProgress]](held, "checked").isEmpty && progress(held).next == first)
        val source = Names.base64(t.source)
        var available = PageBytes
        def account(row: StagedRow): StagedRow = {
          available -= stagedBytes(row, index.namespaceKey, source)
          requireRoom(available >= 0L)
          row
        }
        val vectors = Vector.newBuilder[StagedRow]
        val stored = supplied.zipWithIndex.map { (p, n) =>
          check(ordinalCode(p.ordinal) >= 0L || p.ordinal == HeldOrdinal.Dense, "invalid", "negative legacy tie ordinal")
          val vector = vectorValue(p.components, mode, restoring)
          vector.foreach(v => vectors += account(StagedRow(n.toLong, List(StagedValue.Wholes(v.map(bits).toVector)))))
          p.copy(components = vector)
        }
        val vecRows = vectors.result()
        val chunkRows = stored.zipWithIndex.map((p, ordinal) => account(StagedRow(ordinal.toLong, ChunkRows.values(p.chunk))))
        val digests = stored.map(HeldProgress.pieceDigest)
        val next = digests.foldLeft(progress(held))(StageProgress.combine)
        val summary = digests.foldLeft(StageProgress.Empty)(StageProgress.combine)
        val inserts = Vector(AppendInsert(Names.ManifestChunks, index.namespaceKey, source, chunkRows)) ++
          Option.when(vecRows.nonEmpty)(AppendInsert(if (restoring) Names.HeldVectors else index.vectors.get, index.namespaceKey, source, vecRows))
        val fields = ordinalFields(stored.map(_.ordinal)) ++ Option.when(restoring)("heldVectors" -> true.asJson)
        val range = row(Range, rk, (Vector("root" -> t.id.asJson, "partFirst" -> 0.asJson, "originSource" -> source.asJson,
          "offered" -> hash.asJson, "progress" -> next.asJson, "summary" -> summary.asJson) ++ fields)*)
          .copy(columns = Columns.empty.copy(s1 = SizedAddress, s2 = if (vecRows.nonEmpty) SizedAddress else "", n1 = first, n2 = stored.size))
        val advanced = room(change(held, "appended" -> next.asJson))
        val writes = Vector(range, advanced)
        admit(writes)
        Prepared(rk, hash, next, inserts, writes)
    }
  }
  private def carry(t: StageToken, held: Row, s: StageSpec, first: Int, count: Int, parentFirst: Int, restoring: Boolean): Prepared = {
    stale(!current(t.source).exists(_.pin.id == t.id))
    check(first >= 0 && parentFirst >= 0 && count > 0 && first.toLong + count <= s.chunkCount, "invalid", "invalid carried extent")
    requireRoom(count <= CarryPieces)
    val offered = s"carry:$count:$parentFirst"
    view.get(Range, rangeKey(t, first)) match {
      case Some(r) => cas(get[String](r, "offered") == offered); replay(r, offered)
      case None =>
        cas(get[Option[StageProgress]](held, "checked").isEmpty && progress(held).next == first)
        val named = s.parent.map(parentToken(s, _)).getOrElse(throw RetrievalError("conflict", "carried append requires a parent pin"))
        val parent = view.get(Stage, stageKey(named)).filter(_.columns.n2 > 0L).getOrElse(throw Bodies.unreadable(Stage))
        val end = parentFirst.toLong + count
        check(end <= get[StageSpec](parent, "spec").chunkCount, "invalid", "carried extent exceeds parent")
        val slices = Vector.newBuilder[(Row, Int, Int)]
        var at = parentFirst
        var leaves = 0
        while (at < end) {
          requireRoom(leaves < CarryLeaves)
          val r = rangeAt(named, at)
          val size = math.min(end - at, r.columns.n1 + r.columns.n2 - at).toInt
          if (r.columns.n1 > at || size <= 0 || size > PartPieces) incomplete()
          slices += ((r, at, size))
          at += size
          leaves += 1
        }
        requireRoom(leaves + 2 <= unitLimits.rows) // range versions, checkpoint, and engine header
        var next = progress(held)
        val flat = slices.result().map { (origin, offset, size) =>
          val target = next.next
          val partFirst = get[Int](origin, "partFirst") + offset - origin.columns.n1.toInt
          val found = pieces(origin, offset, size, payloadMode(held, s.mode), packedRead = restoring, () => incomplete())
          val digests = found.map(_.digest)
          val summary = digests.foldLeft(StageProgress.Empty)(StageProgress.combine)
          next = digests.foldLeft(next)(StageProgress.combine)
          val fields = ordinalFields(found.map(_.ordinal)) ++ get[Option[Boolean]](origin, "heldVectors").map(v => "heldVectors" -> v.asJson)
          row(Range, rangeKey(t, target), (Vector("root" -> t.id.asJson, "partFirst" -> partFirst.asJson,
            "originSource" -> get[String](origin, "originSource").asJson, "offered" -> "".asJson,
            "progress" -> next.asJson, "summary" -> summary.asJson) ++ fields)*).copy(columns = origin.columns.copy(n1 = target, n2 = size))
        }
        val replayable = change(flat.head, "offered" -> offered.asJson, "progress" -> next.asJson)
        val writes = flat.updated(0, replayable) :+ change(held, "appended" -> next.asJson)
        admit(writes)
        Prepared(replayable.key, offered, next, Vector.empty, writes)
    }
  }
}

private[clickhouse] final class ManifestWrites(index: ClickHouseRetrieval, view: WriteView, reserve: ManifestSwitch => Unit)
    extends ManifestAppendCodec(index, view, view.unitLimits) {
  import ManifestRows.*
  import ManifestWire.*
  import ManifestWire.given

  private def put(rows: Row*): Unit = rows.map(room).foreach(view.put)
  private def switch(plan: ManifestSwitch, until: Option[Long]): Unit = {
    reserve(plan)
    until.foreach(view.relyOnLease)
    plan.puts.foreach(view.put)
    plan.deletes.foreach(view.delete)
  }
  private def capturePolicy(header: Row, owners: Set[String]): (Row, Map[String, Long]) = {
    val epochs = preference(owners, Some(ControlBytes - charge(room(header))))._1
    (room(change(header, "policy" -> epochs.asJson)), epochs)
  }
  private def retired(row: Row): Row = row.copy(columns = row.columns.copy(n1 = 1L))
  private def life(source: String, fence: Incarnation): Row = Row(Life, key(source), "", Columns.empty.copy(n1 = fence.epoch, n2 = if (fence.live) 1L else 0L))
  private def root(t: DescriptionToken): Row = {
    token(t); live(t.source, t.incarnation)
    view.get(Description, descriptionKey(t)).filterNot(isRetired).getOrElse(throw RetrievalError("stale-claim", "manifest description is retired or missing"))
  }
  private def complete(t: DescriptionToken): Row = {
    val held = root(t)
    enough(held.columns.n2 == get[DescriptionSpec](held, "spec").pairCount)
    held
  }
  def create(source: String, expected: Incarnation, authorized: => Boolean, bind: () => Unit): Incarnation = {
    SourceAdmission.checkKey(source)
    check(!expected.live && expected.epoch >= 0L, "invalid", "creation requires an absent incarnation")
    stale(authorized)
    val held = fence(source)
    val opened = expected.copy(live = true)
    cas(held == expected || held == opened)
    if (held != opened) { bind(); put(life(source, opened)) }
    opened
  }
  private def binding(s: StageSpec, held: Option[HeldPublication]): Json = Json.obj((Vector("mode" -> s.mode.asJson,
    "rule" -> Json.fromString(s.rule.specSha256), "count" -> s.chunkCount.asJson, "digest" -> s.contentDigest.asJson,
    "owners" -> s.owners.toVector.sorted.asJson, "owner" -> s.admissionOwner.asJson) ++ held.map(h => "held" -> h.asJson))*)
  private def versionKey(s: StageSpec): String = versionKey(s.source, s.incarnation, s.version)
  def begin(s: StageSpec, observed: => Option[ManifestAuthority]): StageToken = beginAttempt(s, observed, None)
  def beginRestore(restore: RestoreSpec, observed: => Option[ManifestAuthority], proof: HeldProof): RestoreToken = {
    val held = restore.held
    val target = restore.target
    identity(held.namespace); SourceAdmission.checkKey(held.source); pin(held.pin); identity(restore.checkpoint)
    check(held.incarnation.live && held.incarnation.epoch >= 0L && held.owners.nonEmpty && held.contentDigest.matches("[0-9a-f]{64}"),
      "invalid", "invalid held publication identity")
    cas(target.owners == held.owners && target.admissionOwner == held.admissionOwner)
    check(target.rule == held.rule, "config", "restore lexical rule differs from held publication")
    enough(target.chunkCount == held.chunkCount && target.contentDigest == held.contentDigest)
    val p = held.vectors.profile
    p.validate()
    List(p.space.model, p.space.revision, p.space.queryPrefix, p.space.documentPrefix).foreach(RetrievalChecks.encodable)
    target.mode match {
      case v: ManifestMode.Vectors => check(v == held.vectors, "config", "restore cannot relabel a held vector profile or form")
      case ManifestMode.WordsOnly => ()
    }
    RestoreToken(beginAttempt(target, observed, Some(restore -> proof)))
  }
  private def beginAttempt(s: StageSpec, observed: => Option[ManifestAuthority], restore: Option[(RestoreSpec, HeldProof)]): StageToken = {
    SourceAdmission.checkKey(s.source); identity(s.version); identity(s.authority.build); s.authority.claim.foreach(identity)
    s.owners.foreach(SourceAdmission.checkKey); s.admissionOwner.foreach(SourceAdmission.checkKey)
    s.expected.foreach(head); s.replaces.foreach(token); s.parent.foreach(pin)
    check(s.chunkCount >= 0 && s.chunkCount <= RetrievalUnit.MaxManifestPieces && s.contentDigest.matches("[0-9a-f]{64}"),
      "invalid", "invalid manifest count or digest")
    token(s.description)
    live(s.source, s.incarnation); executable(s, restore.nonEmpty); stale(observed.contains(s.authority))
    val publication = restore.map(_._1.held)
    val vk = versionKey(s)
    val named = view.get(Version, vk)
    val latest = named.map(get[StageToken](_, "latest"))
    named.foreach(r => cas(get[Json](r, "binding") == binding(s, publication)))
    val previous = latest.flatMap(t => view.get(Stage, stageKey(t)))
    previous.filter(r => get[StageSpec](r, "spec") == s && restoreSpec(r, s) == restore.map(_._1)) match {
      case Some(r) =>
        stale(!isRetired(r) && get[Map[String, Long]](r, "policy") == preference(s.owners, None)._1)
        restore.foreach(authorize)
        get[StageToken](r, "token")
      case None =>
        cas(!named.exists(get[Boolean](_, "installed")) && latest == s.replaces && current(s.source) == s.expected)
        val d = root(s.description)
        cas(s.description.source == s.source && s.description.incarnation == s.incarnation &&
          get[DescriptionSpec](d, "spec").target == DescriptionTarget.Install(s.version, s.expected, s.owners) && get[Option[StageToken]](d, "assigned").isEmpty)
        val t = StageToken(index.namespace, s.source, s.incarnation, s.version, id())
        // Preflight every replacement row before retiring the old attempt.
        val importFields = restore.toVector.flatMap((r, _) => Vector("held" -> r.held.asJson, "exportCheckpoint" -> r.checkpoint.asJson))
        val fields = Vector("token" -> t.asJson, "spec" -> s.asJson, "policy" -> Json.obj(), "appended" -> StageProgress.Empty.asJson,
          "checked" -> Json.Null, "previous" -> (-1).asJson, "sealed" -> false.asJson) ++ importFields
        val header = room(row(Stage, stageKey(t), fields*))
        val v = room(row(Version, vk, "binding" -> binding(s, publication), "latest" -> t.asJson, "installed" -> false.asJson))
        val attached = room(change(d, "assigned" -> Option(t).asJson))
        val parent = s.parent.map(p => pinParent(s, p, publication.map(_.vectors)))
        val (opened, epochs) = capturePolicy(header, s.owners)
        stale(get[Map[String, Long]](d, "policy") == epochs)
        val writes = previous.toVector.flatMap(r => retirement(Some(r), Vector.empty, ordinaryOrigin)) ++ Vector(opened, v, attached) ++ parent
        if (restore.nonEmpty) admit(writes)
        restore.foreach(authorize)
        put(writes*)
        t
    }
  }
  private def pinParent(s: StageSpec, p: ManifestPin, restoring: Option[ManifestMode.Vectors]): Row = {
    val expected = parentToken(s, p)
    val current = installed(s.source).filter(r => get[StageToken](r, "token") == expected && get[ManifestHead](r, "head").pin == p)
      .getOrElse(throw RetrievalError("conflict", "carried parent is not current in this incarnation"))
    cas(get[Set[String]](current, "owners") == s.owners && get[Option[String]](current, "admissionOwner") == s.admissionOwner)
    val held = stage(expected)
    val parentSpec = get[StageSpec](held, "spec")
    val payload = payloadMode(held, parentSpec.mode)
    val compatible = restoring.fold(parentSpec.mode == s.mode && payload == s.mode)(_ == payload)
    check(parentSpec.rule == s.rule && compatible, "config", "carried parent has incompatible rule, profile or form")
    held.copy(columns = held.columns.copy(n2 = Math.addExact(held.columns.n2, 1L)))
  }
  private def releaseParent(s: StageSpec, origin: QueueOrigin): Vector[Row] = s.parent.toVector.flatMap { pin =>
    val parent = view.get(Stage, stageKey(parentToken(s, pin))).getOrElse(throw Bodies.unreadable(Stage))
    if (parent.columns.n2 <= 0L) throw Bodies.unreadable(parent)
    val next = parent.copy(columns = parent.columns.copy(n2 = parent.columns.n2 - 1L))
    next +: queued(Option.when(isRetired(next) && next.columns.n2 == 0L)(Stage -> next.key).toVector, origin)
  }

  private def appendInUnit(append: StagedManifest.Append, observed: => Option[ManifestAuthority]): StageProgress = {
    val prepared = prepareAppend(append, observed)
    val stages = prepared.inserts.map(i => view.staging.open(i.table, i.namespace, i.source))
    val names = prepared.inserts.zip(stages).map { (i, stage) =>
      stage.insert(i.rows)
      view.record(stage)
      StagedManifest.AcknowledgedAppend(i.table, i.namespace, i.source, stage.id)
    }
    prepared.install(view, names)
  }
  def append(t: StageToken, part: StagePart, observed: => Option[ManifestAuthority]): StageProgress =
    appendInUnit(StagedManifest.Append.Ordinary(t, part), observed)
  def appendRestore(t: RestoreToken, part: RestorePart, observed: => Option[ManifestAuthority], proof: HeldProof): StageProgress =
    appendInUnit(StagedManifest.Append.Restore(t, part, proof), observed)

  def seal(t: StageToken, expected: StageProgress, checked: Int, observed: => Option[ManifestAuthority], proof: Option[HeldProof]): SealProgress = {
    val (held, s, _) = guarded(t, observed, proof)
    check(checked >= 0, "invalid", "negative manifest seal cursor")
    enough(progress(held) == expected && expected.next == s.chunkCount)
    val soFar = get[Option[StageProgress]](held, "checked").getOrElse(StageProgress.Empty)
    val sealedVersion = get[Boolean](held, "sealed")
    if (checked == get[Int](held, "previous") || (sealedVersion && checked == soFar.next)) SealProgress(soFar.next, sealedVersion)
    else {
      cas(checked == soFar.next)
      val range = Option.when(checked < expected.next)(view.get(Range, rangeKey(t, checked))
        .getOrElse(throw RetrievalError("incomplete-generation", "manifest range missing")))
      val found = range.toVector.flatMap { r =>
        val size = r.columns.n2
        enough(r.columns.n1 == checked && size > 0 && size <= PartPieces && checked.toLong + size <= expected.next)
        pieces(r, checked, size.toInt, payloadMode(held, s.mode), packedRead = proof.nonEmpty,
          () => throw RetrievalError("incomplete-generation", "invalid stored manifest piece"))
      }
      val digests = found.map(_.digest)
      range.foreach(r => enough(digests.foldLeft(StageProgress.Empty)(StageProgress.combine) == get[StageProgress](r, "summary")))
      val keys = found.map(p => idKey(t, p.chunk.id))
      enough(keys.distinct.size == keys.size)
      keys.grouped(IdBatch).foreach { group =>
        def present: Boolean = try view.getAll(group.map(PieceId -> _), Nil).rows.exists(_.nonEmpty)
        catch { case _: AnswerTooLarge => group.exists(k => view.get(PieceId, k).nonEmpty) }
        enough(!present)
      }
      val next = digests.foldLeft(soFar)(StageProgress.combine)
      val completeVersion = next.next == expected.next
      if (completeVersion) { enough(next == expected && next.digest == s.contentDigest); complete(s.description) }
      val ids = found.zip(keys).map((p, k) => row(PieceId, k, "chunk" -> ChunkRows.digest(List(p.chunk)).asJson))
      val verified = change(held, "checked" -> next.asJson, "previous" -> checked.asJson, "sealed" -> completeVersion.asJson)
      val release = if (completeVersion) releaseParent(s, ordinaryOrigin) else Vector.empty
      val writes = (ids :+ verified) ++ release
      if (proof.nonEmpty) admit(writes)
      put(writes*)
      SealProgress(next.next, completeVersion)
    }
  }

  private def target(s: DescriptionSpec): (Option[ManifestHead], Set[String]) = s.target match {
    case DescriptionTarget.Refresh(h) => head(h); Some(h) -> installed(s.source).map(get[Set[String]](_, "owners")).getOrElse(Set.empty)
    case DescriptionTarget.Install(v, h, owners) => identity(v); h.foreach(head); owners.foreach(SourceAdmission.checkKey); h -> owners
  }
  def beginDescription(s: DescriptionSpec): DescriptionToken = {
    val t = DescriptionToken(index.namespace, s.source, s.incarnation, s.request)
    token(t); live(s.source, s.incarnation)
    check(s.header.attributes.isEmpty && s.pairCount >= 0, "invalid", "invalid manifest description header")
    description(s.header)
    val (expected, owners) = target(s)
    val rk = descriptionKey(t)
    view.get(Description, rk) match {
      case Some(held) => stale(!isRetired(held)); cas(get[DescriptionSpec](held, "spec") == s)
      case None =>
        cas(current(s.source) == expected)
        val fixed = row(Description, rk, "spec" -> s.asJson, "revision" -> id().asJson, "policy" -> Json.obj(), "assigned" -> Json.Null)
        put(capturePolicy(fixed, owners)._1)
    }
    t
  }
  private def pairRow(root: String, first: Int, pairs: Vector[ProjectionAttribute]): Row = row(PairPage, root + "/" + digit(first), "pairs" -> pairs.asJson)
    .copy(columns = Columns.empty.copy(s1 = root, n1 = first, n2 = pairs.size, a1 = SourceRow.scopeTerms(Set.empty, pairs)))
  def appendDescription(t: DescriptionToken, first: Int, pairs: Vector[ProjectionAttribute]): Int = {
    val r = root(t)
    check(first >= 0 && pairs.nonEmpty && first.toLong + pairs.size <= get[DescriptionSpec](r, "spec").pairCount, "invalid", "invalid manifest pair page")
    requireRoom(pairs.size <= PairPagePairs)
    val ordered = ProjectionAttribute.canonical(pairs)
    val page = pairRow(r.key, first, ordered)
    val end = first + ordered.size
    view.get(PairPage, page.key) match {
      case Some(old) => cas(get[Vector[ProjectionAttribute]](old, "pairs") == ordered)
      case None =>
        cas(first.toLong == r.columns.n2)
        if (first != 0) {
          val previous = view.range(KeyRange(PairPage, r.key + "/", Some(page.key), 1, reverse = true)).headOption
            .filter(p => p.columns.n1 + p.columns.n2 == first.toLong).getOrElse(throw Bodies.unreadable(PairPage))
          val last = get[Vector[ProjectionAttribute]](previous, "pairs").last
          check(ProjectionAttribute.ordering.lt(last, ordered.head), "invalid", "manifest pair order or duplicate")
        }
        put(page, r.copy(columns = r.columns.copy(n2 = end)))
    }
    end
  }
  private def headRow(t: StageToken, s: StageSpec, h: ManifestHead, root: String, d: ManifestDescription, count: Int): Row = {
    val (profile, space) = s.mode match {
      case ManifestMode.Vectors(p, _) => (p.id, p.space.id)
      case _ => ("", "")
    }
    val owners = index.preferences.toVector.flatMap(pref => s.owners.toVector.map(pref.key).sorted)
    val terms = SourceRow.scopeTerms(d.audience, Vector.empty) ++ s.admissionOwner.map(o => SourceRow.admissionTerm(Names.base64(o)))
    row(Head, key(t.source), "source" -> t.source.asJson, "incarnation" -> t.incarnation.asJson, "head" -> h.asJson,
      "version" -> t.version.asJson, "generation" -> t.id.asJson, "id" -> t.id.asJson, "profile" -> profile.asJson, "space" -> space.asJson,
      "mode" -> s.mode.asJson, "owners" -> s.owners.asJson, "admissionOwner" -> s.admissionOwner.asJson, "count" -> s.chunkCount.asJson,
      "digest" -> s.contentDigest.asJson, "token" -> t.asJson, "metadata" -> d.asJson, "pairCount" -> count.asJson)
      .copy(columns = Columns.empty.copy(s1 = root, s2 = d.expiresAt.fold("")(Moment.code), n1 = flags(d), a1 = terms, a2 = owners))
  }
  private def flags(d: ManifestDescription): Long = (if (d.eligible) SourceRow.Eligible else 0L) | (if (d.archived) SourceRow.Archived else 0L)
  def install(t: StageToken, observed: => Option[ManifestAuthority], proof: Option[HeldProof]): ManifestPin = {
    val held = stage(t)
    val s = get[StageSpec](held, "spec")
    entrance(held, proof.nonEmpty)
    executable(s, proof.nonEmpty)
    val pin = ManifestPin(t.version, t.id)
    val previous = installed(t.source)
    if (!previous.exists(get[ManifestHead](_, "head").pin == pin)) {
      val (_, _, allowed) = guarded(t, observed, proof)
      cas(previous.map(get[ManifestHead](_, "head")) == s.expected)
      enough(get[Boolean](held, "sealed") && get[Option[StageProgress]](held, "checked").contains(StageProgress(s.chunkCount, s.contentDigest)))
      val d = complete(s.description)
      val spec = get[DescriptionSpec](d, "spec")
      stale(spec.header.eligible && spec.header.expiresAt.forall(x => Moment.code(x) > Moment.ofMillis(view.stamp)))
      stale(proof.nonEmpty || s.mode == ManifestMode.WordsOnly || allowed)
      val expires = spec.header.expiresAt.map(x => (x.value * 1000).setScale(0, BigDecimal.RoundingMode.CEILING))
      val head = headRow(t, s, ManifestHead(pin, get[String](d, "revision")), d.key, spec.header, spec.pairCount)
      val next = room(if (proof.nonEmpty) change(head, "restored" -> true.asJson) else head)
      val version = view.get(Version, versionKey(s)).getOrElse(throw Bodies.unreadable(Version))
      if (get[StageToken](version, "latest") != t || get[Boolean](version, "installed")) throw Bodies.unreadable(version)
      val oldStage = previous.flatMap(r => view.get(Stage, stageKey(get[StageToken](r, "token"))))
      val oldRoots = previous.toVector.map(_.columns.s1)
      val writes = retirement(oldStage, oldRoots, ordinaryOrigin) ++ Vector(next, change(version, "installed" -> true.asJson))
      switch(ManifestSwitch(writes, Vector.empty), expires.filter(_ <= LastLeaseMillis).map(_.toLong))
    }
    pin
  }
  private def metadataRow(held: Row, h: ManifestHead, root: String, d: ManifestDescription, count: Int): Row = {
    val terms = SourceRow.scopeTerms(d.audience, Vector.empty) ++ held.columns.a1.filter(_.startsWith(SourceRow.AdmissionTerm))
    change(held, "head" -> h.asJson, "metadata" -> d.asJson, "pairCount" -> count.asJson).copy(columns = held.columns.copy(
      s1 = root, s2 = d.expiresAt.fold("")(Moment.code), n1 = flags(d), a1 = terms))
  }
  def applyDescription(t: DescriptionToken): ManifestHead = {
    val held = root(t)
    val s = get[DescriptionSpec](held, "spec")
    val expected = s.target match {
      case DescriptionTarget.Refresh(h) => h
      case _ => throw RetrievalError("invalid", "installation metadata is consumed by installStage")
    }
    val previous = installed(t.source).getOrElse(throw RetrievalError("conflict", "manifest head is absent"))
    val current = get[ManifestHead](previous, "head")
    if (previous.columns.s1 == held.key) current else {
      cas(current == expected)
      complete(t)
      stale(preference(get[Set[String]](previous, "owners"), None)._1 == get[Map[String, Long]](held, "policy"))
      val head = expected.copy(metadataRevision = get[String](held, "revision"))
      val next = room(metadataRow(previous, head, held.key, s.header, s.pairCount))
      val writes = retirement(None, Vector(previous.columns.s1), ordinaryOrigin) :+ next
      switch(ManifestSwitch(writes, Vector.empty), None)
      head
    }
  }
  def describe(source: String, expectedVersion: String, expected: Option[ManifestHead], d: ManifestDescription): Unit = {
    SourceAdmission.checkKey(source); identity(expectedVersion); expected.foreach(head)
    val submitted = description(d)
    requireRoom(submitted.attributes.size <= PairPagePairs)
    installed(source).foreach { held =>
      val current = get[ManifestHead](held, "head")
      cas(current.pin.version == expectedVersion && expected.forall(_ == current))
      val header = submitted.copy(attributes = Vector.empty)
      if (metadata(held) != header || get[Int](held, "pairCount") != submitted.attributes.size || pairPages(held.columns.s1, submitted.attributes.size) != submitted.attributes) {
        val revision = id()
        val t = DescriptionToken(index.namespace, source, get[Incarnation](held, "incarnation"), revision)
        val r = descriptionKey(t)
        val s = DescriptionSpec(source, t.incarnation, DescriptionTarget.Refresh(current), revision, header, submitted.attributes.size)
        val next = room(metadataRow(held, current.copy(metadataRevision = revision), r, header, s.pairCount))
        val root = room(row(Description, r, "spec" -> s.asJson, "revision" -> revision.asJson, "assigned" -> Json.Null,
          "policy" -> Json.obj(), "inline" -> true.asJson).copy(columns = Columns.empty.copy(n2 = s.pairCount)))
        val page = Option.when(submitted.attributes.nonEmpty)(room(pairRow(r, 0, submitted.attributes)))
        retireDescription(held.columns.s1, ordinaryOrigin)
        put((Vector(root, next) ++ page)*)
      }
    }
  }

  private def ordinaryOrigin: QueueOrigin = QueueOrigin.on(view, purge = false)
  private def checkpointRow: Row = view.get(Checkpoint, ns).getOrElse(Row(Checkpoint, ns, "0", Columns.empty))
  private def queued(work: Vector[(String, String)], origin: QueueOrigin): Vector[Row] = if (work.isEmpty) Vector.empty else {
    val now = checkpointRow
    val seq = now.columns.n2
    work.zipWithIndex.map { case ((kind, target), i) =>
      Row(Queue, ns + number(Math.addExact(seq, i.toLong)), "", Columns.empty.copy(s1 = kind, s2 = target, t1 = origin.micros, n2 = origin.mark))
    } :+ now.copy(columns = now.columns.copy(n2 = Math.addExact(seq, work.size.toLong)))
  }
  private def retirement(stage: Option[Row], roots: Vector[String], origin: QueueOrigin): Vector[Row] = {
    val old = stage.filterNot(isRetired)
    val keys = (old.toVector.map(r => descriptionKey(get[StageSpec](r, "spec").description)) ++ roots).distinct
    val descriptions = keys.flatMap(key => view.get(Description, key)).filterNot(isRetired)
    val queue = queued(descriptions.map(r => Description -> r.key) ++ old.toVector.filter(_.columns.n2 == 0L).map(r => Stage -> r.key), origin)
    // Keep an inexpensive receipt so the same request cannot be reused after its pages are unlinked.
    old.toVector.map(retired) ++ descriptions.map(r => retired(Row(Description, r.key, "", Columns.empty))) ++ queue
  }
  private def retireStage(r: Row, origin: QueueOrigin): Unit = put(retirement(Some(r), Vector.empty, origin)*)
  private def retireDescription(key: String, origin: QueueOrigin): Unit = put(retirement(None, Vector(key), origin)*)
  def abandonStage(t: StageToken): Unit = {
    token(t)
    if (fence(t.source) == t.incarnation) view.get(Stage, stageKey(t)).filter(get[StageToken](_, "token") == t).foreach { r =>
      cas(!current(t.source).exists(_.pin == ManifestPin(t.version, t.id)) && r.columns.n2 == 0L)
      retireStage(r, ordinaryOrigin)
    }
  }
  def abandonDescription(t: DescriptionToken): Unit = {
    token(t)
    if (fence(t.source) == t.incarnation) {
      val key = descriptionKey(t)
      cas(!installed(t.source).exists(_.columns.s1 == key))
      view.get(Description, key).filterNot(isRetired).foreach { r =>
        cas(get[Option[StageToken]](r, "assigned").isEmpty)
        retireDescription(key, ordinaryOrigin)
      }
    }
  }
  private val Detach = "detach"
  def purge(source: String, expected: Incarnation): Unit = {
    SourceAdmission.checkKey(source)
    check(expected.live && expected.epoch >= 0L && expected.epoch < Long.MaxValue, "invalid", "purge requires a live incarnation")
    val next = Incarnation(expected.epoch + 1L, false)
    val held = fence(source)
    stale(held == expected || held == next)
    if (held == expected) {
      val plan = ManifestSwitch(life(source, next) +: queued(Vector(Detach -> subject(source, expected)), QueueOrigin.on(view, purge = true)), Vector(Head -> key(source)))
      switch(plan, None)
    }
  }
  private def one(kind: String, prefix: String, after: Option[String]): Option[Row] =
    view.range(KeyRange(kind, prefix, after, 1, reverse = false)).headOption
  def collect(cursor: Long): ManifestCollection = {
    check(cursor >= 0L, "invalid", "negative manifest collector cursor")
    val before = checkpointRow
    val next = before.columns.n1
    if (cursor == next - 1L) ManifestCollection(next, true, before.body.toInt)
    else {
      cas(cursor == next)
      one(Queue, ns, None) match {
        case None => ManifestCollection(cursor, false, 0)
        case Some(task) =>
          val origin = QueueOrigin.of(task)
          val target = task.columns.s2
          def done(): Unit = view.delete(Queue, task.key)
          def remove(r: Row): Unit = view.delete(r.kind, r.key)
          val reclaimed = task.columns.s1 match {
            case Detach =>
              val kinds = Vector(Stage, Description, Version)
              val phase = task.columns.n1.toInt
              val kind = kinds(phase)
              one(kind, target, Option.when(task.body.nonEmpty)(task.body)) match {
                case Some(r) =>
                  kind match {
                    case Stage => retireStage(r, origin)
                    case Description => retireDescription(r.key, origin); remove(r)
                    case Version => remove(r)
                    case _ => throw Bodies.unreadable(Queue)
                  }
                  put(task.copy(body = r.key))
                case None if phase + 1 == kinds.size => done()
                case None => put(task.copy(body = "", columns = task.columns.copy(n1 = phase.toLong + 1L)))
              }
              0
            case Stage =>
              val stage = view.get(Stage, target).filter(r => isRetired(r) && r.columns.n2 == 0L).getOrElse(throw Bodies.unreadable(Stage))
              val t = get[StageToken](stage, "token")
              one(Range, target + "/", None) match {
                case Some(r) =>
                  val named = originNamed(t.source, t.incarnation, r.columns.s1, r.key)
                  remove(r)
                  if (named) 0 else 1
                case None =>
                  val ids = view.range(KeyRange(PieceId, target + "/", None, ReclaimIds, reverse = false))
                  if (ids.nonEmpty) ids.foreach(remove)
                  else {
                    if (!get[Boolean](stage, "sealed")) put(releaseParent(get[StageSpec](stage, "spec"), origin)*)
                    view.delete(Stage, target)
                    done()
                  }
                  0
              }
            case Description =>
              one(PairPage, target + "/", None) match {
                case Some(r) => remove(r)
                case None => done()
              }
              0
            case _ => throw Bodies.unreadable(Queue)
          }
          val after = checkpointRow
          val advanced = Math.addExact(cursor, 1L)
          put(after.copy(body = reclaimed.toString, columns = after.columns.copy(n1 = advanced)))
          ManifestCollection(advanced, true, reclaimed)
      }
    }
  }
}

object StagedManifest {
  enum Append {
    case Ordinary(token: StageToken, part: StagePart)
    case Restore(token: RestoreToken, part: RestorePart, proof: HeldProof)
  }
  final case class AppendInsert(table: StagedTable, namespace: String, source: String, rows: Vector[StagedRow])
  final case class AcknowledgedAppend(table: StagedTable, namespace: String, source: String, id: String)
  final class AppendPlan private[StagedManifest](val inserts: Vector[AppendInsert], val progress: StageProgress,
    private val target: String, private val offered: String, private val replay: Boolean) {
    override def equals(other: Any): Boolean = other match {
      case p: AppendPlan => target == p.target && offered == p.offered && replay == p.replay && progress == p.progress && inserts == p.inserts
      case _ => false
    }
    override def hashCode(): Int = (target, offered, replay, progress, inserts).##
  }

  // Engine-generated IDs have a 13-digit clock followed by a hyphen and a UUID. Both JSON and
  // block accounting charge the same bytes for this placeholder as for the eventual address.
  private[clickhouse] val SizedAddress = "0000000000000-" + new UUID(0L, 0L).toString
  private val Address = "[0-9]{13}-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}".r

  private[clickhouse] def stagedBytes(row: StagedRow, namespace: String, source: String): Long = {
    val values = row.values.iterator.map {
      case StagedValue.Text(s) => ManifestWire.escaped(s).toLong
      case StagedValue.Texts(ss) => ss.iterator.map(s => ManifestWire.escaped(s).toLong + 1L).sum + 2L
      case StagedValue.Wholes(nn) => nn.iterator.map(n => n.toString.length.toLong + 1L).sum + 2L
      case _ => throw new IllegalStateException("unexpected manifest staged column")
    }.sum
    // Covers stage, field labels, punctuation, and the engine's INSERT framing per row.
    512L + source.length + namespace.length + values
  }

  private[clickhouse] final case class Prepared(target: String, offered: String, progress: StageProgress,
    inserts: Vector[AppendInsert], writes: Vector[Row]) {
    def plan: AppendPlan = new AppendPlan(inserts, progress, target, offered, writes.isEmpty)
    def install(view: WriteView, acknowledged: Vector[AcknowledgedAppend]): StageProgress = {
      RetrievalChecks(acknowledged.size == inserts.size && inserts.zip(acknowledged).forall { (p, a) =>
        p.table == a.table && p.namespace == a.namespace && p.source == a.source && a.id.length == SizedAddress.length && Address.matches(a.id)
      } && acknowledged.map(_.id).distinct.size == acknowledged.size, "conflict", "acknowledgements differ from the planned inserts")
      val named = if (inserts.isEmpty) writes else {
        val range = writes.head
        writes.updated(0, range.copy(columns = range.columns.copy(s1 = acknowledged.head.id, s2 = acknowledged.lift(1).fold("")(_.id))))
      }
      named.foreach(view.put)
      progress
    }
  }

  private final class PlanningRead(index: ClickHouseRetrieval, view: ReadView) extends RetrievalViews(index, view) {
    def prepare(limits: UnitLimits, append: Append, observed: => Option[ManifestAuthority]): Prepared = {
      manifestLayout()
      val codec = new ManifestAppendCodec(index, view, limits)
      append match {
        case _: Append.Ordinary => codec.prepareAppend(append, observed)
        case _: Append.Restore => ManifestWire.bounded(codec.prepareAppend(append, observed))
      }
    }
  }
  /** Plans one offer at the caller's snapshot, without opening a stage or retaining the view or proof. */
  def planAppend(index: ClickHouseRetrieval, view: ReadView, limits: UnitLimits,
    append: Append)(observed: => Option[ManifestAuthority]): AppendPlan =
    new PlanningRead(index, view).prepare(limits, append, observed).plan

  /** The caller owns the exact intents, payload reread and record of each fresh stage. Revalidate
    * the logical offer and install its names and progress in the caller's block, never another INSERT. */
  def installAcknowledgedAppend(index: ClickHouseRetrieval, view: WriteView,
    append: Append, plan: AppendPlan, acknowledged: Vector[AcknowledgedAppend])
    (observed: => Option[ManifestAuthority]): StageProgress = {
    val checked = new PlanningRead(index, view).prepare(view.unitLimits, append, observed)
    RetrievalChecks(checked.plan == plan, "conflict", "manifest append plan changed")
    checked.install(view, acknowledged)
  }
}

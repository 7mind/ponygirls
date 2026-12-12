package ponygirls.retrieval.mongodb

import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, MongoStore, Query, Stored, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexDoc, LexicalRule}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.util.control.NonFatal

private[mongodb] object StagedWrites {
  val CarryLeaves = 32
  val CarryRows: Int = CarryLeaves * StagedView.PageRows

  // Incarnation guard, head, immutable identity, old stage and description, and both work records.
  val SwitchDocuments = 7L
  val SwitchBytes: Long = SwitchDocuments * StagedView.HeaderBytes

  /** The caller must let this scope exit the writing unit: a swallowed refusal still aborts it. */
  final class Scope(unit: WriteUnit, indexes: Vector[MongoRetrieval], reservations: Map[String, Int]) {
    private var failure = Option.empty[Throwable]
    private var reserved = false
    private var switched = Map.empty[String, Int]
    def call[A](body: => A): A = {
      failure.foreach(throw _)
      try body catch { case NonFatal(error) => failure = Some(error); throw error }
    }
    def reserve(index: MongoRetrieval): Unit = {
      val before = switched.getOrElse(index.namespace, 0)
      if (before >= reservations(index.namespace)) StagedView.capacity()
      if (!reserved) {
        val count = reservations.valuesIterator.map(_.toLong).sum
        val bound = indexes.map(_.limits.unitBytes).min.toLong
        val remaining = bound - UnitCounts.bytes(unit)
        if (remaining < 0L || count > remaining / SwitchBytes) StagedView.capacity()
        val docs = SwitchDocuments * count
        val bytes = SwitchBytes * count
        UnitCounts.declare(unit, docs, docs, (0L, 0L), bytes, bound)
        reserved = true
      }
      switched = switched.updated(index.namespace, before + 1)
    }
    def result[A](body: => A): A = {
      val answer = body
      failure.foreach(throw _)
      answer
    }
  }
}

private[mongodb] final class StagedWrites(index: MongoRetrieval, unit: WriteUnit, scope: Option[StagedWrites.Scope])
    extends StagedView(index, unit) with RetrievalUnit {
  import StagedView.*
  import StagedDocuments.*
  import MongoRetrieval.{Layouts, Staged}

  private val Zero = (0L, 0L)
  private def ordinaryOrigin: WorkOrigin = WorkOrigin(unit.now, purge = false)
  private def uuid(): String = UUID.randomUUID().toString
  private def run[A](body: => A): A = scope.fold(body)(_.call(body))
  private def access[A](body: => A): A = run { checkRule(); body }
  private def direct(): Nothing = run { throw RetrievalError("config", "operation requires Direct retrieval layout") }
  private def bad(field: String): Nothing = throw MongoFailure.stored(Staged, field)

  private final case class Write(documents: Long, entries: Long, bytes: Long, send: () => Unit)
  private def sized(doc: BsonDocument, max: Int): Long = {
    val bytes = Encoded.bytes(doc).toLong
    if (bytes > max) capacity()
    bytes
  }
  private def put(doc: BsonDocument, collection: String = Staged, entries: Long = 1L): Write =
    Write(1L, entries, sized(doc, HeaderBytes), () => unit.in(collection).put(doc))
  private def erase(key: String, collection: String = Staged, entries: Long = 1L): Write =
    Write(1L, entries, 0L, () => if (!unit.in(collection).delete(key)) throw MongoFailure.stored(collection, "_id"))
  private def insertPages(docs: Vector[BsonDocument]): Write = {
    val sizedDocs = docs.map(d => d -> sized(d, PageBytes))
    val total = sizedDocs.iterator.map(_._2).sum
    Write(docs.size, docs.size, total, () => {
      var pending = Vector.empty[BsonDocument]
      var bytes = 0L
      def flush(): Unit = if (pending.nonEmpty) { unit.in(Staged).insertAll(pending); pending = Vector.empty; bytes = 0L }
      sizedDocs.foreach { (doc, size) =>
        if (bytes + size > PageBytes) flush()
        pending :+= doc; bytes += size
      }
      flush()
    })
  }
  private def execute(writes: Vector[Write], switching: Boolean = false): Unit = if (writes.nonEmpty) {
    val documents = writes.iterator.map(_.documents).sum
    val entries = writes.iterator.map(_.entries).sum
    val bytes = writes.iterator.map(_.bytes).sum
    if (switching) {
      require(documents <= StagedWrites.SwitchDocuments && entries <= StagedWrites.SwitchDocuments && bytes <= StagedWrites.SwitchBytes,
        "manifest switch exceeded its fixed reservation")
    }
    if (switching && scope.nonEmpty) scope.get.reserve(index)
    else {
      val (docs, keys, measured) = if (switching) (StagedWrites.SwitchDocuments, StagedWrites.SwitchDocuments, StagedWrites.SwitchBytes)
      else (documents, entries, bytes)
      if (measured > index.limits.unitBytes - UnitCounts.bytes(unit)) capacity()
      UnitCounts.declare(unit, docs, keys, Zero, measured, index.limits.unitBytes)
    }
    writes.foreach(_.send())
  }
  private def lifeRow(source: String, value: Incarnation): BsonDocument = row(keys.life(source), "epoch" -> Doc.long(value.epoch), "live" -> Doc.flag(value.live), "guard" -> Doc.text(uuid()))
  /** Revocation in another transaction conflicts with this write through the runtime's common commit fence.
    * Mutations of this source also conditionally bump its local incarnation guard. */
  private def guard(source: String, incarnation: Incarnation, next: Incarnation): Write = {
    val old = get(keys.life(source)).filter(life(_) == incarnation).getOrElse(throw RetrievalError("stale-claim", "manifest incarnation changed"))
    val replacement = lifeRow(source, next)
    val filter = Doc("_id" -> Doc.text(old.id), "guard" -> Doc.text(old.text("guard")))
    val update = Doc("$set" -> Doc("epoch" -> replacement.get("epoch"), "live" -> replacement.get("live"), "guard" -> replacement.get("guard")))
    Write(1L, 1L, sized(replacement, HeaderBytes), () =>
      if (!unit.in(Staged).update(filter, update)) bad("guard"))
  }
  private def guard(source: String, incarnation: Incarnation): Write = guard(source, incarnation, incarnation)
  private def isCurrent(s: Stored, token: StageToken): Boolean = installed(token.source).exists(rootId(_) == s.nested("token").text("id"))
  private def executable(ruleId: ponygirls.retrieval.lexical.RuleId, binding: ManifestMode, restoring: Boolean): Unit = {
    RetrievalChecks(ruleId == LexicalRule.id, "config", "manifest lexical rule mismatch: rebuild required")
    binding match {
      case ManifestMode.Vectors(profile, _) if !restoring => RetrievalChecks(index.profile.contains(profile), "config", "manifest vector profile is not executable")
      case _ => ()
    }
  }
  private def entrance(identity: Stored, restoring: Boolean): Unit =
    conflict(identity.document.containsKey("held") == restoring, "wrong entrance for manifest attempt")
  private def authorize(spec: RestoreSpec, proof: HeldProof): Unit = HeldAccess.Import(spec).requireProof(proof)
  private def guarded(value: StageToken, s: Stored, observed: => Option[ManifestAuthority], proof: Option[HeldProof]): Unit = {
    val identity = s.nested("identity")
    entrance(identity, proof.nonEmpty)
    executable(rule(identity.nested("rule")), mode(identity, "mode"), proof.nonEmpty)
    stillLive(observed.contains(authority(s.nested("attempt").nested("authority"))), "manifest authority is not current")
    stillLive(policyOf(identity.texts("owners").toSet) == s.text("policy"), "manifest owner policy changed")
    proof.foreach(authorize(restoreSpec(value, s).getOrElse(bad("held")), _))
  }
  private def policyOf(owners: Set[String]): String = policy(owners)._1.toString

  def createIncarnation(id: String, expected: Incarnation)(authorized: => Boolean): Incarnation = run {
    SourceAdmission.checkKey(id)
    invalid(expected.epoch >= 0L && !expected.live, "creation needs an absent incarnation")
    val bound = checkRule()
    stillLive(authorized, "no authority to create manifest incarnation")
    val current = fence(id)
    val opened = expected.copy(live = true)
    conflict(current == expected || current == opened, "manifest creation fence changed")
    if (current != opened) {
      val change = if (get(keys.life(id)).isEmpty) put(lifeRow(id, opened)) else guard(id, current, opened)
      execute(Option.unless(bound)(put(layoutRule(index.ns), Layouts)).toVector :+ change)
    }
    opened
  }

  def beginStage(spec: StageSpec)(observed: => Option[ManifestAuthority]): StageToken = access {
    beginAttempt(spec, observed, None)
  }
  override def beginRestore(spec: RestoreSpec)(observed: => Option[ManifestAuthority], proof: HeldProof): RestoreToken = access {
    val held = spec.held
    val target = spec.target
    opaque(held.namespace); SourceAdmission.checkKey(held.source); valid(held.pin); opaque(spec.checkpoint); validDigest(held.contentDigest)
    invalid(held.incarnation.live && held.incarnation.epoch >= 0L && held.owners.nonEmpty, "held publication needs live incarnation and attributed owners")
    conflict(target.owners == held.owners && target.admissionOwner == held.admissionOwner, "restore target has different attribution")
    RetrievalChecks(target.rule == held.rule, "config", "restore lexical rule differs from held publication")
    complete(target.chunkCount == held.chunkCount && target.contentDigest == held.contentDigest, "restore binding has different content")
    val p = held.vectors.profile
    p.validate()
    List(p.space.model, p.space.revision, p.space.queryPrefix, p.space.documentPrefix).foreach(RetrievalChecks.encodable)
    target.mode match {
      case v: ManifestMode.Vectors => RetrievalChecks(v == held.vectors, "config", "restore cannot relabel a held vector profile or form")
      case ManifestMode.WordsOnly => ()
    }
    RestoreToken(beginAttempt(target, observed, Some(spec -> proof)))
  }
  private def validDigest(digest: String): Unit =
    invalid(digest.length == 64 && digest.forall(c => (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')), "invalid manifest digest")
  private def beginAttempt(spec: StageSpec, observed: => Option[ManifestAuthority], restore: Option[(RestoreSpec, HeldProof)]): StageToken = {
    SourceAdmission.checkKey(spec.source); opaque(spec.version); opaque(spec.authority.build); spec.authority.claim.foreach(opaque)
    spec.owners.foreach(SourceAdmission.checkKey); spec.admissionOwner.foreach(SourceAdmission.checkKey)
    spec.expected.foreach(valid); spec.parent.foreach(valid); spec.replaces.foreach(token); token(spec.description)
    invalid(spec.chunkCount >= 0 && spec.chunkCount <= RetrievalUnit.MaxManifestPieces, "invalid manifest chunk count")
    validDigest(spec.contentDigest)
    live(spec.source, spec.incarnation)
    executable(spec.rule, spec.mode, restore.nonEmpty)
    stillLive(observed.contains(spec.authority), "manifest authority is not current")
    val publication = restore.map(_._1.held)
    val identity = immutable(spec, publication)
    val attemptDoc = attempt(spec, restore.map(_._1.checkpoint))
    val key = keys.version(spec.source, spec.incarnation, spec.version)
    identityKey(key)
    val registered = get(key)
    val previous = registered.map(r => stageToken(r.nested("latest")))
    val held = previous.flatMap(t => get(keys.stage(t)))
    registered.foreach(r => conflict(r.nested("identity").document == identity, "manifest version has different immutable content or binding"))
    held.filter(_.nested("attempt").document == attemptDoc) match {
      case Some(s) =>
        stillLive(!s.flag("retired") && policyOf(spec.owners) == s.text("policy"), "manifest attempt is retired or policy changed")
        restore.foreach(authorize)
        stageToken(s.nested("token"))
      case None =>
        conflict(!registered.exists(_.flag("installed")) && previous == spec.replaces, "manifest attempt expectation changed")
        val current = installed(spec.source)
        conflict(current.map(rootHead) == spec.expected, "expected manifest head or metadata changed")
        val meta = description(spec.description)
        conflict(spec.description.source == spec.source && spec.description.incarnation == spec.incarnation &&
          meta.nested("target").document == target(DescriptionTarget.Install(spec.version, spec.expected, spec.owners)), "description targets another installation")
        conflict(meta.textOption("assigned").isEmpty, "description already belongs to an attempt")
        stillLive(policyOf(spec.owners) == meta.text("policy"), "description owner policy changed")
        val parent = spec.parent.map { named =>
          val head = current.filter(h => rootHead(h).pin == named && life(h.nested("incarnation")) == spec.incarnation)
            .getOrElse(throw RetrievalError("conflict", "manifest parent is not current in this incarnation"))
          val old = head.nested("identity")
          conflict(old.texts("owners").toSet == spec.owners && old.textOption("admissionOwner") == spec.admissionOwner,
            "manifest parent has different owners")
          val sameMode = publication match {
            case Some(p) => vectors(old).contains(p.vectors)
            case None => mode(old, "mode") == spec.mode && (spec.mode != ManifestMode.WordsOnly || vectors(old).isEmpty)
          }
          RetrievalChecks(sameMode && rule(old.nested("rule")) == spec.rule, "config", "manifest parent has incompatible binding")
          stage(parentToken(spec.source, spec.incarnation, named))
        }
        restore.foreach(authorize)
        val created = StageToken(index.namespace, spec.source, spec.incarnation, spec.version, uuid())
        val stageDoc = row(keys.stage(created), "token" -> stageToken(created), "identity" -> identity, "attempt" -> attemptDoc,
          "policy" -> Doc.text(meta.text("policy")), "progress" -> progress(StageProgress.Empty), "verified" -> BsonNull.VALUE,
          "retired" -> Doc.flag(false))
        if (parent.nonEmpty) stageDoc.append("parentHeld", Doc.flag(true))
        val binding = row(key, "identity" -> identity, "latest" -> stageToken(created), "installed" -> Doc.flag(false))
        execute(Vector(guard(spec.source, spec.incarnation), put(stageDoc), put(binding), put(changed(meta, "assigned" -> Doc.text(created.id)))) ++
          held.toVector.flatMap(retireStage(_, ordinaryOrigin, retireMetadata = true)) ++ parent.map(pinParent))
        created
    }
  }

  private def vectorFor(binding: ManifestMode, offered: List[Double], exact: Boolean): Array[Float] = binding match {
    case ManifestMode.WordsOnly => throw RetrievalError("invalid", "words-only parts cannot contain vectors")
    case ManifestMode.Vectors(profile, form) =>
      Vectors.validate(offered, profile.space.dimensions)
      val kept = offered.iterator.map(_.toFloat).toArray
      invalid(kept.forall(_.isFinite) && kept.exists(_ != 0f), "invalid stored manifest vector")
      if (exact || form == ManifestVectorForm.Float16)
        invalid(offered.forall { x =>
          val stored = if (form == ManifestVectorForm.Float16) half(x.toFloat) else x.toFloat
          bits(x) == bits(stored.toDouble)
        }, "manifest components must be supplied in exact stored form")
      kept
  }
  private def half(x: Float): Float = java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x))
  private def bits(x: Double): Long = java.lang.Double.doubleToRawLongBits(x)
  private def actualVector(p: Stored): Option[Array[Float]] = if (p.document.get("vector").isNull) None else Some(p.vector("vector"))
  private def offered(p: Stored): Option[Vector[Long]] = actualVector(p).map { v =>
    if (p.document.get("offer").isNull) v.iterator.map(x => bits(x.toDouble)).toVector
    else {
      val b = ByteBuffer.wrap(p.bytes("offer"))
      if (b.remaining() != v.length * java.lang.Long.BYTES) bad("offer")
      Vector.fill(v.length)(b.getLong())
    }
  }
  private def encodedPiece(origin: String, slot: Int, piece: RestorePiece, binding: ManifestMode, exact: Boolean): (BsonDocument, Option[List[Double]]) = {
    val c = piece.chunk
    val offer = piece.components
    valid(c)
    val vector = offer.map(vectorFor(binding, _, exact))
    val lossless = offer.zip(vector).flatMap { (raw, stored) =>
      Option.when(!raw.iterator.map(bits).sameElements(stored.iterator.map(f => bits(f.toDouble)))) {
        val buffer = ByteBuffer.allocate(stored.length * java.lang.Long.BYTES)
        raw.foreach(x => buffer.putLong(bits(x)))
        buffer.array()
      }
    }
    val rawUnits = c.text.length.toLong + c.id.length + c.provenance.field.length + c.provenance.pointer.fold(0)(_.length) +
      (if (c.segments == Vector(c.text)) 0L else c.segments.iterator.map(_.length.toLong).sum)
    if (rawUnits > PageBytes) capacity()
    val analyzed = try LexicalPages.analysis(LexicalRule.analyze(c.segments), PageBytes) catch {
      case s: StorageFailure if s.failureClass == StorageFailureClass.UnitTooLarge => capacity()
    }
    val fields = payload(c) ++ Vector("slot" -> Doc.int(slot), "analysis" -> Doc.bytes(analyzed),
      "vector" -> Doc.optional(vector)(Doc.vector), "offer" -> Doc.optional(lossless)(Doc.bytes))
    val doc = row(keys.piece(origin, slot), fields*)
    piece.ordinal match {
      case HeldOrdinal.Dense => ()
      case HeldOrdinal.Legacy(value) =>
        invalid(value.forall(_ >= 0), "negative legacy tie ordinal")
        doc.append("legacyOrdinal", Doc.optional(value)(Doc.int))
    }
    doc -> vector.map(_.iterator.map(_.toDouble).toList)
  }
  def stagePart(value: StageToken, part: StagePart)(observed: => Option[ManifestAuthority]): StageProgress = access {
    val s = stage(value)
    guarded(value, s, observed, None)
    stillLive(!isCurrent(s, value), "manifest stage has already installed")
    part match {
      case StagePart.Chunks(first, chunks, offered) =>
        invalid(chunks.size == offered.size, "invalid manifest part bounds")
        appendBounds(s, first, chunks.size)
        if (chunks.size > PageRows) capacity()
        appendChunks(value, s, first, chunks.zip(offered).map((chunk, components) => RestorePiece(chunk, HeldOrdinal.Dense, components)), exact = false)
      case StagePart.Carried(first, count, parentFirst) => appendCarry(value, s, first, count, parentFirst, restoring = false)
    }
  }
  override def restorePart(token: RestoreToken, part: RestorePart)(observed: => Option[ManifestAuthority], proof: HeldProof): StageProgress = access {
    val value = token.stage
    val s = stage(value)
    guarded(value, s, observed, Some(proof))
    stillLive(!isCurrent(s, value), "manifest stage has already installed")
    part match {
      case RestorePart.Chunks(first, pieces) => appendChunks(value, s, first, pieces, exact = true)
      case RestorePart.Carried(first, count, parentFirst) => appendCarry(value, s, first, count, parentFirst, restoring = true)
    }
  }
  private def appendBounds(s: Stored, first: Int, count: Int): Unit =
    invalid(count > 0 && first >= 0 && first.toLong + count <= s.nested("identity").int("count"), "invalid manifest part bounds")
  private def prefixEnd(s: Stored, first: Int): StageProgress = {
    conflict(Fields.nested(s, "verified").isEmpty, "manifest appends are frozen")
    val before = progress(s.nested("progress"))
    conflict(first == before.next, "manifest part is not the next dense append")
    before
  }
  private def rangeRow(root: String, first: Int, count: Int, origin: String, offset: Int, after: StageProgress, summary: StageProgress): BsonDocument =
    row(keys.range(root, first), "first" -> Doc.int(first), "count" -> Doc.int(count), "origin" -> Doc.text(origin),
      "offset" -> Doc.int(offset), "progress" -> progress(after), "summary" -> progress(summary))
  private def appendChunks(value: StageToken, s: Stored, first: Int, supplied: Vector[RestorePiece], exact: Boolean): StageProgress = {
    val n = supplied.size
    appendBounds(s, first, n)
    if (n > PageRows) capacity()
    get(keys.range(value.id, first)) match {
      case Some(held) =>
        conflict(!held.document.containsKey("carry") && n == held.int("count"), "manifest part replay differs")
        val found = all(StagedKeys.scan(keys.pieces(held.text("origin"))).limited(n))
        complete(found.size == n, "manifest origin payload is missing")
        conflict(found.iterator.zip(supplied.iterator).forall { (p, offeredPiece) =>
          chunk(p) == offeredPiece.chunk && ordinal(p) == offeredPiece.ordinal && offered(p) == offeredPiece.components.map(_.iterator.map(bits).toVector)
        }, "manifest part replay differs")
        progress(held.nested("progress"))
      case None =>
        val before = prefixEnd(s, first)
        val origin = uuid()
        val binding = vectors(s.nested("identity")).getOrElse(ManifestMode.WordsOnly)
        var payloadBytes = 0L
        var after = before
        var summary = StageProgress.Empty
        var seenBytes = 0L
        val pieces = supplied.iterator.zipWithIndex.map { (piece, slot) =>
          val (doc, stored) = encodedPiece(origin, slot, piece, binding, exact)
          payloadBytes += sized(doc, PageBytes)
          if (payloadBytes > PartBytes) capacity()
          seenBytes += sized(row(keys.seen(value.id, piece.chunk.id), "origin" -> Doc.text(origin), "slot" -> Doc.int(slot)), PageBytes)
          if (seenBytes > PageBytes) capacity()
          val digest = HeldProgress.pieceDigest(piece.copy(components = stored))
          after = StageProgress.combine(after, digest)
          summary = StageProgress.combine(summary, digest)
          doc
        }.toVector
        val range = rangeRow(value.id, first, n, origin, 0, after, summary)
        val physical = row(keys.part(origin), "count" -> Doc.int(n), "references" -> Doc.int(1))
        execute(Vector(guard(value.source, value.incarnation), put(changed(s, "progress" -> progress(after))), put(range), put(physical), insertPages(pieces)))
        after
    }
  }

  private def parentToken(source: String, inc: Incarnation, named: ManifestPin): StageToken =
    StageToken(index.namespace, source, inc, named.version, named.id)
  private def pins(s: Stored): Int = {
    val count = if (s.document.containsKey("pins")) s.int("pins") else 0
    if (count < 0) bad("pins")
    count
  }
  private def pinParent(s: Stored): Write = {
    val n = pins(s)
    if (n == Int.MaxValue) capacity()
    put(changed(s, "pins" -> Doc.int(n + 1)))
  }
  private def pinnedParent(s: Stored, child: StageToken): Option[Stored] = Option.when(s.document.containsKey("parentHeld") && s.flag("parentHeld")) {
    val named = parentToken(child.source, child.incarnation, pin(s.nested("attempt").nested("parent")))
    get(keys.stage(named)).filter(p => stageToken(p.nested("token")) == named && pins(p) > 0).getOrElse(bad("parent pin"))
  }
  private def releaseParent(s: Stored, origin: => WorkOrigin): Vector[Write] = {
    val left = pins(s) - 1
    Vector(put(changed(s, "pins" -> Doc.int(left)))) ++ Option.when(left == 0 && s.flag("retired"))(stageWork(s, origin))
  }
  private def interval(from: String, until: String): BsonDocument = Doc("_id" -> Doc("$gte" -> Doc.text(from), "$lt" -> Doc.text(until)))
  private def pieceSlice(origin: String, start: Int, count: Int): Query =
    Query(interval(keys.piece(origin, start), keys.piece(origin, start + count))).sorted(StagedKeys.ascending).limited(count)

  private def appendCarry(value: StageToken, s: Stored, logicalFirst: Int, count: Int, parentFirst: Int, restoring: Boolean): StageProgress = {
    import StagedWrites.{CarryLeaves, CarryRows}
    appendBounds(s, logicalFirst, count)
    invalid(parentFirst >= 0, "invalid manifest parent range")
    if (count > (if (restoring) PageRows else CarryRows)) capacity()
    get(keys.range(value.id, logicalFirst)) match {
      case Some(held) =>
        val replay = Option.when(held.document.containsKey("carry"))(Fields.nested(held, "carry")).flatten.filter(r => r.int("count") == count && r.int("parentFirst") == parentFirst)
          .getOrElse(throw RetrievalError("conflict", "manifest part replay differs"))
        progress(replay.nested("progress"))
      case None =>
        var after = prefixEnd(s, logicalFirst)
        val parent = pinnedParent(s, value).getOrElse(throw RetrievalError("conflict", "manifest stage has no parent pin"))
        val end = parentFirst.toLong + count
        invalid(end <= parent.nested("identity").int("count"), "carried range outside parent")
        val root = parent.nested("token").text("id")
        val prefix = keys.ranges(root)
        val from = keys.range(root, parentFirst)
        val start = if (parentFirst == 0) from else first(StagedKeys.predecessor(prefix, from))
          .getOrElse(throw RetrievalError("incomplete-generation", "manifest parent range is missing")).id
        val leaves = all(Query(interval(start, keys.range(root, end.toInt))).sorted(StagedKeys.ascending).limited(CarryLeaves + 1))
        if (leaves.size > CarryLeaves) capacity()
        val origins = scala.collection.mutable.LinkedHashMap.empty[String, (Stored, Int)]
        val projection = Doc((Vector("slot", "vector", "legacyOrdinal") ++ ChunkFields).map(_ -> Doc.int(1))*)
        val binding = vectors(s.nested("identity")).getOrElse(ManifestMode.WordsOnly)
        var payloadBytes = 0L
        var seenBytes = 0L
        var next = parentFirst
        val ranges = leaves.map { leaf =>
          val n = leaf.int("count")
          val logical = leaf.int("first")
          val origin = leaf.text("origin")
          val offset = leaf.int("offset")
          val (physical, uses) = origins.getOrElse(origin, get(keys.part(origin))
            .getOrElse(throw RetrievalError("incomplete-generation", "manifest origin is missing")) -> 0)
          complete(n > 0 && n <= PageRows && logical >= 0 && leaf.id == keys.range(root, logical) &&
            offset >= 0 && offset.toLong + n <= physical.int("count") && physical.int("count") <= PageRows && physical.int("references") > 0,
            "invalid stored manifest parent range")
          val lo = math.max(logical, parentFirst)
          val hi = math.min(logical.toLong + n, end).toInt
          complete(lo == next && hi > lo, "manifest parent range is not dense")
          val startSlot = offset + lo - logical
          val stopSlot = startSlot + hi - lo
          val childFirst = after.next
          var slot = startSlot
          var summary = StageProgress.Empty
          rows.foreach(pieceSlice(origin, slot, stopSlot - slot).projected(projection)) { raw =>
            val p = Stored(Staged, raw)
            complete(p.int("slot") == slot && p.id == keys.piece(origin, slot), "manifest origin slot differs")
            val c = chunk(p)
            val components = actualVector(p)
            if (restoring) {
              payloadBytes += sized(raw, PageBytes)
              seenBytes += sized(seenRow(value, c.id, origin, slot), PageBytes)
              if (payloadBytes > PartBytes || seenBytes > PageBytes) capacity()
              verifyVector(components, binding)
            }
            val digest = HeldProgress.pieceDigest(RestorePiece(c, ordinal(p), components.map(_.iterator.map(_.toDouble).toList)))
            after = StageProgress.combine(after, digest)
            summary = StageProgress.combine(summary, digest)
            slot += 1
          }
          complete(slot == stopSlot, "manifest origin payload is missing")
          origins(origin) = physical -> (uses + 1)
          next = hi
          rangeRow(value.id, childFirst, hi - lo, origin, startSlot, after, summary).append("carry", BsonNull.VALUE)
        }
        complete(next.toLong == end && after.next == logicalFirst + count, "manifest parent range is not covered")
        // Only the first leaf accepts replay of this whole offer, even after the parent pin has gone.
        ranges.head.put("carry", Doc("count" -> Doc.int(count), "parentFirst" -> Doc.int(parentFirst), "progress" -> progress(after)))
        val references = origins.valuesIterator.map { (physical, uses) =>
          val refs = physical.int("references")
          if (refs > Int.MaxValue - uses) capacity()
          put(changed(physical, "references" -> Doc.int(refs + uses)))
        }.toVector
        execute(Vector(guard(value.source, value.incarnation), put(changed(s, "progress" -> progress(after)))) ++ ranges.map(put(_)) ++ references)
        after
    }
  }

  private def seenRow(value: StageToken, id: String, origin: String, slot: Int): BsonDocument =
    row(keys.seen(value.id, id), "origin" -> Doc.text(origin), "slot" -> Doc.int(slot))
  private def verifyVector(vector: Option[Array[Float]], binding: ManifestMode): Unit = binding match {
    case ManifestMode.WordsOnly => complete(vector.isEmpty, "unexpected manifest vector")
    case ManifestMode.Vectors(profile, form) =>
      complete(vector.exists(v => v.length == profile.space.dimensions && v.forall(_.isFinite) && v.exists(_ != 0f) &&
        (form == ManifestVectorForm.Float32 || v.forall(x => half(x) == x))), "missing or invalid manifest vector")
  }
  private def analyzed(p: Stored): LexDoc = LexicalPages.analysis(Iterator.single(p.bytes("analysis")))
  private def verifyPart(value: StageToken, binding: ManifestMode, before: StageProgress): (StageProgress, Vector[BsonDocument]) = {
    val range = get(keys.range(value.id, before.next)).getOrElse(throw RetrievalError("incomplete-generation", "manifest range is missing"))
    val physical = get(keys.part(range.text("origin"))).getOrElse(throw RetrievalError("incomplete-generation", "manifest origin is missing"))
    val n = range.int("count")
    val lo = range.int("offset")
    complete(range.int("first") == before.next && n > 0 && n <= PageRows && lo >= 0 && lo.toLong + n <= physical.int("count"), "invalid stored manifest range")
    val pieces = all(pieceSlice(range.text("origin"), lo, n))
    complete(pieces.size == n, "manifest range payload is missing")
    var summary = StageProgress.Empty
    var after = before
    val seen = pieces.zipWithIndex.map { (p, offset) =>
      val c = chunk(p)
      valid(c)
      complete(p.int("slot") == lo + offset && p.id == keys.piece(range.text("origin"), lo + offset) &&
        analyzed(p) == LexicalRule.analyze(c.segments), "mismatched manifest slot or lexical analysis")
      val vector = actualVector(p)
      verifyVector(vector, binding)
      val pieceDigest = HeldProgress.pieceDigest(RestorePiece(c, ordinal(p), vector.map(_.iterator.map(_.toDouble).toList)))
      summary = StageProgress.combine(summary, pieceDigest)
      after = StageProgress.combine(after, pieceDigest)
      seenRow(value, c.id, range.text("origin"), p.int("slot"))
    }
    val idKeys = seen.map(_.getString("_id").getValue)
    complete(idKeys.distinct.size == n && runs(idKeys).forall(batch => first(Query(queries.keyed(batch))).isEmpty), "duplicate manifest chunk id")
    complete(summary == progress(range.nested("summary")) && after == progress(range.nested("progress")), "manifest range digest differs")
    after -> seen
  }

  def sealStage(value: StageToken, expected: StageProgress, checked: Int)(observed: => Option[ManifestAuthority]): SealProgress = access {
    sealAttempt(value, expected, checked, observed, None)
  }
  override def sealRestore(token: RestoreToken, expected: StageProgress, checked: Int)(observed: => Option[ManifestAuthority], proof: HeldProof): SealProgress = access {
    sealAttempt(token.stage, expected, checked, observed, Some(proof))
  }
  private def sealAttempt(value: StageToken, expected: StageProgress, checked: Int, observed: => Option[ManifestAuthority], proof: Option[HeldProof]): SealProgress = {
    val s = stage(value)
    guarded(value, s, observed, proof)
    val identity = s.nested("identity")
    invalid(checked >= 0, "negative manifest seal cursor")
    complete(expected == progress(s.nested("progress")) && expected.next == identity.int("count"), "manifest coverage or digest differs")
    val verified = Fields.nested(s, "verified")
    val cursor = verified.fold(0)(_.int("cursor"))
    val sealedVersion = verified.exists(_.flag("sealed"))
    if (verified.exists(_.int("previous") == checked) || (sealedVersion && checked == cursor)) SealProgress(cursor, sealedVersion)
    else {
      conflict(checked == cursor, "manifest seal cursor changed")
      val meta = completeDescription(descriptionToken(s.nested("attempt").nested("description")))
      valid(header(meta.nested("header")))
      val before = verified.fold(StageProgress.Empty)(v => progress(v.nested("progress")))
      var pairs = verified.fold(0)(_.int("pairs"))
      val (after, seen) = if (before.next < expected.next) verifyPart(value, vectors(identity).getOrElse(ManifestMode.WordsOnly), before)
      else {
        if (pairs < meta.int("count")) {
          val page = get(keys.page(meta.text("root"), pairs)).getOrElse(throw RetrievalError("incomplete-generation", "manifest pair page is missing"))
          val found = attrs(page, "pairs")
          complete(found.nonEmpty && found.size <= PageRows && pairs.toLong + found.size <= meta.int("count") &&
            ProjectionAttribute.canonical(found) == found && pairDigest(found) == page.text("digest") &&
            Fields.documents(page, "pairs").zip(found).forall((row, p) => row.long("b") == ValueCount.bytes(p.value, 1L)),
            "manifest pair page differs from its summary")
          pairs += found.size
        }
        before -> Vector.empty[BsonDocument]
      }
      val done = after.next == expected.next && pairs == meta.int("count")
      if (done) complete(after == expected && after.digest == identity.text("digest"), "sealed manifest digest differs from declared content")
      if (checked == Int.MaxValue) capacity()
      val next = checked + 1
      val seal = Doc("cursor" -> Doc.int(next), "previous" -> Doc.int(checked), "sealed" -> Doc.flag(done), "progress" -> progress(after), "pairs" -> Doc.int(pairs))
      val released = if (done) pinnedParent(s, value) else None
      val updated = changed(s, "verified" -> seal)
      if (released.nonEmpty) updated.remove("parentHeld")
      execute(Vector(guard(value.source, value.incarnation), put(updated), insertPages(seen)) ++ released.toVector.flatMap(releaseParent(_, ordinaryOrigin)))
      SealProgress(next, done)
    }
  }

  private def completeDescription(value: DescriptionToken): Stored = {
    val root = description(value)
    complete(root.int("next") == root.int("count"), "manifest description root is not complete")
    root
  }
  private def validatedDescriptionToken(spec: DescriptionSpec): DescriptionToken = {
    val value = DescriptionToken(index.namespace, spec.source, spec.incarnation, spec.request)
    token(value); live(spec.source, spec.incarnation)
    spec.target match {
      case DescriptionTarget.Refresh(expected) => valid(expected)
      case DescriptionTarget.Install(version, expected, owners) => opaque(version); expected.foreach(valid); owners.foreach(SourceAdmission.checkKey)
    }
    invalid(spec.header.attributes.isEmpty && spec.pairCount >= 0, "invalid manifest description header")
    valid(spec.header)
    value
  }
  private def expected(value: DescriptionTarget): Option[ManifestHead] = value match {
    case DescriptionTarget.Refresh(head) => Some(head)
    case DescriptionTarget.Install(_, head, _) => head
  }
  private def descriptionDoc(value: DescriptionToken, spec: DescriptionSpec, owners: Set[String], root: String): BsonDocument =
    row(keys.description(value), "target" -> target(spec.target), "header" -> header(spec.header), "count" -> Doc.int(spec.pairCount),
      "root" -> Doc.text(root), "policy" -> Doc.text(policyOf(owners)), "next" -> Doc.int(0), "last" -> BsonNull.VALUE,
      "assigned" -> BsonNull.VALUE, "retired" -> Doc.flag(false))
  def beginDescription(spec: DescriptionSpec): DescriptionToken = access {
    val value = validatedDescriptionToken(spec)
    get(keys.description(value)) match {
      case Some(old) =>
        stillLive(!old.flag("retired"), "manifest description is retired")
        conflict(old.nested("target").document == target(spec.target) && old.nested("header").document == header(spec.header) && old.int("count") == spec.pairCount,
          "manifest description request was reused")
      case None =>
        val current = installed(spec.source)
        conflict(current.map(rootHead) == expected(spec.target), "manifest metadata preparation expectation changed")
        val owners = spec.target match {
          case DescriptionTarget.Install(_, _, owners) => owners
          case DescriptionTarget.Refresh(_) => current.get.nested("identity").texts("owners").toSet
        }
        execute(Vector(guard(spec.source, spec.incarnation), put(descriptionDoc(value, spec, owners, uuid()))))
    }
    value
  }
  private def pairDigest(pairs: Vector[ProjectionAttribute]): String = {
    val json = io.circe.Json.arr(pairs.map(p => io.circe.Json.arr(io.circe.Json.fromString(p.key.value), io.circe.Json.fromString(p.value.value)) )*)
    RetrievalChecks.hash(json.noSpaces)
  }
  private def pairPage(root: String, first: Int, pairs: Vector[ProjectionAttribute]): BsonDocument = {
    if (pairs.iterator.map(p => p.key.value.length.toLong + p.value.value.length).sum > PageBytes) capacity()
    row(keys.page(root, first), "root" -> Doc.text(root), "first" -> Doc.int(first), "pairs" -> measuredAttrs(pairs), "digest" -> Doc.text(pairDigest(pairs)))
  }
  def appendDescription(value: DescriptionToken, first: Int, pairs: Vector[ProjectionAttribute]): Int = access {
    val root = description(value)
    invalid(first >= 0 && pairs.nonEmpty && first.toLong + pairs.size <= root.int("count"), "invalid description page bounds")
    if (pairs.size > PageRows) capacity()
    val canonical = ProjectionAttribute.canonical(pairs)
    val address = keys.page(root.text("root"), first)
    val next = first + canonical.size
    get(address) match {
      case Some(old) => conflict(attrs(old, "pairs") == canonical, "manifest description page changed")
      case None =>
        conflict(first == root.int("next"), "manifest description page is not the next dense append")
        root.intOption("last").foreach { last =>
          val previous = get(keys.page(root.text("root"), last)).getOrElse(bad("last"))
          invalid(ProjectionAttribute.ordering.lt(attrs(previous, "pairs").last, canonical.head), "metadata pages must have distinct ordered pairs")
        }
        execute(Vector(guard(value.source, value.incarnation), put(changed(root, "next" -> Doc.int(next), "last" -> Doc.int(first))),
          insertPages(Vector(pairPage(root.text("root"), first, canonical)))))
    }
    next
  }

  private def work(key: String, kind: String, origin: WorkOrigin, fields: (String, BsonValue)*): Write =
    put(row(key, (Vector("kind" -> Doc.text(kind), WorkOrigin.Time -> Doc.long(origin.at.toEpochMilli), WorkOrigin.Purge -> Doc.flag(origin.purge)) ++ fields)*))
  private def retireDescription(key: String, origin: => WorkOrigin): Vector[Write] = get(key).filterNot(_.flag("retired")).toVector.flatMap { old =>
    Vector(put(row(key, "root" -> Doc.text(old.text("root")), "retired" -> Doc.flag(true))),
      work(keys.descriptionWork(old.text("root")), "description", origin, "key" -> Doc.text(key)))
  }
  private def stageWork(s: Stored, origin: WorkOrigin): Write = work(keys.stageWork(s.nested("token").text("id")), "stage", origin, "key" -> Doc.text(s.id))
  private def retireStage(s: Stored, origin: => WorkOrigin, retireMetadata: Boolean): Vector[Write] = if (s.flag("retired")) Vector.empty else {
    Vector(put(changed(s, "retired" -> Doc.flag(true)))) ++ Option.when(pins(s) == 0)(stageWork(s, origin)) ++
      (if (retireMetadata) retireDescription(keys.description(descriptionToken(s.nested("attempt").nested("description"))), origin) else Vector.empty)
  }
  private def updatedHead(current: Stored, root: Stored, next: ManifestHead): BsonDocument = changed(current,
    "head" -> head(next), "meta" -> Doc.text(root.id), "header" -> root.nested("header").document)

  def applyDescription(value: DescriptionToken): ManifestHead = access {
    val root = description(value)
    val target = root.nested("target")
    invalid(!target.document.containsKey("version"), "installation metadata is consumed by installStage")
    val current = installed(value.source).getOrElse(throw RetrievalError("conflict", "manifest metadata head is absent"))
    val before = rootHead(current)
    if (current.text("meta") == root.id) before
    else {
      conflict(before == head(target.nested("expected")), "manifest metadata refresh expectation changed")
      completeDescription(value)
      stillLive(policyOf(current.nested("identity").texts("owners").toSet) == root.text("policy"), "manifest metadata owner policy changed")
      val next = before.copy(metadataRevision = root.text("root"))
      execute(Vector(guard(value.source, value.incarnation), put(updatedHead(current, root, next))) ++ retireDescription(current.text("meta"), ordinaryOrigin), switching = true)
      next
    }
  }
  def installStage(value: StageToken)(observed: => Option[ManifestAuthority]): ManifestPin = access {
    installAttempt(value, observed, None)
  }
  override def restore(token: RestoreToken)(observed: => Option[ManifestAuthority], proof: HeldProof): ManifestPin = access {
    installAttempt(token.stage, observed, Some(proof))
  }
  private def installAttempt(value: StageToken, observed: => Option[ManifestAuthority], proof: Option[HeldProof]): ManifestPin = {
    val original = stage(value)
    val identity = original.nested("identity")
    val binding = mode(identity, "mode")
    entrance(identity, proof.nonEmpty)
    executable(rule(identity.nested("rule")), binding, proof.nonEmpty)
    val previous = installed(value.source)
    if (previous.exists(rootId(_) == value.id)) rootHead(previous.get).pin
    else {
      guarded(value, original, observed, proof)
      val attempt = original.nested("attempt")
      conflict(previous.map(rootHead) == Fields.nested(attempt, "expected").map(head), "expected manifest head or metadata changed")
      complete(Fields.nested(original, "verified").exists(_.flag("sealed")), "manifest stage is not sealed")
      val root = completeDescription(descriptionToken(attempt.nested("description")))
      val description = header(root.nested("header"))
      stillLive(description.eligible && description.expiresAt.forall(_.value > EpochSeconds.fromInstant(unit.now).value), "manifest installation is not eligible or has expired")
      if (proof.isEmpty && binding != ManifestMode.WordsOnly) stillLive(policy(identity.texts("owners").toSet)._2, "manifest indexing consent is not current")
      val pin = ManifestPin(value.version, value.id)
      val key = keys.version(value)
      val registered = get(key).getOrElse(bad("identity"))
      if (registered.flag("installed") || stageToken(registered.nested("latest")) != value) bad("latest")
      val connected = row(keys.head(value.source), "source" -> Doc.text(value.source), "encoded" -> Doc.text(Keys.base64(value.source)), "incarnation" -> life(value.incarnation),
        "head" -> head(ManifestHead(pin, root.text("root"))), "root" -> Doc.text(value.id), "identity" -> identity.document,
        "meta" -> Doc.text(root.id), "header" -> root.nested("header").document)
      val retired = previous.toVector.flatMap { current =>
        val old = StageToken(index.namespace, value.source, value.incarnation, rootHead(current).pin.version, rootId(current))
        lazy val origin = ordinaryOrigin
        retireStage(stage(old), origin, retireMetadata = false) ++ retireDescription(current.text("meta"), origin)
      }
      execute(Vector(guard(value.source, value.incarnation), put(connected), put(changed(registered, "installed" -> Doc.flag(true)))) ++ retired, switching = true)
      pin
    }
  }
  def abandonDescription(value: DescriptionToken): Unit = access {
    token(value)
    if (fence(value.source) == value.incarnation) {
      val key = keys.description(value)
      conflict(!installed(value.source).exists(_.text("meta") == key) && !get(key).exists(d => !d.flag("retired") && d.textOption("assigned").nonEmpty),
        "cannot abandon current or attached metadata root")
      val retirement = retireDescription(key, ordinaryOrigin)
      if (retirement.nonEmpty) execute(guard(value.source, value.incarnation) +: retirement)
    }
  }
  def abandonStage(value: StageToken): Unit = access {
    token(value)
    if (fence(value.source) == value.incarnation) get(keys.stage(value)).foreach { s =>
      if (stageToken(s.nested("token")) == value) {
        conflict(!isCurrent(s, value) && pins(s) == 0, "cannot abandon the current or pinned manifest stage")
        val retirement = retireStage(s, ordinaryOrigin, retireMetadata = true)
        if (retirement.nonEmpty) execute(guard(value.source, value.incarnation) +: retirement)
      }
    }
  }
  def purgeManifest(id: String, expected: Incarnation): Unit = access {
    SourceAdmission.checkKey(id)
    invalid(expected.live && expected.epoch >= 0L && expected.epoch < Long.MaxValue, "purge requires a live incarnation")
    val detached = Incarnation(expected.epoch + 1L, false)
    val current = fence(id)
    stillLive(current == expected || current == detached, "manifest purge incarnation changed")
    if (current == expected) execute(Vector(guard(id, expected, detached),
      work(keys.detachWork(id, expected), "detach", WorkOrigin(unit.now, purge = true), "source" -> Doc.text(id), "incarnation" -> life(expected))) ++
      installed(id).map(h => erase(h.id)), switching = true)
  }

  def collectManifest(cursor: Long): ManifestCollection = access {
    invalid(cursor >= 0L, "invalid manifest collection cursor")
    val checkpoint = get(keys.checkpoint)
    val current = checkpoint.fold(0L)(_.long("next"))
    if (cursor != current && cursor == current - 1L) ManifestCollection(current, true, checkpoint.get.int("parts"))
    else {
      conflict(cursor == current, "manifest collection cursor changed")
      first(StagedKeys.scan(keys.workPrefix)) match {
        case None => ManifestCollection(cursor, false, 0)
        case Some(task) =>
          val (effects, parts) = collect(task, WorkOrigin.of(task))
          val next = Math.addExact(current, 1L)
          execute(effects :+ put(row(keys.checkpoint, "next" -> Doc.long(next), "parts" -> Doc.int(parts))))
          ManifestCollection(next, true, parts)
      }
    }
  }
  /** Adjacent checked keys need not come from one part. Stop at a BSON byte bound as well as a row
    * bound, and close the cursor without fetching the rest of the version's identifiers. */
  private def checkedKeys(root: String): Vector[String] = scala.util.boundary {
    val keysFound = Vector.newBuilder[String]
    var bytes = 0L
    val query = StagedKeys.scan(keys.seen(root)).projected(Doc("_id" -> Doc.int(1))).limited(PageRows)
    rows.foreach(query) { raw =>
      val entry = Encoded.bytes(raw).toLong
      if (entry > PageBytes) bad("checked key size")
      if (bytes + entry > PageBytes) scala.util.boundary.break(keysFound.result())
      bytes += entry
      keysFound += Stored(Staged, raw).id
    }
    keysFound.result()
  }
  private def collect(task: Stored, origin: WorkOrigin): (Vector[Write], Int) = (task.text("kind"): @unchecked) match {
    case "detach" =>
      val id = task.text("source")
      val inc = life(task.nested("incarnation"))
      val prefix = keys.stages(id, inc)
      val seek = if (task.document.containsKey("afterStage")) StagedKeys.seek(prefix, task.text("afterStage")) else StagedKeys.scan(prefix)
      val effects = first(seek).map { s =>
        // A pinned stage has no queued reclamation yet. Discover its children instead of waiting here.
        retireStage(s, origin, retireMetadata = true) ++ Option.when(pins(s) > 0)(put(changed(task, "afterStage" -> Doc.text(s.id))))
      }
        .orElse(first(StagedKeys.scan(keys.descriptions(id, inc))).map(d => if (d.flag("retired")) Vector(erase(d.id)) else retireDescription(d.id, origin)))
        .orElse(first(StagedKeys.scan(keys.identities(id, inc))).map(v => Vector(erase(v.id))))
        .getOrElse(Vector(erase(task.id)))
      if (effects.isEmpty) bad("detach work")
      effects -> 0
    case "description" =>
      val root = get(task.text("key")).filter(_.flag("retired")).getOrElse(bad("description work"))
      first(StagedKeys.scan(keys.pages(root.text("root"))).projected(Doc("_id" -> Doc.int(1)))) match {
        case Some(page) => Vector(erase(page.id)) -> 0
        // The small tombstone prevents late exact begin replay while this incarnation remains live.
        case None => Vector(erase(task.id)) -> 0
      }
    case "stage" =>
      val s = get(task.text("key")).filter(_.flag("retired")).getOrElse(bad("stage work"))
      if (pins(s) != 0) bad("pinned stage work")
      val token = stageToken(s.nested("token"))
      first(StagedKeys.scan(keys.ranges(token.id))) match {
        case Some(range) =>
          val origin = range.text("origin")
          val part = get(keys.part(origin)).getOrElse(bad("part"))
          val refs = part.int("references")
          if (refs <= 0) bad("references")
          val gone = if (refs > 1) Vector(put(changed(part, "references" -> Doc.int(refs - 1))))
          else {
            val count = part.int("count")
            if (count < 1 || count > PageRows) bad("origin size")
            val exact = queries.keyed(Vector.tabulate(count)(keys.piece(origin, _)))
            Vector(Write(count, count, 0L, () => { unit.in(Staged).deleteAll(exact); () }), erase(part.id))
          }
          (Vector(erase(range.id)) ++ gone) -> (if (refs == 1) 1 else 0)
        case None =>
          val seen = checkedKeys(token.id)
          if (seen.nonEmpty) {
            runs(seen).map(batch => Write(batch.size, batch.size, 0L, () =>
              if (unit.in(Staged).deleteAll(queries.keyed(batch)) != batch.size.toLong) bad("seal identities"))) -> 0
          } else (Vector(erase(s.id), erase(task.id)) ++ pinnedParent(s, token).toVector.flatMap(releaseParent(_, origin))) -> 0
      }
    case _ => bad("collection work")
  }

  private def replaceInline(id: String, current: Stored, value: ManifestDescription, pairs: Vector[ProjectionAttribute]): Unit = {
    // Inline metadata uses the same representation as a prepared refresh, with a private request.
    val incarnation = life(current.nested("incarnation"))
    val revision = uuid()
    val token = DescriptionToken(index.namespace, id, incarnation, revision)
    val previous = rootHead(current)
    val doc = descriptionDoc(token, DescriptionSpec(id, incarnation, DescriptionTarget.Refresh(previous), revision,
      value.copy(attributes = Vector.empty), pairs.size), current.nested("identity").texts("owners").toSet, revision)
    doc.put("next", Doc.int(pairs.size))
    val pages = Vector.newBuilder[BsonDocument]
    var page = Vector.empty[ProjectionAttribute]
    var bytes = 0L
    var submitted = 0L
    var first = 0
    // A one-element wrapper overestimates one ordinary array entry, including its position's digits.
    val framing = Encoded.bytes(pairPage(revision, 0, Vector.empty)).toLong
    def flush(): Unit = if (page.nonEmpty) {
      val doc = pairPage(revision, first, page)
      submitted += sized(doc, PageBytes)
      if (submitted > index.limits.unitBytes - UnitCounts.bytes(unit)) capacity()
      pages += doc
      first += page.size; page = Vector.empty; bytes = 0L
    }
    pairs.foreach { pair =>
      if (pair.value.value.length.toLong + pair.key.value.length > PageBytes) capacity()
      val size = Encoded.bytes(Doc("onePair" -> measuredAttrs(Vector(pair)))).toLong
      if (page.size == PageRows || bytes + size + framing > PageBytes) flush()
      page :+= pair; bytes += size
    }
    flush()
    val root = Stored(Staged, doc)
    execute(Vector(guard(id, incarnation), put(doc), insertPages(pages.result()), put(updatedHead(current, root, previous.copy(metadataRevision = revision)))) ++
      retireDescription(current.text("meta"), ordinaryOrigin))
  }
  def describeManifest(id: String, expected: ManifestHead, value: ManifestDescription): Unit = access {
    SourceAdmission.checkKey(id); valid(expected)
    val pairs = valid(value)
    installed(id).foreach { current =>
      conflict(rootHead(current) == expected, "expected manifest head or metadata changed")
      if (header(current.nested("header")) != value.copy(attributes = Vector.empty) || !metadataMatches(current, pairs)) replaceInline(id, current, value, pairs)
    }
  }
  def describe(id: String, expectedVersion: String, attributes: Vector[ProjectionAttribute], audience: Set[String], eligible: Boolean,
    archived: Boolean, expiresAt: Option[EpochSeconds]): Unit = access {
    SourceAdmission.checkKey(id); opaque(expectedVersion)
    val value = ManifestDescription(attributes, audience, eligible, archived, expiresAt)
    val pairs = valid(value)
    installed(id).foreach { current =>
      conflict(rootHead(current).pin.version == expectedVersion, "manifest head version changed")
      if (header(current.nested("header")) != value.copy(attributes = Vector.empty) || !metadataMatches(current, pairs)) replaceInline(id, current, value, pairs)
    }
  }

  def setAdmissionEnabled(account: String, enabled: Boolean): Unit = run(AdmissionWrites.enabled(index, unit, account, enabled))
  def setAdmissionMembership(account: String, group: String, member: Boolean): Unit = run(AdmissionWrites.membership(index, unit, account, group, member))
  def put(value: SourceProjection): Unit = direct()
  def putAll(values: Seq[SourceProjection]): Unit = direct()
  def remove(id: String): Unit = direct()
  def purge(id: String): Unit = direct()
  def purgeAll(ids: Seq[String]): Unit = direct()
  def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = direct()
  def claim(leaseSeconds: Int, now: Instant): Option[WorkClaim] = run { due(leaseSeconds, now); None }
  def fail(claim: WorkClaim, now: Instant): Option[Instant] = access { SourceAdmission.checkKey(claim.sourceId); opaque(claim.version); None }
  def renew(claim: WorkClaim, leaseSeconds: Int): Unit = requireCurrent(claim)
  def accept(claim: WorkClaim, firstOrdinal: Int, vectors: List[List[Double]]): Unit = requireCurrent(claim)
  def publish(claim: WorkClaim): String = { requireCurrent(claim); bad("claim") }
  override def admissionAccounts(after: Option[String], limit: Int): AdmissionPage[String] = run(super.admissionAccounts(after, limit))
  override def admissionMemberships(after: Option[AdmissionEdge], limit: Int): AdmissionPage[AdmissionEdge] =
    run(super.admissionMemberships(after, limit))
  override def requireCurrent(claim: WorkClaim): Unit = run(super.requireCurrent(claim))
  override def accepted(claim: WorkClaim, firstOrdinal: Int, count: Int): Option[List[List[Double]]] = run(super.accepted(claim, firstOrdinal, count))
  override def incarnation(id: String): Incarnation = run(super.incarnation(id))
  override def manifestHead(id: String): Option[ManifestHead] = run(super.manifestHead(id))
  override def stageStatus(value: StageToken): StageStatus = run(super.stageStatus(value))
  override def collectionCheckpoint: Long = run(super.collectionCheckpoint)
  override def collectionBacklog: CollectionBacklog = run(super.collectionBacklog)
  override def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = run(super.search(query, vector))
  override def rank(request: RankRequest, vector: Option[List[Double]]): Ranked = run(super.rank(request, vector))
  override def members[A](request: MembersRequest, initial: A)(append: (A, MemberRef) => A): A = run(super.members(request, initial)(append))
  override def values(query: ValuesQuery): List[ValueCount] = run(super.values(query))
  override def facets(query: FacetsQuery): List[FacetValueCount] = run(super.facets(query))
  override def visible(query: RetrievalQuery, id: String): Boolean = run(super.visible(query, id))
  override def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = run(super.visible(query, hit))
  override def outstanding(sources: Seq[SourceProjection]): Outstanding = run(super.outstanding(sources))
  override def manifestRecords(after: Option[String], limit: Int): List[ManifestRecord] = run(super.manifestRecords(after, limit))
  override def manifestPieces(id: String, pin: ManifestPin, first: Int, count: Int): Vector[ManifestPiece] = run(super.manifestPieces(id, pin, first, count))
  override def publishedVectors(id: String,pin: ManifestPin,first: Int,count: Int,deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
    run(super.publishedVectors(id,pin,first,count,deadline)(proof))

}

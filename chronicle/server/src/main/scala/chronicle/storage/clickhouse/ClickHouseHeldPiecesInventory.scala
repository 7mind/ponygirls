package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.{Chunk, Metadata}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, Row as NativeRow}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** Whole, small native inventory. Every new unit reconstructs the commitment, including the prefix already
  * consumed by the neutral engine. Neither a later reverse pass nor an unchanged generation UUID vouches for it.
  *
  * Incomplete evidence is named as the neutral contract names it: an acknowledged stage short of its rows in the
  * body table is a missing `Posting` (the lexical posting is the body row), in the vector table a missing
  * `Vector` (absent, moved to another stage or owned by another namespace). `Coverage` remains for what is
  * neither: a stage holding MORE rows than acknowledged (an extra tail), and a gap, overlap or malformed
  * interval or batch directory. */
private[clickhouse] object ClickHouseHeldPiecesInventory {
  import ChronicleKinds.{Gen, LVer, Rev, Src, Pub, PubTag, LSeg, LTag, Batch, User, Target, Profile, Space, PinRetirement}
  import ClickHouseHeldPiecesRows.*
  import HeldPiecesProof.*
  import HeldPiecesWork.{Invalid, Subject, fixed, piece, requireFact}

  final case class Inventory(subject: Subject, pieces: Vector[RestorePiece], tags: Vector[String])
  private val lane = GenerationRows.Kind.Piece
  private def empty(s: Subject): Inventory = Inventory(s, Vector.empty, Vector.empty)

  private enum Use { case Prepare, Verify }

  def apply(view: ReadView, index: RetrievalReads, session: UUID, storage: StorageUnits, deployed: IndexProfile): Inventory =
    inventory(view, index, session, storage, deployed, Use.Prepare)

  /** A returned deployment can still inspect an installed publication of its own space. */
  def forVerify(view: ReadView, index: RetrievalReads, session: UUID, storage: StorageUnits, deployed: IndexProfile): Inventory =
    inventory(view, index, session, storage, deployed, Use.Verify)

  private def inventory(raw: ReadView, index: RetrievalReads, session: UUID, storage: StorageUnits,
      deployed: IndexProfile, use: Use): Inventory = {
    // The publication plan, vector form and pieces recheck the same control rows. This build runs
    // synchronously on one snapshot, with no writes or callbacks into the owner of the writer overlay.
    // Keep only the first key per kind below, never the lineage. Each authority probe and receipt
    // image builds its own view. Staged reads, selects and their floor checks always go to the engine.
    val view = new ReadView {
      export raw.{get as _, *}
      private val first = scala.collection.mutable.Map.empty[String, (String, Option[NativeRow])]
      def get(kind: String, key: String): Option[NativeRow] = kind match {
        case Src.name | Gen.name | PinRetirement.name | LVer.name | Profile.name | Space.name | Pub.name =>
          val (saved, row) = first.getOrElseUpdate(kind, key -> raw.get(kind, key))
          if (saved == key) row else raw.get(kind, key)
        case _ => raw.get(kind, key)
      }
    }
    val source = view.get(Src.name, Src.key(session)).map(SrcRow.value).filterNot(_.tombstone)
    source.flatMap(_.published) match {
      case None => empty(Subject.Absent)
      case Some(pointer) => try held(view, index, session, storage, deployed, source.get, pointer, use)
        catch { case invalid: Invalid => empty(Subject.Bad(pointer.generation, invalid.reason)) }
    }
  }

  private def profile(view: ReadView, id: String): IndexProfile = evidence(Reason.Profile) {
    requireFact(Keys.fits(id), Reason.Profile)
    val registered = ProfileRow.checked(need(view.get(Profile.name, Profile.key(id)), Reason.Profile))
    val space = SpaceRow.checked(need(view.get(Space.name, Space.key(registered.space)), Reason.Profile))
    requireFact(registered.profile == id && registered.space == space.id, Reason.Profile)
    HeldPiecesWork.profile(id, space.id, space.json, registered.policy, registered.descriptor)
  }
  /** An ancestor that is retired is a broken lineage. The generation the pointer names is only found here; whether it is
    * retired is told after its pointer matched (`held`), as the unreadable form of an otherwise exact target. */
  private def generation(view: ReadView, source: UUID, id: UUID, pointed: Boolean = false): StoredGeneration = evidence(Reason.Lineage) {
    val g = GenRow.value(need(view.get(Gen.name, Gen.key(source, id)), Reason.Lineage))
    requireFact(g.source == source && g.id == id && g.published && g.current && (pointed || !CohortRetirement.retired(view, g)), Reason.Lineage)
    g
  }
  private def version(view: ReadView, g: StoredGeneration): Int = evidence(Reason.Lineage) {
    val v = need(g.version.filter(_ >= 0), Reason.Lineage)
    val row = need(view.get(LVer.name, LVer.key(g.lineage, v)), Reason.Lineage)
    requireFact(LVerRow.value(row) == StoredVersion(g.lineage, v, g.id, g.publishingRun, g.publishingJob), Reason.Lineage)
    requireFact(if (v == 0) g.id == g.lineage && g.parent.isEmpty else g.id != g.lineage && g.parent.nonEmpty, Reason.Lineage)
    v
  }
  private def publishedRevision(view: ReadView, source: UUID, number: Int): StoredRevision = evidence(Reason.Revision) {
    requireFact(number > 0, Reason.Revision)
    val r = RevRow.value(need(view.get(Rev.name, Rev.key(source, number)), Reason.Revision))
    requireFact(r.source == source && r.revision == number, Reason.Revision)
    r
  }

  private def held(view: ReadView, index: RetrievalReads, session: UUID, storage: StorageUnits, deployed: IndexProfile,
      source: StoredSource, pointer: PublishedGeneration, use: Use): Inventory = {
    requireFact(source.id == session && Keys.fits(source.owner), Reason.Identity)
    val owner = source.owner
    val g = generation(view, session, pointer.generation, pointed = true)
    requireFact(g.revision > 0 && g.revision <= source.head, Reason.Revision)
    requireFact(evidence(Reason.Lineage)(g.pointer) == pointer, Reason.Lineage)
    requireFact(!CohortRetirement.retired(view, g), Reason.Form)
    val original = profile(view, g.profile)
    // Compare spaces, not profile names: annotation changes in one space are not earlier-space publications.
    if (use == Use.Prepare && original.embedding.id == deployed.embedding.id) return empty(Subject.SameSpace)
    requireFact(profile(view, deployed.profile) == deployed, Reason.Profile)
    // A flat native plan has neither versioned tag counts nor independently ranked legacy runs. It cannot certify a tie.
    requireFact(!g.flat, Reason.Attributes)
    val v = version(view, g)
    val parent = g.parent.map { id =>
      val p = generation(view, session, id)
      requireFact(version(view, p) == v - 1 && p.lineage == g.lineage && p.profile == g.profile &&
        p.revision <= g.revision && p.pieces >= 0, Reason.Lineage)
      p
    }
    requireFact(g.pieces >= 0, Reason.Count)
    if (g.pieces > Pieces) overBudget()
    val birth = publishedRevision(view, session, 1)
    val rev = if (g.revision == 1) birth else publishedRevision(view, session, g.revision)
    val request = evidence(Reason.Revision)(rev.request)
    val metadata = request.metadata
    requireFact(RevRow.described(request) == rev.described, Reason.Revision)
    val account = Reads.all(view, Vector(User.name -> User.key(owner), Target.name -> Target.key(owner), OwnerAccess.preference(owner))).rows
    val enabled = evidence(Reason.Identity) {
      val user = UserRow.value(need(account(0), Reason.Identity))
      requireFact(user.id == owner, Reason.Identity)
      user.enabled
    }
    val target = account(1).map { r => evidence(Reason.Profile) {
      val (who, t) = TargetRow.checked(r)
      requireFact(who == owner, Reason.Identity)
      t
    }}
    requireFact(!enabled || target.nonEmpty, Reason.Profile)
    val targetProfile = target.map(t => if (t.profile == original.profile) original else if (t.profile == deployed.profile) deployed else profile(view, t.profile))
    val pref = OwnerAccess.indexing(account(2), storage.indexingPolicy)
    val fence = Fence(enabled, target, ChronicleIndexing.Eligibility(pref.allowed, pref.epoch), deployed.profile,
      index.incarnation(session.toString), index.manifestHead(session.toString))
    val key = Source(session, birth.binding, owner, g.id, g.revision, rev.binding, Some(SessionProjection.LineagePin(g.lineage, v)))
    val b = Binding(key, original, g.pieceForm, LexicalRule.id, g.pieces, fence)
    val fixedPairs = attributes(fixed(key, metadata))
    val (runs, physical) = directoryProof(view, b, g, v, parent)
    val pub = publication(view, key, g, v, rev, metadata)
    requireFact(pub.runs == runs, Reason.Posting)

    val native = new ClickHousePublicationPieces(view, storage.indexingPolicy, storage.knownProfiles)
    val plan = evidence(Reason.Lineage)(native.plan(PublicationPieces.Target.Published(session, g.id)))
    requireFact(plan.count == b.count && plan.publication.lineage == key.lineage && evidence(Reason.Form)(native.vectorForm(plan)) == ManifestVectorForm.Float32 && b.form == g.pieceForm, Reason.Form)
    val held = Generations.Held.version(owner, g, lane)
    evidence(Reason.Coverage)(ClickHousePublicationPiecesRows.pastEnd(view, new ClickHousePublicationPiecesRows.Work, held, b.count))
    val selected = evidence(Reason.Coverage)(native.pieces(plan, 0, b.count.max(1), PublicationPieces.Selection.Whole))
    requireFact(selected.iterator.map(_.slot).sameElements(0 until b.count), Reason.Coverage)
    requireFact(selected.map(_.id).distinct.size == b.count, Reason.Identity)
    val pieces = compareLegs(view, b, runs, selected)
    // A marked generation's pieces are single-precision cells that must be exactly widened halves: no word is rounded.
    requireFact(b.form != ManifestVectorForm.Float16 || selected.forall(_.vector match {
      case PublicationPieces.VectorBits.Piece(bits) => bits.forall(isExactHalf)
      case _ => false
    }), Reason.Vector)
    val tags = generatedTags(view, b, selected.map(_.value.chunk), metadata)
    val digest = pieces.foldLeft(StageProgress.Empty)(HeldProgress.append).digest
    val layout = commitment(Iterator(physical, digest, Wire.hash(Wire.encode(Metadata.codecJson, metadata).noSpaces),
      targetProfile.fold("")(_.profile), commitment(tags), GenRow.row(g).body,
      commitment(selected.iterator.map(p => Wire.encode(Chunk.codecJson, p.value.chunk).noSpaces))) ++ parent.iterator.map(GenRow.row(_).body))
    Inventory(Subject.Ready(b, fixedPairs, layout), pieces, tags)
  }

  private def publication(view: ReadView, key: Source, g: StoredGeneration, v: Int, rev: StoredRevision, metadata: Metadata): PublishedScope = evidence(Reason.Posting) {
    val canonical = PubRow.key(key.owner, key.session)
    requireScope(view, Pub, key.session, canonical)
    val row = need(view.get(Pub.name, canonical), Reason.Posting)
    val pub = PubRow.value(row)
    val expected = PublishedScope(key.owner, key.session, g.id, g.revision, g.lineage, v, g.profile, g.current,
      false, rev.described, metadata.startedAt.flatMap(SearchPolicy.microsecond), metadata.project, metadata.gitBranch, pub.runs)
    requireFact(PubRow.row(expected) == row && pub.runs.forall(runStages), Reason.Posting)
    pub
  }

  private def directoryProof(view: ReadView, binding: Binding, g: StoredGeneration, v: Int, parent: Option[StoredGeneration]): (Vector[PieceRun], String) = evidence(Reason.Lineage) {
    val effective = "n1<={version:Int64} AND n2>{version:Int64}"
    val prev = "n1<={previous:Int64} AND n2>{previous:Int64}"
    val segments = directory(view, LSeg, LSeg.prefix(g.lineage, lane.sql),
      if (parent.isDefined) s"($effective) OR ($prev)" else effective,
      List("version" -> Parameter.Whole(v.toLong)) ++ parent.toList.map(_ => "previous" -> Parameter.Whole(v.toLong - 1)))(LSegRow.value)
    def active(v: Int): Vector[Segment] = segments.filter(s => s.since <= v && v < s.until).sortBy(_.lo._2)
    val current = active(v)
    val previous = parent.toVector.flatMap(_ => active(v - 1))
    var next = 0L
    current.zipWithIndex.foreach { (s, i) =>
      requireFact(s.lineage == g.lineage && s.kind == lane && s.lo == ((0, next)) && next <= g.pieces &&
        (if (i == current.size - 1) s.hi == Points.Open else s.hi._1 == 0 && s.hi._2 > next && s.hi._2 <= g.pieces), Reason.Coverage)
      if (s.origin != g.id) {
        val end = s.hi._2.min(g.pieces.toLong)
        requireFact(parent.exists(_.pieces >= end), Reason.Lineage)
        var inherited = next
        previous.iterator.filter(p => p.hi._2 > next && p.lo._2 < end).foreach { p =>
          requireFact(p.origin == s.origin && p.lo._1 == 0 && (p.hi == Points.Open || p.hi._1 == 0) &&
            p.lo._2.max(next) == inherited, Reason.Lineage)
          inherited = p.hi._2.min(end)
        }
        requireFact(inherited == end, Reason.Lineage)
      }
      next = s.hi._2
    }
    requireFact(current.nonEmpty, Reason.Coverage)
    val origins = current.groupBy(_.origin)
    val generations = origins.toVector.sortBy(_._1.toString).map { (id, ss) =>
      val o = if (id == g.id) g else parent.filter(_.id == id).getOrElse(generation(view, g.source, id))
      val n = if (id == g.id) v else version(view, o)
      requireFact(o.lineage == g.lineage && o.profile == g.profile && n <= v && ss.forall(_.since >= n) &&
        (id == g.id || n < v), Reason.Lineage)
      o
    }
    val raw = directory(view, Batch, Batch.prefix(g.lineage, lane.sql), "1", Nil)(identity)
    val batches = raw.map { row =>
      val b = BatchRow.value(row)
      requireFact(BatchRow.row(b) == row && b.lineage == g.lineage && b.kind == lane && b.lo._1 == 0 && b.hi._1 == 0 &&
        b.lo._2 >= 0 && b.hi._2 > b.lo._2 && b.rows > 0 && b.step >= 0, Reason.Coverage)
      b
    }
    val claimed = batches.flatMap(b => origins.getOrElse(b.origin, Vector.empty).flatMap { s =>
      val lo = b.lo._2.max(s.lo._2); val hi = b.hi._2.min(s.hi._2)
      Option.when(lo < hi)(b -> PieceRun(b.stage, b.second, lo, hi))
    }).sortBy(_._2.lo)
    val parts = claimed.map(_._1).distinct
    requireFact(parts.map(_.stage).distinct.size == parts.size && parts.map(_.second).distinct.size == parts.size, Reason.Posting)
    next = 0L
    val runs = claimed.map { (b, r) =>
      requireFact(runStages(r) && next == r.lo && r.hi <= g.pieces && b.rows >= r.hi - r.lo, Reason.Coverage)
      next = r.hi
      r
    }
    requireFact(next == g.pieces, Reason.Coverage)
    // The full stage counts authenticate the acknowledgement (including copies below a recorded batch's lower bound).
    val bodyCounts = stagedCounts(view, binding.source.owner, g.source, binding.profile.embedding.dimensions, parts, vectors = false)
    val vectorCounts = stagedCounts(view, binding.source.owner, g.source, binding.profile.embedding.dimensions, parts, vectors = true)
    // Same two keyed counts, no further read: a stage short of its acknowledged rows names its table's evidence.
    def against(counts: Map[String, Long], stage: StoredBatch => String): Vector[Int] =
      parts.map(b => java.lang.Long.compare(counts.getOrElse(stage(b), 0L), b.rows))
    val body = against(bodyCounts, _.stage)
    val vector = against(vectorCounts, _.second)
    requireFact(!(body ++ vector).exists(_ > 0), Reason.Coverage)
    requireFact(!body.exists(_ < 0), Reason.Posting)
    requireFact(!vector.exists(_ < 0), Reason.Vector)
    val proof = commitment(segments.sortBy(LSegRow.key).map(s => commitment(Iterator(LSegRow.key(s), s.origin.toString, s.until.toString) ++ Points.column(s.lo, s.hi))) ++
      parts.sortBy(BatchRow.row(_).key).map { b =>
        val row = BatchRow.row(b)
        commitment(Iterator(row.key, row.body, b.stage, b.second) ++ row.columns.a1)
      } ++ generations.map(g => commitment(Iterator(g.id.toString, GenRow.row(g).body))))
    runs -> proof
  }

  private def compareLegs(view: ReadView, b: Binding, runs: Vector[PieceRun], selected: Vector[PublicationPieces.Piece]): Vector[RestorePiece] = {
    val lexical = admitted(view, b.source.session, b.profile.embedding.dimensions, vectors = false)
    val vectors = admitted(view, b.source.session, b.profile.embedding.dimensions, vectors = true)
    // Check BOTH native joins as bags, not sets. Shared search can see another namespace at the same slot.
    requireFact(lexical.iterator.map(_.slot).sameElements(0 until b.count) && vectors.iterator.map(_.slot).sameElements(0 until b.count), Reason.Posting)
    val slots = runs.iterator.flatMap(r => Iterator.fill((r.hi - r.lo).toInt)(r))
    selected.iterator.zip(lexical.iterator.zip(vectors)).zip(slots).map { case ((p, (l, v)), r) =>
      val chunk = p.value.chunk
      val encoded = Wire.encode(Chunk.codecJson, chunk)
      requireFact(l.owner == b.source.owner && v.owner == l.owner && l.stage == r.stage && v.stage == r.vectors &&
        p.value.pin.location.storageOrdinal == p.slot && p.value.pin.rankingOrdinal.contains(l.slot) &&
        l.digest == Wire.hash(encoded.noSpaces) && l.words == Wire.hash(Generations.words(chunk)) &&
        l.cost == ReadBudget.bytes(io.circe.Json.obj("value" -> encoded)), Reason.Posting)
      p.vector match {
        case PublicationPieces.VectorBits.Piece(bits) =>
          requireFact(v.cost == b.profile.embedding.dimensions && v.digest == Wire.hash(bits.map(Integer.toUnsignedString).mkString(",")), Reason.Vector)
        case _ => throw new Invalid(Reason.Vector)
      }
      piece(b, chunk, p.id, Some(l.slot), p.vector)
    }.toVector
  }

  private def isExactHalf(word: Int): Boolean = {
    val x = java.lang.Float.intBitsToFloat(word)
    java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x))) == word
  }

  private def attributes[A](read: => A): A = evidence(Reason.Attributes) {
    try read catch { case _: RetrievalError => throw new Invalid(Reason.Attributes) }
  }
  private def generatedTags(view: ReadView, b: Binding, chunks: Vector[Chunk], metadata: Metadata): Vector[String] = attributes {
    val source = b.source
    val lineage = source.lineage.get.id
    val tags = directory(view, LTag, LTag.prefix(lineage), "1", Nil) { row =>
      val tag = row.columns.s1; val n = row.columns.n1
      requireFact(n > 0 && n <= b.count && UTF_8.newEncoder().canEncode(tag) && TagCounts.row(LTag, lineage, tag, n) == row, Reason.Attributes)
      tag -> n
    }
    val counted = TagCounts.counted(chunks.map(_.tags))
    requireFact(tags.size == counted.size && tags.toMap == counted, Reason.Attributes)
    val pub = PubTagRow.of(source.owner, source.session, counted.keys, metadata.tags)
    val expected = PubTagRow.row(pub)
    requireScope(view, PubTag, source.session, expected.key)
    requireFact(view.get(PubTag.name, expected.key).contains(expected), Reason.Attributes)
    pub.generated.foreach(SessionProjection.Keys.publishedTag.pair)
    pub.generated
  }
}

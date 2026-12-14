package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.HeldFillWalk.Result as Walk
import chronicle.HeldRestorePreparation.Outcome
import chronicle.PiecesPreparationJournal as J
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.auth.clickhouse.IndexingPreferenceLayout
import ponygirls.clickhouse.Row
import ponygirls.retrieval.{DescriptionSpec, DescriptionTarget, DescriptionToken, HeldAccess, HeldOrdinal, HeldProgress, HeldProof, HeldPublication, Incarnation,
  ManifestAuthority, ManifestDescription, ManifestMode, ManifestPin, ManifestVectorForm, ReadDeadline, RestorePart, RestorePiece, RestoreSpec, RetrievalLayout,
  RetrievalUnit, StageProgress, StageSpec}
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, PreferenceRows}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.util.Try

/** What a marked and what an unmarked generation are to the stored row and to the proofs of the pieces index, and the
  * state that a marked generation is built in here.
  *
  * A marked generation is built the way an import leaves one, by the product's own writers and never by an import:
  * the native publication (its pieces hold exact half values in single-precision cells), the shared adapter's restore
  * writer in the half form with those widened values, the journal's adoption of the attempt it names (the generation's
  * own profile and pointer), and the frozen function that sets the mark. Every plant is read back independently of the
  * readers under test: the stored row, the journal's row, the head, the stage's exported words. */
private[clickhouse] trait GenerationFormPlant extends ClauseSearchFixtures { self: munit.FunSuite =>
  import ClickHousePiecesFillFixtures.{Owner, World, choice}
  import ClickHouseRestoredRoutesFixture.*

  /** Exact halves, one component a negative zero. */
  protected val halves: Int => List[Double] = i => if (i % 2 == 0) List(1.0, -0.0, 0.5) else List(0.75, 0.25, -0.0625)
  /** Values that are no halves: single-precision words. */
  protected val singles: Int => List[Double] = i => if (i % 2 == 0) List(0.1, 0.2, 0.3) else List(0.3, 0.1, 0.2)
  protected val direction: List[Double] = List(1.0, 0.0, 0.5)

  protected final case class Planted(id: UUID, generation: UUID, view: ContentView, claim: Claim, pieces: Int)
  protected final case class Words(chunk: Chunk, bits: Vector[Int])

  protected def bitsOf(values: Iterable[Double]): Vector[Int] = values.iterator.map(v => java.lang.Float.floatToRawIntBits(v.toFloat)).toVector
  protected def exactHalf(word: Int): Boolean = {
    val x = java.lang.Float.intBitsToFloat(word)
    java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x))) == word
  }

  protected def fresh(f: ClickHouseFixture): World = {
    val w = ClickHouseHeldInstallFixture.world(f)
    w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
    w
  }

  protected def rowsBy(w: World, taken: Claim, each: Int, vector: Int => List[Double]): ProblemRows = {
    val base = new SyntheticRows(taken, 1, each, w.config.embedding.dimensions)
    new ProblemRows {
      def parent: Option[PublicationParent] = base.parent
      def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = base.passages(from)(write)
      def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
        base.pieces(from, stored)((step, parts) => write(step, parts.map(p => p.copy(embedded = ProblemRows.Embedded.Accepted(vector(p.ordinal))))))
    }
  }

  /** A native publication of `each` pieces with the vectors `vector`, as the product publishes one: no index. */
  protected def publishNative(w: World, title: String, each: Int, vector: Int => List[Double]): Planted = {
    require(w.config.embedding.dimensions == 3, "the plant's vectors have three components")
    val c = w.claim(w.request(1, None, 0, title))
    require(w.storage.publishProblems(c, rowsBy(w, c, each, vector)))
    planted(w, c, each)
  }
  protected def planted(w: World, c: Claim, pieces: Int): Planted =
    Planted(c.sessionId, w.key(c.sessionId).candidate, w.storage.session(Owner, c.sessionId).view, c, pieces)

  /** The stored words of a generation, read by the product's pieces reader on a snapshot of its own. */
  protected def words(storage: ClickHouseStorage, p: Planted): Vector[Words] = storage.reading { view =>
    val native = new ClickHousePublicationPieces(view, storage.indexingPolicy, storage.knownProfiles)
    val plan = native.plan(PublicationPieces.Target.Published(p.id, p.generation))
    native.pieces(plan, 0, p.pieces.max(1), PublicationPieces.Selection.Whole).map { piece =>
      piece.vector match {
        case PublicationPieces.VectorBits.Piece(bits) => Words(piece.value.chunk, bits)
        case other => throw new AssertionError(s"no single-precision words: $other")
      }
    }
  }

  protected def rawGeneration(storage: ClickHouseStorage, p: Planted): Row =
    storage.reading(view => view.get(ChronicleKinds.Gen.name, GenRow.key(p.id, p.generation))).getOrElse(throw new AssertionError(s"no generation ${p.generation}"))

  /** The mark, set by the frozen function and read back from the stored row. */
  protected def mark(w: World, p: Planted): Unit = {
    val before = rawGeneration(w.storage, p)
    val unmarked = GenRow.value(before)
    assertEquals(unmarked.pieceForm, ManifestVectorForm.Float32)
    w.storage.writing(_.put(GenRow.row(unmarked.withPieceForm(ManifestVectorForm.Float16))))
    val after = rawGeneration(w.storage, p)
    assertEquals(GenRow.value(after), unmarked.copy(pieceForm = ManifestVectorForm.Float16))
    assertEquals(GenRow.row(GenRow.value(after).withPieceForm(ManifestVectorForm.Float32)), before)
  }

  protected def pieceIndex(w: World): ClickHouseRetrieval = {
    val preferences = Some(PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Chronicle),
      IndexingPreferenceLayout.key, IndexingPreferenceLayout.Enabled, IndexingPreferenceLayout.Epoch, w.storage.indexingPolicy.defaultEnabled))
    new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(SearchUnits.profile(w.catalog.preferred)), SearchPolicy.candidatesPerLeg, preferences, RetrievalLayout.Manifest)
  }

  protected def attemptOf(w: World, p: Planted): Option[J.Attempt] =
    w.storage.reading(view => ClickHousePiecesJournal.read(view).latest(J.Key(p.id, p.generation)))

  /** The stage's exported words as the shared adapter holds them. */
  protected def exported(w: World, p: Planted, attempt: J.Attempt): Vector[Vector[Int]] = {
    val pin = attempt.receipt match {
      case Some(J.Receipt.Installed(pin)) => pin
      case other => throw new AssertionError(s"no installed receipt: $other")
    }
    val indexed = attempt.binding.indexed.getOrElse(throw new AssertionError("no indexed binding"))
    w.independent.readSnapshot { (_, _, index, _) =>
      val proof = new HeldProof {
        def verify(access: HeldAccess): Boolean = access match {
          case HeldAccess.Export(h) => h.pin == pin && h.incarnation == indexed.incarnation && h.contentDigest == indexed.digest
          case _ => false
        }
      }
      index.publishedVectors(p.id.toString, pin, 0, p.pieces.max(1), ReadDeadline.StoreDefault)(proof).pieces.map(piece => bitsOf(piece.components)).toVector
    }
  }

  /** The installation that an import leaves of a half-form publication: the adapter's restore writer in that form with the
    * stored words widened, and the journal's adoption of the attempt that it names. */
  protected def importOrdinary(w: World, p: Planted, publishedFill: Boolean = true): J.Attempt = {
    val storage = w.storage
    val g = storage.reading(view => view.get(ChronicleKinds.Gen.name, GenRow.key(p.id, p.generation))).map(GenRow.value).get
    assertEquals(g.pieceForm, ManifestVectorForm.Float16)
    val sid = p.id.toString
    val profile = SearchUnits.profile(w.catalog.preferred)
    val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile, ManifestVectorForm.Float16)
    val stored = words(storage, p)
    val pieces = stored.map(x => RestorePiece(SessionProjection.pieceChunk(x.chunk), HeldOrdinal.Dense,
      Some(x.bits.map(java.lang.Float.intBitsToFloat(_).toDouble).toList)))
    val progress = pieces.foldLeft(StageProgress.Empty)(HeldProgress.append)
    val version = s"${g.id}.${progress.digest}"
    val origin = if (publishedFill) J.Origin.PublishedFill else J.Origin.Claimed(p.claim.jobId, p.claim.runId, p.claim.fence, g.id.toString)
    val pointer = if (publishedFill) Some(g.id) else g.parent
    val key = J.Key(g.source, g.id)
    val bare = J.Binding(origin, Owner, p.claim.targetEpoch, p.claim.indexingEpoch, g.profile, g.revision, p.claim.revisionBinding.id, pointer, g.pieces, None)
    val attemptRequest = J.pending(key, 1, bare).request
    val index = pieceIndex(w)
    val owners = Set(Owner)
    val checkpoint = Wire.hash("f2-imported-ordinary")
    def spec(current: Incarnation): RestoreSpec = RestoreSpec(
      StageSpec(sid, current, version, None, ManifestAuthority(checkpoint, None), LexicalRule.id, mode, g.pieces,
        DescriptionToken(SessionProjection.piecesNamespace, sid, current, attemptRequest), owners, Some(Owner), None, progress.digest, None),
      HeldPublication(SessionProjection.piecesNamespace, sid, current, ManifestPin(version, version), owners, Some(Owner), LexicalRule.id, mode, g.pieces, progress.digest),
      checkpoint)
    def proof(s: RestoreSpec): HeldProof = new HeldProof { def verify(access: HeldAccess): Boolean = access == HeldAccess.Import(s) }
    val (current, token) = storage.writing { raw =>
      ClickHouseRetrieval.joint(raw) { j =>
        val r = j.view(index)
        val live = r.createIncarnation(sid, r.incarnation(sid))(true)
        val s = spec(live)
        val _ = r.beginDescription(DescriptionSpec(sid, live, DescriptionTarget.Install(version, None, owners), attemptRequest,
          ManifestDescription(Vector.empty, Set.empty, true, false, None), 0))
        val t = r.beginRestore(s)(Some(s.target.authority), proof(s))
        assertEquals(r.restorePart(t, RestorePart.Chunks(0, pieces))(Some(s.target.authority), proof(s)), progress)
        assertEquals(r.sealRestore(t, progress, 0)(Some(s.target.authority), proof(s)).sealedVersion, true)
        live -> t
      }
    }
    val s = spec(current)
    val indexed = J.Indexed(current, None, ManifestVectorForm.Float16, progress.digest, 0, ClickHouseTransferSearchPiecesRows.pairDigest(Vector.empty), None)
    val attempt = storage.writing { raw =>
      ClickHouseRetrieval.joint(raw) { j =>
        val r = j.view(index)
        val pin = r.restore(token)(Some(s.target.authority), proof(s))
        val settled = J.pending(key, 1, bare.copy(indexed = Some(indexed))).copy(state = J.State.Sealed, stage = Some(token.stage),
          description = Some(s.target.description), pairs = 0, appended = progress, checked = g.pieces, receipt = Some(J.Receipt.Installed(pin)))
        ClickHousePiecesJournal.adopt(raw, index, settled)
        settled
      }
    }
    // Read back, not trusted: the journal's row, the head, the life and the stage, through the port.
    assertEquals(attemptOf(w, p), Some(attempt))
    w.independent.readSnapshot { (_, _, index, _) =>
      val pin = attempt.receipt match { case Some(J.Receipt.Installed(pin)) => pin; case other => throw new AssertionError(s"no installed receipt: $other") }
      assertEquals(index.manifestHead(sid).map(_.pin), Some(pin))
      assertEquals(index.incarnation(sid), current)
      assertEquals(index.stageStatus(token.stage).installed, Some(pin))
    }
    assertEquals(exported(w, p, attempt), stored.map(_.bits))
    assertEquals(attempt.binding.indexed.map(_.form), Some(ManifestVectorForm.Float16))
    attempt
  }

  /** A marked publication as an import leaves it, its stored words checked on the way. */
  protected def imported(w: World, title: String, publishedFill: Boolean = true): (Planted, Vector[Words]) = {
    val p = publishNative(w, title, 2, halves)
    val before = words(w.storage, p)
    assertEquals(before.map(_.bits), (0 until p.pieces).toVector.map(i => bitsOf(halves(i))))
    assert(before.head.bits(1) == 0x80000000, "the negative zero is a stored word")
    mark(w, p)
    importOrdinary(w, p, publishedFill)
    (p, before)
  }

  /** A native publication filled in the ordinary way, with words that are no halves. */
  protected def native(w: World, title: String): (Planted, Vector[Words]) = {
    val p = publishNative(w, title, 2, singles)
    assertEquals(w.fill(w.key(p.id)), PiecesFill.Outcome.Installed)
    val stored = words(w.storage, p)
    assertEquals(stored.map(_.bits), (0 until p.pieces).toVector.map(i => bitsOf(singles(i))))
    assert(stored.exists(_.bits.exists(!exactHalf(_))), "the native publication holds a word that is no half")
    (p, stored)
  }

  // ---- the doors -------------------------------------------------------------------------------------------------

  protected def lexicalFor(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, filter, 10, 0)
  protected val lexical: SearchQuery = lexicalFor(marker)
  protected val markerQuery: ArchiveQuery = card(s"mode:lexical $marker")
  protected def outcome[A](read: => A): Either[String, A] = try Right(read) catch {
    case e: DomainError => Left(e.code)
    case e: StorageFailure => Left(StorageFailure.state(e).getOrElse("storage"))
  }

  /** The three doors answer exactly these sessions, each with the view of its generation. */
  protected def serves(d: Deployment, sessions: Seq[Planted], word: String = marker): Unit = {
    val found = sessions.map(p => p.id -> p.view).toSet
    val query = card(s"mode:lexical $word")
    assertEquals(coded(d.search.search(Owner, lexicalFor(word), None).hits.map(h => h.session.id -> h.session.view).toSet), Right(found))
    val matched = found.map((id, view) => id -> Option(view))
    assertEquals(coded(listed(d.archive, query, Owner).rows.map(r => r.head.id -> r.matchedView).toSet), Right(matched))
    assertEquals(coded(searched(d.archive, query, Owner).page.rows.map(r => r.head.id -> r.matchedView).toSet), Right(matched))
  }
  protected def refuses(d: Deployment): Unit = {
    assertEquals(coded(d.search.search(Owner, lexical, None).total), Left("projection"))
    assertEquals(coded(listed(d.archive, markerQuery, Owner).total), Left("projection"))
    assertEquals(coded(searched(d.archive, markerQuery, Owner).page.total), Left("projection"))
  }
  /** What the semantic door must answer of a session, from the stored words: the nearest piece and its cosine. */
  protected def nearest(stored: Vector[Words]): (UUID, Double) = {
    val norm = math.sqrt(direction.map(x => x * x).sum)
    stored.map { w =>
      val v = w.bits.map(java.lang.Float.intBitsToFloat(_).toDouble)
      w.chunk.id -> direction.zip(v).map((x, y) => x * y).sum / (norm * math.sqrt(v.map(x => x * x).sum))
    }.maxBy(_._2)
  }
  protected def semanticAgrees(d: Deployment, ps: Seq[(Planted, Vector[Words])]): Map[UUID, (UUID, Double)] = {
    val q = SearchQuery("observation", SearchMode.Semantic, filter, 10, 0)
    val found = d.search.search(Owner, q, Some(direction)).hits.map(h => h.session.id -> (h.chunks.head.id, h.score)).toMap
    ps.foreach { (p, stored) =>
      val (chunk, score) = nearest(stored)
      val (door, doorScore) = found.getOrElse(p.id, fail(s"the semantic door missed ${p.id}"))
      assertEquals(door, chunk)
      assertEqualsDouble(doorScore, score, 1e-5)
    }
    assertEquals(found.keySet, ps.map(_._1.id).toSet)
    val cards = searched(d.archive, card("mode:semantic observation"), Owner, Map("observation" -> direction))
    assertEquals(cards.evidence.flatMap(_.matches.map(_.view)).toSet, ps.map(_._1.view).toSet)
    found
  }

  protected def preference(w: World): Option[Row] = {
    val (kind, key) = OwnerAccess.preference(Owner)
    w.independent.readSnapshot((view, _, _, _) => view.get(kind, key))
  }
  protected def prepare(e: ClickHouseHeldInstallFixture.Earlier, id: UUID): Outcome = {
    val on = e.lane()
    var result = on.preparation.open(id)
    var left = 40
    while (result.isInstanceOf[Outcome.More] && left > 0) {
      result = on.preparation.advance(result.asInstanceOf[Outcome.More].cursor, 128)
      left -= 1
    }
    result
  }
}

final class ClickHouseGenerationVectorFormTest extends munit.FunSuite with GenerationFormPlant {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHouseHeldInstallFixture.Earlier
  import ClickHousePiecesFillFixtures.{Owner, choice}
  import ClickHouseRestoredRoutesFixture.*

  // ---- the codec -------------------------------------------------------------------------------------------------

  private def unmarked(): StoredGeneration = {
    val id = UUID.randomUUID()
    StoredGeneration(id, id, 1, "profile", "test", id, Some(0), UUID.randomUUID(), UUID.randomUUID(), None, 0, 0, None, retired = false, published = true,
      pieceForm = ManifestVectorForm.Float32)
  }
  private def storedRow(body: => Any)(using munit.Location): Unit = {
    val failure = try { body; fail("a row that this store does not write was read") } catch { case error: StorageFailure => error }
    assertEquals((StorageFailure.classOf(failure), StorageFailure.state(failure)), (Some(StorageFailureClass.Fault), Some("stored-row")))
  }
  private def members(row: Row): io.circe.JsonObject = io.circe.parser.parse(row.body).toOption.flatMap(_.asObject).get

  test("an unmarked generation's row has no member for the form; the mark adds that one member and nothing else, and Float32 takes it away again") {
    val gen = unmarked()
    val plain = GenRow.row(gen)
    assert(!members(plain).contains(GenRow.PieceForm))
    assertEquals(GenRow.value(plain), gen)
    val marked = GenRow.row(gen.withPieceForm(ManifestVectorForm.Float16))
    assertEquals(members(marked).contains(GenRow.PieceForm), true)
    assertEquals(members(marked).remove(GenRow.PieceForm), members(plain))
    assertEquals((marked.kind, marked.key, marked.columns), (plain.kind, plain.key, plain.columns))
    assertEquals(GenRow.value(marked), gen.copy(pieceForm = ManifestVectorForm.Float16))
    assertEquals(GenRow.row(GenRow.value(marked).withPieceForm(ManifestVectorForm.Float32)), plain)
    assertEquals(GenRow.row(gen.withPieceForm(ManifestVectorForm.Float32)), plain)
    assert(marked.body.length > plain.body.length)
  }

  test("a stored mark that is not exactly the half form is a stored row, never the native form: null, the native name written out, another case, another type") {
    val plain = GenRow.row(unmarked())
    val bad = Seq(Json.Null, Json.fromString("Float32"), Json.fromString("float16"), Json.fromString(""), Json.fromInt(16), Json.fromBoolean(true), Json.obj("form" -> Json.fromString("Float16")))
    bad.foreach { value =>
      val changed = plain.copy(body = Json.fromJsonObject(members(plain).add(GenRow.PieceForm, value)).noSpaces)
      storedRow(GenRow.value(changed))
    }
  }

  // ---- the doors -------------------------------------------------------------------------------------------------

  private final case class Mixed(w: ClickHousePiecesFillFixtures.World, x: Planted, xs: Vector[Words], v: Planted, vs: Vector[Words], y: Planted, ys: Vector[Words]) {
    def all: Seq[Planted] = Seq(x, v, y)
    def stored: Seq[Vector[Words]] = Seq(xs, vs, ys)
  }
  /** One space: two marked publications (a jobless fill's origin, a claimed origin) and an unmarked native one. */
  private def mixed(f: ClickHouseFixture): Mixed = {
    val w = fresh(f)
    val (x, xs) = imported(w, "marked fill")
    val (v, vs) = imported(w, "marked claimed", publishedFill = false)
    val (y, ys) = native(w, "native")
    Mixed(w, x, xs, v, vs, y, ys)
  }

  test("in one space a marked generation and an unmarked native one are both served by MCP, Table and Cards: stored bits, identities and the nearest piece of each; a denied reader gets empty answers") {
    timed("marked beside native") { ClickHouseFixture { f =>
      val m = mixed(f)
      val w = m.w
      assertEquals(m.all.map(p => GenRow.value(rawGeneration(w.storage, p)).pieceForm),
        Seq(ManifestVectorForm.Float16, ManifestVectorForm.Float16, ManifestVectorForm.Float32))
      assertEquals(m.all.map(p => attemptOf(w, p).flatMap(_.binding.indexed).map(_.form)),
        Seq(Some(ManifestVectorForm.Float16), Some(ManifestVectorForm.Float16), Some(ManifestVectorForm.Float32)))
      val d = new Deployment(w.storage, w.catalog.preferred)
      serves(d, m.all)
      semanticAgrees(d, m.all.zip(m.stored))
      assertEquals(m.all.map(p => words(w.storage, p)), m.stored)
      // Denied: another reader, and the owner whose indexing is off, get empty answers and no error.
      assertEquals(coded(d.search.search("b", lexical, None).total), Right(0))
      assertEquals(coded(listed(d.archive, markerQuery, "b").total), Right(0L))
      assertEquals(coded(searched(d.archive, markerQuery, "b").page.total), Right(0L))
      choice(w.storage, IndexingChoice.Disable)
      assertEquals(coded(d.search.search(Owner, lexical, None).total), Right(0))
      assertEquals(coded(listed(d.archive, markerQuery, Owner).total), Right(0L))
      assertEquals(coded(searched(d.archive, markerQuery, Owner).page.total), Right(0L))
      choice(w.storage, IndexingChoice.Enable)
      serves(d, m.all)
    }}
  }

  test("only the journal's form changed under a valid pin: every door answers projection, whichever form is wrong, and the unchanged form serves again") {
    timed("form of the attempt") { ClickHouseFixture { f =>
      val m = mixed(f)
      val w = m.w
      val d = new Deployment(w.storage, w.catalog.preferred)
      serves(d, m.all)
      for ((p, other) <- Seq(m.x -> ManifestVectorForm.Float32, m.v -> ManifestVectorForm.Float32, m.y -> ManifestVectorForm.Float16)) {
        val own = attemptOf(w, p).get
        val changed = own.copy(binding = own.binding.copy(indexed = own.binding.indexed.map(_.copy(form = other))))
        w.storage.writing(_.put(ClickHousePiecesJournalRows.row(changed)))
        assertEquals(attemptOf(w, p), Some(changed))
        refuses(d)
        assertEquals(m.all.map(q => words(w.storage, q)), m.stored, "the stored words did not change")
        w.storage.writing(_.put(ClickHousePiecesJournalRows.row(own)))
        assertEquals(attemptOf(w, p), Some(own))
        serves(d, m.all)
      }
    }}
  }

  test("a malformed mark is a stored row for both doors and for the held proof, and the restored mark serves again") {
    timed("malformed mark") { ClickHouseFixture { f =>
      val w = fresh(f)
      val (x, _) = imported(w, "marked")
      val good = rawGeneration(w.storage, x)
      val d = new Deployment(w.storage, w.catalog.preferred)
      val e = new Earlier(f, w)
      for (bad <- Seq(Json.fromString("Float32"), Json.fromString("float16"), Json.Null, Json.fromInt(16))) {
        w.storage.writing(_.put(good.copy(body = Json.fromJsonObject(members(good).add(GenRow.PieceForm, bad)).noSpaces)))
        val doors = (outcome(d.search.search(Owner, lexical, None).total), outcome(listed(d.archive, markerQuery, Owner).total),
          outcome(searched(d.archive, markerQuery, Owner).page.total))
        // The stored-row failure reaches a door as its projection refusal and the held proof as an unreadable lineage.
        assertEquals(doors, (Left("projection"), Left("projection"), Left("projection")))
        assertEquals(outcome(prepare(e, x.id)), Right(Outcome.Omitted(x.id, x.generation, HeldPiecesProof.Reason.Lineage)))
      }
      w.storage.writing(_.put(good))
      assertEquals(rawGeneration(w.storage, x), good)
      serves(d, Seq(x))
    }}
  }

  test("one archive word that is no exact half under the mark is refused by the held proof, typed, with no rounded repair and no consent granted") {
    timed("non-half word under the mark") { ClickHouseFixture { f =>
      val w = fresh(f)
      val y = publishNative(w, "non-half", 2, singles)
      val before = words(w.storage, y)
      assert(before.exists(_.bits.exists(!exactHalf(_))))
      mark(w, y)
      choice(w.storage, IndexingChoice.Disable)
      val consent = preference(w)
      val e = new Earlier(f, w)
      prepare(e, y.id) match {
        case Outcome.Omitted(session, generation, reason) => assertEquals((session, generation, reason), (y.id, y.generation, HeldPiecesProof.Reason.Vector))
        case other => fail(s"expected the proof to omit the publication, got $other")
      }
      assertEquals(words(w.storage, y), before)
      assertEquals(e.point(y.id).head, None)
      assertEquals(e.row(y.id), None)
      assertEquals(preference(w), consent)
    }}
  }
}

/** The earlier-space path of a marked generation: the walk's proof, restoration and return. */
final class EarlierSpaceClickHouseGenerationVectorFormTest extends munit.FunSuite with GenerationFormPlant {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHouseHeldInstallFixture.Earlier
  import ClickHousePiecesFillFixtures.{Owner, choice}
  import ClickHouseRestoredRoutesFixture.*

  private def lane(on: ClickHouseStorage, catalog: IndexProfileCatalog): ClickHouseHeldFillWalk =
    new ClickHouseHeldFillWalk(on, catalog, ClickHouseHeldReading.observe(on, catalog))

  test("the earlier-space path of a marked generation: consent off, an equal-width space, the walk installs the restoration; back in the first space with consent on it is served again with the same bits") {
    timed("earlier space, marked") { ClickHouseFixture { f =>
      val w = fresh(f)
      val (x, stored) = imported(w, "marked")
      choice(w.storage, IndexingChoice.Disable)
      w.units.write((_, pieces, _) => pieces.purgeManifest(x.id.toString, pieces.incarnation(x.id.toString)))
      val e = new Earlier(f, w)
      val catalog = ClickHouseHeldVerifyFixture.start(e)
      val consent = preference(w)
      assert(consent.nonEmpty)
      val seen = scala.collection.mutable.ArrayBuffer.empty[(UUID, Walk)]
      val walked = Try(HeldFillWalk.run(lane(e.storage, catalog), 128, 40, 0)((id, result) => { seen += id -> result; () }).unsafeRunSync())
      println(s"f2 walk of the marked generation: $walked, ${seen.toVector}")
      assertEquals((walked.toOption, seen.toVector), (Some(true), Vector(x.id -> Walk.Installed)))
      val row = e.row(x.id).get
      assertEquals(row.seal.binding.form, ManifestVectorForm.Float16)
      assertEquals(e.point(x.id), PiecesSwitch.IndexPoint(row.receipt.get.life, row.receipt.map(_.head)))
      // The installation turned nothing on: consent is still off, in the earlier space and in the space it left.
      assertEquals(preference(w), consent)
      val other = new Deployment(e.storage, e.deployed)
      assertEquals(coded(other.search.search(Owner, lexical, None).total), Right(0))
      val back = new Deployment(w.storage, w.catalog.preferred)
      assertEquals(coded(back.search.search(Owner, lexical, None).total), Right(0))
      assertEquals(coded(listed(back.archive, markerQuery, Owner).total), Right(0L))
      choice(w.storage, IndexingChoice.Enable)
      serves(back, Seq(x))
      serves(other, Seq(x))
      semanticAgrees(back, Seq(x -> stored))
      assertEquals(words(w.storage, x), stored)
      assertEquals(back.index(_.manifestHead(x.id.toString)), row.receipt.map(_.head))
    }}
  }
}

/** The paths that rewrite a generation row keep its mark, and a native continuation does not inherit it. */
final class RewriteClickHouseGenerationVectorFormTest extends munit.FunSuite with GenerationFormPlant {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHousePiecesFillFixtures.Owner
  import ClickHouseRestoredRoutesFixture.*

  private val half = ManifestVectorForm.Float16

  test("the switch that publishes a staged generation keeps its mark") {
    timed("switch keeps the mark") { ClickHouseFixture { f =>
      val w = fresh(f)
      val c = w.claim(w.request(1, None, 0, "marked in staging"))
      val seam = new UnitSeam {
        def unit[A](name: String, work: ponygirls.clickhouse.WriteView => A): ponygirls.clickhouse.WriteView => A = work
        def left(name: String): Unit = if (name == Units.PublishPassages || name == Units.PublishPieces) w.storage.writing { view =>
          view.get(ChronicleKinds.SGen.name, SGenRow.key(c.jobId, c.runId)).map(SGenRow.value).filter(_.described).foreach { staging =>
            view.get(ChronicleKinds.Gen.name, GenRow.key(staging.source, staging.generation)).map(GenRow.value).filter(g => !g.published && g.pieceForm != half)
              .foreach(g => view.put(GenRow.row(g.withPieceForm(half))))
          }
        }
      }
      require(w.another(seam).publishProblems(c, rowsBy(w, c, 2, halves)))
      val p = planted(w, c, 2)
      val stored = GenRow.value(rawGeneration(w.storage, p))
      assert(stored.published && stored.version.contains(0), "the switch published it")
      assertEquals(stored.pieceForm, half)
    }}
  }

  test("a retirement and a relabel rewrite a marked generation and keep its mark") {
    timed("retirement and relabel keep the mark") { ClickHouseFixture { fixture =>
      val engine = fixture.engine()
      engine.createTables(Nil).unsafeRunSync()
      def id(n: Long): UUID = new UUID(0L, n)
      val owner = "a"
      val source = id(1)
      val ticket = TicketWitness(id(30), id(31))
      val binding = PrepareBinding(ticket, OwnerOperationRows.digest("claim"), OwnerOperationRows.digest("staging"), OwnerOperationRows.digest("set"))
      val entry = RetirementTicket(source, binding)
      def generation(gid: UUID, by: Option[UUID], form: ManifestVectorForm): StoredGeneration =
        StoredGeneration(source, gid, 1, "profile", PassageFormat.ContextAwareProblems.toString, gid, Some(0), id(40), id(41), None, 3, 3, None, retired = false,
          published = true, publishedBy = by, pieceForm = form)
      val root = generation(ticket.root, Some(ticket.ticket), ManifestVectorForm.Float32)
      val old = generation(id(9), None, half)
      val head = StoredSource(source, owner, Wire.hash(source.toString), 1, id(50), Some(root.pointer), tombstone = false)
      engine.write { view =>
        Vector(PinRetirementRow.row(PinRetirementMarker(source, old.id, ticket)), RetirementGuardRow.row(RetirementGuard(source, binding)), RetirementTicketRow.row(entry),
          SrcRow.row(head), GenRow.row(root), GenRow.row(old)).foreach(view.put)
      }.unsafeRunSync()
      def stored(g: StoredGeneration): StoredGeneration =
        engine.read(view => GenRow.value(view.get(ChronicleKinds.Gen.name, GenRow.key(source, g.id)).get)).unsafeRunSync()
      assertEquals(stored(old), old)
      // The first step lets go of the guard, the second reclaims the superseded pin: the generation is rewritten retired.
      assert(engine.write(view => RetirementCleanup.step(view, entry, 16)).unsafeRunSync())
      assert(engine.write(view => RetirementCleanup.step(view, entry, 16)).unsafeRunSync())
      val retired = stored(old)
      assert(retired.retired && retired.retiredBy.contains(ticket.ticket), s"the pin was not retired: $retired")
      assertEquals(retired.pieceForm, half)
      assertEquals(stored(root), root)
      // An explicit relabel writes the generation it is given: the mark is what the given generation holds.
      engine.write(view => PublishedRows.relabel(view, owner, retired.copy(format = "ContextAwareProblemsLineage"))).unsafeRunSync()
      assertEquals(stored(old).pieceForm, half)
      assertEquals(stored(old).formatLabel, Some("ContextAwareProblemsLineage"))
    }}
  }

  test("a native version that continues a marked generation is not marked and is not carried from it; its parent keeps the mark") {
    timed("no inheritance, no cross-form carry") { ClickHouseFixture { f =>
      val w = fresh(f)
      val input = w.request(12, None, 0, "first title")
      val root = w.claim(input)
      val halfVector = halves(0)
      require(w.storage.publishProblems(root, new PiecesCarryFixture.Rows(root, None, 12, Vector(0, 10), Vector(0 until 12), halfVector, PiecesCarryFixture.Horizon, faithful = true)))
      val parent = planted(w, root, 12)
      val parentWords = words(w.storage, parent)
      assertEquals(parentWords.map(_.bits), Vector.fill(12)(bitsOf(halfVector)))
      mark(w, parent)
      importOrdinary(w, parent)
      val nonHalf = singles(0)
      val child = w.claim(w.request(14, Some(input.source), root.revision, "published title"))
      val rows = new PiecesCarryFixture.Rows(child, w.storage.publicationParent(child), 14, Vector(0, 12), Vector(10 until 14), nonHalf, PiecesCarryFixture.Horizon, faithful = true)
      val prep = new ClickHousePiecesPreparation(w.storage, w.units, w.catalog)
      assert(new ClickHousePiecesSwitch(w.storage, w.units).publish(child, rows)(prep.prepare(child, _, RetrievalUnit.MaxManifestPieces)))
      val next = planted(w, child, 14)
      assertNotEquals(next.generation, parent.generation)
      val childRow = rawGeneration(w.storage, next)
      assert(!members(childRow).contains(GenRow.PieceForm), "the child's stored row has no mark")
      assertEquals(GenRow.value(childRow).pieceForm, ManifestVectorForm.Float32)
      assertEquals(GenRow.value(rawGeneration(w.storage, parent)).pieceForm, half)
      val attempt = attemptOf(w, next).get
      assertEquals(attempt.binding.indexed.map(_.form), Some(ManifestVectorForm.Float32))
      assertEquals(attempt.binding.indexed.flatMap(_.carryParent), None)
      val childWords = words(w.storage, next)
      assert(childWords.last.bits.exists(!exactHalf(_)), "the child holds a word that is no half")
      assertEquals(exported(w, next, attempt), childWords.map(_.bits))
      assertEquals(childWords.take(10).map(_.bits), Vector.fill(10)(bitsOf(halfVector)))
      assertEquals(childWords.drop(10).map(_.bits), Vector.fill(4)(bitsOf(nonHalf)))
      serves(new Deployment(w.storage, w.catalog.preferred), Seq(next), word = "dense")
    }}
  }
  private def members(row: Row): io.circe.JsonObject = io.circe.parser.parse(row.body).toOption.flatMap(_.asObject).get
}

package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.PiecesPreparationJournal as J
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, MongoFailure, Stored}
import ponygirls.retrieval.{DescriptionSpec, DescriptionTarget, DescriptionToken, HeldAccess, HeldOrdinal, HeldProgress, HeldProof, HeldPublication, Incarnation,
  ManifestAuthority, ManifestDescription, ManifestMode, ManifestPin, ManifestVectorForm, RestorePart, RestorePiece, RestoreSpec, RestoreToken,
  RetrievalLayout, StageProgress, StageSpec}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.{MongoRetrieval, RetrievalLimits}
import PiecesPreparationContract.{claim as claimFor, Marker, Owner, request}

/** The generation's mark of the imported half form ([[GenerationDocs.withPieceForm]]): its codec; what both ordinary
  * doors and the earlier-space proofs do with it; the paths that rewrite a generation and keep it; and a
  * continuation that does not inherit it.
  *
  * A marked generation is built here the way an import leaves one, by the product's own writers and never by an
  * import: the native publication (its pieces hold exact half values in single-precision cells), the shared
  * adapter's restore writer in the half form with those widened values, the journal's adoption of the attempt with
  * the generation's own profile and pointer, and the mark. Each plant is read back independently of the readers
  * under test: the stored words, the journal's attempt, the head. */
final class MongoGenerationVectorFormTest extends munit.FunSuite with ClauseSearchFixtures {
  import MongoHeldServingFixture.*
  import HeldFillWalk.Result as Walk

  // ---- the codec -------------------------------------------------------------------------------------------------

  private def native(): StoredGeneration = {
    val id = UUID.randomUUID()
    StoredGeneration(id, UUID.randomUUID(), "profile", "ContextAwareProblems", id, UUID.randomUUID(), UUID.randomUUID(), 1, 0, 0, Some(0), None, retired = false, Some(Runs.root(id)))
  }
  private def storedRow(body: => Any)(using munit.Location): Unit = {
    val failure = try { body; fail("a document that this storage does not write was read") } catch {
      case error: MongoFailure => Failures.ofStore(error)
      case error: StorageFailure => error
    }
    assertEquals((StorageFailure.classOf(failure), StorageFailure.state(failure)), (Some(StorageFailureClass.Fault), Some("stored-row")))
  }

  test("an unmarked generation's document has no field of the form and is the document that was written before the mark; the mark is the one added field, and Float32 removes it again") {
    val gen = native()
    val plain = GenerationDocs.document(gen, Some("{}"))
    assert(!plain.containsKey(GenerationDocs.PieceForm))
    assertEquals(GenerationDocs.pieceForm(plain), ManifestVectorForm.Float32)
    val marked = GenerationDocs.withPieceForm(plain, ManifestVectorForm.Float16)
    assert(!plain.containsKey(GenerationDocs.PieceForm), "the document the mark was set on is unchanged")
    assertEquals(GenerationDocs.pieceForm(marked), ManifestVectorForm.Float16)
    assertEquals(marked.keySet.size, plain.keySet.size + 1)
    assertEquals(GenerationDocs.withPieceForm(marked, ManifestVectorForm.Float32).toJson, plain.toJson)
    assertEquals(GenerationDocs.document(gen.copy(pieceForm = ManifestVectorForm.Float16), Some("{}")).toJson, marked.toJson)
    assertEquals(GenerationDocs.generation(marked), gen.copy(pieceForm = ManifestVectorForm.Float16))
    assertEquals(GenerationDocs.generation(plain), gen)
  }

  test("a stored mark that is not exactly the half form is a stored row, never the native form: null, the native name written out, another case, another type") {
    val plain = GenerationDocs.document(native(), None)
    val bad: Seq[BsonValue] = Seq(BsonNull.VALUE, Doc.text("Float32"), Doc.text("float16"), Doc.text(""), Doc.int(16), Doc.flag(true), Doc("form" -> Doc.text("Float16")))
    bad.foreach { value =>
      val changed: BsonDocument = plain.clone()
      changed.put(GenerationDocs.PieceForm, value)
      storedRow(GenerationDocs.generation(changed))
      storedRow(GenerationDocs.pieceForm(changed))
    }
  }

  // ---- the plant -------------------------------------------------------------------------------------------------

  /** Exact halves, one component a negative zero. */
  private val halves: Int => List[Double] = i => if (i % 2 == 0) List(1.0, -0.0, 0.5) else List(0.75, 0.25, -0.0625)
  /** Values that are no halves: a native publication's single-precision words. */
  private val singles: Int => List[Double] = i => if (i % 2 == 0) List(0.1, 0.2, 0.3) else List(0.3, 0.1, 0.2)

  private def rowsBy(taken: Claim, vector: Int => List[Double]): ProblemRows = {
    val base = PiecesPreparationContract.rows(taken, 2, List(1.0, 0.0, 0.0))
    new ProblemRows {
      def parent: Option[PublicationParent] = base.parent
      def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = base.passages(from)(write)
      def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
        base.pieces(from, stored)((step, parts) => write(step, parts.map(p => p.copy(embedded = ProblemRows.Embedded.Accepted(vector(p.ordinal))))))
    }
  }

  private final case class Planted(id: UUID, generation: UUID, view: ContentView, taken: Claim, pieces: Int)
  private final case class Words(chunk: Chunk, legacy: Vector[Int], archive: Vector[Int])

  private def bitsOf(values: Iterable[Float]): Vector[Int] = values.iterator.map(java.lang.Float.floatToRawIntBits).toVector
  private def expected(vector: List[Double]): Vector[Int] = bitsOf(vector.map(_.toFloat))

  private def publishNative(f: MongoHeldServingFixture.Fixture, vector: Int => List[Double], withIndex: Boolean): Planted = {
    val s = f.earlier
    val id = s.archive.ingest(Owner, request(2, None, 0)).sessionId
    val taken = claimFor(s, a)
    assertEquals(taken.sessionId, id)
    assert(if (withIndex) s.archive.publishProblems(taken, rowsBy(taken, vector)) else s.withoutPreparation(s.archive.publishProblems(taken, rowsBy(taken, vector))))
    val view = s.archive.session(Owner, id).view
    val generation = view.generationId.get
    Planted(id, generation, view, taken, s.archive.reading(GenerationDocs.get(_, generation, None)).get.pieces)
  }

  /** The stored words of a generation, read as the documents hold them: the legacy vector row and the archive word. */
  private def words(storage: MongoStorage, p: Planted): Vector[Words] = storage.reading { unit =>
    (0 until p.pieces).toVector.map { slot =>
      val key = PieceDocs.key(p.generation, slot)
      val body = Stored(PieceDocs.collection.name, PieceDocs.collection.in(unit).get(key).get)
      val legacy = Stored(SearchDocs.vectors.name, SearchDocs.vectors.in(unit).get(key).get).vector(SearchDocs.Embedding)
      val archive = PieceDocs.projectionVector(body, Some(legacy)).get
      Words(PieceDocs.chunk(body), bitsOf(legacy), bitsOf(archive))
    }
  }

  private def rawGeneration(storage: MongoStorage, generation: UUID): BsonDocument =
    storage.reading(unit => GenerationDocs.collection.in(unit).get(generation.toString)).getOrElse(fail(s"no generation $generation"))

  /** The mark, set by the frozen function and read back from the stored document. */
  private def mark(storage: MongoStorage, generation: UUID): Unit = {
    val before = rawGeneration(storage, generation)
    val marked = GenerationDocs.withPieceForm(before, ManifestVectorForm.Float16)
    storage.writing(unit => GenerationDocs.collection.in(unit).put(marked))
    val after = rawGeneration(storage, generation)
    assertEquals(after, marked)
    assertEquals(GenerationDocs.pieceForm(after), ManifestVectorForm.Float16)
    assertEquals(GenerationDocs.withPieceForm(after, ManifestVectorForm.Float32), before)
  }

  private def attemptOf(storage: MongoStorage, p: Planted): Option[J.Attempt] =
    storage.reading(unit => MongoPiecesJournalDocs.collection.in(unit).get(MongoPiecesJournalDocs.id(J.Key(p.id, p.generation), 1))).map(MongoPiecesJournalDocs.attempt)

  /** The installation that an import leaves of a half-form publication, by the adapter's restore writer in that form
    * with the stored words widened, and the journal's adoption of the attempt that it names: the generation's own
    * profile and pointer, the owner's epochs of the claim. */
  private def importOrdinary(storage: MongoStorage, p: Planted, origin: J.Origin): J.Attempt = {
    val g = storage.reading(GenerationDocs.get(_, p.generation, None)).get
    val sid = g.source.toString
    val catalog = IndexProfileCatalog.current(a)
    val profile = SearchUnits.profile(catalog.preferred)
    val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile, ManifestVectorForm.Float16)
    val stored = words(storage, p)
    val pieces = stored.map(w => RestorePiece(SessionProjection.pieceChunk(w.chunk), HeldOrdinal.Dense,
      Some(w.legacy.map(java.lang.Float.intBitsToFloat(_).toDouble).toList)))
    val progress = pieces.foldLeft(StageProgress.Empty)(HeldProgress.append)
    val version = s"${g.id}.${progress.digest}"
    val revisionBinding = storage.reading(MongoPublicationPieces.binding(_, g.source, g.revision)).get
    val pointer = origin match { case J.Origin.PublishedFill => Some(g.id); case _ => g.parent }
    val key = J.Key(g.source, g.id)
    val bare = J.Binding(origin, Owner, p.taken.targetEpoch, p.taken.indexingEpoch, g.profile, g.revision, revisionBinding, pointer, g.pieces, None)
    val attemptRequest = J.pending(key, 1, bare).request
    val retrieval = new MongoRetrieval(SessionProjection.piecesNamespace, Some(profile), SearchPolicy.candidatesPerLeg,
      Some(MongoAccounts.preferenceDocuments(IndexingService.Chronicle, a.indexingPolicy)), RetrievalLimits.production, RetrievalLayout.Manifest)
    val owners = Set(Owner)
    val checkpoint = Wire.hash("f1m-imported-ordinary")
    def spec(current: Incarnation): RestoreSpec = RestoreSpec(
      StageSpec(sid, current, version, None, ManifestAuthority(checkpoint, None), LexicalRule.id, mode, g.pieces,
        DescriptionToken(SessionProjection.piecesNamespace, sid, current, attemptRequest), owners, Some(Owner), None, progress.digest, None),
      HeldPublication(SessionProjection.piecesNamespace, sid, current, ManifestPin(version, version), owners, Some(Owner), LexicalRule.id, mode, g.pieces, progress.digest),
      checkpoint)
    def proof(s: RestoreSpec): HeldProof = new HeldProof { def verify(access: HeldAccess): Boolean = access == HeldAccess.Import(s) }
    val (current, token) = storage.writing { unit =>
      MongoRetrieval.joint(unit, Vector(retrieval), Map(SessionProjection.piecesNamespace -> 1)) { handles =>
        val index = handles.head
        val live = index.createIncarnation(sid, Incarnation.Initial)(true)
        val s = spec(live)
        val _ = index.beginDescription(DescriptionSpec(sid, live, DescriptionTarget.Install(version, None, owners), attemptRequest,
          ManifestDescription(Vector.empty, Set.empty, true, false, None), 0))
        val t = index.beginRestore(s)(Some(s.target.authority), proof(s))
        assertEquals(index.restorePart(t, RestorePart.Chunks(0, pieces))(Some(s.target.authority), proof(s)), progress)
        assertEquals(index.sealRestore(t, progress, 0)(Some(s.target.authority), proof(s)).sealedVersion, true)
        live -> t
      }
    }
    val s = spec(current)
    val indexed = J.Indexed(current, None, ManifestVectorForm.Float16, progress.digest, 0, MongoTransferSearchPieces.pairDigest(Vector.empty), None)
    val attempt = storage.writing { unit =>
      MongoRetrieval.joint(unit, Vector(retrieval), Map(SessionProjection.piecesNamespace -> 1)) { handles =>
        val index = handles.head
        val pin = index.restore(token)(Some(s.target.authority), proof(s))
        val status = index.stageStatus(token.stage)
        val a1 = J.pending(key, 1, bare.copy(indexed = Some(indexed))).copy(state = J.State.Sealed, stage = Some(token.stage),
          description = Some(s.target.description), pairs = 0, appended = progress, checked = status.verification.fold(0)(_.checked), receipt = Some(J.Receipt.Installed(pin)))
        MongoPiecesJournal.adopt(unit, a1, index)
        a1
      }
    }
    // Read back, not trusted: the journal's row, the head and the stage, through the port.
    storage.searchUnits.get.readForVerify { (_, native, index, _) =>
      assertEquals(MongoPiecesJournal.read(native).latest(key), Some(attempt))
      attempt.receipt match {
        case Some(J.Receipt.Installed(pin)) =>
          assertEquals(index.manifestHead(sid).map(_.pin), Some(pin))
          assertEquals(index.incarnation(sid), current)
          assertEquals(index.stageStatus(token.stage).installed, Some(pin))
        case other => fail(s"no installed receipt: $other")
      }
    }
    assertEquals(attempt.binding.indexed.map(_.form), Some(ManifestVectorForm.Float16))
    attempt
  }

  /** A marked publication as an import leaves it. */
  private def imported(f: MongoHeldServingFixture.Fixture, origin: Boolean = true): (Planted, Vector[Words]) = {
    val p = publishNative(f, halves, withIndex = false)
    val before = words(f.earlier.archive, p)
    assertEquals(before.map(_.legacy), (0 until p.pieces).toVector.map(i => expected(halves(i))))
    assertEquals(before.map(_.archive), before.map(_.legacy))
    assert(before.head.legacy(1) == 0x80000000, "the negative zero is a stored word")
    mark(f.earlier.archive, p.generation)
    val g = f.earlier.archive.reading(GenerationDocs.get(_, p.generation, None)).get
    val how = if (origin) J.Origin.PublishedFill else J.Origin.Claimed(p.taken.jobId, p.taken.runId, p.taken.fence, g.id.toString)
    importOrdinary(f.earlier.archive, p, how)
    (p, before)
  }

  // ---- the doors -------------------------------------------------------------------------------------------------

  private def coded[A](read: => A): Either[String, A] = try Right(read) catch { case e: DomainError => Left(e.code) }
  private def query(text: String) = SearchQuery(text, SearchMode.Lexical, filter, 10, 0)
  private val markerQuery = card(s"mode:lexical $Marker")
  private def hit(d: Deployment): SearchResult = d.search.search(Owner, query(Marker), None)
  private def views(result: SearchResult): List[(UUID, ContentView)] = result.hits.map(h => h.session.id -> h.session.view)
  private def matched(result: ArchiveResult): List[(UUID, Option[ContentView])] = result.rows.map(r => r.head.id -> r.matchedView)
  private def semantic(d: Deployment): SearchResult =
    d.search.search(Owner, SearchQuery("observation", SearchMode.Semantic, filter, 10, 0), SessionScope.none, Some(direction), ReadBudget.unrestricted)

  /** Both ordinary doors answer exactly these sessions. */
  private def serves(d: Deployment, sessions: Seq[Planted]): Unit = {
    val found = sessions.map(p => p.id -> p.view).toSet
    assertEquals(coded(views(hit(d)).toSet), Right(found))
    assertEquals(coded(matched(listed(d.archive, markerQuery, Owner)).toSet), Right(found.map((id, v) => id -> Option(v))))
    assertEquals(coded(matched(searched(d.archive, markerQuery, Owner).page).toSet), Right(found.map((id, v) => id -> Option(v))))
  }
  private def refuses(d: Deployment): Unit = {
    assertEquals(coded(hit(d)), Left("projection"))
    assertEquals(coded(listed(d.archive, markerQuery, Owner)), Left("projection"))
  }
  /** What the semantic door must answer of a session, from the stored words: the nearest piece and its cosine. */
  private def nearest(stored: Vector[Words]): (UUID, Double) = {
    val q = direction
    val norm = math.sqrt(q.map(x => x * x).sum)
    stored.map { w =>
      val v = w.legacy.map(java.lang.Float.intBitsToFloat(_).toDouble)
      w.chunk.id -> q.zip(v).map((x, y) => x * y).sum / (norm * math.sqrt(v.map(x => x * x).sum))
    }.maxBy(_._2)
  }
  private def semanticAgrees(d: Deployment, ps: Seq[(Planted, Vector[Words])]): Map[UUID, (UUID, Double)] = {
    val found = semantic(d).hits.map(h => h.session.id -> (h.chunks.head.id, h.score)).toMap
    ps.foreach { (p, stored) =>
      val (chunk, score) = nearest(stored)
      val (door, doorScore) = found.getOrElse(p.id, fail(s"the semantic door missed ${p.id}"))
      assertEquals(door, chunk)
      assertEqualsDouble(doorScore, score, 1e-5)
    }
    assertEquals(found.keySet, ps.map(_._1.id).toSet)
    found
  }

  test("the Archive door serves the jobless fill of a marked generation, with the stored bits") { timed("archive door, marked fill") {
    use(a) { f =>
      val (x, stored) = imported(f)
      val d = f.start(a)
      assertEquals(coded(matched(listed(d.archive, markerQuery, Owner))), Right(List(x.id -> Some(x.view))))
      assertEquals(words(d.storage, x), stored)
    }
  }}

  test("in one space a marked generation and an unmarked native one are both served by both doors: stored bits, identities and the nearest piece of each") { timed("marked beside native") {
    use(a) { f =>
      val (x, xs) = imported(f)
      val (w, ws) = imported(f, origin = false)
      val y = publishNative(f, singles, withIndex = true)
      val ys = words(f.earlier.archive, y)
      assertEquals(ys.map(_.legacy), (0 until y.pieces).toVector.map(i => expected(singles(i))))
      assertEquals(ys.map(_.archive), ys.map(_.legacy))
      assert(ys.exists(_.legacy.exists(bit => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(java.lang.Float.intBitsToFloat(bit))) != java.lang.Float.intBitsToFloat(bit))),
        "the native publication holds a word that is no half")
      val d = f.start(a)
      assertEquals(Seq(x, w, y).map(p => d.storage.reading(GenerationDocs.get(_, p.generation, None)).get.pieceForm),
        Seq(ManifestVectorForm.Float16, ManifestVectorForm.Float16, ManifestVectorForm.Float32))
      assertEquals(Seq(x, w, y).map(p => attemptOf(d.storage, p).flatMap(_.binding.indexed).map(_.form)),
        Seq(Some(ManifestVectorForm.Float16), Some(ManifestVectorForm.Float16), Some(ManifestVectorForm.Float32)))
      serves(d, Seq(x, w, y))
      semanticAgrees(d, Seq((x, xs), (w, ws), (y, ys)))
      assertEquals(Seq(x, w, y).map(p => words(d.storage, p)), Seq(xs, ws, ys))
    }
  }}

  test("only the journal's form changed under a valid pin: both doors answer projection, whichever form is wrong, and the unchanged form serves again") { timed("form of the attempt") {
    use(a) { f =>
      val (x, xs) = imported(f)
      val (w, ws) = imported(f, origin = false)
      val y = publishNative(f, singles, withIndex = true)
      val ys = words(f.earlier.archive, y)
      val storage = f.earlier.archive
      val d = f.start(a)
      val all = Seq(x, w, y)
      serves(d, all)
      def formOf(p: Planted): ManifestVectorForm = attemptOf(storage, p).flatMap(_.binding.indexed).get.form
      for ((p, other) <- Seq(x -> ManifestVectorForm.Float32, w -> ManifestVectorForm.Float32, y -> ManifestVectorForm.Float16)) {
        val own = formOf(p)
        val key = MongoPiecesJournalDocs.id(J.Key(p.id, p.generation), 1)
        val old = MongoHeldServingFixture.update(storage, MongoPiecesJournalDocs.collection, key){ d => d.getDocument("binding").getDocument("indexed").put("form", Doc.text(other.toString)); () }
        assertEquals(formOf(p), other)
        val wrong = f.start(a)
        refuses(wrong)
        assertEquals(Seq(x, w, y).map(q => words(storage, q)), Seq(xs, ws, ys), "the stored words did not change")
        MongoHeldServingFixture.put(storage, MongoPiecesJournalDocs.collection, old)
        assertEquals(formOf(p), own)
        serves(f.start(a), all)
      }
    }
  }}

  test("a malformed mark is a stored row for both doors and for the held proof, and the restored mark serves again") { timed("malformed mark") {
    use(a) { f =>
      val (x, _) = imported(f)
      val storage = f.earlier.archive
      val good = rawGeneration(storage, x.generation)
      def damaged(bad: BsonValue): Unit = {
        val changed = good.clone()
        changed.put(GenerationDocs.PieceForm, bad)
        MongoHeldServingFixture.put(storage, GenerationDocs.collection, changed)
      }
      val bads = Seq[BsonValue](Doc.text("Float32"), Doc.text("float16"), BsonNull.VALUE, Doc.int(16))
      val doors = f.start(a)
      serves(doors, Seq(x))
      for (bad <- bads) { damaged(bad); refuses(doors) }
      MongoHeldServingFixture.put(storage, GenerationDocs.collection, good)
      serves(doors, Seq(x))
      val deployed = f.start(b)
      for (bad <- bads) { damaged(bad); storedRow(MongoHeldVerifyFixture.prepare(deployed.lane, x.id, 128)) }
      MongoHeldServingFixture.put(storage, GenerationDocs.collection, good)
    }
  }}

  test("one archive word that is no exact half under the mark is refused by the held proof, typed, with no rounded repair and no consent granted") { timed("non-half word under the mark") {
    use(a) { f =>
      val x = publishNative(f, singles, withIndex = false)
      val before = words(f.earlier.archive, x)
      mark(f.earlier.archive, x.generation)
      val d = f.start(a)
      d.indexing(false)
      val consent = d.storage.reading(unit => d.storage.ownerIndexing(unit, Owner, None))
      val deployed = f.start(b)
      MongoHeldVerifyFixture.prepare(deployed.lane, x.id, 128) match {
        case HeldRestorePreparation.Outcome.Omitted(session, generation, reason) =>
          assertEquals((session, generation, reason), (x.id, x.generation, HeldPiecesProof.Reason.Vector))
        case other => fail(s"expected the proof to omit the publication, got $other")
      }
      assertEquals(words(deployed.storage, x), before)
      assertEquals(deployed.index(_.manifestHead(x.id.toString)), None)
      assertEquals(MongoHeldSwitchFixture.row(deployed.lane, x.id), None)
      assertEquals(deployed.storage.reading(unit => deployed.storage.ownerIndexing(unit, Owner, None)), consent)
    }
  }}

  private def scan(walk: HeldFillWalk.Lane): (Boolean, Vector[(UUID, Walk)]) = {
    val results = Vector.newBuilder[(UUID, Walk)]
    val complete = HeldFillWalk.run(walk, 4, 128, 0)((id, result) => { results += id -> result; () }).unsafeRunSync()
    complete -> results.result()
  }

  test("the earlier-space path of a marked generation: consent off, an equal-width space, the walk installs the restoration, back in the first space with consent on it is served again with the same bits") { timed("earlier space, marked") {
    use(a) { f =>
      val (x, stored) = imported(f)
      val first = f.start(a)
      val before = semanticAgrees(first, Seq((x, stored)))
      first.indexing(false)
      f.earlier.heldIndex { i => i.purgeManifest(x.id.toString, i.incarnation(x.id.toString)) }
      val other = f.start(b)
      val walked = scan(new MongoHeldFillWalk(other.storage, other.catalog, other.resolved, MongoHeldReading))
      assertEquals(walked, (true, Vector(x.id -> Walk.Installed)))
      val row = MongoHeldServingFixture.row(other.storage, x.id)
      assertEquals(row.seal.binding.form, ManifestVectorForm.Float16)
      assertEquals(other.index(_.manifestHead(x.id.toString)), row.receipt.map(_.head))
      assertEquals(coded(views(hit(other))), Right(Nil))
      val back = f.start(a)
      assert(!back.storage.reading(unit => back.storage.ownerIndexing(unit, Owner, None)).allowed, "the install did not turn consent on")
      assertEquals(coded(views(hit(back))), Right(Nil))
      back.indexing(true)
      serves(back, Seq(x))
      val again = semanticAgrees(back, Seq((x, stored)))
      assertEquals(again.keySet, before.keySet)
      before.foreach { (id, answer) => assertEquals(again(id)._1, answer._1); assertEqualsDouble(again(id)._2, answer._2, 1e-12) }
      assertEquals(words(back.storage, x), stored)
      assertEquals(back.index(_.manifestHead(x.id.toString)), row.receipt.map(_.head))
    }
  }}

  // ---- the paths that rewrite a generation -----------------------------------------------------------------------

  private def started(fixture: MongoFixture, config: Config): MongoStorage = {
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }

  test("every path that rewrites a generation document keeps its mark: the switch, the marks of a relabel and a retirement, a flat retirement, the membership, the last window and the tags") { timed("rewrites") {
    MongoFixture { fixture =>
      val storage = started(fixture, a)
      def stage(flat: Boolean): StoredGeneration = {
        val id = UUID.randomUUID()
        StoredGeneration(id, UUID.randomUUID(), "profile", GenerationRows.formats.head, if (flat) None else Some(id), Some(UUID.randomUUID()), Some(UUID.randomUUID()), 1, 0, 0,
          None, None, retired = false, None, pieceForm = ManifestVectorForm.Float16)
      }
      def still(g: StoredGeneration): BsonDocument = {
        val raw = rawGeneration(storage, g.id)
        assertEquals(GenerationDocs.pieceForm(raw), ManifestVectorForm.Float16, "the mark of a rewritten generation")
        raw
      }
      val g = stage(flat = false)
      storage.writing(unit => GenerationDocs.insert(unit, g, None))
      still(g)
      val held = Runs.root(g.id)
      storage.writing(unit => GenerationDocs.publish(unit, g.id, 0, held))
      assertEquals(GenerationDocs.generation(still(g)).version, Some(0))
      storage.writing(unit => GenerationDocs.mark(unit, g.id, GenerationRows.formats.head, retired = true))
      assert(GenerationDocs.generation(still(g)).retired)
      val published = GenerationDocs.generation(still(g))
      storage.writing(unit => Published.relabel(unit, published.copy(retired = false)))
      assert(!GenerationDocs.generation(still(g)).retired)
      val document = still(g)
      assertEquals(GenerationDocs.pieceForm(GenerationDocs.withLastWindow(document.clone(), g.source, g.id, Some(3))), ManifestVectorForm.Float16)
      assertEquals(GenerationDocs.pieceForm(GenerationDocs.withMembership(document, PublicationMembership.root(g.id))), ManifestVectorForm.Float16)
      val flat = stage(flat = true)
      storage.writing(unit => GenerationDocs.insert(unit, flat, None))
      storage.writing(unit => GenerationDocs.retireFlat(unit, flat.id, Some(GenerationRows.formats.head)))
      assert(GenerationDocs.generation(still(flat)).retired)
      val tagged = GenerationDocs.withPublicationTags(GenerationDocs.document(flat.copy(held = Some(Runs.root(flat.id))), None), Set("t"), ponygirls.mongodb.MongoStore.DocumentBytes.toLong)
      assertEquals(GenerationDocs.pieceForm(tagged), ManifestVectorForm.Float16)
    }
  }}

  test("a version that continues a marked generation is not marked, and its parent keeps the mark") { timed("no inheritance") {
    MongoFixture { fixture =>
      val config = Fixtures.config()
      val storage = started(fixture, config)
      val dimensions = config.embedding.dimensions
      val horizon = config.indexing.metadataHorizonWindows
      val profiles = IndexProfileCatalog.current(config).knownProfiles
      def claimed(): Claim = storage.claim(profiles, ClaimScope.Owner("a"), 300).getOrElse(fail("no job to claim"))
      val request = PublicationFixtures.request(PublicationFixtures.dense(3))
      val receipt = storage.ingest("a", request)
      val first = claimed()
      val root = Outline.root(receipt.sessionId, pieces = 230, perPassage = 100, perWindow = 50, "root")
      assert(storage.publishProblems(first, new OutlinedRows(root, first.runId, dimensions, horizon, None, None)))
      def generationOf(): UUID = storage.reading(Sources.get(_, receipt.sessionId)).flatMap(_.published).get.generation
      val origin = generationOf()
      mark(storage, origin)
      storage.ingest("a", PublicationFixtures.request(PublicationFixtures.dense(5), Some(request.source), receipt.revision))
      val next = claimed()
      val grown = root.continued(pieces = 330, label = "next", relabel = true)
      val parent = storage.publicationParent(next).getOrElse(fail("the claim has no parent"))
      assertEquals(parent.generation, origin)
      assert(storage.publishProblems(next, new OutlinedRows(grown, next.runId, dimensions, horizon, Some(parent), Some(root))))
      val child = generationOf()
      assertNotEquals(child, origin)
      assertEquals(GenerationDocs.pieceForm(rawGeneration(storage, child)), ManifestVectorForm.Float32)
      assert(!rawGeneration(storage, child).containsKey(GenerationDocs.PieceForm))
      assertEquals(GenerationDocs.pieceForm(rawGeneration(storage, origin)), ManifestVectorForm.Float16)
    }
  }}
}

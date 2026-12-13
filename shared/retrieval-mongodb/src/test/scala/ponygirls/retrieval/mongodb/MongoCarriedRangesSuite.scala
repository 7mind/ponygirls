package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{Doc, ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.StagePart.{Carried, Chunks}
import ponygirls.retrieval.contract.ControlledFixtures.{profile, provenance, query, vector}
import ponygirls.retrieval.lexical.LexicalRule

final class MongoCarriedRangesSuite extends ServerSuite {
  private val Source = "session"
  private val Auth = ManifestAuthority("writer", None)
  private val Header = ManifestDescription(Vector.empty, Set("reader"), true, false, None)
  private val VectorMode = ManifestMode.Vectors(profile, ManifestVectorForm.Float32)
  private val Lexical = query(RetrievalMode.Lexical).copy(limit = 1)
  private def pieces(n: Int): Vector[InputChunk] = Vector.tabulate(n)(i => InputChunk(s"piece-$i", "alpha", provenance))
  private def words(chunks: Vector[InputChunk]): StageProgress = chunks.foldLeft(StageProgress.Empty)(StageProgress.append(_, _, None))
  private def refusal(code: String)(op: => Any): Unit = assertEquals(intercept[RetrievalError](op).code, code)

  private final class Session(db: TestDatabase) {
    val store = db.store()
    MongoRetrieval.prepare(store)
    def handle(active: RetrievalProfile): MongoRetrieval = new MongoRetrieval("carry", Some(active), CandidatePolicy.candidatesPerLeg,
      None, RetrievalLimits.production, RetrievalLayout.Manifest)
    val index = handle(profile)
    val keys = new StagedKeys(index.ns)
    def write[A](op: RetrievalUnit => A): A = store.write(unit => op(index.on(unit)))
    def read[A](op: RetrievalReads => A): A = store.read(unit => op(index.reads(unit)))
    val initial = write(_.createIncarnation(Source, Incarnation.Initial)(true))
    def spec(version: String, incarnation: Incarnation, mode: ManifestMode, expected: Option[ManifestHead], parent: Option[ManifestPin],
      owners: Set[String], admission: Option[String], content: StageProgress): StageSpec = {
      val desc = write(_.beginDescription(DescriptionSpec(Source, incarnation, DescriptionTarget.Install(version, expected, owners), version, Header, 0)))
      StageSpec(Source, incarnation, version, expected, Auth, LexicalRule.id, mode, content.next, desc, owners, admission, parent, content.digest, None)
    }
    def current: Option[ManifestHead] = read(_.manifestHead(Source))
    def begin(version: String, content: StageProgress, parent: Option[ManifestPin]): StageToken = {
      val planned = spec(version, read(_.incarnation(Source)), ManifestMode.WordsOnly, current, parent, Set.empty, None, content)
      write(_.beginStage(planned)(Some(Auth)))
    }
    def append(token: StageToken, part: StagePart): StageProgress = write(_.stagePart(token, part)(Some(Auth)))
    def fresh(token: StageToken, first: Int, chunks: Vector[InputChunk]): StageProgress = append(token, Chunks(first, chunks, Vector.fill(chunks.size)(None)))
    def seal(token: StageToken, progress: StageProgress): Unit = {
      var state = SealProgress(0, false)
      // Each advancing seal checks at least one piece unless the version is empty.
      (0 until math.max(1, progress.next)).iterator.takeWhile(_ => !state.sealedVersion).foreach { _ =>
        state = write(_.sealStage(token, progress, state.checked)(Some(Auth)))
      }
      assert(state.sealedVersion)
    }
    def switch(token: StageToken): ManifestPin = write(_.installStage(token)(Some(Auth)))
    def whole(version: String, chunks: Vector[InputChunk]): (StageToken, ManifestPin) = {
      val content = words(chunks)
      val token = begin(version, content, None)
      chunks.grouped(StagedView.PageRows).zipWithIndex.foreach((page, n) => fresh(token, n * StagedView.PageRows, page))
      seal(token, content)
      token -> switch(token)
    }
    def row(id: String): Option[Stored] = store.read(_.in(MongoRetrieval.Staged).get(id)).map(Stored(MongoRetrieval.Staged, _))
    def origin(token: StageToken, slot: Int): String = row(keys.range(token.id, slot)).get.text("origin")
    def references(origin: String): Option[Int] = row(keys.part(origin)).map(_.int("references"))
    def drain(): Unit = {
      var cursor = read(_.collectionCheckpoint)
      val idle = (0 until 256).iterator.exists { _ =>
        val step = write(_.collectManifest(cursor))
        cursor = step.next
        !step.progressed
      }
      assert(idle, "small fixture's collector must reach idle")
    }
  }

  database.test("five versions search the same flat addresses, even after collecting every predecessor") { db =>
    val s = new Session(db)
    val common = pieces(6)
    val (base, first) = s.whole("v1", common)
    val origin = s.origin(base, 0)
    var prior = first
    val commands = Vector("aggregate", "find", "getMore")
    def search(version: String): Vector[Long] = {
      val before = commands.map(db.ran)
      val found = s.read(_.search(Lexical, None))
      val reads = commands.map(db.ran).zip(before).map(_ - _)
      assertEquals(found.hits.map(h => (h.version, h.chunk)), List(version -> common.head))
      reads
    }
    val reads = (2 to 5).map { n =>
      val version = s"v$n"
      val tail = InputChunk(s"tail-$n", "other", provenance)
      val content = words(common :+ tail)
      val token = s.begin(version, content, Some(prior))
      s.append(token, Carried(0, common.size, 0))
      assertEquals(s.fresh(token, common.size, Vector(tail)), content)
      s.seal(token, content)
      prior = s.switch(token)
      s.drain()
      assertEquals(s.row(s.keys.stage(base)), None)
      assertEquals(s.origin(token, 0), origin)
      assertEquals(s.references(origin), Some(1))
      n -> search(version)
    }.toMap
    assertEquals(reads(2), reads(5))
    assertEquals(reads(2), Vector(25L, 0L, 0L))
  }

  database.test("supersession, sibling pins, purge, recreation and old snapshots preserve reachable origins") { db =>
    val s = new Session(db)
    val reader = db.store()
    val content = pieces(3)
    val (base, parent) = s.whole("base", content)
    val origin = s.origin(base, 0)
    val subset = words(content.takeRight(2))
    val open = s.begin("open", subset, Some(parent))
    val winner = s.begin("winner", subset, Some(parent))
    s.append(winner, Carried(0, 2, 1))
    s.seal(winner, subset)
    val winPin = s.switch(winner)
    refusal("stale-claim")(s.read(_.stageStatus(base)))
    s.drain()
    assert(s.row(s.keys.stage(base)).exists(_.flag("retired")))
    refusal("conflict")(s.write(_.abandonStage(base)))
    assertEquals(s.references(origin), Some(2))
    assertEquals(s.append(open, Carried(0, 2, 1)), subset)
    s.seal(open, subset)
    refusal("conflict")(s.switch(open))
    s.drain()
    assertEquals(s.row(s.keys.stage(base)), None)
    assertEquals(s.references(origin), Some(2))

    val draft = s.begin("still-open", words(content.takeRight(1)), Some(winPin))
    s.append(draft, Carried(0, 1, 1))
    reader.read { unit =>
      val pinned = s.index.reads(unit)
      assertEquals(pinned.manifestHead(Source).map(_.pin), Some(winPin))
      s.write(_.purgeManifest(Source, s.initial))
      assertEquals(s.current, None)
      Vector(open, draft, winner).foreach(t => refusal("stale-claim")(s.read(_.stageStatus(t))))
      val next = s.write(_.createIncarnation(Source, Incarnation(s.initial.epoch + 1L, false))(true))
      val replacement = InputChunk("new-incarnation", "alpha", provenance)
      val (newStage, newPin) = s.whole("winner", Vector(replacement))
      assertEquals(newStage.incarnation, next)
      s.drain()
      assertEquals(s.references(origin), None)
      assertEquals(s.current.map(_.pin), Some(newPin))
      assertEquals(s.read(_.search(Lexical, None)).hits.map(_.chunk), List(replacement))
      assertEquals(pinned.manifestPieces(Source, winPin, 0, 2).map(_.chunkId), content.takeRight(2).map(_.id))
      refusal("stale-claim")(s.write(_.purgeManifest(Source, s.initial)))
    }
  }

  database.test("unmatched parent incarnation, owners, admission owner, rule, profile, form or currency writes nothing") { db =>
    val s = new Session(db)
    val chunk = pieces(1).head
    val owners = Set("owner")
    val admission = Some("account")
    val content = StageProgress.append(StageProgress.Empty, chunk, Some(vector))
    val parentSpec = s.spec("parent", s.initial, VectorMode, None, None, owners, admission, content)
    val original = s.write(_.beginStage(parentSpec)(Some(Auth)))
    s.append(original, Chunks(0, Vector(chunk), Vector(Some(vector))))
    s.seal(original, content)
    val parent = s.switch(original)
    val other = RetrievalProfile(profile.space.copy(model = "other"), profile.policy)
    val intended = s.spec("child", s.initial, VectorMode, s.current, Some(parent), owners, admission, content)
    val changedOwners = s.spec("owners", s.initial, VectorMode, s.current, Some(parent), Set("another"), admission, content)
    def unchanged(spec: StageSpec, on: MongoRetrieval, code: String): Unit = {
      val before = db.rows(MongoRetrieval.Staged)
      val head = s.store.read(_.head)
      s.store.write { unit =>
        refusal(code)(on.on(unit).beginStage(spec)(Some(Auth)))
        assert(!unit.wrote)
      }
      assertEquals(db.rows(MongoRetrieval.Staged), before)
      assertEquals(s.store.read(_.head), head)
    }
    unchanged(intended.copy(incarnation = Incarnation(s.initial.epoch + 1L, true)), s.index, "stale-claim")
    unchanged(changedOwners, s.index, "conflict")
    unchanged(intended.copy(admissionOwner = None), s.index, "conflict")
    unchanged(intended.copy(rule = LexicalRule.id.copy(revision = LexicalRule.id.revision + 1)), s.index, "config")
    unchanged(intended.copy(mode = ManifestMode.Vectors(other, ManifestVectorForm.Float32)), s.handle(other), "config")
    unchanged(intended.copy(mode = ManifestMode.Vectors(profile, ManifestVectorForm.Float16)), s.index, "config")
    unchanged(intended.copy(mode = ManifestMode.WordsOnly), s.index, "config")
    s.whole("newer", Vector(chunk))
    val superseded = s.spec("late", s.initial, VectorMode, s.current, Some(parent), owners, admission, content)
    unchanged(superseded, s.index, "conflict")
    s.write(_.purgeManifest(Source, s.initial))
    val recreated = s.write(_.createIncarnation(Source, Incarnation(s.initial.epoch + 1L, false))(true))
    val detached = s.spec("detached", recreated, VectorMode, None, Some(parent), owners, admission, content)
    unchanged(detached, s.index, "conflict")
  }

  database.test("carry replays the whole offer, not an interior leaf or a fresh offer, before and after freeze") { db =>
    val s = new Session(db)
    val all = pieces(4)
    val (base, parent) = s.whole("base", all)
    val origin = s.origin(base, 0)
    val content = words(all.drop(1))
    val split = s.begin("split", content, Some(parent))
    s.append(split, Carried(0, 1, 1))
    s.append(split, Carried(1, 2, 2))
    s.seal(split, content)
    val pin = s.switch(split)
    s.drain()
    assertEquals(s.references(origin), Some(2))
    val plan = s.spec("child", s.initial, ManifestMode.WordsOnly, s.current, Some(pin), Set.empty, None, content)
    val child = s.write(_.beginStage(plan)(Some(Auth)))
    assertEquals(s.write(_.beginStage(plan)(Some(Auth))), child)
    assertEquals(s.row(s.keys.stage(split)).map(_.int("pins")), Some(1))
    val offer = Carried(0, 3, 0)
    assertEquals(s.append(child, offer), content)
    assertEquals(s.references(origin), Some(4))
    def replays(): Unit = {
      val head = s.store.read(_.head)
      assertEquals(s.append(child, offer), content)
      refusal("conflict")(s.append(child, Carried(0, 2, 1)))
      refusal("conflict")(s.append(child, Carried(1, 2, 1)))
      refusal("conflict")(s.fresh(child, 0, all.slice(1, 2)))
      refusal("conflict")(s.fresh(child, 1, all.takeRight(2)))
      assertEquals(s.store.read(_.head), head)
      assertEquals(s.references(origin), Some(4))
    }
    replays()
    s.seal(child, content)
    assertEquals(s.row(s.keys.stage(split)).map(_.int("pins")), Some(0))
    replays()
    s.switch(child)
    s.drain()
    assertEquals(s.references(origin), Some(2))
  }

  database.test("carried append admits the maximum span and refuses either excess pieces or excess intersected leaves") { db =>
    val s = new Session(db)
    val limit = StagedWrites.CarryRows
    val all = pieces(limit + 1)
    val (base, pin) = s.whole("long-parent", all)
    val origin = s.origin(base, 0)
    val content = words(all)
    val child = s.begin("long-child", content, Some(pin))
    val before = s.store.read(_.head)
    val overflows = Vector(Carried(0, limit + 1, 0), Carried(0, limit, 1))
    overflows.foreach { offer =>
      val error = intercept[RetrievalError](s.append(child, offer))
      assertEquals(error.reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(error.code, "unavailable")
    }
    assertEquals(s.read(_.stageStatus(child)).appended, StageProgress.Empty)
    assertEquals(s.store.read(_.head), before)
    assertEquals(s.references(origin), Some(1))
    assertEquals(s.append(child, Carried(0, limit, 0)), words(all.take(limit)))
    assertEquals(s.append(child, Carried(limit, 1, limit)), content)
    assertEquals(s.references(origin), Some(2))
  }

  database.test("seal recomputes carried payload digests and keeps the parent pin on refusal") { db =>
    val s = new Session(db)
    val all = pieces(2)
    val (base, pin) = s.whole("parent", all)
    val origin = s.origin(base, 0)
    val content = words(all.takeRight(1))
    val child = s.begin("child", content, Some(pin))
    assertEquals(s.append(child, Carried(0, 1, 1)), content)
    // Change only provenance, leaving the positional analysis valid.
    s.store.write { unit =>
      val rows = unit.in(MongoRetrieval.Staged)
      unit.admit(1L, 1L)
      val id = s.keys.piece(origin, 1)
      assert(rows.update(Doc("_id" -> Doc.text(id)), Doc("$set" -> Doc("provenance.pointer" -> Doc.text("/other")))))
    }
    refusal("incomplete-generation")(s.seal(child, content))
    assertEquals(s.read(_.stageStatus(child)).verification, None)
    assertEquals(s.row(s.keys.stage(base)).map(_.int("pins")), Some(1))
    s.write(_.abandonStage(child))
    s.drain()
    assertEquals(s.row(s.keys.stage(base)).map(_.int("pins")), Some(0))
    assertEquals(s.references(origin), Some(1))
  }
}

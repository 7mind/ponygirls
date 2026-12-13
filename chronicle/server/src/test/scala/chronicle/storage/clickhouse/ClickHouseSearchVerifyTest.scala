package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Engines}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.retrieval.lexical.LexicalRule
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.Duration

final class ClickHouseSearchVerifyTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.{Batch, Gen, LVer, Rev, Src, Tombstone}
  import PiecesPreparationJournal.*
  import SearchVerify.Kind
  import SearchVerify.Kind.*
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val owner = "a"
  private val catalog = IndexProfileCatalog.current(config)

  private def measured(name: String)(work: ClickHouseFixture => Unit): Unit = {
    val startLoad = load
    val begin = System.nanoTime()
    try ClickHouseFixture(work) finally
      println(s"ordinary ClickHouse verify: $name ${(System.nanoTime() - begin) / 1000000L} ms, load $startLoad to $load")
  }

  private final class World(fixture: ClickHouseFixture) {
    val engine = fixture.engine()
    val storage = ClickHouseStorage.withHeadWrites(engine, config, catalog, global, fixture.limits, UnitSeam.none, None, () => ())
    storage.start(declared(), _ => ())
    val units = storage.searchUnits.get
    engine.createTables(units.tables).unsafeRunSync()
    storage.writing(units.initialize)
    // The full account/admission integration has not landed. Mirror the known declaration through the port.
    units.write { (_, pieces, heads) =>
      config.users.foreach(user => List(pieces, heads).foreach(_.setAdmissionEnabled(user.id, user.enabled)))
    }
    val observer = fixture.storage(fixture.engine(), config)
    val lane = new ClickHouseSearchVerify(observer, catalog)
    def report(sample: Boolean, second: IO[Unit] = IO.unit): Report = run(lane, sample, second)
    def ingest(): UUID = storage.ingest(owner, Fixtures.snapshot()).sessionId
    def publish(count: Int): Key = {
      val request = revision(identity(), 0, List("m0" -> ("x" * (200 * count))))
      val id = storage.ingest(owner, request).sessionId
      val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300).get
      assertEquals(claim.sessionId, id)
      assert(storage.publishProblems(claim, new SyntheticRows(claim, 1, count, config.embedding.dimensions)))
      Key(id, storage.session(owner, id).view.generationId.get)
    }
    def receipt(key: Key): Option[Attempt] = observer.reading(view => ClickHousePiecesJournal.read(view).latest(key))
    def witness(key: Key): (PublicationPieces.Plan, Binding) = observer.reading { view =>
      val reader = new ClickHousePublicationPieces(view, observer.indexingPolicy, observer.knownProfiles)
      val plan = reader.plan(PublicationPieces.Target.Verify(key.session, key.candidate))
      val rev = ClickHousePublicationPiecesRows.revision(view, new ClickHousePublicationPiecesRows.Work, key.session, plan.publication.revision).get
      val target = view.get(ChronicleKinds.Target.name, ChronicleKinds.Target.key(owner)).map(TargetRow.checked).get._2
      val indexing = OwnerAccess.indexing(view, owner, observer.indexingPolicy)
      plan -> Binding(Origin.PublishedFill, owner, target.epoch, indexing.epoch, target.profile, plan.publication.revision, rev.binding,
        Some(key.candidate), plan.count, None)
    }
    def native(plan: PublicationPieces.Plan, from: Int, count: Int): Vector[PublicationPieces.Piece] = observer.reading { view =>
      new ClickHousePublicationPieces(view, observer.indexingPolicy, observer.knownProfiles).pieces(plan, from, count, PublicationPieces.Selection.Whole)
    }
    def omit(key: Key): Unit = {
      val (_, binding) = witness(key)
      // Fixture evidence of an ordinary count omission, through the real journal's transition.
      units.writeJoined { (archive, _, index, _) =>
        val entry = pending(key, 1, binding).notIndexable(Reason.Count)
        val journal = ClickHousePiecesJournal.write(archive)
        journal.record(entry, None)
        journal.switched(entry, Receipt.NotIndexed(None, index.incarnation(key.session.toString)))
      }
    }
    def install(key: Key): ManifestPin = {
      val (plan, binding) = witness(key)
      val pages = (0 until plan.count by PartRows).map { first =>
        native(plan, first, PartRows).map { piece =>
          SessionProjection.pieceChunk(piece.value.chunk) -> Some(piece.vector.widened.map(_.toDouble).toList)
        }
      }
      val done = pages.iterator.flatten.foldLeft(StageProgress.Empty) { case (progress, (chunk, vector)) => StageProgress.append(progress, chunk, vector) }
      val mode: ManifestMode.Vectors = ManifestMode.Vectors(units.publicationProfile, ManifestVectorForm.Float32)
      val source = key.session.toString
      // Fixture installation: an exact ordinary receipt built through Manifest and journal ports. This is
      // deliberately not evidence of the separate normal fill or candidate-switch integration.
      val (entry, token) = units.write { (_, index, _) =>
        val life = index.createIncarnation(source, index.incarnation(source))(true)
        val indexed = Indexed(life, None, mode.form, done.digest, 0, Wire.hash(""), None)
        val a = pending(key, 1, binding.copy(indexed = Some(indexed)))
        val owners = Set(owner)
        val version = a.version.get
        val description = index.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, None, owners), a.request,
          ManifestDescription(Vector.empty, Set.empty, true, false, None), 0))
        val token = index.beginStage(StageSpec(source, life, version, None, a.authority, LexicalRule.id, mode, plan.count, description, owners,
          Some(owner), None, done.digest, None))(Some(a.authority))
        a.copy(description = Some(description), stage = Some(token)) -> token
      }
      var first = 0
      pages.foreach { rows =>
        units.write((_, index, _) => index.stagePart(token, StagePart.Chunks(first, rows.map(_._1), rows.map(_._2)))(Some(entry.authority)))
        first += rows.size
      }
      var seal = units.write((_, index, _) => index.sealStage(token, done, 0)(Some(entry.authority)))
      while (!seal.sealedVersion) seal = units.write((_, index, _) => index.sealStage(token, done, seal.checked)(Some(entry.authority)))
      units.writeJoined { (archive, _, index, _) =>
        val pin = index.installStage(token)(Some(entry.authority))
        val journal = ClickHousePiecesJournal.write(archive)
        val ready = entry.copy(state = State.Sealed, appended = done, checked = seal.checked)
        journal.record(ready, None)
        journal.switched(ready, Receipt.Installed(pin))
        pin
      }
    }
  }
  private val PartRows = 64

  private final case class Report(answer: Either[Throwable, Boolean], lines: List[String]) {
    def count(name: String): Long = lines.last.split(" ").iterator.find(_.startsWith(s"$name=")).get.split("=", 2)(1).toLong
    def details(kind: Kind): List[String] = lines.init.filter(_.startsWith(s"search-verify ${kind.label} "))
  }
  private def run(lane: SearchVerify.Lane, sample: Boolean, second: IO[Unit]): Report = {
    val lines = ListBuffer.empty[String]
    val result = SearchVerify.reporting(line => { lines += line; () })(new SearchVerify(lane, second).run(sample, _)).attempt.unsafeRunSync()
    Report(result, lines.toList)
  }
  private def findings(report: Report, expected: (Kind, Long)*): Unit = {
    assertEquals(report.answer, Right(expected.isEmpty))
    assertEquals(Kind.values.toList.map(k => k -> report.count(k.label)).toMap,
      Kind.values.toList.map(_ -> 0L).toMap ++ expected)
  }
  private def incomplete(report: Report): Throwable = {
    assert(report.lines.last.contains("completed=false"))
    report.answer.swap.toOption.getOrElse(fail(s"completed a refused verification: ${report.lines}"))
  }

  test("preflight requires the archive and both actual bindings and a prepared empty store needs only SELECT") {
    measured("preflight") { f =>
      val engine = f.engine()
      engine.createTables(Nil).unsafeRunSync()
      val storage = f.storage(engine, config)
      val lane = new ClickHouseSearchVerify(storage, catalog)
      assertEquals(intercept[DomainError](lane.preflight()).code, "migration-required")
      storage.start(declared(), _ => ())
      val units = new ClickHouseSearchUnits(storage, catalog.preferred)
      engine.createTables(units.tables).unsafeRunSync()
      val head = new ClickHouseRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
      head.migrate(engine).unsafeRunSync()
      assertEquals(intercept[RetrievalError](lane.preflight()).code, "config")
      storage.writing(units.initialize)
      val before = slots(f)
      val user = "verify_" + UUID.randomUUID().toString.replace("-", "")
      f.db.command(s"CREATE USER $user IDENTIFIED WITH no_password")
      try {
        f.db.command(s"GRANT SELECT ON ${f.db.name}.* TO $user")
        val endpoint = f.db.endpoint.copy(user = user, passwordFile = None)
        val started = System.nanoTime()
        ClickHouseEngine.resource(Engines.config(f.db, Engines.Units).copy(endpoint = endpoint)).use { readOnly => IO.blocking {
          val verifier = new ClickHouseSearchVerify(f.storage(readOnly, config), catalog)
          verifier.preflight()
        }}.unsafeRunSync()
        println(s"ordinary ClickHouse verify preflight (SELECT only): ${(System.nanoTime() - started) / 1000000L} ms")
      } finally f.db.command(s"DROP USER $user")
      assertEquals(slots(f), before)
    }
  }

  test("a matching receipt verifies across the page boundary and a same-slot, one-bit native vector substitution does not") {
    measured("logical prefix and vector bit") { f =>
      val w = new World(f)
      val last = SearchVerify.PiecePage
      val key = w.publish(last + 1)
      val (plan, _) = w.witness(key)
      val pin = w.install(key)
      val omitted = w.publish(1)
      w.omit(omitted)
      val before = state(f)
      val beforeSlots = slots(f)
      val original = w.report(sample = true)
      findings(original)
      assertEquals(original.count("not-indexable-count"), 1L)
      assertEquals(state(f), before)
      assertEquals(slots(f), beforeSlots)
      val (g, batch) = w.observer.reading { view =>
        val g = view.get(Gen.name, Gen.key(key.session, key.candidate)).map(GenRow.value).get
        g -> view.range(Batch.page(g.lineage, GenerationRows.Kind.Piece.sql, g.id)(None, 2)).map(BatchRow.value).find(_.hi._2 > last).get
      }
      val storageOrdinal = w.native(plan, last, 1).head.value.pin.location.storageOrdinal
      val vector = w.native(plan, last, 1).head.vector
      val table = ChronicleTables.vectors(config.embedding.dimensions).name
      val sample = w.units.read((_, index, _) => index.manifestPieces(key.session.toString, pin, last, 1))
      f.db.command(s"""ALTER TABLE $table UPDATE embedding = arrayMap((x,n) ->
        if(n=1, reinterpretAsFloat32(bitXor(reinterpretAsUInt32(x), toUInt32(1))), x), embedding, arrayEnumerate(embedding))
        WHERE source='${g.source}' AND stage='${batch.second}' AND ordinal=$storageOrdinal SETTINGS mutations_sync=2""")
      val bits = vector match { case PublicationPieces.VectorBits.Piece(bits) => bits; case _ => fail("fixture lacks native bits") }
      assertEquals(w.native(plan, last, 1).head.vector, PublicationPieces.VectorBits.Piece(bits.updated(0, bits.head ^ 1)))
      assertEquals(w.units.read((_, index, _) => index.manifestPieces(key.session.toString, pin, last, 1)), sample)
      findings(w.report(sample = false))
      val damaged = w.report(sample = true)
      findings(damaged, PiecesContent -> 1L)
      assert(damaged.details(PiecesContent).head.endsWith(s"session=${key.session} slot=$last"))
      assertEquals(state(f), before)
      assertEquals(slots(f), beforeSlots)
      assertEquals(w.units.read((_, index, _) => index.manifestPieces(key.session.toString, pin, last, 1)), sample)
    }
  }

  test("missing receipt, wrong receipt pin, wrong count and wrong life are distinct from a healthy receipt") {
    measured("receipt evidence") { f =>
      val w = new World(f)
      val key = w.publish(1)
      val pin = w.install(key)
      val original = w.receipt(key).get
      val row = ClickHousePiecesJournalRows.row(original)
      val damaged = List(
        original.copy(receipt = Some(Receipt.Installed(pin.copy(id = "different-receipt-pin")))),
        original.copy(binding = original.binding.copy(count = original.binding.count + 1)),
        original.copy(binding = original.binding.copy(indexed = original.binding.indexed.map(i => i.copy(incarnation = i.incarnation.copy(epoch = i.incarnation.epoch + 1L)))))
      )
      w.storage.writing(_.delete(row.kind, row.key))
      assertEquals(w.receipt(key), None)
      findings(w.report(sample = true), ReceiptMissing -> 1L)
      damaged.foreach { fixtureDamage =>
        w.storage.writing(_.put(ClickHousePiecesJournalRows.row(fixtureDamage)))
        val before = w.receipt(key)
        assertEquals(before.map(_.binding), Some(fixtureDamage.binding))
        assertEquals(before.flatMap(_.receipt), fixtureDamage.receipt)
        findings(w.report(sample = true), ReceiptMismatch -> 1L)
        assertEquals(w.receipt(key), before)
      }
      w.storage.writing(_.put(row))
      findings(w.report(sample = true))
    }
  }

  test("plain verification refuses a native count that disagrees with a matching Manifest and receipt") {
    measured("plain native count") { f =>
      val w = new World(f)
      val key = w.publish(1)
      val pin = w.install(key)
      val original = w.receipt(key).get
      w.storage.writing { view =>
        val gen = GenRow.value(view.get(Gen.name, Gen.key(key.session, key.candidate)).get)
        view.put(GenRow.row(gen.copy(pieces = 2)))
      }
      assertEquals(w.witness(key)._1.count, 2)
      val installed = w.units.read((_, index, _) => index.manifestRecords(None, 1).head)
      assertEquals((installed.head.pin, installed.chunkCount), (pin, original.binding.count))
      assertEquals(w.receipt(key), Some(original))
      incomplete(w.report(sample = false)) match {
        case error: DomainError => assertEquals(error.code, "search-verify-unproved")
        case other => fail(s"wrong refusal type: ${other.getClass.getName}")
      }
    }
  }

  test("a terminal omission can await a switch, but an impossible omission receipt is incomplete") {
    measured("omission receipt lifecycle") { f =>
      val w = new World(f)
      val key = w.publish(1)
      val (_, binding) = w.witness(key)
      val omission = pending(key, 1, binding).notIndexable(Reason.Count)
      w.units.writeJoined((archive, _, _, _) => ClickHousePiecesJournal.write(archive).record(omission, None))
      assertEquals(w.receipt(key), Some(omission))
      val beforeSwitch = w.report(sample = true)
      findings(beforeSwitch)
      assertEquals(beforeSwitch.count("not-indexable-count"), 1L)
      w.units.writeJoined { (archive, _, index, _) =>
        ClickHousePiecesJournal.write(archive).switched(omission, Receipt.NotIndexed(None, index.incarnation(key.session.toString)))
      }
      findings(w.report(sample = true))
      val bad = w.receipt(key).get.copy(receipt = Some(Receipt.NotIndexed(None, Incarnation(-1L, false))))
      w.storage.writing(_.put(ClickHousePiecesJournalRows.row(bad)))
      assertEquals(w.receipt(key), Some(bad))
      incomplete(w.report(sample = true)) match {
        case error: DomainError => assertEquals(error.code, "search-verify-unproved")
        case other => fail(s"wrong refusal type: ${other.getClass.getName}")
      }
    }
  }

  test("a missing native version witness under an unchanged source pointer is incomplete, not movement") {
    measured("unproved native publication") { f =>
      val w = new World(f)
      val key = w.publish(1)
      val pin = w.install(key)
      val (plan, _) = w.witness(key)
      val lineage = plan.publication.lineage.get
      val version = LVer.key(lineage.id, lineage.version)
      w.storage.writing(_.delete(LVer.name, version))
      w.observer.reading { view =>
        assertEquals(view.get(LVer.name, version), None)
        assertEquals(view.get(Src.name, Src.key(key.session)).map(SrcRow.value).flatMap(_.published).map(_.generation), Some(key.candidate))
      }
      assertEquals(w.units.read((_, index, _) => index.manifestHead(key.session.toString).map(_.pin)), Some(pin))
      incomplete(w.report(sample = true)) match {
        case error: DomainError => assertEquals(error.code, "projection")
        case other => fail(s"wrong refusal type: ${other.getClass.getName}")
      }
    }
  }

  test("permanent tombstones are inspected without their deleted revision, and reverse orphans in both namespaces are found") {
    measured("tombstone and reverse orphans") { f =>
      val w = new World(f)
      val live = w.ingest()
      val ended = w.ingest()
      assert(w.storage.mutations.mutate(owner)(_.purge(ended)))
      w.storage.maintenance.deletePurged.unsafeRunSync()
      val orphanHead = UUID.randomUUID()
      val orphanPiece = UUID.randomUUID()
      w.units.write { (_, pieces, heads) =>
        // The parallel joined purge is not present: detach the fixture head and leave a live headless pieces life.
        PiecesPurge.detach(heads, ended.toString)
        pieces.createIncarnation(ended.toString, pieces.incarnation(ended.toString))(true)
        HeadDualWrite.install(heads, owner, orphanHead, 1, Fixtures.snapshot(), None)
        HeadDualWrite.install(pieces, owner, orphanPiece, 1, Fixtures.snapshot(), None)
      }
      w.observer.reading { view =>
        assertEquals(view.get(Src.name, Src.key(ended)), None)
        assertEquals(view.get(Rev.name, Rev.key(ended, 1)), None)
        assert(view.get(Tombstone.name, Tombstone.key(ended)).nonEmpty)
      }
      val before = state(f)
      val report = w.report(sample = false)
      findings(report, TombstoneLive -> 1L, Orphan -> 2L)
      assertEquals(report.count("examined"), 2L)
      assert(report.details(TombstoneLive).head.contains(ended.toString))
      assert(report.details(Orphan).exists(_.contains(orphanHead.toString)))
      assert(report.details(Orphan).exists(_.contains(orphanPiece.toString)))
      assert(!report.lines.init.exists(_.contains(live.toString)))
      assertEquals(state(f), before)
    }
  }

  test("a fresh second look separates a repaired head from stable damage") {
    measured("moving source") { f =>
      val w = new World(f)
      val request = Fixtures.snapshot()
      val moved = w.storage.ingest(owner, request).sessionId
      val stable = w.ingest()
      w.units.write { (_, _, heads) =>
        PiecesPurge.detach(heads, moved.toString)
        PiecesPurge.detach(heads, stable.toString)
      }
      val report = w.report(sample = false, IO {
        w.units.write((_, _, heads) => HeadDualWrite.install(heads, owner, moved, 1, request, None))
      })
      findings(report, HeadMissing -> 1L)
      assertEquals(report.count("moving"), 1L)
      assert(report.details(HeadMissing).head.contains(stable.toString))
    }
  }

  test("a stable reverse orphan displaced by a new earlier head is still confirmed") {
    measured("displaced reverse orphan") { f =>
      val w = new World(f)
      val orphan = new UUID(-1L, -1L)
      val initial = List.fill(SearchVerify.RecordPage - 1)(w.ingest())
      w.units.write((_, _, heads) => HeadDualWrite.install(heads, owner, orphan, 1, Fixtures.snapshot(), None))
      var inserted = false
      val report = w.report(sample = false, IO {
        if (!inserted) {
          inserted = true
          assert(w.ingest().toString < orphan.toString)
        }
      })
      assert(inserted)
      findings(report, Orphan -> 1L)
      assertEquals(report.count("moving"), 0L)
      assertEquals(report.count("examined"), initial.size.toLong)
      assert(report.details(Orphan).head.contains(orphan.toString))
    }
  }

  test("encoded seeks merge both admission streams across a full page and reconfirm a displaced missing edge") {
    measured("encoded admission and displacement") { f =>
      val w = new World(f)
      val longer = "ab>"
      val shorter = "ab"
      val escaped = "x/%2F/é"
      val group = new UUID(0L, 2L)
      val extra = AdmissionEdge(longer, group.toString)
      // Every longer-account edge precedes the shorter account, because '-' sorts before '/'.
      // Keep that account disabled: verification cannot use enablement to prune either edge stream.
      val prefix = Vector.tabulate(SearchVerify.AdmissionRows - 1)(i => AdmissionEdge("ab>", new UUID(0L, i.toLong + 100L).toString))
      val tail = Vector(AdmissionEdge(shorter, group.toString), AdmissionEdge(escaped, group.toString))
      w.storage.writing { view =>
        List(longer -> false, shorter -> true, escaped -> true).foreach { (id, on) => view.put(UserRow.row(StoredUser(id, id, on, false, "fixture"))) }
        (prefix ++ tail).foreach(e => Sharing.transferredMember(UUID.fromString(e.group), e.account).foreach(view.put))
      }
      w.units.write { (_, pieces, heads) =>
        List(pieces, heads).foreach { index =>
          List(shorter, escaped).foreach(index.setAdmissionEnabled(_, true))
          (prefix ++ tail).foreach(e => index.setAdmissionMembership(e.account, e.group, true))
        }
      }
      val (engine, wire) = f.answered()
      val reading = new ClickHouseSearchVerify(f.storage(engine, config), catalog)
      val inspected = w.ingest()
      val before = state(f)
      val sent = wire.answers.size
      val start = System.nanoTime()
      val observed = run(reading, sample = false, IO.unit)
      val answers = wire.answers.drop(sent)
      println(s"ordinary ClickHouse verify: ${prefix.size + tail.size} native edges, preflight + both namespaces: " +
        s"${(System.nanoTime() - start) / 1000000L} ms; ${answers.size} statements, peak ${answers.map(_._2).max} reply bytes")
      findings(observed)
      assertEquals(observed.count("examined"), 1L)
      assertEquals(reading.read(_.source(inspected).map(_.id)), Some(inspected))
      assertEquals(state(f), before)
      val port = w.units.read((_, pieces, _) => pieces.admissionMemberships(None, 1024).rows)
      assert(port.indexWhere(_.account == longer) < port.indexWhere(_.account == shorter))
      assertEquals(reading.read(_.memberships(None, 1024)), port)
      val displaced = port(SearchVerify.AdmissionRows - 1)
      assertEquals(displaced.account, shorter)
      w.units.write((_, pieces, heads) => {
        pieces.setAdmissionMembership(displaced.account, displaced.group, false)
        heads.setAdmissionEnabled(escaped, false)
      })
      val earlier = new UUID(0L, 0L)
      var inserted = false
      val report = w.report(sample = false, IO {
        if (!inserted) {
          inserted = true
          w.storage.writing { view => Sharing.transferredMember(earlier, longer).foreach(view.put) }
          w.units.write((_, pieces, heads) => List(pieces, heads).foreach(_.setAdmissionMembership(longer, earlier.toString, true)))
        }
      })
      assert(inserted)
      findings(report, AdmissionMissing -> 2L)
      assertEquals(report.count("moving"), 0L)
      assert(report.details(AdmissionMissing).exists(_.contains(s"account=\"$escaped\" fact=enabled")))
      w.units.write { (_, pieces, heads) =>
        pieces.setAdmissionMembership(displaced.account, displaced.group, true)
        heads.setAdmissionEnabled(escaped, true)
        pieces.setAdmissionMembership(extra.account, extra.group, true)
      }
      findings(w.report(sample = false), AdmissionExtra -> 1L)
    }
  }

  test("a byte-refused authority page cannot end the admission merge early") {
    measured("admission page refusal") { f =>
      val w = new World(f)
      val (engine, limits) = f.configured(_.copy(maxAnswerBytes = 32L * 1024))
      val reader = new ClickHouseSearchVerify(f.storage(engine, config, limits), catalog)
      val prefix = "z" * (RetrievalChecks.MaxSourceIdBytes - 1)
      def introduce(last: Char): Unit = {
        val id = prefix + last
        w.storage.writing(_.put(UserRow.row(StoredUser(id, s"wide-$last", true, false, "fixture"))))
        w.units.write((_, pieces, heads) => List(pieces, heads).foreach(_.setAdmissionEnabled(id, true)))
      }
      introduce('a')
      introduce('b')
      findings(run(reader, sample = false, IO.unit))
      introduce('c')
      val before = state(f)
      incomplete(run(reader, sample = false, IO.unit)) match {
        case error: RetrievalError => assertEquals(error.reason, Some(UnavailableReason.CapacityExceeded))
        case other => fail(s"wrong refusal type: ${other.getClass.getName}")
      }
      assertEquals(state(f), before)
    }
  }

  test("one over the indivisible admission-key envelope is a typed incomplete read, not EOF") {
    measured("indivisible admission refusal") { f =>
      val w = new World(f)
      val largest = "z" * RetrievalChecks.MaxSourceIdBytes
      w.storage.writing(_.put(UserRow.row(StoredUser(largest, "large", true, false, "fixture"))))
      w.units.write((_, pieces, heads) => List(pieces, heads).foreach(_.setAdmissionEnabled(largest, true)))
      findings(w.report(sample = false))
      val over = largest + "z"
      w.storage.writing(_.put(UserRow.row(StoredUser(over, "too large", true, false, "fixture"))))
      val before = state(f)
      incomplete(w.report(sample = false)) match {
        case error: RetrievalError => assertEquals(error.reason, Some(UnavailableReason.CapacityExceeded))
        case other => fail(s"wrong refusal type: ${other.getClass.getName}")
      }
      assertEquals(state(f), before)
    }
  }
}

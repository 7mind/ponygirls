package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RecordingWire}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHousePiecesPurgeTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.{PurgeQ, SGen, Src, SrcBy, Tombstone}
  import PiecesPreparationJournal.{Indexed, Key, Receipt, State, claimed, pending}

  private val owner = "a"
  private val catalog = IndexProfileCatalog.current(config)
  private val clock = Clock.systemUTC()
  private val description = ManifestDescription(Vector.empty, Set.empty, true, false, None)
  private val chunk = InputChunk("p", "pineapple", ChunkProvenance("text", None, None, None))
  private val progress = StageProgress.append(StageProgress.Empty, chunk, None)
  private val authority = ManifestAuthority("purge-fixture", None)
  private val leaseSeconds = Worker.Leases.production.lease.toSeconds.toInt
  private val witnessRows = 16

  private final class World(fixture: ClickHouseFixture, engine: ClickHouseEngine) {
    private val gate = new UnitGate
    val archive = ClickHouseStorage.withHeadWrites(engine, config, catalog, global, fixture.limits, gate, None, () => ())
    archive.start(declared(), _ => ())
    val index = archive.searchUnits.get
    engine.createTables(index.tables).unsafeRunSync()
    archive.writing(index.initialize)
    def reopen(): ClickHouseStorage = fixture.storage(fixture.engine(), config)

    def installed(): (UUID, Key) = {
      val id = archive.ingest(owner, revision(identity(), 0, List("m" -> "pineapple"))).sessionId
      val claim = archive.claim(archive.knownProfiles, ClaimScope.Owner(owner), leaseSeconds).get
      assertEquals(claim.sessionId, id)
      val rows = new SyntheticRows(claim, 1, 1, 3)
      val stop = StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("stop after staging"))
      gate.before = name => if (name == Units.PublishSwitch) throw stop
      try assertEquals(StorageFailure.classOf(intercept[Throwable](archive.publishProblems(claim, rows))), Some(StorageFailureClass.Unavailable))
      finally gate.before = _ => ()
      val staged = archive.reading(view => SGenRow.value(view.get(SGen.name, SGenRow.key(claim.jobId, claim.runId)).get))
      val key = Key(id, staged.generation)
      val attempt = index.writeJoined { (view, _, pieces, _) =>
        val source = id.toString
        val life = pieces.createIncarnation(source, pieces.incarnation(source))(true)
        val indexed = Indexed(life, None, ManifestVectorForm.Float32, progress.digest, 0, "pair digest", None)
        val basis = PublicationPieces.Basis(None, Some(Wire.hash(SGenRow.row(staged).body)))
        val a = pending(key, 1, claimed(claim, basis, 1, Some(indexed)))
        val (draft, stage) = begin(pieces, id, life, a.version.get, a.request, a.authority)
        val appended = pieces.stagePart(stage, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(a.authority))
        val sealedStage = pieces.sealStage(stage, appended, 0)(Some(a.authority))
        assert(sealedStage.sealedVersion)
        val ready = a.copy(description = Some(draft), stage = Some(stage), appended = appended, checked = sealedStage.checked, state = State.Sealed)
        ClickHousePiecesJournal.write(view).record(ready, None)
        ready
      }
      assert(new ClickHousePiecesSwitch(archive, index).complete(claim, rows, attempt))
      (id, key)
    }
  }

  private def begin(index: RetrievalUnit, id: UUID, life: Incarnation, version: String, request: String,
      proof: ManifestAuthority): (DescriptionToken, StageToken) = {
    val source = id.toString
    val expected = index.manifestHead(source)
    val draft = index.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, expected, Set(owner)), request, description, 0))
    val stage = index.beginStage(StageSpec(source, life, version, expected, proof, LexicalRule.id, ManifestMode.WordsOnly, 1,
      draft, Set(owner), Some(owner), None, progress.digest, None))(Some(proof))
    (draft, stage)
  }

  private def stage(index: RetrievalUnit, id: UUID, install: Boolean): StageToken = {
    val life = index.createIncarnation(id.toString, index.incarnation(id.toString))(true)
    val version = UUID.randomUUID().toString
    val (_, token) = begin(index, id, life, version, version, authority)
    if (install) {
      val appended = index.stagePart(token, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(authority))
      assert(index.sealStage(token, appended, 0)(Some(authority)).sealedVersion)
      index.installStage(token)(Some(authority))
    }
    token
  }

  private def index(storage: ClickHouseStorage) = new ClickHouseSearchUnits(storage, catalog.preferred)
  private def purge(storage: ClickHouseStorage, request: ClientEnvelope, actor: String): Result =
    Auth.over(storage.accounts, storage.mutations, config, new JobBudget(JobLimits.production, clock), clock)
      .mutate(Identity(UserInfo(actor, actor, List(Scope.Read)), true, ""), request)
  private def envelope(id: UUID): ClientEnvelope = ClientEnvelope(UUID.randomUUID(), Operation.Purge(id))
  private def response(id: UUID, request: ClientEnvelope): Result = Result.Mutation(MutationReceipt(request.requestId, "Purge", Some(id)))
  private def missing(storage: ClickHouseStorage, owner: String, request: ClientEnvelope): Unit =
    assertEquals(intercept[DomainError](storage.mutations.receipt(owner, request.requestId)).code, OwnerMutations.noReceipt.code)

  private final case class Life(incarnation: Incarnation, head: Option[ManifestHead], record: Option[ManifestRecord]) {
    def detached: Life = Life(if (incarnation.live) Incarnation(incarnation.epoch + 1L, false) else incarnation, None, None)
  }
  private final case class Image(pieces: Life, heads: Life, pieceQueue: CollectionBacklog, headQueue: CollectionBacklog) {
    def lives: (Life, Life) = pieces -> heads
  }
  private def image(storage: ClickHouseStorage, id: UUID): Image = index(storage).readSnapshot { (_, _, pieces, heads) =>
    val source = id.toString
    def read(view: RetrievalReads) = Life(view.incarnation(source), view.manifestHead(source), view.manifestRecords(None, witnessRows).find(_.source == source))
    Image(read(pieces), read(heads), pieces.collectionBacklog, heads.collectionBacklog)
  }
  private def detached(after: Image, before: Image): Unit = {
    assertEquals(after.lives, before.pieces.detached -> before.heads.detached)
    for ((life, queue, prior) <- List((before.pieces, after.pieceQueue, before.pieceQueue), (before.heads, after.headQueue, before.headQueue))) {
      if (life.incarnation.live) {
        assertEquals(queue.items, prior.items + 1L)
        assert(queue.oldestPurge.nonEmpty)
      } else assertEquals(queue, prior)
    }
  }

  private def owned(name: String)(run: ClickHouseFixture => Unit): Unit = {
    val first = load
    val start = System.nanoTime()
    try ClickHouseFixture(run) finally println(s"ClickHouse pieces purge $name: ${(System.nanoTime() - start) / 1000000L} ms, load $first to $load")
  }

  test("both installs detach in the owner block; a combined block one row over the bound refuses whole") { owned("combined block") { fixture =>
    val (engine, wire) = fixture.recorded()
    val w = new World(fixture, engine)
    val (id, key) = w.installed()
    val (second, _) = w.installed()
    val reader = w.reopen()
    val before = image(reader, id)
    val journal = reader.reading(ClickHousePiecesJournal.read(_).latest(key).flatMap(_.receipt))
    assertEquals(journal, before.pieces.head.map(h => Receipt.Installed(h.pin)))
    assert(before.pieces.record.nonEmpty && before.heads.record.nonEmpty)
    val secondBefore = image(reader, second).lives
    val request = envelope(id)
    val sent = wire.requests.size
    val slot = slots(fixture)
    val physical = w.index.tables.map(table => count(fixture, table.name))
    assertEquals(purge(w.archive, request, owner), response(id, request))
    val after = w.reopen()
    detached(image(after, id), before)
    assertEquals(image(after, second).lives, secondBefore)
    assertEquals(after.mutations.receipt(owner, request.requestId), response(id, request))
    assertEquals(after.reading(ClickHousePiecesJournal.read(_).latest(key).flatMap(_.receipt)), journal)
    assertEquals(intercept[DomainError](after.session(owner, id)).code, "not-found")
    assertEquals(slots(fixture), slot + 1L)
    val stored = state(fixture)
    assertEquals(stored(Tombstone.name -> Tombstone.key(id)), owner -> (slot + 1L))
    assertEquals(stored(PurgeQ.name -> PurgeQ.key(id)), owner -> (slot + 1L))
    assert(!stored.contains(Src.name -> Src.key(id)) && !stored.contains(SrcBy.name -> SrcBy.key(owner, id)))
    assertEquals(w.index.tables.map(table => count(fixture, table.name)), physical)
    val statements = wire.requests.drop(sent)
    val blocks = statements.filter(ClickHouseFixture.named(_) == "block")
    assertEquals(blocks.size, 1)
    val blockBytes = blocks.head.body
    val versions = new String(blockBytes, UTF_8).linesIterator.size
    assertEquals(versions, block(fixture, slot + 1L).valuesIterator.map(_.size).sum + 1)
    val cap = versions - 1
    val limitedWire = new RecordingWire(fixture.db.wire())
    val limits = Engines.Units.copy(rows = cap)
    val limited = fixture.storage(fixture.over(_ => limitedWire, limits), config, StorageLimits.of(Engines.config(fixture.db, limits)))
    val refusal = envelope(second)
    val secondImage = image(after, second)
    val beforeRefusal = (slots(fixture), state(fixture), limitedWire.commits.size)
    val error = intercept[ponygirls.storage.StorageFailure](purge(limited, refusal, owner))
    assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
    val reopened = w.reopen()
    assertEquals((slots(fixture), state(fixture), limitedWire.commits.size), beforeRefusal)
    assertEquals(w.index.tables.map(table => count(fixture, table.name)), physical)
    assertEquals(image(reopened, second), secondImage)
    missing(reopened, owner, refusal)
    val staged = statements.map(ClickHouseFixture.named).filter(name => name.startsWith("stage of ") || name.startsWith("staged "))
    println(s"joined purge: $versions row versions with header, ${blockBytes.length} encoded bytes, ${statements.size} statements, " +
      s"${staged.size} staged statements and ${physical.sum} unchanged physical index rows; refused at $cap rows")
  }}

  test("wrong owner and missing source do not detach; disabled and opted-out headless lives do; absence stays absent") { owned("headless and absent") { fixture =>
    val w = new World(fixture, fixture.engine())
    val plain = w.reopen()
    val id = plain.ingest(owner, revision(identity(), 0, List("m" -> "draft"))).sessionId
    val absent = plain.ingest(owner, revision(identity(), 0, List("m" -> "absent"))).sessionId
    val (piece, head) = w.index.write((_, pieces, heads) => stage(pieces, id, false) -> stage(heads, id, false))
    val held = image(plain, id)
    assertEquals(held.lives, Life(piece.incarnation, None, None) -> Life(head.incarnation, None, None))
    val saved = state(fixture)
    for ((actor, subject) <- List(("b", id), (owner, UUID.randomUUID()))) {
      val request = envelope(subject)
      assertEquals(intercept[DomainError](purge(plain, request, actor)).code, "not-found")
      missing(w.reopen(), actor, request)
    }
    assertEquals(state(fixture), saved)
    assertEquals(image(w.reopen(), id), held)
    plain.accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice(owner, IndexingChoice.Disable)
      assert(unit.updated(owner, unit.credential(owner).get, false))
    }
    assert(plain.mutations.mutate(owner)(_.purge(id)))
    val reopened = w.reopen()
    detached(image(reopened, id), held)
    for ((token, pieces) <- List((piece, true), (head, false))) {
      assertEquals(intercept[RetrievalError](index(reopened).readSnapshot { (_, _, content, metadata) =>
        (if (pieces) content else metadata).stageStatus(token)
      }).code, "stale-claim")
    }
    val empty = image(reopened, absent)
    assertEquals(empty.lives, Life(Incarnation.Initial, None, None) -> Life(Incarnation.Initial, None, None))
    assert(plain.mutations.mutate(owner)(_.purge(absent)))
    detached(image(w.reopen(), absent), empty)
  }}

  test("nested owner and receipt rollbacks drop only their intents before an unrelated receipt commits") { owned("nested rollbacks") { fixture =>
    val w = new World(fixture, fixture.engine())
    val a = w.archive.ingest(owner, revision(identity(), 0, List("m" -> "owner step"))).sessionId
    val b = w.archive.ingest(owner, revision(identity(), 0, List("m" -> "receipt step"))).sessionId
    val reader = w.reopen()
    val before = image(reader, a) -> image(reader, b)
    val control = state(fixture)
    val (first, second, unrelated) = (envelope(a), envelope(b), UUID.randomUUID())
    val group = UUID.randomUUID()
    val kept = Result.Mutation(MutationReceipt(unrelated, "CreateGroup", Some(group)))
    val refusal = DomainError("conflict", "fixture refused")
    w.archive.mutations.mutate(owner) { unit =>
      assert(unit.attempt[Boolean] {
        unit.receipted(first.requestId, "first", None) { assert(unit.purge(a)); response(a, first) }
        throw refusal
      } { case e if e eq refusal => true })
      assert(intercept[DomainError] {
        unit.receipted(second.requestId, "second", None) {
          unit.attempt { assert(unit.purge(b)) } { case e if e eq refusal => () }
          throw refusal
        }
      } eq refusal)
      unit.receipted(unrelated, "unrelated", None) { unit.created(group, "unrelated"); kept }
    }
    val reopened = w.reopen()
    assertEquals(image(reopened, a) -> image(reopened, b), before)
    val after = state(fixture)
    for ((id, request) <- List(a -> first, b -> second)) {
      assertEquals(after(Src.name -> Src.key(id)), control(Src.name -> Src.key(id)))
      assertEquals(after(SrcBy.name -> SrcBy.key(owner, id)), control(SrcBy.name -> SrcBy.key(owner, id)))
      assertEquals(after.get(Tombstone.name -> Tombstone.key(id)), None)
      assertEquals(after.get(PurgeQ.name -> PurgeQ.key(id)), None)
      missing(reopened, owner, request)
    }
    assertEquals(reopened.mutations.receipt(owner, unrelated), kept)
    assertEquals(reopened.mutations.groups(owner).groups.map(_.id), List(group))
  }}

  test("a lost caller reply and permanent-tombstone replay do not detach newer lives or touch their neighbor") { owned("lost reply") { fixture =>
    val w = new World(fixture, fixture.engine())
    val (id, _) = w.installed()
    val neighbor = w.archive.ingest(owner, revision(identity(), 0, List("m" -> "neighbor"))).sessionId
    val before = image(w.reopen(), id)
    val neighboring = image(w.reopen(), neighbor).lives
    val request = envelope(id)
    val lost = new java.io.IOException("caller lost the reply after commit")
    assert(intercept[java.io.IOException] { purge(w.archive, request, owner); throw lost } eq lost)
    val fresh = w.reopen()
    detached(image(fresh, id), before)
    w.index.write((_, pieces, heads) => { stage(pieces, id, true); stage(heads, id, true) })
    val recreated = image(fresh, id)
    assert(recreated.pieces.record.nonEmpty && recreated.heads.record.nonEmpty)
    assertNotEquals(recreated.pieces.incarnation, before.pieces.incarnation)
    assertNotEquals(recreated.heads.incarnation, before.heads.incarnation)
    val saved = state(fixture)
    assertEquals(purge(fresh, request, owner), response(id, request))
    assert(fresh.mutations.mutate(owner)(_.purge(id)))
    val again = envelope(id)
    assertEquals(purge(fresh, again, owner), response(id, again))
    val reopened = w.reopen()
    assertEquals(image(reopened, id), recreated)
    assertEquals(image(reopened, neighbor).lives, neighboring)
    val after = state(fixture)
    for (kind <- List(Tombstone, PurgeQ)) assertEquals(after(kind.name -> kind.key(id)), saved(kind.name -> kind.key(id)))
    assertEquals(reopened.mutations.receipt(owner, again.requestId), response(id, again))
  }}
}

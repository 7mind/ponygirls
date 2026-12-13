package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{IngestReceipt, IngestRequest}
import chronicle.storage.transfer.{Backend, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Refusal, Reservation, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.{Wire as _, *}
import io.circe.Json
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, ReadView, Row, RuntimeInventory}

private[clickhouse] object ClickHouseTransferSourcesFixture {
  def witness(fixture: ClickHouseFixture): (RuntimeInventory, ExportWitness.Target) = {
    val native = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
    val target = TargetId(native.identity(), native.database, Backend.ClickHouse)
    val now = native.current().get
    val freeze = FreezeId(UUID.randomUUID())
    val digest = Digest.hash(utf8("owned source cut"))
    val header = Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value, Instant.EPOCH,
      Placement.Store, digest, digest, digest, digest)
    native -> ExportWitness.Target(Reservation(Frozen(FreezeRequest(freeze, target, Placement.Store), header), digest),
      NativeHead(target, now.sequence, utf8(now.id)))
  }
  def logical(owner: String, request: IngestRequest, receipt: IngestReceipt, published: Option[UUID] = None,
    dead: Boolean = false): Record.Source = new Record.Source(receipt.sessionId, owner, Uploads.sourceKey(request.source), receipt.revision, published, dead)
  def receipt(owner: String, source: Record.Source, digest: String, result: IngestReceipt): (Record.IngestReceipt, Json) = {
    val body = Wire.encode(IngestReceipt.codecJson, result)
    new Record.IngestReceipt(owner, source.sourceKey, result.requestId, digest, Value.SemanticJson(body)) -> body
  }
}

final class ClickHouseTransferSourcesTest extends munit.FunSuite with ClickHouseContentFixtures with SessionReadsFixtures {
  import ClickHouseTransferSources.*
  import ClickHouseTransferSourcesFixture.*
  import ClickHouseTransferSourcesRead.*
  import ChronicleKinds.{Source as Mapping, *}

  protected def adapter: StoreAdapter = ClickHouseAdapter
  override val munitTimeout = 1.minute // First owned cases: 2.656–16.948 s.
  private val owner = "a"
  private val range = Bounds.Production
  private val digest = Digest.hash(utf8("fixture receipt")).hex
  private def checkRefused(c: Refusal, source: Record.Source)(work: => Any): Unit =
    assertEquals(intercept[TransferFailure](work), TransferFailure(c, Some(Kind.Source), Some(rangeOf(key(source)))))
  private def raw[A](engine: ClickHouseEngine)(f: ReadView => A): A = engine.read(f).unsafeRunSync()
  private def opened(fixture: ClickHouseFixture, engine: ClickHouseEngine, limits: Limits = measured): (Prepared, ExportWitness.Target) = {
    val (native, at) = witness(fixture)
    (raw(engine)(prepareRead(_, native, at, limits)), at)
  }
  private def read(fixture: ClickHouseFixture, engine: ClickHouseEngine): Vector[Record] = {
    val (ready, at) = opened(fixture, engine)
    raw(engine)(ready.page(_, at, Kind.Source, None, range)).records
  }
  private def product(storage: ClickHouseStorage, kind: chronicle.storage.clickhouse.Kind, key: String): Row =
    storage.reading(_.get(kind.name, key)).get
  private def requestHash(ask: IngestRequest): String = Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson, ask)))

  test("an older versioned publication survives a new head and disabled indexing; alien, staged and retired pointers refuse") {
    ClickHouseFixture { fixture =>
      val engine = fixture.engine()
      val storage = started(fixture, engine)
      val base = revision(identity(), 0, List("m" -> "first title"))
      val one = storage.ingest(owner, base)
      val claimed = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300).get
      val generation = publish(store(storage), claimed).generationId.get
      val second = again(base.copy(metadata = base.metadata.copy(title = "different head title")), 1)
      val two = storage.ingest(owner, second)
      storage.accounts.write(_.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice(owner, IndexingChoice.Disable))
      val reopenedEngine = fixture.engine()
      val reopened = started(fixture, reopenedEngine)
      val wanted = logical(owner, second, two, Some(generation))
      assertEquals(reopened.session(owner, one.sessionId).view.generationId, None)
      assertEquals(read(fixture, reopenedEngine).map(encode), Vector(encode(wanted)))
      val src = source(reopened, one.sessionId)
      val original = product(reopened, Gen, GenRow.key(one.sessionId, generation))
      val pin = GenRow.value(original)
      val another = reopened.ingest(owner, revision(identity(), 0, List("other" -> "another source")))
      val alien = UUID.randomUUID()
      reopened.writing(_.put(GenRow.row(pin.copy(source = another.sessionId, id = alien))))
      // Set one repeated pointer coordinate without depending on the case class shape.
      val srcRow = SrcRow.row(src)
      def changePointer(name: String, value: Json): Row = srcRow.copy(body = Wire.parse(srcRow.body).mapObject { fields =>
        fields.add("published", fields("published").get.mapObject(_.add(name, value)))
      }.noSpaces)
      for (changed <- Vector(changePointer("generation", Json.fromString(alien.toString)),
        changePointer("version", Json.fromInt(pin.version.get + 1)))) {
        reopened.writing(_.put(changed))
        checkRefused(Refusal.MissingLink, wanted)(read(fixture, reopenedEngine))
      }
      reopened.writing(_.put(srcRow))
      Vector(pin.copy(published = false), pin.copy(retired = true)).foreach { bad =>
        reopened.writing(_.put(GenRow.row(bad)))
        checkRefused(Refusal.MissingLink, wanted)(read(fixture, reopenedEngine))
      }
      reopened.writing(_.put(original))
      val flat = new Record.Generation(GenerationId(one.sessionId, generation), one.revision, pin.profile, None, 0, false, None, None)
      val own = revisionOf(reopened, one.sessionId, one.revision)
      val head = revisionOf(reopened, one.sessionId, two.revision)
      checkRefused(Refusal.MissingLink, wanted)(publication(wanted, flat, head))
      checkRefused(Refusal.MissingLink, wanted)(publication(wanted, flat.copy(retired = true), own))
      assertEquals(publication(wanted, flat, own).pointer: PublishedGeneration, PublishedGeneration.Flat(generation, one.revision))
    }
  }

  test("the tombstone derives its head from direct and upload receipts before drain, after drain and after reopen") {
    import UploadFixtures.{declaration, header as uploadHeader, part, pi, request as snapshot, send}
    ClickHouseFixture { fixture =>
      val engine = fixture.engine()
      val storage = started(fixture, engine)
      val of = identity()
      val base = uploadHeader(3) ++ pi("m", "s", "user", "base", 1)
      val append = pi("next", "m", "assistant", "only in upload", base.lines.size)
      val direct = snapshot(of, 0, base).copy(requestId = UUID.fromString("f0000000-0000-0000-0000-000000000000"))
      val one = storage.ingest(owner, direct)
      val ask = declaration(of, one.revision, base ++ append, Some(base)).copy(requestId = new UUID(0L, 1L))
      val uploads = storage.uploadStore(UploadPolicy.production)
      val id = uploads.open(owner, ask).uploadId
      send(uploads, owner, id, part(0, append))
      val latest = uploads.commit(owner, id)
      val foreignSource = identity()
      val foreign1 = revision(foreignSource, 0, List("foreign" -> "not erased"))
      storage.ingest("b", foreign1)
      storage.ingest("b", again(foreign1, 1))
      val foreign3 = again(foreign1, 2).copy(requestId = latest.requestId)
      val unrelated = storage.ingest("b", foreign3)
      val dead = logical(owner, direct, latest, dead = true)
      val other = logical("b", foreign3, unrelated)
      val expected = Vector(dead, other).sortBy(key)(using keyOrder).map(encode)
      assert(storage.mutations.mutate(owner)(_.purge(one.sessionId)))
      assertEquals(read(fixture, engine).map(encode), expected)
      storage.maintenance.deletePurged.unsafeRunSync()
      val reopenedEngine = fixture.engine()
      val reopened = started(fixture, reopenedEngine)
      assertEquals(read(fixture, reopenedEngine).map(encode), expected)
      val leftover = ProducerRow.row(owner, dead.session, direct.source)
      reopened.writing(_.put(leftover))
      checkRefused(Refusal.MissingLink, dead)(opened(fixture, reopenedEngine))
      reopened.writing(_.delete(leftover.kind, leftover.key))
      assertEquals(reopened.ingest(owner, direct), one)
      assertEquals(reopened.uploadStore(UploadPolicy.production).commit(owner, id), latest)
      assertEquals(code(reopened.ingest(owner, direct.copy(redacted = !direct.redacted)))._1, "conflict")
      assertEquals(code(reopened.ingest(owner, again(direct, latest.revision)))._1, "gone")
      assertEquals(reopened.session("b", unrelated.sessionId).view.revision, unrelated.revision)

      def proved(row: Record.Source): Receipts = {
        val all = receipts(row, measured)
        val (r1, v1) = receipt(owner, dead, requestHash(direct), one)
        all.add(r1, v1, Vector.empty)
        val digest = Uploads.declarationDigest(Uploads.stored(ask))
        val (r2, v2) = receipt(owner, dead, digest, latest)
        all.add(r2, v2, Vector(product(reopened, Upload, Upload.key(id))))
        all
      }
      val frozen = startCensus(Placement.Store, measured, fixture.limits.answerBytes)
      admitSource(frozen, dead); frozen.owner(owner)
      checkRefused(Refusal.MissingLink, dead)(finishCensus(frozen))
      frozen.dead(proved(dead), fixture.limits); finishCensus(frozen)
      val claimedEarly: Record.Source = dead.copy(revision = one.revision)
      val early = startCensus(Placement.Store, measured, fixture.limits.answerBytes)
      val unsettled = receipts(claimedEarly, measured)
      val (directRecord, directBody) = receipt(owner, dead, requestHash(direct), one)
      unsettled.add(directRecord, directBody, Vector.empty)
      admitSource(early, claimedEarly); early.owner(owner); early.dead(unsettled, fixture.limits)
      val uploadDigest = Uploads.declarationDigest(Uploads.stored(ask))
      val (later, laterBody) = receipt(owner, dead, uploadDigest, latest)
      checkRefused(Refusal.InvalidRecord, claimedEarly)(unsettled.add(later, laterBody, Vector(product(reopened, Upload, Upload.key(id)))))
      val wrong = dead.copy(revision = latest.revision + 1)
      checkRefused(Refusal.ManifestMismatch, wrong)(tombstoneRows(wrong, proved(wrong)))
      checkRefused(Refusal.MissingLink, dead)(tombstoneRows(dead, receipts(dead, measured)))
      checkRefused(Refusal.InvalidRecord, dead)(admitSource(startCensus(Placement.Store, measured, fixture.limits.answerBytes), dead.copy(published = Some(UUID.randomUUID()))))
      val (alien, alienBody) = receipt(owner, dead, digest, unrelated)
      checkRefused(Refusal.InvalidRecord, dead)(receipts(dead, measured).add(alien, alienBody, Vector.empty))
      val receiptKey = ReceiptRow.key(one.sessionId, latest.requestId)
      val existing = product(reopened, Receipt, receiptKey)
      val bogus = Wire.parse(existing.body).mapObject(f => f.add("receipt", Wire.encode(IngestReceipt.codecJson, latest.copy(requestId = UUID.randomUUID()))))
      reopened.writing(_.put(existing.copy(body = bogus.noSpaces)))
      checkRefused(Refusal.InvalidRecord, dead)(read(fixture, reopenedEngine))
    }
  }

  test("builders install a live description at its assigned legacy epoch and a permanent tombstone without a purge request") {
    ClickHouseFixture { initial => ClickHouseFixture { target =>
      val storage = started(initial)
      val of = identity()
      val in = revision(of, 0, List("m" -> "text carrying a timestamp"))
      val original = in.files.head
      val short = original.content.stripSuffix("\n")
      val raw = original.copy(content = short, sha256 = Wire.hash(short))
      val ask = in.copy(files = List(raw), digest = raw.sha256, metadata = in.metadata.copy(title = "head fragment Ω"),
        messages = in.messages.map(_.copy(timestamp = Some("2026-03-05T05:42:00Z"))))
      val donor = storage.ingest(owner, ask)
      assertEquals(store(storage).raw(owner, donor.sessionId, donor.revision).files, ask.files)
      val (engine, wire) = target.recorded()
      val receiver = started(target, engine)
      val got = receiver.ingest(owner, ask)
      val wanted = logical(owner, ask, got)
      val old = revisionOf(receiver, got.sessionId, got.revision)
      val id = RevisionId(got.sessionId, got.revision)
      val envelope = Wire.parse(EpochWriter.envelope(ask))
      val portable = new Record.Revision(id, old.binding, ArchiveOrigin.Legacy(id), Some(ask.digest), Value.SemanticJson(envelope), None, 1, 1)
      val assignedRow = product(receiver, Rev, RevRow.key(got.sessionId, got.revision))
      val assignedHead = assigned(wanted, portable, assignedRow, measured)
      val plan = livePlan(wanted, assignedHead, assignedHead, None, measured)
      val charge = plan.cost(target.limits)
      val semanticBytes = canonicalJson(envelope).size.toLong
      assigned(wanted, portable, assignedRow, measured.copy(envelopeBytes = semanticBytes))
      checkRefused(Refusal.Limit, wanted)(assigned(wanted, portable, assignedRow, measured.copy(envelopeBytes = semanticBytes - 1L)))
      val frozen = startCensus(Placement.Store, measured, target.limits.answerBytes)
      admitSource(frozen, wanted); frozen.owner(owner); frozen.live(plan, target.limits); finishCensus(frozen)
      val another = again(ask.copy(source = identity()), 0)
      val deleted = storage.ingest(owner, another)
      val dead = logical(owner, another, deleted, dead = true)
      val proof = receipts(dead, measured)
      val (r, result) = receipt(owner, dead, requestHash(another), deleted)
      proof.add(r, result, Vector.empty)
      val deadRows = tombstoneRows(dead, proof)
      receiver.writing { view =>
        view.delete(Src.name, Src.key(wanted.session))
        view.delete(SrcBy.name, SrcBy.key(owner, wanted.session))
        view.delete(Producer.name, ProducerRow.row(owner, wanted.session, ask.source).key)
        view.delete(Mapping.name, Mapping.key(owner, wanted.sourceKey))
      }
      val before = wire.requests.size
      receiver.writing { view =>
        val ack = plan.inserts.map { insert =>
          val stage = view.staging.open(insert.table, insert.namespace, insert.source)
          stage.insert(insert.rows)
          ClickHouseTransferKindSeam.Acknowledged(insert.table, insert.namespace, insert.source, view.record(stage))
        }
        plan.control(ack).foreach(view.put)
      }
      val trace = wire.requests.drop(before)
      val insert = trace.filter(ClickHouseFixture.text(_).startsWith(s"INSERT INTO ${ChronicleTables.Fragments.name} "))
      assertEquals(insert.iterator.map(_.body.length.toLong).sum, charge.product.statementBytes)
      val block = trace.find(ClickHouseFixture.named(_) == "block").get
      assertEquals(new String(block.body, java.nio.charset.StandardCharsets.UTF_8).linesIterator.size.toLong, charge.product.versions)
      receiver.writing { view =>
        deadRows.foreach(view.put)
        view.put(ClickHouseTransferArchiveProducts.receiptRow(r, deleted.sessionId, result, Vector.empty, measured.envelopeBytes))
      }
      assertEquals(receiver.session(owner, got.sessionId).metadata, ask.metadata)
      assertEquals(store(receiver).raw(owner, got.sessionId, got.revision).files, ask.files)
      assertEquals(receiver.session(owner, got.sessionId).view.revision, got.revision)
      assertEquals(source(receiver, got.sessionId).epoch, assignedHead.epoch)
      assertEquals(code(receiver.session(owner, dead.session))._1, "not-found")
      assertEquals(receiver.ingest(owner, another), deleted)
      val expected = Vector(wanted, dead).sortBy(key)(using keyOrder).map(encode)
      assertEquals(read(target, target.engine()).map(encode), expected)
      val description = product(receiver, SrcBy, SrcBy.key(owner, got.sessionId))
      val metadataStage = description.columns.s1
      val fragments = staged(target, ChronicleTables.Fragments.name, metadataStage)
      val fragmentBytes = fragments.iterator.map(row => utf8(Json.fromString(row.text("value")).noSpaces).size.toLong).sum
      val bound = measured.copy(fragmentRows = fragments.size, fragmentBytes = fragmentBytes, insertBytes = insert.head.body.length.toLong)
      livePlan(wanted, assignedHead, assignedHead, None, bound).cost(target.limits)
      for (short <- Vector(bound.copy(fragmentRows = fragments.size - 1), bound.copy(fragmentBytes = fragmentBytes - 1L),
        bound.copy(insertBytes = insert.head.body.length.toLong - 1L))) {
        checkRefused(Refusal.Limit, wanted)(livePlan(wanted, assignedHead, assignedHead, None, short).cost(target.limits))
      }
      val (prepared, _) = opened(target, engine)
      val locatorFit = measured.copy(locatorBytes = prepared.locatorBytes, byOwner = 2, sources = 2)
      opened(target, engine, locatorFit)
      val tight = startCensus(Placement.Store, locatorFit, target.limits.answerBytes)
      Vector(wanted, dead).foreach(admitSource(tight, _))
      for (short <- Vector(locatorFit.copy(locatorBytes = locatorFit.locatorBytes - 1L), locatorFit.copy(byOwner = 1))) {
        val tight = startCensus(Placement.Store, short, target.limits.answerBytes)
        admitSource(tight, wanted)
        checkRefused(Refusal.Limit, dead)(admitSource(tight, dead))
        assertEquals(intercept[TransferFailure](opened(target, engine, short)).code, Refusal.Limit)
      }
      receiver.writing { view =>
        val decoy = view.staging.open(ChronicleTables.Fragments, owner, got.sessionId.toString)
        decoy.insert(Vector(Content.fragmentRow(1L, "another value")))
        val actual = view.record(decoy)
        view.put(description.copy(columns = description.columns.copy(s1 = actual)))
      }
      checkRefused(Refusal.InvalidDensity, wanted)(read(target, engine))
    }}
  }

  test("whole-kind coverage detects extra authority and malformed keys outside owned prefixes, even when empty") {
    ClickHouseFixture { fixture =>
      val engine = fixture.engine()
      val storage = started(fixture, engine)
      assertEquals(read(fixture, engine), Vector.empty)
      val id = UUID.randomUUID()
      val orphan = SrcByRow.row(HeadDescription("b", id, 1, 0, None, ""))
      val malformed = Row(Tombstone.name, "Z-not-uuid", "a", Columns.empty)
      val alienReceipt = ReceiptRow.row(digest, IngestReceipt(UUID.randomUUID(), id, 1, UUID.randomUUID()))
      for (bad <- Vector(orphan, malformed, tombstone(id, "c"), alienReceipt)) {
        storage.writing(_.put(bad))
        val e = intercept[TransferFailure](opened(fixture, engine))
        assertEquals(e.code, if (bad == malformed) Refusal.InvalidRecord else Refusal.MissingLink)
        storage.writing(_.delete(bad.kind, bad.key))
      }
      val base = revision(identity(), 0, List("m" -> "one")); val one = storage.ingest(owner, base)
      val next = revision(identity(), 0, List("n" -> "two")); val two = storage.ingest(owner, next)
      val a = logical(owner, base, one); val b = logical(owner, next, two)
      val duplicate = SourceRow.row("z", a.sourceKey, a.session)
      val foreign = ProducerRow.row("b", b.session, next.source)
      for ((bad, code) <- Vector(duplicate -> Refusal.Duplicate, foreign -> Refusal.MissingLink, tombstone(a.session, owner) -> Refusal.MissingLink)) {
        storage.writing(_.put(bad))
        assertEquals(intercept[TransferFailure](opened(fixture, engine)).code, code)
        storage.writing(_.delete(bad.kind, bad.key))
      }
      storage.writing { view =>
        view.put(SourceRow.row(owner, a.sourceKey, b.session)); view.put(SourceRow.row(owner, b.sourceKey, a.session))
      }
      assertEquals(intercept[TransferFailure](opened(fixture, engine)).code, Refusal.MissingLink)
    }
  }

  test("count and byte cuts resume after the last emitted unsigned UUID and refuse relabelling even at EOF") {
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.answered()
      val wireStorage = started(fixture, engine)
      val escaped = "x/%雪"
      val accounts = Vector(owner, escaped, "c")
      val ids = Vector("00000000-0000-0000-0000-000000000001", "7fffffff-0000-0000-0000-000000000000", "80000000-0000-0000-0000-000000000000")
        .map(UUID.fromString)
      wireStorage.writing(_.put(UserRow.row(StoredUser(escaped, escaped, true, false, ""))))
      val wanted = accounts.zip(ids).map { (owner, id) =>
        val r = new Record.Source(id, owner, Digest.hash(utf8(owner + id)).hex, 1, None, true)
        val result = IngestReceipt(UUID.randomUUID(), id, 1, UUID.randomUUID())
        wireStorage.writing { view =>
          view.put(SourceRow.row(owner, r.sourceKey, id)); view.put(tombstone(id, owner)); view.put(ReceiptRow.row(digest, result))
        }
        r
      }
      val (prepared, at) = opened(fixture, engine)
      val other = new ExportWitness.Target(at.reservation.copy(root = Digest.hash(utf8("foreign"))), at.head)
      val byteBound = Bounds(10, encode(wanted.head).size.toLong)
      val first = raw(engine)(prepared.page(_, at, Kind.Source, None, byteBound))
      assertEquals(first.records.map(encode), Vector(encode(wanted.head)))
      val reopenedEngine = fixture.engine()
      val reopened = fixture.storage(reopenedEngine, config)
      val second = raw(reopenedEngine)(prepared.page(_, at, Kind.Source, first.next, Bounds(1, range.bytes)))
      assertEquals(second.records.map(encode), Vector(encode(wanted(1))))
      val last = raw(reopenedEngine)(prepared.page(_, at, Kind.Source, second.next, Bounds(1, range.bytes)))
      assertEquals(last.records.map(encode), Vector(encode(wanted.last)))
      assertEquals(raw(reopenedEngine)(prepared.page(_, at, Kind.Source, last.next, range)).records, Vector.empty)
      assertEquals(intercept[TransferFailure](raw(reopenedEngine)(prepared.page(_, other, Kind.Source, last.next, range))).code, Refusal.TargetChanged)
      val (native, _) = witness(fixture)
      val different = raw(reopenedEngine)(prepareRead(_, native, other, measured))
      assertEquals(intercept[TransferFailure](raw(reopenedEngine)(different.page(_, other, Kind.Source, last.next, range))).code, Refusal.InvalidCursor)
      var cursor = Option.empty[Bytes]
      wanted.foreach { row =>
        cursor = raw(reopenedEngine)(prepared.checkProducts(_, at, cursor, range))
        val named = decodeCursor(new String(cursor.get.toArray, java.nio.charset.StandardCharsets.UTF_8))
        assertEquals(named.position, CursorPosition.Keyset(key(row)))
      }
      assertEquals(raw(reopenedEngine)(prepared.checkProducts(_, at, cursor, range)), None)
      val atLimit = measured.copy(byReceipt = 1)
      val (tight, tightAt) = opened(fixture, engine, atLimit)
      assertEquals(raw(reopenedEngine)(tight.page(_, tightAt, Kind.Source, None, range)).records.map(encode), wanted.map(encode))
      val extra = IngestReceipt(UUID.randomUUID(), wanted.last.session, 2, UUID.randomUUID())
      reopened.writing(_.put(ReceiptRow.row(digest, extra)))
      assertEquals(intercept[TransferFailure](raw(reopenedEngine)(prepared.page(_, at, Kind.Source, last.next, range))).code, Refusal.TargetChanged)
      val (onceMore, now) = opened(fixture, engine, atLimit)
      val before = wire.answers.size
      checkRefused(Refusal.Limit, wanted.last)(raw(engine)(onceMore.page(_, now, Kind.Source, Some(Cursor(Kind.Source, now.snapshot, CursorPosition.Keyset(key(wanted(1))))), range)))
      assert(wire.answers.drop(before).forall(_._2 < 4096L))
    }
  }

  test("a foreign raw unit at the same sequence cannot prepare or resume at EOF") {
    ClickHouseFixture { a => ClickHouseFixture { b =>
      val first = a.engine(); val other = b.engine()
      val onA = started(a, first); val onB = started(b, other)
      onA.ingest(owner, revision(identity(), 0, List("a" -> "database A")))
      onB.ingest(owner, revision(identity(), 0, List("b" -> "database B")))
      val (inventory, at) = witness(a)
      val (_, foreign) = witness(b)
      assertEquals(at.head.generation, foreign.head.generation)
      assertNotEquals(at.head.target, foreign.head.target)
      assertEquals(intercept[TransferFailure](raw(other)(prepareRead(_, inventory, at, measured))).code, Refusal.TargetChanged)
      val prepared = raw(first)(prepareRead(_, inventory, at, measured))
      val last = raw(first)(prepared.page(_, at, Kind.Source, None, Bounds(1, range.bytes))).next
      assert(last.nonEmpty)
      assertEquals(raw(first)(prepared.page(_, at, Kind.Source, last, range)).records, Vector.empty)
      assertEquals(intercept[TransferFailure](raw(other)(prepared.page(_, at, Kind.Source, last, range))).code, Refusal.TargetChanged)
      val tail = raw(first)(prepared.checkProducts(_, at, None, range))
      assert(tail.nonEmpty)
      assertEquals(raw(first)(prepared.checkProducts(_, at, tail, range)), None)
      assertEquals(intercept[TransferFailure](raw(other)(prepared.checkProducts(_, at, tail, range))).code, Refusal.TargetChanged)
    }}
  }

  test("empty frozen census and native preparation agree on the exact answer boundary") {
    ClickHouseFixture { fixture =>
      started(fixture)
      val (native, at) = witness(fixture)
      val fit = minimumAnswerBytes(measured)
      val (good, _) = fixture.configured(_.copy(maxAnswerBytes = fit))
      val (short, _) = fixture.configured(_.copy(maxAnswerBytes = fit - 1L))
      finishCensus(startCensus(Placement.Store, measured, fit))
      val empty = raw(good)(prepareRead(_, native, at, measured))
      assertEquals(raw(good)(empty.page(_, at, Kind.Source, None, range)).records, Vector.empty)
      for (bytes <- Vector(fit - 1L, 16384L)) {
        assertEquals(intercept[TransferFailure](startCensus(Placement.Store, measured, bytes)).code, Refusal.Limit)
      }
      assertEquals(intercept[TransferFailure](raw(short)(prepareRead(_, native, at, measured))).code, Refusal.Limit)
    }
  }

  test("a direct receipt fits its separate exact result and native group budgets, including a long owner") {
    ClickHouseFixture { fixture =>
      val engine = fixture.engine()
      val longOwner = "x" * (8192 + 1)
      val storage = started(fixture, engine)
      val ask = revision(identity(), 0, List("m" -> "receipt"))
      val got = storage.ingest(owner, ask)
      val written = logical(owner, ask, got, dead = true)
      val dead = logical(longOwner, ask, got, dead = true)
      val (r, body) = receipt(longOwner, dead, requestHash(ask), got)
      val native = product(storage, Receipt, ReceiptRow.key(dead.session, got.requestId))
      val wireSize = native.key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong + native.body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
      val exact = measured.copy(byReceipt = 1, receiptBytes = wireSize, envelopeBytes = canonicalJson(body).size.toLong)
      def preflight(limits: Limits): Vector[Row] = {
        val all = startCensus(Placement.Store, limits, fixture.limits.answerBytes)
        admitSource(all, dead); all.owner(longOwner)
        val proof = receipts(dead, limits)
        proof.add(r, body, Vector.empty)
        all.dead(proof, fixture.limits); finishCensus(all)
        tombstoneRows(dead, proof)
      }
      val rows = preflight(exact)
      assert(storage.mutations.mutate(owner)(_.purge(dead.session)))
      storage.maintenance.deletePurged.unsafeRunSync()
      // The receipt came from the live writer. Install a long historical owner in the product key space,
      // without trying to sign that owner in through the separate account-declaration contract.
      storage.writing { view =>
        view.put(UserRow.row(StoredUser(longOwner, "long-source-owner", false, false, "")))
        view.delete(Mapping.name, Mapping.key(owner, written.sourceKey))
        rows.foreach(view.put)
      }
      def readAt(limits: Limits): Vector[Bytes] = {
        val (ready, at) = opened(fixture, engine, limits)
        raw(engine)(ready.page(_, at, Kind.Source, None, range)).records.map(encode)
      }
      assertEquals(readAt(exact), Vector(encode(dead)))
      val over = exact.copy(receiptBytes = wireSize - 1L)
      checkRefused(Refusal.Limit, dead)(preflight(over))
      checkRefused(Refusal.Limit, dead)(readAt(over))
    }
  }

  test("semantic one-over revision and upload dependencies are withheld before the answer") {
    import UploadFixtures.{declaration, header as uploadHeader, part, pi, send}
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.answered()
      val storage = started(fixture, engine)
      val first = revision(identity(), 0, List("m" -> "with large metadata"))
      val wide = first.copy(metadata = first.metadata.copy(title = "a" * 7000))
      val head = storage.ingest(owner, wide)
      def nativeFieldSize(row: Row, field: String): Long =
        utf8(Wire.parse(row.body).hcursor.downField(field).focus.get.noSpaces).size.toLong
      def prove(wanted: Record.Source, fieldBytes: Long): Unit = {
        val exact = measured.copy(envelopeBytes = fieldBytes)
        val (fits, at) = opened(fixture, engine, exact)
        assert(raw(engine)(fits.page(_, at, Kind.Source, None, range)).records.map(encode).contains(encode(wanted)))
        val (over, same) = opened(fixture, engine, exact.copy(envelopeBytes = fieldBytes - 1L))
        val before = wire.answers.size
        checkRefused(Refusal.Limit, wanted)(raw(engine)(over.page(_, same, Kind.Source, None, range)))
        assert(wire.answers.drop(before).forall(_._2 < 4096L))
      }
      prove(logical(owner, wide, head), nativeFieldSize(product(storage, Rev, RevRow.key(head.sessionId, head.revision)), "envelope"))
      assert(storage.mutations.mutate(owner)(_.purge(head.sessionId)))
      storage.maintenance.deletePurged.unsafeRunSync()
      val bytes = uploadHeader(3) ++ pi("m", "s", "user", "upload", 1)
      val open = declaration(identity(), 0, bytes, None).copy(metadata = wide.metadata)
      val uploads = storage.uploadStore(UploadPolicy.production)
      val upload = uploads.open(owner, open).uploadId
      send(uploads, owner, upload, part(0, bytes))
      val done = uploads.commit(owner, upload)
      assert(storage.mutations.mutate(owner)(_.purge(done.sessionId)))
      storage.maintenance.deletePurged.unsafeRunSync()
      val dead = new Record.Source(done.sessionId, owner, Uploads.sourceKey(open.source), done.revision, None, true)
      val retained = product(storage, Upload, Upload.key(upload))
      val declarationBytes = nativeFieldSize(retained, "declaration")
      val digest = Uploads.declarationDigest(Uploads.stored(open))
      val (r, result) = receipt(owner, dead, digest, done)
      def preflight(limits: Limits): Unit = {
        val census = startCensus(Placement.Store, limits, fixture.limits.answerBytes)
        admitSource(census, dead); census.owner(owner)
        val proof = receipts(dead, limits)
        proof.add(r, result, Vector(retained))
        census.dead(proof, fixture.limits)
        finishCensus(census)
      }
      preflight(measured.copy(envelopeBytes = declarationBytes))
      prove(dead, declarationBytes)
      checkRefused(Refusal.Limit, dead)(preflight(measured.copy(envelopeBytes = declarationBytes - 1L)))
    }
  }
}

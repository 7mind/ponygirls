package ponygirls.clickhouse {
  /** Test access to the actual block encoder, at metadata edges a real writer's random UUIDs do not reach. */
  object OwnerFreezeEngineBlock {
    private val worst = Header(Long.MaxValue, Long.MaxValue - 1L, "\u0000" * Rows.MaxId, false, "\u0001" * Rows.MaxId, Rows.Forever, Rows.Forever)
    def width(rows: Vector[Row], most: Int): Long = lineBytes(Rows.block(worst, rows.map(Change.Put.apply), most))
    def lines(rows: Vector[Row], most: Int): Vector[String] =
      new String(Rows.block(worst, rows.map(Change.Put.apply), most), java.nio.charset.StandardCharsets.UTF_8).linesIterator.toVector
    def measure(rows: Vector[Row]): Long = Rows.RowOverheadBytes + rows.iterator.map(row => Rows.measure(Change.Put(row))).sum
    def lineBytes(block: Array[Byte]): Long = {
      val lines = new String(block, java.nio.charset.StandardCharsets.UTF_8).linesIterator.toVector
      val slotDigits = io.circe.parser.parse(lines.head).toOption.get.hcursor.get[Long]("seq").toOption.get.toString.length
      lines.tail.map(_.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong - slotDigits).max
    }
  }
}

package chronicle.storage.clickhouse {
  import cats.effect.unsafe.implicits.global
  import chronicle.{Claim, ClaimedMessages, Fixtures, RevisionBinding, StagedPhase, StorageFailure, StorageFailureClass}
  import chronicle.api.PassageFormat
  import java.util.UUID
  import ponygirls.clickhouse.{ClickHouseEngine, Engines, OwnerFreezeEngineBlock, ReadLimits, RecordingWire, Row, UnitLimits}

  final class ClickHouseOwnerFreezeTest extends munit.FunSuite {
    private val owner = "a/%😀"
    private val profile = "target/\"é😀\\\n"
    private def id(n: Long): UUID = new UUID(0L, n)
    private val source = id(1)
    private def member(ref: MemberRef, revision: Int, epoch: Long, job: UUID, run: UUID): CohortMember =
      CohortMember(ref, revision, profile, epoch, job, run, Some(id(44)), MemberWitness.empty, MemberWitness.empty)
    private def claim(member: CohortMember, fence: Long): Claim = {
      val request = Fixtures.snapshot()
      val messages = ClaimedMessages.decoded(request.messages)
      val binding = RevisionBinding.captured(id(77), member.ref.source, member.revision, request, messages)
      Claim(member.job, member.ref.source, member.revision, fence, member.profile, request, member.ref.owner, member.targetEpoch, member.run, binding, messages)
    }
    private def put(engine: ClickHouseEngine, rows: Iterable[Row]): Unit = engine.write(view => rows.foreach(view.put)).unsafeRunSync()
    private def read[A](engine: ClickHouseEngine, codec: RowCodec[A], row: Row): A =
      engine.read(view => codec.value(view.get(row.kind, row.key).get)).unsafeRunSync()
    private def start(fixture: ClickHouseFixture, limits: UnitLimits): ClickHouseEngine = {
      val engine = fixture.engine(limits)
      engine.createTables(Nil).unsafeRunSync()
      engine
    }
    private def refusal(expected: StorageFailureClass)(work: => Any): Unit = {
      val error = intercept[RuntimeException](work)
      assertEquals(StorageFailure.classOf(error), Some(expected))
    }

    test("native request, latest, member and both access paths coexist under aliased UUIDs, zero epoch and neighboring owners") {
      ClickHouseFixture { fixture =>
        val engine = start(fixture, Engines.Units)
        val high = new UUID(-1L, -1L)
        val first = member(MemberRef(owner, source, source), 1, 0L, source, source)
        val next = member(MemberRef(owner, high, source), 2, 0L, source, high)
        val future = member(MemberRef(owner, id(2), source), 3, Long.MaxValue, source, id(2))
        val neighbors = List(owner + "/", owner + "x", "a%2F/%😀", "\u0085" * Keys.MaxText).map { other =>
          first.copy(ref = first.ref.copy(owner = other))
        }
        val stamp = 31L
        val rebuild = CohortRequest(owner, first.ref.request, RequestFamily.Rebuild, profile, OwnerOperationRows.digest("a"), 4, 9, stamp, 2, 1)
        val mass = rebuild.copy(request = high, family = RequestFamily.MassRetry, selectionHash = OwnerOperationRows.digest("b"),
          acceptedTotal = 1, invalidations = 0, purgedComplete = 0, purgedSuperseded = 0)
        val older = mass.copy(request = id(2), created = stamp - 1L)
        engine.write { view =>
          (List(rebuild, mass, older) ++ neighbors.map(other => rebuild.copy(owner = other.ref.owner))).foreach { request =>
            view.put(CohortRequestRow.row(request))
            CohortRows.putLatest(view, request.owner, LatestRequest(request.created, request.request))
          }
          CohortRows.putLatest(view, owner, LatestRequest(rebuild.created, rebuild.request))
          (List(first, next, future) ++ neighbors).foreach(m => CohortRows.memberRows(m).foreach(view.put))
        }.unsafeRunSync()
        engine.read { view =>
          assertEquals(CohortRows.request(view, owner, source), Some(rebuild))
          assertEquals(CohortRows.request(view, owner, high), Some(mass))
          assertEquals(CohortRows.latest(view, owner), Some(LatestRequest(stamp, high)))
          assertEquals(LatestRequestRow.value(view.get(LatestRequestRow.kind.name, LatestRequestRow.kind.key(owner)).get), owner -> LatestRequest(stamp, high))
          val run = RunMemberLink(source, source, first.ref)
          val targeted = SourceMemberLink(first.ref, OwnerOperationRows.digest(profile), 0L)
          def stored(row: Row): Row = view.get(row.kind, row.key).get
          assertEquals(RunMemberLinkRow.value(stored(RunMemberLinkRow.row(run))), run)
          assertEquals(SourceMemberLinkRow.value(stored(SourceMemberLinkRow.row(targeted))), targeted)
          val sameRun = claim(first, 9L)
          assertEquals(CohortRows.byRun(view, sameRun.owner, sameRun.jobId, sameRun.runId), Some(first))
          assert(first.matchesCompletion(sameRun))
          assert(!first.matchesCompletion(sameRun.copy(targetEpoch = 2L))) // switched away and back; exact reuse still isolated
          assert(!first.matchesCompletion(sameRun.copy(profile = "other")))
          assert(!first.matchesCompletion(sameRun.copy(revision = 2)))
          assert(!first.matchesCompletion(sameRun.copy(sessionId = id(8))))
          assertEquals(CohortRows.byRun(view, owner, future.job, future.run), Some(future))
          assertEquals(CohortRows.byRequest(view, owner, source).toList, List(first))
          assertEquals(CohortRows.atTarget(view, owner, source, profile, 0L, 2).toList, List(first, next))
          assertEquals(CohortRows.atTarget(view, owner, source, profile, 0L, 1).toList, List(first))
          assertEquals(CohortRows.atTarget(view, owner, source, profile, Long.MaxValue, Int.MaxValue).toList, List(future))
          assertEquals(CohortRows.atTarget(view, owner, source, profile + "x", 0L, Int.MaxValue).toList, Nil)
          assertEquals(CohortRows.bySource(view, owner, source).toList, List(first, next, future))
          neighbors.foreach { other =>
            assertEquals(CohortRows.byRun(view, other.ref.owner, source, source), Some(other))
            assertEquals(CohortRows.bySource(view, other.ref.owner, source).toList, List(other))
          }
        }.unsafeRunSync()
      }
    }

    test("request traversal pages in key order without live heads; dangling and mismatched links are faults") {
      ClickHouseFixture { fixture =>
        val engine = start(fixture, Engines.Units)
        val members = Vector.tabulate(ReadLimits.MaxKeys + 1)(i => member(MemberRef(owner, id(8), id(1000 + i.toLong)), 1, 0L, id(i), id(1)))
        put(engine, members.reverse.flatMap(CohortRows.memberRows))
        assertEquals(engine.read(view => CohortRows.byRequest(view, owner, id(8)).toVector).unsafeRunSync(), members)
        val head = members.head
        val canonical = CohortMemberRow.row(head)
        engine.write(_.delete(canonical.kind, canonical.key)).unsafeRunSync()
        refusal(StorageFailureClass.Fault)(engine.read(view => CohortRows.byRun(view, owner, head.job, head.run)).unsafeRunSync())
        put(engine, Vector(CohortMemberRow.row(head.copy(targetEpoch = 1L))))
        refusal(StorageFailureClass.Fault)(engine.read(view => CohortRows.bySource(view, owner, head.ref.source).next()).unsafeRunSync())
      }
    }

    test("publishing and retiring tickets and both member witnesses survive a native rewrite independently") {
      ClickHouseFixture { fixture =>
        val engine = start(fixture, Engines.Units)
        val a = TicketWitness(id(30), id(31))
        val b = TicketWitness(id(32), id(33))
        val witnessMember = member(MemberRef(owner, id(11), source), 2, 0L, id(4), id(12)).copy(
          completion = MemberWitness(Some(id(20)), Some(a)), retirement = MemberWitness(Some(id(21)), Some(b)))
        val binding = PrepareBinding(a, OwnerOperationRows.digest("claim"), OwnerOperationRows.digest("staging"), OwnerOperationRows.digest("set"))
        val guard = RetirementGuard(source, binding)
        val ticket = RetirementTicket(source, binding)
        val pin = PinRetirementMarker(source, id(9), a)
        val original = StoredGeneration(source, a.root, 2, profile, PassageFormat.ContextAwareProblems.toString, a.root, Some(0), witnessMember.run,
          witnessMember.job, None, 1, 2, None, retired = false, published = true, publishedBy = Some(a.ticket), pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)
        val retired = original.copy(retired = true, retiredBy = Some(b.ticket), passages = 0, pieces = 0)
        val rows = Vector(PinRetirementRow.row(pin), RetirementGuardRow.row(guard), RetirementTicketRow.row(ticket), GenRow.row(original)) ++
          CohortRows.memberRows(witnessMember)
        put(engine, rows)
        assertEquals(read(engine, PinRetirementRow, rows(0)), pin)
        assertEquals(read(engine, RetirementGuardRow, rows(1)), guard)
        assertEquals(read(engine, RetirementTicketRow, rows(2)), ticket)
        assertEquals(read(engine, CohortMemberRow, CohortMemberRow.row(witnessMember)), witnessMember)
        assertEquals(read(engine, GenRow, rows(3)), original)
        put(engine, Vector(GenRow.row(retired)))
        val found = read(engine, GenRow, rows(3))
        assertEquals(found, retired)
        assert(found.activates(a))
        assert(!found.activates(TicketWitness(a.root, b.ticket)))
        assert(!found.copy(published = false).activates(a))
        assert(!found.copy(version = Some(1)).activates(a))
      }
    }

    test("prepare digests fence changed authority, staging and obligations without growing the encoded draft") {
      val first = member(MemberRef(owner, id(11), source), 2, 0L, id(4), id(12))
      val second = first.copy(ref = first.ref.copy(request = id(24)), run = id(25), revision = 1)
      val active = claim(first, 9L)
      val witness = TicketWitness(id(30), id(31))
      val staged = StoredStaging(first.job, first.run, witness.root, source, witness.root, None, 0, StagedPhase.Pieces, 9, None,
        invalid = false, Map.empty, Vector.empty, Vector.empty, 4, described = true, abandoned = false, 0)
      val pins = Set(id(8), id(9))
      val complete = MemberObligation(first, complete = true, retire = false)
      val retire = MemberObligation(first, complete = false, retire = true)
      val earlier = MemberObligation(second, complete = false, retire = true)
      val obligations = Vector(complete, earlier, retire)
      val binding = PrepareBinding.bound(witness, active, staged, pins, obligations)
      val draft = PrepareDraft(source, binding, pins, obligations)
      val combined = MemberObligation.distinct(obligations)
      val installed = combined.map(m => m.copy(member = CohortMemberRow.value(m.prepared(witness))))
      assertEquals(PrepareBinding.bound(witness, active, staged, pins.toVector.reverse.toSet, installed.reverse), binding)
      assertEquals(draft.rows.toVector, PrepareDraft(source, binding, pins, combined).rows.toVector)
      assert(!PrepareBudget.needsPrepare(Set.empty, Vector(complete, retire), Some(first.ref)))
      assert(PrepareBudget.needsPrepare(Set.empty, Vector(earlier), Some(first.ref)))
      assert(PrepareBudget.needsPrepare(pins, Vector.empty, Some(first.ref)))
      val fence = PrepareBinding.bound(witness, active.copy(fence = 10L), staged, pins, obligations)
      val stages = PrepareBinding.bound(witness, active, staged.copy(step = 10, rewritten = Vector(1, 2, 3)), pins, obligations)
      val set = PrepareBinding.bound(witness, active, staged, pins - id(9) + id(10), obligations)
      val treatments = PrepareBinding.bound(witness, active, staged, pins, Vector(complete, earlier))
      assertEquals(Set(binding, fence, stages, set, treatments).size, 5)
      val cost = PrepareBudget.measure(draft)
      List(fence, stages, set, PrepareBinding.sizing).foreach(changed => assertEquals(PrepareBudget.measure(draft.copy(binding = changed)), cost))
    }

    private def escapedDraft(): PrepareDraft = {
      val held = member(MemberRef("esc/%\"\\\u0000\u0085😺" * 12, id(4), source), Int.MaxValue, Long.MaxValue, id(12), id(13))
        .copy(profile = profile * 40)
      PrepareDraft(source, PrepareBinding.sizing, Set(id(8), id(9)), Vector(MemberObligation(held, complete = true, retire = true)))
    }
    private def blockState(engine: ClickHouseEngine, rows: Vector[Row]): (Long, Vector[Option[Row]]) =
      engine.read(view => view.head -> rows.map(row => view.get(row.kind, row.key))).unsafeRunSync()

    private def exactFit(byRows: Boolean): Unit = ClickHouseFixture { fixture =>
      val draft = escapedDraft()
      val rows = draft.rows.toVector
      val cost = PrepareBudget.measure(draft)
      val nativeBytes = OwnerFreezeEngineBlock.measure(rows)
      assertEquals(cost.rows, rows.size.toLong + 1L)
      assertEquals(cost.bytes, nativeBytes)
      val fit = if (byRows) Engines.Units.copy(rows = rows.size + 1) else Engines.Units.copy(bytes = nativeBytes)
      val short = if (byRows) fit.copy(rows = fit.rows - 1) else fit.copy(bytes = fit.bytes - 1L)
      val observer = start(fixture, fit)
      val small = fixture.engine(short)
      val before = blockState(observer, rows)
      refusal(StorageFailureClass.UnitTooLarge)(small.write { view =>
        PrepareBudget.requireFits(short, draft)
        rows.foreach(view.put)
      }.unsafeRunSync())
      assertEquals(blockState(observer, rows), before)
      refusal(StorageFailureClass.UnitTooLarge)(put(small, rows)) // same block without preflight
      assertEquals(blockState(observer, rows), before)
      observer.write { view =>
        PrepareBudget.requireFits(fit, draft)
        rows.foreach(view.put)
      }.unsafeRunSync()
      assertEquals(blockState(observer, rows)._2, rows.map(Some(_)))
    }
    test("exact prepare row fit commits, and one version short is refused whole")(exactFit(byRows = true))
    test("exact prepare measured-byte fit commits, and one byte short is refused whole")(exactFit(byRows = false))

    test("the escaped JSON ceiling covers the actual encoder at the worst header; the executing engine independently refuses a short line") {
      import java.util.Locale
      val onePin = PrepareDraft(source, PrepareBinding.sizing, Set(id(8)), Vector.empty)
      val onePinRows = onePin.rows.toVector
      val onePinLimits = Engines.Units.copy(rowJson = PrepareBudget.measure(onePin).rowJsonBytes.toInt)
      val original = Locale.getDefault(Locale.Category.FORMAT)
      try {
        Locale.setDefault(Locale.Category.FORMAT, Locale.ROOT)
        val asciiWidth = OwnerFreezeEngineBlock.width(onePinRows, UnitLimits.MaxRowJson)
        val asciiLines = OwnerFreezeEngineBlock.lines(onePinRows, UnitLimits.MaxRowJson)
        List("ar-EG-u-nu-arab", "th-TH-u-nu-thai").foreach { tag =>
          Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag(tag))
          val localizedWidth = OwnerFreezeEngineBlock.width(onePinRows, UnitLimits.MaxRowJson)
          assertEquals(OwnerFreezeEngineBlock.lines(onePinRows, UnitLimits.MaxRowJson), asciiLines)
          assertEquals(localizedWidth, asciiWidth)
          PrepareBudget.requireFits(onePinLimits, onePin)
          assertEquals(OwnerFreezeEngineBlock.width(onePinRows, onePinLimits.rowJson), localizedWidth)
        }
      } finally Locale.setDefault(Locale.Category.FORMAT, original)
      ClickHouseFixture { fixture =>
        val draft = escapedDraft()
        val rows = draft.rows.toVector
        val worst = OwnerFreezeEngineBlock.width(rows, UnitLimits.MaxRowJson)
        val ceiling = PrepareBudget.measure(draft).rowJsonBytes
        assert(ceiling >= worst)
        refusal(StorageFailureClass.UnitTooLarge)(OwnerFreezeEngineBlock.width(rows, worst.toInt - 1))
        assertEquals(OwnerFreezeEngineBlock.width(rows, worst.toInt), worst)
        val fit = Engines.Units.copy(rowJson = ceiling.toInt)
        val wire = new RecordingWire(fixture.db.wire())
        val engine = fixture.over(_ => wire, fit)
        val before = blockState(engine, rows)
        val preflightShort = fit.copy(rowJson = fit.rowJson - 1)
        refusal(StorageFailureClass.UnitTooLarge)(PrepareBudget.requireFits(preflightShort, draft))
        assertEquals(blockState(engine, rows), before)
        engine.write { view =>
          PrepareBudget.requireFits(fit, draft)
          rows.foreach(view.put)
        }.unsafeRunSync()
        val observed = OwnerFreezeEngineBlock.lineBytes(wire.commits.last.body)
        assert(observed < worst)
        val actualFit = fixture.engine(fit.copy(rowJson = observed.toInt))
        val actualShort = fixture.engine(fit.copy(rowJson = observed.toInt - 1))
        val published = blockState(engine, rows)
        refusal(StorageFailureClass.UnitTooLarge)(put(actualShort, rows))
        assertEquals(blockState(engine, rows), published)
        put(actualFit, rows)
        assert(blockState(engine, rows)._1 > published._1)
      }
    }
  }
}

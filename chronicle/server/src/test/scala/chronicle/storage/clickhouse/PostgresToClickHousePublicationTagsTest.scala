package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ClaimScope, LargeJobs, PassageStorage, PostgresArchive, PostgresSearch, PostgresTransferFence, PostgresTransferPreparation, PublicationRules, ReadBudget, Sql, StagedPhase}
import chronicle.api.{PassageFormat, SearchFilter}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ponygirls.clickhouse.{EngineConfig, Engines, Fault, FaultProxy}

final class PostgresToClickHousePublicationTagsTest extends munit.FunSuite {
  private val recoveryCase = "real frozen parents and tag facts survive first-count interruption, reopen and independent verification"
  // Set by the coordinator (owner decisions Q600 and Q626): on 13 December 2026 the case completed in 305.417 s at host
  // load 34.94 to 42.78 (155.9 s validating and promoting, 94.4 s reading back and verifying, 32.2 s admitting and
  // copying); three times that, rounded up to 15 s. The other cases keep the leg's bound.
  private val caseBounds = Map(recoveryCase -> 930.seconds)
  @volatile private var runningCase = Option.empty[String]
  override def munitTimeout: Duration = runningCase.flatMap(caseBounds.get).getOrElse(ClickHouseAdapter.LegBound)
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("the bound of the running tags case", test => test.withBody { () =>
      runningCase = Some(test.name)
      try test.body() finally runningCase = None
    })
  private val os = ManagementFactory.getOperatingSystemMXBean
  private var caseLoad = 0.0
  override def beforeEach(context: munit.BeforeEach): Unit = {
    super.beforeEach(context)
    caseLoad = os.getSystemLoadAverage
  }
  override def afterEach(context: munit.AfterEach): Unit = try {
    println(f"tag pair '${context.test.name}': load $caseLoad%.2f -> ${os.getSystemLoadAverage}%.2f (1 min)")
  } finally super.afterEach(context)

  private def elapsed(label: String, start: FiniteDuration, end: FiniteDuration): IO[Unit] =
    IO(println(f"tag recovery $label: ${(end - start).toMillis / 1000.0}%.3f s"))

  import ClickHouseTransferPublicationTagsScenario.*
  private val registry = ClickHouseTransferRegistry.kinds
  private val tags = ClickHouseTransferPublicationTagsFacts.kinds
  private val all = Logical.values.iterator.filterNot(k => k.family == Family.Search && k != Logical.ValueBlock).toVector.sortBy(_.id)
  private def folder: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-tags-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def prepared(read: PostgresTransferPreparation, kinds: Set[Logical]): StoreExport = new StoreExport {
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(new ExportView {
      val witness: ExportWitness = ExportWitness.Source(read.frozen)
      def requireUnchanged = read.requireUnchanged
      def validateClosure = read.requireUnchanged
      def fileWindow(file: FileId, offset: Long, length: Int) = read.fileWindow(file, offset, length)
      def page(k: Logical, after: Option[Cursor]): IO[Page] =
        if (!kinds(k)) IO.pure(Page(Vector.empty, None))
        else read.page(k, after, bounds)
    })
  }
  private def captured(source: StoreExport, kinds: Vector[Logical], frozen: Frozen): IO[Slice] = source.exporting(Wide) { view =>
    def drain(k: Logical, a: Option[Cursor], seen: Int): IO[Vector[Record]] = {
      require(seen < 128)
      view.page(k, a).flatMap { p =>
        p.check(k, a, view.witness.snapshot, Wide)
        p.next.fold(IO.pure(p.records))(c => drain(k, Some(c), seen + 1).map(p.records ++ _))
      }
    }
    for {
      rows <- kinds.traverse(k => drain(k, None, 0).map(k -> _)).map(_.toMap)
      m <- ExportView.scan(view, Wide)
    } yield Slice(source, m, Reservation(frozen, m.root), rows)
  }
  private def attempt(target: StoreImport, slice: Slice, bounds: Bounds = Wide): IO[TransferFailure] = slice.source.exporting(bounds) { view =>
    target.preflight(slice.reservation, slice.manifest, view).attempt.map {
      case Left(e: TransferFailure) => e
      case Left(e) => throw e
      case Right(_) => fail("the invalid frozen slice was admitted")
    }
  }
  private def disk(f: ClickHouseFixture): Long = f.db.rows(
    "SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database = currentDatabase() AND active").head.whole("bytes")
  private def charges(f: ClickHouseFixture): IO[String] = f.engine().read { view =>
    import ClickHouseTransferRows.{given, *}
    val priced = unpack[Map[String, Peak]](lookup(view, State, Capacity).body)
    val step = priced.maxBy(_._2.bytes)
    val read = priced.maxBy(_._2.readBytes)
    s"frozen charges: ${step._1} ${step._2.bytes} bytes/step, ${read._1} ${read._2.readBytes} bytes/restored read"
  }

  test(recoveryCase) {
    postgres { config => started(config) { db =>
      val pg = new PostgresArchive(db, config)
      val written = write(pg, config)
      val old = written.root.generationId.get; val fresh = written.child.generationId.get
      val pgPin = pg.passages("a", written.session, 0, 10, Some(written.root)).passages
      val pieces = pg.pageChunks("a", written.session, 0, 20, Some(written.child)).chunks
      val earlierPieces = pg.pageChunks("a", written.session, 0, 20, Some(written.root)).chunks
      val overlap = pieces.map(_.id).toSet.intersect(earlierPieces.map(_.id).toSet)
      assert(overlap.nonEmpty && overlap.size < pieces.size)
      val oldMetadata = pg.readSession("a", written.session, Some(written.root)).session.metadata
      val newMetadata = pg.readSession("a", written.session, Some(written.child)).session.metadata
      assertNotEquals(oldMetadata, newMetadata)
      val q = chronicle.TagSearchQuery("", SearchFilter(None, None, None, None, Nil), None, 100, chronicle.SessionScope.none)
      val pgTags = new PostgresSearch(db, pg, config).tags("a", q, ReadBudget.unrestricted)
      val expectedCounts = pieces.flatMap(_.tags.distinct).groupMapReduce(identity)(_ => 1L)(_ + _)
      assert(pieces.exists(_.tags.contains(replacement)) && !expectedCounts.contains(earlier))
      val input = inputs(config, db); val binding = input.binding
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def enter(of: EngineConfig) = ClickHouseTransferSliceOpen.resource(of, input.declaration, binding.placement, binding.accountKeyIdentity,
          binding.adoption, binding.policy, Wide)
        val fence = new PostgresTransferFence(db, binding)
        val setup = for {
          root <- folder
          empty <- Resource.eval(enter(cfg).use(pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, root, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield read
        setup.use { read => for {
          preparing <- IO.monotonic
          _ <- read.prepareForSeal(Wide, Single)
          original <- captured(prepared(read, all.toSet), all, read.frozen)
          missing <- captured(prepared(read, all.toSet - Logical.PublicationTag), all, read.frozen)
          _ <- enter(cfg).use { t => for {
            before <- pristine(t)
            e <- attempt(t, missing)
            after <- pristine(t)
            _ <- IO {
              assertEquals((e.code, e.kind), (Refusal.ManifestMismatch, Some(Logical.PublicationTag)))
              assert(e.range.exists(r => Set(old, fresh).exists(id => rangeOf(Key(Logical.PublicationTag, Vector(Part.Id(id)))) == r)))
              assertEquals(after, before)
            }
          } yield () }
          _ <- IO {
            val memberships = original.rows(Logical.PublicationTag).collect { case t: Record.PublicationTag => t.generation -> t.tag }.toSet
            assert(memberships(old -> passageOnly) && !memberships(fresh -> passageOnly) && !memberships(fresh -> replacement))
            assert(!memberships.exists(_._2 == metadataOnly))
            assertEquals(original.rows(Logical.LineageTag).collect { case t: Record.LineageTag => t.tag -> t.pieces }.toMap, expectedCounts)
            assertEquals(original.rows(Logical.Piece).collect { case p: Record.Piece => p.id.origin -> p.id.id }.toSet,
              original.rows(Logical.PieceLink).collect { case l: Record.PieceLink => l.origin -> l.id }.toSet)
            assertEquals(original.rows(Logical.Job).collect { case j: Record.Job if j.state == JobState.Complete => j.revision.revision }.toSet,
              Set(written.root.revision, written.child.revision))
          }
          started <- IO.monotonic
          _ <- elapsed("source preparation and missing-membership refusal", preparing, started)
          staged <- enter(cfg).use(copy(_, original, Wide))
          afterCopy <- IO.monotonic
          _ <- elapsed("admission, reservation and copy", started, afterCopy)
          charge <- charges(f)
          afterFault <- Resource.fromAutoCloseable(IO(new FaultProxy(f.db.server.uri))).use { proxy =>
            val routed = cfg.copy(endpoint = cfg.endpoint.copy(uri = proxy.uri))
            enter(routed).use(target => IO.blocking {
              def firstCount(call: ponygirls.clickhouse.WireCall): Boolean =
                call.parameter("query").exists(_.startsWith("INSERT INTO control ")) &&
                  call.text.contains(s"\"kind\":\"${ChronicleKinds.LTag.name}\"")
              proxy.arm(firstCount, Fault.DropAnswer(() => ()))
              var at = staged
              var longest = (staged.sequence, 0L)
              while (proxy.unused != 0 && at.phase != Phase.Ready) {
                val start = System.nanoTime()
                val out = target.fill(original.reservation, at, Wide).attempt.unsafeRunSync()
                val nanos = System.nanoTime() - start
                if (nanos > longest._2) longest = at.sequence -> nanos
                out match {
                  case Right(entry) if proxy.unused != 0 => at = entry.next
                  case Right(_) => ()
                  case Left(e: TransferFailure) if e.code == Refusal.Interrupted && proxy.unused == 0 => ()
                  case Left(e) => throw e
                }
              }
              assertEquals(proxy.unused, 0)
              println(f"tag recovery slowest maintenance call before reopen: sequence ${longest._1.value}, ${longest._2 / 1e9}%.3f s")
              import ClickHouseTransferRows.{given, *}
              val journal = proxy.calls.find(firstCount).get.text.linesIterator
                .map(line => io.circe.parser.parse(line).toOption.get.hcursor)
                .find(_.get[String]("kind").contains(Journal)).get
              assertEquals(journal.get[String]("key").toOption, Some(slot(at.sequence)))
              at -> unpack[Receipt](journal.get[String]("body").toOption.get)
            })
          }
          interrupted <- IO(disk(f))
          (requested, sent) = afterFault
          _ <- enter(cfg).use { target => for {
            saved <- target.committed(original.reservation, requested.sequence)
            _ <- IO {
              val entry = saved.getOrElse(fail("the first count had no committed receipt"))
              val evidence = entry.evidence.asInstanceOf[CommitEvidence.ClickHouse]
              assertEquals((entry.expected, entry.next, entry.digest, evidence.stages), (requested, sent.next, sent.digest, sent.stages))
              println(s"tag recovery: sequence ${requested.sequence.value}, charged ${evidence.cost.chargedBytes} bytes")
            }
            replay <- target.fill(original.reservation, requested, Wide)
            _ <- IO(assertEquals(Some(replay), saved))
            _ <- fill(target, original.reservation, Wide, replay.next)
          } yield () }
          ready <- IO(disk(f))
          afterFill <- IO.monotonic
          _ <- elapsed("validate/promote through Ready", afterCopy, afterFill)
          first <- enter(cfg).use(_.exporting(Single)(_.page(Logical.LineageTag, None)))
          _ <- IO(assert(first.next.nonEmpty))
          second <- enter(cfg).use(_.exporting(Single)(_.page(Logical.LineageTag, first.next)))
          _ <- IO(assertEquals(first.records ++ second.records, original.rows(Logical.LineageTag).take(2)))
          proof <- enter(cfg).use(verify(_, original, Single))
          verifiedAt <- IO.monotonic
          _ <- elapsed("readback and verify", afterFill, verifiedAt)
          _ <- enter(cfg).use { target => for {
            p <- target.standing(Some(original.reservation.id))
            _ <- IO(assertEquals(p, TargetStanding.Verified(proof)))
            _ <- target.complete(proof, Retirement(original.reservation, proof, UUID.randomUUID()), None)
          } yield () }
          _ <- IO {
            val n = original.rows.valuesIterator.map(_.size).sum
            val keys = original.rows(Logical.RecordKey).size
            val raw = original.rows(Logical.File).collect { case f: Record.File => f.length.length }.sum
            println(s"tags archive: $keys keyed rows, $raw raw bytes, ${original.rows(Logical.PieceLink).size} real piece links; $charge")
            val count = tags.iterator.map(original.rows(_).size).sum
            val stageSeconds = (afterCopy - started).toMillis / 1000.0
            val fillSeconds = (afterFill - afterCopy).toMillis / 1000.0
            println(f"publication tag pair: $count%d tag facts among $n%d records, stage ${n / stageSeconds}%.2f rows/s, validate/promote ${n / fillSeconds}%.2f rows/s; sampled active scratch+products ${interrupted.max(ready)}%d bytes")
          }
        } yield () }.unsafeRunSync()
        val product = f.storage(f.engine(), config)
        assertEquals(product.passages("a", written.session, 0, 10, Some(written.root)).passages, pgPin)
        assertEquals(product.readSession("a", written.session, Some(written.root)).session.metadata, oldMetadata)
        assertEquals(product.readSession("a", written.session, Some(written.child)).session.metadata, newMetadata)
        assertEquals(product.pageChunks("a", written.session, 0, 20, Some(written.child)).chunks, pieces)
        val found = product.tags("a", q, ReadBudget.unrestricted)
        assertEquals(found.map(_.value).toSet, expectedCounts.keySet + metadataOnly)
        assertEquals(found, pgTags)
        // A later ordinary fold is allowed to change these counts; transfer did not simulate the fold.
        val next = UUID.randomUUID()
        product.writing(v => TagCounts.change(v, next, List(List("after-cutover")), List(List(replacement))))
        product.writing { v =>
          val pending = TagCounts.all(v, ChronicleKinds.GCount, next)
          assertEquals(pending.map((_, t, n) => t -> n).toMap, Map("after-cutover" -> 1L, replacement -> -1L))
          TagCounts.fold(v, old, 2, pending)
          assertEquals(TagCounts.all(v, ChronicleKinds.GCount, next), Vector.empty)
        }
      }
    } }
  }

  test("tag coverage reaches Ready when unrelated revision frames exceed a whole restored unit") {
    postgres { config => started(config) { db =>
      val pg = new PostgresArchive(db, config)
      val written = write(pg, config)
      val tailRevisions = 6
      val field = "a" * 7000
      val previous = written.inputs.metadata
      val description = previous.copy(title = field, project = Some(field), workdir = Some(field), gitRemote = Some(field),
        gitBranch = Some(field), gitCommit = Some(field), model = Some(field))
      // New descriptors do not need new keyed raw records. This keeps the Archive row limit from
      // masking the narrow byte-budget obstruction even though each revision is independently written.
      for (i <- 0 until tailRevisions) {
        pg.ingest("a", written.inputs.copy(requestId = UUID.randomUUID(), expectedRevision = written.child.revision + i,
          metadata = description))
      }
      val limits = Bounds(4, 256L * 1024)
      val input = inputs(config, db); val binding = input.binding
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        val default = ClickHouseTransferSliceOpen.resource(cfg, input.declaration, binding.placement, binding.accountKeyIdentity,
          binding.adoption, binding.policy, limits)
        val fence = new PostgresTransferFence(db, binding)
        (for {
          root <- folder
          empty <- Resource.eval(default.use(pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, root, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield read).use { read => for {
          _ <- read.prepareForSeal(Wide, Single)
          joined <- captured(prepared(read, all.toSet), all, read.frozen)
          _ <- default.use { t => for {
            before <- pristine(t)
            e <- attempt(t, joined, limits)
            after <- pristine(t)
            _ <- IO {
              assertEquals((e.code, e.kind), (Refusal.Limit, Some(Logical.Revision)))
              assertEquals(after, before)
              println(s"real Archive at ${limits.bytes} bytes: ${e.code} / ${e.kind} / ${e.range}, inventory unchanged")
            }
          } yield () }
          narrow = Authority.toSet ++ registry ++ ClickHouseTransferPublicationTagsParents.archiveKinds ++
            ClickHouseTransferPublicationTagsParents.publicationKinds ++ tags
          slice <- captured(prepared(read, narrow), narrow.toVector.sortBy(_.id), read.frozen)
          _ <- IO {
            val linked = slice.rows(Logical.Generation).collect { case g: Record.Generation => g.revision }.toSet
            assertEquals(linked, Set(written.root.revision, written.child.revision))
            val unused = slice.rows(Logical.Revision).collect {
              case r: Record.Revision if !linked(r.id.revision) => r.envelope match {
                case Value.SemanticJson(j) => utf8(j.noSpaces).size.toLong
                case _ => fail("the unused revision envelope was not inline")
              }
            }
            val frames = slice.rows(Logical.Revision).collect {
              case r: Record.Revision if !linked(r.id.revision) => ClickHouseTransferPublicationTagsParents.frameBytes(r, slice.reservation.binding)
            }
            assertEquals(unused.size, tailRevisions)
            assert(unused.forall(_ < limits.bytes) && unused.sum > limits.bytes)
            assert(frames.forall(_ < limits.bytes) && frames.sum > limits.bytes)
            println(s"tag coverage: ${unused.size} unworked envelopes ${unused.sum} bytes, restored frames ${frames.max} max / ${frames.sum} total, unit ${limits.bytes} bytes")
            assert(slice.rows(Logical.PublicationTag).nonEmpty && slice.rows(Logical.LineageTag).nonEmpty)
          }
          parents = (ClickHouseTransferPublicationTagsParents.archiveKinds ++ ClickHouseTransferPublicationTagsParents.publicationKinds).toVector.flatMap(slice.rows)
          entrance = ClickHouseTransferPublicationTagsParents.entrance(f, cfg, input.declaration, binding, limits, parents)
          staged <- entrance.use(copy(_, slice, limits))
          _ <- entrance.use { t =>
            fill(t, slice.reservation, limits, staged) *> t.standing(Some(slice.reservation.id)).map {
              case TargetStanding.Reserved(_, progress) => assertEquals(progress.phase, Phase.Ready)
              case other => fail(s"unexpected standing: ${other.getClass.getSimpleName}")
            }
          }
        } yield () }.unsafeRunSync()
      }
    } }
  }

  test("a real prepared frozen flat-stage delta, including zero, is not applied history") {
    postgres { config => started(config) { db =>
      val pg = new PostgresArchive(db, config)
      val queued = pg.ingest("a", chronicle.Fixtures.snapshot())
      val claim = pg.claim(db.profiles.knownProfiles, ClaimScope.Owner("a"), 60, LargeJobs.Admitted).get
      assertEquals(claim.jobId, queued.jobId)
      val gen = UUID.randomUUID()
      db.transaction { c =>
        Sql.exec(c, "INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,?,0,?)",
          gen, claim.sessionId, claim.revision, claim.profile, PassageFormat.ContextAwareProblems.toString, claim.runId)
        Sql.exec(c, "INSERT INTO ch_staged_generations(generation,job_id,run_id,phase,resume) VALUES(?,?,?,'Pieces',jsonb_build_object('step',2))", gen, claim.jobId, claim.runId)
        Sql.exec(c, "INSERT INTO ch_lineage_tag_deltas(generation,tag,delta) VALUES (?,'a-zero',0),(?,'b-negative',-2)", gen, gen)
      }
      pg.fail(claim, "fixture stopped the worker")
      val resume = db.transaction { c =>
        val stored = Sql.one(c, "SELECT resume FROM ch_staged_generations WHERE generation=?", gen)(Sql.json(_, "resume")).get
        val stage = PassageStorage.staged(c, queued.jobId, claim.runId).get
        assertEquals((stage.generation, stage.phase, stage.step), (gen, StagedPhase.Pieces, 2))
        assertEquals((stage.parent, stage.horizon, stage.lineageTags), (None, None, false))
        // ChroniclePublication.start calls the same predicate even when the new claim has this run id.
        assert(!PublicationRules.continues(stage, None, config.indexing.metadataHorizonWindows))
        stored
      }
      val input = inputs(config, db); val binding = input.binding
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        val open = ClickHouseTransfer.resource(cfg, input.declaration, binding.placement, binding.accountKeyIdentity,
          binding.adoption, binding.policy, Wide, config.indexingPolicy.defaultEnabled)
        val fence = new PostgresTransferFence(db, binding)
        val deltas = Authority.toSet ++ registry + Logical.TagDelta
        open.use { t => (for {
          root <- folder
          before <- Resource.eval(pristine(t))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), before.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, root, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield (before, read)).use { (before, read) => for {
          _ <- read.prepareForSeal(Wide, Single)
          whole <- captured(prepared(read, all.toSet), all, read.frozen)
          _ <- IO {
            assertEquals(whole.rows(Logical.Job).collect { case j: Record.Job => (j.job, j.run, j.state) },
              Vector((claim.jobId, claim.runId, JobState.Queued)))
            assertEquals(whole.rows(Logical.Generation), Vector(Record.Generation(GenerationId(claim.sessionId, gen),
              claim.revision, claim.profile, Some(PassageFormat.ContextAwareProblems.toString), 0L, false, Some(claim.runId), None)))
            val stage = Record.StagedGeneration(gen, Run(claim.jobId, claim.runId), PublicationPhase.Pieces, Value.SemanticJson(resume))
            assertEquals(whole.rows(Logical.StagedGeneration), Vector(stage))
            assertEquals(whole.rows(Logical.TagDelta), Vector(Record.TagDelta(gen, "a-zero", 0L), Record.TagDelta(gen, "b-negative", -2L)))
          }
          diskBefore <- IO(disk(f))
          stageRefusal <- attempt(t, whole)
          stageAfter <- pristine(t)
          stageStanding <- t.standing(Some(whole.reservation.id))
          diskAfterStage <- IO(disk(f))
          slice <- captured(prepared(read, deltas), deltas.toVector.sortBy(_.id), read.frozen)
          e <- attempt(t, slice)
          after <- pristine(t)
          deltaStanding <- t.standing(Some(slice.reservation.id))
          diskAfter <- IO(disk(f))
          _ <- IO {
            val zero = Record.TagDelta(gen, "a-zero", 0L)
            val stageKey = key(whole.rows(Logical.StagedGeneration).head)
            assertEquals(stageRefusal, TransferFailure(Refusal.UnrepresentableStaging, Some(Logical.StagedGeneration), Some(rangeOf(stageKey))))
            assertEquals(slice.rows(Logical.TagDelta), whole.rows(Logical.TagDelta))
            assertEquals((e.code, e.kind, e.range), (Refusal.UnrepresentableStaging, Some(Logical.TagDelta), Some(rangeOf(key(zero)))))
            assertEquals(stageAfter, before)
            assertEquals(after, before)
            assertEquals(stageStanding, TargetStanding.Empty(before))
            assertEquals(deltaStanding, TargetStanding.Empty(before))
            assertEquals(diskAfterStage, diskBefore)
            assertEquals(diskAfter, diskBefore)
            println(s"unchanged inventory and $diskBefore active bytes: $stageRefusal; $e")
          }
        } yield () } }.unsafeRunSync()
      }
    } }
  }
}

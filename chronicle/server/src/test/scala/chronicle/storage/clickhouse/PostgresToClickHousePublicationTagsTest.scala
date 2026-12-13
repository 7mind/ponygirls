package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ClaimScope, LargeJobs, PassageStorage, PostgresArchive, PostgresTransferFence, PostgresTransferPreparation, PublicationRules, ReadBudget, Sql, StagedPhase}
import chronicle.api.{PassageFormat, SearchFilter}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ponygirls.clickhouse.{Engines, Fault, FaultProxy}

final class PostgresToClickHousePublicationTagsTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import ClickHouseTransferPublicationTagsScenario.*
  import ClickHouseTransferPublicationTagsParents.{archiveKinds, publicationKinds}

  private val registry = Set(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget)
  private val tags = ClickHouseTransferPublicationTagsFacts.kinds
  private val all = (Authority.toSet ++ registry ++ archiveKinds ++ publicationKinds ++ tags).toVector.sortBy(_.id)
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
  private def attempt(target: StoreImport, slice: Slice): IO[TransferFailure] = slice.source.exporting(Wide) { view =>
    target.preflight(slice.reservation, slice.manifest, view).attempt.map {
      case Left(e: TransferFailure) => e
      case Left(e) => throw e
      case Right(_) => fail("the invalid frozen slice was admitted")
    }
  }
  private def removeTags(read: PostgresTransferPreparation, kind: Logical): StoreExport = prepared(read, all.toSet - kind)
  private def disk(f: ClickHouseFixture): Long = f.db.rows(
    "SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database = currentDatabase() AND active").head.whole("bytes")

  test("real frozen parents and tag facts survive first-count interruption, reopen and independent verification") {
    postgres { config => started(config) { db =>
      val pg = new PostgresArchive(db, config)
      val written = write(pg, config)
      val old = written.root.generationId.get; val fresh = written.child.generationId.get
      val pgPin = pg.passages("a", written.session, 0, 10, Some(written.root)).passages
      val pieces = pg.pageChunks("a", written.session, 0, 20, Some(written.child)).chunks
      val expectedCounts = pieces.flatMap(_.tags.distinct).groupMapReduce(identity)(_ => 1L)(_ + _)
      assert(pieces.exists(_.tags.contains(replacement)) && !expectedCounts.contains(earlier))
      val input = inputs(config, db); val binding = input.binding
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        val default = ClickHouseTransfer.resource(cfg, input.declaration, binding.placement, binding.accountKeyIdentity,
          binding.adoption, binding.policy, Wide)
        val fence = new PostgresTransferFence(db, binding)
        val setup = for {
          root <- folder
          empty <- Resource.eval(default.use(pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, root, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield read
        setup.use { read => for {
          _ <- read.prepareForSeal(Wide, Single)
          original <- captured(prepared(read, all.toSet), all, read.frozen)
          parents = (archiveKinds ++ publicationKinds).toVector.flatMap(original.rows)
          enter = (config: ponygirls.clickhouse.EngineConfig) =>
            ClickHouseTransferPublicationTagsParents.entrance(f, config, input.declaration, binding, Wide, parents)
          missing <- captured(removeTags(read, Logical.PublicationTag), all, read.frozen)
          _ <- enter(cfg).use(t => attempt(t, missing).flatMap { e => IO {
            assertEquals((e.code, e.kind), (Refusal.ManifestMismatch, Some(Logical.PublicationTag)))
            assert(e.range.exists(r => Set(old, fresh).exists(id => rangeOf(Key(Logical.PublicationTag, Vector(Part.Id(id)))) == r)))
          }} *> pristine(t).void)
          _ <- IO {
            val memberships = original.rows(Logical.PublicationTag).collect { case t: Record.PublicationTag => t.generation -> t.tag }.toSet
            assert(memberships(old -> passageOnly) && !memberships(fresh -> passageOnly) && !memberships(fresh -> replacement))
            assert(!memberships.exists(_._2 == metadataOnly))
            assertEquals(original.rows(Logical.LineageTag).collect { case t: Record.LineageTag => t.tag -> t.pieces }.toMap, expectedCounts)
          }
          started <- IO.monotonic
          staged <- enter(cfg).use(copy(_, original, Wide))
          afterCopy <- IO.monotonic
          afterFault <- Resource.fromAutoCloseable(IO(new FaultProxy(f.db.server.uri))).use { proxy =>
            val routed = cfg.copy(endpoint = cfg.endpoint.copy(uri = proxy.uri))
            enter(routed).use(target => IO.blocking {
              proxy.arm(call => call.parameter("query").exists(_.startsWith("INSERT INTO control ")) &&
                call.text.contains(s"\"kind\":\"${ChronicleKinds.LTag.name}\""), Fault.DropAnswer(() => ()))
              var at = staged
              while (proxy.unused != 0 && at.phase != Phase.Ready) {
                target.fill(original.reservation, at, Wide).attempt.unsafeRunSync() match {
                  case Right(entry) if proxy.unused != 0 => at = entry.next
                  case Right(_) => ()
                  case Left(e: TransferFailure) if e.code == Refusal.Interrupted && proxy.unused == 0 => ()
                  case Left(e) => throw e
                }
              }
              assertEquals(proxy.unused, 0)
              at
            })
          }
          interrupted <- IO(disk(f))
          _ <- enter(cfg).use { target => for {
            saved <- target.committed(original.reservation, afterFault.sequence)
            replay <- target.fill(original.reservation, afterFault, Wide)
            _ <- IO(assertEquals(Some(replay), saved))
            _ <- fill(target, original.reservation, Wide, replay.next)
          } yield () }
          ready <- IO(disk(f))
          afterFill <- IO.monotonic
          first <- enter(cfg).use(_.exporting(Single)(_.page(Logical.LineageTag, None)))
          _ <- IO(assert(first.next.nonEmpty))
          second <- enter(cfg).use(_.exporting(Single)(_.page(Logical.LineageTag, first.next)))
          _ <- IO(assertEquals(first.records ++ second.records, original.rows(Logical.LineageTag).take(2)))
          proof <- enter(cfg).use(verify(_, original, Single))
          _ <- enter(cfg).use { target => for {
            p <- target.standing(Some(original.reservation.id))
            _ <- IO(assertEquals(p, TargetStanding.Verified(proof)))
            _ <- target.complete(proof, Retirement(original.reservation, proof, UUID.randomUUID()), None)
          } yield () }
          _ <- IO {
            val n = original.rows.valuesIterator.map(_.size).sum
            val count = tags.iterator.map(original.rows(_).size).sum
            val stageSeconds = (afterCopy - started).toMillis / 1000.0
            val fillSeconds = (afterFill - afterCopy).toMillis / 1000.0
            println(f"publication tag pair: $count%d tag facts among $n%d records, stage ${n / stageSeconds}%.2f rows/s, validate/promote ${n / fillSeconds}%.2f rows/s; sampled active scratch+products ${interrupted.max(ready)}%d bytes")
          }
        } yield () }.unsafeRunSync()
        val product = f.storage(f.engine(), config)
        assertEquals(product.passages("a", written.session, 0, 10, Some(written.root)).passages, pgPin)
        val filter = SearchFilter(None, None, None, None, Nil)
        val q = chronicle.TagSearchQuery("", filter, None, 100, chronicle.SessionScope.none)
        assertEquals(product.tags("a", q, ReadBudget.unrestricted).map(_.value).toSet, expectedCounts.keySet + metadataOnly)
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
      var messages = written.inputs.messages
      for (i <- 0 until tailRevisions) {
        messages = messages :+ chronicle.PublicationFixtures.context(messages.size)
        val next = chronicle.PublicationFixtures.request(messages, Some(written.inputs.source), written.child.revision + i)
        pg.ingest("a", next.copy(metadata = description))
      }
      val limits = Bounds(4, 256L * 1024)
      val input = inputs(config, db); val binding = input.binding
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        val default = ClickHouseTransfer.resource(cfg, input.declaration, binding.placement, binding.accountKeyIdentity,
          binding.adoption, binding.policy, limits)
        val fence = new PostgresTransferFence(db, binding)
        (for {
          root <- folder
          empty <- Resource.eval(default.use(pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, root, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield read).use { read => for {
          _ <- read.prepareForSeal(Wide, Single)
          slice <- captured(prepared(read, all.toSet), all, read.frozen)
          _ <- IO {
            val linked = slice.rows(Logical.Generation).collect { case g: Record.Generation => g.revision }.toSet
            assertEquals(linked, Set(written.root.revision, written.child.revision))
            val unused = slice.rows(Logical.Revision).collect {
              case r: Record.Revision if !linked(r.id.revision) => r.envelope match {
                case Value.SemanticJson(j) => utf8(j.noSpaces).size.toLong
                case _ => fail("the unused revision envelope was not inline")
              }
            }
            assertEquals(unused.size, tailRevisions)
            assert(unused.forall(_ < limits.bytes) && unused.sum > limits.bytes)
            println(s"tag coverage: ${unused.size} unworked revision envelopes total ${unused.sum} bytes against a ${limits.bytes}-byte unit")
            assert(slice.rows(Logical.PublicationTag).nonEmpty && slice.rows(Logical.LineageTag).nonEmpty)
          }
          parents = (archiveKinds ++ publicationKinds).toVector.flatMap(slice.rows)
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

  test("a frozen queued flat stage and its zero and signed tag deltas each refuse before reservation") {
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
          binding.adoption, binding.policy, Wide)
        val fence = new PostgresTransferFence(db, binding)
        val applicable = Logical.values.iterator.filterNot(k => k.family == Family.Search && k != Logical.ValueBlock).toVector.sortBy(_.id)
        val deltas = Authority.toSet ++ registry + Logical.TagDelta
        open.use { t => (for {
          root <- folder
          before <- Resource.eval(pristine(t))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), before.head.target, Placement.Store)))
          read <- PostgresTransferPreparation.open(fence, frozen, root, db.profiles, config.indexingPolicy.defaultEnabled, None)
        } yield (before, read)).use { (before, read) => for {
          _ <- read.prepareForSeal(Wide, Single)
          whole <- captured(prepared(read, applicable.toSet), applicable, read.frozen)
          _ <- IO {
            assertEquals(whole.rows(Logical.Job).collect { case j: Record.Job => (j.job, j.run, j.state) },
              Vector((claim.jobId, claim.runId, JobState.Queued)))
            assertEquals(whole.rows(Logical.Generation), Vector(Record.Generation(GenerationId(claim.sessionId, gen),
              claim.revision, claim.profile, Some(PassageFormat.ContextAwareProblems), 0L, false, Some(claim.runId), None)))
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
            assertEquals(stageRefusal, TransferFailure(Refusal.InvalidRecord, Some(Logical.StagedGeneration), Some(rangeOf(stageKey))))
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

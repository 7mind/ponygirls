package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import java.time.Instant
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.{EmbeddingManifest, ManifestLedger, ManifestSource}

final class MongoTransferRegistryImportAdmissionTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.*
  import MongoTransferProtocolTest.{deployment, open, prepare}

  private val base = basic(config)
  private val native = profile(config)
  private val line = adoption(EmbeddingManifest(native.embedding, None), ManifestSource.Declared, 1L, F.now)
  private val oldChange: Record.SpaceChange = Record.SpaceChange(10L, F.now, native.profile, native.embedding.id, 1, 1, 2, 3, 4, 5, 6)
  private def add(rows: Record*): F.Seed = base.copy(records = base.records ++ rows)
  private def replace(row: Record): F.Seed = base.replace { case r if r.kind == row.kind => row }
  private final case class Bad(label: String, seed: F.Seed, row: Record, code: Refusal)
  private def single(label: String, row: Record, code: Refusal): Bad = Bad(label, add(row), row, code)
  private def altered(label: String, row: Record, code: Refusal): Bad = Bad(label, replace(row), row, code)
  private val owner = base.records.collectFirst { case r: Record.OwnerTarget => r }.get
  private val heldSpace = space(native)
  private val heldProfile = profile(native)
  private val earlier = line.copy(position = 2L, reported = true, adoptedAt = F.now.minusSeconds(1L))
  private val other = adoption(EmbeddingManifest(profile(shifted(config)).embedding, None), ManifestSource.Declared, 3L, F.now)
  private val badJson = chronicle.Wire.parse("1." + "0" * 10000)
  private val wrongSpace: Record.Space = heldSpace.copy(id = F.hash.hex)
  private val wrongRegistry = base.replace {
    case _: Record.Space => wrongSpace
    case p: Record.Profile => p.copy(space = wrongSpace.id)
  }

  private val cases = Vector(
    single("namespace", line.copy(namespace = "another namespace"), Refusal.InvalidRecord),
    single("first ordinal", other.copy(position = 2L), Refusal.InvalidDensity),
    Bad("ordinal gap", add(line, other), other, Refusal.InvalidDensity),
    single("exhausted ordinal", line.copy(position = Long.MaxValue), Refusal.InvalidDensity),
    Bad("suppression across pages", add(line, earlier), earlier, Refusal.InvalidRecord),
    single("noncompact manifest", line.copy(document = line.document match {
      case Value.Opaque(bytes) => Value.Opaque(utf8(" ") ++ bytes)
      case _ => fail("fixture lacks an opaque manifest")
    }), Refusal.InvalidRecord),
    single("wrong manifest id", line.copy(id = F.hash.hex), Refusal.InvalidRecord),
    single("oversized manifest", line.copy(document = Value.Opaque(Vector.fill(EmbeddingManifest.MaxBytes + 1)(32.toByte))), Refusal.Limit),
    single("invalid manifest UTF-8", line.copy(document = Value.Opaque(Vector(0xff.toByte))), Refusal.InvalidBytes),
    single("adoption time before epoch", line.copy(adoptedAt = ManifestLedger.FirstTime.minusNanos(1000L)), Refusal.InvalidRecord),
    single("adoption time after ledger interval", line.copy(adoptedAt = ManifestLedger.LastTime.plusNanos(1000L)), Refusal.InvalidRecord),
    single("adoption time with nanos", line.copy(adoptedAt = line.adoptedAt.plusNanos(1L)), Refusal.InvalidRecord),
    Bad("space identity", wrongRegistry, wrongSpace, Refusal.InvalidRecord),
    altered("space width", heldSpace.copy(width = heldSpace.width + 1), Refusal.InvalidRecord),
    altered("descriptor expansion", heldProfile.copy(descriptor = Value.SemanticJson(badJson)), Refusal.Limit),
    altered("negative epoch", owner.copy(epoch = -1L), Refusal.InvalidRecord),
    altered("exhausted epoch", owner.copy(epoch = Long.MaxValue), Refusal.InvalidRecord),
    single("nonpositive change id", oldChange.copy(id = 0L), Refusal.InvalidRecord),
    single("exhausted change id", oldChange.copy(id = Long.MaxValue), Refusal.InvalidRecord),
    single("change time with nanos", oldChange.copy(changedAt = F.now.plusNanos(1L)), Refusal.InvalidRecord),
    single("change time outside BSON", oldChange.copy(changedAt = Instant.MAX.truncatedTo(java.time.temporal.ChronoUnit.MICROS)), Refusal.InvalidRecord)
  )

  for (bad <- cases) database.test(s"preflight refuses ${bad.label} while the target is pristine") { db =>
    timed(bad.label) {
      F.memory(bad.seed, F.Options()).use { pair => open(db, bad.seed, bounds = One).use { t => for {
        before <- t.standing()
        failed <- preflight(pair.source, t, bad.seed, One).attempt
        after <- t.standing()
        _ <- IO {
          assertEquals(failed, Left(TransferFailure(bad.code, Some(bad.row.kind), Some(rangeOf(key(bad.row))))))
          assert(before.isInstanceOf[TargetStanding.Empty])
          assertEquals(before, after)
          assertEquals(db.rows(MongoTransferStage.collection.name), Vector.empty)
          assertEquals(db.rows(MongoTransferJournal.journal.name), Vector.empty)
        }
      } yield () }}.unsafeRunSync()
    }
  }

  for (wrong <- Vector[Record](line.copy(document = Value.SemanticJson(io.circe.Json.obj())),
    heldProfile.copy(descriptor = Value.Opaque(utf8("[]"))))) database.test(s"${wrong.kind} rejects a differently typed inline value behind the seal") { db =>
    timed(s"wrong inline form (${wrong.kind})") {
      val seed = add(line)
      F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = Wide).use { t => for {
        state <- t.standing()
        rm <- prepare(pair.source, t, seed)
        (r, seal) = rm
        failed <- pair.source.exporting(Wide) { view =>
          t.preflight(r, seal, delivering(view) { case held if key(held) == key(wrong) => wrong })
        }.attempt
        after <- t.standing()
        _ <- IO {
          assertEquals(failed, Left(TransferFailure(Refusal.InvalidRecord, Some(wrong.kind), Some(rangeOf(key(wrong))))))
          assertEquals(after, state)
        }
      } yield () }}.unsafeRunSync()
    }
  }

  database.test("each nonempty deferred summary is identified before any row is read or reserved") { db =>
    timed("deferred summaries") {
      val installed = MongoTransfer.installedKinds(Wide)
      val records = F.seed().records ++ F.seed(Placement.Files(F.fileRoot)).records.filter(_.kind == Kind.FileExtent)
      open(db, base, bounds = Wide).use { t => for {
        before <- t.standing()
        id <- t.targetId
        frozen = Frozen(FreezeRequest(FreezeId(base.header.freeze), id, Placement.Store), base.header)
        never = new ExportView {
          def witness = ExportWitness.Source(frozen)
          def requireUnchanged = IO.raiseError(new AssertionError("source read before summary refusal"))
          def validateClosure = requireUnchanged
          def page(kind: Kind, after: Option[Cursor]) = requireUnchanged *> IO.pure(Page(Vector.empty, None))
          def fileWindow(file: FileId, offset: Long, length: Int) = requireUnchanged *> IO.pure(Vector.empty[Byte])
        }
        _ <- Kind.values.toVector.filter(k => k.family != Family.Authority && k != Kind.ValueBlock && !installed(k)).traverse_ { k =>
          val occupied = new KindAccumulator(k)
          records.iterator.filter(_.kind == k).toVector.sortBy(key)(using keyOrder).foreach(occupied.add)
          val summary = occupied.finish()
          assert(summary.count > 0L)
          val epoch = new KindAccumulator(Kind.Epochs)
          epoch.add(Record.Epochs(12, 3))
          val manifest = seal(frozen.header, Kind.values.toVector.map {
            case Kind.Epochs => epoch.finish()
            case other if other == k => summary
            case other => summarize(other, Vector.empty)
          })
          t.preflight(Reservation(frozen, manifest.root), manifest, never).attempt.map { result =>
            assertEquals(result, Left(TransferFailure(Refusal.UnrepresentableStaging, Some(k), Some(summary.ranges.head.range))))
          }
        }
        after <- t.standing()
        _ <- IO { assert(before.isInstanceOf[TargetStanding.Empty]); assertEquals(after, before) }
      } yield () }.unsafeRunSync()
    }
  }

  database.test("filesystem placement is a header refusal, not a registry range refusal") { db =>
    timed("filesystem placement") {
      val seed = base.copy(header = F.header(Placement.Files(F.fileRoot)))
      F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = Wide).use { t => for {
        state <- t.standing()
        identity <- t.targetId
        request = FreezeRequest(FreezeId(seed.header.freeze), identity, seed.header.placement)
        failed <- pair.roots.exclusively(request)(_ => preflight(pair.source, t, seed, Wide)).attempt
        after <- t.standing()
        _ <- IO { assertEquals(failed, Left(TransferFailure(Refusal.Placement))); assertEquals(after, state) }
      } yield () }}.unsafeRunSync()
    }
  }

  database.test("the last byte budget that can promote and delete a whole blocked profile is admitted; one less leaves a pristine target") { db =>
    timed("exact whole profile bytes") {
      val seed = history(config, BlockBytes)
      val ref = seed.records.collectFirst { case p: Record.Profile if p.descriptor.isInstanceOf[Value.Blocked] => p }.get
      F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = Wide).use { locator => for {
        rm <- prepare(pair.source, locator, seed)
        (r, seal) = rm
        before <- locator.standing()
        declaration = deployment(seed)
        check = (bound: Long) => {
          val b = Bounds(4, bound)
          MongoTransfer.open(db.endpoint, ServerSuite.Limits, declaration, b).use(t => pair.source.exporting(b)(t.preflight(r, seal, _))).attempt
        }
        fit <- {
          def last(lo: Long, hi: Long): IO[Long] = if (hi - lo == 1L) IO.pure(hi) else {
            val mid = lo + (hi - lo) / 2L
            check(mid).flatMap {
              case Left(e: TransferFailure) if e.code == Refusal.Limit => last(mid, hi)
              case Right(_) => last(lo, mid)
              case Left(error) => IO.raiseError(error)
            }
          }
          last(BlockBytes.toLong + 4096L, 3L * BlockBytes)
        }
        justOver <- check(fit - 1L)
        after <- locator.standing()
        _ <- IO {
          assertEquals(justOver, Left(TransferFailure(Refusal.Limit, Some(Kind.Profile), Some(rangeOf(key(ref))))))
          assertEquals(after, before)
          println(s"registry import whole profile minimum admitted byte budget $fit; first refused ${fit - 1L}; parent frame ${encode(ref).size}; blocks ${seed.records.collect { case b: Record.ValueBlock => b.bytes.size }.sum}")
        }
        b = Bounds(4, fit)
        _ <- open(db, seed, bounds = b).use { t => for {
          a <- pair.source.exporting(b)(t.preflight(r, seal, _))
          _ <- t.reserve(a)
          _ <- until(t, pair.source, r, b, Progress.Initial)(_ => false)
          _ <- t.exporting(b)(ReadbackWitness.scan(seal, _, b))
        } yield () }
      } yield () }}.unsafeRunSync()
    }
  }

  database.test("the blocked profile's whole cleanup fits at its measured native document boundary") { db =>
    timed("native document boundary") {
      val seed = history(config, BlockBytes)
      val profile = seed.records.collectFirst { case r: Record.Profile if r.descriptor.isInstanceOf[Value.Blocked] => r }.get
      val windows = seed.records.collect { case b: Record.ValueBlock if b.parent == key(profile) => b }.size
      val documents = 1 + 4 + 1 + windows // Product, stage parent and control, obligation, exact windows.
      val limits = ServerSuite.Limits.copy(unitDocuments = documents)
      F.memory(seed, F.Options()).use { pair => open(db, seed, limits, bounds = Wide).use { t => for {
        rm <- prepare(pair.source, t, seed)
        (r, m) = rm
        before <- t.standing()
        _ <- open(db, seed, limits.copy(unitDocuments = documents - 1), bounds = Wide).use { narrow =>
          refused(pair.source.exporting(Wide)(narrow.preflight(r, m, _)), Refusal.Limit).map { e =>
            assertEquals((e.kind, e.range), (Some(Kind.Profile), Some(rangeOf(key(profile)))))
          }
        }
        after <- t.standing()
        _ <- IO(assertEquals(after, before))
        a <- pair.source.exporting(Wide)(t.preflight(r, m, _))
        _ <- t.reserve(a)
        _ <- until(t, pair.source, r, Wide, Progress.Initial)(_ => false)
        _ <- t.exporting(Wide)(ReadbackWitness.scan(m, _, Wide))
      } yield () }}.unsafeRunSync()
    }
  }
}

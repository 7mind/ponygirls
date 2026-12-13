package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.{TransferPairSupport as Pair}
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, Fault, FaultProxy, RuntimeInventory as Physical, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseSearchPiecesTest extends ClickHouseTransferFixture {
  // A PROVISIONAL limit of this new ClickHouse pair (owner decision Q600: a newly registered case gets its limit from
  // its first measurements): under the leg's 300 seconds the pair reached the joined append and seal and was cut at
  // 322.022 s (host load 37.9 to 59.0); an earlier run failed in its fixture after 214.685 s. No run has completed yet.
  // Fifteen minutes until one has; then about three times the completed time. Set by the coordinator, not by the unit.
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(15, java.util.concurrent.TimeUnit.MINUTES)
  import ClickHouseTransferSearchPiecesRows.namespace
  private val bounds = Pair.Wide
  private val search = ClickHouseTransferSearchPiecesRows.kinds
  private def folder = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-ch-search-pieces"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def entrance(f: ClickHouseFixture, cfg: EngineConfig, in: Pair.Inputs, indexing: Boolean): Resource[IO, ClickHouseTransfer] =
    ClickHouseEngine.resource(cfg).map(bound(f, cfg, in, indexing, _))
  private def bound(f: ClickHouseFixture, cfg: EngineConfig, in: Pair.Inputs, indexing: Boolean, e: ClickHouseEngine): ClickHouseTransfer = {
      val p = new Physical(f.db.direct, f.db.name, cfg.units); val d = in.declaration; val b = in.binding
      new ClickHouseTransfer(e, p, cfg, d, b.placement, b.accountKeyIdentity, b.adoption, b.policy, bounds, Vector(
        new ClickHouseTransferRegistryImport(d, cfg, bounds), new ClickHouseTransferSpaceChanges(cfg, bounds),
        new ClickHouseTransferArchiveImport(p, cfg, bounds), new ClickHouseTransferUploadsImport(cfg, bounds),
        new ClickHouseTransferWorkQueueImport(d, cfg, bounds), new ClickHouseTransferWorkAccepted(cfg, bounds),
        new ClickHouseTransferWorkCohorts(d, cfg, bounds), new ClickHouseTransferPublicationCoreImport(cfg, bounds),
        new ClickHouseTransferPublicationPayload(cfg, bounds), new ClickHouseTransferPublicationTags(cfg, bounds),
        new ClickHouseTransferPublicationPieces(d, cfg, bounds), new ClickHouseTransferSearchAdmission(d, cfg, bounds),
        new ClickHouseTransferSearchPieces(d, indexing, cfg, bounds)))
    }
  private def capture(read: PostgresTransferPreparation): IO[Pair.Slice] = {
    val witness = ExportWitness.Source(read.frozen)
    def drain(k: Logical, after: Option[Cursor]): IO[Vector[Record]] = read.page(k, after, bounds).flatMap { p =>
      p.check(k, after, witness.snapshot, bounds)
      p.next.fold(IO.pure(p.records))(c => IO.defer(drain(k, Some(c))).map(p.records ++ _))
    }
    def belongs(k: Key) = !search(k.kind) || k.parts.startsWith(Vector(Part.Text(namespace)))
    for {
      _ <- read.prepareForSeal(bounds, bounds)
      // Test-only pieces namespace slice: all Archive, Work, Publication, Registry, directory and admission
      // rows remain real, unchanged, and independently paged. Strip only heads evidence and its own windows.
      sliced <- (search + Logical.ValueBlock).toVector.sortBy(_.id).traverse(k => drain(k, None).map(k -> _.filter {
        case b: Record.ValueBlock => belongs(b.parent)
        case r => belongs(key(r))
      })).map(_.toMap)
      source = new StoreExport {
        def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = read.requireUnchanged *> work(new ExportView {
          def witness = ExportWitness.Source(read.frozen)
          def requireUnchanged = read.requireUnchanged
          def validateClosure = requireUnchanged
          def fileWindow(f: FileId, offset: Long, length: Int): IO[Bytes] = read.fileWindow(f, offset, length)
          def page(k: Logical, after: Option[Cursor]): IO[Page] = sliced.get(k) match {
            case None => read.page(k, after, b)
            case Some(rows) => IO {
              val rest = rows.dropWhile(r => after.exists { c => c.check(k, witness.snapshot); keyOrder.gteq(c.position.asInstanceOf[CursorPosition.Keyset].last, key(r)) })
              var room = b.bytes
              val out = rest.iterator.take(b.records).takeWhile { r => room -= encode(r).size; room >= 0L }.toVector
              Page(out, Option.when(out.size < rest.size)(Cursor(k, witness.snapshot, CursorPosition.Keyset(key(out.last)))))
            }
          }
        })
      }
      seal <- source.exporting(bounds)(ExportView.scan(_, bounds))
    } yield Pair.Slice(source, seal, Reservation(read.frozen, seal.root), sliced)
  }
  private def noReceipt(t: StoreImport, r: Reservation, step: Progress): IO[Unit] =
    t.committed(r, step.sequence).map(saved => assertEquals(saved, None)) *> t.journal(r).map(now => assertEquals(now, step))
  private def progressTo(end: Progress => Boolean, t: StoreImport, r: Reservation, p: Progress): IO[Progress] = IO.defer {
    if (end(p)) IO.pure(p)
    else if (p.phase == Phase.Ready) IO.raiseError(new AssertionError("the expected transfer step was not reached"))
    else t.fill(r, p, bounds).flatMap(e => progressTo(end, t, r, e.next))
  }

  test("a real inherited held publication and detached omission survive interruption and fixed-head readback") {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val beforeLoad = load
    try Pair.postgres { conf => Pair.started(conf) { db =>
      val enabled = conf.copy(indexingPolicy = conf.indexingPolicy.copy(defaultEnabled = true))
      val disabled = enabled.copy(indexingPolicy = enabled.indexingPolicy.copy(defaultEnabled = false))
      val owner = PiecesPreparationContract.Owner
      val other = conf.users.find(u => u.id != owner && u.enabled).get.id
      db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, enabled.indexingPolicy).setChoice(other, IndexingChoice.Enable))
      val archive = new PostgresArchive(db, enabled)
      val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
      def publish(a: PostgresArchive, user: String): Unit = {
        val claim = a.claim(Set(enabled.profile), ClaimScope.Owner(user), Worker.Leases.production.lease.toSeconds.toInt).get
        assert(a.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, List(-0.0, -0.5, 0.875))))
      }
      val heldId = archive.ingest(owner, PiecesPreparationContract.request(1, None, 0)).sessionId
      publish(archive, owner)
      val base = PiecesPreparationContract.request(1, None, 0)
      val omitted = archive.ingest(other, base).sessionId
      publish(archive, other)
      small.ingest(other, PiecesPreparationContract.request(2, Some(base.source), 1))
      publish(small, other)
      val in = Pair.inputs(disabled, db)
      val fence = new PostgresTransferFence(db, in.binding)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def open(enabled: Boolean) = entrance(f, cfg, in, enabled)
        val work = for {
          target <- open(false)
          empty <- Resource.eval(Pair.pristine(target))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          dir <- folder
          reader <- PostgresTransferPreparation.open(fence, frozen, dir, db.profiles, false, None)
          slice <- Resource.eval(capture(reader))
        } yield (target, empty, slice)
        work.use { (target, empty, slice) =>
          val r = slice.reservation
          val install = slice.rows(Logical.IndexInstallation).collectFirst { case i: Record.IndexInstallation if i.id.session == heldId => i }.get
          val omission = slice.rows(Logical.IndexOmission).collectFirst { case o: Record.IndexOmission if o.session == omitted => o }.get
          val extension = new ClickHouseTransferSearchPieces(in.declaration, false, cfg, bounds)
          val table = extension.tables.find(t => t.name.endsWith("_held_vectors")).get
          val chunkTable = extension.tables.find(t => t.name.contains("manifest_chunks")).get
          val fault = Resource.fromAutoCloseable(IO(new FaultProxy(f.db.server.uri)))
          def routed(p: FaultProxy) = entrance(f, cfg.copy(endpoint = cfg.endpoint.copy(uri = p.uri)), in, false)
          def validate(t: StoreImport): IO[ReadbackWitness] = t.exporting(bounds)(ReadbackWitness.scan(slice.manifest, _, bounds))
          def refusedInverse(t: StoreImport): IO[Unit] = validate(t).attempt.map {
            case Left(e: TransferFailure) => assertEquals(e.code, Refusal.ManifestMismatch)
            case Left(e) => throw e
            case Right(_) => fail("the modified product yielded a witness")
          }
          // The reply of the final control write is lost and the request is held on its way to the server: the importer is
          // told Interrupted, which is an unknown outcome and no rollback. The test never issues a second switch; it only lets
          // the one request it holds reach the server afterwards, as a statement that passed its checks and is published late.
          def lostSwitch(p: Progress): IO[(Wire, WireRequest)] = IO.blocking {
            val sent = new AtomicInteger(0)
            val held = new java.util.concurrent.atomic.AtomicReference[Option[(Wire, WireRequest)]](None)
            val engine = f.over(wire => new Wire {
              def send(req: WireRequest): WireAnswer = {
                val body = new String(req.body, java.nio.charset.StandardCharsets.UTF_8)
                if (ClickHouseFixture.text(req).startsWith("INSERT INTO control ") &&
                  body.contains(ClickHousePiecesJournalRows.kind.name) && body.contains(heldId.toString)) {
                  sent.incrementAndGet()
                  held.set(Some(wire -> req))
                  // Unlike a one-shot DropRequest, this seam does not let the runtime resend the
                  // same deduplication token and turn an unsent block into a proved success.
                  throw new java.io.IOException("synthetic loss of the pieces switch reply")
                }
                wire.send(req)
              }
            })
            refused(Refusal.Interrupted)(run(bound(f, cfg, in, false, engine).fill(r, p, bounds)))
            assertEquals(sent.get(), 1)
            held.get().get
          }
          for {
            _ <- IO {
              assertEquals(install.state, InstallationState.Held)
              assert(omission.receipt.detached.exists(_.pin.nonEmpty))
            }
            _ <- open(true).use { mismatch => slice.source.exporting(bounds)(mismatch.preflight(r, slice.manifest, _)).attempt.map {
              case Left(e: TransferFailure) => assertEquals((e.code, e.kind, e.range), (Refusal.ManifestMismatch,
                Some(Logical.IndexExpectation), Some(rangeOf(ClickHouseTransferSearchPiecesRows.expectation(heldId)))))
              case out => fail(s"wrong preflight result: $out")
            } *> Pair.pristine(mismatch).map(now => assertEquals(now, empty)) }
            copied <- Pair.copy(target, slice, bounds)
            _ <- open(true).use(_.journal(r).attempt).map { case Left(e: TransferFailure) => assertEquals(e.code, Refusal.Deployment); case _ => fail("changed default reopened") }
            lost <- fault.use { proxy => routed(proxy).use { importer => IO.blocking {
              proxy.arm(_.parameter("query").exists(_.startsWith(s"INSERT INTO ${table.name} ")), Fault.DropAnswer(() => ()))
              def next(p: Progress): Progress = {
                assertNotEquals(p.phase, Phase.Ready)
                run(importer.fill(r, p, bounds).attempt) match {
                  case Left(e: TransferFailure) if e.code == Refusal.Interrupted && proxy.unused == 0 => p
                  case Left(e) => throw e
                  case Right(entry) => next(entry.next)
                }
              }
              next(copied)
            }}}
            _ <- noReceipt(target, r, lost)
            abandoned <- IO((Vector(table, chunkTable)).flatMap(t => f.db.rows(s"SELECT DISTINCT stage FROM ${t.name}").map(_.text("stage"))))
            _ <- IO(assertEquals(abandoned.distinct.size, 2))
            kept <- open(false).use { reopened =>
              for {
                append <- reopened.fill(r, lost, bounds)
                receipts = append.evidence.asInstanceOf[CommitEvidence.ClickHouse].stages
                _ <- IO {
                  assertEquals(receipts.size, 2)
                  assertEquals(receipts.map(_.collectorReference).distinct.size, 1)
                  assertEquals(receipts.map(_.stage).distinct.size, 2)
                  assert(receipts.forall(r => !abandoned.exists(id => utf8(id) == r.stage)))
                }
                seal <- reopened.fill(r, append.next, bounds)
                _ <- IO(println(s"joined append ${append.evidence.asInstanceOf[CommitEvidence.ClickHouse].cost}; seal ${seal.evidence.asInstanceOf[CommitEvidence.ClickHouse].cost}"))
                late <- lostSwitch(seal.next)
                // Unchanged here is not a proof that the lost statement can no longer land.
                _ <- noReceipt(reopened, r, seal.next)
                _ <- IO.blocking(late._1.send(late._2))
                settled <- reopened.committed(r, seal.next.sequence).map { reply =>
                  val exact = reply.get
                  assertEquals(exact.expected, seal.next)
                  assertEquals(exact.reservation, r)
                  exact.next
                }
                _ <- progressTo(_.phase == Phase.Ready, reopened, r, settled)
                chunkStage = new String(receipts.head.stage.toArray, java.nio.charset.StandardCharsets.UTF_8)
                _ <- IO(require(ClickHouseTransferSources.stageName(chunkStage)))
                terms <- IO(f.db.rows(s"SELECT terms FROM ${chunkTable.name} WHERE stage='$chunkStage' AND ordinal=0").head.texts("terms"))
                _ <- IO(assert(terms.nonEmpty))
                _ <- {
                  val row = terms.map(s => "unhex('" + java.util.HexFormat.of().formatHex(utf8(s).toArray) + "')").mkString("[", ",", "]")
                  def replace(body: String): IO[Unit] = IO.blocking(f.db.command(s"ALTER TABLE ${chunkTable.name} UPDATE terms=$body " +
                    s"WHERE stage='$chunkStage' AND ordinal=0 SETTINGS mutations_sync=2"))
                  val swap = "arrayMap((term,n) -> if(n=1,'substituted',term),terms,arrayEnumerate(terms))"
                  Resource.make(replace(swap))(_ => replace(row)).use(_ => refusedInverse(reopened))
                }
              } yield receipts
            }
            v <- open(false).use(Pair.verify(_, slice, bounds))
            _ <- IO(assertEquals(v.reservation, r))
            // A manifest row put beside the importer is a control block that no transfer event owns, and the verification of a target
            // refuses one (TargetOccupied, seen with this probe before verification): the probe follows it, on the verified target.
            _ <- open(false).use { reopened =>
              val engine = f.engine()
              val kind = chunkTable.named.head.kind
              val address = new String(kept.head.collectorReference.toArray, java.nio.charset.StandardCharsets.UTF_8).stripPrefix(kind + ":")
              engine.read(_.get(kind, address).get).flatMap { row =>
                val (prefix, from) = address.splitAt(address.lastIndexOf('/') + 1)
                val suffix = String.format(java.util.Locale.ROOT, s"%0${from.length}d", java.lang.Integer.valueOf(install.pieceCount))
                val tail = row.copy(key = prefix + suffix, columns = row.columns.copy(n1 = install.pieceCount, n2 = 1L))
                Resource.make(engine.write(_.put(tail)))(_ => engine.write(_.delete(tail.kind, tail.key))).use(_ => refusedInverse(reopened))
              }
            }
          } yield ()
        }.unsafeRunSync()
      }
    }} finally println(f"pieces owned pair: ${(System.nanoTime() - started) / 1e9}%.3f s; load $beforeLoad%.2f -> $load%.2f")
  }
}

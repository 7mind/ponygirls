package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.api.{ClientEnvelope, Operation, Result}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.{TransferPairSupport as Pair}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, ManualPace, RuntimeInventory as Physical, Wire as NativeWire, WireLost}
import ponygirls.retrieval.RetrievalLayout
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseSearchDispatchTest extends ClickHouseTransferFixture {
  // Limit from the case's first measurements (owner decisions Q600 and Q626): three times the largest COMPLETED
  // time, rounded up to 15 s. Measured on 13 December: 452.8 s completed at host load 56 to 84 (under a provisional
  // 20-minute bound); before it 287.0 s without completing (a fixture assertion, since corrected) and 332.4 s
  // reported after the inherited 300 s bound had passed. Set by the coordinator, not by the unit.
  override val munitTimeout: Duration = 1365.seconds

  private val wide = Pair.Wide
  private val heads = SessionProjection.headsNamespace
  private val pieces = SessionProjection.piecesNamespace
  private val search = Vector(Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece,
    Logical.AdmissionAccount, Logical.AdmissionMember, Logical.IndexOmission)
  private def folder = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-ch-search-dispatch-"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def bound(f: ClickHouseFixture, cfg: EngineConfig, in: Pair.Inputs, indexing: Boolean, e: ClickHouseEngine): ClickHouseTransfer = {
    val p = new Physical(f.db.direct, f.db.name, cfg.units); val d = in.declaration; val b = in.binding
    new ClickHouseTransfer(e, p, cfg, d, b.placement, b.accountKeyIdentity, b.adoption, b.policy, wide, Vector(
      new ClickHouseTransferRegistryImport(d, cfg, wide), new ClickHouseTransferSpaceChanges(cfg, wide),
      new ClickHouseTransferArchiveImport(p, cfg, wide), new ClickHouseTransferUploadsImport(cfg, wide),
      new ClickHouseTransferWorkQueueImport(d, cfg, wide), new ClickHouseTransferWorkAccepted(cfg, wide),
      new ClickHouseTransferWorkCohorts(d, cfg, wide), new ClickHouseTransferPublicationCoreImport(cfg, wide),
      new ClickHouseTransferPublicationPayload(cfg, wide), new ClickHouseTransferPublicationTags(cfg, wide),
      new ClickHouseTransferPublicationPieces(d, cfg, wide), ClickHouseTransferSearchDispatch(d, indexing, cfg, wide)))
  }
  private def drain(after: Option[Cursor], read: Option[Cursor] => IO[Page]): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], rows: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      assert(left > 0, "search readback did not exhaust")
      read(at).flatMap { page =>
        val all = rows ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(after, Vector.empty, 128)
  }
  private def capture(r: PostgresTransferPreparation): IO[Pair.Slice] = {
    val source = new StoreExport {
      def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = r.requireUnchanged *> work(new ExportView {
        def witness = ExportWitness.Source(r.frozen)
        def requireUnchanged = r.requireUnchanged
        def validateClosure = requireUnchanged
        def fileWindow(f: FileId, offset: Long, length: Int) = r.fileWindow(f, offset, length)
        def page(k: Logical, after: Option[Cursor]) = r.page(k, after, b)
      })
    }
    for {
      _ <- r.prepareForSeal(wide, wide)
      seal <- source.exporting(wide)(ExportView.scan(_, wide))
      rows <- source.exporting(wide)(view => search.traverse(k => drain(None, view.page(k, _)).map(k -> _)).map(_.toMap))
    } yield Pair.Slice(source, seal, Reservation(r.frozen, seal.root), rows)
  }
  private def typed[A](io: => IO[A], code: Refusal): IO[TransferFailure] = IO.defer(io).attempt.map {
    case Left(e: TransferFailure) => assertEquals(e.code, code); e
    case Left(e) => throw e
    case Right(_) => fail(s"expected $code")
  }

  test("an unfiltered prepared pair reopens both namespace sweeps and the actual restore attempt, then verifies stored evidence") {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val beforeLoad = load
    try Pair.postgres { conf => Pair.started(conf) { db =>
      val enabled = conf.copy(indexingPolicy = conf.indexingPolicy.copy(defaultEnabled = true))
      val disabled = enabled.copy(indexingPolicy = enabled.indexingPolicy.copy(defaultEnabled = false))
      val archive = new PostgresArchive(db, enabled)
      val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
      val ids = Vector(PiecesPreparationContract.Owner, conf.users.find(u => u.id != PiecesPreparationContract.Owner && u.enabled).get.id)
      val sources = ids.map { id =>
        id -> archive.ingest(id, PiecesPreparationContract.request(2, None, 0)).sessionId
      }.sortBy(_._2.toString)
      val (other, omitted) = sources.head
      val (owner, heldId) = sources.last
      db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, enabled.indexingPolicy).setChoice(other, IndexingChoice.Enable))
      val auth = new Auth(db, enabled)
      val (_, actor) = AccountFixtures.session(auth, owner)
      val g = auth.mutate(actor, ClientEnvelope(UUID.randomUUID(), Operation.CreateGroup("transfer dispatch")))
        .asInstanceOf[Result.Mutation].receipt.entityId.get
      def publish(a: PostgresArchive, user: String): Unit = {
        val claim = a.claim(Set(enabled.profile), ClaimScope.Owner(user), Worker.Leases.production.lease.toSeconds.toInt).get
        assert(a.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, List(-0.0, -0.5, 0.875))))
      }
      publish(archive, owner)
      // Publish a terminal omission without manufacturing a receipt; there is no previous native pin to detach.
      publish(small, other)
      val in = Pair.inputs(disabled, db)
      val fence = new PostgresTransferFence(db, in.binding)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def open(enabled: Boolean) = ClickHouseEngine.resource(cfg).map(bound(f, cfg, in, enabled, _))
        val prepared = for {
          empty <- Resource.eval(open(false).use(Pair.pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          path <- folder
          reader <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, false, None)
          slice <- Resource.eval(capture(reader))
        } yield (empty, slice)
        prepared.use { (empty, slice) =>
          val r = slice.reservation
          val installed = slice.rows(Logical.IndexInstallation).collect { case i: Record.IndexInstallation => i }
          val expected = slice.rows(Logical.IndexExpectation).map(key)
          val membership = Record.AdmissionMember(pieces, owner, g.toString)
          val reply = new AnsweredWire(f.db.wire())
          val pace = new ManualPace
          val release = new CountDownLatch(1)
          val lost = new AtomicBoolean(false)
          val namespaceKey = java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(utf8(pieces).toArray)
          val wire: NativeWire = request => {
            val answer = reply.send(request)
            if (answer.status == 200 && ClickHouseFixture.named(request) == "block" &&
              new String(request.body, UTF_8).linesIterator.exists(line =>
                line.contains("\"kind\":\"retrieval.stage-attempt\"") && line.contains(namespaceKey)) && lost.compareAndSet(false, true)) {
              pace.advance(cfg.units.duration + 1.milli)
              pace.duringNextPause(() => Engines.await(release))
              throw WireLost(WireLost.Reason.Connection)
            }
            answer
          }
          def position(p: Progress): Option[ClickHouseTransfer.Continue] = p.phase match {
            case Phase.Link(Some(bytes)) => Some(ClickHouseTransfer.Continue.unpack(bytes))
            case _ => None
          }
          def advance(t: ClickHouseTransfer, p: Progress, stop: Progress => Boolean): IO[Progress] = IO.defer {
            assert(p.sequence.value < 512L)
            if (stop(p)) IO.pure(p)
            else {
              assertNotEquals(p.phase, Phase.Ready)
              t.fill(r, p, wide).flatMap(e => advance(t, e.next, stop))
            }
          }
          def throughLostBegin(t: ClickHouseTransfer, p: Progress): IO[Progress] = IO.defer {
            assert(p.phase != Phase.Ready && p.sequence.value < 512L)
            t.fill(r, p, wide).attempt.flatMap {
              case Left(e: TransferFailure) if e.code == Refusal.Interrupted && lost.get() => IO.pure(p)
              case Left(e) => IO.raiseError(e)
              case Right(e) => throughLostBegin(t, e.next)
            }
          }
          def compareBoundary: IO[Cursor] = {
            val kind = Logical.IndexInstallation
            val (first, rest) = slice.rows(kind).span(row => key(row).parts.head == Part.Text(heads))
            val one = Pair.Single
            assertEquals(key(first.last).parts(1), key(rest.head).parts(1))
            def headEnd(view: ExportView, after: Option[Cursor], remaining: Vector[Record]): IO[Cursor] =
              view.page(kind, after).flatMap { page =>
                assertEquals(page.records.map(encode), remaining.take(1).map(encode))
                val next = page.next.get
                if (remaining.size == 1) IO.pure(next) else IO.defer(headEnd(view, Some(next), remaining.tail))
              }
            for {
              cursor <- open(false).use(_.exporting(one)(headEnd(_, None, first)))
              _ <- open(false).use(_.exporting(one) { view =>
                drain(Some(cursor), view.page(kind, _)).map(actual => assertEquals(actual.map(encode), rest.map(encode)))
              })
            } yield cursor
          }
          for {
            _ <- IO {
              assertEquals(installed.collect { case i if i.id.namespace == pieces => (i.id.session, i.state) }, Vector(heldId -> InstallationState.Held))
              assert(expected.contains(ClickHouseTransferSearchHeadsRows.expectationKey(heldId)))
              val omission = slice.rows(Logical.IndexOmission).collectFirst { case o: Record.IndexOmission if o.session == omitted => o }.get
              val part = new ClickHouseTransferSearchDispatch(in.declaration, false, cfg, wide)
              refused(Refusal.InvalidRecord, Some(Logical.IndexOmission))(part.stage(omission.copy(namespace = heads)))
              assert(slice.rows(Logical.AdmissionMember).contains(membership))
              val searchPart = ClickHouseTransferSearchDispatch(in.declaration, false, cfg, wide)
              val frames = slice.rows.valuesIterator.flatten.toVector
              val raw = frames.iterator.map(row => encode(row).size.toLong).sum
              val scratch = frames.iterator.map(row => ClickHouseTransferStage.prepare(row, r.binding, _ => searchPart).frameBytes).sum
              println(s"dispatch sealed envelope: ${frames.size} search frames, $raw canonical bytes, $scratch retained scratch-frame bytes")
            }
            _ <- open(true).use { mismatch =>
              typed(slice.source.exporting(wide)(mismatch.preflight(r, slice.manifest, _)), Refusal.ManifestMismatch).flatMap { failure =>
                IO(assertEquals((failure.kind, failure.range), (Some(Logical.IndexExpectation), Some(rangeOf(ClickHouseTransferSearchPiecesRows.expectation(heldId))))))
              } *> Pair.pristine(mismatch).map(now => assertEquals(now, empty))
            }
            copied <- open(false).use(Pair.copy(_, slice, wide))
            covered <- open(false).use(t => advance(t, copied, p => position(p).exists(c => c.coverage >= 0 && c.more.nonEmpty)))
            begin <- Engines.over(f.db, Engines.Units, wire, pace).use { engine =>
              throughLostBegin(bound(f, cfg, in, false, engine), covered).guarantee(IO(release.countDown()))
            }
            _ <- open(true).use(t => typed(t.journal(r), Refusal.Deployment)).void
            _ <- open(false).use { t =>
              for {
                receipt <- t.committed(r, begin.sequence).map(_.get)
                now <- t.journal(r)
                replay <- t.fill(r, begin, wide)
                _ <- IO {
                  assertEquals(receipt.expected, begin)
                  assertEquals(receipt.next, now)
                  assertEquals(replay, receipt)
                  assertEquals(now.sequence, begin.sequence.next)
                }
                append <- t.fill(r, now, wide)
                _ <- IO {
                  val evidence = append.evidence.asInstanceOf[CommitEvidence.ClickHouse]
                  assertEquals(evidence.stages.size, 2)
                  assertEquals(evidence.stages.map(_.collectorReference).distinct.size, 1)
                  println(s"dispatch restore append ${evidence.cost}; promotion continuation ${position(now).flatMap(_.more).map(_.size)} bytes; coverage continuation ${position(covered).flatMap(_.more).map(_.size)} bytes")
                }
                _ <- Pair.fill(t, r, wide, append.next)
              } yield ()
            }
            cursor <- compareBoundary
            _ <- Engines.over(f.db, Engines.Units, reply).use { engine =>
              val t = bound(f, cfg, in, false, engine)
              val index = new ClickHouseRetrieval(pieces, None, 1, None, RetrievalLayout.Manifest)
              val first = slice.rows(Logical.IndexPiece).head
              for {
                _ <- t.exporting(Bounds(wide.records, encode(first).size.toLong))(_.page(first.kind, None)).map { cut =>
                  assertEquals(cut.records.map(encode), Vector(encode(first)))
                  assert(cut.next.nonEmpty)
                }
                start <- IO(reply.answers.size)
                read <- t.exporting(wide) { outer => t.exporting(Pair.Single) { single =>
                  assertEquals(single.witness, outer.witness)
                  ReadbackWitness.scan(slice.manifest, new ExportView {
                    export outer.{witness, requireUnchanged, validateClosure, fileWindow}
                    private val seen = scala.collection.mutable.Map.empty[Logical, Vector[Record]]
                    def page(kind: Logical, after: Option[Cursor]): IO[Page] =
                      if (!search.contains(kind)) outer.page(kind, after)
                      else single.page(kind, after).map { pg =>
                        val all = seen.getOrElse(kind, Vector.empty) ++ pg.records
                        if (pg.next.isEmpty) assertEquals(all.map(encode), slice.rows(kind).map(encode))
                        else seen.update(kind, all)
                        pg
                      }
                  }, wide)
                }}
                _ <- IO {
                  val answers = reply.answers.drop(start).map(_._2)
                  println(s"dispatch fixed readback: ${answers.max} peak / ${answers.sum} total native answer bytes")
                }
                verified <- t.verifyAt(r, read)
                standing <- t.standing(Some(r.id))
                _ <- IO(assertEquals(standing, TargetStanding.Verified(verified)))
                _ <- t.exporting(Pair.Single)(view => typed(view.page(cursor.kind, Some(cursor)), Refusal.InvalidCursor)).void
                _ <- engine.write(v => index.on(v).setAdmissionMembership(owner, g.toString, false))
                mismatch <- t.exporting(wide)(view => typed(view.validateClosure, Refusal.MissingLink))
                _ <- IO(assertEquals((mismatch.kind, mismatch.range), (Some(membership.kind), Some(rangeOf(key(membership))))))
              } yield ()
            }
          } yield ()
        }.unsafeRunSync()
      }
    }} finally println(f"dispatch owned pair: ${(System.nanoTime() - started) / 1e9}%.3f s; load $beforeLoad%.2f -> $load%.2f")
  }
}

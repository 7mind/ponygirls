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
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import chronicle.api.{ArchiveQuery, ArchiveSort, SearchFilter, SearchMode, SearchQuery, SortDirection}
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, ManualPace, RuntimeInventory as Physical, Wire as NativeWire, WireLost}
import ponygirls.retrieval.RetrievalLayout
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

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
  // The entrance under test is the default one: the same composition, with the command's trusted default, whether the
  // engine is opened by `resource` or handed in with a faulting wire.
  private def entrance(cfg: EngineConfig, in: Pair.Inputs, indexing: Boolean): Resource[IO, StoreImport] = {
    val b = in.binding
    ClickHouseTransfer.resource(cfg, in.declaration, b.placement, b.accountKeyIdentity, b.adoption, b.policy, wide, indexing)
  }
  private def over(f: ClickHouseFixture, cfg: EngineConfig, in: Pair.Inputs, indexing: Boolean, e: ClickHouseEngine): IO[ClickHouseTransfer] = {
    val b = in.binding
    ClickHouseTransfer.over(e, new Physical(f.db.direct, f.db.name, cfg.units), cfg, in.declaration, b.placement, b.accountKeyIdentity,
      b.adoption, b.policy, wide, indexing)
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

  private final case class Planted(enabled: Config, disabled: Config, db: Database, in: Pair.Inputs, owner: String, other: String,
    held: UUID, omitted: UUID, installed: Option[UUID], group: UUID)
  // Two users: the owner's pieces are held (the owner's indexing is off at export), the other's candidate is omitted
  // by a count limit of one. `extra` adds one published session of the other user with pieces actually installed, and
  // keeps the embedding space in the `piece` form: the ClickHouse reader serves installations of its own vector form
  // only (Float32), and the space's default `text` form installs Float16 ones.
  private def planted[A](extra: Boolean)(work: Planted => A): A = Pair.postgres { conf => Pair.started(conf) { db =>
    val enabled = conf.copy(indexingPolicy = conf.indexingPolicy.copy(defaultEnabled = true))
    val disabled = enabled.copy(indexingPolicy = enabled.indexingPolicy.copy(defaultEnabled = false))
    if (extra) db.transaction(c => Sql.exec(c, "UPDATE ch_embedding_spaces SET vector_form=? WHERE id=?", StoredVector.Piece.form, db.profiles.preferred.embedding.id))
    val archive = new PostgresArchive(db, enabled)
    val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
    val ids = Vector(PiecesPreparationContract.Owner, conf.users.find(u => u.id != PiecesPreparationContract.Owner && u.enabled).get.id)
    val sources = ids.map { id =>
      id -> archive.ingest(id, PiecesPreparationContract.request(2, None, 0)).sessionId
    }.sortBy(_._2.toString)
    val (other, omitted) = sources.head
    val (owner, held) = sources.last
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
    val installed = Option.when(extra) {
      val id = archive.ingest(other, PiecesPreparationContract.request(2, None, 0)).sessionId
      publish(archive, other)
      id
    }
    work(Planted(enabled, disabled, db, Pair.inputs(disabled, db), owner, other, held, omitted, installed, g))
  }}

  test("an unfiltered prepared pair reopens both namespace sweeps and the actual restore attempt, then verifies stored evidence") {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val beforeLoad = load
    try planted(extra = false) { p =>
      import p.{db, owner, omitted, held as heldId, group as g, in}
      val fence = new PostgresTransferFence(db, in.binding)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def open(enabled: Boolean) = entrance(cfg, in, enabled)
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
          def advance(t: StoreImport, p: Progress, stop: Progress => Boolean): IO[Progress] = IO.defer {
            assert(p.sequence.value < 512L)
            if (stop(p)) IO.pure(p)
            else {
              assertNotEquals(p.phase, Phase.Ready)
              t.fill(r, p, wide).flatMap(e => advance(t, e.next, stop))
            }
          }
          def throughLostBegin(t: StoreImport, p: Progress): IO[Progress] = IO.defer {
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
              over(f, cfg, in, false, engine).flatMap(throughLostBegin(_, covered)).guarantee(IO(release.countDown()))
            }
            // The other default is refused whole, at the reopening check or at the journal, and cannot resume this run.
            _ <- typed(open(true).use(_.journal(r)), Refusal.Deployment).void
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
            // The same cursor at the namespace boundary, with only the default flipped: refused whole, the run is not reused.
            _ <- typed(open(true).use(_.exporting(Pair.Single)(_.page(Logical.IndexInstallation, Some(cursor)))), Refusal.Deployment).void
            _ <- Engines.over(f.db, Engines.Units, reply).use { engine => over(f, cfg, in, false, engine).flatMap { t =>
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
            } }
          } yield ()
        }.unsafeRunSync()
      }
    } finally println(f"dispatch owned pair: ${(System.nanoTime() - started) / 1e9}%.3f s; load $beforeLoad%.2f -> $load%.2f")
  }

  private val everything = SearchFilter(None, None, None, None, Nil)
  // A fresh ordinary joined product reader: its own engine, closed with the phase, no importer anywhere. The Archive
  // door answers the heads namespace and the Manifest search the pieces namespace.
  private final class Serving(f: ClickHouseFixture, engine: ClickHouseEngine, config: Config) {
    private val catalog = IndexProfileCatalog.current(config)
    private val storage = ClickHouseStorage.withHeadWrites(engine, config, catalog, global, f.limits, UnitSeam.none, None, () => ())
    private val units = storage.searchUnits.get
    private val door = new ManifestArchiveDoor(new ManifestArchiveClickHouseJoined(storage, units, catalog.preferred,
      ManifestArchiveClickHouseFixture.options, Clock.systemUTC()), new ManifestArchiveClickHouseLookup(storage).apply)
    private val index = storage.manifestSearch(catalog.preferred, ManifestSearchAdapter.contractDeadline, Clock.systemUTC(), _ => ())
    def heads(reader: String, word: String): Set[UUID] = door.planSearch(reader,
      ArchiveQuery(s"mode:lexical $word", ArchiveSort.Title, SortDirection.Asc, None, 10, false), ReadBudget.unrestricted)
      .execute(reader, Nil).page.rows.map(_.head.id).toSet
    def pieces(reader: String, word: String): Set[UUID] = index.search(reader,
      SearchQuery(word, SearchMode.Lexical, everything, 100, 0), SessionScope.none, None, ReadBudget.unrestricted).hits.map(_.session.id).toSet
    /** The sessions that hold an installed head in each namespace, read from the native index, not through a reader. */
    def pins(sessions: Vector[UUID]): (Set[UUID], Set[UUID]) = units.readSnapshot { (_, _, pieceReads, headReads) =>
      (sessions.filter(s => headReads.manifestHead(s.toString).nonEmpty).toSet, sessions.filter(s => pieceReads.manifestHead(s.toString).nonEmpty).toSet)
    }
  }
  private type Observed = (String, Either[Throwable, Set[UUID]], String, Set[UUID] => Boolean)
  private def exactly(what: String, wanted: Set[UUID])(read: => Set[UUID]): Observed = (what, Try(read).toEither, s"exactly $wanted", _ == wanted)
  private def including(what: String, wanted: UUID)(read: => Set[UUID]): Observed = (what, Try(read).toEither, s"including $wanted", _.contains(wanted))
  private def describe(e: Throwable): String = {
    val detail = e match { case d: DomainError => s"${d.code}: ${d.detail}"; case _ => e.toString }
    s"threw $detail at " + e.getStackTrace.iterator.map(_.toString).filter(_.startsWith("chronicle.")).take(8).mkString(" < ")
  }

  test("an undamaged pair completes on the installed default, then fresh ordinary joined readers serve heads and pieces by access and consent") {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val beforeLoad = load
    try planted(extra = true) { p =>
      import p.{db, disabled, enabled, owner, other, omitted, held, in}
      val installed = p.installed.get
      val fence = new PostgresTransferFence(db, in.binding)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def open = entrance(cfg, in, false)
        (for {
          empty <- Resource.eval(open.use(Pair.pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          path <- folder
          reader <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, false, None)
          slice <- Resource.eval(capture(reader))
        } yield slice).use { slice =>
          val r = slice.reservation
          for {
            copied <- open.use(Pair.copy(_, slice, wide))
            _ <- open.use(t => t.journal(r).map(assertEquals(_, copied)) *> Pair.fill(t, r, wide, copied))
            verified <- open.use(Pair.verify(_, slice, wide))
            retired <- fence.retire(r, verified)
            done <- open.use(_.complete(verified, retired, None))
            _ <- open.use(_.standing(Some(r.id))).map {
              case TargetStanding.Complete(c) => assertEquals(c, done)
              case unexpected => fail(s"not complete: $unexpected")
            }
          } yield ()
        }.unsafeRunSync()
        // Every importer resource is closed. Each phase opens its own engine and ordinary readers on the imported store.
        val sessions = Vector(held, omitted, installed)
        val seen = scala.collection.mutable.ListBuffer.empty[Observed]
        def serve(label: String, config: Config)(read: Serving => Vector[Observed]): Unit =
          ClickHouseEngine.resource(cfg).use(engine => IO.blocking(read(new Serving(f, engine, config)))).unsafeRunSync()
            .foreach { o =>
              println(s"dispatch read $label ${o._1}: ${o._2.fold(describe, _.toString)}; wanted ${o._3}")
              seen += o
            }
        val word = "finding"
        // The exporter's default was off and the other user chose on. At serve time the deployment's own default and the
        // user's choice decide: an installed head is not a grant, and restoring held pieces consented to nothing.
        serve("default off", disabled) { s => Vector(
          exactly("installed heads", Set(held, omitted, installed))(s.pins(sessions)._1),
          exactly("installed pieces", Set(held, installed))(s.pins(sessions)._2),
          including("heads, allowed other", installed)(s.heads(other, word)),
          exactly("heads, denied owner", Set.empty)(s.heads(owner, word)),
          exactly("pieces, allowed other", Set(installed))(s.pieces(other, word)),
          exactly("pieces, denied owner", Set.empty)(s.pieces(owner, word)))
        }
        serve("default on", enabled) { s => Vector(
          including("heads, other", installed)(s.heads(other, word)),
          exactly("heads, owner", Set(held))(s.heads(owner, word)),
          exactly("pieces, other", Set(installed))(s.pieces(other, word)),
          exactly("pieces, owner, the held pin with consent given at serve", Set(held))(s.pieces(owner, word)))
        }
        // The source's own answers to the same questions, for the record: not part of the verdict.
        Vector("default off" -> disabled, "default on" -> enabled).foreach { (label, config) =>
          val archive = new PostgresArchive(db, config)
          val index = new PostgresArchiveIndex(db, archive, config)
          val search = new PostgresSearch(db, archive, config)
          Vector("other" -> other, "owner" -> owner).foreach { (role, reader) =>
            val q = ArchiveQuery(s"mode:lexical $word", ArchiveSort.Title, SortDirection.Asc, None, 10, false)
            val heads = Try(index.sourceSearch(reader, q, ArchiveExpression.parse(q.expression), Nil, ReadBudget.unrestricted).page.rows.map(_.head.id).toSet)
            val pieces = Try(search.search(reader, SearchQuery(word, SearchMode.Lexical, everything, 100, 0), None).hits.map(_.session.id).toSet)
            println(s"dispatch PostgreSQL $label $role: heads $heads, pieces $pieces")
          }
        }
        val wrong = seen.filterNot { case (_, actual, _, accept) => actual.exists(accept) }
        assert(wrong.isEmpty, s"unexpected served results: ${wrong.map(o => (o._1, o._2.fold(describe, _.toString), o._3)).mkString("; ")}")
      }
    } finally println(f"dispatch completion: ${(System.nanoTime() - started) / 1e9}%.3f s; load $beforeLoad%.2f -> $load%.2f")
  }

  test("a purged session beside a kept one: its dead search lives import, the target's readback reproduces them and the pair verifies") {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val beforeLoad = load
    try planted(extra = false) { p =>
      import p.{db, owner, held, in}
      // The owner purges the session whose pieces were installed and the archive is cleaned up; the other user's stays.
      assert(new PostgresOwnerMutations(new PostgresAccountUnits(db)).mutate(owner)(_.purge(held)))
      new PostgresMaintenance(db, logstage.IzLogger()).deletePurged.unsafeRunSync()
      val fence = new PostgresTransferFence(db, in.binding)
      ClickHouseFixture { f =>
        val cfg = Engines.config(f.db, Engines.Units)
        def open = entrance(cfg, in, false)
        (for {
          empty <- Resource.eval(open.use(Pair.pristine))
          frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
          path <- folder
          reader <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, false, None)
          slice <- Resource.eval(capture(reader))
        } yield (empty, reader, slice)).use { (empty, reader, slice) =>
          val r = slice.reservation
          // The source's expectations as exported, keyed by namespace and session, before any target preflight.
          val lives = slice.rows(Logical.IndexExpectation).collect { case e: Record.IndexExpectation => e }
          lives.foreach(e => println(s"dispatch purge source expectation: ${e.namespace} ${e.session} epoch=${e.incarnation} live=${e.live} policy=${e.policy}"))
          for {
            _ <- IO(assert(lives.exists(e => e.namespace == heads && e.session == held && e.policy == chronicle.storage.transfer.Manifest.IndexPolicy.Absent && !e.live &&
              e.incarnation == ponygirls.retrieval.Incarnation.Initial.epoch + 1L)))
            preflight <- open.use(t => slice.source.exporting(wide)(t.preflight(r, slice.manifest, _)).attempt)
            _ <- preflight match {
              case Left(e: TransferFailure) =>
                for {
                  now <- open.use(Pair.pristine)
                  _ <- reader.requireUnchanged
                  _ <- IO(fail(s"refused before any reservation: code=${e.code} kind=${e.kind} range=${e.range}; target pristine=${now == empty}; source still frozen"))
                } yield ()
              case Left(e) => IO.raiseError(e)
              case Right(_) => IO.unit
            }
            copied <- open.use(Pair.copy(_, slice, wide))
            _ <- open.use(t => t.journal(r).map(assertEquals(_, copied)) *> Pair.fill(t, r, wide, copied))
            verified <- open.use(Pair.verify(_, slice, wide))
            standing <- open.use(_.standing(Some(r.id)))
            _ <- IO(assertEquals(standing, TargetStanding.Verified(verified)))
            _ <- ClickHouseEngine.resource(cfg).use { engine => IO.blocking {
              val headIndex = new ClickHouseRetrieval(heads, None, 1, None, RetrievalLayout.Manifest)
              val pieceIndex = new ClickHouseRetrieval(pieces, None, 1, None, RetrievalLayout.Manifest)
              // Each stored life, read independently of the export, is the exported one; no detach work is left queued.
              lives.foreach { e =>
                val index = if (e.namespace == heads) headIndex else pieceIndex
                val stored = engine.read(v => index.reads(v).incarnation(e.session.toString)).unsafeRunSync()
                assertEquals(stored, ponygirls.retrieval.Incarnation(e.incarnation, e.live))
              }
              Vector(headIndex, pieceIndex).foreach(index => assertEquals(engine.read(v => index.reads(v).collectionBacklog.items).unsafeRunSync(), 0L))
            } }
          } yield ()
        }.unsafeRunSync()
      }
    } finally println(f"dispatch purged beside kept: ${(System.nanoTime() - started) / 1e9}%.3f s; load $beforeLoad%.2f -> $load%.2f")
  }
}

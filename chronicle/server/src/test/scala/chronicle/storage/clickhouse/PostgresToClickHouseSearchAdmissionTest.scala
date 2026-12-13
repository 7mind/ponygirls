package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{AccountFixtures, Auth, Identity, PostgresTransferFence, PostgresTransferPreparation, SearchPolicy, SessionProjection}
import chronicle.api.{ClientEnvelope, Operation, Result}
import chronicle.storage.transfer.{Fixtures as TransferFixtures, *}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import ponygirls.retrieval.RetrievalLayout
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PostgresToClickHouseSearchAdmissionTest extends munit.FunSuite {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by a unit). Largest completed case, of 1 completed case runs kept: 103.1 s on 13 December 10:00 UTC, host load about 42.
  // Three times that, rounded up to 15 s: 315 s (before: the leg bound of 5 minutes).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(315, java.util.concurrent.TimeUnit.SECONDS)
  private val heads = SessionProjection.headsNamespace
  private val pieces = SessionProjection.piecesNamespace
  private val kindsOfFacts = Vector(Logical.AdmissionAccount, Logical.AdmissionMember)
  private val kinds = Authority ++ kindsOfFacts

  private def stagingDirectory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-ch-admission-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }
  private def collect(witness: ExportWitness, kind: Logical, bounds: Bounds)(read: Option[Cursor] => IO[Page]): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      if (left <= 0) throw TransferFailure(Refusal.Limit, Some(kind))
      read(at).flatMap { page =>
        page.check(kind, at, witness.snapshot, bounds)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 64)
  }
  private def pages(view: ExportView, kind: Logical, bounds: Bounds): IO[Vector[Record]] = collect(view.witness, kind, bounds)(view.page(kind, _))
  private def typed[A](io: IO[A], code: Refusal, kind: Logical): IO[TransferFailure] = io.attempt.map {
    case Left(e: TransferFailure) => assertEquals(e.code, code); assertEquals(e.kind, Some(kind)); e
    case Left(e) => throw e
    case Right(_) => fail(s"expected $code for $kind")
  }
  private def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  test("real frozen grants and disabled membership reopen byte-equal, and missing or stray native facts fail closure") {
    val startedAt = System.nanoTime()
    val beforeLoad = load
    try postgres { base =>
      // b& < b/ in the manifest, while base64url orders Yi8 before YiY.
      val enabledIds = Vector("a", "b&", "b/", "d")
      val disabledId = "disabled"
      val config = base.copy(users = (enabledIds :+ disabledId).toList.map(id => base.users.head.copy(id = id, login = id)))
      val group = started(config) { db =>
        val auth = new Auth(db, config)
        val (_, owner) = AccountFixtures.session(auth, "a")
        def mutate(actor: Identity, operation: Operation): UUID =
          auth.mutate(actor, ClientEnvelope(UUID.randomUUID(), operation)).asInstanceOf[Result.Mutation].receipt.entityId.get
        val g = mutate(owner, Operation.CreateGroup("admission transfer"))
        Vector("b&", "b/", disabledId).foreach { id =>
          val (_, member) = AccountFixtures.session(auth, id)
          val invite = mutate(owner, Operation.Invite(g, id))
          mutate(member, Operation.AcceptInvite(invite, true))
        }
        g
      }
      val disabled = config.copy(users = config.users.map(u => u.copy(enabled = u.id != disabledId)))
      started(disabled) { db =>
        val input = inputs(disabled, db)
        val binding = input.binding
        val fence = new PostgresTransferFence(db, binding)
        ClickHouseFixture { f =>
          val cfg = Engines.config(f.db, Engines.Units)
          val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
          val engines = ponygirls.clickhouse.ClickHouseEngine.resource(cfg)
          def opened(engine: ponygirls.clickhouse.ClickHouseEngine): StoreImport = new ClickHouseTransfer(engine, physical, cfg,
            input.declaration, Placement.Store, binding.accountKeyIdentity, binding.adoption, binding.policy, Wide,
            Vector(new ClickHouseTransferSearchAdmission(input.declaration, cfg, Wide)))
          val prepared = for {
            empty <- Resource.eval(engines.use(e => pristine(opened(e))))
            path <- stagingDirectory
            frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), empty.head.target, Placement.Store)))
            read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, disabled.indexingPolicy.defaultEnabled, None)
          } yield read
          prepared.use { read => for {
            _ <- read.prepareForSeal(Wide, Single)
            captured <- kinds.traverse(k => collect(ExportWitness.Source(read.frozen), k, Wide)(read.page(k, _, Wide)).map(k -> _)).map(_.toMap)
            _ <- IO {
              for (ns <- Vector(heads, pieces)) {
                assertEquals(captured(Logical.AdmissionAccount).collect { case r: Record.AdmissionAccount if r.namespace == ns => r.account }.toSet,
                  enabledIds.toSet)
                assertEquals(captured(Logical.AdmissionMember).collect { case r: Record.AdmissionMember if r.namespace == ns => (r.account, r.group) }.toSet,
                  Set("a", "b&", "b/", disabledId).map(_ -> group.toString))
              }
            }
            source = TransferFixtures.frozenSlice(read.frozen, captured, read.page, read.requireUnchanged)
            manifest <- source.exporting(Wide)(ExportView.scan(_, Wide))
            slice = Slice(source, manifest, Reservation(read.frozen, manifest.root), captured)
            staged <- engines.use(e => copy(opened(e), slice, Wide))
            _ <- engines.use(e => fill(opened(e), slice.reservation, Wide, staged))
            _ <- IO.defer {
              val (engine, wire) = f.answered()
              val fresh = opened(engine)
              val index = new ClickHouseRetrieval(pieces, None, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
              val scan = fresh.exporting(Wide)(ReadbackWitness.scan(manifest, _, Wide))
              for {
                native <- engine.read(index.reads(_).admissionAccounts(None, Wide.records).rows)
                _ <- IO(assert(native.indexOf("b/") < native.indexOf("b&")))
                prior <- IO(wire.answers.size)
                start <- IO.monotonic
                census <- fresh.exporting(Wide)(view => kindsOfFacts.traverse(k => pages(view, k, Wide)))
                end <- IO.monotonic
                _ <- IO {
                  val seconds = (end - start).toNanos / 1e9
                  val rows = census.flatten
                  val bytes = rows.iterator.map(encode(_).size.toLong).sum
                  val answered = wire.answers.drop(prior).iterator.collect { case (name, n) if name.startsWith("statement: SELECT") => n }.sum
                  assertEquals(census.map(_.map(encode)), kindsOfFacts.map(captured(_).map(encode)))
                  println(f"admission census: ${rows.size}%d rows, $bytes%d logical bytes, $answered%d native SELECT reply bytes, $seconds%.3f s, ${rows.size / seconds}%.2f rows/s; load $load%s")
                }
                _ <- fresh.exporting(Single)(view => kindsOfFacts.traverse_(k =>
                  pages(view, k, Single).map(rows => assertEquals(rows.map(encode), captured(k).map(encode)))))
                _ <- kindsOfFacts.traverse_ { k =>
                  val narrow = Bounds(Wide.records, encode(captured(k).head).size.toLong)
                  fresh.exporting(narrow)(_.page(k, None)).map { p =>
                    assertEquals(p.records.map(encode), captured(k).take(1).map(encode))
                    assert(p.next.nonEmpty)
                  }
                }
                observed <- scan
                verified <- fresh.verifyAt(slice.reservation, observed)
                standing <- fresh.standing(Some(slice.reservation.id))
                _ <- IO(assertEquals(standing, TargetStanding.Verified(verified)))
                // Raw fault injection is not a journaled import commit; verify the untouched head first.
                _ <- engine.write(v => index.on(v).setAdmissionMembership(disabledId, group.toString, false))
                lost <- typed(scan, Refusal.MissingLink, Logical.AdmissionMember)
                _ <- IO(assertEquals(lost.range, Some(rangeOf(key(Record.AdmissionMember(pieces, disabledId, group.toString))))))
                _ <- engine.write(v => index.on(v).setAdmissionMembership(disabledId, group.toString, true))
                // Substitute a disabled grant for an enabled grant. The namespace still has the same count.
                _ <- engine.write { v =>
                  val write = index.on(v)
                  write.setAdmissionEnabled("d", false)
                  write.setAdmissionEnabled(disabledId, true)
                }
                _ <- fresh.exporting(Wide)(view => pages(view, Logical.AdmissionAccount, Wide)).map { actual =>
                  assert(actual.contains(Record.AdmissionAccount(pieces, disabledId)))
                  assert(!actual.contains(Record.AdmissionAccount(pieces, "d")))
                }
                stray <- typed(scan, Refusal.MissingLink, Logical.AdmissionAccount)
                _ <- IO(assertEquals(stray.range, Some(rangeOf(key(Record.AdmissionAccount(pieces, disabledId))))))
                _ <- engine.write { v =>
                  val write = index.on(v)
                  write.setAdmissionEnabled(disabledId, false)
                  write.setAdmissionEnabled("d", true)
                }
                _ <- scan
              } yield ()
            }
          } yield () }.unsafeRunSync()
        }
      }
    } finally println(f"admission pair: ${(System.nanoTime() - startedAt) / 1e9}%.3f s; load $beforeLoad%s -> $load%s")
  }
}

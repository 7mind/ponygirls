package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, Database, EmbeddingSpaceChange, IndexProfileCatalog, OwnerTarget, Sql}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import java.time.Instant
import java.time.temporal.ChronoUnit.MICROS
import java.util.UUID
import ponygirls.clickhouse.Engines

final class PostgresToClickHouseSpaceChangesTest extends munit.FunSuite {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by a unit). Largest completed case, of 1 completed case runs kept: 137.0 s on 12 December 23:39 UTC, host load not recorded.
  // Three times that, rounded up to 15 s: 420 s (before: the leg bound of 5 minutes).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(420, java.util.concurrent.TimeUnit.SECONDS)

  private val kinds = Authority ++ Logical.values.filter(_.family == Family.Registry)
  private val earlier = Instant.parse("1969-12-31T23:59:59.123456Z")
  private val firstId = 73L
  private val stride = 19L

  private def postgresHistory(db: Database, away: IndexProfileCatalog, size: Int) = db.transaction { c =>
    away.register(c)
    val profiles = Vector(away.preferred, db.profiles.preferred)
    val history = Vector.tabulate(size) { i =>
      val p = profiles(i % profiles.size)
      val id = firstId + i.toLong * stride
      val at = earlier.plus(i.toLong, MICROS)
      Sql.exec(c, "SELECT setval(pg_get_serial_sequence('ch_embedding_space_changes','id'), ?, false)", id)
      EmbeddingSpaceChange.retarget(c, p.profile)
      assertEquals(Sql.exec(c, "UPDATE ch_embedding_space_changes SET changed_at=CAST(? AS timestamptz) WHERE id=?", at.toString, id), 1)
      val observed = Sql.one(c, s"SELECT ${EmbeddingSpaceChange.Record.columns} FROM ch_embedding_space_changes WHERE id=?", id)(EmbeddingSpaceChange.Record.read).get
      assertEquals((observed.at, observed.profile, observed.space), (at, p.profile, p.embedding.id))
      id -> observed
    }
    history
  }

  private def carried(row: Record): (Long, EmbeddingSpaceChange.Record) = row match {
    case c: Record.SpaceChange => c.id -> EmbeddingSpaceChange.Record(c.changedAt, c.profile, c.space, c.earlierProfiles,
      c.owners, c.jobsEnded, c.jobsQueued, c.failuresCarried, c.runsContinued, c.chainsDropped)
    case other => fail(s"unexpected ${other.kind} in space change history")
  }

  private def product(f: ClickHouseFixture, config: Config, history: Vector[(Long, EmbeddingSpaceChange.Record)],
    targets: Map[String, OwnerTarget]): Unit = {
    val archive = f.storage(f.engine(), config)
    val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    val preferred = declaration.profiles.preferred
    def read() = archive.reading(_.range(SpaceChangeRow.kind.page()(None, history.size + 2)).map(SpaceChangeRow.value))
    def owners() = archive.reading(v => targets.keysIterator.map { owner =>
      val k = TargetRow.kind
      TargetRow.checked(v.get(k.name, k.key(owner)).get)
    }.toMap)
    assertEquals(read(), history)
    assertEquals(owners(), targets)
    archive.start(declaration, _ => ())
    val moved = read()
    assertEquals(moved.init, history)
    val (id, current) = moved.last
    assertEquals(id, history.last._1 + 1L)
    assertEquals((current.profile, current.space, current.owners), (preferred.profile, preferred.embedding.id, targets.size))
    val expected = targets.map((owner, previous) => owner -> OwnerTarget(preferred.profile, previous.epoch + 1L))
    assertEquals(owners(), expected)
    archive.start(declaration, _ => ())
    assertEquals(read(), moved)
    assertEquals(owners(), expected)
  }

  private def bytes(f: ClickHouseFixture) = f.db.rows(
    "SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")

  test("real gapped PostgreSQL retarget history survives ClickHouse reopen and extends on ordinary start") {
    postgres { original =>
      val base = original.copy(users = original.users.map(_.copy(enabled = false)))
      val away = IndexProfileCatalog.current(base.copy(embedding = base.embedding.copy(revision = "space change pair away")))
      val onward = base.copy(embedding = base.embedding.copy(revision = "space change pair onward"))
      started(base) { db =>
        val history = postgresHistory(db, away, ClickHouseTransferSpaceChangesRead.MaxRows)
        assert(history.forall(_._2.owners == base.users.size))
        val prior = db.transaction(c => Sql.rows(c, "SELECT owner,profile,epoch FROM ch_owner_targets") { r =>
          r.getString(1) -> OwnerTarget(r.getString(2), r.getLong(3))
        }.toMap)
        assertEquals(prior.keySet, base.users.map(_.id).toSet)
        val source = inputs(base, db)
        val binding = source.binding
        ClickHouseFixture { f =>
          val config = Engines.config(f.db, Engines.Units)
          def opened = ClickHouseTransferSliceOpen.resource(config, source.declaration, binding.placement, binding.accountKeyIdentity,
            binding.adoption, binding.policy, Wide)
          val run = for {
            empty <- opened.use(pristine)
            frozen <- capture(db, binding, empty.head.target, kinds)
            _ <- IO(assertEquals(frozen.rows(Logical.SpaceChange).map(carried), history))
            copiedAt <- IO(System.nanoTime())
            copied <- opened.use(copy(_, frozen, Wide))
            filledAt <- IO(System.nanoTime())
            peak <- opened.use { t =>
              def install(p: Progress, latest: Long): IO[Long] = IO.defer {
                assert(p.sequence.value < 512L)
                if (p.phase == Phase.Ready) IO.pure(latest)
                else t.fill(frozen.reservation, p, Wide).flatMap(e => IO.blocking(bytes(f)).flatMap(b => install(e.next, latest.max(b))))
              }
              IO.blocking(bytes(f)).flatMap(install(copied, _))
            }
            readAt <- IO(System.nanoTime())
            first <- opened.use(_.exporting(Single)(_.page(Logical.SpaceChange, None)))
            _ <- IO(assertEquals(first.records.map(carried), history.take(1)))
            verified <- opened.use { t => for {
              _ <- t.exporting(Single)(v => v.page(Logical.SpaceChange, Some(first.next.get)).map { p =>
                assertEquals(p.records.map(carried), history.slice(1, 2))
              })
              v <- verify(t, frozen, Wide)
            } yield v }
            _ <- IO {
              val n = history.size
              val segments = Vector(filledAt - copiedAt, readAt - filledAt, System.nanoTime() - readAt).map(_ / 1e9)
              val rows = history.map(SpaceChangeRow.row)
              println(s"space changes: $n rows; weighted native bytes ${rows.map(Measure.of).sum} total, ${rows.map(Measure.of).max} max; " +
                s"largest control line ${rows.map(RawFiles.maxControlLine).max}; peak sampled active parts $peak bytes; " +
                segments.map(s => f"$s%.3f s (${n / s}%.2f rows/s)").mkString("copy ", ", ", " (copy / validate+install / readback)"))
            }
            _ <- opened.use(_.complete(verified, Retirement(frozen.reservation, verified, UUID.randomUUID()), None))
            _ <- IO.blocking(product(f, onward, history, prior))
            _ <- frozen.source.exporting(Single)(_.requireUnchanged)
          } yield ()
          run.unsafeRunSync()
        }
      }
    }
  }
}

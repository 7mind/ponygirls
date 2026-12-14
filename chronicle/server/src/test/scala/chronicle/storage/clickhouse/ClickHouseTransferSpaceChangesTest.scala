package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.EmbeddingSpaceChange
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}

final class ClickHouseTransferSpaceChangesTest extends ClickHouseTransferFixture {
  private val base = profile.preferred
  private val one = Bounds(1, batches.bytes)
  private val space: Record.Space = Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json))
  private val registry = Vector(space, Record.Profile(base.profile, space.id, base.policy.toString, Value.SemanticJson(base.descriptor))) ++
    deployment.users.map(u => Record.OwnerTarget(u.id, base.profile, 7L))
  private def change(id: Long): Record.SpaceChange = Record.SpaceChange(id, chronicle.storage.transfer.Fixtures.now.plusNanos(1000L),
    base.profile, space.id, 1, 2, 3, 4, 5, 6, 7)
  private def open(f: ClickHouseFixture, b: Bounds): Resource[IO, StoreImport] =
    ClickHouseTransferSliceOpen.resource(Engines.config(f.db, Engines.Units), deployment, Placement.Store, digest, digest, digest, b)
  private def source(f: ClickHouseFixture, extra: Vector[Record]) = {
    val native = new Physical(f.db.direct, f.db.name, Engines.Units)
    new FrozenMemory(TargetId(native.identity(), f.db.name, Backend.ClickHouse), authority ++ registry ++ extra, one, Placement.Store)
  }
  private def reject(f: ClickHouseFixture, input: FrozenMemory, focus: Record.SpaceChange, code: Refusal): Unit =
    run(open(f, one).use(t => IO.blocking {
      val before = run(t.standing())
      assert(before.isInstanceOf[TargetStanding.Empty])
      val error = refused(code, Some(Logical.SpaceChange))(input.admit(t))
      assertEquals(error.range, Some(rangeOf(key(focus))))
      assertEquals(run(t.standing()), before)
    }))

  test("the default entrance carries registered history with gaps, absolute microseconds and all seven counts") {
    ClickHouseFixture { f =>
      val a = change(2L)
      val b = change(11L).copy(changedAt = a.changedAt.plusNanos(1000L), jobsEnded = 41, runsContinued = 0)
      val input = source(f, Vector(a, b))
      run(open(f, one).use(t => IO.blocking {
        run(t.reserve(input.admit(t)))
        ready(t, input)
      }))
    }
  }

  test("a different registered space does not explain an unchanged historical profile") {
    ClickHouseFixture { f =>
      val other = base.embedding.copy(revision = "unrelated registered space")
      val wrong = change(2L).copy(space = other.id)
      reject(f, source(f, Vector(Record.Space(other.id, other.dimensions, Value.SemanticJson(other.json)), wrong)), wrong, Refusal.InvalidRecord)
    }
  }

  test("an id that cannot leave room for the next retarget refuses before reservation") {
    ClickHouseFixture { f =>
      val overflow = change(Long.MaxValue)
      reject(f, source(f, Vector(overflow)), overflow, Refusal.Limit)
    }
  }

  test("one-record input pages cannot evade the complete native history census") {
    ClickHouseFixture { f =>
      val rows = Vector.tabulate(ClickHouseTransferSpaceChangesRead.MaxRows + 1)(i => change(20L + i * 4L))
      val input = source(f, rows)
      val start = System.nanoTime()
      reject(f, input, rows.last, Refusal.Limit)
      println(f"space change census: ${rows.size}%d candidates refused in ${(System.nanoTime() - start) / 1e9}%.3f s")
    }
  }

  test("independent readback rejects a noncanonical native history key even at empty expected EOF") {
    ClickHouseFixture { f =>
      val input = source(f, Vector.empty)
      run(open(f, one).use(t => IO.blocking {
        run(t.reserve(input.admit(t)))
        ready(t, input)
      }))
      val id = 57L
      val malformed = SpaceChangeRow.row(id -> EmbeddingSpaceChange.Record(chronicle.storage.transfer.Fixtures.now,
        base.profile, space.id, 1, 1, 0, 0, 0, 0, 0)).copy(key = id.toString)
      run(f.engine().write(_.put(malformed)))
      val error = refused(Refusal.InvalidRecord, Some(Logical.SpaceChange)) {
        run(open(f, one).use(_.exporting(one)(ReadbackWitness.scan(input.manifest, _, one))))
      }
      assertEquals(error.range, Some(rangeOf(key(change(id)))))
    }
  }
}

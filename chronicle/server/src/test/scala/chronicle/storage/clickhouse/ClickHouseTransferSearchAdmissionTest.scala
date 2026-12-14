package chronicle.storage.clickhouse

import chronicle.SessionProjection
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.Engines

final class ClickHouseTransferSearchAdmissionTest extends ClickHouseTransferFixture {
  private val heads = SessionProjection.headsNamespace
  private val pieces = SessionProjection.piecesNamespace
  private val namespaces = Vector(heads, pieces)
  private val grant = Record.AdmissionAccount(pieces, "owner")
  private val edge = Record.AdmissionMember(heads, "reserved", group.toString)
  private val facts = namespaces.flatMap(ns => Vector(Record.AdmissionAccount(ns, "owner"),
    Record.AdmissionMember(ns, "owner", group.toString), Record.AdmissionMember(ns, "reserved", group.toString)))
  private def extension(f: ClickHouseFixture) = new ClickHouseTransferSearchAdmission(deployment, Engines.config(f.db, Engines.Units), batches)
  private def timings[A](label: String)(work: => A): A = {
    val from = System.nanoTime()
    def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val before = load
    try work finally println(f"admission $label%s: ${(System.nanoTime() - from) / 1e9}%.3f s; load $before%s -> $load%s")
  }

  private def default(f: ClickHouseFixture, rows: Vector[Record])(check: (StoreImport, FrozenMemory) => Unit): Unit = {
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new ponygirls.clickhouse.RuntimeInventory(f.db.direct, f.db.name, Engines.Units)
    val source = new FrozenMemory(TargetId(physical.identity(), f.db.name, Backend.ClickHouse), authority ++ ClickHouseTransferSliceOpen.directory(deployment) ++ rows)
    run(ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches, indexingDefault = false).use { importer =>
      cats.effect.IO.blocking(check(importer, source))
    })
  }

  test("default importer admits the complete admission family at the pristine head") { timings("registered default") {
    ClickHouseFixture { f =>
      default(f, facts) { (importer, source) =>
        val before = run(TransferPairSupport.pristine(importer))
        assertEquals(source.admit(importer).inventory, before)
        assertEquals(run(TransferPairSupport.pristine(importer)), before)
      }
    }
  }}

  test("default importer refuses an incomplete admission family by its contract, not as an unregistered kind") { timings("registered default refusals") {
    ClickHouseFixture { f =>
      Vector((facts.filterNot(_ == grant), Refusal.MissingLink, grant), (facts.filterNot(_ == edge), Refusal.MissingLink, edge)).foreach { (rows, code, fact) =>
        default(f, rows) { (importer, source) =>
          val before = run(TransferPairSupport.pristine(importer))
          assertEquals(refused(code, Some(fact.kind))(source.admit(importer)).range, Some(rangeOf(key(fact))))
          assertEquals(run(TransferPairSupport.pristine(importer)), before)
        }
      }
    }
  }}

  test("frozen proof refuses missing, stray and malformed admission without writing directory or facts") { timings("frozen closure") {
    ClickHouseFixture { f =>
      val t = new Target(f, f.engine(), Engines.Units, families = Vector(extension(f)))
      val before = run(t.importer.standing())
      val otherGroup = new UUID(0L, 77L)
      val extra = Record.AdmissionAccount(heads, "reserved")
      val stray = Record.AdmissionMember(pieces, "reserved", otherGroup.toString)
      val foreign = Record.AdmissionAccount("foreign", "owner")
      val noncanonical = Record.AdmissionMember(pieces, "reserved", "0000000A-0000-0000-0000-000000000000")
      val missing = Vector((facts.filterNot(_ == grant), grant), (facts.filterNot(_.kind == Logical.AdmissionMember), edge),
        (facts :+ extra, extra), (facts :+ stray, stray))
      val malformed = Vector(foreign, noncanonical).map(r => (facts :+ r, r))
      val parents = authority :+ Record.Group(otherGroup, "owner", "no membership")
      for ((variants, code) <- Vector(missing -> Refusal.MissingLink, malformed -> Refusal.InvalidRecord); (rows, expected) <- variants) {
        val source = new FrozenMemory(t.id, parents ++ rows)
        val e = refused(code, Some(expected.kind))(source.admit(t.importer))
        assertEquals(e.range, Some(rangeOf(key(expected))))
        assertEquals(run(t.importer.standing()), before)
      }
    }
  }}

  test("one account beyond the bounded census refuses the whole transfer before reservation") { timings("over cap") {
    ClickHouseFixture { f =>
      val ids = Vector.tabulate(ClickHouseTransferSearchAdmission.CensusRows + 1)(i => s"account-$i")
      val declaredUsers = ids.map(id => chronicle.DeclaredUser(id, id, true, false, chronicle.storage.transfer.Fixtures.testCredential)).toList
      val declared = new chronicle.ArchiveDeclaration {
        def profiles = profile
        def accountsEnabled = deployment.accountsEnabled
        def tokens = deployment.tokens
        def users: List[chronicle.DeclaredUser] = declaredUsers
      }
      val cfg = Engines.config(f.db, Engines.Units)
      val physical = new ponygirls.clickhouse.RuntimeInventory(f.db.direct, f.db.name, Engines.Units)
      val t = new ClickHouseTransfer(f.engine(), physical, cfg, declared, Placement.Store, digest, digest, digest, batches, Vector(new ClickHouseTransferSearchAdmission(declared, cfg, batches)))
      val id = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
      val grants = namespaces.flatMap(ns => ids.map(Record.AdmissionAccount(ns, _)))
      val rows = declaredUsers.map(u => Record.User(u.id, u.login, u.enabled, u.credential)) ++ grants :+ Record.Epochs(1L, 1L)
      val source = new FrozenMemory(id, rows.toVector, declarationHash = ClickHouseTransfer.deploymentWitness(declared))
      val before = run(TransferPairSupport.pristine(t))
      val e = refused(Refusal.Limit, Some(Logical.AdmissionAccount))(source.admit(t))
      assertEquals(e.range, Some(rangeOf(key(grants.sortBy(key)(using keyOrder).apply(ClickHouseTransferSearchAdmission.CensusRows)))))
      assertEquals(run(TransferPairSupport.pristine(t)), before)
    }
  }}
}

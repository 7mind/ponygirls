package manure

import cats.effect.IO
import manure.storage.RootLeaseKind

/** The kinds of the process's two exclusions, the root lease's and the gate's, as a wiring picks them with its store
  * (design of Manure on the ClickHouse engine, 2.2). `exclusive` is what PostgreSQL's wiring picks and what the
  * in-memory fixtures take unless a suite says otherwise; `shared` is what a store will pick whose units of work make
  * their statements inside the lease's body. */
final case class ProcessKinds(lease: RootLeaseKind,gate: IO[Gate])
object ProcessKinds:
  val exclusive: ProcessKinds = ProcessKinds(RootLeaseKind.Exclusive,Gate.single)
  val shared: ProcessKinds = ProcessKinds(RootLeaseKind.Shared,Gate.shared)

/** A leg of a contract suite whose in-memory fixtures take the shared kinds of the root lease and of the gate, so
  * that what a store with those kinds will run is exercised before the store exists: every case of the suite, as it
  * is, over a lease whose bodies are admitted beside each other and closed from outside every body, and over a gate
  * with its two sides. The in-memory store runs one unit of work at a time by a lock of its own, so these legs
  * cannot show two bodies inside the lease at once: that is the server module's scenarios.
  *
  * The kinds are the suite's for its whole run and are set here, never by a case: the fixtures read them
  * ([[BackendFixture.kinds]]). Suites run one after another in a test JVM; a leg that finds another suite's kinds
  * in force fails before its first case. A leg ([[StoreLeg]]) carries no kinds: they stay the suite's, set here, and
  * a store whose wiring picks the shared kinds arranges them in its own fixtures.
  */
trait SharedKinds extends munit.FunSuite:
  override def beforeAll(): Unit =
    assert(BackendFixture.kinds.compareAndSet(ProcessKinds.exclusive,ProcessKinds.shared),"another suite's kinds are in force")
    super.beforeAll()
  override def afterAll(): Unit =
    try super.afterAll()
    finally BackendFixture.kinds.set(ProcessKinds.exclusive)
  test("this leg's fixtures take the shared kinds: the service's units run under a lease of the shared kind") {
    import cats.effect.unsafe.implicits.global
    assert(BackendFixture.kinds.get eq ProcessKinds.shared)
    assertEquals(BackendFixture.resource(false).use(f => IO(f.lease.kind)).unsafeRunSync(),RootLeaseKind.Shared)
  }

final class AccountHttpMemorySharedSuite extends AccountHttpContract(MemoryLeg) with SharedKinds
final class AccountsMemorySharedSuite extends AccountsContract(MemoryLeg) with SharedKinds
final class ArtifactsMemorySharedSuite extends ArtifactsContract(MemoryLeg) with SharedKinds
final class MemorySharedCatalogueSuite extends CatalogueContract(MemoryLeg) with SharedKinds
final class HttpMemorySharedSuite extends HttpContract(MemoryLeg) with SharedKinds
final class IndexingPreferenceSearchMemorySharedSuite extends IndexingPreferenceSearchContract(MemoryLeg) with SharedKinds
final class RootBindingMemorySharedSuite extends RootBindingContract(MemoryLeg) with SharedKinds
final class RootBindingPolicyMemorySharedSuite extends RootBindingPolicyContract(MemoryLeg) with SharedKinds
final class RootMigrationMemorySharedSuite extends RootMigrationContract(MemoryLeg) with SharedKinds
final class RuntimeMemorySharedSuite extends RuntimeContract(MemoryLeg) with SharedKinds
final class SearchMemorySharedSuite extends SearchContract(MemoryLeg) with SharedKinds
final class ValuesMemorySharedSuite extends ValuesContract(MemoryLeg) with SharedKinds
final class ValuesHttpMemorySharedSuite extends ValuesHttpContract(MemoryLeg) with SharedKinds

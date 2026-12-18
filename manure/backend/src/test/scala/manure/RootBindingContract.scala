package manure

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Path
import ponygirls.runtime.StartFailure

/** What [[RootBindingStore]] and [[RootMigrationStore]] state, on either store: the ports as a start and the
  * root-identity commands build them over a deployment's store, a real payload root and its lease. A failure of the
  * store itself is asserted as a failure that is no [[DomainError]], whatever its class is on that store.
  */
abstract class RootBindingContract(leg: StoreLeg) extends munit.FunSuite:
  private val empty = RootOwnershipState(None,None,true,None)
  private val other = PhysicalRootBinding(0x1234L,0x5678L)
  private val volume = RootVolumeWitness(RootVolume("storage.example.test","computedisk-original"),"pod","claim","volume",Path.of("/data"))
  /** A deployment whose store nothing has touched, and its claimed root directories. */
  private def deployed(body: (Deployment,RootDirectories) => IO[Unit]): Unit =
    leg.deployment.use(deployment => RootDirectories.resource(deployment.config,true).use(body(deployment,_))).unsafeRunSync()
  /** The start-up port over the deployment's store while `body` runs; its holder is a client of the store meanwhile. */
  private def binding[A](deployment: Deployment,files: RootDirectories)(body: RootBindingStore => IO[A]): IO[A] =
    deployment.store.binding(deployment.config,files).use(body)
  private def migration[A](deployment: Deployment)(body: RootMigrationStore => IO[A]): IO[A] =
    deployment.store.migration(deployment.config).use(body)
  private def run(body: (Deployment,RootDirectories,RootBindingStore) => IO[Unit]): Unit =
    deployed((deployment,files) => binding(deployment,files)(body(deployment,files,_)))
  /** The migration port over a store whose schema was brought up and which adopted its root's own binding; the
    * start-up port that did it was released before. */
  private def bound(body: (Deployment,RootMigrationStore,PhysicalRootBinding) => IO[Unit]): Unit = deployed { (deployment,files) =>
    val own = RootBinding.physical(files.payload)
    binding(deployment,files)(store => store.migrate() *> store.initialize(_.adopt(own))) *> migration(deployment)(body(deployment,_,own))
  }
  private def refused[A](code: String,work: IO[A]): IO[Unit] = work.attempt.map {
    case Left(error: DomainError) => assertEquals(error.code,code)
    case result => fail("expected "+code+", got "+result.fold(_.getClass.getName,_ => "success"))
  }
  /** `work` fails as the store itself fails, with no domain code. */
  private def storeFails[A](work: IO[A]): IO[Unit] = work.attempt.map {
    case Left(_: DomainError) | Right(_) => fail("expected a failure of the store")
    case Left(_) => ()
  }
  private def plan(view: RootMigrationView,legacy: PhysicalRootBinding,evidence: String,pod: String = "pod"): RootMigrationPlan =
    RootMigrationPlan(view.database,Path.of("/payload"),None,legacy,legacy,volume.copy(podUid=pod),None,None,Vector.tabulate(RootMarker.Bytes)(_.toByte),evidence)
  private def same(stored: Option[Array[Byte]],binding: RootBinding): Boolean = stored.exists(java.util.Arrays.equals(_,binding.bytes))

  test("an observation is valid on a store without a schema, finds nothing and changes nothing") {
    run { (deployment,_,binding) => for
      first <- binding.observe()
      second <- binding.observe()
      untouched <- deployment.store.pristine
      _ <- IO { assertEquals(first,empty); assertEquals(second,empty); assert(untouched) }
    yield () }
  }

  test("the schema bootstrap binds nothing, also with a unit of work that adopts nothing, and may be repeated") {
    run { (deployment,_,binding) => for
      _ <- binding.migrate() *> binding.migrate()
      afterSchema <- binding.observe()
      _ <- binding.initialize(_ => ()) *> binding.initialize(unit => assertEquals(unit.stored.map(_.toVector),None))
      _ <- binding.migrate()
      after <- binding.observe()
      untouched <- deployment.store.pristine
      _ <- IO { assertEquals(afterSchema,empty); assertEquals(after,empty); assert(!untouched) }
    yield () }
  }

  test("the first adoption stores the binding byte for byte, and a later unit of work and observation read it back") {
    run { (_,files,binding) =>
      val own = RootBinding.physical(files.payload)
      for
        _ <- binding.migrate()
        _ <- binding.initialize { unit =>
          assertEquals(unit.stored.map(_.toVector),None)
          unit.adopt(own)
          assertEquals(unit.stored.map(_.toVector),Some(own.bytes.toVector))
        }
        _ <- binding.initialize(unit => assertEquals(unit.stored.map(_.toVector),Some(own.bytes.toVector)))
        after <- binding.observe()
        _ <- IO(assertEquals(after,empty.copy(binding=Some(own))))
      yield ()
    }
  }

  test("a second binding is refused: the stored one stays, physical or portable, and the unit of work sees it") {
    run { (_,files,binding) =>
      val own = RootBinding.physical(files.payload)
      for
        _ <- binding.migrate() *> binding.initialize(_.adopt(own))
        _ <- Vector[RootBinding](other,PortableRootBinding("1"*64,own.inode,"2"*64)).traverse_ { second =>
          binding.initialize { unit =>
            unit.adopt(second)
            assert(same(unit.stored,own))
          } *> binding.observe().map(state => assertEquals(state.binding,Some(own)))
        }
      yield ()
    }
  }

  test("a unit of work that fails leaves no binding") {
    run { (_,files,binding) =>
      val own = RootBinding.physical(files.payload)
      for
        _ <- binding.migrate()
        _ <- refused("owned-fault",binding.initialize { unit => unit.adopt(own); throw DomainError("owned-fault") })
        after <- binding.observe()
        _ <- IO(assertEquals(after,empty))
        _ <- binding.initialize(_.adopt(other))
        adopted <- binding.observe()
        _ <- IO(assertEquals(adopted.binding,Some(other)))
      yield ()
    }
  }

  test("before the schema bootstrap the store refuses the unit of work of the binding and stays as it was") {
    run { (deployment,files,binding) => for
      _ <- storeFails(binding.initialize(_.adopt(RootBinding.physical(files.payload))))
      _ <- storeFails(binding.initialize(_ => ()))
      after <- binding.observe()
      untouched <- deployment.store.pristine
      _ <- IO { assertEquals(after,empty); assert(untouched) }
    yield () }
  }

  if leg.offers(LegOffer.Start) then test("a start keeps the original cause and the innermost stage; only schema wraps a binding refusal") {
    leg.deployment.use { deployment =>
      val faults = new StoreFaults
      def failed(port: String,cause: Throwable): IO[Throwable] =
        faults.fail(port,cause,FaultPoint.Refused,0) *>
          deployment.store.startOver(deployment.config,s => s.copy(binding=faults.binding(s.binding)),_ => IO.unit)
            .use(_ => IO.unit).attempt.map(_.left.getOrElse(fail("expected a refused start")))
      val refusal = DomainError("owned-refusal")
      val defect = new java.io.IOException("private driver detail")
      val inner = StartFailure.StageFailure("inner",None,defect)
      for
        raw <- failed("observe",refusal)
        staged <- failed("observe",inner)
        database <- failed("observe",defect)
        schema <- failed("migrate",refusal)
        untouched <- deployment.store.pristine
        binding <- failed("initialize",refusal)
      yield
        assert(raw eq refusal)
        assert(staged eq inner)
        assertEquals(StartFailure.unstage(database)._1,"database")
        assert(Main.failureLine(database)._1 eq defect)
        assert(!Main.failureLine(database)._2.contains(defect.getMessage))
        assertEquals(StartFailure.unstage(schema)._1,"schema")
        assert(Main.failureLine(schema)._1 eq refusal)
        assert(untouched)
        assert(binding eq refusal)
    }.unsafeRunSync()
  }

  if leg.offers(LegOffer.Backend) then test("start-up refuses, as migration-required, a binding another start stored between its observation and its adoption, and never overwrites it") {
    leg.resource.use { fixture =>
      val store = fixture.backend.binding(fixture.config)
      val files = RootDirectories(fixture.root,fixture.lease,None,None)
      // The other start wins the adoption after this one observed an unbound store.
      val raced = new RootBindingStore:
        def observe(): IO[RootOwnershipState] = store.observe()
        def migrate(): IO[Unit] = store.migrate() *> store.initialize(_.adopt(other))
        def initialize(work: RootBindingUnit => Unit): IO[Unit] = store.initialize(work)
      for
        before <- store.observe()
        _ <- IO(assertEquals(before.binding,None))
        _ <- refused("migration-required",Main.startup(fixture.config,true,None,files,raced,AccountFixture.accounts(fixture.metadata,fixture.auth),fixture.artifacts,fixture.search,SearchFixture.embedding(None,None,fixture.search)))
        after <- store.observe()
        _ <- IO(assertEquals(after.binding,Some(other)))
      yield ()
    }.unsafeRunSync()
  }

  test("the migration port refuses a store without a binding, with or without a schema") {
    deployed { (deployment,files) => for
      _ <- migration(deployment) { port =>
        refused("migration-required",port.snapshot(identity)) *> refused("migration-required",port.read(identity)) *> storeFails(port.exclusive(_.view))
      }
      untouched <- deployment.store.pristine
      _ <- IO(assert(untouched))
      _ <- binding(deployment,files)(store => store.migrate() *> store.initialize(_ => ()))
      _ <- migration(deployment) { port =>
        refused("migration-required",port.snapshot(identity)) *> refused("migration-required",port.read(identity)) *>
          refused("migration-required",port.exclusive(_.view))
      }
      after <- deployment.store.observe
      _ <- IO(assertEquals(after,empty))
    yield () }
  }

  if leg.offers(LegOffer.Start) then test("every unit of work finds the same view, whose store identity is fixed for the store and differs from another store's") {
    bound { (deployment,migration,own) => leg.deployment.use { elsewhere => for
      first <- migration.snapshot(identity)
      second <- migration.read(identity)
      third <- migration.exclusive(_.view)
      _ <- IO {
        assertEquals(first,RootMigrationView(first.database,own,None,None))
        assertEquals(second,first); assertEquals(third,first)
        assert(first.database.oid > 0 && first.database.name.nonEmpty)
        assertEquals((first.database.url,first.database.user),leg.expectedMigrationAddress(deployment.config))
      }
      foreign <- elsewhere.start(elsewhere.config).use(_ => IO.unit) *> elsewhere.store.migration(elsewhere.config).use(_.snapshot(identity))
      _ <- IO(assert((foreign.database.url,foreign.database.name,foreign.database.oid) != (first.database.url,first.database.name,first.database.oid)))
    yield () }}
  }

  test("begin keeps one pending receipt of the plan beside the unchanged binding; a second begin is refused by the store and changes nothing") {
    bound { (deployment,migration,own) => for
      view <- migration.snapshot(identity)
      first = plan(view,own,"first plan")
      _ <- migration.exclusive(_.begin(first))
      begun <- deployment.store.observe
      _ <- IO(assertEquals(begun,empty.copy(binding=Some(own),migration=Some(StoredRootMigration(first,StoredRootMigration.Pending)))))
      _ <- migration.exclusive(unit => assertEquals(unit.view.migration,Some(StoredRootMigration(first,StoredRootMigration.Pending))))
      _ <- Vector(first,plan(view,own,"second plan")).traverse_(again => storeFails(migration.exclusive(_.begin(again))))
      after <- deployment.store.observe
      _ <- IO(assertEquals(after,begun))
    yield () }
  }

  test("finish replaces the binding and applies the receipt together; an applied receipt admits no begin and no second finish") {
    bound { (deployment,migration,own) => for
      view <- migration.snapshot(identity)
      first = plan(view,own,"first plan")
      _ <- migration.exclusive(_.begin(first)) *> migration.exclusive(_.finish(first))
      applied <- deployment.store.observe
      _ <- IO(assertEquals(applied,empty.copy(binding=Some(first.portable),migration=Some(StoredRootMigration(first,StoredRootMigration.Applied)))))
      _ <- refused("migration-plan-stale",migration.exclusive(_.finish(first)))
      _ <- storeFails(migration.exclusive(_.begin(first)))
      // An administrator put the legacy binding back: the applied receipt still does not move.
      _ <- deployment.store.rebind(own.bytes)
      _ <- refused("migration-receipt-invalid",migration.exclusive(_.finish(first)))
      after <- deployment.store.observe
      _ <- IO(assertEquals(after,applied.copy(binding=Some(own))))
    yield () }
  }

  test("finish refuses a binding that is not the plan's legacy one and a receipt that is not the plan's pending one, each without effect") {
    bound { (deployment,migration,own) => for
      view <- migration.snapshot(identity)
      first = plan(view,own,"first plan")
      // A store that never had a receipt cannot say whose it is not: the store itself refuses.
      _ <- storeFails(migration.exclusive(_.finish(first)))
      _ <- refused("migration-plan-stale",migration.exclusive(_.finish(plan(view,other,"a plan for another root"))))
      unbegun <- deployment.store.observe
      _ <- IO(assertEquals(unbegun,empty.copy(binding=Some(own))))
      _ <- migration.exclusive(_.begin(first))
      begun <- deployment.store.observe
      _ <- refused("migration-receipt-invalid",migration.exclusive(_.finish(plan(view,own,"another plan"))))
      _ <- refused("migration-plan-stale",migration.exclusive(_.finish(plan(view,other,"a plan for another root"))))
      // Another node left its binding: the pending plan no longer replaces it.
      _ <- deployment.store.rebind(other.bytes)
      _ <- refused("migration-plan-stale",migration.exclusive(_.finish(first)))
      drifted <- deployment.store.observe
      _ <- IO(assertEquals(drifted,begun.copy(binding=Some(other))))
      _ <- deployment.store.rebind(own.bytes) *> migration.exclusive(_.finish(first))
      after <- deployment.store.observe
      _ <- IO(assertEquals(after,begun.copy(binding=Some(first.portable),migration=Some(StoredRootMigration(first,StoredRootMigration.Applied)))))
    yield () }
  }

  test("a unit of work that fails leaves neither the receipt it began nor the binding and the receipt it finished") {
    bound { (deployment,migration,own) => for
      view <- migration.snapshot(identity)
      first = plan(view,own,"first plan")
      _ <- refused("owned-fault",migration.exclusive { unit => unit.begin(first); throw DomainError("owned-fault") })
      unbegun <- deployment.store.observe
      _ <- IO(assertEquals(unbegun,empty.copy(binding=Some(own))))
      _ <- migration.exclusive(_.begin(first))
      begun <- deployment.store.observe
      _ <- refused("owned-fault",migration.exclusive { unit => unit.finish(first); throw DomainError("owned-fault") })
      after <- deployment.store.observe
      _ <- IO(assertEquals(after,begun))
    yield () }
  }

  test("the store refuses a plan that is larger than a receipt may be") {
    bound { (deployment,migration,own) => for
      view <- migration.snapshot(identity)
      large = plan(view,own,"large plan","p"*RootMigrationPlan.MaximumBytes)
      _ <- IO(assert(large.bytes.length > RootMigrationPlan.MaximumBytes))
      _ <- storeFails(migration.exclusive(_.begin(large)))
      after <- deployment.store.observe
      _ <- IO(assertEquals(after,empty.copy(binding=Some(own))))
    yield () }
  }

  if leg.offers(LegOffer.ClientSample) then test("every unit of work refuses while another client of the store is connected, a start that uses the store included, and writes nothing") {
    deployed { (deployment,files) =>
      val own = RootBinding.physical(files.payload)
      def refusedBeside(port: RootMigrationStore,first: RootMigrationPlan): IO[Unit] =
        refused("migration-active-clients",port.snapshot(identity)) *> refused("migration-active-clients",port.read(identity)) *>
          refused("migration-active-clients",port.exclusive(_.begin(first)))
      for
        _ <- binding(deployment,files)(store => store.migrate() *> store.initialize(_.adopt(own)))
        first <- migration(deployment)(_.snapshot(view => plan(view,own,"first plan")))
        _ <- deployment.store.client.use(_ => migration(deployment)(refusedBeside(_,first)))
        _ <- binding(deployment,files)(store => store.observe() *> migration(deployment)(refusedBeside(_,first)))
        after <- deployment.store.observe
        _ <- IO(assertEquals(after,empty.copy(binding=Some(own))))
      yield ()
    }
  }

final class RootBindingMemorySuite extends RootBindingContract(MemoryLeg)
final class RootBindingPostgresSuite extends RootBindingContract(PostgresLeg)

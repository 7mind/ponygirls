package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.plugins.StoreLaunch.Command
import chronicle.storage.mongodb.MongoCollectionControl as Control
import java.lang.management.ManagementFactory
import java.nio.file.Path
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import ponygirls.mongodb.ServerSuite
import scala.concurrent.duration.*
import scala.util.Try

/** The dispatch of the selected process to the stopped collection control: its admission, its strict entrance and the
  * order in which the control holds what it was given. Every authority here is a FIXTURE of this suite: it proves
  * nothing about a real deployment, and a refusal it gives while a service, a standby, a transfer or another offline writer
  * "holds" the target is a simulation of what a supported provider would answer. */
final class MongoSelectedCollectionTest extends munit.FunSuite {
  import MongoSelectedFixture.{config, directory, disk, file, prepare, serve}

  private val collect = Command(Control.CommandName, Nil)

  private def timed[A](name: String)(run: => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try run finally
      println(f"MongoDB selected collection $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  /** The fixture's exclusive authority over one target: a second participant that asks while it is held is refused `Busy`,
    * as a supported provider would refuse. Nothing about a real service, standby, transfer or writer is proved. */
  private final class Fixture(val covers: Control.Target) extends Control.Offline {
    private val taken = new AtomicBoolean(false)
    /** A simulated holder (a service, a standby, a transfer, another offline writer) that the fixture is told about. */
    @volatile var standing = Option.empty[String]
    @volatile var acquired = 0
    @volatile var released = 0
    def take(): Unit = {
      if (standing.nonEmpty || !taken.compareAndSet(false, true)) throw Control.Refused(Control.Reason.Busy)
      acquired += 1
    }
    def give(): Unit = { released += 1; taken.set(false) }
    /** What a second participant of the fixture sees right now; it gives back at once what it took. */
    def another(): Either[Throwable, Unit] = Try { take(); give() }.toEither
    def exclusive(wanted: Control.Target): cats.effect.Resource[IO, Control.Stopped] =
      cats.effect.Resource.make(IO(take()))(_ => IO(give())).map(_ => new Control.Stopped {
        def target: Control.Target = covers
        def proof: IO[Unit] = IO.unit
      })
  }

  /** One installed archive, on a real private directory when `root` is given, and what a pass of it is judged by. */
  private final class Site(val f: MongoFixture, val config: Config, val placement: NativeStoreSettings.Placement) {
    val selected = NativeStoreSettings.Mongo(f.db.endpoint, 30.seconds, placement)
    val bytes = placement match {
      case NativeStoreSettings.Placement.InStore => MongoSearchReady.Placement.Native
      case NativeStoreSettings.Placement.OnDisk(root) => MongoSearchReady.Placement.Disk(root)
    }
    val settings = MongoSearchReady.Settings(f.db.endpoint, config.copy(nativeStore = Some(selected)), ServerSuite.Limits, Limits.production, bytes)
    val target: Control.Target = Control.Target.of(settings)
    def resolution: MongoSearchStartup.Resolved = {
      val saved = MongoSearchReady.saved(settings.endpoint, settings.runtime).unsafeRunSync()
      saved.resolve(EmbeddingResolution.declared(config, saved.adoption))
    }
  }

  /** The archive installed through the selected process itself, as a deployment installs it. */
  private def installed[A](f: MongoFixture, dir: Path, files: Boolean)(run: Site => A): A = {
    val c = config()
    prepare(f, c)
    val root = Option.when(files)(disk(dir, "data"))
    val path = file(dir.resolve("store.json"), f, c, root)
    serve(path).use(_ => IO.unit).unsafeRunSync()
    run(new Site(f, c, root.fold[NativeStoreSettings.Placement](NativeStoreSettings.Placement.InStore)(NativeStoreSettings.Placement.OnDisk(_))))
  }

  test("the report of the strict command is made while its fixture authority is held: a second participant is refused at that point") {
    timed("report order") { MongoFixture { f => directory { dir => installed(f, dir, files = false) { site =>
      val fixture = new Fixture(site.target)
      val during = new AtomicReference(Option.empty[Either[Throwable, Unit]])
      val answer = Control.command(site.settings, site.resolution, collect, Some(fixture), _ => during.set(Some(fixture.another()))).use(identity).unsafeRunSync()
      assert(answer)
      assertEquals(during.get.map(_.left.toOption.collect { case Control.Refused(reason, _) => reason }), Some(Some(Control.Reason.Busy)))
      assertEquals((fixture.acquired, fixture.released), (1, 1))
    }}}}
  }

  test("the launch entrance without authority refuses collect-store typed at admission, before readiness") {
    timed("old entrance") { MongoFixture { f =>
      val selected = NativeStoreSettings.Mongo(f.db.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore)
      val refused = MongoSelectedStore.launch(selected).admit(collect).attempt.unsafeRunSync()
      assertEquals(refused.left.toOption.collect { case Control.Refused(reason, _) => reason }, Some(Control.Reason.Unavailable))
    }}
  }
}

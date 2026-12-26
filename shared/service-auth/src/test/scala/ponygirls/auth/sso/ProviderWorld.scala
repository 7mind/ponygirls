package ponygirls.auth.sso

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import distage.{Activation, ModuleDef}
import distage.StandardAxis.World
import io.circe.Json
import java.nio.file.Path
import java.time.{Clock, Duration, Instant, ZoneId, ZoneOffset}
import ponygirls.auth.Secrets
import ponygirls.auth.boundary.DigestReader
import ponygirls.runtime.{CatsIOInjector, CheckedIO}

final class MovableClock(@volatile var now: Instant) extends Clock {
  def getZone: ZoneId = ZoneOffset.UTC
  override def withZone(zone: ZoneId): Clock = this
  def instant(): Instant = now
  def advance(by: Duration): Unit = now = now.plus(by)
}

/** Test tooling: the registry of one graph of `IdentityProviders.module`, as a suite of a service builds it. */
final class ProviderWorld(val providers: SignInProviders[CheckedIO], val transport: ProviderTransport[CheckedIO], val close: () => Unit) {
  def memory: MemoryProviderTransport[CheckedIO] = transport match {
    case memory: MemoryProviderTransport[CheckedIO] @unchecked => memory
    case other => throw new IllegalStateException(s"no memory transport: $other")
  }
}
object ProviderWorld {
  def run[E, A](work: CheckedIO[E, A]): Either[E, A] = work.unsafeRunSync()
  def name(text: String): ProviderName = ProviderName.parse(text).get
  def flow(provider: ProviderName, seed: String): Flow =
    Flow(provider, "state-" + seed, "nonce-" + seed, "verifier-" + seed + "-" + "v" * 40, ReturnPath.parse("/").get, Instant.parse("2027-01-01T00:00:00Z"))
  /** A mock-world reader that holds `files`, each an absolute path and its content. */
  def files(files: (String, String)*): DigestReader =
    new DigestReader.Dummy(files.foldLeft(new DigestReader.Synthetic("unused-digest", Secrets.digest("unused")))((input, file) =>
      input.withCredential(Path.of(file._1), file._2)))

  /** The mock world: the memory transport over `hosts`, the `dummy` kind, and what `overrides` replaces. */
  def mock(hosts: MemoryHosts, overrides: ModuleDef): ProviderWorld =
    built(World.Mock, new ModuleDef { make[MemoryHosts].fromValue(hosts) }, overrides)
  /** The real world: what a production command has, but for `overrides`. */
  def real(overrides: ModuleDef): ProviderWorld = built(World.Real, new ModuleDef {}, overrides)

  private def built(world: World.AxisChoiceDef, inputs: ModuleDef, overrides: ModuleDef): ProviderWorld = {
    val graph = (IdentityProviders.module ++ inputs).overriddenBy(overrides)
    val roots = distage.PlannerInput(graph, Activation(World -> world), distage.DIKey[SignInProviders[CheckedIO]], distage.DIKey[ProviderTransport[CheckedIO]])
    val ((providers, transport), release) = CatsIOInjector().produce(roots).toCats[IO]
      .map(locator => locator.get[SignInProviders[CheckedIO]] -> locator.get[ProviderTransport[CheckedIO]]).allocated.unsafeRunSync()
    new ProviderWorld(providers, transport, () => release.unsafeRunSync())
  }

  def clock(value: Clock): ModuleDef = new ModuleDef { make[Clock].fromValue(value) }
  def settings(members: (String, Json)*): Json = Json.obj(members*)
  def text(value: String): Json = Json.fromString(value)
}

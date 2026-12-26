package ponygirls.auth.sso

import cats.effect.{IO, Resource}
import distage.{Activation, ModuleDef}
import distage.StandardAxis.World
import io.circe.Json
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import ponygirls.auth.boundary.DigestReader
import ponygirls.runtime.{CatsIOInjector, CheckedIO}

/** `SignInProviders` over the kinds of a process. A fault of `provider` names its member inside the provider's entry
  * of the configuration: `kind` for a kind the process does not have, `settings` and what follows for a kind's own. */
final class SignInProviderRegistry[F[+_, +_]](all: Set[IdentityProviderKind[F]]) extends SignInProviders[F] {
  private val byKind = all.map(kind => kind.kind -> kind).toMap
  require(byKind.size == all.size, "two kinds of providers with one name")
  private val instances = new ConcurrentHashMap[ProviderName, IdentityProvider[F]]

  val kinds: Vector[ProviderKindName] = byKind.keys.toVector.sortBy(_.value)

  def provider(name: ProviderName, kind: ProviderKindName, settings: Json, secrets: DigestReader): Either[SignInConfigFault, IdentityProvider[F]] =
    byKind.get(kind).toRight(SignInConfigFault("kind", SignInConfigReason.Unknown(kinds.map(_.value)))).flatMap { found =>
      found.provider(name, settings, secrets)
        .left.map(fault => fault.copy(member = if (fault.member.isEmpty) "settings" else "settings." + fault.member))
        .map(built => instances.compute(name, (_, kept) => if (kept != null && kept.fingerprint == built.fingerprint) kept else built))
    }

  def held(name: ProviderName, fingerprint: ProviderFingerprint): Option[IdentityProvider[F]] =
    Option(instances.get(name)).filter(_.fingerprint == fingerprint)
}

object IdentityProviders {
  /** What a production command has: the kinds `oidc` and `github` over the real transport. No `dummy` kind is here,
    * so no configuration and no activation of a production command selects one. */
  def production: ModuleDef = new ModuleDef {
    many[IdentityProviderKind[CheckedIO]].add[OidcKind[CheckedIO]].add[GithubKind[CheckedIO]]
    make[Clock].fromValue(Clock.systemUTC())
    make[OidcTiming].fromValue(OidcTiming.Production)
    make[GithubEndpoints].fromValue(GithubEndpoints.Public)
    make[TransportBounds].fromValue(TransportBounds.Production)
    make[JdkProviderTransport].tagged(World.Real).fromResource[JdkProviderTransport.Managed]
    make[ProviderTransport[CheckedIO]].tagged(World.Real).using[JdkProviderTransport]
    make[SignInProviders[CheckedIO]].from[SignInProviderRegistry[CheckedIO]]
  }

  /** For suites. In the mock world the `dummy` kind is added and the transport answers from `MemoryHosts`, which the
    * suite gives. */
  def module: ModuleDef = new ModuleDef {
    include(production)
    many[IdentityProviderKind[CheckedIO]].add[DummyKind[CheckedIO]].tagged(World.Mock)
    make[MemoryProviderTransport[CheckedIO]].tagged(World.Mock)
    make[ProviderTransport[CheckedIO]].tagged(World.Mock).using[MemoryProviderTransport[CheckedIO]]
  }

  /** The registry of a production command, for as long as the command runs. */
  def resource: Resource[IO, SignInProviders[CheckedIO]] =
    CatsIOInjector().produceGet[SignInProviders[CheckedIO]](production, Activation(World -> World.Real)).toCats[IO]
}

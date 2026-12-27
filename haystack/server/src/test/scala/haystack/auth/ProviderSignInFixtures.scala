package haystack.auth

import cats.effect.{IO, Resource}
import distage.{Activation, DIKey, ModuleDef, PlannerInput, StandardAxis}
import io.circe.Json
import ponygirls.auth.sso.{IdentityProviders, MemoryHosts, SignInProviders}
import ponygirls.runtime.{CatsIOInjector, CheckedIO}

/** What the suites of provider sign-in share: a registry of a mock world, and the people of its kind `dummy`. */
private[haystack] object ProviderSignInFixtures {
  /** The kinds of a production command and the kind `dummy`, over a transport that reaches no host: no case here
    * needs the network. */
  def registry: Resource[IO, SignInProviders[CheckedIO]] = {
    val graph = IdentityProviders.module ++ new ModuleDef { make[MemoryHosts].fromValue(MemoryHosts(Map.empty)) }
    CatsIOInjector().produce(PlannerInput(graph, Activation(StandardAxis.World -> StandardAxis.World.Mock), DIKey[SignInProviders[CheckedIO]]))
      .toCats[IO].map(_.get[SignInProviders[CheckedIO]])
  }
  /** A person of the kind `dummy`: `id` is the code that signs the person in, and the login the username comes from. */
  def person(id: String, team: String): Json = Json.obj("id" -> Json.fromString(id), "scope" -> Json.fromString("people.test"),
    "subject" -> Json.fromString(s"subject-of-$id"), "login" -> Json.fromString(id), "asserted" -> Json.obj("team" -> Json.arr(Json.fromString(team))))
  def people(persons: Json*): Json = Json.obj("people" -> Json.arr(persons*))
}

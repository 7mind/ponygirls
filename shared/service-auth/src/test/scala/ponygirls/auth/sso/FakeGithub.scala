package ponygirls.auth.sso

import io.circe.Json
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.concurrent.TrieMap
import scala.jdk.CollectionConverters.*

/** Test tooling: GitHub's code exchange, `GET /user` and `GET /user/memberships/orgs/{org}` as a function of the memory
  * transport, or mounted on `TlsHosts`. The suite gives the people, and for each membership a state or a status. All
  * state is the instance's. */
final class FakeGithub(clientId: String, secret: String) extends (ProviderRequest => ProviderResponse) {
  import FakeGithub.*
  import TestIssuer.json

  private final case class Grant(person: Person, redirect: String, challenge: String, scope: String)
  private val grants = TrieMap.empty[String, Grant]
  private val tokens = TrieMap.empty[String, Person]
  private val codes = new AtomicInteger
  private val received = new ConcurrentLinkedQueue[ProviderRequest]

  /** What a membership request answers, by the person's id and the organisation's login as it is asked. Absent: `404`. */
  val memberships: TrieMap[(Long, String), Membership] = TrieMap.empty
  /** The scope the person grants; none: what the authorization request asked. */
  @volatile var granting: Option[String] = None
  /** Answers given instead of GitHub's own, by path. */
  @volatile var instead: PartialFunction[String, ProviderResponse] = PartialFunction.empty

  def requests: Vector[ProviderRequest] = received.asScala.toVector
  /** What the authorization page does for `person`: the code. */
  def authorize(address: URI, person: Person): String = {
    val query = TlsHosts.query(address)
    require(address.getPath == "/login/oauth/authorize" && query.get("client_id").contains(clientId) && query.get("code_challenge_method").contains("S256"),
      "no authorization request of this application")
    val code = "code-" + codes.incrementAndGet()
    grants.put(code, Grant(person, query("redirect_uri"), query("code_challenge"), granting.getOrElse(query.getOrElse("scope", ""))))
    code
  }

  def apply(request: ProviderRequest): ProviderResponse = {
    received.add(request)
    val path = request.url.getPath
    val bearer = request.headers.collectFirst { case (name, value) if name.equalsIgnoreCase("Authorization") => value.stripPrefix("Bearer ") }.flatMap(tokens.get)
    instead.applyOrElse(path, (_: String) => (path, bearer) match {
      case ("/login/oauth/access_token", _) =>
        val form = request.form.toMap
        form.get("code").filter(_ => form.get("client_id").contains(clientId) && form.get("client_secret").contains(secret)).flatMap(grants.remove)
          .filter(grant => form.get("redirect_uri").contains(grant.redirect) && form.get("code_verifier").map(TestIssuer.challenge).contains(grant.challenge)) match {
            // GitHub answers a refused exchange with 200 and an error.
            case None => json(200, Json.obj("error" -> Json.fromString("bad_verification_code")))
            case Some(grant) =>
              val token = "gho_access-of-" + form("code")
              tokens.put(token, grant.person)
              json(200, Json.obj("access_token" -> Json.fromString(token), "token_type" -> Json.fromString("bearer"), "scope" -> Json.fromString(grant.scope)))
          }
      // GitHub's API refuses a request that names no user agent.
      case _ if !request.headers.exists((name, value) => name.equalsIgnoreCase("User-Agent") && value.nonEmpty) => json(403, Json.obj("message" -> Json.fromString("Request forbidden")))
      case (_, None) => json(401, Json.obj("message" -> Json.fromString("Bad credentials")))
      case ("/user", Some(person)) => json(200, Json.obj("id" -> Json.fromLong(person.id), "login" -> Json.fromString(person.login),
        "name" -> person.name.fold(Json.Null)(Json.fromString), "email" -> person.email.fold(Json.Null)(Json.fromString)))
      case (membership, Some(person)) if membership.startsWith("/user/memberships/orgs/") =>
        memberships.get(person.id -> membership.stripPrefix("/user/memberships/orgs/")) match {
          case Some(Membership.State(state, organisation)) => json(200, Json.obj("state" -> Json.fromString(state), "role" -> Json.fromString("member"),
            "organization" -> Json.obj("login" -> Json.fromString(membership.stripPrefix("/user/memberships/orgs/")), "id" -> Json.fromLong(organisation))))
          case Some(Membership.Status(status)) => json(status, Json.obj("message" -> Json.fromString("status " + status)))
          case None => json(404, Json.obj("message" -> Json.fromString("Not Found")))
        }
      case _ => json(404, Json.obj("message" -> Json.fromString("Not Found")))
    })
  }
}
object FakeGithub {
  final case class Person(id: Long, login: String, name: Option[String], email: Option[String])
  enum Membership {
    /** `200` with this state, for the organisation of this numeric id. */
    case State(state: String, organisation: Long)
    case Status(status: Int)
  }
}

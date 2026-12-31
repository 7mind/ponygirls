package ponygirls.auth.http4s

import baboon.runtime.shared.{BaboonBinCodec, BaboonCodecContext, BaboonJsonCodec}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.accounts.api
import ponygirls.auth.{AccountFailure, AccountJson}
import ponygirls.wire.Ueba
import scala.util.control.NonFatal

/** One compact account v1 message. The JSON values here are local projections for the account service,
  * never the transport representation. Domain validation and authorization stay in the dispatcher. */
object AccountWire {
  private val Root = "/api/account/v1"
  private val IndexingTarget = Root + "/admin/indexing"
  private val ResponseLimit = 16 * 1024 * 1024
  private val Context = BaboonCodecContext.Compact

  def encodeRequest(method: String, path: String, value: Json): Array[Byte] =
    encode(request(method, path), value, AccountJson.maxBodyBytes, request = true, opaqueTarget = path == IndexingTarget)

  def decodeRequest(method: String, path: String, bytes: Array[Byte]): Either[Throwable, Json] =
    decode(request(method, path), bytes, AccountJson.maxBodyBytes, request = true, opaqueTarget = false)

  /** Only Manure has opaque UTF-8 owner IDs. Even here, passwords and all other fields reject NUL. */
  def decodeOpaqueIndexingTarget(bytes: Array[Byte]): Either[Throwable, Json] =
    decode(request("POST", IndexingTarget), bytes, AccountJson.maxBodyBytes, request = true, opaqueTarget = true)

  def encodeResponse(method: String, path: String, status: Int, value: Json): Array[Byte] =
    encode(response(method, path, status), value, ResponseLimit, request = false, opaqueTarget = false)

  def decodeResponse(method: String, path: String, status: Int, bytes: Array[Byte]): Either[Throwable, Json] =
    decode(response(method, path, status), bytes, ResponseLimit, request = false, opaqueTarget = false)

  private def invalid: Nothing = throw AccountFailure("invalid")

  // A generated projection error can include the entire input, including a secret. Do not retain it as a cause.
  private def encode(message: Message, value: Json, limit: Int, request: Boolean, opaqueTarget: Boolean): Array[Byte] = {
    val bytes = try {
      val utf8 = UTF_8.newEncoder()
      checkText(value, text => utf8.canEncode(text), allowNul = !request, opaqueTarget)
      message.encode(value)
    } catch { case NonFatal(_) => invalid }
    if (bytes.length > limit) throw AccountFailure("too-large")
    bytes
  }
  private def decode(message: => Message, bytes: Array[Byte], limit: Int, request: Boolean, opaqueTarget: Boolean): Either[Throwable, Json] =
    if (bytes.length > limit) Left(AccountFailure("too-large"))
    else try {
      val value = message.decode(bytes)
      // Compact primitive reads already require well-formed UTF-8.
      if (request) checkText(value, _ => true, allowNul = false, opaqueTarget)
      Right(value)
    } catch { case NonFatal(_) => Left(AccountFailure("invalid")) }

  private def checkText(value: Json, valid: String => Boolean, allowNul: Boolean, opaqueTarget: Boolean): Unit = {
    value.asString.foreach(text => if (!valid(text) || (!allowNul && text.contains('\u0000'))) invalid)
    value.asArray.foreach(_.foreach(checkText(_, valid, allowNul, false)))
    value.asObject.foreach(_.toIterable.foreach { (key, member) =>
      checkText(member, valid, allowNul || (opaqueTarget && key == "userId"), false)
    })
  }

  // Baboon's local projection uses null for None. In the account API a missing optional field is
  // NOT an explicit null (e.g. a second factor, or the email of an invitation vs a reset).
  private enum Direction {
    case ToBaboon, ToDomain
    def optional(value: Json, keys: String*): Json = value.mapObject { obj =>
      keys.foldLeft(obj) { (fields, key) => this match {
        case ToBaboon if !fields.contains(key) => fields.add(key, Json.Null)
        case ToDomain if fields(key).exists(_.isNull) => fields.remove(key)
        case _ => fields
      }}
    }
    def users(value: Json): Json = each(value, "users") { user =>
      val base = optional(user, "identities")
      // With sign-in configured the list is present (possibly empty), and both of these keys are nullable.
      if (base.asObject.flatMap(_("identities")).forall(_.isNull)) optional(base, "standing", "credentials")
      else each(base, "identities")(identity => amend(optional(identity, "declaration"), "declaration")(optional(_, "scope")))
    }
    def methods(value: Json): Json = each(value, "rules")(rule => amend(rule, "identity")(optional(_, "scope")))
    private def amend(value: Json, key: String)(f: Json => Json): Json =
      value.mapObject(obj => obj(key).fold(obj)(v => obj.add(key, f(v))))
    private def each(value: Json, key: String)(f: Json => Json): Json = amend(value, key)(_.mapArray(_.map(f)))
  }

  private trait Message {
    def encode(value: Json): Array[Byte]
    def decode(bytes: Array[Byte]): Json
  }
  private def dto[A](json: BaboonJsonCodec[A], binary: BaboonBinCodec[A],
      adapt: (Direction, Json) => Json = (_, value) => value): Message = new Message {
    private def project(value: A): Json = adapt(Direction.ToDomain, json.encode(Context, value))
    def encode(value: Json): Array[Byte] = {
      val typed = json.decode(Context, adapt(Direction.ToBaboon, value)).fold(_ => invalid, identity)
      if (project(typed) != value) invalid // reject dropped, misspelled or explicitly null optional members
      Ueba.encode(binary, typed)
    }
    def decode(bytes: Array[Byte]): Json = Ueba.decode(binary, bytes).fold(_ => invalid, project)
  }

  private final case class Route(request: Option[Message], response: Message)
  private def get(reply: Message): Route = Route(None, reply)
  private def post(body: Message, reply: Message = Acknowledged): Route = Route(Some(body), reply)
  private val Acknowledged = dto(api.Acknowledged.codecJson, api.Acknowledged.codecUeba)
  private val Empty = dto(api.EmptyRequest.codecJson, api.EmptyRequest.codecUeba)
  private val SignedIn = dto(api.SignedIn.codecJson, api.SignedIn.codecUeba)
  private val IssuedEnrollment = dto(api.IssuedEnrollment.codecJson, api.IssuedEnrollment.codecUeba)
  private val Indexing = dto(api.IndexingProfile.codecJson, api.IndexingProfile.codecUeba)
  private val Revoke = "/(?:tokens|admin/enrollments)/[^/]+/revoke".r
  private val Start = "/sso/[^/]+/start".r
  private val UserAction = "/admin/users/[^/]+/([^/]+)".r

  private def request(method: String, path: String): Message = route(method, path).request.getOrElse(invalid)
  private def response(method: String, path: String, status: Int): Message =
    if (path.startsWith("/api/account/") && status >= 400 && status < 600) dto(api.Failure.codecJson, api.Failure.codecUeba)
    else if (method == "POST" && path == Root + "/signup" && status == 202) dto(api.SignupPending.codecJson, api.SignupPending.codecUeba)
    else if (status == 200) route(method, path).response
    else invalid

  // Match the shape of the path; validating the name/id and determining whether a route is
  // available belongs to the account dispatcher (an unavailable name must still be a 404).
  private def route(method: String, path: String): Route = {
    if (path != Root && !path.startsWith(Root + "/")) invalid
    (method, path.stripPrefix(Root)) match {
      case ("GET", "") => get(dto(api.Account.codecJson, api.Account.codecUeba))
      case ("GET", "/policy") => get(dto(api.Policy.codecJson, api.Policy.codecUeba, _.optional(_, "providers", "passwordForm")))
      case ("GET", "/profile") => get(dto(api.Profile.codecJson, api.Profile.codecUeba, _.optional(_, "identities")))
      case ("GET", "/admin/users") => get(dto(api.ManagedUsers.codecJson, api.ManagedUsers.codecUeba, _.users(_)))
      case ("GET", "/admin/enrollments") => get(dto(api.OpenEnrollments.codecJson, api.OpenEnrollments.codecUeba))
      case ("GET", "/admin/sign-in") => get(dto(api.SignInMethods.codecJson, api.SignInMethods.codecUeba, _.methods(_)))
      case ("GET", "/indexing") => get(Indexing)
      case ("GET", "/admin/indexing") => get(dto(api.IndexingUsers.codecJson, api.IndexingUsers.codecUeba))
      case ("POST", "/login") => post(dto(api.LoginRequest.codecJson, api.LoginRequest.codecUeba, _.optional(_, "totp")), SignedIn)
      case ("POST", "/logout" | Revoke() | UserAction("approve" | "reject")) => post(Empty)
      case ("POST", "/tokens") => post(dto(api.IssueTokenRequest.codecJson, api.IssueTokenRequest.codecUeba), dto(api.IssuedToken.codecJson, api.IssuedToken.codecUeba))
      case ("POST", "/signup") => post(dto(api.SignupRequest.codecJson, api.SignupRequest.codecUeba), dto(api.SignupActive.codecJson, api.SignupActive.codecUeba))
      case ("POST", "/recover") => post(dto(api.RecoverRequest.codecJson, api.RecoverRequest.codecUeba), SignedIn)
      case ("POST", "/enrollments/inspect") => post(dto(api.InspectEnrollmentRequest.codecJson, api.InspectEnrollmentRequest.codecUeba),
        dto(api.InspectedEnrollment.codecJson, api.InspectedEnrollment.codecUeba))
      case ("POST", "/enrollments/redeem") => post(dto(api.RedeemEnrollmentRequest.codecJson, api.RedeemEnrollmentRequest.codecUeba, _.optional(_, "email")), SignedIn)
      case ("POST", "/profile/email") => post(dto(api.ChangeEmailRequest.codecJson, api.ChangeEmailRequest.codecUeba))
      case ("POST", "/profile/password") => post(dto(api.ChangePasswordRequest.codecJson, api.ChangePasswordRequest.codecUeba))
      case ("POST", "/profile/totp") => post(dto(api.ReplaceTotpRequest.codecJson, api.ReplaceTotpRequest.codecUeba, _.optional(_, "currentTotp")))
      case ("POST", "/profile/totp-required") => post(dto(api.RequireTotpRequest.codecJson, api.RequireTotpRequest.codecUeba))
      case ("POST", "/admin/enrollments") => post(dto(api.InviteRequest.codecJson, api.InviteRequest.codecUeba), IssuedEnrollment)
      case ("POST", "/indexing") => post(dto(api.SetIndexingRequest.codecJson, api.SetIndexingRequest.codecUeba), Indexing)
      case ("POST", "/admin/indexing") => post(dto(api.SetOverrideRequest.codecJson, api.SetOverrideRequest.codecUeba))
      case ("POST", Start()) => post(dto(api.SignInStartRequest.codecJson, api.SignInStartRequest.codecUeba), dto(api.SignInStarted.codecJson, api.SignInStarted.codecUeba))
      case ("POST", UserAction("enabled")) => post(dto(api.SetEnabledRequest.codecJson, api.SetEnabledRequest.codecUeba))
      case ("POST", UserAction("admin")) => post(dto(api.SetAdminRequest.codecJson, api.SetAdminRequest.codecUeba))
      case ("POST", UserAction("reset")) => post(dto(api.IssueResetRequest.codecJson, api.IssueResetRequest.codecUeba), IssuedEnrollment)
      case _ => invalid
    }
  }
}

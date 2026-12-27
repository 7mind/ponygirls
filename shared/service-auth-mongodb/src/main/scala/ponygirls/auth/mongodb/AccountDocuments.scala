package ponygirls.auth.mongodb

import java.time.Instant
import org.bson.{BsonDocument, BsonValue}
import ponygirls.auth.*
import ponygirls.auth.sso.{IdentityKey, ProviderName, RuleOutcome, StoredIdentity}
import ponygirls.mongodb.{Doc, MongoFailure, Stored}

private[mongodb] object AccountDocuments {
  import Doc.{instant as _, *}

  final class InstantOutsideRange(cause: ArithmeticException) extends ArithmeticException(cause.getMessage) {
    initCause(cause)
  }
  private def instant(value: Instant): BsonValue =
    try Doc.instant(value) catch { case cause: ArithmeticException => throw new InstantOutsideRange(cause) }

  val Owner = "owner"
  val Digest = "digest"
  val Username = "username"
  val ExpiresAt = "expiresAt"

  def document(row: StoredUser): BsonDocument = Doc("_id" -> text(row.id), "identity" -> text(row.identity), "enabled" -> flag(row.enabled))
  def user(row: Stored): StoredUser = StoredUser(row.id, row.text("identity"), row.flag("enabled"))

  def document(row: StoredSession): BsonDocument = Doc("_id" -> text(row.id), Owner -> text(row.owner), Digest -> text(row.digest),
    "passwordIdentity" -> text(row.passwordIdentity), ExpiresAt -> optional(row.expiresAt)(instant))
  def session(row: Stored): StoredSession = StoredSession(row.id, row.text(Owner), row.text(Digest), row.text("passwordIdentity"), row.instantOption(ExpiresAt))

  def document(row: StoredToken): BsonDocument = Doc("_id" -> text(row.id), Owner -> text(row.owner), Digest -> text(row.digest),
    "name" -> text(row.name), "createdAt" -> instant(row.createdAt), "revoked" -> flag(row.revoked),
    "scopes" -> texts(row.scopes), "managed" -> flag(row.managed))
  def token(row: Stored): StoredToken = StoredToken(row.id, row.text(Owner), row.text(Digest), row.text("name"), row.instant("createdAt"),
    row.flag("revoked"), row.texts("scopes"), row.flag("managed"))

  private def label[A](row: Stored, field: String, values: Array[A], spelling: A => String): A = {
    val stored = row.text(field)
    values.find(spelling(_) == stored).getOrElse(throw MongoFailure.stored(row.collection, field))
  }
  private def counter(value: FailureCounter): BsonDocument = Doc("failures" -> int(value.failures), "failedAt" -> optional(value.failedAt)(instant))
  private def counter(row: Stored, field: String): FailureCounter = {
    val stored = row.nested(field)
    FailureCounter(stored.int("failures"), stored.instantOption("failedAt"))
  }
  def document(row: StoredImperativeUser): BsonDocument = Doc("_id" -> text(row.id), "status" -> text(row.status.text), "email" -> text(row.email),
    "passwordHash" -> text(row.passwordHash),
    "totp" -> Doc("keyId" -> text(row.totp.keyId), "nonce" -> bytes(row.totp.nonce), "data" -> bytes(row.totp.data)),
    "totpLastStep" -> long(row.totpLastStep), "totpRequired" -> flag(row.totpRequired), "admin" -> flag(row.admin),
    "passwordFailures" -> counter(row.passwordFailures), "totpFailures" -> counter(row.totpFailures), "recoveryFailures" -> counter(row.recoveryFailures),
    "createdAt" -> instant(row.createdAt), "createdVia" -> text(row.createdVia.text), "createdBy" -> optional(row.createdBy)(text),
    "approvedBy" -> optional(row.approvedBy)(text), "approvedAt" -> optional(row.approvedAt)(instant),
    "credentialsAt" -> instant(row.credentialsAt), "updatedAt" -> instant(row.updatedAt))
  def imperativeUser(row: Stored): StoredImperativeUser = {
    val totp = row.nested("totp")
    StoredImperativeUser(row.id, label(row, "status", AccountStatus.values, _.text), row.text("email"), row.text("passwordHash"),
      SealedTotp(totp.text("keyId"), totp.bytes("nonce"), totp.bytes("data")), row.long("totpLastStep"), row.flag("totpRequired"), row.flag("admin"),
      counter(row, "passwordFailures"), counter(row, "totpFailures"), counter(row, "recoveryFailures"), row.instant("createdAt"),
      label(row, "createdVia", CreatedVia.values, _.text), row.textOption("createdBy"), row.textOption("approvedBy"), row.instantOption("approvedAt"),
      row.instant("credentialsAt"), row.instant("updatedAt"))
  }

  def document(row: StoredEnrollment): BsonDocument = Doc("_id" -> text(row.id), Digest -> text(row.digest), Username -> text(row.username),
    "kind" -> text(row.kind.text), "createdBy" -> text(row.createdBy), "createdAt" -> instant(row.createdAt), ExpiresAt -> instant(row.expiresAt))
  def enrollment(row: Stored): StoredEnrollment = StoredEnrollment(row.id, row.text(Digest), row.text(Username),
    label(row, "kind", EnrollmentKind.values, _.text), row.text("createdBy"), row.instant("createdAt"), row.instant(ExpiresAt))

  /** `_id` is the digest of the identity's key. */
  def document(row: StoredIdentity): BsonDocument = Doc("_id" -> text(row.key.digest), "provider" -> text(row.key.provider.value),
    "scope" -> text(row.key.scope), "subject" -> text(row.key.subject), "account" -> optional(row.account)(text), "login" -> optional(row.login)(text),
    "name" -> optional(row.name)(text), "email" -> optional(row.email)(text), "outcome" -> text(row.outcome.text), "rule" -> optional(row.rule)(text),
    "createdAt" -> instant(row.createdAt), "checkedAt" -> instant(row.checkedAt))
  /** A document whose parts are not those of its `_id` is a fault, never a row of another identity. */
  def identity(row: Stored): StoredIdentity = {
    val provider = ProviderName.parse(row.text("provider")).getOrElse(throw MongoFailure.stored(row.collection, "provider"))
    val key = IdentityKey(provider, row.text("scope"), row.text("subject"))
    RowChecks.identity(key)
    if (key.digest != row.id) throw MongoFailure.stored(row.collection, "_id")
    StoredIdentity(key, row.textOption("account"), row.textOption("login"), row.textOption("name"), row.textOption("email"),
      label(row, "outcome", RuleOutcome.values, _.text), row.textOption("rule"), row.instant("createdAt"), row.instant("checkedAt"))
  }
}

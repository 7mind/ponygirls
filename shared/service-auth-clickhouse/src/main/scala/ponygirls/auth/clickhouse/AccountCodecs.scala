package ponygirls.auth.clickhouse

import io.circe.{Decoder, DecodingFailure, HCursor, Json}
import java.time.Instant
import java.util.Base64
import ponygirls.auth.*
import ponygirls.auth.sso.{IdentityKey, ProviderName, RuleOutcome, StoredIdentity}
import ponygirls.clickhouse.Columns
import scala.util.Try

/** The bodies of the account rows: each the whole row as one JSON object (a preference row alone is its typed columns
  * and has no body). A row is written with every field and read
  * strictly: a body that is no such object, or a field that is absent or of another type, is no row but a fault of the
  * store, never a default. Instants are the ISO-8601 texts `Instant` writes, kept as given (the tables keep
  * microseconds; the account logic truncates to them before it writes); byte strings are base64; an absent value is
  * `null`. A failure never carries the body: it holds password hashes and sealed secrets.
  *
  * These are the bodies of layout 2 ([[ClickHouseAccounts.LayoutVersion]]): a session's has its end (`expires`, an
  * instant or `null`), a token's its scopes (`scopes`, a list of texts in the token's order) and whether configuration
  * manages it (`managed`). A body of layout 1, which has none of the three, is unreadable here as any body with an
  * absent field is: the store it is in is refused when it is opened (`ClickHouseAccounts.initialize`). */
private[clickhouse] object AccountCodecs {
  private type Read[A] = Decoder.Result[A]
  private def field[A](c: HCursor, name: String)(using decoder: Decoder[A]): Read[A] = c.downField(name).success match {
    case Some(found) => decoder(found)
    case None => Left(DecodingFailure("absent field", c.history))
  }
  private def labelled[A](c: HCursor, name: String, values: Array[A], label: A => String): Read[A] =
    field[String](c, name).flatMap(stored => values.find(label(_) == stored).toRight(DecodingFailure("unknown label", c.history)))
  private given Decoder[Instant] = Decoder.decodeString.emap(text => Try(Instant.parse(text)).toEither.left.map(_ => "no instant"))
  private def instant(value: Instant): Json = Json.fromString(value.toString)
  private def optional[A](value: Option[A])(json: A => Json): Json = value.fold(Json.Null)(json)
  private def bytes(c: HCursor, name: String): Read[Array[Byte]] =
    field[String](c, name).flatMap(text => Try(Base64.getDecoder.decode(text)).toEither.left.map(_ => DecodingFailure("no base64", c.history)))
  private def bytes(value: Array[Byte]): Json = Json.fromString(Base64.getEncoder.encodeToString(value))
  private def read[A](kind: String, body: String)(decode: HCursor => Read[A]): A =
    io.circe.parser.parse(body).flatMap(json => decode(json.hcursor)).getOrElse(RowChecks.refuse(s"an unreadable row of $kind"))

  def encode(row: StoredUser): String = Json.obj("id" -> Json.fromString(row.id), "identity" -> Json.fromString(row.identity),
    "enabled" -> Json.fromBoolean(row.enabled)).noSpaces
  def user(kind: String, body: String): StoredUser = read(kind, body) { c =>
    for { id <- field[String](c, "id"); identity <- field[String](c, "identity"); enabled <- field[Boolean](c, "enabled") } yield StoredUser(id, identity, enabled)
  }

  def encode(row: StoredSession): String = Json.obj("id" -> Json.fromString(row.id), "owner" -> Json.fromString(row.owner),
    "digest" -> Json.fromString(row.digest), "passwordIdentity" -> Json.fromString(row.passwordIdentity), "expires" -> optional(row.expiresAt)(instant)).noSpaces
  def session(kind: String, body: String): StoredSession = read(kind, body) { c =>
    for {
      id <- field[String](c, "id"); owner <- field[String](c, "owner"); digest <- field[String](c, "digest")
      passwordIdentity <- field[String](c, "passwordIdentity"); expires <- field[Option[Instant]](c, "expires")
    } yield StoredSession(id, owner, digest, passwordIdentity, expires)
  }

  def encode(row: StoredToken): String = Json.obj("id" -> Json.fromString(row.id), "owner" -> Json.fromString(row.owner),
    "digest" -> Json.fromString(row.digest), "name" -> Json.fromString(row.name), "createdAt" -> instant(row.createdAt),
    "revoked" -> Json.fromBoolean(row.revoked), "scopes" -> Json.arr(row.scopes.map(Json.fromString)*), "managed" -> Json.fromBoolean(row.managed)).noSpaces
  def token(kind: String, body: String): StoredToken = read(kind, body) { c =>
    for {
      id <- field[String](c, "id"); owner <- field[String](c, "owner"); digest <- field[String](c, "digest"); name <- field[String](c, "name")
      createdAt <- field[Instant](c, "createdAt"); revoked <- field[Boolean](c, "revoked")
      scopes <- field[Vector[String]](c, "scopes"); managed <- field[Boolean](c, "managed")
    } yield StoredToken(id, owner, digest, name, createdAt, revoked, scopes, managed)
  }

  private def counter(value: FailureCounter): Json = Json.obj("failures" -> Json.fromInt(value.failures), "failedAt" -> optional(value.failedAt)(instant))
  private def counter(c: HCursor, name: String): Read[FailureCounter] = c.downField(name).success.toRight(DecodingFailure("absent field", c.history)).flatMap { found =>
    for { failures <- field[Int](found, "failures"); failedAt <- field[Option[Instant]](found, "failedAt") } yield FailureCounter(failures, failedAt)
  }
  def encode(row: StoredImperativeUser): String = Json.obj(
    "id" -> Json.fromString(row.id), "status" -> Json.fromString(row.status.text), "email" -> Json.fromString(row.email),
    "passwordHash" -> Json.fromString(row.passwordHash),
    "totp" -> Json.obj("keyId" -> Json.fromString(row.totp.keyId), "nonce" -> bytes(row.totp.nonce), "secret" -> bytes(row.totp.data)),
    "totpLastStep" -> Json.fromLong(row.totpLastStep), "totpRequired" -> Json.fromBoolean(row.totpRequired), "admin" -> Json.fromBoolean(row.admin),
    "passwordFailures" -> counter(row.passwordFailures), "totpFailures" -> counter(row.totpFailures), "recoveryFailures" -> counter(row.recoveryFailures),
    "createdAt" -> instant(row.createdAt), "createdVia" -> Json.fromString(row.createdVia.text), "createdBy" -> optional(row.createdBy)(Json.fromString),
    "approvedBy" -> optional(row.approvedBy)(Json.fromString), "approvedAt" -> optional(row.approvedAt)(instant),
    "credentialsAt" -> instant(row.credentialsAt), "updatedAt" -> instant(row.updatedAt)).noSpaces
  def imperativeUser(kind: String, body: String): StoredImperativeUser = read(kind, body) { c =>
    for {
      id <- field[String](c, "id"); status <- labelled(c, "status", AccountStatus.values, _.text); email <- field[String](c, "email")
      passwordHash <- field[String](c, "passwordHash")
      totp <- c.downField("totp").success.toRight(DecodingFailure("absent field", c.history))
      keyId <- field[String](totp, "keyId"); nonce <- bytes(totp, "nonce"); secret <- bytes(totp, "secret")
      totpLastStep <- field[Long](c, "totpLastStep"); totpRequired <- field[Boolean](c, "totpRequired"); admin <- field[Boolean](c, "admin")
      passwordFailures <- counter(c, "passwordFailures"); totpFailures <- counter(c, "totpFailures"); recoveryFailures <- counter(c, "recoveryFailures")
      createdAt <- field[Instant](c, "createdAt"); createdVia <- labelled(c, "createdVia", CreatedVia.values, _.text)
      createdBy <- field[Option[String]](c, "createdBy"); approvedBy <- field[Option[String]](c, "approvedBy")
      approvedAt <- field[Option[Instant]](c, "approvedAt"); credentialsAt <- field[Instant](c, "credentialsAt"); updatedAt <- field[Instant](c, "updatedAt")
    } yield StoredImperativeUser(id, status, email, passwordHash, SealedTotp(keyId, nonce, secret), totpLastStep, totpRequired, admin,
      passwordFailures, totpFailures, recoveryFailures, createdAt, createdVia, createdBy, approvedBy, approvedAt, credentialsAt, updatedAt)
  }

  def encode(row: StoredEnrollment): String = Json.obj("id" -> Json.fromString(row.id), "digest" -> Json.fromString(row.digest),
    "username" -> Json.fromString(row.username), "kind" -> Json.fromString(row.kind.text), "createdBy" -> Json.fromString(row.createdBy),
    "createdAt" -> instant(row.createdAt), "expiresAt" -> instant(row.expiresAt)).noSpaces
  def enrollment(kind: String, body: String): StoredEnrollment = read(kind, body) { c =>
    for {
      id <- field[String](c, "id"); digest <- field[String](c, "digest"); username <- field[String](c, "username")
      label <- labelled(c, "kind", EnrollmentKind.values, _.text); createdBy <- field[String](c, "createdBy")
      createdAt <- field[Instant](c, "createdAt"); expiresAt <- field[Instant](c, "expiresAt")
    } yield StoredEnrollment(id, digest, username, label, createdBy, createdAt, expiresAt)
  }

  def encode(row: StoredIdentity): String = Json.obj("provider" -> Json.fromString(row.key.provider.value), "scope" -> Json.fromString(row.key.scope),
    "subject" -> Json.fromString(row.key.subject), "account" -> optional(row.account)(Json.fromString), "login" -> optional(row.login)(Json.fromString),
    "name" -> optional(row.name)(Json.fromString), "email" -> optional(row.email)(Json.fromString), "outcome" -> Json.fromString(row.outcome.text),
    "rule" -> optional(row.rule)(Json.fromString), "createdAt" -> instant(row.createdAt), "checkedAt" -> instant(row.checkedAt)).noSpaces
  def identity(kind: String, body: String): StoredIdentity = read(kind, body) { c =>
    for {
      provider <- field[String](c, "provider").flatMap(text => ProviderName.parse(text).toRight(DecodingFailure("no provider name", c.history)))
      scope <- field[String](c, "scope"); subject <- field[String](c, "subject"); account <- field[Option[String]](c, "account")
      login <- field[Option[String]](c, "login"); name <- field[Option[String]](c, "name"); email <- field[Option[String]](c, "email")
      outcome <- labelled(c, "outcome", RuleOutcome.values, _.text); rule <- field[Option[String]](c, "rule")
      createdAt <- field[Instant](c, "createdAt"); checkedAt <- field[Instant](c, "checkedAt")
    } yield StoredIdentity(IdentityKey(provider, scope, subject), account, login, name, email, outcome, rule, createdAt, checkedAt)
  }

  /** A choice as the typed columns of a preference row spell it. */
  def choice(value: IndexingChoice): String = value match {
    case IndexingChoice.Inherit => "inherit"
    case IndexingChoice.Enable => "enabled"
    case IndexingChoice.Disable => "disabled"
  }
  /** A preference is its row's typed columns, and nothing else: `s1` the account's choice, `s2` the administrator's
    * override, `n1` the epoch, which is what a statement of another adapter reads ([[IndexingPreferenceLayout]]). The
    * body of the row is empty, so that the preference has one form in the store. */
  def columns(row: IndexingPreference): Columns = Columns.empty.copy(s1 = choice(row.choice), s2 = choice(row.overrideChoice), n1 = row.epoch)
  def preference(kind: String, columns: Columns): IndexingPreference = {
    def chosen(word: String): IndexingChoice = IndexingChoice.values.find(choice(_) == word).getOrElse(RowChecks.refuse(s"an unreadable row of $kind"))
    if (columns.n1 < 0) RowChecks.refuse(s"an unreadable row of $kind")
    IndexingPreference(chosen(columns.s1), chosen(columns.s2), columns.n1)
  }
}

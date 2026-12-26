package ponygirls.auth

import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.sso.{IdentityKey, StoredIdentity}

/** What the tables of `AccountSql` and `ImperativeAccountSql` refuse of a value or of a row, stated in Scala for the
  * stores that have no schema of their own to refuse it: the in-memory rows of this module and the ClickHouse rows of
  * `shared/service-auth-clickhouse`. Each refusal is a fault, as a failed statement is: an exception that is no
  * `AccountFailure`, raised before the rows change. What is unique is the store's own to keep: it needs the rows. */
private[auth] object RowChecks {
  private val Sha256Hex = "[0-9a-f]{64}"
  def refuse(constraint: String): Nothing = throw new IllegalStateException("account rows: " + constraint)
  /** PostgreSQL text holds no U+0000: a statement that is given one fails, a read as well as a write. */
  def text(values: String*): Unit = if (values.exists(_.indexOf('\u0000') >= 0)) refuse("text with U+0000")
  /** The tables' check of a digest column: 64 lower-case hexadecimal digits. */
  def hex64(value: String): Unit = if (!value.matches(Sha256Hex)) refuse("not 64 lower-case hexadecimal digits")

  /** A fingerprint of the declared directory. */
  def fingerprint(row: StoredUser): Unit = {
    text(row.id)
    hex64(row.identity)
  }
  def session(row: StoredSession): Unit = {
    text(row.id, row.owner)
    hex64(row.digest)
    hex64(row.passwordIdentity)
  }
  /** A scope is a text of the table's `text[]`: it holds no U+0000. The table refuses nothing else of a token's
    * scopes, and nothing of whether configuration manages it or of a session's end. */
  def token(row: StoredToken): Unit = {
    text(row.id, row.owner, row.name)
    text(row.scopes*)
    hex64(row.digest)
  }
  /** The text columns of an imperative user's row. */
  def texts(row: StoredImperativeUser): Unit =
    text((Vector(row.id, row.email, row.passwordHash, row.totp.keyId) ++ row.createdBy ++ row.approvedBy)*)
  /** The checks of the imperative users' table on a row; the e-mail address is measured in characters, as the table
    * measures it. */
  def checked(row: StoredImperativeUser): Unit = {
    val emailLength = row.email.codePointCount(0, row.email.length)
    if (!row.id.matches(ImperativePolicy.UsernamePattern)) refuse("a user id outside the username pattern")
    if (emailLength < ImperativePolicy.EmailMinimumLength || emailLength > ImperativePolicy.EmailMaximumLength) refuse("the length of an e-mail address")
    if (FailurePath.values.exists(path => row.counter(path).failures < 0)) refuse("a negative failure counter")
    if (row.status == AccountStatus.Pending && row.admin) refuse("a pending administrator")
  }
  def enrollment(row: StoredEnrollment): Unit = {
    text(row.id, row.digest, row.username, row.createdBy)
    hex64(row.digest)
  }

  private val IdentityName = "[a-z][a-z0-9-]{0,31}"
  private val IdentityPartMaximum = 255
  private val IdentityDisplayMaximum = 254
  private def characters(value: String): Int = value.codePointCount(0, value.length)
  /** The key of an identity, checked before its digest is a row's key: the digest of a part that has no UTF-8 form
    * does not exist, and a store that looked a key up unchecked would answer for a key it can never hold. */
  def identity(key: IdentityKey): Unit = {
    if (!key.provider.value.matches(IdentityName)) refuse("a provider name outside its pattern")
    Vector(key.scope, key.subject).foreach { part =>
      text(part)
      if (part.isEmpty || characters(part) > IdentityPartMaximum) refuse("the length of an identity's scope or subject")
      if (part.exists(_.isControl)) refuse("a control character in an identity's scope or subject")
      if (!UTF_8.newEncoder().canEncode(part)) refuse("an identity's scope or subject that UTF-8 cannot encode")
    }
  }
  /** The checks of the identities' table on a row, and what the table leaves to this code (a control character in a
    * part of the key); the display values are measured in characters, as the table measures them. */
  def identity(row: StoredIdentity): Unit = {
    identity(row.key)
    text((row.account ++ row.login ++ row.name ++ row.email ++ row.rule).toSeq*)
    if (!row.account.forall(_.matches(ImperativePolicy.UsernamePattern))) refuse("an identity's account outside the username pattern")
    if ((row.login ++ row.name ++ row.email).exists(characters(_) > IdentityDisplayMaximum)) refuse("the length of an identity's login, name or e-mail address")
    if (!row.rule.forall(_.matches(IdentityName))) refuse("an identity's rule outside the rule-name pattern")
  }
}

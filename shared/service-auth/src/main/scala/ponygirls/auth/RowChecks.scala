package ponygirls.auth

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
}

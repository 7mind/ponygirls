package ponygirls.auth.clickhouse

/** The name space of the account storage in a service's `control` table: every kind that starts with `account.`, and no
  * other. Another adapter of the same table takes a prefix of its own and never writes one of these kinds; it may read
  * them at its unit's snapshot (an index bound to the accounts' indexing preferences does).
  *
  * A `control` table belongs to one service (one database for each service, design 5.1), as the tables of `AccountSql`
  * and `ImperativeAccountSql` belong to one database: the rows of those tables carry no service name, and neither do
  * these. The indexing preferences do carry one in their key, as `ponygirls_indexing_preferences` has its `service`
  * column.
  *
  * Keys. An id is the key itself where the id is the whole key. An owner inside a longer key is its ''owner key'': the
  * SHA-256 of the UTF-8 form of the id, 64 lower-case hexadecimal digits, so that a key has one reading whatever the id
  * holds. Every body is the whole row as a JSON object ([[AccountCodecs]]); a row that keeps another row's key in its
  * body says so below.
  */
object AccountKinds {
  /** The prefix of every kind of this adapter. */
  val Prefix = "account."
  /** The layout of these kinds. One row, key `version`; its body is the version number ([[ClickHouseAccounts.initialize]]). */
  val Layout = "account.layout"
  /** The fingerprints of the declared directory (`ponygirls_account_users`). Key: the user id. */
  val User = "account.user"
  /** The browser sessions (`ponygirls_account_sessions`). Key: the session's digest. */
  val Session = "account.session"
  /** One row for each session, by its id. Key: the session id. Body: the session's digest. */
  val SessionId = "account.session-id"
  /** One row for each session, under its owner. Key: `<owner key>/<digest>`. Body: the session's row. */
  val SessionOwner = "account.session-owner"
  /** The issued tokens (`ponygirls_account_tokens`). Key: the token's digest. */
  val Token = "account.token"
  /** One row for each token, by its id. Key: the token id. Body: the token's digest. */
  val TokenId = "account.token-id"
  /** One row for each token, under its owner. Key: `<owner key>/<token id>`. Body: the token's row. */
  val TokenOwner = "account.token-owner"
  /** The imperative users (`ponygirls_imperative_users`). Key: the user id, which is the username. */
  val ImperativeUser = "account.imperative-user"
  /** The pending invitations and resets (`ponygirls_imperative_enrollments`). Key: the enrollment id. */
  val Enrollment = "account.enrollment"
  /** The indexing preferences (`ponygirls_indexing_preferences`). Key: `<service>/<owner key>`, where `<service>` is the
    * service's name in the preferences (`manure`, `haystack`, `chronicle`, `blabber`). Besides the body, for another
    * adapter's own statement at a snapshot: `s1` the account's choice and `s2` the administrator's override, each
    * `inherit`, `enabled` or `disabled`, and `n1` the epoch. The override decides, then the choice, then the service's
    * default. */
  val IndexingPreference = "account.indexing-preference"

  /** `<service>/`: the keys of one service's indexing preferences. */
  def preferencePrefix(service: String): String = service + "/"
}

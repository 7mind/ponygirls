package ponygirls.auth

import java.util.UUID

/** How the id of an issued token is made. A token's id is a text unique among the store's tokens; the library never
  * reads an id's form (sessions keep `session-` and a random UUID). */
enum TokenIds {
  /** `issued-` and a random UUID: the standard. */
  case Prefixed
  /** A random UUID in its canonical text, for a service whose protocol and receipts name a token by a UUID. */
  case Uuid
  private[auth] def make(): String = this match {
    case Prefixed => "issued-" + UUID.randomUUID().toString
    case Uuid => UUID.randomUUID().toString
  }
}

/** What the state of an owner means for its tokens. */
enum OwnerTokens {
  /** The standard. An installation revokes the issued tokens of every owner of its scope that is not eligible (not
    * enabled, or no human), and so does the imperative core when an administrator disables an account
    * (`AccountSessions.revokeTokens`); they stay revoked. A bearer authenticates only while its owner is eligible in
    * the directory and the owner's entry is the one last installed (the fingerprint row; an imperative entry has
    * none and is judged by the directory alone). */
  case Revoked
  /** Nothing revokes a token for its owner's state: an installation leaves the tokens of an owner that is not
    * eligible, and the core's `revokeTokens` does nothing. A bearer is refused exactly while its owner is not eligible
    * in the directory the check is given, and authenticates again once it is. The fingerprint is not asked for a
    * token; it still binds every session.
    *
    * '''What it does not fence''' (design amendment A4). The directory of a check is the checking process's own. A
    * process whose declaration is older than the one last installed, and still has an owner enabled whom a later
    * installation disabled or removed, accepts that owner's tokens under this rule: under `Revoked` the fingerprint
    * refuses them. A service that chooses `Gated` must therefore gate every check of a token, in the unit of the
    * check, by state that the installing unit writes (a row of its own that every process reads), and refuse the
    * token while that state has the owner disabled. */
  case Gated
}

/** Which presented values are looked up as the secret of a token at all. A lookup is by the SHA-256 digest of the
  * value whatever its form, so a wider form admits nothing that has no row: it decides only whether the store is
  * asked. A session's secret is always of the canonical form, which the library makes. */
sealed trait BearerForm {
  private[auth] def admits(secret: String): Boolean
}
object BearerForm {
  /** The form of the secrets the library makes (`Secrets.canonical`: 43 characters of base64url that decode to 32
    * bytes): the standard. */
  case object Canonical extends BearerForm {
    private[auth] def admits(secret: String): Boolean = Secrets.canonical(secret)
  }
  /** The canonical form, and besides it what `form` admits: for a service whose configuration manages tokens with
    * secrets of another form. The canonical form is always admitted, so that an issued token is looked up whatever
    * `form` says. `form` must admit the secret of every stored managed row (design amendment A7): it states the
    * characters and the lengths of the configured secrets, and no rule that the configuration applies besides them
    * when it reads a secret (a count of distinct characters, the place of the file), or a row stored under an earlier
    * such rule is never looked up. It is called with whatever a caller presented and must not fail. */
  final case class Also(form: String => Boolean) extends BearerForm {
    private[auth] def admits(secret: String): Boolean = Secrets.canonical(secret) || form(secret)
  }
}

/** What an installation of the declared directory does to the sessions (design `20261201-1843`, 2.9). */
enum AccountInstallation {
  /** The standard. An installation that changes its scope (the declared owners and the owners with a fingerprint
    * row) removes the sessions of that scope that are not live; the sessions of every other owner, an imperative
    * account's among them, are never touched, and an installation that finds every fingerprint current reads no
    * session. */
  case Scoped
  /** Besides what `Scoped` does, an installation ends every stored session that is not live under the merged
    * directory: the declared users being installed and, while the imperative accounts are on, the active imperative
    * accounts. That is a session whose owner is not of standing in that directory, whose password identity is not
    * its owner's, or whose end has passed by the store's clock. With the accounts off no imperative account is in
    * the directory, and their sessions end; with them on, the session of an active imperative account stays. Such an
    * installation is given whether the imperative accounts are on (`AccountStore.install`, the storages' `checked`
    * installations): one that is not given it (`AccountStore.installDeclared`, `AccountSql.reconcile`) is refused
    * `config` under this rule, before anything is read.
    *
    * '''What it reads and what it holds.''' The sessions are read once under the directory's exclusion; the owners
    * of those that are not live then join the installation's one call of the lock order, and the sessions are read
    * again and judged under it. So a session is ended only under its owner's exclusion, and a session that a unit
    * of another owner makes after the first reading, for an owner the installing process does not have of standing,
    * is not judged by this installation: a service that needs such a sign-in refused gates it by state the
    * installing unit writes (`AccountEffects.installing`). An installation that finds nothing to end reads the
    * sessions once and takes no owner's exclusion for them. */
  case Sweeping
}

/** The choices of one service about its tokens, given where the service builds its account storage (`AccountSql.under`,
  * `SharedAccountStorage`, `MemoryAccountStorage`, the ClickHouse storage). There is no default: a service states every
  * rule, or [[AccountRules.standard]], which the entry points without rules mean.
  *
  *  - `scopes`: whether the service admits a list of scopes for a token it issues. The library keeps a token's scopes
  *    in their order and answers them unchanged; it compares no scope and derives no right from one. Whatever the rule
  *    says, a list is one to sixteen distinct non-empty texts without control characters ([[AccountScopes.wellFormed]]).
  *    A list the rule refuses is `invalid`, before any lock and any write.
  *  - `tokenIds`, `ownerTokens`, `bearerForm`, `installation`: see each.
  *
  * No rule value changes these: the name of an issued token is 1 to 128 characters, none of them a control character
  * (another name is `invalid` before anything is written; the name of a token that configuration manages is kept as
  * its row gives it); of the issued tokens of an owner that are revoked the 100 newest are kept, by creation time and
  * then id, and the others removed when one more token of the owner is revoked; an owner holds at most 100 tokens that are not revoked, issued and managed together
  * (an issue beyond it is `invalid`); a token that configuration manages is not revoked (`forbidden`) and is neither
  * revoked for its owner's state nor removed with the revoked ones; a session is live only before its end, by the
  * store's clock, and only the session of a provider sign-in is given an end (`establish` with a lifetime). */
final case class AccountRules(scopes: Vector[String] => Boolean, tokenIds: TokenIds, ownerTokens: OwnerTokens, bearerForm: BearerForm,
  installation: AccountInstallation)
object AccountRules {
  /** The rules of a service with one authority, as the library was before a service could state another: tokens carry
    * `AccountScopes.Api` and no other list, ids are `issued-<uuid>`, an owner that is not eligible has its tokens
    * revoked, only a canonical secret is looked up, and an installation touches the sessions of its scope alone. */
  val standard: AccountRules = AccountRules(_ == AccountScopes.Api, TokenIds.Prefixed, OwnerTokens.Revoked, BearerForm.Canonical, AccountInstallation.Scoped)
}

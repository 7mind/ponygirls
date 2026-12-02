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

/** The choices of one service about its tokens, given where the service builds its account storage (`AccountSql.under`,
  * `SharedAccountStorage`, `MemoryAccountStorage`, the ClickHouse storage). There is no default: a service states every
  * rule, or [[AccountRules.standard]], which the entry points without rules mean.
  *
  *  - `scopes`: whether the service admits a list of scopes for a token it issues. The library keeps a token's scopes
  *    in their order and answers them unchanged; it compares no scope and derives no right from one. Whatever the rule
  *    says, a list is one to sixteen distinct non-empty texts without control characters ([[AccountScopes.wellFormed]]).
  *    A list the rule refuses is `invalid`, before any lock and any write.
  *  - `tokenIds`: see each.
  *
  * No rule value changes these: an owner holds at most 100 tokens that are not revoked, issued and managed together
  * (an issue beyond it is `invalid`); a token that configuration manages is not revoked (`forbidden`) and is neither
  * revoked for its owner's state nor removed with the revoked ones; a session is live only before its end, by the
  * store's clock, and no operation gives a session an end. */
final case class AccountRules(scopes: Vector[String] => Boolean, tokenIds: TokenIds)
object AccountRules {
  /** The rules of a service with one authority, as the library was before a service could state another: tokens carry
    * `AccountScopes.Api` and no other list, ids are `issued-<uuid>`, an owner that is not eligible has its tokens
    * revoked, the 100 newest revoked tokens of an owner are kept, a name holds no control character, and only a
    * canonical secret is looked up. */
  val standard: AccountRules = AccountRules(_ == AccountScopes.Api, TokenIds.Prefixed)
}

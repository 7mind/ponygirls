package ponygirls.auth.sso

import java.time.Instant

/** One identity as the store keeps it. `account`: the imperative account it signs in to. For an identity that
  * configuration assigns to a declared user: none, or the account it signed in to before, where that account was
  * kept: it is disabled, and nobody can sign in to it. `login`, `name`, `email`: what the provider reported at the
  * last check, for display, never compared. `outcome`, `rule`: the judgement of the last check (`rule` none: no rule
  * matched, or configuration assigned the identity). `createdAt`: for a row with an account, the `createdAt` of that
  * account's row, which is what binds the two. `checkedAt`: the last time the provider vouched for the identity here. */
private[auth] final case class StoredIdentity(key: IdentityKey, account: Option[String], login: Option[String],
  name: Option[String], email: Option[String], outcome: RuleOutcome, rule: Option[String], createdAt: Instant, checkedAt: Instant)

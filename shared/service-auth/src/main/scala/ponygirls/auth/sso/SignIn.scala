package ponygirls.auth.sso

import ponygirls.auth.SignedIn

/** Why a provider sign-in that reached the rows gave no session and no application. One answer to the browser. */
enum SignInRefusal(val word: String) {
  /** A rule, or `otherwise`, denies. */
  case Denied extends SignInRefusal("denied")
  /** The account is disabled, or its declared user cannot hold a session. */
  case Disabled extends SignInRefusal("disabled")
  /** The cap of imperative rows. */
  case Full extends SignInRefusal("full")
  /** No free username among the candidates. */
  case NoName extends SignInRefusal("no-name")
}

enum ProviderSignIn {
  case Established(signedIn: SignedIn, created: Boolean)
  /** The rules send the identity to review and no administrator has approved the account. `byRule`: a rule named it. */
  case Waiting(username: String, created: Boolean, byRule: Boolean)
  case Refused(refusal: SignInRefusal, account: Option[String])
  /** An application that no rule names would be created and the window of new applications is full. */
  case Deferred
  /** The name of a waiting application was taken by configuration or by retained data; the application is deleted. */
  case Superseded
}

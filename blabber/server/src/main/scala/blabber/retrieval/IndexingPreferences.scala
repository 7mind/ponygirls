package blabber.retrieval

/** The port of the indexing preference (design 8.2, owner decision Q207): whether an account's messages are indexed, each
  * under its sender's answer. Read when a message is projected: at its post and at the projection of every retained
  * message at start. Before the account unit the only implementation answers one constant from the configuration, so an
  * answer cannot change while the server runs; the account unit replaces it with the shared library's account-controlled
  * form ("For the accounts unit" in `blabber/README.md`, ruling R48). */
trait IndexingPreferences {
  def indexed(account: String): Boolean
}
object IndexingPreferences {
  /** `indexing.defaultEnabled` of the configuration, for every account. */
  def configured(defaultEnabled: Boolean): IndexingPreferences = (_: String) => defaultEnabled
}

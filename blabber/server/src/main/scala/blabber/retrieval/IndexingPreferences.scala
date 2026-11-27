package blabber.retrieval

import cats.effect.IO
import fs2.Stream

/** The port of the indexing preference (design 8.2, owner decision Q207): whether an account's messages are indexed, each
  * under its sender's answer. Off means: not embedded and not found by anybody; delivery and history are unaffected.
  * The account unit implements it over the shared account tables ("For the accounts unit" in `blabber/README.md`). */
trait IndexingPreferences {
  /** The account's answer now. Read under the lock of the room whose message is projected. */
  def indexed(account: String): Boolean
  /** Each account whose answer changed, emitted after the change: [[indexed]] answers the new value by then. */
  def changes: Stream[IO, String]
}
object IndexingPreferences {
  /** Before the account unit: one answer for every account, `indexing.defaultEnabled` of the configuration, which never
    * changes while the server runs. */
  def configured(defaultEnabled: Boolean): IndexingPreferences = new IndexingPreferences {
    def indexed(account: String): Boolean = defaultEnabled
    def changes: Stream[IO, String] = Stream.empty
  }
}

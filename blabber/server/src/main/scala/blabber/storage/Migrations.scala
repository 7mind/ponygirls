package blabber.storage

import blabber.domain.ConfigFault
import cats.effect.IO
import java.nio.charset.StandardCharsets
import ponygirls.runtime.{JdbcDatabase, Migration}

/** The service's schema: the SQL files of `blabber/migrations`, read from the class path and applied through the
  * shared runtime's ledger (ordered, append-only, checksummed; an unknown or modified history fails closed); then, in one
  * transaction, the shared account tables (sessions, issued tokens, the declared directory, imperative accounts, the
  * indexing preferences) by their own versioned initialisers, as Haystack carries them. Nothing of it needs a superuser. */
object Migrations {
  val Namespace = "blabber"
  private val versions = Vector("0001-initial")

  private def load(name: String): String = {
    val resource = Option(getClass.getResourceAsStream("/" + name + ".sql")).getOrElse(throw ConfigFault("missing migration resource"))
    try new String(resource.readAllBytes(), StandardCharsets.UTF_8) finally resource.close()
  }
  def initialize(database: JdbcDatabase): IO[Unit] =
    IO.blocking(versions.zipWithIndex.map { case (name, index) => Migration(index + 1, name, load(name)) }.toList)
      .flatMap(database.migrate(Namespace, _)) *> database.transaction { c =>
        ponygirls.auth.AccountSql.initialize(c)
        ponygirls.auth.ImperativeAccountSql.initialize(c)
        ponygirls.auth.IndexingPreferenceSql.initialize(c)
      }
}

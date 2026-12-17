package chronicle.storage.clickhouse

import cats.effect.{ExitCode, IO}
import chronicle.{ConfigFile, DomainError, Main, NativeRelease, NativeStoreSettings}
import chronicle.plugins.StoreLaunch
import ponygirls.runtime.StartFailure
import ponygirls.runtime.StartFailure.stage

/** The verbs of a released ClickHouse configuration ([[ClickHouseRelease]]), over the file `Main` read once in its stage
  * `config` (after it judged what it judges of a verb's arguments): `serve` is `Main.ownedServing` with its workers, the
  * strict search commands and `collect-store` are `Main.ownedCommand` on the selected launcher
  * ([[ClickHouseSelectedStore.launch]]), which also judges their arguments before anything is contacted.
  *
  * Refused typed, after the configuration is read and before any store, model or JDBC handle is asked for (the owner's
  * rule, Q660: a typed refusal with a line of the operator's page where a mechanism or an acceptance does not exist):
  *  - `serve-standby` (`config`): one serving process a ClickHouse database; a second is neither supported nor detected;
  *  - `migrate`, `reseed-claim-order`, `count-embedding-change` (`config`): PostgreSQL's own tools.
  *
  * Its failures are named by the launcher's classification ([[ClickHouseSelectedFailures.launcher]]), in the foreground and
  * in the background, before the common names: a typed answer of this store reaches the process line with its code. */
private[chronicle] object ClickHouseReleaseLaunch extends NativeRelease.Owned {
  private val Strict = Set("search-fill", "search-verify", "search-verify-held", ClickHouseCollectionControl.CommandName)
  private val PostgresOnly = Set("migrate", "reseed-claim-order", "count-embedding-change")

  /** What PostgreSQL's own verbs answer on a ClickHouse configuration. */
  private val PostgresVerb = "this verb belongs to PostgreSQL: the selected ClickHouse store has no schema to migrate, no claim order to reseed and nothing to count"
  /** What `serve-standby` answers on a ClickHouse configuration. */
  private val Standby = "a standby is not offered on ClickHouse: one serving process a ClickHouse database"

  val verbs: Set[String] = Set("search-verify-held", ClickHouseCollectionControl.CommandName)

  def run(verb: String, arguments: List[String], file: ConfigFile, serve: ConfigFile => IO[ExitCode]): IO[ExitCode] = file.nativeStore match {
    case Some(_: NativeStoreSettings.ClickHouse) =>
      if (PostgresOnly(verb)) stage(verb, IO.raiseError(DomainError("config", PostgresVerb)))
      else if (verb == "serve-standby") stage(verb, IO.raiseError(DomainError("config", Standby)))
      else if (verb == "serve") serve(file)
      else if (Strict(verb)) Main.ownedCommand(file, StoreLaunch.Command(verb, arguments)).map(done => if (done) ExitCode.Success else ExitCode.Error)
      else stage(verb, IO.raiseError(DomainError("invalid", "this ClickHouse entrance does not support that command")))
    case _ => stage("config", IO.raiseError(DomainError("config", "the ClickHouse route takes a ClickHouse configuration")))
  }

  val known: StartFailure.Known = ClickHouseSelectedFailures.launcher
}

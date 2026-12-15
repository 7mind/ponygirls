package chronicle.storage.mongodb

import cats.effect.{ExitCode, IO}
import chronicle.{Check, ConfigFile, DomainError, EmbeddingIdentity, Main, NativeStoreSettings}
import chronicle.plugins.{CommandArchive, StoreLaunch}
import distage.{DIKey, Module, Tag}
import java.net.InetSocketAddress
import ponygirls.runtime.StartFailure.{StageFailure, stage, unstage}

/** The dark dispatch of the server's commands over a validated native MongoDB configuration: ONE entrance that takes the
  * verb and the path of a configuration, reads it through the caller's reader (the dark entrance; the public selector
  * still refuses MongoDB), and hands it to the existing owned paths: `servedOwned` for `serve`, `strict` for
  * the strict search commands and `collect-store`. `serve-standby` is refused typed, after the configuration is read and before anything is contacted. Nothing here opens a store, a JDBC handle or a second lifecycle: the
  * graph the caller gives is the one `StoreModules.launch` and `servedOwned` already build once.
  *
  * The verbs that belong to PostgreSQL itself (`migrate`, `reseed-claim-order`, `count-embedding-change`) are answered typed
  * after the configuration is read and before any store, model or JDBC handle is asked for. `password-hash` and `migrate-store`
  * are not store verbs of this dispatch: it answers `None` and the caller runs them as it does. */
private[chronicle] object MongoDarkDispatch {
  private val Serving = Set("serve", "serve-standby")
  private val Strict = Set("search-fill", "search-verify", "search-verify-held", MongoCollectionControl.CommandName)
  private val PostgresOnly = Set("migrate", "reseed-claim-order", "count-embedding-change")

  /** What the verbs of PostgreSQL itself answer on a MongoDB configuration: fixed words, `config`, as the in-memory store answers a verb
    * that needs a store that keeps something. */
  private val PostgresVerb = "this verb belongs to PostgreSQL: the selected MongoDB store has no schema to migrate, no claim order to reseed and nothing to count"

  /** What `serve-standby` answers on a MongoDB configuration: no acceptance exists of two serving processes on one MongoDB database. */
  private val Standby = "a standby is not offered on MongoDB: one serving process an archive"

  /** The failure of a verb after its configuration was read, with the process answer of what raised it
    * ([[MongoSelectedFailures.process]]), in the stage it was raised in. The stage `config` is the reader's own fixed words. */
  private def mapped(diskFill: Boolean): PartialFunction[Throwable, Throwable] = { case error =>
    val (name, port, cause) = unstage(error)
    if (name == "config") error else StageFailure(name, port, MongoSelectedFailures.process(diskFill, cause))
  }

  def handles(verb: String): Boolean = Serving(verb) || Strict(verb) || PostgresOnly(verb)

  /** What a serving process lets its caller observe: the plan's keys before anything is acquired, and the listener's address with the
    * graph's root once it accepts. */
  final class Hooks[A](val inspect: Set[DIKey] => IO[Unit], val listening: (InetSocketAddress, A) => IO[Unit])

  /** `None`: not a verb of the store, the caller's own. Otherwise the exit of the verb, or its failure with the stage that raised it. */
  def run[A: Tag](args: List[String], read: String => ConfigFile, graph: Module, watch: EmbeddingIdentity.Watch,
      out: String => Unit, hooks: Hooks[A]): IO[Option[ExitCode]] = args match {
    case verb :: arguments if handles(verb) => dispatch(verb, arguments, read, graph, watch, out, hooks).map(Some(_))
    case _ => IO.pure(None)
  }

  private def dispatch[A: Tag](verb: String, arguments: List[String], read: String => ConfigFile, graph: Module,
      watch: EmbeddingIdentity.Watch, out: String => Unit, hooks: Hooks[A]): IO[ExitCode] = arguments match {
    case Nil => stage(verb, IO.raiseError(DomainError("invalid", s"$verb takes the path of a configuration")))
    case path :: extras =>
      // Judged before the configuration or the database is read.
      val judged: IO[Unit] =
        if (verb == "count-embedding-change") stage(verb, IO(CommandArchive.candidates(extras)).void)
        else if (Strict(verb)) IO.unit
        else stage(verb, IO(Check(extras.isEmpty, "invalid", s"$verb takes only the path of a configuration")))
      judged *> stage("config", IO.blocking(read(path))).flatMap(file => on(verb, extras, file, graph, watch, out, hooks))
  }

  private def on[A: Tag](verb: String, extras: List[String], file: ConfigFile, graph: Module, watch: EmbeddingIdentity.Watch,
      out: String => Unit, hooks: Hooks[A]): IO[ExitCode] = file.nativeStore match {
    case Some(selected: NativeStoreSettings.Mongo) =>
      if (PostgresOnly(verb)) stage(verb, IO.raiseError(DomainError("config", PostgresVerb)))
      else if (verb == "serve-standby") stage(verb, IO.raiseError(DomainError("config", Standby)))
      else {
        val diskFill = verb == "search-fill" && selected.placement.isInstanceOf[NativeStoreSettings.Placement.OnDisk]
        (verb match {
          case "serve" => Main.servedOwned[A](file, true, watch, graph, hooks.inspect, hooks.listening)
          case _ => Main.strict(file, graph, StoreLaunch.Command(verb, extras), watch, out).map(done => if (done) ExitCode.Success else ExitCode.Error)
        }).adaptError(mapped(diskFill))
      }
    case _ => stage("config", IO.raiseError(DomainError("config", "the MongoDB dispatch takes a MongoDB configuration")))
  }
}

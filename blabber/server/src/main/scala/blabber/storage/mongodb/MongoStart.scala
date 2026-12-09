package blabber.storage.mongodb

import cats.effect.{IO, Resource}
import com.mongodb.{ConnectionString, MongoClientSettings}
import java.nio.file.{Files, LinkOption}
import java.util.Locale
import java.util.concurrent.{CompletableFuture, TimeUnit, TimeoutException}
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoLimits, MongoStore}
import ponygirls.runtime.RuntimeFailure
import scala.concurrent.duration.*
import scala.util.control.NonFatal

private[blabber] object MongoStart {
  private val Interval = 1.second
  private val WaitTimeout = "database-wait-timeout"
  private val Limits = MongoLimits.production
  // Only options that carry neither credentials nor a connection to a proxy. The runtime owns the timeout and maximum pool settings.
  private val UriOptions = Set("replicaset", "directconnection", "srvservicename", "srvmaxhosts", "tls", "ssl", "tlsallowinvalidhostnames",
    "tlsinsecure", "minpoolsize", "maxidletimems", "maxlifetimems", "maxconnecting", "heartbeatfrequencyms", "localthresholdms", "compressors", "zlibcompressionlevel")

  /** Validate before a URI can be stored in a printable configuration. Building settings creates no Mongo client. */
  def validateUri(endpoint: MongoEndpoint): Unit = {
    val options = endpoint.uri.dropWhile(_ != '?').drop(1).split("[&;]", -1).filterNot(_.isEmpty)
    require(options.forall(option => UriOptions(option.takeWhile(_ != '=').toLowerCase(Locale.ROOT))), "unsupported MongoDB URI option")
    endpoint.validate()
    MongoClientSettings.builder().applyConnectionString(new ConnectionString(endpoint.uri))
      .applyToConnectionPoolSettings(pool => { pool.maxSize(Limits.readers.maxActive + 2); () }).build()
    ()
  }

  /** Opening the runtime may block in the file system, where interrupting the caller is not sufficient. Give the
    * acquisition its own deadline and close a client that arrives after its caller has stopped waiting. */
  private def acquire(endpoint: MongoEndpoint, bound: FiniteDuration, application: String): MongoStore = {
    val until = System.nanoTime() + bound.toNanos
    val result = new CompletableFuture[Either[Throwable, MongoStore]]()
    val thread = Thread.ofPlatform().daemon().name("blabber-mongodb-open").start(() => {
      val opened = try {
        endpoint.login.foreach { who =>
          if (!Files.isRegularFile(who.passwordFile, LinkOption.NOFOLLOW_LINKS)) throw RuntimeFailure("credential-file")
        }
        Right(MongoStore.open(endpoint, Limits, application))
      } catch { case NonFatal(error) => Left(error) }
      if (!result.complete(opened)) opened.foreach(_.close())
    })
    def abandon(error: Throwable): Nothing = {
      val refused = Left(error)
      if (!result.complete(refused)) result.getNow(refused).foreach(_.close())
      thread.interrupt()
      throw error
    }
    val opened = try result.get(math.max(0L, until - System.nanoTime()), TimeUnit.NANOSECONDS) catch {
      case _: TimeoutException => abandon(RuntimeFailure(WaitTimeout))
      case interrupted: InterruptedException => abandon(interrupted)
    }
    if (System.nanoTime() > until) abandon(RuntimeFailure(WaitTimeout))
    opened.fold(throw _, identity)
  }

  def resource(endpoint: MongoEndpoint, bound: FiniteDuration, application: String): Resource[IO, MongoStore] =
    Resource.make(IO.blocking(acquire(endpoint, bound, application)))(store => IO.blocking(store.close()))

  /** A read from the primary is enough; an empty database is ready too. No writes or layouts during the wait. */
  def await(endpoint: MongoEndpoint, bound: FiniteDuration, application: String, report: String => Unit): IO[Unit] =
    resource(endpoint, bound, application).use { store =>
      def loop(start: FiniteDuration, waited: Boolean): IO[Unit] =
        IO.interruptibleMany(store.direct.prepared).attempt.flatMap {
          case Right(_) => if (waited) IO.monotonic.flatMap(now => IO(report(s"database-wait ready seconds=${(now - start).toSeconds}"))) else IO.unit
          case Left(failure: MongoFailure) if failure.kind == MongoFailure.Kind.Unavailable =>
            (if (waited) IO.unit else IO(report(s"database-wait code=${failure.code}"))) *> IO.sleep(Interval) *> IO.defer(loop(start, waited = true))
          case Left(error) => IO.raiseError(error)
        }
      IO.monotonic.flatMap(loop(_, waited = false))
    }.timeoutTo(bound, IO.raiseError(RuntimeFailure(WaitTimeout)))
}

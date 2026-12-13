package manure.plugins

import cats.effect.{IO,Resource}
import com.mongodb.{ConnectionString,MongoClientSettings,MongoException,ReadPreference}
import com.mongodb.client.MongoClients
import java.util.concurrent.TimeUnit
import org.bson.Document
import ponygirls.mongodb.{MongoEndpoint,MongoFailure}
import ponygirls.runtime.DatabaseWait
import scala.concurrent.duration.FiniteDuration

private[manure] object MongoReadiness:
  def await(endpoint: MongoEndpoint,bound: FiniteDuration): IO[Unit] =
    val refused = MongoFailure(MongoFailure.Kind.Unavailable)
    val probe = Resource.make(IO.blocking {
      val millis = bound.toMillis
      val settings = MongoClientSettings.builder().applyConnectionString(new ConnectionString(endpoint.uri))
        .applyToClusterSettings(c => { c.serverSelectionTimeout(millis,TimeUnit.MILLISECONDS); () })
        .applyToSocketSettings(s => { s.connectTimeout(millis,TimeUnit.MILLISECONDS).readTimeout(millis,TimeUnit.MILLISECONDS); () })
        .readPreference(ReadPreference.primary()).retryReads(false).build()
      MongoClients.create(settings)
    })(client => IO.blocking(client.close()))
    probe.use { client =>
      val hello = IO.interruptibleMany(client.getDatabase(endpoint.database).runCommand(new Document("hello",1)))
      awaitPrimary(hello,IO.sleep(DatabaseWait.interval))
    }.timeoutTo(bound,IO.raiseError(refused))

  /** A direct connection can answer hello while it is a secondary. The caller bounds this entire poll. */
  private[manure] def awaitPrimary(hello: IO[Document],pause: IO[Unit]): IO[Unit] =
    def member(reply: Document): Boolean = reply.get("setName") match
      case name: String => name.nonEmpty
      case _ => false
    def loop: IO[Unit] = hello.attempt.flatMap {
      case Right(reply) if member(reply) && java.lang.Boolean.TRUE == reply.get("isWritablePrimary") => IO.unit
      case Right(_) | Left(_: MongoException) => pause *> IO.defer(loop)
      case Left(other) => IO.raiseError(other)
    }
    loop

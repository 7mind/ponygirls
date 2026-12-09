package manure.plugins

import cats.effect.{IO,Resource}
import com.mongodb.{ConnectionString,MongoClientSettings,MongoException}
import com.mongodb.client.MongoClients
import java.util.concurrent.TimeUnit
import org.bson.Document
import ponygirls.mongodb.{MongoEndpoint,MongoFailure}
import scala.concurrent.duration.FiniteDuration

private object MongoReadiness:
  def await(endpoint: MongoEndpoint,bound: FiniteDuration): IO[Unit] =
    val refused = MongoFailure(MongoFailure.Kind.Unavailable)
    val probe = Resource.make(IO.blocking {
      val millis = bound.toMillis
      val settings = MongoClientSettings.builder().applyConnectionString(new ConnectionString(endpoint.uri))
        .applyToClusterSettings(c => { c.serverSelectionTimeout(millis,TimeUnit.MILLISECONDS); () })
        .applyToSocketSettings(s => { s.connectTimeout(millis,TimeUnit.MILLISECONDS).readTimeout(millis,TimeUnit.MILLISECONDS); () })
        .retryReads(false).build()
      MongoClients.create(settings)
    })(client => IO.blocking(client.close()))
    probe.use(client => IO.interruptibleMany {
      client.getDatabase(endpoint.database).runCommand(new Document("hello",1)); ()
    }).timeoutTo(bound,IO.raiseError(refused)).adaptError { case _: MongoException => refused }

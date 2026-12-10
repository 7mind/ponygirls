package ponygirls.mongodb

import com.mongodb.{MongoException, MongoTimeoutException}
import java.nio.file.Path
import munit.FunSuite
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

final class MongoEndpointSuite extends FunSuite {
  private val base = "mongodb://localhost/?replicaSet=set"
  private val marker = "private-marker"

  for ((key, query) <- Vector(
    "proxyUsername" -> s"&proxyHost=localhost&PrOxYuSeRnAmE=$marker&proxyPassword=another-marker",
    "proxyPassword" -> s";PrOxYpAsSwOrD=$marker",
    "authMechanismProperties" -> s"&authMechanismProperties=AWS_SESSION_TOKEN%3A$marker"
  )) test(s"refuse $key without its value") {
    val uri = base + query
    val error = intercept[IllegalArgumentException](MongoEndpoint(uri, "store", None).validate())
    val refused = s"a MongoDB URI must not contain the credential option $key"
    assertEquals(error.getMessage, refused)
    assertEquals(error.getCause, null)

    // The driver would reject the missing host; the credential refusal must happen before it parses the URI.
    val malformed = MongoEndpoint("mongodb:///?replicaSet=set" + query, "store", None)
    val opening = intercept[IllegalArgumentException](MongoStore.open(malformed, MongoLimits.production, "test"))
    assertEquals(opening.getMessage, refused)
    assertEquals(opening.getCause, null)
  }

  test("non-credential driver options remain accepted") {
    MongoEndpoint(base + "&maxPoolSize=10;connectTimeoutMS=5000&socketTimeoutMS=20000&proxyHost=localhost&proxyPort=1080", "store", None).validate()
  }

  test("the identity keeps only the seed hosts, replica set and database") {
    val uri = s"mongodb://two:27019,one:27018?replicaSet=my%2Bset&appName=$marker&maxPoolSize=10"
    val login = MongoLogin("another-marker", Path.of("private/password"), "admin")
    val identity = MongoEndpoint(uri, "store", Some(login)).identity
    assertEquals(identity, MongoEndpoint.Identity(Vector("one:27018", "two:27019"), Some("my+set"), "store", false))
    assert(!identity.toString.contains(marker))
    assert(!identity.toString.contains("my+set"))
  }

  test("an invalid option value is not included in the parsing failure") {
    val uri = base + s"&maxPoolSize=$marker"
    val error = intercept[IllegalArgumentException](MongoEndpoint(uri, "store", None).validate())
    assertEquals(error.getMessage, "invalid MongoDB URI")
    assertEquals(error.getCause, null)
  }

  test("invalid client settings do not retain the driver failure") {
    val uri = base + s"&minPoolSize=${Int.MaxValue}&appName=$marker"
    val error = intercept[IllegalArgumentException](MongoStore.open(MongoEndpoint(uri, "store", None), MongoLimits.production, "test"))
    assertEquals(error.getMessage, "invalid MongoDB client settings")
    assertEquals(error.getCause, null)
  }

  test("an endpoint's diagnostic text does not expose its URI even before validation") {
    val uri = base + s"&proxyPassword=$marker"
    val text = MongoEndpoint(uri, "store", None).toString
    assert(!text.contains(uri))
    assert(!text.contains(marker))
  }

  test("a connection failure does not retain the driver's text") {
    val uri = base + s"&proxyHost=$marker"
    val error = new MongoTimeoutException(uri)
    val failure = MongoFailure.classify(error, MongoFailure.Phase.Work, aged = false).asInstanceOf[MongoFailure]
    assertEquals(failure.kind, MongoFailure.Kind.Unavailable)
    assertEquals(failure.origin, None)
    assertEquals(failure.getCause, null)
  }

  test("production permits 20 seconds for a statement, a 5-second answer margin and 45 seconds for a unit") {
    assertEquals((MongoLimits.production.statement, MongoLimits.production.answerMargin, MongoLimits.production.unit), (20.seconds, 5.seconds, 45.seconds))
  }

  test("a connection failure during commit does not retain the driver's text") {
    val error = new MongoTimeoutException(base + s"&proxyHost=$marker")
    error.addLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)
    val failure = MongoFailure.classify(error, MongoFailure.Phase.WriteCommit, aged = false).asInstanceOf[StorageFailure]
    assertEquals(failure.failureClass, StorageFailureClass.OutcomeUnknown)
    assertEquals(failure.origin, None)
    assertEquals(failure.getCause, null)
  }
}

package haystack.storage.mongodb

import com.mongodb.ConnectionString
import haystack.storage.Retirement
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.Locale
import ponygirls.mongodb.MongoEndpoint
import scala.jdk.CollectionConverters.*

private[haystack] object MongoOrigin {
  /** A credential-free name. A seed list is order-independent; driver options and authentication do not name a store. */
  def of(endpoint: MongoEndpoint): String = {
    val uri = new ConnectionString(endpoint.uri)
    val scheme = if (uri.isSrvProtocol) "mongodb+srv" else "mongodb"
    val hosts = uri.getHosts.asScala.toVector.map(_.toLowerCase(Locale.ROOT)).distinct.sorted
    val one = s"$scheme://${hosts.head}/${endpoint.database}"
    if (hosts.size == 1 && one.matches(Retirement.Name)) one
    else {
      val identity = (hosts :+ Option(uri.getRequiredReplicaSetName).getOrElse("")).mkString("\n")
      val digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(UTF_8)).map(byte => f"${byte & 0xff}%02x").mkString
      s"$scheme://replica-$digest/${endpoint.database}"
    }
  }
}

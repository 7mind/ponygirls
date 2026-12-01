package haystack

import haystack.auth.*
import haystack.domain.Fault
import haystack.retrieval.ProjectionPolicy
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ClickHouseWait,Endpoint}
import ponygirls.runtime.{DatabaseWait,JdbcConfig,JdbcLimits,JdbcPoolSizing}
import ponygirls.retrieval.EmbeddingEndpoint
import io.circe.{Json,HCursor}
import java.nio.file.{Files,Path}
import scala.concurrent.duration.*

final case class RetrievalConfig(policy:ProjectionPolicy,embedding:Option[EmbeddingEndpoint],maxConcurrent:Int,maxQueued:Int,batchSize:Int)
/** The section `database`: a PostgreSQL database, how long a start waits for it and the process's pool. */
final case class PostgresqlConfig(database:JdbcConfig,startWait:FiniteDuration,pool:JdbcPoolSizing)
/** The section `clickhouse`: the HTTP interface of a ClickHouse server, the database on it, which must exist, who asks,
  * and how long a start waits for it. The engine's bounds are not configured: they are its production values. */
final case class ClickHouseConfig(endpoint:Endpoint,startWait:FiniteDuration)
/** The store a server keeps its state in, by the key `storage`, with that store's section. */
enum StoreConfig {
  case Postgresql(section:PostgresqlConfig)
  case ClickHouse(section:ClickHouseConfig)
}
/** `store`: the selected store. `postgresql` and `clickhouse`: the two sections as the file has them, each validated
  * when it is present whichever store is selected (a tool that reads both stores takes them from one file); the
  * selected store's section is always present. */
final case class Config(listenHost:String,listenPort:Int,webRoot:Option[Path],authReloadMs:Int,auth:AuthConfig,store:StoreConfig,postgresql:Option[PostgresqlConfig],clickhouse:Option[ClickHouseConfig],retrieval:RetrievalConfig,indexingPolicy:IndexingPolicy)
object Config {
  /** The values of the key `storage`; without the key a server keeps its state in PostgreSQL. */
  val Postgresql="postgresql"
  val ClickHouse="clickhouse"
  /** The members of the section `clickhouse`: a member it does not have is refused, since a misspelt optional one
    * would otherwise be a server without its password or with another start wait than was written. */
  private val ClickHouseMembers=Set("url","database","user","passwordFile","startWaitMs")
  /** Design §6.2 defaults of members that `auth.accounts` may omit. */
  private val DefaultRequireApproval=true
  private val DefaultMaxUsers=100
  private val DefaultEnrollmentTtlSeconds=86400L
  private def fail():Nothing=throw Fault("config","invalid service configuration")
  private def expand(raw:String):String={
    val prefix="$CREDENTIALS_DIRECTORY/"
    if(!raw.startsWith(prefix))raw
    else sys.env.get("CREDENTIALS_DIRECTORY").fold(fail())(_+"/"+raw.drop(prefix.length))
  }
  def load(path:Path):Config={
    val stream=Files.newInputStream(path)
    val bytes=try stream.readNBytes(1024*1024+1) finally stream.close()
    if(bytes.length>1024*1024)fail()
    val c=haystack.http.Wire.parse(bytes).hcursor
    def get[A:io.circe.Decoder](cursor:HCursor,key:String):A=cursor.get[A](key).fold(_=>fail(),identity)
    def number[A:io.circe.Decoder](cursor:HCursor,key:String):A={if(!cursor.downField(key).focus.exists(_.isNumber))fail();get[A](cursor,key)}
    def child(cursor:HCursor,key:String):HCursor=cursor.downField(key).success.getOrElse(fail())
    def duration(cursor:HCursor,key:String):FiniteDuration={val n=number[Long](cursor,key);if(n<1||n>3600000)fail();n.millis}
    val a=child(c,"auth")
    val users=get[Vector[Json]](a,"users").map { raw=>val u=raw.hcursor
      def optional[A:io.circe.Decoder](key:String):Option[A]=u.downField(key).focus match {
        case None=>None
        case Some(_)=>Some(get[A](u,key))
      }
      UserConfig(get[String](u,"id"),get[String](u,"type"),get[String](u,"displayName"),get[Vector[Json]](u,"tokens").map{ raw=>val t=raw.hcursor;TokenConfig(get[String](t,"id"),expand(get[String](t,"hashFile")))},optional[String]("login"),optional[String]("passwordHashFile").map(expand),optional[Boolean]("enabled").getOrElse(true),optional[Boolean]("admin").getOrElse(false))
    }
    val rate=get[Option[Json]](a,"rateLimit").map {raw=>val r=raw.hcursor;RateLimit(number[Long](r,"windowMs"),number[Int](r,"max"))}
    def member[A:io.circe.Decoder](cursor:HCursor,key:String):Option[A]=cursor.downField(key).focus.map(_=>get[A](cursor,key))
    def numeric[A:io.circe.Decoder](cursor:HCursor,key:String):Option[A]=cursor.downField(key).focus.map(_=>number[A](cursor,key))
    val accounts=member[Json](a,"accounts").map { raw=>val x=raw.hcursor
      val signup=member[Json](x,"signup").map(_.hcursor).fold(SignupConfig(false,DefaultRequireApproval,DefaultMaxUsers)) { s=>
        SignupConfig(get[Boolean](s,"enabled"),member[Boolean](s,"requireApproval").getOrElse(DefaultRequireApproval),numeric[Int](s,"maxUsers").getOrElse(DefaultMaxUsers))
      }
      val enrollment=member[Json](x,"enrollment").map(_.hcursor).fold(EnrollmentConfig(false,DefaultEnrollmentTtlSeconds)) { e=>
        EnrollmentConfig(get[Boolean](e,"enabled"),numeric[Long](e,"ttlSeconds").getOrElse(DefaultEnrollmentTtlSeconds))
      }
      AccountsConfig(get[Boolean](x,"enabled"),member[String](x,"keyFile").map(expand),signup,enrollment,member[String](x,"issuer"),member[Vector[String]](x,"reservedUsernames").getOrElse(Vector.empty))
    }
    val auth=AuthConfig(get[String](a,"activityProjectId"),users,get[Boolean](a,"cookieSecure"),get[Vector[String]](a,"allowedHosts"),get[Vector[String]](a,"allowedOrigins"),get[Vector[String]](a,"insecureHttpOrigins"),rate,accounts)
    def postgresqlSection(d:HCursor):PostgresqlConfig={
      val l=child(d,"limits")
      val db=JdbcConfig(get[String](d,"jdbcUrl"),get[String](d,"user"),Path.of(expand(get[String](d,"passwordFile"))),JdbcLimits(number[Int](l,"maxConnections"),number[Int](l,"maxQueued"),duration(l,"queueTimeoutMs"),duration(l,"connectTimeoutMs"),duration(l,"statementTimeoutMs"),duration(l,"lockTimeoutMs"),duration(l,"idleTransactionTimeoutMs"),duration(l,"socketTimeoutMs")))
      db.validate()
      val startWait=numeric[Long](l,"startWaitMs").fold(DatabaseWait.defaultBound)(DatabaseWait.startWait(_).getOrElse(fail()))
      val pool=JdbcPoolSizing.partitioned(db.limits,numeric[Int](l,"requestConnections"),numeric[Int](l,"backgroundConnections"),0).getOrElse(fail())
      PostgresqlConfig(db,startWait,pool)
    }
    def clickhouseSection(h:HCursor):ClickHouseConfig={
      if(!h.keys.exists(_.forall(ClickHouseMembers)))fail()
      val uri=try new java.net.URI(get[String](h,"url")) catch { case _:java.net.URISyntaxException=>fail() }
      if(uri.getPort==0||uri.getPort>65535)fail()
      val endpoint=Endpoint(uri,get[String](h,"database"),get[String](h,"user"),member[String](h,"passwordFile").map(file=>Path.of(expand(file))))
      // The engine's own rules for an endpoint (an `http` or `https` URL of a host without credentials, query or path; a
      // database it can name in a statement; an absolute password file), told as a fault of the configuration.
      try endpoint.validate() catch { case _:IllegalArgumentException=>fail() }
      ClickHouseConfig(endpoint,numeric[Long](h,"startWaitMs").fold(ClickHouseWait.defaultBound)(ClickHouseWait.startWait(_).getOrElse(fail())))
    }
    // A section that is present is read and validated, whichever store is selected.
    def section[A](key:String)(read:HCursor=>A):Option[A]=c.downField(key).success.map(read)
    val postgresql=section("database")(postgresqlSection);val clickhouse=section("clickhouse")(clickhouseSection)
    val store=member[String](c,"storage").getOrElse(Postgresql) match {
      case Postgresql=>StoreConfig.Postgresql(postgresql.getOrElse(fail()))
      case ClickHouse=>StoreConfig.ClickHouse(clickhouse.getOrElse(fail()))
      case _=>fail()
    }
    val r=child(c,"retrieval")
    val policy=ProjectionPolicy(get[String](r,"policy"),get[Boolean](r,"includeMetadata"),get[Vector[String]](r,"approvedFieldPrefixes"),number[Int](r,"maxChunkBytes"))
    val embedding=get[Option[Json]](r,"embedding").map {raw=>val e=raw.hcursor
      EmbeddingEndpoint(get[String](e,"operationUrl"),get[String](e,"model"),get[String](e,"revision"),number[Int](e,"dimensions"),get[Boolean](e,"sendDimensions"),get[String](e,"documentPrefix"),get[String](e,"queryPrefix"),get[String](e,"normalization"),expand(get[String](e,"credentialFile")),duration(e,"deadlineMs"),number[Int](e,"maxResponseBytes"),number[Int](e,"maxBatch"),number[Int](e,"maxInputBytes"),number[Int](e,"maxRequestBytes"))
    }
    embedding.foreach(_.validate())
    val concurrent=number[Int](r,"maxConcurrent");val queued=number[Int](r,"maxQueued");val batch=number[Int](r,"batchSize")
    if(concurrent<1||concurrent>32||queued<0||queued>1024||batch<1||batch>1024)fail()
    embedding.foreach { e=>
      if(batch>e.maxBatch || policy.maxChunkBytes+e.documentPrefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>e.maxInputBytes)fail()
    }
    val host=get[String](c,"listenHost");val port=number[Int](c,"listenPort");val reload=number[Int](c,"authReloadMs")
    if(host.isEmpty||port<1||port>65535||reload<100||reload>60000)fail()
    val indexingPolicy=IndexingPolicy.decode(c).fold(_=>fail(),identity)
    Config(host,port,get[Option[String]](c,"webRoot").map(Path.of(_)),reload,auth,store,postgresql,clickhouse,RetrievalConfig(policy,embedding,concurrent,queued,batch),indexingPolicy)
  }
}

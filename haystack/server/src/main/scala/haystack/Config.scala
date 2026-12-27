package haystack

import haystack.auth.*
import haystack.domain.Fault
import haystack.retrieval.ProjectionPolicy
import ponygirls.auth.IndexingPolicy
import ponygirls.auth.boundary.{IdentityConfig,ProviderConfig,RuleConfig,SignInConfig}
import ponygirls.clickhouse.{ClickHouseWait,Endpoint}
import ponygirls.mongodb.{MongoEndpoint,MongoLimits,MongoLogin}
import ponygirls.storage.Store
import ponygirls.runtime.{DatabaseWait,JdbcConfig,JdbcLimits,JdbcPoolSizing}
import ponygirls.retrieval.{EmbeddingEndpoint,EmbeddingManifest,EmbeddingSpace,EmbeddingTransport,HttpEmbeddingService}
import io.circe.{Json,HCursor}
import java.nio.file.{Files,Path}
import scala.concurrent.duration.*

/** The block `retrieval.embedding`: how the embedding operation is reached and bounded, and which of the two kinds of
  * identity the server's embedding service has (`ponygirls.retrieval.EmbeddingService`). The block's keys decide the
  * kind ([[Config.IdentityKeys]], [[Config.ManifestUrlKey]]); one kind never stands in for the other. */
enum EmbeddingConfig {
  /** A declared identity: the block states every member of the embedding space. `endpoint` reaches the operation and
    * states that space, which is within a manifest's bounds (`EmbeddingManifest.validate`). */
  case Declared(endpoint:EmbeddingEndpoint)
  /** A reported identity: the block states no member of the space, and `manifestUrl` is where the embedding service
    * publishes its manifest. `transport` reaches the operation. What the space is, a start learns from the service. */
  case Reported(transport:EmbeddingTransport,manifestUrl:String)
}
final case class RetrievalConfig(policy:ProjectionPolicy,embedding:Option[EmbeddingConfig],maxConcurrent:Int,maxQueued:Int,batchSize:Int) {
  /** The check of an embedding space against the rest of the configuration: a chunk of the corpus policy's greatest
    * size with the space's document prefix before it is an input within `maxInputBytes`, the bound of the embedding
    * operation, else the configuration fault of every invalid configuration. Of a declared space it is made where
    * the configuration is read, of a reported one by the start that learns it. */
  def fits(space:EmbeddingSpace,maxInputBytes:Int):Unit=
    if(policy.maxChunkBytes+space.documentPrefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>maxInputBytes)Config.fail()
}
/** The section `database`: a PostgreSQL database, how long a start waits for it and the process's pool. */
final case class PostgresqlConfig(database:JdbcConfig,startWait:FiniteDuration,pool:JdbcPoolSizing)
/** The section `clickhouse`: the HTTP interface of a ClickHouse server, the database on it, which must exist, who asks,
  * and how long a start waits for it. The engine's bounds are not configured: they are its production values. */
final case class ClickHouseConfig(endpoint:Endpoint,startWait:FiniteDuration)
final case class MongoConfig(endpoint:MongoEndpoint,startWait:FiniteDuration)
/** The store a server keeps its state in, by the key `storage`, with that store's section. */
enum StoreConfig {
  case Postgresql(section:PostgresqlConfig)
  case ClickHouse(section:ClickHouseConfig)
  case Mongo(section:MongoConfig)
  case Memory
}
/** `store`: the selected store. `postgresql` and `clickhouse`: the two sections as the file has them, each validated
  * when it is present whichever store is selected (a tool that reads both stores takes them from one file); the
  * selected store's section is always present. */
final case class Config(listenHost:String,listenPort:Int,webRoot:Option[Path],authReloadMs:Int,auth:AuthConfig,store:StoreConfig,postgresql:Option[PostgresqlConfig],clickhouse:Option[ClickHouseConfig],mongodb:Option[MongoConfig],retrieval:RetrievalConfig,indexingPolicy:IndexingPolicy)
object Config {
  /** The values of the key `storage`; without the key a server keeps its state in PostgreSQL. */
  val Postgresql="postgresql"
  val ClickHouse="clickhouse"
  /** The members of the section `clickhouse`: a member it does not have is refused, since a misspelt optional one
    * would otherwise be a server without its password or with another start wait than was written. */
  private val MongoMembers=Set("url","database","user","passwordFile","authSource","startWaitMs")
  private val ClickHouseMembers=Set("url","database","user","passwordFile","startWaitMs")
  /** The keys of `retrieval.embedding` that state the identity of a declared embedding service: the members of the
    * embedding space. A block that has any of them is of the declared kind and has all of them. */
  val IdentityKeys=Vector("model","revision","dimensions","sendDimensions","queryPrefix","documentPrefix","normalization")
  /** The key of `retrieval.embedding` that makes the block of the reported kind: where the service publishes its manifest. */
  val ManifestUrlKey="manifestUrl"
  /** What a block is told that has the key of the reported kind beside a key of the declared one, or neither: the
    * keys, and no value. */
  val EmbeddingKindRefused=s"retrieval.embedding has either $ManifestUrlKey or all of ${IdentityKeys.mkString(", ")}: never both and never neither"
  /** Design §6.2 defaults of members that `auth.accounts` may omit. */
  private val DefaultRequireApproval=true
  private val DefaultMaxUsers=100
  private val DefaultEnrollmentTtlSeconds=86400L
  /** The members of `auth.accounts.sso` and of its elements. A member one of them does not have is refused: a
    * misspelt optional one would otherwise be a rule that matches more people than was written. What `settings` of
    * a provider may hold is its kind's to say. */
  private val SignInMembers=Set("origin","sessionDays","otherwise","passwordForm","providers","rules")
  private val ProviderMembers=Set("name","kind","enabled","label","settings")
  private val RuleMembers=Set("name","provider","outcome","everyone","asserted","identity")
  private val RuleIdentityMembers=Set("scope","subject")
  private val UserIdentityMembers=RuleIdentityMembers+"provider"
  /** The members of a provider's `settings` that name a file: the credentials directory's prefix is expanded in
    * them as in the server's own members, because the kind that reads them takes a path as it is. */
  private val SettingsFiles=Vector("clientSecretFile","caFile","clientAssertionFile")
  private[haystack] def fail():Nothing=throw Fault("config","invalid service configuration")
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
      UserConfig(get[String](u,"id"),get[String](u,"type"),get[String](u,"displayName"),get[Vector[Json]](u,"tokens").map{ raw=>val t=raw.hcursor;TokenConfig(get[String](t,"id"),expand(get[String](t,"hashFile")))},optional[String]("login"),optional[String]("passwordHashFile").map(expand),optional[Boolean]("enabled").getOrElse(true),optional[Boolean]("admin").getOrElse(false),
        optional[Vector[Json]]("identities").getOrElse(Vector.empty).map{ raw=>val i=raw.hcursor
          if(!i.keys.exists(_.forall(UserIdentityMembers)))fail()
          UserIdentityConfig(get[String](i,"provider"),i.downField("scope").focus.map(_=>get[String](i,"scope")),get[String](i,"subject"))})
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
      def only(cursor:HCursor,members:Set[String]):Unit=if(!cursor.keys.exists(_.forall(members)))fail()
      val sso=member[Json](x,"sso").map { raw=>val s=raw.hcursor
        only(s,SignInMembers)
        val providers=member[Vector[Json]](s,"providers").getOrElse(Vector.empty).map { raw=>val p=raw.hcursor
          only(p,ProviderMembers)
          val settings=get[Json](p,"settings").mapObject(stated=>SettingsFiles.foldLeft(stated)((members,file)=>
            members(file).flatMap(_.asString).fold(members)(path=>members.add(file,Json.fromString(expand(path))))))
          ProviderConfig(get[String](p,"name"),get[String](p,"kind"),get[Boolean](p,"enabled"),get[String](p,"label"),settings)
        }
        val rules=member[Vector[Json]](s,"rules").getOrElse(Vector.empty).map { raw=>val r=raw.hcursor
          only(r,RuleMembers)
          // An attribute's value is one text or a list of texts.
          val asserted=member[Json](r,"asserted").fold(Vector.empty[(String,Vector[String])])(_.asObject.getOrElse(fail()).toVector.map((attribute,values)=>
            attribute->values.asString.map(Vector(_)).orElse(values.as[Vector[String]].toOption).getOrElse(fail())))
          val identity=member[Json](r,"identity").map { raw=>val i=raw.hcursor
            only(i,RuleIdentityMembers)
            IdentityConfig(member[String](i,"scope"),get[String](i,"subject"))
          }
          RuleConfig(get[String](r,"name"),get[String](r,"provider"),member[Boolean](r,"everyone").getOrElse(false),asserted,identity,get[String](r,"outcome"))
        }
        SignInConfig(member[String](s,"origin"),numeric[Int](s,"sessionDays").getOrElse(SignInConfig.StandardSessionDays),member[String](s,"otherwise").getOrElse(SignInConfig.StandardOtherwise),
          member[String](s,"passwordForm").getOrElse(SignInConfig.StandardPasswordForm),providers,rules)
      }
      AccountsConfig(get[Boolean](x,"enabled"),member[String](x,"keyFile").map(expand),signup,enrollment,member[String](x,"issuer"),member[Vector[String]](x,"reservedUsernames").getOrElse(Vector.empty),sso)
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
    def mongoSection(h:HCursor):MongoConfig={
      if(!h.keys.exists(_.forall(MongoMembers)))fail()
      val login=(member[String](h,"user"),member[String](h,"passwordFile"),member[String](h,"authSource")) match {
        case (None,None,None)=>None
        case (Some(user),Some(file),Some(source))=>
          val path=Path.of(expand(file));if(!path.isAbsolute)fail()
          Some(MongoLogin(user,path,source))
        case _=>fail()
      }
      val endpoint=MongoEndpoint(get[String](h,"url"),get[String](h,"database"),login)
      try {
        endpoint.validate()
        val options=new com.mongodb.ConnectionString(endpoint.uri)
        // MongoStore reserves two connections beyond its readers and preserves the URI's minimum.
        val pool=MongoLimits.production.readers.maxActive+2
        if(Option(options.getMinConnectionPoolSize).exists(_.intValue()>pool))fail()
      } catch { case _:IllegalArgumentException=>fail() }
      MongoConfig(endpoint,numeric[Long](h,"startWaitMs").fold(DatabaseWait.defaultBound)(DatabaseWait.startWait(_).getOrElse(fail())))
    }
    // A section that is present is read and validated, whichever store is selected.
    def section[A](key:String)(read:HCursor=>A):Option[A]=c.downField(key).success.map(read)
    val postgresql=section("database")(postgresqlSection);val clickhouse=section("clickhouse")(clickhouseSection)
    val mongodb=section("mongodb")(mongoSection)
    val store=Store.choice(member[String](c,"storage").getOrElse(Postgresql)).getOrElse(fail()) match {
      case Store.Postgres=>StoreConfig.Postgresql(postgresql.getOrElse(fail()))
      case Store.ClickHouse=>StoreConfig.ClickHouse(clickhouse.getOrElse(fail()))
      case Store.Mongo=>StoreConfig.Mongo(mongodb.getOrElse(fail()))
      case Store.Memory=>StoreConfig.Memory
    }
    val r=child(c,"retrieval")
    val policy=ProjectionPolicy(get[String](r,"policy"),get[Boolean](r,"includeMetadata"),get[Vector[String]](r,"approvedFieldPrefixes"),number[Int](r,"maxChunkBytes"))
    val embedding=get[Option[Json]](r,"embedding").map {raw=>val e=raw.hcursor
      val declared=IdentityKeys.exists(key=>e.downField(key).succeeded)
      if(e.downField(ManifestUrlKey).succeeded==declared)throw Fault("config",EmbeddingKindRefused)
      val transport=EmbeddingTransport(get[String](e,"operationUrl"),expand(get[String](e,"credentialFile")),duration(e,"deadlineMs"),number[Int](e,"maxResponseBytes"),number[Int](e,"maxBatch"),number[Int](e,"maxInputBytes"),number[Int](e,"maxRequestBytes"))
      if(declared)EmbeddingConfig.Declared(transport.endpoint(EmbeddingSpace(get[String](e,"model"),get[String](e,"revision"),number[Int](e,"dimensions"),get[Boolean](e,"sendDimensions"),get[String](e,"queryPrefix"),get[String](e,"documentPrefix"),get[String](e,"normalization"))))
      else EmbeddingConfig.Reported(transport,get[String](e,ManifestUrlKey))
    }
    // What the embedding service of the block refuses where it is constructed, refused here by the shared code's own
    // checks and under its codes, so that `check-config` tells what a start would: an endpoint or a transport outside
    // its bounds, a declared space outside a manifest's, and a manifest URL that is no full HTTP URL or not of the
    // operation's origin.
    embedding.foreach {
      case EmbeddingConfig.Declared(endpoint)=>endpoint.validate();EmbeddingManifest(endpoint.space,None).validate()
      case EmbeddingConfig.Reported(transport,manifestUrl)=>HttpEmbeddingService.check(transport,manifestUrl)
    }
    val concurrent=number[Int](r,"maxConcurrent");val queued=number[Int](r,"maxQueued");val batch=number[Int](r,"batchSize")
    if(concurrent<1||concurrent>32||queued<0||queued>1024||batch<1||batch>1024)fail()
    val retrieval=RetrievalConfig(policy,embedding,concurrent,queued,batch)
    embedding.foreach {
      case EmbeddingConfig.Declared(endpoint)=>if(batch>endpoint.maxBatch)fail();retrieval.fits(endpoint.space,endpoint.maxInputBytes)
      case EmbeddingConfig.Reported(transport,_)=>if(batch>transport.maxBatch)fail()
    }
    val host=get[String](c,"listenHost");val port=number[Int](c,"listenPort");val reload=number[Int](c,"authReloadMs")
    if(host.isEmpty||port<1||port>65535||reload<100||reload>60000)fail()
    val indexingPolicy=IndexingPolicy.decode(c).fold(_=>fail(),identity)
    Config(host,port,get[Option[String]](c,"webRoot").map(Path.of(_)),reload,auth,store,postgresql,clickhouse,mongodb,retrieval,indexingPolicy)
  }
}

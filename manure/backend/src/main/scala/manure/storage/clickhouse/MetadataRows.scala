package manure.storage.clickhouse

import io.circe.{Codec,Decoder,Encoder,Json}
import io.circe.syntax.*
import java.util.{Base64,HexFormat}
import manure.*
import ponygirls.clickhouse.{Columns,Row}

/** Codecs of the metadata kinds. The artifact header excludes the manifest so scans never have to hydrate it. */
private[clickhouse] object MetadataRows:
  given Codec[UploadState] = Codec.from(Decoder.decodeString.map(UploadState.parse),Encoder.encodeString.contramap(_.wire))
  given Codec[Visibility] = Codec.from(Decoder.decodeString.map(Visibility.parse),Encoder.encodeString.contramap(_.wire))
  given Codec[ArtifactKind] = Codec.from(Decoder.decodeString.map(ArtifactKind.parse),Encoder.encodeString.contramap(_.wire))
  // Persist the original binary64 bits, including signed zero and adjacent instants.
  private given Codec[Double] = Codec.from(Decoder.decodeLong.map(java.lang.Double.longBitsToDouble),
    Encoder.encodeLong.contramap(java.lang.Double.doubleToRawLongBits))
  private def codec[A](read: Decoder[A],write: A => Json): Codec[A] = Codec.from(read,Encoder.instance(write))
  given Codec[Artifact] = codec(Decoder.instance { c =>
    for
      id <- c.get[String]("id")
      name <- c.get[String]("name")
      kind <- c.get[ArtifactKind]("kind")
      visibility <- c.get[Visibility]("visibility")
      createdByUser <- c.get[String]("createdByUser")
      createdByToken <- c.get[String]("createdByToken")
      createdAt <- c.get[String]("createdAt")
      createdAtSeconds <- c.get[Double]("createdAtSeconds")
      expiresAt <- c.get[Option[String]]("expiresAt")
      expiresAtSeconds <- c.get[Option[Double]]("expiresAtSeconds")
      state <- c.get[UploadState]("state")
      totalBytes <- c.get[Long]("totalBytes")
      fileCount <- c.get[Long]("fileCount")
      reservedBytes <- c.get[Long]("reservedBytes")
      externalPasswordHash <- c.get[Option[String]]("externalPasswordHash")
      lastActivityAt <- c.get[Double]("lastActivityAt")
      manifestJson <- c.get[String]("manifestJson")
      tags <- c.get[Vector[String]]("tags")
      hostname <- c.get[Option[String]]("hostname")
      projectPath <- c.get[Option[String]]("projectPath")
    yield Artifact(id,name,kind,visibility,
      createdByUser,createdByToken,createdAt,createdAtSeconds,
      expiresAt,expiresAtSeconds,state,totalBytes,
      fileCount,reservedBytes,externalPasswordHash,lastActivityAt,
      manifestJson,tags,hostname,projectPath)
  }, a => Json.obj(
      "id" -> a.id.asJson,"name" -> a.name.asJson,"kind" -> a.kind.asJson,"visibility" -> a.visibility.asJson,
      "createdByUser" -> a.createdByUser.asJson,"createdByToken" -> a.createdByToken.asJson,"createdAt" -> a.createdAt.asJson,"createdAtSeconds" -> a.createdAtSeconds.asJson,
      "expiresAt" -> a.expiresAt.asJson,"expiresAtSeconds" -> a.expiresAtSeconds.asJson,"state" -> a.state.asJson,"totalBytes" -> a.totalBytes.asJson,
      "fileCount" -> a.fileCount.asJson,"reservedBytes" -> a.reservedBytes.asJson,"externalPasswordHash" -> a.externalPasswordHash.asJson,"lastActivityAt" -> a.lastActivityAt.asJson,
      "manifestJson" -> a.manifestJson.asJson,"tags" -> a.tags.asJson,"hostname" -> a.hostname.asJson,"projectPath" -> a.projectPath.asJson))
  given Codec[Receipt] = codec(Decoder.instance { c =>
    for
      artifactId <- c.get[String]("artifactId")
      path <- c.get[String]("path")
      offset <- c.get[Long]("offset")
      length <- c.get[Long]("length")
      sha256 <- c.get[String]("sha256")
    yield Receipt(artifactId,path,offset,length,
      sha256)
  }, a => Json.obj(
      "artifactId" -> a.artifactId.asJson,"path" -> a.path.asJson,"offset" -> a.offset.asJson,"length" -> a.length.asJson,
      "sha256" -> a.sha256.asJson))
  given Codec[OneTimeGrant] = codec(Decoder.instance { c =>
    for
      hash <- c.get[String]("hash")
      artifactId <- c.get[String]("artifactId")
      principal <- c.get[String]("principal")
      expiresAt <- c.get[Double]("expiresAt")
      used <- c.get[Boolean]("used")
      userId <- c.get[Option[String]]("userId")
      tokenId <- c.get[Option[String]]("tokenId")
      tokenDigest <- c.get[Option[String]]("tokenDigest")
    yield OneTimeGrant(hash,artifactId,principal,expiresAt,
      used,userId,tokenId,tokenDigest)
  }, a => Json.obj(
      "hash" -> a.hash.asJson,"artifactId" -> a.artifactId.asJson,"principal" -> a.principal.asJson,"expiresAt" -> a.expiresAt.asJson,
      "used" -> a.used.asJson,"userId" -> a.userId.asJson,"tokenId" -> a.tokenId.asJson,"tokenDigest" -> a.tokenDigest.asJson))
  given Codec[ContentGrant] = codec(Decoder.instance { c =>
    for
      hash <- c.get[String]("hash")
      artifactId <- c.get[String]("artifactId")
      expiresAt <- c.get[Double]("expiresAt")
      createdAt <- c.get[Double]("createdAt")
      userId <- c.get[Option[String]]("userId")
      tokenId <- c.get[Option[String]]("tokenId")
      tokenDigest <- c.get[Option[String]]("tokenDigest")
      passwordHash <- c.get[Option[String]]("passwordHash")
    yield ContentGrant(hash,artifactId,expiresAt,createdAt,
      userId,tokenId,tokenDigest,passwordHash)
  }, a => Json.obj(
      "hash" -> a.hash.asJson,"artifactId" -> a.artifactId.asJson,"expiresAt" -> a.expiresAt.asJson,"createdAt" -> a.createdAt.asJson,
      "userId" -> a.userId.asJson,"tokenId" -> a.tokenId.asJson,"tokenDigest" -> a.tokenDigest.asJson,"passwordHash" -> a.passwordHash.asJson))
  given Codec[Editing] = codec(Decoder.instance { c =>
    for
      artifactId <- c.get[String]("artifactId")
      editable <- c.get[Boolean]("editable")
      revision <- c.get[Long]("revision")
      updatedAt <- c.get[Option[Double]]("updatedAt")
      historyBytes <- c.get[Long]("historyBytes")
    yield Editing(artifactId,editable,revision,updatedAt,
      historyBytes)
  }, a => Json.obj(
      "artifactId" -> a.artifactId.asJson,"editable" -> a.editable.asJson,"revision" -> a.revision.asJson,"updatedAt" -> a.updatedAt.asJson,
      "historyBytes" -> a.historyBytes.asJson))
  given Codec[ValueEntry] = codec(Decoder.instance { c =>
    for
      key <- c.get[String]("key")
      json <- c.get[String]("json")
    yield ValueEntry(key,json)
  }, a => Json.obj(
      "key" -> a.key.asJson,"json" -> a.json.asJson))
  given Codec[ValueChange] = codec(Decoder.instance { c =>
    for
      set <- c.get[Vector[ValueEntry]]("set")
      remove <- c.get[Vector[String]]("remove")
    yield ValueChange(set,remove)
  }, a => Json.obj(
      "set" -> a.set.asJson,"remove" -> a.remove.asJson))
  given Codec[Edit] = codec(Decoder.instance { c =>
    for
      artifactId <- c.get[String]("artifactId")
      revision <- c.get[Long]("revision")
      createdAt <- c.get[Double]("createdAt")
      author <- c.get[Option[String]]("author")
      change <- c.get[ValueChange]("change")
    yield Edit(artifactId,revision,createdAt,author,
      change)
  }, a => Json.obj(
      "artifactId" -> a.artifactId.asJson,"revision" -> a.revision.asJson,"createdAt" -> a.createdAt.asJson,"author" -> a.author.asJson,
      "change" -> a.change.asJson))

  private val parser = new io.circe.jawn.JawnParser(None,false)
  private val hex = HexFormat.of()
  private val base64 = Base64.getUrlEncoder.withoutPadding()
  // The terminator sorts below every hex digit, preserving byte order even for prefix-related components.
  def prefix(value: String): String = hex.formatHex(Exact.utf8(value)) + "!"
  def ordinal(value: Long): String = hex.toHexDigits(value ^ Long.MinValue)
  def digest(value: String): String = SecretCodec.sha256(Exact.utf8(value))
  def credentialPrefix(user: String,token: String): String = digest(user) + digest(token) + "/"
  def receiptArtifactPrefix(id: String): String = base64.encodeToString(Exact.utf8(id)) + "/"
  def receiptPathPrefix(id: String,path: String): String = receiptArtifactPrefix(id) + digest(path) + "/"
  def receiptKey(id: String,path: String,offset: Long): String = receiptPathPrefix(id,path) + ordinal(offset)
  def editKey(id: String,revision: Long): String = prefix(id) + ordinal(revision)

  def text(kind: String,key: String,body: String): Row = Row(kind,key,body,Columns.empty)
  def encode[A: Encoder](kind: String,key: String,value: A): Row = text(kind,key,summon[Encoder[A]].apply(value).noSpaces)
  def decode[A: Decoder](row: Row): A =
    parser.decode[A](row.body).fold(_ => throw new IllegalStateException("invalid ClickHouse metadata row: " + row.kind),identity)

  def header(a: Artifact): Row = encode(ManureKinds.Artifact,a.id,a.copy(manifestJson = ""))
  def listed(a: Artifact): Row =
    // CataloguePolicy only needs the searchable header. A receipt's activity update must not rewrite the listing.
    val summary = a.copy(createdByToken = "",lastActivityAt = a.createdAtSeconds,manifestJson = "",externalPasswordHash = None)
    encode(ManureKinds.Listed,a.id,summary).copy(columns = Columns.empty.copy(
      s1 = a.state.wire,s2 = digest(a.createdByUser),n1 = a.reservedBytes,
      a1 = Vector(a.name,a.visibility.wire,a.state.wire,a.kind.wire,a.createdByUser,a.hostname.getOrElse(""),
        a.projectPath.getOrElse(""),a.reservedBytes.toString) ++ a.tags))
  def expiry(seconds: Double): Columns = Columns.empty.copy(n1 = java.lang.Double.doubleToRawLongBits(seconds))

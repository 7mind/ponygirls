package ponygirls.retrieval.clickhouse

private[clickhouse] object ManifestRows {
  val Life = "retrieval.stage-life"
  val Version = "retrieval.stage-version"
  val Stage = "retrieval.stage-attempt"
  val Range = "retrieval.stage-range"
  val PieceId = "retrieval.stage-piece-id"
  val Head = "retrieval.stage-head"
  val Description = "retrieval.stage-description"
  val PairPage = "retrieval.stage-pair-page"
  val Queue = "retrieval.stage-queue"
  val Checkpoint = "retrieval.stage-checkpoint"
  val Kinds: Vector[String] = Vector(Life, Version, Stage, Range, PieceId, Head, Description, PairPage, Queue, Checkpoint)
}

private[clickhouse] final case class QueueOrigin(micros: Long, purge: Boolean) {
  def mark: Long = if (purge) QueueOrigin.Purge else QueueOrigin.Ordinary
}

private[clickhouse] object QueueOrigin {
  val Ordinary = 1L
  val Purge = 2L
  val MicrosPerMillis = 1000L
  def on(view: ponygirls.clickhouse.WriteView, purge: Boolean): QueueOrigin =
    QueueOrigin(Math.multiplyExact(view.stamp, MicrosPerMillis), purge)
  def of(row: ponygirls.clickhouse.Row): QueueOrigin = {
    val flag = row.columns.n2
    val at = row.columns.t1
    if ((flag != Ordinary && flag != Purge) || at < 0L || at % MicrosPerMillis != 0L) throw Bodies.unreadable(row)
    QueueOrigin(at, flag == Purge)
  }
  def instant(micros: Long): java.time.Instant = java.time.Instant.ofEpochMilli(micros / MicrosPerMillis)
}

private[clickhouse] object ManifestWire {
  import io.circe.{Decoder, Encoder, Json}
  import io.circe.syntax.*
  import ponygirls.clickhouse.{Columns, Row}
  import ponygirls.retrieval.*
  import ponygirls.retrieval.lexical.RuleId
  import java.nio.charset.StandardCharsets.UTF_8

  val PartPieces = 1024
  val PublishedVectorPieces = 1024
  val PublishedVectorBytes = 8L * 1024 * 1024
  val HeldReplyFraming = 256L
  // RowBinary has a four-byte slot and at most five length bytes each for id and vector.
  val HeldPieceFraming = 14L
  def heldPieceCharge(dimensions: Int, idBytes: Int): Long =
    (4L * (HeldPieceFraming + idBytes + dimensions.toLong * java.lang.Long.BYTES) + 2L) / 3L + 3L
  val DenseOrdinal = -1L
  val UnknownOrdinal = Int.MaxValue.toLong + 1L

  def ordinalCode(ordinal: HeldOrdinal): Long = ordinal match {
    case HeldOrdinal.Dense => DenseOrdinal
    case HeldOrdinal.Legacy(value) => value.fold(UnknownOrdinal)(_.toLong)
  }
  val CarryPieces = 4096
  val CarryLeaves = 16
  val PairPagePairs = 256
  val PageBytes = 16L * 1024 * 1024
  val ControlBytes = 128L * 1024
  val IdentityBytes = 16 * 1024
  val RecordBytes = 8L * 1024 * 1024
  val ReclaimIds = 256
  val LastLeaseMillis = 9999999999999L
  val ReadPage = 1024
  val IdBatch = 16
  val Switches = 16
  val SwitchRows = 8

  // The engine meters the block separately from each row's JSON wire length.
  val BlockRowOverhead = 512L
  private val BlockArrayItemOverhead = 16L
  def blockCharge(row: ponygirls.clickhouse.Row): Long = {
    val c = row.columns
    BlockRowOverhead + bytes(row.kind) + bytes(row.key) + bytes(row.body) + bytes(c.s1) + bytes(c.s2) +
      (c.a1.iterator ++ c.a2.iterator).map(s => bytes(s).toLong + BlockArrayItemOverhead).sum
  }

  def capacity(): Nothing = throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
  def bounded[A](work: => A): A = try work catch {
    case error: IllegalArgumentException if ScopeParameters.exceedsRequestBound(error) => capacity()
    case error: RetrievalError if error.code == "unavailable" && error.detail == ScopeParameters.RequestBound => capacity()
  }
  def incomplete(): Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)
  def requireRoom(ok: Boolean): Unit = if (!ok) capacity()
  def bytes(text: String): Int = text.getBytes(UTF_8).length
  def escaped(text: String): Int = bytes(Json.fromString(text).noSpaces)
  def charge(row: Row): Long = {
    val c = row.columns
    512L + escaped(row.kind) + escaped(row.key) + escaped(row.body) + escaped(c.s1) + escaped(c.s2) +
      (c.a1.iterator ++ c.a2.iterator).map(s => escaped(s).toLong + 1L).sum
  }
  def room(row: Row): Row = { requireRoom(charge(row) <= ControlBytes); row }
  def identity(s: String): Unit = {
    RetrievalChecks(s.nonEmpty, "invalid", "empty manifest identity")
    RetrievalChecks.encodable(s)
  }
  def indexed(s: String): String = {
    requireRoom(bytes(s) <= IdentityBytes)
    Names.base64(s)
  }
  def digit(n: Int): String = "%010d".formatLocal(java.util.Locale.ROOT, n)
  def number(n: Long): String = "%019d".formatLocal(java.util.Locale.ROOT, n)
  def pin(p: ManifestPin): Unit = { identity(p.version); identity(p.id) }
  def head(h: ManifestHead): Unit = { pin(h.pin); identity(h.metadataRevision) }
  def description(value: ManifestDescription): ManifestDescription = {
    value.audience.foreach(RetrievalChecks.encodable)
    value.expiresAt.foreach(EpochSeconds.check)
    value.copy(attributes = ProjectionAttribute.canonical(value.attributes))
  }

  private given Encoder[EpochSeconds] = Encoder.encodeBigDecimal.contramap(_.value)
  private given Decoder[EpochSeconds] = Decoder.decodeBigDecimal.map(EpochSeconds.apply)
  given Encoder[ProjectionAttribute] = Encoder.forProduct2("key", "value")(p => (p.key.value, p.value.value))
  given Decoder[ProjectionAttribute] = Decoder.forProduct2("key", "value")((k: String, v: String) => ProjectionAttribute(AttributeKey.parse(k), AttributeValue(v)))
  given Encoder[Incarnation] = Encoder.forProduct2("epoch", "live")(v => (v.epoch, v.live))
  given Decoder[Incarnation] = Decoder.forProduct2("epoch", "live")(Incarnation.apply)
  given Encoder[ManifestPin] = Encoder.forProduct2("version", "id")(v => (v.version, v.id))
  given Decoder[ManifestPin] = Decoder.forProduct2("version", "id")(ManifestPin.apply)
  given Encoder[ManifestHead] = Encoder.forProduct2("pin", "metadataRevision")(v => (v.pin, v.metadataRevision))
  given Decoder[ManifestHead] = Decoder.forProduct2("pin", "metadataRevision")(ManifestHead.apply)
  given Encoder[ManifestAuthority] = Encoder.forProduct2("build", "claim")(v => (v.build, v.claim))
  given Decoder[ManifestAuthority] = Decoder.forProduct2("build", "claim")(ManifestAuthority.apply)
  given Encoder[StageToken] = Encoder.forProduct5("namespace", "source", "incarnation", "version", "id")(v => (v.namespace, v.source, v.incarnation, v.version, v.id))
  given Decoder[StageToken] = Decoder.forProduct5("namespace", "source", "incarnation", "version", "id")(StageToken.apply)
  given Encoder[DescriptionToken] = Encoder.forProduct4("namespace", "source", "incarnation", "request")(v => (v.namespace, v.source, v.incarnation, v.request))
  given Decoder[DescriptionToken] = Decoder.forProduct4("namespace", "source", "incarnation", "request")(DescriptionToken.apply)
  private given Encoder[RuleId] = Encoder.forProduct3("name", "revision", "digest")(v => (v.name, v.revision, v.specSha256))
  private given Decoder[RuleId] = Decoder.forProduct3("name", "revision", "digest")(RuleId.apply)
  private given Encoder[EmbeddingSpace] = Encoder.forProduct7("model", "revision", "dimensions", "send", "query", "document", "normalization")(v =>
    (v.model, v.revision, v.dimensions, v.sendDimensions, v.queryPrefix, v.documentPrefix, v.normalization))
  private given Decoder[EmbeddingSpace] = Decoder.forProduct7("model", "revision", "dimensions", "send", "query", "document", "normalization")(EmbeddingSpace.apply)
  private given Encoder[RetrievalProfile] = Encoder.forProduct2("space", "policy")(v => (v.space, v.policy))
  private given Decoder[RetrievalProfile] = Decoder.forProduct2("space", "policy")(RetrievalProfile.apply)
  given Encoder[ManifestMode] = Encoder.instance {
    case ManifestMode.WordsOnly => Json.obj()
    case ManifestMode.Vectors(p, f) => Json.obj("profile" -> p.asJson, "form" -> f.toString.asJson)
  }
  given Decoder[ManifestMode] = Decoder.instance { c => c.get[Option[RetrievalProfile]]("profile").flatMap {
    case None => Right(ManifestMode.WordsOnly)
    case Some(p) => c.get[String]("form").flatMap(f => ManifestVectorForm.values.find(_.toString == f)
      .map(ManifestMode.Vectors(p, _)).toRight(io.circe.DecodingFailure("unknown component form", c.history)))
  }}
  given Encoder[HeldPublication] = Encoder.forProduct10("namespace", "source", "incarnation", "pin", "owners", "admissionOwner", "rule", "vectors", "count", "digest")(v =>
    (v.namespace, v.source, v.incarnation, v.pin, v.owners.toVector.sorted, v.admissionOwner, v.rule, (v.vectors: ManifestMode), v.chunkCount, v.contentDigest))
  given Decoder[HeldPublication] = Decoder.instance { c =>
    for {
      namespace <- c.get[String]("namespace"); source <- c.get[String]("source"); incarnation <- c.get[Incarnation]("incarnation")
      pin <- c.get[ManifestPin]("pin"); owners <- c.get[Set[String]]("owners"); owner <- c.get[Option[String]]("admissionOwner")
      rule <- c.get[RuleId]("rule"); mode <- c.get[ManifestMode]("vectors")
      vectors <- mode match {
        case v: ManifestMode.Vectors => Right(v)
        case _ => Left(io.circe.DecodingFailure("held publication has no vector binding", c.history))
      }
      count <- c.get[Int]("count"); digest <- c.get[String]("digest")
    } yield HeldPublication(namespace, source, incarnation, pin, owners, owner, rule, vectors, count, digest)
  }
  given Encoder[ManifestDescription] = Encoder.forProduct5("attributes", "audience", "eligible", "archived", "expiresAt")(v => (v.attributes, v.audience, v.eligible, v.archived, v.expiresAt))
  given Decoder[ManifestDescription] = Decoder.forProduct5("attributes", "audience", "eligible", "archived", "expiresAt")(ManifestDescription.apply)
  private given Encoder[DescriptionTarget] = Encoder.instance {
    case DescriptionTarget.Refresh(h) => Json.obj("head" -> h.asJson)
    case DescriptionTarget.Install(v, h, owners) => Json.obj("version" -> v.asJson, "head" -> h.asJson, "owners" -> owners.asJson)
  }
  private given Decoder[DescriptionTarget] = Decoder.instance { c => c.get[Option[String]]("version").flatMap {
    case None => c.get[ManifestHead]("head").map(DescriptionTarget.Refresh.apply)
    case Some(v) => for { h <- c.get[Option[ManifestHead]]("head"); o <- c.get[Set[String]]("owners") } yield DescriptionTarget.Install(v, h, o)
  }}
  given Encoder[DescriptionSpec] = Encoder.forProduct6("source", "incarnation", "target", "request", "header", "count")(v =>
    (v.source, v.incarnation, v.target, v.request, v.header, v.pairCount))
  given Decoder[DescriptionSpec] = Decoder.forProduct6("source", "incarnation", "target", "request", "header", "count")(DescriptionSpec.apply)
  given Encoder[StageSpec] = Encoder.forProduct14("source", "incarnation", "version", "expected", "authority", "rule", "mode", "count", "description", "owners", "admissionOwner", "parent", "digest", "replaces")(v =>
    (v.source, v.incarnation, v.version, v.expected, v.authority, v.rule, v.mode, v.chunkCount, v.description, v.owners, v.admissionOwner, v.parent, v.contentDigest, v.replaces))
  given Decoder[StageSpec] = Decoder.instance { c =>
    for {
      source <- c.get[String]("source"); incarnation <- c.get[Incarnation]("incarnation"); version <- c.get[String]("version")
      expected <- c.get[Option[ManifestHead]]("expected"); authority <- c.get[ManifestAuthority]("authority"); rule <- c.get[RuleId]("rule")
      mode <- c.get[ManifestMode]("mode"); count <- c.get[Int]("count"); desc <- c.get[DescriptionToken]("description")
      owners <- c.get[Set[String]]("owners"); admission <- c.get[Option[String]]("admissionOwner"); parent <- c.get[Option[ManifestPin]]("parent")
      digest <- c.get[String]("digest"); replaces <- c.get[Option[StageToken]]("replaces")
    } yield StageSpec(source, incarnation, version, expected, authority, rule, mode, count, desc, owners, admission, parent, digest, replaces)
  }
  given Encoder[StageProgress] = Encoder.forProduct2("next", "digest")(v => (v.next, v.digest))
  given Decoder[StageProgress] = Decoder.forProduct2("next", "digest")(StageProgress.apply)

  def get[A: Decoder](row: Row, field: String): A = Bodies.parse(row).hcursor.get[A](field).getOrElse(throw Bodies.unreadable(row))
  def row(kind: String, key: String, fields: (String, Json)*): Row = Row(kind, key, Json.obj(fields*).noSpaces, Columns.empty)
}

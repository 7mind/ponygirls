package manure.storage.clickhouse

import io.circe.{Codec,Decoder,Encoder}
import io.circe.generic.semiauto.deriveCodec
import java.util.HexFormat
import manure.*
import ponygirls.clickhouse.{Columns,Row}

/** Codecs of the metadata kinds. The artifact header excludes the manifest so scans never have to hydrate it. */
private[clickhouse] object MetadataRows:
  given Codec[UploadState] = Codec.from(Decoder.decodeString.map(UploadState.parse),Encoder.encodeString.contramap(_.wire))
  given Codec[Visibility] = Codec.from(Decoder.decodeString.map(Visibility.parse),Encoder.encodeString.contramap(_.wire))
  given Codec[ArtifactKind] = Codec.from(Decoder.decodeString.map(ArtifactKind.parse),Encoder.encodeString.contramap(_.wire))
  given Codec[Artifact] = deriveCodec
  given Codec[Receipt] = deriveCodec
  given Codec[OneTimeGrant] = deriveCodec
  given Codec[ContentGrant] = deriveCodec
  given Codec[Editing] = deriveCodec
  given Codec[ValueEntry] = deriveCodec
  given Codec[ValueChange] = deriveCodec
  given Codec[Edit] = deriveCodec

  private val parser = new io.circe.jawn.JawnParser(None,false)
  private val hex = HexFormat.of()
  // The terminator sorts below every hex digit, preserving byte order even for prefix-related components.
  def prefix(value: String): String = hex.formatHex(Exact.utf8(value)) + "!"
  def ordinal(value: Long): String = hex.toHexDigits(value ^ Long.MinValue)
  def receiptKey(id: String,path: String,offset: Long): String = prefix(id) + prefix(path) + ordinal(offset)
  def editKey(id: String,revision: Long): String = prefix(id) + ordinal(revision)

  def text(kind: String,key: String,body: String): Row = Row(kind,key,body,Columns.empty)
  def encode[A: Encoder](kind: String,key: String,value: A): Row = text(kind,key,summon[Encoder[A]].apply(value).noSpaces)
  def decode[A: Decoder](row: Row): A =
    parser.decode[A](row.body).fold(_ => throw new IllegalStateException("invalid ClickHouse metadata row: " + row.kind),identity)

  def header(a: Artifact): Row = encode(ManureKinds.Artifact,a.id,a.copy(manifestJson = ""))
  def listed(a: Artifact): Row =
    encode(ManureKinds.Listed,a.id,a.copy(manifestJson = "",externalPasswordHash = None)).copy(columns = Columns.empty.copy(
      s1 = a.state.wire,s2 = a.createdByUser,n1 = a.reservedBytes,
      a1 = Vector(a.name,a.visibility.wire,a.state.wire,a.kind.wire,a.createdByUser,a.hostname.getOrElse(""),
        a.projectPath.getOrElse(""),a.reservedBytes.toString) ++ a.tags))
  def expiry(seconds: Double): Columns = Columns.empty.copy(n1 = java.lang.Double.doubleToRawLongBits(seconds))

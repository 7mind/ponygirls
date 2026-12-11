package manure.storage.mongodb

import com.mongodb.client.model.{Filters,Projections,Sorts}
import manure.{DomainError,Exact,ManifestEntry,Require,SecretCodec}
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc,MongoEndpoint,MongoStore,Query,ReadUnit,Stored}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import java.util.Locale

private[mongodb] object MongoPayloadRows:
  // Every collection only has its _id index. Ranges of a version or file are contiguous in that index.
  val Claims = new Documents("manure_payload_claims",Vector.empty)
  val Heads = new Documents("manure_payload_heads",Vector.empty)
  val Versions = new Documents("manure_payload_versions",Vector.empty)
  val Files = new Documents("manure_payload_files",Vector.empty)
  val Pieces = new Documents("manure_payload_pieces",Vector.empty)
  val CandidatePieces = new Documents("manure_payload_candidate_pieces",Vector.empty)
  val Chunks = new Documents("manure_payload_chunk",Vector.empty)
  val OrphanScan = new Documents("manure_payload_orphan_scan",Vector.empty)
  val Claim = "writer"
  val Owner = "owner"
  val Stage = "stage"
  val Live = "live"
  val Manifest = "manifest"
  val Length = "length"
  val Data = "data"
  val Id = "_id"

  private val DatabasePrefix = "manure_payload_"
  def endpoint(main: MongoEndpoint): MongoEndpoint =
    val key = SecretCodec.sha256(Exact.utf8(main.database.toLowerCase(Locale.ROOT)))
    main.copy(database=DatabasePrefix + key.take(63 - DatabasePrefix.length))

  def prepare(store: MongoStore): Unit =
    store.direct.prepare()
    Vector(Claims,Heads,Versions,Files,Pieces,CandidatePieces,Chunks,OrphanScan).foreach(_.prepare(store))

  val KiB = 1024
  val MiB = KiB * KiB
  val PieceBytes = 256 * KiB
  val UnitBytes = 16L * MiB
  val ManifestBytes = 8 * MiB
  val ReadBytes = 4 * MiB
  val ScanPage = 128
  val OrphanWorkUnits = 16
  // A 1,024-code-point path needs at most 4,096 UTF-8 bytes. The rest covers IDs and BSON framing.
  val PathRowBytes = 8L * KiB
  val HeadRowBytes = 512L
  val VersionRowBytes = ManifestBytes + HeadRowBytes
  val PieceRowBytes = PieceBytes + PathRowBytes
  val MaxChunkPieces = ReadBytes / PieceBytes + 1
  val ChunkRowBytes = PathRowBytes

  private val ChunkId = "chunk"
  private val Token = "token"
  private val Version = "version"
  private val File = "file"
  private val First = "first"
  private val Count = "count"
  private val Attach = "attach"
  private val Accepted = "accepted"

  final case class Chunk(token: String,version: String,file: String,first: Long,count: Int,
                         length: Long,attach: Boolean,accepted: Boolean):
    def row: BsonDocument = Doc(Id -> Doc.text(ChunkId),Token -> Doc.text(token),Version -> Doc.text(version),
      File -> Doc.text(file),First -> Doc.long(first),Count -> Doc.int(count),Length -> Doc.long(length),
      Attach -> Doc.flag(attach),Accepted -> Doc.flag(accepted))
    def pieceIds: Vector[String] = Vector.tabulate(count)(i => pieceId(file,first+i))
    def id: String = ChunkId
  def chunk(unit: ReadUnit): Option[Chunk] = unit.in(Chunks.collection).get(ChunkId).map { doc =>
    val row = Chunks.stored(doc)
    val found = Chunk(row.text(Token),row.text(Version),row.text(File),row.long(First),row.int(Count),
      row.long(Length),row.flag(Attach),row.flag(Accepted))
    Require(found.file.startsWith(filePrefix(found.version)) && found.count >= 0 && found.count <= MaxChunkPieces &&
      found.first >= 0 && found.first <= Long.MaxValue / PieceBytes && found.length >= 0,"unavailable")
    found
  }

  def tooLarge: StorageFailure = StorageFailure(StorageFailureClass.UnitTooLarge,None)
  def checkedManifest(json: String): Unit = Require(Exact.utf8(json).length <= ManifestBytes,"invalid-manifest")

  final case class Pointers(stage: Option[String],live: Option[String]):
    def contains(version: String): Boolean = stage.contains(version) || live.contains(version)
    def empty: Boolean = stage.isEmpty && live.isEmpty
    def row(id: String): BsonDocument = Doc(Id -> Doc.text(id),Stage -> Doc.optional(stage)(Doc.text),Live -> Doc.optional(live)(Doc.text))
  def pointers(unit: ReadUnit,id: String): Pointers =
    unit.in(Heads.collection).get(id).fold(Pointers(None,None))(row => pointers(Heads.stored(row)))
  def pointers(p: Stored): Pointers =
    def version(slot: String) = p.textOption(slot).map { found =>
      Require(found.startsWith(versionPrefix(p.id)),"unavailable")
      found
    }
    Pointers(version(Stage),version(Live))
  def artifactId(id: String): String =
    Require(id.matches("[0-9a-f]{32}"),"unavailable")
    id
  def versionPrefix(id: String): String = s"$id/"
  def artifactOf(version: String): String = artifactId(version.takeWhile(_ != '/'))
  def filePrefix(version: String): String = s"$version/"
  def fileId(version: String,path: String): String = filePrefix(version) + path
  def piecePrefix(file: String): String = file + '\u0000'
  def pieceId(file: String,number: Long): String = piecePrefix(file) + f"$number%016x"
  def pieceNumber(id: String): Long = java.lang.Long.parseLong(id.takeRight(16),16)
  // Only slash and NUL terminate prefixes; advancing that final ASCII byte gives the exclusive upper key.
  def endOf(prefix: String): String = prefix.init + (prefix.last + 1).toChar
  def between(first: String,until: String): Bson = Filters.and(Filters.gte(Id,first),Filters.lt(Id,until))
  def within(prefix: String): Bson = between(prefix,endOf(prefix))
  def keys(filter: Bson,order: Bson,count: Int): Query =
    Query(filter).sorted(order).projected(Projections.include(Id)).hinted(Sorts.ascending(Id)).limited(count)
  def length(unit: ReadUnit,file: String): Option[Long] = unit.in(Files.collection).get(file).map(Files.stored(_).long(Length))
  def lengthRow(file: String,size: Long): BsonDocument = Doc(Id -> Doc.text(file),Length -> Doc.long(size))
  def piece(row: BsonDocument): Array[Byte] =
    val bytes = Pieces.stored(row).bytes(Data)
    if bytes.isEmpty || bytes.length > PieceBytes then throw DomainError("unavailable")
    bytes
  def pieceRow(id: String,bytes: Array[Byte]): BsonDocument = Doc(Id -> Doc.text(id),Data -> Doc.bytes(bytes))

  def versionManifest(unit: ReadUnit,version: String): Vector[ManifestEntry] =
    val marker = unit.in(Versions.collection).get(version).getOrElse(throw DomainError("unavailable"))
    manure.Manifest.decode(Versions.stored(marker).text(MongoPayloadRows.Manifest))
  def manifestFile(unit: ReadUnit,version: String,path: String): Option[ManifestEntry] =
    versionManifest(unit,version).find(e => e.path == path && !e.directory)
  def visibleChunk(unit: ReadUnit): Option[Chunk] =
    chunk(unit).filter(_.accepted)
  def size(unit: ReadUnit,file: String,entry: ManifestEntry,overlay: Option[Chunk]): Option[Long] =
    overlay.filter(_.file == file).map(_.length).orElse(length(unit,file)).orElse(Option.when(entry.size == 0)(0L))

  def fill(unit: ReadUnit,file: String,offset: Long,target: Array[Byte],start: Int,count: Int,
                   overlay: Option[Chunk]): Unit =
    if count > 0 then
      val until = offset + count
      val filter = between(pieceId(file,offset / PieceBytes),pieceId(file,(until-1L) / PieceBytes + 1L))
      def read(rows: Documents): Unit =
        unit.in(rows.collection).foreach(Query(filter).sorted(Sorts.ascending(Id)).hinted(Sorts.ascending(Id))) { row =>
          val base = pieceNumber(rows.stored(row).id) * PieceBytes
          val bytes = piece(row)
          val from = base.max(offset)
          val end = (base + bytes.length).min(until)
          if end > from then Array.copy(bytes,(from-base).toInt,target,start+(from-offset).toInt,(end-from).toInt)
        }
      read(Pieces)
      if overlay.exists(_.file == file) then read(CandidatePieces)

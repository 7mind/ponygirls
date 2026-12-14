package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import io.circe.{Codec, Json}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, ReadView, StagedTable}

/** Only the closed parent shapes of this owned pair. These seams install actual parent rows through control and
  * enumerate their actual products; no expected frame or archive payload is kept as a readback oracle. */
private[clickhouse] object ClickHouseTransferPublicationPayloadParents {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferArchiveValues.refuse
  import ChronicleKinds.{Rev, Src}

  private val archive = Set(Logical.Source, Logical.Revision, Logical.Origin)
  private val ParentCost = Cost(3, 64L * 1024, 64L * 1024, 0, 0, Vector.empty, 0, Set.empty, 0)

  private given Codec.AsObject[Prefix] = Codec.forProduct8("messages", "records", "rawBytes", "messageBytes", "fragmentBytes", "rawState", "chain", "messageTime")(
    (messages: Int, records: Int, rawBytes: Long, messageBytes: Long, fragmentBytes: Long, rawState: Bytes, chain: String, messageTime: Option[String]) =>
      Prefix(messages, records, rawBytes, messageBytes, fragmentBytes, rawState, Digest.parse(chain), messageTime.map(Instant.parse)))(p =>
    (p.messageCount, p.recordCount, p.rawBytes, p.messageBytes, p.fragmentCount, p.rawState, p.messageChain.hex, p.messageTime.map(_.toString)))
  private final case class Source(session: UUID, owner: String, key: String, revision: Int, published: Option[UUID], tombstone: Boolean)
  private final case class Revision(session: UUID, revision: Int, binding: UUID, epoch: UUID, digest: String, envelope: Json, prefix: Prefix, messages: Int, files: Int)
  private final case class Origin(epoch: UUID, session: UUID, path: Option[String], messageEnd: Int, recordEnd: Int)
  private given Codec.AsObject[Source] = Codec.forProduct6("session", "owner", "key", "revision", "published", "tombstone")(
    Source.apply)(r => (r.session, r.owner, r.key, r.revision, r.published, r.tombstone))
  private given Codec.AsObject[Revision] = Codec.forProduct9("session", "revision", "binding", "epoch", "digest", "envelope", "prefix", "messages", "files")(
    Revision.apply)(r => (r.session, r.revision, r.binding, r.epoch, r.digest, r.envelope, r.prefix, r.messages, r.files))
  private given Codec.AsObject[Origin] = Codec.forProduct5("epoch", "session", "path", "messageEnd", "recordEnd")(
    Origin.apply)(r => (r.epoch, r.session, r.path, r.messageEnd, r.recordEnd))
  private def inlineJson(v: Value): Json = v match {
    case Value.SemanticJson(json) => json
    case _ => throw TransferFailure(Refusal.InvalidBytes)
  }
  private def epoch(v: ArchiveOrigin): UUID = v match {
    case ArchiveOrigin.Epoch(id) => id
    case _ => throw TransferFailure(Refusal.InvalidRecord)
  }
  private def read[A: io.circe.Decoder](kind: Logical, native: Json): A = native.as[A].getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(kind)))

  private final class Parents(val family: FamilyOrder, val kinds: Set[Logical]) extends ClickHouseTransferKindSeam {
    val tables = Vector.empty[StagedTable]
    val groups = Map.empty[Logical, GroupLimit]
    def stage(row: Record): NativeRow = {
      val doc = row match {
        case r: Record.Source => summon[Codec.AsObject[Source]].apply(Source(r.session, r.owner, r.sourceKey, r.revision, r.published, r.tombstone))
        case r: Record.Revision => summon[Codec.AsObject[Revision]].apply(Revision(r.id.session, r.id.revision, r.binding, epoch(r.origin), r.digest.get,
          inlineJson(r.envelope), r.prefix.get, r.messages, r.files))
        case r: Record.Origin => summon[Codec.AsObject[Origin]].apply(Origin(epoch(r.id), r.session, r.rawPath, r.messageEnd, r.recordEnd))
        case _ => refuse(key(row), Refusal.InvalidRecord)
      }
      NativeRow(doc, Vector.empty)
    }
    def restore(kind: Logical, native: Json): Record = kind match {
      case Logical.Source => val s = read[Source](kind, native); Record.Source(s.session, s.owner, s.key, s.revision, s.published, s.tombstone)
      case Logical.Revision => val r = read[Revision](kind, native); Record.Revision(RevisionId(r.session, r.revision), r.binding, ArchiveOrigin.Epoch(r.epoch),
        Some(r.digest), Value.SemanticJson(r.envelope), Some(r.prefix), r.messages, r.files)
      case Logical.Origin => val o = read[Origin](kind, native); Record.Origin(ArchiveOrigin.Epoch(o.epoch), o.session, o.path, o.messageEnd, o.recordEnd)
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
    def cost(row: Record, in: FrozenRecord): IO[Cost] = IO.pure(ParentCost)
    def validate(in: StageView, row: Record, pos: Option[Bytes]): Option[Bytes] = None
    def coverage(in: StageView, pos: Option[Bytes]): Option[Bytes] = None
    def promote(view: ReadView, in: StageView, row: Record, pos: Option[Bytes]): Promotion = {
      def at(k: Key) = in.get(Link.Exact(k)).getOrElse(refuse(key(row), Refusal.MissingLink))
      val rows = row match {
        case s: Record.Source =>
          val revision = at(Key(Logical.Revision, Vector(Part.Id(s.session), Part.Num(s.revision)))).asInstanceOf[Record.Revision]
          val published = s.published.map { id =>
            val g = at(Key(Logical.Generation, Vector(Part.Id(s.session), Part.Id(id)))).asInstanceOf[Record.Generation]
            val l = g.lineage.get
            PublishedGeneration.Lineage(id, g.revision, l.id, l.version)
          }
          Vector(SrcRow.row(StoredSource(s.session, s.owner, s.sourceKey, s.revision, epoch(revision.origin), published, s.tombstone)), SourceRow.row(s.owner, s.sourceKey, s.session))
        case r: Record.Revision =>
          val a = at(Key(Logical.Origin, Vector(Part.Archive(r.origin)))).asInstanceOf[Record.Origin]
          val p = r.prefix.get
          val body = inlineJson(r.envelope)
          val request = ClickHouseTransferArchiveProducts.envelope(key(r), body)
          Vector(RevRow.row(StoredRevision(r.id.session, r.id.revision, r.binding, epoch(r.origin), 0, r.messages, p.recordCount, p.messageBytes,
            p.fragmentCount, List(StoredFile(a.rawPath.get, r.digest.get, p.rawBytes)), p.messageChain.hex,
            Some(java.util.HexFormat.of().formatHex(p.rawState.toArray)), p.messageTime.map(_.toString), RevRow.described(request), body)))
        case _: Record.Origin => Vector.empty // The epoch is addressed by the real revision rows.
        case _ => refuse(key(row), Refusal.InvalidRecord)
      }
      Promotion(Vector.empty, (out, _) => rows.foreach(out.put), None, Vector.empty)
    }
    private def all(view: ReadView, native: Kind) = view.range(native.page()(None, ClickHouseTransferPublicationPayloadProof.CensusRows))
    private def record(r: StoredRevision): Record.Revision = {
      val d = r.request.digest
      val p = Prefix(r.messages, r.records, r.files.head.bytes, r.messageBytes, r.fragments, java.util.HexFormat.of().parseHex(r.rawState.get).toVector,
        Digest.parse(r.chain), r.messageTime.map(Instant.parse))
      Record.Revision(RevisionId(r.source, r.revision), r.binding, ArchiveOrigin.Epoch(r.epoch), Some(d), Value.SemanticJson(r.envelope), Some(p), r.messages, r.files.size)
    }
    def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
      val from = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
      val records = kind match {
        case Logical.Source => all(view, Src).map(SrcRow.value).map(s => Record.Source(s.id, s.owner, s.key, s.head, s.published.map(_.generation), s.tombstone))
        case Logical.Revision => all(view, Rev).map(RevRow.value).map(record)
        case Logical.Origin => all(view, Rev).map(RevRow.value).groupBy(_.epoch).values.map { rs =>
          val r = rs.maxBy(_.revision)
          Record.Origin(ArchiveOrigin.Epoch(r.epoch), r.source, Some(r.files.head.path), r.messages, r.records)
        }.toVector
        case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
      }
      val eligible = records.sortBy(key)(using keyOrder).filter(r => from.forall(keyOrder.lt(_, key(r))))
      val answer = eligible.take(bounds.records)
      Page(answer, Option.when(answer.size < eligible.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(answer.last)))))
    }
    def productBlock(view: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = refuse(o.parent, Refusal.InvalidBytes)
    def checkProducts(view: ReadView, at: ExportWitness.Target, pos: Option[Bytes], bounds: Bounds): Option[Bytes] = None
  }

  def apply(config: EngineConfig, bounds: Bounds): Vector[ClickHouseTransferKindSeam] =
    ClickHouseTransferParts.compose(Vector(new Parents(FamilyOrder.Archive, archive),
      new ClickHouseTransferPublicationCoreImportParents("a", config),
      new ClickHouseTransferPublicationCoreImport(config, bounds), new ClickHouseTransferPublicationPayload(config, bounds)))
}

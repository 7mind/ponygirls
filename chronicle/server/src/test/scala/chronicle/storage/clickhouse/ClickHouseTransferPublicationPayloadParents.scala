package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.ProblemRows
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
  import ClickHouseTransferArchiveValues.{check, refuse}
  import ClickHouseTransferPublicationPayloadProof.interval
  import ChronicleKinds.{Gen, LSeg, Rev, Src}

  private val archive = Set(Logical.Source, Logical.Revision, Logical.Origin)
  private val publications = Set(Logical.Generation, Logical.Interval)
  private val ParentCost = Cost(3, 64L * 1024, 64L * 1024, 0, 0, Vector.empty, 0, Set.empty, 0)

  private given Codec.AsObject[Position] = Codec.forProduct2("major", "minor")(
    Position.apply)(r => (r.major, r.minor))
  private given Codec.AsObject[Prefix] = Codec.forProduct8("messages", "records", "rawBytes", "messageBytes", "fragmentBytes", "rawState", "chain", "messageTime")(
    (messages: Int, records: Int, rawBytes: Long, messageBytes: Long, fragmentBytes: Long, rawState: Bytes, chain: String, messageTime: Option[String]) =>
      Prefix(messages, records, rawBytes, messageBytes, fragmentBytes, rawState, Digest.parse(chain), messageTime.map(Instant.parse)))(p =>
    (p.messageCount, p.recordCount, p.rawBytes, p.messageBytes, p.fragmentCount, p.rawState, p.messageChain.hex, p.messageTime.map(_.toString)))
  private final case class Source(session: UUID, owner: String, key: String, revision: Int, published: Option[UUID], tombstone: Boolean)
  private final case class Revision(session: UUID, revision: Int, binding: UUID, epoch: UUID, digest: String, envelope: Json, prefix: Prefix, messages: Int, files: Int)
  private final case class Origin(epoch: UUID, session: UUID, path: Option[String], messageEnd: Int, recordEnd: Int)
  private final case class Generation(session: UUID, id: UUID, revision: Int, profile: String, format: String, count: Long, retired: Boolean, run: UUID,
    lineage: UUID, version: Int, parent: Option[UUID], window: Option[Int], cut: Option[Json], pieces: Long)
  private final case class Interval(lineage: UUID, lane: Int, since: Int, lo: Position, origin: UUID, until: Option[Int], hi: Position)
  private given Codec.AsObject[Source] = Codec.forProduct6("session", "owner", "key", "revision", "published", "tombstone")(
    Source.apply)(r => (r.session, r.owner, r.key, r.revision, r.published, r.tombstone))
  private given Codec.AsObject[Revision] = Codec.forProduct9("session", "revision", "binding", "epoch", "digest", "envelope", "prefix", "messages", "files")(
    Revision.apply)(r => (r.session, r.revision, r.binding, r.epoch, r.digest, r.envelope, r.prefix, r.messages, r.files))
  private given Codec.AsObject[Origin] = Codec.forProduct5("epoch", "session", "path", "messageEnd", "recordEnd")(
    Origin.apply)(r => (r.epoch, r.session, r.path, r.messageEnd, r.recordEnd))
  private given Codec.AsObject[Generation] = Codec.forProduct14("session", "id", "revision", "profile", "format", "count", "retired", "run", "lineage", "version", "parent", "window", "cut", "pieces")(
    Generation.apply)(r => (r.session, r.id, r.revision, r.profile, r.format, r.count, r.retired, r.run, r.lineage, r.version, r.parent, r.window, r.cut, r.pieces))
  private given Codec.AsObject[Interval] = Codec.forProduct7("lineage", "lane", "since", "lo", "origin", "until", "hi")(
    Interval.apply)(r => (r.lineage, r.lane, r.since, r.lo, r.origin, r.until, r.hi))

  private def inlineJson(v: Value): Json = v match {
    case Value.SemanticJson(json) => json
    case _ => throw TransferFailure(Refusal.InvalidBytes)
  }
  private def epoch(v: ArchiveOrigin): UUID = v match {
    case ArchiveOrigin.Epoch(id) => id
    case _ => throw TransferFailure(Refusal.InvalidRecord)
  }
  private def read[A: io.circe.Decoder](kind: Logical, native: Json): A = native.as[A].getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(kind)))

  private final class Parents(val family: FamilyOrder, val kinds: Set[Logical], jobs: Map[RevisionId, UUID]) extends ClickHouseTransferKindSeam {
    val tables = Vector.empty[StagedTable]
    val groups = Map.empty[Logical, GroupLimit]
    def stage(row: Record): NativeRow = {
      val doc = row match {
        case r: Record.Source => summon[Codec.AsObject[Source]].apply(Source(r.session, r.owner, r.sourceKey, r.revision, r.published, r.tombstone))
        case r: Record.Revision => summon[Codec.AsObject[Revision]].apply(Revision(r.id.session, r.id.revision, r.binding, epoch(r.origin), r.digest.get,
          inlineJson(r.envelope), r.prefix.get, r.messages, r.files))
        case r: Record.Origin => summon[Codec.AsObject[Origin]].apply(Origin(epoch(r.id), r.session, r.rawPath, r.messageEnd, r.recordEnd))
        case r: Record.Generation =>
          val l = r.lineage.get
          summon[Codec.AsObject[Generation]].apply(Generation(r.id.session, r.id.id, r.revision, r.profile, r.format.get, r.passageCount,
            r.retired, r.run.get, l.id, l.version, l.parent, l.lastWindow, l.cut.map(inlineJson), l.pieces))
        case r: Record.Interval =>
          check(key(r), r.stagedBy.contains(r.origin), Refusal.InvalidInterval)
          summon[Codec.AsObject[Interval]].apply(Interval(r.lineage, r.segment.ordinal, r.since.get, r.lo, r.origin, r.until, r.hi))
        case _ => refuse(key(row), Refusal.InvalidRecord)
      }
      NativeRow(doc, Vector.empty)
    }
    def restore(kind: Logical, native: Json): Record = kind match {
      case Logical.Source => val s = read[Source](kind, native); Record.Source(s.session, s.owner, s.key, s.revision, s.published, s.tombstone)
      case Logical.Revision => val r = read[Revision](kind, native); Record.Revision(RevisionId(r.session, r.revision), r.binding, ArchiveOrigin.Epoch(r.epoch),
        Some(r.digest), Value.SemanticJson(r.envelope), Some(r.prefix), r.messages, r.files)
      case Logical.Origin => val o = read[Origin](kind, native); Record.Origin(ArchiveOrigin.Epoch(o.epoch), o.session, o.path, o.messageEnd, o.recordEnd)
      case Logical.Generation => val g = read[Generation](kind, native); Record.Generation(GenerationId(g.session, g.id), g.revision, g.profile, Some(g.format),
        g.count, g.retired, Some(g.run), Some(Lineage(g.lineage, g.version, g.parent, g.window, g.cut.map(Value.SemanticJson(_)), g.pieces)))
      case Logical.Interval => val i = read[Interval](kind, native); Record.Interval(i.lineage, SegmentKind.fromOrdinal(i.lane), Some(i.since), Some(i.origin), i.lo, i.origin, i.until, i.hi)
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
        case g: Record.Generation =>
          val l = g.lineage.get
          val job = jobs(RevisionId(g.id.session, g.revision))
          Vector(GenRow.row(StoredGeneration(g.id.session, g.id.id, g.revision, g.profile, g.format.get, l.id, Some(l.version), g.run.get, job,
            l.parent, Math.toIntExact(g.passageCount), Math.toIntExact(l.pieces), l.cut.map(inlineJson), g.retired, published = true)),
            LVerRow.row(StoredVersion(l.id, l.version, g.id.id, g.run.get, job)))
        case r: Record.Interval => Vector(LSegRow.row(Segment(r.lineage, chronicle.GenerationRows.Kind.valueOf(r.segment.toString),
          r.since.get, (r.lo.major, r.lo.minor), (r.hi.major, r.hi.minor), r.origin, r.until.fold(Segment.Open)(_.toLong))))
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
        case Logical.Generation => all(view, Gen).map(GenRow.value).map { g =>
          val cut = g.cut.map(j => ProblemRows.Cut.decode(j, g.source, g.run))
          Record.Generation(GenerationId(g.source, g.id), g.revision, g.profile, Some(g.format), g.passages.toLong, g.retired, Some(g.run),
            Some(Lineage(g.lineage, g.version.get, g.parent, cut.map(_.window), g.cut.map(Value.SemanticJson(_)), g.pieces.toLong)))
        }
        case Logical.Interval => all(view, LSeg).map(r => interval(LSegRow.value(r)))
        case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
      }
      val eligible = records.sortBy(key)(using keyOrder).filter(r => from.forall(keyOrder.lt(_, key(r))))
      val answer = eligible.take(bounds.records)
      Page(answer, Option.when(answer.size < eligible.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(answer.last)))))
    }
    def productBlock(view: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = refuse(o.parent, Refusal.InvalidBytes)
    def checkProducts(view: ReadView, at: ExportWitness.Target, pos: Option[Bytes], bounds: Bounds): Option[Bytes] = None
  }

  def apply(config: EngineConfig, bounds: Bounds, jobs: Map[RevisionId, UUID]): Vector[ClickHouseTransferKindSeam] = {
    val core = new Parents(FamilyOrder.Publication, publications, jobs)
    val payload = new ClickHouseTransferPublicationPayload(config, bounds)
    Vector(new Parents(FamilyOrder.Archive, archive, jobs), new ClickHouseTransfer.FrozenAdmission {
      val family = FamilyOrder.Publication
      val kinds = core.kinds ++ payload.kinds
      val tables = payload.tables
      val groups = payload.groups
      override def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = payload.admitFrozen(source, manifest).map { plan =>
        new ClickHouseTransfer.FrozenPlan {
          def cost(row: Record, in: FrozenRecord): IO[Cost] = if (payload.kinds(row.kind)) plan.cost(row, in) else core.cost(row, in)
          override def finish: IO[Unit] = plan.finish
        }
      }
      private def by(k: Logical): ClickHouseTransferKindSeam = if (payload.kinds(k)) payload else core
      def stage(row: Record): NativeRow = by(row.kind).stage(row)
      def restore(kind: Logical, native: Json): Record = by(kind).restore(kind, native)
      def cost(row: Record, in: FrozenRecord): IO[Cost] = by(row.kind).cost(row, in)
      def validate(in: StageView, row: Record, pos: Option[Bytes]): Option[Bytes] = by(row.kind).validate(in, row, pos)
      def coverage(in: StageView, pos: Option[Bytes]): Option[Bytes] = payload.coverage(in, pos)
      def promote(view: ReadView, in: StageView, row: Record, pos: Option[Bytes]): Promotion = by(row.kind).promote(view, in, row, pos)
      def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = by(kind).page(view, at, kind, after, bounds)
      def productBlock(view: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = by(o.parent.kind).productBlock(view, at, o, offset)
      def checkProducts(view: ReadView, at: ExportWitness.Target, pos: Option[Bytes], bounds: Bounds): Option[Bytes] = payload.checkProducts(view, at, pos, bounds)
    })
  }
}

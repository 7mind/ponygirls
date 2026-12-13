package chronicle.storage.clickhouse

import chronicle.{SearchPolicy, api}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.{Codec, Decoder, Encoder, Json}
import java.util.UUID
import ponygirls.clickhouse.Row

private[clickhouse] object ClickHouseTransferPublicationCoreImportRows {
  import ClickHouseTransferKindSeam.{Cost, NativeIdentity, NativeRow}
  import ClickHouseTransferPublicationCoreValues.*

  private given Codec[GenerationId] = Codec.forProduct2("session", "generation")(GenerationId.apply)(g => (g.session, g.id))
  private given Codec[Position] = Codec.forProduct2("major", "minor")(Position.apply)(p => (p.major, p.minor))
  private given Codec[SegmentKind] = Codec.from(Decoder.decodeInt.emapTry(n => scala.util.Try(SegmentKind.fromOrdinal(n))),
    Encoder.encodeInt.contramap(_.ordinal))
  private given Codec[Digest] = Codec.from(Decoder.decodeString.emapTry(s => scala.util.Try(Digest.parse(s))), Encoder.encodeString.contramap(_.hex))
  private given Codec[ValueRef] = Codec.forProduct2("length", "hash")(ValueRef.apply)(v => (v.length, v.sha256))
  private given Codec[Value] = Codec.from(Decoder.instance { c =>
    if (c.downField("inline").succeeded) c.get[Json]("inline").map(Value.SemanticJson.apply)
    else c.get[ValueRef]("blocked").map(Value.Blocked(ValueForm.SemanticJson, _))
  }, Encoder.instance {
    case Value.SemanticJson(body) => Json.obj("inline" -> body)
    case Value.Blocked(ValueForm.SemanticJson, ref) => Json.obj("blocked" -> summon[Codec[ValueRef]].apply(ref))
    case _ => throw TransferFailure(Refusal.InvalidBytes, Some(Logical.Generation))
  })
  private given Codec[Lineage] = Codec.forProduct6("lineage", "version", "parent", "window", "cut", "pieces")(Lineage.apply)(l =>
    (l.id, l.version, l.parent, l.lastWindow, l.cut, l.pieces))
  private val generation = Codec.forProduct8("id", "revision", "profile", "format", "passages", "retired", "run", "lineage")(
    new Record.Generation(_, _, _, _, _, _, _, _))(g => (g.id, g.revision, g.profile, g.format, g.passageCount, g.retired, g.run, g.lineage))
  private val interval = Codec.forProduct8("lineage", "lane", "since", "author", "lo", "origin", "until", "hi")(
    new Record.Interval(_, _, _, _, _, _, _, _))(i => (i.lineage, i.segment, i.since, i.stagedBy, i.lo, i.origin, i.until, i.hi))

  private def identity(k: chronicle.storage.clickhouse.Kind, name: String): NativeIdentity = NativeIdentity(k.name, name)
  def stage(row: Record): NativeRow = row match {
    case r: Record.Generation =>
      val ids = Vector(identity(GenRow.kind, GenRow.key(r.id.session, r.id.id))) ++
        r.lineage.filterNot(_ => r.retired).map(l => identity(LVerRow.kind, LVerRow.kind.key(l.id, l.version)))
      NativeRow(local(key(r))(generation(r)), ids)
    case r: Record.Interval =>
      val product = ClickHouseTransferPublicationCoreIntervals.intervalRow(r)
      NativeRow(interval(r), Vector(NativeIdentity(product.kind, product.key)))
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(row.kind), Some(rangeOf(key(row))))
  }
  def restore(kind: Logical, native: Json): Record = (kind match {
    case Logical.Generation => generation.decodeJson(native)
    case Logical.Interval => interval.decodeJson(native)
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }).getOrElse(throw TransferFailure(Refusal.InvalidBytes, Some(kind)))

  def revisionKey(g: Record.Generation): Key = Key(Logical.Revision, Vector(Part.Id(g.id.session), Part.Num(g.revision)))
  def publish(owner: String, g: StoredGeneration, pointer: PublishedGeneration, request: api.IngestRequest,
    generated: Iterable[String]): Vector[Row] = {
    val (lane, version) = pointer match {
      case p: PublishedGeneration.Lineage => p.lineage -> p.version
      // Pub's numeric slot is required by the existing search codec. A flat's batch namespace is
      // its generation id; this slot does not give it a version row or a wire lineage.
      case p: PublishedGeneration.Flat => p.generation -> 0
    }
    val metadata = request.metadata
    // Pieces names its acknowledged runs later; Tags folds lineage counts, not flat membership.
    Vector(PubRow.row(PublishedScope(owner, g.source, pointer.generation, pointer.revision, lane, version, g.profile, g.current, g.retired,
      RevRow.described(request), metadata.startedAt.flatMap(SearchPolicy.microsecond), metadata.project, metadata.gitBranch, Vector.empty)),
      PubTagRow.row(PubTagRow.of(owner, g.source, generated, metadata.tags)))
  }

  def charge(k: Key, rows: Vector[Row], config: ponygirls.clickhouse.EngineConfig): Cost = {
    val measured = rows.map(Measure.of)
    val result = Charge(rows.size, measured.sum, measured.max, rows.map(RawFiles.maxControlLine).max)
    result.fits(config.units, StorageLimits.of(config).rowBytes, k)
    result.seam
  }
}

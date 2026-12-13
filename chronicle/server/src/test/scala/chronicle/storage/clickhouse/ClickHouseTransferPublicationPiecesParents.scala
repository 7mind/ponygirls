package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.{ArchiveDeclaration, GenerationRows, ProblemRows, SearchPolicy}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, ReadView, RuntimeInventory as Physical, StagedTable}

/** Test-only 41/42 adapter until the core importer lands. Scope metadata is what the core must install before
  * the pieces acknowledge their runs. The archive, registry, payload and pieces run their real transfer parts. */
private[clickhouse] object ClickHouseTransferPublicationPiecesParents {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferArchiveValues.refuse
  val kinds = Set(Logical.Generation, Logical.Interval)

  val archiveKinds = Set(Logical.Source, Logical.Revision, Logical.Origin, Logical.Message)

  def entrance(f: ClickHouseFixture, config: EngineConfig, declaration: ArchiveDeclaration, binding: chronicle.PostgresTransferFence.Bindings,
    bounds: Bounds, parents: Vector[Record], jobs: Map[RevisionId, Record.Job], includeTags: Boolean): Resource[IO, StoreImport] = ClickHouseEngine.resource(config).map { engine =>
    val physical = new Physical(f.db.direct, f.db.name, config.units)
    val real = Vector(new ClickHouseTransferRegistryImport(declaration, config, bounds), new Archive(parents),
      new ClickHouseTransferPublicationPayload(config, bounds), new ClickHouseTransferPublicationPieces(declaration, config, bounds)) ++
      Option.when(includeTags)(new ClickHouseTransferPublicationTags(config, bounds))
    new ClickHouseTransfer(engine, physical, config, declaration, binding.placement, binding.accountKeyIdentity,
      binding.adoption, binding.policy, bounds, real :+ new Core(parents.filter(p => kinds(p.kind)), jobs))
  }
  private final class Archive(input: Vector[Record]) extends ClickHouseTransferKindSeam {
    val family = FamilyOrder.Archive
    val kinds = archiveKinds
    val groups = Map.empty[Logical, GroupLimit]
    val tables = Vector(ChronicleTables.Messages)
    private val byHash = input.filter(p => kinds(p.kind)).map(r => Digest.hash(encode(r)).hex -> r).toMap
    private val sources = input.collect { case s: Record.Source => s.session -> s }.toMap
    private val generations = input.collect { case g: Record.Generation => g.id.id -> g }.toMap
    private val cuts = input.collect { case r: Record.Revision => r.id -> r }.toMap
    private val origins = input.collect { case o: Record.Origin => o.id -> o }.toMap
    private val messages = input.collect { case m: Record.Message => m }.groupBy(_.origin).view.mapValues(_.sortBy(_.position)).toMap
    private def raw(v: Value): Json = v match {
      case Value.SemanticJson(j) => j
      case _ => throw TransferFailure(Refusal.InvalidBytes)
    }
    private def epoch(o: ArchiveOrigin) = o match {
      case ArchiveOrigin.Epoch(id) => id
      case _ => throw TransferFailure(Refusal.SourceLayout)
    }
    private def before(r: Record.Revision) = cuts.get(r.id.copy(revision = r.id.revision - 1)).filter(_.origin == r.origin)
    private def metadata(r: Record.Revision): StoredRevision = {
      val p = r.prefix.get
      val j = raw(r.envelope)
      val description = ClickHouseTransferArchiveProducts.envelope(key(r), j)
      val segments = cuts.valuesIterator.count(c => c.id.session == r.id.session && c.origin == r.origin && c.id.revision <= r.id.revision)
      StoredRevision(r.id.session, r.id.revision, r.binding, epoch(r.origin), segments, r.messages, p.recordCount, p.messageBytes,
        p.fragmentCount, List(StoredFile(origins(r.origin).rawPath.get, r.digest.get, p.rawBytes)), p.messageChain.hex,
        Some(java.util.HexFormat.of().formatHex(p.rawState.toArray)), p.messageTime.map(_.toString), RevRow.described(description), j)
    }
    private def insert(r: Record.Revision): Vector[ProductInsert] = {
      val first = before(r).fold(0)(_.messages)
      val rows = messages.getOrElse(r.origin, Vector.empty).slice(first, r.messages).map { m =>
        ClickHouseTransferArchiveProducts.messageRow(m, raw(m.message), BlockBytes, BlockBytes).row
      }
      if (rows.isEmpty) Vector.empty else Vector(ProductInsert(ChronicleTables.Messages, sources(r.id.session).owner, r.id.session.toString, rows))
    }
    private def segment(r: Record.Revision, name: String) = {
      val meta = metadata(r)
      val prior = before(r)
      val first = prior.fold(0)(_.messages)
      val records = prior.flatMap(_.prefix).fold(0)(_.recordCount)
      val stages = ChronicleTables.SegmentTables.map(t => if (t == ChronicleTables.Messages) name else "").toVector
      SegRow.row(StoredSegment(r.id.session, meta.epoch, meta.segments - 1, first, r.messages - first, Nil, records, meta.records - records, 0, stages))
    }
    private def plan(r: Record, name: String): Vector[ponygirls.clickhouse.Row] = r match {
      case s: Record.Source =>
        val h = cuts(RevisionId(s.session, s.revision))
        val current = s.published.map(generations).map { g =>
          val l = g.lineage.get
          PublishedGeneration.Lineage(g.id.id, g.revision, l.id, l.version)
        }
        Vector(SrcRow.row(StoredSource(s.session, s.owner, s.sourceKey, s.revision, epoch(h.origin), current, s.tombstone)),
          SourceRow.row(s.owner, s.sourceKey, s.session), SrcByRow.row(HeadDescription(s.owner, s.session, s.revision, h.messages,
            h.prefix.flatMap(_.messageTime).map(_.toString), "")))
      case r: Record.Revision => Vector(RevRow.row(metadata(r)), segment(r, name))
      case _ => Vector.empty
    }
    def stage(r: Record): NativeRow = NativeRow(Json.fromString(Digest.hash(encode(r)).hex), Vector.empty)
    def restore(k: Logical, native: Json): Record = native.asString.flatMap(byHash.get).filter(_.kind == k)
      .getOrElse(refuse(Key(k, Vector.empty), Refusal.InvalidRecord))
    def cost(r: Record, in: FrozenRecord): IO[Cost] = IO {
      val staged = r match { case rev: Record.Revision => insert(rev); case _ => Vector.empty }
      val control = plan(r, ClickHouseTransferRows.SizedStage)
      val inserts = staged.map { i =>
        val (content, frames, chars) = ClickHouseTransferPromotion.evidence(i)
        val ref = control.find(_.kind == SegRow.kind.name).get
        InsertCost(i.table, i.namespace, i.source, i.rows.size, chars, content.length, frames.map(_.length).max, utf8(s"${ref.kind}:${ref.key}").size)
      }
      Cost(control.size.toLong, control.iterator.map(Measure.of).sum, control.map(RawFiles.maxControlLine).maxOption.getOrElse(0L),
        inserts.iterator.map(_.rows.toLong).sum, inserts.iterator.map(_.characters).sum, inserts, 0, Set.empty, 0)
    }
    def validate(in: StageView, r: Record, pos: Option[Bytes]): Option[Bytes] = None
    def coverage(in: StageView, pos: Option[Bytes]): Option[Bytes] = None
    def promote(v: ReadView, in: StageView, r: Record, pos: Option[Bytes]): Promotion = {
      val staged = r match { case rev: Record.Revision => insert(rev); case _ => Vector.empty }
      Promotion(staged, (out, ack) => plan(r, ack.headOption.fold("")(_.id)).foreach(out.put), None, Vector.empty)
    }
    def page(v: ReadView, at: ExportWitness.Target, k: Logical, a: Option[Cursor], b: Bounds): Page = {
      val last = a.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
      val tail = byHash.valuesIterator.filter(r => r.kind == k && last.forall(keyOrder.lt(_, key(r)))).toVector.sortBy(key)(using keyOrder)
      val rows = tail.take(b.records).map {
        case r: Record.Source =>
          val n = SrcRow.value(v.get(SrcRow.kind.name, SrcRow.kind.key(r.session)).get)
          Record.Source(n.id, n.owner, n.key, n.head, n.published.map(_.generation), n.tombstone)
        case r: Record.Revision =>
          val n = Reads.revision(v, r.id.session, r.id.revision)
          require(n == metadata(r)); r
        case m: Record.Message =>
          val source = sources(origins(m.origin).session)
          val r = Reads.revision(v, source.session, source.revision)
          val held = Content.Held(source.owner, r)
          val frame = Content.values(v, held, Content.sizes(v, held, m.position, m.position + 1)).head
          val j = chronicle.Wire.parse(frame)
          Record.Message(m.origin, m.position, Content.message(frame).id, Value.SemanticJson(j))
        case r => r // Origin is a fixture locator for the ordinary stored cuts, not the proof under test.
      }
      Page(rows, Option.when(rows.size < tail.size)(Cursor(k, at.snapshot, CursorPosition.Keyset(key(rows.last)))))
    }
    def productBlock(v: ReadView, at: ExportWitness.Target, o: BlockObligation, n: Long): Bytes = refuse(o.parent, Refusal.InvalidBytes)
    def checkProducts(unit: ReadView, at: ExportWitness.Target, pos: Option[Bytes], bounds: Bounds): Option[Bytes] = None
  }

  private final class Core(input: Vector[Record], jobs: Map[RevisionId, Record.Job]) extends ClickHouseTransferKindSeam {
    val family = FamilyOrder.Publication
    val kinds = ClickHouseTransferPublicationPiecesParents.kinds
    val groups = Map.empty[Logical, GroupLimit]
    val tables = Vector.empty[StagedTable]
    private val byHash = input.map(r => Digest.hash(encode(r)).hex -> r).toMap
    def stage(r: Record): NativeRow = NativeRow(Json.fromString(Digest.hash(encode(r)).hex), Vector.empty)
    def restore(k: Logical, native: Json): Record = native.asString.flatMap(byHash.get).filter(_.kind == k)
      .getOrElse(refuse(Key(k, Vector.empty), Refusal.InvalidRecord))
    def cost(r: Record, in: FrozenRecord): IO[Cost] = IO.pure(Cost(4, 65536, 65536, 0, 0, Vector.empty, 0, Set.empty, 0))
    def validate(in: StageView, r: Record, pos: Option[Bytes]): Option[Bytes] = None
    def coverage(in: StageView, pos: Option[Bytes]): Option[Bytes] = None
    def promote(view: ReadView, in: StageView, r: Record, pos: Option[Bytes]): Promotion = {
      val k = key(r)
      def semantic(v: Value): Json = v match {
        case Value.SemanticJson(j) => j
        case _ => refuse(k, Refusal.InvalidBytes)
      }
      val rows = r match {
        case g: Record.Generation =>
          val l = g.lineage.get
          val id = g.id.session
          val job = jobs(RevisionId(id, g.revision))
          val gen = StoredGeneration(id, g.id.id, g.revision, g.profile, g.format.get, l.id, Some(l.version), g.run.get, job.job,
            l.parent, g.passageCount.toInt, l.pieces.toInt, l.cut.map(semantic), g.retired, published = true)
          val source = SrcRow.value(view.get(SrcRow.kind.name, SrcRow.kind.key(id)).get)
          val current = source.published.exists(_.generation == g.id.id)
          val pub = if (current) {
            val rev = Reads.revision(view, id, g.revision)
            val m = rev.request.metadata
            Vector(PubRow.row(PublishedScope(source.owner, id, gen.id, g.revision, l.id, l.version, g.profile, gen.current, gen.retired,
              rev.described, m.startedAt.flatMap(SearchPolicy.microsecond), m.project, m.gitBranch, Vector.empty)),
              PubTagRow.row(PubTagRow.of(source.owner, id, Vector.empty, m.tags)))
          } else Vector.empty
          Vector(GenRow.row(gen), LVerRow.row(StoredVersion(l.id, l.version, gen.id, gen.run, job.job))) ++ pub
        case i: Record.Interval => Vector(LSegRow.row(Segment(i.lineage, GenerationRows.Kind.valueOf(i.segment.toString), i.since.get,
          (i.lo.major, i.lo.minor), (i.hi.major, i.hi.minor), i.origin, i.until.fold(Segment.Open)(_.toLong))))
        case _ => refuse(k, Refusal.InvalidRecord)
      }
      Promotion(Vector.empty, (out, _) => rows.foreach(out.put), None, Vector.empty)
    }
    def page(v: ReadView, at: ExportWitness.Target, k: Logical, a: Option[Cursor], b: Bounds): Page = {
      val last = a.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
      val products: Vector[Record] = k match {
        case Logical.Generation => v.range(GenRow.kind.page()(None, 64)).map(GenRow.value).map { g =>
          val cut = g.cut.map(ProblemRows.Cut.decode(_, g.source, g.run))
          Record.Generation(GenerationId(g.source, g.id), g.revision, g.profile, Some(g.format), g.passages.toLong, g.retired,
            Some(g.run), Some(Lineage(g.lineage, g.version.get, g.parent, cut.map(_.window), g.cut.map(Value.SemanticJson.apply), g.pieces.toLong)))
        }
        case Logical.Interval => v.range(LSegRow.kind.page()(None, 64)).map(r => ClickHouseTransferPublicationPayloadProof.interval(LSegRow.value(r)))
        case _ => refuse(Key(k, Vector.empty), Refusal.InvalidRecord)
      }
      val tail = products.sortBy(key)(using keyOrder).filter(r => last.forall(keyOrder.lt(_, key(r))))
      val out = tail.take(b.records)
      Page(out, Option.when(out.size < tail.size)(Cursor(k, at.snapshot, CursorPosition.Keyset(key(out.last)))))
    }
    def productBlock(v: ReadView, at: ExportWitness.Target, o: BlockObligation, n: Long): Bytes = refuse(o.parent, Refusal.InvalidBytes)
    def checkProducts(unit: ReadView, at: ExportWitness.Target, pos: Option[Bytes], bounds: Bounds): Option[Bytes] = None
  }
}

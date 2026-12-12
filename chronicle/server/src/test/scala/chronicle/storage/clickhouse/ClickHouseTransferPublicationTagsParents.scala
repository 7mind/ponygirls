package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.{ArchiveDeclaration, GenerationRows, Wire}
import chronicle.api.Chunk
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, ReadView, Row, RuntimeInventory as Physical, StagedRow, StagedTable, StagedValue}

/** Delete when the other archive/publication parts are joined. Only the parents of the tag slice are faked.
  * The dictionary is a fixture codec for those frames; each named native parent is actually installed and read.
  * In particular it cannot restore, price, promote or export a tag. */
private[clickhouse] object ClickHouseTransferPublicationTagsParents {
  import ClickHouseTransferKindSeam.*
  val archiveKinds = Set(Logical.Source, Logical.Revision, Logical.Origin)
  val publicationKinds = Set(Logical.Generation, Logical.Interval, Logical.Passage, Logical.Piece)
  private def bad(kind: Logical): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  private def semantic(v: Value): Json = v match {
    case Value.SemanticJson(json) => json
    case _ => throw TransferFailure(Refusal.InvalidBytes)
  }
  private def value(v: String): StagedValue = StagedValue.Text(v)
  private val SizedStage = RawFiles.StageWidthPlaceholder

  def entrance(f: ClickHouseFixture, config: EngineConfig, declaration: ArchiveDeclaration, binding: chronicle.PostgresTransferFence.Bindings,
    bounds: Bounds, parents: Vector[Record]): Resource[IO, StoreImport] = ClickHouseEngine.resource(config).evalMap { engine => IO {
    val native = new Physical(f.db.direct, f.db.name, config.units)
    val tags = new ClickHouseTransferPublicationTags(config, bounds)
    val archive = new Parents(FamilyOrder.Archive, archiveKinds, parents, config)
    val pub = new Parents(FamilyOrder.Publication, publicationKinds, parents, config)
    val registry = new ClickHouseTransferRegistryImport(declaration, config, bounds)
    new ClickHouseTransfer(engine, native, config, declaration, binding.placement, binding.accountKeyIdentity,
      binding.adoption, binding.policy, bounds, Vector(registry, archive, new Together(pub, tags)))
  } }

  private final class Together(parent: Parents, tags: ClickHouseTransferPublicationTags) extends ClickHouseTransfer.FrozenAdmission {
    val family = tags.family
    val kinds = parent.kinds ++ tags.kinds
    val tables = parent.tables ++ tags.tables
    val groups = tags.groups
    private def owns(k: Logical): ClickHouseTransferKindSeam = if (tags.kinds(k)) tags else parent
    def admitFrozen(s: ExportView, m: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = tags.admitFrozen(s, m).map { admitted =>
      new ClickHouseTransfer.FrozenPlan {
        def cost(r: Record, input: FrozenRecord): IO[Cost] = if (tags.kinds(r.kind)) admitted.cost(r, input) else parent.cost(r, input)
        override def finish: IO[Unit] = admitted.finish
      }
    }
    def stage(r: Record) = owns(r.kind).stage(r)
    def restore(k: Logical, j: Json) = owns(k).restore(k, j)
    def cost(r: Record, input: FrozenRecord) = owns(r.kind).cost(r, input)
    def validate(s: StageView, r: Record, p: Option[Bytes]) = owns(r.kind).validate(s, r, p)
    def coverage(s: StageView, p: Option[Bytes]) = tags.coverage(s, p)
    def promote(v: ReadView, s: StageView, r: Record, p: Option[Bytes]) = owns(r.kind).promote(v, s, r, p)
    def page(v: ReadView, at: ExportWitness.Target, k: Logical, a: Option[Cursor], b: Bounds) = owns(k).page(v, at, k, a, b)
    def productBlock(v: ReadView, at: ExportWitness.Target, o: BlockObligation, n: Long) = owns(o.parent.kind).productBlock(v, at, o, n)
    def checkProducts(v: ReadView, at: ExportWitness.Target, p: Option[Bytes], b: Bounds) = tags.checkProducts(v, at, p, b)
  }

  private final class Parents(val family: FamilyOrder, val kinds: Set[Logical], parents: Vector[Record], config: EngineConfig) extends ClickHouseTransferKindSeam {
    val groups = Map.empty[Logical, GroupLimit]
    val tables = if (family == FamilyOrder.Publication) Vector(ChronicleTables.Passages, ChronicleTables.Pieces) else Vector.empty[StagedTable]
    private val byKind = parents.filter(r => kinds(r.kind)).groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
    private val dictionary = byKind.valuesIterator.flatten.map(r => token(r) -> r).toMap
    private val gs = parents.collect { case r: Record.Generation => r.id.id -> r }.toMap
    private val ss = parents.collect { case r: Record.Source => r.session -> r }.toMap
    private val vs = parents.collect { case r: Record.Revision => r.id -> r }.toMap
    private def token(r: Record): String = Digest.hash(encode(r)).hex
    private def epoch(o: ArchiveOrigin): UUID = o match { case ArchiveOrigin.Epoch(id) => id; case _ => bad(Logical.Origin) }
    private def plan(r: Record): Vector[Row] = r match {
      case s: Record.Source =>
        val g = gs(s.published.get); val l = g.lineage.get; val v = vs(RevisionId(s.session, g.revision)); val rep = rev(v)
        val request = rep.request
        val head = rev(vs(RevisionId(s.session, s.revision)))
        Vector(SrcByRow.row(HeadDescription(s.owner, s.session, s.revision, head.messages, head.messageTime, "")), SourceRow.row(s.owner, s.sourceKey, s.session), SrcRow.row(StoredSource(s.session, s.owner, s.sourceKey, s.revision, epoch(v.origin),
          Some(PublishedGeneration.Lineage(g.id.id, g.revision, l.id, l.version)), s.tombstone)),
          PubRow.row(PublishedScope(s.owner, s.session, g.id.id, g.revision, l.id, l.version, g.profile, current = true, retired = false,
            rep.described, None, request.metadata.project, request.metadata.gitBranch, Vector.empty)),
          PubTagRow.row(PubTagRow.of(s.owner, s.session, Vector.empty, request.metadata.tags)))
      case v: Record.Revision => Vector(RevRow.row(rev(v)))
      case g: Record.Generation =>
        val l = g.lineage.get; val run = g.run.get
        Vector(GenRow.row(StoredGeneration(g.id.session, g.id.id, g.revision, g.profile, g.format.get, l.id, Some(l.version), run, run,
          l.parent, g.passageCount.toInt, l.pieces.toInt, l.cut.map(semantic), g.retired, published = true)),
          LVerRow.row(StoredVersion(l.id, l.version, g.id.id, run, run)))
      case i: Record.Interval =>
        val lane = GenerationRows.Kind.values.find(_.sql.equalsIgnoreCase(i.segment.toString)).get
        Vector(LSegRow.row(Segment(i.lineage, lane, i.since.get, (i.lo.major, i.lo.minor), (i.hi.major, i.hi.minor), i.origin,
          i.until.fold(Segment.Open)(_.toLong))))
      case _ => Vector.empty
    }
    private def rev(v: Record.Revision): StoredRevision = {
      val p = v.prefix.get
      val j = semantic(v.envelope)
      val stored = StoredRevision(v.id.session, v.id.revision, v.binding, epoch(v.origin), 0, v.messages, p.recordCount, p.messageBytes,
        p.fragmentCount, Nil, p.messageChain.hex, None, p.messageTime.map(_.toString), 0L, j)
      stored.copy(described = RevRow.described(stored.request))
    }
    private def insert(r: Record): Option[(UUID, GenerationRows.Kind, ProductInsert)] = {
      val detail = r match {
        case p: Record.Passage => Some((p.origin, GenerationRows.Kind.Passage,
          StagedRow(p.position.toLong, List(value(p.id.toString), value(semantic(p.payload).noSpaces)))))
        case p: Record.Piece =>
          val json = semantic(p.payload)
          val chunk = Wire.decode(Chunk.codecJson, json)
          Some((p.id.origin, GenerationRows.Kind.Piece, StagedRow(p.id.ordinal.toLong,
            List(value(json.noSpaces), value(Generations.words(chunk)), value(chronicle.ReadBudget.bytes(json).toString), value("0 0")))))
        case _ => None
      }
      detail.map { (id, lane, item) =>
        val g = gs(id); val s = ss(g.id.session)
        (id, lane, ProductInsert(Generations.table(lane), s.owner, s.session.toString, Vector(item)))
      }
    }
    private def batch(data: (UUID, GenerationRows.Kind, ProductInsert), name: String): Row = {
      val (origin, lane, items) = data; val ordinal = items.rows.head.ordinal
      BatchRow.row(StoredBatch(gs(origin).lineage.get.id, lane, origin, ordinal.toInt, name, "", (0, ordinal), (0, ordinal + 1L), 0, items.rows.size.toLong))
    }
    private def document(r: Record): Json = r match {
      case rev: Record.Revision => Json.arr(Json.fromString(token(r)), semantic(rev.envelope))
      case _ => Json.arr(Json.fromString(token(r)))
    }
    def stage(r: Record): NativeRow = NativeRow(document(r), Vector.empty)
    def restore(k: Logical, j: Json): Record = j.asArray.flatMap(_.headOption).flatMap(_.asString).flatMap(dictionary.get)
      .filter(r => r.kind == k && document(r) == j).getOrElse(bad(k))
    def cost(r: Record, source: FrozenRecord): IO[Cost] = IO {
      val staged = insert(r)
      val name = staged.map(batch(_, SizedStage))
      // The archive's charge prices control rows; since the archive import it also requires an archive
      // segment reference for every insert, which a generation batch does not have. The inserts are priced as
      // the real parts price theirs, from the control's own evidence of the staged frames.
      val control = ClickHouseTransferArchiveProducts.charge(key(r), plan(r) ++ name, Vector.empty,
        StorageLimits.of(config), Bounds.Production.bytes).seam(0, Set.empty, 0)
      val inserts = staged.map(_._3).toVector.zip(name).map { (insert, row) =>
        val (content, frames, characters) = ClickHouseTransferPromotion.evidence(insert)
        InsertCost(insert.table, insert.namespace, insert.source, insert.rows.size, characters, content.length,
          frames.map(_.length).max, utf8(s"${row.kind}:${row.key}").size)
      }
      control.copy(stageRows = inserts.iterator.map(_.rows.toLong).sum, characters = inserts.iterator.map(_.characters).sum, inserts = inserts)
    }
    def validate(s: StageView, r: Record, p: Option[Bytes]) = None
    def coverage(s: StageView, p: Option[Bytes]) = None
    def promote(v: ReadView, s: StageView, r: Record, p: Option[Bytes]): Promotion = {
      val staged = insert(r)
      Promotion(staged.map(_._3).toVector, (out, names) => {
        plan(r).foreach(out.put)
        staged.foreach(x => out.put(batch(x, names.head.id)))
      }, None, Vector.empty)
    }
    def page(v: ReadView, at: ExportWitness.Target, k: Logical, a: Option[Cursor], b: Bounds): Page = {
      val cut = a.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
      val todo = byKind.getOrElse(k, Vector.empty).filter(r => cut.forall(keyOrder.lt(_, key(r))))
      val rows = todo.take(b.records).map { r =>
        plan(r).filterNot(_.kind == PubTagRow.kind.name).foreach { p =>
          if (!v.get(p.kind, p.key).contains(p)) bad(k)
        }
        insert(r).foreach { i =>
          val want = batch(i, SizedStage)
          val found = v.get(want.kind, want.key).getOrElse(bad(k))
          if (batch(i, found.columns.s1) != found || v.staged(i._3.table, i._3.namespace, i._3.source, found.columns.s1,
            i._3.rows.head.ordinal, 2) != i._3.rows) bad(k)
        }
        r
      }
      Page(rows, Option.when(rows.size < todo.size)(Cursor(k, at.snapshot, CursorPosition.Keyset(key(rows.last)))))
    }
    def productBlock(v: ReadView, at: ExportWitness.Target, o: BlockObligation, n: Long): Bytes = bad(o.parent.kind)
    def checkProducts(v: ReadView, at: ExportWitness.Target, p: Option[Bytes], b: Bounds) = None
  }
}

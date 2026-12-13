package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.storage.transfer.{ExportView, Refusal}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import scala.collection.mutable

private[mongodb] object MongoTransferPublicationImportPieces {
  import MongoTransferKindSeam.{Cost, StageView}
  import MongoTransferPublicationImportValues.*
  import MongoTransferPublicationImportFrozen.{Intervals, walk}
  import MongoTransferPublicationPieces.OriginCensus

  private final case class Revision(origin: ArchiveOrigin, messages: Int)
  private final case class Links(before: Option[Key], count: Long, firstOrdinal: Int)
  private final case class LinkJoin(rows: Map[UUID, Record.PieceLink], passageBytes: Map[Int, Long])
  private final case class PiecesBefore(count: Long, beforeFirstLink: Long, firstPiece: PieceId)
  private final case class Pin(gen: StoredGeneration, owner: String, width: Int, bindingBytes: Long, registryBytes: Long)
  private final case class Profile(space: String, nativeBytes: Long)
  private final case class Space(width: Int, nativeBytes: Long)
  private final case class ReadCost(first: PieceId, priorBinding: Long)
  private def descriptorBson(value: Value)(build: io.circe.Json => org.bson.BsonDocument): Long = value match {
    case Value.SemanticJson(json) => ContentRows.size(build(json))
    case Value.Blocked(ValueForm.SemanticJson, ref) => ContentRows.size(build(io.circe.Json.Null)) - 4L + ref.length
    case _ => throw chronicle.storage.transfer.TransferFailure(Refusal.InvalidBytes)
  }

  /** A page join starts at a real predecessor of the typed prefix. Test the prefix on every fetched row;
    * a page that crosses into a different origin does not consume any rows of that origin. */
  private def seek[A](view: ExportView, kind: Kind, prefix: Vector[Part], before: Option[Key], bounds: Bounds)
    (select: Record => Option[A]): IO[Option[A]] = {
    def loop(at: Option[Cursor]): IO[Option[A]] = view.page(kind, at).flatMap { page =>
      IO {
        page.check(kind, at, view.witness.snapshot, bounds)
        val group = page.records.takeWhile(r => key(r).parts.startsWith(prefix))
        val selected = group.iterator.map(select).collectFirst { case Some(a) => a }
        selected -> (group.size == page.records.size)
      }.flatMap { (selected, more) =>
        if (selected.isDefined || !more || page.next.isEmpty) IO.pure(selected) else IO.defer(loop(page.next))
      }
    }
    loop(before.map(k => Cursor(kind, view.witness.snapshot, CursorPosition.Keyset(k))))
  }

  final class Frozen private[MongoTransferPublicationImportPieces] (pins: Map[UUID, Pin], links: Map[UUID, Links],
    revisions: Map[RevisionId, Revision], messages: Map[ArchiveOrigin, Option[Key]],
    sources: Map[UUID, Long], transitions: Map[UUID, ReadCost], passages: Map[UUID, Option[Key]], stageBytes: Record => Long) {
    def flatCount(r: Record.Generation): Option[Int] = Option.when(r.lineage.isEmpty && !r.retired) {
      pins.get(r.id.id).fold(0)(_.gen.pieces)
    }
    // The parent walk asks pieces in (origin, ordinal, id) order, their links in (origin, id) order.
    // Retain at most the single origin whose locator census the actual reader has admitted.
    private var current = Option.empty[(UUID, LinkJoin)]
    private def joined(view: ExportView, piece: Record.Piece, bounds: Bounds): IO[Option[Record.PieceLink]] = {
      val origin = piece.id.origin
      def admit(lookup: LinkJoin): Option[Record.PieceLink] = lookup.rows.get(piece.id.id).map { link =>
        val passage = lookup.passageBytes.getOrElse(link.passageOrdinal, fail(link, Refusal.MissingLink))
        // Both common closure probes and the focus are charged to the same staged-read budget.
        need(stageBytes(link) + stageBytes(piece) + passage <= bounds.bytes, link, Refusal.Limit)
        link
      }
      links.get(origin) match {
        case None => IO.pure(None)
        case Some(group) => synchronized(current.filter(_._1 == origin)).map(_._2) match {
          case Some(lookup) => IO(admit(lookup))
          case None => IO.defer {
            val lookup = mutable.HashMap.empty[UUID, Record.PieceLink]
            seek(view, Kind.PieceLink, Vector(Part.Id(origin)), group.before, bounds) {
              case link: Record.PieceLink =>
                need(lookup.size.toLong < group.count && lookup.put(link.id, link).isEmpty, link, Refusal.Duplicate)
                None
              case other => fail(other, Refusal.InvalidRecord)
            }.flatMap { _ =>
              need(lookup.size.toLong == group.count, piece, Refusal.InvalidDensity)
              val wanted = mutable.HashSet.from(lookup.valuesIterator.map(_.passageOrdinal))
              val sizes = mutable.HashMap.empty[Int, Long]
              val predecessor = passages.getOrElse(origin, fail(piece, Refusal.MissingLink))
              seek(view, Kind.Passage, Vector(Part.Id(origin)), predecessor, bounds) {
                case pass: Record.Passage =>
                  if (wanted.remove(pass.position)) sizes(pass.position) = stageBytes(pass)
                  Option.when(wanted.isEmpty)(())
                case other => fail(other, Refusal.InvalidRecord)
              }.map { _ =>
                val result = LinkJoin(lookup.toMap, sizes.toMap)
                synchronized { current = Some(origin -> result) }
                admit(result)
              }
            }
          }
        }
      }
    }
    def cost(row: Record.Piece, input: MongoTransferKindSeam.FrozenRecord, bounds: Bounds): IO[Cost] = IO.defer {
      val pin = pins.getOrElse(row.id.origin, fail(row, Refusal.MissingLink))
      val revision = revisions.getOrElse(RevisionId(pin.gen.source, pin.gen.revision), fail(row, Refusal.MissingLink))
      val before = messages.getOrElse(revision.origin, fail(row, Refusal.MissingLink))
      for {
        resolved <- frozen(row, input, bounds)
        body = json(row, resolved(ValueField.Payload))
        value <- IO(chunk(row, body))
        link <- joined(input.source, row, bounds)
        pos <- seek(input.source, Kind.Message, Vector(Part.Archive(revision.origin)), before, bounds) {
          case m: Record.Message if m.position < revision.messages && m.id == value.spans.head.messageId => Some(m.position)
          case _ => None
        }.map(_.getOrElse(fail(row, Refusal.MissingLink)))
      } yield {
        val plan = PieceWrite.checked(pin.owner, pin.gen, pin.width, row, body, link, pos)
        val source = sources.getOrElse(pin.gen.source, fail(row, Refusal.MissingLink))
        val crossing = transitions.get(row.id.origin).filter(_.first == row.id).fold(0L)(_.priorBinding)
        MongoTransferPublicationPieces.admitPieceRead(row, bounds, plan.bsonBytes + pin.bindingBytes + pin.registryBytes + source + crossing)
        Cost(plan.documents, plan.indexEntries, plan.bsonBytes, plan.largestDocument)
      }
    }
  }

  def census(source: ExportView, bounds: Bounds, core: Intervals, stageBytes: Record => Long): IO[Frozen] = IO.defer {
    val links = mutable.HashMap.empty[UUID, Links]
    val sizes = mutable.LinkedHashMap.empty[UUID, PiecesBefore]
    val flat = core.pointers.valuesIterator.collect { case PublishedGeneration.Flat(id, _) => id }.toSet
    val pieceStagePeak = mutable.HashMap.empty[UUID, Long]
    val revisions = mutable.HashMap.empty[RevisionId, Revision]
    val wantedRev = mutable.HashSet.empty[RevisionId]
    val owners = mutable.HashMap.empty[UUID, Record.Source]
    val profiles = mutable.HashMap.empty[String, Profile]
    val widths = mutable.HashMap.empty[String, Space]
    val sources = mutable.HashMap.empty[UUID, Long]
    val pins = mutable.HashMap.empty[UUID, Pin]
    val messages = mutable.HashMap.empty[ArchiveOrigin, Option[Key]]
    val passages = mutable.HashMap.empty[UUID, Option[Key]]
    var priorPassage = Option.empty[Key]
    var priorLink = Option.empty[Key]
    var priorMessage = Option.empty[Key]
    var charged = 0L
    def allocate(r: Record, bytes: Long): Unit = {
      charged += bytes
      need(charged <= MongoTransferPublicationCoreOrder.DirectoryBytes, r, Refusal.Limit)
    }
    walk(source, Kind.PieceLink, bounds) {
      case r: Record.PieceLink =>
        need(r.position >= 0 && r.passageOrdinal >= 0, r, Refusal.InvalidRecord)
        val previous = links.getOrElse(r.origin, {
          allocate(r, 48L + priorLink.iterator.map(encodeKey(_).size).sum)
          Links(priorLink, 0L, r.position)
        })
        links(r.origin) = previous.copy(count = previous.count + 1L, firstOrdinal = previous.firstOrdinal.min(r.position))
        priorLink = Some(key(r))
      case other => fail(other, Refusal.InvalidRecord)
    } *> walk(source, Kind.Piece, bounds) {
      case r: Record.Piece =>
        val origin = r.id.origin
        val prev = sizes.getOrElse(origin, { allocate(r, 64L); PiecesBefore(0L, 0L, r.id) })
        if (flat(origin)) {
          need(prev.count == r.id.ordinal && prev.count < Int.MaxValue, r, Refusal.InvalidDensity)
          pieceStagePeak(origin) = pieceStagePeak.getOrElse(origin, 0L).max(stageBytes(r))
        }
        val before = links.get(origin).forall(r.id.ordinal < _.firstOrdinal)
        sizes(origin) = prev.copy(count = prev.count + 1L, beforeFirstLink = prev.beforeFirstLink + (if (before) 1L else 0L))
      case other => fail(other, Refusal.InvalidRecord)
    } *> IO.defer {
      if (sizes.isEmpty && links.isEmpty) IO.pure(new Frozen(Map.empty, Map.empty, Map.empty, Map.empty, Map.empty, Map.empty, Map.empty, stageBytes))
      else {
        def generationBindings: IO[Unit] = walk(source, Kind.Generation, bounds) {
          case r: Record.Generation if sizes.contains(r.id.id) =>
            need(!r.retired, r, Refusal.InvalidRecord)
            val history = r.lineage.toVector.flatMap(l => core.byParent.getOrElse(l.id, Vector.empty))
            val metadata = r.copy(lineage = r.lineage.map(_.copy(cut = None)))
            val count = Option.when(flat(r.id.id)) {
              need(stageBytes(r) + pieceStagePeak(r.id.id) <= bounds.bytes, r, Refusal.Limit)
              sizes(r.id.id).count.toInt
            }
            val document = MongoTransferPublicationImportCore.generation(metadata, None,
              MongoTransferPublicationImportCore.membership(metadata, history), count)
            val stored = GenerationDocs.generation(document)
            val owner = owners.getOrElse(r.id.session, fail(r, Refusal.MissingLink))
            val profile = profiles.getOrElse(r.profile, fail(r, Refusal.MissingLink))
            val space = widths.getOrElse(profile.space, fail(r, Refusal.MissingLink))
            allocate(r, ContentRows.size(document))
            pins(stored.id) = Pin(stored, owner.owner, space.width, MongoTransferPublicationPieces.linkBindingBson(document), profile.nativeBytes + space.nativeBytes)
            wantedRev += RevisionId(r.id.session, r.revision)
          case _ => ()
        }
        walk(source, Kind.Source, bounds) {
          case r: Record.Source if !r.tombstone => allocate(r, 48L + utf8(r.owner).size + utf8(r.sourceKey).size); owners(r.session) = r
          case _ => ()
        } *> walk(source, Kind.Profile, bounds) {
          case r: Record.Profile =>
            val size = checked(r)(descriptorBson(r.descriptor)(j => Registry.profileDocument(StoredProfile(r.id, r.space, r.policy, j))))
            allocate(r, 32L + utf8(r.id).size + utf8(r.space).size)
            profiles(r.id) = Profile(r.space, size)
          case _ => ()
        } *> walk(source, Kind.Space, bounds) {
          case r: Record.Space =>
            val size = checked(r)(descriptorBson(r.descriptor)(Registry.spaceDocument(r.id, _)))
            allocate(r, 32L + utf8(r.id).size)
            widths(r.id) = Space(r.width, size)
          case _ => ()
        } *> generationBindings *> walk(source, Kind.Revision, bounds) {
          case r: Record.Revision if wantedRev(r.id) => allocate(r, 64L); revisions(r.id) = Revision(r.origin, r.messages)
          case _ => ()
        } *> IO.defer {
          val relevant = pins.valuesIterator.map(_.gen.source).toSet
          MongoTransferPublicationImportFrozen.walkIO(source, Kind.Revision, bounds) {
            case r: Record.Revision if relevant(r.id.session) && owners(r.id.session).revision == r.id.revision =>
              core.materialize(source, r, bounds).map { data => checked(r) {
                val request = Revisions.request(data(ValueField.Envelope))
                val row = owners(r.id.session)
                val pointer = core.pointers.get(row.session)
                sources(row.session) = ContentRows.size(Sources.document(StoredSource(row.session, row.owner, row.sourceKey, row.revision,
                  row.tombstone, request.source.producerSessionId, request.source.subagentId, pointer)))
              } }
            case _ => IO.unit
          }
        } *> IO.defer {
          val wanted = revisions.valuesIterator.map(_.origin).toSet
          walk(source, Kind.Message, bounds) {
            case r: Record.Message =>
              if (wanted(r.origin) && !messages.contains(r.origin)) {
                allocate(r, 48L + priorMessage.iterator.map(encodeKey(_).size).sum)
                messages(r.origin) = priorMessage
              }
              priorMessage = Some(key(r))
            case other => fail(other, Refusal.InvalidRecord)
          }
        } *> IO.defer {
          if (links.isEmpty) IO.unit else walk(source, Kind.Passage, bounds) {
            case pass: Record.Passage =>
              if (links.contains(pass.origin) && !passages.contains(pass.origin)) {
                allocate(pass, 48L + priorPassage.iterator.map(encodeKey(_).size).sum)
                passages(pass.origin) = priorPassage
              }
              priorPassage = Some(key(pass))
            case other => fail(other, Refusal.InvalidRecord)
          }
        } *> IO {
          links.keysIterator.filterNot(sizes.contains).foreach { id =>
            MongoTransferPublicationCore.refuse(Refusal.MissingLink, Kind.PieceLink, Some(Key(Kind.PieceLink, Vector(Part.Id(id)))))
          }
          MongoTransferPublicationPieces.admitOrder(sizes.iterator.map { (id, count) =>
            val pin = pins.getOrElse(id, MongoTransferPublicationCore.refuse(Refusal.MissingLink, Kind.Piece, Some(Key(Kind.Piece, Vector(Part.Id(id))))))
            OriginCensus(id, count.count, links.get(id).fold(0L)(_.count), count.beforeFirstLink, pin.bindingBytes)
          }, bounds)
          var prior = 0L
          val readCost = sizes.iterator.map { (id, count) =>
            val pin = pins(id)
            val row = id -> ReadCost(count.firstPiece, prior)
            prior = pin.bindingBytes + pin.registryBytes + sources.getOrElse(pin.gen.source,
              MongoTransferPublicationCore.refuse(Refusal.MissingLink, Kind.Piece, Some(Key(Kind.Piece, Vector(Part.Id(id))))))
            row
          }.toMap
          new Frozen(pins.toMap, links.toMap, revisions.toMap, messages.toMap, sources.toMap, readCost, passages.toMap, stageBytes)
        }
      }
    }
  }

  private def chunk(r: Record.Piece, json: io.circe.Json): chronicle.api.Chunk = {
    val result = chronicle.api.Chunk.codecJson.decode(chronicle.Wire.ctx, json).toOption.getOrElse(fail(r, Refusal.InvalidRecord))
    need(result.spans.size == 1, r, Refusal.InvalidRecord)
    result
  }
  def link(view: StageView, r: Record.Piece): Option[Record.PieceLink] = view.get(Link.Exact(Key(Kind.PieceLink, Vector(Part.Id(r.id.origin), Part.Id(r.id.id))))).collect {
    case l: Record.PieceLink => l
  }
}

package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.lang.ref.WeakReference
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import scala.collection.mutable

private[mongodb] final class MongoTransferWorkImportCohorts(bounds: Bounds, stageSize: Record => Long) {
  import MongoTransferKindSeam.{Cost, StageView}
  import MongoTransferWorkImportCohorts.*
  import MongoTransferWorkCohortsCodec.{Admission, RequestBytes, check, refuse}
  import MongoTransferWorkCohortsRows.{Insertion, Request}

  // Keep only portable identities, frame digests and charges after admission, never receipts.
  private var frozen = Option.empty[(WeakReference[ExportView], Map[Key, Charge])]

  private def census(source: ExportView): IO[Map[Key, Charge]] = IO.defer {
    val admission = new Admission
    val result = mutable.Map.empty[Key, Charge]
    def page(kind: Kind, after: Option[Cursor]): IO[Page] = source.page(kind, after).map { p =>
      p.check(kind, after, source.witness.snapshot, bounds)
      p
    }
    def walk(kind: Kind)(add: Record => IO[Unit]): IO[Unit] = {
      def loop(after: Option[Cursor]): IO[Unit] = page(kind, after).flatMap { p =>
        p.records.traverse_(add) *> p.next.traverse_(c => IO.defer(loop(Some(c))))
      }
      loop(None)
    }
    def remember(row: Record, plan: Insertion, peerBytes: Long): Unit = {
      val stage = stageSize(row)
      val combined = plan.bsonBytes + peerBytes
      check(stage + combined <= bounds.bytes, Refusal.Limit, key(row))
      result.update(key(row), Charge(Digest.hash(encode(row)), stage,
        Cost(plan.documents, plan.indexEntries, combined, plan.largestDocument, continuationBytes = 1)))
    }

    // Both keys sort by (owner, request) first. Revisit the parent stream in lockstep with members
    // rather than keeping receipts in memory or manufacturing a predecessor for a text key.
    var parents = Vector.empty[Record]
    var cursor = Option.empty[Cursor]
    var eof = false
    var current = Option.empty[(Key, Request)]
    def parent(k: Key, child: Key): IO[Request] = IO.defer {
      parents = parents.dropWhile(r => keyOrder.lt(key(r), k))
      current match {
        case Some((`k`, request)) => IO.pure(request)
        case _ => parents.headOption match {
          case Some(r: Record.CohortRequest) if key(r) == k => IO {
            check(result.get(k).exists(_.frame == Digest.hash(encode(r))), Refusal.SourceChanged, child)
            val checked = request(r)
            current = Some(k -> checked)
            parents = parents.tail
            checked
          }
          case Some(_) => IO(refuse(Refusal.MissingLink, child))
          case None if eof => IO(refuse(Refusal.MissingLink, child))
          case None => page(Kind.CohortRequest, cursor).flatMap { p =>
            parents = p.records
            cursor = p.next
            eof = cursor.isEmpty
            parent(k, child)
          }
        }
      }
    }
    walk(Kind.CohortRequest) {
      case r: Record.CohortRequest => IO {
        val checked = request(r)
        admission.add(checked)
        remember(r, Rebuilds.insertingRequest(checked), 0L)
      }
      case r => IO(refuse(Refusal.InvalidRecord, key(r)))
    } *> walk(Kind.CohortMember) {
      case r: Record.CohortMember =>
        val k = parentKey(r)
        parent(k, key(r)).map { checked =>
          val member = MongoTransferWorkCohorts.prepareMember(r, checked)
          admission.add(member, checked)
          val peer = result(k)
          remember(r, Rebuilds.insertingMember(member), peer.stage.max(peer.cost.largestDocument))
        }
      case r => IO(refuse(Refusal.InvalidRecord, key(r)))
    } *> source.requireUnchanged *> IO(result.toMap)
  }

  def cost(row: Record, source: ExportView): IO[Cost] = IO.defer {
    val existing = synchronized(frozen.collect { case (ref, charges) if ref.get eq source => charges })
    existing.fold(census(source).flatTap { admitted => IO(synchronized {
      frozen = Some(new WeakReference(source) -> admitted)
    }) })(IO.pure).map { admitted =>
      val k = key(row)
      val charge = admitted.getOrElse(k, refuse(Refusal.SourceChanged, k))
      check(charge.frame == Digest.hash(encode(row)), Refusal.SourceChanged, k)
      charge.cost
    }
  }

  def validate(view: StageView, row: Record): Unit = row match {
    case r: Record.CohortRequest => request(r); ()
    case r: Record.CohortMember =>
      val peer = view.get(Link.Exact(parentKey(r))).collect { case req: Record.CohortRequest => req }
        .getOrElse(refuse(Refusal.MissingLink, key(r)))
      MongoTransferWorkCohorts.prepareMember(r, request(peer))
      ()
    case _ => refuse(Refusal.InvalidRecord, key(row))
  }

  def promote(unit: WriteUnit, row: Record): Unit = row match {
    case r: Record.CohortRequest => Rebuilds.insertingRequest(request(r)).write(unit)
    case r: Record.CohortMember =>
      val k = key(r)
      val id = Rebuilds.requestKey(r.owner, r.request)
      val budget = new MongoTransferWorkAcceptedNative.Budget(bounds.bytes)
      val document = MongoTransferWorkAcceptedNative.point(unit, Rebuilds.requests, id, k, budget, RequestBytes)
        .getOrElse(refuse(Refusal.MissingLink, k))
      Rebuilds.insertingMember(MongoTransferWorkCohorts.prepareMember(r, Rebuilds.readRequest(document))).write(unit)
    case _ => refuse(Refusal.InvalidRecord, key(row))
  }

  private var prepared = Option.empty[(ExportWitness.Target, MongoTransferWorkCohorts)]
  def reader(unit: ReadUnit, at: ExportWitness.Target): MongoTransferWorkCohorts = synchronized {
    prepared.collect { case (`at`, reader) => reader }.getOrElse {
      val next = new MongoTransferWorkCohorts(MongoTransferWorkCohorts.prepareOrder(unit, at))
      prepared = Some(at -> next)
      next
    }
  }
}

private[mongodb] object MongoTransferWorkImportCohorts {
  import MongoTransferKindSeam.Cost
  import MongoTransferWorkCohortsCodec.{refuse, requestKey}
  import MongoTransferWorkCohortsRows.Request

  val Kinds: Set[Kind] = Set(Kind.CohortRequest, Kind.CohortMember)
  private final case class Charge(frame: Digest, stage: Long, cost: Cost)
  private def parentKey(row: Record.CohortMember): Key = requestKey(row.owner, row.request)
  private def request(row: Record.CohortRequest): Request = row.result match {
    case Value.SemanticJson(json) => MongoTransferWorkCohorts.prepareRequest(row, json)
    case Value.Blocked(ValueForm.SemanticJson, _) => refuse(Refusal.Limit, key(row))
    case _ => refuse(Refusal.InvalidRecord, key(row))
  }
}

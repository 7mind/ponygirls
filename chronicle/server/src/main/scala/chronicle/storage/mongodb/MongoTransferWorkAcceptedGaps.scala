package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.storage.transfer.{ExportView, Refusal}
import chronicle.storage.transfer.Manifest.*

/** Pre-reservation pass over both ordered source kinds. The combined product stores their union under one
  * native key. The importer calls this once, before admitting the first window (either kind), even when
  * its sibling kind is empty. The pass retains at most one bounded page of keys per kind, no values. */
private[mongodb] object MongoTransferWorkAcceptedGaps {
  import MongoTransferWorkAcceptedCodec.demand
  import MongoTransferWorkAcceptedNative.Inspected

  private final case class Feed(kind: Kind, keys: List[Key] = Nil, next: Option[Cursor] = None, eof: Boolean = false) {
    def fill(source: ExportView, snapshot: Digest, bounds: Bounds): IO[Feed] =
      if (keys.nonEmpty || eof) IO.pure(this)
      else source.page(kind, next).map { page =>
        page.check(kind, next, snapshot, bounds)
        copy(keys = page.records.iterator.map(key).toList, next = page.next, eof = page.next.isEmpty)
      }
  }

  /** A nonemitting EOF may inspect the entire candidate budget. If a parent follows a gap, there
    * must also be room to visit that parent. A page may start immediately after any emitted key. */
  def check(source: ExportView, bounds: Bounds): IO[Unit] = IO.defer {
    val snapshot = source.witness.snapshot
    def loop(partials: Feed, markers: Feed, noPartial: Int, noMarker: Int): IO[Unit] = IO.defer {
      partials.fill(source, snapshot, bounds).flatMap { p =>
        markers.fill(source, snapshot, bounds).flatMap { m =>
          val a = p.keys.headOption
          val b = m.keys.headOption
          (a, b) match {
            case (None, None) => source.requireUnchanged
            case _ =>
              val comparison = (a, b) match {
                case (Some(pk), Some(mk)) => keyOrder.compare(pk, mk.copy(kind = Kind.Partial))
                case (Some(_), None) => -1
                case _ => 1
              }
              val part = comparison <= 0
              val mark = comparison >= 0
              val focus = if (part) p.keys.head else m.keys.head
              demand(noPartial < Inspected, Refusal.Limit, focus.copy(kind = Kind.Partial))
              demand(noMarker < Inspected, Refusal.Limit, focus.copy(kind = Kind.ActiveChain))
              loop(if (part) p.copy(keys = p.keys.tail) else p, if (mark) m.copy(keys = m.keys.tail) else m,
                if (part) 0 else noPartial + 1, if (mark) 0 else noMarker + 1)
          }
        }
      }
    }
    loop(Feed(Kind.Partial), Feed(Kind.ActiveChain), 0, 0)
  }
}

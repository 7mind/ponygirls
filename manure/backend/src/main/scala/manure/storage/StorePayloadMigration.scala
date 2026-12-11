package manure.storage

import cats.effect.IO
import cats.syntax.all.*

private[manure] final class StorePayloadMigration(from: StoreRetirement,to: PayloadStoreImport,target: String,
  checkpoint: TransferStep => IO[Unit]):
  import TransferStep.*
  def run: IO[Unit] = for
    state <- to.state
    _ <- IO.raiseWhen(state == ImportState.Occupied)(TransferFailure.Occupied)
    source <- from.freeze { (origin,retired,view,_) =>
      def matches(s: ImportSource): Boolean = s.origin == origin && s.target == target
      state match
        case ImportState.Present(marker) if retired.contains(marker.source) && matches(marker.source) => IO.pure(marker.source)
        case _ if retired.nonEmpty => IO.raiseError(TransferFailure.Occupied)
        case ImportState.Present(marker) if marker.complete || !matches(marker.source) => IO.raiseError(TransferFailure.Occupied)
        case _ =>
          val read = PayloadTransfer.source(view)
          for
            admission <- PayloadTransfer.artifacts(view,None,(Map.empty[PayloadLimit,Long],true)) { case ((counts,compatible),a) =>
              for
                found <- read.admission(a,to.payloadLimits,to.payloadReceiptCapacity)
                extra <- to.artifactPayloadLimits(a,read,found.valueCount)
                next = (found.limits ++ extra).foldLeft(counts)((totals,limit) => totals.updated(limit,totals.getOrElse(limit,0L)+1L))
              yield (next,compatible && found.compatibleGrid)
            }
            (violations,compatible) = admission
            global <- read.storeAdmission(to.payloadLimits)
            _ <- IO.raiseWhen(violations.nonEmpty || global.nonEmpty)(PayloadLimit.refusal(violations.toVector ++ global))
            _ <- IO.raiseUnless(compatible)(TransferFailure.PayloadChunks)
            metadata <- to.admissionDigest(view)
            digest <- PayloadTransfer.digest(view,metadata,TransferFailure.PayloadState)
            _ <- read.validateReceipts
            candidate <- state match
              case ImportState.Empty => IO(ImportSource(origin,digest,TransferRoot.token(),target))
              case ImportState.Present(marker) if marker.source.digest == digest => IO.pure(marker.source)
              case _ => IO.raiseError(TransferFailure.Occupied)
            _ <- checkpoint(Validated)
            _ <- IO.whenA(state == ImportState.Empty)(to.begin(candidate) *> checkpoint(Began))
            _ <- to.confirmReservation(candidate)
          yield candidate
    }
    _ <- state match
      case ImportState.Present(marker) if marker.complete => IO.unit
      case _ => checkpoint(Retired) *> to.state.flatMap {
        case ImportState.Present(marker) if marker.source == source && !marker.complete => continue(source,marker)
        case _ => IO.raiseError(TransferFailure.Changed)
      }
  yield ()

  private def continue(source: ImportSource,start: ImportMarker): IO[Unit] = for
    _ <- to.preparePayloads(start)
    end <- from.exporting { view =>
      def loop(mark: ImportMarker): IO[ImportMarker] =
        if mark.progress.finished then IO.pure(mark)
        else view.page(TransferKind.fromOrdinal(mark.progress.kind),mark.progress.after).flatMap { page =>
          to.take(mark,page) *> checkpoint(Piece) *> loop(mark.copy(progress=mark.progress.next(page)))
        }
      PayloadTransfer.copy(PayloadTransfer.source(view),to,start,checkpoint) *> checkpoint(PayloadsCopied) *> loop(start)
    }
    _ <- to.verifying(end) { view => for
      fence <- IO.fromOption(view.fence)(TransferFailure.Invalid)
      content <- TransferDigest.read(view,_ => ())
      digest <- PayloadTransfer.digest(view,content,TransferFailure.Differs)
      _ <- IO.raiseUnless(digest == source.digest)(TransferFailure.Differs)
      _ <- checkpoint(Verified)
      _ <- to.complete(end,fence)
      _ <- checkpoint(Completed)
    yield () }
  yield ()

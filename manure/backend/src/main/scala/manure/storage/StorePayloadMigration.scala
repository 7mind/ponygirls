package manure.storage

import cats.effect.IO
import izumi.functional.bio.{Error2,F}

private[manure] final class StorePayloadMigration(private[storage] val from: StoreRetirement,private[storage] val to: PayloadStoreImport,
  private[storage] val target: String,private[storage] val checkpoint: TransferStep => IO[Unit]):
  def run: IO[Unit] = MigrationIO.stored(this)

private[storage] final class StoredMigration[F[+_, +_]: Error2](session: StoredSession[F],payloads: PayloadTraversal[F])
  extends MigrationFlow[F](session):
  import TransferStep.*
  import session.{checkpoint,target}

  protected def reserve(state: ImportState): F[MigrationError,ImportSource] =
    session.freeze { (origin,retired,view) =>
      def matches(s: ImportSource): Boolean = s.origin == origin && s.target == target
      state match
        case ImportState.Present(marker) if retired.contains(marker.source) && matches(marker.source) => F.pure(marker.source)
        case _ if retired.nonEmpty => F.fail(TransferFailure.Occupied)
        case ImportState.Present(marker) if marker.complete || !matches(marker.source) => F.fail(TransferFailure.Occupied)
        case _ => for {
          read <- F.fromOption(TransferFailure.Invalid)(view)
          digest <- payloads.admit(read)
          candidate <- state match
            case ImportState.Empty => session.token.map(ImportSource(origin,digest,_,target))
            case ImportState.Present(marker) if marker.source.digest == digest => F.pure(marker.source)
            case _ => F.fail(TransferFailure.Occupied)
          _ <- checkpoint(Validated)
          _ <- F.when(state == ImportState.Empty)(session.begin(candidate) *> checkpoint(Began))
          _ <- session.confirmReservation(candidate)
        } yield candidate
    }

  protected def copy(start: ImportMarker): F[MigrationError,ImportMarker] =
    session.preparePayloads(start) *> session.exporting { view =>
      F.fromOption(TransferFailure.Invalid)(view).flatMap { read =>
        payloads.copy(read,start) *> checkpoint(PayloadsCopied) *> copyPages(read,start)
      }
    }
  protected def digest(view: Readback[F],content: TransferDigest.Content): F[MigrationError,String] =
    F.fromOption(TransferFailure.Invalid)(view.payloads).flatMap(payloads.digest(_,content,TransferFailure.Differs))
  protected def handover(source: ImportSource): F[Nothing,Unit] = F.unit

package manure.storage

import izumi.functional.bio.{Error2,F}

/** A successful freeze installs retirement. Only the matching durable reservation can then be resumed,
  * and completion (including the ownership transition) must stay inside the verifying snapshot. */
private[storage] abstract class MigrationFlow[F[+_, +_]: Error2](session: MigrationSession[F]) extends Migration[F]:
  import TransferStep.*
  import session.checkpoint

  protected def reserve(state: ImportState): F[MigrationError,ImportSource]
  protected def copy(start: ImportMarker): F[MigrationError,ImportMarker]
  protected def digest(view: Readback[F],content: TransferDigest.Content): F[MigrationError,String]
  protected def handover(source: ImportSource): F[MigrationError,Unit]

  final def run: F[MigrationError,Unit] = for
    state <- session.state
    _ <- F.ifThenFail(state == ImportState.Occupied)(TransferFailure.Occupied)
    source <- reserve(state)
    _ <- state match
      case ImportState.Present(marker) if marker.complete => F.unit
      case _ => checkpoint(Retired) *> session.state.flatMap {
        case ImportState.Present(marker) if marker.source == source && !marker.complete => continue(source,marker)
        case _ => F.fail(TransferFailure.Changed)
      }
  yield ()

  protected final def copyPages(view: MigrationPages[F],mark: ImportMarker): F[MigrationError,ImportMarker] =
    if mark.progress.finished then F.pure(mark)
    else view.page(TransferKind.fromOrdinal(mark.progress.kind),mark.progress.after).flatMap { page =>
      session.take(mark,page) *> checkpoint(Piece) *> copyPages(view,mark.copy(progress=mark.progress.next(page)))
    }

  private def continue(source: ImportSource,start: ImportMarker): F[MigrationError,Unit] = for
    end <- copy(start)
    _ <- session.verifying(end) { view => for
      fence <- F.fromOption(TransferFailure.Invalid)(view.fence)
      content <- view.metadata
      id <- digest(view,content)
      _ <- F.ifThenFail(id != source.digest)(TransferFailure.Differs)
      _ <- checkpoint(Verified)
      _ <- handover(source)
      _ <- session.complete(end,fence)
      _ <- checkpoint(Completed)
    yield () }
  yield ()

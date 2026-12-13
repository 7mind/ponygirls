package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{Database, PostgresTransferFence, PostgresTransferPreparation}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport.{Authority, Single, Slice, Wide}
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[mongodb] object MongoTransferSearchAdmissionPair {
  private val Kinds = Authority ++ Kind.values.filter(k =>
    k.family == Family.Registry || k == Kind.AdmissionAccount || k == Kind.AdmissionMember)

  private def directory: Resource[IO, Path] = Resource.make(IO.blocking(Files.createTempDirectory("chronicle-admission-pair"))) { p =>
    IO.blocking(Using.resource(Files.walk(p))(_.iterator().asScala.toVector.reverse.foreach(Files.delete)))
  }

  def capture(db: Database, bindings: PostgresTransferFence.Bindings, target: TargetId, defaultEnabled: Boolean): Resource[IO, Slice] = {
    val fence = new PostgresTransferFence(db, bindings)
    for {
      path <- directory
      frozen <- Resource.eval(fence.freeze(FreezeRequest(FreezeId(UUID.randomUUID()), target, bindings.placement)))
      read <- PostgresTransferPreparation.open(fence, frozen, path, db.profiles, defaultEnabled, None)
      slice <- Resource.eval(for {
        _ <- read.prepareForSeal(Wide, Single)
        small <- Kinds.traverse(k => collect(read, k).map(k -> _)).map(_.toMap)
        source = Fixtures.frozenSlice(frozen, small, read.page, read.requireUnchanged)
        first <- source.exporting(Single)(ExportView.scan(_, Single))
        wide <- source.exporting(Wide)(ExportView.scan(_, Wide))
        _ <- IO(first.requireSame(wide))
        _ <- source.exporting(Wide) { view => Kinds.traverse_ { k =>
          MongoTransferRegistryImportFixtures.pages(view, k).map { rows =>
            val frames = MongoTransferRegistryImportFixtures.frames
            if (frames(rows) != frames(small(k))) throw TransferFailure(Refusal.ManifestMismatch, Some(k))
          }
        } }
      } yield Slice(source, wide, Reservation(frozen, wide.root), small))
    } yield slice
  }

  private def collect(read: PostgresTransferPreparation, kind: Kind): IO[Vector[Record]] = {
    def loop(at: Option[Cursor], acc: Vector[Record], left: Int): IO[Vector[Record]] = IO.defer {
      if (left <= 0) throw TransferFailure(Refusal.Limit, Some(kind))
      read.page(kind, at, Single).flatMap { page =>
        page.check(kind, at, ExportWitness.Source(read.frozen).snapshot, Single)
        val all = acc ++ page.records
        page.next.fold(IO.pure(all))(next => loop(Some(next), all, left - 1))
      }
    }
    loop(None, Vector.empty, 128)
  }
}

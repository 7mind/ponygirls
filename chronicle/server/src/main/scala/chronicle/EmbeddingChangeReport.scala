package chronicle

import distage.{ModuleDef,TagKK}
import izumi.functional.bio.{F,Monad2}
import java.util.UUID
import ponygirls.retrieval.Adoption
import scala.concurrent.duration.FiniteDuration
import EmbeddingChangeCount.{Destination,Lines,Listed,Outcome}

private[chronicle] trait EmbeddingChangeReport[F[+_,+_]] {
  def run(profile: String,decision: Adoption,candidates: Int): F[EmbeddingChangeReport.Failure,Boolean]
}

private[chronicle] object EmbeddingChangeReport {
  type Failure = DomainError | StorageFailure

  trait Decisions[F[+_,+_]] {
    def listed: F[Failure,Listed]
    def session(destination: Destination,id: UUID): F[Failure,Outcome]
  }
  trait Observations[F[+_,+_]] {
    def monotonic: F[Nothing,FiniteDuration]
    def header(lines: => List[String]): F[Nothing,Unit]
    def write(lines: => List[String]): F[Nothing,Unit]
  }

  final class Impl[F[+_,+_]: Monad2](decisions: Decisions[F],out: Observations[F]) extends EmbeddingChangeReport[F] {
    private def identity(decision: Adoption): String = decision match {
      case _: Adoption.Kept => "kept"
      case _: Adoption.Adopted => "adopted"
      case _: Adoption.Unverified => "unverified"
    }

    def run(profile: String,decision: Adoption,candidates: Int): F[Failure,Boolean] = for {
      began <- out.monotonic
      list <- decisions.listed
      _ <- out.header(Lines.head(list,profile,identity(decision),candidates))
      owners <- F.traverse(list.owners) { owner =>
        F.traverse(owner.sessions)(id => decisions.session(list.destination,id)).flatMap { outcomes =>
          out.write(List(Lines.owner(owner,outcomes))).as(owner -> outcomes)
        }
      }
      complete=owners.forall(_._2.forall(outcome => !outcome.isInstanceOf[Outcome.NotWalked]))
      ended <- out.monotonic
      _ <- out.write(Lines.tail(owners,candidates))
      _ <- out.write(List(Lines.last(owners,(ended-began).toSeconds)))
    } yield complete
  }

  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[EmbeddingChangeReport[F]].from[Impl[F]]
  }
}

package chronicle

import distage.{ModuleDef,TagKK}
import izumi.functional.bio.{Error2,F}
import ponygirls.retrieval.{AnnotationCallEnd,AnnotationPurpose,EmbeddingCallEnd,EmbeddingPurpose,FailureName,TokenUsage}

private[chronicle] trait ModelMarking[F[+_,+_]] {
  import ModelMarking.Call
  def embedding(purpose: EmbeddingPurpose,texts: Int,bytes: Long): F[Nothing,Call[F]]
  def annotation(purpose: AnnotationPurpose): F[Nothing,Call[F]]
}

private[chronicle] object ModelMarking {
  enum End {
    case Completed,Cancelled
    case Failed(name: FailureName)
  }
  final case class Result(exit: End,refusedAs: Option[FailureName],reported: Option[ProviderUsage]) {
    // Only an accepted answer can have a deferred refusal. A failed or cancelled request keeps its own end.
    def end: End = exit match {
      case End.Completed => refusedAs.fold(End.Completed)(End.Failed(_))
      case other => other
    }
  }
  /** Each mark is asked for where it is told, so that one that throws loses itself alone. */
  trait Marks[F[+_,+_],+E,-A] {
    def queued: F[E,Unit]
    def started: F[E,Unit]
    def left: F[E,Unit]
    def ended(end: => A): F[E,Unit]
  }
  case object Lost
  type Sink[F[+_,+_],A] = Marks[F,Lost.type,A]
  type Call[F[+_,+_]] = Marks[F,Nothing,Result]
  trait Recorder[F[+_,+_]] {
    def embedding(purpose: EmbeddingPurpose): F[Lost.type,Sink[F,EmbeddingCallEnd]]
    def annotation(purpose: AnnotationPurpose): F[Lost.type,Sink[F,AnnotationCallEnd]]
  }
  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[ModelMarking[F]].from[Impl[F]]
  }

  private final class Impl[F[+_,+_]: Error2](recorder: Recorder[F]) extends ModelMarking[F] {
    /** A name as the shared recorder takes it: the code of one of the ten, and none for `other`. */
    private def coded(name: FailureName): Option[String] = Option.when(name!=FailureName.Other)(name.code)

    def embedding(purpose: EmbeddingPurpose,texts: Int,bytes: Long): F[Nothing,Call[F]] =
      open(recorder.embedding(purpose)) { result => result.end match {
        case End.Completed => EmbeddingCallEnd.Completed(texts,bytes,result.reported.flatMap(_.input))
        case End.Cancelled => EmbeddingCallEnd.Cancelled
        case End.Failed(name) => EmbeddingCallEnd.Failed(coded(name))
      }}
    def annotation(purpose: AnnotationPurpose): F[Nothing,Call[F]] =
      open(recorder.annotation(purpose)) { result => result.end match {
        case End.Completed => AnnotationCallEnd.Completed(for { reported <- result.reported; input <- reported.input; output <- reported.output } yield TokenUsage(input,output))
        case End.Cancelled => AnnotationCallEnd.Cancelled
        case End.Failed(name) => AnnotationCallEnd.Failed(coded(name))
      }}

    private def open[A](opened: F[Lost.type,Sink[F,A]])(encode: Result => A): F[Nothing,Call[F]] = opened.attempt.map { obtained =>
      new Call[F] {
        private def tell(mark: Sink[F,A] => F[Lost.type,Unit]): F[Nothing,Unit] = obtained match {
          case Left(Lost) => F.unit
          case Right(sink) => mark(sink).catchAll(_ => F.unit)
        }
        def queued: F[Nothing,Unit] = tell(_.queued)
        def started: F[Nothing,Unit] = tell(_.started)
        def left: F[Nothing,Unit] = tell(_.left)
        def ended(end: => Result): F[Nothing,Unit] = tell(_.ended(encode(end)))
      }
    }
  }
}

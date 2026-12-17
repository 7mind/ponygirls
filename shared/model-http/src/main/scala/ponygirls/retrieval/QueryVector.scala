package ponygirls.retrieval

import cats.effect.IO
import izumi.functional.bio.{ApplicativeError2, F}
import ponygirls.runtime.{CheckedIO, CheckedIOError}

/** Query vector for `mode`: a missing client and any provider failure are typed reasons, never provider text. */
object QueryVector {
  /** Select the operation lazily: even constructing a provider call is unnecessary for lexical retrieval. */
  def resolve[F[+_, +_]: ApplicativeError2, E](mode: RetrievalMode, query: Option[() => F[E, List[Double]]]): F[UnavailableReason, Option[List[Double]]] =
    if (mode == RetrievalMode.Lexical) F.pure(None)
    else query match {
      case None => F.fail(UnavailableReason.NotConfigured)
      case Some(embed) => embed().leftMap(_ => UnavailableReason.EmbeddingFailed).map(Some(_))
    }

  /** The existing client API reports every unsuccessful query as an IO failure, except cancellation. */
  def apply(embedding: Option[EmbeddingClient], mode: RetrievalMode, text: String): IO[Option[List[Double]]] = {
    val query = embedding.map(client => () => client.query(text).attempt.map(_.left.map(_ => ())))
    resolve[CheckedIO, Unit](mode, query)(using new CheckedIOError).flatMap {
      case Left(reason) => IO.raiseError(RetrievalError.unavailable(reason))
      case Right(value) => IO.pure(value)
    }
  }
}

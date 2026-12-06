package chronicle

import cats.effect.IO
import cats.effect.kernel.Outcome
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.{AnnotationCall,AnnotationCallEnd,AnnotationPurpose,EmbeddingCallEnd,EmbeddingPurpose,EmbeddingTelemetry,FailureName,ModelRecorder,RetrievalError,TokenUsage}

/** What the request of one model call tells of it while it runs ([[ModelHttp]]): `queued` when the request is admitted
  * and waits for its running slot, `started` when it holds the slot, `left` when it gives the slot back, before the
  * slot is free for another request, and `answered` when an answer of a successful status was read, with what that
  * answer reported of its tokens. A request that is refused before its slot (the hold of the embedding identity) tells
  * none of them. The call's end is not the request's to tell: an answer can still be refused by the caller that
  * decodes it ([[ModelMarks]]). No mark holds an owner, a text, an address or a credential.
  *
  * `refused` is the model client's to tell, and of one case alone: the client has an answer that it accepts and
  * hands on, and knows that its own caller is going to refuse that answer, with `refusal`, later than the call is
  * over ([[OpenAIMcpTestModel]]). The call then ends as the failed call of that refusal, though the client fails
  * nothing. Of `refusal` its name is kept ([[ModelMarks.name]]) and nothing else. */
trait ModelCall {
  def queued: IO[Unit]
  def started: IO[Unit]
  def left: IO[Unit]
  def answered(usage: ProviderUsage): IO[Unit]
  def refused(refusal: Throwable): IO[Unit]
}

/** The marks of this process's model calls, for the readings of the dashboard's Models view
  * (docs/drafts/20261205-0030-embedding-models/v1-models-measurements-design.md, sections 1 and 2.4): Chronicle's four
  * kinds of call as the shared recorder counts them (`ModelRecorder`), the embedder's under `embedding/documents` and
  * `embedding/queries`, the annotator's under `annotation/annotation` and the MCP test model's under
  * `annotation/mcp-test`.
  *
  * '''A call''' is one request that a model client of Chronicle hands to [[ModelHttp]], with the client's own
  * acceptance of the answer: [[embedding]] and [[annotation]] run it between its marks, and the clients open their
  * calls with the marks that the [[ModelHttp]] they share carries. What the client refuses of
  * its input before it has a request to hand over (a bound of the embedder, of the annotator's request or of an MCP
  * test's context) is no call. The request tells the marks of its slot and what its answer reported ([[ModelCall]]);
  * the end is told here, once, when the call is over for its caller and as that caller is told: completed, with the
  * sizes of an embedding request and the tokens the answer reported; cancelled; or failed under one of the eleven
  * names ([[ModelMarks.name]]). One call is failed that its caller is told nothing of yet: the call whose client told
  * that the answer it hands on is one its caller refuses (`ModelCall.refused`), under the name of that refusal. A
  * failed call has no tokens: those of an answer that its client's decoder refused, and of a reply of the MCP test's
  * model that the run refuses for a tool call's id of an earlier round, are in no sum. Nothing else that the caller
  * of a client does with an answer it was given is told here: an annotation answer that the indexing job rejects in
  * its own bookkeeping afterwards ([[Worker]]'s `keep`: a boundary stop that it does not keep) is a completed call,
  * with its tokens, and the request the job then makes is another call. A hold of the embedding identity that
  * refuses a request before its slot is a failed call that was told its end alone.
  *
  * '''A mark never fails a call and is never waited for beyond its own update''': one that throws is lost, and a
  * recorder that gives no marks for a call leaves that call unmarked. Nothing a mark does changes what a caller is
  * answered.
  *
  * `embeddings`, `annotations`: where the marks of a call of each role come from; a process gives its one recorder's
  * ([[ModelMarks.of]]). */
final class ModelMarks(embeddings: EmbeddingTelemetry,annotations: AnnotationPurpose => IO[AnnotationCall]) {
  import ModelMarks.*
  /** `request` as one call of the embedding model for `purpose`: `texts` inputs of `bytes` bytes together, as UTF-8
    * with their prefix. Its tokens are the prompt's, where the answer reported them. */
  def embedding[A](purpose: EmbeddingPurpose,texts: Int,bytes: Long)(request: ModelCall => IO[A]): IO[A] =
    marked(embeddings.call(purpose).map(marks => new Marks {
      def queued: IO[Unit] = marks.queued
      def started: IO[Unit] = marks.started
      def left: IO[Unit] = marks.left
      def ended(end: End,usage: Option[ProviderUsage]): IO[Unit] = marks.ended(end match {
        case End.Completed => EmbeddingCallEnd.Completed(texts,bytes,usage.flatMap(_.input))
        case End.Cancelled => EmbeddingCallEnd.Cancelled
        case End.Failed(name) => EmbeddingCallEnd.Failed(coded(name))
      })
    }))(request)
  /** `request` as one call of the annotation model for `purpose`. Its tokens are the prompt's and the completion's
    * together where the answer reported both, and none where it reported one of the two or neither. */
  def annotation[A](purpose: AnnotationPurpose)(request: ModelCall => IO[A]): IO[A] =
    marked(annotations(purpose).map(marks => new Marks {
      def queued: IO[Unit] = marks.queued
      def started: IO[Unit] = marks.started
      def left: IO[Unit] = marks.left
      def ended(end: End,usage: Option[ProviderUsage]): IO[Unit] = marks.ended(end match {
        case End.Completed => AnnotationCallEnd.Completed(for { reported <- usage; input <- reported.input; output <- reported.output } yield TokenUsage(input,output))
        case End.Cancelled => AnnotationCallEnd.Cancelled
        case End.Failed(name) => AnnotationCallEnd.Failed(coded(name))
      })
    }))(request)
  /** `request` between the marks that `opened` gives: the end is told when `request` is over, whichever way. */
  private def marked[A](opened: => IO[Marks])(request: ModelCall => IO[A]): IO[A] = IO.defer(opened).handleError(_ => unmarked).flatMap { marks =>
    val reported=new AtomicReference(Option.empty[ProviderUsage])
    val refusedAs=new AtomicReference(Option.empty[FailureName])
    val call=new ModelCall {
      def queued: IO[Unit] = guarded(marks.queued)
      def started: IO[Unit] = guarded(marks.started)
      def left: IO[Unit] = guarded(marks.left)
      def answered(usage: ProviderUsage): IO[Unit] = IO { reported.set(Some(usage)) }
      def refused(refusal: Throwable): IO[Unit] = IO { refusedAs.set(Some(name(refusal))) }
    }
    IO.defer(request(call)).guaranteeCase { outcome =>
      val end=outcome match {
        case Outcome.Succeeded(_) => refusedAs.get.fold(End.Completed)(End.Failed(_))
        case Outcome.Errored(error) => End.Failed(name(error))
        case Outcome.Canceled() => End.Cancelled
      }
      guarded(marks.ended(end,reported.get))
    }
  }
}
object ModelMarks {
  /** The marks of `recorder`, which a process's writer loop drains. */
  def of(recorder: ModelRecorder): ModelMarks = new ModelMarks(recorder.embedding,recorder.annotation)
  /** How a call ended, whatever its role. */
  private enum End {
    case Completed
    case Cancelled
    case Failed(name: FailureName)
  }
  /** The marks of one call of either role: its three marks of the slot, and its end with what the answer reported.
    * Each is asked for where it is told, so that one that throws loses itself alone. */
  private trait Marks {
    def queued: IO[Unit]
    def started: IO[Unit]
    def left: IO[Unit]
    def ended(end: End,usage: Option[ProviderUsage]): IO[Unit]
  }
  /** The marks of a call that a recorder gave none for. */
  private val unmarked: Marks = new Marks {
    def queued: IO[Unit] = IO.unit
    def started: IO[Unit] = IO.unit
    def left: IO[Unit] = IO.unit
    def ended(end: End,usage: Option[ProviderUsage]): IO[Unit] = IO.unit
  }
  /** A mark that throws, or fails, is lost. */
  private def guarded(mark: => IO[Unit]): IO[Unit] = IO.defer(mark).handleError(_ => ())
  /** What separates a code of Chronicle's that refines another code from the code it refines (`model-output/truncated`). */
  private val Refinement = '/'
  /** The name a failed call is counted under, one of the eleven: of a failure with a code (a [[DomainError]], which
    * is how every failure of a model request leaves [[ModelHttp]], or a `RetrievalError`) the name of that code, a
    * code that refines another counted under the code it refines (`model-output/truncated`, `model-output/refusal`
    * and `model-output/unknown-tool` are `model-output`: an answer that Chronicle refused); `other` for every other
    * code (the worker's `stale-claim`, an MCP test's `mcp-approval-required`) and for a failure without one. A code is
    * never counted as it came, and a failure's detail is never read. */
  def name(error: Throwable): FailureName = {
    def named(code: String): FailureName = FailureName.of(Some(code.takeWhile(_!=Refinement)))
    error match {
      case refused: DomainError => named(refused.code)
      case refused: RetrievalError => named(refused.code)
      case _ => FailureName.Other
    }
  }
  /** A name as the shared recorder takes it: the code of one of the ten, and none for `other`. */
  private def coded(name: FailureName): Option[String] = Option.when(name!=FailureName.Other)(name.code)
}

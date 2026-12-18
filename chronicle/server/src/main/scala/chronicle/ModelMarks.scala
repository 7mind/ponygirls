package chronicle

import cats.effect.IO
import cats.effect.kernel.Outcome
import cats.syntax.all.*
import distage.ModuleDef
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.{AnnotationCall,AnnotationCallEnd,AnnotationPurpose,EmbeddingCallEnd,EmbeddingPurpose,EmbeddingTelemetry,FailureName,ModelRecorder,RetrievalError}
import ponygirls.runtime.{CheckedIO,CheckedModule}
import ModelMarking.{Call,End,Lost,Recorder,Result,Sink}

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
  private val policy=CheckedModule.wire[ModelMarking[CheckedIO]](new ModuleDef {
    include(ModelMarking.logic[CheckedIO])
    make[EmbeddingTelemetry].fromValue(embeddings)
    make[AnnotationPurpose => IO[AnnotationCall]].fromValue(annotations)
    make[Recorder[CheckedIO]].from[CatsRecorder]
  })
  /** `request` as one call of the embedding model for `purpose`: `texts` inputs of `bytes` bytes together, as UTF-8
    * with their prefix. Its tokens are the prompt's, where the answer reported them. */
  def embedding[A](purpose: EmbeddingPurpose,texts: Int,bytes: Long)(request: ModelCall => IO[A]): IO[A] =
    marked(policy.embedding(purpose,texts,bytes))(request)
  /** `request` as one call of the annotation model for `purpose`. Its tokens are the prompt's and the completion's
    * together where the answer reported both, and none where it reported one of the two or neither. */
  def annotation[A](purpose: AnnotationPurpose)(request: ModelCall => IO[A]): IO[A] =
    marked(policy.annotation(purpose))(request)
  /** `request` between the marks that `opened` gives: the end is told when `request` is over, whichever way. */
  private def marked[A](opened: => CheckedIO[Nothing,Call[CheckedIO]])(request: ModelCall => IO[A]): IO[A] = IO.defer(opened).rethrow.flatMap { marks =>
    val reported=new AtomicReference(Option.empty[ProviderUsage])
    val refusedAs=new AtomicReference(Option.empty[FailureName])
    val call=new ModelCall {
      def queued: IO[Unit] = marks.queued.rethrow
      def started: IO[Unit] = marks.started.rethrow
      def left: IO[Unit] = marks.left.rethrow
      def answered(usage: ProviderUsage): IO[Unit] = IO { reported.set(Some(usage)) }
      def refused(refusal: Throwable): IO[Unit] = IO { refusedAs.set(Some(name(refusal))) }
    }
    IO.defer(request(call)).guaranteeCase { outcome =>
      val end=outcome match {
        case Outcome.Succeeded(_) => End.Completed
        case Outcome.Errored(error) => End.Failed(name(error))
        case Outcome.Canceled() => End.Cancelled
      }
      marks.ended(Result(end,refusedAs.get,reported.get)).rethrow
    }
  }
}
object ModelMarks {
  /** The marks of `recorder`, which a process's writer loop drains. */
  def of(recorder: ModelRecorder): ModelMarks = new ModelMarks(recorder.embedding,recorder.annotation)
  /** Only the recorder's operations are advisory, including failures constructing a mark. Never capture the request. */
  private final class CatsRecorder(embeddings: EmbeddingTelemetry,annotations: AnnotationPurpose => IO[AnnotationCall]) extends Recorder[CheckedIO] {
    private def mark[A](action: => IO[A]): CheckedIO[Lost.type,A] = IO.defer(action).attempt.map(_.left.map(_ => Lost))
    private def sink[A](queue: => IO[Unit],start: => IO[Unit],leave: => IO[Unit])(finish: A => IO[Unit]): Sink[CheckedIO,A] = new Sink[CheckedIO,A] {
      def queued: CheckedIO[Lost.type,Unit] = mark(queue)
      def started: CheckedIO[Lost.type,Unit] = mark(start)
      def left: CheckedIO[Lost.type,Unit] = mark(leave)
      def ended(end: => A): CheckedIO[Lost.type,Unit] = mark(finish(end))
    }
    def embedding(purpose: EmbeddingPurpose): CheckedIO[Lost.type,Sink[CheckedIO,EmbeddingCallEnd]] =
      mark(embeddings.call(purpose).map(call => sink(call.queued,call.started,call.left)(call.ended)))
    def annotation(purpose: AnnotationPurpose): CheckedIO[Lost.type,Sink[CheckedIO,AnnotationCallEnd]] =
      mark(annotations(purpose).map(call => sink(call.queued,call.started,call.left)(call.ended)))
  }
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
}

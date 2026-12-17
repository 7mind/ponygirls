package ponygirls.retrieval

import cats.effect.{IO,Resource}
import org.http4s.Headers
import java.time.Instant
import scala.concurrent.duration.*

/** How an embedding operation is reached, without the identity of what it serves: the full operation URL, the explicit
  * credential reference and the bounds of one call, as [[EmbeddingEndpoint]] has them. With a space it is an endpoint. */
final case class EmbeddingTransport(operationUrl: String,credentialFile: String,deadline: FiniteDuration,maxResponseBytes: Int,maxBatch: Int,maxInputBytes: Int,maxRequestBytes: Int) {
  override def toString: String = "EmbeddingTransport(<redacted>)"
  /** The transport's own bounds, those [[EmbeddingEndpoint.validate]] sets for the same members: a full HTTP operation
    * URL, a credential reference, a deadline of at most a day, positive byte bounds and a batch of 1 to 1024. Else
    * `config`. A service checks them where it reads its configuration, before anything is bound. */
  def validate(): Unit = {
    JsonHttp.operationUri(operationUrl)
    EmbeddingRequestLimits(deadline,maxBatch,maxInputBytes,maxRequestBytes).validate()
    RetrievalChecks(credentialFile.nonEmpty && maxResponseBytes>0,"config","invalid embedding bounds")
  }
  def endpoint(space: EmbeddingSpace): EmbeddingEndpoint =
    EmbeddingEndpoint(operationUrl,space.model,space.revision,space.dimensions,space.sendDimensions,space.documentPrefix,space.queryPrefix,space.normalization,credentialFile,deadline,maxResponseBytes,maxBatch,maxInputBytes,maxRequestBytes)
}

/** What a binding knows of the identity of its embedding service. */
enum IdentityState {
  /** The identity is declared in configuration: nothing reports it and nothing is checked. */
  case Declared
  /** The service reported the bound manifest when it was last asked, at `at`. */
  case Verified(at: Instant)
  /** The service has not answered since `since`: the bound manifest is the saved one, or the one verified before. */
  case Unverified(since: Instant)
  /** The service reports `reported`, a manifest of another id than the bound one, since `since`. The binding holds. */
  case Changed(reported: EmbeddingManifest,since: Instant)
}

/** An embedding service that says what it serves.
  *
  * Two kinds exist. A '''reported''' identity: the service publishes its manifest (`embedding-manifest-v1`,
  * [[EmbeddingManifest]]) at a URL of its own, answered to a GET with the credential of the embedding operation, and
  * stamps every successful answer of the embedding operation with the header [[EmbeddingService.SpaceHeader]], whose
  * value is the id of the manifest the vectors were made under. A reported manifest has details. A '''declared'''
  * identity: the configuration states the embedding space, nothing is asked, and no answer is checked for a stamp.
  * Which of the two a service uses is its configuration's to say; one never stands in for the other.
  *
  * No call here writes anything, and none reads what a service stores: what was adopted last is the
  * [[ManifestLedger]]'s, and [[Adoption]] decides at a service's start what the two together mean. */
trait EmbeddingService {
  def source: ManifestSource
  /** What the service serves, asked now. Declared: the declared manifest, without a call. Reported: the manifest the
    * service publishes; `model-identity` when the answer is no valid manifest or has no details, and the transport's
    * own codes (`model-timeout`, `model-transport`, `model-http`, `model-response-bound`, `config`) otherwise. Never a
    * text of the answer. */
  def current: IO[EmbeddingManifest]
  /** Binds the service to `manifest` for the life of the resource. `verified`: the service reported exactly this
    * manifest just now; false for the saved manifest of a service that could not be asked.
    *
    * A reported identity is watched: the binding asks [[current]] again at the service's watch interval, and at once
    * after an answer that carried another stamp. Its [[BoundEmbedding.state]] follows what it learns: `Verified` when
    * the service reports the bound manifest, `Unverified` while it cannot be asked, `Changed` while it reports a
    * manifest of another id. A binding never rebinds: a `Changed` binding holds until its service reports the bound
    * manifest again (then it is `Verified` again, and nothing was lost) or the resource ends. A declared identity is
    * `Declared` throughout and nothing is asked. */
  def bind(manifest: EmbeddingManifest,verified: Boolean): Resource[IO,BoundEmbedding]
}
object EmbeddingService {
  /** The header of an embedding answer that names the id of the manifest its vectors were made under. */
  val SpaceHeader = "X-Embedding-Space"

  private[retrieval] def declared(stated: EmbeddingManifest)(makeClient: (Int,Int,EmbeddingTelemetry) => IO[EmbeddingClient]): EmbeddingService = new EmbeddingService {
    def source: ManifestSource = ManifestSource.Declared
    def current: IO[EmbeddingManifest] = IO.pure(stated)
    def bind(manifest: EmbeddingManifest,verified: Boolean): Resource[IO,BoundEmbedding] = Resource.eval(IO {
      manifest.validate()
      RetrievalChecks(manifest.id==stated.id,"model-identity","the manifest is not the one the configuration declares")
      val bound=manifest
      new BoundEmbedding {
        def manifest: EmbeddingManifest = bound
        def source: ManifestSource = ManifestSource.Declared
        def state: IO[IdentityState] = IO.pure(IdentityState.Declared)
        def guard: EmbeddingGuard = EmbeddingGuard.none
        def client(maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): IO[EmbeddingClient] = makeClient(maxConcurrent,maxQueued,telemetry)
      }
    })
  }
}

/** What a binding asks of every embedding request to its service: the two checks by which the clients of
  * [[BoundEmbedding.client]] keep what is stated there ("What keeps vectors of another model out", "The hold"). A
  * caller that makes the embedding request itself, because it has admission and accounting of its own around the
  * call, asks them in the same two places and has the same guarantees; a caller of the binding's clients never needs
  * them. For a declared identity both pass always. */
trait EmbeddingGuard {
  /** Asked when a call begins, and again immediately before the request is handed to the transport (after any wait
    * for admission or for a credential): fails `model-identity` while the binding's state is `Changed`. */
  def before: IO[Unit]
  /** Given the headers of an answer of a successful status before anything of its body is decoded or checked: fails
    * `model-identity` unless they carry exactly one [[EmbeddingService.SpaceHeader]] whose value is the bound
    * manifest's id, and then makes the binding ask its service again at once. A caller gives nothing of an answer
    * that failed here, and its failure is this one whatever the body holds. */
  def answer(headers: Headers): IO[Unit]
}
object EmbeddingGuard {
  /** The guard of a declared identity: nothing is asked and nothing is checked. */
  val none: EmbeddingGuard = new EmbeddingGuard {
    def before: IO[Unit] = IO.unit
    def answer(headers: Headers): IO[Unit] = IO.unit
  }
}

/** An embedding service bound to one manifest: the one the index of its service is built with. */
trait BoundEmbedding {
  def manifest: EmbeddingManifest
  def source: ManifestSource
  def state: IO[IdentityState]
  /** The checks of this binding, for a caller that makes the embedding request itself ([[EmbeddingGuard]]). */
  def guard: EmbeddingGuard
  /** A client of the bound manifest with admission bounds of its own (as [[EmbeddingClient.make]]): it applies the
    * manifest's prefixes, sends its dimensions where the manifest says so, and accepts vectors of exactly its
    * dimensions.
    *
    * '''What keeps vectors of another model out''' (reported identities). A call fails `model-identity`, and gives no
    * vector, unless its answer carries exactly one header [[EmbeddingService.SpaceHeader]] whose value is the bound
    * manifest's id (a header's value as HTTP defines it: the whitespace around it on the wire is no part of it). An
    * answer without the stamp, with another one or with two is not accepted, whatever its body holds (a body that
    * is no JSON or beyond its bound included: the stamp decides first). This check alone is what keeps another
    * model's vectors out, and it holds for every call.
    *
    * '''The hold''' spares the service calls that could only be refused: a call that begins while the state is
    * `Changed`, and a call that comes to its turn (its running slot, immediately before the caller's `admit`) while
    * it is, fails `model-identity` without reaching the service and without running `admit`. A call that was admitted
    * before the state changed may still reach the service; its answer is refused by its stamp.
    *
    * So a caller that binds its index's profile to the manifest never stores, and never ranks by, a vector made
    * under another one; a query whose embedding fails so is `unavailable` as any failed query embedding is
    * ([[QueryVector]]), and an indexing attempt that fails so is returned with its back-off as any failed attempt is
    * ([[IndexingWorker]]). */
  def client(maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): IO[EmbeddingClient]
}

/** A manifest ledger for code that runs units of work of its own, as [[RetrievalStore]] is for the index: `work` runs
  * once, as one unit of work of the store, atomic and isolated; what it wrote is durable when the effect succeeds and
  * absent when `work` threw. The failures of the store itself are those [[RetrievalStore]] states. */
trait ManifestLedgerStore {
  def unit[A](work: ManifestLedger => A): IO[A]
}
object ManifestLedgerStore {
  /** The in-memory ledger as a store: tests and local experiments only. Its units run one at a time and none fails by
    * the store itself. */
  def memory(ledger: MemoryManifestLedger): ManifestLedgerStore = new ManifestLedgerStore {
    def unit[A](work: ManifestLedger => A): IO[A] = IO.blocking(ledger.unit(work))
  }
}

/** What a service's log is told of its embedding identity: ids, fixed codes and dimensions, and a manifest's model
  * and revision. Those two are texts their publisher chose: a line gives each as a JSON string in which every
  * character outside printable ASCII is escaped, so that a line is printable ASCII throughout: no control character,
  * no line or paragraph separator and no character that changes the direction of text reaches a log as such. A line
  * holds nothing of the service's configuration (its address, its credential), no prefix and no text of any other
  * answer; a manifest's model and revision are in it as their publisher wrote them, whatever they say. */
enum ManifestEvent {
  /** At start: the service reports the manifest adopted last. */
  case Kept(id: String)
  /** At start: `manifest` is adopted in place of the manifest of id `replaced` (None: the first adoption). What
    * follows for what the index holds under another embedding space is its service's to say and to log: a service on
    * the shared index embeds it again by its projection at start; a first adoption of the space the index was built
    * under already (a service that declared it before) changes nothing. */
  case Adopted(replaced: Option[String],manifest: EmbeddingManifest)
  /** At start, or while running: the service could not be asked (`code`); the manifest of `id` stays bound. */
  case Unverified(id: String,code: String)
  /** While running: the service reports `reported`, another manifest than the bound one of id `bound`: the binding
    * holds, and a restart of the service adopts. */
  case Changed(bound: String,reported: EmbeddingManifest)
  /** While running: the service reports the bound manifest again after it could not be asked or reported another. */
  case Restored(id: String)
  def line: String = this match {
    case Kept(id) => s"embedding manifest kept id=$id"
    case Adopted(replaced,manifest) => s"embedding manifest adopted id=${manifest.id} ${ManifestEvent.named(manifest)} replaced=${replaced.getOrElse("none")}"
    case Unverified(id,code) => s"embedding manifest unverified id=$id code=$code: the saved manifest stays bound"
    case Changed(bound,reported) => s"embedding service reports another manifest bound=$bound reported=${reported.id} ${ManifestEvent.named(reported)}: embedding is held; restart to adopt"
    case Restored(id) => s"embedding manifest verified again id=$id"
  }
}
object ManifestEvent {
  private val ascii=io.circe.Printer.noSpaces.copy(escapeNonAscii=true)
  /** `text` as a JSON string of printable ASCII: everything else of it is escaped. */
  private[retrieval] def quoted(text: String): String = ascii.print(io.circe.Json.fromString(text))
  /** A manifest's model and revision as such strings, and its dimensions. */
  private def named(manifest: EmbeddingManifest): String =
    s"model=${quoted(manifest.space.model)} revision=${quoted(manifest.space.revision)} dimensions=${manifest.space.dimensions}"
}

/** What a service's start makes of the manifest saved last and of what its embedding service reports. */
enum Adoption {
  /** The service reports the saved manifest: nothing changes. */
  case Kept(manifest: EmbeddingManifest)
  /** The service reports a manifest of another id than the saved one, or nothing was saved: it is adopted. What then
    * happens to what the index holds under another embedding space is the service's (the shared index embeds it
    * again, by the profile each source targets); this decision says only which manifest the index is opened under. */
  case Adopted(manifest: EmbeddingManifest,replaced: Option[EmbeddingManifest])
  /** The service could not be asked and a manifest is saved: the start goes on with it, unverified. */
  case Unverified(manifest: EmbeddingManifest,code: String)
  def manifest: EmbeddingManifest
  def verified: Boolean = this match {
    case _: Unverified => false
    case _ => true
  }
}
object Adoption {
  /** The decision, without any effect. `reported`: what [[EmbeddingService.current]] answered, or the fixed code of
    * its failure. A caller gives every failure of `current` here as its code, an answer that is no valid manifest
    * (`model-identity`) included, with one exception: `config` (a configuration that cannot be used, such as a
    * credential that cannot be read) fails the start itself and is never given here. Nothing saved and no answer is
    * no adoption: `model-identity-unknown`, which fails a start, because a service that has embedded nothing yet and
    * cannot learn what it would embed with has no profile to open its index under, and "no profile" would be taken
    * for "lexical only" and supersede every indexing job. */
  def decide(saved: Option[AdoptedManifest],reported: Either[String,EmbeddingManifest]): Adoption = (saved,reported) match {
    case (Some(last),Right(manifest)) if last.manifest.id==manifest.id => Kept(manifest)
    case (last,Right(manifest)) => Adopted(manifest,last.map(_.manifest))
    case (Some(last),Left(code)) => Unverified(last.manifest,code)
    case (None,Left(code)) => throw RetrievalError("model-identity-unknown",s"the embedding service did not report its manifest ($code) and none is saved")
  }
  /** A start's decision made durable. Called inside the unit of work in which the start has made sure that the store
    * is its own to write and opens its index under the decided manifest's profile, so that a start which is refused
    * or fails there leaves the ledger as it was. `saved` is the adoption the decision was made on (what the start
    * read before it asked its embedding service, with no unit of work open while it asked).
    *
    * The ledger's current adoption must still be `saved`: else `conflict` (another start adopted while the service was
    * asked; this start writes nothing and is made again, and decides then on what it finds). After that an `Adopted`
    * decision is written with `source` and `at`; a kept and an unverified one write nothing.
    *
    * The comparison is exact where the unit holds what makes starts run one after another (on PostgreSQL the index
    * adapter's lock, which a transaction holds from `PostgresRetrieval.migrate` on, or a service's own start lock)
    * and reads the ledger as it is after that lock was given: on PostgreSQL a transaction at READ COMMITTED, the
    * level the services' units of work run at. A transaction whose snapshot is older than its lock (REPEATABLE READ
    * and above) compares against the ledger as it was before. Where nothing makes starts run one after another, two
    * units that adopt at once are still told apart by the store (the later one fails), and a unit that writes
    * nothing does not see an adoption committed after it read.
    *
    * The ledger orders starts; it does not bind processes that run. A process that became ready before another
    * start adopted a different manifest stays bound to its own: its calls are refused as soon as its service
    * answers under the other one, and its state becomes `Changed` ([[BoundEmbedding]]). So where more than one
    * process of a service runs on one store, the ledger's current adoption can differ from a running process's
    * binding; neither accepts a vector of the other's manifest, and each start targets what the index holds at its
    * own profile, so that indexing can wait for the restart of the process that holds. */
  def record(ledger: ManifestLedger,saved: Option[AdoptedManifest],decision: Adoption,source: ManifestSource,at: Instant): Unit = {
    RetrievalChecks(ledger.current==saved,"conflict","the manifest ledger changed while the embedding service was asked")
    decision match {
      case Adopted(manifest,_) => ledger.adopt(manifest,source,at); ()
      case _ => ()
    }
  }
}

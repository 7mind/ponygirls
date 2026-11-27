package blabber.support

import blabber.application.SearchPage
import blabber.domain.*
import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The accounts and messages of the search visibility table. Every Chat message holds the word `harbour` and a word of
  * its own, by which a test names it. */
object SearchScenario {
  import Fixtures.*
  private def token(id: String): Caller = Caller(id, AccountType.Agent, id.capitalize, CredentialKind.Bearer, "t1", accountAdministrator = false)
  /** Joins after every message of the room was posted. */
  val Dave: Caller = token("dave")
  /** Every participant of the account left the room. */
  val Erin: Caller = token("erin")
  /** Removed from the room by an administrator. */
  val Frank: Caller = token("frank")
  /** Never had a participant in the room. */
  val Grace: Caller = token("grace")

  val Common = "harbour"
  val ArchivedRoom = "archive-room"
  /** The word of each message: a room message of bob; bob to alice; alice to bob; erin to frank; bob to carol, the last
    * message of the room, between others for everybody but bob and carol; and bob's room message in the archived room.
    * Bob's topic (a System message) holds the common word too, and is never found. */
  val Room = "kestrel"
  val ToAlice = "plover"
  val FromAlice = "heron"
  val ErinToFrank = "osprey"
  val Hidden = "egret"
  val Archived = "gannet"
  /** In the archived room: alice to bob, and bob to carol. */
  val ArchivedFromAlice = "petrel"
  val ArchivedHidden = "skua"
  val Topic = s"$Common topic"

  /** Builds the scenario; `hidden`: whether bob's direct message to carol is posted. */
  def build(world: World, hidden: Boolean): IO[Unit] = for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.attach(Erin, "pi:e1", "scout")
    _ <- world.attach(Frank, "pi:f1", "runner")
    _ <- world.post(Bob, "pi:b1", s"$Common $Room in the room")
    _ <- world.post(Bob, "pi:b1", s"$Common $ToAlice for alice", to = Vector("alice/api"))
    _ <- world.post(Alice, "pi:a1", s"$Common $FromAlice for bob", to = Vector("bob/reviewer"))
    _ <- world.post(Erin, "pi:e1", s"$Common $ErinToFrank for frank", to = Vector("frank/runner"))
    _ <- world.attach(Bob, "pi:b1", "reviewer", topic = Some(Topic))
    _ <- IO.whenA(hidden)(world.post(Bob, "pi:b1", s"$Common $Hidden for carol", to = Vector("carol/worker")).void)
    _ <- world.attach(Dave, "pi:d1", "late")
    _ <- world.detachSession(Erin, "pi:e1")
    _ <- world.detachHandle(Root, "frank/runner")
    _ <- world.attach(Alice, "pi:a1", "api", room = ArchivedRoom)
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = ArchivedRoom)
    _ <- world.attach(Carol, "pi:c1", "worker", room = ArchivedRoom)
    _ <- world.post(Bob, "pi:b1", s"$Common $Archived in the archived room", room = ArchivedRoom)
    _ <- world.post(Alice, "pi:a1", s"$Common $ArchivedFromAlice for bob", to = Vector("bob/reviewer"), room = ArchivedRoom)
    _ <- world.post(Bob, "pi:b1", s"$Common $ArchivedHidden for carol", to = Vector("carol/worker"), room = ArchivedRoom)
    _ <- world.archive(Root, archived = true, room = ArchivedRoom)
  } yield ()

  /** The word of each message a page holds, in the order of the page. */
  def words(page: SearchPage): Vector[String] = page.hits.map(_.message.body.split(' ')(1))

  /** One row of the table: who asks, what, and which messages it finds; `None`: the refusal's code. */
  final case class Row(label: String, caller: Caller, room: Option[String], includeArchived: Boolean, othersDirect: Boolean, direct: Option[Boolean],
    sender: Option[String], expected: Either[FaultCode, Set[String]])
  private def found(words: String*): Either[FaultCode, Set[String]] = Right(words.toSet)
  private def row(label: String, caller: Caller, expected: Either[FaultCode, Set[String]], room: Option[String] = None, includeArchived: Boolean = false,
    othersDirect: Boolean = false, direct: Option[Boolean] = None, sender: Option[String] = None): Row =
    Row(label, caller, room, includeArchived, othersDirect, direct, sender, expected)
  private val R = Some(MainRoom)
  private val Q = Some(ArchivedRoom)

  /** `othersDirectAllowed`: the service's setting. */
  def table(othersDirectAllowed: Boolean): Vector[Row] = Vector(
    row("a member's token", Alice, found(Room, ToAlice, FromAlice)),
    row("a member's browser session", AlicePerson, found(Room, ToAlice, FromAlice)),
    row("a member's token, archived rooms included", Alice, found(Room, ToAlice, FromAlice, Archived, ArchivedFromAlice), includeArchived = true),
    row("a member's token, the room named", Alice, found(Room, ToAlice, FromAlice), room = R),
    row("a member's token, the archived room named without includeArchived", Alice, found(), room = Q),
    row("a member's token, the archived room named with includeArchived", Alice, found(Archived, ArchivedFromAlice), room = Q, includeArchived = true),
    row("a member's token, the archived room's direct messages", Alice, found(ArchivedFromAlice), room = Q, includeArchived = true, direct = Some(true)),
    row("a member's token, direct messages only", Alice, found(ToAlice, FromAlice), direct = Some(true)),
    row("a member's token, room messages only", Alice, found(Room), direct = Some(false)),
    row("a member's token, messages of bob", Alice, found(Room, ToAlice), sender = Some("bob")),
    row("a member's token, messages of carol", Alice, found(), sender = Some("carol")),
    row("the sender of a direct message to others", Bob, found(Room, ToAlice, FromAlice, Hidden)),
    row("the recipient of a direct message", Carol, found(Room, Hidden)),
    row("the recipient of a direct message, archived rooms included", Carol, found(Room, Hidden, Archived, ArchivedHidden), includeArchived = true),
    row("the sender of direct messages to others, archived rooms included", Bob, found(Room, ToAlice, FromAlice, Hidden, Archived, ArchivedFromAlice,
      ArchivedHidden), includeArchived = true),
    row("an account that joined after the messages", Dave, found(Room)),
    row("an account whose participants all left", Erin, found(Room, ErinToFrank)),
    row("an account removed by an administrator", Frank, found(Room, ErinToFrank)),
    row("an account removed by an administrator, the room named", Frank, found(Room, ErinToFrank), room = R),
    row("an account without a record in the room", Grace, found()),
    row("an account without a record in the room, the room named", Grace, Left(FaultCode.NotFound), room = R),
    row("an account without a record in the room, an absent room named", Grace, Left(FaultCode.NotFound), room = Some("nowhere")),
    row("othersDirect from a person who is no administrator", AlicePerson, Left(FaultCode.Forbidden), room = R, othersDirect = true),
    row("othersDirect from a member's token", Alice, Left(FaultCode.Forbidden), othersDirect = true),
    row("an administrator's token, the room named", RootToken, Left(FaultCode.NotFound), room = R),
    row("an administrator's token, othersDirect", RootToken, Left(FaultCode.Forbidden), othersDirect = true),
    row("an administrator's token, its rooms", RootToken, found()),
    row("an administrator's browser session, its rooms", Root, found()),
    row("an administrator's browser session, the room named", Root, found(Room), room = R),
    row("an administrator's browser session, the archived room named", Root, found(Archived), room = Q, includeArchived = true),
    row("an administrator's browser session with othersDirect, the archived room named", Root,
      if (othersDirectAllowed) found(Archived, ArchivedFromAlice, ArchivedHidden) else Left(FaultCode.Forbidden), room = Q, includeArchived = true, othersDirect = true),
    row("an administrator's browser session with othersDirect, the archived room named without includeArchived", Root,
      if (othersDirectAllowed) found() else Left(FaultCode.Forbidden), room = Q, othersDirect = true),
    row("an administrator's browser session with othersDirect, an absent room named", Root, Left(FaultCode.NotFound), room = Some("nowhere"), othersDirect = true),
    row("an administrator's browser session with othersDirect, the room named", Root,
      if (othersDirectAllowed) found(Room, ToAlice, FromAlice, ErinToFrank, Hidden) else Left(FaultCode.Forbidden), room = R, othersDirect = true),
    row("an administrator's browser session with othersDirect, direct messages of bob", Root,
      if (othersDirectAllowed) found(ToAlice, Hidden) else Left(FaultCode.Forbidden), room = R, othersDirect = true, direct = Some(true), sender = Some("bob")),
    row("an administrator's browser session with othersDirect, its rooms", Root,
      if (othersDirectAllowed) found() else Left(FaultCode.Forbidden), othersDirect = true))

  def ask(world: World, row: Row, query: String, mode: RetrievalMode): IO[Either[Fault, SearchPage]] =
    world.find(row.caller, query, mode, row.room, row.direct, row.sender, row.includeArchived, row.othersDirect).attempt.map {
      case Left(fault: Fault) => Left(fault)
      case Left(other) => throw other
      case Right(page) => Right(page)
    }
}

/** A scripted embedding endpoint: a vector of eight buckets of the words of a text (and a constant, so that no vector is
  * zero). It records every text it was given, and fails while a test says so. `beforeQuery` runs inside each query
  * call, before its answer: what commits while a search waits for its query vector. */
final class ScriptedEmbedding {
  val documents = new ConcurrentLinkedQueue[String]
  val queries = new ConcurrentLinkedQueue[String]
  val failDocuments = new AtomicReference[Boolean](false)
  val failQueries = new AtomicReference[Boolean](false)
  val beforeQuery = new AtomicReference[IO[Unit]](IO.unit)
  def sent: Vector[String] = documents.asScala.toVector
  val client: EmbeddingClient = new EmbeddingClient {
    def documents(text: List[String]): IO[List[List[Double]]] = IO {
      text.foreach(ScriptedEmbedding.this.documents.add)
      if (failDocuments.get) throw RetrievalError("model-http", "scripted outage")
      text.map(ScriptedEmbedding.vector)
    }
    def query(text: String): IO[List[Double]] = IO(queries.add(text)) *> beforeQuery.get *> IO {
      if (failQueries.get) throw RetrievalError("model-http", "scripted outage")
      ScriptedEmbedding.vector(text)
    }
  }
}
object ScriptedEmbedding {
  val Dimensions = 8
  /** The space of [[ScriptedTransport.endpoint]]; the direct client above applies no prefix. */
  val space: EmbeddingSpace = EmbeddingSpace("scripted-bag-of-words", "v1", Dimensions, sendDimensions = false, ScriptedTransport.QueryPrefix,
    ScriptedTransport.DocumentPrefix, "cosine")
  def vector(text: String): List[Double] = {
    val buckets = Array.fill(Dimensions)(0.0)
    buckets(0) = 1.0
    text.toLowerCase.split("[^\\p{L}\\p{N}]+").filter(_.nonEmpty).foreach(word => buckets(1 + Math.floorMod(word.hashCode, Dimensions - 1)) += 1.0)
    buckets.toList
  }
}

/** An indexing preference whose answers a test changes: each account answers `initial` until it is set. */
final class TestPreferences private (initial: Boolean, queue: cats.effect.std.Queue[IO, String]) extends blabber.retrieval.IndexingPreferences {
  private val answers = new AtomicReference(Map.empty[String, Boolean])
  def indexed(account: String): Boolean = answers.get.getOrElse(account, initial)
  def changes: fs2.Stream[IO, String] = fs2.Stream.fromQueueUnterminated(queue)
  /** Changes the answer, then announces the change. */
  def set(account: String, value: Boolean): IO[Unit] = IO(answers.updateAndGet(_.updated(account, value))) *> queue.offer(account)
}
object TestPreferences {
  def create(initial: Boolean): IO[TestPreferences] = cats.effect.std.Queue.unbounded[IO, String].map(new TestPreferences(initial, _))
}

/** A scripted embedding endpoint behind the shared client's HTTP transport: an `http4s` client over an application
  * that answers each request with the vectors of [[ScriptedEmbedding]] for its inputs (without their prefix), records
  * every request that reached it, and holds document requests (inputs with the document prefix) while a test holds
  * them. */
final class ScriptedTransport private (arrivals: cats.effect.std.Queue[IO, List[String]], held: cats.effect.Ref[IO, Option[cats.effect.Deferred[IO, Unit]]]) {
  import ScriptedTransport.*
  val received = new ConcurrentLinkedQueue[String]
  val client: org.http4s.client.Client[IO] = org.http4s.client.Client.fromHttpApp(org.http4s.HttpApp[IO] { request =>
    request.as[String].flatMap { body =>
      val inputs = io.circe.parser.parse(body).flatMap(_.hcursor.get[List[String]]("input")).fold(throw _, identity)
      val documents = inputs.exists(_.startsWith(DocumentPrefix))
      IO(inputs.foreach(received.add)) *> arrivals.offer(inputs) *> IO.whenA(documents)(held.get.flatMap(_.traverse_(_.get))).as {
        val data = inputs.zipWithIndex.map { (input, index) =>
          io.circe.Json.obj("index" -> io.circe.Json.fromInt(index), "embedding" -> io.circe.Json.arr(ScriptedEmbedding.vector(input.dropWhile(_ != ' ').drop(1)).map(io.circe.Json.fromDoubleOrNull)*))
        }
        org.http4s.Response[IO](org.http4s.Status.Ok).withEntity(io.circe.Json.obj("data" -> io.circe.Json.arr(data*)).noSpaces)
      }
    }
  })
  /** Document requests wait from now until the returned gate is completed. */
  def hold: IO[cats.effect.Deferred[IO, Unit]] = cats.effect.Deferred[IO, Unit].flatTap(gate => held.set(Some(gate)))
  def release(gate: cats.effect.Deferred[IO, Unit]): IO[Unit] = held.set(None) *> gate.complete(()).void
  /** The inputs of the next request that reaches the transport. */
  def arrival: IO[List[String]] = arrivals.take
  /** A client of this transport with its own admission, as `SearchIndex.clients` makes each. */
  def embeddingClient(maxConcurrent: Int, maxQueued: Int, telemetry: EmbeddingTelemetry): IO[EmbeddingClient] =
    EmbeddingClient.make(client, endpoint, maxConcurrent, maxQueued, telemetry)
  lazy val endpoint: EmbeddingEndpoint = ScriptedTransport.endpoint(MaxRequestBytes)
}
object ScriptedTransport {
  val DocumentPrefix = "passage: "
  val QueryPrefix = "query: "
  val MaxRequestBytes = 1048576
  /** An endpoint description of the scripted space; its credential file is empty (no authentication). */
  def endpoint(maxRequestBytes: Int): EmbeddingEndpoint = {
    val credential = java.nio.file.Files.createTempFile("blabber-embedding-credential", "")
    EmbeddingEndpoint("http://embedder.test/v1/embeddings", ScriptedEmbedding.space.model, ScriptedEmbedding.space.revision, ScriptedEmbedding.Dimensions,
      sendDimensions = false, DocumentPrefix, QueryPrefix, "cosine", credential.toString, 1.day,
      1048576, 64, 16384, maxRequestBytes)
  }
  def create: IO[ScriptedTransport] =
    (cats.effect.std.Queue.unbounded[IO, List[String]], cats.effect.Ref.of[IO, Option[cats.effect.Deferred[IO, Unit]]](None)).mapN(new ScriptedTransport(_, _))
}

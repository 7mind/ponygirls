package blabber.http

import cats.effect.{Deferred, FiberIO, IO, Ref, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{IpAddress, SocketAddress}
import fs2.{Chunk, Stream}
import fs2.io.net.{Network, ServerSocket, Socket}
import java.lang.reflect.{InvocationHandler, InvocationTargetException, Proxy}
import org.http4s.Request

/** Lets a handler learn that its client closed the connection. Ember reads nothing from a connection while a handler
  * runs, so it does not notice; the sockets Ember accepts through [[network]] can be asked to read ahead meanwhile.
  * What is read ahead (a bounded amount: the client's next requests) is kept for Ember's next reads; the end of the
  * input, or its failure, is the client's departure. The map holds the open connections of the listener, at most Ember's `maxConnections`. */
final class Connections private (open: Ref[IO, Map[SocketAddress[IpAddress], Connections.Watched]]) {
  import Connections.*

  /** Completes when the client of this request has closed its connection; never for a request that did not arrive
    * through [[network]]. A client that only shuts down its sending side counts as gone. */
  def closed(request: Request[IO]): IO[Unit] =
    request.attributes.lookup(Request.Keys.ConnectionInfo).fold(IO.never[Unit]) { connection =>
      open.get.flatMap(_.get(connection.remote).fold(IO.never[Unit])(_.closed))
    }
  def count: IO[Int] = open.get.map(_.size)
  /** The bytes read ahead on all connections and not yet taken by Ember. */
  def readAhead: IO[Int] = open.get.flatMap(_.values.toVector.traverse(_.buffered)).map(_.sum)
  /** The connections a watch is reading. */
  def watching: IO[Int] = open.get.flatMap(_.values.toVector.traverse(_.watching)).map(_.count(identity))

  private def watched(socket: Socket[IO]): Stream[IO, Socket[IO]] = socket.peerAddress match {
    case peer @ SocketAddress(_: IpAddress, _) =>
      val key = peer.asInstanceOf[SocketAddress[IpAddress]]
      val register = (Deferred[IO, Unit].flatMap(more => Ref.of[IO, Ahead](Ahead(Chunk.empty, None, None, more))), Deferred[IO, Unit]).flatMapN { (ahead, gone) =>
        val watched = new Watched(socket, ahead, gone)
        open.update(_.updated(key, watched)).as(watched)
      }
      Stream.resource(Resource.make(register)(watched => open.update(_ - key) *> watched.release)).widen[Socket[IO]]
    case _ => Stream.emit(socket)
  }
  /** `underlying`, with every connection accepted through `bind` (the one way Ember 0.23 listens) registered here for
    * as long as it is open. fs2 seals `Network` and `ServerSocket`, and Ember takes its sockets from nothing else: the
    * two decorators are `java.lang.reflect.Proxy` instances that pass every call on and replace one result. */
  def network(underlying: Network[IO]): Network[IO] = forwarding(classOf[Network[IO]], underlying, BindMethod) { bound =>
    bound.asInstanceOf[Resource[IO, ServerSocket[IO]]].map { server =>
      forwarding(classOf[ServerSocket[IO]], server, AcceptMethod)(accepted => accepted.asInstanceOf[Stream[IO, Socket[IO]]].flatMap(watched))
    }
  }
}

object Connections {
  /** `Network.bind(address, options)` and `ServerSocket.accept`. */
  private val BindMethod = "bind"
  private val AcceptMethod = "accept"
  /** An instance of the interface `kind` that passes every call to `underlying` and replaces the result of `method`. */
  private def forwarding[A <: AnyRef](kind: Class[A], underlying: A, method: String)(replace: AnyRef => AnyRef): A = {
    val handler: InvocationHandler = (_, called, arguments) => {
      val result = try called.invoke(underlying, Option(arguments).getOrElse(Array.empty[AnyRef])*) catch { case failed: InvocationTargetException => throw failed.getCause }
      if (called.getName == method) replace(result) else result
    }
    kind.cast(Proxy.newProxyInstance(kind.getClassLoader, Array[Class[?]](kind), handler))
  }
  /** The most a connection holds read ahead. As Ember's receive buffer: no more than Ember's own next read takes. */
  val ReadAheadBytes: Int = 256 * 1024

  /** What a watch has read and Ember has not taken yet. `ended`: the input's end (`Right`) or failure (`Left`), which
    * every later read repeats. `watching`: the watch is reading the socket, so nothing else may. `more` completes
    * when the watch has added bytes, seen the end, or stopped. */
  private final case class Ahead(buffered: Chunk[Byte], ended: Option[Either[Throwable, Unit]], watching: Option[FiberIO[Unit]], more: Deferred[IO, Unit])

  /** One accepted connection. Ember reads a connection from one fiber at a time and not while its handler runs; a
    * watch starts inside the handler, after the request body was read, and from then on it is the only reader of
    * the socket until it stops: at the end of input, or with [[ReadAheadBytes]] waiting to be taken. A watch that has
    * stopped for that bound no longer notices a disconnect. */
  private final class Watched(socket: Socket[IO], ahead: Ref[IO, Ahead], gone: Deferred[IO, Unit]) extends Socket[IO] {
    export socket.{read as _, readN as _, reads as _, *}

    def read(maxBytes: Int): IO[Option[Chunk[Byte]]] = ahead.modify { state =>
      if (state.buffered.nonEmpty) (state.copy(buffered = state.buffered.drop(maxBytes)), IO.pure(Some(state.buffered.take(maxBytes))))
      else state.ended match {
        case Some(end) => (state, IO.fromEither(end).as(None))
        case None => (state, if (state.watching.nonEmpty) state.more.get *> read(maxBytes) else socket.read(maxBytes))
      }
    }.flatten
    def readN(numBytes: Int): IO[Chunk[Byte]] = {
      def more(collected: Chunk[Byte]): IO[Chunk[Byte]] =
        if (collected.size >= numBytes) IO.pure(collected)
        else read(numBytes - collected.size).flatMap(_.fold(IO.pure(collected))(chunk => more(collected ++ chunk)))
      more(Chunk.empty)
    }
    def reads: Stream[IO, Byte] = Stream.repeatEval(read(ReadAheadBytes)).unNoneTerminate.unchunks

    /** Changes the state and wakes whoever waits for more. */
    private def advance(change: (Ahead, Deferred[IO, Unit]) => Ahead): IO[Unit] =
      Deferred[IO, Unit].flatMap(next => ahead.modify(state => (change(state, next), state.more))).flatMap(_.complete(()).void)
    /** Reads while there is room, keeping what arrives for Ember: the client's next request, or its departure. */
    private def watch: IO[Unit] = ahead.get.flatMap { state =>
      val room = ReadAheadBytes - state.buffered.size
      if (room <= 0) advance((s, next) => s.copy(watching = None, more = next))
      else socket.read(room).attempt.flatMap {
        case Right(Some(chunk)) => advance((s, next) => s.copy(buffered = s.buffered ++ chunk, more = next)) *> watch
        case Right(None) => advance((s, next) => s.copy(ended = Some(Right(())), watching = None, more = next)) *> gone.complete(()).void
        case Left(error) => advance((s, next) => s.copy(ended = Some(Left(error)), watching = None, more = next)) *> gone.complete(()).void
      }
    }
    /** Starts a watch unless one runs or the input has ended, and completes when the client is gone. */
    val closed: IO[Unit] = IO.uncancelable { _ =>
      ahead.get.flatMap { state =>
        // The watch begins once it is recorded as watching: what it records about itself comes after that.
        IO.whenA(state.watching.isEmpty && state.ended.isEmpty)(Deferred[IO, Unit].flatMap { recorded =>
          (recorded.get *> watch).start.flatMap(fiber => ahead.update(_.copy(watching = Some(fiber))) *> recorded.complete(()).void)
        })
      }
    } *> gone.get
    val buffered: IO[Int] = ahead.get.map(_.buffered.size)
    val watching: IO[Boolean] = ahead.get.map(_.watching.nonEmpty)
    /** The connection is closed: a watch that is still reading ends with it. */
    val release: IO[Unit] = ahead.get.flatMap(_.watching.traverse_(_.cancel))
  }

  def create: IO[Connections] = Ref.of[IO, Map[SocketAddress[IpAddress], Watched]](Map.empty).map(new Connections(_))
}

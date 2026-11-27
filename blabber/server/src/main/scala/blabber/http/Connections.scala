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
  * What such a read receives is kept for Ember's next read; its end of input, or its failure, is the client's
  * departure. The map holds the open connections of the listener, at most Ember's `maxConnections`. */
final class Connections private (open: Ref[IO, Map[SocketAddress[IpAddress], Connections.Watched]]) {
  import Connections.*

  /** Completes when the client of this request has closed its connection; never for a request that did not arrive
    * through [[network]]. A client that only shuts down its sending side counts as gone. */
  def closed(request: Request[IO]): IO[Unit] =
    request.attributes.lookup(Request.Keys.ConnectionInfo).fold(IO.never[Unit]) { connection =>
      open.get.flatMap(_.get(connection.remote).fold(IO.never[Unit])(_.closed))
    }
  def count: IO[Int] = open.get.map(_.size)

  private def watched(socket: Socket[IO]): Stream[IO, Socket[IO]] = socket.peerAddress match {
    case peer @ SocketAddress(_: IpAddress, _) =>
      val key = peer.asInstanceOf[SocketAddress[IpAddress]]
      val register = (Ref.of[IO, Reading](Reading.Idle), Deferred[IO, Unit]).flatMapN { (reading, gone) =>
        val watched = new Watched(socket, reading, gone)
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
  /** As Ember's receive buffer: a read ahead never holds more than Ember's own next read would take. */
  private val ReadAhead = 256 * 1024
  private type Received = Either[Throwable, Option[Chunk[Byte]]]

  private enum Reading {
    /** Nothing read ahead: Ember's reads go to the socket. */
    case Idle
    /** A read ahead, in flight or done, that Ember's next read takes. */
    case Ahead(result: Deferred[IO, Received], fiber: Option[FiberIO[Unit]])
  }

  /** One accepted connection. Ember reads a connection from one fiber at a time and not while its handler runs; the
    * read ahead starts inside the handler, after the request body was read. */
  private final class Watched(socket: Socket[IO], reading: Ref[IO, Reading], gone: Deferred[IO, Unit]) extends Socket[IO] {
    export socket.{read as _, readN as _, reads as _, *}

    def read(maxBytes: Int): IO[Option[Chunk[Byte]]] = IO.uncancelable { poll =>
      reading.get.flatMap {
        case Reading.Idle => poll(socket.read(maxBytes))
        case Reading.Ahead(result, _) => poll(result.get).flatMap {
          case Right(Some(chunk)) if chunk.size > maxBytes =>
            Deferred[IO, Received].flatTap(_.complete(Right(Some(chunk.drop(maxBytes))))).flatMap(rest => reading.set(Reading.Ahead(rest, None))).as(Some(chunk.take(maxBytes)))
          case received => reading.set(Reading.Idle) *> IO.fromEither(received)
        }
      }
    }
    def readN(numBytes: Int): IO[Chunk[Byte]] = {
      def more(collected: Chunk[Byte]): IO[Chunk[Byte]] =
        if (collected.size >= numBytes) IO.pure(collected)
        else read(numBytes - collected.size).flatMap(_.fold(IO.pure(collected))(chunk => more(collected ++ chunk)))
      more(Chunk.empty)
    }
    def reads: Stream[IO, Byte] = Stream.repeatEval(read(ReadAhead)).unNoneTerminate.unchunks

    /** Starts the read ahead unless one is pending, and completes when the client is gone. */
    val closed: IO[Unit] = Deferred[IO, Received].flatMap { result =>
      IO.uncancelable { _ =>
        reading.get.flatMap {
          case Reading.Idle =>
            val ahead = socket.read(ReadAhead).attempt.flatMap(received => result.complete(received) *> IO.whenA(received.forall(_.isEmpty))(gone.complete(()).void))
            ahead.start.flatMap(fiber => reading.set(Reading.Ahead(result, Some(fiber))))
          case _: Reading.Ahead => IO.unit
        }
      }
    } *> gone.get
    /** The connection is closed: a read ahead that is still in flight ends with it. */
    val release: IO[Unit] = reading.get.flatMap {
      case Reading.Ahead(_, Some(fiber)) => fiber.cancel
      case _ => IO.unit
    }
  }

  def create: IO[Connections] = Ref.of[IO, Map[SocketAddress[IpAddress], Watched]](Map.empty).map(new Connections(_))
}

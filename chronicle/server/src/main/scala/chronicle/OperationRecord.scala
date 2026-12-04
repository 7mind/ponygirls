package chronicle

import cats.effect.IO
import scala.concurrent.duration.*

/** The record of the operations that clients send: one line for an operation that ended with a failure, and one for
  * an operation that took at least [[OperationRecord.slow]]; none for a successful operation that took less. A line
  * says by which transport the operation came, its kind, how it ended (`ok`, or the code of the failure), how long it
  * took and whose it was. It holds nothing of the operation's content: no expression, query or message text, no token
  * and no cookie.
  *
  * Recorded as failures are also an operation that its socket refused because its queue was full (`unavailable`) and an
  * MCP call of a catalog tool with arguments the server refuses (`invalid`). The duration is the time of the
  * operation's execution: the time it waited in its socket's queue behind earlier operations is not in it. The outcome
  * is the operation's: a reply that is then not delivered, because the session was revoked meanwhile, is not recorded
  * as a failure.
  *
  * No line: the MCP-test operations, whose answer is a handle read after the operation returns
  * ([[BrowserRpc.answersWithHandle]]); an MCP call that names no tool of the catalog; an operation refused before its
  * user is known; an operation that was cancelled, as when its socket closed. */
final class OperationRecord(logger: logstage.IzLogger,clock: cats.effect.kernel.Clock[IO]) {
  import OperationRecord.*
  /** `operation` unchanged, and its line when it has one; `outcome` says how it ended: [[ok]], or the failure's code. */
  def apply[A](transport: Transport,kind: String,user: String,outcome: Either[Throwable,A] => String)(operation: IO[A]): IO[A] =
    clock.monotonic.flatMap { started => operation.attempt.flatMap { ended => clock.monotonic.flatMap { finished =>
      val took=finished-started; val code=outcome(ended)
      IO.whenA(code!=ok || took>=slow)(IO(line(transport,kind,code,took,user))) *> IO.fromEither(ended)
    }}}
  private def line(transport: Transport,kind: String,code: String,took: FiniteDuration,user: String): Unit = {
    val fields=List("transport"->transport.name,"operation"->kind,"outcome"->code,"millis"->took.toMillis.toString,"user"->user).map((name,value) => s"$name=$value").mkString(" ")
    logger.info(s"client operation ${fields -> "fields" -> null}")
  }
}
object OperationRecord {
  /** A successful operation that took at least this long is recorded. */
  val slow: FiniteDuration = 1.second
  val ok = "ok"
  enum Transport(val name: String) {
    case Browser extends Transport("browser")
    case Mcp extends Transport("mcp")
  }
}

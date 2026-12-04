package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.util.concurrent.atomic.AtomicLong
import scala.concurrent.duration.*

/** The clock an [[OperationRecord]] reads in a test: it moves only when a case moves it. */
final class OperationClock extends cats.effect.kernel.Clock[IO] {
  private val now=new AtomicLong(0L)
  def advance(by: FiniteDuration): IO[Unit] = IO { now.addAndGet(by.toNanos); () }
  def applicative: cats.Applicative[IO] = IO.asyncForIO
  def monotonic: IO[FiniteDuration] = IO(now.get().nanos)
  def realTime: IO[FiniteDuration] = IO.raiseError(new AssertionError("an operation's duration is read on the monotonic clock"))
}
/** The fields of a recorded line, by name. */
object OperationLine {
  private val prefix="client operation "
  def fields(line: String): Map[String,String] = {
    Check(line.startsWith(prefix),"test",s"not an operation's line: $line")
    line.stripPrefix(prefix).split(' ').toList.map { field => field.split("=",2) match { case Array(name,value) => name -> value } }.toMap
  }
}

final class OperationRecordTest extends munit.FunSuite {
  private final class Recorded {
    val clock=new OperationClock; val log=new WorkerLog
    private val record=new OperationRecord(log.logger,clock)
    /** An operation of user `a` over the browser socket that takes `takes` and then ends as `ending` says. */
    def run(kind: String,takes: FiniteDuration,ending: Either[Throwable,String]): Either[Throwable,String] =
      record(OperationRecord.Transport.Browser,kind,"a",outcome)(clock.advance(takes) *> IO.fromEither(ending)).attempt.unsafeRunSync()
    private def outcome(ended: Either[Throwable,String]): String = ended match { case Left(d: DomainError) => d.code; case Left(_) => "unavailable"; case Right(_) => OperationRecord.ok }
    def lines: List[Map[String,String]] = log.lines.map(OperationLine.fields)
  }
  private def line(operation: String,outcome: String,millis: Long): Map[String,String] =
    Map("transport"->"browser","operation"->operation,"outcome"->outcome,"millis"->millis.toString,"user"->"a")

  test("the production threshold: a successful operation is slow from one second") {
    assertEquals(OperationRecord.slow,1.second)
  }
  test("a failed operation is recorded once with its failure's code and its duration, however short, and fails as it did") {
    val recorded=new Recorded; val failure=DomainError("deadline","archive search statement deadline exceeded")
    assertEquals(recorded.run("ArchiveSearch",250.millis,Left(failure)),Left(failure))
    assertEquals(recorded.lines,List(line("ArchiveSearch","deadline",250)))
    val unknown=new IllegalStateException("synthetic private failure text")
    assertEquals(recorded.run("Archive",Duration.Zero,Left(unknown)),Left(unknown))
    assertEquals(recorded.lines,List(line("ArchiveSearch","deadline",250),line("Archive","unavailable",0)))
  }
  test("a successful operation is recorded when it took the threshold, and not when it took a millisecond less") {
    val recorded=new Recorded
    assertEquals(recorded.run("Whoami",OperationRecord.slow-1.milli,Right("answer")),Right("answer"))
    assertEquals(recorded.lines,Nil)
    assertEquals(recorded.run("ArchiveSearch",OperationRecord.slow,Right("answer")),Right("answer"))
    assertEquals(recorded.lines,List(line("ArchiveSearch","ok",OperationRecord.slow.toMillis)))
  }
  test("a line holds the transport, the kind, the outcome, the duration and the user, and nothing of a failure's text") {
    val recorded=new Recorded
    recorded.run("ArchiveSearch",9.seconds,Left(DomainError("invalid","PRIVATE-EXPRESSION-TEXT is not an expression")))
    assertEquals(recorded.log.lines,List("client operation transport=browser operation=ArchiveSearch outcome=invalid millis=9000 user=a"))
  }
}

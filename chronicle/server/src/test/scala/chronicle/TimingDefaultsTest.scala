package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import distage.*
import scala.concurrent.duration.*

// Tests shorten these intervals through constructor parameters; the values the service is wired with stay pinned here.
class TimingDefaultsTest extends munit.FunSuite {
  private def wired[A: Tag]: A = {
    val production: Module=_root_.chronicle.plugins.ChroniclePlugin
    ChronicleInjector().produceGet[A](production).use(IO.pure).unsafeRunSync()
  }
  test("the service is wired with a 10 s Hello wait, a Ping every 20 s answered within 10 s, and a session recheck every second") {
    assertEquals(wired[Http.SocketLiveness],Http.SocketLiveness(10.seconds,20.seconds,10.seconds,1.second))
  }
  test("a Ping is eligible only during the one-second window that starts at each 20 s after the connection opened") {
    val window=Http.SocketLiveness.production.pingWindow
    assertEquals(List(1,19,19.999,20,20.9,21,39,40,40.5,41).map(seconds => window((seconds*1000).millis)),List(false,false,false,true,true,false,false,true,true,false))
  }
  test("the service is wired with a 2 s worker back-off after a failed job") {
    assertEquals(wired[Worker.FailureBackoff],Worker.FailureBackoff(2.seconds))
  }
  test("the service is wired with 300 s leases renewed every 30 s and tracked 5 s short, and a failure record's tries of at most 4.5 s, none started with less than 100 ms of the lease left") {
    assertEquals(wired[Worker.Leases],Worker.Leases(300.seconds,30.seconds,5.seconds,4500.millis,100.millis))
  }
  test("the service is wired with a one-hour lease of an upload attempt and at most 8 live attempts of an owner; an ended attempt that did not commit is kept 7 days") {
    assertEquals((wired[UploadPolicy],UploadPolicy.production,Uploads.retention),(UploadPolicy(3600.seconds,8),UploadPolicy(3600.seconds,8),7.days))
  }
  test("the service ranks every matching piece of a search up to 200,000 and above that a session by its first 8, takes the statement for many matches above 200,000 word lists, and looks for a session's first 8 below ordinal 64 first") {
    assertEquals((wired[LexicalRanking],LexicalRanking.production,SearchPolicy.rankedPieces,SearchPolicy.rankedSessionPieces,SearchPolicy.rankedWindow),(LexicalRanking(200000,8,200000,64),LexicalRanking(200000,8,200000,64),200000,8,64))
  }
  test("the service's Models view is wired with the system's clock, real waits, the loop's own 5 s wait for a probe as the deadline of the probe's statement, and the plane's 5 s for a statement of an answer's own reads; the loop writes each minute") {
    val timing=wired[ModelsTiming]
    assert(timing eq ModelsTiming.production)
    assertEquals((timing.probeDeadline,ponygirls.retrieval.ModelReadingsWriter.ProbeDeadline,ponygirls.retrieval.ModelReadingsWriter.Interval),(5.seconds,5.seconds,1.minute))
    assertEquals((timing.readDeadline,ponygirls.retrieval.ModelsPlane.ReadDeadline),(5.seconds,5.seconds))
    val (waited,told)=timing.sleep(50.millis).timed.flatMap((waited,_) => timing.clock.map(waited -> _)).unsafeRunSync()
    assert(waited>=50.millis,waited.toString)
    assert(java.time.Duration.between(told,java.time.Instant.now()).abs.compareTo(java.time.Duration.ofSeconds(5))<0,told.toString)
  }
  test("the service sends a search for a text of many matches the statements that read the word lists through the index of a list's place, gives a lexical search with a text at least 64 MB of working memory, and builds that index at a start on at most 1 GiB of lists") {
    assertEquals((wired[LexicalRanking].place,LexicalRanking.production.place,SearchPolicy.minimumListWorkMemory,Database.startupPlaceIndexBytes),(PlaceForms.Sent,PlaceForms.Sent,"64MB",1024L*1024*1024))
  }
  test("the service makes the second step through the index of a list's place for a text whose first step found more than 8 rows a session of the corpus") {
    assertEquals((wired[LexicalRanking].dense,LexicalRanking.production.dense,SearchPolicy.rankedDensity),(8,8,8))
  }
  test("the worker starts no try of a failure record that the PostgreSQL runtime would refuse for its deadline") {
    assert(Worker.Leases.production.minimumTry>=ponygirls.runtime.BlockingJdbcDatabase.minimumTry)
  }
}

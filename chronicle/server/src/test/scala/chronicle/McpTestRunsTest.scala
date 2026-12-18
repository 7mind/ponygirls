package chronicle

import cats.effect.{IO,Deferred,Ref,Resource}
import cats.effect.std.Queue
import cats.syntax.all.*
import chronicle.plugins.ChroniclePlugin
import distage.{Activation,ModuleDef}
import distage.StandardAxis.World
import izumi.distage.testkit.model.TestConfig
import ponygirls.testkit.{BackendSpec,CatsFixture}
import io.circe.Json
import java.util.UUID
import org.http4s.{HttpApp,Response,Status}
import org.http4s.client.Client
import ponygirls.retrieval.{AnnotationCall,AnnotationCallEnd,ModelRecorder}
import scala.concurrent.duration.*

private final class QueuedMcpRun(val runner: McpTestRuns,val admission: ModelAdmission)

/** Each script owns its gates, clock and credentials. Use the same runner lifecycle as the application. */
private final class ScriptedMcpRuns(encoding: McpRunPageEncoding) {
  def apply(tools: McpRunTools,model: McpTestModel,auth: RunAuthorization,clock: McpRunClock): Resource[IO,McpTestRuns] = {
    val script=new ModuleDef {
      make[McpRunTools].fromValue(tools)
      make[McpTestModel].fromValue(model)
      make[RunAuthorization].fromValue(auth)
      make[McpRunClock].fromValue(clock)
      make[McpRunPageEncoding].fromValue(encoding)
    }
    val production: distage.Module=ChroniclePlugin
    ChronicleInjector().produceGet[McpTestRuns](production.overriddenBy(script)).toCats[IO]
  }
}

final class McpTestRunsTest extends BackendSpec {
  import McpTestFixtures.*
  private val caseBound=120.seconds

  override protected def config: TestConfig = {
    val base=super.config
    base.copy(activation=base.activation ++ Activation(World -> World.Mock),moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[McpRunPageEncoding].tagged(World.Mock).fromValue(McpTestFixtures.encoding)
      make[ScriptedMcpRuns].tagged(World.Mock)
    })
  }
  private def scenario(name: String)(body: ScriptedMcpRuns => IO[Unit]): Unit = name in {
    (runtime: ScriptedMcpRuns,fixture: CatsFixture) => fixture.run(IO.defer(body(runtime)).timeout(caseBound))
  }
  private def code(result: Either[Throwable,?]): String = result.left.toOption match {
    case Some(error: DomainError) => error.code
    case Some(error) => throw error
    case None => fail("expected a domain error")
  }

  scenario("BG: owner admission is the live authorization, so an owner outside any startup set is admitted and a revoked one is not") { runtime =>
    for {
      _ <- IO(Fixtures.config().copy(users=Nil).validate())
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.pure(finalReply("not callable")))
      unlisted=identity.copy(user=identity.user.copy(id="unlisted"))
      _ <- runtime(tools,llm,auth,time).use { runner =>
        for {
          admitted <- runner.catalog(unlisted)
          _ <- IO(assertEquals(admitted.tools,tools.definitions))
          _ <- auth.enabled(false)
          revoked <- runner.catalog(unlisted).attempt
          _ <- IO(assertEquals(code(revoked),"unauthorized"))
        } yield ()
      }
      requests <- llm.requests.get
      _ <- IO(assertEquals(requests.size,0))
    } yield ()
  }

  scenario("BG: an invalid catalog refuses standalone acquisition before allocating an instance ID") { runtime =>
    for {
      auth <- authorization; time <- clock
      llm <- model(_ => IO.pure(finalReply("not callable")))
      allocated <- Ref.of[IO,Boolean](false)
      calls <- Ref.of[IO,Vector[(String,Json)]](Vector.empty)
      empty=new BehavioralTools(Nil,calls,(_,_,_,_) => IO.never)
      result <- McpTestRuns.resource(empty,llm,auth,time,encoding,allocated.set(true) *> IO(UUID.randomUUID())).use(_ => IO.unit).attempt
      started <- allocated.get
      _ <- IO {
        assertEquals(code(result),"mcp-catalog")
        assert(!started)
      }
    } yield ()
  }

  scenario("BG: a malformed text tool result is refused before it enters the model context or trace") { runtime =>
    for {
      auth <- authorization; time <- clock
      tools <- McpTestFixtures.tools((access,_,_,_) => access.fresh.as(Json.obj("text"->Json.fromString("not an envelope"))))
      args=Json.obj("responseFormat"->Json.fromString("text"))
      llm <- model(_ => IO.pure(toolReply(List(("call","search",args)),None)))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"text")
          failed <- settled(runner,identity,catalog.instanceId,id)
          requests <- llm.requests.get
          _ <- IO {
            assertEquals(failed.failure.map(_.code),Some("mcp-result-limit"))
            assertEquals(requests.size,1)
            assert(failed.events.nonEmpty && failed.events.forall(_.item.isInstanceOf[McpRunItem.ToolCall]))
          }
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: search, use found ID, follow up, final; next run has no carry-over or hidden-reasoning trace") { runtime =>
    for {
      auth <- authorization
      time <- clock
      tools <- ordinaryTools
      llm <- model { request =>
        val messages=request.hcursor.get[Vector[Json]]("messages").toOption.get
        val results=messages.filter(_.hcursor.get[String]("role").toOption.contains("tool"))
        IO.pure(results.size match {
          case 0 => toolReply(List(("call-search","search",Json.obj())),Some("hidden synthetic reasoning"))
          case 1 =>
            val id=Wire.parse(results.head.hcursor.get[String]("content").toOption.get).hcursor.get[String]("sessionId").toOption.get
            toolReply(List(("call-read","read",Json.obj("sessionId"->Json.fromString(id)))),Some("follow-up reasoning"))
          case _ => finalReply("source-grounded final answer")
        })
      }
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity)
          id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"synthetic prompt one")
          complete <- settled(runner,identity,catalog.instanceId,id)
          _ <- IO {
            assertEquals(complete.state,McpRunState.Complete)
            assertEquals(complete.events.map(_.sequence),List(1L,2L,3L,4L,5L))
            assert(!frame(complete).noSpaces.contains("hidden synthetic reasoning"))
            assert(!frame(complete).noSpaces.contains("follow-up reasoning"))
          }
          firstRequests <- llm.requests.get
          _ <- IO(assert(firstRequests(1).noSpaces.contains("hidden synthetic reasoning")))
          second <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,second,"synthetic prompt two")
          _ <- settled(runner,identity,catalog.instanceId,second)
          requests <- llm.requests.get
          _ <- IO {
            assertEquals(requests.size,6)
            val fresh=requests(3).hcursor.get[Vector[Json]]("messages").toOption.get
            assertEquals(fresh.size,2)
            assert(!requests(3).noSpaces.contains("prompt one"))
            assert(!requests(3).noSpaces.contains("call-search"))
          }
        } yield ()
      }}
    } yield ()
  }

  "BG regression: caller cancellation cannot split state erasure from local fiber cancellation handoff" in { (fixture: CatsFixture) =>
    fixture.run((for {
      stopped <- Deferred[IO,Unit]
      worker <- IO.never[Unit].onCancel(stopped.complete(()).void).start
      handle <- Ref.of[IO,List[cats.effect.FiberIO[Unit]]](List(worker))
      committed <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
      transition=handle.getAndSet(Nil).flatTap(_ => committed.complete(()).void *> release.get)
      caller <- McpRunCancellation.handoff(transition,_.cancel).start
      _ <- committed.get
      cancellation <- caller.cancel.start
      _ <- IO.sleep(10.millis)
      _ <- release.complete(())
      _ <- cancellation.joinWithNever
      erased <- handle.get
      didStop <- stopped.tryGet
      _ <- worker.cancel
      _ <- IO { assertEquals(erased,Nil); assertEquals(didStop,Some(())) }
    } yield ()).timeout(caseBound))
  }

  "BG regression: race winner consumption adopts loser ownership before caller cancellation" in { (fixture: CatsFixture) =>
    fixture.run((for {
      stopped <- Deferred[IO,Unit]
      workerStarted <- Deferred[IO,Unit]; deadline <- Deferred[IO,Unit]
      adopted <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
      cleanup <- Ref.of[IO,Option[cats.effect.FiberIO[Unit]]](None)
      caller <- McpRunCancellation.race(workerStarted.complete(()).void *> IO.never[Unit].onCancel(stopped.complete(()).void),deadline.get) { (_,_,loser) =>
        cleanup.set(Some(loser)) *> adopted.complete(()).void *> release.get *> loser.cancel
      }.start
      _ <- workerStarted.get; _ <- deadline.complete(()); _ <- adopted.get
      cancellation <- caller.cancel.start
      _ <- IO.sleep(10.millis); _ <- release.complete(())
      _ <- cancellation.joinWithNever
      didStop <- stopped.tryGet
      _ <- cleanup.get.flatMap(_.traverse_(_.cancel))
      _ <- IO(assertEquals(didStop,Some(())))
    } yield ()).timeout(caseBound))
  }

  scenario("BG regression: a self-cancelled provider cannot leave a permanently Running record") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      timerOnly=new McpRunClock {
        def now: IO[java.time.Instant] = time.now
        def monotonic: IO[FiniteDuration] = time.monotonic
        def sleep(duration: FiniteDuration): IO[Unit] = IO.never
      }
      llm <- model(_ => IO.canceled *> IO.never)
      _ <- runtime(tools,llm,auth,timerOnly).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"self-cancel")
          cancelled <- settled(runner,identity,catalog.instanceId,id)
          _ <- IO { assertEquals(cancelled.state,McpRunState.Cancelled); assertEquals(cancelled.events,Nil) }
        } yield ()
      }}
    } yield ()
  }

  "BA: source admission is shared, checked before materialization, and thread safe" in { (fixture: CatsFixture) =>
    fixture.run((for {
      admission <- ReadAdmission.limited(64L)
      _ <- IO(admission.consume(32L))
      _ <- IO(admission.consume(32L))
      tooMuch <- IO(admission.consume(1L)).attempt
      negative <- IO(admission.consume(-1L)).attempt
      huge <- IO(admission.consume(Long.MaxValue)).attempt
      _ <- IO { assertEquals(code(tooMuch),"read-budget"); assertEquals(code(negative),"read-budget"); assertEquals(code(huge),"read-budget") }
      concurrent <- ReadAdmission.limited(100L)
      results <- List.fill(200)(IO(concurrent.consume(1L)).attempt).parSequence
      _ <- IO(assertEquals(results.count(_.isRight),100))
      _ <- IO(ReadAdmission.unlimited.consume(Long.MaxValue))
    } yield ()).timeout(caseBound))
  }

  scenario("BG: detached start, duplicate observation, changed prompt conflict, owner-wide concurrent admission") { runtime =>
    for {
      auth <- authorization
      time <- clock
      tools <- ordinaryTools
      entered <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      llm <- model(_ => entered.complete(()).void *> release.get.as(finalReply("done")))
      _ <- runtime(tools,llm,auth,time).use { runner => (runner.connection(UUID.randomUUID()),runner.connection(UUID.randomUUID())).tupled.use { case (one,two) =>
        for {
          catalog <- runner.catalog(identity)
          id <- IO(UUID.randomUUID())
          start <- runner.start(identity,one,catalog.instanceId,id,"same prompt").timeout(1.second)
          _ <- entered.get
          duplicate <- runner.start(identity,two,catalog.instanceId,id,"same prompt")
          conflict <- runner.start(identity,two,catalog.instanceId,id,"changed prompt").attempt
          concurrent <- runner.start(otherCookie,two,catalog.instanceId,UUID.randomUUID(),"other cookie").attempt
          unknown <- runner.read(identity,catalog.instanceId,UUID.randomUUID(),0L,1).attempt
          oldInstance <- runner.start(identity,two,UUID.randomUUID(),UUID.randomUUID(),"uncertain old start").attempt
          requests <- llm.requests.get
          _ <- IO {
            assertEquals(start.runId,duplicate.runId)
            assertEquals(requests.size,1)
            assertEquals(code(conflict),"conflict")
            assertEquals(code(concurrent),"mcp-active-run")
            assertEquals(code(unknown),"mcp-run-uncertain")
            assertEquals(code(oldInstance),"mcp-run-uncertain")
          }
          _ <- release.complete(())
          _ <- settled(runner,identity,catalog.instanceId,id)
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: cancellation interrupts the initial authority check before admission and does not reserve the run ID") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      entered <- Deferred[IO,Unit]; interrupted <- Deferred[IO,Unit]
      llm <- model(_ => IO.pure(finalReply("accepted")))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- auth.captureWait((entered.complete(()).void *> IO.never[Unit]).onCancel(interrupted.complete(()).void))
          starting <- runner.start(identity,connection,catalog.instanceId,id,"interrupted").start
          _ <- entered.get; _ <- starting.cancel.timeout(1.second)
          stopped <- interrupted.tryGet
          _ <- auth.captureWait(IO.unit)
          unknown <- runner.read(identity,catalog.instanceId,id,0L,1).attempt
          _ <- runner.start(identity,connection,catalog.instanceId,id,"different prompt")
          completed <- settled(runner,identity,catalog.instanceId,id)
          requests <- llm.requests.get
          _ <- IO {
            assertEquals(stopped,Some(()))
            assertEquals(code(unknown),"mcp-run-uncertain")
            assertEquals(completed.state,McpRunState.Complete)
            assertEquals(requests.size,1)
          }
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: simultaneous starts admit exactly one active run per owner, including separate cookies") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.never)
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity)
          results <- List(identity,otherCookie).parTraverse(i => runner.start(i,connection,catalog.instanceId,UUID.randomUUID(),"parallel").attempt)
          _ <- IO {
            assertEquals(results.count(_.isRight),1)
            assertEquals(results.filter(_.isLeft).map(code),List("mcp-active-run"))
          }
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: cancel during provider call erases, forbids late completion, and does not claim zero provider cost") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
      llm <- model(_ => entered.complete(()).void *> IO.uncancelable(_ => release.get).as(finalReply("late private completion")))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"private prompt")
          _ <- entered.get
          cancelled <- runner.cancel(identity,catalog.instanceId,id).timeout(1.second)
          _ <- release.complete(())
          _ <- IO.sleep(10.millis)
          after <- runner.read(identity,catalog.instanceId,id,0L,256)
          _ <- IO {
            assertEquals(cancelled.state,McpRunState.Cancelled)
            assertEquals(after.state,McpRunState.Cancelled)
            assertEquals(after.events,Nil)
          }
          requests <- llm.requests.get
          _ <- IO(assertEquals(requests.size,1))
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: disconnect cancels only originating socket; same-cookie other tab can inspect erased metadata") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      entered <- Deferred[IO,Unit]
      llm <- model(_ => entered.complete(()).void *> IO.never)
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { otherTab =>
        for {
          allocated <- runner.connection(UUID.randomUUID()).allocated
          (origin,closeOrigin)=allocated
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,origin,catalog.instanceId,id,"socket-bound")
          _ <- entered.get
          _ <- otherTab.connectionId.pure[IO]
          before <- runner.read(identity,catalog.instanceId,id,0L,1)
          _ <- IO(assert(before.state.active))
          _ <- closeOrigin
          after <- runner.read(identity,catalog.instanceId,id,0L,1)
          _ <- IO { assertEquals(after.state,McpRunState.Cancelled); assertEquals(after.events,Nil) }
          restart <- runner.start(identity,origin,catalog.instanceId,UUID.randomUUID(),"closed socket").attempt
          _ <- IO(assertEquals(code(restart),"mcp-disconnected"))
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: closing an unrelated tab does not cancel active run; start waiting on authorization cannot resurrect closed socket") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.never)
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { origin =>
        for {
          other <- runner.connection(UUID.randomUUID()).allocated
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,origin,catalog.instanceId,id,"origin")
          _ <- other._2
          current <- runner.read(identity,catalog.instanceId,id,0L,1)
          _ <- IO(assert(current.state.active))
          _ <- runner.cancel(identity,catalog.instanceId,id)
          allocated <- runner.connection(UUID.randomUUID()).allocated
          entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
          _ <- auth.captureWait(entered.complete(()).void *> release.get)
          starting <- runner.start(identity,allocated._1,catalog.instanceId,UUID.randomUUID(),"starting").attempt.start
          _ <- entered.get; _ <- allocated._2; _ <- release.complete(())
          result <- starting.joinWithNever
          _ <- auth.captureWait(IO.unit)
          _ <- IO(assertEquals(code(result),"mcp-disconnected"))
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: whole deadline and retention use local monotonic time; terminal expiry never authorizes replay") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.never)
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"deadline")
          _ <- time.advance(900.seconds); _ <- runner.maintain
          expired <- runner.read(identity,catalog.instanceId,id,0L,1)
          duplicate <- runner.start(identity,connection,catalog.instanceId,id,"deadline").attempt
          _ <- IO {
            assertEquals(expired.state,McpRunState.Expired)
            assertEquals(expired.events,Nil)
            assertEquals(expired.failure.map(_.code),Some("mcp-deadline"))
            assertEquals(code(duplicate),"mcp-run-uncertain")
          }
        } yield ()
      }}
      done <- model(_ => IO.pure(finalReply("retained")))
      _ <- runtime(tools,done,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"retention")
          _ <- settled(runner,identity,catalog.instanceId,id)
          _ <- time.advance(599.seconds); _ <- runner.maintain
          retained <- runner.read(identity,catalog.instanceId,id,0L,256)
          _ <- IO(assertEquals(retained.state,McpRunState.Complete))
          _ <- time.advance(1.second); _ <- runner.maintain
          expired <- runner.read(identity,catalog.instanceId,id,0L,256)
          _ <- IO { assertEquals(expired.state,McpRunState.Expired); assertEquals(expired.events,Nil) }
        } yield ()
      }}
    } yield ()
  }

  scenario("BG regression: whole-run timer publishes Expired without awaiting a cancellation-resistant provider") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
      timerOnly=new McpRunClock {
        def now: IO[java.time.Instant] = time.now
        def monotonic: IO[FiniteDuration] = time.monotonic
        def sleep(duration: FiniteDuration): IO[Unit] = if(duration==1.second) IO.never else time.sleep(duration)
      }
      llm <- model(_ => entered.complete(()).void *> IO.uncancelable(_ => release.get).as(finalReply("late")))
      _ <- runtime(tools,llm,auth,timerOnly).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        (for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"timer")
          _ <- entered.get
          _ <- time.advance(900.seconds)
          expired <- settled(runner,identity,catalog.instanceId,id)
          _ <- IO { assertEquals(expired.state,McpRunState.Expired); assertEquals(expired.events,Nil) }
        } yield ()).guarantee(release.complete(()).void)
      }}
    } yield ()
  }

  scenario("BG regression: disconnect cannot relabel Expired into a replay-observable Cancelled run") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.pure(finalReply("done")))
      _ <- runtime(tools,llm,auth,time).use { runner =>
        for {
          socket <- runner.connection(UUID.randomUUID()).allocated
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,socket._1,catalog.instanceId,id,"expire then disconnect")
          _ <- settled(runner,identity,catalog.instanceId,id)
          _ <- time.advance(600.seconds); _ <- runner.maintain
          cancelledExpired <- runner.cancel(identity,catalog.instanceId,id)
          _ <- IO(assertEquals(cancelledExpired.state,McpRunState.Expired))
          _ <- socket._2
          _ <- runner.connection(UUID.randomUUID()).use { connection => runner.start(identity,connection,catalog.instanceId,id,"expire then disconnect").attempt.map { result => assertEquals(code(result),"mcp-run-uncertain") } }
        } yield ()
      }
    } yield ()
  }

  scenario("BG regression: repeated authorization loss does not restart terminal retention") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.pure(finalReply("done")))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"retention under revocation")
          _ <- settled(runner,identity,catalog.instanceId,id)
          _ <- auth.revision(2L); _ <- runner.maintain
          _ <- time.advance(599.seconds); _ <- runner.maintain
          _ <- time.advance(1.second); _ <- runner.maintain
          _ <- auth.revision(1L)
          expired <- runner.read(identity,catalog.instanceId,id,0L,1)
          _ <- IO { assertEquals(expired.state,McpRunState.Expired); assertEquals(expired.events,Nil) }
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: complete and failed traces are reauthorized; ACL ABA and cookie expiry erase permanently") { runtime =>
    List(false,true).traverse_ { failed =>
      for {
        auth <- authorization; time <- clock; tools <- ordinaryTools
        llm <- model { request =>
          if(!failed) IO.pure(finalReply("private terminal response"))
          else if(request.hcursor.get[Vector[Json]]("messages").toOption.get.size==2) IO.pure(toolReply(List(("failed-trace","search",Json.obj())),None))
          else IO.raiseError(new RuntimeException("private exception / credential / prompt"))
        }
        _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
          for {
            catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
            _ <- runner.start(identity,connection,catalog.instanceId,id,"private")
            before <- settled(runner,identity,catalog.instanceId,id)
            _ <- IO {
              assertEquals(before.state,if(failed) McpRunState.Failed else McpRunState.Complete)
              assert(before.events.nonEmpty)
              assert(!frame(before).noSpaces.contains("private exception"))
            }
            _ <- auth.revision(3L)
            denied <- runner.read(identity,catalog.instanceId,id,0L,256).attempt
            _ <- IO(assertEquals(code(denied),"authorization-changed"))
            _ <- auth.revision(1L)
            after <- runner.read(identity,catalog.instanceId,id,0L,256)
            _ <- IO { assertEquals(after.state,McpRunState.AuthorizationLost); assertEquals(after.events,Nil) }
            _ <- auth.expired
            cookie <- runner.read(identity,catalog.instanceId,id,0L,1).attempt
            _ <- IO(assertEquals(code(cookie),"unauthorized"))
          } yield ()
        }}
      } yield ()
    }
  }

  scenario("BG: a failed caller lookup preserves the trace unless the credential was revoked; a failed snapshot verification always erases it") { runtime =>
    val defect=new IllegalStateException("synthetic verification defect")
    List[Throwable](defect,StorageFailure(StorageFailureClass.Unavailable,None,defect)).traverse_ { failure =>
      for {
        auth <- authorization; time <- clock; tools <- ordinaryTools
        verification <- Ref.of[IO,IO[Unit]](IO.unit)
        checked=new RunAuthorization {
          def capture(identity: Identity): IO[RunAuthority] = auth.capture(identity)
          def verify(authority: RunAuthority): IO[Identity] = verification.get.flatten *> auth.verify(authority)
        }
        llm <- model(_ => IO.pure(finalReply("private trace")))
        _ <- runtime(tools,llm,checked,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
          for {
            catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID()); another <- IO(UUID.randomUUID())
            _ <- runner.start(identity,connection,catalog.instanceId,id,"first")
            before <- settled(runner,identity,catalog.instanceId,id)
            _ <- auth.captureWait(IO.raiseError(failure))
            captureFailed <- runner.read(identity,catalog.instanceId,id,0L,1).attempt
            _ <- auth.captureWait(IO.unit)
            preserved <- runner.read(identity,catalog.instanceId,id,0L,1)
            _ <- runner.start(identity,connection,catalog.instanceId,another,"second")
            _ <- settled(runner,identity,catalog.instanceId,another)
            _ <- verification.set(IO.raiseError(failure))
            verifyFailed <- runner.read(identity,catalog.instanceId,id,0L,1).attempt
            _ <- verification.set(IO.unit)
            denied <- runner.read(identity,catalog.instanceId,id,0L,1)
            _ <- verification.set(IO.raiseError(failure)); _ <- runner.maintain; _ <- verification.set(IO.unit)
            swept <- runner.read(identity,catalog.instanceId,another,0L,1)
            _ <- IO {
              assert(captureFailed.left.exists(_ eq failure))
              assert(verifyFailed.left.exists(_ eq failure))
              assert(before.events.nonEmpty)
              assertEquals(preserved.events,before.events)
              List(denied,swept).foreach { result =>
                assertEquals(result.state,McpRunState.AuthorizationLost)
                assertEquals(result.events,Nil)
              }
            }
          } yield ()
        }}
      } yield ()
    }
  }

  scenario("BG: revocation erases all records for that credential only, after validating page bounds") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.pure(finalReply("retained")))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity)
          records <- List(identity,identity,otherCookie).traverse { caller => for {
            id <- IO(UUID.randomUUID())
            _ <- runner.start(caller,connection,catalog.instanceId,id,"private")
            _ <- settled(runner,caller,catalog.instanceId,id)
          } yield caller -> id }
          _ <- auth.enabled(false)
          invalid <- runner.read(identity,catalog.instanceId,records.head._2,-1L,1).attempt
          _ <- auth.enabled(true)
          intact <- runner.read(identity,catalog.instanceId,records.head._2,0L,1)
          _ <- auth.enabled(false)
          revoked <- runner.cancel(identity,catalog.instanceId,records.head._2).attempt
          _ <- auth.enabled(true)
          results <- records.traverse { case (caller,id) => runner.read(caller,catalog.instanceId,id,0L,1) }
          _ <- IO {
            assertEquals(code(invalid),"invalid")
            assert(intact.events.nonEmpty)
            assertEquals(code(revoked),"unauthorized")
            assert(results.init.forall(r => r.state==McpRunState.AuthorizationLost && r.events.isEmpty))
            assertEquals(results.last.state,McpRunState.Complete)
            assert(results.last.events.nonEmpty)
          }
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: stale authorization verification cannot return private trace after cancellation") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.pure(finalReply("must not escape")))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"fenced")
          _ <- settled(runner,identity,catalog.instanceId,id)
          entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
          _ <- auth.nextVerifyWait(entered,release)
          reading <- runner.read(identity,catalog.instanceId,id,0L,256).attempt.start
          _ <- entered.get
          _ <- runner.cancel(identity,catalog.instanceId,id)
          _ <- release.complete(())
          result <- reading.joinWithNever
          _ <- IO(assertEquals(code(result),"mcp-run-changed"))
          empty <- runner.read(identity,catalog.instanceId,id,0L,1)
          _ <- IO(assertEquals(empty.events,Nil))
        } yield ()
      }}
    } yield ()
  }

  scenario("BG regression: cancel verification racing normal completion still erases the newly terminal trace") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      providerEntered <- Deferred[IO,Unit]; providerRelease <- Deferred[IO,Unit]
      llm <- model(_ => providerEntered.complete(()).void *> providerRelease.get.as(finalReply("must be erased")))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"cancel race")
          _ <- providerEntered.get
          entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
          _ <- auth.nextVerifyWait(entered,release)
          cancelling <- runner.cancel(identity,catalog.instanceId,id).start
          _ <- entered.get; _ <- providerRelease.complete(())
          completed <- settled(runner,identity,catalog.instanceId,id)
          _ <- IO(assertEquals(completed.state,McpRunState.Complete))
          _ <- release.complete(())
          cancelled <- cancelling.joinWithNever
          _ <- IO { assertEquals(cancelled.state,McpRunState.Cancelled); assertEquals(cancelled.events,Nil) }
        } yield ()
      }}
    } yield ()
  }

  "BG regression: a queued follow-up may send its tool result only while the run is still authorized" in { (fixture: CatsFixture) =>
    fixture.run(Fixtures.scopedConfig.use { base =>
      val settings=base.copy(indexing=IndexingCapacity(1,1,2))
      List(false,true).traverse_ { revoke =>
        val source=UUID.randomUUID().toString
        for {
          auth <- authorization; time <- clock
          reading <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
          checking <- Deferred[IO,Unit]; checked <- Deferred[IO,Unit]
          arrivals <- Queue.unbounded[IO,Unit]
          sent <- Ref.of[IO,Vector[Boolean]](Vector.empty)
          tools=new McpRunTools {
            val definitions=List(McpRunToolDefinition("get_messages","synthetic read",schema,true))
            def invoke(access: McpRunAccess,name: String,arguments: Json,admission: ReadAdmission): IO[Json] =
              reading.complete(()) *> release.get *> access.fresh *> IO {
                admission.consume(McpRunJson.bytes(source).toLong)
                Json.obj("text"->Json.fromString(source))
              }
          }
          app: HttpApp[IO]=cats.data.Kleisli(_.as[String].flatMap { body =>
            sent.modify(prior => (prior :+ body.contains(source)) -> prior.isEmpty).map { first =>
              val reply=if(first) toolReply(List(("call","get_messages",Json.obj())),None) else finalReply("done")
              Response[IO](Status.Ok).withEntity(reply.noSpaces)
            }
          })
          graph=Main.servingGraph(ChroniclePlugin,settings,Client.fromHttpApp(app),ModelFixtures.declared(settings))
          script=new ModuleDef {
            make[QueuedMcpRun]
            make[McpRunTools].fromValue(tools)
            make[RunAuthorization].fromValue(auth)
            make[McpRunClock].fromValue(time)
            make[ModelMarks].from { (recorder: ModelRecorder) => new ModelMarks(recorder.embedding,purpose => recorder.annotation(purpose).map { call =>
              new AnnotationCall {
                def queued: IO[Unit] = call.queued *> arrivals.offer(())
                def started: IO[Unit] = call.started
                def left: IO[Unit] = call.left
                def ended(end: AnnotationCallEnd): IO[Unit] = call.ended(end)
              }
            }) }
          }
          _ <- ChronicleInjector().produceGet[QueuedMcpRun](graph.overriddenBy(script),Activation(World -> World.Real)).toCats[IO].use { run =>
            val runner=run.runner
            runner.connection(UUID.randomUUID()).use { connection => for {
              catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
              _ <- runner.start(identity,connection,catalog.instanceId,id,"synthetic request")
              _ <- arrivals.take *> reading.get
              _ <- run.admission.request(ModelWorkload.IndexAnnotation).use { _ =>
                release.complete(()) *> arrivals.take *> IO.whenA(revoke)(auth.revision(2L) *> auth.nextVerifyWait(checking,checked))
              }
              // Restore the fixture for observation only after the worker has sampled the revoked authority.
              _ <- IO.whenA(revoke)(checking.get *> auth.revision(1L) *> checked.complete(()).void)
              ended <- settled(runner,identity,catalog.instanceId,id)
              requests <- sent.get
              _ <- IO {
                if(revoke) {
                  assertEquals((ended.state,ended.failure.map(_.code),ended.events),(McpRunState.AuthorizationLost,Some("authorization-changed"),Nil))
                  assertEquals(requests,Vector(false))
                } else {
                  assertEquals(ended.state,McpRunState.Complete)
                  assertEquals(requests,Vector(false,true))
                }
              }
            } yield () }
          }
        } yield ()
      }
    }.timeout(caseBound))
  }

  scenario("BG: nested tool await rechecks authority; security failures abort instead of entering model context") { runtime =>
    for {
      auth <- authorization; time <- clock
      entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
      tools <- McpTestFixtures.tools { (access,_,_,admission) =>
        access.fresh *> entered.complete(()).void *> release.get *> access.fresh *> IO { admission.consume(8L); Json.obj("secret"->Json.True) }
      }
      llm <- model(_ => IO.pure(toolReply(List(("call","search",Json.obj())),None)))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"fresh nested")
          _ <- entered.get; _ <- auth.revision(2L); _ <- release.complete(())
          _ <- IO.sleep(20.millis)
          _ <- auth.revision(1L)
          after <- runner.read(identity,catalog.instanceId,id,0L,256)
          requests <- llm.requests.get
          _ <- IO {
            assertEquals(after.state,McpRunState.AuthorizationLost)
            assertEquals(after.events,Nil)
            assertEquals(requests.size,1)
          }
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: complete logical tool arguments/results/final text reconstruct exactly from escaped scalar-safe bounded pages") { runtime =>
    val payload="\"\\\n🙂"*7000
    val result=Json.obj("text"->Json.fromString(payload))
    val args=Json.obj("q"->Json.fromString("\"\\🙂"*1000))
    for {
      auth <- authorization; time <- clock
      tools <- McpTestFixtures.tools((access,_,_,admission) => access.fresh *> IO { admission.consume(64L); result })
      llm <- model { request => IO.pure {
        val messages=request.hcursor.get[Vector[Json]]("messages").toOption.get
        if(messages.size==2) toolReply(List(("parts","search",args)),None) else finalReply(payload)
      }}
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity); id <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,catalog.instanceId,id,"parts")
          _ <- settled(runner,identity,catalog.instanceId,id)
          all <- {
            def page(after: Long,acc: List[McpRunEvent]): IO[List[McpRunEvent]] = runner.read(identity,catalog.instanceId,id,after,2).flatMap { snapshot =>
              IO(assert(encoding.bytes(snapshot)<=McpRunLimits.pageBytes)) *>
                (if(snapshot.hasMore) { assert(snapshot.events.nonEmpty); page(snapshot.events.last.sequence,acc++snapshot.events) }
                 else IO.pure(acc++snapshot.events))
            }
            page(0L,Nil)
          }
          _ <- IO {
            val argumentParts=all.collect { case McpRunEvent(_,_,McpRunItem.ToolCall(_,_,i,n,part)) => (i,n,part) }
            val resultParts=all.collect { case McpRunEvent(_,_,McpRunItem.ToolResult(_,i,n,part)) => (i,n,part) }
            val responseParts=all.collect { case McpRunEvent(_,_,McpRunItem.Response(i,n,part)) => (i,n,part) }
            List(argumentParts,resultParts,responseParts).foreach { parts =>
              assertEquals(parts.map(_._1),parts.indices.toList)
              assert(parts.forall(_._2==parts.size))
              assert(parts.forall(p => java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(p._3)))
            }
            assertEquals(Wire.parse(argumentParts.map(_._3).mkString),args)
            assertEquals(Wire.parse(resultParts.map(_._3).mkString),result)
            assertEquals(responseParts.map(_._3).mkString,payload)
            assertEquals(all.map(_.sequence),all.indices.map(_.toLong+1).toList)
          }
          invalid <- List((-1L,1),(0L,0),(0L,257),(Long.MaxValue,1)).traverse { case (after,limit) => runner.read(identity,catalog.instanceId,id,after,limit).attempt }
          _ <- IO(assert(invalid.forall(result => code(result)=="invalid")))
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: current-incarnation eviction remains uncertain; owner and credential bindings cannot be substituted") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.pure(finalReply("done")))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity)
          ids <- IO(List.fill(McpRunLimits.terminalRecordsPerOwner+1)(UUID.randomUUID()))
          _ <- ids.traverse_(id => runner.start(identity,connection,catalog.instanceId,id,"bound").void *> settled(runner,identity,catalog.instanceId,id).void)
          evicted <- runner.start(identity,connection,catalog.instanceId,ids.head,"bound").attempt
          substituted <- List(otherCookie,otherOwner).traverse { caller =>
            (runner.read(caller,catalog.instanceId,ids.last,0L,1).attempt,runner.cancel(caller,catalog.instanceId,ids.last).attempt,runner.start(caller,connection,catalog.instanceId,ids.last,"bound").attempt).tupled
          }
          _ <- IO {
            assertEquals(code(evicted),"mcp-run-uncertain")
            assert(substituted.forall { case (read,cancel,start) => List(read,cancel,start).forall(result => code(result)=="mcp-run-uncertain") })
          }
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: admission-incarnation rotation preserves older active runs and their cancellation authority") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      entered <- Deferred[IO,Unit]
      llm <- model { request =>
        val prompt=request.hcursor.get[Vector[Json]]("messages").toOption.get(1).hcursor.get[String]("content").toOption.get
        if(prompt=="hold older incarnation") entered.complete(()).void *> IO.never else IO.pure(finalReply("done"))
      }
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          initial <- runner.catalog(identity); held <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,initial.instanceId,held,"hold older incarnation")
          _ <- entered.get
          _ <- (1 until McpRunLimits.maximumSeenRuns).toList.traverse_ { _ =>
            val id=UUID.randomUUID()
            runner.start(otherOwner,connection,initial.instanceId,id,"completed by b").void *> settled(runner,otherOwner,initial.instanceId,id).void
          }
          next <- runner.catalog(identity)
          old <- runner.start(identity,connection,initial.instanceId,held,"hold older incarnation")
          _ <- IO { assert(next.instanceId!=initial.instanceId); assert(old.state.active) }
          cancelled <- runner.cancel(identity,initial.instanceId,held)
          _ <- IO { assertEquals(cancelled.instanceId,initial.instanceId); assertEquals(cancelled.state,McpRunState.Cancelled); assertEquals(cancelled.events,Nil) }
          fresh <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,next.instanceId,fresh,"fresh by a")
          done <- settled(runner,identity,next.instanceId,fresh)
          _ <- IO(assertEquals(done.state,McpRunState.Complete))
        } yield ()
      }}
    } yield ()
  }

  scenario("BG: current-incarnation tombstones and rollover preserve uncertainty without permanent saturation") { runtime =>
    for {
      auth <- authorization; time <- clock; tools <- ordinaryTools
      llm <- model(_ => IO.pure(finalReply("done")))
      _ <- runtime(tools,llm,auth,time).use { runner => runner.connection(UUID.randomUUID()).use { connection =>
        for {
          catalog <- runner.catalog(identity)
          ids <- IO(List.fill(McpRunLimits.maximumSeenRuns)(UUID.randomUUID()))
          _ <- ids.traverse_ { id => runner.start(identity,connection,catalog.instanceId,id,"same").void *> settled(runner,identity,catalog.instanceId,id).void }
          next <- runner.catalog(identity)
          _ <- IO(assert(next.instanceId!=catalog.instanceId))
          known <- runner.start(identity,connection,catalog.instanceId,ids.last,"same")
          old <- runner.start(identity,connection,catalog.instanceId,ids.head,"same").attempt
          unknown <- runner.start(identity,connection,catalog.instanceId,UUID.randomUUID(),"same").attempt
          fresh <- IO(UUID.randomUUID())
          _ <- runner.start(identity,connection,next.instanceId,fresh,"new incarnation")
          complete <- settled(runner,identity,next.instanceId,fresh)
          _ <- IO {
            assertEquals(known.state,McpRunState.Complete)
            assertEquals(code(old),"mcp-run-uncertain")
            assertEquals(code(unknown),"mcp-run-uncertain")
            assertEquals(complete.state,McpRunState.Complete)
          }
        } yield ()
      }}
    } yield ()
  }
}

package chronicle

import io.circe.Json
import izumi.functional.bio.{Error2,F}
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

private[chronicle] trait McpRunService[F[+_,+_]] {
  import McpRunService.Failure
  def catalog(identity: Identity): F[Failure,McpRunCatalog]
  def connect(connectionId: UUID): F[DomainError,McpRunConnection]
  def disconnect(connection: McpRunConnection): F[Nothing,Unit]
  def start(identity: Identity,connection: McpRunConnection,instance: UUID,runId: UUID,prompt: String): F[Failure,McpRunSnapshot]
  def read(identity: Identity,instance: UUID,runId: UUID,afterSequence: Long,limit: Int): F[Failure,McpRunSnapshot]
  def cancel(identity: Identity,instance: UUID,runId: UUID): F[Failure,McpRunSnapshot]
  def maintain: F[Nothing,Unit]
  def eraseAll: F[Nothing,Unit]
}

private[chronicle] object McpRunService {
  type Failure = DomainError | StorageFailure | ponygirls.storage.StorageFailure

  trait Model[F[+_,+_]] {
    def metadata: McpRunModel
    def request(messages: Vector[Json],tools: List[McpRunToolDefinition]): Either[DomainError,Json]
    def complete(owner: String,request: Json,tools: List[McpRunToolDefinition],used: Set[String],beforeDispatch: F[Failure,Unit]): F[Failure,McpModelReply]
  }
  trait Tools[F[+_,+_]] {
    def definitions: List[McpRunToolDefinition]
    def invoke(fresh: () => F[Failure,Identity],call: McpModelCall,maximumSourceBytes: Long): F[Failure,Json]
  }
  trait Clock[F[+_,+_]] {
    def now: F[Nothing,Instant]
    def monotonic: F[Nothing,FiniteDuration]
    def sleep(duration: FiniteDuration): F[Nothing,Unit]
  }

  /** A signal hands cancellation to the run scope; it does not wait for a provider to stop. */
  trait Worker[F[+_,+_]] { def signal: F[Nothing,Unit] }
  trait Poll[F[+_,+_]] { def apply[E,A](task: F[E,A]): F[E,A] }
  enum Winner { case Work,Deadline }
  enum Exit[+A] { case Finished(result: A); case Cancelled }
  trait Workers[F[+_,+_]] {
    def protect[E,A](body: Poll[F] => F[E,A]): F[E,A]
    def supervise(work: F[Nothing,Unit]): F[Nothing,Worker[F]]
    def handoff(transition: F[Nothing,List[Worker[F]]]): F[Nothing,Unit]
    /** Waiting is interruptible. The winner and the loser's cancellation handle are adopted together, masked. */
    def race[E](work: F[E,Unit],deadline: F[Nothing,Unit])(adopt: (Winner,Exit[F[E,Unit]],Worker[F]) => F[E,Unit]): F[E,Unit]
  }
  /** Neither operation intercepts typed errors or cancellation. Only detached work and maintenance have no
    * caller to propagate a defect to; a failed check on the request path must retain its original cause. */
  trait Faults[F[+_,+_]] {
    def onDefect[E,A](task: F[E,A])(cleanup: => F[Nothing,Unit]): F[E,A]
    def recoverDefect[E](task: F[E,Unit])(recovery: => F[Nothing,Unit]): F[E,Unit]
  }

  final case class Binding(owner: String,credentialHash: String,promptDigest: String)
  final case class Entry[F[+_,+_]](binding: Binding,authority: RunAuthority,connection: UUID,generation: Long,state: McpRunState,started: FiniteDuration,terminalAt: Option[FiniteDuration],events: Vector[McpRunEvent],traceBytes: Long,lastSequence: Long,context: Vector[Json],failure: Option[McpRunFailure],fiber: Option[Worker[F]],terminalOrder: Long)
  final case class Registry[F[+_,+_]](instanceId: UUID,entries: Map[McpRunKey,Entry[F]],seen: Set[UUID],connections: Map[UUID,UUID],nextTerminalOrder: Long)
  trait State[F[+_,+_]] {
    def componentId: UUID
    def newInstanceId: F[Nothing,UUID]
    def connectionToken: F[Nothing,UUID]
    def get: F[Nothing,Registry[F]]
    /** A refusal leaves the registry unchanged. The callback must be pure and may run more than once. */
    def modify[E,A](change: Registry[F] => Either[E,(Registry[F],A)]): F[E,A]
  }

  // Existing codecs and Identity validators report a refusal by raising DomainError.
  def checked[A](body: => A): Either[DomainError,A] = try Right(body) catch { case refused: DomainError => Left(refused) }
  private def check(ok: Boolean,code: String,detail: String): Either[DomainError,Unit] = Either.cond(ok,(),DomainError(code,detail))
  private def uncertain: DomainError = DomainError("mcp-run-uncertain","run is unknown or no longer retained; original execution cannot be determined")
  private val partEnvelopeReserveBytes = 1024

  final class Impl[F[+_,+_]: Error2](tools: Tools[F],model: Model[F],authorization: McpRunAuthorization[F],clock: Clock[F],
      encoding: McpRunPageEncoding,registry: State[F],workers: Workers[F],faults: Faults[F]) extends McpRunService[F] {
    private val definitions=tools.definitions

    /** instanceId identifies the current admission registry incarnation, not the process lifetime. */
    def catalog(identity: Identity): F[Failure,McpRunCatalog] = authorization.capture(identity) *>
      registry.get.map(state => McpRunCatalog(state.instanceId,model.metadata,definitions))

    def connect(connectionId: UUID): F[DomainError,McpRunConnection] = registry.connectionToken.flatMap { token =>
      registry.modify { state => for {
        _ <- check(!state.connections.contains(connectionId),"conflict","connection ID already registered")
        _ <- check(state.connections.size<McpRunLimits.maximumConnections,"mcp-capacity","connection capacity reached")
      } yield state.copy(connections=state.connections.updated(connectionId,token)) -> new McpRunConnection(registry.componentId,connectionId,token) }
    }

    private def bound(entry: Entry[F],identity: Identity): Either[DomainError,Unit] =
      check(entry.binding.owner==identity.user.id && entry.binding.credentialHash==identity.credentialHash,"mcp-run-uncertain","run is unavailable for this credential")

    private def admit(state: Registry[F],key: McpRunKey,identity: Identity,connection: McpRunConnection,candidateInstance: UUID,entry: Entry[F]): Either[DomainError,(Registry[F],Boolean)] = {
      val connected=connection.instanceId==registry.componentId && state.connections.get(connection.connectionId).contains(connection.token)
      if(!connected) Left(DomainError("mcp-disconnected","starting connection is closed"))
      else state.entries.get(key) match {
        case Some(existing) => for {
          _ <- bound(existing,identity)
          _ <- check(existing.binding==entry.binding,"conflict","run ID is bound to a different prompt")
          _ <- Either.cond(existing.state!=McpRunState.Expired,(),uncertain)
        } yield state -> false
        case None if key.instanceId!=state.instanceId || state.seen.contains(key.runId) => Left(uncertain)
        case None => for {
          _ <- check(!state.entries.values.exists(e => e.binding.owner==identity.user.id && e.state.active),"mcp-active-run","owner already has an active run")
          seen=state.seen+key.runId
          rotate=seen.size>=McpRunLimits.maximumSeenRuns
          _ <- check(!rotate || (candidateInstance!=state.instanceId && !state.entries.keys.exists(_.instanceId==candidateInstance)),"mcp-instance-invariant","instance generator did not return a fresh UUID")
        } yield trim(state.copy(instanceId=if(rotate) candidateInstance else state.instanceId,entries=state.entries.updated(key,entry),seen=if(rotate) Set.empty else seen)) -> true
      }
    }

    def start(identity: Identity,connection: McpRunConnection,instance: UUID,runId: UUID,prompt: String): F[Failure,McpRunSnapshot] = workers.protect { poll =>
      for {
        _ <- F.fromEither(checked(McpRunJson.scalar(prompt,"invalid")))
        _ <- F.ifThenFail(prompt.trim.isEmpty || McpRunJson.bytes(prompt)>McpRunLimits.maximumPromptBytes)(DomainError("invalid","invalid prompt size"))
        _ <- F.ifThenFail(!definitions.forall(_.readOnly))(DomainError("mcp-approval-required","write-capable catalog requires explicit approval and is unavailable"))
        authority <- poll(authorization.capture(identity))
        candidateInstance <- registry.newInstanceId
        key = McpRunKey(instance,runId)
        now <- clock.monotonic
        wall <- clock.now
        binding = Binding(identity.user.id,identity.credentialHash,Wire.hash(prompt))
        messages = Vector(Json.obj("role"->Json.fromString("system"),"content"->Json.fromString(McpToolModelCodec.system)),Json.obj("role"->Json.fromString("user"),"content"->Json.fromString(prompt)))
        _ <- F.fromEither(model.request(messages,definitions))
        entry = Entry[F](binding,authority,connection.token,0L,McpRunState.Queued,now,None,Vector.empty,0L,0L,messages,None,None,0L)
        admitted <- registry.modify(state => admit(state,key,identity,connection,candidateInstance,entry))
        _ <- if(admitted) launch(key,entry.generation) else F.unit
        result <- observed(identity,key,0L,1,wall)
      } yield result
    }

    private def launch(key: McpRunKey,generation: Long): F[Nothing,Unit] = for {
      fiber <- workers.supervise(faults.recoverDefect(execute(key,generation))(failed(key,generation,"mcp-test-failed"))
        .catchAll(error => fail(key,generation,error)))
      keep <- registry.modify { state => Right(state.entries.get(key) match {
        case Some(entry) if entry.generation==generation && entry.state.active => state.copy(entries=state.entries.updated(key,entry.copy(fiber=Some(fiber)))) -> true
        case _ => state -> false
      }) }
      _ <- if(keep) F.unit else fiber.signal
    } yield ()

    private def trim(state: Registry[F]): Registry[F] = {
      val excess=state.entries.toList.filterNot(_._2.state.active).groupBy(_._2.binding.owner).values.flatMap { records =>
        records.sortBy(_._2.terminalOrder).dropRight(McpRunLimits.terminalRecordsPerOwner).map(_._1)
      }.toSet
      state.copy(entries=state.entries -- excess)
    }

    private def execute(key: McpRunKey,generation: Long): F[Failure,Unit] = {
      val work=guard(key,generation) *> update(key,generation)(entry => Right(entry.copy(state=McpRunState.Running))) *> rounds(key,generation,0,0,Set.empty)
      def finish(outcome: Exit[F[Failure,Unit]]): F[Failure,Unit] = outcome match {
        case Exit.Finished(result) => result
        case Exit.Cancelled => erase(key,generation,McpRunState.Cancelled,None)
      }
      for {
        entry <- current(key,generation)
        now <- clock.monotonic
        remaining=(McpRunLimits.deadlineSeconds.seconds-(now-entry.started)).max(Duration.Zero)
        _ <- workers.race(work,clock.sleep(remaining)) { (winner,outcome,loser) => winner match {
          case Winner.Work => loser.signal *> finish(outcome)
          case Winner.Deadline => finish(outcome) *> expire(key,generation) *> loser.signal
        }}
      } yield ()
    }

    private def expire(key: McpRunKey,generation: Long): F[Nothing,Unit] =
      erase(key,generation,McpRunState.Expired,Some(McpRunFailure("mcp-deadline","whole-run deadline exceeded; provider processing and cost remain unknown")))

    private def rounds(key: McpRunKey,generation: Long,round: Int,callCount: Int,callIds: Set[String]): F[Failure,Unit] = for {
      _ <- F.ifThenFail(round>=McpRunLimits.maximumRounds)(DomainError("mcp-round-limit","model round limit exceeded"))
      _ <- guard(key,generation)
      entry <- current(key,generation)
      request <- F.fromEither(model.request(entry.context,definitions))
      reply <- model.complete(entry.binding.owner,request,definitions,callIds,guard(key,generation).void)
      _ <- guard(key,generation)
      _ <- F.fromEither(checked(McpToolModelCodec.fresh(reply,callIds)))
      _ <- F.ifThenFail(callCount+reply.calls.size>McpRunLimits.maximumToolCalls)(DomainError("mcp-call-limit","tool call limit exceeded"))
      _ <- F.ifThenFail(reply.calls.nonEmpty && round+1>=McpRunLimits.maximumRounds)(DomainError("mcp-round-limit","no model round remains for tool results"))
      _ <- appendContext(key,generation,reply.assistant)
      _ <- reply.response match {
        case Some(text) => capture(key,generation,text,(part,index,count) => McpRunItem.Response(index,count,part)) *>
          terminate(key,generation,McpRunState.Complete,None,erase=false)
        case None if reply.calls.isEmpty => F.fail(DomainError("model-output","empty tool reply"))
        case None => F.traverse_(reply.calls)(call => invoke(key,generation,call)) *>
          rounds(key,generation,round+1,callCount+reply.calls.size,callIds ++ reply.calls.map(_.id))
      }
    } yield ()

    private def invoke(key: McpRunKey,generation: Long,call: McpModelCall): F[Failure,Unit] = for {
      _ <- guard(key,generation)
      definition <- F.fromOption(DomainError("model-output/unknown-tool","unknown function"))(definitions.find(_.name==call.name))
      _ <- F.ifThenFail(!definition.readOnly)(DomainError("mcp-approval-required","write-capable tool requires explicit approval and is unavailable"))
      _ <- F.ifThenFail(!call.arguments.isObject)(DomainError("model-output","function arguments must be an object"))
      _ <- F.fromEither(checked(McpRunJson.check(call.arguments,McpRunLimits.maximumArgumentBytes,"model-output")))
      _ <- capture(key,generation,call.arguments.noSpaces,(part,index,count) => McpRunItem.ToolCall(call.id,call.name,index,count,part))
      result <- tools.invoke(() => guard(key,generation),call,McpRunLimits.maximumSourceBytes.toLong)
      _ <- guard(key,generation)
      _ <- F.fromEither(checked(McpRunJson.check(result,McpRunLimits.maximumResultBytes,"mcp-result-limit")))
      content <- F.fromEither(checked(McpPresentation.modelContent(call.arguments,result)))
      _ <- appendContext(key,generation,Json.obj("role"->Json.fromString("tool"),"tool_call_id"->Json.fromString(call.id),"content"->Json.fromString(content)))
      _ <- capture(key,generation,result.noSpaces,(part,index,count) => McpRunItem.ToolResult(call.id,index,count,part))
    } yield ()

    private def active(state: Registry[F],key: McpRunKey,generation: Long): Either[DomainError,Entry[F]] = for {
      entry <- state.entries.get(key).toRight(uncertain)
      _ <- check(entry.generation==generation && entry.state.active,"mcp-stopped","run is no longer active")
    } yield entry
    private def current(key: McpRunKey,generation: Long): F[DomainError,Entry[F]] = registry.get.flatMap(state => F.fromEither(active(state,key,generation)))
    private def update(key: McpRunKey,generation: Long)(change: Entry[F] => Either[DomainError,Entry[F]]): F[DomainError,Unit] =
      registry.modify { state => active(state,key,generation).flatMap(change).map(next => state.copy(entries=state.entries.updated(key,next)) -> ()) }

    private def guard(key: McpRunKey,generation: Long): F[Failure,Identity] = for {
      entry <- current(key,generation)
      identity <- authorization.verify(entry.authority)(lost(key,generation))
      latest <- current(key,generation)
      now <- clock.monotonic
      _ <- if(now-latest.started<McpRunLimits.deadlineSeconds.seconds) F.unit
        else expire(key,generation) *> F.fail(DomainError("mcp-deadline","whole-run deadline exceeded"))
    } yield identity

    private def appendContext(key: McpRunKey,generation: Long,message: Json): F[Failure,Unit] = guard(key,generation) *> update(key,generation) { entry =>
      val context=entry.context :+ message
      model.request(context,definitions).map(_ => entry.copy(context=context))
    }

    private def failed(key: McpRunKey,generation: Long,code: String): F[Nothing,Unit] =
      terminate(key,generation,McpRunState.Failed,Some(McpRunFailure(code,"one-shot test failed; no automatic retry was performed")),erase=false)
    private def fail(key: McpRunKey,generation: Long,error: Failure): F[Nothing,Unit] = error match {
      case refused: DomainError if McpRunAuthorization.revoked(refused) => lost(key,generation)
      case refused: DomainError =>
        val codes=Set("model-http","model-output","model-output/truncated","model-output/refusal","model-output/unknown-tool","model-timeout","mcp-context-limit","mcp-result-limit","mcp-round-limit","mcp-call-limit","mcp-trace-limit","mcp-page-invariant","mcp-approval-required","read-budget","invalid","not-found","deadline","indexed-view-retired","indexed-view-disabled")
        failed(key,generation,if(codes.contains(refused.code)) refused.code else "mcp-tool-failed")
      case _ => failed(key,generation,"mcp-test-failed")
    }

    private def lost(key: McpRunKey,generation: Long): F[Nothing,Unit] =
      erase(key,generation,McpRunState.AuthorizationLost,Some(McpRunFailure("authorization-changed","authorization is no longer current")))
    private def erase(key: McpRunKey,generation: Long,state: McpRunState,reason: Option[McpRunFailure]): F[Nothing,Unit] =
      terminate(key,generation,state,reason,erase=true)
    private def terminate(key: McpRunKey,generation: Long,state: McpRunState,failure: Option[McpRunFailure],erase: Boolean): F[Nothing,Unit] = workers.handoff(clock.monotonic.flatMap { now =>
      registry.modify { registry => Right(registry.entries.get(key) match {
        case Some(entry) if entry.generation==generation && entry.state!=McpRunState.Expired && (entry.state.active || (erase && entry.state!=state)) =>
          val order=Math.addExact(registry.nextTerminalOrder,1L)
          val next=entry.copy[F](generation=if(erase) entry.generation+1 else entry.generation,state=state,terminalAt=Some(now),events=if(erase) Vector.empty else entry.events,traceBytes=if(erase) 0L else entry.traceBytes,context=Vector.empty,failure=failure,fiber=None,terminalOrder=order)
          trim(registry.copy(entries=registry.entries.updated(key,next),nextTerminalOrder=order)) -> (if(erase) entry.fiber.toList else Nil)
        case _ => registry -> Nil
      }) }
    })

    private def snapshot(key: McpRunKey,entry: Entry[F],wall: Instant,events: List[McpRunEvent],hasMore: Boolean): McpRunSnapshot =
      McpRunSnapshot(key.instanceId,key.runId,entry.state,wall,events,entry.lastSequence,hasMore,entry.failure)

    private def capture(key: McpRunKey,generation: Long,text: String,item: (String,Int,Int) => McpRunItem): F[Failure,Unit] = for {
      _ <- guard(key,generation)
      wall <- clock.now
      _ <- F.fromEither(checked(McpRunJson.scalar(text,"mcp-trace-limit")))
      _ <- update(key,generation)(entry => checked(appendEvents(key,entry,wall,text,item)))
    } yield ()

    private def appendEvents(key: McpRunKey,entry: Entry[F],wall: Instant,text: String,item: (String,Int,Int) => McpRunItem): Entry[F] = {
      val boundaries=Vector.newBuilder[Int]
      boundaries += 0
      var index=0
      while(index<text.length) { index+=Character.charCount(text.codePointAt(index)); boundaries += index }
      val points=boundaries.result()
      val parts=Vector.newBuilder[String]
      var start=0
      var partCount=0
      while(start<points.size-1 || (text.isEmpty && start==0)) {
        partCount+=1
        Check(entry.events.size+partCount<=McpRunLimits.maximumEvents,"mcp-trace-limit","event count limit exceeded")
        var low=start+1
        var high=points.size-1
        var admitted=start
        if(text.isEmpty) { parts += ""; start=1 }
        else {
          while(low<=high) {
            val mid=low+(high-low)/2
            val event=McpRunEvent(Long.MaxValue,wall,item(text.substring(points(start),points(mid)),Int.MaxValue,Int.MaxValue))
            val size=encoding.bytes(snapshot(key,entry,wall,List(event),true))
            Check(size>=0,"mcp-page-invariant","negative frame size")
            if(size<=McpRunLimits.pageBytes-partEnvelopeReserveBytes) { admitted=mid; low=mid+1 }
            else high=mid-1
          }
          Check(admitted>start,"mcp-page-invariant","a Unicode scalar cannot fit in an event page")
          parts += text.substring(points(start),points(admitted))
          start=admitted
        }
      }
      val values=parts.result()
      val events=values.zipWithIndex.map { case (part,i) => McpRunEvent(entry.lastSequence+i+1,wall,item(part,i,values.size)) }
      Check(entry.events.size+events.size<=McpRunLimits.maximumEvents,"mcp-trace-limit","event count limit exceeded")
      val bytes=events.foldLeft(0L) { (total,event) =>
        val size=encoding.bytes(snapshot(key,entry,wall,List(event),false))
        Check(size>=0 && size<=McpRunLimits.pageBytes,"mcp-page-invariant","event envelope exceeds page limit")
        Math.addExact(total,size)
      }
      Check(bytes<=McpRunLimits.maximumTraceBytes-entry.traceBytes,"mcp-trace-limit","trace byte limit exceeded")
      entry.copy(events=entry.events ++ events,traceBytes=entry.traceBytes+bytes,lastSequence=entry.lastSequence+events.size)
    }

    def disconnect(connection: McpRunConnection): F[Nothing,Unit] = workers.handoff(clock.monotonic.flatMap { now =>
      registry.modify { state =>
        val matches=state.entries.filter { case (_,entry) => entry.connection==connection.token && (entry.state.active || entry.state==McpRunState.Complete || entry.state==McpRunState.Failed) }
        val entries=state.entries ++ matches.toList.zipWithIndex.map { case ((id,entry),index) => id -> entry.copy[F](generation=entry.generation+1,state=McpRunState.Cancelled,terminalAt=Some(now),events=Vector.empty,traceBytes=0L,context=Vector.empty,failure=None,fiber=None,terminalOrder=Math.addExact(state.nextTerminalOrder,index.toLong+1)) }
        Right(trim(state.copy(entries=entries,nextTerminalOrder=Math.addExact(state.nextTerminalOrder,matches.size.toLong),connections=state.connections.filterNot { case (id,token) => id==connection.connectionId && token==connection.token })) -> matches.values.flatMap(_.fiber).toList)
      }
    })

    private def freshReader(identity: Identity): F[Failure,Unit] = authorization.capture(identity).void.catchAll { error =>
      val eraseCredential=error match {
        case refused: DomainError if McpRunAuthorization.revoked(refused) => registry.get.flatMap { state =>
          F.traverse_(state.entries.toList.filter { case (_,entry) => entry.binding.owner==identity.user.id && entry.binding.credentialHash==identity.credentialHash }) {
            case (id,entry) => lost(id,entry.generation)
          }
        }
        case _ => F.unit
      }
      eraseCredential *> F.fail(error)
    }

    def read(identity: Identity,instance: UUID,runId: UUID,afterSequence: Long,limit: Int): F[Failure,McpRunSnapshot] = for {
      _ <- F.ifThenFail(afterSequence<0 || limit<1 || limit>McpRunLimits.maximumReadEvents)(DomainError("invalid","invalid event page bounds"))
      _ <- freshReader(identity)
      wall <- clock.now
      result <- observed(identity,McpRunKey(instance,runId),afterSequence,limit,wall)
    } yield result

    private def authorized(identity: Identity,key: McpRunKey): F[Failure,Entry[F]] = for {
      state <- registry.get
      entry <- F.fromOption(uncertain)(state.entries.get(key))
      _ <- F.fromEither(bound(entry,identity))
      _ <- authorization.verify(entry.authority)(lost(key,entry.generation))
    } yield entry

    private def observed(identity: Identity,key: McpRunKey,afterSequence: Long,limit: Int,wall: Instant): F[Failure,McpRunSnapshot] = for {
      entry <- authorized(identity,key)
      state <- registry.get
      result <- F.fromEither(for {
        latest <- state.entries.get(key).toRight(uncertain)
        _ <- bound(latest,identity)
        _ <- check(latest.generation==entry.generation,"mcp-run-changed","run changed while authorization was checked; read again")
        _ <- check(afterSequence<=latest.lastSequence,"invalid","event cursor is in the future")
        page <- checked(encodePage(key,latest,afterSequence,limit,wall))
      } yield page)
    } yield result

    private def encodePage(key: McpRunKey,latest: Entry[F],afterSequence: Long,limit: Int,wall: Instant): McpRunSnapshot = {
      val candidates=latest.events.filter(_.sequence>afterSequence)
      var page=List.empty[McpRunEvent]
      var count=0
      var fits=true
      while(count<candidates.size && count<limit && fits) {
        val next=page :+ candidates(count)
        val bytes=encoding.bytes(snapshot(key,latest,wall,next,count+1<candidates.size))
        Check(bytes>=0,"mcp-page-invariant","negative frame size")
        if(bytes<=McpRunLimits.pageBytes) { page=next; count+=1 }
        else fits=false
      }
      Check(candidates.isEmpty || page.nonEmpty,"mcp-page-invariant","first event cannot fit in a page")
      val result=snapshot(key,latest,wall,page,count<candidates.size)
      val bytes=encoding.bytes(result)
      Check(bytes>=0 && bytes<=McpRunLimits.pageBytes,"mcp-page-invariant","snapshot envelope exceeds page limit")
      result
    }

    def cancel(identity: Identity,instance: UUID,runId: UUID): F[Failure,McpRunSnapshot] = {
      val key=McpRunKey(instance,runId)
      for {
        _ <- freshReader(identity)
        entry <- authorized(identity,key)
        _ <- erase(key,entry.generation,McpRunState.Cancelled,None)
        wall <- clock.now
        result <- observed(identity,key,0L,1,wall)
      } yield result
    }

    def maintain: F[Nothing,Unit] = for {
      now <- clock.monotonic
      entries <- registry.get.map(_.entries.toList)
      _ <- F.traverse_(entries) { case (id,entry) =>
        if(entry.state==McpRunState.Expired) F.unit
        else if(entry.terminalAt.exists(time => now-time>=McpRunLimits.retentionSeconds.seconds))
          erase(id,entry.generation,McpRunState.Expired,Some(McpRunFailure("mcp-expired","run retention expired; original execution cannot be determined")))
        else if(entry.state.active && now-entry.started>=McpRunLimits.deadlineSeconds.seconds) expire(id,entry.generation)
        else authorization.retain(entry.authority)(lost(id,entry.generation))
      }
    } yield ()

    def eraseAll: F[Nothing,Unit] = workers.handoff(registry.modify { state =>
      Right(Registry[F](registry.componentId,Map.empty,Set.empty,Map.empty,0L) -> state.entries.values.toList.flatMap(_.fiber))
    })
  }
}

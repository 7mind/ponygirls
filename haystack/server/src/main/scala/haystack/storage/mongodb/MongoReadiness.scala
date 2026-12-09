package haystack.storage.mongodb

import cats.effect.IO
import haystack.MongoConfig
import ponygirls.mongodb.{MongoFailure,MongoLimits,MongoStore}
import ponygirls.runtime.{DatabaseWait,RuntimeFailure,StartFailure}
import scala.concurrent.duration.*

private[haystack] object MongoReadiness {
  val known:StartFailure.Known={case failure:MongoFailure=>(failure.code,failure.code)}
  private val Application="haystack-readiness"
  private val Unavailable="store-unavailable"
  private val TimedOut="database-wait-timeout"

  /** A read-only probe on the primary, using connections distinct from the service's. It need not find a layout. */
  def await(config:MongoConfig,report:String=>Unit):IO[Unit]=IO.monotonic.flatMap { started=>
    val deadline=started+config.startWait
    def loop(waited:Boolean):IO[Unit]=IO.monotonic.flatMap { now=>
      val left=deadline-now
      if(left<DatabaseWait.minimumAttempt) IO.sleep(left.max(Duration.Zero)) *> IO.raiseError(RuntimeFailure(TimedOut))
      else {
        val limits=MongoLimits.production
        val attempt=limits.selection.min(left.toMillis.millis)
        val probe=MongoStore.resource(config.endpoint,limits.copy(connect=limits.connect.min(attempt),selection=attempt),Application)
          .use(store=>IO.interruptibleMany(store.direct.prepared)).void
          .timeoutTo(attempt,IO.raiseError(RuntimeFailure(Unavailable)))
        probe.attempt.flatMap {
          case Right(_)=>IO.whenA(waited)(IO.monotonic.flatMap(ready=>IO(report(s"database-wait ready seconds=${(ready-started).toSeconds}"))))
          case Left(error) if StartFailure.classify(error,known).code==Unavailable=>
            IO.unlessA(waited)(IO(report("database-wait code="+Unavailable))) *> IO.monotonic.flatMap(after=>
              IO.sleep(DatabaseWait.interval.min((deadline-after).max(Duration.Zero))) *> loop(true))
          case Left(error)=>IO.raiseError(error)
        }
      }
    }
    loop(false)
  }
}

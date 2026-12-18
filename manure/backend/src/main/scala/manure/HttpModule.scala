package manure

import cats.effect.IO
import distage.{ModuleDef,TagKK}
import ponygirls.runtime.CheckedIO

private[manure] object HttpModule extends ModuleDef:
  include(logic[CheckedIO])
  make[RequestWindows[CheckedIO]].from[Throttle]
  make[Identity => Either[DomainError,Unit]].from { (auth: Auth) => (identity: Identity) =>
    try Right(auth.human(identity)) catch case refused: DomainError => Left(refused)
  }
  make[Http]

  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[RequestAccess[F]].from[RequestAccess.Impl[F]]
    make[ManagementRequests[F]].from[ManagementRequests.Impl[F]]
    make[AccountRequests[F]].from[AccountRequests.Impl[F]]
    make[ContentRequests[F]].from[ContentRequests.Impl[F]]
  }

/** The atomic clock-and-counter step. No state is changed by constructing a request or its effect. */
private final class Throttle(config: Config,clock: DomainClock) extends RequestWindows[CheckedIO]:
  private val windowSeconds = 60
  private val entries = scala.collection.mutable.Map.empty[String,(Double,Int)]
  def take(key: String,limit: Int): CheckedIO[DomainError,Unit] = IO { synchronized {
    val now = clock.now
    entries.filterInPlace((_,value) => now-value._1 < windowSeconds)
    entries.get(key) match
      case Some((start,count)) if count < limit => entries.update(key,(start,count+1)); Right(())
      case None if entries.size < config.rateMapMaxEntries => entries.update(key,(now,1)); Right(())
      case _ => Left(DomainError("rate-limited"))
  }}

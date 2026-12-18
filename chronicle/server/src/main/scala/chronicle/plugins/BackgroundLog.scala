package chronicle.plugins

import cats.effect.IO
import distage.ModuleDef
import izumi.functional.bio.SyncSafe2
import logstage.{IzLogger,LogIO2}
import ponygirls.runtime.CheckedIO

private[chronicle] object BackgroundLog extends ModuleDef {
  make[LogIO2[CheckedIO]].from((logger: IzLogger) => apply(logger))

  def apply(logger: IzLogger): LogIO2[CheckedIO] = {
    given SyncSafe2[CheckedIO] with {
      def syncSafe[A](action: => A): CheckedIO[Nothing,A] = IO(Right(action))
    }
    LogIO2.fromLogger[CheckedIO](logger)
  }
}

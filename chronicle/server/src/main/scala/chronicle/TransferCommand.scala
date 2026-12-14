package chronicle

import cats.effect.{ExitCode, IO}

/** The offline `migrate-store` command. It starts as a refusal of every invocation; the next commits build it. */
private[chronicle] object TransferCommand {
  def run(args: List[String]): IO[ExitCode] = IO.blocking(System.err.println("chronicle migrate-store: not available")).as(ExitCode(2))
}

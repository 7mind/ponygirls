package chronicle

import chronicle.api.Scope
import izumi.functional.bio.{Error2,F}

/** `fresh` is repeatable, not the result of the first check. A successful snapshot is delivered only after a
  * second check; a refused snapshot keeps its own refusal. Whoami and MCP presentation use `fresh` without
  * imposing a new scope requirement. */
final case class ReadAccess[F[+_,+_]](fresh: F[ArchiveFailure,Identity],budget: ReadBudget) {
  def identity(using Error2[F]): F[ArchiveFailure,Identity] = fresh.flatMap { i =>
    F.fromEither(ArchiveCheck(i.requireScope(Scope.Read))).as(i)
  }
  def snapshot[A](read: Identity => F[ArchiveFailure,A])(using Error2[F]): F[ArchiveFailure,A] =
    identity.flatMap(read).flatMap(answer => identity.as(answer))
}

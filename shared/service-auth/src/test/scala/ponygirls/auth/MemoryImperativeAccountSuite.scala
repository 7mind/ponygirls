package ponygirls.auth

import distage.StandardAxis.Repo
import org.scalatest.Assertions.{assert, fail}

final class MemoryImperativeAccountSuite extends ImperativeAccountContract(Repo.Dummy, SessionSource.Accounts)

private[auth] final class MemoryImperativeFixture extends ImperativeFixture {
  def withBackend(body: ImperativeBackend => Unit): Unit = {
    val users = new MemoryImperativeUsers
    val accounts = new MemoryAccounts
    body(new ImperativeBackend {
      private var open = false
      def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A = {
        // A real backend has one connection: the contract must never open a transaction inside another.
        assert(!open, "nested transaction")
        open = true
        try accounts.transaction(users.transaction(work(users, accounts)))
        finally open = false
      }
    })
  }
}

/** The imperative-account contract once more, over the public parts of the in-memory rows ([[MemoryAccountRows]], the
  * facade for a caller's unit): the contract's sessions pass every call on to the library's own sessions of the
  * rows' store, and the core is that store's over a caller's sessions. */
final class MemoryImperativeOverLibrarySessionsSuite extends ImperativeAccountContract(Repo.Dummy, SessionSource.Library)

private[auth] final class MemoryLibraryFixture extends ImperativeFixture {
  private var rows = Option.empty[MemoryAccountRows]
  override def library: Option[LibraryParts] = Some(LibraryParts.over(rows.getOrElse(fail("no backend")).store(fingerprints => fingerprints, AccountRules.standard, AccountEffects.none)))
  def withBackend(body: ImperativeBackend => Unit): Unit = {
    val memory = new MemoryAccountRows
    rows = Some(memory)
    body(new ImperativeBackend {
      private var open = false
      def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A = {
        assert(!open, "nested transaction")
        open = true
        try memory.unit(work(memory.imperativeUsers, memory.accounts))
        finally open = false
      }
    })
  }
}

package ponygirls.auth

final class MemoryImperativeAccountSuite extends ImperativeAccountContract {
  protected def withBackend(body: ImperativeBackend => Unit): Unit = {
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

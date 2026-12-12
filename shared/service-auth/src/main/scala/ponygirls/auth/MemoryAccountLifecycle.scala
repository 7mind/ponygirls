package ponygirls.auth

object MemoryAccountLifecycle {
  /** Counts stored accounts, regardless of status, in the caller's memory unit. */
  def imperativeAccountsSealedByAnotherKey(rows: MemoryAccountRows, keyId: String): Int =
    rows.imperativeUsers.users.count(_.totp.keyId != keyId)
}

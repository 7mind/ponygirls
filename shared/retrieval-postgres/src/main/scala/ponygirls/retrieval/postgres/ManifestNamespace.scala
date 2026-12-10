package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.retrieval.RetrievalChecks

object ManifestNamespace {
  /** After schema initialization and before serving, bind an empty profileless Manifest namespace (or verify its
    * existing marker) without creating a source. Concurrent starts use the marker's unique key and a fresh snapshot
    * after any wait. The caller owns the READ COMMITTED transaction. */
  def bind(c: Connection,index: PostgresRetrieval): Unit = {
    RetrievalChecks(index.isManifest && index.profile.isEmpty,"config","startup binding requires a profileless Manifest namespace")
    RetrievalChecks(!c.getAutoCommit && c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,
      "config","startup binding requires a read-committed caller transaction")
    index.bindRule(c)
  }
}

package manure

import java.sql.Connection
import ponygirls.auth.{AccountEffects,AccountRules,AccountSql,ImperativeAccountSql,SharedAccountStorage}

/** [[AuthTxn]] on PostgreSQL: [[StoreAuthTxn]] over the account library's store of the transaction's connection (the
  * shared tables, under the standard rules), with the schema of those tables as its start-up, the artifacts' table as
  * the creators' history and the edits' table as the authors'. */
private[manure] object PostgresAuthTxn:
  def apply(c: Connection): AuthTxn = new StoreAuthTxn(
    SharedAccountStorage.store(c,fingerprints => fingerprints,AccountRules.standard,AccountEffects.none),
    () => { AccountSql.initialize(c); ImperativeAccountSql.initialize(c) },
    username => Jdbc.rows(c,"SELECT EXISTS(SELECT 1 FROM manure.artifacts WHERE created_by_user=?)",Exact.utf8(username))(_.getBoolean(1)).head,
    username => Jdbc.rows(c,"SELECT EXISTS(SELECT 1 FROM manure.artifact_edits WHERE author=?)",Exact.utf8(username))(_.getBoolean(1)).head)

/** [[AuthReads]] on PostgreSQL, for the view of a unit of work that only reads: the reads of the account library's
  * store of the transaction's connection, which send the statements they sent inside [[PostgresAuthTxn]], and no call
  * that writes. `reconciled` is the one read of the fingerprints that the reconciliation begins with. */
private[manure] object PostgresAuthReads:
  def apply(c: Connection): AuthReads =
    new StoreAuthReads(SharedAccountStorage.store(c,fingerprints => fingerprints,AccountRules.standard,AccountEffects.none))

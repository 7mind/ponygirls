package haystack.storage.postgres

import cats.effect.IO
import haystack.domain.{Fault,ItemKey,OperationDigest,QualifiedId}
import haystack.storage.{Retirement,StoreStanding,TransferRefusal,TransferRefused}
import java.sql.{Connection,PreparedStatement}
import ponygirls.auth.AccountExportSql
import ponygirls.retrieval.postgres.{PostgresRetrieval, RetrievalTables}
import java.time.temporal.ChronoUnit
import java.util.Locale
import ponygirls.runtime.JdbcDatabase
import java.nio.charset.StandardCharsets

/** A migration that refuses to apply because the database holds data it would invalidate. Nothing was changed: the
  * start-up transaction rolled back. Main prints its message, which is fixed text plus a row count.
  */
final case class MigrationRefused(version: String, reason: String) extends RuntimeException(s"migration $version: $reason")

object Migrations {
  private val NodeReplayRetired = "0007-node-replay-retired"
  private[storage] val preFenceVersions = Vector("0001-initial", "0002-search", "0003-tags", "0004-scala-current", "0005-exact-numeric-query", "0006-tag-completion", NodeReplayRetired)
  private val versions = preFenceVersions :+ "0008-direct-ann-compat"
  private val transferVersions = Set(preFenceVersions.toSet,versions.toSet)
  /** A migration is named by its number and words, and so is every row of the ledger that a build's start wrote.
    * Every build refuses a database whose ledger holds any other row: an older build cannot serve a fenced
    * store, and no build can serve a retired store. */
  private val Named = "[0-9]{4}-[a-z0-9-]+"
  require(versions.forall(_.matches(Named)), "invalid migration name")
  /** The row that retires a store ([[haystack.storage.StoreRetirement]]): the one row of the ledger that is no
    * migration. Its version names the store this one was left for and the digest of what was carried there; its
    * `applied_at` is when. No migration of any build can be named so, so every build refuses the database, a later one
    * with more migrations too. It holds what [[Retirement]] holds: a name of a bounded form, never a credential. */
  private val Retired = ("migrated-to=(" + Retirement.Name + ") content=(" + Retirement.Content + ")").r
  private def row(retirement: Retirement): String = {
    require(retirement.valid, "invalid retirement")
    s"migrated-to=${retirement.successor} content=${retirement.content}"
  }
  /** Offline transfer reads either complete service history, with or without its retirement row. Earlier retired
    * histories are still recognized by [[known]] for recovery, not for export. */
  private[postgres] def laidOut(applied: Set[String]): Option[Option[Retirement]] =
    if (transferVersions(applied.intersect(versions.toSet))) known(applied) else None
  /** The same of a database that this binary or an earlier build of it laid out: migrations of this binary, not
    * necessarily all of them, and besides them nothing but the one row that retires it. None when the ledger holds
    * any other row: a later build's migration, a second retirement, a row nobody knows. A database an earlier build
    * retired is taken back by this one ([[standing]], [[restore]]); it is not exported and not retired by it. */
  private def known(applied: Set[String]): Option[Option[Retirement]] = (applied -- versions).toList match {
    case Nil => Some(None)
    case List(Retired(successor, content)) => Some(Some(Retirement(successor, content)))
    case _ => None
  }
  /** The versions of the account tables as this binary's account library writes them. They are asked only of tables
    * that the library does not call current (`AccountExportSql.current`), to tell a version above this binary's, which
    * a later build wrote and this binary's start refuses, from one below, which its start brings up. */
  private val AccountVersions = Vector("ponygirls_account_schema" -> 2, "ponygirls_imperative_schema" -> 1)
  /** Whether an account table is at a version above this binary's: a later build laid the database out. */
  private[postgres] def accountsLater(c: Connection): Boolean = !AccountExportSql.current(c) && AccountVersions.exists { (table, own) =>
    Sql.rows(c,"SELECT to_regclass(?) IS NOT NULL",Seq(table))(_.getBoolean(1)).head && Sql.rows(c,s"SELECT version FROM $table")(_.getInt(1)).exists(_ > own)
  }
  /** For what a later build retired the database, as far as the ledger tells: it holds exactly one row of the
    * retirement's form and, besides this binary's migrations, rows named as migrations are that this binary does
    * not have, at least one, and no row of any other form. A later build laid the database out and retired it: this
    * binary neither starts on it nor exports it nor takes it back, and says so. A row of neither form, and a second
    * row of the retirement's form, are of no build: such a ledger stays unknown. */
  private[postgres] def retiredByLater(applied: Set[String]): Option[Retirement] = laterRetirement(applied -- versions)
  private def laterRetirement(unknown: Set[String]): Option[Retirement] = unknown.toList.partition(_.matches(Named)) match {
    case (later, List(Retired(successor, content))) if later.nonEmpty => Some(Retirement(successor, content))
    case _ => None
  }
  /** Whether the recorded versions are of a database that is retired and that this binary does not export: an
    * earlier build laid it out and retired it. */
  private[postgres] def retiredEarlier(applied: Set[String]): Boolean = known(applied).exists(_.nonEmpty)
  /** The database's name as an export gives it and for what it is retired, in one transaction that only reads: the
    * ledger must be one this binary or an earlier build of it wrote ([[known]]), or the database is refused. */
  def standing(database: JdbcDatabase): IO[StoreStanding] = database.transaction { c =>
    def notCurrent(): Nothing = throw TransferRefused(TransferRefusal.SourceNotCurrent)
    if (!Sql.rows(c,"SELECT to_regclass('schema_migrations') IS NOT NULL")(_.getBoolean(1)).head) notCurrent()
    val applied = recorded(c)
    val retirement = known(applied).getOrElse(if (retiredByLater(applied).nonEmpty) throw TransferRefused(TransferRefusal.RetiredByLater) else notCurrent())
    // A build takes back only what it can read: a retired store whose account tables a later build wrote is not this binary's.
    if (retirement.nonEmpty && accountsLater(c)) throw TransferRefused(TransferRefusal.RetiredByLater)
    StoreStanding(PostgresExport.origin(c).getOrElse(notCurrent()),retirement)
  }
  /** Why a start refuses a ledger that holds `unknown` besides this binary's migrations. A store the migration tool
    * retired is told as that, with the row's time read from the ledger once more; every other row as a build always
    * told it. */
  private def refusal(c: Connection, unknown: Set[String]): Fault = {
    def at(row: String): String = Sql.rows(c,"SELECT applied_at FROM schema_migrations WHERE version=?",Seq(row))(_.getTimestamp(1).toInstant).head.truncatedTo(ChronoUnit.SECONDS).toString
    unknown.toList match {
      case List(text @ Retired(successor, _)) =>
        Fault("config",s"the store was migrated to $successor at ${at(text)} and retired: start the server on that store, or go back with revert-store")
      // Retired by a later build ([[retiredByLater]]): told as that, with the row's time and the build to use.
      case rows => laterRetirement(unknown).flatMap(_ => rows.collectFirst { case text @ Retired(successor, _) => successor -> at(text) }) match {
        case Some((successor, time)) => Fault("config",s"the store was migrated to $successor at $time and retired by a later build of this server than this binary: use that build or a later one")
        case None => Fault("config","unknown database migration")
      }
    }
  }
  private def recorded(c: Connection): Set[String] = recordedRows(c).toSet
  private def recordedRows(c: Connection): Vector[String] = Sql.rows(c,"SELECT version FROM schema_migrations")(_.getString(1))
  /** The recorded names as an offline transfer reads them, or None when a name is recorded twice: the ledger has lost
    * its uniqueness, and a set would show one retirement row for two. Neither export nor retirement accepts it. */
  private[postgres] def recordedOnce(c: Connection): Option[Set[String]] = {
    val rows = recordedRows(c)
    Option.when(rows.distinct.size == rows.size)(rows.toSet)
  }
  /** What a start refuses a database for: its ledger holds a row that is none of this binary's migrations (it was
    * retired, or another build laid it out). */
  private def refuseUnknown(c: Connection, applied: Set[String], declared: Vector[String]): Unit =
    if (!applied.subsetOf(declared.toSet)) throw refusal(c,applied -- declared)
  /** A start's check of the ledger made again, in the transaction `c` in which a server opens its index: the database
    * is still a server's to write, or the transaction is refused with what [[initialize]] refuses such a database
    * with. It takes the schema lock, which [[retire]] and [[restore]] take and which lasts until the transaction
    * ends: a retirement has committed before the lock was given and is read here, or it waits until the index is
    * open. The ledger is read as it is after the lock was given (READ COMMITTED, the level of the services' units).
    * After [[initialize]], whose tables it reads. */
  private[postgres] def serverOwned(c: Connection): Unit = {
    Sql.lock(c,"haystack/migrate/",Vector("schema"))
    refuseUnknown(c,recorded(c),versions)
  }
  /** `migrate` alone may leave the index uninstalled. Otherwise its ledger must account for its visible relations. */
  private[postgres] def requireRetrievalLayout(c: Connection): Unit = RetrievalTables.transferLayout(c) match {
    case RetrievalTables.TransferLayout.Uninstalled | RetrievalTables.TransferLayout.Installed(_) => ()
    case RetrievalTables.TransferLayout.Unsupported => throw TransferRefused(TransferRefusal.SourceNotCurrent)
  }
  /** Retires the database for `retirement.successor`: the one row, in one transaction under the schema lock a start
    * takes, so that a start has read the ledger before it or is refused by it. A database that holds the same row
    * is left as it is; one that is retired otherwise, or is not laid out as this binary reads it, is refused, and
    * nothing is written. A retirement that the row cannot hold (a name outside the bounded form, a text that is no
    * digest) is refused before the database is asked anything. */
  def retire(database: JdbcDatabase, retirement: Retirement): IO[Unit] = IO(row(retirement)).flatMap(text => database.transaction { c =>
    Sql.lock(c,"haystack/migrate/",Vector("schema"))
    recordedOnce(c).flatMap(laidOut) match {
      case Some(None) =>
        requireRetrievalLayout(c)
        Sql.update(c,"INSERT INTO schema_migrations(version) VALUES(?)",text)
      case Some(Some(held)) if held == retirement => requireRetrievalLayout(c)
      case Some(Some(_)) => throw TransferRefused(TransferRefusal.SourceRetired)
      case None => throw TransferRefused(TransferRefusal.SourceNotCurrent)
    }
    ()
  })
  /** Takes a retired database back: removes exactly the row of `retirement`, under the schema lock. A database that
    * is not retired is left as it is; one that is retired otherwise, or holds another row no migration wrote, is
    * refused, and nothing is removed. The ledger need not hold every migration of this binary ([[known]]): a database
    * an earlier build retired is taken back as that build left it, and the next start applies what is missing. One
    * whose account tables are at a version above this binary's was retired by a later build: it is refused, as in
    * [[standing]], since this binary's start would refuse the database it took back. */
  def restore(database: JdbcDatabase, retirement: Retirement): IO[Unit] = IO(row(retirement)).flatMap(text => database.transaction { c =>
    Sql.lock(c,"haystack/migrate/",Vector("schema"))
    val applied = recorded(c)
    known(applied) match {
      case Some(Some(held)) if held == retirement =>
        if (accountsLater(c)) throw TransferRefused(TransferRefusal.RetiredByLater)
        Sql.update(c,"DELETE FROM schema_migrations WHERE version=?",text)
      case Some(None) => ()
      case Some(Some(_)) => throw TransferRefused(TransferRefusal.SourceRetired)
      case None => throw TransferRefused(if (retiredByLater(applied).nonEmpty) TransferRefusal.RetiredByLater else TransferRefusal.SourceNotCurrent)
    }
    ()
  })
  /** The constraint of 0007 would refuse such a row too, but only as a generic database failure with no count. */
  private def refuseNodeReplayRows(c: Connection): Unit = {
    val others = Sql.rows(c,"SELECT count(*) FROM write_requests WHERE digest_format IS DISTINCT FROM ?",Seq(OperationDigest.Format))(_.getLong(1)).head
    if (others > 0) throw MigrationRefused(NodeReplayRetired,
      s"write_requests holds Node-era replay rows (digest_format other than ${OperationDigest.Format}; count $others); nothing was changed; delete them with the one-off legacy data retirement, then start again")
  }
  def initialize(database: JdbcDatabase, activityProjectId: String): IO[Unit] = initialize(database,activityProjectId,versions)

  private[storage] def initialize(database: JdbcDatabase, activityProjectId: String, declared: Vector[String]): IO[Unit] = database.transaction { c =>
    QualifiedId.encodeComponent(activityProjectId)
    Sql.lock(c,"haystack/migrate/",Vector("schema"))
    val exists = Sql.rows(c,"SELECT to_regclass('schema_migrations') IS NOT NULL")(_.getBoolean(1)).head
    val applied = if (exists) Sql.rows(c,"SELECT version FROM schema_migrations")(_.getString(1)).toSet else Set.empty[String]
    refuseUnknown(c,applied,declared)
    declared.filterNot(applied).foreach { version =>
      val resource = Option(getClass.getResourceAsStream("/" + version + ".sql")).getOrElse(throw Fault("config","missing migration resource"))
      val sql = try new String(resource.readAllBytes(),StandardCharsets.UTF_8) finally resource.close()
      if(version==NodeReplayRetired) refuseNodeReplayRows(c)
      val statement=c.createStatement()
      try statement.execute(sql) finally statement.close()
      if(version=="0006-tag-completion") TagValuesProjection.backfill(c)
      Sql.update(c,"INSERT INTO schema_migrations(version) VALUES(?)",version)
    }
    val stored = Sql.rows(c,"SELECT activity_project_id FROM store_metadata WHERE id=1")(_.getString(1)).headOption
    stored match {
      case None => Sql.update(c,"INSERT INTO store_metadata(id,activity_project_id) VALUES(1,?)",activityProjectId)
      case Some(value) if value != activityProjectId => throw Fault("config","activity namespace mismatch")
      case _ => ()
    }
    ponygirls.auth.AccountSql.initialize(c)
    ponygirls.auth.ImperativeAccountSql.initialize(c)
    ponygirls.auth.IndexingPreferenceSql.initialize(c)
    // Upgrade an installed index for offline transfer without projecting anything or creating an unused index.
    if (Sql.rows(c,"SELECT to_regclass('pony_retrieval_migrations') IS NOT NULL")(_.getBoolean(1)).head)
      PostgresRetrieval.migrate(c)
    ()
  }
}

/** Derived current-tag projection only. Both forward backfill and regular
  * writes use the caller's transaction, and exactly the pure completion fold.
  */
private[storage] object TagValuesProjection {
  private val insert = "INSERT INTO item_tag_values(project_id,item_id,position,tag,tag_folded) VALUES(?,?,?,?,?)"
  private def bind(p:PreparedStatement,key:ItemKey,position:Int,tag:String):Unit={
    p.setString(1,key.project);p.setString(2,key.item);p.setInt(3,position)
    p.setString(4,tag);p.setString(5,tag.toLowerCase(Locale.ROOT))
  }
  def replace(c:Connection,key:ItemKey,tags:Vector[String]):Unit={
    Sql.update(c,"DELETE FROM item_tag_values WHERE project_id=? AND item_id=?",key.project,key.item)
    if(tags.nonEmpty) Sql.prepared(c,insert) { p=>
      tags.zipWithIndex.foreach { case(tag,position)=>bind(p,key,position,tag);p.addBatch() }
      p.executeBatch();()
    }
  }
  def backfill(c:Connection):Unit=Sql.prepared(c,insert) { insertStatement=>
    // Stream only the existing JSONB tag strings: arbitrary document fields and
    // historical text are neither materialized nor serialized again.
    Sql.prepared(c,"""SELECT project_id,item_id,(ordinality-1)::integer,tag
      FROM items CROSS JOIN LATERAL jsonb_array_elements_text(COALESCE(document->'tags','[]'::jsonb))
      WITH ORDINALITY AS tags(tag,ordinality)""") { select=>
      select.setFetchSize(128)
      val rows=select.executeQuery()
      var pending=0
      try {
        while(rows.next()) {
          bind(insertStatement,ItemKey(rows.getString(1),rows.getString(2)),rows.getInt(3),rows.getString(4))
          insertStatement.addBatch();pending+=1
          if(pending==128){insertStatement.executeBatch();pending=0}
        }
        if(pending>0)insertStatement.executeBatch()
      } finally rows.close()
      ()
    }
  }
}

package manure.storage.postgres

import cats.effect.IO
import cats.effect.std.Dispatcher
import io.circe.syntax.*
import java.sql.{Connection,SQLException}
import java.util.HexFormat
import manure.*
import manure.storage.*
import ponygirls.auth.{AccountExportSql,IndexingService}
import ponygirls.retrieval.postgres.RetrievalTables
import ponygirls.runtime.{JdbcDatabase,JdbcFailure}

private[manure] final class PostgresTransfer(database: JdbcDatabase,config: Config) extends StoreRetirement:
  import PostgresTransfer.*
  private val stored = config.files == ponygirls.storage.Files.InStore
  private def view(run: JdbcTransactions): PayloadSourceView = new PayloadSourceView:
    val fence = None
    def page(kind: TransferKind,after: Option[String]): IO[TransferPage] = run.transaction { c =>
      if stored && kind == TransferKind.Root then TransferPage(Vector.empty,None)
      else if stored && kind == TransferKind.Extras then PostgresPayloadExport.extras(c,after)
      else PostgresTransfer.page(c,kind,after)
    }
    def artifact(id: String): IO[Artifact] = run.transaction { c =>
      val reads = new PostgresReads(c)
      Jdbc.rows(c,"SELECT * FROM manure.artifacts WHERE id=?",Exact.utf8(id))(reads.readArtifact)
        .headOption.getOrElse(throw TransferFailure.Invalid)
    }
    def tree(a: Artifact): IO[PayloadTree] = PostgresPayloadExport.tree(run,a)
    def admission(a: Artifact,limits: Limits,receiptCapacity: Long): IO[PayloadAdmission] =
      run.transaction(PostgresPayloadExport.admission(_,a,limits,receiptCapacity))
    def metadataShape(a: Artifact): IO[PayloadMetadataShape] = run.transaction(PostgresPayloadExport.metadataShape(_,a))
    def storeAdmission(limits: Limits): IO[Vector[(PayloadLimit,Long)]] = run.transaction(PostgresPayloadExport.storeAdmission(_,limits))
    def validateReceipts: IO[Unit] =
      def loop(after: Option[String]): IO[Unit] = run.transaction { c =>
        val p = PostgresTransfer.page(c,TransferKind.Receipts,after)
        p.rows.foreach {
          case TransferRow.ReceiptRow(r) => PostgresPayloadExport.validateReceipt(c,r)
          case _ => throw TransferFailure.Invalid
        }
        p.next
      }.flatMap(_.fold(IO.unit)(cursor => loop(Some(cursor))))
      loop(None)

  // Once guarded, use short read-only transactions; never let a borrow sit idle during a target write.
  def exporting[A](work: ExportView => IO[A]): IO[A] = database.transaction { c =>
    val source = verifyCatalog(c)
    if !source.tables(RetirementTable) then throw TransferFailure.Invalid
    requireGuards(source)
    verifyVersions(c,retired=true)
    (retirement(c),source.relations)
  }.flatMap { (opened,relations) => work(view(new JdbcTransactions:
    def transaction[B](read: Connection => B): IO[B] = database.transaction { c =>
      Jdbc.exec(c,"SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
      val source = verifyCatalog(c)
      if source.relations != relations then throw TransferFailure.SourceLayout
      requireGuards(source)
      if retirement(c) != opened then throw TransferFailure.Invalid
      read(c)
    }
  )) }

  def freeze(prepare: (String,Option[ImportSource],ExportView,Artifact => UploadBudget) => IO[ImportSource]): IO[ImportSource] =
    Dispatcher.sequential[IO].use { dispatcher => database.transaction { c =>
      schemaLock(c)
      val source = verifyCatalog(c)
      val tables = source.tables.toVector.sorted
      val held = Option.when(source.tables(RetirementTable)) {
        requireGuards(source)
        retirement(c)
      }
      // Drain DML before the export. New DML waits here and meets the triggers once the retirement commits.
      if held.isEmpty then
        if stored then PostgresPayloadSession.requireStopped(c)
        Jdbc.exec(c,s"LOCK TABLE ${tables.mkString(",")} IN SHARE ROW EXCLUSIVE MODE")
        if verifyCatalog(c).relations != source.relations then throw TransferFailure.SourceLayout
      verifyVersions(c,held.nonEmpty)
      val store = PostgresRootSql.database(config,c)
      val origin = SecretCodec.sha256(Exact.utf8(Vector(store.url,store.user,store.name,store.oid.toString).asJson.noSpaces))
      def receipts(a: Artifact): UploadBudget = sql(uploadBudget(c,a,config.limits.chunkBytes))
      if stored then PostgresPayloadExport.requireStore(c)
      else if Jdbc.rows(c,"SELECT EXISTS (SELECT 1 FROM manure.payload_versions)")(_.getBoolean(1)).head then throw TransferFailure.Filesystem
      val snapshot = view(new JdbcTransactions:
        def transaction[B](read: Connection => B): IO[B] = IO.blocking(sql(read(c)))
      )
      val mark = dispatcher.unsafeRunSync(prepare(origin,held,snapshot,receipts))
      if held.isEmpty then install(c,tables,mark)
      else if !held.contains(mark) then throw TransferFailure.Retired
      mark
    }}

private[manure] object PostgresTransfer:
  private val RetirementTable = "manure.store_retirement"
  private val Ledger = "ponygirls_runtime_migrations"
  private val Sentinel = Int.MaxValue
  private val RetiredSqlState = "PGM01"
  private val Guard = "manure_store_retired"
  private val GuardBody = s""" BEGIN
      RAISE EXCEPTION 'store-retired' USING ERRCODE='$RetiredSqlState'; END """
  private val Hex = HexFormat.of()
  private val optional = Set("manure_offline.destination","manure.root_identity_migrations",RetirementTable)
  private val Metadata = Set("artifacts","receipts","one_time_grants","content_grants","root_owner","external_passwords",
    "artifact_tags","artifact_editing","artifact_values","artifact_edits","search_versions","payload_versions","payload_entries",
    "payload_pieces","payload_orphan_scan").map("manure." + _)
  private val Accounts = Set("account_schema","account_users","account_sessions","account_tokens","imperative_schema",
    "imperative_users","imperative_enrollments","indexing_preferences","account_identities").map("ponygirls_" + _)

  def schemaLock(c: Connection): Unit = Jdbc.exec(c,"SELECT pg_advisory_xact_lock(71393722)")
  private def uploadBudget(c: Connection,a: Artifact,chunkBytes: Int): UploadBudget =
    val id = Exact.utf8(a.id)
    if a.state == UploadState.Ready then
      val (stored,maxLength) = Jdbc.rows(c,"SELECT count(*),coalesce(max(length),0) FROM manure.receipts WHERE artifact_id=?",id) { r =>
        (r.getLong(1),r.getLong(2))
      }.head
      UploadBudget(stored,stored,true,maxLength)
    else
      val required = a.manifest.iterator.filterNot(_.directory).foldLeft(0L) { (count,file) =>
        val chunks = if file.size == 0 then 0L else 1 + (file.size - 1) / chunkBytes
        Math.addExact(count,chunks)
      }
      // The receipt key is (artifact,path,offset). Only receipts on the target's grid fill one of the required
      // slots; a changed grid can also leave a conflicting length at the same offset. Check it in one query,
      // without hydrating a large receipt set before checking the target's ceiling.
      val (stored,compatible,maxLength) = Jdbc.rows(c,"""WITH files AS (
        SELECT convert_to(path,'UTF8') AS path,size FROM jsonb_to_recordset(?::jsonb) AS f(path text,kind text,size bigint)
        WHERE kind='file'
      ) SELECT count(*), count(*) FILTER(WHERE CASE WHEN r."offset">=0 AND r."offset"<f.size
        THEN mod(r."offset",?)=0 AND r.length=least(f.size-r."offset",?) ELSE false END),coalesce(max(r.length),0)
        FROM manure.receipts r LEFT JOIN files f ON f.path=r.path WHERE r.artifact_id=?""",
        a.manifestJson,chunkBytes,chunkBytes,id)(r => (r.getLong(1),r.getLong(2),r.getLong(3))).head
      UploadBudget(stored,Math.addExact(stored,required-compatible),stored==compatible,maxLength)

  private def exists(c: Connection,table: String): Boolean = Jdbc.rows(c,"SELECT to_regclass(?) IS NOT NULL",table)(_.getBoolean(1)).head
  final case class Layout(relations: Map[String,Long],views: Set[String],missing: Set[String],unexpected: Set[String],guarded: Set[String]):
    def tables: Set[String] = relations.keySet -- views
  private final case class Relation(qualified: String,oid: Long,name: String,visible: Boolean,table: Boolean,view: Boolean,guarded: Boolean)
  def layout(c: Connection): Layout = layout(c,RetrievalTables.current)
  private def layout(c: Connection,retrieval: RetrievalTables.Inventory): Layout =
    val sharedTables = Accounts ++ retrieval.tables + Ledger
    // Visibility is the libraries' unqualified name lookup. Use canonical qualified identifiers for locks and DDL.
    val relations = Jdbc.rows(c,"""SELECT pg_catalog.format('%I.%I',n.nspname,r.relname),r.oid::bigint,r.relname,
      pg_catalog.pg_table_is_visible(r.oid),r.relkind IN ('r','p'),r.relkind='v',EXISTS (
        SELECT FROM pg_catalog.pg_trigger t JOIN pg_catalog.pg_proc p ON p.oid=t.tgfoid
        WHERE t.tgrelid=r.oid AND t.tgname=? AND p.oid=pg_catalog.to_regprocedure(?) AND p.prosrc=?
        AND NOT t.tgisinternal AND t.tgenabled='A' AND t.tgtype=62
      ) FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace WHERE r.relkind IN ('r','p','f','v')
      AND pg_catalog.left(n.nspname,3)<>'pg_' AND n.nspname<>'information_schema'""",Guard,s"manure.$Guard()",GuardBody) { r =>
      Relation(r.getString(1),r.getLong(2),r.getString(3),r.getBoolean(4),r.getBoolean(5),r.getBoolean(6),r.getBoolean(7))
    }.filter(r => !r.view || RetrievalTables.views(r.name))
    val identities = relations.map(r => r.qualified -> r.oid).toMap
    val local = relations.filter(_.table).map(_.qualified).toSet
    val shared = relations.filter(r => r.table && r.visible && sharedTables(r.name)).map(r => r.name -> r.qualified).toMap
    val views = relations.filter(_.view)
    val visibleViews = views.filter(r => r.visible && retrieval.views(r.name)).map(r => r.name -> r.qualified).toMap
    val guarded = relations.filter(r => r.table && r.guarded).map(_.qualified).toSet
    // Views have no rows of their own; their underlying tables are guarded. Shadowed copies are unexpected.
    val allowed = ((Metadata ++ optional) intersect local) ++ shared.values ++ visibleViews.values
    val missing = (Metadata -- local) ++ (sharedTables -- shared.keySet) ++ (retrieval.views -- visibleViews.keySet)
    Layout(identities,views.map(_.qualified).toSet,missing,identities.keySet -- allowed,guarded)
  private def verifyCatalog(c: Connection): Layout =
    val retrieval = RetrievalTables.transferLayout(c) match
      case RetrievalTables.TransferLayout.Installed(found) => found
      case _ => throw TransferFailure.SourceLayout
    val found = layout(c,retrieval)
    if found.missing.nonEmpty || found.unexpected.nonEmpty then throw TransferFailure.SourceLayout
    found
  private def requireGuards(found: Layout): Unit =
    if !found.tables.subsetOf(found.guarded) then throw TransferFailure.SourceLayout
  private def verifyVersions(c: Connection,retired: Boolean): Unit =
    if !AccountExportSql.current(c) then throw TransferFailure.SourceLayout
    // Decode only an integer version: JDBC truncates a fractional numeric one, so it would read as a declared version.
    val migrations = Jdbc.rows(c,s"""SELECT version,name,checksum FROM $Ledger WHERE namespace='manure'
      AND pg_catalog.pg_typeof(version)='pg_catalog.int4'::pg_catalog.regtype ORDER BY version""") { r =>
      (r.getInt(1),r.getString(2),r.getString(3))
    }
    val retirementSuffix = Option.when(retired)((Sentinel,Guard,Guard)).toList
    val supported = List(PostgresRootBinding.preFenceMigrations,PostgresRootBinding.migrations)
    if !supported.exists(history => migrations == history.map(m => (m.version,m.name,m.checksum)).toVector ++ retirementSuffix)
    then throw TransferFailure.SourceLayout

  private def retirement(c: Connection): ImportSource =
    Jdbc.rows(c,s"SELECT origin,digest,owner,target FROM $RetirementTable WHERE singleton") { r =>
      ImportSource(r.getString(1),r.getString(2),r.getString(3),r.getString(4))
    }.headOption.getOrElse(throw TransferFailure.Invalid)
  def requireActive(c: Connection): Unit = if exists(c,RetirementTable) then throw TransferFailure.Retired
  private def install(c: Connection,tables: Vector[String],mark: ImportSource): Unit =
    Jdbc.exec(c,"SET LOCAL synchronous_commit=on")
    Jdbc.exec(c,s"CREATE TABLE $RetirementTable(singleton boolean PRIMARY KEY CHECK(singleton),origin text NOT NULL,digest text NOT NULL,owner text NOT NULL,target text NOT NULL)")
    Jdbc.exec(c,s"INSERT INTO $RetirementTable VALUES(true,?,?,?,?)",mark.origin,mark.digest,mark.owner,mark.target)
    // Older binaries refuse the extra ledger entry; newer binaries explain retirement before touching the ledger.
    Jdbc.exec(c,s"INSERT INTO $Ledger(namespace,version,name,checksum) VALUES('manure',?,?,?)",Sentinel,Guard,Guard)
    Jdbc.exec(c,s"CREATE FUNCTION manure.$Guard() RETURNS trigger LANGUAGE plpgsql AS $$guard$$$GuardBody$$guard$$")
    (tables :+ RetirementTable).foreach { table =>
      Jdbc.exec(c,s"CREATE TRIGGER $Guard BEFORE INSERT OR UPDATE OR DELETE OR TRUNCATE ON $table FOR EACH STATEMENT EXECUTE FUNCTION manure.$Guard()")
      Jdbc.exec(c,s"ALTER TABLE $table ENABLE ALWAYS TRIGGER $Guard")
    }

  private def sql[A](body: => A): A = try body catch
    case error: SQLException => throw JdbcFailure("database-unavailable",Option(error.getSQLState).filter(_.matches("[A-Z0-9]{5}")))

  private def page(c: Connection,kind: TransferKind,after: Option[String]): TransferPage =
    import Jdbc.*
    import TransferRow.*
    val reads = new PostgresReads(c)
    def singleton(row: Option[TransferRow]): TransferPage = TransferPage(row.toVector,None)
    def pageRows(table: String,key: String,position: Option[Vector[Jdbc.Param]])(read: java.sql.ResultSet => (String,TransferRow)): TransferPage =
      val bound = position.toVector.flatten
      val where = if bound.isEmpty then "" else s" WHERE ($key) > (${Vector.fill(bound.size)("?").mkString(",")})"
      TransferPage.ordered(kind,rows(c,s"SELECT * FROM $table$where ORDER BY $key LIMIT ?",(bound :+ kind.limit)*)(read))
    def textKey: Option[Vector[Jdbc.Param]] = after.map(s => Vector(Exact.utf8(s)))
    def pair(values: String*): String = values.mkString(":")
    def hex(value: String): String = Hex.formatHex(Exact.utf8(value))
    kind match
      case TransferKind.Root =>
        val state = PostgresRootSql.observe(c)
        singleton(Some(Root(state.binding.getOrElse(throw TransferFailure.WrongRoot),state.destination,state.migration)))
      case TransferKind.Manifest => singleton(PostgresSearch.ledger.on(c).current.map(Manifest(_)))
      case TransferKind.Accounts =>
        val p = AccountExportSql.on(c,IndexingService.Manure).records(after,kind.limit)
        TransferPage(p.records.map(Account(_)),p.next)
      case TransferKind.Artifacts | TransferKind.Extras => TransferPage.metadata(kind,reads,after)
      case TransferKind.Receipts => pageRows("manure.receipts","artifact_id,path,\"offset\"",after.map { cursor =>
        val parts = cursor.split(":",-1); Vector(Hex.parseHex(parts(0)),Hex.parseHex(parts(1)),parts(2).toLong)
      }) { r =>
        val row = Receipt(text(r,"artifact_id"),text(r,"path"),r.getLong("offset"),r.getLong("length"),text(r,"sha256"))
        pair(hex(row.artifactId),hex(row.path),row.offset.toString) -> ReceiptRow(row)
      }
      case TransferKind.OneTime => pageRows("manure.one_time_grants","grant_hash",textKey) { r =>
        val row = PostgresView.readOneTime(r)
        row.hash -> SingleUse(row)
      }
      case TransferKind.Content => pageRows("manure.content_grants","grant_hash",textKey) { r =>
        val row = PostgresView.readContent(r)
        row.hash -> Reusable(row)
      }
      case TransferKind.Edits => pageRows("manure.artifact_edits","artifact_id,revision",after.map { cursor =>
        val parts = cursor.split(":",-1); Vector(Hex.parseHex(parts(0)),parts(1).toLong)
      }) { r =>
        val id = text(r,"artifact_id")
        val row = PostgresView.readEdit(id,r)
        pair(hex(id),row.revision.toString) -> EditRow(row)
      }

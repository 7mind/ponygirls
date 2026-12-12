package chronicle

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.{Ordered, Query, requireOrders}
import PostgresTransferFence.ReadSession
import PostgresTransferPreparation.RootBorrow
import ponygirls.retrieval.{EmbeddingSpace, RetrievalError}

/** Catalog part of source closure. No export or retirement capability. Run before preparing or sealing parents. */
private[chronicle] object PostgresTransferClosureInventory {
  private enum Use {
    case Authority, Registry, Archive, Work, Publication, Search
    case Projection, Maintenance, Readings, Control, PrivateStage, UnusedDirect, Compatibility
  }
  import Use.*

  // DDL sources: Chronicle's lifecycle, AccountSql/ImperativeAccountSql/IndexingPreferenceSql,
  // and the shared PostgreSQL retrieval schema (both its direct compatibility layout and Manifest).
  // A mixed-use relation is listed by its carried facts; a listing is NOT permission to copy all its rows.
  private val layout = Vector(
    Authority -> """ch_users ch_groups ch_members ch_invites ch_mutations ch_security_epoch
      ponygirls_account_users ponygirls_account_sessions ponygirls_account_tokens ponygirls_imperative_users
      ponygirls_imperative_enrollments ponygirls_indexing_preferences""",
    Registry -> """ch_embedding_spaces ch_index_profiles ch_owner_targets ch_embedding_manifests
      ch_embedding_space_changes""",
    Archive -> """ch_sources ch_revisions ch_messages ch_epochs ch_epoch_messages ch_epoch_raw ch_epoch_records
      ch_ingest_receipts ch_uploads ch_upload_parts ch_file_sources ch_file_epochs ch_file_manifest
      ch_file_tails ch_file_segments ch_file_objects""",
    Work -> """ch_jobs ch_index_checkpoints ch_index_checkpoint_refs ch_annotation_attempts ch_annotation_partials
      ch_annotation_active_chains ch_collector_progress ch_reindex_requests ch_reindex_members ch_run_continuations""",
    Publication -> """ch_generations ch_chunks ch_problem_passages ch_problem_spans ch_context_spans ch_problem_pieces
      ch_generation_tags ch_generation_lineage ch_lineage_segments ch_lineage_tags ch_lineage_tag_deltas
      ch_staged_generations""",
    Search -> """ch_revision_info ch_pieces_preparation pony_retrieval_profiles pony_retrieval_sources
      pony_retrieval_mf_lives pony_retrieval_mf_versions pony_retrieval_mf_heads pony_retrieval_mf_stages
      pony_retrieval_mf_parts pony_retrieval_mf_ranges pony_retrieval_mf_pieces pony_retrieval_mf_descriptions
      pony_retrieval_mf_pair_pages pony_retrieval_mf_pairs pony_retrieval_mf_carried_appends pony_retrieval_mf_ann_entries""",
    Projection -> """ch_archive_fragments ch_epoch_fragments ch_search_chunks ch_search_words
      pony_retrieval_audience pony_retrieval_attributes pony_retrieval_head_chunks pony_retrieval_parked_chunks
      pony_retrieval_extra_attributes pony_retrieval_source_admission pony_retrieval_enabled_accounts
      pony_retrieval_memberships pony_retrieval_lex_rules""",
    Maintenance -> """ch_generation_retirements ch_lineage_retirements ch_search_retirements ch_text_erasures
      ch_pieces_prune ch_pieces_prune_seed pony_retrieval_mf_queue pony_retrieval_mf_checkpoint""",
    Readings -> """ch_model_minutes ch_model_hours ch_model_adoptions
      pony_retrieval_model_minutes pony_retrieval_model_hours pony_retrieval_model_adoptions""",
    Control -> """ch_schema_migrations ch_transfer_control ch_transfer_cancellations pony_retrieval_migrations
      ponygirls_account_schema ponygirls_imperative_schema""",
    PrivateStage -> """ch_upload_parents ch_file_generations ch_held_pieces_proof pony_retrieval_mf_verified""",
    UnusedDirect -> """pony_retrieval_jobs pony_retrieval_accepted pony_retrieval_generations pony_retrieval_chunks
      pony_retrieval_manifests""",
    Compatibility -> """ch_sessions ch_tokens pony_retrieval_mf_read_sources pony_retrieval_mf_read_source_admission
      pony_retrieval_mf_read_generations pony_retrieval_mf_read_chunks"""
  ).flatMap((use,names) => names.split("\\s+").toVector.map(_ -> use))
  private val declared = layout.toMap
  // The direct retrieval compatibility projection installs one ordinary inheritance edge.
  private val parent = "pony_retrieval_attributes"
  private val child = "pony_retrieval_extra_attributes"
  private val identities = Map("ch_embedding_space_changes" -> "id", "ch_text_erasures" -> "id",
    "pony_retrieval_mf_queue" -> "number", "pony_retrieval_mf_ann_entries" -> "id")
  // These heaps deliberately mix widths, including earlier-space rows. Only the text-vector heaps have a typmod.
  private val variableWidth = Set("ch_chunks", "ch_search_chunks", "pony_retrieval_accepted", "pony_retrieval_chunks",
    "pony_retrieval_mf_pieces", "pony_retrieval_mf_ann_entries")
  private val SpaceTable = "ch_embedding_spaces"
  private val spaceOrder = Ordered(SpaceTable,Vector("id"))
  private val CatalogBatch = 64
  private val NoTypmod = -1
  private val textHeap = "ch_text_(vectors|pieces)_([0-9a-f]{32})".r
  private val spaceId = "[0-9a-f]{64}".r

  private def check(ok: Boolean): Unit = if (!ok) throw TransferFailure(Refusal.SourceLayout)
  private def need[A](result: Option[A]): A = result.getOrElse(throw TransferFailure(Refusal.SourceLayout))
  private def quote(name: String): String = "\"" + name.replace("\"","\"\"") + "\""
  private def qualified(s: ReadSession, name: String): String = s"${quote(s.schema)}.${quote(name)}"

  def checkCatalog(fence: PostgresTransferFence, frozen: Frozen, root: Option[RootBorrow]): IO[Unit] = IO.defer {
    val rootCheck = (frozen.header.placement,root) match {
      case (Placement.Store,None) => IO.unit
      case (Placement.Files(binding),Some(borrow)) if borrow.root.binding == binding => borrow.requireUnchanged
      case _ => IO.raiseError(TransferFailure(Refusal.RootAuthority))
    }
    def checked[A](read: ReadSession => A): IO[A] = rootCheck *> fence.readFrozen(frozen) { s =>
      indexedCatalog(s)
      read(s)
    }

    def registered(after: Option[String]): IO[Unit] = checked { s =>
      val next = spaceNext(s,after,None)
      next.foreach { n =>
        space(s,n).foreach { text =>
          relation(s,text.vectors,"r")
          relation(s,text.pieces,"r")
          width(s,text.vectors,"halfvec",text.dimensions)
          requireOrders(s,Vector(Ordered(text.vectors,Vector("owner","text_key")),Ordered(text.pieces,Vector("chunk"))))
        }
      }
      next
    }.flatMap {
      case Some(next) => registered(Some(next))
      case None => IO.unit
    }

    // The catalog's own key, not OFFSET or a name-prefix filter. For an unexpected text table, consume
    // the entire suffix interval one registered key per unit; no unbounded search for the first text form.
    def boundText(name: String, prefix: String, after: Option[String], matched: Boolean): IO[Unit] = checked { s =>
      val next = spaceNext(s,after,Some(prefix))
      val matches = next.flatMap(space(s,_)).exists(t => name == t.vectors || name == t.pieces)
      check(!(matched && matches))
      next -> (matched || matches)
    }.flatMap {
      case (Some(next),found) => boundText(name,prefix,Some(next),found)
      case (None,found) => IO(check(found))
    }

    def actual(after: Long, high: Long): IO[Unit] = checked { s =>
      val q = catalogueRange(s.schema,after,high)
      val rows = Sql.rows(s.connection,q.sql,q.args*)(r => (r.getLong(1),Option(r.getString(2))))
      rows.lastOption.map(_._1) -> rows.flatMap(_._2)
    }.flatMap { (last,local) =>
      local.traverse_ { name =>
        checked(s => observed(s,name)).flatMap {
          case Some(prefix) => boundText(name,prefix,None,false)
          case None => IO.unit
        }
      } *> last.fold(IO.unit)(at => actual(at,high))
    }

    layout.grouped(CatalogBatch).toVector.traverse_ { batch =>
      checked { s =>
        batch.foreach { (name,use) =>
          relation(s,name,if (use == Compatibility) "v" else "r")
          if (variableWidth(name)) width(s,name,"vector",NoTypmod)
          identities.get(name).foreach(column => sequence(s,name,column))
        }
      }
    } *> registered(None) *> checked { s =>
      need(Sql.one(s.connection,"SELECT r.oid::bigint FROM pg_catalog.pg_class r ORDER BY r.oid DESC LIMIT 1")(_.getLong(1)))
    }.flatMap(high => actual(0L,high))
  }

  private def indexedCatalog(s: ReadSession): Unit = {
    Sql.exec(s.connection,"SET LOCAL enable_seqscan=off")
    Sql.exec(s.connection,"SET LOCAL enable_bitmapscan=off")
    Sql.exec(s.connection,"SET LOCAL enable_sort=off")
  }

  // Select native keys before testing schema membership; an empty set of local rows is not EOF.
  private[chronicle] def catalogueRange(schema: String, after: Long, high: Long): Query = Query("""SELECT r.oid::bigint,
    CASE WHEN r.relnamespace=?::pg_catalog.regnamespace THEN r.relname::text END FROM pg_catalog.pg_class r
    WHERE r.oid>?::pg_catalog.oid AND r.oid<=?::pg_catalog.oid ORDER BY r.oid LIMIT ?""",
    Seq(quote(schema),after,high,CatalogBatch))

  private def local(s: ReadSession, name: String): Query = Query("""SELECT r.oid::bigint,r.relkind::text,
    r.relowner=current_user::pg_catalog.regrole::pg_catalog.oid, r.relpersistence='p',
    NOT r.relispartition AND NOT r.relrowsecurity AND r.relam=(SELECT oid FROM pg_catalog.pg_am WHERE amname='heap')
    FROM pg_catalog.pg_class r WHERE r.relnamespace=?::pg_catalog.regnamespace AND r.relname=?::pg_catalog.name""",
    Seq(quote(s.schema),name))

  private def relation(s: ReadSession, name: String, kind: String): Unit = {
    val q = local(s,name)
    def shape(): Long = need(Sql.one(s.connection,q.sql,q.args*) { r =>
      check(r.getString(2) == kind && r.getBoolean(3) && r.getBoolean(4) && (kind != "r" || r.getBoolean(5)))
      r.getLong(1)
    })
    val oid = shape()
    if (kind == "r") {
      // The control heaps aren't in ReadSession.table. Check their locked catalog shape, not their data.
      Sql.exec(s.connection,s"LOCK TABLE ONLY ${qualified(s,name)} IN ACCESS SHARE MODE")
      check(shape() == oid)
      def links(from: String, to: String): List[(Boolean,String)] = Sql.rows(s.connection,s"""SELECT
        r.relnamespace=?::pg_catalog.regnamespace,r.relname FROM
        (SELECT $to AS oid FROM pg_catalog.pg_inherits WHERE $from=?::pg_catalog.oid LIMIT 2) i
        LEFT JOIN pg_catalog.pg_class r ON r.oid=i.oid""",quote(s.schema),oid)(r => r.getBoolean(1) -> r.getString(2))
      check(links("inhparent","inhrelid") == Option.when(name == parent)(true -> child).toList)
      check(links("inhrelid","inhparent") == Option.when(name == child)(true -> parent).toList)
    }
  }

  private def width(s: ReadSession, name: String, tpe: String, mod: Int): Unit = {
    check(Sql.one(s.connection,"""SELECT a.atttypmod=? AND t.typname=? AND EXISTS(
      SELECT 1 FROM pg_catalog.pg_depend d JOIN pg_catalog.pg_extension e ON e.oid=d.refobjid
      WHERE d.classid='pg_catalog.pg_type'::pg_catalog.regclass AND d.objid=t.oid AND d.objsubid=0
        AND d.refclassid='pg_catalog.pg_extension'::pg_catalog.regclass AND d.deptype='e' AND e.extname='vector')
      FROM pg_catalog.pg_attribute a JOIN pg_catalog.pg_type t ON t.oid=a.atttypid
      WHERE a.attrelid=?::pg_catalog.regclass AND a.attname='embedding' AND a.attnum>0 AND NOT a.attisdropped""",
      mod,tpe,qualified(s,name))(_.getBoolean(1)).contains(true))
  }

  private val identityDependency = """d.classid='pg_catalog.pg_class'::pg_catalog.regclass AND d.objsubid=0
    AND d.refclassid='pg_catalog.pg_class'::pg_catalog.regclass AND d.deptype='i'"""
  private def sequence(s: ReadSession, table: String, column: String): Unit = {
    val names = Sql.rows(s.connection,s"""SELECT seq.relname FROM pg_catalog.pg_attribute a
      JOIN pg_catalog.pg_depend d ON d.refobjid=a.attrelid AND d.refobjsubid=a.attnum
      JOIN pg_catalog.pg_class seq ON seq.oid=d.objid WHERE $identityDependency
        AND a.attrelid=?::pg_catalog.regclass AND a.attname=? AND a.attidentity='a' AND NOT a.attisdropped
        AND seq.relkind='S' AND seq.relnamespace=?::pg_catalog.regnamespace LIMIT 2""",
      qualified(s,table),column,quote(s.schema))(_.getString(1))
    check(names.size == 1)
    relation(s,names.head,"S")
  }

  private def observed(s: ReadSession, name: String): Option[String] = {
    val q = local(s,name)
    val kind = need(Sql.one(s.connection,q.sql,q.args*)(_.getString(2)))
    declared.get(name) match {
      case Some(use) => relation(s,name,if (use == Compatibility) "v" else "r"); None
      case None => kind match {
        case "r" => name match {
          case textHeap(_,prefix) => relation(s,name,"r"); Some(prefix)
          case _ => throw TransferFailure(Refusal.SourceLayout)
        }
        case "i" =>
          relation(s,name,"i")
          // Physical access paths carry no rows of their own. Their local heap must pass this same census.
          check(Sql.one(s.connection,"""SELECT t.relnamespace=?::pg_catalog.regnamespace AND t.relkind='r'
            FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class t ON t.oid=i.indrelid
            WHERE i.indexrelid=?::pg_catalog.regclass""",quote(s.schema),qualified(s,name))(_.getBoolean(1)).contains(true))
          None
        case "S" =>
          val owners = Sql.rows(s.connection,s"""SELECT r.relname,a.attname FROM pg_catalog.pg_depend d
            JOIN pg_catalog.pg_class r ON r.oid=d.refobjid
            JOIN pg_catalog.pg_attribute a ON a.attrelid=r.oid AND a.attnum=d.refobjsubid
            WHERE $identityDependency AND d.objid=?::pg_catalog.regclass AND r.relnamespace=?::pg_catalog.regnamespace
              AND a.attidentity='a' AND NOT a.attisdropped LIMIT 2""",qualified(s,name),quote(s.schema))(r => r.getString(1) -> r.getString(2))
          check(owners.size == 1 && identities.get(owners.head._1).contains(owners.head._2))
          relation(s,name,"S")
          None
        case _ => throw TransferFailure(Refusal.SourceLayout)
      }
    }
  }

  private def spaceNext(s: ReadSession, after: Option[String], suffix: Option[String]): Option[String] = {
    val table = s.table(SpaceTable)
    Sql.exec(s.connection,s"LOCK TABLE ONLY $table IN ACCESS SHARE MODE")
    requireOrders(s,Vector(spaceOrder))
    check(Sql.one(s.connection,"""SELECT attnotnull AND atttypid='pg_catalog.text'::pg_catalog.regtype
      FROM pg_catalog.pg_attribute WHERE attrelid=?::pg_catalog.regclass AND attname='id' AND NOT attisdropped""",table)
      (_.getBoolean(1)).contains(true))
    val q = spaceRange(table,after,suffix)
    Sql.one(s.connection,q.sql,q.args*) { r =>
      val id = r.getString(1)
      check(id != null && spaceId.matches(id))
      id
    }
  }

  private[chronicle] def spaceRange(table: String, after: Option[String], suffix: Option[String]): Query = {
    val range = suffix.toVector.flatMap { prefix => Vector(("id>=?",prefix.padTo(64,'0')),("id<=?",prefix.padTo(64,'f'))) }
    val terms = after.toVector.map("id>?" -> _) ++ range
    val where = if (terms.isEmpty) "" else terms.map(_._1).mkString("WHERE "," AND ","")
    Query(s"SELECT id FROM ONLY $table $where ORDER BY id LIMIT 1",terms.map(_._2))
  }

  private def space(s: ReadSession, id: String): Option[StoredVector.Text] = {
    val table = s.table(SpaceTable)
    val form = need(Sql.one(s.connection,s"""SELECT CASE vector_form COLLATE pg_catalog."C" WHEN ? THEN 1 WHEN ? THEN 2 ELSE 0 END
      FROM ONLY $table WHERE id=?""",StoredVector.Text.form,StoredVector.Piece.form,id)(_.getInt(1)))
    check(form != 0)
    val q = Query(s"SELECT descriptor FROM ONLY $table WHERE id=?",Seq(id))
    val json = PostgresTransferDatumRenderer.admit(s,Kind.Space,q).prove().json
    val descriptor = try EmbeddingSpace.verified(id,json)
    catch { case _: RetrievalError => throw TransferFailure(Refusal.SourceLayout,Some(Kind.Space)) }
    if (form == 1) Some(StoredVector.Text(id,descriptor.dimensions)) else None
  }
}

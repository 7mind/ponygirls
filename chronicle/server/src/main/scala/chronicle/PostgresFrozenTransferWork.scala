package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.sql.ResultSet
import java.time.{Instant, OffsetDateTime}
import java.util.UUID

/** Internal reader over the work ledger. The caller owns the checked unit, the directory and EOF. */
private[chronicle] final class PostgresFrozenTransferWork(fence: PostgresTransferFence, renderer: PostgresTransferRenderSeam.Renderer)
    extends PostgresTransferBlockSeam.KindReader {
  import PostgresFrozenTransferRead.*
  import PostgresFrozenTransferWork.*
  import PostgresTransferBlockSeam.*
  import PostgresTransferFence.ReadSession
  import PostgresTransferRenderSeam.NativeCharge

  override def kinds: Set[Kind] = plans.keySet

  override def parents(s: ReadSession, frozen: Frozen, kind: Kind, after: Option[Cursor], bounds: Bounds): ParentPage = {
    val plan = forKind(kind)
    val read = new PostgresFrozenTransferRead(fence,frozen)
    val range = orderedRange(s,kind,read.cursor(kind,after))
    val probed = range.candidates(s.connection,bounds.records)
    val (scalars,scalarCharge) = admit(kind,probed,NativeBytes)
    if (kind == Kind.Checkpoint && scalars.nonEmpty) PostgresFrozenTransferWorkRaw.requireUtf8(s,kind)

    val records = Vector.newBuilder[Record]
    val fields = Vector.newBuilder[PreparedField]
    var framed = 0L
    var valueCharge = 0L
    var consumed = 0
    var stopped = false
    // Scalar materialization and value extraction have separate budgets. Renderer admission bounds each
    // proof, and a short framed page retains only its prefix plus the one candidate it refused.
    def chargeValue(bytes: Long*): Unit = {
      valueCharge = bytes.foldLeft(valueCharge) { (current,n) =>
        requireRead(n >= 0 && n <= NativeBytes-current,Refusal.Limit,kind)
        current+n
      }
    }
    if (scalars.nonEmpty) {
      val query = range.payload(scalars.size)
      val loaded = Sql.rows(s.connection,query.sql,query.args*) { row =>
        if (!stopped) {
          try {
            val parent = Key(kind,plan.keys.map((col,t) => t.read(row,col,kind)))
            val (value,field) = plan.datum match {
              case None => (None,None)
              case Some(datum) =>
                val locator = locate(parent)
                val form = valueForm(kind,datum.field)
                def prepared(ref: ValueRef, grid: Grid) =
                  Some(Value.Blocked(form,ref)) -> Some(PreparedField(Entry(parent,datum.field,form,ref,locator),grid))
                form match {
                  case ValueForm.Opaque =>
                    val queries = plan.datumQuery(s,parent,datum,Refusal.InvalidRecord)
                    val native = PostgresFrozenTransferWorkRaw.size(s,queries.probe.get,Refusal.SourceChanged,kind)
                    chargeValue(native.charge)
                    val raw = native.read(s,queries.value,Refusal.SourceChanged,kind)
                    if (native.length <= BlockBytes) Some(Value.Opaque(raw.bytes(0,raw.length))) -> None
                    else prepared(raw.ref,Grid.Raw)
                  case ValueForm.SemanticJson =>
                    val admitted = renderer.admit(s,kind,plan.datumQuery(s,parent,datum,Refusal.InvalidRecord).value)
                    val NativeCharge(stored,expanded,text) = admitted.nativeCharge
                    chargeValue(stored,expanded,text)
                    val proof = admitted.prove()
                    if (proof.ref.length <= BlockBytes) Some(Value.SemanticJson(proof.json)) -> None
                    else prepared(proof.ref,Grid.Datum)
                }
            }
            val record = plan.decode(row,value)
            requireRead(key(record) == parent,Refusal.InvalidRecord,kind)
            val size = encode(record).size.toLong
            requireRead(size <= bounds.bytes-framed,Refusal.Limit,kind)
            framed += size
            records += record
            fields ++= field
            consumed += 1
          } catch {
            // Return the admitted prefix; on resume the very same row will either fit or refuse as a singleton.
            case failure: TransferFailure if failure.code == Refusal.Limit && consumed > 0 => stopped = true
          }
        }
      }
      requireRead(loaded.size == scalars.size,Refusal.SourceChanged,kind)
    }
    val more = consumed < probed.size || probed.size == bounds.records
    ParentPage(read.result(kind,after,bounds,records.result(),more,probed.size,scalarCharge+valueCharge),fields.result())
  }

  override def block(s: ReadSession, entry: Entry, window: Window): Bytes = {
    val kind = entry.parent.kind
    val plan = plans.getOrElse(kind,throw TransferFailure(Refusal.InvalidBytes,Some(kind)))
    val datum = plan.datum.filter(_.field == entry.field).getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(kind)))
    requireRead(entry.form == valueForm(kind,entry.field) && entry.locator == locate(entry.parent) &&
      entry.ref.length > BlockBytes,Refusal.InvalidBytes,kind)
    val offset = (entry.form,window) match {
      case (ValueForm.SemanticJson,Window.Datum(n)) => n
      case (ValueForm.Opaque,Window.Raw(n)) => n
      case _ => throw TransferFailure(Refusal.InvalidBytes,Some(kind))
    }
    requireRead(offset >= 0 && offset < entry.ref.length && offset % BlockBytes == 0,Refusal.InvalidBytes,kind)
    val length = math.min(BlockBytes.toLong,entry.ref.length-offset).toInt
    requireOrders(s,Vector(plan.order))
    plan.requireDatumType(s)
    val queries = plan.datumQuery(s,entry.parent,datum,Refusal.InvalidBytes)
    val bytes = entry.form match {
      case ValueForm.SemanticJson => renderer.admit(s,kind,queries.value).window(entry.ref,offset)
      case ValueForm.Opaque =>
        PostgresFrozenTransferWorkRaw.requireUtf8(s,kind)
        val native = PostgresFrozenTransferWorkRaw.size(s,queries.probe.get,Refusal.InvalidBytes,kind)
        requireRead(native.length.toLong == entry.ref.length,Refusal.InvalidBytes,kind)
        val raw = native.read(s,queries.value,Refusal.InvalidBytes,kind)
        requireRead(raw.ref == entry.ref,Refusal.InvalidBytes,kind)
        raw.bytes(offset.toInt,length)
    }
    requireRead(bytes.size == length,Refusal.InvalidBytes,kind)
    bytes
  }

  private[chronicle] def orderedRange(s: ReadSession, kind: Kind, after: Option[Key]): RowRange = {
    val plan = forKind(kind)
    requireOrders(s,Vector(plan.order))
    plan.requireDatumType(s)
    RowRange(plan.order,s.table(plan.order.relation),after.map(plan.params(_,Refusal.InvalidCursor)),plan.size,plan.columns)
  }

  private[chronicle] def datumQueries(s: ReadSession, parent: Key): Vector[Query] = {
    val plan = forKind(parent.kind)
    plan.datum.toVector.flatMap { datum =>
      val queries = plan.datumQuery(s,parent,datum,Refusal.InvalidRecord)
      queries.probe.toVector :+ queries.value
    }
  }
}

private[chronicle] object PostgresFrozenTransferWork {
  import PostgresFrozenTransferRead.*
  import PostgresTransferBlockSeam.*
  import PostgresTransferFence.ReadSession

  // RowRange's tuple overhead is separate. This covers the fixed scalars and their text wire forms, including the
  // partial's CHECK-constrained stops array (at most one integer per continuation).
  private val FixedScalarRoom = 512L
  private val TextCopies = 8L // detoast, native/client copies, decoded JDBC text and the framed UTF-8 scalar
  // Code-point text order on the stage column is exactly manifest order (Annotation before Embedding).
  private val CheckpointKeys = Vector("job_id" -> Native.Id,"run_id" -> Native.Id,"stage" -> Native.Stage,
    "window_ordinal" -> Native.Int,"part" -> Native.Int)
  private val AttemptKeys = Vector("job_id" -> Native.Id,"run_id" -> Native.Id,"retry_epoch" -> Native.Long,"window_ordinal" -> Native.Int)

  private enum Native {
    case Id, Text, Int, Long, Stage
    def read(row: ResultSet, col: String, kind: Kind): Part = this match {
      case Id => Part.Id(id(row,col))
      case Text => Part.Text(row.getString(col))
      case Int => Part.Num(row.getInt(col))
      case Long => Part.Num(row.getLong(col))
      case Stage => Part.Num(checkpointStage(row.getString(col),kind).ordinal)
    }
    def param(p: Part, error: Refusal, kind: Kind): Sql.Param = (this,p) match {
      case (Id,Part.Id(value)) => value
      case (Text,Part.Text(value)) if !value.contains('\u0000') => value
      case (Int,Part.Num(value)) if value >= 0 && value <= scala.Int.MaxValue => value.toInt
      case (Long,Part.Num(value)) if value >= 0 => value
      case (Stage,Part.Num(value)) if value == Manifest.Stage.Annotation.ordinal => IndexingStage.Annotation.toString
      case (Stage,Part.Num(value)) if value == Manifest.Stage.Embedding.ordinal => IndexingStage.Embedding.toString
      case _ => throw TransferFailure(error,Some(kind))
    }
  }

  private case class Datum(field: ValueField, column: String)
  private case class DatumQuery(value: Query, probe: Option[Query])
  private case class Plan(kind: Kind, relation: String, keys: Vector[(String,Native)], columns: String, size: String,
    datum: Option[Datum], decode: (ResultSet,Option[Value]) => Record) {
    val order = Ordered(relation,keys.map(_._1))
    def params(parent: Key, error: Refusal): Vector[Sql.Param] = {
      requireRead(parent.kind == kind && parent.parts.size == keys.size,error,kind)
      keys.zip(parent.parts).map { case ((_,t),p) => t.param(p,error,kind) }
    }
    def requireDatumType(s: ReadSession): Unit = datum.foreach { d =>
      val expected = if (valueForm(kind,d.field) == ValueForm.Opaque) "pg_catalog.text" else "pg_catalog.jsonb"
      val matches = Sql.one(s.connection,"""SELECT atttypid=pg_catalog.to_regtype(?) FROM pg_catalog.pg_attribute
        WHERE attrelid=pg_catalog.to_regclass(?) AND attname=? AND attnum>0 AND NOT attisdropped""",
        expected,s.table(relation),d.column)(_.getBoolean(1))
      requireRead(matches.contains(true),Refusal.SourceLayout,kind)
    }
    def datumQuery(s: ReadSession, parent: Key, d: Datum, error: Refusal): DatumQuery = {
      val where = keys.map((name,_) => s"$name=?").mkString(" AND ")
      val args = params(parent,error)
      val tail = s"FROM ONLY ${s.table(relation)} WHERE $where"
      val probe = Option.when(valueForm(kind,d.field) == ValueForm.Opaque)(Query(s"SELECT ${PostgresFrozenTransferWorkRaw.SizeColumns} $tail",args))
      DatumQuery(Query(s"SELECT ${d.column} $tail",args),probe)
    }
  }

  private def forKind(kind: Kind): Plan = plans.getOrElse(kind,throw TransferFailure(Refusal.InvalidRecord,Some(kind)))
  private def locate(parent: Key): Locator = Locator(parent.parts.map {
    case Part.Id(value) => Coordinate.Id(value)
    case Part.Text(value) => Coordinate.Text(value)
    case Part.Num(value) => Coordinate.Number(value)
    case _ => throw TransferFailure(Refusal.InvalidBytes,Some(parent.kind))
  })
  private def id(row: ResultSet, col: String): UUID = row.getObject(col,classOf[UUID])
  private def optId(row: ResultSet, col: String): Option[UUID] = Option(id(row,col))
  private def at(row: ResultSet, col: String): Option[Instant] = Option(row.getObject(col,classOf[OffsetDateTime])).map(_.toInstant)
  private def integer(row: ResultSet, col: String): Option[Int] = Option(row.getObject(col,classOf[java.lang.Integer])).map(_.intValue())
  private def flag(row: ResultSet, col: String): Option[Boolean] = Option(row.getObject(col,classOf[java.lang.Boolean])).map(_.booleanValue())
  private def text(row: ResultSet, col: String): Option[String] = Option(row.getString(col))
  private def run(row: ResultSet): Run = Run(id(row,"job_id"),id(row,"run_id"))
  private def window(row: ResultSet): AttemptWindow = AttemptWindow(run(row),row.getLong("retry_epoch"),row.getInt("window_ordinal"))
  private def checkpointStage(value: String, kind: Kind): Stage = value match {
    case "Annotation" => Stage.Annotation
    case "Embedding" => Stage.Embedding
    case _ => throw TransferFailure(Refusal.SourceLayout,Some(kind))
  }
  private def checkpoint(row: ResultSet, kind: Kind): CheckpointId =
    CheckpointId(run(row),checkpointStage(row.getString("stage"),kind),row.getInt("window_ordinal"),row.getInt("part"))
  private def jobState(row: ResultSet): JobState = row.getString("state") match {
    case "Queued" => JobState.Queued
    case "Complete" => JobState.Complete
    case "Failed" => JobState.Failed
    case "Running" => throw TransferFailure(Refusal.LiveWork,Some(Kind.Job))
    case _ => throw TransferFailure(Refusal.InvalidRecord,Some(Kind.Job))
  }
  private def row(kind: Kind, relation: String, keys: Vector[(String,Native)], cols: String, texts: String*)
    (decode: ResultSet => Record): Plan = plan(kind,relation,keys,cols,texts,None)((r,_) => decode(r))
  private def withDatum(kind: Kind, relation: String, keys: Vector[(String,Native)], field: ValueField, column: String,
    cols: String, texts: String*)(decode: (ResultSet,Value) => Record): Plan =
    plan(kind,relation,keys,cols,texts,Some(Datum(field,column)))((r,v) => decode(r,v.get))
  private def plan(kind: Kind, relation: String, keys: Vector[(String,Native)], cols: String, texts: Seq[String], datum: Option[Datum])
    (decode: (ResultSet,Option[Value]) => Record): Plan = {
    val columns = (keys.map(_._1) ++ Option.when(cols.nonEmpty)(cols)).mkString(",")
    val strings = keys.collect { case (col,Native.Text | Native.Stage) => col } ++ texts
    Plan(kind,relation,keys,columns,charge((FixedScalarRoom.toString +: strings.map(col => s"${textBytes(col)}*$TextCopies"))*),datum,decode)
  }

  private val plans = Vector(
    row(Kind.Job,"ch_jobs",Vector("id" -> Native.Id),
      "session_id,revision,profile,run_id,state,attempts,fence,lease_until,error,failure_stage,completed_windows,total_windows,"+
      "annotation_retry_epoch,transient_failures,transient_range,indexing_epoch,waiting_since,bulk",
      "profile","state","error","failure_stage") { r =>
      val state = jobState(r)
      Record.Job(id(r,"id"),RevisionId(id(r,"session_id"),r.getInt("revision")),r.getString("profile"),id(r,"run_id"),state,
        r.getInt("attempts"),r.getLong("fence"),Option.when(state == JobState.Queued)(at(r,"lease_until")).flatten,text(r,"error"),
        text(r,"failure_stage"),r.getInt("completed_windows"),integer(r,"total_windows"),r.getLong("annotation_retry_epoch"),
        r.getInt("transient_failures"),integer(r,"transient_range"),r.getLong("indexing_epoch"),at(r,"waiting_since"),flag(r,"bulk"))
    },
    withDatum(Kind.Collector,"ch_collector_progress",Vector("owner" -> Native.Text,"collector_id" -> Native.Text),ValueField.Report,"report",
      "sequence,received_at") { (r,v) =>
      Record.Collector(r.getString("owner"),r.getString("collector_id"),r.getLong("sequence"),v,at(r,"received_at").get)
    },
    withDatum(Kind.CohortRequest,"ch_reindex_requests",Vector("owner" -> Native.Text,"request_id" -> Native.Id),ValueField.Result,"result",
      "target_profile,selection_hash,created_at","target_profile","selection_hash") { (r,v) =>
      Record.CohortRequest(r.getString("owner"),id(r,"request_id"),r.getString("target_profile"),r.getString("selection_hash"),v,at(r,"created_at").get)
    },
    row(Kind.CohortMember,"ch_reindex_members",Vector("owner" -> Native.Text,"request_id" -> Native.Id,"session_id" -> Native.Id),
      "revision,job_id,run_id,target_epoch,previous_generation,completed_generation,retirement_generation") { r =>
      Record.CohortMember(r.getString("owner"),id(r,"request_id"),id(r,"session_id"),r.getInt("revision"),run(r),r.getLong("target_epoch"),
        optId(r,"previous_generation"),optId(r,"completed_generation"),optId(r,"retirement_generation"))
    },
    row(Kind.Continuation,"ch_run_continuations",Vector("job_id" -> Native.Id,"run_id" -> Native.Id),"ended_job,ended_run") { r =>
      Record.Continuation(run(r),Run(id(r,"ended_job"),id(r,"ended_run")))
    },
    withDatum(Kind.Checkpoint,"ch_index_checkpoints",CheckpointKeys,ValueField.Payload,"value","input_hash,output_hash,content_hash",
      "input_hash","output_hash","content_hash") { (r,v) =>
      Record.Checkpoint(checkpoint(r,Kind.Checkpoint),r.getString("input_hash"),r.getString("output_hash"),text(r,"content_hash"),v)
    },
    row(Kind.CheckpointRef,"ch_index_checkpoint_refs",CheckpointKeys,"source_job,source_run,source_stage,source_window,source_part,input_hash,output_hash",
      "source_stage","input_hash","output_hash") { r =>
      val source = CheckpointId(Run(id(r,"source_job"),id(r,"source_run")),checkpointStage(r.getString("source_stage"),Kind.CheckpointRef),
        r.getInt("source_window"),r.getInt("source_part"))
      Record.CheckpointRef(checkpoint(r,Kind.CheckpointRef),source,r.getString("input_hash"),r.getString("output_hash"))
    },
    row(Kind.Attempt,"ch_annotation_attempts",AttemptKeys :+ ("attempt" -> Native.Int),
      "input_hash,fence,rejection_reason,accepted_continuations,continued_kept_hash,chain_id","input_hash","rejection_reason","continued_kept_hash") { r =>
      Record.Attempt(window(r),r.getInt("attempt"),r.getString("input_hash"),r.getLong("fence"),text(r,"rejection_reason"),
        integer(r,"accepted_continuations"),text(r,"continued_kept_hash"),optId(r,"chain_id"))
    },
    withDatum(Kind.Partial,"ch_annotation_partials",AttemptKeys,ValueField.Kept,"kept",
      "profile,content_hash,input_hash,attempt,window_fragments,covered_fragments,continuations,stops::text AS stops,chain_id,format,kept_hash",
      "profile","content_hash","input_hash","format","kept_hash") { (r,v) =>
      val stops = AnnotationPartials.stops(r.getString("stops")).getOrElse(throw TransferFailure(Refusal.InvalidRecord,Some(Kind.Partial)))
      Record.Partial(window(r),r.getString("profile"),r.getString("content_hash"),r.getString("input_hash"),r.getInt("attempt"),
        r.getInt("window_fragments"),r.getInt("covered_fragments"),r.getInt("continuations"),stops,id(r,"chain_id"),r.getString("format"),v,r.getString("kept_hash"))
    },
    row(Kind.ActiveChain,"ch_annotation_active_chains",AttemptKeys,"active_chain") { r =>
      Record.ActiveChain(window(r),optId(r,"active_chain"))
    }
  ).map(p => p.kind -> p).toMap
}

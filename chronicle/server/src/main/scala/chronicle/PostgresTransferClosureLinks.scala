package chronicle

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID
import ponygirls.auth.{AccountExportSql, AccountRecord, IndexingService}
import PostgresFrozenTransferRead.{Ordered, Query, requireOrders, requireRead}
import PostgresTransferClosureRead.checked
import PostgresTransferFence.ReadSession
import PostgresTransferPreparation.RootBorrow

/** Link obligations read the guarded base relations, not the exporter’s prepared order. The
  * payload and physical membership walks belong to the bytes and publication closures. */
private[chronicle] object PostgresTransferClosureLinks {
  private val NativeProbeRows = 16
  private val VaultKeyIdBytes = 16
  private def order(table: String, keys: String*): Ordered = Ordered(table,keys.toVector)
  private val users = order("ch_users","id")
  private val groups = order("ch_groups","id")
  private val sources = order("ch_sources","id")
  private val revisions = order("ch_revisions","session_id","revision")
  private val epochs = order("ch_epochs","id")
  private val jobs = order("ch_jobs","id")
  private val profiles = order("ch_index_profiles","profile")
  private val spaces = order("ch_embedding_spaces","id")
  private val generations = order("ch_generations","id")
  private val stages = order("ch_staged_generations","generation")
  private val receipts = order("ch_ingest_receipts","owner","source_key","request_id")
  private val uploads = order("ch_uploads","id")
  private val parts = order("ch_upload_parts","upload","ordinal")
  private val cohorts = order("ch_reindex_requests","owner","request_id")
  private val cohortMembers = order("ch_reindex_members","owner","request_id","session_id")
  private val continuations = order("ch_run_continuations","job_id","run_id")
  private val cohortRunIndex = "ch_reindex_members_run"
  private val checkpoint = Vector("job_id","run_id","stage","window_ordinal","part")
  private val window = Vector("job_id","run_id","retry_epoch","window_ordinal")
  private val own = Ordered("ch_index_checkpoints",checkpoint)
  private val refs = Ordered("ch_index_checkpoint_refs",checkpoint)
  private val attempts = Ordered("ch_annotation_attempts",window :+ "attempt")
  private val partials = Ordered("ch_annotation_partials",window)
  private val chains = Ordered("ch_annotation_active_chains",window)
  private val adoption = order("ch_embedding_manifests","namespace","ordinal")
  private val direct = Vector(
    Kind.User -> users, Kind.Group -> groups, Kind.Member -> order("ch_members","group_id","user_id"),
    Kind.Invite -> order("ch_invites","id"), Kind.Mutation -> order("ch_mutations","owner","request_id"),
    Kind.Epochs -> order("ch_security_epoch","singleton"), Kind.Adoption -> adoption, Kind.Space -> spaces,
    Kind.Profile -> profiles, Kind.OwnerTarget -> order("ch_owner_targets","owner"),
    Kind.SpaceChange -> order("ch_embedding_space_changes","id"), Kind.Source -> sources, Kind.Revision -> revisions,
    Kind.IngestReceipt -> receipts, Kind.TerminalUpload -> uploads, Kind.UploadPart -> parts, Kind.Job -> jobs,
    Kind.Collector -> order("ch_collector_progress","owner","collector_id"), Kind.CohortRequest -> cohorts,
    Kind.CohortMember -> cohortMembers, Kind.Continuation -> continuations,
    Kind.Checkpoint -> own, Kind.CheckpointRef -> refs, Kind.Attempt -> attempts, Kind.Partial -> partials, Kind.ActiveChain -> chains)

  private val fingerprints = order("ponygirls_account_users","id")
  private val browserSessions = order("ponygirls_account_sessions","digest")
  private val tokens = order("ponygirls_account_tokens","id")
  private val imperative = order("ponygirls_imperative_users","id")
  private val enrollments = order("ponygirls_imperative_enrollments","id")
  private val preferences = order("ponygirls_indexing_preferences","service","owner_key")
  private val accounts = Vector(Kind.Fingerprint -> fingerprints, Kind.BrowserSession -> browserSessions, Kind.Token -> tokens,
    Kind.ImperativeUser -> imperative, Kind.Enrollment -> enrollments, Kind.Preference -> preferences)
  private val service = IndexingService.Chronicle
  private val preferenceScope = "chronicle"

  private type Position = Vector[Sql.Param]
  private final case class Cut(where: String, args: Position)
  private def tuple(cols: Vector[String]): String = cols.mkString("ROW(",",",")")
  private def binds(size: Int): String = Vector.fill(size)("?").mkString("ROW(",",",")")
  private def seek(o: Ordered, after: Option[Position]): Cut = after match {
    case Some(last) => Cut(s"WHERE ${tuple(o.columns)}>${binds(last.size)}",last)
    case None => Cut("",Vector.empty)
  }
  private def stageName(stage: Stage): String = stage match {
    case Stage.Annotation => IndexingStage.Annotation.toString
    case Stage.Embedding => IndexingStage.Embedding.toString
  }
  private def runKey(r: Run): Position = Vector(r.job,r.run)
  private def checkpointKey(id: CheckpointId): Position = runKey(id.run) ++ Vector(stageName(id.stage),id.window,id.part)
  private def windowKey(w: AttemptWindow): Position = runKey(w.run) ++ Vector(w.retry,w.window)
  private def nativeKey(row: Record): Position = row match {
    case _: Record.Epochs => Vector(true)
    // The logical ledger namespace is UTF-8/base64url in PostgreSQL (not a raw text key).
    case r: Record.Adoption => Vector(java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(utf8(r.namespace).toArray),r.position)
    case r: Record.Checkpoint => checkpointKey(r.id)
    case r: Record.CheckpointRef => checkpointKey(r.id)
    case _ => key(row).parts.map {
      case Part.Id(id) => id
      case Part.Text(t) => t
      case Part.Num(n) => n
      case _ => throw TransferFailure(Refusal.InvalidRecord,Some(row.kind))
    }
  }

  private final class Read(val s: ReadSession, val kind: Kind) {
    private val admitted = scala.collection.mutable.Set.empty[Ordered]
    private var cohortRunAdmitted = false
    def rebuildMember(run: Run): Boolean = {
      val relation = table(cohortMembers)
      if (!cohortRunAdmitted) {
        // This is a nonunique pair index: prove the equality probe, not a unique enumeration.
        val index = one(Query("""SELECT EXISTS(SELECT 1 FROM pg_catalog.pg_index i
          JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid
          JOIN pg_catalog.pg_am am ON am.oid=ix.relam
          WHERE i.indrelid=pg_catalog.to_regclass(?) AND ix.relname=? AND am.amname='btree'
            AND i.indisvalid AND i.indisready AND i.indpred IS NULL AND i.indnkeyatts=2
            AND NOT EXISTS (SELECT 1 FROM (VALUES (0,'job_id'),(1,'run_id')) w(slot,column_name)
              WHERE NOT EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a JOIN pg_catalog.pg_opclass op ON op.oid=i.indclass[w.slot]
                WHERE a.attrelid=i.indrelid AND a.attnum=i.indkey[w.slot] AND a.attname=w.column_name
                  AND NOT a.attisdropped AND a.atttypid='pg_catalog.uuid'::pg_catalog.regtype AND op.opcdefault)))""",
          Vector(relation,cohortRunIndex)))(_.getBoolean(1))
        need(index.contains(true),Refusal.SourceLayout)
        cohortRunAdmitted = true
      }
      one(Query(s"SELECT 1 FROM ONLY $relation WHERE job_id=? AND run_id=? LIMIT 1",runKey(run)))(_.getInt(1)).nonEmpty
    }
    def admit(o: Ordered): Unit = if (!admitted(o)) {
      requireOrders(s,Vector(o))
      val names = o.columns.map(_ => "?").mkString(",")
      val nonnull = Sql.one(s.connection,s"""SELECT count(*) FROM pg_catalog.pg_attribute
        WHERE attrelid=pg_catalog.to_regclass(?) AND attname IN ($names) AND attnotnull AND attnum>0 AND NOT attisdropped""",
        (table(o) +: o.columns)*)(_.getInt(1))
      need(nonnull.contains(o.columns.size),Refusal.SourceLayout)
      admitted += o; ()
    }
    def table(o: Ordered): String = s.table(o.relation)
    def need(ok: Boolean, code: Refusal = Refusal.MissingLink): Unit = requireRead(ok,code,kind)
    def one[A](q: Query)(read: ResultSet => A): Option[A] = Sql.one(s.connection,q.sql,q.args*)(read)
    def point[A](o: Ordered, at: Position, by: String)(read: ResultSet => A): Option[A] = {
      admit(o)
      one(Query(s"SELECT $by FROM ONLY ${table(o)} WHERE ${tuple(o.columns)}=${binds(at.size)}",at))(read)
    }
    def has(o: Ordered, at: Sql.Param*): Boolean = point(o,at.toVector,"1")(_.getInt(1)).nonEmpty
    def fact(o: Ordered, at: Position, condition: String, args: Sql.Param*): Unit = {
      admit(o)
      need(one(Query(s"SELECT ($condition) IS TRUE FROM ONLY ${table(o)} WHERE ${tuple(o.columns)}=${binds(at.size)}",
        args.toVector ++ at))(_.getBoolean(1)).contains(true))
    }
    def next(o: Ordered, after: Option[Position], select: String, args: Position): Query = {
      val cut = seek(o,after)
      Query(s"SELECT $select FROM ONLY ${table(o)} ${cut.where} ORDER BY ${o.orderBy} LIMIT 1",args ++ cut.args)
    }
    def timestamp(time: Instant): String = {
      need(time.getNano % 1000 == 0,Refusal.InvalidRecord)
      time.toString
    }
    def uuid(r: ResultSet, n: Int): UUID = r.getObject(n,classOf[UUID])
    def timestampEq(column: String, v: Option[Instant]): (String,Position) =
      v.fold((s"($column) IS NULL",Vector.empty[Sql.Param]))(at => (s"($column)=?::timestamptz",Vector(timestamp(at))))
    def optEq[A <: Sql.Param](column: String, v: Option[A]): (String,Position) =
      v.fold((s"$column IS NULL",Vector.empty[Sql.Param]))(value => (s"$column=?",Vector(value)))
  }

  private[chronicle] def revisionTail(s: ReadSession, id: Option[RevisionId]): Query = {
    val r = new Read(s,Kind.Revision)
    r.admit(revisions)
    r.next(revisions,id.map(revisionKey),"1",Vector.empty)
  }

  /** A scalar probe per emitted row; only the last *consumed* key survives the page. A duplicate,
    * substitution, omitted row, or premature EOF cannot pass by keeping the page count unchanged. */
  private def orderedPage(r: Read, o: Ordered, after: Option[Position], records: Vector[Record], eof: Boolean,
    placement: Placement): Option[Position] = {
    r.admit(o)
    val next = records.foldLeft(after) { (prior,row) =>
      val wanted = nativeKey(row)
      val query = r.next(o,prior,o.columns.map(_+"=?").mkString(" AND "),wanted)
      r.need(r.one(query)(_.getBoolean(1)).contains(true),Refusal.ManifestMismatch)
      links(r,row,placement)
      Some(wanted)
    }
    if (eof) {
      val query = if (o == revisions) revisionTail(r.s,next.map {
        case Vector(id: UUID,n: Long) if n >= 0 && n <= Int.MaxValue => RevisionId(id,n.toInt)
        case _ => throw TransferFailure(Refusal.InvalidRecord,Some(r.kind))
      }) else r.next(o,next,"1",Vector.empty)
      r.need(r.one(query)(_.getInt(1)).isEmpty,Refusal.ManifestMismatch)
    }
    next
  }

  def check(fence: PostgresTransferFence, frozen: Frozen, root: Option[RootBorrow], prepared: PostgresTransferPreparation,
    bounds: Bounds): IO[Unit] = {
    import PostgresTransferPreparation.ConsumedFrontier
    val snapshot = ExportWitness.Source(frozen).snapshot
    IO { if (prepared.frozen != frozen) throw TransferFailure(Refusal.SourceChanged) } *>
      checkPages(fence,frozen,root,(kind,after,cap) => prepared.pageWithEvidence(kind,after,cap).map { read =>
      read.evidence.through match {
        case ConsumedFrontier.Through(cursor) => cursor.check(kind,snapshot)
        case ConsumedFrontier.Unmoved => requireRead(read.page.records.isEmpty,Refusal.ManifestMismatch,kind)
        case ConsumedFrontier.Unsupported => requireRead(kind.accountKind.nonEmpty && read.page.next.isEmpty,Refusal.ManifestMismatch,kind)
      }
      read.page
    },bounds)
  }

  private[chronicle] def checkPages(fence: PostgresTransferFence, frozen: Frozen, root: Option[RootBorrow],
    page: (Kind,Option[Cursor],Bounds) => IO[Page], bounds: Bounds): IO[Unit] = {
    val census = new Census(fence,frozen,root,page,bounds)
    import census.walk
    stageCensus(census).flatMap { stages =>
      direct.traverse_ { (kind,o) =>
        census.stream(kind,Option.empty[Position]) { (from,p) =>
          census.read(kind)(r => orderedPage(r,o,from,p.records,p.next.isEmpty,frozen.header.placement)).flatTap { _ =>
            if (kind == Kind.CheckpointRef) p.records.traverse_(row => requireDonorRoute(census,row.asInstanceOf[Record.CheckpointRef]))
            else IO.unit
          }
        }.void
      } *> accounts.traverse_ { (kind,o) =>
        walk(kind,Option.empty[String])((r,from,p) => accountPage(r,o,from,p,frozen)).void
      } *> archiveAndStages(census,frozen.header.placement,stages)
    }
  }

  /** Use the shared library's opaque codec, but independently census EXACT native keys and
    * validate the issuer's next-position against the last consumed key. EOF is checked even when
    * the account reader cannot expose a terminal frontier. */
  private def accountPage(r: Read, o: Ordered, after: Option[String], p: Page, frozen: Frozen): Option[String] = {
    import PostgresFrozenTransferRead.{NativeBytes, accountFieldBytes, charge, packedBytes}
    r.admit(o)
    val keyColumn = o.columns.last
    val accountKind = r.kind.accountKind.get
    val prefix = s"${AccountRecord.Kinds.indexOf(accountKind)}:"
    val width = p.records.size
    val serviceScope = o == preferences
    val clauses = Option.when(serviceScope)("service=?").toVector ++ after.map(_ => s"$keyColumn>?")
    val where = if (clauses.isEmpty) "" else clauses.mkString("WHERE "," AND ","")
    val args = Option.when(serviceScope)(preferenceScope).toVector ++ after
    val native = r.table(o)
    val textColumns = r.kind match {
      case Kind.Fingerprint => Vector("id","identity")
      case Kind.BrowserSession => Vector("id","owner","digest","password_identity")
      case Kind.Token => Vector("id","owner","digest","name")
      case Kind.ImperativeUser => Vector("id","status","email","password_hash","totp_key_id","created_via","created_by","approved_by")
      case Kind.Enrollment => Vector("id","digest","username","kind","created_by")
      case Kind.Preference => Vector("service","owner_key")
      case _ => throw TransferFailure(Refusal.SourceLayout,Some(r.kind))
    }
    val binary = r.kind match {
      case Kind.Token => Vector(packedBytes("scopes"))
      case Kind.ImperativeUser => Vector(accountFieldBytes("totp_nonce"),accountFieldBytes("totp_secret"))
      case _ => Vector.empty
    }
    val size = charge((textColumns.map(accountFieldBytes) ++ binary)*)
    val link = r.kind match {
      case Kind.BrowserSession | Kind.Token =>
        // Imperative sign-up inserts Chronicle's directory projection, but does not insert a
        // declarative fingerprint. A revoked token still names the retained (possibly disabled) user.
        r.admit(users)
        s"EXISTS(SELECT 1 FROM ONLY ${r.table(users)} u WHERE u.id=a.owner)"
      case Kind.Preference => "owner_key ~ '^[0-9a-f]{64}$' AND epoch>=0"
      case _ => "true" // creators are historical audit labels, not serving authorization
    }
    val vault = if (r.kind == Kind.ImperativeUser)
      s"CASE WHEN octet_length(totp_key_id)=$VaultKeyIdBytes THEN totp_key_id END" else "NULL::text"
    val sizes = Sql.rows(r.s.connection,s"SELECT $size,($link) IS TRUE,$vault FROM ONLY $native a $where ORDER BY $keyColumn LIMIT ?",
      (args :+ width)*)(x => (x.getLong(1),x.getBoolean(2),Option(x.getString(3))))
    r.need(sizes.size == width,Refusal.ManifestMismatch)
    var room = NativeBytes
    sizes.foreach { (bytes,related,keyId) =>
      r.need(bytes >= 0 && bytes <= room,Refusal.Limit); room -= bytes
      r.need(related)
      if (r.kind == Kind.ImperativeUser) r.need(keyId.exists(id =>
        Digest.hash(canonicalJson(io.circe.Json.fromString(id))) == frozen.header.accountKeyIdentity),Refusal.AccountKey)
    }
    val end = if (width == 0) after else {
      val library = AccountExportSql.on(r.s.connection,service)
      val read = library.records(Some(prefix+after.getOrElse("")),width)
      r.need(read.records.map(Record.Account.apply) == p.records,Refusal.ManifestMismatch)
      val last = r.one(Query(s"SELECT $keyColumn FROM ONLY $native $where ORDER BY $keyColumn OFFSET ? LIMIT 1",
        args :+ (width-1)))(_.getString(1)).getOrElse(throw TransferFailure(Refusal.ManifestMismatch,Some(r.kind)))
      r.need(read.next.contains(prefix+last),Refusal.ManifestMismatch)
      Some(last)
    }
    val tailClauses = Option.when(serviceScope)("service=?").toVector ++ end.map(_ => s"$keyColumn>?")
    val tailWhere = if (tailClauses.isEmpty) "" else tailClauses.mkString("WHERE "," AND ","")
    p.next match {
      case Some(cursor) =>
        val issuer = UUID.nameUUIDFromBytes(s"chronicle-postgres-source-account-v1:${frozen.header.archive}".getBytes(java.nio.charset.StandardCharsets.UTF_8))
        r.need(width > 0 && end.exists(last => cursor.accountPosition(issuer) == utf8(prefix+last)),Refusal.InvalidCursor)
      case None =>
        val tail = r.one(Query(s"SELECT 1 FROM ONLY $native $tailWhere ORDER BY $keyColumn LIMIT 1",
          Option.when(serviceScope)(preferenceScope).toVector ++ end))(_.getInt(1))
        r.need(tail.isEmpty,Refusal.ManifestMismatch)
    }
    end
  }

  private val sha = "^[0-9a-f]{64}$"
  private val uuidForm = "^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$"
  private val targets = order("ch_owner_targets","owner")
  private def revisionKey(id: RevisionId): Position = Vector(id.session,id.revision)
  private def profile(r: Read, name: String): Unit = r.need(r.has(profiles,name))
  private def owner(r: Read, name: String): Unit = r.need(r.has(users,name))
  private def semantic(r: Read, o: Ordered, at: Position, column: String, from: Value): Unit = from match {
    case Value.SemanticJson(json) => r.fact(o,at,s"$column=?::jsonb",json.noSpaces)
    case Value.Blocked(ValueForm.SemanticJson,_) => () // byte closure owns the corresponding ref and blocks
    case _ => r.need(false,Refusal.InvalidRecord)
  }
  private def spaceDescriptor(r: Read, name: String, at: Position): EmbeddingSpaceDescriptor = {
    val json = admittedJson(r,spaces,at,"descriptor")
    try ponygirls.retrieval.EmbeddingSpace.verified(name,json)
    catch { case _: ponygirls.retrieval.RetrievalError => throw TransferFailure(Refusal.InvalidRecord,Some(r.kind)) }
  }
  private def admittedJson(r: Read, o: Ordered, at: Position, column: String): io.circe.Json = {
    import PostgresFrozenTransferRead.{NativeBytes, packedJsonbBytes}
    r.fact(o,at,s"${packedJsonbBytes(column)} BETWEEN 1 AND ?",NativeBytes)
    r.point(o,at,s"$column AS stored")(row => Sql.json(row,"stored")).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
  }
  private def receiptIdentity(r: Read, row: Record.IngestReceipt): Unit = {
    val at = nativeKey(row)
    val found = r.point(receipts,at,s"""CASE WHEN result->>'sessionId' ~ '$uuidForm' THEN (result->>'sessionId')::uuid END,
      CASE WHEN result->>'jobId' ~ '$uuidForm' THEN (result->>'jobId')::uuid END,
      CASE WHEN result->>'revision' ~ '^[0-9]{1,10}$$' THEN (result->>'revision')::bigint END""")(x => (r.uuid(x,1),r.uuid(x,2),x.getLong(3)))
    r.need(found.exists((sid,job,rev) => sid != null && job != null && rev > 0 && rev <= Int.MaxValue),Refusal.InvalidRecord)
    val (sid,job,rev) = found.get
    r.fact(receipts,at,"digest=? AND result->>'requestId'=?",row.digest,row.request.toString)
    semantic(r,receipts,at,"result",row.result)
    r.fact(sources,Vector(sid),"owner=? AND source_key=? AND revision>=?",row.owner,row.sourceKey,rev)
    if (!r.point(sources,Vector(sid),"tombstone")(_.getBoolean(1)).contains(true)) {
      r.need(r.has(revisions,sid,rev))
      r.fact(jobs,Vector(job),"session_id=? AND revision=?",sid,rev)
    } // purge intentionally retains the historical receipt and its tombstone, not the job or revision
  }

  private def links(r: Read, rec: Record, placement: Placement): Unit = rec match {
    case row: Record.User =>
      r.fact(users,nativeKey(row),"login=? AND enabled=? AND credential=?",row.login,row.enabled,row.credentialIdentity)
      if (row.enabled) r.need(r.has(targets,row.id))
    case row: Record.Group =>
      owner(r,row.owner); r.fact(groups,nativeKey(row),"owner=? AND name=?",row.owner,row.name)
    case row: Record.Member =>
      owner(r,row.user); r.need(r.has(groups,row.group))
    case row: Record.Invite =>
      owner(r,row.target); r.need(r.has(groups,row.group))
      r.fact(order("ch_invites","id"),nativeKey(row),"group_id=? AND target=? AND expires=?::timestamptz AND accepted=?",
        row.group,row.target,r.timestamp(row.expires),row.accepted)
    case row: Record.Mutation =>
      owner(r,row.owner)
      val o = order("ch_mutations","owner","request_id")
      val (token,args) = r.optEq("token",row.token)
      r.fact(o,nativeKey(row),s"digest=? AND $token",(Vector[Sql.Param](row.digest) ++ args)*)
      row.token.foreach { id =>
        // Stored managed=false is an issued identity. For a configured ID the receipt has no
        // installation witness or time: the current token may be a newer installation for another owner.
        r.admit(tokens)
        r.need(r.one(Query(s"SELECT managed OR owner=? FROM ONLY ${r.table(tokens)} WHERE id=?",Vector(row.owner,id.toString)))(_.getBoolean(1)).forall(identity))
      }
      // Project only a boolean; never load the secret, even when the receipt is blocked.
      val safe = "(result #> '{Token,result,secret}') IS NULL OR (result #> '{Token,result,secret}') = 'null'::jsonb"
      r.need(r.point(o,nativeKey(row),s"($safe) IS TRUE")(_.getBoolean(1)).contains(true),Refusal.InvalidRecord)
      semantic(r,o,nativeKey(row),"result",row.result)
    case row: Record.Epochs =>
      r.fact(order("ch_security_epoch","singleton"),Vector(true),"revision=? AND indexing_revision=? AND revision>=0 AND indexing_revision>=0",
        row.security,row.indexing)
    case row: Record.Adoption =>
      r.need(row.namespace == EmbeddingLedger.namespace && row.position > 0,Refusal.InvalidRecord)
      // Ledger ordinals can have gaps (its only invariant is a strict, stable order).
      val document = row.document match {
        case Value.Opaque(bytes) => new String(bytes.toArray,java.nio.charset.StandardCharsets.UTF_8)
        case _ => throw TransferFailure(Refusal.InvalidRecord,Some(r.kind))
      }
      r.fact(adoption,nativeKey(row),"id=? AND document=? AND source=? AND adopted_at=?::timestamptz",row.id,document,
        if (row.reported) "reported" else "declared",r.timestamp(row.adoptedAt))
    case row: Record.Space =>
      semantic(r,spaces,nativeKey(row),"descriptor",row.descriptor)
      r.need(spaceDescriptor(r,row.id,nativeKey(row)).dimensions == row.width,Refusal.InvalidRecord)
    case row: Record.Profile =>
      r.fact(profiles,nativeKey(row),"embedding_space=? AND policy=?",row.space,row.policy)
      semantic(r,profiles,nativeKey(row),"descriptor",row.descriptor)
      val space = spaceDescriptor(r,row.space,Vector(row.space))
      if (row.policy == chronicle.IndexPolicy.ContextAwareProblemsV1.toString) {
        val descriptor = admittedJson(r,profiles,nativeKey(row),"descriptor")
        r.need(IndexProfileCatalog.contextAware(space,descriptor).profile == row.id,Refusal.InvalidRecord)
      }
    case row: Record.OwnerTarget =>
      owner(r,row.owner); profile(r,row.profile)
      r.fact(targets,nativeKey(row),"profile=? AND epoch=? AND epoch>=0",row.profile,row.epoch)
    case row: Record.SpaceChange =>
      r.fact(profiles,Vector(row.profile),"embedding_space=?",row.space)
      r.need(r.has(spaces,row.space))
      r.fact(order("ch_embedding_space_changes","id"),nativeKey(row),"""changed_at=?::timestamptz AND profile=? AND embedding_space=?
        AND earlier_profiles=? AND owners=? AND jobs_ended=? AND jobs_queued=? AND failures_carried=? AND runs_continued=? AND chains_dropped=?""",
        r.timestamp(row.changedAt),row.profile,row.space,row.earlierProfiles,row.owners,row.jobsEnded,row.jobsQueued,row.failuresCarried,row.runsContinued,row.chainsDropped)
    case row: Record.Source =>
      owner(r,row.owner)
      val (published,args) = r.optEq("published",row.published)
      r.fact(sources,nativeKey(row),s"owner=? AND source_key=? AND revision=? AND tombstone=? AND $published",
        (Vector[Sql.Param](row.owner,row.sourceKey,row.revision,row.tombstone) ++ args)*)
      if (row.tombstone) r.need(row.published.isEmpty)
      else if (row.revision > 0) r.need(r.has(revisions,row.session,row.revision))
      row.published.foreach { g =>
        r.need(!r.has(stages,g),Refusal.UnrepresentableStaging)
        r.fact(generations,Vector(g),"session_id=? AND revision<=? AND NOT retired",row.session,row.revision)
      }
    case row: Record.Revision =>
      val at = revisionKey(row.id)
      r.fact(sources,Vector(row.id.session),"NOT tombstone AND revision>=?",row.id.revision)
      r.fact(revisions,at,"binding_id=?",row.binding)
      val (digest,args) = r.optEq("coalesce(envelope->>'digest',snapshot->>'digest')",row.digest)
      r.fact(revisions,at,digest,args*)
      row.origin match {
        case ArchiveOrigin.Legacy(id) =>
          r.need(id == row.id && row.prefix.isEmpty)
          r.fact(revisions,at,"epoch IS NULL AND jsonb_array_length(snapshot->'messages')=?",row.messages)
          r.need(fileCount(r,row.id) == row.files)
        case ArchiveOrigin.Epoch(e) =>
          r.fact(epochs,Vector(e),"session_id=?",row.id.session)
          val p = row.prefix.getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
          r.need(row.messages == p.messageCount && row.files == 1)
          epochPrefix(r,at,e,p)
      }
      placement match {
        case Placement.Store => r.fact(revisions,at,"files_binding IS NULL")
        case Placement.Files(binding) =>
          r.fact(revisions,at,"files_binding=decode(?,'hex') AND files_count=?",PostgresFileRows.hex(binding.encode),row.files)
          // Product manifest enumeration reads ALL rows for this binding, not only its declared slots.
          r.admit(fileManifest)
          val surplus = r.one(Query(s"SELECT 1 FROM ONLY ${r.table(fileManifest)} WHERE revision_binding=? AND file_index>=? ORDER BY file_index LIMIT 1",
            Vector(row.binding,row.files)))(_.getInt(1))
          r.need(surplus.isEmpty,Refusal.ManifestMismatch)
      }
    case row: Record.IngestReceipt =>
      owner(r,row.owner); receiptIdentity(r,row)
    case row: Record.TerminalUpload => terminal(r,row,placement)
    case row: Record.UploadPart => uploadPart(r,row)
    case row: Record.Job =>
      r.need(r.has(revisions,row.revision.session,row.revision.revision)); profile(r,row.profile)
      val fields = Vector(
        r.optEq("error",row.error),r.optEq("failure_stage",row.failureStage),r.optEq("total_windows",row.totalWindows),
        r.optEq("transient_range",row.transientRange),r.optEq("bulk",row.bulk))
      val times = Vector(
        r.timestampEq("CASE WHEN state='Queued' THEN lease_until END",row.holdUntil),r.timestampEq("waiting_since",row.waitingSince))
      val conditions = (fields ++ times).map(_._1).mkString(" AND ")
      r.fact(jobs,nativeKey(row),s"""session_id=? AND revision=? AND profile=? AND run_id=? AND state=? AND fence=? AND indexing_epoch=?
        AND attempts=? AND completed_windows=? AND annotation_retry_epoch=? AND transient_failures=? AND $conditions""",
        (Vector[Sql.Param](row.revision.session,row.revision.revision,row.profile,row.run,row.state.toString,row.fence,row.indexingEpoch,
          row.attempts,row.completedWindows,row.retryEpoch,row.transientFailures) ++ (fields ++ times).flatMap(_._2))*)
    case row: Record.Collector =>
      owner(r,row.owner)
      val o = order("ch_collector_progress","owner","collector_id")
      r.fact(o,nativeKey(row),"sequence=? AND received_at=?::timestamptz",row.sequence,r.timestamp(row.receivedAt))
      semantic(r,o,nativeKey(row),"report",row.report)
    case row: Record.CohortRequest =>
      owner(r,row.owner); profile(r,row.targetProfile)
      r.fact(cohorts,nativeKey(row),"target_profile=? AND selection_hash=? AND created_at=?::timestamptz",row.targetProfile,row.selectionHash,r.timestamp(row.createdAt))
      semantic(r,cohorts,nativeKey(row),"result",row.result)
    case row: Record.CohortMember => cohort(r,row)
    case row: Record.Continuation => continuation(r,row)
    case row: Record.Checkpoint => storedCheckpoint(r,row)
    case row: Record.CheckpointRef => reference(r,row)
    case row: Record.Partial => partial(r,row)
    case row: Record.Attempt => attempt(r,row)
    case row: Record.ActiveChain =>
      workScope(r,row.window.run)
      val (chain,args) = r.optEq("active_chain",row.chain)
      r.fact(chains,nativeKey(row),chain,args*)
      row.chain.foreach(c => r.fact(partials,windowKey(row.window),"chain_id=?",c))
    case _ => throw TransferFailure(Refusal.SourceLayout,Some(rec.kind))
  }

  private def epochPrefix(r: Read, at: Position, epoch: UUID, prefix: Prefix): Unit = {
    // message_time is stored as the product's Instant string, not a PostgreSQL timestamptz.
    val (time,args) = r.optEq("message_time",prefix.messageTime.map(_.toString))
    r.fact(revisions,at,s"""epoch=? AND message_count=? AND record_count=? AND raw_bytes=? AND message_bytes=? AND fragment_count=?
      AND message_chain=decode(?,'hex') AND $time""",
      (Vector[Sql.Param](epoch,prefix.messageCount,prefix.recordCount,prefix.rawBytes,prefix.messageBytes,prefix.fragmentCount,
        prefix.messageChain.hex) ++ args)*)
  }
  private def terminal(r: Read, row: Record.TerminalUpload, placement: Placement): Unit = {
    owner(r,row.owner)
    val at = nativeKey(row); val b = row.base; val e = row.end
    val (failure,fa) = r.optEq("failure",row.failure)
    val (time,ta) = r.optEq("message_time",e.messageTime.map(_.toString))
    val (root,rootArgs) = placement match {
      case Placement.Store => ("files_binding IS NULL",Vector.empty[Sql.Param])
      case Placement.Files(binding) => ("files_binding=decode(?,'hex')",Vector[Sql.Param](PostgresFileRows.hex(binding.encode)))
    }
    r.fact(uploads,at,s"""owner=? AND source_key=? AND request_id=? AND attempt=? AND session_id=? AND epoch=? AND append=?
      AND phase=? AND declaration_digest=? AND base_count=? AND base_raw_bytes=? AND base_records=?
      AND base_message_bytes=? AND base_fragment_count=? AND base_count+messages=? AND base_raw_bytes+raw_bytes=?
      AND base_records+records=? AND base_message_bytes+message_bytes=? AND base_fragment_count+fragment_count=?
      AND raw_state=decode(?,'hex') AND message_chain=decode(?,'hex') AND parts=? AND max_record_index=?
      AND expires_at=?::timestamptz AND terminal_at=?::timestamptz AND $failure AND $time AND $root""",
      (Vector[Sql.Param](row.owner,row.sourceKey,row.request,row.attempt,row.session,row.epoch,row.append,row.terminal.toString,
        row.declarationDigest,b.messageCount,b.rawBytes,b.recordCount,b.messageBytes,b.fragmentCount,e.messageCount,e.rawBytes,e.recordCount,
        e.messageBytes,e.fragmentCount,PostgresFileRows.hex(e.rawState.toArray),PostgresFileRows.hex(e.messageChain.bytes.toArray),row.parts,
        row.maxRecordIndex,r.timestamp(row.expiresAt),r.timestamp(row.terminalAt)) ++ fa ++ ta ++ rootArgs)*)
    semantic(r,uploads,at,"declaration",row.declaration)
    val committed = row.terminal == Terminal.Committed
    r.need(row.receipt.isDefined == committed,Refusal.InvalidRecord)
    val existing = r.point(sources,Vector(row.session),"1")(_.getInt(1)).nonEmpty
    if (existing || committed) r.fact(sources,Vector(row.session),"owner=? AND source_key=?",row.owner,row.sourceKey)
    row.receipt.foreach { value =>
      semantic(r,uploads,at,"receipt",value)
      val rec = Vector[Sql.Param](row.owner,row.sourceKey,row.request)
      r.admit(uploads)
      r.fact(receipts,rec,s"""digest=? AND result->>'sessionId'=? AND result=(SELECT receipt FROM ONLY ${r.table(uploads)} WHERE id=?)""",
        row.declarationDigest,row.session.toString,row.upload)
      if (!r.point(sources,Vector(row.session),"tombstone")(_.getBoolean(1)).contains(true)) {
        val number = r.point(receipts,rec,"""CASE WHEN result->>'revision' ~ '^[0-9]{1,10}$' THEN (result->>'revision')::bigint END""")(_.getLong(1))
        r.need(number.exists(n => n > 0 && n <= Int.MaxValue))
        r.fact(epochs,Vector(row.epoch),"session_id=?",row.session)
        val atRevision = Vector[Sql.Param](row.session,number.get)
        epochPrefix(r,atRevision,row.epoch,e)
        // Both rows keep the state the commit writer copied, including the compact Files form.
        // The reconstructed tail on a Revision record is not a native comparison operand.
        r.fact(revisions,atRevision,s"raw_state=(SELECT raw_state FROM ONLY ${r.table(uploads)} WHERE id=?)",row.upload)
      }
    }
    if (committed && row.parts > 0) {
      r.need(r.has(parts,row.upload,0))
      r.fact(parts,Vector(row.upload,row.parts-1),"messages_end+?=? AND raw_end+?=? AND records_end+?=?",
        b.messageCount,e.messageCount,b.rawBytes,e.rawBytes,b.recordCount,e.recordCount)
    }
  }
  private def uploadPart(r: Read, row: Record.UploadPart): Unit = {
    r.admit(uploads)
    r.fact(parts,nativeKey(row),s"""sha256=? AND EXISTS(SELECT 1 FROM ONLY ${r.table(uploads)} u WHERE u.id=?
      AND u.phase<>'Open' AND ?>=0 AND ?<u.parts
      AND messages_end+u.base_count=? AND raw_end+u.base_raw_bytes=? AND records_end+u.base_records=?)""",
      row.sha256,row.upload,row.position,row.position,row.messageEnd,row.rawEnd,row.recordEnd)
    if (row.position > 0 && r.point(uploads,Vector(row.upload),"phase='Committed'")(_.getBoolean(1)).contains(true)) {
      val prev = r.point(parts,Vector(row.upload,row.position-1),"messages_end,raw_end,records_end")(x => (x.getInt(1),x.getLong(2),x.getInt(3)))
      val cur = r.point(parts,nativeKey(row),"messages_end,raw_end,records_end")(x => (x.getInt(1),x.getLong(2),x.getInt(3)))
      r.need(prev.exists((m,b,n) => cur.exists((cm,cb,cn) => m<=cm && b<=cb && n<=cn)),Refusal.InvalidDensity)
    }
  }

  private final case class JobScope(session: UUID, revision: Int, profile: String, current: UUID,
    state: String, fence: Long, retry: Long) {
    def ended: Boolean = state == "Complete" || state == "Failed"
  }
  private def jobScope(r: Read, job: UUID): Option[JobScope] = {
    import PostgresFrozenTransferRead.{NativeBytes,accountFieldBytes}
    r.point(jobs,Vector(job),s"""session_id,revision,CASE WHEN ${accountFieldBytes("profile")}<=$NativeBytes THEN profile END,
      run_id,state,fence,annotation_retry_epoch""") { x =>
      val profile = Option(x.getString(3)).getOrElse(throw TransferFailure(Refusal.Limit,Some(r.kind)))
      JobScope(r.uuid(x,1),x.getInt(2),profile,r.uuid(x,4),x.getString(5),x.getLong(6),x.getLong(7))
    }
  }
  private def workScope(r: Read, run: Run): JobScope = {
    val j = jobScope(r,run.job).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
    r.fact(revisions,Vector(j.session,j.revision),s"binding_id IS NOT NULL AND coalesce(envelope->>'digest',snapshot->>'digest') ~ '$sha'")
    profile(r,j.profile)
    j
  }
  private def ended(r: Read, j: JobScope, run: UUID): Boolean =
    run != j.current || j.state == "Complete" || j.state == "Failed" &&
      r.point(sources,Vector(j.session),"revision")(_.getInt(1)).exists(_ > j.revision)

  private def compatible(r: Read, first: String, second: String): Unit = {
    r.admit(profiles)
    r.fact(profiles,Vector(first),s"""EXISTS(SELECT 1 FROM ONLY ${r.table(profiles)} p WHERE p.profile=?
      AND p.policy=${r.table(profiles)}.policy AND p.descriptor=${r.table(profiles)}.descriptor)""",second)
  }
  private def cohort(r: Read, row: Record.CohortMember): Unit = {
    owner(r,row.owner)
    val o = cohortMembers
    val (previous,p) = r.optEq("previous_generation",row.previous)
    val (completed,c) = r.optEq("completed_generation",row.completed)
    val (retirement,t) = r.optEq("retirement_generation",row.retirement)
    r.fact(o,nativeKey(row),s"revision=? AND job_id=? AND run_id=? AND target_epoch=? AND $previous AND $completed AND $retirement",
      (Vector[Sql.Param](row.revision,row.run.job,row.run.run,row.targetEpoch) ++ p ++ c ++ t)*)
    r.need(r.has(cohorts,row.owner,row.request))
    r.fact(sources,Vector(row.session),"owner=? AND revision>=?",row.owner,row.revision)
    val gone = r.point(sources,Vector(row.session),"tombstone")(_.getBoolean(1)).contains(true)
    if (!gone) {
      val scope = workScope(r,row.run)
      r.need(scope.session == row.session && scope.revision == row.revision)
      r.fact(cohorts,Vector(row.owner,row.request),"target_profile=?",scope.profile)
      // Cohort history pins real publications, including retired identities, never private stages.
      (row.previous.toVector ++ row.completed ++ row.retirement).foreach(g => r.need(!r.has(stages,g),Refusal.UnrepresentableStaging))
      row.previous.foreach(g => r.fact(generations,Vector(g),"session_id=? AND revision<=?",row.session,row.revision))
      row.completed.foreach(g => r.fact(generations,Vector(g),"session_id=? AND revision=? AND profile=? AND run_id=?",
        row.session,row.revision,scope.profile,row.run.run))
      row.retirement.foreach(g => r.fact(generations,Vector(g),"session_id=? AND revision>=? AND profile=?",row.session,row.revision,scope.profile))
    }
  }
  private def continuation(r: Read, row: Record.Continuation): Unit = {
    val next = workScope(r,row.run); val donor = workScope(r,row.ended)
    r.need(next.session == donor.session && next.revision == donor.revision && row.run.run != row.ended.run &&
      ended(r,donor,row.ended.run))
    compatible(r,next.profile,donor.profile)
    r.fact(continuations,nativeKey(row),"ended_job=? AND ended_run=?",row.ended.job,row.ended.run)
  }
  private def storedCheckpoint(r: Read, row: Record.Checkpoint): Unit = {
    workScope(r,row.id.run)
    val at = checkpointKey(row.id)
    r.need(!r.has(refs,at*))
    val (content,args) = r.optEq("content_hash",row.contentHash)
    r.need(row.id.stage == Stage.Annotation && row.id.part == 0 || row.id.stage == Stage.Embedding && row.contentHash.isEmpty)
    r.fact(own,at,s"input_hash=? AND output_hash=? AND input_hash ~ '$sha' AND output_hash ~ '$sha' AND $content",
      (Vector[Sql.Param](row.inputHash,row.outputHash) ++ args)*)
  }
  private def reference(r: Read, row: Record.CheckpointRef): Unit = {
    val holder = workScope(r,row.id.run); val donor = workScope(r,row.source.run)
    r.need(row.id.stage == Stage.Annotation && row.id.part == 0 && row.source.stage == Stage.Annotation && row.source.part == 0)
    r.need(row.id.run != row.source.run && holder.session == donor.session && ended(r,donor,row.source.run.run))
    compatible(r,holder.profile,donor.profile)
    r.need(!r.rebuildMember(row.id.run))
    r.need(!r.has(own,checkpointKey(row.id)*))
    r.fact(refs,checkpointKey(row.id),s"""(source_job,source_run,source_stage,source_window,source_part)=(?,?,?,?,?)
      AND input_hash=? AND output_hash=? AND input_hash ~ '$sha' AND output_hash ~ '$sha'""",
      (checkpointKey(row.source) ++ Vector(row.inputHash,row.outputHash))*)
    // Carried, not recomputed: both reuse writers store the holder's own run-bound input hash.
    // It need not match the donor's input hash even for same-profile content reuse.
    r.fact(own,checkpointKey(row.source),"output_hash=?",row.outputHash)
  }
  private def requireDonorRoute(c: Census, row: Record.CheckpointRef): IO[Unit] = {
    val kind = Kind.CheckpointRef
    c.read(kind) { r =>
      val named = r.point(own,checkpointKey(row.source),s"content_hash ~ '$sha' OR content_hash IS NULL")(_.getBoolean(1))
      r.need(named.contains(true),Refusal.InvalidRecord)
      val keyed = r.point(own,checkpointKey(row.source),"content_hash IS NOT NULL")(_.getBoolean(1)).contains(true)
      Option.unless(keyed)(workScope(r,row.id.run).profile)
    }.flatMap {
      case None => IO.unit
      case Some(holder) =>
        // Missing content key requires the second-space route. There is no index on annotation identity;
        // seek the registry in bounded batches instead of joining or retaining the whole registry.
        def scan(after: Option[Position]): IO[Unit] = c.read(kind) { r =>
          import PostgresFrozenTransferRead.{NativeBytes,accountFieldBytes}
          r.admit(profiles)
          val table = r.table(profiles)
          val query = r.next(profiles,after,s"""CASE WHEN ${accountFieldBytes("profile")}<=$NativeBytes THEN profile END,
            EXISTS(SELECT 1 FROM ONLY $table h WHERE h.profile=? AND h.policy=$table.policy AND h.descriptor=$table.descriptor
              AND h.embedding_space<>$table.embedding_space)""",Vector(holder))
          r.one(query) { x =>
            val next = Option(x.getString(1)).getOrElse(throw TransferFailure(Refusal.Limit,Some(kind)))
            x.getBoolean(2) -> next
          }.getOrElse(throw TransferFailure(Refusal.MissingLink,Some(kind)))
        }.flatMap((found,last) => if (found) IO.unit else scan(Some(Vector(last))))
        scan(None)
    }
  }
  private def attempt(r: Read, row: Record.Attempt): Unit = {
    val j = workScope(r,row.window.run)
    val at = nativeKey(row)
    r.need(row.attempt > 0 && row.fence >= 0 && row.fence <= j.fence)
    if (row.attempt > 1) r.fact(attempts,windowKey(row.window) :+ (row.attempt-1),"input_hash=?",row.inputHash)
    val (rejection,a) = r.optEq("rejection_reason",row.rejection)
    val (continuations,b) = r.optEq("accepted_continuations",row.acceptedContinuations)
    val (kept,c) = r.optEq("continued_kept_hash",row.continuedKeptHash)
    val (chain,d) = r.optEq("chain_id",row.chain)
    r.fact(attempts,at,s"input_hash=? AND input_hash ~ '$sha' AND fence=? AND $rejection AND $continuations AND $kept AND $chain",
      (Vector[Sql.Param](row.inputHash,row.fence) ++ a ++ b ++ c ++ d)*)
    r.need(row.continuedKeptHash.isDefined == row.chain.isDefined)
    if (row.acceptedContinuations.nonEmpty && j.current == row.window.run.run && j.retry == row.window.retry) {
      val checkpoint = CheckpointId(row.window.run,Stage.Annotation,row.window.window,0)
      r.fact(own,checkpointKey(checkpoint),"input_hash=?",row.inputHash)
    }
  }
  private def partial(r: Read, row: Record.Partial): Unit = {
    val j = workScope(r,row.window.run)
    val at = windowKey(row.window)
    r.need(j.profile == row.profile && row.stops.size == row.continuations && row.stops.lastOption.contains(row.coveredFragments) &&
      row.stops.zip(0 +: row.stops).forall((end,start) => end > start))
    r.fact(partials,at,"""profile=? AND content_hash=? AND input_hash=? AND attempt=? AND window_fragments=? AND covered_fragments=?
      AND continuations=? AND stops=?::integer[] AND chain_id=? AND format=? AND kept_hash=?""", row.profile,row.contentHash,row.inputHash,
      row.attempt,row.windowFragments,row.coveredFragments,row.continuations,row.stops.mkString("{",",","}"),row.chain,row.format,row.keptHash)
    semantic(r,partials,at,"kept",row.kept)
    r.fact(attempts,at :+ row.attempt,"input_hash=? AND chain_id=? AND continued_kept_hash=?",row.inputHash,row.chain,row.keptHash)
    // A clear marker intentionally makes a kept row history rather than resumable work.
    r.fact(chains,at,"active_chain IS NULL OR active_chain=?",row.chain)
  }

  private final class Census(fence: PostgresTransferFence, frozen: Frozen, root: Option[RootBorrow],
    page: (Kind,Option[Cursor],Bounds) => IO[Page], bounds: Bounds) {
    private val snapshot = ExportWitness.Source(frozen).snapshot
    // A row can owe several index probes even when its manifest frame is small.
    val slots: Int = math.min(bounds.records,NativeProbeRows)
    def read[A](kind: Kind)(f: Read => A): IO[A] = checked(fence,frozen,root)(s => f(new Read(s,kind)))
    def walk[A](kind: Kind, start: A)(consume: (Read,A,Page) => A): IO[A] =
      stream(kind,start)((state,got) => read(kind)(r => consume(r,state,got)))
    def stream[A](kind: Kind, start: A)(consume: (A,Page) => IO[A]): IO[A] = {
      def step(after: Option[Cursor], state: A): IO[A] = IO.defer {
        val bounded = bounds.copy(records=slots)
        page(kind,after,bounded).flatMap { got =>
          got.check(kind,after,snapshot,bounded)
          consume(state,got).flatMap { next =>
            got.next.fold(IO.pure(next))(cursor => step(Some(cursor),next))
          }
        }
      }
      step(None,start)
    }
    def count(kind: Kind)(validate: (Read,Record) => Unit): IO[Long] = walk(kind,0L) { (r,count,page) =>
      page.records.foreach(validate(r,_)); Math.addExact(count,page.records.size.toLong)
    }
    def native[K,A](kind: Kind, order: Ordered, cols: String, start: A)(decode: ResultSet => K,
      key: K => Position)(consume: (Read,A,K) => A): IO[A] = {
      def step(after: Option[Position], n: A): IO[A] = IO.defer {
        checked(fence,frozen,root) { s =>
          val r = new Read(s,kind); r.admit(order)
          val cut = seek(order,after)
          val rows = Sql.rows(s.connection,s"SELECT $cols FROM ONLY ${r.table(order)} ${cut.where} ORDER BY ${order.orderBy} LIMIT ?",
            (cut.args :+ slots)*)(decode)
          rows.lastOption.map(key) -> rows.foldLeft(n)((acc,row) => consume(r,acc,row))
        }.flatMap { (last,next) => last.fold(IO.pure(next))(at => step(Some(at),next)) }
      }
      step(None,start)
    }
    def equal(kind: Kind, expected: Long, actual: Long): IO[Unit] =
      IO(requireRead(expected == actual,Refusal.ManifestMismatch,kind))
  }

  private val recordsOrder = order("ch_epoch_records","epoch","record_index","record_key")
  private val messagesOrder = order("ch_epoch_messages","epoch","position")
  private val fileManifest = order("ch_file_manifest","revision_binding","file_index")
  private val fileSources = order("ch_file_sources","source")
  private val fileEpochs = order("ch_file_epochs","source","epoch","file_index")
  private val pieceLinks = order("ch_problem_pieces","generation","chunk_id")
  private val chunk = order("ch_chunks","id")
  private val passage = order("ch_problem_passages","generation","ordinal")
  private val span = order("ch_problem_spans","generation","passage_id","ordinal")
  private val context = order("ch_context_spans","generation","ordinal")
  private val publicationTag = order("ch_generation_tags","generation","tag")
  private val tagDelta = order("ch_lineage_tag_deltas","generation","tag")
  private val flatChildren = Vector(Kind.Passage -> passage,Kind.Span -> span,Kind.Context -> context,
    Kind.PublicationTag -> publicationTag,Kind.TagDelta -> tagDelta)
  private val lineage = order("ch_generation_lineage","generation")

  /** A referenced epoch has a committed cut. Its first index hit only seeds point probes on the
    * owner's revision key; neither counting a prefix nor finding its last cut requires scanning it. */
  private def epochRevision(r: Read, epoch: UUID, session: UUID): Option[Int] = {
    r.admit(revisions)
    val ready = r.one(Query("""SELECT EXISTS(SELECT 1 FROM pg_catalog.pg_index i
      JOIN pg_catalog.pg_class t ON t.oid=i.indrelid JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
      JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid JOIN pg_catalog.pg_am am ON am.oid=ix.relam
      WHERE n.nspname=? AND t.relname=? AND am.amname='btree' AND i.indisvalid AND i.indisready AND i.indnkeyatts=2
      AND pg_catalog.pg_get_indexdef(i.indexrelid,1,true)='epoch' AND pg_catalog.pg_get_indexdef(i.indexrelid,2,true)='message_count'
      AND pg_catalog.pg_get_expr(i.indpred,i.indrelid)='(epoch IS NOT NULL)')""",Vector(r.s.schema,revisions.relation)))(_.getBoolean(1))
    r.need(ready.contains(true),Refusal.SourceLayout)
    r.one(Query(s"SELECT session_id,revision FROM ONLY ${r.table(revisions)} WHERE epoch=? ORDER BY message_count LIMIT 1",Vector(epoch))) { x =>
      r.need(r.uuid(x,1)==session); x.getInt(2)
    }.map { start =>
      var lo = start
      var hi = r.point(sources,Vector(session),"revision")(_.getInt(1)).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
      r.need(lo > 0 && lo <= hi)
      while (lo < hi) {
        val next = (lo.toLong+(hi.toLong-lo+1)/2).toInt
        if (r.point(revisions,Vector(session,next),"epoch")(x => r.uuid(x,1)).contains(epoch)) lo = next
        else hi = next-1
      }
      lo
    }
  }
  private def epochCut(r: Read, epoch: UUID): RevisionId = {
    val session = r.point(epochs,Vector(epoch),"session_id")(x => r.uuid(x,1))
      .getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
    RevisionId(session,epochRevision(r,epoch,session).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind))))
  }
  private def fileCount(r: Read, revision: RevisionId): Int =
    r.point(revisions,revisionKey(revision),"""CASE WHEN files_binding IS NOT NULL THEN files_count
      WHEN epoch IS NOT NULL THEN 1 WHEN jsonb_typeof(snapshot->'files')='array' THEN jsonb_array_length(snapshot->'files') END""") { x =>
      val count = x.getInt(1); r.need(!x.wasNull() && count >= 0,Refusal.InvalidRecord); count
    }.getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
  private def fileCut(r: Read, id: RevisionId, origin: ArchiveOrigin, slot: Int, ref: ValueRef, path: Option[String], placement: Placement): Unit = {
    r.need(slot >= 0 && slot < fileCount(r,id))
    val (physical, digestCondition, digestArgs) = origin match {
      case ArchiveOrigin.Legacy(rev) =>
        r.need(rev == id); r.fact(revisions,revisionKey(id),"epoch IS NULL")
        val binding = r.point(revisions,revisionKey(id),"binding_id")(x => r.uuid(x,1)).get
        val field = s"ARRAY['files','$slot']"
        val (pathCheck,args) = path.fold("true" -> Vector.empty[Sql.Param])(p => s"(snapshot #> $field)->>'path'=?" -> Vector[Sql.Param](p))
        (binding,s"(snapshot #> $field)->>'sha256'=? AND octet_length((snapshot #> $field)->>'content')=? AND $pathCheck",
          Vector[Sql.Param](ref.sha256.hex,ref.length) ++ args)
      case ArchiveOrigin.Epoch(epoch) =>
        r.fact(epochs,Vector(epoch),"session_id=?",id.session)
        path.foreach(p => r.fact(epochs,Vector(epoch),"raw_path=?",p))
        r.need(slot == 0)
        (epoch,"epoch=? AND raw_bytes=? AND envelope->>'digest'=?",Vector[Sql.Param](epoch,ref.length,ref.sha256.hex))
    }
    placement match {
      case Placement.Store => r.fact(revisions,revisionKey(id),digestCondition,digestArgs*)
      case Placement.Files(binding) =>
        val bid = r.point(revisions,revisionKey(id),"binding_id")(x => r.uuid(x,1)).get
        val (pathEq,args) = path.fold("true" -> Vector.empty[Sql.Param])(p => "path=?" -> Vector[Sql.Param](p))
        r.fact(fileManifest,Vector(bid,slot),s"source=? AND epoch=? AND committed_end=? AND sha256=decode(?,'hex') AND $pathEq",
          (Vector[Sql.Param](id.session,physical,ref.length,ref.sha256.hex) ++ args)*)
        r.fact(fileSources,Vector(id.session),"NOT retired AND binding=decode(?,'hex')",PostgresFileRows.hex(binding.encode))
        r.fact(fileEpochs,Vector(id.session,physical,slot),"published AND frontier>=?",ref.length)
        if (origin.isInstanceOf[ArchiveOrigin.Epoch]) r.fact(revisions,revisionKey(id),digestCondition,digestArgs*)
    }
  }
  private def originLink(r: Read, row: Record.Origin): Unit = row.id match {
    case ArchiveOrigin.Legacy(id) =>
      r.need(row.session == id.session && row.recordEnd == 0 && row.rawPath.isEmpty)
      r.fact(revisions,revisionKey(id),"epoch IS NULL AND jsonb_array_length(snapshot->'messages')=?",row.messageEnd)
    case ArchiveOrigin.Epoch(e) =>
      val cut = epochCut(r,e)
      r.need(row.session == cut.session)
      val (path,args) = r.optEq("raw_path",row.rawPath)
      r.fact(epochs,Vector(e),path,args*)
      r.fact(revisions,revisionKey(cut),"epoch=? AND message_count=? AND record_count=?",e,row.messageEnd,row.recordEnd)
  }

  private final case class Disposition(identity: Boolean, payload: Boolean, flat: Boolean)
  private def disposition(r: Read, id: UUID): Disposition = {
    val g = r.point(generations,Vector(id),"session_id,revision,run_id,lineage,lineage_version IS NOT NULL,retired") { x =>
      (r.uuid(x,1),x.getInt(2),r.uuid(x,3),Option(r.uuid(x,4)),x.getBoolean(5),x.getBoolean(6))
    }.getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
    val (session,rev,run,ancestor,versioned,retired) = g
    r.point(stages,Vector(id),"job_id,run_id")(x => Run(r.uuid(x,1),r.uuid(x,2))) match {
      case None =>
        r.need(ancestor.nonEmpty || !versioned,Refusal.InvalidRecord)
        Disposition(true,!retired,false)
      case Some(staging) =>
        val published = r.point(sources,Vector(session),"published")(x => Option(r.uuid(x,1)))
        r.need(published.nonEmpty)
        r.need(!published.flatten.contains(id) && !versioned,Refusal.UnrepresentableStaging)
        val j = jobScope(r,staging.job).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
        if (!j.ended && j.current == staging.run && staging.run != id) {
          r.fact(jobs,Vector(staging.job),"state='Queued'")
          r.need(j.session == session && j.revision == rev && run == staging.run)
          r.fact(generations,Vector(id),"profile=?",j.profile)
          val flat = ancestor.isEmpty && !retired
          Disposition(flat,flat,flat)
        } else Disposition(false,false,false)
    }
  }
  private def generationLink(r: Read, row: Record.Generation): Unit = {
    r.need(disposition(r,row.id.id).identity,Refusal.UnrepresentableStaging)
    val at = Vector[Sql.Param](row.id.id)
    val (run,ra) = r.optEq("run_id",row.run)
    val (format,fa) = r.optEq("passage_format",row.format)
    r.fact(generations,at,s"session_id=? AND revision=? AND profile=? AND retired=? AND passage_count=? AND $run AND $format",
      (Vector[Sql.Param](row.id.session,row.revision,row.profile,row.retired,row.passageCount) ++ ra ++ fa)*)
    if (row.lineage.isEmpty) r.fact(generations,at,"lineage_version IS NULL")
    row.lineage.foreach { l =>
      r.fact(generations,at,"lineage=? AND lineage_version=?",l.id,l.version)
      val (parent,p) = r.optEq("parent",l.parent)
      val (last,la) = r.optEq("last_window",l.lastWindow)
      r.fact(lineage,at,s"pieces=? AND $parent AND $last AND (cut IS NOT NULL)=?",(Vector[Sql.Param](l.pieces) ++ p ++ la :+ l.cut.isDefined)*)
      l.cut.foreach(semantic(r,lineage,at,"cut",_))
      if (!row.retired) (Vector(l.id) ++ l.parent).foreach { g =>
        r.fact(generations,Vector(g),"session_id=? AND NOT retired",row.id.session)
        r.need(!r.has(stages,g),Refusal.UnrepresentableStaging)
      }
    }
    if (!row.retired) { r.need(r.has(revisions,row.id.session,row.revision)); profile(r,row.profile) }
  }
  private def flatChild(r: Read, row: Record): Boolean = {
    def kept(g: UUID): Disposition = {
      val d = disposition(r,g); r.need(d.payload,Refusal.UnrepresentableStaging); d
    }
    row match {
      case p: Record.Piece if kept(p.id.origin).flat =>
        r.fact(pieceLinks,Vector(p.id.origin,p.id.id),"piece_ordinal=?",p.id.ordinal)
        true
      case p: Record.PieceLink if kept(p.origin).flat =>
        r.fact(pieceLinks,Vector(p.origin,p.id),"piece_ordinal=? AND passage_ordinal=?",p.position,p.passageOrdinal)
        r.fact(chunk,Vector(p.id),"generation=?",p.origin)
        r.need(r.has(passage,p.origin,p.passageOrdinal))
        true
      case p: Record.Passage if kept(p.origin).flat =>
        r.fact(passage,Vector(p.origin,p.position),"id=?",p.id); true
      case p: Record.Span if kept(p.origin).flat =>
        flatSpan(r,span,Vector(p.origin,p.passage,p.position),p.bytes); true
      case p: Record.Context if kept(p.origin).flat =>
        flatSpan(r,context,Vector(p.origin,p.position),p.bytes); true
      case p: Record.PublicationTag if kept(p.generation).flat =>
        r.need(r.has(publicationTag,p.generation,p.tag)); true
      case p: Record.TagDelta if kept(p.generation).flat =>
        r.fact(tagDelta,Vector(p.generation,p.tag),"delta=?",p.delta); true
      case _ => false // non-staged piece coverage is owned by publication closure
    }
  }
  private def flatSpan(r: Read, o: Ordered, at: Position, bytes: SpanBytes): Unit =
    r.fact(o,at,"message_id=? AND message_position=? AND start_byte=? AND end_byte=?",bytes.messageId,bytes.position,bytes.start,bytes.end)

  private final case class StageCounts(identities: Long, links: Long, children: Map[Kind,Long]) {
    def expected(kind: Kind): Long = if (kind == Kind.Piece || kind == Kind.PieceLink) links else children.getOrElse(kind,0L)
  }
  private def flatChildCount(c: Census, stage: UUID, kind: Kind, o: Ordered): IO[Long] = {
    val tail = o.columns.tail
    val textKey = tail == Vector("tag")
    def scan(after: Option[Position], count: Long): IO[Long] = c.read(kind) { r =>
      import PostgresFrozenTransferRead.{NativeBytes,accountFieldBytes}
      r.admit(o)
      val seek = after.fold("")(_ => s" AND ${tuple(tail)}>${binds(tail.size)}")
      val projection = if (textKey) s"CASE WHEN ${accountFieldBytes("tag")}<=$NativeBytes THEN tag END" else tail.mkString(",")
      val bound = if (textKey) 1 else c.slots
      val rows = Sql.rows(r.s.connection,s"SELECT $projection FROM ONLY ${r.table(o)} WHERE generation=?$seek ORDER BY ${tail.mkString(",")} LIMIT ?",
        (Vector[Sql.Param](stage) ++ after.toVector.flatten :+ bound)*) { x =>
        tail.indices.map(i => x.getObject(i+1) match {
          case v: UUID => v
          case v: java.lang.Number => v.longValue()
          case v: String => v
          case null if textKey => throw TransferFailure(Refusal.Limit,Some(kind))
          case _ => throw TransferFailure(Refusal.SourceLayout,Some(kind))
        }).toVector
      }
      rows.lastOption -> Math.addExact(count,rows.size.toLong)
    }.flatMap((last,n) => last.fold(IO.pure(n))(pos => scan(Some(pos),n)))
    scan(None,0L)
  }
  private def stageCensus(c: Census): IO[StageCounts] = {
    def links(stage: UUID, after: Option[UUID], count: Long): IO[Long] = c.read(Kind.PieceLink) { r =>
      r.admit(pieceLinks)
      val seek = after.fold("")(_ => " AND chunk_id>?")
      val rows = Sql.rows(r.s.connection,s"""SELECT chunk_id,passage_ordinal FROM ONLY ${r.table(pieceLinks)}
        WHERE generation=?$seek ORDER BY chunk_id LIMIT ?""",(Vector[Sql.Param](stage) ++ after :+ c.slots)*)(x => (r.uuid(x,1),x.getInt(2)))
      rows.foreach { (piece,ordinal) =>
        r.fact(chunk,Vector(piece),"generation=?",stage)
        r.need(r.has(passage,stage,ordinal))
      }
      rows.lastOption.map(_._1) -> Math.addExact(count,rows.size.toLong)
    }.flatMap { (last,next) => last.fold(IO.pure(next))(id => links(stage,Some(id),next)) }
    def walk(after: Option[Position], count: StageCounts): IO[StageCounts] = c.read(Kind.StagedGeneration) { r =>
      r.admit(stages)
      r.one(r.next(stages,after,"generation",Vector.empty))(x => r.uuid(x,1)).map(id => id -> disposition(r,id).flat)
    }.flatMap {
      case None => IO.pure(count)
      case Some((id,false)) => walk(Some(Vector(id)),count)
      case Some((id,true)) =>
        links(id,None,0L).flatMap { n =>
          flatChildren.foldLeftM(count.children) { case (totals,(kind,o)) =>
            flatChildCount(c,id,kind,o).map(size => totals.updated(kind,Math.addExact(totals.getOrElse(kind,0L),size)))
          }.flatMap(totals => walk(Some(Vector(id)),StageCounts(Math.addExact(count.identities,1L),Math.addExact(count.links,n),totals)))
        }
    }
    walk(None,StageCounts(0L,0L,Map.empty))
  }

  private def archivePositions(c: Census): IO[Unit] = {
    def epochKeys(after: Option[Position], count: Long): IO[Long] = c.read(Kind.RecordKey) { r =>
      r.admit(epochs)
      r.one(r.next(epochs,after,"id,session_id",Vector.empty))(x => (r.uuid(x,1),r.uuid(x,2))).map { (epoch,session) =>
        val end = epochRevision(r,epoch,session).map(rev => recordEnd(r,RevisionId(session,rev)))
        epoch -> end
      }
    }.flatMap {
      case None => IO.pure(count)
      case Some((epoch,None)) => epochKeys(Some(Vector(epoch)),count)
      case Some((epoch,Some(end))) =>
        def countKeys(prior: Option[(Int,String)], seen: Long): IO[Long] = c.read(Kind.RecordKey) { r =>
          r.admit(recordsOrder)
          val seek = prior.fold("")(_ => "AND (record_index,record_key)>(?,decode(?,'hex'))")
          val rows = Sql.rows(r.s.connection,s"""SELECT record_index,CASE WHEN octet_length(record_key)=32 THEN encode(record_key,'hex') END FROM ONLY ${r.table(recordsOrder)}
            WHERE epoch=? AND record_index<? $seek ORDER BY record_index,record_key LIMIT ?""",
            (Vector[Sql.Param](epoch,end) ++ prior.toVector.flatMap((i,h) => Vector[Sql.Param](i,h)) :+ c.slots)*) { x =>
            val hash = Option(x.getString(2)).getOrElse(throw TransferFailure(Refusal.InvalidRecord,Some(Kind.RecordKey)))
            x.getInt(1) -> hash
          }
          rows.lastOption -> Math.addExact(seen,rows.size.toLong)
        }.flatMap((last,n) => last.fold(IO.pure(n))(pos => countKeys(Some(pos),n)))
        countKeys(None,count).flatMap(n => epochKeys(Some(Vector(epoch)),n))
    }
    for {
      legacy <- c.native(Kind.Message,revisions,"session_id,revision,epoch IS NULL",0L)(
        x => (x.getObject(1,classOf[UUID]),x.getInt(2),x.getBoolean(3)),x => Vector(x._1,x._2)) { (r,total,k) =>
        if (!k._3) total else Math.addExact(total,cutInt(r,RevisionId(k._1,k._2),"jsonb_array_length(snapshot->'messages')").toLong)
      }
      epoch <- c.native(Kind.Message,epochs,"id,session_id",0L)(
        x => (x.getObject(1,classOf[UUID]),x.getObject(2,classOf[UUID])),x => Vector(x._1)) { (r,total,k) =>
        epochRevision(r,k._1,k._2).fold(total)(rev => Math.addExact(total,cutInt(r,RevisionId(k._2,rev),"message_count").toLong))
      }
      messages <- c.stream(Kind.Message,0L) { (seen,p) => p.records.traverse_ { record => c.read(Kind.Message) { r =>
        val row = record.asInstanceOf[Record.Message]
        r.need(row.position >= 0,Refusal.InvalidRecord)
        row.origin match {
          case ArchiveOrigin.Legacy(id) =>
            r.fact(revisions,revisionKey(id),"epoch IS NULL AND (snapshot->'messages'->?::integer->>'id')=?",row.position,row.id)
          case ArchiveOrigin.Epoch(e) =>
            val cut = epochCut(r,e)
            r.fact(revisions,revisionKey(cut),"message_count>?",row.position)
            r.fact(messagesOrder,Vector(e,row.position),"message_id=? AND value->>'id'=?",row.id,row.id)
        }
      }}.as(Math.addExact(seen,p.records.size.toLong)) }
      _ <- c.equal(Kind.Message,Math.addExact(legacy,epoch),messages)
      needed <- epochKeys(None,0L)
      keys <- c.count(Kind.RecordKey) { (r,record) =>
        val row = record.asInstanceOf[Record.RecordKey]
        row.origin match {
          case ArchiveOrigin.Legacy(_) => r.need(false,Refusal.InvalidRecord)
          case ArchiveOrigin.Epoch(e) =>
            r.need(row.index < recordEnd(r,epochCut(r,e)))
            r.admit(recordsOrder)
            r.need(r.one(Query(s"SELECT 1 FROM ONLY ${r.table(recordsOrder)} WHERE epoch=? AND record_index=? AND record_key=decode(?,'hex')",
              Vector(e,row.index,row.digest.hex)))(_.getInt(1)).nonEmpty)
        }
      }
      _ <- c.equal(Kind.RecordKey,needed,keys)
    } yield ()
  }
  private def cutInt(r: Read, cut: RevisionId, field: String): Int =
    r.point(revisions,revisionKey(cut),field) { x =>
      val n = x.getInt(1); r.need(!x.wasNull() && n >= 0,Refusal.InvalidRecord); n
    }.getOrElse(throw TransferFailure(Refusal.MissingLink,Some(r.kind)))
  private def recordEnd(r: Read, cut: RevisionId): Int = cutInt(r,cut,"record_count")

  private def archiveAndStages(c: Census, placement: Placement, counts: StageCounts): IO[Unit] = for {
    // Legacy roots are revisions; epoch roots are distinct despite repeated cuts. No set of roots survives a page.
    legacy <- c.native(Kind.Origin,revisions,"session_id,revision,epoch IS NULL",0L)(
      x => (x.getObject(1,classOf[UUID]),x.getInt(2),x.getBoolean(3)),x => Vector(x._1,x._2)) {
        (_,n,k) => if (k._3) Math.addExact(n,1L) else n
      }
    epoch <- c.native(Kind.Origin,epochs,"id,session_id",0L)(
      x => (x.getObject(1,classOf[UUID]),x.getObject(2,classOf[UUID])),x => Vector(x._1)) { (r,n,k) =>
        if (epochRevision(r,k._1,k._2).isDefined) Math.addExact(n,1L) else n
      }
    origins <- c.count(Kind.Origin)((r,row) => originLink(r,row.asInstanceOf[Record.Origin]))
    _ <- c.equal(Kind.Origin,Math.addExact(legacy,epoch),origins)
    _ <- archivePositions(c)
    fileCounts <- c.native(Kind.RevisionFile,revisions,"session_id,revision,epoch IS NULL",(0L,epoch))(
      x => (x.getObject(1,classOf[UUID]),x.getInt(2),x.getBoolean(3)),x => Vector(x._1,x._2)) { (r,n,k) =>
        val size = fileCount(r,RevisionId(k._1,k._2)).toLong
        Math.addExact(n._1,size) -> (if (k._3) Math.addExact(n._2,size) else n._2)
      }
    revisionFiles <- c.count(Kind.RevisionFile) { (r,record) =>
      val row = record.asInstanceOf[Record.RevisionFile]
      r.need(row.file == row.origin.file)
      fileCut(r,row.revision,row.origin.origin,row.file,row.prefix,Some(row.path),placement)
    }
    _ <- c.equal(Kind.RevisionFile,fileCounts._1,revisionFiles)
    files <- c.count(Kind.File) { (r,record) =>
      val row = record.asInstanceOf[Record.File]
      val cut = row.id.origin match {
        case ArchiveOrigin.Legacy(id) => id
        case ArchiveOrigin.Epoch(id) => epochCut(r,id)
      }
      fileCut(r,cut,row.id.origin,row.id.file,row.length,None,placement)
    }
    _ <- c.equal(Kind.File,fileCounts._2,files)
    gen <- c.native(Kind.Generation,generations,"id",0L)(x => x.getObject(1,classOf[UUID]),x => Vector(x)) { (r,n,id) =>
      if (disposition(r,id).identity) Math.addExact(n,1L) else n
    }
    emitted <- c.count(Kind.Generation)((r,row) => generationLink(r,row.asInstanceOf[Record.Generation]))
    _ <- c.equal(Kind.Generation,gen,emitted)
    staged <- c.count(Kind.StagedGeneration) { (r,record) =>
      val row = record.asInstanceOf[Record.StagedGeneration]
      r.need(disposition(r,row.generation).flat,Refusal.UnrepresentableStaging)
      r.fact(stages,Vector(row.generation),"job_id=? AND run_id=? AND phase=?",row.run.job,row.run.run,row.phase.toString)
      semantic(r,stages,Vector(row.generation),"resume",row.resume)
    }
    _ <- c.equal(Kind.StagedGeneration,counts.identities,staged)
    _ <- Vector(Kind.Piece,Kind.PieceLink,Kind.Passage,Kind.Span,Kind.Context,Kind.PublicationTag,Kind.TagDelta).traverse_ { k =>
      c.walk(k,0L) { (r,count,page) => Math.addExact(count,page.records.count(flatChild(r,_)).toLong) }.flatMap { actual =>
        c.equal(k,counts.expected(k),actual)
      }
    }
  } yield ()
}

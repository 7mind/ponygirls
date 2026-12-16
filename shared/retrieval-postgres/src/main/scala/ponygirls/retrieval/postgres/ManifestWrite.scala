package ponygirls.retrieval.postgres

import java.sql.{Connection,ResultSet,SQLException}
import java.time.{Instant,OffsetDateTime}
import java.util.UUID
import ponygirls.auth.{IndexingPolicy,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.util.control.NonFatal

private[postgres] object ManifestWrite {
  val ReadChunk = "p.chunk_id,p.body,p.provenance,p.segments"
  val ReadOrdinal = "p.legacy_tie,p.tie_ordinal"
  val ReadPiece = s"$ReadChunk,$ReadOrdinal,vector_send(p.embedding) AS embedding"
  val ReadAnalysis = """json_build_array(ARRAY(SELECT encode(t,'hex') FROM unnest(p.terms) t),p.frequencies,
    ARRAY(SELECT encode(k,'hex') FROM unnest(p.lex_keys) k),p.plain_starts,p.plain_places,p.parts_starts,p.parts_places)::text AS analysis"""
  def analysisMatches(r: ResultSet,chunk: InputChunk): Boolean = {
    import io.circe.Json
    val hex=java.util.HexFormat.of()
    val expected=LexicalColumns.values(chunk).tail.map {
      case Jdbc.BytesArray(xs) => Json.arr(xs.map(x => Json.fromString(hex.formatHex(x)))*)
      case Jdbc.Ints(xs) => Json.arr(xs.map(Json.fromInt)*)
      case Jdbc.Longs(xs) => Json.arr(xs.map(Json.fromLong)*)
      case _ => throw new IllegalStateException("unexpected manifest analysis column")
    }
    io.circe.parser.parse(r.getString("analysis")).contains(Json.arr(expected*))
  }
  def validStored(mode: ManifestMode,vector: Option[List[Double]]): Boolean = mode match {
    case ManifestMode.WordsOnly => vector.isEmpty
    case _ => vector.exists(v => try { ManifestEncoding.vector(mode,v); true } catch { case _: RetrievalError => false })
  }
  val SourceGuardSeed = 71393781L
  private val CollectorGuardSeed = 71393782L
  private val BindingGuardSeed = 71393783L
  private final case class QueueOrigin(at: Option[Instant],purge: Boolean) {
    def sql: String = at.fold("clock_timestamp(),?")(_ => "?,?")
    def args: List[Jdbc.Value] = at.toList :+ purge
  }
  private val FreshRetirement = QueueOrigin(None,false)
  private val FreshPurge = QueueOrigin(None,true)
  private val CollectionUnitSetting = "pony_retrieval.collecting"
  // The two-int space is disjoint from the source guards; negative classes are reserved for these gates.
  private val GateClass = "(code >> 32 | (-2147483648))::integer"
  private val GateKey = "(code << 32 >> 32)::integer"
  private val SourceCode = "SELECT hashtextextended(?,?) AS code"
  private val TrySharedGate = s"pg_try_advisory_xact_lock_shared($GateClass,$GateKey)"
  private val TryCollectorGate = s"SELECT pg_try_advisory_xact_lock($GateClass,$GateKey) FROM ($SourceCode) k"
  private val WriterGuards = s"""WITH gate AS MATERIALIZED (
    SELECT code,CASE WHEN current_setting(?,true)='on' THEN $TrySharedGate
      ELSE EXISTS (SELECT 1 FROM pg_advisory_xact_lock_shared($GateClass,$GateKey)) END AS acquired FROM ($SourceCode) k)
    SELECT CASE WHEN acquired THEN pg_try_advisory_xact_lock(code) ELSE false END FROM gate"""
  val ExportGuards = s"""SELECT CASE WHEN $TrySharedGate THEN pg_try_advisory_xact_lock_shared(code) ELSE false END
    FROM ($SourceCode) k"""

  private def busy(): Nothing = throw StorageFailure(StorageFailureClass.ConflictWithWriter,None)
  private val CapacityState = "54000"
  private val StageWork = "stage"
  private val DescriptionWork = "description"
  private val DetachedWork = "detach"
  private val DetachedDescriptions = "detach-descriptions"
  private val DetachedVersions = "detach-versions"

  final case class Head(pin: ManifestHead,epoch: Long,ownerKeys: String,count: Int,digest: String,admissionOwner: Option[String])
  private final case class Draft(root: String,spec: DescriptionSpec,epoch: Long,next: Int,assigned: Option[String])
  private final case class Stage(spec: StageSpec,root: String,epoch: Long,appended: StageProgress,
    verified: StageProgress,previous: Int,sealedVersion: Boolean,retired: Boolean,parentPin: Option[String],restore: Option[RestoreSpec]) {
    def mode: ManifestMode = ManifestEncoding.storedMode(spec,restore)
  }
  private final case class Slice(first: Int,count: Int,part: String,offset: Int,endDigest: String,
    partDigest: Option[String],partCount: Int,carryDigest: Option[String]) {
    def bounded: Boolean = count>0 && offset>=0 && offset.toLong+count<=partCount && partCount<=ManifestEncoding.PageRows
  }
}

/** All writes take effect in the caller's transaction; source and collection guards have separate domains. */
private[postgres] final class ManifestWrite(c: Connection,index: PostgresRetrieval,ns: String,
  indexing: Option[(IndexingService,IndexingPolicy)],chargeSwitch: () => Unit) {
  import Jdbc.*
  import ManifestEncoding.*
  import ManifestWrite.*

  private def mutation[A](run: => A): A = withMarker(_ => run)

  private def withMarker[A](run: Boolean => A): A = {
    check(c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,"config","manifest writes require read committed")
    val bound=index.manifestMarker(c,true)
    val point=c.setSavepoint()
    try { val result=run(bound); c.releaseSavepoint(point); result }
    catch {
      case NonFatal(error) =>
        try { c.rollback(point); c.releaseSavepoint(point) } catch { case NonFatal(cleanup) => error.addSuppressed(cleanup) }
        error match {
          case e: SQLException if Set("40001","40P01","55P03")(e.getSQLState) => throw StorageFailure(StorageFailureClass.ConflictWithWriter,Some(e))
          case e: SQLException if e.getSQLState=="25P03" => throw StorageFailure(StorageFailureClass.UnitTooLong,Some(e))
          case e: SQLException if e.getSQLState=="57014" && e.getMessage.contains("statement timeout") =>
            throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
          case e: SQLException if e.getSQLState==CapacityState => throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
          case e => throw e
        }
    }
  }
  private def guard(value: String,seed: Long): Unit = {
    if(!one(c,"SELECT pg_try_advisory_xact_lock(hashtextextended(?,?))",value,seed)(_.getBoolean(1)).get) busy()
  }
  private def collectSubject(value: String): Unit = {
    if(!one(c,TryCollectorGate,value,SourceGuardSeed)(_.getBoolean(1)).get) busy()
  }
  private def subject(raw: String): String = {
    val id=source(raw)
    if(!one(c,WriterGuards,CollectionUnitSetting,ns+":"+id,SourceGuardSeed)(_.getBoolean(1)).get) busy()
    id
  }
  def incarnation(id: String): Incarnation = {
    val encoded=source(id)
    index.checkedManifestOne(c,"SELECT epoch,live FROM pony_retrieval_mf_lives WHERE namespace=? AND source_id=?",ns,encoded)(
      r => Incarnation(r.getLong(1),r.getBoolean(2))).getOrElse(Incarnation.Initial)
  }
  private def currentLife(id: String): Incarnation = one(c,
    "SELECT epoch,live FROM pony_retrieval_mf_lives WHERE namespace=? AND source_id=?",ns,id)(r => Incarnation(r.getLong(1),r.getBoolean(2))).getOrElse(Incarnation.Initial)
  private def live(id: String,expected: Incarnation): Unit = if(currentLife(id)!=expected) stale
  private def readPin(version: String,token: String,root: String): ManifestHead = ManifestHead(ManifestPin(unkey(version),token),root)
  private def readHead(r: ResultSet): Head = Head(readPin(r.getString("version"),r.getString("token"),r.getString("root")),
    r.getLong("epoch"),r.getString("owners"),r.getInt("chunk_count"),r.getString("digest"),Option(r.getBytes("admission_owner")).map(x => new String(x,java.nio.charset.StandardCharsets.UTF_8)))
  private val headSql = """SELECT h.*,array_to_string(h.owner_keys,',') AS owners
    FROM pony_retrieval_mf_heads h WHERE namespace=? AND source_id=?"""
  private def current(id: String): Option[Head] = one(c,headSql,ns,id)(readHead)
  def manifestHead(id: String): Option[ManifestHead] = index.checkedManifestOne(c,headSql,ns,source(id))(r => readHead(r).pin)
  private def executable(s: StageSpec,restoring: Boolean): Unit = {
    check(s.rule==LexicalRule.id,"config","manifest lexical rule is not executable")
    s.mode match {
      case ManifestMode.Vectors(p,_) if !restoring => check(index.profile.contains(p),"config","manifest vector profile is not executable")
      case _ => ()
    }
  }
  private def ownerKeys(owners: Set[String]): String = owners.iterator.map(IndexingPreferenceSql.ownerKey).toVector.sorted.mkString(",")
  private def policy(keys: String): (Long,Boolean) = indexing match {
    case None => (0L,true)
    case Some((service,p)) =>
      check(c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,"config","manifest policy requires read committed")
      if(keys.nonEmpty && !IndexingPreferenceSql.tryLockRead(c,service,keys.split(',').toVector)) busy()
      one(c,s"""SELECT ${IndexingPreferenceSql.epochSql(service,"keys")},${IndexingPreferenceSql.allowsAllSql(service,p.defaultEnabled,"keys")}
        FROM (SELECT string_to_array(?,',') AS keys) input""",keys)(r => (r.getLong(1),r.getBoolean(2))).get
  }
  private def descriptionToken(t: DescriptionToken): String = {
    check(t.namespace==index.namespace,"invalid","description names another namespace")
    validFence(t.incarnation,true); opaque(t.request); source(t.source)
  }
  private def stageToken(t: StageToken): String = {
    check(t.namespace==index.namespace,"invalid","stage names another namespace")
    validFence(t.incarnation,true); opaque(t.id); opaque(t.version); source(t.source)
  }
  private val draftScope="d.namespace=? AND d.source_id=? AND d.epoch=? AND d.request_key=? AND NOT d.retired"
  private val draftColumns="d.root,d.spec,d.policy_epoch,d.next,d.assigned"
  private val draftLive="""JOIN pony_retrieval_mf_lives l ON l.namespace=d.namespace AND l.source_id=d.source_id AND l.epoch=d.epoch AND l.live"""
  private def readDraft(t: DescriptionToken,r: ResultSet): Draft = {
    val spec=readDescription(r.getBytes("spec")); if(spec.request!=t.request) conflict
    Draft(r.getString("root"),spec,r.getLong("policy_epoch"),r.getInt("next"),Option(r.getString("assigned")))
  }
  /** Keep stale-before-conflict for a token naming a different subject or a different incarnation. */
  private def draftJoin(id: String,t: DescriptionToken,known: Incarnation): String = {
    val subjectId=descriptionToken(t)
    if(subjectId!=id) {
      live(subjectId,t.incarnation)
      throw RetrievalError("conflict","description names another source")
    }
    if(t.incarnation==known) "" else draftLive
  }
  private def loadDraft(id: String,t: DescriptionToken,known: Incarnation): Draft = {
    val join=draftJoin(id,t,known)
    one(c,s"""SELECT $draftColumns FROM pony_retrieval_mf_descriptions d $join WHERE $draftScope""",
      ns,id,t.incarnation.epoch,RetrievalChecks.hash(t.request))(readDraft(t,_)).getOrElse(stale)
  }
  private def stageRow(r: ResultSet): Stage = {
    val spec=readStage(r.getBytes("spec"))
    Stage(spec,r.getString("description"),r.getLong("policy_epoch"),
    StageProgress(r.getInt("next"),r.getString("digest")),StageProgress(r.getInt("checked"),r.getString("checked_digest")),
    r.getInt("previous"),r.getBoolean("sealed"),r.getBoolean("retired"),Option(r.getString("parent_pin")),
      Option(r.getBytes("restore_binding")).map(readRestore(_,spec)))
  }
  private val stageLive="""JOIN pony_retrieval_mf_lives l
    ON l.namespace=s.namespace AND l.source_id=s.source_id AND l.epoch=s.epoch AND l.live"""
  private val stageScope="s.namespace=? AND s.token=? AND s.source_id=? AND s.epoch=? AND NOT s.retired"
  private def loadStage(id: String,t: StageToken): Stage =
    one(c,s"SELECT s.* FROM pony_retrieval_mf_stages s $stageLive WHERE $stageScope",
      ns,lookupId(t.id),id,t.incarnation.epoch)(stageRow).filter(_.spec.version==t.version).getOrElse(stale)

  private final case class CurrentHead(token: String,version: String,root: String,epoch: Long) {
    def pin: ManifestHead = readPin(version,token,root)
  }
  private def readCurrent(r: ResultSet): Option[CurrentHead] = Option(r.getString("head_token")).map { token =>
    CurrentHead(token,r.getString("head_version"),r.getString("head_root"),r.getLong("head_epoch"))
  }
  private val currentColumns="h.token AS head_token,h.version AS head_version,h.root AS head_root,h.epoch AS head_epoch"
  private def loadStageAndHead(id: String,t: StageToken): (Stage,Option[CurrentHead]) =
    one(c,s"""SELECT s.*,$currentColumns FROM pony_retrieval_mf_stages s $stageLive
      LEFT JOIN pony_retrieval_mf_heads h ON h.namespace=s.namespace AND h.source_id=s.source_id WHERE $stageScope""",
      ns,lookupId(t.id),id,t.incarnation.epoch)(r => (stageRow(r),readCurrent(r))).filter(_._1.spec.version==t.version).getOrElse(stale)

  private def entrance(s: Stage,restoring: Boolean): Unit =
    check(s.restore.nonEmpty==restoring,"conflict","wrong entrance for manifest attempt")
  private def checkAuthority(s: Stage,authority: => Option[ManifestAuthority],proof: Option[HeldProof]): Unit = {
    entrance(s,proof.nonEmpty); executable(s.spec,proof.nonEmpty)
    if(!authority.contains(s.spec.authority) || policy(ownerKeys(s.spec.owners))._1!=s.epoch) stale
    proof.foreach(p => HeldAccess.Import(s.restore.get).requireProof(p))
  }
  def status(t: StageToken): StageStatus = {
    val id=stageToken(t)
    index.checkedManifestOne(c,"""SELECT s.*,h.token IS NOT NULL AS installed FROM pony_retrieval_mf_stages s
      JOIN pony_retrieval_mf_lives l ON l.namespace=s.namespace AND l.source_id=s.source_id AND l.epoch=s.epoch AND l.live
      LEFT JOIN pony_retrieval_mf_heads h ON h.namespace=s.namespace AND h.source_id=s.source_id AND h.token=s.token
      WHERE s.namespace=? AND s.token=? AND s.source_id=? AND s.epoch=? AND NOT s.retired""",ns,lookupId(t.id),id,t.incarnation.epoch) { r =>
      val held=stageRow(r); if(held.spec.version!=t.version) stale
      StageStatus(held.appended,Option.when(held.previous>=0)(SealProgress(held.verified.next,held.sealedVersion)),
        Option.when(r.getBoolean("installed"))(ManifestPin(t.version,t.id)))
    }.getOrElse(stale)
  }

  def create(raw: String,expected: Incarnation)(authorized: => Boolean): Incarnation = withMarker { bound =>
    validFence(expected,false)
    val id=subject(raw)
    if(!authorized) stale
    val at=currentLife(id); val opened=expected.copy(live=true)
    if(at!=opened) {
      if(at!=expected) conflict
      if(!bound) {
        if(one(c,"SELECT 1 FROM pony_retrieval_lex_rules WHERE namespace=?",ns)(_ => true).isEmpty) guard(ns,BindingGuardSeed)
        index.bindRule(c)
      }
      exec(c,"""INSERT INTO pony_retrieval_mf_lives VALUES(?,?,?,true)
        ON CONFLICT(namespace,source_id) DO UPDATE SET live=true""",ns,id,expected.epoch)
    }
    opened
  }

  def begin(s: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = beginAttempt(s,None)(authority)
  def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority],proof: HeldProof): RestoreToken = {
    val h=spec.held; val target=spec.target
    opaque(h.namespace); source(h.source); validFence(h.incarnation,true); validatePin(h.pin); opaque(spec.checkpoint)
    check(h.owners.nonEmpty && h.contentDigest.matches("[0-9a-f]{64}"),"invalid","invalid held attribution or digest")
    check(target.owners==h.owners && target.admissionOwner==h.admissionOwner,"conflict","restore target has different attribution")
    check(target.rule==h.rule,"config","restore lexical rule differs from held publication")
    if(target.chunkCount!=h.chunkCount || target.contentDigest!=h.contentDigest) unsealed()
    val p=h.vectors.profile
    p.validate()
    List(p.space.model,p.space.revision,p.space.queryPrefix,p.space.documentPrefix).foreach(RetrievalChecks.encodable)
    target.mode match {
      case v: ManifestMode.Vectors => check(h.vectors==v,"config","restore cannot relabel a held vector profile or form")
      case ManifestMode.WordsOnly => ()
    }
    RestoreToken(beginAttempt(target,Some(spec -> proof))(authority))
  }
  private def beginAttempt(s: StageSpec,restore: Option[(RestoreSpec,HeldProof)])(authority: => Option[ManifestAuthority]): StageToken = mutation {
    opaque(s.version); opaque(s.authority.build); s.authority.claim.foreach(opaque); validFence(s.incarnation,true)
    validateOwners(s.owners); s.admissionOwner.foreach(SourceAdmission.checkKey); s.expected.foreach(validateHead); s.parent.foreach(validatePin); s.replaces.foreach(stageToken)
    check(s.chunkCount>=0 && s.chunkCount<=RetrievalUnit.MaxManifestPieces,"invalid","invalid manifest chunk count")
    check(s.contentDigest.matches("[0-9a-f]{64}"),"invalid","invalid manifest digest")
    val data=header(stage(s)); val importing=restore.map(_._1)
    val restoreBytes=importing.map(r => header(restoreBinding(r))).getOrElse(Array.emptyByteArray)
    capacity(data.length.toLong+restoreBytes.length<=HeaderBytes)
    val immutable=encode(importing.fold(binding(s))(r => io.circe.Json.arr(binding(s),held(r.held))))
    val versionKey=RetrievalChecks.hash(s.version)
    val id=subject(s.source); live(id,s.incarnation); executable(s,restore.nonEmpty)
    if(!authority.contains(s.authority)) stale
    val version=one(c,"""SELECT v.binding,v.latest,v.installed,p.* FROM pony_retrieval_mf_versions v
      LEFT JOIN pony_retrieval_mf_stages p ON p.namespace=v.namespace AND p.token=v.latest AND v.binding=?
      WHERE v.namespace=? AND v.source_id=? AND v.epoch=? AND v.version_key=?""",immutable,ns,id,s.incarnation.epoch,versionKey) { r =>
      if(!java.util.Arrays.equals(r.getBytes("binding"),immutable)) conflict
      (r.getString("latest"),r.getBoolean("installed"),Option.when(r.getString("token")!=null)(stageRow(r)))
    }
    val previous=version.flatMap(_._3)
    val (epoch,_)=policy(ownerKeys(s.owners))
    if(previous.exists(p => p.spec==s && p.restore==importing)) {
      if(previous.exists(p => p.retired || p.epoch!=epoch)) stale
      restore.foreach((r,proof) => HeldAccess.Import(r).requireProof(proof))
      StageToken(index.namespace,s.source,s.incarnation,s.version,version.get._1)
    } else {
      val latest=version.map(v => StageToken(index.namespace,s.source,s.incarnation,s.version,v._1))
      val head=current(id)
      if(version.exists(_._2) || latest!=s.replaces || head.map(_.pin)!=s.expected) conflict
      val draft=loadDraft(id,s.description,s.incarnation)
      if(draft.spec.incarnation!=s.incarnation || draft.spec.target!=DescriptionTarget.Install(s.version,s.expected,s.owners) || draft.assigned.nonEmpty) conflict
      if(draft.epoch!=epoch) stale
      val parent=s.parent.map { pin =>
        if(!head.exists(h => h.epoch==s.incarnation.epoch && h.pin.pin==pin)) conflict
        val parent=loadStage(id,StageToken(index.namespace,s.source,s.incarnation,pin.version,pin.id))
        check(parent.spec.owners==s.owners && parent.spec.admissionOwner==s.admissionOwner,"conflict","manifest parent has different owners")
        val sameMode=importing.fold(parent.spec.mode==s.mode && parent.mode==s.mode)(r => parent.mode==r.held.vectors)
        check(sameMode && parent.spec.rule==s.rule,"config","manifest parent has incompatible binding")
        pin.id
      }
      restore.foreach((r,proof) => HeldAccess.Import(r).requireProof(proof))
      val token=UUID.randomUUID().toString
      latest.foreach(t => { retireStage(id,s.incarnation.epoch,t.id,FreshRetirement); () })
      val open="""INSERT INTO pony_retrieval_mf_stages(namespace,token,source_id,epoch,spec,policy_epoch,description,digest,checked_digest,parent_pin,restore_binding)
        VALUES(?,?,?,?,?,?,?,?,?,NULLIF(?,''),NULLIF(?,''::bytea))"""
      val stageArgs=List[Value](ns,token,id,s.incarnation.epoch,data,epoch,draft.root,StageProgress.Empty.digest,
        StageProgress.Empty.digest,parent.getOrElse(""),restoreBytes)
      // A real parent FK takes a row lock before we register the version or assign the root.
      val opened=if(parent.nonEmpty) {
        exec(c,open,stageArgs*)
        "SELECT ?::text AS namespace,?::text AS token,?::text AS source_id,?::bigint AS epoch,?::text AS description" ->
          List[Value](ns,token,id,s.incarnation.epoch,draft.root)
      } else s"$open RETURNING namespace,token,source_id,epoch,description" -> stageArgs
      exec(c,s"""WITH opened AS (${opened._1}), registered AS (
        INSERT INTO pony_retrieval_mf_versions(namespace,source_id,epoch,version_key,binding,latest)
        SELECT namespace,source_id,epoch,?,?,token FROM opened
        ON CONFLICT(namespace,source_id,epoch,version_key) DO UPDATE SET latest=excluded.latest RETURNING namespace,latest)
        UPDATE pony_retrieval_mf_descriptions d SET assigned=o.token FROM opened o JOIN registered v ON v.namespace=o.namespace AND v.latest=o.token
        WHERE d.namespace=o.namespace AND d.root=o.description""",(opened._2++List[Value](versionKey,immutable))*)
      StageToken(index.namespace,s.source,s.incarnation,s.version,token)
    }
  }

  private val sliceSql = """SELECT r.*,p.digest AS part_digest,p.count AS part_count FROM pony_retrieval_mf_ranges r
    LEFT JOIN pony_retrieval_mf_parts p ON p.namespace=r.namespace AND p.part=r.part"""
  private def slice(token: String,first: Int): Option[Slice] = one(c,s"""$sliceSql
    WHERE r.namespace=? AND r.token=? AND r.first=?""",ns,token,first)(readSlice)
  private def readSlice(r: ResultSet): Slice = Slice(r.getInt("first"),r.getInt("count"),r.getString("part"),
    r.getInt("part_first"),r.getString("end_digest"),Option(r.getString("part_digest")),r.getInt("part_count"),Option(r.getString("carry_digest")))
  private def pieceRows[A](part: Slice,columns: String)(read: ResultSet => A): List[A] = rows(c,
    s"""SELECT p.slot,$columns FROM pony_retrieval_mf_pieces p WHERE namespace=? AND part=? AND slot>=? AND slot<? ORDER BY slot""",
    ns,part.part,part.offset,part.offset+part.count)(read)
  private def insertPlan(table: String,columns: String,pattern: String,entries: Vector[List[Value]]): RetrievalPlan = {
    val tuples=Vector.fill(entries.size)(pattern).mkString(",")
    RetrievalPlan(s"INSERT INTO $table($columns) VALUES $tuples",entries.iterator.flatten.toList)
  }
  private def insertRows(table: String,columns: String,pattern: String,entries: Vector[List[Value]]): Unit = if(entries.nonEmpty) {
    val plan=insertPlan(table,columns,pattern,entries)
    exec(c,plan.sql,plan.args*)
    ()
  }
  def append(t: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = mutation {
    stageToken(t); val id=subject(t.source); val (stage,head)=loadStageAndHead(id,t)
    checkAuthority(stage,authority,None)
    if(head.exists(_.pin.pin.id==t.id)) stale
    part match {
      case StagePart.Chunks(first,chunks,vectors) =>
        check(chunks.size==vectors.size,"invalid","manifest chunks and vectors differ in count")
        appendChunks(t,stage,first,chunks.zip(vectors).map((chunk,v) => RestorePiece(chunk,HeldOrdinal.Dense,v)))
      case StagePart.Carried(first,count,parentFirst) => appendCarried(t,stage,first,count,parentFirst)
    }
  }
  def appendRestore(t: RestoreToken,part: RestorePart)(authority: => Option[ManifestAuthority],proof: HeldProof): StageProgress = mutation {
    val token=t.stage; stageToken(token); val id=subject(token.source); val (stage,head)=loadStageAndHead(id,token)
    checkAuthority(stage,authority,Some(proof))
    if(head.exists(_.pin.pin.id==token.id)) stale
    part match {
      case RestorePart.Chunks(first,pieces) => appendChunks(token,stage,first,pieces)
      case RestorePart.Carried(first,count,parentFirst) => appendCarried(token,stage,first,count,parentFirst)
    }
  }
  private def appendSlice(token: String,first: Int): (Option[Slice],Boolean) = one(c,
    s"""SELECT s.*,u.collecting FROM (SELECT current_setting(?,true) IS NOT DISTINCT FROM 'on' AS collecting) u
      LEFT JOIN ($sliceSql WHERE r.namespace=? AND r.token=? AND r.first=?) s ON true""",
    CollectionUnitSetting,ns,token,first)(r => (Option(r.getString("part")).map(_ => readSlice(r)),r.getBoolean("collecting"))).get

  private def appendChunks(t: StageToken,stage: Stage,first: Int,pieces: Vector[RestorePiece]): StageProgress = {
    check(first>=0 && pieces.nonEmpty && first.toLong+pieces.size<=stage.spec.chunkCount,"invalid","invalid manifest part bounds")
    capacity(pieces.size<=PageRows)
    val rawCharge=pieces.iterator.map { piece =>
      val chunk=piece.chunk
      opaque(chunk.id); capacity(bytes(chunk.id).length<=ChunkIdBytes)
      val p=chunk.provenance
      val fields=List(chunk.id,chunk.text,p.field)++p.pointer++chunk.segments
      fields.foreach(RetrievalChecks.encodable)
      fields.iterator.map(s => bytes(s).length.toLong+4).sum+
        piece.components.fold(0L)(_.size.toLong*java.lang.Double.BYTES)+RowFramingBytes
    }.sum
    capacity(rawCharge<=PageBytes)
    val (existing,collecting)=appendSlice(t.id,first)
    existing match {
      case Some(old) =>
        if(old.carryDigest.nonEmpty || old.count!=pieces.size) conflict
        val before=pieceRows(old,s"$ReadPiece,p.offered") { r =>
          val v=readVector(r)
          (chunk(r),ordinal(r),if(stage.restore.nonEmpty) offered(v) else r.getBytes("offered"),v.nonEmpty)
        }.toVector
        if(before.size!=pieces.size || before.zip(pieces).exists { case ((held,tie,bits,present),input) =>
          held!=input.chunk || tie!=input.ordinal || present!=input.components.nonEmpty || !java.util.Arrays.equals(bits,offered(input.components))
        }) conflict
        StageProgress(first+old.count,old.endDigest)
      case None =>
        if(stage.previous>=0 || first!=stage.appended.next) conflict
        val partId=ManifestEncoding.partId(t.id,first)
        val kept=pieces.map { piece =>
          check(piece.ordinal.at(0).forall(_>=0),"invalid","negative legacy tie ordinal")
          val stored=piece.components.map { v =>
            val rounded=vector(stage.mode,v)
            if(stage.restore.nonEmpty) check(v.iterator.zip(rounded).forall((a,b) =>
              java.lang.Double.doubleToRawLongBits(a)==java.lang.Double.doubleToRawLongBits(b)),
              "invalid","manifest components must be in the exact stored form")
            rounded
          }
          piece.copy(components=stored)
        }
        val embeddings=kept.map(_.components.map(v => VectorText(v.map(_.toFloat.toString).mkString("[",",","]"))))
        val entries=kept.zipWithIndex.map { (piece,i) =>
          val input=piece.chunk
          val embedding=embeddings(i).getOrElse(VectorText(""))
          val offer=if(stage.restore.nonEmpty) Array.emptyByteArray else offered(pieces(i).components)
          val legacy=piece.ordinal!=HeldOrdinal.Dense
          val tie=if(legacy) piece.ordinal.at(i).fold("")(_.toString) else ""
          List[Value](ns,partId,i,key(input.id),bytes(input.text),provenance(input.provenance),embedding,offer,legacy,tie)++LexicalColumns.values(input)
        }
        capacity(entries.iterator.map(e => RowFramingBytes+e.iterator.map(rowBytes).sum).sum<=PageBytes)
        def digest(from: StageProgress): StageProgress = kept.foldLeft(from)(HeldProgress.append)
        val appended=digest(stage.appended)
        val pattern="(?::int,?::text,?::bytea,?::bytea,NULLIF(?::text,'')::vector,?::bytea,?::boolean,NULLIF(?,'')::int,?::bytea,?::bytea[],?::bigint[],?::bytea[],?::int[],?::bigint[],?::int[],?::bigint[])"
        val tuples=Vector.fill(entries.size)(pattern).mkString(",")
        val columns="slot,chunk_id,body,provenance,embedding,offered,legacy_tie,tie_ordinal,"+LexicalColumns.names.tail.mkString(",")
        val vectors=embeddings.zipWithIndex.collect { case (Some(v),slot) => v -> slot }
        val (entry,lookup,bindingArgs)=if(vectors.isEmpty) ("NULL","",Nil) else {
          val binding=stage.mode match {
            case ManifestMode.Vectors(p,_) => p
            case ManifestMode.WordsOnly => throw new IllegalStateException("missing Manifest ANN entry binding")
          }
          val profile=binding.id; val space=binding.space.id
          ManifestAnn.writerGate(c,ns)
          // A mixed unit must never wait for a unique key while holding a collector's source gate.
          if(!collecting || !ManifestAnnIntern.hasAllEntries(c,ns,profile,space,vectors.map(_._1))) {
            if(collecting && !ManifestAnn.trySweepGate(c,ns)) busy()
            DirectAnnContracts.intern(c,ManifestAnnIntern.stored(ns,profile,space,ManifestAnnIntern.slots(vectors)))
          }
          val verified=DirectAnnContracts.verified(ManifestAnnIntern.stored(ns,profile,space,RetrievalPlan("SELECT slot,embedding FROM part_input",Nil)))
          (s"e.${ManifestAnn.EntryId}",s"""LEFT JOIN (${verified.sql}) e ON e.namespace=origin.namespace AND e.ref_key=v.slot
            WHERE v.embedding IS NULL OR e.${ManifestAnn.EntryId} IS NOT NULL""",verified.args)
        }
        // A conflicting inserter's committed row may not have been visible to intern's snapshot.
        val inserted=exec(c,s"""WITH part_input($columns) AS (VALUES $tuples),
          origin AS (INSERT INTO pony_retrieval_mf_parts VALUES(?,?,?,?) RETURNING namespace,part)
          INSERT INTO pony_retrieval_mf_pieces(namespace,part,$columns,${ManifestAnn.EntryId})
          SELECT origin.namespace,origin.part,v.*,$entry FROM origin CROSS JOIN part_input v $lookup ORDER BY v.slot""",
          (entries.iterator.flatMap(_.drop(2)).toList++List[Value](ns,partId,pieces.size,digest(StageProgress.Empty).digest)++bindingArgs)*)
        if(inserted!=pieces.size) throw new IllegalStateException("missing or inconsistent Manifest ANN entry")
        exec(c,"""INSERT INTO pony_retrieval_mf_ranges(namespace,token,first,count,part,part_first,end_digest) VALUES(?,?,?,?,?,0,?)""",
          ns,t.id,first,pieces.size,partId,appended.digest)
        advance(t.id,appended)
        appended
    }
  }

  private def advance(token: String,p: StageProgress): Unit = {
    exec(c,"UPDATE pony_retrieval_mf_stages SET next=?,digest=? WHERE namespace=? AND token=?",p.next,p.digest,ns,token)
    ()
  }

  private def appendCarried(t: StageToken,stage: Stage,first: Int,count: Int,parentFirst: Int): StageProgress = {
    check(first>=0 && count>0 && first.toLong+count<=stage.spec.chunkCount && parentFirst>=0,"invalid","invalid carried range")
    capacity(count<=(if(stage.restore.nonEmpty) PageRows else CarryRows))
    one(c,"""SELECT count,parent_first,end_digest FROM pony_retrieval_mf_carried_appends WHERE namespace=? AND token=? AND first=?""",
      ns,t.id,first)(r => (r.getInt(1),r.getInt(2),r.getString(3))) match {
      case Some((n,from,digest)) =>
        if(count!=n || parentFirst!=from) conflict
        StageProgress(first+count,digest)
      case None =>
        if(stage.previous>=0 || first!=stage.appended.next) conflict
        val parent=stage.parentPin.getOrElse(throw RetrievalError("conflict","manifest stage has no parent pin"))
        val parentCount=one(c,"SELECT spec FROM pony_retrieval_mf_stages WHERE namespace=? AND token=?",ns,parent)(
          r => readStage(r.getBytes(1)).chunkCount).getOrElse(incomplete)
        check(parentFirst.toLong+count<=parentCount,"invalid","carried range outside parent")
        val parentEnd=parentFirst+count
        // The predecessor may start inside an origin part already offset by an earlier carry.
        val leaves=rows(c,s"""$sliceSql WHERE r.namespace=? AND r.token=? AND r.first<? AND r.first>=coalesce((
          SELECT first FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=? AND first<=? ORDER BY first DESC LIMIT 1),?)
          ORDER BY r.first LIMIT ?""",ns,parent,parentEnd,ns,parent,parentFirst,parentFirst,CarryLeaves+1)(readSlice)
        capacity(leaves.size<=CarryLeaves)
        var progress=stage.appended
        var charged=0L
        val entries=leaves.map { leaf =>
          if(!leaf.bounded) incomplete
          val lo=math.max(leaf.first,parentFirst)
          val hi=math.min(leaf.first+leaf.count,parentEnd)
          val logical=first+lo-parentFirst
          if(lo>=hi || logical!=progress.next) incomplete
          val range=leaf.copy(first=logical,count=hi-lo,offset=leaf.offset+lo-leaf.first)
          if(stage.restore.nonEmpty) {
            charged+=one(c,s"""SELECT coalesce(sum($RowFramingBytes+octet_length(chunk_id)::bigint+octet_length(body)+
              octet_length(provenance)+octet_length(segments)+coalesce(vector_dims(embedding)*${java.lang.Float.BYTES}+$VectorFramingBytes,0)),0)
              FROM pony_retrieval_mf_pieces WHERE namespace=? AND part=? AND slot>=? AND slot<?""",
              ns,range.part,range.offset,range.offset+range.count)(_.getLong(1)).get
            capacity(charged<=PageBytes)
          }
          val measured=pieceRows(range,ReadPiece)(r => (r.getInt("slot"),HeldProgress.pieceDigest(RestorePiece(chunk(r),ordinal(r),readVector(r)))))
          if(measured.size!=range.count || measured.iterator.zipWithIndex.exists((p,i) => p._1!=range.offset+i)) incomplete
          val digest=measured.foldLeft(StageProgress.Empty)((p,row) => StageProgress.combine(p,row._2)).digest
          progress=measured.foldLeft(progress)((p,row) => StageProgress.combine(p,row._2))
          List[Value](ns,t.id,range.first,range.count,range.part,range.offset,progress.digest,digest)
        }.toVector
        if(progress.next!=first+count) incomplete
        insertRows("pony_retrieval_mf_ranges","namespace,token,first,count,part,part_first,end_digest,carry_digest","(?,?,?,?,?,?,?,?)",entries)
        exec(c,"INSERT INTO pony_retrieval_mf_carried_appends VALUES(?,?,?,?,?,?)",ns,t.id,first,count,parentFirst,progress.digest)
        advance(t.id,progress)
        progress
    }
  }

  /** Gate the piece lookup on the range bounds in SQL, so a damaged header cannot enlarge the verification page. */
  private def sealPage(token: String,first: Int,end: Int,mode: ManifestMode): Option[(Slice,List[(Int,String,String)])] = {
    var summary=Option.empty[Slice]
    val measured=rows(c,s"""WITH address AS MATERIALIZED ($sliceSql WHERE r.namespace=? AND r.token=? AND r.first=?)
      SELECT a.first,a.count,a.part,a.part_first,a.end_digest,a.part_digest,a.part_count,a.carry_digest,p.slot,$ReadPiece,$ReadAnalysis FROM address a LEFT JOIN LATERAL (
        SELECT p.* FROM pony_retrieval_mf_pieces p WHERE p.namespace=a.namespace AND p.part=a.part
          AND p.slot>=a.part_first AND p.slot<least(a.part_first::bigint+a.count,?::bigint)::int
          AND a.count>0 AND a.part_first>=0 AND a.part_first::bigint+a.count<=a.part_count AND a.part_count<=?
          AND a.first::bigint+a.count<=? AND (a.carry_digest IS NOT NULL OR (a.part_first=0 AND a.count=a.part_count))) p ON true
      ORDER BY p.slot""",ns,token,first,PageRows,PageRows,end) { r =>
      if(summary.isEmpty) {
        val range=readSlice(r)
        if(!range.bounded || first.toLong+range.count>end ||
          (range.carryDigest.isEmpty && (range.offset!=0 || range.count!=range.partCount))) unsealed()
        summary=Some(range)
      }
      val slot=r.getInt("slot")
      Option.unless(r.wasNull()) {
        val input=chunk(r); val v=readVector(r)
        if(!analysisMatches(r,input) || !validStored(mode,v)) unsealed()
        (slot,input.id,HeldProgress.pieceDigest(RestorePiece(input,ordinal(r),v)))
      }
    }
    summary.map(_ -> measured.flatten)
  }

  def seal(t: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress =
    sealAttempt(t,expected,checked,None)(authority)
  def sealRestore(t: RestoreToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority],proof: HeldProof): SealProgress =
    sealAttempt(t.stage,expected,checked,Some(proof))(authority)
  private def sealAttempt(t: StageToken,expected: StageProgress,checked: Int,proof: Option[HeldProof])(authority: => Option[ManifestAuthority]): SealProgress = mutation {
    stageToken(t); val id=subject(t.source); val held=loadStage(id,t)
    checkAuthority(held,authority,proof)
    check(checked>=0,"invalid","invalid manifest seal cursor")
    if(expected!=held.appended || expected.next!=held.spec.chunkCount) unsealed()
    if(checked==held.previous || (held.sealedVersion && checked==held.verified.next)) SealProgress(held.verified.next,held.sealedVersion)
    else {
      if(checked!=held.verified.next) conflict
      val page=sealPage(t.id,checked,expected.next,held.mode)
      val (progress,ids)=page match {
        case None =>
          if(checked!=expected.next) unsealed()
          (held.verified,None)
        case Some((range,measured)) =>
          if(measured.size!=range.count || measured.iterator.zipWithIndex.exists((p,i) => p._1!=range.offset+i) ||
            !range.carryDigest.orElse(range.partDigest).contains(measured.foldLeft(StageProgress.Empty)((p,row) => StageProgress.combine(p,row._3)).digest)) unsealed()
          val plan=insertPlan("pony_retrieval_mf_verified","namespace,token,ordinal,chunk_id","(?,?,?,?)",
            measured.map((slot,piece,_) => List[Value](ns,t.id,checked+(slot-range.offset),key(piece))).toVector)
          val combined=measured.foldLeft(held.verified)((p,row) => StageProgress.combine(p,row._3))
          // On a bad chain still check the exact IDs before refusing, as for a final page.
          if(combined.digest!=range.endDigest) { verifyIds(plan); unsealed() }
          (combined,Some(plan))
      }
      val complete=progress.next==expected.next
      if(complete) {
        ids.foreach(verifyIds)
        if(progress!=expected || progress.digest!=held.spec.contentDigest) unsealed()
        requireComplete(loadDraft(id,held.spec.description,t.incarnation))
        exec(c,"""UPDATE pony_retrieval_mf_stages SET checked=?,checked_digest=?,previous=?,sealed=true,parent_pin=NULL
          WHERE namespace=? AND token=?""",progress.next,progress.digest,checked,ns,t.id)
        held.parentPin.foreach(releaseParent(id,t.incarnation.epoch,_,FreshRetirement))
      } else {
        val plan=ids.getOrElse(throw new IllegalStateException("missing IDs on a nonfinal seal page"))
        verifyIds(RetrievalPlan(s"""WITH verified AS (${plan.sql} RETURNING 1)
          UPDATE pony_retrieval_mf_stages SET checked=?,checked_digest=?,previous=?,sealed=false
          WHERE namespace=? AND token=? AND (SELECT count(*) FROM verified)=?""",
          plan.args++List[Value](progress.next,progress.digest,checked,ns,t.id,progress.next-checked)))
      }
      SealProgress(progress.next,complete)
    }
  }
  private def verifyIds(plan: RetrievalPlan): Unit = {
    try { exec(c,plan.sql,plan.args*); () }
    catch { case e: SQLException if e.getSQLState=="23505" => unsealed() }
  }

  def install(t: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = installAttempt(t,None)(authority)
  def restore(t: RestoreToken)(authority: => Option[ManifestAuthority],proof: HeldProof): ManifestPin =
    installAttempt(t.stage,Some(proof))(authority)
  private def installAttempt(t: StageToken,proof: Option[HeldProof])(authority: => Option[ManifestAuthority]): ManifestPin = mutation {
    chargeSwitch(); stageToken(t); val id=subject(t.source); val (held,before)=loadStageAndHead(id,t)
    entrance(held,proof.nonEmpty); executable(held.spec,proof.nonEmpty)
    val pin=ManifestPin(t.version,t.id)
    if(!before.exists(_.pin.pin==pin)) {
      val spec=held.spec
      if(!authority.contains(spec.authority)) stale
      val owners=ownerKeys(spec.owners); val (epoch,allowed)=policy(owners)
      if(epoch!=held.epoch || (proof.isEmpty && spec.mode!=ManifestMode.WordsOnly && !allowed)) stale
      proof.foreach(p => HeldAccess.Import(held.restore.get).requireProof(p))
      if(before.map(_.pin)!=spec.expected) conflict
      if(!held.sealedVersion) unsealed()
      val metadata=loadDraft(id,spec.description,t.incarnation); requireComplete(metadata)
      val h=metadata.spec.header
      val eligible=h.expiresAt match {
        case None => h.eligible
        case Some(at) => one(c,"SELECT ? AND ?::numeric>extract(epoch FROM clock_timestamp())",
          h.eligible,expiry(Some(at)))(_.getBoolean(1)).get
      }
      if(!eligible) stale
      val (profile,space)=spec.mode match {
        case ManifestMode.WordsOnly => ("","")
        case ManifestMode.Vectors(p,_) => (p.id,p.space.id)
      }
      exec(c,"""WITH switched AS (INSERT INTO pony_retrieval_mf_heads VALUES(?,?,?,?,?,?,?,string_to_array(?,','),
        CASE WHEN ? THEN ?::bytea ELSE NULL END,?,?,?,?) ON CONFLICT(namespace,source_id) DO UPDATE SET
        epoch=excluded.epoch,token=excluded.token,version=excluded.version,root=excluded.root,owner_keys=excluded.owner_keys,
        admission_owner=excluded.admission_owner,profile=excluded.profile,space=excluded.space,chunk_count=excluded.chunk_count,digest=excluded.digest
        RETURNING namespace,source_id,epoch)
        UPDATE pony_retrieval_mf_versions v SET installed=true FROM switched h
        WHERE v.namespace=h.namespace AND v.source_id=h.source_id AND v.epoch=h.epoch AND v.version_key=?""",
        ns,id,bytes(t.source),t.incarnation.epoch,t.id,key(t.version),held.root,owners,spec.admissionOwner.nonEmpty,
        bytes(spec.admissionOwner.getOrElse("")),profile,space,spec.chunkCount,spec.contentDigest,RetrievalChecks.hash(t.version))
      before.foreach { old =>
        val retiredRoot=retireStage(id,old.epoch,old.token,FreshRetirement)
        if(!retiredRoot.contains(old.root)) retireDescription(id,old.epoch,old.root,FreshRetirement)
      }
    }
    pin
  }

  private def putDescription(id: String,epoch: Long,root: String,expected: Int,h: ManifestDescription,
    request: Option[(String,Array[Byte])],policyEpoch: Long): Unit = {
    exec(c,"""INSERT INTO pony_retrieval_mf_descriptions(namespace,root,source_id,epoch,request_key,spec,policy_epoch,pair_count,
      audience,eligible,archived,expires_at) VALUES(?,?,?,?,NULLIF(?,''),?,?,?,array_replace(string_to_array(?,','),'~',''),?,?,NULLIF(?,'')::numeric)""",
      ns,root,id,epoch,request.fold("")(_._1),request.fold(Array.emptyByteArray)(_._2),policyEpoch,expected,
      audience(h.audience),h.eligible,h.archived,expiry(h.expiresAt))
    ()
  }
  def beginDescription(s: DescriptionSpec): DescriptionToken = mutation {
    val token=DescriptionToken(index.namespace,s.source,s.incarnation,s.request)
    descriptionToken(token)
    check(s.header.attributes.isEmpty && s.pairCount>=0,"invalid","invalid prepared metadata header")
    validateDescription(s.header)
    val expected=s.target match {
      case DescriptionTarget.Refresh(h) => validateHead(h); Some(h)
      case DescriptionTarget.Install(v,h,owners) => opaque(v); h.foreach(validateHead); validateOwners(owners); h
    }
    val data=header(description(s))
    val id=subject(s.source)
    val requestKey=RetrievalChecks.hash(s.request)
    val (saved,head)=one(c,s"""SELECT d.request_key AS saved_request,d.spec,d.retired,$currentColumns,array_to_string(h.owner_keys,',') AS owners FROM pony_retrieval_mf_lives l
      LEFT JOIN pony_retrieval_mf_descriptions d ON d.namespace=l.namespace AND d.source_id=l.source_id AND d.epoch=l.epoch AND d.request_key=?
      LEFT JOIN pony_retrieval_mf_heads h
        ON h.namespace=l.namespace AND h.source_id=l.source_id AND d.root IS NULL
      WHERE l.namespace=? AND l.source_id=? AND l.epoch=? AND l.live""",
      requestKey,ns,id,s.incarnation.epoch)(r => (Option.when(r.getString("saved_request")!=null)(r.getBytes("spec") -> r.getBoolean("retired")),readCurrent(r).map(_ -> r.getString("owners")))).getOrElse(stale)
    saved match {
      case Some((_,true)) => stale
      case Some((prior,false)) => if(readDescription(prior)!=s) conflict
      case None =>
        if(head.map(_._1.pin)!=expected) conflict
        val owners=s.target match {
          case DescriptionTarget.Refresh(_) => head.get._2
          case DescriptionTarget.Install(_,_,owners) => ownerKeys(owners)
        }
        putDescription(id,s.incarnation.epoch,UUID.randomUUID().toString,s.pairCount,s.header,Some(requestKey -> data),policy(owners)._1)
    }
    token
  }
  private def pairs(root: String,first: Int,end: Int): Vector[ProjectionAttribute] = rows(c,
    "SELECT key,value FROM pony_retrieval_mf_pairs WHERE namespace=? AND root=? AND ordinal>=? AND ordinal<? ORDER BY ordinal",
    ns,root,first,end)(pair).toVector
  private def putPairs(root: String,first: Int,values: Vector[ProjectionAttribute]): Unit = {
    val entries=values.zipWithIndex.flatMap((p,i) => Vector[Value](i,p.key.value,bytes(p.value.value)))
    val tuples=Vector.fill(values.size)("(?::int,?::text,?::bytea)").mkString(",")
    exec(c,s"""WITH page AS (INSERT INTO pony_retrieval_mf_pair_pages VALUES(?,?,?,?) RETURNING *), written AS (
      INSERT INTO pony_retrieval_mf_pairs(namespace,root,ordinal,key,value)
      SELECT page.namespace,page.root,page.first+v.relative_slot,v.key,v.value FROM page CROSS JOIN (VALUES $tuples) v(relative_slot,key,value)
      ORDER BY v.relative_slot RETURNING 1)
      UPDATE pony_retrieval_mf_descriptions d SET next=page.first+page.count FROM page
      WHERE d.namespace=page.namespace AND d.root=page.root AND (SELECT count(*) FROM written)=page.count""",
      (Vector[Value](ns,root,first,values.size)++entries)*)
    ()
  }
  def appendDescription(t: DescriptionToken,first: Int,values: Vector[ProjectionAttribute]): Int = mutation {
    descriptionToken(t); val id=subject(t.source)
    val (held,pageSize)=one(c,s"""SELECT $draftColumns,p.count AS page_size FROM pony_retrieval_mf_descriptions d $draftLive
      LEFT JOIN pony_retrieval_mf_pair_pages p ON p.namespace=d.namespace AND p.root=d.root AND p.first=?
      WHERE $draftScope""",first,ns,id,t.incarnation.epoch,RetrievalChecks.hash(t.request)) { r =>
      val size=r.getInt("page_size")
      val page=Option.unless(r.wasNull())(size)
      (readDraft(t,r),page)
    }.getOrElse(stale)
    check(first>=0 && values.nonEmpty && first.toLong+values.size<=held.spec.pairCount,"invalid","invalid manifest metadata page")
    capacity(values.size<=PageRows)
    val canonical=ProjectionAttribute.canonical(values)
    capacity(canonical.iterator.map(pairRowBytes).sum<=PageBytes)
    val end=first+canonical.size
    pageSize match {
      case Some(size) => if(size!=values.size || pairs(held.root,first,end)!=canonical) conflict
      case None =>
        if(first!=held.next) conflict
        if(first>0) {
          val previous=pairs(held.root,first-1,first).head
          check(ProjectionAttribute.ordering.lt(previous,canonical.head),"invalid","metadata pair pages are not strictly ordered")
        }
        putPairs(held.root,first,canonical)
    }
    end
  }
  private def requireComplete(draft: Draft): Unit = if(draft.next!=draft.spec.pairCount) unsealed()
  def applyDescription(t: DescriptionToken): ManifestHead = mutation {
    chargeSwitch(); descriptionToken(t); val id=subject(t.source); live(id,t.incarnation); val held=loadDraft(id,t,t.incarnation)
    val expected=held.spec.target match {
      case DescriptionTarget.Refresh(head) => head
      case _: DescriptionTarget.Install => throw RetrievalError("invalid","installation metadata is consumed by installStage")
    }
    val before=current(id).getOrElse(conflict)
    if(before.pin.metadataRevision==held.root) before.pin
    else {
      if(before.pin!=expected) conflict
      requireComplete(held)
      if(policy(before.ownerKeys)._1!=held.epoch) stale
      exec(c,"UPDATE pony_retrieval_mf_heads SET root=? WHERE namespace=? AND source_id=?",held.root,ns,id)
      retireDescription(id,t.incarnation.epoch,before.pin.metadataRevision,FreshRetirement)
      before.pin.copy(metadataRevision=held.root)
    }
  }
  def describe(raw: String,expected: Either[String,ManifestHead],value: ManifestDescription): Unit = mutation {
    val prepared=validateDescription(value)
    expected.fold(opaque,validateHead)
    val id=subject(raw)
    current(id).foreach { previous =>
      if(!expected.fold(_==previous.pin.pin.version,_==previous.pin)) conflict
      val before=one(c,"""SELECT array_to_string(array_replace(audience,'','~'),',')= ? AND eligible=? AND archived=? AND
        expires_at IS NOT DISTINCT FROM NULLIF(?,'')::numeric,next FROM pony_retrieval_mf_descriptions WHERE namespace=? AND root=?""",
        audience(prepared.audience),prepared.eligible,prepared.archived,expiry(prepared.expiresAt),ns,previous.pin.metadataRevision)(
        r => r.getBoolean(1) -> r.getInt(2)).get
      capacity(audience(prepared.audience).length<=HeaderBytes)
      // Inline requests can cost the submitted pairs, never an arbitrarily larger old root.
      val identical=before._1 && before._2==prepared.attributes.size &&
        prepared.attributes.grouped(PageRows).zipWithIndex.forall((group,i) =>
          pairs(previous.pin.metadataRevision,i*PageRows,i*PageRows+group.size)==group)
      if(!identical) {
        val pages=prepared.attributes.grouped(PageRows).toVector
        pages.foreach(page => capacity(page.iterator.map(pairRowBytes).sum<=PageBytes))
        val root=UUID.randomUUID().toString
        putDescription(id,previous.epoch,root,prepared.attributes.size,prepared,None,0L)
        pages.zipWithIndex.foreach((page,i) => putPairs(root,i*PageRows,page))
        exec(c,"UPDATE pony_retrieval_mf_heads SET root=? WHERE namespace=? AND source_id=?",root,ns,id)
        retireDescription(id,previous.epoch,previous.pin.metadataRevision,FreshRetirement)
      }
    }
  }

  private def enqueue(kind: String,id: String,epoch: Long,item: String,origin: QueueOrigin): Unit = {
    exec(c,s"INSERT INTO pony_retrieval_mf_queue(namespace,kind,source_id,epoch,item,origin_at,from_purge) VALUES(?,?,?,?,?,${origin.sql})",
      (List[Value](ns,kind,id,epoch,item)++origin.args)*)
    ()
  }
  private def retireDescription(id: String,epoch: Long,root: String,origin: QueueOrigin): Unit = {
    exec(c,s"""WITH retired AS (UPDATE pony_retrieval_mf_descriptions SET retired=true
      WHERE namespace=? AND root=? AND NOT retired RETURNING root)
      INSERT INTO pony_retrieval_mf_queue(namespace,kind,source_id,epoch,item,origin_at,from_purge)
        SELECT ?,?,?,?,root,${origin.sql} FROM retired""",(List[Value](ns,root,ns,DescriptionWork,id,epoch)++origin.args)*)
    ()
  }
  private def pinned(token: String): Boolean = one(c,"""SELECT 1 FROM pony_retrieval_mf_stages
    WHERE namespace=? AND parent_pin=? LIMIT 1""",ns,token)(_ => true).contains(true)
  private def releaseParent(id: String,epoch: Long,token: String,origin: QueueOrigin): Unit = {
    one(c,s"""WITH parent AS MATERIALIZED (SELECT namespace,token,retired FROM pony_retrieval_mf_stages WHERE namespace=? AND token=?),
      queued AS (INSERT INTO pony_retrieval_mf_queue(namespace,kind,source_id,epoch,item,origin_at,from_purge)
        SELECT p.namespace,?,?,?,p.token,${origin.sql} FROM parent p WHERE p.retired AND NOT EXISTS(
          SELECT 1 FROM pony_retrieval_mf_stages child WHERE child.namespace=p.namespace AND child.parent_pin=p.token))
      SELECT 1 FROM parent""",(List[Value](ns,token,StageWork,id,epoch)++origin.args)*)(_ => ()).getOrElse(throw new IllegalStateException("missing pinned manifest parent"))
  }
  private def retireStage(id: String,epoch: Long,token: String,origin: QueueOrigin): Option[String] = {
    // The RETURNING chain orders the writes and gives both kinds of work the same retirement origin.
    val at=origin.at.fold("clock_timestamp()")(_ => "?::timestamptz")
    one(c,s"""WITH retired AS (UPDATE pony_retrieval_mf_stages SET retired=true
        WHERE namespace=? AND token=? AND NOT retired
        RETURNING namespace,token,description,$at AS origin_at,?::boolean AS from_purge),
      description AS (UPDATE pony_retrieval_mf_descriptions d SET retired=true FROM retired s
        WHERE d.namespace=s.namespace AND d.root=s.description AND NOT d.retired RETURNING d.namespace,d.root,s.origin_at,s.from_purge),
      metadata_work AS (INSERT INTO pony_retrieval_mf_queue(namespace,kind,source_id,epoch,item,origin_at,from_purge)
        SELECT namespace,?,?,?,root,origin_at,from_purge FROM description RETURNING 1),
      stage_work AS (INSERT INTO pony_retrieval_mf_queue(namespace,kind,source_id,epoch,item,origin_at,from_purge)
        SELECT s.namespace,?,?,?,s.token,s.origin_at,s.from_purge FROM retired s CROSS JOIN (SELECT count(*) FROM metadata_work) m(n)
        WHERE m.n>=0 AND NOT EXISTS(SELECT 1 FROM pony_retrieval_mf_stages child WHERE child.namespace=s.namespace AND child.parent_pin=s.token))
      SELECT description FROM retired""",(List[Value](ns,token)++origin.args++List[Value](DescriptionWork,id,epoch,StageWork,id,epoch))*
    )(_.getString(1))
  }
  def abandonDescription(t: DescriptionToken): Unit = mutation {
    descriptionToken(t); val id=subject(t.source)
    if(currentLife(id)==t.incarnation) {
      val held=try Some(loadDraft(id,t,t.incarnation)) catch { case e: RetrievalError if e.code=="stale-claim" => None }
      held.foreach { draft =>
        if(draft.assigned.nonEmpty || current(id).exists(_.pin.metadataRevision==draft.root)) conflict
        retireDescription(id,t.incarnation.epoch,draft.root,FreshRetirement)
      }
    }
  }
  def abandon(t: StageToken): Unit = mutation {
    stageToken(t); val id=subject(t.source)
    if(currentLife(id)==t.incarnation) {
      if(current(id).exists(_.pin.pin==ManifestPin(t.version,t.id))) conflict
      val held=try Some(loadStage(id,t)) catch { case e: RetrievalError if e.code=="stale-claim" => None }
      held.foreach { _ =>
        if(pinned(t.id)) conflict
        retireStage(id,t.incarnation.epoch,t.id,FreshRetirement)
        ()
      }
    }
  }
  def purge(raw: String,expected: Incarnation): Unit = mutation {
    chargeSwitch(); validFence(expected,true)
    check(expected.epoch<Long.MaxValue,"invalid","manifest incarnation cannot advance")
    val id=subject(raw); val held=currentLife(id); val detached=Incarnation(expected.epoch+1,false)
    if(held!=detached) {
      if(held!=expected) stale
      exec(c,"UPDATE pony_retrieval_mf_lives SET epoch=?,live=false WHERE namespace=? AND source_id=?",detached.epoch,ns,id)
      exec(c,"DELETE FROM pony_retrieval_mf_heads WHERE namespace=? AND source_id=?",ns,id)
      enqueue(DetachedWork,id,expected.epoch,"",FreshPurge)
    }
  }

  private def readCollection(r: ResultSet): ManifestCollection = ManifestCollection(r.getLong(1),true,r.getInt(2))
  private val checkpoint = "SELECT next,reclaimed FROM pony_retrieval_mf_checkpoint WHERE namespace=?"
  def collectionCheckpoint: Long = index.checkedManifestOne(c,checkpoint,ns)(_.getLong(1)).getOrElse(0L)
  def collect(cursor: Long): ManifestCollection = mutation {
    check(cursor>=0,"invalid","negative manifest collection cursor")
    guard(ns,CollectorGuardSeed)
    one(c,"SELECT set_config(?,'on',true)",CollectionUnitSetting)(_ => ())
    val last=one(c,checkpoint,ns)(readCollection).getOrElse(ManifestCollection(0L,false,0))
    if(cursor==last.next-1) last
    else {
      if(cursor!=last.next) conflict
      one(c,"""SELECT number,kind,source_id,epoch,item,origin_at,from_purge FROM pony_retrieval_mf_queue
        WHERE namespace=? ORDER BY number LIMIT 1""",ns)(r => (r.getLong(1),r.getString(2),r.getString(3),r.getLong(4),r.getString(5),
        QueueOrigin(Some(r.getObject(6,classOf[OffsetDateTime]).toInstant),r.getBoolean(7)))) match {
        case None => ManifestCollection(cursor,false,0)
        case Some((number,kind,id,epoch,item,origin)) =>
          // Retirement, parent-pin release and origin unlink exclude pinning via the gate alone.
          if(kind==DetachedWork || kind==StageWork) collectSubject(ns+":"+id)
          val reclaimed=kind match {
            case DetachedWork =>
              one(c,"""SELECT token FROM pony_retrieval_mf_stages WHERE namespace=? AND source_id=? AND epoch=? AND NOT retired
                ORDER BY token LIMIT 1""",ns,id,epoch)(_.getString(1)) match {
                case Some(token) => retireStage(id,epoch,token,origin); enqueue(kind,id,epoch,item,origin)
                case None => enqueue(DetachedDescriptions,id,epoch,"",origin)
              }
              0
            case DetachedDescriptions =>
              one(c,"""SELECT root FROM pony_retrieval_mf_descriptions WHERE namespace=? AND source_id=? AND epoch=?
                ORDER BY root LIMIT 1""",ns,id,epoch)(_.getString(1)) match {
                case Some(root) =>
                  val held=one(c,"SELECT retired,drained FROM pony_retrieval_mf_descriptions WHERE namespace=? AND root=?",ns,root)(
                    r => r.getBoolean(1) -> r.getBoolean(2)).get
                  if(held._2) exec(c,"DELETE FROM pony_retrieval_mf_descriptions WHERE namespace=? AND root=?",ns,root)
                  else if(!held._1) retireDescription(id,epoch,root,origin)
                  enqueue(kind,id,epoch,item,origin)
                case None => enqueue(DetachedVersions,id,epoch,"",origin)
              }
              0
            case DetachedVersions =>
              one(c,"""SELECT version_key FROM pony_retrieval_mf_versions WHERE namespace=? AND source_id=? AND epoch=?
                ORDER BY version_key LIMIT 1""",ns,id,epoch)(_.getString(1)).foreach { v =>
                exec(c,"DELETE FROM pony_retrieval_mf_versions WHERE namespace=? AND source_id=? AND epoch=? AND version_key=?",ns,id,epoch,v)
                enqueue(kind,id,epoch,item,origin)
              }
              0
            case StageWork =>
              val range=one(c,"""SELECT first,count,part FROM pony_retrieval_mf_ranges
                WHERE namespace=? AND token=? ORDER BY first LIMIT 1""",ns,item)(r => (r.getInt(1),r.getInt(2),r.getString(3)))
              range.fold {
                one(c,"DELETE FROM pony_retrieval_mf_stages WHERE namespace=? AND token=? AND retired RETURNING parent_pin",
                  ns,item)(r => Option(r.getString(1))).flatten.foreach(releaseParent(id,epoch,_,origin))
                0
              } { (first,count,part) =>
                exec(c,"DELETE FROM pony_retrieval_mf_verified WHERE namespace=? AND token=? AND ordinal>=? AND ordinal<?",ns,item,first,first+count)
                exec(c,"DELETE FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=? AND first=?",ns,item,first)
                val gone=ManifestAnnCollection.deleteUnpinnedPart(c,ns,part)
                enqueue(kind,id,epoch,item,origin)
                gone.flatMap(_.entryIds).foreach(enqueue(ManifestAnn.CheckKind,id,epoch,_,origin))
                gone.size
              }
            case ManifestAnn.CheckKind =>
              if(!ManifestAnnCollection.sweepIfAvailable(c,ns,item)) enqueue(kind,id,epoch,item,origin)
              0
            case DescriptionWork =>
              val page=one(c,"SELECT first,count FROM pony_retrieval_mf_pair_pages WHERE namespace=? AND root=? ORDER BY first LIMIT 1",
                ns,item)(r => r.getInt(1) -> r.getInt(2))
              page match {
                case Some((first,count)) =>
                  exec(c,"DELETE FROM pony_retrieval_mf_pairs WHERE namespace=? AND root=? AND ordinal>=? AND ordinal<?",ns,item,first,first+count)
                  exec(c,"DELETE FROM pony_retrieval_mf_pair_pages WHERE namespace=? AND root=? AND first=?",ns,item,first)
                  enqueue(kind,id,epoch,item,origin)
                case None =>
                  exec(c,"DELETE FROM pony_retrieval_mf_descriptions WHERE namespace=? AND root=? AND retired AND request_key IS NULL",ns,item)
                  exec(c,"""UPDATE pony_retrieval_mf_descriptions SET drained=true,spec=NULL,audience='{}',expires_at=NULL,assigned=NULL
                    WHERE namespace=? AND root=? AND retired""",ns,item)
              }
              0
            case _ => throw new IllegalStateException("unknown manifest collection item")
          }
          val next=Math.incrementExact(cursor)
          exec(c,"DELETE FROM pony_retrieval_mf_queue WHERE namespace=? AND number=?",ns,number)
          exec(c,"""INSERT INTO pony_retrieval_mf_checkpoint VALUES(?,?,?) ON CONFLICT(namespace) DO UPDATE
            SET next=excluded.next,reclaimed=excluded.reclaimed""",ns,next,reclaimed)
          ManifestCollection(next,true,reclaimed)
      }
    }
  }
}

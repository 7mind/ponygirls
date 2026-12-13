package ponygirls.retrieval.postgres

import ponygirls.auth.{IndexingPolicy,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.{Vectors => CoreVectors,*}
import ponygirls.runtime.{JdbcFailure,RuntimeFailure,ServerTimeout}
import ponygirls.storage.StorageFailure
import cats.effect.IO
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,PreparedStatement,ResultSet,Types}
import java.time.{Instant,OffsetDateTime,ZoneOffset}
import java.time.temporal.ChronoUnit
import java.util.{Base64,UUID}
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

private[postgres] object Jdbc {
  /** A vector in pgvector's text form (`Vectors.sql`), for a placeholder that its statement casts, `?::vector`. It is
    * bound without a declared type, so the server gives the parameter the type of the cast when it parses the
    * statement and reads the text once for an execution. A `String` is declared character varying by the driver, and
    * the cast then converts it wherever the expression is evaluated: in a generic plan, for every row. */
  final case class VectorText(text: String)
  final case class BytesArray(values: Vector[Array[Byte]])
  final case class Ints(values: Vector[Int])
  final case class Longs(values: Vector[Long])
  type Value = BytesArray | Ints | Longs | String | Int | Long | Boolean | Array[Byte] | BigDecimal | Instant | VectorText
  def bind(p: PreparedStatement,args: Seq[Value]): Unit = args.zipWithIndex.foreach { (value,i) => value match {
    // Bind native arrays without obtaining a java.sql.Array: bounded transaction callbacks cannot expose
    // handles with lazy I/O. pgjdbc encodes these Java arrays as bytea[], int4[] and int8[], respectively.
    case BytesArray(xs) => p.setObject(i+1,xs.toArray,Types.ARRAY)
    case Ints(xs) => p.setObject(i+1,xs.toArray,Types.ARRAY)
    case Longs(xs) => p.setObject(i+1,xs.toArray,Types.ARRAY)
    case x: String => p.setString(i+1,x)
    case x: Int => p.setInt(i+1,x)
    case x: Long => p.setLong(i+1,x)
    case x: Boolean => p.setBoolean(i+1,x)
    case x: Array[Byte] => p.setBytes(i+1,x)
    case x: BigDecimal => p.setBigDecimal(i+1,x.bigDecimal)
    case x: Instant => p.setObject(i+1,OffsetDateTime.ofInstant(x,ZoneOffset.UTC))
    case x: VectorText => p.setObject(i+1,x.text,Types.OTHER)
  } }
  def exec(c: Connection,sql: String,args: Value*): Int = Using.resource(c.prepareStatement(sql)) { p => bind(p,args); if(sql.startsWith("SELECT") || sql.startsWith("SET")) { p.execute(); 0 } else p.executeUpdate() }
  def rows[A](c: Connection,sql: String,args: Value*)(read: ResultSet => A): List[A] = Using.resource(c.prepareStatement(sql)) { p => bind(p,args); Using.resource(p.executeQuery()) { r => val out=List.newBuilder[A]; while(r.next()) out+=read(r); out.result() } }
  def one[A](c: Connection,sql: String,args: Value*)(read: ResultSet => A): Option[A] = rows(c,sql,args*)(read).headOption
  def key(value: String): String = Base64.getUrlEncoder.withoutPadding.encodeToString(bytes(value))
  /** The key of a source id that a caller names: `invalid` for an id beyond its bound ([[RetrievalChecks.sourceId]]) or
    * one that cannot be encoded, before any statement holds it. */
  def sourceKey(id: String): String = { RetrievalChecks.sourceId(id); key(id) }
  def unkey(value: String): String = new String(Base64.getUrlDecoder.decode(value),UTF_8)
  def bytes(value: String): Array[Byte] = { RetrievalChecks(UTF_8.newEncoder().canEncode(value),"invalid","invalid Unicode retrieval value"); value.getBytes(UTF_8) }
}
private[postgres] final case class RetrievalPlan(sql: String,args: List[Jdbc.Value])
/** The transactions a [[PostgresRetrieval]] store runs its units of work in, those that only read among them: `run`
  * gets the connection of one transaction, committed when it returns and rolled back when it throws. */
trait RetrievalTransactions {
  def transaction[A](run: Connection => A): IO[A]
}

/** How a store's semantic leg chooses its candidates. */
enum SemanticScan {
  /** The exact scan while the published chunks counted for a query are at most `exactScanChunks` (those in the query's
    * scope for a reader, for a query with Boolean or range filters, or for an account-controlled store; otherwise the
    * whole namespace). Above it the approximate HNSW scan. Explicit source IDs always take the exact scan. */
  case Adaptive(exactScanChunks: Int)
  /** Always the exact scan over the chunks the query may see: no count chooses the path and no approximate index is
    * walked, so the candidates depend on authorised rows only. Its cost grows with the chunks in the query's scope. */
  case Exact
}

/** The PostgreSQL index. All operations run on the caller's Connection: projection/outbox/publication can
  * participate atomically in authoritative app mutations. Never opens/commits a tx.
  * Callers must synchronize EVERY visibility/archive/delete mutation using put/remove
  * in that same transaction. Principal authentication/revocation is app-owned; this
  * is not a cache of a previously computed allowed-ID list.
  * `on(c)` is the same index as the backend-neutral [[RetrievalUnit]], `units(transactions)` as a [[RetrievalStore]];
  * the limits and the retry back-off are [[RetrievalUnit]]'s.
  */
final class PostgresRetrieval private[postgres](val namespace: String,val profile: Option[RetrievalProfile],private[postgres] val candidatesPerLeg: Int,private[postgres] val scan: SemanticScan,indexing: Option[(IndexingService,IndexingPolicy)],val layout: RetrievalLayout,manifestRankScan: ManifestRankScan,manifestCompletion: Option[ManifestCompletionBudget]) {
  import Jdbc.*
  private[postgres] def this(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,scan: SemanticScan,indexing: Option[(IndexingService,IndexingPolicy)]) =
    this(namespace,profile,candidatesPerLeg,scan,indexing,RetrievalLayout.Direct,ManifestRankScan.Exact,None)
  private[postgres] def this(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,exactScanChunks: Int,indexing: Option[(IndexingService,IndexingPolicy)]) =
    this(namespace,profile,candidatesPerLeg,SemanticScan.Adaptive(exactScanChunks),indexing)
  def this(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,exactScanChunks: Int) = this(namespace,profile,candidatesPerLeg,exactScanChunks,None)
  /** Without account control, with the semantic scan named. */
  def this(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,scan: SemanticScan) = this(namespace,profile,candidatesPerLeg,scan,None)
  /** Account-controlled, with the semantic scan named. */
  def this(namespace: String,profile: Option[RetrievalProfile],service: IndexingService,policy: IndexingPolicy,scan: SemanticScan) =
    this(namespace,profile,CandidatePolicy.candidatesPerLeg,scan,Some(service->policy))
  def this(namespace: String,profile: Option[RetrievalProfile]) = this(namespace,profile,CandidatePolicy.candidatesPerLeg,PostgresCandidatePolicy.exactScanChunks,None)
  def this(namespace: String,profile: Option[RetrievalProfile],service: IndexingService,policy: IndexingPolicy) =
    this(namespace,profile,CandidatePolicy.candidatesPerLeg,PostgresCandidatePolicy.exactScanChunks,Some(service->policy))
  val controlsIndexing: Boolean = indexing.nonEmpty
  RetrievalChecks(candidatesPerLeg>0,"config","candidate window must be positive")
  scan match {
    case SemanticScan.Adaptive(exactScanChunks) => RetrievalChecks(exactScanChunks>=0,"config","exact-scan threshold must not be negative")
    case SemanticScan.Exact => ()
  }
  private def rankingLimit(mode: RetrievalMode): Int = if(mode==RetrievalMode.Hybrid) candidatesPerLeg*2 else candidatesPerLeg
  RetrievalChecks.text(namespace,128)
  profile.foreach(_.validate())
  private val ns=key(namespace)
  private def transaction(c: Connection): Unit = RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
  private val rule=ponygirls.retrieval.lexical.LexicalRule.id
  private[postgres] val isManifest = layout==RetrievalLayout.Manifest
  private val ruleName=if(isManifest) "manifest/"+rule.name else rule.name
  private[postgres] def manifest(c: Connection,joint: Option[PostgresRetrieval.Joint]): ManifestWrite = {
    RetrievalChecks(isManifest,"config","operation requires Manifest layout")
    new ManifestWrite(c,this,ns,indexing,() => joint.getOrElse(throw RetrievalError("config","manifest switch requires a joint scope")).charge(this))
  }
  private def direct(): Unit = RetrievalChecks(!isManifest,"config","operation requires Direct layout")
  private val directData="EXISTS(SELECT 1 FROM pony_retrieval_sources WHERE namespace=n.ns) OR EXISTS(SELECT 1 FROM pony_retrieval_profiles WHERE namespace=n.ns)"
  private val hasData=if(isManifest) directData+" OR EXISTS(SELECT 1 FROM pony_retrieval_mf_lives WHERE namespace=n.ns)" else directData
  private val incomplete=if(isManifest) "false" else List("head_chunks","parked_chunks","chunks").map(t =>
    s"EXISTS(SELECT 1 FROM pony_retrieval_$t WHERE namespace=n.ns AND lex_build IS NULL)").mkString(" OR ")
  /** Same snapshot as the read, including the absent-source case. A writer keeps a compatible marker locked
    * through its last statement; a read needs no row lock (and may be in a read-only transaction). */
  private def guard(lock: Boolean): RetrievalPlan = {
    val hold=if(lock) " FOR SHARE" else ""
    RetrievalPlan(s"""SELECT CASE WHEN r.namespace IS NULL THEN NOT ($hasData)
      ELSE r.ready AND r.name=? AND r.revision=? AND r.spec_sha256=? AND NOT ($incomplete) END AS rule_ok,r.namespace IS NOT NULL AS rule_bound FROM (VALUES (?::text)) n(ns)
      LEFT JOIN LATERAL(SELECT * FROM pony_retrieval_lex_rules WHERE namespace=n.ns$hold) r ON true""",List(ruleName,rule.revision,rule.specSha256,ns))
  }
  private def requireRule(ok: Boolean): Unit = RetrievalChecks(ok,"config",s"lexical rule missing or incompatible in namespace $namespace; rebuild the retrieval index")
  private def checkRule(c: Connection,lock: Boolean): Unit = {
    val g=guard(lock); requireRule(one(c,g.sql,g.args*)(_.getBoolean(1)).contains(true))
  }
  private[postgres] def checkManifest(c: Connection,lock: Boolean): Unit = {
    manifestMarker(c,lock)
    ()
  }
  private[postgres] def manifestMarker(c: Connection,lock: Boolean): Boolean = {
    transaction(c); RetrievalChecks(isManifest,"config","operation requires Manifest layout")
    val g=guard(lock)
    one(c,g.sql,g.args*) { r => requireRule(r.getBoolean("rule_ok")); r.getBoolean("rule_bound") }.get
  }
  private[postgres] def checkedManifestOne[A](c: Connection,sql: String,args: Value*)(read: ResultSet => A): Option[A] = {
    transaction(c); checkedOne(c,false,sql,args*)(read)
  }
  private[postgres] def bindRule(c: Connection): Unit = {
    exec(c,s"""INSERT INTO pony_retrieval_lex_rules(namespace,name,revision,spec_sha256)
      SELECT n.ns,?,?,? FROM (VALUES (?::text)) n(ns) WHERE NOT EXISTS(SELECT 1 FROM pony_retrieval_lex_rules WHERE namespace=n.ns)
      AND NOT ($hasData) ON CONFLICT(namespace) DO NOTHING""",ruleName,rule.revision,rule.specSha256,ns)
    val g=guard(true)
    requireRule(one(c,g.sql,g.args*)(r => r.getBoolean("rule_ok") && r.getBoolean("rule_bound")).contains(true))
  }
  // A correlated LIMIT 0 never requests a row from its input (including an aggregate's input). The outer
  // left join still returns the failed identity, independent of how expensive the rejected read would be.
  private val gatedLimit="LIMIT CASE WHEN gate.rule_ok THEN NULL::bigint ELSE 0::bigint END"
  /** Append control fields after the operation's columns, so its JDBC reader is unchanged. Check the marker even
    * when the operation finds no row. Writers use this for their first locking read, before changing any data. */
  private def checkedOne[A](c: Connection,lock: Boolean,sql: String,args: Value*)(read: ResultSet => A): Option[A] = {
    val g=guard(lock)
    one(c,s"""WITH gate AS MATERIALIZED(${g.sql}) SELECT held.*,gate.rule_ok FROM gate LEFT JOIN LATERAL
      (SELECT q.*,true AS rule_found FROM ($sql) q $gatedLimit) held ON true""",(g.args++args)*) { r =>
      requireRule(r.getBoolean("rule_ok")); Option.when(r.getBoolean("rule_found"))(read(r))
    }.flatten
  }
  private def allowed(owners: String): String = indexing.fold("true") { (service,policy) => IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,owners) }
  private[postgres] def manifestRead(c: Connection): ManifestRead = {
    RetrievalChecks(isManifest,"config","operation requires Manifest layout")
    new ManifestRead(c,this,ns,allowed)
  }
  private def preferenceEpoch(owners: String): String = indexing.fold("0::bigint") { (service,_) => IndexingPreferenceSql.epochSql(service,owners) }
  private def encodedOwners(owners: Set[String]): String = owners.iterator.map(IndexingPreferenceSql.ownerKey).toSet.toList.sorted.mkString(",")
  /** Source row is already locked. Read committed gives the policy query a new snapshot AFTER acquiring the preference locks. */
  private def lockedPreferenceEpoch(c: Connection,id: String,owners: String): Option[Long] = indexing match {
    case None => Some(0L)
    case Some(_) if owners.isEmpty => None
    case Some((service,_)) =>
      RetrievalChecks(c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,"config","indexing preferences require read committed")
      IndexingPreferenceSql.lockRead(c,service,owners.split(',').toList)
      one(c,s"SELECT ${preferenceEpoch("owner_keys")} FROM pony_retrieval_sources WHERE namespace=? AND id=? AND ${allowed("owner_keys")}",ns,id)(_.getLong(1))
  }
  def initialize(c: Connection): Unit = {
    transaction(c)
    if(controlsIndexing) IndexingPreferenceSql.initialize(c)
    Schema.migrate(c)
    if(profile.nonEmpty) bindRule(c) else checkRule(c,false)
    profile.foreach { p =>
      exec(c,"INSERT INTO pony_retrieval_profiles(namespace,id,space,descriptor,policy) VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING",ns,p.id,p.space.id,p.space.json.noSpaces,bytes(p.policy))
      RetrievalChecks(one(c,"SELECT space=? AND descriptor=? AND policy=? FROM pony_retrieval_profiles WHERE namespace=? AND id=?",p.space.id,p.space.json.noSpaces,bytes(p.policy),ns,p.id)(_.getBoolean(1)).contains(true),"config","immutable retrieval profile mismatch")
    }
  }
  private def provenance(p: ChunkProvenance): String = Json.arr(Json.fromString(p.field),p.pointer.fold(Json.Null)(Json.fromString),p.start.fold(Json.Null)(Json.fromInt),p.end.fold(Json.Null)(Json.fromInt)).noSpaces
  private def readChunk(r: ResultSet): InputChunk = {
    val p=io.circe.parser.parse(new String(r.getBytes("provenance"),UTF_8)).toOption.get.asArray.get
    val fields=LexicalColumns.readSegments(r.getBytes("segments"))
    InputChunk.withSegments(unkey(r.getString("chunk_id")),new String(r.getBytes("body"),UTF_8),ChunkProvenance(p(0).asString.get,p(1).asString,p(2).asNumber.flatMap(_.toInt),p(3).asNumber.flatMap(_.toInt)),fields)
  }
  // Keep the earlier three-element JSON tuple for default segments. A fourth element, the ordered array of
  // raw fields, is inside that tuple, not the next chunk: nested JSON arrays delimit both tuples and fields.
  // An omitted field array is uniquely recovered as [text], so the admitted inputs encode injectively before hashing.
  private[postgres] def inputDigest(chunks: List[InputChunk]): String = {
    val utf8=UTF_8.newEncoder()
    def valid(value: String): Boolean = utf8.canEncode(value)
    RetrievalChecks.hash(Json.arr(chunks.map { ch =>
      val p=ch.provenance
      RetrievalChecks(valid(ch.id) && valid(ch.text) && valid(p.field) && p.pointer.forall(valid),"invalid","invalid Unicode retrieval value")
      val legacy=List(Json.fromString(ch.id),Json.fromString(ch.text),Json.fromString(provenance(p)))
      val fields=ch.segments
      val tuple=if(fields==Vector(ch.text)) legacy else {
        RetrievalChecks(fields.forall(valid),"invalid","invalid Unicode retrieval value")
        legacy :+ Json.arr(fields.map(Json.fromString)*)
      }
      Json.arr(tuple*)
    }*).noSpaces)
  }
  private def heads(c: Connection,id: String,parked: Boolean): List[InputChunk] =
    rows(c,s"SELECT chunk_id,body,provenance,segments FROM ${if(parked) "pony_retrieval_parked_chunks" else "pony_retrieval_head_chunks"} WHERE namespace=? AND source_id=? ORDER BY ordinal",ns,id)(readChunk)
  private def enqueue(c: Connection,id: String,epoch: Long,target: String): Unit = {
    exec(c,"INSERT INTO pony_retrieval_jobs(namespace,id,source_id,epoch,profile,run_id) VALUES(?,?,?,?,?,?)",ns,UUID.randomUUID().toString,id,epoch,target,UUID.randomUUID().toString)
    ()
  }
  private def clearParked(c: Connection,id: String): Unit = {
    exec(c,"DELETE FROM pony_retrieval_parked_chunks WHERE namespace=? AND source_id=?",ns,id)
    ()
  }
  /** Only after allowance is locked; until then keep the earlier lexical index and the raw replacement separate. */
  private def materializeParked(c: Connection,id: String): Unit = {
    if(exec(c,"UPDATE pony_retrieval_sources SET head_parked=false WHERE namespace=? AND id=? AND head_parked",ns,id)>0) {
      exec(c,"DELETE FROM pony_retrieval_head_chunks WHERE namespace=? AND source_id=?",ns,id)
      exec(c,s"""INSERT INTO pony_retrieval_head_chunks(namespace,source_id,ordinal,chunk_id,body,provenance,${LexicalColumns.columns})
        SELECT namespace,source_id,ordinal,chunk_id,body,provenance,${LexicalColumns.columns} FROM pony_retrieval_parked_chunks WHERE namespace=? AND source_id=?""",ns,id)
      clearParked(c,id)
    }
  }
  private def replaceMetadata(c: Connection,id: String,attributes: Vector[ProjectionAttribute],principals: Set[String]): Unit = {
    exec(c,"DELETE FROM pony_retrieval_attributes WHERE namespace=? AND source_id=?",ns,id)
    attributes.groupBy(_.key).valuesIterator.foreach { pairs =>
      pairs.zipWithIndex.foreach { (a,ordinal) =>
        if(ordinal==0) exec(c,"INSERT INTO pony_retrieval_attributes VALUES(?,?,?,?)",ns,id,a.key.value,bytes(a.value.value))
        else exec(c,"INSERT INTO pony_retrieval_extra_attributes(namespace,source_id,key,value,ordinal) VALUES(?,?,?,?,?)",ns,id,a.key.value,bytes(a.value.value),ordinal)
      }
    }
    exec(c,"DELETE FROM pony_retrieval_audience WHERE namespace=? AND source_id=?",ns,id)
    principals.foreach(p => exec(c,"INSERT INTO pony_retrieval_audience VALUES(?,?,?)",ns,id,p))
  }
  def describe(c: Connection,id: String,expectedVersion: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit = {
    if(isManifest) return manifest(c,None).describe(id,Left(expectedVersion),ManifestDescription(attributes,audience,eligible,archived,expiresAt))
    transaction(c)
    RetrievalChecks(id.nonEmpty && expectedVersion.nonEmpty,"invalid","invalid source description")
    val encoded=sourceKey(id); val version=key(expectedVersion); val pairs=ProjectionAttribute.canonical(attributes); val principals=audience.map(key)
    expiresAt.foreach(EpochSeconds.check)
    checkedOne(c,true,"SELECT version FROM pony_retrieval_sources WHERE namespace=? AND id=? AND head_generation<>'' FOR UPDATE",ns,encoded)(_.getString(1)).foreach { held =>
      RetrievalChecks(held==version,"conflict","source head version changed")
      exec(c,"UPDATE pony_retrieval_sources SET eligible=?,archived=?,expires_at=NULLIF(?,'')::numeric WHERE namespace=? AND id=?",eligible,archived,expiresAt.fold("")(_.value.bigDecimal.toPlainString),ns,encoded)
      replaceMetadata(c,encoded,pairs,principals)
    }
  }
  def admissionAccounts(c: Connection,after: Option[String],limit: Int): AdmissionPage[String] = {
    transaction(c); AdmissionRead.accounts(c,ns,after,limit)
  }
  def admissionMemberships(c: Connection,after: Option[AdmissionEdge],limit: Int): AdmissionPage[AdmissionEdge] = {
    transaction(c); AdmissionRead.memberships(c,ns,after,limit)
  }
  def setAdmissionEnabled(c: Connection,account: String,enabled: Boolean): Unit = {
    transaction(c); ScopeSql.setEnabled(c,ns,account,enabled)
  }
  def setAdmissionMembership(c: Connection,account: String,group: String,member: Boolean): Unit = {
    transaction(c); ScopeSql.setMembership(c,ns,account,group,member)
  }
  def put(c: Connection,source: SourceProjection): Unit = {
    direct()
    transaction(c)
    RetrievalChecks(source.id.nonEmpty && source.version.nonEmpty && source.chunks.size<=RetrievalUnit.MaxSourceChunks && source.chunks.map(_.id).distinct.size==source.chunks.size,"invalid","invalid source projection")
    val pairs=ProjectionAttribute.canonical(source.attributes)
    val admissionOwner=source.admissionOwner.map(ScopeSql.account)
    val principals=source.audience.map(key)
    source.expiresAt.foreach(EpochSeconds.check)
    val id=sourceKey(source.id); val version=key(source.version); val digest=inputDigest(source.chunks); val target=profile.fold("")(_.id)
    bindRule(c)
    // Creates or locks the row in one statement: a row deleted (purged) between finding and locking it is inserted afresh.
    // Assigning the key column takes the FOR UPDATE lock strength of a locking read.
    val old=one(c,"""INSERT INTO pony_retrieval_sources(namespace,id,version,input_digest,target_profile,head_generation) VALUES(?,?,?,?,?,?)
      ON CONFLICT(namespace,id) DO UPDATE SET id=EXCLUDED.id RETURNING version,input_digest,target_profile,epoch,head_generation,array_to_string(owner_keys,','),head_parked""",ns,id,version,digest,target,UUID.randomUUID().toString)(r => (r.getString(1),r.getString(2),r.getString(3),r.getLong(4),r.getString(5),r.getString(6),r.getBoolean(7))).get
    val owners=if(controlsIndexing) encodedOwners(source.owners) else ""
    RetrievalChecks(old._1!=version || old._2==digest,"conflict","source version reused with different retrieval content")
    RetrievalChecks(!controlsIndexing || old._1!=version || old._6.isEmpty || old._6==owners,"conflict","source version reused with different indexing owners")
    val changed=old._1!=version || old._3!=target || old._4==0L || old._5.isEmpty
    exec(c,"UPDATE pony_retrieval_sources SET eligible=?,archived=?,expires_at=NULLIF(?,'')::numeric,owner_keys=string_to_array(?,',') WHERE namespace=? AND id=?",source.eligible,source.archived,source.expiresAt.fold("")(_.value.bigDecimal.toPlainString),owners,ns,id)
    admissionOwner match {
      case Some(account) => exec(c,"""INSERT INTO pony_retrieval_source_admission VALUES(?,?,?) ON CONFLICT(namespace,source_id) DO UPDATE
        SET account=EXCLUDED.account WHERE pony_retrieval_source_admission.account<>EXCLUDED.account""",ns,id,account)
      case None => exec(c,"DELETE FROM pony_retrieval_source_admission WHERE namespace=? AND source_id=?",ns,id)
    }
    replaceMetadata(c,id,pairs,principals)
    if(changed) {
      val epoch=old._4+1
      val parked=lockedPreferenceEpoch(c,id,owners).isEmpty
      exec(c,"UPDATE pony_retrieval_sources SET version=?,input_digest=?,target_profile=?,epoch=?,head_generation=?,head_parked=? WHERE namespace=? AND id=?",version,digest,target,epoch,UUID.randomUUID().toString,parked,ns,id)
      exec(c,"UPDATE pony_retrieval_jobs SET state='Superseded',fence=fence+1 WHERE namespace=? AND source_id=? AND state<>'Complete'",ns,id)
      if(controlsIndexing) clearParked(c,id)
      if(!parked) exec(c,"DELETE FROM pony_retrieval_head_chunks WHERE namespace=? AND source_id=?",ns,id)
      val table=if(parked) "pony_retrieval_parked_chunks" else "pony_retrieval_head_chunks"
      val insert=s"INSERT INTO $table(namespace,source_id,ordinal,chunk_id,body,provenance,${LexicalColumns.columns}) VALUES(?,?,?,?,?,?,(SELECT build FROM pony_retrieval_lex_rules WHERE namespace=?),?,?,?,?,?,?,?,?)"
      source.chunks.zipWithIndex.foreach { (ch,i) =>
        exec(c,insert,(List[Value](ns,id,i,key(ch.id),bytes(ch.text),bytes(provenance(ch.provenance)),ns)++LexicalColumns.values(ch))*)
      }
      profile.foreach(p => enqueue(c,id,epoch,p.id))
    } else if(old._7 && lockedPreferenceEpoch(c,id,owners).isDefined) materializeParked(c,id)
  }
  def putAll(c: Connection,sources: Seq[SourceProjection]): Unit = { direct(); sources.foreach(put(c,_)) }
  /** Whether `put(source)` would leave the index as it is: the checks of `put` in its order, against the rows as this
    * transaction reads them, without a lock and without a write. A refusal of `put` is "no". */
  private def settled(c: Connection,source: SourceProjection): Boolean = try {
    RetrievalChecks(source.id.nonEmpty && source.version.nonEmpty && source.chunks.size<=RetrievalUnit.MaxSourceChunks && source.chunks.map(_.id).distinct.size==source.chunks.size,"invalid","invalid source projection")
    val pairs=ProjectionAttribute.canonical(source.attributes)
    val admissionOwner=source.admissionOwner.map(owner => ScopeSql.account(owner).toVector)
    val principals=source.audience.map(key)
    source.expiresAt.foreach(EpochSeconds.check)
    val id=sourceKey(source.id); val version=key(source.version); val digest=inputDigest(source.chunks); val target=profile.fold("")(_.id)
    val owners=if(controlsIndexing) encodedOwners(source.owners) else ""
    val allowance=indexing.fold("true")(_ => if(owners.isEmpty) "false" else allowed("owner_keys"))
    checkedOne(c,false,s"""SELECT version,input_digest,target_profile,epoch,head_generation,array_to_string(owner_keys,','),head_parked,eligible,archived,
      expires_at IS NOT DISTINCT FROM NULLIF(?,'')::numeric,$allowance,
      (SELECT a.account FROM pony_retrieval_source_admission a WHERE a.namespace=s.namespace AND a.source_id=s.id)
      FROM pony_retrieval_sources s WHERE namespace=? AND id=?""",source.expiresAt.fold("")(_.value.bigDecimal.toPlainString),ns,id) { r =>
      (r.getString(1),r.getString(2),r.getString(3),r.getLong(4),r.getString(5),r.getString(6),r.getBoolean(7),r.getBoolean(8),r.getBoolean(9),r.getBoolean(10),r.getBoolean(11),Option(r.getBytes(12)).map(_.toVector))
    }.exists { (heldVersion,heldDigest,heldTarget,epoch,generation,heldOwners,parked,eligible,archived,sameExpiry,allows,heldAdmissionOwner) =>
      RetrievalChecks(heldVersion!=version || heldDigest==digest,"conflict","source version reused with different retrieval content")
      RetrievalChecks(!controlsIndexing || heldVersion!=version || heldOwners.isEmpty || heldOwners==owners,"conflict","source version reused with different indexing owners")
      val changed=heldVersion!=version || heldTarget!=target || epoch==0L || generation.isEmpty
      val attributes=rows(c,"SELECT key,value FROM pony_retrieval_attributes WHERE namespace=? AND source_id=?",ns,id)(r => r.getString(1) -> r.getBytes(2).toVector).toSet
      val audience=rows(c,"SELECT principal FROM pony_retrieval_audience WHERE namespace=? AND source_id=?",ns,id)(_.getString(1)).toSet
      !changed && eligible==source.eligible && archived==source.archived && sameExpiry && heldOwners==owners &&
        heldAdmissionOwner==admissionOwner && attributes==pairs.map(a => a.key.value -> bytes(a.value.value).toVector).toSet && audience==principals && !(parked && allows)
    }
  } catch { case e: RetrievalError if e.code!="config" => false }
  def outstanding(c: Connection,sources: Seq[SourceProjection]): Outstanding = {
    if(isManifest) return new ManifestRead(c,this,ns,allowed).outstanding(sources)
    transaction(c)
    RetrievalChecks(sources.map(_.id).distinct.size==sources.size,"invalid","a source is asked for once")
    val projection=sources.filterNot(settled(c,_))
    val attribution=if(!controlsIndexing) Nil else sources.filter { source =>
      // No statement for an id that is none of the port's: beyond its bound, or not encodable.
      RetrievalChecks.idWithinBound(source.id) && UTF_8.newEncoder().canEncode(source.id) && checkedOne(c,false,"""SELECT 1 FROM pony_retrieval_sources s JOIN pony_retrieval_generations g ON g.namespace=s.namespace AND g.id=s.published
        WHERE s.namespace=? AND s.id=? AND cardinality(g.owner_keys)=0""",ns,key(source.id))(_ => true).nonEmpty
    }
    Outstanding(projection.map(_.id).toSet,attribution.map(_.id).toSet)
  }
  /** One-time reattribution of the current legacy publication from its exact indexed version.
    * Unknown attribution remains hidden; if there is no outstanding replacement, schedule one for the head. */
  def backfillPublishedOwners(c: Connection,id: String)(ownersForVersion: String => Set[String]): Unit = {
    direct()
    transaction(c)
    if(controlsIndexing) {
      val encoded=sourceKey(id)
      val publication=checkedOne(c,true,"""SELECT g.id,g.version FROM pony_retrieval_sources s JOIN pony_retrieval_generations g ON g.namespace=s.namespace AND g.id=s.published
        WHERE s.namespace=? AND s.id=? AND cardinality(g.owner_keys)=0 FOR UPDATE OF s""",ns,encoded)(r => (r.getString(1),unkey(r.getString(2))))
      publication.foreach { (generation,version) =>
        val owners=encodedOwners(ownersForVersion(version))
        if(owners.nonEmpty) exec(c,"UPDATE pony_retrieval_generations SET owner_keys=string_to_array(?,',') WHERE namespace=? AND id=? AND cardinality(owner_keys)=0",owners,ns,generation)
        else profile.foreach { p =>
          val epoch=one(c,"""UPDATE pony_retrieval_sources s SET epoch=s.epoch+1 WHERE s.namespace=? AND s.id=? AND s.target_profile=? AND cardinality(s.owner_keys)>0
            AND EXISTS(SELECT 1 FROM pony_retrieval_jobs j WHERE j.namespace=s.namespace AND j.source_id=s.id AND j.epoch=s.epoch AND j.state='Complete') RETURNING s.epoch""",ns,encoded,p.id)(_.getLong(1))
          epoch.foreach(enqueue(c,encoded,_,p.id))
        }
      }
    }
  }
  private def sourceExists(c: Connection,id: String): Boolean =
    one(c,"SELECT 1 FROM pony_retrieval_sources WHERE namespace=? AND id=?",ns,id)(_ => true).contains(true)
  private def lockSource(c: Connection,id: String): Boolean =
    checkedOne(c,true,"SELECT id FROM pony_retrieval_sources WHERE namespace=? AND id=? FOR UPDATE",ns,id)(_ => true).contains(true)
  def remove(c: Connection,id: String): Unit = {
    direct()
    transaction(c)
    val encoded=sourceKey(id)
    if(!sourceExists(c,encoded)) checkRule(c,false)
    else DirectAnnMutation.fenced(c,ns) { links =>
      if(lockSource(c,encoded)) {
        exec(c,"UPDATE pony_retrieval_jobs SET state='Superseded',fence=fence+1 WHERE namespace=? AND source_id=?",ns,encoded)
        exec(c,"UPDATE pony_retrieval_sources SET eligible=false,epoch=epoch+1,published=NULL,head_generation='',head_parked=false WHERE namespace=? AND id=?",ns,encoded)
        exec(c,"DELETE FROM pony_retrieval_audience WHERE namespace=? AND source_id=?",ns,encoded)
        links.erase(encoded,purge=false)
        // A later explicit same-version restore must rebuild, not resurrect a stranded job.
        exec(c,"DELETE FROM pony_retrieval_head_chunks WHERE namespace=? AND source_id=?",ns,encoded)
        if(controlsIndexing) clearParked(c,encoded)
      }
    }
  }
  /** Deletes every row derived from the source in this namespace. A later call with a held claim is stale;
    * a new projection of the id binds it afresh, independently of any earlier content. */
  def purge(c: Connection,id: String): Unit = purgeAll(c,List(id))
  private def purgeFenced(c: Connection,links: DirectAnnMutation.Links,encoded: String): Unit = {
    if(lockSource(c,encoded)) {
      exec(c,"DELETE FROM pony_retrieval_accepted a USING pony_retrieval_jobs j WHERE a.namespace=? AND j.namespace=a.namespace AND j.id=a.job_id AND j.source_id=?",ns,encoded)
      exec(c,"DELETE FROM pony_retrieval_jobs WHERE namespace=? AND source_id=?",ns,encoded)
      links.erase(encoded,purge=true)
      List("pony_retrieval_generations","pony_retrieval_head_chunks","pony_retrieval_parked_chunks","pony_retrieval_attributes","pony_retrieval_audience")
        .foreach(table => exec(c,s"DELETE FROM $table WHERE namespace=? AND source_id=?",ns,encoded))
      exec(c,"DELETE FROM pony_retrieval_sources WHERE namespace=? AND id=?",ns,encoded)
    }
  }
  /** Like separate purges in input order, with one fence for the entire link-changing suffix. */
  def purgeAll(c: Connection,ids: Seq[String]): Unit = {
    direct()
    val rest=ids.iterator
    if(!rest.hasNext) return
    transaction(c)
    var first=sourceKey(rest.next())
    // Prove leading misses using only the source identity. The namespace guard must still reject an
    // incompatible layout, before reporting an invalid id later in the batch.
    while(!sourceExists(c,first)) {
      if(!rest.hasNext) { checkRule(c,false); return }
      first=try sourceKey(rest.next()) catch { case e: RetrievalError => checkRule(c,false); throw e }
    }
    DirectAnnMutation.fenced(c,ns) { links =>
      purgeFenced(c,links,first)
      rest.foreach(id => purgeFenced(c,links,sourceKey(id)))
    }
  }
  /** `now` (caller's retry clock) decides back-off and expiry; leases use the database clock.
    * Due: Queued past its back-off, or Running past its lease (an expired lease is its own back-off). */
  def claim(c: Connection,leaseSeconds: Int,now: Instant): Option[WorkClaim] = {
    transaction(c); RetrievalChecks(leaseSeconds>0 && leaseSeconds<=RetrievalUnit.MaxLeaseSeconds,"invalid","invalid retrieval lease")
    if(isManifest) { checkRule(c,false); return None }
    if(profile.isEmpty) checkRule(c,false)
    profile.flatMap { p =>
      val policyExpired=if(controlsIndexing) s" OR j.preference_epoch IS DISTINCT FROM ${preferenceEpoch("s.owner_keys")}" else ""
      val due=s"((j.state='Queued' AND (j.not_before IS NULL OR j.not_before<=?)) OR (j.state='Running' AND (j.lease_until<clock_timestamp()$policyExpired)))"
      // Lock source before preference and job rows, matching put/remove/publication lock order.
      val source=checkedOne(c,true,s"""SELECT s.id,s.version,array_to_string(s.owner_keys,','),s.head_parked FROM pony_retrieval_sources s
        WHERE s.namespace=? AND s.target_profile=? AND s.eligible AND (s.expires_at IS NULL OR s.expires_at>?) AND ${allowed("s.owner_keys")} AND EXISTS(
        SELECT 1 FROM pony_retrieval_jobs j WHERE j.namespace=s.namespace AND j.source_id=s.id AND j.epoch=s.epoch AND j.profile=s.target_profile AND $due) ORDER BY s.id FOR UPDATE OF s SKIP LOCKED LIMIT 1""",ns,p.id,EpochSeconds.fromInstant(now).value,now)(r => (r.getString(1),r.getString(2),r.getString(3),r.getBoolean(4)))
      source.flatMap { (id,version,owners,parked) => lockedPreferenceEpoch(c,id,owners).flatMap { policy =>
        one(c,s"""UPDATE pony_retrieval_jobs SET state='Running',attempts=attempts+1,fence=fence+1,preference_epoch=?,not_before=NULL,lease_until=clock_timestamp()+make_interval(secs=>?) WHERE namespace=? AND id=(
          SELECT j.id FROM pony_retrieval_jobs j JOIN pony_retrieval_sources s ON s.namespace=j.namespace AND s.id=j.source_id WHERE j.namespace=? AND j.source_id=? AND j.epoch=s.epoch AND j.profile=s.target_profile AND $due FOR UPDATE OF j SKIP LOCKED LIMIT 1) RETURNING id,epoch,fence,run_id,profile,attempts""",policy,leaseSeconds,ns,ns,id,now) { r =>
          (r.getString("id"),r.getLong("epoch"),r.getLong("fence"),r.getString("run_id"),r.getString("profile"),r.getInt("attempts"))
        }.map { (jobId,epoch,fence,run,profile,attempts) =>
          WorkClaim(jobId,unkey(id),unkey(version),epoch,fence,run,profile,heads(c,id,parked),attempts,policy)
        }
      } }
    }
  }
  private def current(c: Connection,claim: WorkClaim): Boolean = {
    transaction(c)
    if(isManifest) { ManifestEncoding.source(claim.sourceId); checkRule(c,false); return false }
    val id=sourceKey(claim.sourceId)
    val owners=checkedOne(c,true,"""SELECT array_to_string(owner_keys,',') FROM pony_retrieval_sources WHERE namespace=? AND id=? AND epoch=? AND target_profile=? AND eligible
      AND version=? AND input_digest=? AND (expires_at IS NULL OR expires_at>?) FOR UPDATE""",ns,id,claim.epoch,claim.profile,key(claim.version),inputDigest(claim.chunks),EpochSeconds.fromInstant(Instant.now()).value)(_.getString(1))
    owners.exists(keys => lockedPreferenceEpoch(c,id,keys).contains(claim.preferenceEpoch)) &&
      one(c,"""SELECT 1 FROM pony_retrieval_jobs WHERE namespace=? AND id=? AND source_id=? AND epoch=? AND profile=? AND fence=? AND run_id=?
        AND (NOT ? OR preference_epoch=?) AND state='Running' AND lease_until>clock_timestamp() FOR UPDATE""",ns,claim.jobId,id,claim.epoch,claim.profile,claim.fence,claim.run,controlsIndexing,claim.preferenceEpoch)(_ => true).contains(true)
  }
  private[postgres] def requireCurrent(c: Connection,claim: WorkClaim): Unit = RetrievalChecks(current(c,claim),"stale-claim","retrieval claim no longer current")
  def renew(c: Connection,claim: WorkClaim,leaseSeconds: Int): Unit = {
    requireCurrent(c,claim); RetrievalChecks(leaseSeconds>0 && leaseSeconds<=RetrievalUnit.MaxLeaseSeconds,"invalid","invalid retrieval lease")
    exec(c,"UPDATE pony_retrieval_jobs SET lease_until=clock_timestamp()+make_interval(secs=>?) WHERE namespace=? AND id=?",leaseSeconds,ns,claim.jobId)
  }
  /** Accepted results are immutable and survive lease reclamation; no exactly-once provider-call claim. */
  def accepted(c: Connection,claim: WorkClaim,firstOrdinal: Int,count: Int): Option[List[List[Double]]] = {
    requireCurrent(c,claim)
    RetrievalChecks(firstOrdinal>=0 && count>0 && firstOrdinal.toLong+count<=claim.chunks.size,"invalid","invalid accepted batch range")
    val result=rows(c,"SELECT ordinal,embedding::text FROM pony_retrieval_accepted WHERE namespace=? AND job_id=? AND ordinal>=? AND ordinal<? ORDER BY ordinal",ns,claim.jobId,firstOrdinal,firstOrdinal+count)(r => r.getInt(1)->io.circe.parser.parse(r.getString(2)).toOption.get.as[List[Double]].toOption.get)
    if(result.size==count) Some(result.map(_._2)) else None
  }
  def accept(c: Connection,claim: WorkClaim,firstOrdinal: Int,vectors: List[List[Double]]): Unit = {
    requireCurrent(c,claim)
    val p=profile.filter(_.id==claim.profile).getOrElse(throw RetrievalError("unavailable","retrieval profile not executable"))
    RetrievalChecks(firstOrdinal>=0 && vectors.nonEmpty && firstOrdinal.toLong+vectors.size<=claim.chunks.size,"invalid","invalid accepted batch range")
    vectors.zipWithIndex.foreach { (vector,i) =>
      val rendered=VectorText(Vectors.sql(vector,p.space.dimensions))
      val hash=RetrievalChecks.hash(Json.arr(vector.map(Json.fromDoubleOrNull)*).noSpaces)
      exec(c,"INSERT INTO pony_retrieval_accepted VALUES(?,?,?,?,?::vector) ON CONFLICT DO NOTHING",ns,claim.jobId,firstOrdinal+i,hash,rendered)
      RetrievalChecks(one(c,"SELECT digest=? FROM pony_retrieval_accepted WHERE namespace=? AND job_id=? AND ordinal=?",hash,ns,claim.jobId,firstOrdinal+i)(_.getBoolean(1)).contains(true),"conflict","accepted embedding batch changed")
    }
  }
  // This identity probe does not take a source lock or use the lexical guard (which inspects chunks).
  private def completedClaim(c: Connection,claim: WorkClaim,id: String): Boolean =
    one(c,"""SELECT 1 FROM pony_retrieval_jobs WHERE namespace=? AND id=? AND source_id=? AND epoch=? AND profile=?
      AND fence=? AND run_id=? AND state='Complete'""",ns,claim.jobId,id,claim.epoch,claim.profile,claim.fence,claim.run)(_ => true).contains(true)
  def publish(c: Connection,claim: WorkClaim): String = {
    if(isManifest) requireCurrent(c,claim)
    transaction(c)
    val id=sourceKey(claim.sourceId)
    if(completedClaim(c,claim,id)) replay(c,claim,id)
    else {
      val beforeFence=c.setSavepoint()
      val published=DirectAnnMutation.fenced(c,ns) { links =>
        if(completedClaim(c,claim,id)) None
        else {
          c.releaseSavepoint(beforeFence)
          Some(publishFresh(c,claim,id,links))
        }
      }
      published.getOrElse {
        // The identical job completed while acquisition waited. Discard only the speculative update,
        // after closing the link-changing scope and before replay takes any authority locks.
        c.rollback(beforeFence)
        c.releaseSavepoint(beforeFence)
        replay(c,claim,id)
      }
    }
  }
  private def publishFresh(c: Connection,claim: WorkClaim,id: String,links: DirectAnnMutation.Links): String = {
    requireCurrent(c,claim)
    val p=profile.filter(_.id==claim.profile).getOrElse(throw RetrievalError("unavailable","retrieval profile not executable"))
    RetrievalChecks(one(c,"SELECT count(*) FROM pony_retrieval_accepted WHERE namespace=? AND job_id=?",ns,claim.jobId)(_.getInt(1)).contains(claim.chunks.size),"incomplete-generation","cannot publish partial retrieval generation")
    val savepoint=c.setSavepoint()
    try {
      val generation=UUID.randomUUID().toString
      if(controlsIndexing) materializeParked(c,id)
      exec(c,"""INSERT INTO pony_retrieval_generations(namespace,id,source_id,version,profile,space,policy,owner_keys)
        SELECT namespace,?,id,version,?,?,?,owner_keys FROM pony_retrieval_sources WHERE namespace=? AND id=?""",generation,p.id,p.space.id,bytes(p.policy),ns,id)
      links.replace(id,DirectAnnMutation.Fresh(claim.jobId,p,generation,claim.chunks.size))
      // Recheck deadline after potentially large insert. Roll back even if caller catches the error.
      RetrievalChecks(current(c,claim),"stale-claim","retrieval claim expired during publication")
      exec(c,"UPDATE pony_retrieval_sources SET published=? WHERE namespace=? AND id=?",generation,ns,id)
      exec(c,"UPDATE pony_retrieval_jobs SET state='Complete',lease_until=NULL WHERE namespace=? AND id=?",ns,claim.jobId)
      c.releaseSavepoint(savepoint)
      generation
    } catch {
      case scala.util.control.NonFatal(error) => c.rollback(savepoint); c.releaseSavepoint(savepoint); throw error
    }
  }
  private def replay(c: Connection,claim: WorkClaim,id: String): String = {
    val lock=if(controlsIndexing) " FOR UPDATE OF s" else ""
    checkedOne(c,true,s"""SELECT g.id,array_to_string(s.owner_keys,',') FROM pony_retrieval_sources s
      JOIN pony_retrieval_jobs j ON j.namespace=s.namespace AND j.source_id=s.id AND j.epoch=s.epoch AND j.profile=s.target_profile
      JOIN pony_retrieval_generations g ON g.namespace=s.namespace AND g.id=s.published AND g.source_id=s.id AND g.version=s.version AND g.profile=s.target_profile
      WHERE s.namespace=? AND s.id=? AND s.epoch=? AND s.version=? AND s.input_digest=? AND s.target_profile=? AND s.eligible
      AND j.id=? AND j.fence=? AND j.run_id=? AND j.state='Complete' AND (NOT ? OR j.preference_epoch=?)$lock""",ns,id,claim.epoch,key(claim.version),inputDigest(claim.chunks),claim.profile,claim.jobId,claim.fence,claim.run,controlsIndexing,claim.preferenceEpoch)(r => (r.getString(1),r.getString(2)))
      .collect { case (generation,owners) if lockedPreferenceEpoch(c,id,owners).contains(claim.preferenceEpoch) => generation }
      .getOrElse(throw RetrievalError("stale-claim","retrieval claim no longer current"))
  }
  /** Requeues a current claim with back-off from `now` and returns its earliest retry time;
    * None when the claim is no longer current (superseded, removed, opted out or its lease lost). */
  def fail(c: Connection,claim: WorkClaim,now: Instant): Option[Instant] = Option.when(current(c,claim)) {
    val retryAt=now.plusNanos(RetrievalUnit.retryDelay(claim.attempt).toNanos).truncatedTo(ChronoUnit.MICROS)
    exec(c,"UPDATE pony_retrieval_jobs SET state='Queued',lease_until=NULL,not_before=? WHERE namespace=? AND id=?",retryAt,ns,claim.jobId)
    retryAt
  }
  private def legacy(query: RetrievalQuery): Boolean =
    query.admission.isInstanceOf[Principals] && query.among.isEmpty && query.filters.forall(_.isInstanceOf[AttributeFilter.Equal])
  /** The audience matches when it holds any of the query's principals. The query's `now` is within its bounds. */
  private def authorization(query: RetrievalQuery): (String,List[Value]) = {
    EpochSeconds.check(query.now)
    val (principals,filters)=query.legacyScope
    RetrievalChecks(filters.size<=RetrievalUnit.MaxFilters,"invalid","too many retrieval filter leaves")
    val attributes=filters.map {
      case AttributeFilter.Equal(_,_) => " AND EXISTS(SELECT 1 FROM pony_retrieval_attributes f WHERE f.namespace=s.namespace AND f.source_id=s.id AND f.key=? AND f.value=?)"
    }.mkString
    val arguments=filters.toList.flatMap { case AttributeFilter.Equal(k,v) => List[Value](k.value,bytes(v.value)) }
    ("s.namespace=? AND s.eligible AND (? OR NOT s.archived) AND (s.expires_at IS NULL OR s.expires_at>?) AND EXISTS(SELECT 1 FROM pony_retrieval_audience acl WHERE acl.namespace=s.namespace AND acl.source_id=s.id AND acl.principal=ANY(string_to_array(?,',')))"+attributes,List[Value](ns,query.includeArchived,query.now.value,ScopeSql.principals(principals))++arguments)
  }
  /** Decided per query, from a count bounded at threshold + 1. In controlled stores hidden data cannot force ANN:
    * `counted` is the query's scope there. The count reads no vector (a vector is stored out of line, and a test of
    * its dimensions fetches it for every row counted). */
  private def exactScan(c: Connection,counted: String,countedArgs: List[Value]): Boolean = scan match {
    case SemanticScan.Exact => true
    case SemanticScan.Adaptive(exactScanChunks) =>
      val (scope,args)=if(controlsIndexing) (counted,countedArgs) else ("ch.namespace=?",List[Value](ns))
      checkedOne(c,false,s"SELECT count(*) FROM (SELECT 1 FROM pony_retrieval_chunks ch WHERE $scope LIMIT ?) bounded",(args:+(exactScanChunks.toLong+1))*)(_.getLong(1)).exists(_<=exactScanChunks)
  }
  private def validText(text: String): Unit = RetrievalChecks(!text.contains('\u0000'),"invalid","invalid retrieval query")
  private def wordProgram(text: String): LexicalProgram = {
    validText(text)
    new LexicalProgram(ponygirls.retrieval.lexical.LexicalRule.compileWeb(text))
  }
  private[postgres] def plan(c: Connection,query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPlan = {
    transaction(c)
    RetrievalChecks(query.text.length<=RetrievalUnit.MaxQueryLength && query.offset>=0 && query.limit>=1,"invalid","invalid retrieval query")
    val semantic=query.mode!=RetrievalMode.Lexical
    RetrievalChecks(!semantic || query.offset<rankingLimit(query.mode),"invalid","offset exceeds candidate ranking window")
    val scoped=Option.when(isManifest || !legacy(query))(ScopeSql.sources(ns,query.scope,false,isManifest))
    val withScope=scoped.fold("WITH ")(p => s"WITH scoped AS MATERIALIZED(${p.sql}),")
    val sourceTable=if(scoped.isEmpty) "pony_retrieval_sources s" else "scoped s"
    val chunkTable=if(isManifest) "pony_retrieval_mf_read_chunks" else "pony_retrieval_chunks"
    val headTable=if(isManifest) chunkTable else "pony_retrieval_head_chunks"
    val generations=if(isManifest) "pony_retrieval_mf_read_generations" else "pony_retrieval_generations"
    val headHasParked=controlsIndexing && !isManifest
    val rankTie=if(isManifest) "rank_ordinal NULLS LAST,rank_id" else "ordinal"
    val tieFields=if(isManifest) ",rank_ordinal,rank_id" else ""
    val tieProjection=if(isManifest) ",CASE WHEN ch.legacy_tie THEN ch.tie_ordinal ELSE ch.ordinal END AS rank_ordinal,"+
      s"${ManifestEncoding.chunkTieKey("ch.chunk_id")} AS rank_id" else ""
    val (scope,scopeArgs)=if(scoped.isEmpty) authorization(query) else ("true",Nil)
    def scopedChunks(table: String,predicate: String): String =
      s"scoped s CROSS JOIN LATERAL(SELECT * FROM $table lookup WHERE lookup.namespace=s.namespace AND $predicate OFFSET 0) ch"
    val headScope=if(controlsIndexing) s"$scope AND ${allowed("s.owner_keys")}" else scope
    val (sql,args,pending)=if(!semantic) {
      val word=wordProgram(query.text)
      def branch(table: String, parked: Boolean): RetrievalPlan = {
        val isHead=if(!controlsIndexing) "true" else if(parked) "s.head_parked" else "NOT s.head_parked"
        val from=if(scoped.isEmpty) s"$table ch JOIN pony_retrieval_sources s ON s.namespace=ch.namespace AND s.id=ch.source_id"
          else scopedChunks(table,"lookup.source_id=s.id")
        RetrievalPlan(s"""SELECT ch.source_id COLLATE "C" AS source_id,ch.ordinal,s.version,s.head_generation AS generation,
          NULL::text AS profile,NULL::text AS space,$parked AS parked,${word.evaluation.sql} AS score$tieProjection
          FROM $from
          WHERE $headScope AND $isHead AND ${word.narrow.sql}""",word.evaluation.args++scopeArgs++word.narrow.args)
      }
      val branches=List(branch(headTable,false))++Option.when(headHasParked)(branch("pony_retrieval_parked_chunks",true))
      (s"${withScope}scored AS MATERIALIZED(${branches.map(_.sql).mkString(" UNION ALL ")}),sessions AS(SELECT DISTINCT ON(source_id) * FROM scored WHERE score IS NOT NULL ORDER BY source_id,score DESC,$rankTie)",
        branches.flatMap(_.args),RetrievalPlan("SELECT 0::bigint AS n",Nil))
    } else {
      val p=profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      val v=VectorText(Vectors.sql(vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)),p.space.dimensions))
      validText(query.text)
      // Declared partial readiness: in-scope sources whose current head has no publication under the active profile.
      val pending=if(isManifest) RetrievalPlan("SELECT 0::bigint AS n",Nil) else RetrievalPlan(s"SELECT count(*) AS n FROM $sourceTable WHERE $headScope AND NOT EXISTS(SELECT 1 FROM $generations g WHERE g.namespace=s.namespace AND g.id=s.published AND g.version=s.version AND g.profile=? AND ${allowed("g.owner_keys")})",scopeArgs:+p.id)
      // The indexed version's owners may differ from the current head's, even when it still serves pending replacement.
      val publication=if(controlsIndexing) s" AND EXISTS(SELECT 1 FROM $generations pg WHERE pg.namespace=ch.namespace AND pg.id=ch.generation AND ${allowed("pg.owner_keys")})" else ""
      // OFFSET 0 keeps live visibility/filter checks inside the ordered index scan before LIMIT.
      val authorized=s"(SELECT true FROM pony_retrieval_sources s WHERE s.namespace=ch.namespace AND s.id=ch.source_id AND s.published=ch.generation AND $scope$publication OFFSET 0)"
      val advancedAdmission=if(scoped.isEmpty) "" else " AND ch.source_id IN (SELECT id FROM scoped)"
      val publishedChunks=scopedChunks(chunkTable,"lookup.generation=s.published AND lookup.source_id=s.id")
      val base=s"ch.namespace=? AND vector_dims(ch.embedding)=${p.space.dimensions} AND ch.profile=? AND $authorized$advancedAdmission"
      val storedBinding=if(isManifest) s" AND ch.space=? AND vector_dims(ch.embedding)=${p.space.dimensions}" else ""
      val storedArgs=Option.when(isManifest)(p.space.id).toList
      val baseArgs=List[Value](ns,p.id)++scopeArgs
      // A chunk of the profile has the profile's dimensions (`accept` takes no other vector for a job of the profile,
      // `publish` writes a job's accepted vectors under it): the count is `base` without the test that the partial
      // HNSW index needs, as the exact scan is.
      val exact=query.among.nonEmpty || (if(scoped.isEmpty) exactScan(c,s"ch.namespace=? AND ch.profile=? AND $authorized",baseArgs) else scan==SemanticScan.Exact)
      val choice=(scoped,scan) match {
        case (Some(_),SemanticScan.Adaptive(threshold)) if query.among.isEmpty =>
          // The bounded count and both guarded paths share the page's scoped rows and snapshot. A separate count
          // could use revoked membership to choose the capped ANN window for a now-small corpus.
          Some(RetrievalPlan(s"scan_choice AS MATERIALIZED(SELECT count(*)<=? AS use_exact FROM (SELECT 1 FROM $publishedChunks WHERE ch.profile=?$publication LIMIT ?) bounded),",
            List[Value](threshold.toLong,p.id,threshold.toLong+1)))
        case _ => None
      }
      if(!exact) CandidateSql.configureStatements.foreach(exec(c,_))
      // The window keeps each authorized source's best chunk. The exact scan orders every chunk by the reranking distance,
      // which no index serves, over the authorization join: the window is the nearest sources. The HNSW scan keeps the
      // distinct sources among its first candidatesPerLeg*annChunksPerCandidate chunks; sources with more near chunks than
      // that can still fill the read.
      val originalQuery="(SELECT v FROM wanted)"
      def exactLeg(when: String): RetrievalPlan = {
        val from=if(scoped.isEmpty) s"$chunkTable ch JOIN pony_retrieval_sources s ON s.namespace=ch.namespace AND s.id=ch.source_id AND s.published=ch.generation" else publishedChunks
        RetrievalPlan(s"""SELECT ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal$tieProjection,ch.embedding <=> $originalQuery AS distance FROM $from WHERE ch.namespace=? AND ch.profile=? AND $scope$publication$when$storedBinding""",List[Value](ns,p.id)++scopeArgs++storedArgs)
      }
      def approximateLeg(when: String): RetrievalPlan = {
        val fetched=candidatesPerLeg.toLong*PostgresCandidatePolicy.annChunksPerCandidate
        RetrievalPlan(s"""SELECT id,source_id,ordinal$tieFields,embedding <=> $originalQuery AS distance FROM (
          SELECT ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal$tieProjection,ch.embedding,${CandidateSql.annDistance(p.space.dimensions,"ch.embedding")} AS approximate
          FROM $chunkTable ch WHERE $base$when ORDER BY approximate FETCH FIRST $fetched ROWS WITH TIES) tied
          ORDER BY approximate,source_id,$rankTie LIMIT $fetched""",v::baseArgs)
      }
      val vectorLeg=if(choice.nonEmpty) {
        val nearest=exactLeg(" AND (SELECT use_exact FROM scan_choice)")
        val approximate=approximateLeg(" AND (SELECT NOT use_exact FROM scan_choice)")
        RetrievalPlan(s"${nearest.sql} UNION ALL (${approximate.sql})",nearest.args++approximate.args)
      } else if(exact) exactLeg("") else approximateLeg("")
      // Half precision chooses what is fetched, never which fetched chunk represents its source.
      val ann=s"wanted AS MATERIALIZED(SELECT ?::vector AS v),ann_scan AS MATERIALIZED(${vectorLeg.sql}),ann_best AS(SELECT DISTINCT ON(source_id) id,source_id,ordinal$tieFields,distance FROM ann_scan ORDER BY source_id,distance,$rankTie),ann AS(SELECT id FROM ann_best ORDER BY distance,source_id,$rankTie LIMIT $candidatesPerLeg)"
      val program=Option.when(query.mode==RetrievalMode.Hybrid)(wordProgram(query.text))
      val evaluation=program.fold(RetrievalPlan("0::bigint",Nil))(_.evaluation)
      val (legs,legArgs)=program.filter(_.positive) match {
        case Some(word) =>
          val (from,predicate)=if(scoped.isEmpty) ("pony_retrieval_chunks ch",base)
            else (publishedChunks,s"ch.namespace=? AND ch.profile=?$publication$storedBinding")
          val leg=s""",matched AS MATERIALIZED(SELECT ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal$tieProjection,${evaluation.sql} AS credit
            FROM $from WHERE $predicate AND ${word.narrow.sql}),
            lexical AS(SELECT id FROM matched WHERE credit>0 ORDER BY credit DESC,source_id,$rankTie LIMIT $candidatesPerLeg),
            candidates AS(SELECT id FROM ann UNION SELECT id FROM lexical)"""
          (leg,evaluation.args++baseArgs++storedArgs++word.narrow.args)
        case None => (",candidates AS(SELECT id FROM ann)",Nil)
      }
      val ranked=s""",ranked AS MATERIALIZED(SELECT ch.id,ch.source_id COLLATE "C" AS source_id,ch.ordinal,g.version,ch.generation,ch.profile,g.space,
        coalesce(${evaluation.sql},0) AS credit,ch.embedding <=> $originalQuery AS distance$tieProjection FROM candidates w
        JOIN $chunkTable ch ON ch.namespace=? AND ch.id=w.id JOIN $generations g ON g.namespace=ch.namespace AND g.id=ch.generation)"""
      val k=CandidatePolicy.reciprocalRankConstant
      val scoring=if(query.mode==RetrievalMode.Semantic) ",scored AS(SELECT *,1::float8-distance AS score FROM ranked)" else
        s""",numbered AS(SELECT *,row_number() OVER(ORDER BY credit DESC,source_id,$rankTie) AS lr,row_number() OVER(ORDER BY distance,source_id,$rankTie) AS vr FROM ranked),
          scored AS(SELECT *,CASE WHEN credit>0 THEN 1::float8/($k+lr) ELSE 0::float8 END + 1::float8/($k+vr) AS score FROM numbered)"""
      (s"$withScope${choice.fold("")(_.sql)}$ann$legs$ranked$scoring,sessions AS(SELECT DISTINCT ON(source_id) * FROM scored ORDER BY source_id,score DESC,$rankTie)",
        choice.toList.flatMap(_.args)++List[Value](v)++vectorLeg.args++legArgs++evaluation.args++List[Value](ns),pending)
    }
    // One statement: the pending count shares the snapshot of the ranked page.
    val payload="chunk_id,body,provenance,segments"
    val fetch=if(semantic) s"SELECT $payload FROM $chunkTable WHERE namespace=? AND id=page.id" else {
      val where="namespace=? AND source_id=page.source_id AND ordinal=page.ordinal"
      s"SELECT $payload FROM $headTable WHERE $where AND NOT page.parked"+
        (if(headHasParked) s" UNION ALL SELECT $payload FROM pony_retrieval_parked_chunks WHERE $where AND page.parked" else "")
    }
    val fetchArgs=if(!semantic && headHasParked) List(ns,ns) else List(ns)
    val g=guard(false)
    val page=sql+s""",result_entities AS MATERIALIZED(SELECT * FROM sessions),pending AS(${pending.sql}),gate AS MATERIALIZED(${g.sql})
      SELECT gate.rule_ok,answer.* FROM gate LEFT JOIN LATERAL(
        SELECT counted.total,pending.n AS pending,page.*,ch.* FROM pending CROSS JOIN (SELECT count(*) AS total FROM result_entities) counted
        LEFT JOIN LATERAL(SELECT * FROM result_entities ORDER BY score DESC,source_id LIMIT ? OFFSET ?) page ON true
        LEFT JOIN LATERAL($fetch) ch ON true $gatedLimit) answer ON true ORDER BY answer.score DESC,answer.source_id"""
    RetrievalPlan(page,scoped.toList.flatMap(_.args)++args++pending.args++g.args++List[Value](query.limit,query.offset)++fetchArgs)
  }
  /** A query's id prefixes (`RetrievalQuery.under`) are ignored: its statement is that of the query without them. */
  def search(c: Connection,query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage = {
    val compiled=plan(c,query,vector)
    val semantic=query.mode!=RetrievalMode.Lexical
    val result=rows(c,compiled.sql,compiled.args*) { r =>
      requireRule(r.getBoolean("rule_ok"))
      val hit=Option(r.getString("source_id")).map { id => RetrievalHit(unkey(id),unkey(r.getString("version")),r.getString("generation"),Option(r.getString("profile")),Option(r.getString("space")),readChunk(r),r.getDouble("score")) }
      (r.getLong("total"),r.getLong("pending"),hit)
    }
    RetrievalPage(result.flatMap(_._3),result.head._1,if(semantic) CountScope.CandidateWindow else CountScope.ExactMatches,if(semantic) Some(rankingLimit(query.mode)) else None,result.head._2)
  }
  /** Current visibility. Controlled stores should use the hit overload for delivery of pinned content. */
  def visible(c: Connection,query: RetrievalQuery,id: String): Boolean = visibleSource(c,query,id,None)
  /** Delivery-time reauthorization on a fresh snapshot, including the pinned indexed version's own policy. */
  def visible(c: Connection,query: RetrievalQuery,hit: RetrievalHit): Boolean = visibleSource(c,query,hit.id,Some(hit))
  private def visibleSource(c: Connection,query: RetrievalQuery,id: String,hit: Option[RetrievalHit]): Boolean = {
    transaction(c)
    if(isManifest) return new ManifestRead(c,this,ns,allowed).visible(query,id,hit)
    val (from,scope,args)=if(legacy(query)) {
      val (test,bind)=authorization(query); ("pony_retrieval_sources s",test,bind)
    } else {
      val selection=ScopeSql.sources(ns,query.scope,true); (s"(${selection.sql}) s","true",selection.args)
    }
    def scoped(extra: String,extraArgs: List[Value]): Boolean =
      checkedOne(c,false,s"SELECT 1 FROM $from WHERE $scope AND s.id=?$extra",(args++List[Value](sourceKey(id))++extraArgs)*)(_ => true).contains(true)
    if(!controlsIndexing) scoped("",Nil)
    else if(query.mode==RetrievalMode.Lexical) {
      val head=s" AND ${allowed("s.owner_keys")}"
      hit match {
        case None => scoped(head,Nil)
        case Some(h) => scoped(head+" AND s.version=? AND s.head_generation=?",List[Value](key(h.version),h.generation))
      }
    }
    else if(profile.isEmpty) { checkRule(c,false); false }
    else profile.exists { p =>
      val pin=if(hit.nonEmpty) " AND g.id=? AND g.version=?" else ""
      val pinArgs=hit.toList.flatMap(h => List[Value](h.generation,key(h.version)))
      scoped(s" AND EXISTS(SELECT 1 FROM pony_retrieval_generations g WHERE g.namespace=s.namespace AND g.id=s.published AND g.profile=? AND ${allowed("g.owner_keys")}$pin)",List[Value](p.id)++pinArgs)
    }
  }
  private[postgres] def guardedPage(page: RetrievalPlan): RetrievalPlan = {
    val g=guard(false)
    RetrievalPlan(s"""WITH gate AS MATERIALIZED(${g.sql}) SELECT gate.rule_ok,page.* FROM gate
      LEFT JOIN LATERAL(SELECT * FROM (${page.sql}) selected $gatedLimit) page ON true""",g.args++page.args)
  }
  def rank(c: Connection,request: RankRequest,vector: Option[List[Double]]): Ranked = {
    val time=request.deadline.start()
    time.run {
      transaction(c)
      val lexical=request.mode==RetrievalMode.Lexical
      val limit=RankRequest.rankingLimit(request.mode,candidatesPerLeg)
      request.checkWithRestriction(limit)
      val sql=new RankingSql(ns,candidatesPerLeg,controlsIndexing,allowed,isManifest)
      def exact(): Ranked = readRank(c,sql.rank(request,profile,vector),lexical,limit,time)
      if(!isManifest || lexical || request.scan!=RankRequest.SemanticScan.Completed || request.scope.among.nonEmpty ||
        manifestRankScan==ManifestRankScan.Exact) exact()
      else {
        val p=profile.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
        val values=vector.getOrElse(throw RetrievalError.unavailable(UnavailableReason.EmbeddingFailed))
        val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(values,p.space.dimensions))
        val ann=guardedPage(sql.approximate(request,p,wanted))
        RankingRead.checkInputs(ann)
        def stream(plan: RetrievalPlan,observer: Option[RankingRead.Observe])(read: ResultSet => Unit): Unit =
          RankingRead.stream(c,plan,"",time,observer) { r =>
            requireRule(r.getBoolean("rule_ok")); read(r)
          }
        def count(cap: Long): Long = {
          var n=0L
          stream(guardedPage(sql.countSlots(request,p,cap)),None)(r => n=r.getLong("slots"))
          n
        }
        def approximate(observer: Option[RankingRead.Observe]): Vector[RankCompletion.Pick] = {
          val picks=Vector.newBuilder[RankCompletion.Pick]
          stream(ann,observer) { r =>
            Option(r.getString("publication")).foreach(pin => picks+=RankCompletion.Pick(pin,r.getInt("ordinal")))
          }
          picks.result()
        }
        RankCompletion.rank(c,candidatesPerLeg,time,manifestCompletion)(count,exact,() => ManifestAnnIndex.requireReady(c,p.space.dimensions),approximate,
          picks => readRank(c,sql.completed(request,p,wanted,picks),false,limit,time))
      }
    }
  }
  private def readRank(c: Connection,plan: RetrievalPlan,lexical: Boolean,limit: Long,time: ReadDeadline.Running): Ranked = {
    val refs=List.newBuilder[RankedRef]
    var totals=Option.empty[(Long,Long)]
    RankingRead.stream(c,guardedPage(plan),"page.page_order,page.place",time) { r =>
      requireRule(r.getBoolean("rule_ok"))
      if(!r.getBoolean("complete")) throw RetrievalError.unavailable(UnavailableReason.Incomplete)
      if(totals.isEmpty) totals=Some(r.getLong("total") -> r.getLong("leg_rows"))
      Option(r.getString("source_id")).foreach { id =>
        val d=r.getDouble("distance")
        val distance=Option.unless(r.wasNull())(d)
        refs+=RankedRef(unkey(id),unkey(r.getString("version")),Option(r.getString("publication")),r.getInt("ordinal"),
          unkey(r.getString("chunk_id")),r.getBoolean("matched"),r.getLong("credit"),distance,r.getDouble("score"),r.getInt("place"))
      }
    }
    val (total,rows)=totals.getOrElse(throw new IllegalStateException("ranking selection did not return its totals"))
    Ranked(refs.result(),total,if(lexical) CountScope.ExactMatches else CountScope.CandidateWindow,
      Option.unless(lexical)(limit),Option.unless(lexical)(rows))
  }
  def members[A](c: Connection,request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A = {
    val time=request.deadline.start()
    time.run {
      transaction(c)
      request.check()
      val plan=guardedPage(new RankingSql(ns,candidatesPerLeg,controlsIndexing,allowed,isManifest).members(request))
      var result=initial
      var group=Option.empty[(String,String,Option[String])]
      val matches=Vector.newBuilder[MemberMatch]
      def deliver(): Unit = group.foreach { (id,version,pin) =>
        result=time.run(append(result,MemberRef(unkey(id),version,pin,matches.result())))
        matches.clear()
      }
      RankingRead.stream(c,plan,"page.source_key,page.clause",time) { r =>
        requireRule(r.getBoolean("rule_ok"))
        Option(r.getString("source_id")).foreach { id =>
          if(!group.exists(_._1==id)) {
            deliver()
            group=Some((id,unkey(r.getString("version")),Option(r.getString("publication"))))
          }
          matches+=MemberMatch(r.getInt("clause"),r.getInt("ordinal"),unkey(r.getString("chunk_id")))
        }
      }
      deliver()
      result
    }
  }
  private[postgres] def valuesPlan(query: ValuesQuery): RetrievalPlan = guardedPage(ValuePages.values(ns,query,allowed("g.owner_keys"),isManifest))
  def values(c: Connection,query: ValuesQuery): List[ValueCount] = {
    transaction(c)
    val delivery=new ValuePages.Delivery(query.budget)
    delivery(c,valuesPlan(query),false) { r =>
      requireRule(r.getBoolean("rule_ok"))
      Option(r.getBytes("value")).map(raw => ValueCount(AttributeValue(new String(raw,UTF_8)),r.getLong("n")))
    }
  }
  def facets(c: Connection,query: FacetsQuery): List[FacetValueCount] = {
    transaction(c)
    val delivery=new ValuePages.Delivery(query.budget)
    delivery(c,guardedPage(ValuePages.facets(ns,query,allowed("g.owner_keys"),isManifest)),true) { r =>
      requireRule(r.getBoolean("rule_ok"))
      Option(r.getBytes("value")).map(raw => FacetValueCount(r.getInt("kind"),r.getInt("ordinal"),AttributeValue(new String(raw,UTF_8)),r.getLong("n")))
    }
  }
  /** The state of the index at `now`, for the models' readings: [[MemoryRetrieval.indexState]] states the four
    * numbers, and this is the same call on PostgreSQL, in the caller's transaction. It is no call of the port. One
    * statement, which reads one state of the tables and writes nothing: the sources that are eligible and not
    * expired at `now`, whatever profile they were last projected for, each with the publication of its head's
    * version under the profile (the join a semantic query's `pending` reads) and with the job of its head under the
    * profile.
    *
    * In an account-controlled index the accounts' preferences are asked once for each distinct set of owners among
    * those sources and their publications, not once for each source (`IndexingPreferenceSql.allowsAllSql`, as every
    * query and claim asks it): a source counts when its owners' set is allowed, and is embedded when its
    * publication's is. So the statement costs a read of the namespace's sources with their publications and jobs,
    * and beside it a look into the preferences for each distinct set of owners: as many as the sets that occur,
    * which can be more than the accounts (three accounts own sources together in up to seven sets) and are at most
    * the sources and their publications. `config` for an index without a profile, and in autocommit. */
  def indexState(c: Connection,now: Instant): IndexState = {
    direct()
    transaction(c)
    val p=profile.getOrElse(throw RetrievalError("config",IndexState.NoProfile))
    // Each source the index is to hold but for its owners: whether a publication of its head's version under the
    // profile exists, and whether the job of its head was returned by a failed attempt.
    val held="""SELECT s.owner_keys,g.id IS NOT NULL AS published,g.owner_keys AS publication_keys,coalesce(j.state='Queued' AND j.attempts>0,false) AS returned
        FROM pony_retrieval_sources s
        LEFT JOIN pony_retrieval_generations g ON g.namespace=s.namespace AND g.id=s.published AND g.version=s.version AND g.profile=?
        LEFT JOIN pony_retrieval_jobs j ON j.namespace=s.namespace AND j.source_id=s.id AND j.epoch=s.epoch AND j.profile=?
        WHERE s.namespace=? AND s.eligible AND (s.expires_at IS NULL OR s.expires_at>?)"""
    val counted="SELECT count(*),count(*) FILTER (WHERE x.embedded),count(*) FILTER (WHERE NOT x.embedded AND x.returned)"
    val statement=if(!controlsIndexing) s"$counted FROM (SELECT h.published AS embedded,h.returned FROM ($held) h) x"
      else s"""WITH held AS MATERIALIZED ($held),
        allowing AS MATERIALIZED (SELECT k.keys FROM (SELECT owner_keys AS keys FROM held UNION SELECT publication_keys FROM held WHERE published) k WHERE ${allowed("k.keys")})
        $counted FROM (SELECT (h.published AND p.keys IS NOT NULL) AS embedded,h.returned
          FROM held h JOIN allowing a ON a.keys=h.owner_keys LEFT JOIN allowing p ON p.keys=h.publication_keys) x"""
    val (sources,embedded,failed)=checkedOne(c,false,statement,p.id,p.id,ns,EpochSeconds.fromInstant(now).value)(r => (r.getLong(1),r.getLong(2),r.getLong(3))).get
    IndexState(sources,embedded,sources-embedded-failed,failed)
  }
  /** The index's probe for a writer loop of the models' readings: each `state` is [[indexState]] at the instant `clock`
    * gives, in one transaction of `transactions` that only reads. Before the statement the transaction's statement
    * timeout is tightened to `deadline` and never loosened ([[ServerTimeout.tightenTransaction]]): PostgreSQL cancels
    * a statement that has run for `deadline`, and the probe fails as `transactions` fails for a cancelled statement.
    * The bound counts from the statement's start, after `transactions` gave a connection, and a wait for a lock is
    * within it: a probe that its caller gave up can hold its connection for up to `deadline` after that. A mounting service gives the
    * loop's own wait (`ModelReadingsWriter.ProbeDeadline`). It answers numbers or fails, never None. `config` for an
    * index without a profile (a service without an embedding block gives `IndexProbe.none`) and for a deadline
    * below a millisecond. */
  def probe(transactions: RetrievalTransactions,clock: IO[Instant],deadline: FiniteDuration): IndexProbe = {
    RetrievalChecks(profile.nonEmpty,"config",IndexState.NoProfile)
    RetrievalChecks(deadline.toMillis>=PostgresRetrieval.MinProbeDeadlineMillis,"config","the probe of an index needs a deadline of at least a millisecond")
    val index=this
    new IndexProbe {
      def state: IO[Option[IndexState]] = clock.flatMap(now => transactions.transaction { c =>
        exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Statement),deadline.toMillis)
        Some(index.indexState(c,now))
      })
    }
  }
  /** The index inside the caller's transaction as the backend-neutral unit of work: each call is the method of the same
    * name on `c`. The caller owns the transaction: nothing here begins or ends it. */
  def on(c: Connection): RetrievalUnit = new UnitView(this,c)
  /** As `on`, for a transaction of the caller that only reads: the view has no call that writes. */
  def reads(c: Connection): RetrievalReads = new ReadView(this,c)
  /** The index as a store: each unit of work is one transaction of `transactions`, one that only reads as well. The
    * store's own `claim` is the unit that claims: one transaction with the statements of [[claim]] on its connection,
    * and no look before it. A failure of `transactions` that carries no class of
    * [[ponygirls.storage.StorageFailureClass]] (the JDBC runtime's failures) leaves the outcome of a unit that writes
    * unknown, as [[RetrievalStore]] states. */
  def units(transactions: RetrievalTransactions): RetrievalStore = {
    val index=this
    new RetrievalStore {
      def namespace: String = index.namespace
      def controlsIndexing: Boolean = index.controlsIndexing
      def unit[A](work: RetrievalUnit => A): IO[A] = transactions.transaction { c =>
        if(index.isManifest) PostgresRetrieval.joint(c,List(index))(j => work(j.view(index))) else work(index.on(c))
      }
      def read[A](work: RetrievalReads => A): IO[A] = transactions.transaction(c => work(index.reads(c)))
      def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = unit(_.claim(leaseSeconds,now))
      def failureCode(error: Throwable): Option[String] = error match {
        case e: JdbcFailure => Some(e.code)
        case e: RuntimeFailure => Some(e.code)
        case e: StorageFailure => Some(e.failureClass.code)
        case _ => None
      }
    }
  }
}
object PostgresRetrieval {
  /** The adapter's ordered migration versions, for services that check a store's ledger. */
  def migrationVersions: List[Int] = Schema.migrations.map(_._1)

  private val MinProbeDeadlineMillis = 1L
  private val MaxJointNamespaces = 8
  private val MaxSwitchesPerNamespace = 8

  def manifest(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,
    indexing: Option[(IndexingService,IndexingPolicy)]): PostgresRetrieval =
    manifest(namespace,profile,candidatesPerLeg,indexing,ManifestRankScan.Exact)

  def manifest(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,
    indexing: Option[(IndexingService,IndexingPolicy)],rankScan: ManifestRankScan): PostgresRetrieval =
    new PostgresRetrieval(namespace,profile,candidatesPerLeg,SemanticScan.Exact,indexing,RetrievalLayout.Manifest,rankScan,None)

  /** Opt into counted selective exact and exact rescue for Completed Manifest rank, not ordinary search. */
  def manifest(namespace: String,profile: Option[RetrievalProfile],candidatesPerLeg: Int,
    indexing: Option[(IndexingService,IndexingPolicy)],completion: ManifestCompletionBudget): PostgresRetrieval =
    new PostgresRetrieval(namespace,profile,candidatesPerLeg,SemanticScan.Exact,indexing,RetrievalLayout.Manifest,
      ManifestRankScan.Approximate,Some(completion))

  /** The scope's exit must be the caller transaction's exit: do not catch a refusal there or continue after it. */
  def joint[A](c: Connection,indexes: Seq[PostgresRetrieval])(run: Joint => A): A = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    RetrievalChecks(indexes.nonEmpty && indexes.forall(_.isManifest) && indexes.map(_.namespace).distinct.size==indexes.size,
      "config","joint scope requires distinct Manifest namespaces")
    ManifestEncoding.capacity(indexes.size<=MaxJointNamespaces)
    val scope=new Joint(c,indexes.toSet)
    try {
      val answer=run(scope)
      scope.check()
      answer
    } finally scope.close()
  }

  final class Joint private[PostgresRetrieval](c: Connection,indexes: Set[PostgresRetrieval]) {
    private var open=true
    private var failure=Option.empty[Throwable]
    private val switches=scala.collection.mutable.Map.empty[PostgresRetrieval,Int]
    private[postgres] def check(): Unit = {
      RetrievalChecks(open,"config","joint scope is closed")
      failure.foreach(throw _)
    }
    private[postgres] def close(): Unit = { open=false }
    private[postgres] def call[A](run: => A): A = {
      check()
      try run catch { case scala.util.control.NonFatal(error) => failure=Some(error); throw error }
    }
    def view(index: PostgresRetrieval): RetrievalUnit = call {
      RetrievalChecks(indexes(index),"config","index is not a participant of this joint scope")
      new UnitView(index,c,Some(this))
    }
    private[postgres] def charge(index: PostgresRetrieval): Unit = {
      val used=switches.getOrElse(index,0)
      ManifestEncoding.capacity(used<MaxSwitchesPerNamespace)
      switches.update(index,used+1)
    }
  }
  /** The adapter's schema on `c`, without an index and without a profile: the statements [[PostgresRetrieval.initialize]]
    * brings the tables up to date with, and no other mechanism. Under the adapter's advisory lock, which lasts until the
    * transaction ends, it applies each migration that the ledger `pony_retrieval_migrations` does not hold, in their
    * order; a migration the ledger holds with another checksum is `config`. Afterwards every table of the adapter
    * exists, so [[PostgresManifestLedger]] can be read and written before an index is constructed; an `initialize` in
    * the same transaction or a later one finds the migrations applied and adds what belongs to its index (the
    * preferences' table of an account-controlled index and the profile's row).
    *
    * `c` is the caller's transaction (`config` in autocommit). `initialize` of an account-controlled index takes the
    * preferences' lock before the adapter's: a caller that will initialize such an index in this transaction calls
    * `IndexingPreferenceSql.initialize` before this, so that every transaction takes the two locks in one order. */
  def migrate(c: Connection): Unit = {
    RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    Schema.migrate(c)
  }
}

/** The reads of the index on `c`: each call is the method of the same name on `c`. Under read committed each statement
  * reads the state at its own start; the calls of a claim lock the rows they read until the transaction ends, so they
  * wait for a transaction that writes those rows, and it for them. */
private class ReadView(index: PostgresRetrieval,c: Connection,joint: Option[PostgresRetrieval.Joint]) extends RetrievalReads {
  def this(index: PostgresRetrieval,c: Connection) = this(index,c,None)
  override def layout: RetrievalLayout = index.layout
  protected def call[A](run: => A): A = joint match {
    case Some(scope) => scope.call(run)
    case None => run
  }
  override def admissionAccounts(after: Option[String],limit: Int): AdmissionPage[String] = call(index.admissionAccounts(c,after,limit))
  override def admissionMemberships(after: Option[AdmissionEdge],limit: Int): AdmissionPage[AdmissionEdge] = call(index.admissionMemberships(c,after,limit))
  protected def staged: ManifestWrite = index.manifest(c,joint)
  private def manifestRead: ManifestRead = index.manifestRead(c)
  override def manifestRecords(after: Option[String],limit: Int): List[ManifestRecord] = call(manifestRead.records(after,limit))
  override def manifestPieces(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = call(manifestRead.pieces(id,pin,first,count))
  override def publishedVectors(id: String,pin: ManifestPin,first: Int,count: Int,deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
    call(manifestRead.published(id,pin,first,count,deadline,proof))
  override def incarnation(id: String): Incarnation = call(staged.incarnation(id))
  override def manifestHead(id: String): Option[ManifestHead] = call(staged.manifestHead(id))
  override def stageStatus(token: StageToken): StageStatus = call(staged.status(token))
  override def collectionCheckpoint: Long = call(staged.collectionCheckpoint)
  override def collectionBacklog: CollectionBacklog = call(manifestRead.collectionBacklog)
  def rank(request: RankRequest,vector: Option[List[Double]]): Ranked = call(index.rank(c,request,vector))
  def members[A](request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A = call(index.members(c,request,initial)(append))
  def accepted(claim: WorkClaim,firstOrdinal: Int,count: Int): Option[List[List[Double]]] = call(index.accepted(c,claim,firstOrdinal,count))
  def requireCurrent(claim: WorkClaim): Unit = call(index.requireCurrent(c,claim))
  def search(query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage = call(index.search(c,query,vector))
  def visible(query: RetrievalQuery,id: String): Boolean = call(index.visible(c,query,id))
  def visible(query: RetrievalQuery,hit: RetrievalHit): Boolean = call(index.visible(c,query,hit))
  def values(query: ValuesQuery): List[ValueCount] = call(index.values(c,query))
  def facets(query: FacetsQuery): List[FacetValueCount] = call(index.facets(c,query))
  def outstanding(sources: Seq[SourceProjection]): Outstanding = call(index.outstanding(c,sources))
}
/** The whole index on `c`: the reads and the calls that write. */
private[postgres] final class UnitView(index: PostgresRetrieval,c: Connection,joint: Option[PostgresRetrieval.Joint]) extends ReadView(index,c,joint) with RetrievalUnit {
  def this(index: PostgresRetrieval,c: Connection) = this(index,c,None)
  def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation = call(staged.create(id,expected)(authorized))
  def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = call(staged.begin(spec)(authority))
  def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = call(staged.append(token,part)(authority))
  def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress = call(staged.seal(token,expected,checked)(authority))
  def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = call(staged.install(token)(authority))
  override def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority],proof: HeldProof): RestoreToken =
    call(staged.beginRestore(spec)(authority,proof))
  override def restorePart(token: RestoreToken,part: RestorePart)(authority: => Option[ManifestAuthority],proof: HeldProof): StageProgress =
    call(staged.appendRestore(token,part)(authority,proof))
  override def sealRestore(token: RestoreToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority],proof: HeldProof): SealProgress =
    call(staged.sealRestore(token,expected,checked)(authority,proof))
  override def restore(token: RestoreToken)(authority: => Option[ManifestAuthority],proof: HeldProof): ManifestPin =
    call(staged.restore(token)(authority,proof))
  def describeManifest(id: String,expected: ManifestHead,description: ManifestDescription): Unit = call(staged.describe(id,Right(expected),description))
  def beginDescription(spec: DescriptionSpec): DescriptionToken = call(staged.beginDescription(spec))
  def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int = call(staged.appendDescription(token,first,pairs))
  def applyDescription(token: DescriptionToken): ManifestHead = call(staged.applyDescription(token))
  def abandonDescription(token: DescriptionToken): Unit = call(staged.abandonDescription(token))
  def abandonStage(token: StageToken): Unit = call(staged.abandon(token))
  def collectManifest(cursor: Long): ManifestCollection = call(staged.collect(cursor))
  def purgeManifest(id: String,expected: Incarnation): Unit = call(staged.purge(id,expected))
  def describe(id: String, expectedVersion: String, attributes: Vector[ProjectionAttribute], audience: Set[String], eligible: Boolean, archived: Boolean, expiresAt: Option[EpochSeconds]): Unit =
    call(index.describe(c,id,expectedVersion,attributes,audience,eligible,archived,expiresAt))
  def setAdmissionEnabled(account: String, enabled: Boolean): Unit = call(index.setAdmissionEnabled(c,account,enabled))
  def setAdmissionMembership(account: String, group: String, member: Boolean): Unit = call(index.setAdmissionMembership(c,account,group,member))
  def put(source: SourceProjection): Unit = call(index.put(c,source))
  def putAll(sources: Seq[SourceProjection]): Unit = call(index.putAll(c,sources))
  def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = call(index.backfillPublishedOwners(c,id)(ownersForVersion))
  def remove(id: String): Unit = call(index.remove(c,id))
  def purge(id: String): Unit = call(index.purge(c,id))
  def purgeAll(ids: Seq[String]): Unit = call(index.purgeAll(c,ids))
  def claim(leaseSeconds: Int,now: Instant): Option[WorkClaim] = call(index.claim(c,leaseSeconds,now))
  def renew(claim: WorkClaim,leaseSeconds: Int): Unit = call(index.renew(c,claim,leaseSeconds))
  def accept(claim: WorkClaim,firstOrdinal: Int,vectors: List[List[Double]]): Unit = call(index.accept(c,claim,firstOrdinal,vectors))
  def publish(claim: WorkClaim): String = call(index.publish(c,claim))
  def fail(claim: WorkClaim,now: Instant): Option[Instant] = call(index.fail(c,claim,now))
}

private[postgres] object Schema {
  val v1 = """
CREATE TABLE pony_retrieval_profiles(namespace text NOT NULL,id text NOT NULL,space text NOT NULL,descriptor text NOT NULL,policy bytea NOT NULL,PRIMARY KEY(namespace,id));
CREATE TABLE pony_retrieval_sources(namespace text NOT NULL,id text NOT NULL,version text NOT NULL,input_digest text NOT NULL,target_profile text NOT NULL,epoch bigint NOT NULL DEFAULT 0,head_generation text NOT NULL,published text,eligible boolean NOT NULL DEFAULT true,archived boolean NOT NULL DEFAULT false,expires_at numeric,PRIMARY KEY(namespace,id));
CREATE TABLE pony_retrieval_audience(namespace text NOT NULL,source_id text NOT NULL,principal text NOT NULL,PRIMARY KEY(namespace,source_id,principal),FOREIGN KEY(namespace,source_id) REFERENCES pony_retrieval_sources(namespace,id));
CREATE INDEX pony_retrieval_audience_principal ON pony_retrieval_audience(namespace,principal,source_id);
CREATE TABLE pony_retrieval_attributes(namespace text NOT NULL,source_id text NOT NULL,key text NOT NULL,value bytea NOT NULL,PRIMARY KEY(namespace,source_id,key),FOREIGN KEY(namespace,source_id) REFERENCES pony_retrieval_sources(namespace,id));
CREATE TABLE pony_retrieval_head_chunks(namespace text NOT NULL,source_id text NOT NULL,ordinal integer NOT NULL,chunk_id text NOT NULL,body bytea NOT NULL,provenance bytea NOT NULL,document tsvector NOT NULL,PRIMARY KEY(namespace,source_id,ordinal),UNIQUE(namespace,source_id,chunk_id),FOREIGN KEY(namespace,source_id) REFERENCES pony_retrieval_sources(namespace,id));
CREATE INDEX pony_retrieval_head_fts ON pony_retrieval_head_chunks USING gin(document);
CREATE TABLE pony_retrieval_jobs(namespace text NOT NULL,id text NOT NULL,source_id text NOT NULL,epoch bigint NOT NULL,profile text NOT NULL,run_id text NOT NULL,state text NOT NULL DEFAULT 'Queued',fence bigint NOT NULL DEFAULT 0,attempts integer NOT NULL DEFAULT 0,lease_until timestamptz,PRIMARY KEY(namespace,id),UNIQUE(namespace,source_id,epoch),FOREIGN KEY(namespace,source_id) REFERENCES pony_retrieval_sources(namespace,id));
CREATE TABLE pony_retrieval_accepted(namespace text NOT NULL,job_id text NOT NULL,ordinal integer NOT NULL,digest text NOT NULL,embedding vector NOT NULL,PRIMARY KEY(namespace,job_id,ordinal),FOREIGN KEY(namespace,job_id) REFERENCES pony_retrieval_jobs(namespace,id));
CREATE TABLE pony_retrieval_generations(namespace text NOT NULL,id text NOT NULL,source_id text NOT NULL,version text NOT NULL,profile text NOT NULL,space text NOT NULL,policy bytea NOT NULL,PRIMARY KEY(namespace,id),FOREIGN KEY(namespace,source_id) REFERENCES pony_retrieval_sources(namespace,id));
CREATE TABLE pony_retrieval_chunks(namespace text NOT NULL,generation text NOT NULL,source_id text NOT NULL,id text NOT NULL,chunk_id text NOT NULL,ordinal integer NOT NULL,body bytea NOT NULL,provenance bytea NOT NULL,document tsvector NOT NULL,embedding vector NOT NULL,profile text NOT NULL,PRIMARY KEY(namespace,id),FOREIGN KEY(namespace,generation) REFERENCES pony_retrieval_generations(namespace,id));
CREATE INDEX pony_retrieval_fts ON pony_retrieval_chunks USING gin(document);
"""
  /** Back-off instead of a terminal state: earliest retry per job; formerly Failed jobs are queued again. */
  val v2 = """
ALTER TABLE pony_retrieval_jobs ADD COLUMN not_before timestamptz;
UPDATE pony_retrieval_jobs SET state='Queued',fence=fence+1,lease_until=NULL WHERE state='Failed';
"""
  /** Leave legacy index rows intact. Unattributed heads and publications fail closed in opted-in stores. */
  val v3 = """
ALTER TABLE pony_retrieval_sources ADD COLUMN owner_keys text[] NOT NULL DEFAULT '{}', ADD COLUMN head_parked boolean NOT NULL DEFAULT false;
ALTER TABLE pony_retrieval_generations ADD COLUMN owner_keys text[] NOT NULL DEFAULT '{}';
ALTER TABLE pony_retrieval_jobs ADD COLUMN preference_epoch bigint;
CREATE TABLE pony_retrieval_parked_chunks(namespace text NOT NULL,source_id text NOT NULL,ordinal integer NOT NULL,chunk_id text NOT NULL,body bytea NOT NULL,provenance bytea NOT NULL,token_text text NOT NULL,PRIMARY KEY(namespace,source_id,ordinal),FOREIGN KEY(namespace,source_id) REFERENCES pony_retrieval_sources(namespace,id));
"""
  /** The manifests the index of a namespace was built with, a row for each adoption ([[PostgresManifestLedger]]). */
  val v4 = """
CREATE TABLE pony_retrieval_manifests(namespace text NOT NULL,ordinal bigint NOT NULL,id text NOT NULL,document text NOT NULL,source text NOT NULL,adopted_at timestamptz NOT NULL,PRIMARY KEY(namespace,ordinal));
"""
  /** The stored readings of the models of a namespace: minutes, settled hours, and the last reading of the index
    * under each adoption ([[PostgresModelReadings]]). */
  val v5 = """
CREATE TABLE pony_retrieval_model_minutes(namespace text NOT NULL,minute bigint NOT NULL,writer text NOT NULL,series text NOT NULL,value bigint NOT NULL,total bigint NOT NULL,buckets bigint[] NOT NULL,PRIMARY KEY(namespace,minute,writer,series));
CREATE TABLE pony_retrieval_model_hours(namespace text NOT NULL,hour bigint NOT NULL,series text NOT NULL,value bigint NOT NULL,greatest bigint NOT NULL,minutes integer NOT NULL,total bigint NOT NULL,buckets bigint[] NOT NULL,PRIMARY KEY(namespace,hour,series));
CREATE TABLE pony_retrieval_model_adoptions(namespace text NOT NULL,id text NOT NULL,adopted_at timestamptz NOT NULL,minute bigint NOT NULL,sources bigint NOT NULL,embedded bigint NOT NULL,pending bigint NOT NULL,failed bigint NOT NULL,PRIMARY KEY(namespace,id,adopted_at));
"""
  val v6: String = Using.resource(scala.io.Source.fromResource("ponygirls/retrieval/postgres/lexical-v6.sql"))(_.mkString)
  val v7: String = Using.resource(scala.io.Source.fromResource("ponygirls/retrieval/postgres/scope-v7.sql"))(_.mkString)
  val v8 = ManifestSchema.ddl
  val v9 = ManifestSchema.carriedDdl
  val v10 = ManifestSchema.heldDdl
  val v11 = ManifestSchema.backlogDdl
  val migrations: List[(Int,String)] = List(1 -> v1,2 -> v2,3 -> v3,4 -> v4,5 -> v5,6 -> v6,7 -> v7,8 -> v8,9 -> v9,10 -> v10,11 -> v11,12 -> ManifestSchema.annDdl,DirectAnnMigration.step)
  /** Brings the adapter's tables up to date on `c`, a transaction of the caller: one advisory lock until the
    * transaction ends, one ledger of checksummed migrations. */
  def migrate(c: Connection): Unit = {
    migrate(c,migrations)
  }
  private[postgres] def migrate(c: Connection,migrations: List[(Int,String)]): Unit = {
    import Jdbc.*
    exec(c,"SELECT pg_advisory_xact_lock(71393722)")
    exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
    exec(c,"CREATE TABLE IF NOT EXISTS pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
    migrations.foreach { (version,ddl) =>
      val digest=RetrievalChecks.hash(ddl)
      one(c,"SELECT digest FROM pony_retrieval_migrations WHERE version=?",version)(_.getString(1)) match {
        case Some(value) => RetrievalChecks(value==digest,"config","retrieval migration checksum mismatch")
        case None =>
          try Using.resource(c.createStatement())(_.execute(ddl))
          catch { case e: java.sql.SQLException if version==DirectAnnMigration.step._1 && e.getSQLState=="PGD01" =>
            throw RetrievalError("config","incompatible Direct schema or registry policy")
          }
          exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",version,digest)
      }
    }
  }
}

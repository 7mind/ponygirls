package ponygirls.retrieval.postgres

import java.sql.Connection
import java.time.{Instant,OffsetDateTime}
import java.util.UUID
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreferenceSql}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import scala.util.Using

private[postgres] object ManifestMigrationFixture {
  import Jdbc.*

  def applyMigration(c: Connection,version: Int,ddl: String): Unit = {
    Using.resource(c.createStatement())(_.execute(ddl))
    exec(c,"INSERT INTO pony_retrieval_migrations VALUES(?,?)",version,RetrievalChecks.hash(ddl))
    ()
  }

  def createLedger(c: Connection,versions: List[Int]): Unit = {
    exec(c,"CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
    Schema.migrations.filter((v,_) => versions.contains(v)).foreach((v,ddl) => applyMigration(c,v,ddl))
  }

  // Copy typed values, in dependency order, into the columns that actually exist in the predecessor.
  // The target has its own ledger and has never run the later migrations applied to the donor.
  def copyRows(c: Connection,donor: String,relations: List[String]): Unit = relations.foreach { relation =>
    val table=s"pony_retrieval_$relation"
    val columns=rows(c,"""SELECT quote_ident(column_name) FROM information_schema.columns
      WHERE table_schema=current_schema() AND table_name=? ORDER BY ordinal_position""",table)(_.getString(1)).mkString(",")
    require(columns.nonEmpty,s"missing predecessor table $table")
    exec(c,s"INSERT INTO $table($columns) SELECT $columns FROM $donor.$table")
  }

  def copyManifestInstall(c: Connection,donor: String): Unit = copyRows(c,donor,List("lex_rules","profiles")++
    List("lives","versions","descriptions","pair_pages","pairs","stages","parts","pieces","ranges","verified","heads").map("mf_"+_))
}

private[postgres] final class ManifestPgFixture(profile: RetrievalProfile,window: Int,initial: ManifestCallerRows) extends ManifestFixture {
  import Jdbc.*
  private val schema="manifest_"+UUID.randomUUID().toString.replace("-","")
  private val owner="owner"
  private val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
  private val service=PostgresBackend.service
  private val left=PostgresRetrieval.manifest("left",Some(profile),window,Some(service -> policy))
  private val right=PostgresRetrieval.manifest("right",Some(profile),window,Some(service -> policy))
  private val ns=key(left.namespace)
  PostgresBackend.tx { c => PostgresRetrieval.migrate(c); exec(c,s"CREATE SCHEMA $schema") }
  private def tx[A](run: Connection => A): A = PostgresBackend.tx { c =>
    exec(c,s"SET LOCAL search_path TO $schema,public")
    run(c)
  }
  tx { c =>
    left.initialize(c); right.initialize(c)
    exec(c,"CREATE TABLE caller_guard (singleton boolean PRIMARY KEY,build text,claim text,allowed boolean NOT NULL,epoch bigint NOT NULL)")
    exec(c,"CREATE TABLE caller_data (epoch bigint PRIMARY KEY,value text NOT NULL)")
    exec(c,"CREATE TABLE caller_detached (epoch bigint PRIMARY KEY,drained boolean NOT NULL DEFAULT false)")
    exec(c,"INSERT INTO caller_guard VALUES(true,NULLIF(?,''),NULLIF(?,''),?,?)",initial.authority.fold("")(_.build),
      initial.authority.flatMap(_.claim).getOrElse(""),initial.allowed,initial.policyEpoch)
  }
  private def caller(c: Connection): ManifestCaller = new ManifestCaller {
    // The test service's authority/lease row; all changes to it use this lock before entering either index.
    one(c,"SELECT singleton FROM caller_guard FOR UPDATE")(_.getBoolean(1)).get
    def get: ManifestCallerRows = one(c,"SELECT build,claim,allowed,epoch FROM caller_guard") { r =>
      (Option(r.getString(1)).map(ManifestAuthority(_,Option(r.getString(2)))),r.getBoolean(3),r.getLong(4))
    }.map { (authority,allowed,epoch) =>
      val data=rows(c,"SELECT epoch,value FROM caller_data")(r => Incarnation(r.getLong(1),true) -> r.getString(2)).toMap
      val detached=rows(c,"SELECT epoch FROM caller_detached")(r => Incarnation(r.getLong(1),true)).toSet
      ManifestCallerRows(authority,allowed,epoch,data,detached)
    }.get
    def set(value: ManifestCallerRows): Unit = {
      val before=get
      if(before.allowed!=value.allowed || before.policyEpoch!=value.policyEpoch) {
        val prefs=IndexingPreferenceSql.store(c,service,policy)
        // If only the test epoch changes, model an intervening off/on via real policy writes.
        if(before.allowed==value.allowed) prefs.setChoice(owner,if(value.allowed) IndexingChoice.Disable else IndexingChoice.Enable)
        prefs.setChoice(owner,if(value.allowed) IndexingChoice.Enable else IndexingChoice.Disable)
      }
      exec(c,"UPDATE caller_guard SET build=NULLIF(?,''),claim=NULLIF(?,''),allowed=?,epoch=?",value.authority.fold("")(_.build),
        value.authority.flatMap(_.claim).getOrElse(""),value.allowed,value.policyEpoch)
      (before.rows.keySet--value.rows.keySet).foreach(i => exec(c,"DELETE FROM caller_data WHERE epoch=?",i.epoch))
      value.rows.foreach { (i,v) =>
        if(!before.rows.get(i).contains(v)) exec(c,"INSERT INTO caller_data VALUES(?,?) ON CONFLICT(epoch) DO UPDATE SET value=excluded.value",i.epoch,v)
      }
      (before.detached--value.detached).foreach(i => exec(c,"DELETE FROM caller_detached WHERE epoch=?",i.epoch))
      (value.detached--before.detached).foreach(i => exec(c,"INSERT INTO caller_detached(epoch) VALUES(?)",i.epoch))
    }
  }
  def unit[A](work: (RetrievalUnit,RetrievalUnit,ManifestCaller) => A): A = tx { c =>
    val aux=caller(c)
    PostgresRetrieval.joint(c,List(left,right))(j => work(j.view(left),j.view(right),aux))
  }
  override def withTargetProfile[A](p: RetrievalProfile)(work: (RetrievalUnit,RetrievalUnit,ManifestCaller) => A): A = tx { c =>
    val aux=caller(c)
    val other=PostgresRetrieval.manifest(right.namespace,Some(p),window,Some(service -> policy))
    PostgresRetrieval.joint(c,List(left,other))(j => work(j.view(left),j.view(other),aux))
  }
  override def publishedVectorPagePieces: Int = ManifestEncoding.PageRows
  def maxSealSteps(logicalPieces: Int): Int = math.max(1,logicalPieces)
  def maxCollectionSteps: Int = 128
  override def storeTime(): Instant = tx(c => one(c,"SELECT clock_timestamp()")(_.getObject(1,classOf[OffsetDateTime]).toInstant).get)
  def descriptionPagePairs: Int = ManifestEncoding.PageRows
  def hasDescriptionPage(token: DescriptionToken,first: Int): Boolean = tx { c =>
    one(c,"""SELECT 1 FROM pony_retrieval_mf_descriptions d JOIN pony_retrieval_mf_pair_pages p
      ON p.namespace=d.namespace AND p.root=d.root WHERE d.namespace=? AND d.source_id=? AND d.epoch=? AND d.request_key=? AND p.first=?""",
      key(token.namespace),key(token.source),token.incarnation.epoch,RetrievalChecks.hash(token.request),first)(_ => true).contains(true)
  }
  def hasPart(token: StageToken,first: Int): Boolean = tx { c =>
    one(c,"SELECT 1 FROM pony_retrieval_mf_parts WHERE namespace=? AND part=?",key(token.namespace),ManifestEncoding.partId(token.id,first))(_ => true).contains(true)
  }
  def omitPiece(source: String,ordinal: Int,wholePart: Boolean): Unit = tx { c =>
    val address=one(c,"""SELECT r.token,r.first,r.part,r.part_first+?-r.first FROM pony_retrieval_mf_heads h JOIN pony_retrieval_mf_ranges r
      ON r.namespace=h.namespace AND r.token=h.token WHERE h.namespace=? AND h.source_id=? AND r.first<=? AND r.first+r.count>?""",
      ordinal,ns,key(source),ordinal,ordinal)(r => (r.getString(1),r.getInt(2),r.getString(3),r.getInt(4))).get
    if(wholePart) {
      require(exec(c,"DELETE FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=? AND first=?",ns,address._1,address._2)==1)
      require(exec(c,"DELETE FROM pony_retrieval_mf_parts WHERE namespace=? AND part=?",ns,address._3)==1)
    } else require(exec(c,"DELETE FROM pony_retrieval_mf_pieces WHERE namespace=? AND part=? AND slot=?",ns,address._3,address._4)==1)
  }
  def purge(source: String,expected: Incarnation,both: Boolean): Unit = unit { (l,r,c) =>
    l.purgeManifest(source,expected)
    if(both) r.purgeManifest(source,expected)
    val prior=c.get; c.set(prior.copy(detached=prior.detached+expected))
  }
  def collectServiceRow(): Boolean = tx { c =>
    one(c,"SELECT epoch FROM caller_detached WHERE NOT drained ORDER BY epoch LIMIT 1 FOR UPDATE")(_.getLong(1)).exists { epoch =>
      exec(c,"DELETE FROM caller_data WHERE epoch=?",epoch)
      exec(c,"UPDATE caller_detached SET drained=true WHERE epoch=?",epoch)
      true
    }
  }
  def heldServiceRow(i: Incarnation): Option[String] = tx(c => one(c,"SELECT value FROM caller_data WHERE epoch=?",i.epoch)(_.getString(1)))
  def visibleServiceRow(i: Incarnation): Option[String] = tx(c => one(c,"""SELECT value FROM caller_data d WHERE epoch=?
    AND NOT EXISTS(SELECT 1 FROM caller_detached x WHERE x.epoch=d.epoch)""",i.epoch)(_.getString(1)))
}

package chronicle

import java.sql.{Connection, ResultSet}
import java.util.UUID
import ponygirls.retrieval.*

private[chronicle] final class PostgresPiecesPreparation(c: Connection) extends PiecesPreparationJournal.Journal {
  import PiecesPreparationJournal.*
  import PostgresPiecesPreparation.{Open,origin}
  import PiecesSweep.{AnchorPosition,Position,PruneKey,Selected}

  private def state(value: String): State = value match {
    case "preparing" => State.Preparing
    case "sealed" => State.Sealed
    case "not-indexable" => State.NotIndexable
    case "abandoned" => State.Abandoned
    case _ => throw DomainError("internal","unknown pieces preparation state")
  }
  private def stateName(value: State): String = value match {
    case State.Preparing => "preparing"
    case State.Sealed => "sealed"
    case State.NotIndexable => "not-indexable"
    case State.Abandoned => "abandoned"
  }
  private def reasonName(value: Reason): String = value.toString.toLowerCase(java.util.Locale.ROOT)
  private def attempt(key: Key,r: ResultSet): Attempt = {
    val source=key.session.toString
    val namespace=SessionProjection.piecesNamespace
    val indexed=Option(r.getObject("incarnation")).map { _ =>
      val expected=Option(r.getString("expected_pin")).map(pin => ManifestHead(ManifestPin(r.getString("expected_version"),pin),r.getString("expected_metadata")))
      Indexed(Incarnation(r.getLong("incarnation"),true),expected,ManifestVectorForm.valueOf(r.getString("vector_form")),
        r.getString("content_digest"),r.getInt("pair_count"),r.getString("pair_digest"),
        Option(r.getString("carry_parent_pin")).map(id => ManifestPin(expected.get.pin.version,id)))
    }
    val binding=Binding(origin(r),r.getString("owner"),r.getLong("target_epoch"),r.getLong("indexing_epoch"),r.getString("profile"),
      r.getInt("revision"),r.getObject("revision_binding",classOf[UUID]),Option(r.getObject("legacy_head",classOf[UUID])),r.getInt("piece_count"),indexed)
    val description=Option(r.getString("description_request")).map(DescriptionToken(namespace,source,indexed.get.incarnation,_))
    val stage=Option(r.getString("stage_token")).map(StageToken(namespace,source,indexed.get.incarnation,r.getString("version"),_))
    val reason=Option(r.getString("reason")).map(value => Reason.values.find(reasonName(_)==value)
      .getOrElse(throw DomainError("internal","unknown pieces preparation refusal")))
    val receipt=Option(r.getString("installed_pin")).map(pin => Receipt.Installed(ManifestPin(r.getString("version"),pin)))
      .orElse(Option(r.getObject("remaining_epoch")).map { _ =>
        val detached=Option(r.getObject("detached_epoch")).map { _ =>
          val pin=Option(r.getString("detached_pin")).map(id => ManifestPin(r.getString("detached_version"),id))
          Detached(Incarnation(r.getLong("detached_epoch"),true),pin)
        }
        Receipt.NotIndexed(detached,Incarnation(r.getLong("remaining_epoch"),r.getBoolean("remaining_live")))
      })
    Attempt(key,r.getInt("attempt"),binding,state(r.getString("state")),reason,description,stage,r.getInt("pairs"),
      StageProgress(r.getInt("appended"),r.getString("appended_digest")),r.getInt("checked"),receipt)
  }

  def latest(key: Key): Option[Attempt] = Sql.one(c,
    "SELECT * FROM ch_pieces_preparation WHERE session_id=? AND candidate=? ORDER BY attempt DESC LIMIT 1",
    key.session,key.candidate)(attempt(key,_))

  def history(key: Key): Vector[Attempt] = Sql.rows(c,"""WITH last AS (
      SELECT * FROM ch_pieces_preparation WHERE session_id=? AND candidate=? ORDER BY attempt DESC LIMIT 1)
    SELECT * FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND state<>'abandoned'
    UNION ALL SELECT * FROM last WHERE state='abandoned' ORDER BY attempt""",
    key.session,key.candidate,key.session,key.candidate)(attempt(key,_)).toVector

  def openCount(key: Key): Int = Sql.one(c,s"SELECT count(*) FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND $Open",
    key.session,key.candidate)(_.getInt(1)).get

  def replacement(key: Key,fill: Boolean,version: String,life: Incarnation): Option[Attempt] = Sql.one(c,
    """SELECT * FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND binding_kind=? AND version=?
      AND incarnation=? AND stage_token IS NOT NULL ORDER BY attempt DESC LIMIT 1""",
    key.session,key.candidate,if(fill) "published-fill" else "claimed",version,life.epoch)(attempt(key,_))

  def seek(after: Option[Position],through: Option[Position],limit: Int): Vector[Selected] = {
    def bound(operator: String,p: Option[Position]): (String,List[Sql.Param]) = p match {
      case None => ("",Nil)
      case Some(Position(key,n)) => (s"AND (session_id,candidate,attempt)$operator(?,?,?)",List(key.session,key.candidate,n))
    }
    val (lower,a)=bound(">",after)
    val (upper,b)=bound("<=",through)
    Sql.rows(c,s"""SELECT session_id,candidate,attempt,binding_kind,job_id,run_id,fence,staged_identity
      FROM ch_pieces_preparation WHERE $Open $lower $upper ORDER BY session_id,candidate,attempt LIMIT ?""",
      (a++b:+limit)*)(r => Selected(Position(Key(r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID])),r.getInt(3)),origin(r))).toVector
  }

  private def pruneMembership(key: PruneKey): String =
    if(key.candidate.isDefined) "session_id=? AND candidate=?" else "session_id=?"

  def nextPrunable(key: PruneKey,after: Option[Position]): Option[Position] = {
    val lower=if(after.nonEmpty) "AND (candidate,attempt)>(?,?)" else ""
    val ids: List[Sql.Param]=(List(key.session)++key.candidate)++after.toList.flatMap(p => List(p.key.candidate,p.number))
    Sql.one(c,s"""SELECT candidate,attempt FROM ch_pieces_preparation WHERE ${pruneMembership(key)} AND ${PostgresPiecesPreparation.Prunable}
      $lower ORDER BY candidate,attempt LIMIT 1""",ids*)(r => Position(Key(key.session,r.getObject(1,classOf[UUID])),r.getInt(2)))
  }

  def removePrunable(p: Position): Boolean = Sql.exec(c,s"""WITH locked AS MATERIALIZED (
    SELECT session_id,candidate,attempt FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND attempt=?
    AND ${PostgresPiecesPreparation.Prunable} FOR UPDATE NOWAIT)
    DELETE FROM ch_pieces_preparation j USING locked l
    WHERE (j.session_id,j.candidate,j.attempt)=(l.session_id,l.candidate,l.attempt)""",p.key.session,p.key.candidate,p.number)==1

  def hasOpenForPrune(key: PruneKey): Boolean = Sql.one(c,
    s"SELECT 1 FROM ch_pieces_preparation WHERE ${pruneMembership(key)} AND $Open LIMIT 1",
    (List(key.session)++key.candidate)*)(_ => true).nonEmpty

  /** Seek all stage-bearing rows, even retained ones. Filtering by state or epoch here defeats the index bound. */
  def nextAnchor(session: UUID,after: Option[AnchorPosition]): Option[AnchorPosition] = {
    def seek(bound: String,args: List[Sql.Param]): Option[AnchorPosition] = Sql.one(c,s"""SELECT candidate,binding_kind,version,incarnation,attempt
      FROM ch_pieces_preparation WHERE session_id=? AND stage_token IS NOT NULL $bound
      ORDER BY candidate,binding_kind,version,incarnation,attempt DESC LIMIT 1""",(session::args)*)(r =>
      AnchorPosition(Position(Key(session,r.getObject(1,classOf[UUID])),r.getInt(5)),r.getString(2)=="published-fill",r.getString(3),r.getLong(4)))
    after match {
      case None => seek("",Nil)
      case Some(p) =>
        val prefix=List[Sql.Param](p.row.key.candidate,if(p.fill) "published-fill" else "claimed",p.version,p.epoch)
        seek("AND candidate=? AND binding_kind=? AND version=? AND incarnation=? AND attempt<?",prefix:+p.row.number)
          .orElse(seek("AND (candidate,binding_kind,version,incarnation)>(?,?,?,?)",prefix))
    }
  }

  def lockAnchor(p: AnchorPosition): Option[Attempt] = Sql.one(c,"""SELECT * FROM ch_pieces_preparation
    WHERE session_id=? AND candidate=? AND attempt=? AND state='abandoned' AND stage_token IS NOT NULL FOR UPDATE NOWAIT""",
    p.row.key.session,p.row.key.candidate,p.row.number)(attempt(p.row.key,_)).filter(a => AnchorPosition.of(a).contains(p))

  def removeAnchor(a: Attempt,keepOrdinal: Boolean): Unit = {
    val stmt=if(keepOrdinal) "UPDATE ch_pieces_preparation SET stage_token=NULL" else "DELETE FROM ch_pieces_preparation"
    Check(Sql.exec(c,s"$stmt WHERE session_id=? AND candidate=? AND attempt=?",a.key.session,a.key.candidate,a.number)==1,
      "internal","locked detached anchor disappeared")
  }

  def lockOpen(p: Position): Option[Attempt] = Sql.one(c,s"""SELECT * FROM ch_pieces_preparation
    WHERE session_id=? AND candidate=? AND attempt=? AND $Open FOR UPDATE NOWAIT""",
    p.key.session,p.key.candidate,p.number)(attempt(p.key,_))

  def settle(a: Attempt,keepLatest: Boolean,keepStage: Boolean): Unit = {
    val where=s"WHERE session_id=? AND candidate=? AND attempt=? AND $Open"
    val key=a.key
    val count=if(keepLatest || keepStage) Sql.exec(c,s"""UPDATE ch_pieces_preparation SET state='abandoned',reason=NULL,
      description_request=NULL,stage_token=CASE WHEN ? THEN stage_token ELSE NULL END $where""",
      keepStage,key.session,key.candidate,a.number)
    else Sql.exec(c,s"DELETE FROM ch_pieces_preparation $where",key.session,key.candidate,a.number)
    Check(count==1,"internal","swept pieces preparation disappeared")
  }

  private var fillInsert=Option.empty[Key]
  override def beforeNewFill(key: Key): Unit = {
    PostgresPiecesPreparation.lockSession(c,key.session)
    fillInsert=Some(key)
  }

  def record(a: Attempt,replaced: Option[Attempt]): Unit = {
    if(a.binding.origin!=Origin.PublishedFill) PostgresPiecesPreparation.lockSession(c,a.key.session)
    val previous=latest(a.key)
    val b=a.binding
    val i=b.indexed
    val head=i.flatMap(_.expected)
    val (kind,job,run,fence,staged)=b.origin match {
      case Origin.Claimed(job,run,fence,staged) => ("claimed",job.toString,run.toString,fence.toString,staged)
      case Origin.PublishedFill => ("published-fill","","","","")
    }
    if(b.origin==Origin.PublishedFill && !fillInsert.contains(a.key)) {
      // Do not fall back to INSERT if this earlier checkpoint disappeared. The source FK must not take
      // a fresh lock after the index guard, even in a unit that lost its journal row to another writer.
      val updated=Sql.exec(c,"""UPDATE ch_pieces_preparation SET description_request=NULLIF(?,''),stage_token=NULLIF(?,''),
        state=?,reason=NULLIF(?,''),pairs=?,appended=?,appended_digest=?,checked=?
        WHERE session_id=? AND candidate=? AND attempt=? AND binding_kind='published-fill'
        AND installed_pin IS NULL AND remaining_epoch IS NULL AND state<>'abandoned'""",a.description.fold("")(_.request),a.stage.fold("")(_.id),
        stateName(a.state),a.reason.fold("")(reasonName),a.pairs,a.appended.next,a.appended.digest,a.checked,a.key.session,a.key.candidate,a.number)
      if(updated!=1) PublicationPieces.stale()
    } else {
      Check(Sql.exec(c,"""INSERT INTO ch_pieces_preparation(session_id,candidate,attempt,job_id,run_id,fence,owner,target_epoch,indexing_epoch,
        profile,revision,revision_binding,legacy_head,staged_identity,piece_count,incarnation,expected_version,expected_pin,expected_metadata,
        vector_form,version,content_digest,pair_count,pair_digest,description_request,stage_token,state,reason,pairs,appended,appended_digest,
        checked,carry_parent_pin,binding_kind)
        VALUES(?,?,?,NULLIF(?,'')::uuid,NULLIF(?,'')::uuid,NULLIF(?,'')::bigint,?,?,?,?,?,?,NULLIF(?,'')::uuid,NULLIF(?,''),?,NULLIF(?,-1),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),
          NULLIF(?,''),NULLIF(?,-1),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),?,NULLIF(?,''),?,?,?,?,NULLIF(?,''),?)
        ON CONFLICT(session_id,candidate,attempt) DO UPDATE SET description_request=excluded.description_request,stage_token=excluded.stage_token,
          state=excluded.state,reason=excluded.reason,pairs=excluded.pairs,appended=excluded.appended,appended_digest=excluded.appended_digest,
          checked=excluded.checked
        WHERE ch_pieces_preparation.binding_kind=excluded.binding_kind
          AND ch_pieces_preparation.installed_pin IS NULL AND ch_pieces_preparation.remaining_epoch IS NULL
          AND ch_pieces_preparation.state<>'abandoned'""",
        a.key.session,a.key.candidate,a.number,job,run,fence,b.owner,b.targetEpoch,b.indexingEpoch,b.profile,b.revision,b.revisionBinding,
        b.pointer.fold("")(_.toString),staged,b.count,i.fold(-1L)(_.incarnation.epoch),head.fold("")(_.pin.version),
        head.fold("")(_.pin.id),head.fold("")(_.metadataRevision),i.fold("")(_.form.toString),a.version.getOrElse(""),i.fold("")(_.digest),
        i.fold(-1)(_.pairCount),i.fold("")(_.pairDigest),a.description.fold("")(_.request),a.stage.fold("")(_.id),stateName(a.state),
        a.reason.fold("")(reasonName),a.pairs,a.appended.next,a.appended.digest,a.checked,i.flatMap(_.carryParent).fold("")(_.id),kind)==1,
        "internal","pieces preparation progress not recorded")
    }
    replaced.foreach { old =>
      Check(Sql.exec(c,"DELETE FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND attempt=? AND stage_token=?",
        a.key.session,a.key.candidate,old.number,old.stage.get.id)==1,"internal","replaced pieces preparation not found")
    }
    previous.filter(old => old.number<a.number && old.state==State.Abandoned && old.stage.isEmpty).foreach { marker =>
      Sql.exec(c,"DELETE FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND attempt=? AND state='abandoned' AND stage_token IS NULL",
        a.key.session,a.key.candidate,marker.number)
    }

  }

  def switched(a: Attempt,receipt: Receipt): Unit = {
    val key=a.key
    val count=receipt match {
      case Receipt.Installed(pin) =>
        Check(a.version.contains(pin.version),"internal","installed pieces version differs from its binding")
        Sql.exec(c,"""UPDATE ch_pieces_preparation SET installed_pin=? WHERE session_id=? AND candidate=? AND attempt=?
          AND state='sealed' AND installed_pin IS NULL""",pin.id,key.session,key.candidate,a.number)
      case Receipt.NotIndexed(detached,remaining) =>
        val pin=detached.flatMap(_.pin)
        Sql.exec(c,"""UPDATE ch_pieces_preparation SET detached_epoch=NULLIF(?,-1),detached_version=NULLIF(?,''),
          detached_pin=NULLIF(?,''),remaining_epoch=?,remaining_live=? WHERE session_id=? AND candidate=? AND attempt=?
          AND state='not-indexable' AND remaining_epoch IS NULL""",detached.fold(-1L)(_.incarnation.epoch),
          pin.fold("")(_.version),pin.fold("")(_.id),remaining.epoch,remaining.live,key.session,key.candidate,a.number)
    }
    Check(count==1,"internal","pieces switch receipt not recorded")
  }
}

private[chronicle] object PostgresPiecesPreparation {
  import PiecesPreparationJournal.Origin
  private val Open="installed_pin IS NULL AND remaining_epoch IS NULL AND state<>'abandoned'"
  private val Prunable="(installed_pin IS NOT NULL OR remaining_epoch IS NOT NULL OR (state='abandoned' AND stage_token IS NULL AND description_request IS NULL))"
  private def origin(r: ResultSet): Origin = r.getString("binding_kind") match {
      case "claimed" => Origin.Claimed(r.getObject("job_id",classOf[UUID]),r.getObject("run_id",classOf[UUID]),r.getLong("fence"),r.getString("staged_identity"))
      case "published-fill" => Origin.PublishedFill
      case _ => throw DomainError("internal","unknown pieces preparation binding kind")
    }
  /** Keep lookup of the registered profile behind the reader's table prelude. Never wait here for a rebuild:
    * while blocked on its target, our chunk lock could block a start holding SHARE on the rebuild's job table. */
  def target(c: Connection,owner: String): Option[OwnerTarget] = noWait {
    val enabled=Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled FOR SHARE NOWAIT",owner)(_ => true).nonEmpty
    Option.when(enabled) {
      val target=Sql.one(c,"SELECT profile,epoch FROM ch_owner_targets WHERE owner=? FOR SHARE NOWAIT",owner)(r => OwnerTarget(r.getString(1),r.getLong(2)))
        .getOrElse(throw DomainError("internal","missing owner target profile"))
      IndexProfiles.registered(c,target.profile)
      target
    }
  }

  /** Take the journal FK's lock without waiting behind a source writer while holding the table prelude. */
  private def lockSession(c: Connection,session: UUID): Unit = noWait {
    if(Sql.one(c,"SELECT 1 FROM ch_sources WHERE id=? FOR KEY SHARE NOWAIT",session)(_ => true).isEmpty) PublicationPieces.stale()
  }

  private def noWait[A](work: => A): A = try work catch {
    case busy: java.sql.SQLException if PostgresFailures.lockTimeout(busy) =>
      throw StorageFailure(StorageFailureClass.ConflictWithWriter,Option(busy.getSQLState),busy)
  }
}

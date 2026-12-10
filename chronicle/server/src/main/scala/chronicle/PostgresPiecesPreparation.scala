package chronicle

import java.sql.{Connection, ResultSet}
import java.util.UUID
import ponygirls.retrieval.*

private[chronicle] final class PostgresPiecesPreparation(c: Connection) extends PiecesPreparationJournal.Journal {
  import PiecesPreparationJournal.*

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
        r.getString("content_digest"),r.getInt("pair_count"),r.getString("pair_digest"))
    }
    val basis=PublicationPieces.Basis(Option(r.getObject("legacy_head",classOf[UUID])),Some(r.getString("staged_identity")))
    val binding=Binding(r.getObject("job_id",classOf[UUID]),r.getObject("run_id",classOf[UUID]),r.getLong("fence"),r.getString("owner"),
      r.getLong("target_epoch"),r.getLong("indexing_epoch"),r.getString("profile"),r.getInt("revision"),r.getObject("revision_binding",classOf[UUID]),
      basis,r.getInt("piece_count"),indexed)
    val description=Option(r.getString("description_request")).map(DescriptionToken(namespace,source,indexed.get.incarnation,_))
    val stage=Option(r.getString("stage_token")).map(StageToken(namespace,source,indexed.get.incarnation,r.getString("version"),_))
    val reason=Option(r.getString("reason")).map(value => Reason.values.find(reasonName(_)==value)
      .getOrElse(throw DomainError("internal","unknown pieces preparation refusal")))
    Attempt(key,r.getInt("attempt"),binding,state(r.getString("state")),reason,description,stage,r.getInt("pairs"),
      StageProgress(r.getInt("appended"),r.getString("appended_digest")),r.getInt("checked"),r.getInt("largest_leaf"),r.getLong("largest_leaf_bytes"))
  }

  def history(key: Key): Vector[Attempt] = {
    val held=Sql.rows(c,"SELECT * FROM ch_pieces_preparation WHERE session_id=? AND candidate=? ORDER BY attempt LIMIT ?",
      key.session,key.candidate,AttemptsPerCandidate+1)(attempt(key,_)).toVector
    Check(held.size<=AttemptsPerCandidate,"internal","unbounded pieces preparation history")
    held
  }

  def record(a: Attempt): Unit = {
    val b=a.binding
    val i=b.indexed
    val head=i.flatMap(_.expected)
    Check(Sql.exec(c,"""INSERT INTO ch_pieces_preparation(session_id,candidate,attempt,job_id,run_id,fence,owner,target_epoch,indexing_epoch,
      profile,revision,revision_binding,legacy_head,staged_identity,piece_count,incarnation,expected_version,expected_pin,expected_metadata,
      vector_form,version,content_digest,pair_count,pair_digest,description_request,stage_token,state,reason,pairs,appended,appended_digest,
      checked,largest_leaf,largest_leaf_bytes)
      VALUES(?,?,?,?,?,?,?,?,?,?,?,?,NULLIF(?,'')::uuid,?,?,NULLIF(?,-1),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),
        NULLIF(?,''),NULLIF(?,-1),NULLIF(?,''),NULLIF(?,''),NULLIF(?,''),?,NULLIF(?,''),?,?,?,?,?,?)
      ON CONFLICT(session_id,candidate,attempt) DO UPDATE SET description_request=excluded.description_request,stage_token=excluded.stage_token,
        state=excluded.state,reason=excluded.reason,pairs=excluded.pairs,appended=excluded.appended,appended_digest=excluded.appended_digest,
        checked=excluded.checked,largest_leaf=excluded.largest_leaf,largest_leaf_bytes=excluded.largest_leaf_bytes""",
      a.key.session,a.key.candidate,a.number,b.job,b.run,b.fence,b.owner,b.targetEpoch,b.indexingEpoch,b.profile,b.revision,b.revisionBinding,
      b.basis.pointer.fold("")(_.toString),b.basis.staged.get,b.count,i.fold(-1L)(_.incarnation.epoch),head.fold("")(_.pin.version),
      head.fold("")(_.pin.id),head.fold("")(_.metadataRevision),i.fold("")(_.form.toString),a.version.getOrElse(""),i.fold("")(_.digest),
      i.fold(-1)(_.pairCount),i.fold("")(_.pairDigest),a.description.fold("")(_.request),a.stage.fold("")(_.id),stateName(a.state),
      a.reason.fold("")(reasonName),a.pairs,a.appended.next,a.appended.digest,a.checked,a.largestLeaf,a.largestLeafBytes)==1,
      "internal","pieces preparation progress not recorded")
  }
}

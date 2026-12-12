package chronicle

import java.sql.Connection
import java.util.UUID
import io.circe.Json
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.RuleId
import HeldRestoreJournal.*

/** A new proof attempt gets a separate header. A lookup for a replacement ignores rows without an
  * assigned stage, so collection of an abandoned stage cannot erase the version's CAS anchor. */
private[chronicle] final class PostgresHeldRestoreJournal(c: Connection,id: UUID,inScope: () => Unit) extends Journal {
  import PostgresHeldRestoreJournal.*
  def current={ inScope(); Sql.one(c,"SELECT checkpoint FROM ch_held_restore_preparation WHERE session_id=? ORDER BY ordinal DESC LIMIT 1",id)(r => decode(Sql.json(r,"checkpoint"))) }
  def anchor(life: Incarnation,version: String)={ inScope(); Sql.one(c,"""SELECT checkpoint->'stage' AS stage FROM ch_held_restore_preparation WHERE session_id=?
    AND epoch=? AND version=? AND stage_id IS NOT NULL ORDER BY ordinal DESC LIMIT 1""",id,life.epoch,version)(r =>
      readToken(Sql.json(r,"stage"))) }
  def save(row: Row): Unit = {
    inScope()
    require(row.cursor.session==id && row.cursor.attempt==row.seal.attempt)
    val t=row.effective.target
    // Only the assigned replacement supersedes the old anchor. Keeping its historical row is not
    // keeping two active CAS references. A failure below rolls the consumption back with beginRestore.
    if(row.stage.isDefined) t.replaces.foreach { old =>
      Sql.exec(c,"""UPDATE ch_held_restore_preparation SET stage_id=NULL WHERE session_id=? AND epoch=? AND version=?
        AND stage_id=? AND checkpoint->'stage'=?::jsonb""",id,t.incarnation.epoch,t.version,old.id,token(old).noSpaces)
    }
    Check(Sql.exec(c,"""INSERT INTO ch_held_restore_preparation(session_id,attempt,epoch,version,stage_id,checkpoint,ordinal)
      SELECT ?,?,?,?,NULLIF(?,''),?::jsonb,coalesce(max(ordinal),0)+1 FROM ch_held_restore_preparation WHERE session_id=? ON CONFLICT(session_id,attempt) DO UPDATE SET
      (stage_id,checkpoint)=(excluded.stage_id,excluded.checkpoint)""",id,row.cursor.attempt,t.incarnation.epoch,t.version,
      row.stage.fold("")(_.stage.id),encode(row).noSpaces,id)==1,"internal","restore checkpoint write failed")
  }
}

/** Store the independent inputs of the sealed mapping, not two separately editable copies of its
  * derived identities. The only difference allowed in an effective mapping is the whole named anchor. */
private object PostgresHeldRestoreJournal {
  import HeldPiecesProof.{Binding,Fence,Source,Pairs}
  private def str(s: String)=Json.fromString(s)
  private def uuid(id: UUID)=str(id.toString)
  private def n(v: Long)=Json.fromLong(v)
  private def bool(v: Boolean)=Json.fromBoolean(v)
  private def opt[A](v: Option[A])(f: A => Json)=v.fold(Json.Null)(f)
  private def life(v: Incarnation)=Json.arr(n(v.epoch),bool(v.live))
  private def head(v: ManifestHead)=Json.arr(str(v.pin.version),str(v.pin.id),str(v.metadataRevision))
  private def token(v: StageToken)=Json.arr(str(v.namespace),str(v.source),life(v.incarnation),str(v.version),str(v.id))
  private def readToken(j: Json): StageToken = {
    val a=j.asArray.get; val l=a(2).asArray.get
    StageToken(a(0).asString.get,a(1).asString.get,Incarnation(l(0).asNumber.flatMap(_.toLong).get,l(1).asBoolean.get),a(3).asString.get,a(4).asString.get)
  }
  private def pairs(v: Pairs)=Json.arr(n(v.count),str(v.digest))
  private def encode(row: Row): Json = {
    val seal=row.seal; val b=seal.binding; val s=b.source; val f=b.fence; val p=b.profile; val r=seal.request
    require(row.effective==r.copy(target=r.target.copy(replaces=row.effective.target.replaces)))
    require(row.receipt.forall(v => v==row.installed(v.life,v.head)))
    require(row.description.forall(_==r.target.description))
    val h=r.held; val t=r.target
    // Shared columns really are equal for this mapping. Never normalize a different supplied spec.
    val owners=Set(s.owner); val admission=Some(s.owner); val mode=ManifestMode.Vectors(SearchUnits.profile(b.profile),b.form)
    require(h.owners==owners && h.admissionOwner==admission && t.owners==owners && t.admissionOwner==admission && t.parent.isEmpty && t.replaces.isEmpty)
    require(h.rule==b.rule && t.rule==b.rule && h.vectors==mode && t.mode==mode && h.chunkCount==b.count && t.chunkCount==b.count && t.contentDigest==h.contentDigest)
    require(t.incarnation==f.incarnation && t.expected==f.expected && t.description.source==t.source && t.description.incarnation==t.incarnation)
    Json.obj("attempt"->uuid(seal.attempt),"sequence"->n(row.cursor.sequence),"phase"->str(row.phase.toString),
      "source"->Json.arr(uuid(s.session),uuid(s.firstRevision),str(s.owner),uuid(s.generation),n(s.revision),uuid(s.revisionBinding),opt(s.lineage)(x => Json.arr(uuid(x.id),n(x.version)))),
      "profile"->Json.arr(str(p.profile),str(p.policy.toString),str(p.embedding.id),p.embedding.json,p.descriptor),"form"->str(b.form.toString),
      "rule"->Json.arr(str(b.rule.name),n(b.rule.revision),str(b.rule.specSha256)),"count"->n(b.count),
      "fence"->Json.arr(bool(f.enabled),opt(f.target)(v => Json.arr(str(v.profile),n(v.epoch))),bool(f.consent.enabled),n(f.consent.epoch),str(f.deployment),life(f.incarnation),opt(f.expected)(head)),
      "origin"->Json.arr(str(h.namespace),str(h.source),life(h.incarnation),str(h.pin.version),str(h.pin.id)),
      "target"->Json.arr(str(t.source),str(t.version),str(t.authority.build),opt(t.authority.claim)(str),str(t.description.namespace),str(t.description.request)),
      "checkpoint"->str(r.checkpoint),"content"->str(r.held.contentDigest),"publicationPairs"->pairs(seal.pairs),"replaces"->opt(row.effective.target.replaces)(token),
      "description"->bool(row.description.nonEmpty),"pairs"->pairs(row.pairs),"seek"->opt(row.seek)(v => Json.arr(opt(v.fixed)(i => n(i)),str(v.tag),str(v.digest))),
      "stage"->opt(row.stage)(x => token(x.stage)),"appended"->Json.arr(n(row.appended.next),str(row.appended.digest)),
      "receipt"->opt(row.receipt)(v => Json.arr(life(v.life),head(v.head))),
      "verification"->opt(row.verification)(v => Json.arr(n(v.checked),bool(v.sealedVersion))))
  }
  private def decode(j: Json): Row = {
    def get(k: String)=j.asObject.get.apply(k).get
    def fields(k: String)=get(k).asArray.get
    extension(v: Json) {
      def text=v.asString.get
      def long=v.asNumber.flatMap(_.toLong).get
      def int=Math.toIntExact(v.long)
      def id=UUID.fromString(v.text)
      def flag=v.asBoolean.get
      def a=v.asArray.get
      def option[A](f: Json => A)=Option.unless(v.isNull)(f(v))
      def incarnation=Incarnation(v.a(0).long,v.a(1).flag)
      def stage=readToken(v)
      def commitment=Pairs(v.a(0).int,v.a(1).text)
    }
    val s=fields("source"); val p=fields("profile"); val f=fields("fence"); val rule=fields("rule"); val at=get("attempt").id
    val source=Source(s(0).id,s(1).id,s(2).text,s(3).id,s(4).int,s(5).id,s(6).option(x => SessionProjection.LineagePin(x.a(0).id,x.a(1).int)))
    val profile=HeldPiecesWork.profile(p(0).text,p(2).text,p(3),p(1).text,p(4))
    val fence=Fence(f(0).flag,f(1).option(x => OwnerTarget(x.a(0).text,x.a(1).long)),ChronicleIndexing.Eligibility(f(2).flag,f(3).long),f(4).text,f(5).incarnation,
      f(6).option(x => ManifestHead(ManifestPin(x.a(0).text,x.a(1).text),x.a(2).text)))
    val b=Binding(source,profile,ManifestVectorForm.valueOf(get("form").text),RuleId(rule(0).text,rule(1).int,rule(2).text),get("count").int,fence)
    val o=fields("origin"); val dst=fields("target"); val owners=Set(source.owner); val admission=Some(source.owner)
    val mode: ManifestMode.Vectors=ManifestMode.Vectors(SearchUnits.profile(profile),b.form); val digest=get("content").text
    val held=HeldPublication(o(0).text,o(1).text,o(2).incarnation,ManifestPin(o(3).text,o(4).text),owners,admission,b.rule,mode,b.count,digest)
    val description=DescriptionToken(dst(4).text,dst(0).text,fence.incarnation,dst(5).text)
    val t=StageSpec(dst(0).text,fence.incarnation,dst(1).text,fence.expected,ManifestAuthority(dst(2).text,dst(3).option(_.text)),b.rule,mode,b.count,description,owners,admission,None,digest,None)
    val seal=HeldPiecesProof.Seal(at,b,get("publicationPairs").commitment,RestoreSpec(t,held,get("checkpoint").text))
    val row=Row(Cursor(source.session,at,get("sequence").long),seal,seal.request.copy(target=t.copy(replaces=get("replaces").option(_.stage))),Phase.valueOf(get("phase").text),
      Option.when(get("description").flag)(t.description),get("pairs").commitment,get("seek").option(x => Seek(x.a(0).option(_.int),x.a(1).text,x.a(2).text)),
      get("stage").option(x => RestoreToken(x.stage)),StageProgress(fields("appended")(0).int,fields("appended")(1).text),
      get("verification").option(x => SealProgress(x.a(0).int,x.a(1).flag)),
      None)
    row.copy(receipt=j.asObject.get.apply("receipt").flatMap(_.option(x => { val h=x.a(1).a; row.installed(x.a(0).incarnation,ManifestHead(ManifestPin(h(0).text,h(1).text),h(2).text)) })))
  }
}

package chronicle

import chronicle.api.{ProfileSwitchPreview,ProfileSwitchReceipt,ProfileSwitchRequest}
import io.circe.Json
import java.sql.Connection
import java.util.UUID
import ponygirls.auth.AccountJson

/** Change the owner's target for future revisions, without the cohort or retirement intent of a rebuild. */
private[chronicle] object OwnerProfileSwitch {
  val operation = "owner-profile-switch"
  val maxBodyBytes = 1024
  val superseded = "profile-switch-superseded"

  final case class Preview(ownerId: String,currentProfile: String,targetProfile: String,selectionHash: String) {
    def response: ProfileSwitchPreview = ProfileSwitchPreview(ownerId,AccountJson.actor(ownerId),currentProfile,targetProfile,selectionHash,0)
  }
  final case class Apply(requestId: UUID,targetProfile: String,selectionHash: String) {
    // A separate domain from the canonical Baboon operation encodings. The ID is the receipt key;
    // explicit confirmation (the only accepted value) remains part of the encoded payload.
    def digest: String = Wire.hash(Json.arr(Json.fromString(operation),Json.fromInt(1),Json.fromString(targetProfile),
      Json.fromString(selectionHash),Json.True).noSpaces)
    def success: ProfileSwitchReceipt = ProfileSwitchReceipt(requestId,targetProfile,0)
  }
  def decode(value: ProfileSwitchRequest): Apply = {
    Check(value.confirm && value.targetProfile.matches("[0-9a-f]{64}") && value.selectionHash.matches("[0-9a-f]{64}"),
      "invalid","invalid profile switch request")
    Apply(value.requestId,value.targetProfile,value.selectionHash)
  }

  private def plan(c: Connection,owner: String,current: OwnerTarget,catalog: IndexProfileCatalog): Preview = {
    val destination=catalog.preferred.profile
    val space=IndexProfiles.registered(c,destination)
    Check(space==catalog.preferred.embedding.id && IndexProfiles.registered(c,current.profile)==space,
      "unavailable","incompatible embedding space for profile switch")
    val selection=Json.arr(Json.fromString("owner-profile-switch-selection-v1"),Json.fromString(owner),
      Json.fromString(current.profile),Json.fromLong(current.epoch),Json.fromString(destination))
    Preview(owner,current.profile,destination,Wire.hash(selection.noSpaces))
  }
  def preview(c: Connection,owner: String,catalog: IndexProfileCatalog): Preview =
    plan(c,owner,OwnerTargets.read(c,owner,false),catalog)

  def apply(c: Connection,owner: String,request: Apply,catalog: IndexProfileCatalog): Unit = {
    // Writers and claim/publication authority take this row FOR SHARE. This is the compare-and-swap:
    // either their work precedes the switch, or it observes the new target and epoch.
    val current=Sql.one(c,"SELECT profile,epoch FROM ch_owner_targets WHERE owner=? FOR UPDATE",owner)(r => OwnerTarget(r.getString(1),r.getLong(2)))
      .getOrElse(throw DomainError("unavailable","missing owner target profile"))
    val selected=plan(c,owner,current,catalog)
    Check(current.profile!=selected.targetProfile && request.targetProfile==selected.targetProfile && request.selectionHash==selected.selectionHash,
      "conflict","profile switch selection changed or already current")
    Check(current.epoch<Long.MaxValue,"unavailable","owner target epoch overflow")
    Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=? WHERE owner=?",selected.targetProfile,current.epoch+1,owner)
    Jobs.supersede(c,"""UPDATE ch_jobs j SET state='Failed',error=?,failure_stage=NULL,fence=j.fence+1,lease_until=NULL
      FROM ch_sources s WHERE s.id=j.session_id AND s.owner=? AND j.profile<>? AND j.state IN('Queued','Running') RETURNING j.id""",
      superseded,owner,selected.targetProfile)
    ()
  }
}

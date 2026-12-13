package ponygirls.auth.mongodb

import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.{AccountFailure, IndexingChoice, IndexingPolicy, IndexingPreference, IndexingPreferences, IndexingService, Secrets}
import ponygirls.mongodb.{Doc, MongoFailure, Stored}

private[mongodb] final class PreferenceRows(rows: UnitRows, service: IndexingService, policy: IndexingPolicy) extends IndexingPreferences {
  import PreferenceRows.*
  private def key(owner: String): String = prefix(service) + ownerKey(owner)
  def lock(owner: String): Unit = { key(owner); rows.call(()) }
  def get(owner: String): IndexingPreference = read(rows, key(owner)).getOrElse(IndexingPreference.inherited)
  def setChoice(owner: String, choice: IndexingChoice): IndexingPreference = change(key(owner), _.copy(choice = choice))
  def setOverride(owner: String, choice: IndexingChoice): IndexingPreference = change(key(owner), _.copy(overrideChoice = choice))
  private def change(id: String, requested: IndexingPreference => IndexingPreference): IndexingPreference = rows.call {
    val before = read(rows, id).getOrElse(IndexingPreference.inherited)
    val after = IndexingPreference.changed(before, requested(before), policy)
    if (after != before) put(rows, id, after)
    after
  }
}
private[mongodb] object PreferenceRows {
  import MongoAccounts.Preferences
  private val Choice = "choice"
  private val Override = "override"
  private val Epoch = "epoch"

  def ownerKey(owner: String): String = {
    if (!UTF_8.newEncoder().canEncode(owner)) throw AccountFailure("invalid")
    Secrets.digest(owner)
  }
  def prefix(service: IndexingService): String = service.key + "/"
  def decode(stored: Stored): IndexingPreference = {
    def choice(field: String): IndexingChoice = Option(stored.document.get(field)) match {
      case Some(value) if value.isNull => IndexingChoice.Inherit
      case Some(value) if value.isBoolean => if (value.asBoolean().getValue) IndexingChoice.Enable else IndexingChoice.Disable
      case _ => throw MongoFailure.stored(Preferences, field)
    }
    val epoch = stored.long(Epoch)
    if (epoch < 0) throw MongoFailure.stored(Preferences, Epoch)
    IndexingPreference(choice(Choice), choice(Override), epoch)
  }
  def read(rows: UnitRows, id: String): Option[IndexingPreference] = rows.call(rows.get(Preferences, id).map(decode))
  def document(id: String, value: IndexingPreference): org.bson.BsonDocument = Doc("_id" -> Doc.text(id),
    Choice -> Doc.optional(value.choice.setting)(Doc.flag), Override -> Doc.optional(value.overrideChoice.setting)(Doc.flag), Epoch -> Doc.long(value.epoch))
  def put(rows: UnitRows, id: String, value: IndexingPreference): Unit = rows.call {
    rows.put(Preferences, document(id, value))
  }
}

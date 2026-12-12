package chronicle.storage.mongodb

import chronicle.PostgresTransferFrozenBudget
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.security.MessageDigest
import org.bson.BsonDocument
import ponygirls.mongodb.Stored

/** Charge the registry datum before parsing or canonicalizing it. The lexical charge is the same pure
  * JSON expansion check used by the frozen reader (no JDBC or store calls); never expand a decimal to
  * determine whether it fits. No JSON value or block survives the caller's read unit. */
private[mongodb] object MongoTransferRegistryValues {
  final class Budget {
    private var bytes = 0L
    private var largestCanonical: Int = 0
    def peakCanonical: Int = largestCanonical
    def allocated: Long = bytes
    def admitNative(kind: Kind, range: Int, bytes: Long): Unit = admit(kind, range, bytes * 12L)
    def admit(kind: Kind, range: Int, extra: Long): Unit = {
      val next = bytes + extra
      try PostgresTransferFrozenBudget.reserve(kind, next)
      catch { case e: TransferFailure if e.code == Refusal.Limit => throw TransferFailure(e.code, Some(kind), Some(range)) }
      bytes = next
    }
    def expanded(n: Int): Unit = { largestCanonical = math.max(largestCanonical, n) }
  }

  final case class Rendered(row: Record, canonical: Bytes, reference: Option[ValueRef])

  def render(kind: Kind, collection: Collection, doc: BsonDocument, range: Int, budget: Budget): Rendered = {
    val text = Stored(collection.name, doc).text(Registry.Descriptor)
    val preflight = try PostgresTransferFrozenBudget.preflight(kind, text, window = false)
    catch { case e: TransferFailure => throw TransferFailure(e.code, Some(kind), Some(range)) }
    // One encoded frame, Page.check's independent encode, the digest and a possible block slice.
    budget.admit(kind, range, preflight.heap + 40L * preflight.output)
    def value(json: io.circe.Json)(row: Value => Record): Rendered = {
      val bytes = canonicalJson(json)
      budget.expanded(bytes.size)
      if (bytes.size <= BlockBytes) Rendered(row(Value.SemanticJson(json)), bytes, None)
      else {
        val ref = ValueRef(bytes.size.toLong, Digest(MessageDigest.getInstance("SHA-256").digest(bytes.toArray).toVector))
        Rendered(row(Value.Blocked(ValueForm.SemanticJson, ref)), bytes, Some(ref))
      }
    }
    kind match {
      case Kind.Space =>
        val (id, space, json) = Registry.decodeSpace(doc)
        value(json)(Record.Space(id, space.dimensions, _))
      case Kind.Profile =>
        val profile = Registry.decodeProfile(doc)
        value(profile.descriptor)(Record.Profile(profile.profile, profile.space, profile.policy, _))
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind), Some(range))
    }
  }
}

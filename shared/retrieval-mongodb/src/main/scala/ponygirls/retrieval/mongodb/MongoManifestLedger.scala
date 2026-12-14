package ponygirls.retrieval.mongodb

import cats.effect.IO
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, ManifestLedgerStore, ManifestSource, RetrievalChecks, RetrievalError}

/** The ledger of the manifests adopted for one namespace on the MongoDB runtime ([[ManifestLedger]]), as
  * `PostgresManifestLedger` is on PostgreSQL and `ClickHouseManifestLedger` on the ClickHouse engine: documents of a
  * collection of its own, one for each adoption. `namespace` is the index's.
  *
  * '''How it is used.''' [[on]] takes part in the unit of work it is given and opens none of its own: an adoption is
  * committed with everything else the unit writes, or not at all. [[current]] and [[history]] read in any unit of the
  * caller, one that only reads among them, which waits for no unit that writes. [[units]] is the ledger as a
  * [[ManifestLedgerStore]] for code with units of its own.
  *
  * '''What it stores.''' Collection [[MongoRetrieval.Manifests]], which [[MongoRetrieval.prepare]] makes. `_id`: the
  * base64url form of the namespace, `/`, and the adoption's place in their order, from 1, in
  * [[MongoManifestLedger.PlaceDigits]] decimal digits, so that the `_id`s of a namespace order as its adoptions and
  * the last one is the current one. `document`: the manifest's document (`manifest.json.noSpaces`). `id`: the
  * manifest's id. `source`: `reported` or `declared`. `at`: the time, in microseconds. A document is inserted once
  * and never changed or deleted; every read is a range of `_id`.
  *
  * '''Adoptions of one namespace are made one after another''' by the runtime: writing units are serial. `adopt`
  * reads the last adoption at its unit's state and inserts the next place; of two processes' units that are open at
  * once the one that ends later fails `conflict-with-writer`, at its insert or where it ends, and nothing of it
  * exists. Made again, it reads what the first left: a manifest of that adoption's id is answered and nothing is
  * written, another one becomes the later adoption. A unit that adopts nothing writes nothing.
  *
  * '''What decides an identity is checked at every read.''' A document's manifest, id, source and `_id` are what
  * `adopt` writes or the call that reads it fails `stored-row` (`ponygirls.mongodb.MongoFailure`), and the document
  * is neither left out nor rewritten; its time is read as stored, because nothing is decided by it. Its `document`
  * is a valid manifest and, letter for letter, the compact document of that manifest; its `id` is its document's id;
  * its `source` is a source; its `_id` names a place. `current` and `adopt` read the last document, `history` the
  * documents it answers with. */
final class MongoManifestLedger(val namespace: String) {
  import MongoManifestLedger.*
  RetrievalChecks.text(namespace, 128)
  private val ns = Keys.base64(namespace)
  private val prefix = ns + "/"
  /** The `_id`s of the namespace: those that begin with its key and `/`, which the character after `/` ends. */
  private val range: BsonDocument = Doc("_id" -> Doc("$gte" -> Doc.text(prefix), "$lt" -> Doc.text(ns + AfterSlash)))

  // The forward read uses exactly the writer's namespace range, key and checked decoder.
  private[mongodb] def historyRange(after: Option[Long]): BsonDocument = after.fold(range) { ordinal =>
    Doc("_id" -> Doc("$gt" -> Doc.text(prefix + place(ordinal)), "$lt" -> Doc.text(ns + AfterSlash)))
  }
  private[mongodb] def historyRow(document: BsonDocument): (Long, AdoptedManifest, String) = {
    val stored = Stored(MongoRetrieval.Manifests, document)
    if (!stored.id.startsWith(prefix)) throw MongoFailure.stored(MongoRetrieval.Manifests, "_id")
    val (ordinal, adoption) = read(prefix, stored)
    (ordinal, adoption, stored.text("document"))
  }

  /** The adoptions from the last one on, at most `limit`, each with its place in the order: one statement. */
  private def last(unit: ReadUnit, limit: Int): Vector[(Long, AdoptedManifest)] =
    unit.in(MongoRetrieval.Manifests).all(Query(range).sorted(Doc("_id" -> Doc.int(-1))).limited(limit)).map(found => read(prefix, Stored(MongoRetrieval.Manifests, found)))

  /** [[ManifestLedger.current]] at the state of `unit`. */
  def current(unit: ReadUnit): Option[AdoptedManifest] = last(unit, 1).headOption.map(_._2)
  /** [[ManifestLedger.history]] at the state of `unit`. */
  def history(unit: ReadUnit, limit: Int): List[AdoptedManifest] = {
    RetrievalChecks(limit >= 1 && limit <= ManifestLedger.MaxHistory, "invalid", "invalid manifest history limit")
    last(unit, limit).map(_._2).toList
  }
  /** The ledger inside the caller's unit of work: every call reads and writes through `unit` and takes part in it.
    * Nothing here opens or ends a unit. An adoption writes one document, which it declares to the unit before
    * (one document, one index entry, counted with what the library's other calls write in the unit:
    * [[UnitCounts]]). Its bytes are counted by nobody: the bound of a unit's bytes is an index's, of the index's own
    * writes (`RetrievalLimits.unitBytes`). */
  def on(unit: WriteUnit): ManifestLedger = new ManifestLedger {
    def current: Option[AdoptedManifest] = MongoManifestLedger.this.current(unit)
    def adopt(manifest: EmbeddingManifest, source: ManifestSource, at: Instant): AdoptedManifest = {
      manifest.validate()
      RetrievalChecks(!at.isBefore(ManifestLedger.FirstTime) && !at.isAfter(ManifestLedger.LastTime), "invalid", "adoption time outside its bounds")
      last(unit, 1).headOption match {
        case Some((_, held)) if held.manifest.id == manifest.id => held
        case latest =>
          val adopted = AdoptedManifest(manifest, source, at.truncatedTo(ChronoUnit.MICROS))
          UnitCounts.declare(unit, 1L, 1L, (0L, 0L))
          unit.in(MongoRetrieval.Manifests).insert(Doc("_id" -> Doc.text(prefix + place(latest.fold(FirstPlace)(_._1 + 1))), "id" -> Doc.text(manifest.id),
            "document" -> Doc.text(manifest.json.noSpaces), "source" -> Doc.text(code(source)), "at" -> Doc.instant(adopted.adoptedAt)))
          adopted
      }
    }
    def history(limit: Int): List[AdoptedManifest] = MongoManifestLedger.this.history(unit, limit)
  }
  /** The ledger as a store: each unit of work is one unit of `store` that may write, in the process's queue of such
    * units, also when it only reads (a caller that only reads asks [[current]] or [[history]] in a unit of
    * `store.read`). The failures of the store are the runtime's, passed on unchanged: the four classes every storage
    * port names (`ponygirls.storage.StorageFailure`, `conflict-with-writer` among them), its own (`MongoFailure`) and
    * those of its admission; after each of these but `outcome-unknown` nothing of the unit exists. */
  def units(store: MongoStore): ManifestLedgerStore = new ManifestLedgerStore {
    def unit[A](work: ManifestLedger => A): IO[A] = IO.blocking(store.write(unit => work(on(unit))))
  }
}
object MongoManifestLedger {
  /** The decimal digits of a place in an `_id`: those of the greatest `Long`. */
  val PlaceDigits = 19
  private val FirstPlace = 1L
  /** The character after `/`: no `_id` of a namespace is at or beyond the namespace's key with it. */
  private val AfterSlash = "0"
  private def place(ordinal: Long): String = {
    val digits = ordinal.toString
    "0" * (PlaceDigits - digits.length) + digits
  }
  private def code(source: ManifestSource): String = source match {
    case ManifestSource.Reported => "reported"
    case ManifestSource.Declared => "declared"
  }
  private val sources: Map[String, ManifestSource] = ManifestSource.values.map(source => code(source) -> source).toMap
  /** The adoption a document holds and its place, `prefix` being what precedes the place in its `_id`. */
  private def read(prefix: String, stored: Stored): (Long, AdoptedManifest) = {
    def fault(field: String): Nothing = throw MongoFailure.stored(stored.collection, field)
    val digits = stored.id.substring(prefix.length)
    val ordinal = Option.when(digits.length == PlaceDigits && digits.forall(digit => digit >= '0' && digit <= '9'))(digits).flatMap(_.toLongOption).filter(_ >= FirstPlace).getOrElse(fault("_id"))
    val document = stored.text("document")
    val manifest = try EmbeddingManifest.parse(document) catch { case _: RetrievalError => fault("document") }
    // A reader of JSON keeps one of two equal members and passes over spaces: only the text `adopt` writes is the document's.
    if (manifest.json.noSpaces != document) fault("document")
    if (manifest.id != stored.text("id")) fault("id")
    (ordinal, AdoptedManifest(manifest, sources.getOrElse(stored.text("source"), fault("source")), stored.instant("at")))
  }
}

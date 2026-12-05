package ponygirls.retrieval.clickhouse

import cats.effect.IO
import java.time.Instant
import java.time.temporal.ChronoUnit
import ponygirls.clickhouse.{ClickHouseEngine, Columns, KeyRange, ReadView, Row, WriteView}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, ManifestLedgerStore, ManifestSource, RetrievalChecks, RetrievalError}

/** The ledger of the manifests adopted for one namespace on the ClickHouse storage engine ([[ManifestLedger]]), as
  * `PostgresManifestLedger` is on PostgreSQL: rows of a kind of its own in the service's `control` table, one for each
  * adoption. `namespace` is the index's.
  *
  * '''How it is used.''' [[on]] takes part in the unit of work its view was obtained in and opens none of its own: an
  * adoption lands in that unit's one block with everything else the unit writes, or not at all. [[current]] and
  * [[history]] read in any unit of the caller, one that only reads among them, which waits for no unit that writes.
  * [[units]] is the ledger as a [[ManifestLedgerStore]] for code with units of its own.
  *
  * '''What it stores.''' Kind [[ClickHouseManifestLedger.Kind]]. Key: the base64url form of the namespace, `/`, and
  * the adoption's place in their order, from 1, in [[ClickHouseManifestLedger.PlaceDigits]] decimal digits, so that
  * the keys of a namespace order as its adoptions and the last key is the current one. Body: the manifest's document
  * (`manifest.json.noSpaces`). `s1`: the manifest's id. `s2`: `reported` or `declared`. `t1`: the time, in
  * microseconds. A row is put once and never changed or deleted. No staged table is the ledger's.
  *
  * '''It needs the engine's tables and no index.''' The rows are no part of the index's layout
  * ([[ClickHouseRetrieval.Layout]]): no row of the index is read or written here, [[ClickHouseRetrieval.migrate]]
  * neither reads nor writes these, and a binary from before the ledger does not read them. A namespace that such a
  * binary wrote has no adoption until the first one is made. A service reads the ledger and adopts before it
  * constructs its index with the profile of the adopted manifest; the module's README has the order of a start.
  *
  * '''Adoptions of one namespace are made one after another''' by the engine: a unit commits only in the slot after
  * the head it read. `adopt` reads the last adoption at its unit's head and puts the next place; of two units that
  * read the same head, in this process or another, one commits and the other fails `conflict-with-writer`, and nothing
  * of it exists. Made again, it reads what the first left: a manifest of that adoption's id is answered and nothing is
  * written, another one becomes the later adoption. A unit that adopts nothing writes nothing and takes no slot.
  *
  * '''What decides an identity is checked at every read''', as on PostgreSQL and with the same words. A row's body,
  * id, source and key are what `adopt` writes or the row is a fault; its time is read as stored, because nothing is
  * decided by it. Its body is a valid manifest and, letter for letter, the compact document of that manifest
  * (a text that a reader of JSON would take for the same manifest is not: a member stated twice, a space, another
  * order or escape); its `s1` is its document's id; its `s2` is a source; its key names a place. The call that reads
  * any other row fails with an `IllegalStateException` ("retrieval invariant"), and the row is neither left out nor
  * rewritten. `current` and `adopt` read the last row, `history` the rows it answers with. */
final class ClickHouseManifestLedger(val namespace: String) {
  import ClickHouseManifestLedger.*
  RetrievalChecks.text(namespace, 128)
  private val prefix = Names.base64(namespace) + "/"

  /** The adoptions from the last one on, at most `limit`, each with its place in the order: one statement. */
  private def last(view: ReadView, limit: Int): Vector[(Long, AdoptedManifest)] =
    view.range(KeyRange(Kind, prefix, None, limit, reverse = true)).map(row => read(row.key.substring(prefix.length), row))

  /** [[ManifestLedger.current]] at the state of `view`'s unit. */
  def current(view: ReadView): Option[AdoptedManifest] = last(view, 1).headOption.map(_._2)
  /** [[ManifestLedger.history]] at the state of `view`'s unit. */
  def history(view: ReadView, limit: Int): List[AdoptedManifest] = {
    RetrievalChecks(limit >= 1 && limit <= ManifestLedger.MaxHistory, "invalid", "invalid manifest history limit")
    last(view, limit).map(_._2).toList
  }
  /** The ledger inside the caller's unit of work: every call reads and writes through `view` and takes part in that
    * unit. Nothing here opens or ends a unit. */
  def on(view: WriteView): ManifestLedger = new ManifestLedger {
    def current: Option[AdoptedManifest] = ClickHouseManifestLedger.this.current(view)
    def adopt(manifest: EmbeddingManifest, source: ManifestSource, at: Instant): AdoptedManifest = {
      manifest.validate()
      RetrievalChecks(!at.isBefore(ManifestLedger.FirstTime) && !at.isAfter(ManifestLedger.LastTime), "invalid", "adoption time outside its bounds")
      last(view, 1).headOption match {
        case Some((_, held)) if held.manifest.id == manifest.id => held
        case latest =>
          val adopted = AdoptedManifest(manifest, source, at.truncatedTo(ChronoUnit.MICROS))
          view.put(Row(Kind, prefix + place(latest.fold(FirstPlace)(_._1 + 1)), manifest.json.noSpaces,
            Columns(manifest.id, code(source), 0L, 0L, micros(adopted.adoptedAt), Vector.empty, Vector.empty)))
          adopted
      }
    }
    def history(limit: Int): List[AdoptedManifest] = ClickHouseManifestLedger.this.history(view, limit)
  }
  /** The ledger as a store: each unit of work is one unit of `engine` that may write, in the process's queue of such
    * units, also when it only reads (a caller that only reads asks [[current]] or [[history]] in a unit of
    * `engine.read`). The failures of the store are the engine's, passed on unchanged: the four classes every storage
    * port names (`ponygirls.storage.StorageFailure`, `conflict-with-writer` among them), its own `store-unavailable`
    * and `store-fault`, and those of its admission; after each of these but `outcome-unknown` nothing of the unit
    * exists. */
  def units(engine: ClickHouseEngine): ManifestLedgerStore = new ManifestLedgerStore {
    def unit[A](work: ManifestLedger => A): IO[A] = engine.write(view => work(on(view)))
  }
}
object ClickHouseManifestLedger {
  /** The kind of the ledger's rows in a service's `control` table. It is none of [[ClickHouseRetrieval.Kinds]]: a
    * store that holds rows of it alone holds no index, and the rows of a namespace stay when its sources are purged. */
  val Kind = "retrieval.manifest"
  /** The decimal digits of a place in a key: those of the greatest `Long`. */
  val PlaceDigits = 19
  private val FirstPlace = 1L
  private val MicrosPerSecond = 1000000L
  private val NanosPerMicro = 1000L
  private def place(ordinal: Long): String = {
    val digits = ordinal.toString
    "0" * (PlaceDigits - digits.length) + digits
  }
  private def micros(at: Instant): Long = Math.addExact(Math.multiplyExact(at.getEpochSecond, MicrosPerSecond), at.getNano / NanosPerMicro)
  private def code(source: ManifestSource): String = source match {
    case ManifestSource.Reported => "reported"
    case ManifestSource.Declared => "declared"
  }
  private val sources: Map[String, ManifestSource] = ManifestSource.values.map(source => code(source) -> source).toMap
  private def fault(detail: String): Nothing = throw new IllegalStateException("retrieval invariant: " + detail)
  /** The adoption a row holds and its place, `digits` being what follows the namespace in the row's key. */
  private def read(digits: String, row: Row): (Long, AdoptedManifest) = {
    val ordinal = Option.when(digits.length == PlaceDigits && digits.forall(digit => digit >= '0' && digit <= '9'))(digits).flatMap(_.toLongOption).filter(_ >= FirstPlace)
      .getOrElse(fault("a row of the manifest ledger names no place in the order"))
    val manifest = try EmbeddingManifest.parse(row.body) catch { case _: RetrievalError => fault("a row of the manifest ledger holds no valid manifest") }
    // A reader of JSON keeps one of two equal members and passes over spaces: only the text `adopt` writes is the row's.
    if (manifest.json.noSpaces != row.body) fault("a row of the manifest ledger holds a text that is not its manifest's document")
    if (manifest.id != row.columns.s1) fault("a row of the manifest ledger names another id than its document's")
    val source = sources.getOrElse(row.columns.s2, fault("a row of the manifest ledger names no known source"))
    (ordinal, AdoptedManifest(manifest, source, Instant.ofEpochSecond(Math.floorDiv(row.columns.t1, MicrosPerSecond), Math.floorMod(row.columns.t1, MicrosPerSecond) * NanosPerMicro)))
  }
}

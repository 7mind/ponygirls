package ponygirls.retrieval.clickhouse

import java.time.Instant
import ponygirls.clickhouse.{ClickHouseFailure, KeyRange, Parameter, ReadLimits, ReadView, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, ManifestSource, RetrievalChecks, RetrievalError}

/** A forward export of the product ledger, in the caller's snapshot. No index is opened and no unit is started.
  * Unlike `history`, neither the place nor the exact stored document is discarded. */
object ClickHouseManifestHistory {
  import ClickHouseManifestLedger.{Kind, PlaceDigits}

  final case class Entry(place: Long, adoption: AdoptedManifest, document: String) {
    override def toString: String = s"Entry($place,<redacted>)"
  }
  final case class Page(rows: Vector[Entry], more: Boolean, candidates: Int, nativeBytes: Long)
  final class Limit extends RuntimeException("manifest history exceeds its read bound")
  final class InvalidRow extends IllegalStateException("invalid manifest ledger row")
  final class InvalidDensity extends IllegalStateException("nonconsecutive manifest ledger places")

  private val MicrosPerSecond = 1000000L
  private val NanosPerMicro = 1000L
  private val RowOverhead = 512L
  // Bound the physical read as well as the returned prefix, including all versions the snapshot engine examines.
  private val PhysicalRows = 65536
  private val PhysicalBytes = 32L * 1024 * 1024
  private val MemoryBytes = 96L * 1024 * 1024
  private val ReadLimitCodes = Set(158, 241, 307) // TOO_MANY_ROWS, MEMORY_LIMIT_EXCEEDED, TOO_MANY_BYTES

  private def prefixOf(namespace: String): String = {
    RetrievalChecks.text(namespace, 128)
    Names.base64(namespace) + "/"
  }
  def nativeKey(namespace: String, place: Long): String = {
    require(place > 0)
    val digits = place.toString
    prefixOf(namespace) + "0" * (PlaceDigits - digits.length) + digits
  }

  private def bounded[A](view: ReadView, sql: String, prefix: String, params: List[(String, Parameter)])(decode: ponygirls.clickhouse.Record => A): Vector[A] = {
    val settings = s" SETTINGS max_threads=1, max_rows_to_read=$PhysicalRows, max_bytes_to_read=$PhysicalBytes, max_memory_usage=$MemoryBytes, read_overflow_mode='throw'"
    try view.select(SnapshotQuery(sql + settings, List(SnapshotTable("ledger", Kind, prefix)), params))(decode)
    catch { case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes.contains) => throw new Limit }
  }

  /** Seek strictly after a place. A byte cut leaves the next row for the next seek; a refused first row is never
    * reported as exhaustion. ClickHouse may read the remainder of the namespace prefix and its surrounding index
    * granules, whatever the returned limit. Cap those reads as well as the response. */
  def seek(view: ReadView, namespace: String, afterPlace: Option[Long], rowLimit: Int, nativeBytes: Long): Page = {
    require(rowLimit >= 1 && rowLimit <= ManifestLedger.MaxHistory && nativeBytes > 0)
    val range = KeyRange(Kind, prefixOf(namespace), afterPlace.map(nativeKey(namespace, _)), rowLimit, reverse = false)
    val params = range.beyond.toList.map("beyond" -> Parameter.Text(_))
    val where = if (range.beyond.isDefined) " WHERE key > {beyond:String}" else ""
    read(view, namespace, range.prefix, where, params, range.limit, nativeBytes, Some(afterPlace.getOrElse(0L)))
  }

  /** A known place uses its entire native key as the prefix, not the rest of the history to find one row. */
  def get(view: ReadView, namespace: String, place: Long, nativeBytes: Long): Option[Entry] = {
    require(nativeBytes > 0)
    val held = nativeKey(namespace, place)
    read(view, namespace, held, " WHERE key = {held:String}", List("held" -> Parameter.Text(held)), 1, nativeBytes, None).rows.headOption
  }

  private def read(view: ReadView, namespace: String, prefix: String, where: String, params: List[(String, Parameter)],
    rowLimit: Int, nativeBytes: Long, prior: Option[Long]): Page = {
    val ns = prefixOf(namespace)
    def position(key: String): Long = {
      val digits = key.stripPrefix(ns)
      Option.when(digits.length == PlaceDigits && digits.forall(c => c >= '0' && c <= '9'))(digits)
        .flatMap(_.toLongOption).filter(_ > 0).filter(p => nativeKey(namespace, p) == key).getOrElse(throw new InvalidRow)
    }
    val keyBytes = ns.length + PlaceDigits
    val size = s"$RowOverhead + length(key) + length(body) + length(s1) + length(s2) + ${Kind.length}"
    val candidates = bounded(view, s"SELECT if(length(key) = $keyBytes, key, '') AS address, $size AS weight, length(a1) + length(a2) AS arrays " +
      s"FROM ledger$where ORDER BY key LIMIT ${rowLimit + 1}", prefix, params)(r => (r.text("address"), r.whole("weight"), r.whole("arrays")))
    // Check the lookahead as well: neither a byte cut nor a row cut can certify a page across a known gap.
    candidates.foldLeft(prior) { case (previous, (address, _, arrays)) =>
      if (arrays != 0) throw new InvalidRow
      val current = position(address)
      previous.foreach { place => if (place == Long.MaxValue || current != place + 1L) throw new InvalidDensity }
      Some(current)
    }
    val budget = nativeBytes.min(ReadLimits.of(view.maxAnswerBytes).answerBytes)
    var used = 0L
    val admitted = candidates.take(rowLimit).takeWhile { (_, weight, _) =>
      val fits = weight <= budget - used
      if (fits) used += weight
      fits
    }.map(_._1)
    if (admitted.isEmpty && candidates.nonEmpty) throw new Limit
    val rows = if (admitted.isEmpty) Vector.empty else {
      val (first, last) = (admitted.head, admitted.last)
      val narrow = first.take(first.indices.takeWhile(i => first(i) == last(i)).size)
      val bounds = List("first" -> Parameter.Text(first), "last" -> Parameter.Text(last))
      val read = bounded(view, "SELECT key, body, s1, s2, n1, n2, t1 FROM ledger WHERE key >= {first:String} AND key <= {last:String} " +
        s"ORDER BY key LIMIT ${admitted.size}", narrow, bounds) { r =>
        val key = r.text("key")
        val place = position(key)
        val doc = r.text("body")
        val manifest = try EmbeddingManifest.parse(doc) catch { case _: RetrievalError => throw new InvalidRow }
        if (doc != manifest.json.noSpaces || manifest.id != r.text("s1") || r.whole("n1") != 0 || r.whole("n2") != 0) throw new InvalidRow
        val source = r.text("s2") match {
          case "reported" => ManifestSource.Reported
          case "declared" => ManifestSource.Declared
          case _ => throw new InvalidRow
        }
        val micros = r.whole("t1")
        val time = Instant.ofEpochSecond(Math.floorDiv(micros, MicrosPerSecond), Math.floorMod(micros, MicrosPerSecond) * NanosPerMicro)
        key -> Entry(place, AdoptedManifest(manifest, source, time), doc)
      }
      if (read.map(_._1) != admitted) throw new InvalidRow
      read.map(_._2)
    }
    Page(rows, candidates.size > admitted.size, candidates.size, used)
  }
}

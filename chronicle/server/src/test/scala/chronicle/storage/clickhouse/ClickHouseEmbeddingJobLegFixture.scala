package chronicle.storage.clickhouse

import chronicle.*
import ponygirls.clickhouse.{Columns, Row}
import scala.collection.mutable.ListBuffer

/** What the embedding-space job contract's `resized` case needs of this store besides the shared-door adapter
  * ([[ClickHouseSharedDoorAdapter]]): the registry of embedding spaces and the vectors tables as the SERVER holds
  * them, read straight from the owned database (`control`, `system.tables` and the tables of the widths), before and
  * after each start of the store, on the one database that the restart reuses. Neither the profile descriptors nor
  * a count of tables stands for it: the registry is read as rows, and each vectors table by the lengths of the
  * vectors that it holds. */
private[clickhouse] object ClickHouseEmbeddingJobLegFixture extends munit.Assertions {
  /** The registered widths, the widths whose `ch_vectors_<width>` table exists, and for each such table the number
    * of vectors that it holds by their length. */
  final case class Shape(registered: Set[Int], tables: Set[Int], vectors: Map[Int, Map[Int, Long]])

  final class Physical(owned: ClickHouseFixture) {
    private val prefix = "ch_vectors_"
    def shape(): Shape = {
      val registered = owned.db.rows(s"SELECT key, argMax(body, seq) AS text, argMax(deleted, seq) AS gone FROM control WHERE kind = '${ChronicleKinds.Space.name}' GROUP BY key")
        .filter(_.whole("gone") == 0L).map(row => SpaceRow.dimensions(Row(ChronicleKinds.Space.name, row.text("key"), row.text("text"), Columns.empty))).toSet
      val tables = owned.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).filter(_.startsWith(prefix)).map(_.stripPrefix(prefix).toInt).toSet
      val vectors = tables.map { width =>
        width -> owned.db.rows(s"SELECT length(embedding) AS width, count() AS vectors FROM $prefix$width GROUP BY width").map(row => row.whole("width").toInt -> row.whole("vectors")).toMap
      }.toMap
      Shape(registered, tables, vectors)
    }
  }

  /** A store of the shared-door leg whose every start (`under`) is observed physically: the shape of the database
    * just before it and just after it. */
  private final class Observed(inner: ContractStore, physical: Physical, starts: ListBuffer[(Shape, Shape)]) extends ContractStore {
    export inner.{under as _, *}
    def under(declared: Config): ContractStore = {
      val before = physical.shape()
      val next = inner.under(declared)
      starts += before -> physical.shape()
      new Observed(next, physical, starts)
    }
  }

  /** The `resized` case of EmbeddingSpaceJobContract on an owned database. A start that registers a space of other
    * dimensions makes that width's vectors table (absent before, present after) and changes the registry only by that
    * space; it writes no vector, and the table of the earlier width and its vectors stay as they were, also through the
    * return's start. The tables of both widths hold, at the end, only vectors of their own width, and the new width's
    * table holds what the worker embedded under it. */
  def resized(config: Config, dimensions: Int)(run: (ContractStore, ContractStore => Unit) => Unit): Unit = ClickHouseFixture { owned =>
    val physical = new Physical(owned)
    val fixture = new ManifestArchiveClickHouseFixture(owned, config, owned.db.wire())
    val first = config.embedding.dimensions
    assertNotEquals(first, dimensions)
    val opened = physical.shape()
    assertEquals((opened.registered, opened.tables, opened.vectors), (Set(first), Set(first), Map(first -> Map.empty[Int, Long])), "the fixture's own width, and nothing of the other")
    val starts = ListBuffer.empty[(Shape, Shape)]
    run(new Observed(new ClickHouseSharedDoorStore(fixture), physical, starts), changed => {
      assertEquals(changed.config.embedding.dimensions, dimensions)
      assertEquals(starts.size, 1)
      val (before, after) = starts.head
      assertEquals((before.registered, before.tables), (Set(first), Set(first)), "before the start: one registered space and its table")
      assert(before.vectors(first).nonEmpty, "the published sessions' vectors are in the table of the earlier width")
      assertEquals(before.vectors(first).keySet, Set(first))
      assertEquals((after.registered, after.tables), (Set(first, dimensions), Set(first, dimensions)), "after the start: both spaces, and the table of the new width, which was absent")
      assertEquals(after.vectors, before.vectors + (dimensions -> Map.empty[Int, Long]), "the start wrote no vector and left the earlier width's as they were")
    })
    assertEquals(starts.size, 2, "the change and the return")
    val (back, after) = starts(1)
    assertEquals((back.registered, back.tables), (Set(first, dimensions), Set(first, dimensions)), "before the return: both widths are still registered and present")
    assertEquals((after.registered, after.tables, after.vectors), (back.registered, back.tables, back.vectors), "the return's start registers and writes nothing")
    assert(back.vectors(dimensions).nonEmpty, "the worker embedded a session under the new width")
    val end = physical.shape()
    assertEquals(end.vectors(dimensions).keySet, Set(dimensions))
    assertEquals(end.vectors(first).keySet, Set(first))
    assertEquals(end.vectors(dimensions), back.vectors(dimensions), "the return embedded nothing under the new width")
    assert(end.vectors(first).values.sum > back.vectors(first).values.sum, "the return embedded the replaced session again under the earlier width")
    assertEquals((end.registered, end.tables), (Set(first, dimensions), Set(first, dimensions)))
  }
}

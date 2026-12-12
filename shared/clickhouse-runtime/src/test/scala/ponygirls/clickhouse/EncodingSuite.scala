package ponygirls.clickhouse

import java.nio.charset.StandardCharsets

/** What can be said without a server: the block's encoding, the chain check and the statements that make the tables. */
final class EncodingSuite extends munit.FunSuite {
  private def squeezed(text: String): String = text.replaceAll("\\s+", " ").trim

  test("a block is its header and one line per changed row, each with the header's slot, ids and instants") {
    val header = Header(41, 39, "commit-id", void = false, "session-id", 1767225600123L, 1767225601000L)
    val put = Change.Put(Row("item", "k\u0000\"\\\n", "b é😀", Columns("s1", "s2", Long.MinValue, Long.MaxValue, 1767225600123456L, Vector("a", ""), Vector("z"))))
    val lines = new String(Rows.block(header, List(put, Change.Delete("item", "gone"))), StandardCharsets.UTF_8)
    val tail = ""","commit_id":"commit-id","prev":39,"void":0,"writer":"session-id","issued_at":"1767225600.123","valid_until":"1767225601.000"}"""
    assertEquals(lines.linesIterator.toList, List(
      """{"seq":41,"kind":"commit","key":"00000000000000000041","deleted":0,"body":"","s1":"","s2":"","n1":0,"n2":0,"t1":"0000000000.000000","a1":[],"a2":[]""" + tail,
      """{"seq":41,"kind":"item","key":"k\u0000\"\\\n","deleted":0,"body":"b é😀","s1":"s1","s2":"s2","n1":-9223372036854775808,"n2":9223372036854775807,"t1":"1767225600.123456","a1":["a",""],"a2":["z"]""" + tail,
      """{"seq":41,"kind":"item","key":"gone","deleted":1,"body":"","s1":"","s2":"","n1":0,"n2":0,"t1":"0000000000.000000","a1":[],"a2":[]""" + tail))
    assert(lines.endsWith("\n"))
  }

  test("slot keys, stage ids and wire instants use ASCII digits whatever the process's format locale") {
    import java.util.Locale
    val original = Locale.getDefault(Locale.Category.FORMAT)
    try {
      Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"))
      assertEquals(String.format("%d", Integer.valueOf(7)), "\u0667")
      assertEquals(Rows.slotKey(41), "00000000000000000041")
      assertEquals(Rows.instant(5001, Rows.Millis), "0000000005.001")
      assertEquals(Stage.id(41, "stage"), "0000000000041-stage")
      assertEquals(Stage.before(41), "0000000000041-")
    } finally Locale.setDefault(Locale.Category.FORMAT, original)
  }

  test("a void header is a block of one line; a void header with rows, and an id beyond its length, are refused") {
    val void = Header(7, 5, Rows.voidId("commit-id"), void = true, "session-id", 1000L, Rows.Forever)
    assertEquals(new String(Rows.block(void, Nil), StandardCharsets.UTF_8).linesIterator.toList, List(
      """{"seq":7,"kind":"commit","key":"00000000000000000007","deleted":0,"body":"","s1":"","s2":"","n1":0,"n2":0,"t1":"0000000000.000000","a1":[],"a2":[],"commit_id":"commit-id/void","prev":5,"void":1,"writer":"session-id","issued_at":"0000000001.000","valid_until":"9999999999.999"}"""))
    intercept[IllegalArgumentException](Rows.block(void, List(Change.Delete("item", "a"))))
    intercept[IllegalArgumentException](Rows.block(void.copy(commitId = "x" * (Rows.MaxId + 1)), Nil))
  }

  test("an instant travels as epoch seconds in ten digits with its fraction; one outside the range is refused") {
    assertEquals(List(Rows.instant(0, Rows.Millis), Rows.instant(5001, Rows.Millis), Rows.instant(5000001, Rows.Micros), Rows.instant(Rows.Forever, Rows.Millis)),
      List("0000000000.000", "0000000005.001", "0000000005.000001", "9999999999.999"))
    intercept[IllegalArgumentException](Rows.instant(-1, Rows.Millis))
    intercept[IllegalArgumentException](Rows.instant(Rows.Forever + 1, Rows.Millis))
  }

  test("a slot's key is its number in twenty digits, so keys order as slots; its token is slot-<k>") {
    assertEquals((Rows.slotKey(0), Rows.slotKey(41), Rows.slotKey(Long.MaxValue), Rows.token(41)),
      ("00000000000000000000", "00000000000000000041", "09223372036854775807", "slot-41"))
    val slots = List(9L, 10L, 99L, 100L, 1000000L)
    assertEquals(slots.map(Rows.slotKey).sorted, slots.map(Rows.slotKey))
    intercept[IllegalArgumentException](Rows.slotKey(-1))
  }

  test("the unit's own rows of a kind are the lines of the overlay table, at the slot after the head") {
    val own = List(Change.Put(Row("item", "a", "b", Columns("s", "", 1, 2, 3, Vector("x"), Vector.empty))), Change.Delete("item", "gone"))
    assertEquals(new String(Rows.overlay(8, own), StandardCharsets.UTF_8).linesIterator.toList, List(
      """{"seq":8,"key":"a","deleted":0,"body":"b","s1":"s","s2":"","n1":1,"n2":2,"t1":3,"a1":["x"],"a2":[]}""",
      """{"seq":8,"key":"gone","deleted":1,"body":"","s1":"","s2":"","n1":0,"n2":0,"t1":0,"a1":[],"a2":[]}"""))
  }

  test("the measure of a row version counts its text in UTF-8 bytes above a fixed overhead") {
    assertEquals(Rows.measure(Change.Put(Row("kind", "é", "😀", Columns("a", "bc", 0, 0, 0, Vector("x", ""), Vector("中"))))),
      Rows.RowOverheadBytes + 4 + 2 + 4 + 1 + 2 + (1 + 16) + 16 + (3 + 16))
    assertEquals(Rows.measure(Change.Delete("kind", "key")), Rows.RowOverheadBytes + 4 + 3)
  }

  test("text that is not well-formed Unicode is refused: it has no UTF-8 form") {
    List("", "a", "\u0000", "😀", "a😀b", "\uffff").foreach(Rows.requireText)
    List("\ud83d", "\ude00", "a\ud83d", "\ud83da", "\ude00\ud83d").foreach(text => intercept[IllegalArgumentException](Rows.requireText(text)))
  }

  test("a chain: every header names the header before it; slots may have gaps") {
    import Chain.{Break, Link, check}
    assertEquals(check(Some(0), List(Link(1, 0), Link(2, 1), Link(4, 2))), Right(Some(4L)))
    assertEquals(check(Some(4), Nil), Right(Some(4L)))
    assertEquals(check(None, Nil), Right(None))
    // From the first header that is there: its prev is taken as it is.
    assertEquals(check(None, List(Link(7, 5), Link(8, 7))), Right(Some(8L)))
    assertEquals(check(Some(0), List(Link(1, 0), Link(2, 0))), Left(Break(2, 0, 1)))
    assertEquals(check(Some(0), List(Link(1, 0), Link(3, 2))), Left(Break(3, 2, 1)))
    assertEquals(check(Some(3), List(Link(5, 4))), Left(Break(5, 4, 3)))
    assertEquals(check(Some(3), List(Link(3, 3))), Left(Break(3, 3, 3)))
    assertEquals(check(None, List(Link(7, 7))), Left(Break(7, 7, 7)))
    assertEquals(check(Some(0), List(Link(1, 0), Link(2, 1), Link(2, 1))), Left(Break(2, 1, 2)))
  }

  // The statements of the design's section 5.1, with `IF NOT EXISTS` and the database's name in place of `<db>`.
  test("the control and incarnation tables are those of design 5.1") {
    assertEquals(ControlTable.incarnation, "CREATE TABLE IF NOT EXISTS incarnation(session String, ok UInt8) ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0")
    assertEquals(squeezed(ControlTable.control("service", ControlTable.StaleSeconds)), squeezed("""
      CREATE TABLE IF NOT EXISTS control(
        seq UInt64, kind LowCardinality(String), key String, deleted UInt8, body String,
        s1 String, s2 String, n1 Int64, n2 Int64, t1 DateTime64(6), a1 Array(String), a2 Array(String),
        commit_id String, prev UInt64, void UInt8, writer String, issued_at DateTime64(3), valid_until DateTime64(3),
        CONSTRAINT registered CHECK joinGet('service.incarnation', 'ok', writer) = 1,
        CONSTRAINT follows_head CHECK kind != 'commit' OR prev IN (SELECT max(seq) FROM (SELECT seq FROM service.control WHERE kind = 'commit' ORDER BY key DESC LIMIT 1)),
        CONSTRAINT not_stale CHECK issued_at >= now64(3) - INTERVAL 60 SECOND,
        CONSTRAINT lease CHECK valid_until >= now64(3))
      ENGINE = MergeTree ORDER BY (kind, key, seq)
      SETTINGS non_replicated_deduplication_window = 100000, fsync_after_insert = 1, fsync_part_directory = 1,
               enable_block_number_column = 1, enable_block_offset_column = 1"""))
    assertEquals((ControlTable.StaleSeconds, ControlTable.DeduplicationWindow), (60, 100000))
    intercept[IllegalArgumentException](ControlTable.control("a.b", 60))
    intercept[IllegalArgumentException](ControlTable.control("service", 0))
  }

  // Section 5.1's two staged tables, with the durability settings of `control` (the design's corrections, item b).
  test("a staged table's statement is made from its description, and the table is as durable as control") {
    val chunks = StagedTable("head_chunks", List(StagedColumn.Text("chunk_id"), StagedColumn.SearchableText("body"), StagedColumn.Text("provenance")))
    assertEquals(chunks.create, "CREATE TABLE IF NOT EXISTS head_chunks(namespace String, source String, stage String, ordinal UInt32, chunk_id String, body String, provenance String, " +
      "INDEX body_text body TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower(body))) " +
      "ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal) SETTINGS non_replicated_deduplication_window = 10000, fsync_after_insert = 1, fsync_part_directory = 1")
    val vectors = StagedTable("vectors_64", List(StagedColumn.Text("digest"), StagedColumn.Vector("embedding", 64)))
    assertEquals(vectors.create, "CREATE TABLE IF NOT EXISTS vectors_64(namespace String, source String, stage String, ordinal UInt32, digest String, embedding Array(Float32), " +
      "CONSTRAINT dimension CHECK length(embedding) = 64) " +
      "ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal) SETTINGS non_replicated_deduplication_window = 10000, fsync_after_insert = 1, fsync_part_directory = 1")
  }

  test("a staged table with a reserved or malformed name, a duplicate column or two vector columns is refused") {
    val text = List(StagedColumn.Text("body"))
    List(() => StagedTable("control", text), () => StagedTable("incarnation", text), () => StagedTable("a b", text), () => StagedTable("t", Nil),
      () => StagedTable("t", List(StagedColumn.Text("stage"))), () => StagedTable("t", List(StagedColumn.Text("a"), StagedColumn.SearchableText("a"))),
      () => StagedTable("t", List(StagedColumn.Text("a;b"))), () => StagedTable("t", List(StagedColumn.Vector("a", 2), StagedColumn.Vector("b", 2))),
      () => StagedTable("t", List(StagedColumn.Vector("a", 0)))).foreach(make => intercept[IllegalArgumentException](make()))
  }
}
